package club.daishenghui.linefacet;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.Iterator;
import java.util.List;

/**
 * The settings every device of this extension shares, kept on the Linefacet server (docs/server/设置同步.md):
 * the SIP engine (app/datasync.py) talks to sip:settings@server; this class turns the app's preferences into the
 * server's names and back. Each name carries the time the user changed it; the later change wins.
 *
 * Names: the common ones (language, key_tone, message_tone, hold_music) and, for what only LineFacet has,
 * "linefacet.*" (the same on the desktop app). Not synced: passwords, servers, devices, the voicemail connection.
 */
final class SettingsSync implements SharedPreferences.OnSharedPreferenceChangeListener {
    private static final List<String> KEYS = Arrays.asList("tone_ring", "tone_sms", "tone_wait", "piano_keys", "record", "lang", "enter_sends",
            Blocker.ON, Blocker.CALLS, Blocker.SMS, Blocker.HIDDEN, Blocker.STRANGERS, Blocker.NUMBERS, Blocker.WORDS);
    private static SettingsSync instance;
    private final Context app;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private static volatile boolean applying;

    private SettingsSync(Context c) { app = c.getApplicationContext(); }

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("linefacet", Context.MODE_PRIVATE); }

    static SettingsSync get(Context c) {
        if (instance == null) { instance = new SettingsSync(c); prefs(c).registerOnSharedPreferenceChangeListener(instance); }
        return instance;
    }

    @Override public void onSharedPreferenceChanged(SharedPreferences p, String key) {
        if (applying || key == null || !KEYS.contains(key)) return;
        ui.removeCallbacks(pushSoon); ui.postDelayed(pushSoon, 1000);   // a run of changes goes once
    }
    private final Runnable pushSoon = this::push;

    private static boolean builtin(String id) { return id.equals("silent") || id.matches("builtin:[0-9]{1,3}"); }

    /** The synced settings as the server names them. */
    static JSONObject items(Context c) throws JSONException {
        SharedPreferences p = prefs(c);
        JSONObject o = new JSONObject();
        String lang = p.getString("lang", "auto");
        o.put("language", lang.equals("simp") ? "zh-CN" : lang.equals("trad") ? "zh-TW" : lang.equals("en") ? "en-US" : JSONObject.NULL);
        o.put("key_tone", p.getBoolean("piano_keys", true));
        String ring = p.getString("tone_ring", "builtin:0"), sms = p.getString("tone_sms", "builtin:0"), wait = p.getString("tone_wait", "builtin:0");
        o.put("message_tone", !sms.equals("silent"));
        o.put("hold_music", !wait.equals("silent"));
        // a sound imported on this phone exists only here: not sent
        if (builtin(ring)) o.put("linefacet.ringtone", ring);
        if (builtin(sms) && !sms.equals("silent")) o.put("linefacet.message_ringtone", sms);
        if (builtin(wait) && !wait.equals("silent")) o.put("linefacet.wait_tone", wait);
        o.put("linefacet.auto_record", p.getBoolean("record", false));
        o.put("linefacet.enter_sends", p.getBoolean("enter_sends", false));
        JSONObject b = new JSONObject();
        for (String k : new String[]{Blocker.ON, Blocker.CALLS, Blocker.SMS, Blocker.HIDDEN, Blocker.STRANGERS}) b.put(k.substring(6), Blocker.is(c, k));
        b.put("numbers", new JSONArray(Blocker.list(c, Blocker.NUMBERS))).put("words", new JSONArray(Blocker.list(c, Blocker.WORDS)));
        o.put("linefacet.blocking", b);
        return o;
    }

    private static String text(Object v) { return v == null || v == JSONObject.NULL ? "null" : v.toString(); }

    /** Every setting with the time the user last changed it (0: never here) to the SIP engine, which sends what changed. */
    void push() {
        try {
            SharedPreferences p = prefs(app);
            JSONObject now = items(app), last = new JSONObject(p.getString("sync_values", "{}")), times = new JSONObject(p.getString("sync_times", "{}"));
            long t = System.currentTimeMillis() / 1000;
            JSONObject out = new JSONObject();
            for (Iterator<String> it = now.keys(); it.hasNext(); ) {
                String k = it.next();
                if (last.has(k) && !text(last.opt(k)).equals(text(now.opt(k)))) times.put(k, t);
                out.put(k, new JSONObject().put("value", now.opt(k)).put("time", times.optLong(k, 0)));
            }
            p.edit().putString("sync_values", now.toString()).putString("sync_times", times.toString()).apply();
            PhoneService s = PhoneService.instance;
            if (s != null) s.command("settings_local", new JSONArray().put(out.toString()).put(Contacts.account(app)));
        } catch (JSONException e) { AppLog.w("设置同步失败", e); }
    }

    /** Settings another device changed (name → value; null = removed). Applying them sends nothing back. */
    void apply(JSONObject items) {
        SharedPreferences p = prefs(app);
        SharedPreferences.Editor e = p.edit();
        Object v;
        if ((v = items.opt("language")) instanceof String) {
            String l = (String) v; String to = l.equals("zh-CN") ? "simp" : l.equals("zh-TW") ? "trad" : l.equals("en-US") ? "en" : null;
            if (to != null) e.putString("lang", to);
        }
        if ((v = items.opt("key_tone")) instanceof Boolean) e.putBoolean("piano_keys", (Boolean) v);
        if ((v = items.opt("linefacet.ringtone")) instanceof String && builtin((String) v)) e.putString("tone_ring", (String) v);
        tone(e, p, items, "message_tone", "linefacet.message_ringtone", "tone_sms");
        tone(e, p, items, "hold_music", "linefacet.wait_tone", "tone_wait");
        if ((v = items.opt("linefacet.auto_record")) instanceof Boolean) e.putBoolean("record", (Boolean) v);
        if ((v = items.opt("linefacet.enter_sends")) instanceof Boolean) e.putBoolean("enter_sends", (Boolean) v);
        JSONObject b = items.optJSONObject("linefacet.blocking");
        if (b != null) {
            for (String k : new String[]{Blocker.ON, Blocker.CALLS, Blocker.SMS, Blocker.HIDDEN, Blocker.STRANGERS})
                if (b.opt(k.substring(6)) instanceof Boolean) e.putBoolean(k, b.optBoolean(k.substring(6)));
            JSONArray n = b.optJSONArray("numbers"), w = b.optJSONArray("words");
            if (n != null) e.putString(Blocker.NUMBERS, n.toString());
            if (w != null) e.putString(Blocker.WORDS, w.toString());
        }
        applying = true;
        try { e.commit(); } finally { applying = false; }
        try { p.edit().putString("sync_values", items(app).toString()).apply(); } catch (JSONException ignored) {}
        Blocker.send(app);
        Lang.init(app);
        AppLog.i("已同步其他设备的设置");
    }

    /** on/off (message_tone, hold_music) and which sound (linefacet.*), into one preference. */
    private static void tone(SharedPreferences.Editor e, SharedPreferences p, JSONObject items, String on, String sound, String key) {
        Object o = items.opt(on), s = items.opt(sound);
        if (Boolean.FALSE.equals(o)) { e.putString(key, "silent"); return; }
        if (s instanceof String && builtin((String) s) && !s.equals("silent")) e.putString(key, (String) s);
        else if (Boolean.TRUE.equals(o) && p.getString(key, "builtin:0").equals("silent")) e.putString(key, "builtin:0");
    }

    /** Another extension signs in here: its own settings win, nothing of the last one's changes is carried over. */
    static void forget(Context c) { prefs(c).edit().remove("sync_times").remove("sync_values").apply(); }
}
