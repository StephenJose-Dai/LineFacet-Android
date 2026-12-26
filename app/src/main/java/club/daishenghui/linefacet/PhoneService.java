package club.daishenghui.linefacet;
import android.app.*;import android.content.*;import android.media.*;import android.os.*;
import com.chaquo.python.*;import com.chaquo.python.android.AndroidPlatform;
import org.json.*;import android.view.*;import java.util.concurrent.*;

public final class PhoneService extends Service {
    public static volatile PhoneService instance;
    public static volatile JSONObject snapshot=new JSONObject();
    private final ScheduledExecutorService worker=Executors.newSingleThreadScheduledExecutor();
    private PyObject bridge;private volatile boolean closing;private String lastShown="";private int lastError=0;
    /** One-time text for the screen, e.g. why a command failed. */
    static volatile String problem="";
    private volatile boolean configured=false,networkLost=false;private PowerManager.WakeLock cpu;private android.net.wifi.WifiManager.WifiLock wifi;private volatile android.net.Network network;
    private AudioManager audio;private MediaPlayer ringtone,messageTone;private String ringId="";private final java.util.Set<String> alertedSms=new java.util.HashSet<>();private boolean speaker=false;private int oldMode=AudioManager.MODE_NORMAL;private boolean inCall=false;
    private static int visibleActivities;
    static void activityStarted(){visibleActivities++;}
    static void activityStopped(){visibleActivities=Math.max(0,visibleActivities-1);}
    private final Handler ui=new Handler(Looper.getMainLooper());
    private CallIsland overlay;private WindowManager windows;
    private final Runnable overlayTick=new Runnable(){public void run(){if(!closing){syncOverlay();ui.postDelayed(this,250);}}};
    private void syncOverlay(){
        JSONObject s=snapshot;
        boolean enabled=getSharedPreferences("linefacet",MODE_PRIVATE).getBoolean("call_island_overlay",false);
        KeyguardManager kg=getSystemService(KeyguardManager.class);PowerManager pm=getSystemService(PowerManager.class);
        boolean show=enabled&&visibleActivities==0&&CallIsland.visibleFor(s.optString("state"))&&android.provider.Settings.canDrawOverlays(this)&&pm!=null&&pm.isInteractive()&&kg!=null&&!kg.isKeyguardLocked();
        if(!show){removeOverlay();return;}
        if(overlay==null){try{
            windows=(WindowManager)getSystemService(WINDOW_SERVICE);float d=getResources().getDisplayMetrics().density;
            CallIsland v=new CallIsland(this);v.update(s);v.setOnClickListener(w->{try{startActivity(new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_SINGLE_TOP|Intent.FLAG_ACTIVITY_CLEAR_TOP).putExtra("open_dialer",true));}catch(Exception ignored){}});
            WindowManager.LayoutParams lp=new WindowManager.LayoutParams((int)(174*d+.5f),(int)(44*d+.5f),Build.VERSION.SDK_INT>=26?WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY:WindowManager.LayoutParams.TYPE_PHONE,WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE|WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,android.graphics.PixelFormat.TRANSLUCENT);
            lp.gravity=Gravity.TOP|Gravity.CENTER_HORIZONTAL;lp.y=(int)(6*d+.5f);if(Build.VERSION.SDK_INT>=28)lp.layoutInDisplayCutoutMode=WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER;windows.addView(v,lp);overlay=v;
        }catch(RuntimeException ignored){return;}}
        overlay.update(s);
    }
    private void removeOverlay(){if(overlay!=null){try{windows.removeViewImmediate(overlay);}catch(RuntimeException ignored){}overlay=null;}}
    private static final String CHANNEL="linefacet_status",CALL_CHANNEL="linefacet_call",SMS_CHANNEL="linefacet_sms";
    @Override public void onCreate(){super.onCreate();instance=this;audio=(AudioManager)getSystemService(AUDIO_SERVICE);channels();watchNetwork();ui.post(overlayTick);}
    /** The connection itself runs as "special use", which may start at boot; the microphone type is added whenever Android allows it. */
    private boolean promote(){
        Notification n=notification(snapshot);
        try{
            if(Build.VERSION.SDK_INT<30){startForeground(11,n);return true;}
            int mic=android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;if(Build.VERSION.SDK_INT<34){startForeground(11,n,mic);return true;}
            int keep=android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE;
            if(checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)==android.content.pm.PackageManager.PERMISSION_GRANTED)try{startForeground(11,n,keep|mic);return true;}catch(SecurityException ignored){}
            startForeground(11,n,keep);return true;
        }catch(IllegalStateException|SecurityException e){android.util.Log.w("LineFacet","系统不允许常驻："+e.getMessage());return false;}
    }
    /** Without these the CPU and Wi-Fi sleep with the screen off, and calls and messages arrive late or not at all. */
    void holdAwake(){
        boolean on=!closing&&(inCall||KeepAlive.enabled(this));
        if(cpu==null){cpu=((PowerManager)getSystemService(POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"linefacet:sip");cpu.setReferenceCounted(false);wifi=((android.net.wifi.WifiManager)getApplicationContext().getSystemService(WIFI_SERVICE)).createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF,"linefacet:sip");wifi.setReferenceCounted(false);}
        if(on!=cpu.isHeld()){if(on){cpu.acquire();wifi.acquire();}else{cpu.release();if(wifi.isHeld())wifi.release();}}
    }
    private final android.net.ConnectivityManager.NetworkCallback networkCallback=new android.net.ConnectivityManager.NetworkCallback(){
        @Override public void onAvailable(android.net.Network n){boolean changed=networkLost||network!=null&&!n.equals(network);network=n;networkLost=false;if(changed&&configured)command("reconnect",new JSONArray());}
        @Override public void onLost(android.net.Network n){if(n.equals(network))networkLost=true;}
    };
    private void watchNetwork(){try{android.net.ConnectivityManager m=(android.net.ConnectivityManager)getSystemService(CONNECTIVITY_SERVICE);networkLost=m.getActiveNetwork()==null;m.registerDefaultNetworkCallback(networkCallback);}catch(RuntimeException e){android.util.Log.w("LineFacet","无法监听网络变化",e);}}
    @Override public void onTaskRemoved(Intent root){super.onTaskRemoved(root);KeepAlive.schedule(this,3000);}

    private void channels(){if(Build.VERSION.SDK_INT>=26){NotificationManager nm=getSystemService(NotificationManager.class);NotificationChannel c=new NotificationChannel(CHANNEL,"SIP 连接",NotificationManager.IMPORTANCE_LOW);nm.createNotificationChannel(c);NotificationChannel call=new NotificationChannel(CALL_CHANNEL,"来电",NotificationManager.IMPORTANCE_HIGH);call.setSound(null,null);nm.createNotificationChannel(call);NotificationChannel sms=new NotificationChannel(SMS_CHANNEL,"短信提醒",NotificationManager.IMPORTANCE_DEFAULT);sms.setSound(null,null);nm.createNotificationChannel(sms);}}
    @Override public int onStartCommand(Intent intent,int flags,int id){
        String action=intent==null?"":intent.getAction();
        if(!promote()&&!configured){stopSelf();return START_NOT_STICKY;}
        if("STOP".equals(action)){disconnectAndStop();return START_NOT_STICKY;}
        // Sent whenever the app is opened: promote() above regains microphone access for calls in the background.
        if("FOREGROUND".equals(action)&&configured)return sticky();
        if("ANSWER".equals(action)&&configured){command("answer",new JSONArray());return sticky();}
        if("HANGUP".equals(action)&&configured){command("hangup",new JSONArray());return sticky();}
        JSONObject config=null;
        try{if(intent!=null&&intent.hasExtra("config"))config=new JSONObject(intent.getStringExtra("config"));else if(!configured&&KeepAlive.online(this))config=KeepAlive.account(this);}catch(JSONException e){fail(e);}
        if(config==null&&!configured){stopForeground(true);stopSelf();return START_NOT_STICKY;}
        if(config!=null){configured=true;KeepAlive.online(this,true);}holdAwake();
        if(!started){started=true;worker.execute(()->{try{if(!Python.isStarted())Python.start(new AndroidPlatform(this));bridge=Python.getInstance().getModule("android_phone").callAttr("Bridge",getFilesDir().getAbsolutePath());}catch(Exception e){error(e);}});worker.scheduleWithFixedDelay(this::poll,0,350,TimeUnit.MILLISECONDS);}
        if(config!=null)command("connect",new JSONArray().put(config));
        return sticky();
    }
    private boolean started;
    private int sticky(){return KeepAlive.enabled(this)?START_STICKY:START_NOT_STICKY;}
    public void command(String name,JSONArray args){if(closing)return;worker.execute(()->{try{if(bridge==null)throw new IllegalStateException("SIP 引擎未启动");bridge.callAttr("submit",name,args.toString());}catch(Exception e){fail(e);}});}
    private void fail(Exception e){problem=e.getMessage()==null?e.getClass().getSimpleName():e.getMessage();error(e);}
    private void error(Exception e){try{JSONObject s=new JSONObject(snapshot.toString());s.put("detail",e.getMessage());snapshot=s;}catch(Exception ignored){}}
    private void poll(){if(bridge==null||closing)return;try{JSONObject s=new JSONObject(bridge.callAttr("snapshot").toString());snapshot=s;ui.post(()->{if(!closing){syncRing(s.optString("state"));notifyMessages(s);}});JSONObject problems=s.optJSONObject("error");if(problems!=null&&problems.optInt("id")!=lastError){lastError=problems.optInt("id");problem=problems.optString("text");}String state=s.optString("state"),shown=state+"|"+s.optString("peer")+"|"+s.optBoolean("retrying");if(!lastShown.equals(shown)){lastShown=shown;new Handler(Looper.getMainLooper()).post(()->{if(closing)return;routeFor(state);NotificationManager nm=getSystemService(NotificationManager.class);if("ringing".equals(state)){nm.notify(12,notification(s));}else{nm.cancel(12);nm.notify(11,notification(s));}});}}catch(Exception e){error(e);}}
    private void syncRing(String state){String id=ToneLibrary.selected(this,ToneLibrary.RING);boolean should="ringing".equals(state)&&ToneLibrary.audible(this)&&!"silent".equals(id);if(!should){ToneLibrary.release(ringtone);ringtone=null;ringId="";return;}if(id.equals(ringId))return;ToneLibrary.release(ringtone);ringtone=null;ringId=id;try{ringtone=ToneLibrary.play(this,ToneLibrary.RING,id,true);}catch(Exception e){android.util.Log.w("LineFacet","无法播放来电铃声",e);}}
    private void notifyMessages(JSONObject s){JSONArray a=s.optJSONArray("incoming_events");if(a==null)return;JSONObject newest=null;int count=0;java.util.Set<String> current=new java.util.HashSet<>();for(int i=0;i<a.length();i++){JSONObject m=a.optJSONObject(i);if(m==null)continue;String id=m.optString("id");if(id.isEmpty())continue;current.add(id);if(alertedSms.add(id)){newest=m;count++;}}alertedSms.retainAll(current);if(newest==null)return;
        NotificationManager nm=getSystemService(NotificationManager.class);String peer=newest.optString("source");Intent open=new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP|Intent.FLAG_ACTIVITY_CLEAR_TOP).putExtra("open_sms",true).putExtra("sms_peer",peer);Notification.Builder b=Build.VERSION.SDK_INT>=26?new Notification.Builder(this,SMS_CHANNEL):new Notification.Builder(this);b.setSmallIcon(android.R.drawable.sym_action_email).setContentTitle("LineFacet · 新短信"+(count>1?"（"+count+"条）":"")).setContentText(peer+"："+newest.optString("text")).setCategory(Notification.CATEGORY_MESSAGE).setVisibility(Notification.VISIBILITY_PRIVATE).setAutoCancel(true).setContentIntent(PendingIntent.getActivity(this,30,open,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE));try{nm.notify(13,b.build());}catch(SecurityException ignored){}
        if(ToneLibrary.audible(this)&&!CallIsland.visibleFor(s.optString("state"))){ToneLibrary.release(messageTone);messageTone=null;try{messageTone=ToneLibrary.play(this,ToneLibrary.SMS,ToneLibrary.selected(this,ToneLibrary.SMS),false);if(messageTone!=null)messageTone.setOnCompletionListener(p->{if(messageTone==p){ToneLibrary.release(p);messageTone=null;}});}catch(Exception e){android.util.Log.w("LineFacet","无法播放短信提示音",e);}}
    }
    private void routeFor(String state){if(closing)return;if(CallIsland.visibleFor(state)){ToneLibrary.release(messageTone);messageTone=null;}
        boolean call=state.equals("dialing")||state.equals("active");if(call&&!inCall){oldMode=audio.getMode();inCall=true;audio.setMode(AudioManager.MODE_IN_COMMUNICATION);audio.setSpeakerphoneOn(speaker);}else if(!call&&inCall){inCall=false;speaker=false;audio.setSpeakerphoneOn(false);audio.setMode(oldMode);}holdAwake();}
    public boolean speakerEnabled(){return speaker;}
    public boolean toggleSpeaker(){if(!inCall)return speaker;speaker=!speaker;audio.setSpeakerphoneOn(speaker);return speaker;}
    private PendingIntent action(String a,int request){return PendingIntent.getService(this,request,new Intent(this,PhoneService.class).setAction(a),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);}
    private PendingIntent openCall(){return PendingIntent.getActivity(this,5,new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("open_dialer",true),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);}
    /** Describes the present only; how the last call ended belongs in the call history. */
    private String summary(JSONObject s){
        String peer=CallScreen.shortNumber(s.optString("peer")),user=getSharedPreferences("linefacet",MODE_PRIVATE).getString("user","");
        switch(s.optString("state","registering")){
            case "active":case "dialing":return "通话中"+(peer.isEmpty()?"":" · "+peer);
            case "ringing":return "来电，点击接听";
            case "ready":return "在线"+(user.isEmpty()?"":" · "+user);
            case "registering":return "正在连接…";
            default:return s.optBoolean("retrying")?"离线，正在自动重连":"离线";
        }
    }
    private Notification notification(JSONObject s){String st=s.optString("state","offline");boolean ringing=st.equals("ringing");Notification.Builder b=Build.VERSION.SDK_INT>=26?new Notification.Builder(this,ringing?CALL_CHANNEL:CHANNEL):new Notification.Builder(this);b.setSmallIcon(android.R.drawable.sym_call_incoming).setContentTitle(ringing?"LineFacet 来电 · "+CallScreen.shortNumber(s.optString("peer")):"LineFacet").setContentText(summary(s)).setOngoing(true).setContentIntent(PendingIntent.getActivity(this,1,new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("open_dialer",CallIsland.visibleFor(st)),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE));if(ringing){b.setCategory(Notification.CATEGORY_CALL).setVisibility(Notification.VISIBILITY_PUBLIC).setFullScreenIntent(openCall(),true).addAction(new Notification.Action.Builder(android.R.drawable.sym_call_incoming,"接听",action("ANSWER",2)).build());}if(ringing||st.equals("active")||st.equals("dialing"))b.addAction(new Notification.Action.Builder(android.R.drawable.sym_call_missed,"结束",action("HANGUP",3)).build());else b.addAction(new Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel,"断开",action("STOP",4)).build());return b.build();}
    /** The user signed out: stay offline until the next registration. */
    public void disconnectAndStop(){if(closing)return;closing=true;KeepAlive.online(this,false);ui.removeCallbacks(overlayTick);removeOverlay();ToneLibrary.release(ringtone);ringtone=null;ToneLibrary.release(messageTone);messageTone=null;worker.execute(()->{try{if(bridge!=null)bridge.callAttr("shutdown");}catch(Exception ignored){}finally{new Handler(Looper.getMainLooper()).post(()->{stopForeground(true);stopSelf();});}});}
    @Override public void onDestroy(){closing=true;holdAwake();try{((android.net.ConnectivityManager)getSystemService(CONNECTIVITY_SERVICE)).unregisterNetworkCallback(networkCallback);}catch(RuntimeException ignored){}KeepAlive.schedule(this,3000);ui.removeCallbacks(overlayTick);removeOverlay();VoiceLevels.clear(true);VoiceLevels.clear(false);instance=null;ToneLibrary.release(ringtone);ringtone=null;ToneLibrary.release(messageTone);messageTone=null;if(inCall){audio.setSpeakerphoneOn(false);audio.setMode(oldMode);}getSystemService(NotificationManager.class).cancel(12);worker.shutdown();try{snapshot=new JSONObject(snapshot.toString()).put("state","offline").put("detail","未注册").put("peer","").put("timer",0).put("incoming_events",new JSONArray());}catch(Exception ignored){}super.onDestroy();}
    @Override public IBinder onBind(Intent i){return null;}
}
