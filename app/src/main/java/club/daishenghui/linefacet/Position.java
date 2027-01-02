package club.daishenghui.linefacet;
import android.Manifest;import android.app.Activity;import android.content.*;import android.content.pm.PackageManager;import android.location.*;import android.os.*;import java.util.*;

/**
 * Where the phone is. The service reports it to the server the user has signed in to for as long as it runs, together with
 * the phone's IP addresses (see report()); the server decides what to do with it. During a call to the emergency services
 * it is looked up continuously and also shown on the screen.
 */
final class Position {
    /** The app can only be used with location allowed and switched on. */
    static final int REQUEST=9,REQUEST_ALWAYS=10;private static final long FRESH=30_000,OLD=10*60_000,EVERY=5*60_000;
    private static final Handler ui=new Handler(Looper.getMainLooper());private static Context app;private static boolean serving,urgent,beidou,bestBeidou;private static long every;private static Location best,named;private static String address="",problem="";private static long checked;private static boolean ok;
    private Position(){}
    private static LocationManager manager(Context c){return (LocationManager)c.getSystemService(Context.LOCATION_SERVICE);}
    static boolean urgent(){return urgent;}
    static boolean allowed(Context c){return c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED;}
    /** Satellite positioning where the phone has it, otherwise any location service. */
    static boolean on(Context c){
        LocationManager m=manager(c);if(m==null)return false;try{if(c.getPackageManager().hasSystemFeature(PackageManager.FEATURE_LOCATION_GPS)&&m.getAllProviders().contains(LocationManager.GPS_PROVIDER))return m.isProviderEnabled(LocationManager.GPS_PROVIDER);return m.isProviderEnabled(LocationManager.NETWORK_PROVIDER);}catch(RuntimeException e){return false;}
    }
    /** Asked several times a second, so the answer is kept for a moment. */
    static boolean ready(Context c){long now=SystemClock.elapsedRealtime();if(checked==0||now-checked>900){checked=now;ok=allowed(c)&&on(c);}return ok;}
    static void recheck(){checked=0;}
    /** Android stops asking after two refusals; then only the settings page is left. */
    static void ask(Activity a){
        SharedPreferences p=a.getSharedPreferences("linefacet",Context.MODE_PRIVATE);if(p.getBoolean("location_asked",false)&&!a.shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION)){KeepAlive.details(a);return;}
        p.edit().putBoolean("location_asked",true).apply();a.requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,Manifest.permission.ACCESS_COARSE_LOCATION},REQUEST);
    }
    /** Needed only to be located after a restart of the phone, before the app has been opened. */
    static boolean always(Context c){return Build.VERSION.SDK_INT<29||c.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION)==PackageManager.PERMISSION_GRANTED;}
    static void askAlways(Activity a){if(Build.VERSION.SDK_INT>=29)a.requestPermissions(new String[]{Manifest.permission.ACCESS_BACKGROUND_LOCATION},REQUEST_ALWAYS);}
    static void turnOn(Activity a){try{a.startActivity(new Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS));}catch(ActivityNotFoundException e){KeepAlive.details(a);}}

    private static final LocationListener listener=new LocationListener(){
        @Override public void onLocationChanged(Location l){take(l,LocationManager.GPS_PROVIDER.equals(l.getProvider())&&beidou);}
        @Override public void onProviderEnabled(String p){}
        @Override public void onProviderDisabled(String p){}
        @SuppressWarnings("deprecation") @Override public void onStatusChanged(String p,int s,Bundle b){}
    };
    /** Android chooses the satellites itself; it only tells which ones were used. */
    private static final GnssStatus.Callback satellites=new GnssStatus.Callback(){
        @Override public void onSatelliteStatusChanged(GnssStatus s){boolean used=false;for(int i=0;i<s.getSatelliteCount();i++)used|=s.usedInFix(i)&&s.getConstellationType(i)==GnssStatus.CONSTELLATION_BEIDOU;beidou=used;}
    };
    /** The service is running: a new position every few minutes. */
    static void serve(Context c,boolean on){serving=on;apply(c,on);}
    /** Call as often as you like. on: an emergency number is on the screen or being called, so every second counts. */
    static void follow(Context c,boolean on){if(on!=urgent){urgent=on;apply(c,false);}}
    /** again: also when nothing has changed, because Android may have stopped the updates while the app was not open. */
    private static void apply(Context c,boolean again){
        LocationManager m=manager(c);long wanted=urgent?1000:serving?EVERY:0;if(m==null||wanted==every&&!again)return;app=c.getApplicationContext();
        try{
            m.removeUpdates(listener);m.unregisterGnssStatusCallback(satellites);every=0;if(wanted==0){best=named=null;address="";return;}if(!allowed(c))return;every=wanted;problem="";
            for(String p:new String[]{LocationManager.GPS_PROVIDER,LocationManager.NETWORK_PROVIDER})if(m.getAllProviders().contains(p)){Location l=m.getLastKnownLocation(p);if(l!=null&&age(l)<OLD)take(l,false);m.requestLocationUpdates(p,wanted,0,listener,Looper.getMainLooper());}
            m.registerGnssStatusCallback(satellites,ui);
        }catch(SecurityException|IllegalArgumentException e){problem="无法获取位置";AppLog.w("无法获取位置",e);}
    }
    private static long age(Location l){return (SystemClock.elapsedRealtimeNanos()-l.getElapsedRealtimeNanos())/1_000_000;}
    /** Pure rule, see PositionTest: a fix with BeiDou wins unless it is clearly worse; a fix older than stale gives way. */
    static boolean better(boolean beidou,float accuracy,boolean oldBeidou,float oldAccuracy,long oldAge,long stale){
        if(oldAge>stale)return true;if(beidou!=oldBeidou)return beidou?accuracy<=oldAccuracy*1.5f:accuracy*1.5f<oldAccuracy;return accuracy<=oldAccuracy;
    }
    private static void take(Location l,boolean withBeidou){
        if(every==0||best!=null&&best.distanceTo(l)<=best.getAccuracy()+l.getAccuracy()&&!better(withBeidou,l.getAccuracy(),bestBeidou,best.getAccuracy(),age(best),urgent?FRESH:EVERY*4/5))return;best=l;bestBeidou=withBeidou;PhoneService.report(false);
        if(named!=null&&named.distanceTo(l)<Math.max(30,l.getAccuracy()/2))return;named=l;
        // Tencent location service when this build has its key, else the phone's own address service (some phones have none).
        if(Locations.hasKey()||Geocoder.isPresent())new Thread(()->{String found="";if(Locations.hasKey()){String[] t=Locations.tencent(l.getLatitude(),l.getLongitude());if(t!=null)found=t[1].isEmpty()?t[0]:t[1]+(t[0].isEmpty()||t[1].contains(t[0])?"":"（"+t[0]+"）");}else try{List<Address> a=new Geocoder(app,Locale.CHINA).getFromLocation(l.getLatitude(),l.getLongitude(),1);if(a!=null&&!a.isEmpty()&&a.get(0).getAddressLine(0)!=null)found=a.get(0).getAddressLine(0);}catch(Exception e){AppLog.w("无法查询地址："+e.getClass().getSimpleName());}String text=found;ui.post(()->{if(every==0)return;address=text;PhoneService.report(false);});},"linefacet-address").start();
    }
    /** For reading out to the operator. */
    static String text(){
        if(best==null)return problem.isEmpty()?"正在确定您的位置…":problem;Location l=best;
        return (address.isEmpty()?"":"您在："+address+" 附近\n")+coordinates(l.getLatitude(),l.getLongitude())+"\n误差约 "+Math.round(l.getAccuracy())+" 米"+(bestBeidou?" · 北斗":"")+(age(l)>FRESH*2?" · "+age(l)/60000+" 分钟前":"");
    }
    static String coordinates(double lat,double lon){return String.format(Locale.ROOT,"%s %.5f，%s %.5f",lat<0?"南纬":"北纬",Math.abs(lat),lon<0?"西经":"东经",Math.abs(lon));}
    /**
     * X-LineFacet-Location: state is on, searching, off (switched off by the user) or denied. Coordinates are WGS-84, acc in
     * metres, time in UTC, src beidou, gnss or network, addr percent-encoded UTF-8 when the phone could find it.
     */
    static String report(Context c){
        if(!allowed(c))return "state=denied";if(!on(c))return "state=off";Location l=best;if(l==null)return "state=searching";
        return report(l.getLatitude(),l.getLongitude(),l.getAccuracy(),l.getTime(),bestBeidou?"beidou":LocationManager.GPS_PROVIDER.equals(l.getProvider())?"gnss":"network",address);
    }
    static String report(double lat,double lon,float accuracy,long time,String source,String address){
        java.text.SimpleDateFormat f=new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'",Locale.ROOT);f.setTimeZone(TimeZone.getTimeZone("UTC"));
        String s=String.format(Locale.ROOT,"state=on;lat=%.6f;lon=%.6f;acc=%d;time=%s;src=%s",lat,lon,Math.max(1,Math.min(999999,Math.round(accuracy))),f.format(new Date(time)),source);if(address.isEmpty())return s;
        // Kept short, so that a registration still fits into one UDP packet.
        StringBuilder a=new StringBuilder();for(byte b:address.substring(0,Math.min(40,address.length())).getBytes(java.nio.charset.StandardCharsets.UTF_8)){int v=b&255;if(v<128&&Character.isLetterOrDigit(v))a.append((char)v);else a.append(String.format(Locale.ROOT,"%%%02X",v));}return s+";addr="+a;
    }
    /** X-Device-Info, which the server already understands: this phone's addresses, plus its model when the user agreed to that. */
    static String network(Context c){
        String v4="",v6="";try{android.net.ConnectivityManager m=(android.net.ConnectivityManager)c.getSystemService(Context.CONNECTIVITY_SERVICE);android.net.LinkProperties p=m.getLinkProperties(m.getActiveNetwork());
            if(p!=null)for(android.net.LinkAddress x:p.getLinkAddresses()){java.net.InetAddress i=x.getAddress();if(i.isLoopbackAddress()||i.isLinkLocalAddress())continue;String t=i.getHostAddress();if(i instanceof java.net.Inet4Address){if(v4.isEmpty())v4=t;}else if(v6.isEmpty())v6=t.replaceFirst("%.*","");}
        }catch(RuntimeException e){AppLog.w("无法读取本机 IP",e);}
        List<String> out=new ArrayList<>();if(DeviceReport.enabled(c)){out.add("brand="+plain(Build.BRAND));out.add("model="+plain(Build.MODEL));}
        // System and version always go along: the server refuses clients below its minimum version (V26.12.292000+).
        out.add("os=Android "+plain(Build.VERSION.RELEASE));out.add("app="+BuildConfig.VERSION_NAME);
        if(!v4.isEmpty())out.add("ipv4="+v4);if(!v6.isEmpty())out.add("ipv6="+v6);return android.text.TextUtils.join("; ",out);
    }
    private static String plain(String s){String x=s.replaceAll("[;\\p{Cntrl}]"," ").trim();return x.substring(0,Math.min(40,x.length()));}
    /** RFC 5870, for the Geolocation header; "" while the position is unknown. */
    static String uri(){return best==null?"":uri(best.getLatitude(),best.getLongitude(),best.getAccuracy());}
    static String uri(double lat,double lon,float accuracy){return String.format(Locale.ROOT,"geo:%.6f,%.6f;u=%d",lat,lon,Math.max(1,Math.min(999999,Math.round(accuracy))));}
}
