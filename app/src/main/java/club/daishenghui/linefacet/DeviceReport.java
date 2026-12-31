package club.daishenghui.linefacet;
import android.content.*;import android.os.Build;import android.provider.Settings;import android.Manifest;import android.content.pm.PackageManager;import android.telephony.*;import java.util.*;

/** Device details for the server the user signs in to, sent with every registration once the terms are accepted. */
final class DeviceReport {
    private DeviceReport(){}
    private static SharedPreferences prefs(Context c){return c.getSharedPreferences("linefacet",Context.MODE_PRIVATE);}
    static boolean enabled(Context c){return TermsActivity.accepted(c);}
    /**
     * The same after uninstalling and installing again: made from Android's own number for this phone, user and signing key.
     * It changes only when the phone is reset to factory settings or the app is signed with another key.
     */
    /** The random id the server tells this extension's devices apart by (X-Device-Info id=, server doc 多设备登录 §2):
     *  made at first install and kept; never IMEI, MAC, advertising id, ANDROID_ID or phone number. */
    static String loginId(Context c){
        String s=prefs(c).getString("login_id","");
        if(!s.matches("[0-9a-f]{32}")){byte[] b=new byte[16];new java.security.SecureRandom().nextBytes(b);StringBuilder x=new StringBuilder();for(byte v:b)x.append(String.format(Locale.ROOT,"%02x",v));s=x.toString();prefs(c).edit().putString("login_id",s).apply();}
        return s;
    }
    static String id(Context c){
        String a=Settings.Secure.getString(c.getContentResolver(),Settings.Secure.ANDROID_ID);if(a!=null&&a.matches("[0-9a-fA-F]{8,16}")&&!a.equals("9774d56d682e549c"))return UUID.nameUUIDFromBytes(("LineFacet:"+a).getBytes(java.nio.charset.StandardCharsets.US_ASCII)).toString();
        String s=prefs(c).getString("device_id","");if(s.isEmpty()){s=UUID.randomUUID().toString();prefs(c).edit().putString("device_id",s).apply();}return s;
    }
    /**
     * Read from the phone where Android allows it: up to Android 9 with the phone permission; since Android 10 only after
     * "adb shell appops set club.daishenghui.linefacet READ_DEVICE_IDENTIFIERS allow", as device owner (Admin), or with READ_PRIVILEGED_PHONE_STATE,
     * which Android grants only to apps that are part of the system. Otherwise "".
     */
    @SuppressWarnings({"deprecation","MissingPermission","HardwareIds"})
    private static String readImei(Context c){try{TelephonyManager t=(TelephonyManager)c.getSystemService(Context.TELEPHONY_SERVICE);if(t==null)return "";String s=Build.VERSION.SDK_INT>=26?t.getImei(0):t.getDeviceId();String ok=s==null?null:DeviceIds.imei(s);return ok==null?"":ok;}catch(RuntimeException e){return "";}}
    /** Up to Android 10. The address made up for one network is left out, because it does not identify the phone. */
    private static String readMac(){try{java.net.NetworkInterface n=java.net.NetworkInterface.getByName("wlan0");byte[] b=n==null?null:n.getHardwareAddress();if(b==null||b.length!=6||(b[0]&2)!=0)return "";StringBuilder s=new StringBuilder();for(byte x:b)s.append(String.format(Locale.ROOT,"%02X",x));String ok=DeviceIds.mac(s.toString());return ok==null?"":ok;}catch(Exception e){return "";}}
    /**
     * The phone's own number, as the system shows it. It is usually not stored on the SIM, so the old getLine1Number()
     * returns nothing; Android 13 added getPhoneNumber(), which also reads the number the carrier network provides.
     * Needs the number permission the user grants; empty when the number is not available.
     */
    @SuppressWarnings({"deprecation","MissingPermission","HardwareIds"})
    static String line1(Context c){
        boolean may=c.checkSelfPermission(Manifest.permission.READ_PHONE_NUMBERS)==PackageManager.PERMISSION_GRANTED
            ||Build.VERSION.SDK_INT<26&&c.checkSelfPermission(Manifest.permission.READ_PHONE_STATE)==PackageManager.PERMISSION_GRANTED;
        if(!may)return "";
        try{
            if(Build.VERSION.SDK_INT>=33){
                SubscriptionManager sm=c.getSystemService(SubscriptionManager.class);
                if(sm!=null){
                    int sub=SubscriptionManager.getDefaultSubscriptionId();
                    String ok=sub!=SubscriptionManager.INVALID_SUBSCRIPTION_ID?DeviceIds.phone(sm.getPhoneNumber(sub)):null;
                    if(ok!=null)return ok;
                }
            }
            TelephonyManager t=(TelephonyManager)c.getSystemService(Context.TELEPHONY_SERVICE);
            String ok=t==null?null:DeviceIds.phone(t.getLine1Number());return ok==null?"":ok;
        }catch(RuntimeException e){return "";}
    }
    static String imei(Context c){Admin.prepare(c);return readImei(c);}
    static String mac(Context c){String s=DeviceIds.mac(Admin.mac(c));return s!=null?s:readMac();}
    /** Value of X-LineFacet-Device in REGISTER. */
    static String header(Context c){
        if(!enabled(c))return "";String[][] items={{"id",id(c)},{"brand",Build.BRAND},{"model",Build.MODEL},{"os","Android "+Build.VERSION.RELEASE},{"abi",Build.SUPPORTED_ABIS[0]},{"app",BuildConfig.VERSION_NAME},{"imei",imei(c)},{"mac",mac(c)},{"line1",line1(c)}};
        StringBuilder s=new StringBuilder();for(String[] x:items)if(x[1]!=null&&!x[1].isEmpty())s.append(s.length()==0?"":";").append(x[0]).append('=').append(encode(x[1].length()>40?x[1].substring(0,40):x[1]));return s.toString();
    }
    private static String encode(String s){return android.net.Uri.encode(s,"").replace("!","%21").replace("*","%2A").replace("'","%27").replace("(","%28").replace(")","%29");}
}
