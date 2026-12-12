package com.stieneee.autohotspot.daemon;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

public final class DaemonMain {
    // Loopback TCP port the daemon listens on. SELinux permits untrusted_app -> loopback TCP
    // (unlike abstract unix sockets, where connectto is denied to our app on enforcing devices).
    // NOTE: must match DaemonLauncher.PORT in the app module (separate module, can't share a
    // constant; kept as a literal on both sides).
    private static final int PORT = 47837;

    // Hard cap on the request line: any app on the device can connect over loopback, so a
    // malicious client could otherwise stream bytes with no newline to exhaust memory. A real
    // request (<token>\tSTART\tssid\tpass\tband, or the tiny <token>\tSTATUS) is far under 8 KB.
    private static final int MAX_REQUEST_BYTES = 8192;

    // Shared secret the app must present on every request. TCP cannot read the peer UID
    // (SO_PEERCRED is unix-socket only), so a token replaces the old UID-based auth.
    private static String expectedToken = "";

    // Signals that the request line exceeded MAX_REQUEST_BYTES with no newline.
    private static final class RequestTooLongException extends Exception {}

    public static void main(String[] args) throws Exception {
        if (args != null && args.length >= 1 && args[0] != null) {
            expectedToken = args[0].trim();
        }

        // Build the slow system context before binding: the launcher waits for the socket to
        // answer, so a slow build is absorbed there, not inside the first request's timeout.
        systemContext();

        // Bind to 127.0.0.1 ONLY (never 0.0.0.0) so the daemon is unreachable off-device.
        // Loopback is independent of Wi-Fi, so this works with Wi-Fi off.
        ServerSocket server = new ServerSocket();
        server.setReuseAddress(true);
        server.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), PORT));
        // One short-lived thread per connection: the accept loop stays tight (accept -> spawn ->
        // loop) so a single slow/malicious client (connect and send nothing until soTimeout, or a
        // no-newline byte flood) can't block real requests. The worker body is fully wrapped so no
        // exception ever escapes the thread, and the socket is always closed in finally.
        while (true) {
            final Socket client = server.accept();
            Thread worker = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        handle(client);
                    } catch (Throwable ignored) {
                        // Never let an exception escape the worker thread.
                    } finally {
                        try { client.close(); } catch (Exception ignored) {}
                    }
                }
            });
            worker.setDaemon(true);
            worker.start();
        }
    }

    private static void handle(Socket client) throws Exception {
        client.setSoTimeout(8000);
        InputStream rawIn = client.getInputStream();
        OutputStream out = client.getOutputStream();
        String response;
        boolean exitAfterReply = false;
        try {
            // Request line: <token>\t<command>. The command may itself contain tabs
            // (e.g. START\tssid\t...), so split only on the FIRST tab. Read with a hard byte
            // cap so a no-newline flood can't grow memory.
            String line;
            try {
                line = readBoundedLine(rawIn, MAX_REQUEST_BYTES);
            } catch (RequestTooLongException tooLong) {
                writeLine(out, "ERR too long");
                return;
            }
            if (line == null) {
                writeLine(out, "ERR empty");
                return;
            }
            int i = line.indexOf('\t');
            if (i < 0) {
                writeLine(out, "ERR bad request");
                return;
            }
            String token = line.substring(0, i);
            String command = line.substring(i + 1);
            // Constant-time compare: any app can probe this over loopback, so a byte-by-byte
            // String.equals would leak the token via response timing. MessageDigest.isEqual is
            // constant-time on modern Android. Checked BEFORE any command dispatch.
            if (!java.security.MessageDigest.isEqual(
                    expectedToken.getBytes(StandardCharsets.UTF_8),
                    token.getBytes(StandardCharsets.UTF_8))) {
                writeLine(out, "ERR unauthorized");
                return;
            }

            if (command.startsWith("START\t")) {
                String[] p = command.split("\t", -1); // START ssid sec pass band
                if (p.length < 5) {
                    response = "ERR bad request";
                } else {
                    response = start(p[1], p[2], p[3], p[4]);
                }
            } else if (command.equals("START_SAVED")) {
                response = startSaved();
            } else if (command.equals("STOP_SAVED")) {
                response = stopSaved();
            } else if (command.equals("STOP")) {
                response = failed(exec(new String[]{"cmd", "wifi", "stop-softap"}))
                        ? "ERR stop" : "OK";
            } else if (command.equals("STATUS")) {
                response = savedStatus();
            } else if (command.equals("EXIT")) {
                // End of the app's session: reply first, then terminate (see below).
                response = "OK";
                exitAfterReply = true;
            } else {
                response = "ERR unknown";
            }
        } catch (Exception e) {
            String msg = e.getMessage();
            response = "ERR " + firstLine(msg == null ? e.getClass().getSimpleName() : msg);
        }
        writeLine(out, response);
        if (exitAfterReply) {
            try { client.close(); } catch (Exception ignored) {}
            System.exit(0);
        }
    }

    // Write exactly one '\n'-terminated reply and flush.
    private static void writeLine(OutputStream out, String response) throws java.io.IOException {
        out.write((response + "\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    // Read one '\n'-terminated line, capped at maxBytes. Returns the line (trailing \r/\n
    // stripped), or null on EOF before any byte was read (matches BufferedReader.readLine).
    // Throws RequestTooLongException if maxBytes is reached before a newline, so a client that
    // streams bytes without a newline can't grow our memory unbounded.
    private static String readBoundedLine(InputStream in, int maxBytes)
            throws java.io.IOException, RequestTooLongException {
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream(256);
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') {
                return decodeLine(buf);
            }
            if (buf.size() >= maxBytes) {
                throw new RequestTooLongException();
            }
            buf.write(c);
        }
        // EOF: null if nothing was read, otherwise the partial line collected so far.
        if (buf.size() == 0) {
            return null;
        }
        return decodeLine(buf);
    }

    private static String decodeLine(java.io.ByteArrayOutputStream buf) {
        byte[] b = buf.toByteArray();
        int len = b.length;
        if (len > 0 && b[len - 1] == '\r') {
            len--;
        }
        return new String(b, 0, len, StandardCharsets.UTF_8);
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

    // ----- Saved-config (Settings-configured) hotspot via TetheringManager reflection -----
    //
    // The daemon has NO app Context and the public android.jar does not expose
    // TetheringManager, so everything below is done reflectively against a synthesized
    // system Context (Shizuku-style). ANY failure => ERR_UNSUPPORTED, which is the signal
    // for the client to fall back to the `cmd wifi start-softap` path. We never throw out
    // of here; handle() always writes exactly one newline-terminated reply.

    private static final int TETHERING_WIFI = 0;

    // Cached synthesized system Context. Only a success is cached: a failed attempt
    // leaves this null ("not tried"), so the next request tries again instead of
    // answering ERR_UNSUPPORTED for the whole life of the process.
    private static Object systemContext;
    // Kept once systemMain() has succeeded, so a retry does not call systemMain() again.
    private static Object activityThread;

    private static synchronized Object systemContext() {
        if (systemContext != null) {
            return systemContext;
        }
        try {
            Class<?> looperCls = Class.forName("android.os.Looper");
            Object mainLooper = looperCls.getMethod("getMainLooper").invoke(null);
            if (mainLooper == null) {
                looperCls.getMethod("prepareMainLooper").invoke(null);
            }
            if (activityThread == null) {
                Class<?> atCls = Class.forName("android.app.ActivityThread");
                activityThread = atCls.getMethod("systemMain").invoke(null);
            }
            Object at = activityThread;
            Object ctx = at.getClass().getMethod("getSystemContext").invoke(at);
            applyShellIdentity(ctx);
            systemContext = ctx;
        } catch (Throwable t) {
            systemContext = null;
        }
        return systemContext;
    }

    // The synthesized system Context reports op-package "android" (uid 1000). Our process
    // runs as the shell uid (2000 = com.android.shell), which is the identity that actually
    // holds TETHER_PRIVILEGED. Unless we make the Context present that identity, TetheringManager
    // rejects startTethering with TETHER_ERROR_NO_CHANGE_TETHERING_PERMISSION (14). On Android 12+
    // the op-package is derived from the Context's AttributionSource, so we replace it with one
    // declaring (our uid, com.android.shell). Verified working on Pixel 7a / Android 16.
    // Best-effort + fully guarded: pre-12 devices lack AttributionSource, and there the
    // cmd-wifi fallback path applies instead.
    private static void applyShellIdentity(Object ctx) {
        int uid = android.os.Process.myUid();
        try {
            Class<?> b = Class.forName("android.content.AttributionSource$Builder");
            Object builder = b.getConstructor(int.class).newInstance(uid);
            b.getMethod("setPackageName", String.class).invoke(builder, "com.android.shell");
            Object attrSrc = b.getMethod("build").invoke(builder);
            java.lang.reflect.Field f = ctx.getClass().getDeclaredField("mAttributionSource");
            f.setAccessible(true);
            f.set(ctx, attrSrc);
        } catch (Throwable ignore) {
            // Pre-12 fallback: set the legacy op-package field directly.
            for (String field : new String[]{"mOpPackageName", "mBasePackageName"}) {
                try {
                    java.lang.reflect.Field f = ctx.getClass().getDeclaredField(field);
                    f.setAccessible(true);
                    f.set(ctx, "com.android.shell");
                } catch (Throwable ignore2) {
                    // leave as-is
                }
            }
        }
    }

    // Resolve the TetheringManager (Context.TETHERING_SERVICE == "tethering").
    private static Object tetheringManager(Object ctx) throws Exception {
        return ctx.getClass().getMethod("getSystemService", String.class).invoke(ctx, "tethering");
    }

    private static String startSaved() {
        try {
            Object ctx = systemContext();
            if (ctx == null) {
                return "ERR_UNSUPPORTED no system context";
            }
            Object tm = tetheringManager(ctx);
            if (tm == null) {
                return "ERR_UNSUPPORTED no tethering service";
            }

            // Build TetheringRequest via android.net.TetheringManager$TetheringRequest$Builder(int).
            Class<?> builderCls =
                    Class.forName("android.net.TetheringManager$TetheringRequest$Builder");
            Object builder = builderCls.getConstructor(int.class).newInstance(TETHERING_WIFI);
            Object request = builderCls.getMethod("build").invoke(builder);
            Class<?> requestCls = request.getClass(); // android.net.TetheringManager$TetheringRequest

            // StartTetheringCallback proxy -> latch + captured result.
            final Class<?> cbCls =
                    Class.forName("android.net.TetheringManager$StartTetheringCallback");
            final CountDownLatch latch = new CountDownLatch(1);
            final boolean[] started = {false};
            final int[] failCode = {Integer.MIN_VALUE};
            Object callback = Proxy.newProxyInstance(
                    cbCls.getClassLoader(),
                    new Class<?>[]{cbCls},
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] a) {
                            String name = method.getName();
                            if ("onTetheringStarted".equals(name)) {
                                started[0] = true;
                                latch.countDown();
                            } else if ("onTetheringFailed".equals(name)) {
                                if (a != null && a.length > 0 && a[0] instanceof Integer) {
                                    failCode[0] = (Integer) a[0];
                                }
                                latch.countDown();
                            } else if ("hashCode".equals(name)) {
                                return System.identityHashCode(proxy);
                            } else if ("equals".equals(name)) {
                                return proxy == (a == null ? null : a[0]);
                            } else if ("toString".equals(name)) {
                                return "StartTetheringCallbackProxy";
                            }
                            return null;
                        }
                    });

            // Direct executor: run the callback inline on the invoking thread.
            Executor executor = new Executor() {
                @Override
                public void execute(Runnable r) {
                    r.run();
                }
            };

            // startTethering(TetheringRequest, Executor, StartTetheringCallback).
            Method start = tm.getClass().getMethod(
                    "startTethering", requestCls, Executor.class, cbCls);
            start.invoke(tm, request, executor, callback);

            // A cold helper can take several seconds to start tethering. Keep this
            // below the client's START_TIMEOUT_MS (10 s) so the timeout reply is
            // delivered instead of the client giving up first.
            boolean signalled = latch.await(8000, TimeUnit.MILLISECONDS);
            if (!signalled) {
                return "ERR_UNSUPPORTED start timeout";
            }
            if (started[0]) {
                return "OK";
            }
            return "ERR_UNSUPPORTED start failed code " + failCode[0];
        } catch (Throwable t) {
            return "ERR_UNSUPPORTED " + firstLine(shortMsg(t));
        }
    }

    private static String stopSaved() {
        try {
            Object ctx = systemContext();
            if (ctx == null) {
                return "ERR_UNSUPPORTED no system context";
            }
            Object tm = tetheringManager(ctx);
            if (tm == null) {
                return "ERR_UNSUPPORTED no tethering service";
            }
            // stopTethering(int type).
            tm.getClass().getMethod("stopTethering", int.class).invoke(tm, TETHERING_WIFI);
            return "OK";
        } catch (Throwable t) {
            return "ERR_UNSUPPORTED " + firstLine(shortMsg(t));
        }
    }

    // Report hotspot state via TetheringManager.getTetheredIfaces() rather than
    // `cmd wifi is-softap-enabled`, which is denied to the shell uid on Android 16.
    // A Wi-Fi tether surfaces an iface like "wlan0"/"ap0"; USB/BT tethers use other
    // names, so we only report ON for a Wi-Fi iface. Reply ON | OFF | ERR_UNSUPPORTED.
    private static String savedStatus() {
        try {
            Object ctx = systemContext();
            if (ctx == null) {
                return "ERR_UNSUPPORTED no system context";
            }
            Object tm = tetheringManager(ctx);
            if (tm == null) {
                return "ERR_UNSUPPORTED no tethering service";
            }
            Object result = tm.getClass().getMethod("getTetheredIfaces").invoke(tm);
            if (result instanceof String[]) {
                for (String iface : (String[]) result) {
                    if (iface == null) {
                        continue;
                    }
                    String s = iface.toLowerCase();
                    if (s.startsWith("wlan") || s.startsWith("ap") || s.startsWith("softap")) {
                        return "ON";
                    }
                }
            }
            return "OFF";
        } catch (Throwable t) {
            return "ERR_UNSUPPORTED " + firstLine(shortMsg(t));
        }
    }

    // Compact one-line description of a Throwable, unwrapping reflection wrappers.
    private static String shortMsg(Throwable t) {
        Throwable c = t;
        if (c instanceof InvocationTargetException && c.getCause() != null) {
            c = c.getCause();
        }
        String m = c.getMessage();
        return c.getClass().getSimpleName() + (m == null ? "" : ": " + m);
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
