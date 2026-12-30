package club.daishenghui.linefacet;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * Server-mixed conferences (Linefacet V26.12.300600+) and the minimum-version prompt (V26.12.292000+).
 * The server mixes the voice and builds the video grid; the phone keeps one ordinary call.
 * Only the server's own extensions can take part, never outside numbers.
 */
final class Conference {
    private Conference() {}

    interface Cmd {void run(String name, Object... args);}

    /** An extension: digits only. Mobile and landline numbers are longer and the server refuses them. */
    static boolean extension(String n) {return n != null && n.matches("[0-9]{2,8}");}

    static JSONObject caps(JSONObject s) {return s.optJSONObject("conference_caps");}
    static boolean offered(JSONObject s) {return caps(s) != null;}
    static boolean video(JSONObject s) {JSONObject c = caps(s); return c != null && c.optBoolean("video");}
    /** Admin limit including the organiser; 0 = unlimited (the client must not add one of its own). */
    static int limit(JSONObject s) {JSONObject c = caps(s); return c == null || c.isNull("max") ? 0 : c.optInt("max");}

    /** "1202*1203" → "会议 1202、1203" for the call log; other targets unchanged (null). */
    static String title(String target) {
        String t = CallScreen.shortNumber(target);
        if (!t.matches("[0-9]{2,8}(\\*[0-9]{2,8})+")) return null;
        return Lang.L("多方会议") + " " + t.replace("*", "、");
    }

    private static final String[][] STATES = {
        {"calling", "正在呼叫"}, {"ringing", "响铃中"}, {"joined", "已加入"}, {"left", "已离开"}, {"removed", "被移出"},
        {"busy", "忙线"}, {"declined", "拒绝"}, {"noanswer", "无人接听"}, {"offline", "不在线"}, {"failed", "无法加入"}};

    static String state(String s) {for (String[] x : STATES) if (x[0].equals(s)) return Lang.L(x[1]); return "";}

    static int joined(JSONObject conf) {
        JSONArray m = conf.optJSONArray("members"); int n = 0;
        if (m != null) for (int i = 0; i < m.length(); i++) {String st = m.optJSONObject(i).optString("state"); if (st.equals("joined") || st.isEmpty()) n++;}
        return n;
    }

    private static void toast(Activity a, String s) {Toast.makeText(a, Lang.L(s), Toast.LENGTH_SHORT).show();}

    /** Choose extensions: contacts that have one, plus numbers typed in. `taken` are already in the call. */
    static void pick(Activity a, String title, Collection<String> taken, int room, Consumer<List<String>> done) {
        List<String> nums = new ArrayList<>(), labels = new ArrayList<>();
        for (JSONObject o : Contacts.all(a))
            for (String raw : Contacts.numbers(o)) {
                String n = Numbers.clean(raw);
                if (extension(n) && !taken.contains(n) && !nums.contains(n)) {nums.add(n); labels.add(o.optString("name") + "  " + n);}
            }
        boolean[] on = new boolean[nums.size()];
        LinearLayout box = new LinearLayout(a); box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (a.getResources().getDisplayMetrics().density * 20);
        box.setPadding(pad, pad / 2, pad, 0);
        TextView hint = new TextView(a);
        hint.setText(Lang.L(nums.isEmpty() ? "通讯录里没有分机号码，请直接输入" : "也可以直接输入分机号，多个用逗号隔开") + (room > 0 ? "\n" + String.format(Locale.ROOT, Lang.L("最多还能邀请 %d 人"), room) : ""));
        box.addView(hint);
        EditText typed = new EditText(a); typed.setInputType(InputType.TYPE_CLASS_PHONE); typed.setHint(Lang.L("例如 1203, 1204")); box.addView(typed);
        AlertDialog.Builder b = new AlertDialog.Builder(a).setTitle(Lang.L(title)).setView(box)
            .setNegativeButton(Lang.L("取消"), null)
            .setPositiveButton(Lang.L("确定"), (d, w) -> {
                List<String> out = new ArrayList<>();
                for (int i = 0; i < on.length; i++) if (on[i]) out.add(nums.get(i));
                for (String part : typed.getText().toString().split("[,，、;；\\s*]+")) {
                    String n = Numbers.clean(part);
                    if (n.isEmpty()) continue;
                    if (!extension(n)) {toast(a, "只能邀请分机"); return;}
                    if (!out.contains(n) && !taken.contains(n)) out.add(n);
                }
                if (out.isEmpty()) {toast(a, "请至少选择一个分机"); return;}
                if (room > 0 && out.size() > room) {toast(a, String.format(Locale.ROOT, Lang.L("最多还能邀请 %d 人"), room)); return;}
                done.accept(out);
            });
        if (!nums.isEmpty()) b.setMultiChoiceItems(labels.toArray(new String[0]), on, (d, i, checked) -> on[i] = checked);
        b.show();
    }

    /** Start a conference from the dialer: pick people, then voice or video when the server offers video. */
    static void start(Activity a, JSONObject s, String own, Cmd cmd, Consumer<Runnable> withCamera) {
        int max = limit(s);
        pick(a, "发起多方会议", java.util.Collections.singletonList(own), max > 0 ? max - 1 : 0, list -> {
            if (!video(s)) {cmd.run("conference", new JSONArray(list), false); return;}
            new AlertDialog.Builder(a).setTitle(Lang.L("会议方式"))
                .setItems(new String[]{Lang.L("语音会议"), Lang.L("视频会议")}, (d, w) -> {
                    if (w == 0) cmd.run("conference", new JSONArray(list), false);
                    else withCamera.accept(() -> cmd.run("conference", new JSONArray(list), true));
                }).show();
        });
    }

    /** "加人": invite into the conference, or turn a two-party extension call into one (the server needs a BYE first). */
    static void add(Activity a, JSONObject s, String own, String peer, Cmd cmd) {
        JSONObject conf = s.optJSONObject("conference");
        List<String> taken = new ArrayList<>(); taken.add(own);
        int max = limit(s), present = 1;
        if (conf != null) {
            JSONArray m = conf.optJSONArray("members");
            if (m != null) for (int i = 0; i < m.length(); i++) {
                JSONObject x = m.optJSONObject(i); String st = x.optString("state");
                if (st.equals("joined") || st.equals("calling") || st.equals("ringing") || st.isEmpty()) {taken.add(x.optString("number")); present++;}
            }
        } else {
            String p = CallScreen.shortNumber(peer);
            if (!extension(p)) {toast(a, "外线通话不能转为会议"); return;}
            taken.add(p); present = 2;
        }
        int room = max > 0 ? Math.max(0, max - present) : 0;
        if (max > 0 && room == 0) {toast(a, "会议人数已满"); return;}
        pick(a, "邀请分机加入会议", taken, room, list -> {
            if (conf != null) {cmd.run("conference_add", new JSONArray(list)); return;}
            new AlertDialog.Builder(a).setTitle(Lang.L("转为多方会议？"))
                .setMessage(Lang.L("会先结束当前通话，约 1 秒后重新呼叫对方和新成员进入会议。"))
                .setNegativeButton(Lang.L("取消"), null)
                .setPositiveButton(Lang.L("转为会议"), (d, w) -> cmd.run("conference_add", new JSONArray(list))).show();
        });
    }

    /** Member list with the owner's controls (mute, remove, call again, end). Own mic stays a local switch. */
    static void members(Activity a, JSONObject s, String own, Cmd cmd) {
        JSONObject conf = s.optJSONObject("conference");
        if (conf == null) return;
        String owner = conf.optString("owner");
        boolean host = own.equals(owner);
        JSONArray m = conf.optJSONArray("members");
        List<JSONObject> list = new ArrayList<>(); List<String> rows = new ArrayList<>();
        if (m != null) for (int i = 0; i < m.length(); i++) {
            JSONObject x = m.optJSONObject(i); String n = x.optString("number"); list.add(x);
            String name = Contacts.name(a, n);
            StringBuilder r = new StringBuilder(name.isEmpty() ? n : name + "  " + n);
            if (n.equals(own)) r.append(" · ").append(Lang.L("我"));
            if (n.equals(owner)) r.append(" · ").append(Lang.L("主持人"));
            String st = state(x.optString("state")); if (!st.isEmpty()) r.append(" · ").append(st);
            if (x.optBoolean("muted")) r.append(" · ").append(Lang.L("已静音"));
            if (x.optBoolean("video")) r.append(" · ").append(Lang.L("视频"));
            rows.add(r.toString());
        }
        String room = conf.optString("room");
        AlertDialog.Builder b = new AlertDialog.Builder(a)
            .setTitle(room.isEmpty() ? Lang.L("会议成员") : Lang.L("会议室") + " " + room)
            .setItems(rows.toArray(new String[0]), (d, w) -> member(a, list.get(w), own, host, s.optBoolean("muted"), cmd))
            .setPositiveButton(Lang.L("关闭"), null)
            .setNeutralButton(Lang.L("加人"), (d, w) -> add(a, s, own, "", cmd));
        if (host) b.setNegativeButton(Lang.L("结束会议"), (d, w) -> new AlertDialog.Builder(a).setTitle(Lang.L("结束整场会议？"))
            .setMessage(Lang.L("所有人都会被挂断。")).setNegativeButton(Lang.L("取消"), null)
            .setPositiveButton(Lang.L("结束会议"), (x, y) -> cmd.run("conference_end")).show());
        b.show();
    }

    private static void member(Activity a, JSONObject x, String own, boolean host, boolean localMuted, Cmd cmd) {
        String n = x.optString("number"), st = x.optString("state");
        List<String> names = new ArrayList<>(); List<Runnable> runs = new ArrayList<>();
        if (n.equals(own)) {
            // Own microphone: switched here, not through the server (as the server document recommends).
            names.add(Lang.L(localMuted ? "取消静音" : "静音自己")); runs.add(() -> cmd.run("mute", !localMuted));
        } else {
            if (host && st.equals("joined")) {
                boolean muted = x.optBoolean("muted");
                names.add(Lang.L(muted ? "取消静音" : "静音")); runs.add(() -> cmd.run("conference_mute", n, !muted));
                names.add(Lang.L("移出会议")); runs.add(() -> cmd.run("conference_remove", n));
            }
            if (!st.equals("joined") && !st.equals("calling") && !st.equals("ringing")) {
                names.add(Lang.L("再次呼叫")); runs.add(() -> cmd.run("conference_add", new JSONArray().put(n)));
            }
        }
        if (names.isEmpty()) {toast(a, host ? "该成员暂时无法操作" : "只有主持人可以操作"); return;}
        new AlertDialog.Builder(a).setTitle(n).setItems(names.toArray(new String[0]), (d, w) -> runs.get(w).run()).show();
    }

    /** Version below the server's minimum: message, versions, "去更新" (only http/https) or the built-in updater, and retry. */
    static AlertDialog upgrade(Activity a, JSONObject u, Runnable retry, Runnable checkUpdate) {
        String min = u.optString("minimum"), url = u.optString("url");
        StringBuilder msg = new StringBuilder(Lang.L(u.optString("message", "版本太低，请更新后再试")));
        msg.append("\n\n");
        if (!min.isEmpty()) msg.append(Lang.L("最低版本：")).append(min).append('\n');
        msg.append(Lang.L("当前版本：")).append(BuildConfig.VERSION_NAME);
        msg.append("\n\n").append(Lang.L("账号和密码已保留，更新后会自动重新登录。紧急电话仍可用手机卡拨打。"));
        AlertDialog.Builder b = new AlertDialog.Builder(a).setTitle(Lang.L("需要更新")).setMessage(msg.toString())
            .setNegativeButton(Lang.L("稍后"), null).setNeutralButton(Lang.L("重试"), (d, w) -> retry.run());
        boolean web = url.toLowerCase(Locale.ROOT).startsWith("https://") || url.toLowerCase(Locale.ROOT).startsWith("http://");
        if (web) b.setPositiveButton(Lang.L("去更新"), (d, w) -> {
            try {a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));}
            catch (RuntimeException e) {toast(a, "没有可用的浏览器：" + e.getMessage());}
        });
        else b.setPositiveButton(Lang.L("检查更新"), (d, w) -> checkUpdate.run());
        AlertDialog d = b.create(); d.show(); return d;
    }

    static String upgradeLine(JSONObject u) {
        String min = u.optString("minimum");
        return Lang.L(u.optString("message", "版本太低，请更新后再试")) + (min.isEmpty() ? "" : "（" + Lang.L("最低版本：") + min + "）");
    }
}
