package com.kronos.mix;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.Toast;

// Deck (pagina do KRONOS MIX) dentro do app + microfone nativo no MicService.
public class MainActivity extends Activity {
  WebView web;
  SharedPreferences sp;

  @Override protected void onCreate(Bundle b) {
    super.onCreate(b);
    sp = getSharedPreferences("kmix", MODE_PRIVATE);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    requestPermissions(Build.VERSION.SDK_INT >= 33
        ? new String[]{Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS}
        : new String[]{Manifest.permission.RECORD_AUDIO}, 1);
    web = new WebView(this);
    setContentView(web);
    WebSettings s = web.getSettings();
    s.setJavaScriptEnabled(true);
    s.setDomStorageEnabled(true);
    web.setWebViewClient(new WebViewClient() {
      @Override public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
        if (!r.isForMainFrame()) return;
        v.loadData("<body style='background:#050506'></body>", "text/html", "utf-8");
        search();
      }
    });
    web.addJavascriptInterface(new Bridge(), "KMIX");
    search();
  }

  boolean searching;

  void search() {
    if (searching) return;
    searching = true;
    Toast.makeText(this, "Procurando o PC na rede...", Toast.LENGTH_SHORT).show();
    new Thread(() -> {
      String u = Finder.find(sp.getString("url", null));
      if (u != null) sp.edit().putString("url", u).apply();
      runOnUiThread(() -> {
        searching = false;
        if (isFinishing() || isDestroyed()) return;
        if (u != null) load(); else ask();
      });
    }).start();
  }

  void load() { web.loadUrl(sp.getString("url", "") + "/?app=1"); }

  void ask() {
    EditText e = new EditText(this);
    e.setText(sp.getString("url", "http://192.168.0.34:8080"));
    new AlertDialog.Builder(this)
        .setTitle("PC nao conectado")
        .setMessage("Abra o KRONOS MIX no PC, no mesmo Wi-Fi, e toque em Procurar.\n\nOu digite: http://IP-DO-PC:8080")
        .setView(e).setCancelable(false)
        .setNeutralButton("Procurar", (d, w) -> search())
        .setPositiveButton("Conectar", (d, w) -> {
          String u = e.getText().toString().trim().replaceAll("/+$", "");
          if (!u.startsWith("http")) u = "http://" + u;
          sp.edit().putString("url", u).apply();
          load();
        }).show();
  }

  class Bridge {
    @JavascriptInterface public void start() {
      Intent i = new Intent(MainActivity.this, MicService.class).putExtra("url", sp.getString("url", ""));
      if (Build.VERSION.SDK_INT >= 26) startForegroundService(i); else startService(i);
    }
    @JavascriptInterface public void stop() { stopService(new Intent(MainActivity.this, MicService.class)); }
    @JavascriptInterface public boolean on() { return MicService.running; }
    @JavascriptInterface public void setup() { runOnUiThread(MainActivity.this::ask); }
  }
}
