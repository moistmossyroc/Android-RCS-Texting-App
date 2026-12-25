package app.rcstest;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.format.DateUtils;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONObject;

public class MainActivity extends Activity implements Bridge.Watcher {
    private static final int BG = 0xFF121212, CARD = 0xFF1F1F1F, TEAL = 0xFF00897B, FG = 0xFFEEEEEE, DIM = 0xFF9E9E9E;
    private static final int SETUP = 0, CHATS = 1, CHAT = 2, LOG = 3;

    private int screen = SETUP;
    private LinearLayout body;
    private ScrollView scroll;
    private TextView status;
    private LinearLayout compose;
    private EditText input;
    private JSONArray convs;
    private JSONObject chat;
    private final ArrayList<JSONObject> msgs = new ArrayList<JSONObject>();
    private Bitmap qr;
    private String qrPage = "";
    private boolean visible;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        LinearLayout root = column();
        root.setBackgroundColor(BG);
        root.setFitsSystemWindows(true);

        LinearLayout tabs = row();
        tabs.addView(tab("Setup", SETUP), weight());
        tabs.addView(tab("Chats", CHATS), weight());
        tabs.addView(tab("Log", LOG), weight());
        root.addView(tabs);
        status = text("", 14, DIM);
        status.setPadding(dp(16), dp(4), dp(16), dp(8));
        root.addView(status);

        scroll = new ScrollView(this);
        body = column();
        body.setPadding(dp(16), dp(8), dp(16), dp(16));
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        compose = row();
        compose.setPadding(dp(12), dp(6), dp(12), dp(8));
        input = new EditText(this);
        input.setHint("Message");
        input.setTextColor(FG);
        input.setHintTextColor(DIM);
        input.setMaxLines(5);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        compose.addView(input, weight());
        compose.addView(button("Send", new View.OnClickListener() {
            @Override public void onClick(View v) { sendMessage(); }
        }));
        root.addView(compose);
        setContentView(root);
        if (Bridge.paired()) screen = CHATS;
    }

    @Override protected void onResume() {
        super.onResume();
        visible = true;
        Bridge.watch(this);
        Bridge.screen(true);
        Notes.openChat = screen == CHAT && chat != null ? chat.optString("id") : "";
        render();
    }

    @Override protected void onPause() {
        visible = false;
        Bridge.unwatch(this);
        Bridge.screen(false);
        Notes.openChat = "";
        super.onPause();
    }

    @Override public void onBackPressed() {
        if (screen == CHAT) go(CHATS); else super.onBackPressed();
    }

    private void go(int s) {
        screen = s;
        Notes.openChat = s == CHAT && chat != null ? chat.optString("id") : "";
        render();
    }

    @Override public void onBridge(String ev, JSONObject o) {
        if (!visible) return;
        if ("log".equals(ev)) {
            if (screen == LOG) render();
            return;
        }
        if ("state".equals(ev)) {
            if (!"pairing".equals(Bridge.state)) qr = null;
            if ("paired".equals(Bridge.state)) screen = CHATS;
        } else if ("qr".equals(ev)) {
            byte[] png = Base64.decode(o.optString("png"), Base64.DEFAULT);
            qr = BitmapFactory.decodeByteArray(png, 0, png.length);
            qrPage = o.optString("page");
        } else if ("convs".equals(ev)) {
            convs = o.optJSONArray("list");
            if (screen == CHAT && chat != null) load();
        } else if ("msgs".equals(ev)) {
            if (chat == null || !o.optString("conv").equals(chat.optString("id"))) return;
            msgs.clear();
            JSONArray a = o.optJSONArray("list");
            for (int i = 0; i < a.length(); i++) put(a.optJSONObject(i));
        } else if ("msg".equals(ev)) {
            if (chat == null || !o.optString("conv").equals(chat.optString("id"))) return;
            put(o);
        } else if ("sent".equals(ev)) {
            for (JSONObject m : msgs)
                if (o.optString("id").equals(m.optString("id")) && !o.optBoolean("ok")) set(m, "status", "FAILED");
            if (!o.optBoolean("ok")) toast("Not sent: " + o.optString("error"));
        } else {
            return;
        }
        if (screen != LOG) render();
    }

    /** Adds or updates a message, keeping the list in time order. */
    private void put(JSONObject m) {
        String id = m.optString("id"), tmp = m.optString("tmp");
        for (int i = msgs.size() - 1; i >= 0; i--) {
            String old = msgs.get(i).optString("id");
            if (old.equals(id) || (!tmp.isEmpty() && old.equals(tmp))) msgs.remove(i);
        }
        int at = msgs.size();
        while (at > 0 && msgs.get(at - 1).optLong("ts") > m.optLong("ts")) at--;
        msgs.add(at, m);
    }

    private void render() {
        String s = Bridge.state;
        String label = "connected".equals(s) ? "Connected to Google Messages"
                : "connecting".equals(s) ? "Connecting\u2026"
                : "pairing".equals(s) ? "Waiting for the QR scan"
                : "paired".equals(s) ? "Paired, connecting\u2026"
                : "unpaired".equals(s) ? "Not paired"
                : "retrying".equals(s) ? "Connection dropped, retrying"
                : "phone_silent".equals(s) ? "Google Messages isn't answering"
                : "error".equals(s) ? "Error" : Bridge.paired() ? "Idle" : "Not paired";
        status.setText(Bridge.error.isEmpty() ? label : label + ": " + Bridge.error);
        status.setTextColor("connected".equals(s) ? 0xFF4DB6AC : "error".equals(s) ? 0xFFEF9A9A : DIM);
        body.removeAllViews();
        compose.setVisibility(screen == CHAT ? View.VISIBLE : View.GONE);
        if (qr != null && screen == SETUP) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (screen == SETUP) renderSetup();
        else if (screen == CHATS) renderChats();
        else if (screen == CHAT) renderChat();
        else renderLog();
    }

    // --- setup

    private void renderSetup() {
        boolean notify = Build.VERSION.SDK_INT < 33
                || checkSelfPermission("android.permission.POST_NOTIFICATIONS") == PackageManager.PERMISSION_GRANTED;
        step("1. Show notifications", notify, "Allow", new View.OnClickListener() {
            @Override public void onClick(View v) {
                requestPermissions(new String[] {"android.permission.POST_NOTIFICATIONS"}, 1);
            }
        });
        String on = Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners");
        final boolean listen = on != null && on.contains(getPackageName() + "/");
        step("2. Notification access (the wake-up)", listen, "Open", new View.OnClickListener() {
            @Override public void onClick(View v) {
                open(new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"));
            }
        });
        if (!listen) {
            body.addView(text("If the switch is greyed out: open App info, tap \u22ee at the top right, "
                    + "choose Allow restricted settings, then try again.", 13, DIM));
            body.addView(button("App info", new View.OnClickListener() {
                @Override public void onClick(View v) {
                    open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, self()));
                }
            }));
        }
        boolean battery = ((PowerManager) getSystemService(Context.POWER_SERVICE))
                .isIgnoringBatteryOptimizations(getPackageName());
        step("3. Unrestricted battery", battery, "Allow", new View.OnClickListener() {
            @Override public void onClick(View v) {
                open(new Intent("android.settings.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS", self()));
            }
        });
        step("4. Pair with Google Messages", Bridge.paired(), "Pair", new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (listen) Bridge.pair();
                else toast("Do step 2 first, it keeps pairing alive while you scan");
            }
        });
        if (qr != null) {
            if (!qrPage.isEmpty()) {
                body.addView(text("On a computer or tablet on the same Wi-Fi, open:", 15, FG));
                TextView u = text(qrPage, 20, 0xFF80CBC4);
                u.setTextIsSelectable(true);
                u.setPadding(0, dp(6), 0, dp(6));
                body.addView(u);
                body.addView(text("Then on this phone open Google Messages, tap your profile picture, "
                        + "Device pairing, QR code scanner, and scan that screen. "
                        + "The code refreshes by itself. Come back here afterwards.", 14, DIM));
            } else {
                body.addView(text("No Wi-Fi found. Connect to Wi-Fi and tap Pair again to show the code "
                        + "on a second screen.", 14, 0xFFEF9A9A));
            }
            ImageView iv = new ImageView(this);
            iv.setImageBitmap(qr);
            iv.setAdjustViewBounds(true);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(260), dp(260));
            lp.gravity = Gravity.CENTER_HORIZONTAL;
            lp.topMargin = dp(12);
            body.addView(iv, lp);
        }
        if (Bridge.paired()) {
            body.addView(button("Unpair", new View.OnClickListener() {
                @Override public void onClick(View v) {
                    new AlertDialog.Builder(MainActivity.this).setMessage("Remove the pairing with Google Messages?")
                            .setNegativeButton("Cancel", null)
                            .setPositiveButton("Unpair", new DialogInterface.OnClickListener() {
                                @Override public void onClick(DialogInterface d, int w) {
                                    convs = null;
                                    Bridge.send(Bridge.cmd("unpair"));
                                }
                            }).show();
                }
            }));
        }
    }

    private void step(String name, boolean done, String action, View.OnClickListener click) {
        LinearLayout r = row();
        r.setPadding(0, dp(8), 0, dp(8));
        r.addView(text(name, 16, FG), weight());
        if (done) r.addView(text("Done", 15, 0xFF4DB6AC));
        else r.addView(button(action, click));
        body.addView(r);
    }

    private Uri self() { return Uri.parse("package:" + getPackageName()); }

    private void open(Intent i) {
        try { startActivity(i); } catch (Exception e) { toast("Couldn't open that settings page"); }
    }

    @Override public void onRequestPermissionsResult(int c, String[] p, int[] r) { render(); }

    // --- chats

    private void renderChats() {
        if (convs == null) {
            body.addView(text(Bridge.paired() ? "Loading chats\u2026" : "Pair on the Setup tab first.", 16, DIM));
            return;
        }
        for (int i = 0; i < convs.length(); i++) {
            final JSONObject c = convs.optJSONObject(i);
            LinearLayout r = column();
            r.setPadding(0, dp(10), 0, dp(10));
            LinearLayout top = row();
            TextView name = text(c.optString("name"), 17, FG);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            if (c.optBoolean("unread")) name.setTypeface(Typeface.DEFAULT_BOLD);
            top.addView(name, weight());
            top.addView(text(c.optBoolean("rcs") ? "RCS" : "SMS", 12, c.optBoolean("rcs") ? 0xFF4DB6AC : DIM));
            r.addView(top);
            TextView p = text(c.optString("preview"), 14, DIM);
            p.setSingleLine(true);
            p.setEllipsize(android.text.TextUtils.TruncateAt.END);
            r.addView(p);
            r.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    chat = c;
                    msgs.clear();
                    input.setText("");
                    go(CHAT);
                    load();
                }
            });
            body.addView(r);
        }
    }

    private void load() { Bridge.send(Bridge.cmd("msgs", "conv", chat.optString("id"))); }

    private void renderChat() {
        body.addView(text(chat.optString("name") + (chat.optBoolean("rcs") ? "  \u00b7  RCS" : "  \u00b7  SMS"), 18, FG));
        if (msgs.isEmpty()) body.addView(text("Loading messages\u2026", 15, DIM));
        for (JSONObject m : msgs) {
            boolean in = m.optBoolean("in"), sys = m.optBoolean("system");
            if (sys && m.optString("text").isEmpty()) continue;
            LinearLayout col = column();
            if (in && chat.optBoolean("group")) col.addView(text(m.optString("sender"), 12, DIM));
            TextView t = text(m.optString("text"), 16, FG);
            t.setTextIsSelectable(true);
            t.setPadding(dp(12), dp(8), dp(12), dp(8));
            t.setMaxWidth(dp(290));
            if (!sys) {
                GradientDrawable g = new GradientDrawable();
                g.setCornerRadius(dp(16));
                g.setColor(in ? CARD : TEAL);
                t.setBackground(g);
            }
            col.addView(t);
            String when = DateUtils.formatDateTime(this, m.optLong("ts"),
                    DateUtils.FORMAT_SHOW_TIME | DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_ABBREV_ALL);
            col.addView(text(when + (sys ? "" : " \u00b7 " + m.optString("kind").toUpperCase(java.util.Locale.US))
                    + (in || sys ? "" : " \u00b7 " + nice(m.optString("status"))), 11, DIM));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.gravity = sys ? Gravity.CENTER_HORIZONTAL : in ? Gravity.START : Gravity.END;
            lp.topMargin = dp(8);
            body.addView(col, lp);
        }
        bottom();
    }

    private static String nice(String s) {
        if (s.contains("DISPLAYED")) return "Read";
        if (s.contains("DELIVERED") && !s.contains("NOT_")) return "Delivered";
        if (s.contains("FAILED")) return "Failed";
        if (s.equals("OUTGOING_COMPLETE")) return "Sent";
        return "Sending";
    }

    private void sendMessage() {
        String t = input.getText().toString().trim();
        if (t.isEmpty() || chat == null) return;
        if (!"connected".equals(Bridge.state)) {
            toast("Not connected yet");
            Bridge.connect();
            return;
        }
        String id = "tmp_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        JSONObject m = new JSONObject();
        set(m, "id", id);
        set(m, "ts", System.currentTimeMillis());
        set(m, "text", t);
        set(m, "kind", chat.optBoolean("rcs") ? "rcs" : "sms");
        set(m, "status", "SENDING");
        put(m);
        input.setText("");
        Bridge.send(Bridge.cmd("send", "id", id, "conv", chat.optString("id"), "text", t));
        render();
    }

    private static void set(JSONObject o, String k, Object v) {
        try { o.put(k, v); } catch (org.json.JSONException e) { throw new IllegalArgumentException(e); }
    }

    // --- log

    private void renderLog() {
        body.addView(text("Timings and errors only, no message text, names or numbers.", 13, DIM));
        body.addView(button("Copy log", new View.OnClickListener() {
            @Override public void onClick(View v) {
                String head = Build.MODEL + ", Android " + Build.VERSION.RELEASE + ", listener "
                        + (Listener.running ? "on" : "off") + ", state " + Bridge.state + "\n";
                ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE))
                        .setPrimaryClip(ClipData.newPlainText("log", head + Bridge.logText()));
                toast("Copied");
            }
        }));
        TextView t = text(Bridge.logText(), 12, FG);
        t.setTypeface(Typeface.MONOSPACE);
        body.addView(t);
        bottom();
    }

    // --- view helpers

    private void bottom() {
        scroll.post(new Runnable() {
            @Override public void run() { scroll.scrollTo(0, body.getHeight()); }
        });
    }
    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }
    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }
    private LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
    }
    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }
    private Button button(String s, View.OnClickListener c) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setOnClickListener(c);
        return b;
    }
    private Button tab(String s, final int to) {
        return button(s, new View.OnClickListener() {
            @Override public void onClick(View v) { go(to); }
        });
    }
}
