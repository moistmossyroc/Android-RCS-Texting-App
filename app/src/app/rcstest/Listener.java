package app.rcstest;

import android.app.Notification;
import android.os.Bundle;
import android.os.Parcelable;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

/** Android runs this for us and wakes it when Google Messages posts a notification. */
public class Listener extends NotificationListenerService {
    static final String GOOGLE = "com.google.android.apps.messaging";
    static boolean running;

    @Override public void onListenerConnected() {
        running = true;
        Bridge.log("notification listener ready");
    }

    // Not in the compile SDK as an override, but Android calls it by name on newer versions.
    public void onListenerDisconnected() {
        running = false;
        Bridge.log("notification listener disconnected");
    }

    @Override public void onNotificationPosted(StatusBarNotification sbn) {
        if (!GOOGLE.equals(sbn.getPackageName())) return;
        Notification n = sbn.getNotification();
        if (n == null || n.extras == null) return;
        if ((n.flags & (Notification.FLAG_GROUP_SUMMARY | Notification.FLAG_ONGOING_EVENT)) != 0) return;
        Bundle x = n.extras;
        CharSequence title = x.getCharSequence(Notification.EXTRA_TITLE);
        CharSequence text = x.getCharSequence(Notification.EXTRA_TEXT);
        boolean fromMe = false;
        long time = n.when;
        Parcelable[] list = x.getParcelableArray("android.messages");
        if (list != null && list.length > 0 && list[list.length - 1] instanceof Bundle) {
            Bundle last = (Bundle) list[list.length - 1];
            if (last.getCharSequence("text") != null) text = last.getCharSequence("text");
            time = last.getLong("time", time);
            fromMe = last.getCharSequence("sender") == null && last.get("sender_person") == null;
        } else if (!Notification.CATEGORY_MESSAGE.equals(n.category)) {
            return;
        }
        if (fromMe || text == null) return;
        long lag = System.currentTimeMillis() - sbn.getPostTime();
        if (!Notes.fromGoogle(title == null ? "New message" : title.toString(), text.toString(), time)) return;
        Bridge.log("WAKE-UP: Google Messages notification, seen after " + lag + " ms");
        Bridge.wakeUp();
    }
}
