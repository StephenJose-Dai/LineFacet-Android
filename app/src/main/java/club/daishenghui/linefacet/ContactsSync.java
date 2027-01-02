package club.daishenghui.linefacet;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Contacts shared by the devices of this extension (docs/server/联系人通话记录短信同步.md §4). The server keeps one
 * record per number (its id is the number); a contact here has several numbers, so each becomes a record with the same
 * name. The SIP engine (app/datasync.py) keeps what was synced, uploads what changed here and hands over what changed
 * elsewhere; ringtones and waiting tones of a contact stay on this phone.
 */
final class ContactsSync {
    private ContactsSync() {}
    static final String[] FIELDS = {"name", "number", "group", "note", "avatar", "company", "title", "email", "address", "website", "birthday"};
    private static final Handler ui = new Handler(Looper.getMainLooper());
    private static Context app;
    private static final Runnable pushSoon = () -> { if (app != null) push(app); };

    /** No spaces, brackets or dashes; a leading 00 becomes +; a SIP address becomes its user part. */
    static String norm(String n) {
        String s = n == null ? "" : n.replaceAll("[\\s()\\-]", "");
        if (s.startsWith("sip:")) { s = s.substring(4); int at = s.indexOf('@'); if (at >= 0) s = s.substring(0, at); }
        return s.startsWith("00") ? "+" + s.substring(2) : s;
    }

    /** Called after every change of the contacts: the list goes to the engine a moment later. */
    static void changed(Context c) { app = c.getApplicationContext(); ui.removeCallbacks(pushSoon); ui.postDelayed(pushSoon, 600); }

    static void push(Context c) {
        PhoneService s = PhoneService.instance;
        if (s == null) return;
        s.command("contacts_local", new JSONArray().put(records(c).toString()).put(Contacts.account(c)));
    }

    /** Every number of every contact as the server's record, all fields (empty ones too). */
    static JSONArray records(Context c) {
        JSONArray out = new JSONArray();
        try {
            for (JSONObject o : Contacts.all(c)) {
                String avatar = avatar(c, o);
                for (String n : Contacts.numbers(o)) {
                    String id = norm(n);
                    if (id.isEmpty()) continue;
                    JSONObject v = new JSONObject();
                    for (String f : FIELDS) v.put(f, o.optString(f));
                    v.put("number", id).put("avatar", avatar);
                    out.put(new JSONObject().put("id", id).put("value", v));
                }
            }
        } catch (JSONException e) { AppLog.w("联系人同步失败", e); }
        return out;
    }

    /** The picture as a small JPEG in Base64 (under 9000 characters), made once per picture. */
    private static String avatar(Context c, JSONObject o) {
        String file = o.optString("avatar");
        if (file.isEmpty()) return "";
        if (file.equals(o.optString("avatar_of"))) return o.optString("avatar_b64");
        Bitmap b = Avatars.load(c, file);
        if (b == null) return "";
        String s = "";
        for (int size : new int[]{96, 72, 56}) {
            Bitmap small = Bitmap.createScaledBitmap(b, size, Math.max(1, size * b.getHeight() / Math.max(1, b.getWidth())), true);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            small.compress(Bitmap.CompressFormat.JPEG, 70, bytes);
            s = Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP);
            if (s.length() <= 9000) break;
        }
        if (s.length() > 9000) s = "";
        try { o.put("avatar_b64", s).put("avatar_of", file); Contacts.keep(c, o); } catch (JSONException ignored) {}
        return s;
    }

    /** What changed on the other devices: [{"id", "value"} | {"id", "deleted": true}]. */
    static void apply(Context c, JSONArray changes) {
        List<JSONObject> list = Contacts.all(c);
        try {
            for (int i = 0; i < changes.length(); i++) {
                JSONObject ch = changes.optJSONObject(i);
                if (ch == null) continue;
                String id = norm(ch.optString("id"));
                JSONObject holder = null;
                for (JSONObject o : list) for (String n : Contacts.numbers(o)) if (norm(n).equals(id)) holder = o;
                if (ch.optBoolean("deleted")) {
                    if (holder != null) removeNumber(list, holder, id);
                    continue;
                }
                JSONObject v = ch.optJSONObject("value");
                if (v == null) continue;
                String name = v.optString("name").trim();
                if (holder != null && !holder.optString("name").trim().equals(name) && Contacts.numbers(holder).size() > 1) {
                    removeNumber(list, holder, id);   // renamed on another device: the number goes to that name
                    holder = null;
                }
                if (holder == null) {
                    for (JSONObject o : list) if (!name.isEmpty() && o.optString("name").trim().equals(name)) holder = o;
                    if (holder == null) { holder = new JSONObject().put("id", java.util.UUID.randomUUID().toString()); list.add(holder); }
                    List<String> nums = Contacts.numbers(holder); nums.add(v.optString("number", id).isEmpty() ? id : v.optString("number", id));
                    holder.put("numbers", new JSONArray(Contacts.distinct(nums))).put("number", Contacts.numbers(holder).get(0));
                }
                for (String f : FIELDS) {
                    if (f.equals("number") || f.equals("avatar")) continue;
                    String x = v.optString(f);
                    if (x.isEmpty()) holder.remove(f); else holder.put(f, x);
                }
                String pic = v.optString("avatar");
                if (pic.isEmpty()) { if (!holder.optString("avatar_b64").isEmpty()) { holder.remove("avatar"); holder.remove("avatar_b64"); holder.remove("avatar_of"); } }
                else if (!pic.equals(holder.optString("avatar_b64"))) {
                    byte[] data = Base64.decode(pic, Base64.DEFAULT);
                    Bitmap b = BitmapFactory.decodeByteArray(data, 0, data.length);
                    if (b != null) { String file = Avatars.save(c, b); holder.put("avatar", file).put("avatar_b64", pic).put("avatar_of", file); }
                }
            }
        } catch (Exception e) { AppLog.w("其他设备的联系人未能全部保存", e); }
        Contacts.replace(c, list);
        AppLog.i("已同步其他设备的联系人");
    }

    private static void removeNumber(List<JSONObject> list, JSONObject o, String id) throws JSONException {
        List<String> keep = new ArrayList<>();
        for (String n : Contacts.numbers(o)) if (!norm(n).equals(id)) keep.add(n);
        if (keep.isEmpty()) list.remove(o);
        else o.put("numbers", new JSONArray(keep)).put("number", keep.get(0));
    }
}
