package club.daishenghui.linefacet;

import android.content.Context;
import android.content.res.Configuration;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Three-language UI text: Simplified (the source), Traditional and English.
 * The source Chinese literal is the key. Simplified returns it unchanged; Traditional looks it up in a
 * phrase table (falling back to a per-character Simplified→Traditional table so even dynamic text converts);
 * English looks it up in a dictionary (falling back to the Chinese until that string is translated).
 * Translation data lives in assets/i18n/*.tsv so it can grow without touching code.
 */
final class Lang {
    static final int SIMP = 0, TRAD = 1, EN = 2;
    private Lang() {}

    private static final Map<String, String> TW = new HashMap<>();      // phrase: zh -> traditional
    private static final Map<Character, Character> TWC = new HashMap<>(); // char: simplified -> traditional
    private static final Map<String, String> EN_MAP = new HashMap<>();   // phrase: zh -> english
    private static boolean loaded = false;
    private static int cached = -1; // effective language, recomputed on setMode

    /** Load the translation tables once. Safe to call repeatedly. */
    static void init(Context c) {
        if (loaded) return;
        loaded = true;
        loadPairs(c, "i18n/tw.tsv", TW, null);
        loadChars(c, "i18n/tw_chars.tsv");
        loadPairs(c, "i18n/en.tsv", EN_MAP, "");
        cached = effective(c);
    }

    private static void loadPairs(Context c, String path, Map<String, String> into, String skipValue) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getAssets().open(path), "UTF-8"))) {
            String line;
            while ((line = r.readLine()) != null) {
                int t = line.indexOf('\t');
                if (t < 0) continue;
                String k = unesc(line.substring(0, t)), v = unesc(line.substring(t + 1));
                if (k.isEmpty()) continue;
                if (skipValue != null && v.equals(skipValue)) continue; // empty english = not translated yet
                if (v.equals("@@EMPTY@@")) v = ""; // sentinel: a suffix that disappears in this language
                into.put(k, v);
            }
        } catch (Exception ignore) {}
    }

    private static void loadChars(Context c, String path) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getAssets().open(path), "UTF-8"))) {
            String line;
            while ((line = r.readLine()) != null) {
                int t = line.indexOf('\t');
                if (t <= 0 || t + 1 >= line.length()) continue;
                TWC.put(line.charAt(0), line.charAt(t + 1));
            }
        } catch (Exception ignore) {}
    }

    private static String unesc(String s) {
        if (s.indexOf('\\') < 0) return s;
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                b.append(n == 'n' ? '\n' : n == 't' ? '\t' : n == 'r' ? '\r' : n);
            } else b.append(ch);
        }
        return b.toString();
    }

    // ---- language preference ----
    static String prefMode(Context c) {
        return c.getSharedPreferences("linefacet", Context.MODE_PRIVATE).getString("lang", "auto");
    }
    static void setMode(Context c, String mode) {
        c.getSharedPreferences("linefacet", Context.MODE_PRIVATE).edit().putString("lang", mode).apply();
        cached = effective(c);
    }
    /** The language actually in use, resolving "auto" against the system locale. */
    static int effective(Context c) {
        String m = prefMode(c);
        if ("simp".equals(m)) return SIMP;
        if ("trad".equals(m)) return TRAD;
        if ("en".equals(m)) return EN;
        return fromSystem(c); // auto
    }
    private static int fromSystem(Context c) {
        Locale loc;
        Configuration cfg = c.getResources().getConfiguration();
        loc = android.os.Build.VERSION.SDK_INT >= 24 ? cfg.getLocales().get(0) : cfg.locale;
        String lang = loc.getLanguage();
        if ("en".equals(lang)) return EN;
        if ("zh".equals(lang)) {
            String s = loc.getScript(), country = loc.getCountry();
            if ("Hant".equalsIgnoreCase(s) || "TW".equalsIgnoreCase(country)
                    || "HK".equalsIgnoreCase(country) || "MO".equalsIgnoreCase(country)) return TRAD;
            return SIMP;
        }
        return SIMP; // app is Chinese-first for other locales
    }
    static int mode() { return cached < 0 ? SIMP : cached; }

    /** Translate a source (Simplified) UI string to the current language. */
    static String L(String zh) {
        if (zh == null || zh.isEmpty()) return zh;
        int m = mode();
        if (m == SIMP) return zh;
        if (m == TRAD) {
            String v = TW.get(zh);
            return v != null ? v : toTrad(zh);
        }
        String v = EN_MAP.get(zh); // EN
        if (v != null) return v;
        for (String[] t : TEMPLATES) {          // engine texts with a device name or number inside
            java.util.regex.Matcher x = java.util.regex.Pattern.compile(t[0]).matcher(zh);
            if (x.matches()) { String out = t[1]; for (int i = 1; i <= x.groupCount(); i++) out = out.replace("$" + i, x.group(i)); return out; }
        }
        return zh; // fall back to Chinese until translated
    }
    /** Server doc 多设备登录: texts that carry another device's name or a limit. */
    private static final String[][] TEMPLATES = {
        {"(.+) 创建了群组", "$1 created the group"},
        {"(.+) 把群名改为“(.*)”", "$1 renamed the group to \u201c$2\u201d"},
        {"(.+) 更新了群公告", "$1 updated the group notice"},
        {"(.+) 邀请 (.+) 加入了群组", "$1 invited $2 to the group"},
        {"(.+) 把 (.+) 移出了群组", "$1 removed $2 from the group"},
        {"(.+) 退出了群组", "$1 left the group"},
        {"(.+) 成为群主", "$1 is now the group owner"},
        {"(.+) 成为管理员", "$1 is now an administrator"},
        {"(.+) 不再是管理员", "$1 is no longer an administrator"},
        {"(.+) 被解除禁言", "$1 may speak again"},
        {"(.+) 被禁言", "$1 was muted"},
        {"(.+) 开启了全员禁言", "$1 muted everyone"},
        {"(.+) 解除了全员禁言", "$1 unmuted everyone"},
        {"(.+) 修改了群设置", "$1 changed the group settings"},
        {"(.+) 修改了群昵称", "$1 changed their group nickname"},
        {"(.+) 撤回了一条消息", "$1 recalled a message"},
        {"(.+) 解散了群组", "$1 dissolved the group"},
        {"已在 (.+) 接听", "Answered on $1"},
        {"已在 (.+) 拒接", "Declined on $1"},
        {"此分机已在 (.+) 登录，本机已退出", "This extension signed in on $1; signed out here"},
        {"此分机正在 (.+) 上通话，本机暂时不能拨打", "This extension is in a call on $1; you can't dial from here for now"},
        {"此分机正在 (.+) 上通话，本机只能拨打紧急号码，短信照常使用", "This extension is in a call on $1; only emergency numbers can be dialled here, messages still work"},
        {"这个分机最多同时在 (\\d+) 台 (.+) 设备上登录，请先在其他设备上退出", "This extension can be signed in on at most $1 $2 devices; sign out on another one first"},
        {"这个分机最多同时登录 (\\d+) 台设备，请先在其他设备上退出", "This extension can be signed in on at most $1 devices; sign out on another one first"},
        {"这个分机不允许在 (.+) 上登录，请联系管理员", "This extension may not sign in on $1; contact the administrator"},
        {"呼叫失败：此分机正在 (.+) 上通话，本机暂时不能拨打(.*)", "Call failed: this extension is in a call on $1; you can't dial from here for now$2"},
    };
    private static String toTrad(String zh) {
        StringBuilder b = new StringBuilder(zh.length());
        for (int i = 0; i < zh.length(); i++) {
            Character t = TWC.get(zh.charAt(i));
            b.append(t != null ? t : zh.charAt(i));
        }
        return b.toString();
    }
}
