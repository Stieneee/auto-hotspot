package com.stieneee.autohotspot.daemon;

import android.net.Credentials;
import android.net.LocalServerSocket;
import android.net.LocalSocket;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

public final class DaemonMain {
    private static final String SOCKET = "auto_hotspot_daemon";

    // UID of the owning app allowed to talk to us. -1 means unrestricted (backward-compatible).
    private static int allowedUid = -1;

    public static void main(String[] args) throws Exception {
        if (args != null && args.length >= 1) {
            try {
                allowedUid = Integer.parseInt(args[0].trim());
            } catch (NumberFormatException e) {
                allowedUid = -1;
            }
        }

        LocalServerSocket server = new LocalServerSocket(SOCKET); // abstract namespace
        while (true) {
            LocalSocket client = server.accept();
            try {
                if (allowedUid >= 0 && !isAuthorized(client)) {
                    OutputStream out = client.getOutputStream();
                    out.write(("ERR unauthorized\n").getBytes(StandardCharsets.UTF_8));
                    out.flush();
                } else {
                    handle(client);
                }
            } catch (Exception ignored) {
            } finally {
                try { client.close(); } catch (Exception ignored) {}
            }
        }
    }

    private static boolean isAuthorized(LocalSocket client) {
        try {
            Credentials creds = client.getPeerCredentials();
            return creds != null && creds.getUid() == allowedUid;
        } catch (Exception e) {
            return false;
        }
    }

    private static void handle(LocalSocket client) throws Exception {
        BufferedReader in = new BufferedReader(
                new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
        OutputStream out = client.getOutputStream();
        String line = in.readLine();
        String response;
        try {
            if (line == null) {
                response = "ERR empty";
            } else if (line.startsWith("START\t")) {
                String[] p = line.split("\t", -1); // START ssid sec pass band
                if (p.length < 5) {
                    response = "ERR bad request";
                } else {
                    response = start(p[1], p[2], p[3], p[4]);
                }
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
        } catch (Exception e) {
            String msg = e.getMessage();
            response = "ERR " + (msg == null ? e.getClass().getSimpleName() : msg);
        }
        out.write((response + "\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    private static String start(String ssid, String sec, String pass, String band) throws Exception {
        // Validate fields before they reach `cmd wifi` (no shell, but still guard framing/flags).
        if (ssid.indexOf('\t') >= 0 || ssid.indexOf('\n') >= 0
                || pass.indexOf('\t') >= 0 || pass.indexOf('\n') >= 0) {
            return "ERR invalid field";
        }
        if (ssid.startsWith("-")) {
            return "ERR invalid ssid";
        }
        if (!"2".equals(band) && !"5".equals(band) && !"6".equals(band) && !"any".equals(band)) {
            return "ERR invalid band";
        }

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
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true); // merge stderr into stdout to avoid pipe-buffer deadlock
        Process p = pb.start();
        // Read the merged stream fully in the current thread.
        String output = readAll(p.getInputStream());
        if (!p.waitFor(10, TimeUnit.SECONDS)) {
            p.destroyForcibly();
            return output + "\nfail: timeout";
        }
        return output;
    }

    private static String readAll(InputStream is) throws Exception {
        StringBuilder sb = new StringBuilder();
        BufferedReader r = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
        String l;
        while ((l = r.readLine()) != null) sb.append(l).append('\n');
        return sb.toString();
    }
}
