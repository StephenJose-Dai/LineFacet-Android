package club.daishenghui.linefacet;
import android.app.*;import android.content.*;import android.media.*;import android.os.*;
import com.chaquo.python.*;import com.chaquo.python.android.AndroidPlatform;
import org.json.*;import android.view.*;import java.util.concurrent.*;

public final class PhoneService extends Service {
    public static volatile PhoneService instance;
    public static volatile JSONObject snapshot=new JSONObject();
    private final ScheduledExecutorService worker=Executors.newSingleThreadScheduledExecutor();
    private PyObject bridge;private volatile boolean closing;private String lastState="",lastPeer="";
    private AudioManager audio;private Ringtone ringtone;private boolean speaker=false;private int oldMode=AudioManager.MODE_NORMAL;private boolean inCall=false;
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
    private static final String CHANNEL="linefacet_status",CALL_CHANNEL="linefacet_call";
    @Override public void onCreate(){super.onCreate();instance=this;audio=(AudioManager)getSystemService(AUDIO_SERVICE);channels();ui.post(overlayTick);}
    private void channels(){if(Build.VERSION.SDK_INT>=26){NotificationManager nm=getSystemService(NotificationManager.class);NotificationChannel c=new NotificationChannel(CHANNEL,"SIP 连接",NotificationManager.IMPORTANCE_LOW);nm.createNotificationChannel(c);NotificationChannel call=new NotificationChannel(CALL_CHANNEL,"来电",NotificationManager.IMPORTANCE_HIGH);call.setSound(null,null);nm.createNotificationChannel(call);}}
    @Override public int onStartCommand(Intent intent,int flags,int id){
        String action=intent==null?"":intent.getAction();
        startForeground(11,notification(snapshot));
        if("STOP".equals(action)){disconnectAndStop();return START_NOT_STICKY;}
        if("ANSWER".equals(action)){command("answer",new JSONArray());return START_NOT_STICKY;}
        if("HANGUP".equals(action)){command("hangup",new JSONArray());return START_NOT_STICKY;}
        if(!started){started=true;worker.execute(()->{try{if(!Python.isStarted())Python.start(new AndroidPlatform(this));bridge=Python.getInstance().getModule("android_phone").callAttr("Bridge",getFilesDir().getAbsolutePath());}catch(Exception e){error(e);}});worker.scheduleWithFixedDelay(this::poll,0,350,TimeUnit.MILLISECONDS);}
        if(intent!=null&&intent.hasExtra("config")){try{command("connect",new JSONArray().put(new JSONObject(intent.getStringExtra("config"))));}catch(JSONException e){error(e);}}
        return START_NOT_STICKY;
    }
    private boolean started;
    public void command(String name,JSONArray args){if(closing)return;worker.execute(()->{try{if(bridge==null)throw new IllegalStateException("SIP 引擎未启动");bridge.callAttr("submit",name,args.toString());}catch(Exception e){error(e);}});}
    private void error(Exception e){try{JSONObject s=new JSONObject(snapshot.toString());s.put("detail",e.getMessage());snapshot=s;}catch(Exception ignored){}}
    private void poll(){if(bridge==null||closing)return;try{JSONObject s=new JSONObject(bridge.callAttr("snapshot").toString());snapshot=s;String state=s.optString("state"),peer=s.optString("peer");if(!lastState.equals(state)||!lastPeer.equals(peer)){lastState=state;lastPeer=peer;new Handler(Looper.getMainLooper()).post(()->{routeFor(state);NotificationManager nm=getSystemService(NotificationManager.class);if("ringing".equals(state)){nm.notify(12,notification(s));}else{nm.cancel(12);nm.notify(11,notification(s));}});}}catch(Exception e){error(e);}}
    private void routeFor(String state){if(closing)return;if("ringing".equals(state)){if(ringtone==null)try{ringtone=RingtoneManager.getRingtone(this,RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE));ringtone.play();}catch(Exception ignored){}}else if(ringtone!=null){ringtone.stop();ringtone=null;}
        boolean call=state.equals("dialing")||state.equals("active");if(call&&!inCall){oldMode=audio.getMode();inCall=true;audio.setMode(AudioManager.MODE_IN_COMMUNICATION);audio.setSpeakerphoneOn(speaker);}else if(!call&&inCall){inCall=false;audio.setSpeakerphoneOn(false);audio.setMode(oldMode);}}
    public boolean speakerEnabled(){return speaker;}
    public boolean toggleSpeaker(){speaker=!speaker;audio.setSpeakerphoneOn(speaker);return speaker;}
    private PendingIntent action(String a,int request){return PendingIntent.getService(this,request,new Intent(this,PhoneService.class).setAction(a),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);}
    private Notification notification(JSONObject s){String st=s.optString("state","offline");boolean ringing=st.equals("ringing");Notification.Builder b=Build.VERSION.SDK_INT>=26?new Notification.Builder(this,ringing?CALL_CHANNEL:CHANNEL):new Notification.Builder(this);b.setSmallIcon(android.R.drawable.sym_call_incoming).setContentTitle(ringing?"LineFacet 来电 · "+s.optString("peer"):"LineFacet").setContentText(s.optString("detail","SIP 正在启动")).setOngoing(true).setContentIntent(PendingIntent.getActivity(this,1,new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE));if(ringing){b.setCategory(Notification.CATEGORY_CALL).addAction(new Notification.Action.Builder(android.R.drawable.sym_call_incoming,"接听",action("ANSWER",2)).build());}if(ringing||st.equals("active")||st.equals("dialing"))b.addAction(new Notification.Action.Builder(android.R.drawable.sym_call_missed,"结束",action("HANGUP",3)).build());else b.addAction(new Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel,"断开",action("STOP",4)).build());return b.build();}
    public void disconnectAndStop(){if(closing)return;closing=true;ui.removeCallbacks(overlayTick);removeOverlay();worker.execute(()->{try{if(bridge!=null)bridge.callAttr("shutdown");}catch(Exception ignored){}finally{new Handler(Looper.getMainLooper()).post(()->{stopForeground(true);stopSelf();});}});}
    @Override public void onDestroy(){closing=true;ui.removeCallbacks(overlayTick);removeOverlay();VoiceLevels.clear(true);VoiceLevels.clear(false);instance=null;if(ringtone!=null)ringtone.stop();if(inCall){audio.setSpeakerphoneOn(false);audio.setMode(oldMode);}getSystemService(NotificationManager.class).cancel(12);worker.shutdown();try{snapshot=new JSONObject(snapshot.toString()).put("state","offline").put("detail","未注册").put("peer","").put("timer",0);}catch(Exception ignored){}super.onDestroy();}
    @Override public IBinder onBind(Intent i){return null;}
}
