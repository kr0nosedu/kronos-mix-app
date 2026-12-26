package com.kronos.mix;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

// Acha o PC sozinho: testa o ultimo endereco, o cabo USB e depois a rede Wi-Fi inteira.
class Finder {
  static boolean ok(String url, int ms) {
    HttpURLConnection c = null;
    try {
      c = (HttpURLConnection) new URL(url + "/info").openConnection();
      c.setConnectTimeout(ms); c.setReadTimeout(ms); c.setInstanceFollowRedirects(false);
      if (c.getResponseCode() != 200) return false;
      byte[] b = new byte[1024];
      try (InputStream in = c.getInputStream()) {
        int n = in.read(b);
        return n > 0 && new String(b, 0, n, "UTF-8").contains("\"httpPort\"");
      }
    } catch (Exception e) { return false; }
    finally { if (c != null) c.disconnect(); }
  }

  // Bloqueia: chamar fora da thread principal. Devolve null se nao achar.
  static String find(String saved) {
    if (saved != null && saved.startsWith("http://") && ok(saved, 1500)) return saved;
    if (ok("http://localhost:8080", 500)) return "http://localhost:8080";
    List<Callable<String>> jobs = new ArrayList<>();
    try {
      for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
        String name = ni.getName();
        if (!ni.isUp() || ni.isLoopback() || name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("tun")) continue;
        for (InetAddress a : Collections.list(ni.getInetAddresses())) {
          if (!(a instanceof Inet4Address) || !a.isSiteLocalAddress()) continue;
          String ip = a.getHostAddress(), net = ip.substring(0, ip.lastIndexOf('.') + 1);
          for (int i = 1; i < 255; i++) {
            String url = "http://" + net + i + ":8080";
            if (!(net + i).equals(ip)) jobs.add(() -> { if (ok(url, 1200)) return url; throw new Exception(); });
          }
        }
      }
    } catch (Exception e) { return null; }
    if (jobs.isEmpty()) return null;
    ExecutorService ex = Executors.newFixedThreadPool(64);
    try { return ex.invokeAny(jobs, 12, TimeUnit.SECONDS); }
    catch (Exception e) { return null; }
    finally { ex.shutdownNow(); }
  }
}
