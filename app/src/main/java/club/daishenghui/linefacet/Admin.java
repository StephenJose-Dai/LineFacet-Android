package club.daishenghui.linefacet;
import android.app.admin.*;import android.content.*;import android.os.Build;

/**
 * Lets the owner of a phone make this app its device owner from a computer (tools/device_ids.bat). It is the only way in which
 * Android 11 and later give an app the phone's real WLAN address, and one of two for the IMEI. No other rights are used.
 */
public final class Admin extends DeviceAdminReceiver {
    private static DevicePolicyManager manager(Context c){return (DevicePolicyManager)c.getSystemService(Context.DEVICE_POLICY_SERVICE);}
    private static ComponentName me(Context c){return new ComponentName(c,Admin.class);}
    static boolean owner(Context c){try{DevicePolicyManager m=manager(c);return m!=null&&m.isDeviceOwnerApp(c.getPackageName());}catch(RuntimeException e){return false;}}
    /** Needed for the IMEI; a device owner may allow it itself. */
    static void prepare(Context c){if(owner(c)&&c.checkSelfPermission(android.Manifest.permission.READ_PHONE_STATE)!=android.content.pm.PackageManager.PERMISSION_GRANTED)try{manager(c).setPermissionGrantState(me(c),c.getPackageName(),android.Manifest.permission.READ_PHONE_STATE,DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED);}catch(RuntimeException e){AppLog.w("无法取得电话权限",e);}}
    static String mac(Context c){if(!owner(c))return "";try{String s=manager(c).getWifiMacAddress(me(c));return s==null?"":s;}catch(RuntimeException e){return "";}}
    @SuppressWarnings("deprecation") static void release(Context c){try{manager(c).clearDeviceOwnerApp(c.getPackageName());AppLog.i("已解除设备管理");}catch(RuntimeException e){AppLog.w("无法解除设备管理",e);}}
}
