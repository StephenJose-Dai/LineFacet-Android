package club.daishenghui.linefacet;

import android.app.AlertDialog;
import android.content.Context;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Group messages between SIP extensions, managed by the server (server doc 群组短信, V26.12.311200; client notes in
 * docs/群组短信-客户端实现.md). The engine talks to sip:groups@server and keeps each group's information as the
 * server sent it (row fields gid, name, info, member, dissolved, quiet, last_seq); this class shows it: titles and
 * pictures in the lists, creating a group, the group menu (members, admins, mute, notice, settings, nickname,
 * do-not-disturb, transfer, leave, dissolve) and the @ picker. A conversation with a group has the peer "group:&lt;id&gt;".
 * Without the X-LineFacet-Groups answer from the server every group button is hidden.
 */
final class Groups {
    private Groups() {}

    static final String PREFIX = "group:";
    private static JSONArray all = new JSONArray();
    private static JSONObject caps;

    /** The engine's list and the server's group settings, from every snapshot. */
    static void update(JSONObject snap) {
        JSONArray g = snap.optJSONArray("groups");
        if (g != null) all = g;
        caps = snap.optJSONObject("groups_caps");
    }

    /** The server offers groups (it answered X-LineFacet-Groups when we registered). */
    static boolean available() { return caps != null; }

    /** create=admin: only the server's administrators make groups, so the button is hidden. */
    static boolean mayCreate() { return caps != null && !"admin".equals(caps.optString("create")); }   // caps only while registered, own number an extension

    static int textLimit() { return caps == null ? 5000 : Math.max(1, caps.optInt("text", 5000)); }

    static int recallMinutes() { return caps == null ? 2 : caps.optInt("recall", 2); }

    static boolean is(String peer) { return peer != null && peer.startsWith(PREFIX); }

    static String id(String peer) { return is(peer) ? peer.substring(PREFIX.length()) : ""; }

    static JSONObject find(String gid) {
        for (int i = 0; i < all.length(); i++) { JSONObject g = all.optJSONObject(i); if (g != null && gid.equals(g.optString("gid"))) return g; }
        return null;
    }

    static JSONObject info(JSONObject g) { JSONObject i = g == null ? null : g.optJSONObject("info"); return i == null ? new JSONObject() : i; }

    static String title(String peer) {
        JSONObject g = find(id(peer));
        String t = g == null ? "" : g.optString("name", info(g).optString("name"));
        return t.isEmpty() ? Lang.L("群聊") : t;
    }

    static List<String> members(JSONObject g) {
        List<String> out = new ArrayList<>(); JSONArray a = info(g).optJSONArray("members");
        if (a != null) for (int i = 0; i < a.length(); i++) { JSONObject m = a.optJSONObject(i); if (m != null) out.add(m.optString("number")); }
        return out;
    }

    private static JSONObject member(JSONObject g, String n) {
        JSONArray a = info(g).optJSONArray("members");
        if (a != null) for (int i = 0; i < a.length(); i++) { JSONObject m = a.optJSONObject(i); if (m != null && n.equals(m.optString("number"))) return m; }
        return null;
    }

    /** The group nickname someone chose here, if any. */
    static String nick(JSONObject g, String n) { JSONObject m = member(g, n); return m == null ? "" : m.optString("name"); }

    static boolean active(JSONObject g) { return g != null && g.optBoolean("member", true) && !g.optBoolean("dissolved"); }

    static boolean quiet(JSONObject g) { return g != null && g.optBoolean("quiet"); }

    static boolean owner(JSONObject g, String n) { return n.equals(info(g).optString("owner")); }

    static boolean admin(JSONObject g, String n) {
        if (owner(g, n)) return true;
        JSONArray a = info(g).optJSONArray("admins");
        if (a != null) for (int i = 0; i < a.length(); i++) if (n.equals(a.optString(i))) return true;
        return false;
    }

    /** "" or why this extension cannot write in the group now (全员禁言 / 禁言到 …). */
    static String muted(MainActivity a, JSONObject g) {
        String me = me(a); if (g == null || admin(g, me)) return "";
        if (info(g).optBoolean("mute_all")) return Lang.L("全员禁言中，只有群主和管理员可以发言");
        JSONObject m = member(g, me); long until = m == null ? 0 : m.optLong("muted_until");
        if (until == -1) return Lang.L("你已被禁言");
        if (until > System.currentTimeMillis() / 1000) return Lang.L("你已被禁言，到 ") + new java.text.SimpleDateFormat("M月d日 HH:mm", java.util.Locale.getDefault()).format(new java.util.Date(until * 1000)) + Lang.L(" 解除");
        return "";
    }

    static String noticeText(JSONObject g) { JSONObject n = info(g).optJSONObject("notice"); return n == null ? "" : n.optString("text"); }

    static Avatars.Face face() { return new Avatars.Face(null, "群", 0xff7a5cf0, false); }

    /** Extensions only: outside numbers cannot be in a group (the server refuses them). */
    static boolean extension(String n) { return n.matches("\\d{1,7}"); }

    static String me(Context a) { return a.getSharedPreferences("linefacet", Context.MODE_PRIVATE).getString("user", ""); }

    /** Contact name, else the group nickname, else the number; with the number in brackets. */
    static String who(Context c, JSONObject g, String n) {
        String l = Contacts.label(c, n); if (l.isEmpty()) l = nick(g, n);
        return l.isEmpty() ? n : l + "（" + n + "）";
    }

    static final String ARCHIVE = "群组消息和成员变动都会保存在服务器上（服务端存档）。";

    private static void op(MainActivity a, String op, String gid, Object... kv) {
        try {
            JSONObject p = new JSONObject().put("group", gid);
            for (int i = 0; i + 1 < kv.length; i += 2) p.put((String) kv[i], kv[i + 1]);
            a.groupCmd("group", op, p.toString());
        } catch (JSONException e) { a.toast("操作失败"); }
    }

    // ------------------------------------------------------------------ create

    static void create(MainActivity a) { create(a, ""); }

    /** 新建群组; from a private chat the other extension is already in the member list. */
    static void create(MainActivity a, String preset) {
        if (!mayCreate()) { a.toast("只有管理员可以新建群组"); return; }
        LinearLayout box = a.column(); box.setPadding(a.dp(20), a.dp(8), a.dp(20), 0);
        EditText name = a.field(Lang.L("群名（可不填）"), "", false);
        EditText numbers = a.field(Lang.L("成员分机号，用逗号分开"), preset, false); numbers.setInputType(InputType.TYPE_CLASS_PHONE);
        a.add(box, name, -1, -2); a.gap(box, 8); a.add(box, numbers, -1, -2); a.gap(box, 8);
        a.add(box, a.action("从联系人选择", 0xff634af1, 0xffe9e6ff, () -> pickContacts(a, numbers)), -1, 44); a.gap(box, 8);
        a.add(box, a.txt(Lang.L(ARCHIVE), 12, 0xff777a8a, false), -1, -2);
        new AlertDialog.Builder(a).setTitle(Lang.L("新建群组")).setView(box).setNegativeButton(Lang.L("取消"), null)
                .setPositiveButton(Lang.L("创建"), (d, w) -> {
                    List<String> ok = numbers(a, numbers.getText().toString());
                    if (ok == null) return;
                    if (ok.isEmpty()) { a.toast("请至少选择一位群成员"); return; }
                    a.createdHere = true;
                    a.groupCmd("group_create", name.getText().toString().trim(), new JSONArray(ok));
                }).show();
    }

    /** Typed extension numbers, without our own; null (with a message) when an outside number is among them. */
    private static List<String> numbers(MainActivity a, String typed) {
        List<String> bad = new ArrayList<>(), ok = new ArrayList<>(); String mine = me(a);
        for (String n : Chats.numbers(typed, bad)) { String s = CallScreen.shortNumber(n); if (!extension(s)) bad.add(n); else if (!s.equals(mine) && !ok.contains(s)) ok.add(s); }
        if (!bad.isEmpty()) { a.toast(Lang.L("外线号码不能加入群聊：") + android.text.TextUtils.join("、", bad)); return null; }
        return ok;
    }

    /** Contacts that have an extension number, several at once. */
    private static void pickContacts(MainActivity a, EditText into) {
        List<String> labels = new ArrayList<>(), numbers = new ArrayList<>();
        for (JSONObject o : Contacts.all(a)) for (String n : Contacts.numbers(o)) { String s = CallScreen.shortNumber(n); if (extension(s) && !numbers.contains(s)) { numbers.add(s); labels.add(o.optString("name") + "  " + s); } }
        if (numbers.isEmpty()) { a.toast("联系人中没有分机号码"); return; }
        boolean[] on = new boolean[numbers.size()];
        new AlertDialog.Builder(a).setTitle(Lang.L("选择群成员")).setMultiChoiceItems(labels.toArray(new String[0]), on, (d, w, v) -> on[w] = v)
                .setNegativeButton(Lang.L("取消"), null).setPositiveButton(Lang.L("确定"), (d, w) -> {
                    List<String> picked = new ArrayList<>(); String typed = into.getText().toString().trim(); if (!typed.isEmpty()) picked.add(typed);
                    for (int i = 0; i < on.length; i++) if (on[i]) picked.add(numbers.get(i));
                    into.setText(android.text.TextUtils.join(", ", picked));
                }).show();
    }

    // ------------------------------------------------------------------ menu

    static void menu(MainActivity a, String peer) {
        String gid = id(peer); JSONObject g = find(gid); String mine = me(a);
        boolean in = active(g), own = in && owner(g, mine), adm = in && admin(g, mine);
        boolean mayInvite = in && (adm || !"admins".equals(info(g).optString("invite")));
        a.menu(title(peer), m -> {
            m.add(Lang.L("群成员") + "（" + members(g).size() + "）", () -> showMembers(a, gid));
            if (mayInvite) m.add("添加成员", () -> add(a, gid));
            m.add("群公告", () -> notice(a, gid, adm));
            if (adm) m.add("修改群名", () -> rename(a, gid));
            if (in) m.add("我在本群的昵称", () -> nickname(a, gid));
            if (in) m.add(quiet(g) ? "关闭消息免打扰" : "消息免打扰", () -> op(a, "quiet", gid, "on", !quiet(g)));
            if (adm) m.add(info(g).optBoolean("mute_all") ? "解除全员禁言" : "全员禁言", () -> op(a, "mute", gid, "minutes", info(g).optBoolean("mute_all") ? 0 : -1));
            if (adm) m.add("群设置", () -> settings(a, gid));
            if (own) m.add("转让群主", () -> transfer(a, gid));
            m.add("服务端存档说明", () -> new AlertDialog.Builder(a).setTitle(Lang.L("群组存档")).setMessage(Lang.L(ARCHIVE)).setPositiveButton(Lang.L("知道了"), null).show());
            if (in) m.add("退出群聊", () -> confirm(a, own ? "你是群主，退出后群主会转给管理员或最早加入的成员。退出这个群聊？" : "退出这个群聊？", "退出", () -> op(a, "leave", gid)));
            if (own) m.add("解散群组", () -> confirm(a, "解散后所有成员都不能再在这个群里发消息。", "解散", () -> op(a, "dissolve", gid)));
            if (!in) m.add("删除这个群聊", () -> confirm(a, "从本机删除这个群聊？", "删除", () -> { a.groupCmd("group_forget", gid); a.onBackPressed(); }));
        });
    }

    private static void confirm(MainActivity a, String text, String yes, Runnable run) {
        new AlertDialog.Builder(a).setMessage(Lang.L(text)).setNegativeButton(Lang.L("取消"), null).setPositiveButton(Lang.L(yes), (d, w) -> run.run()).show();
    }

    private static void showMembers(MainActivity a, String gid) {
        JSONObject g = find(gid); List<String> list = members(g); String mine = me(a);
        String[] names = new String[list.size()]; long now = System.currentTimeMillis() / 1000;
        for (int i = 0; i < list.size(); i++) {
            String n = list.get(i); JSONObject mm = member(g, n); long until = mm == null ? 0 : mm.optLong("muted_until");
            names[i] = who(a, g, n) + (owner(g, n) ? Lang.L("  · 群主") : admin(g, n) ? Lang.L("  · 管理员") : "") + (until == -1 || until > now ? Lang.L("  · 禁言") : "") + (n.equals(mine) ? Lang.L("  · 我") : "");
        }
        new AlertDialog.Builder(a).setTitle(Lang.L("群成员")).setItems(names, (d, w) -> memberMenu(a, gid, list.get(w))).setPositiveButton(Lang.L("关闭"), null).show();
    }

    /** What may be done with one member depends on our role (the server checks it again). */
    private static void memberMenu(MainActivity a, String gid, String n) {
        JSONObject g = find(gid); String mine = me(a); if (n.equals(mine)) { nickname(a, gid); return; }
        boolean in = active(g), own = in && owner(g, mine), adm = in && admin(g, mine), theyAdmin = admin(g, n);
        JSONObject mm = member(g, n); long until = mm == null ? 0 : mm.optLong("muted_until"); boolean isMuted = until == -1 || until > System.currentTimeMillis() / 1000;
        a.menu(who(a, g, n), m -> {
            m.add("发短信", () -> a.openChat(n));
            m.add("拨打", () -> a.callTo(n));
            if (own) m.add(theyAdmin ? "取消管理员" : "设为管理员", () -> op(a, "admin", gid, "member", n, "on", !theyAdmin));
            if (adm && (own || !theyAdmin)) {
                if (isMuted) m.add("解除禁言", () -> op(a, "mute", gid, "member", n, "minutes", 0));
                else m.add("禁言…", () -> muteFor(a, gid, n));
                m.add("移出群组", () -> confirm(a, Lang.L("把 ") + who(a, g, n) + Lang.L(" 移出群组？"), "移出", () -> op(a, "remove", gid, "members", new JSONArray().put(n))));
            }
            if (own) m.add("转让群主给 TA", () -> confirm(a, Lang.L("把群主转让给 ") + who(a, g, n) + Lang.L("？"), "转让", () -> op(a, "transfer", gid, "to", n)));
        });
    }

    private static void muteFor(MainActivity a, String gid, String n) {
        String[] labels = {Lang.L("10 分钟"), Lang.L("1 小时"), Lang.L("1 天"), Lang.L("一直禁言")}; int[] minutes = {10, 60, 1440, -1};
        new AlertDialog.Builder(a).setTitle(Lang.L("禁言多久")).setItems(labels, (d, w) -> op(a, "mute", gid, "member", n, "minutes", minutes[w])).setNegativeButton(Lang.L("取消"), null).show();
    }

    private static void add(MainActivity a, String gid) {
        EditText numbers = a.field(Lang.L("分机号，用逗号分开"), "", false); numbers.setInputType(InputType.TYPE_CLASS_PHONE);
        LinearLayout box = a.column(); box.setPadding(a.dp(20), a.dp(8), a.dp(20), 0); a.add(box, numbers, -1, -2); a.gap(box, 8);
        a.add(box, a.action("从联系人选择", 0xff634af1, 0xffe9e6ff, () -> pickContacts(a, numbers)), -1, 44);
        new AlertDialog.Builder(a).setTitle(Lang.L("添加成员")).setView(box).setNegativeButton(Lang.L("取消"), null).setPositiveButton(Lang.L("添加"), (d, w) -> {
            List<String> ok = numbers(a, numbers.getText().toString());
            if (ok != null && !ok.isEmpty()) op(a, "add", gid, "members", new JSONArray(ok));
        }).show();
    }

    private static void rename(MainActivity a, String gid) {
        JSONObject g = find(gid); EditText name = a.field(Lang.L("群名"), g == null ? "" : g.optString("name"), false);
        LinearLayout box = a.column(); box.setPadding(a.dp(20), a.dp(8), a.dp(20), 0); a.add(box, name, -1, -2);
        new AlertDialog.Builder(a).setTitle(Lang.L("修改群名")).setView(box).setNegativeButton(Lang.L("取消"), null)
                .setPositiveButton(Lang.L("保存"), (d, w) -> op(a, "rename", gid, "name", name.getText().toString().trim())).show();
    }

    private static void nickname(MainActivity a, String gid) {
        JSONObject g = find(gid); EditText name = a.field(Lang.L("我在本群的昵称"), nick(g, me(a)), false);
        LinearLayout box = a.column(); box.setPadding(a.dp(20), a.dp(8), a.dp(20), 0); a.add(box, name, -1, -2);
        new AlertDialog.Builder(a).setTitle(Lang.L("我在本群的昵称")).setView(box).setNegativeButton(Lang.L("取消"), null)
                .setPositiveButton(Lang.L("保存"), (d, w) -> op(a, "nick", gid, "name", name.getText().toString().trim())).show();
    }

    private static void settings(MainActivity a, String gid) {
        JSONObject i = info(find(gid)); boolean[] on = {"admins".equals(i.optString("invite")), i.optBoolean("history")};
        String[] labels = {Lang.L("只有群主和管理员可以邀请成员"), Lang.L("新成员可以看到加入前的消息")};
        new AlertDialog.Builder(a).setTitle(Lang.L("群设置")).setMultiChoiceItems(labels, on.clone(), (d, w, v) -> on[w] = v).setNegativeButton(Lang.L("取消"), null)
                .setPositiveButton(Lang.L("保存"), (d, w) -> op(a, "settings", gid, "invite", on[0] ? "admins" : "all", "history", on[1])).show();
    }

    private static void transfer(MainActivity a, String gid) {
        JSONObject g = find(gid); String mine = me(a); List<String> ids = new ArrayList<>(), names = new ArrayList<>();
        for (String n : members(g)) if (!n.equals(mine)) { ids.add(n); names.add(who(a, g, n)); }
        if (ids.isEmpty()) { a.toast("群里没有其他成员"); return; }
        new AlertDialog.Builder(a).setTitle(Lang.L("转让群主给")).setItems(names.toArray(new String[0]), (d, w) -> confirm(a, Lang.L("把群主转让给 ") + names.get(w) + Lang.L("？"), "转让", () -> op(a, "transfer", gid, "to", ids.get(w)))).setNegativeButton(Lang.L("取消"), null).show();
    }

    static void notice(MainActivity a, String gid, boolean edit) {
        JSONObject g = find(gid); String now = noticeText(g);
        if (!edit) { new AlertDialog.Builder(a).setTitle(Lang.L("群公告")).setMessage(now.isEmpty() ? Lang.L("还没有群公告") : now).setPositiveButton(Lang.L("关闭"), null).show(); return; }
        EditText t = a.field(Lang.L("群公告（留空为清除）"), now, false); t.setSingleLine(false); t.setMinLines(3); t.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        LinearLayout box = a.column(); box.setPadding(a.dp(20), a.dp(8), a.dp(20), 0); a.add(box, t, -1, -2);
        new AlertDialog.Builder(a).setTitle(Lang.L("群公告")).setView(box).setNegativeButton(Lang.L("取消"), null)
                .setPositiveButton(Lang.L("发布"), (d, w) -> op(a, "notice", gid, "text", t.getText().toString().trim())).show();
    }

    /** After typing @ in a group: pick who to mention (owner and administrators can mention everyone). */
    static void mention(MainActivity a, String gid, Consumer<String> chosen) {
        JSONObject g = find(gid); String mine = me(a); List<String> ids = new ArrayList<>(), names = new ArrayList<>();
        if (g != null && admin(g, mine)) { ids.add("all"); names.add(Lang.L("所有人")); }
        for (String n : members(g)) if (!n.equals(mine)) { ids.add(n); names.add(who(a, g, n)); }
        if (ids.isEmpty()) return;
        new AlertDialog.Builder(a).setTitle(Lang.L("选择要提醒的人")).setItems(names.toArray(new String[0]), (d, w) -> chosen.accept(ids.get(w))).setNegativeButton(Lang.L("取消"), null).show();
    }

    /** 查看已读: who has read up to this message, from the server (op reads). */
    static void showReads(MainActivity a, JSONObject r) {
        JSONObject g = find(r.optString("group")); StringBuilder s = new StringBuilder();
        JSONArray read = r.optJSONArray("read"), unread = r.optJSONArray("unread");
        s.append(Lang.L("已读")).append("（").append(read == null ? 0 : read.length()).append("）\n");
        if (read != null) for (int i = 0; i < read.length(); i++) s.append("  ").append(who(a, g, read.optString(i))).append('\n');
        s.append('\n').append(Lang.L("未读")).append("（").append(unread == null ? 0 : unread.length()).append("）\n");
        if (unread != null) for (int i = 0; i < unread.length(); i++) s.append("  ").append(who(a, g, unread.optString(i))).append('\n');
        new AlertDialog.Builder(a).setTitle(Lang.L("消息已读情况")).setMessage(s.toString().trim()).setPositiveButton(Lang.L("关闭"), null).show();
    }
}
