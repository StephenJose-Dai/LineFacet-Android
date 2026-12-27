package club.daishenghui.linefacet;
import android.content.*;

/** Whether the app may be used: after a successful registration, until the user signs out. Losing the network does not sign out. */
final class SignIn {
    private SignIn(){}
    private static SharedPreferences prefs(Context c){return c.getSharedPreferences("linefacet",Context.MODE_PRIVATE);}
    /** True once a registration has succeeded in this app run; reset when the process restarts (after an update or a kill). */
    static volatile boolean sessionReady;
    static void set(Context c,boolean on){sessionReady=on;prefs(c).edit().putBoolean("signed_in",on).apply();}
    static boolean active(Context c){
        // The app is usable only after a successful registration. A network drop after that keeps the user in (reconnecting);
        // a fresh start (app update or process kill) returns to the sign-in page until registration succeeds again.
        String s=PhoneService.snapshot.optString("state");
        if(s.equals("ready")||CallIsland.visibleFor(s)){sessionReady=true;return true;}
        return sessionReady;
    }
    /** Short reason for the sign-in page. */
    static String explain(String problem){
        java.util.regex.Matcher m=java.util.regex.Pattern.compile("(?:REGISTER|Digest 注册) ?失败：(\\d{3})").matcher(problem);if(!m.find())return problem;
        switch(m.group(1)){case "401":case "403":case "407":return "分机账号或密码不正确，请检查后重试（SIP "+m.group(1)+"）";case "404":return "服务器上没有这个分机账号（SIP 404）";case "503":return "服务器暂时不可用，请稍后再试（SIP 503）";default:return "登录失败（SIP "+m.group(1)+"）";}
    }
}
