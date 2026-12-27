package club.daishenghui.linefacet;
import android.app.*;import android.content.*;import android.net.Uri;import android.os.*;import android.provider.Settings;
import org.json.*;

/** Brings the SIP service back after a reboot, an app update or the system ending the process. */
public final class KeepAlive extends BroadcastReceiver {
    private static final String CHECK="club.daishenghui.linefacet.CHECK";private static final long INTERVAL=15*60_000L;
    @Override public void onReceive(Context c,Intent i){resume(c);schedule(c,INTERVAL);}
    private static SharedPreferences prefs(Context c){return c.getSharedPreferences("linefacet",Context.MODE_PRIVATE);}
    static boolean enabled(Context c){return prefs(c).getBoolean("keep_alive",true);}
    /** The user is registered on purpose: set by registering, cleared by signing out. */
    static boolean online(Context c){return prefs(c).getBoolean("online",false);}
    /** The user closed the app: nothing may start it again except the user. Written at once, because Android may end the process right away. */
    static boolean quit(Context c){return prefs(c).getBoolean("quit",false);}
    static void quit(Context c,boolean on){if(quit(c)!=on)prefs(c).edit().putBoolean("quit",on).commit();schedule(c,INTERVAL);}
    static void online(Context c,boolean on){prefs(c).edit().putBoolean("online",on).apply();schedule(c,INTERVAL);}
    /** Account settings with the remembered password, or null when it was not remembered. */
    static JSONObject account(Context c){
        SharedPreferences p=prefs(c);String host=p.getString("host",""),user=p.getString("user",""),domain=p.getString("domain","NexusLink");if(host.isEmpty()||user.isEmpty())return null;
        try{String password=CredentialStore.load(c,CredentialStore.account(host,domain,user));if(password==null)return null;
            return new JSONObject().put("host",host).put("port",Integer.parseInt(p.getString("port","5060"))).put("domain",domain).put("user",user).put("password",password).put("transport",p.getString("transport","UDP")).put("record",p.getBoolean("record",false));
        }catch(Exception e){AppLog.w("无法读取保存的账户："+e.getClass().getSimpleName());return null;}
    }
    /** Starts the service again if it should be running and is not. */
    static void resume(Context c){
        if(PhoneService.instance!=null||quit(c)||!enabled(c)||!online(c)||!CredentialStore.has(c))return;Intent i=new Intent(c,PhoneService.class).setAction("RESUME");
        try{if(Build.VERSION.SDK_INT>=26)c.startForegroundService(i);else c.startService(i);}catch(IllegalStateException|SecurityException e){AppLog.w("系统暂不允许后台启动："+e.getClass().getSimpleName());}
    }
    static void schedule(Context c,long delay){
        AlarmManager a=(AlarmManager)c.getSystemService(Context.ALARM_SERVICE);PendingIntent p=PendingIntent.getBroadcast(c,40,new Intent(c,KeepAlive.class).setAction(CHECK),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        a.cancel(p);if(enabled(c)&&online(c)&&!quit(c))a.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP,SystemClock.elapsedRealtime()+delay,p);
    }
    static boolean unrestricted(Context c){return ((PowerManager)c.getSystemService(Context.POWER_SERVICE)).isIgnoringBatteryOptimizations(c.getPackageName());}
    static void askUnrestricted(Activity a){
        try{a.startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,Uri.parse("package:"+a.getPackageName())));}
        catch(ActivityNotFoundException|SecurityException e){try{a.startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));}catch(ActivityNotFoundException x){details(a);}}
    }
    static boolean mayShowOnLockScreen(Context c){return Build.VERSION.SDK_INT<34||c.getSystemService(NotificationManager.class).canUseFullScreenIntent();}
    static void askLockScreen(Activity a){try{a.startActivity(new Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,Uri.parse("package:"+a.getPackageName())));}catch(ActivityNotFoundException e){details(a);}}
    /** Vendor auto-start pages have no public API; try the known ones, then the app's own settings page. */
    static void openAutoStart(Activity a){
        String[][] pages={{"com.miui.securitycenter","com.miui.permcenter.autostart.AutoStartManagementActivity"},{"com.huawei.systemmanager","com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"},{"com.hihonor.systemmanager","com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"},{"com.vivo.permissionmanager","com.vivo.permissionmanager.activity.BgStartUpManagerActivity"},{"com.coloros.safecenter","com.coloros.safecenter.startupapp.StartupAppListActivity"},{"com.meizu.safe","com.meizu.safe.permission.SmartBGActivity"}};
        for(String[] p:pages)try{a.startActivity(new Intent().setComponent(new ComponentName(p[0],p[1])));return;}catch(ActivityNotFoundException|SecurityException ignored){}
        details(a);
    }
    /** Xiaomi keeps "show on lock screen" and "open from background" on its own page; elsewhere the overlay permission allows it. */
    static void openPopup(Activity a){
        try{a.startActivity(new Intent("miui.intent.action.APP_PERM_EDITOR").setClassName("com.miui.securitycenter","com.miui.permcenter.permissions.PermissionsEditorActivity").putExtra("extra_pkgname",a.getPackageName()));return;}catch(ActivityNotFoundException|SecurityException ignored){}
        try{a.startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:"+a.getPackageName())));}catch(ActivityNotFoundException e){details(a);}
    }
    static void details(Activity a){try{a.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+a.getPackageName())));}catch(ActivityNotFoundException ignored){}}
}
