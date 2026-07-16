package com.stieneee.autohotspot.daemon;

import android.net.LocalServerSocket;
import android.net.LocalSocket;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

public final class DaemonMain {
    private static final String SOCKET = "auto_hotspot_daemon";

    public static void main(String[] args) throws Exception {
        LocalServerSocket server = new LocalServerSocket(SOCKET); // abstract namespace
        while (true) {
            LocalSocket client = server.accept();
            try {
                handle(client);
            } catch (Exception ignored) {
            } finally {
                try { client.close(); } catch (Exception ignored) {}
            }
        }
    }

    private static void handle(LocalSocket client) throws Exception {
        BufferedReader in = new BufferedReader(
                new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
        OutputStream out = client.getOutputStream();
        String line = in.readLine();
        String response;
        if (line == null) {
            response = "ERR empty";
        } else if (line.startsWith("START\t")) {
            String[] p = line.split("\t", -1); // START ssid sec pass band
            response = start(p[1], p[2], p[3], p[4]);
        } else if (line.equals("STOP")) {
            response = exec(new String[]{"cmd", "wifi", "stop-softap"}).contains("failed")
                    ? "ERR stop" : "OK";
        } else if (line.equals("STATUS")) {
            String s = exec(new String[]{"cmd", "wifi", "is-softap-enabled"});
            response = s.toLowerCase().contains("enabled") && !s.toLowerCase().contains("disabled")
                    ? "ON" : "OFF";
        } else {
            response = "ERR unknown";
        }
        out.write((response + "\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    private static String start(String ssid, String sec, String pass, String band) throws Exception {
        String[] cmd;
        if ("open".equals(sec)) {
            cmd = new String[]{"cmd", "wifi", "start-softap", ssid, "open", "-b", band};
        } else {
            cmd = new String[]{"cmd", "wifi", "start-softap", ssid, "wpa2", pass, "-b", band};
        }
        String r = exec(cmd);
        return r.toLowerCase().contains("fail") ? "ERR " + r.trim() : "OK";
    }

    private static String exec(String[] cmd) throws Exception {
        Process p = Runtime.getRuntime().exec(cmd);
        p.waitFor();
        return readAll(p.getInputStream()) + readAll(p.getErrorStream());
    }

    private static String readAll(InputStream is) throws Exception {
        StringBuilder sb = new StringBuilder();
        BufferedReader r = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
        String l;
        while ((l = r.readLine()) != null) sb.append(l).append('\n');
        return sb.toString();
    }
}
