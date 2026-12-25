package app.rcstest;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.lang.reflect.Constructor;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import org.json.JSONObject;

/** Shows this app's own message notifications and works out which path delivered first. */
final class Notes {
    private static final String CHANNEL = "messages";
    private static final int IMMUTABLE = 0x04000000; // PendingIntent.FLAG_IMMUTABLE
    private static final long GRACE_MS = 5000;
    private static Context ctx;
    private static NotificationManager nm;
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final HashSet<String> seen = new HashSet<String>();
    /** Text of recently notified messages, kept in memory only, to avoid showing one twice. */
    private static final LinkedHashMap<String, Long> recent = new LinkedHashMap<String, Long>();
    static String openChat = "";

    static void init(Context c) {
        ctx = c;
        nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        try { // NotificationChannel is newer than the SDK this is compiled against
            Class<?> cls = Class.forName("android.app.NotificationChannel");
            Object ch = cls.getConstructor(String.class, CharSequence.class, int.class)
                    .newInstance(CHANNEL, "Messages", 4);
            NotificationManager.class.getMethod("createNotificationChannel", cls).invoke(nm, ch);
        } catch (Exception e) {
            Bridge.log("notification channel failed: " + e);
        }
    }

    private static String norm(String s) { return s == null ? "" : s.trim(); }

    private static boolean shown(String text) {
        long now = SystemClock.elapsedRealtime();
        for (java.util.Iterator<Map.Entry<String, Long>> it = recent.entrySet().iterator(); it.hasNext();)
            if (now - it.next().getValue() > 120000) it.remove();
        return recent.containsKey(norm(text));
    }

    /** Google Messages posted a notification: show ours right away from its contents. */
    static boolean fromGoogle(String title, String text, long time) {
        if (!seen.add(title + "\n" + text + "\n" + time)) return false; // an update to one we have shown
        recent.put(norm(text), SystemClock.elapsedRealtime());
        show(title, text);
        return true;
    }

    /** The bridge delivered a message. If Google's notification doesn't show up shortly, notify ourselves. */
    static void fromBridge(final JSONObject o) {
        String id = o.optString("id");
        if (!seen.add(id)) return;
        final String text = o.optString("text");
        main.postDelayed(new Runnable() {
            @Override public void run() {
                if (shown(text)) return;
                Bridge.log("NOTE: Google Messages posted no notification for that message");
                if (o.optString("conv").equals(openChat)) return;
                recent.put(norm(text), SystemClock.elapsedRealtime());
                String name = o.optString("name");
                show(name.isEmpty() ? o.optString("sender") : name, text);
            }
        }, GRACE_MS);
    }

    static void show(String title, String text) {
        try {
            Constructor<Notification.Builder> k =
                    Notification.Builder.class.getConstructor(Context.class, String.class);
            Intent open = new Intent(ctx, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            Notification n = k.newInstance(ctx, CHANNEL)
                    .setSmallIcon(R.drawable.note).setColor(0xFF00897B)
                    .setContentTitle(title).setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setCategory(Notification.CATEGORY_MESSAGE).setAutoCancel(true)
                    .setContentIntent(PendingIntent.getActivity(ctx, 0, open,
                            PendingIntent.FLAG_UPDATE_CURRENT | IMMUTABLE))
                    .build();
            nm.notify(norm(title).hashCode(), n);
            Bridge.log("our notification posted");
        } catch (Exception e) {
            Bridge.log("our notification failed: " + e);
        }
    }

    private Notes() { }
}
