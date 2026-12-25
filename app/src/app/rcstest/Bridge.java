package app.rcstest;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/** Runs the Go bridge as a child process and passes JSON lines both ways. Main thread only unless noted. */
final class Bridge {
    interface Watcher { void onBridge(String ev, JSONObject o); }

    private static final long IDLE_MS = 90000;
    private static Context ctx;
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final ExecutorService io = Executors.newCachedThreadPool();
    private static final ExecutorService writer = Executors.newSingleThreadExecutor();
    private static final CopyOnWriteArrayList<Watcher> watchers = new CopyOnWriteArrayList<Watcher>();
    private static final ArrayDeque<String> log = new ArrayDeque<String>();
    private static Process proc;
    private static PowerManager.WakeLock wake;
    private static boolean screenOpen;
    private static boolean pairing;
    private static long wokenAt;
    static String state = "idle";
    static String error = "";

    private static final Runnable sleep = new Runnable() {
        @Override public void run() {
            if (pairing) {
                main.postDelayed(this, IDLE_MS);
            } else if (!screenOpen) {
                log("closing bridge after idle");
                stop();
            }
        }
    };

    static void init(Context c) {
        ctx = c;
        wake = ((PowerManager) c.getSystemService(Context.POWER_SERVICE))
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "rcstest:sync");
        wake.setReferenceCounted(false);
    }

    static void watch(Watcher w) { watchers.add(w); }
    static void unwatch(Watcher w) { watchers.remove(w); }

    static boolean paired() { return new File(ctx.getFilesDir(), "session.json").exists(); }

    /** Message text and names must never be logged: the log is meant to be shared. */
    static void log(final String s) {
        final String line = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(new Date()) + "  " + s;
        main.post(new Runnable() {
            @Override public void run() {
                log.addLast(line);
                while (log.size() > 400) log.removeFirst();
                tell("log", null);
            }
        });
    }

    static String logText() {
        StringBuilder sb = new StringBuilder();
        for (String l : log) sb.append(l).append('\n');
        return sb.toString();
    }

    private static void tell(String ev, JSONObject o) {
        for (Watcher w : watchers) w.onBridge(ev, o);
    }

    static void screen(boolean open) {
        screenOpen = open;
        main.removeCallbacks(sleep);
        if (open) {
            if (paired()) connect();
        } else {
            main.postDelayed(sleep, IDLE_MS);
        }
    }

    /** Called when Google Messages posts a notification while we may be asleep. */
    static void wakeUp() {
        if (!paired()) return;
        wake.acquire(60000);
        wokenAt = SystemClock.elapsedRealtime();
        connect();
        main.removeCallbacks(sleep);
        if (!screenOpen) main.postDelayed(sleep, IDLE_MS);
    }

    static void connect() { send(cmd("connect", "sync", true)); }

    static void pair() {
        pairing = true;
        wake.acquire(330000);
        send(cmd("pair", "lan_ip", wifiAddress()));
    }

    static void stop() {
        Process p = proc;
        proc = null;
        pairing = false;
        if (p != null) p.destroy();
        state = "idle";
        error = "";
        tell("state", null);
    }

    static JSONObject cmd(String op, Object... kv) {
        JSONObject o = new JSONObject();
        try {
            o.put("op", op);
            for (int i = 0; i < kv.length; i += 2) o.put((String) kv[i], kv[i + 1]);
        } catch (Exception e) {
            throw new IllegalArgumentException(e);
        }
        return o;
    }

    static void send(JSONObject o) {
        if (proc == null && !start()) return;
        write(proc, o);
    }

    private static void write(final Process p, final JSONObject o) { // any thread
        writer.execute(new Runnable() {
            @Override public void run() {
                try {
                    OutputStream out = p.getOutputStream();
                    out.write((o.toString() + "\n").getBytes("UTF-8"));
                    out.flush();
                } catch (Exception e) {
                    log("bridge write failed: " + e.getMessage());
                }
            }
        });
    }

    private static boolean start() {
        try {
            String exe = ctx.getApplicationInfo().nativeLibraryDir + "/libbridge.so";
            ProcessBuilder pb = new ProcessBuilder(exe, ctx.getFilesDir().getAbsolutePath());
            pb.environment().put("SSL_CERT_DIR",
                    "/apex/com.android.conscrypt/cacerts:/system/etc/security/cacerts");
            pb.environment().put("TMPDIR", ctx.getCacheDir().getAbsolutePath());
            final Process p = pb.start();
            proc = p;
            log("bridge started");
            io.execute(new Runnable() { @Override public void run() { readEvents(p); } });
            io.execute(new Runnable() { @Override public void run() { readErrors(p); } });
            return true;
        } catch (Exception e) {
            state = "error";
            error = "Bridge would not start: " + e.getMessage();
            log(error);
            tell("state", null);
            return false;
        }
    }

    private static void readEvents(final Process p) {
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
            String line;
            while ((line = r.readLine()) != null) {
                final JSONObject o = new JSONObject(line);
                if ("dns".equals(o.optString("ev"))) {
                    lookup(p, o);
                    continue;
                }
                main.post(new Runnable() {
                    @Override public void run() { if (p == proc) onEvent(o); }
                });
            }
        } catch (Exception e) {
            if (p == proc) log("bridge read ended: " + e.getMessage());
        }
        int code = -1;
        try { code = p.waitFor(); } catch (InterruptedException ignored) { }
        final int exit = code;
        main.post(new Runnable() {
            @Override public void run() {
                if (p != proc) return;
                proc = null;
                pairing = false;
                state = "error";
                error = "Bridge stopped (code " + exit + ")";
                log(error);
                tell("state", null);
            }
        });
    }

    private static void readErrors(Process p) {
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getErrorStream(), "UTF-8"));
            String line;
            int n = 0;
            while ((line = r.readLine()) != null) if (n++ < 40) log("! " + line);
        } catch (Exception ignored) { }
    }

    private static void lookup(final Process p, final JSONObject o) {
        io.execute(new Runnable() {
            @Override public void run() {
                JSONArray ips = new JSONArray();
                try {
                    for (InetAddress a : InetAddress.getAllByName(o.optString("host"))) ips.put(a.getHostAddress());
                } catch (Exception e) {
                    log("DNS failed for " + o.optString("host"));
                }
                write(p, cmd("dns", "id", o.optString("id"), "ips", ips));
            }
        });
    }

    private static void onEvent(JSONObject o) {
        String ev = o.optString("ev");
        if ("log".equals(ev)) {
            log(o.optString("msg"));
            return;
        }
        if ("state".equals(ev)) {
            state = o.optString("state");
            error = o.optString("error");
            log("state: " + state + (error.isEmpty() ? "" : " (" + error + ")"));
            if (!"pairing".equals(state)) pairing = false;
        } else if ("convs".equals(ev)) {
            log("synced " + o.optJSONArray("list").length() + " chats" + sinceWake());
            wokenAt = 0;
            if (wake.isHeld()) wake.release();
        } else if ("msg".equals(ev)) {
            boolean incoming = o.optBoolean("in");
            log((incoming ? "INCOMING " : "message update ") + o.optString("kind") + " via bridge"
                    + (o.optBoolean("old") ? " (older)" : "") + sinceWake() + ", " + o.optString("status"));
            if (incoming && !o.optBoolean("old")) Notes.fromBridge(o);
        } else if ("sent".equals(ev)) {
            log(o.optBoolean("ok") ? "send accepted by Google Messages" : "send FAILED: " + o.optString("error"));
        }
        tell(ev, o);
    }

    private static String sinceWake() {
        return wokenAt == 0 ? "" : " " + (SystemClock.elapsedRealtime() - wokenAt) + " ms after wake-up";
    }

    /** Wi-Fi IPv4 address, or "" when there is no Wi-Fi. */
    @SuppressWarnings("deprecation")
    static String wifiAddress() {
        ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            LinkProperties lp = cm.getLinkProperties(n);
            if (caps == null || lp == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue;
            for (LinkAddress a : lp.getLinkAddresses())
                if (a.getAddress() instanceof Inet4Address) return a.getAddress().getHostAddress();
        }
        return "";
    }

    private Bridge() { }
}
