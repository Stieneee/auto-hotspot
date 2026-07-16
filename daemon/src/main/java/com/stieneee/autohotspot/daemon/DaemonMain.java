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
        String response;
        try {
            String line = in.readLine();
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
                response = failed(exec(new String[]{"cmd", "wifi", "stop-softap"}))
                        ? "ERR stop" : "OK";
            } else if (line.equals("STATUS")) {
                String s = exec(new String[]{"cmd", "wifi", "is-softap-enabled"});
                if (failed(s)) {
                    response = "ERR status";
                } else {
                    response = (s.toLowerCase().contains("enabled") && !s.toLowerCase().contains("disabled"))
                            ? "ON" : "OFF";
                }
            } else {
                response = "ERR unknown";
            }
        } catch (Exception e) {
            String msg = e.getMessage();
            response = "ERR " + firstLine(msg == null ? e.getClass().getSimpleName() : msg);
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
        if (ssid.startsWith("-") || pass.startsWith("-")) {
            return "ERR invalid field";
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
        return failed(r) ? "ERR " + firstLine(r.trim()) : "OK";
    }

    // A command's output is treated as failure if it contains "fail" (covers "fail",
    // "failed", and the timeout marker "fail: timeout"). Case-insensitive.
    private static boolean failed(String out) {
        return out.toLowerCase().contains("fail");
    }

    // Collapse a possibly multi-line string to a single line so ERR replies are one line.
    private static String firstLine(String s) {
        if (s == null) {
            return "";
        }
        return s.replace('\r', ' ').replace('\n', ' ').trim();
    }

    private static String exec(String[] cmd) {
        Process p;
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true); // merge stderr into stdout to avoid pipe-buffer deadlock
            p = pb.start();
        } catch (Exception e) {
            return "fail: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }

        // Drain the merged output on a separate thread so the child can never block us on a
        // full pipe buffer, and so a wedged child that never closes stdout cannot pin us.
        final InputStream is = p.getInputStream();
        final StringBuilder buf = new StringBuilder();
        Thread reader = new Thread(new Runnable() {
            @Override
            public void run() {
                BufferedReader r = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
                try {
                    String l;
                    while ((l = r.readLine()) != null) {
                        synchronized (buf) {
                            buf.append(l).append('\n');
                        }
                    }
                } catch (Exception ignored) {
                    // Stream closed (e.g. destroyForcibly) or read error: stop draining.
                }
            }
        });
        reader.start();

        try {
            boolean done = p.waitFor(10, TimeUnit.SECONDS);
            if (!done) {
                p.destroyForcibly(); // closes child streams so the reader hits EOF
                reader.join(2000);
                synchronized (buf) {
                    return buf.toString() + "\nfail: timeout";
                }
            }
            reader.join(2000); // let the reader finish collecting the tail of output
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            p.destroyForcibly();
            return firstLine(buf.toString()) + " fail: interrupted";
        }
        synchronized (buf) {
            return buf.toString();
        }
    }
}
