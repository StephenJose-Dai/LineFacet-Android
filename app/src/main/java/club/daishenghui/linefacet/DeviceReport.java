package club.daishenghui.linefacet;
import android.content.*;import android.os.Build;import java.util.*;

/**
 * Optional device details for the administrator of the user's own server, sent only after the user agreed.
 * Uses a random installation number: Android does not let ordinary apps read the IMEI (10+) or MAC address (11+).
 * Both are reported only when the user has typed them in, so the server should treat them as unverified.
 */
final class DeviceReport {
    private DeviceReport(){}
    private static SharedPreferences prefs(Context c){return c.getSharedPreferences("linefacet",Context.MODE_PRIVATE);}
    static boolean enabled(Context c){return TermsActivity.accepted(c)&&prefs(c).getBoolean("device_report",false);}
    static boolean asked(Context c){return prefs(c).getBoolean("device_report_asked",false);}
    /** Turning it off forgets the number, so a later agreement starts with a new one. */
    static void set(Context c,boolean on){
        SharedPreferences.Editor e=prefs(c).edit().putBoolean("device_report",on).putBoolean("device_report_asked",true);if(on)e.putString("device_id",id(c).isEmpty()?UUID.randomUUID().toString():id(c));else e.remove("device_id").remove("device_imei").remove("device_mac");e.apply();send(c);
    }
    private static void send(Context c){PhoneService s=PhoneService.instance;if(s!=null)s.command("device",new org.json.JSONArray().put(header(c)));}
    static String imei(Context c){return prefs(c).getString("device_imei","");}
    static String mac(Context c){return prefs(c).getString("device_mac","");}
    /** Values already checked by DeviceIds; empty removes one. */
    static void ids(Context c,String imei,String mac){prefs(c).edit().putString("device_imei",imei).putString("device_mac",mac).apply();send(c);}
    static String id(Context c){return prefs(c).getString("device_id","");}
    static String[][] items(Context c){
        List<String[]> out=new ArrayList<>(Arrays.asList(new String[][]{{"id","设备编号（随机生成）",id(c)},{"brand","品牌",Build.BRAND},{"model","型号",Build.MODEL},{"os","系统","Android "+Build.VERSION.RELEASE},{"abi","处理器架构",Build.SUPPORTED_ABIS[0]},{"app","应用版本",BuildConfig.VERSION_NAME}}));
        if(!imei(c).isEmpty())out.add(new String[]{"imei","IMEI（手动填写）",imei(c)});if(!mac(c).isEmpty())out.add(new String[]{"mac","MAC（手动填写）",mac(c)});return out.toArray(new String[0][]);
    }
    /** Value of X-LineFacet-Device in REGISTER, or "" when the user has not agreed. */
    static String header(Context c){if(!enabled(c)||id(c).isEmpty())return "";StringBuilder s=new StringBuilder();for(String[] x:items(c))s.append(s.length()==0?"":";").append(x[0]).append('=').append(encode(x[2].length()>40?x[2].substring(0,40):x[2]));return s.toString();}
    private static String encode(String s){return android.net.Uri.encode(s,"").replace("!","%21").replace("*","%2A").replace("'","%27").replace("(","%28").replace(")","%29");}
    static String describe(){return "设备编号（随机生成）、品牌、型号、安卓版本、处理器架构和应用版本，以及您自行填写的 IMEI、MAC（可不填）";}
}
