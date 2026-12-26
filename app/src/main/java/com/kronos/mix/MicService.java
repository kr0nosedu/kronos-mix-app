package com.kronos.mix;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.audiofx.NoiseSuppressor;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import java.util.concurrent.TimeUnit;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;

// Microfone em servico de primeiro plano: segue ativo com tela apagada e app fechado.
// Envia PCM 16 bits 48 kHz mono em blocos de 256 amostras (mesmo formato da pagina).
public class MicService extends Service {
  static volatile boolean running;
  volatile boolean open;
  volatile int fails;
  volatile WebSocket ws;
  OkHttpClient http;
  volatile String url;
  PowerManager.WakeLock cpu;
  WifiManager.WifiLock wifi, fast;

  @Override public IBinder onBind(Intent i) { return null; }

  @Override public int onStartCommand(Intent i, int f, int id) {
    if (running) return START_STICKY;
    url = i != null && i.getStringExtra("url") != null ? i.getStringExtra("url")
        : getSharedPreferences("kmix", MODE_PRIVATE).getString("url", "");
    NotificationManager nm = getSystemService(NotificationManager.class);
    Notification.Builder nb;
    if (Build.VERSION.SDK_INT >= 26) {
      nm.createNotificationChannel(new NotificationChannel("mic", "Microfone", NotificationManager.IMPORTANCE_LOW));
      nb = new Notification.Builder(this, "mic");
    } else nb = new Notification.Builder(this);
    PendingIntent pi = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
    Notification n = nb.setContentTitle("KRONOS MIX").setContentText("Microfone ativo")
        .setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentIntent(pi).setOngoing(true).build();
    if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
    else startForeground(1, n);

    cpu = ((PowerManager) getSystemService(POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kmix:mic");
    cpu.acquire();
    wifi = ((WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE))
        .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "kmix:wifi");
    wifi.acquire();
    if (Build.VERSION.SDK_INT >= 29) { // Wi-Fi em modo de baixa latencia (tela ligada)
      fast = ((WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE))
          .createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "kmix:fast");
      fast.acquire();
    }

    running = true;
    http = new OkHttpClient.Builder().pingInterval(10, TimeUnit.SECONDS).build();
    connect();
    new Thread(this::loop, "kmix-mic").start();
    return START_STICKY;
  }

  void connect() {
    if (!running) return;
    ws = http.newWebSocket(new Request.Builder().url(url.replaceFirst("^http", "ws") + "/ws?role=phone").build(),
        new WebSocketListener() {
          @Override public void onOpen(WebSocket s, Response r) {
            s.send("{\"type\":\"hello\",\"sampleRate\":48000}");
            open = true; fails = 0;
          }
          @Override public void onClosing(WebSocket s, int c, String why) { s.close(1000, null); }
          @Override public void onClosed(WebSocket s, int c, String why) { retry(); }
          @Override public void onFailure(WebSocket s, Throwable e, Response r) { retry(); }
        });
  }

  void retry() {
    open = false;
    if (!running) return;
    if (++fails % 5 != 0) { new Handler(Looper.getMainLooper()).postDelayed(this::connect, 1000); return; }
    new Thread(() -> { // caiu varias vezes: o IP do PC pode ter mudado
      String u = Finder.find(url);
      if (u != null) { url = u; getSharedPreferences("kmix", MODE_PRIVATE).edit().putString("url", u).apply(); }
      new Handler(Looper.getMainLooper()).postDelayed(this::connect, 1000);
    }).start();
  }

  void loop() {
    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO);
    int sr = 48000;
    int min = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
    AudioRecord rec = null;
    int[] sources = { Build.VERSION.SDK_INT >= 24 ? MediaRecorder.AudioSource.UNPROCESSED : MediaRecorder.AudioSource.MIC, MediaRecorder.AudioSource.MIC };
    try {
      for (int src : sources) {
        rec = new AudioRecord(src, sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, 4096));
        if (rec.getState() == AudioRecord.STATE_INITIALIZED) break;
        rec.release(); rec = null;
      }
    } catch (SecurityException e) { stopSelf(); return; }
    if (rec == null) { stopSelf(); return; }
    // sem NoiseSuppressor do Android: a reducao de ruido fica so no PC (evita processar duas vezes e soar robotico)
    rec.startRecording();
    short[] s = new short[256];
    byte[] b = new byte[512];
    while (running) {
      int n = rec.read(s, 0, 256);
      if (n <= 0) continue;
      for (int i = 0; i < n; i++) { b[2 * i] = (byte) s[i]; b[2 * i + 1] = (byte) (s[i] >> 8); }
      WebSocket w = ws;
      if (open && w != null && w.queueSize() < 200000) w.send(ByteString.of(b, 0, n * 2));
    }
    rec.stop();
    rec.release();
  }

  @Override public void onDestroy() {
    running = false;
    open = false;
    if (ws != null) ws.close(1000, null);
    if (cpu != null && cpu.isHeld()) cpu.release();
    if (wifi != null && wifi.isHeld()) wifi.release();
    if (fast != null && fast.isHeld()) fast.release();
    super.onDestroy();
  }
}
