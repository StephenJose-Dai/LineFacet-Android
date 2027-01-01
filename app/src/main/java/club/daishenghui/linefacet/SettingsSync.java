package club.daishenghui.linefacet;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

/**
 * The settings every device of this extension shares (phone, desktop…), kept on the Linefacet server:
 * GET/PUT {file service}/v1/settings with the SIP account's Digest credentials, see docs/server/设置同步.md.
 * The newer change wins as a whole; the server tells the other devices with a MESSAGE
 * application/vnd.linefacet.settings+json, and REGISTER 200 carries X-LineFacet-Settings: version=N.
 * Synced: ringtone, message tone, waiting tone, key tones, auto-record, language, blocking rules and the
 * voicemail connection (not its token), and whether Enter sends a message. Sounds imported on one phone stay on that phone.
 */
final class SettingsSync implements SharedPreferences.OnSharedPreferenceChangeListener {
    private static final List<String> KEYS = Arrays.asList("tone_ring", "tone_sms", "tone_wait", "piano_keys", "record", "lang", "enter_sends",
            Blocker.ON, Blocker.CALLS, Blocker.SMS, Blocker.HIDDEN, Blocker.STRANGERS, Blocker.NUMBERS, Blocker.WORDS,
            "vm_scheme", "vm_host", "vm_port", "vm_realtime", "vm_rt_port");
    private static SettingsSync instance;
    private final Context app;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile boolean applying, running;
    private int seenVersion = -1;

    private SettingsSync(Context c) { app = c.getApplicationContext(); }

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("linefacet", Context.MODE_PRIVATE); }

    /** Once, from the main screen. */
    static SettingsSync get(Context c) {
        if (instance == null) { instance = new SettingsSync(c); prefs(c).registerOnSharedPreferenceChangeListener(instance); }
        return instance;
    }

    @Override public void onSharedPreferenceChanged(SharedPreferences p, String key) {
        if (applying || key == null || !KEYS.contains(key)) return;
        p.edit().putLong("settings_changed_at", System.currentTimeMillis()).apply();
        ui.removeCallbacks(pushSoon); ui.postDelayed(pushSoon, 2000);
    }

    private FileSms client;
    private final Runnable pushSoon = () -> run(client);

    /** Called with every snapshot: syncs after signing in and whenever the server reports another version. */
    void watch(FileSms c, int serverVersion) {
        if (c == null) return;
        client = c;
        if (serverVersion != seenVersion) { seenVersion = serverVersion; run(c); }
    }

    private JSONObject local() throws JSONException {
        SharedPreferences p = prefs(app);
        JSONObject vm = new JSONObject().put("scheme", p.getString("vm_scheme", "http")).put("host", p.getString("vm_host", ""))
                .put("port", p.getString("vm_port", "8766")).put("realtime", p.getString("vm_realtime", "ws")).put("realtime_port", p.getString("vm_rt_port", ""));
        JSONObject b = new JSONObject();
        for (String k : new String[]{Blocker.ON, Blocker.CALLS, Blocker.SMS, Blocker.HIDDEN, Blocker.STRANGERS}) b.put(k.substring(6), Blocker.is(app, k));
        b.put("numbers", new JSONArray(Blocker.list(app, Blocker.NUMBERS))).put("words", new JSONArray(Blocker.list(app, Blocker.WORDS)));
        return new JSONObject().put("ringtone", p.getString("tone_ring", "builtin:0")).put("sms_tone", p.getString("tone_sms", "builtin:0"))
                .put("wait_tone", p.getString("tone_wait", "builtin:0")).put("key_tones", p.getBoolean("piano_keys", true))
                .put("auto_record", p.getBoolean("record", false)).put("language", p.getString("lang", "auto")).put("enter_sends", p.getBoolean("enter_sends", false)).put("blocking", b).put("voicemail", vm);
    }

    private static boolean builtin(String id) { return id.equals("silent") || id.matches("builtin:[0-9]{1,3}"); }

    private void apply(JSONObject s) {
        SharedPreferences.Editor e = prefs(app).edit();
        for (String[] k : new String[][]{{"ringtone", "tone_ring"}, {"sms_tone", "tone_sms"}, {"wait_tone", "tone_wait"}}) {
            String v = s.optString(k[0], ""); if (builtin(v)) e.putString(k[1], v);   // a sound only another device has is skipped
        }
        if (s.has("key_tones")) e.putBoolean("piano_keys", s.optBoolean("key_tones", true));
        if (s.has("auto_record")) e.putBoolean("record", s.optBoolean("auto_record", false));
        if (s.has("enter_sends")) e.putBoolean("enter_sends", s.optBoolean("enter_sends", false));
        String lang = s.optString("language", ""); if (Arrays.asList("auto", "simp", "trad", "en").contains(lang)) e.putString("lang", lang);
        JSONObject b = s.optJSONObject("blocking");
        if (b != null) {
            for (String k : new String[]{Blocker.ON, Blocker.CALLS, Blocker.SMS, Blocker.HIDDEN, Blocker.STRANGERS}) if (b.has(k.substring(6))) e.putBoolean(k, b.optBoolean(k.substring(6)));
            JSONArray n = b.optJSONArray("numbers"), w = b.optJSONArray("words");
            if (n != null) e.putString(Blocker.NUMBERS, n.toString()); if (w != null) e.putString(Blocker.WORDS, w.toString());
        }
        JSONObject vm = s.optJSONObject("voicemail");
        if (vm != null) for (String[] k : new String[][]{{"scheme", "vm_scheme"}, {"host", "vm_host"}, {"port", "vm_port"}, {"realtime", "vm_realtime"}, {"realtime_port", "vm_rt_port"}}) if (vm.has(k[0])) e.putString(k[1], vm.optString(k[0]));
        applying = true;
        try { e.commit(); } finally { applying = false; }
        Blocker.send(app);
        AppLog.i("已同步其他设备的设置");
    }

    /** One round off the main thread: fetch, compare, take or send. */
    private void run(FileSms c) {
        if (c == null || running) return;
        running = true;
        new Thread(() -> {
            try {
                SharedPreferences p = prefs(app);
                long changed = p.getLong("settings_changed_at", 0); int version = p.getInt("settings_version", 0);
                FileSms.Resp r = c.json("GET", "/v1/settings", null);
                if (r.code == 405 || r.code == 501) return;   // server without settings sync
                int serverVersion = 0; long serverAt = 0; JSONObject settings = null;
                if (r.code == 200) {
                    JSONObject o = new JSONObject(new String(r.body, StandardCharsets.UTF_8));
                    serverVersion = o.optInt("version", 0); serverAt = o.optLong("updated_at", 0); settings = o.optJSONObject("settings");
                } else if (r.code != 404) return;
                if (settings != null && serverAt > changed && serverVersion != version) {
                    final JSONObject s = settings; final int v = serverVersion; final long at = serverAt;
                    ui.post(() -> { apply(s); prefs(app).edit().putInt("settings_version", v).putLong("settings_changed_at", at).apply(); });
                    return;
                }
                if (changed == 0 || (serverVersion == version && serverAt >= changed)) return;
                JSONObject doc = new JSONObject().put("schema", 1).put("base_version", serverVersion).put("updated_at", changed)
                        .put("device", DeviceReport.id(app)).put("platform", "android").put("settings", local());
                FileSms.Resp w = c.json("PUT", "/v1/settings", doc.toString().getBytes(StandardCharsets.UTF_8));
                if (w.code == 200 || w.code == 201) {
                    int v = new JSONObject(new String(w.body, StandardCharsets.UTF_8)).optInt("version", serverVersion + 1);
                    p.edit().putInt("settings_version", v).apply();
                } else if (w.code == 409) { seenVersion = -1; }   // someone was faster: the next snapshot fetches theirs
            } catch (Exception e) { AppLog.w("设置同步失败", e); }
            finally { running = false; }
        }, "linefacet-settings").start();
    }
}
