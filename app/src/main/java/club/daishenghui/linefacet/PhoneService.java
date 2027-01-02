package club.daishenghui.linefacet;
import android.app.*;import android.content.*;import android.media.*;import android.os.*;
import com.chaquo.python.*;import com.chaquo.python.android.AndroidPlatform;
import org.json.*;import android.view.*;import java.util.concurrent.*;

public final class PhoneService extends Service {
    public static volatile PhoneService instance;
    public static volatile JSONObject snapshot=new JSONObject();
    private final ScheduledExecutorService worker=Executors.newSingleThreadScheduledExecutor();
    private volatile PyObject bridge;/** Commands do not wait for the regular reading of the state. */private final ExecutorService quick=Executors.newSingleThreadExecutor();private volatile boolean closing;private String lastShown="",lastState="";private boolean vibrating;private PowerManager.WakeLock screen;private int lastError=0;
    /** One-time text for the screen, e.g. why a command failed. */
    static volatile String problem="";
    private volatile boolean configured=false,networkLost=false;private PowerManager.WakeLock cpu;private android.net.wifi.WifiManager.WifiLock wifi;private volatile android.net.Network network;
    private AudioManager audio;private MediaPlayer ringtone,messageTone,waitTone;private String ringId="",ringPeer="",waitPeer="";private final java.util.Set<String> alertedSms=new java.util.HashSet<>();private boolean speaker=false;private int oldMode=AudioManager.MODE_NORMAL;private boolean inCall=false;
    private static int visibleActivities;
    /** The old connection is still being closed; a new start would be lost. */
    static boolean ending(){PhoneService s=instance;return s!=null&&s.closing;}
    static void activityStarted(){visibleActivities++;}
    static void activityStopped(){visibleActivities=Math.max(0,visibleActivities-1);}
    private final Handler ui=new Handler(Looper.getMainLooper());
    private CallIsland overlay;private WindowManager windows;
    private final Runnable overlayTick=new Runnable(){public void run(){if(!closing){syncOverlay();syncNotice();String st=snapshot.optString("state");ui.postDelayed(this,"active".equals(st)||"ringing".equals(st)||"dialing".equals(st)?250:1000);}}};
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
    private static final String CHANNEL="linefacet_status",CALL_CHANNEL="linefacet_call_2",SMS_CHANNEL="linefacet_sms";
    @Override public void onCreate(){super.onCreate();instance=this;audio=(AudioManager)getSystemService(AUDIO_SERVICE);channels();watchNetwork();registerReceiver(locationSwitch,new IntentFilter(android.location.LocationManager.PROVIDERS_CHANGED_ACTION));ui.post(overlayTick);}
    /** The connection itself runs as "special use", which may start at boot; the microphone type is added whenever Android allows it. */
    private boolean promote(){
        Notification n=notification(resting(snapshot));
        try{
            if(Build.VERSION.SDK_INT<30){startForeground(11,n);return true;}
            int place=Position.allowed(this)?android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION:0;
            int mic=android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;if(Build.VERSION.SDK_INT<34){startForeground(11,n,mic|place);return true;}
            int keep=android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE;
            if(checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=android.content.pm.PackageManager.PERMISSION_GRANTED)mic=0;
            // After a restart of the phone Android may refuse the microphone, the position or both until the app is opened.
            for(int extra:new int[]{mic|place,place,mic})if(extra!=0)try{startForeground(11,n,keep|extra);return true;}catch(SecurityException ignored){}
            startForeground(11,n,keep);return true;
        }catch(IllegalStateException|SecurityException e){AppLog.w("系统不允许常驻："+e.getMessage());return false;}
    }
    /** Without these the CPU and Wi-Fi sleep with the screen off, and calls and messages arrive late or not at all. */
    void holdAwake(){
        boolean on=!closing&&(inCall||KeepAlive.enabled(this));
        if(cpu==null){cpu=((PowerManager)getSystemService(POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"linefacet:sip");cpu.setReferenceCounted(false);wifi=((android.net.wifi.WifiManager)getApplicationContext().getSystemService(WIFI_SERVICE)).createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF,"linefacet:sip");wifi.setReferenceCounted(false);}
        if(on!=cpu.isHeld()){if(on){cpu.acquire();wifi.acquire();}else{cpu.release();if(wifi.isHeld())wifi.release();}}
    }
    private final android.net.ConnectivityManager.NetworkCallback networkCallback=new android.net.ConnectivityManager.NetworkCallback(){
        @Override public void onAvailable(android.net.Network n){boolean changed=networkLost||network!=null&&!n.equals(network);network=n;networkLost=false;if(changed&&configured){report(true);command("reconnect",new JSONArray());}}
        @Override public void onLost(android.net.Network n){if(n.equals(network))networkLost=true;}
    };
    private String reported="",place="";private long reportedAt;
    /** Position and addresses for the server. Without force only what is new, and not more often than needed. */
    static void report(boolean force){PhoneService s=instance;if(s!=null&&s.configured&&!s.closing)s.ui.post(()->s.sendReport(force));}
    private void sendReport(boolean force){
        if(closing)return;String now=Position.report(this),net=Position.network(this),all=net+"\n"+now;long time=SystemClock.elapsedRealtime();
        if(!force&&(all.equals(reported)||now.startsWith("state=on")&&place.startsWith("state=on")&&time-reportedAt<(Position.urgent()?10_000:60_000)))return;
        reported=all;place=now;reportedAt=time;command("report",new JSONArray().put(net).put(now).put(!inCall||Position.urgent()));// Not in the middle of an ordinary call.
    }
    /** Without location the phone is offline: no calls and no messages. The account is kept to connect again as soon as location is back. */
    private boolean located=true;private volatile boolean suspended;private JSONObject account;
    private void checkLocation(){
        if(closing||!configured)return;boolean on=Position.allowed(this)&&Position.on(this);String state=snapshot.optString("state");
        if(on!=located){located=on;lastShown="";AppLog.i(on?"定位已开启":"定位已关闭");if(on)Position.serve(this,true);}
        // A conversation that has already begun is finished first; a call still ringing is refused.
        if(!on&&!suspended&&!state.equals("active")&&!state.equals("dialing")){suspended=true;sendReport(true);command("disconnect",new JSONArray());}
        else if(on&&suspended){suspended=false;connect();}
    }
    /** "重试" after a version refusal (or after updating): log in again with the saved account. */
    void retryLogin(){if(account!=null&&!closing&&!suspended)connect();}
    private void connect(){
        try{Position.serve(this,true);account.put("network",Position.network(this)).put("login_id",DeviceReport.loginId(this)).put("location",Position.report(this)).put("device",DeviceReport.header(this)).put("block",Blocker.rules(this)).put("record",getSharedPreferences("linefacet",MODE_PRIVATE).getBoolean("record",false));}catch(JSONException ignored){}
        command("connect",new JSONArray().put(account));
    }
    /** Android announces the switch at once; the timer covers everything else. */
    private final BroadcastReceiver locationSwitch=new BroadcastReceiver(){@Override public void onReceive(Context c,Intent i){Position.recheck();checkLocation();}};
    private final Runnable watch=new Runnable(){public void run(){if(closing)return;checkLocation();if(!suspended)sendReport(false);ui.postDelayed(this,10_000);}};
    private void watchNetwork(){try{android.net.ConnectivityManager m=(android.net.ConnectivityManager)getSystemService(CONNECTIVITY_SERVICE);networkLost=m.getActiveNetwork()==null;m.registerDefaultNetworkCallback(networkCallback);}catch(RuntimeException e){AppLog.w("无法监听网络变化",e);}}
    /** Swiped away from the recent apps: the user wants the app to end, unlike when Android closes it to save memory. */
    @Override public void onTaskRemoved(Intent root){super.onTaskRemoved(root);quit();}
    /** Goes offline and stays closed until the user opens the app again; the sign-in is kept. A call in progress is finished first. */
    void quit(){AppLog.i("用户退出软件");KeepAlive.quit(this,true);if(!CallIsland.visibleFor(snapshot.optString("state")))end();}

    private void channels(){if(Build.VERSION.SDK_INT>=26){NotificationManager nm=getSystemService(NotificationManager.class);NotificationChannel c=new NotificationChannel(CHANNEL,"SIP 连接",NotificationManager.IMPORTANCE_LOW);nm.createNotificationChannel(c);NotificationChannel call=new NotificationChannel(CALL_CHANNEL,"来电",NotificationManager.IMPORTANCE_HIGH);call.setSound(null,null);call.enableVibration(false);call.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);nm.createNotificationChannel(call);nm.deleteNotificationChannel("linefacet_call");NotificationChannel sms=new NotificationChannel(SMS_CHANNEL,"短信提醒",NotificationManager.IMPORTANCE_DEFAULT);sms.setSound(null,null);nm.createNotificationChannel(sms);}}
    @Override public int onStartCommand(Intent intent,int flags,int id){
        String action=intent==null?"":intent.getAction();
        if(!promote()&&!configured){stopSelf();return START_NOT_STICKY;}
        if("QUIT".equals(action)){quit();return START_NOT_STICKY;}
        if(KeepAlive.quit(this)&&!configured){stopForeground(true);stopSelf();return START_NOT_STICKY;}
        // Sent whenever the app is opened: promote() above regains microphone access for calls in the background.
        if("FOREGROUND".equals(action)&&configured){checkLocation();if(suspended)return sticky();Position.serve(this,true);report(true);command("check",new JSONArray());return sticky();}
        if("ANSWER".equals(action)&&configured){checkLocation();if(suspended)return sticky();command("answer",new JSONArray());return sticky();}
        if("HANGUP".equals(action)&&configured){command("hangup",new JSONArray());return sticky();}
        JSONObject config=null;
        try{if(intent!=null&&intent.hasExtra("config"))config=new JSONObject(intent.getStringExtra("config"));else if(!configured&&KeepAlive.online(this))config=KeepAlive.account(this);}catch(JSONException e){fail(e);}
        if(config==null&&!configured){if("RESUME".equals(action))SignIn.set(this,false);stopForeground(true);stopSelf();return START_NOT_STICKY;}
        if(config!=null){configured=true;KeepAlive.online(this,true);}holdAwake();
        if(!started){started=true;ui.postDelayed(watch,3000);worker.execute(()->{try{if(!Python.isStarted())Python.start(new AndroidPlatform(this));bridge=Python.getInstance().getModule("android_phone").callAttr("Bridge",getFilesDir().getAbsolutePath());Recordings.protect(this);}catch(Exception e){AppLog.e("SIP 引擎启动失败",e);error(e);}});worker.scheduleWithFixedDelay(this::poll,0,350,TimeUnit.MILLISECONDS);}
        if(config!=null){account=config;located=Position.allowed(this)&&Position.on(this);suspended=!located;if(located)connect();else lastShown="";}
        return sticky();
    }
    private boolean started;
    private int sticky(){return KeepAlive.enabled(this)&&!KeepAlive.quit(this)?START_STICKY:START_NOT_STICKY;}
    public void command(String name,JSONArray args){if(closing)return;if(name.equals("hangup")&&ended!=null){finishSaying();return;}try{(bridge==null?worker:quick).execute(()->{try{if(bridge==null)throw new IllegalStateException("SIP 引擎未启动");bridge.callAttr("submit",name,args.toString());}catch(Exception e){fail(e);}});}catch(RejectedExecutionException ignored){}}
    private volatile long dialledAt;private String dialledTo="",lastCall="";
    /** Shows the call at once. The engine needs a moment to report it, and a button without effect would be pressed again. */
    synchronized boolean dial(String number,String place){return dial(number,place,false);}
    synchronized boolean dial(String number,String place,boolean video){
        if(!snapshot.optString("state").equals("ready"))return false;lastCall=newestCall(snapshot);dialledTo=number;dialledAt=SystemClock.elapsedRealtime();snapshot=dialling(snapshot);routeFor("dialing");command("dial",new JSONArray().put(number).put(place).put(video));return true;
    }
    private static String newestCall(JSONObject s){JSONArray a=s.optJSONArray("calls");JSONObject o=a==null?null:a.optJSONObject(0);return o==null?"":o.optString("id");}
    private JSONObject dialling(JSONObject s){try{return new JSONObject(s.toString()).put("state","dialing").put("detail","正在拨号").put("peer",dialledTo).put("timer",0);}catch(JSONException e){return s;}}
    /** Keeps showing the call until the engine has taken it over, has refused it or does not answer. */
    private synchronized JSONObject settled(JSONObject s){
        if(dialledAt==0)return s;boolean taken=!s.optString("state").equals("ready")||!newestCall(s).equals(lastCall),refused=s.optJSONObject("error")!=null&&s.optJSONObject("error").optInt("id")!=lastError;
        if(taken||refused||SystemClock.elapsedRealtime()-dialledAt>8000){dialledAt=0;return s;}return dialling(s);
    }
    /** Why an outgoing call was not connected: spoken to the caller like on any telephone network, with the call screen still open. */
    private volatile JSONObject ended,plain;private volatile long endedAt;private String lastOutcome="";private MediaPlayer sayTone;private JSONObject saying;
    static String outcome(String say){switch(say){case "busy":return "对方正忙";case "declined":return "对方已拒接";case "noanswer":return "无人接听";case "offline":return "暂时无法接通";case "invalid":return "号码不存在";case "denied":return "没有拨打权限";default:return "线路暂时无法使用";}}
    private JSONObject announced(JSONObject s)throws JSONException{
        plain=s;JSONObject o=s.optJSONObject("outcome");String state=s.optString("state");
        // Emergency calls get a way to dial again at once instead.
        if(o!=null&&!o.optString("id").equals(lastOutcome)){lastOutcome=o.optString("id");if(!Numbers.emergency(o.optString("peer"))){endedAt=SystemClock.elapsedRealtime();ended=o;}}
        JSONObject now=ended;if(now==null)return s;if(CallIsland.visibleFor(state)||SystemClock.elapsedRealtime()-endedAt>12_000){ended=null;return s;}
        return new JSONObject(s.toString()).put("state","dialing").put("peer",now.optString("peer")).put("timer",0).put("ringback",false).put("ended",outcome(now.optString("say")));
    }
    private void finishSaying(){ended=null;JSONObject s=plain;if(s!=null)snapshot=s;ui.post(this::syncSay);}
    private void syncSay(){
        JSONObject now=ended;if(now==saying)return;ToneLibrary.release(sayTone);sayTone=null;saying=now;if(now==null)return;
        try{MediaPlayer p=ToneLibrary.say(this,now.optString("say"));sayTone=p;p.setOnCompletionListener(x->{if(ended==now)finishSaying();});}catch(Exception e){AppLog.w("无法播放提示语音",e);endedAt=SystemClock.elapsedRealtime()-9000;}
    }
    /** Set by the call screen while it shows a ringing call: a banner above it would only repeat the same. */
    static volatile boolean callShown;private boolean noticed,noticedBefore;private long shownAt;
    private void syncNotice(){
        NotificationManager nm=getSystemService(NotificationManager.class);long now=SystemClock.elapsedRealtime();
        if(!"ringing".equals(snapshot.optString("state"))){if(noticed)nm.cancel(12);noticed=noticedBefore=false;shownAt=0;return;}
        if(shownAt==0)shownAt=visibleActivities>0?now:now-900; // An open app shows the call by itself in a moment.
        if(callShown&&visibleActivities>0){shownAt=now;if(noticed){nm.cancel(12);noticed=false;}return;}
        if(noticed||now-shownAt<900)return;PowerManager pm=(PowerManager)getSystemService(POWER_SERVICE);if(noticedBefore&&!pm.isInteractive())return;
        noticed=noticedBefore=true;try{nm.notify(12,notification(snapshot));}catch(SecurityException ignored){}
    }
    /** The lasting notification of the connection says nothing about a ringing call; that one has its own. */
    private static JSONObject resting(JSONObject s){if(!"ringing".equals(s.optString("state")))return s;try{return new JSONObject().put("state","ready");}catch(JSONException e){return s;}}
    /** The server takes calls to mobile lines only over UDP; the user has agreed to change. */
    void useUdp(){
        if(account==null)return;try{int port=account.optInt("port",5060);if("TLS".equals(account.optString("transport"))&&port==5061)port=5060;account.put("transport","UDP").put("port",port);getSharedPreferences("linefacet",MODE_PRIVATE).edit().putString("transport","UDP").putString("port",""+port).apply();AppLog.i("改用 UDP 连接");connect();}catch(JSONException ignored){}
    }
    interface EngineCall {void run(PyObject bridge)throws Exception;}
    /** Runs on the engine's own thread; otherwise() runs instead when the engine is not available. False when the service is ending. */
    boolean engine(EngineCall call,Runnable otherwise){
        if(closing)return false;try{worker.execute(()->{if(bridge==null){otherwise.run();return;}try{call.run(bridge);}catch(Exception e){fail(e);}});return true;}catch(RejectedExecutionException e){return false;}
    }
    private void fail(Exception e){problem=e.getMessage()==null?e.getClass().getSimpleName():e.getMessage();error(e);}
    private void error(Exception e){try{JSONObject s=new JSONObject(snapshot.toString());s.put("detail",e.getMessage());snapshot=s;}catch(Exception ignored){}}
    private void poll(){if(bridge==null||closing)return;try{JSONObject s=announced(settled(new JSONObject(bridge.callAttr("snapshot").toString())));snapshot=s;ui.post(()->{if(!closing){syncNotice();syncSay();syncRing(s.optString("state"),s.optString("peer"));syncWait(s);notifyMessages(s);syncIn(s);}});JSONObject problems=s.optJSONObject("error");if(problems!=null&&problems.optInt("id")!=lastError){lastError=problems.optInt("id");problem=problems.optString("text");}String state=s.optString("state"),shown=state+"|"+s.optString("peer")+"|"+s.optBoolean("retrying")+"|"+suspended;if(state.equals("active"))shown+="|"+s.optInt("timer")+s.optBoolean("held")+s.optBoolean("recording");final boolean entered=!state.equals(lastState);if(entered&&CallIsland.visibleFor(lastState)&&!CallIsland.visibleFor(state)){JSONArray calls=s.optJSONArray("calls");if(calls!=null&&calls.length()>0)Recordings.convert(this,calls.getJSONObject(0));}if(entered&&state.equals("ready"))SignIn.set(this,true);if(entered&&!CallIsland.visibleFor(state)&&KeepAlive.quit(this))ui.post(this::end);else if(entered)ui.post(this::checkLocation);lastState=state;if(!lastShown.equals(shown)){lastShown=shown;new Handler(Looper.getMainLooper()).post(()->{if(closing)return;if(entered){routeFor(state);if(state.equals("ringing"))wakeForCall();else if(screen!=null&&screen.isHeld())screen.release();if(state.equals("ready"))Backdrops.prepare(this);}NotificationManager nm=getSystemService(NotificationManager.class);nm.notify(11,notification(resting(s)));});}}catch(Exception e){error(e);}}
    /** Settings and contacts from the other devices of this extension (app/datasync.py), each batch once. */
    private int syncSeq;private boolean syncStarted;
    private void syncIn(JSONObject s){
        if(!syncStarted){syncStarted=true;Contacts.useAccount(this,Contacts.account(this));SettingsSync.get(this).push();ContactsSync.push(this);}
        JSONArray out=s.optJSONArray("sync_out");if(out==null||out.length()==0)return;
        int max=0;for(int i=0;i<out.length();i++)max=Math.max(max,out.optJSONObject(i).optInt("seq"));if(max<syncSeq)syncSeq=0;   // the engine started again
        for(int i=0;i<out.length();i++){JSONObject b=out.optJSONObject(i);if(b==null||b.optInt("seq")<=syncSeq)continue;syncSeq=b.optInt("seq");
            try{if(b.optString("kind").equals("settings")){JSONObject items=b.optJSONObject("items");if(items!=null)SettingsSync.get(this).apply(items);}
                else if(b.optString("kind").equals("contacts")){JSONArray items=b.optJSONArray("items");if(items!=null)ContactsSync.apply(this,items);}
                else if(b.optString("kind").equals("resend")){Contacts.useAccount(this,Contacts.account(this));SettingsSync.get(this).push();ContactsSync.push(this);}}catch(Exception e){AppLog.w("同步内容未能应用",e);}}
        command("sync_ack",new JSONArray().put(syncSeq));
    }
    private void syncRing(String state,String peer){
        boolean ringing="ringing".equals(state);syncVibration(ringing);if(!ringing||!ToneLibrary.audible(this)){ToneLibrary.release(ringtone);ringtone=null;ringId=ringPeer="";return;}
        if(!ringId.isEmpty()&&peer.equals(ringPeer))return;ToneLibrary.release(ringtone);ringtone=null;ringPeer=peer;ringId=toneFor(peer,ToneLibrary.RING);ringtone=loop(ToneLibrary.RING,ringId);
    }
    /** What the caller hears until the other side answers. The engine stays silent here when the line sends its own ringback music. */
    private void syncWait(JSONObject s){
        String peer=s.optString("peer");if(!"dialing".equals(s.optString("state"))||!s.optBoolean("ringback")||peer.isEmpty()){stopWait();return;}
        if(peer.equals(waitPeer))return;stopWait();waitPeer=peer;waitTone=loop(ToneLibrary.WAIT,toneFor(peer,ToneLibrary.WAIT));
    }
    private void stopWait(){ToneLibrary.release(waitTone);waitTone=null;waitPeer="";}
    /** The contact's own sound, otherwise the one from the settings. */
    private String toneFor(String peer,String kind){String own=Contacts.tone(this,peer,kind);return own.isEmpty()?ToneLibrary.selected(this,kind):own;}
    /** Falls back to the first built-in sound, so that a damaged file never makes a call silent. */
    private MediaPlayer loop(String kind,String id){
        for(String x:new String[]{id,"builtin:0"})try{return ToneLibrary.play(this,kind,x,true);}catch(Exception e){AppLog.w("无法播放"+ToneLibrary.title(kind),e);}return null;
    }
    private int readElsewhere=-1;
    /** Read on another device of this extension: the message notice goes here too. */
    private void clearReadElsewhere(JSONObject s){int n=s.optInt("read_elsewhere");if(readElsewhere>=0&&n!=readElsewhere)getSystemService(NotificationManager.class).cancel(13);readElsewhere=n;}
    private void notifyMessages(JSONObject s){clearReadElsewhere(s);JSONArray a=s.optJSONArray("incoming_events");if(a==null)return;JSONObject newest=null;int count=0;java.util.Set<String> current=new java.util.HashSet<>();for(int i=0;i<a.length();i++){JSONObject m=a.optJSONObject(i);if(m==null)continue;String id=m.optString("id");if(id.isEmpty())continue;current.add(id);if(alertedSms.add(id)&&!m.optBoolean("muted")){newest=m;count++;}}alertedSms.retainAll(current);if(newest==null)return;
        NotificationManager nm=getSystemService(NotificationManager.class);boolean grp=!newest.optString("group").isEmpty();String peer=grp?Groups.PREFIX+newest.optString("group"):newest.optString("source");Intent open=new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP|Intent.FLAG_ACTIVITY_CLEAR_TOP).putExtra("open_sms",true).putExtra("sms_peer",peer);Notification.Builder b=Build.VERSION.SDK_INT>=26?new Notification.Builder(this,SMS_CHANNEL):new Notification.Builder(this);b.setSmallIcon(android.R.drawable.sym_action_email).setLargeIcon(Avatars.icon(this,peer)).setContentTitle((grp?newest.optString("group_name",Lang.L("群聊")):Contacts.nameOrNumber(this,peer))+(count>1?"（"+count+" 条新短信）":"")).setContentText(Chats.preview(this,newest)).setCategory(Notification.CATEGORY_MESSAGE).setVisibility(Notification.VISIBILITY_PRIVATE).setAutoCancel(true).setContentIntent(PendingIntent.getActivity(this,30,open,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE));try{nm.notify(13,b.build());}catch(SecurityException ignored){}
        if(!CallIsland.visibleFor(s.optString("state"))&&ToneLibrary.mayVibrate(this,"vibrate_sms"))ToneLibrary.vibrate(this,new long[]{0,180,120,180},-1,AudioAttributes.USAGE_NOTIFICATION);
        if(ToneLibrary.audible(this)&&!CallIsland.visibleFor(s.optString("state"))){ToneLibrary.release(messageTone);messageTone=null;try{messageTone=ToneLibrary.play(this,ToneLibrary.SMS,ToneLibrary.selected(this,ToneLibrary.SMS),false);if(messageTone!=null)messageTone.setOnCompletionListener(p->{if(messageTone==p){ToneLibrary.release(p);messageTone=null;}});}catch(Exception e){AppLog.w("无法播放短信提示音",e);}}
    }
    private void routeFor(String state){if(closing)return;if(CallIsland.visibleFor(state)){ToneLibrary.release(messageTone);messageTone=null;}
        boolean call=state.equals("dialing")||state.equals("active");if(call&&!inCall){oldMode=audio.getMode();inCall=true;audio.setMode(AudioManager.MODE_IN_COMMUNICATION);audio.setSpeakerphoneOn(speaker);}else if(!call&&inCall){inCall=false;speaker=false;audio.setSpeakerphoneOn(false);audio.setMode(oldMode);}holdAwake();}
    public boolean speakerEnabled(){return speaker;}
    public boolean toggleSpeaker(){if(!inCall)return speaker;speaker=!speaker;audio.setSpeakerphoneOn(speaker);return speaker;}
    private PendingIntent action(String a,int request){return PendingIntent.getService(this,request,new Intent(this,PhoneService.class).setAction(a),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);}
    private PendingIntent openCall(){return PendingIntent.getActivity(this,5,new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("open_dialer",true),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);}
    private static String clock(long t){return t>=3600?String.format(java.util.Locale.ROOT,"%d:%02d:%02d",t/3600,t/60%60,t%60):String.format(java.util.Locale.ROOT,"%02d:%02d",t/60,t%60);}
    /** Title and text describe the present only; how the last call ended belongs in the call history. */
    private String[] summary(JSONObject s){
        String peer=s.optString("peer"),number=CallScreen.shortNumber(peer),name=Contacts.label(this,peer),who=name.isEmpty()?number:name,user=getSharedPreferences("linefacet",MODE_PRIVATE).getString("user","");
        String extra=name.isEmpty()?"":number+" · ";
        if(suspended)return new String[]{"请开启定位","定位已关闭，收不到电话和短信"};
        switch(s.optString("state","registering")){
            case "active":return new String[]{"通话中 · "+who,extra+"已通话 "+clock(s.optInt("timer"))+(s.optBoolean("held")?" · 保持中":"")+(s.optBoolean("recording")?" · 录音中":"")};
            case "dialing":if(!s.optString("ended").isEmpty())return new String[]{s.optString("ended")+" · "+who,number};return new String[]{"呼叫中 · "+who,name.isEmpty()?"点击返回通话界面":number};
            case "ringing":return new String[]{"来电 · "+who,name.isEmpty()?"点击查看":number};
            case "ready":return new String[]{"LineFacet","在线"+(user.isEmpty()?"":" · "+user)};
            case "registering":return new String[]{"LineFacet","正在连接…"};
            default:return new String[]{"LineFacet",s.optBoolean("retrying")?"离线，正在自动重连":"离线"};
        }
    }
    /** Like the built-in phone app: light up the screen and open the call above the lock screen. */
    @SuppressWarnings("deprecation")
    private void wakeForCall(){
        PowerManager pm=(PowerManager)getSystemService(POWER_SERVICE);KeyguardManager k=(KeyguardManager)getSystemService(KEYGUARD_SERVICE);boolean away=!pm.isInteractive()||k.isKeyguardLocked();
        if(screen==null){screen=pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK|PowerManager.ACQUIRE_CAUSES_WAKEUP|PowerManager.ON_AFTER_RELEASE,"linefacet:ringing");screen.setReferenceCounted(false);}screen.acquire(60_000);
        // The notification's full-screen intent normally does this; some phones ignore it, so open the call directly where allowed.
        if(away&&android.provider.Settings.canDrawOverlays(this))try{startActivity(new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("open_dialer",true));}catch(RuntimeException ignored){}
    }
    private void syncVibration(boolean ringing){
        boolean on=ringing&&ToneLibrary.mayVibrate(this,"vibrate_ring");if(on==vibrating)return;vibrating=on;
        if(on)ToneLibrary.vibrate(this,new long[]{0,1000,1000},0,AudioAttributes.USAGE_NOTIFICATION_RINGTONE);else ((Vibrator)getSystemService(VIBRATOR_SERVICE)).cancel();
    }
    private Notification notification(JSONObject s){String st=s.optString("state","offline");boolean ringing=st.equals("ringing");String[] text=summary(s);Notification.Builder b=Build.VERSION.SDK_INT>=26?new Notification.Builder(this,ringing?CALL_CHANNEL:CHANNEL):new Notification.Builder(this);b.setSmallIcon(android.R.drawable.sym_call_incoming).setContentTitle(text[0]).setContentText(text[1]).setLargeIcon(CallIsland.visibleFor(st)?Avatars.icon(this,s.optString("peer")):null).setOngoing(true).setVisibility(CallIsland.visibleFor(st)?Notification.VISIBILITY_PUBLIC:Notification.VISIBILITY_SECRET).setOnlyAlertOnce(true).setShowWhen(false).setContentIntent(PendingIntent.getActivity(this,1,new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("open_dialer",CallIsland.visibleFor(st)),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE));if(ringing){b.setCategory(Notification.CATEGORY_CALL).setFullScreenIntent(openCall(),true).addAction(new Notification.Action.Builder(android.R.drawable.sym_call_incoming,"接听",action("ANSWER",2)).build());}if(ringing||st.equals("active")||st.equals("dialing"))b.addAction(new Notification.Action.Builder(android.R.drawable.sym_call_missed,ringing?"拒接":"结束",action("HANGUP",3)).build());else b.addAction(new Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel,"退出",action("QUIT",4)).build());return b.build();}
    /** The user signed out: stay offline until the next registration. */
    public void disconnectAndStop(){if(closing)return;KeepAlive.online(this,false);SignIn.set(this,false);end();}
    private void end(){if(closing)return;closing=true;ui.removeCallbacks(watch);Position.serve(this,false);syncVibration(false);ui.removeCallbacks(overlayTick);removeOverlay();stopWait();ToneLibrary.release(sayTone);sayTone=null;ToneLibrary.release(ringtone);ringtone=null;ToneLibrary.release(messageTone);messageTone=null;worker.execute(()->{try{if(bridge!=null)bridge.callAttr("shutdown");}catch(Exception ignored){}finally{new Handler(Looper.getMainLooper()).post(()->{stopForeground(true);stopSelf();});}});}
    @Override public void onDestroy(){closing=true;syncVibration(false);if(screen!=null&&screen.isHeld())screen.release();holdAwake();try{((android.net.ConnectivityManager)getSystemService(CONNECTIVITY_SERVICE)).unregisterNetworkCallback(networkCallback);}catch(RuntimeException ignored){}try{unregisterReceiver(locationSwitch);}catch(RuntimeException ignored){}boolean quit=KeepAlive.quit(this);if(!quit)KeepAlive.schedule(this,3000);ui.removeCallbacks(watch);Position.serve(this,false);ui.removeCallbacks(overlayTick);removeOverlay();VoiceLevels.clear(true);VoiceLevels.clear(false);instance=null;stopWait();ToneLibrary.release(sayTone);sayTone=null;ToneLibrary.release(ringtone);ringtone=null;ToneLibrary.release(messageTone);messageTone=null;if(inCall){audio.setSpeakerphoneOn(false);audio.setMode(oldMode);}getSystemService(NotificationManager.class).cancel(12);worker.shutdown();quick.shutdown();try{snapshot=new JSONObject(snapshot.toString()).put("state","offline").put("detail","未注册").put("peer","").put("timer",0).put("incoming_events",new JSONArray());}catch(Exception ignored){}super.onDestroy();
        // Leaves nothing of the app in memory, unless the user has opened it again meanwhile.
        if(quit){Context c=getApplicationContext();new Handler(Looper.getMainLooper()).postDelayed(()->{if(instance==null&&visibleActivities==0&&KeepAlive.quit(c)){AppLog.flush();android.os.Process.killProcess(android.os.Process.myPid());}},1500);}
    }
    @Override public IBinder onBind(Intent i){return null;}
}
