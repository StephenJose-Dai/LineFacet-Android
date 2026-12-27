package club.daishenghui.linefacet;
import android.content.*;

/** Whether the app may be used: after a successful registration, until the user signs out. Losing the network does not sign out. */
final class SignIn {
    private SignIn(){}
    private static SharedPreferences prefs(Context c){return c.getSharedPreferences("linefacet",Context.MODE_PRIVATE);}
    static void set(Context c,boolean on){prefs(c).edit().putBoolean("signed_in",on).apply();}
    static boolean active(Context c){
        String s=PhoneService.snapshot.optString("state");if(s.equals("ready")||CallIsland.visibleFor(s))return true;
        // Versions before 26.12.270031 only remembered that the user wanted to be online.
        if(!prefs(c).getBoolean("signed_in",KeepAlive.online(c)))return false;
        return PhoneService.instance!=null||KeepAlive.enabled(c)&&KeepAlive.online(c)&&CredentialStore.has(c);
    }
    /** Short reason for the sign-in page. */
    static String explain(String problem){
        java.util.regex.Matcher m=java.util.regex.Pattern.compile("(?:REGISTER|Digest 注册) ?失败：(\\d{3})").matcher(problem);if(!m.find())return problem;
        switch(m.group(1)){case "401":case "403":case "407":return "分机账号或密码不正确，请检查后重试（SIP "+m.group(1)+"）";case "404":return "服务器上没有这个分机账号（SIP 404）";case "503":return "服务器暂时不可用，请稍后再试（SIP 503）";default:return "登录失败（SIP "+m.group(1)+"）";}
    }
}
