package club.daishenghui.linefacet;
import android.Manifest;import android.app.*;import android.content.*;import android.content.pm.PackageManager;import android.content.res.Configuration;import android.graphics.Color;import android.graphics.Typeface;import android.graphics.drawable.GradientDrawable;import android.media.MediaPlayer;import android.os.*;import android.text.InputType;import android.view.*;import android.widget.*;import org.json.*;import java.io.File;import java.util.Locale;

/** Adaptive native Android UI. Layout is based on actual available width and height in dp. */
public final class MainActivity extends Activity {
    private static final int INK=0xff202445,SECOND=0xff666b8c,ACCENT=0xff634af1,LIGHT=0xffeef0fc,WHITE=0xfffafaff,GREEN=0xff19b967,RED=0xffdc465d;
    private final Handler timer=new Handler(Looper.getMainLooper());private LinearLayout root,body,nav,detailPane;private TextView status,account,number,callButton,hang,callBack;private LinearLayout callCard;private Runnable backgroundStatus;private LinearLayout dynamic;private EditText msgTarget,msgText;private int page=0;private String digits="",lastRender="",lastState="";private boolean volumeWarned=false,wide,expanded,shortScreen;private String draftTo="",draftText="";private JSONObject pending;private MediaPlayer player;private android.content.SharedPreferences prefs;
    private CallIsland island;
    private CallScreen callScreen;private PowerManager.WakeLock nearEar;
    /** The user collapsed the call screen to use other pages; a new call always opens it again. */
    private static boolean callHidden;
    private final CallScreen.Host callHost=new CallScreen.Host(){
        @Override public void command(String name,Object... args){cmd(name,args);}
        @Override public boolean toggleSpeaker(){PhoneService s=PhoneService.instance;return s!=null&&s.toggleSpeaker();}
        @Override public void key(String k){MainActivity.this.key(k);}
        @Override public void minimize(){
            KeyguardManager k=(KeyguardManager)getSystemService(KEYGUARD_SERVICE);if(!k.isKeyguardLocked()){callHidden=true;refresh();return;}
            // Other pages must not be visible above the lock screen.
            if(Build.VERSION.SDK_INT>=26)k.requestDismissKeyguard(MainActivity.this,new KeyguardManager.KeyguardDismissCallback(){@Override public void onDismissSucceeded(){callHidden=true;refresh();}});else toast("请先解锁手机");
        }
    };
    private UpdateDialogs updates;private TextView updateButton;private boolean visible;
    private ToneLibrary.Piano piano;private MediaPlayer preview;private TextView previewButton;
    private final java.util.Map<String,LinearLayout> toneLists=new java.util.HashMap<>();
    private final java.util.Map<String,java.util.List<ToneOption>> toneOptions=new java.util.HashMap<>();
    private final SharedPreferences.OnSharedPreferenceChangeListener toneListener=(p,key)->{
        if("tone_ring".equals(key))markToneSelection(ToneLibrary.RING);
        else if("tone_sms".equals(key))markToneSelection(ToneLibrary.SMS);
        else if("tones_ring".equals(key))populateTones(ToneLibrary.RING);
        else if("tones_sms".equals(key))populateTones(ToneLibrary.SMS);
    };private static final int IMPORT_RING=21,IMPORT_SMS=22,SYSTEM_RING=23,SYSTEM_SMS=24;
    private String pendingMessageId="";private String pendingMessageText="";private long pendingMessageAt;
    private final String[] labels={"拨号","通话","短信","联系人","设置"};private final String[] glyphs={"⠿","◷","▤","♙","⚙"};
    private int dp(float x){return (int)(getResources().getDisplayMetrics().density*x+.5f);}private int match=-1,wrap=-2;
    private GradientDrawable bg(int fill,float radius){GradientDrawable g=new GradientDrawable();g.setColor(fill);g.setCornerRadius(dp(radius));return g;}
    private GradientDrawable gradient(int a,int b,float radius){GradientDrawable g=new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{a,b});g.setCornerRadius(dp(radius));return g;}
    private LinearLayout column(){LinearLayout x=new LinearLayout(this);x.setOrientation(LinearLayout.VERTICAL);return x;}
    private LinearLayout row(){LinearLayout x=new LinearLayout(this);x.setOrientation(LinearLayout.HORIZONTAL);x.setGravity(Gravity.CENTER_VERTICAL);return x;}
    private TextView txt(String s,float size,int color,boolean bold){TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setTextColor(color);if(bold)t.setTypeface(Typeface.DEFAULT,Typeface.BOLD);return t;}
    private TextView action(String s,int color,int fill,Runnable run){TextView t=txt(s,15,color,true);t.setGravity(Gravity.CENTER);t.setMinHeight(dp(48));t.setPadding(dp(8),dp(5),dp(8),dp(5));t.setBackground(bg(fill,24));t.setClickable(true);t.setOnClickListener(v->run.run());return t;}
    private void add(LinearLayout p,View v,int w,int h){p.addView(v,new LinearLayout.LayoutParams(w<0?w:dp(w),h<0?h:dp(h)));}
    private void flex(LinearLayout p,View v,boolean horizontal,float weight){p.addView(v,new LinearLayout.LayoutParams(horizontal?0:match,horizontal?match:0,weight));}
    private void gap(LinearLayout p,int size){add(p,new View(this),p.getOrientation()==0?size:1,p.getOrientation()==0?1:size);}
    private LinearLayout card(){LinearLayout l=column();l.setPadding(dp(14),dp(12),dp(14),dp(12));l.setBackground(bg(WHITE,23));l.setElevation(dp(2));return l;}
    private ScrollView scroll(LinearLayout child){ScrollView s=new ScrollView(this);s.setFillViewport(false);s.setClipToPadding(false);s.addView(child,new ScrollView.LayoutParams(match,wrap));return s;}
    private JSONObject snap(){return PhoneService.snapshot;}private String state(){return snap().optString("state","offline");}
    private JSONArray arr(String key){JSONArray a=snap().optJSONArray(key);return a==null?new JSONArray():a;}
    @Override public void onCreate(Bundle saved){super.onCreate(saved);prefs=getSharedPreferences("linefacet",MODE_PRIVATE);prefs.registerOnSharedPreferenceChangeListener(toneListener);loadOfflineHistory();piano=new ToneLibrary.Piano(this);if(saved!=null){page=saved.getInt("page");exportPath=saved.getString("exportPath","");digits=saved.getString("digits","");draftTo=saved.getString("draftTo","");draftText=saved.getString("draftText","");pendingMessageId=saved.getString("pendingMessageId","");pendingMessageText=saved.getString("pendingMessageText","");pendingMessageAt=saved.getLong("pendingMessageAt",0);}getWindow().setStatusBarColor(0xff426bf0);getWindow().setNavigationBarColor(LIGHT);getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);if(saved==null&&getIntent().getBooleanExtra("open_dialer",false)){page=0;callHidden=false;}else if(saved==null&&getIntent().getBooleanExtra("open_sms",false)){page=2;draftTo=getIntent().getStringExtra("sms_peer")==null?"":getIntent().getStringExtra("sms_peer");}updates=new UpdateDialogs(this);build();timer.post(tick);if(saved==null)updates.started();}
    @Override protected void onStart(){super.onStart();visible=true;PhoneService.activityStarted();if(PhoneService.instance!=null)try{Intent i=new Intent(this,PhoneService.class).setAction("FOREGROUND");if(Build.VERSION.SDK_INT>=26)startForegroundService(i);else startService(i);}catch(IllegalStateException|SecurityException ignored){}else KeepAlive.resume(this);}
    @Override protected void onPause(){if(hidePassword!=null)hidePassword.run();super.onPause();}
    @Override protected void onStop(){visible=false;holdNearEar(false);PhoneService.activityStopped();stopPreview();super.onStop();}
    @Override protected void onNewIntent(Intent i){super.onNewIntent(i);setIntent(i);if(i.getBooleanExtra("open_dialer",false)){callHidden=false;refresh();}else if(i.getBooleanExtra("open_sms",false)){captureDraft();page=2;draftTo=i.getStringExtra("sms_peer")==null?"":i.getStringExtra("sms_peer");build();}}
    @Override public void onSaveInstanceState(Bundle b){captureDraft();b.putString("draftTo",draftTo);b.putString("draftText",draftText);b.putInt("page",page);b.putString("exportPath",exportPath);b.putString("digits",digits);b.putString("pendingMessageId",pendingMessageId);b.putString("pendingMessageText",pendingMessageText);b.putLong("pendingMessageAt",pendingMessageAt);super.onSaveInstanceState(b);}
    @Override protected void onDestroy(){updates.close();timer.removeCallbacks(tick);prefs.unregisterOnSharedPreferenceChangeListener(toneListener);stopPreview();if(piano!=null)piano.close();if(player!=null){player.release();player=null;}super.onDestroy();}
    private final Runnable tick=new Runnable(){public void run(){refresh();if(updateButton!=null)updateButton.setText(UpdateDialogs.label());String problem=PhoneService.problem;if(!problem.isEmpty()){PhoneService.problem="";if(visible)toast(problem);}if(visible)updates.tick(CallIsland.visibleFor(state()));timer.postDelayed(this,450);}};
    private void loadOfflineHistory(){if(PhoneService.instance!=null)return;File f=new File(getFilesDir(),"history.sqlite3");if(!f.isFile())return;try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(f.getAbsolutePath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY)){JSONObject s=new JSONObject();s.put("state","offline").put("detail","未注册");for(String kind:new String[]{"call","message"}){JSONArray a=new JSONArray();try(android.database.Cursor c=db.rawQuery("SELECT data FROM records WHERE kind=? ORDER BY rowid DESC LIMIT 100",new String[]{kind})){while(c.moveToNext())a.put(new JSONObject(c.getString(0)));}s.put(kind.equals("call")?"calls":"messages",a);}PhoneService.snapshot=s;}catch(Exception ignored){}}
    private void captureDraft(){if(page==2&&msgTarget!=null&&msgText!=null){draftTo=msgTarget.getText().toString();draftText=msgText.getText().toString();}}
    private void select(int p){stopPreview();captureDraft();page=p;build();}
    private void build(){hidePassword=null;backgroundStatus=null;callCard=null;updateButton=null;stopPreview();toneLists.clear();toneOptions.clear();Configuration c=getResources().getConfiguration();wide=c.screenWidthDp>=600||c.orientation==Configuration.ORIENTATION_LANDSCAPE;expanded=c.screenWidthDp>=840;shortScreen=c.screenHeightDp<500;root=column();root.setBackground(gradient(0xffdce4ff,0xfff4f0ff,0));FrameLayout frame=new FrameLayout(this);frame.addView(root,new FrameLayout.LayoutParams(match,match));callScreen=new CallScreen(this,c.screenHeightDp<480&&c.screenWidthDp>c.screenHeightDp,c.screenHeightDp,callHost);callScreen.setVisibility(View.GONE);frame.addView(callScreen,new FrameLayout.LayoutParams(match,match));setContentView(frame);getWindow().setStatusBarColor(0xff426bf0);getWindow().setNavigationBarColor(LIGHT);getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        LinearLayout head=row();head.setPadding(dp(15),dp(7),dp(12),dp(7));head.setBackground(gradient(0xff376de9,0xff8051f6,0));ImageView logo=new ImageView(this);logo.setImageResource(R.drawable.ic_linefacet);add(head,logo,34,34);gap(head,9);TextView brand=txt("LineFacet",24,Color.WHITE,true);brand.setSingleLine(true);brand.setEllipsize(android.text.TextUtils.TruncateAt.END);head.addView(brand,new LinearLayout.LayoutParams(0,wrap,1));island=new CallIsland(this);island.setVisibility(View.GONE);island.setOnClickListener(v->{callHidden=false;refresh();});add(head,island,wide?176:150,42);status=action("未注册",Color.WHITE,0xff6e77dd,()->{if(CallIsland.visibleFor(state())){callHidden=false;refresh();}else select(4);});add(head,status,wrap,wrap);add(root,head,match,shortScreen?52:62);
        LinearLayout main=wide?row():column();main.setGravity(Gravity.TOP);main.setPadding(dp(10),dp(10),dp(10),dp(8));flex(root,main,false,1);
        nav=wide?column():row();nav.setGravity(Gravity.CENTER);nav.setBackground(bg(0xfff6f6ff,22));nav.setPadding(dp(4),dp(4),dp(4),dp(4));for(int i=0;i<labels.length;i++){final int pos=i;TextView b=action(glyphs[i]+"\n"+labels[i],i==page?ACCENT:SECOND,i==page?0xffe0ddff:Color.TRANSPARENT,()->select(pos));b.setTextSize(wide&&shortScreen?12:13);if(wide)nav.addView(b,new LinearLayout.LayoutParams(match,0,1));else nav.addView(b,new LinearLayout.LayoutParams(0,match,1));}
        if(wide){add(main,nav,expanded?108:76,match);gap(main,10);}else add(root,nav,match,65);
        body=column();flex(main,body,wide,1);detailPane=null;dynamic=null;status.setText(label(state()));
        if(page==0){dialPage();}else if(page==1){historyPage();}else if(page==2){messagePage();}else if(page==3){contactsPage();}else settingsPage();lastRender="";refresh();}
    private String label(String s){switch(s){case "ready":return "● 已注册";case "registering":return "◌ 注册中";case "dialing":return "● 呼叫中";case "ringing":return "● 来电";case "active":return "● 通话中";default:return snap().optBoolean("retrying")?"◌ 重连中":"○ 未注册";}}
    private LinearLayout accountCard(){LinearLayout c=card();account=txt("SIP 账户  "+prefs.getString("user","未配置"),18,INK,true);add(c,account,match,wrap);TextView srv=txt(prefs.getString("host","点击配置 SIP 服务器")+":"+prefs.getString("port","5060")+"  ·  "+prefs.getString("transport","UDP"),13,SECOND,false);add(c,srv,match,wrap);c.setOnClickListener(v->select(4));return c;}
    private void dialPage(){LinearLayout work=wide?row():column();work.setGravity(Gravity.TOP);flex(body,work,false,1);LinearLayout left=column();if(wide)flex(work,left,true,expanded?1.05f:1);else if(getResources().getConfiguration().screenHeightDp<610)flex(work,scroll(left),false,1);else flex(work,left,false,1);
        if(!wide){add(left,accountCard(),match,wrap);gap(left,7);}LinearLayout dial=card();dial.setPadding(dp(12),dp(9),dp(12),dp(9));if(!wide&&getResources().getConfiguration().screenHeightDp<610){add(left,dial,match,320);}else flex(left,dial,false,1);
        LinearLayout line=row();line.setBackground(bg(0xffe9eafb,28));number=txt(digits.isEmpty()?"输入分机或号码":digits,shortScreen?25:32,INK,true);number.setSingleLine();number.setEllipsize(android.text.TextUtils.TruncateAt.START);number.setPadding(dp(14),0,dp(4),0);line.addView(number,new LinearLayout.LayoutParams(0,match,1));number.setGravity(Gravity.CENTER_VERTICAL);number.setOnClickListener(v->editNumber());TextView del=action("⌫",ACCENT,Color.TRANSPARENT,()->{if(!digits.isEmpty())digits=digits.substring(0,digits.length()-1);updateNumber();});del.setOnLongClickListener(v->{digits="";updateNumber();return true;});add(line,del,52,match);add(dial,line,match,shortScreen?45:56);gap(dial,6);
        String[] keys={"1","2","3","4","5","6","7","8","9","*","0","#"};String[] letters={"","ABC","DEF","GHI","JKL","MNO","PQRS","TUV","WXYZ","","+",""};for(int r=0;r<4;r++){LinearLayout rr=row();flex(dial,rr,false,1);for(int col=0;col<3;col++){int i=r*3+col;LinearLayout k=column();k.setGravity(Gravity.CENTER);k.setBackground(bg(0xffeff0ff,30));k.setElevation(dp(1));TextView a=txt(keys[i],shortScreen?24:30,INK,true);a.setGravity(Gravity.CENTER);add(k,a,match,wrap);if(!shortScreen&&!letters[i].isEmpty()){TextView b=txt(letters[i],11,SECOND,false);b.setGravity(Gravity.CENTER);add(k,b,match,wrap);}LinearLayout.LayoutParams kp=new LinearLayout.LayoutParams(0,match,1);kp.setMargins(dp(3),dp(3),dp(3),dp(3));rr.addView(k,kp);k.setContentDescription(keys[i]);k.setSoundEffectsEnabled(false);k.setOnClickListener(v->key(keys[i]));if(i==10)k.setOnLongClickListener(v->{key("+");return true;});}}
        gap(dial,6);LinearLayout actions=row();TextView contact=action("＋",ACCENT,0xffecebff,()->saveContact(digits));add(actions,contact,48,48);gap(actions,7);callButton=action("☎  拨打",Color.WHITE,GREEN,this::callAction);actions.addView(callButton,new LinearLayout.LayoutParams(0,dp(48),1));gap(actions,7);hang=action("挂断",Color.WHITE,RED,()->cmd("hangup"));add(actions,hang,64,48);add(dial,actions,match,48);
        callCard=column();callBack=action("返回通话界面",Color.WHITE,ACCENT,()->{callHidden=false;refresh();});callCard.setVisibility(View.GONE);if(!wide)gap(callCard,6);add(callCard,callBack,match,48);if(wide)gap(callCard,7);
        if(wide){gap(work,10);LinearLayout right=column();flex(work,right,true,1);add(right,accountCard(),match,wrap);gap(right,7);add(right,callCard,match,wrap);detailPane=column();flex(right,scroll(detailPane),false,1);}else add(left,callCard,match,wrap);updateNumber();}
    private void editNumber(){EditText e=field("号码或 SIP URI",digits,false);new AlertDialog.Builder(this).setTitle("输入号码").setView(e).setNegativeButton("取消",null).setPositiveButton("确定",(d,w)->{digits=e.getText().toString().trim();updateNumber();}).show();}
    private void key(String k){if(piano!=null)piano.key(this,k,state().equals("active"));if(!volumeWarned&&!state().equals("active")&&ToneLibrary.Piano.enabled(this)&&ToneLibrary.mediaMuted(this)){volumeWarned=true;toast("媒体音量为 0，按音量键调高后可听到钢琴音");}if(state().equals("active")){if(!k.equals("+"))cmd("dtmf",k);}else if(digits.length()<128){digits+=k;updateNumber();}}
    private void updateNumber(){if(number!=null)number.setText(state().equals("active")?"通话按键 · DTMF":digits.isEmpty()?"输入分机或号码":digits);number.setTextSize(digits.isEmpty()?shortScreen?18:22:shortScreen?25:32);}
    private void callAction(){if(state().equals("ringing")){cmd("answer");return;}if(!state().equals("ready")){toast("请先注册 SIP 账户");return;}if(digits.isEmpty()){toast("请输入号码");return;}if(CallScreen.shortNumber(digits).equals(prefs.getString("user",""))){toast("不能拨打自己的分机");return;}cmd("dial",digits);}
    private void cmd(String name,Object... args){PhoneService s=PhoneService.instance;if(s==null){toast("SIP 未启动");return;}JSONArray a=new JSONArray();for(Object x:args)a.put(x);s.command(name,a);}
    private void refresh(){if(status==null)return;checkMessageResult();String s=state();if(preview!=null&&CallIsland.visibleFor(s))stopPreview();boolean showIsland=CallIsland.visibleFor(s)&&prefs.getBoolean("call_island",true);island.setVisibility(showIsland?View.VISIBLE:View.GONE);status.setVisibility(showIsland?View.GONE:View.VISIBLE);if(showIsland)island.update(snap());status.setText(label(s));if(!s.equals(lastState)){boolean was=CallIsland.visibleFor(lastState),now=CallIsland.visibleFor(s);if(now&&!was&&!lastState.isEmpty()){callHidden=false;CallScreen.reset();}if(was&&!now){callHidden=false;String why=snap().optString("detail");if(visible&&!why.startsWith("已取消")&&(why.contains("失败")||why.contains("中断")||why.contains("未确认")))toast(why);}if(now!=was)overLockScreen(now);lastState=s;setVolumeControlStream(s.equals("active")||s.equals("dialing")?android.media.AudioManager.STREAM_VOICE_CALL:s.equals("ringing")?android.media.AudioManager.STREAM_RING:android.media.AudioManager.STREAM_MUSIC);}
        if(page==0&&callCard!=null){boolean active=s.equals("active");updateNumber();boolean busy=active||s.equals("dialing")||s.equals("ringing");callButton.setText(s.equals("ringing")?"☎  接听":"☎  拨打");callButton.setEnabled(!busy||s.equals("ringing"));callButton.setAlpha(callButton.isEnabled()?1:.5f);hang.setVisibility(busy?View.VISIBLE:View.GONE);callCard.setVisibility(busy?View.VISIBLE:View.GONE);}
        syncCallScreen(s);if(s.equals("ready"))suggestBackground();
        String sig=page+":"+arr("calls").toString()+":"+arr("messages").toString()+":"+(page==4?arr("logs").toString():"");if(!sig.equals(lastRender)){lastRender=sig;if(page==0&&detailPane!=null){detailPane.removeAllViews();recent(detailPane,arr("calls"),false,3);if(expanded){gap(detailPane,8);recent(detailPane,arr("messages"),true,3);}}else if(page==1&&dynamic!=null){dynamic.removeAllViews();recent(dynamic,arr("calls"),false,100);}else if(page==2&&dynamic!=null){dynamic.removeAllViews();recent(dynamic,arr("messages"),true,100);}else if(page==4&&dynamic!=null){dynamic.removeAllViews();JSONArray logs=arr("logs");for(int i=Math.max(0,logs.length()-40);i<logs.length();i++)add(dynamic,txt(logs.optString(i),12,SECOND,false),match,wrap);}}}
    /** Only a call may appear above the lock screen; everything else in the app stays behind it. */
    @SuppressWarnings("deprecation")
    private void overLockScreen(boolean on){
        if(Build.VERSION.SDK_INT>=27){setShowWhenLocked(on);setTurnScreenOn(on);}
        else{int f=WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED|WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON;if(on)getWindow().addFlags(f);else getWindow().clearFlags(f);}
    }
    /** Asked once, after the first successful registration. */
    private void suggestBackground(){
        if(!visible||prefs.getBoolean("background_asked",false)||!KeepAlive.enabled(this)||KeepAlive.unrestricted(this))return;prefs.edit().putBoolean("background_asked",true).apply();
        new AlertDialog.Builder(this).setTitle("允许后台常驻").setMessage("为了在锁屏时也能收到电话和短信，请在下一步允许 LineFacet 在后台运行。\n\n小米、华为、OPPO、vivo 等手机还需要在“设置 > 后台常驻”中打开自启动。").setNegativeButton("以后再说",null).setPositiveButton("去允许",(d,w)->KeepAlive.askUnrestricted(this)).show();
    }
    private LinearLayout backgroundSettings(){
        LinearLayout c=card();add(c,txt("后台常驻",20,INK,true),match,wrap);
        Switch keep=new Switch(this);keep.setText("锁屏和后台保持在线");keep.setChecked(KeepAlive.enabled(this));add(c,keep,match,48);
        TextView note=txt("",12,SECOND,false);add(c,note,match,wrap);gap(c,6);
        TextView battery=action("",ACCENT,0xffe9eafb,()->KeepAlive.askUnrestricted(this));add(c,battery,match,48);gap(c,5);
        TextView lock=action("允许锁屏显示来电",ACCENT,0xffe9eafb,()->KeepAlive.askLockScreen(this));add(c,lock,match,48);gap(c,5);
        add(c,action("打开自启动设置",ACCENT,0xffe9eafb,()->KeepAlive.openAutoStart(this)),match,48);
        backgroundStatus=()->{
            boolean free=KeepAlive.unrestricted(this);battery.setText(free?"✓ 已允许后台运行":"允许后台运行（建议）");battery.setEnabled(!free);battery.setAlpha(free?.6f:1);lock.setVisibility(KeepAlive.mayShowOnLockScreen(this)?View.GONE:View.VISIBLE);
            note.setText("断网恢复、切换网络后自动重连；手机重启或应用被系统关闭后自动上线。保持在线会增加一些耗电。"+(CredentialStore.has(this)?"":"\n\n尚未记住密码：重启或被关闭后无法自动上线。请在上方打开“记住密码”，再注册一次。"));
        };backgroundStatus.run();
        keep.setOnCheckedChangeListener((b,v)->{prefs.edit().putBoolean("keep_alive",v).apply();KeepAlive.schedule(this,15*60_000L);if(PhoneService.instance!=null)PhoneService.instance.holdAwake();});return c;
    }
    @Override protected void onResume(){super.onResume();if(backgroundStatus!=null)backgroundStatus.run();}
    private void syncCallScreen(String s){
        boolean show=CallIsland.visibleFor(s)&&!callHidden;
        if(show)callScreen.update(snap(),contactName(snap().optString("peer")),PhoneService.instance!=null&&PhoneService.instance.speakerEnabled());
        if(show!=(callScreen.getVisibility()==View.VISIBLE)){
            callScreen.setVisibility(show?View.VISIBLE:View.GONE);root.setVisibility(show?View.INVISIBLE:View.VISIBLE);
            getWindow().setStatusBarColor(show?0xff3b2d86:0xff426bf0);getWindow().setNavigationBarColor(show?0xff17123a:LIGHT);getWindow().getDecorView().setSystemUiVisibility(show?0:View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
            if(show)((android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(callScreen.getWindowToken(),0);
        }
        holdNearEar(visible&&show&&!s.equals("ringing")&&PhoneService.instance!=null&&!PhoneService.instance.speakerEnabled());
    }
    /** Turns the screen off while the phone is held to the ear, so the cheek cannot press buttons. */
    private void holdNearEar(boolean on){
        if(nearEar==null){if(!on)return;PowerManager pm=(PowerManager)getSystemService(POWER_SERVICE);if(!pm.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK))return;nearEar=pm.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK,"linefacet:call");nearEar.setReferenceCounted(false);}
        if(on!=nearEar.isHeld()){if(on)nearEar.acquire();else nearEar.release(PowerManager.RELEASE_FLAG_WAIT_FOR_NO_PROXIMITY);}
    }
    private String contactName(String peer){String n=CallScreen.shortNumber(peer);JSONArray a=contacts();for(int i=0;i<a.length();i++){JSONObject o=a.optJSONObject(i);if(o!=null&&(o.optString("number").equals(peer)||!n.isEmpty()&&CallScreen.shortNumber(o.optString("number")).equals(n)))return o.optString("name");}return "";}
    @Override public void onBackPressed(){if(callScreen!=null&&callScreen.getVisibility()==View.VISIBLE){if(!callScreen.back())callHost.minimize();return;}super.onBackPressed();}
    private void historyPage(){dynamic=column();flex(body,scroll(dynamic),false,1);}
    private TextView sendSms,sendStatus;
    private void messagePage(){LinearLayout c=card();add(c,txt("新建短信",19,INK,true),match,wrap);msgTarget=field("收件人：手机号码 / 分机 / SIP URI",draftTo,false);msgText=field("输入短信内容",draftText,false);msgText.setSingleLine(false);msgText.setMinLines(2);add(c,msgTarget,match,wrap);add(c,msgText,match,wrap);sendSms=action("发送短信",Color.WHITE,ACCENT,()->{String t=msgTarget.getText().toString().trim(),m=msgText.getText().toString();if(t.isEmpty()||m.trim().isEmpty()){toast("请输入接收方和短信");return;}if(m.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>16000){toast("短信内容过长");return;}if(!state().equals("ready")||PhoneService.instance==null){toast("请先注册并结束当前呼叫");return;}if(!pendingMessageId.isEmpty())return;pendingMessageId=java.util.UUID.randomUUID().toString();pendingMessageText=m;pendingMessageAt=SystemClock.elapsedRealtime();sendStatus.setText("正在发送…");sendSms.setEnabled(false);cmd("message",t,m,pendingMessageId);});add(c,sendSms,match,48);sendStatus=txt("通过 Linefacet 服务端转发；运营商短信需配置短信线路。",12,SECOND,false);add(c,sendStatus,match,wrap);if(!pendingMessageId.isEmpty()){sendSms.setEnabled(false);sendStatus.setText("正在发送…");}add(body,c,match,wrap);gap(body,8);dynamic=column();flex(body,scroll(dynamic),false,1);}
    private void checkMessageResult(){if(pendingMessageId.isEmpty())return;JSONObject result=snap().optJSONObject("message_result");if(result==null||!pendingMessageId.equals(result.optString("request"))){if(PhoneService.instance!=null&&SystemClock.elapsedRealtime()-pendingMessageAt<30000)return;result=new JSONObject();}boolean ok=result.optBoolean("ok");String info=result.optString("detail","未收到发送结果，请先核对短信记录再重试");if(ok){if(draftText.equals(pendingMessageText))draftText="";if(page==2&&msgText!=null&&msgText.getText().toString().equals(pendingMessageText))msgText.setText("");}pendingMessageId="";pendingMessageText="";if(page==2&&sendStatus!=null){sendStatus.setText(info);sendSms.setEnabled(true);}else toast(info);}
    private void recent(LinearLayout out,JSONArray a,boolean messages,int limit){LinearLayout c=card();add(c,txt(messages?"短信记录":"通话记录",19,INK,true),match,wrap);if(a.length()==0)add(c,txt("暂无记录",14,SECOND,false),match,48);for(int i=0;i<Math.min(a.length(),limit);i++){JSONObject o=a.optJSONObject(i);if(o==null)continue;String target=o.optString("target"),src=o.optString("source"),dir=o.optString("direction");String peer=messages?(dir.contains("入")||dir.equals("inbound")?src:target):target;LinearLayout entry=column();entry.setPadding(dp(7),dp(10),dp(7),dp(10));entry.setBackground(bg(i%2==0?0xfff0f1fc:WHITE,15));add(entry,txt((messages?"":dir+"  ")+peer,16,INK,true),match,wrap);if(messages){boolean incoming=dir.contains("入")||dir.equals("inbound");TextView bubble=txt(o.optString("text"),15,INK,false);bubble.setPadding(dp(10),dp(7),dp(10),dp(7));bubble.setBackground(bg(incoming?0xffe9eaf3:0xffe0ddff,16));bubble.setTextIsSelectable(true);LinearLayout.LayoutParams bp=new LinearLayout.LayoutParams(wrap,wrap);bp.gravity=incoming?Gravity.START:Gravity.END;entry.addView(bubble,bp);}add(entry,txt(o.optString("time")+" · "+o.optString("state").replace("（非送达证明）","")+(messages?"":" · "+o.optInt("duration")+" 秒"+(finished(o)&&recordingFile(o,"call.wav")!=null?" · 有录音":"")),12,SECOND,false),match,wrap);entry.setOnClickListener(v->{if(messages){if(page!=2)select(2);msgTarget.setText(peer);}else callOptions(o);});gap(c,4);add(c,entry,match,wrap);}add(out,c,match,wrap);}
    private static boolean finished(JSONObject o){return !o.optString("end").isEmpty();}
    private static File recordingFile(JSONObject o,String name){String dir=o.optString("recording");File f=dir.isEmpty()?null:new File(dir,name);return f!=null&&f.length()>44?f:null;}
    private void callOptions(JSONObject o){
        String peer=o.optString("target"),dir=o.optString("recording");java.util.List<String> names=new java.util.ArrayList<>();java.util.List<Runnable> runs=new java.util.ArrayList<>();
        names.add("回拨");runs.add(()->{digits=peer;select(0);});
        if(finished(o)){
            if(recordingFile(o,"call.wav")!=null){names.add("播放完整通话录音");runs.add(()->play(dir,"call.wav"));names.add("导出完整通话录音");runs.add(()->exportRecording(o));}
            if(recordingFile(o,"uplink.wav")!=null){names.add("只听我方声音");runs.add(()->play(dir,"uplink.wav"));}
            if(recordingFile(o,"downlink.wav")!=null){names.add("只听对方声音");runs.add(()->play(dir,"downlink.wav"));}
            if(names.size()>1){names.add("删除录音");runs.add(()->deleteRecording(o));}
        }
        names.add("保存联系人");runs.add(()->saveContact(peer));
        new AlertDialog.Builder(this).setTitle(peer).setItems(names.toArray(new String[0]),(d,w)->runs.get(w).run()).show();
    }
    private void deleteRecording(JSONObject o){new AlertDialog.Builder(this).setTitle("删除这次通话的录音？").setMessage("删除后无法恢复，通话记录会保留。").setNegativeButton("取消",null).setPositiveButton("删除",(d,w)->{File dir=new File(o.optString("recording"));for(String n:new String[]{"call.wav","uplink.wav","downlink.wav"})new File(dir,n).delete();dir.delete();lastRender="";refresh();toast("录音已删除");}).show();}
    private static final int EXPORT_RECORDING=31;private String exportPath="";
    private void exportRecording(JSONObject o){
        File f=recordingFile(o,"call.wav");if(f==null){toast("录音不存在");return;}exportPath=f.getAbsolutePath();
        String name=("通话录音_"+o.optString("target")+"_"+o.optString("time").replaceAll("[+-]\\d\\d:\\d\\d$","")).replaceAll("[^\\p{L}\\p{N}_-]+","-")+".wav";
        try{startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("audio/x-wav").putExtra(Intent.EXTRA_TITLE,name),EXPORT_RECORDING);}catch(Exception e){toast("没有可用的文件保存器");}
    }
    private void writeExport(android.net.Uri uri){
        File source=new File(exportPath);toast("正在导出录音");
        new Thread(()->{String message;try(java.io.InputStream in=new java.io.FileInputStream(source);java.io.OutputStream out=getContentResolver().openOutputStream(uri)){if(out==null)throw new java.io.IOException("无法写入文件");byte[] b=new byte[65536];int n;while((n=in.read(b))!=-1)out.write(b,0,n);message="录音已导出";}catch(Exception e){message="导出失败："+e.getMessage();}String text=message;runOnUiThread(()->{if(!isDestroyed())toast(text);});},"linefacet-export").start();
    }
    private void play(String path,String name){if(path.isEmpty()){toast("没有录音");return;}File f=new File(path,name);if(!f.isFile()){toast("录音不存在");return;}try{if(player!=null)player.release();player=new MediaPlayer();player.setDataSource(f.getAbsolutePath());player.prepare();player.start();new AlertDialog.Builder(this).setTitle("正在播放 "+name).setPositiveButton("停止",(d,w)->{if(player!=null){player.release();player=null;}}).setOnCancelListener(d->{if(player!=null){player.release();player=null;}}).show();}catch(Exception e){toast(e.getMessage());}}
    private JSONArray contacts(){try{return new JSONArray(prefs.getString("contacts","[]"));}catch(Exception e){return new JSONArray();}}
    private void contactsPage(){LinearLayout c=card();add(c,action("＋ 新建联系人",Color.WHITE,ACCENT,()->saveContact("")),match,48);JSONArray a=contacts();for(int i=0;i<a.length();i++){JSONObject o=a.optJSONObject(i);if(o==null)continue;final int index=i;String n=o.optString("name"),p=o.optString("number");TextView t=action(n+"  ·  "+p,INK,0xffeff0fc,()->{digits=p;select(0);});t.setOnLongClickListener(v->{new AlertDialog.Builder(this).setTitle("删除 "+n+"？").setNegativeButton("取消",null).setPositiveButton("删除",(d,w)->{JSONArray aa=contacts();aa.remove(index);prefs.edit().putString("contacts",aa.toString()).apply();build();}).show();return true;});gap(c,6);add(c,t,match,wrap);}flex(body,scroll(c),false,1);}
    private void saveContact(String phone){LinearLayout l=column();EditText n=field("姓名","",false),p=field("号码",phone,false);add(l,n,match,wrap);add(l,p,match,wrap);new AlertDialog.Builder(this).setTitle("新建联系人").setView(l).setNegativeButton("取消",null).setPositiveButton("保存",(d,w)->{if(n.getText().length()==0||p.getText().length()==0){toast("姓名和号码不能为空");return;}try{JSONArray a=contacts();a.put(new JSONObject().put("name",n.getText().toString()).put("number",p.getText().toString()));prefs.edit().putString("contacts",a.toString()).apply();if(page==3)build();}catch(Exception ignored){}}).show();}
    private EditText field(String hint,String value,boolean secret){EditText e=new EditText(this);e.setTextSize(15);e.setTextColor(INK);e.setHint(hint);e.setText(value);e.setSingleLine(true);if(secret)e.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);return e;}
    private static final String SAVED_HINT="********（已加密保存，重新输入可更换）";
    private Runnable hidePassword;
    /** A saved password is never put into the field; only a fixed-length hint shows that one exists. */
    private String passwordHint(){return CredentialStore.has(this)?SAVED_HINT:"请输入密码";}
    private EditText passwordField(){EditText e=field(passwordHint(),"",true);e.setTransformationMethod(new AsteriskMask());if(Build.VERSION.SDK_INT>=26)e.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);return e;}
    /** The show/hide button works only on text being typed now; it is disabled while the field is empty. */
    private LinearLayout passwordRow(EditText e){
        LinearLayout line=row();line.addView(e,new LinearLayout.LayoutParams(0,wrap,1));gap(line,6);
        final boolean[] shown={false};TextView eye=action("显示",ACCENT,0xffe9eafb,()->{});
        java.util.function.Consumer<Boolean> show=v->{shown[0]=v;int from=e.getSelectionStart(),to=e.getSelectionEnd();e.setTransformationMethod(v?android.text.method.SingleLineTransformationMethod.getInstance():new AsteriskMask());if(from>=0&&to>=0)e.setSelection(from,to);eye.setText(v?"隐藏":"显示");eye.setContentDescription(v?"隐藏正在输入的密码":"显示正在输入的密码");};
        Runnable sync=()->{boolean typed=e.length()>0;if(!typed&&shown[0])show.accept(false);eye.setEnabled(typed);eye.setAlpha(typed?1:.45f);};
        eye.setOnClickListener(v->show.accept(!shown[0]));
        e.addTextChangedListener(new android.text.TextWatcher(){
            @Override public void beforeTextChanged(CharSequence s,int a,int b,int c){}
            @Override public void onTextChanged(CharSequence s,int a,int b,int c){}
            @Override public void afterTextChanged(android.text.Editable s){sync.run();}
        });
        hidePassword=()->{if(shown[0])show.accept(false);};show.accept(false);sync.run();add(line,eye,64,48);return line;
    }
    private Switch rememberSwitch(EditText password){
        Switch s=new Switch(this);s.setText("记住密码（加密保存，提交后不可查看）");s.setChecked(prefs.getBoolean("remember_password",false));
        s.setOnCheckedChangeListener((b,v)->{prefs.edit().putBoolean("remember_password",v).apply();if(!v&&CredentialStore.has(this)){CredentialStore.clear(this);password.setHint(passwordHint());toast("已删除保存的密码");}});return s;
    }
    /** Newly typed password, or the saved one when the field is empty; null after telling the user what is missing. */
    private String submittedPassword(EditText field,String account){
        String typed=field.getText().toString();
        if(!typed.isEmpty()){
            if(prefs.getBoolean("remember_password",false)){if(!CredentialStore.save(this,account,typed))toast("本机无法加密保存密码，仅本次使用");}
            return typed;
        }
        if(!CredentialStore.has(this)){toast("请输入密码");return null;}
        try{String saved=CredentialStore.load(this,account);if(saved==null)toast("服务器、认证域或账号已更改，请重新输入密码");return saved;}
        catch(java.security.GeneralSecurityException e){toast("保存的密码无法解密，请重新输入");return null;}
    }
    private void settingsPage(){LinearLayout list=column(),c=card();add(c,txt("SIP 账户",21,INK,true),match,wrap);EditText host=field("服务器地址",prefs.getString("host",""),false),port=field("端口",prefs.getString("port","5060"),false),domain=field("认证域",prefs.getString("domain","NexusLink"),false),user=field("分机账号",prefs.getString("user",""),false),password=passwordField();port.setInputType(InputType.TYPE_CLASS_NUMBER);String[] names={"服务器地址","SIP 端口","认证域","分机账号","密码"};EditText[] fields={host,port,domain,user,password};for(int i=0;i<fields.length;i++){gap(c,5);add(c,txt(names[i],12,SECOND,true),match,wrap);add(c,fields[i]==password?passwordRow(password):fields[i],match,wrap);}add(c,rememberSwitch(password),match,wrap);Spinner transport=new Spinner(this);String[] modes={"UDP","TCP","TLS"};transport.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,modes));transport.setSelection(Math.max(0,java.util.Arrays.asList(modes).indexOf(prefs.getString("transport","UDP"))));add(c,txt("传输协议",12,SECOND,true),match,wrap);add(c,transport,match,48);Switch record=new Switch(this);record.setText("自动录制每次通话");record.setChecked(prefs.getBoolean("record",false));record.setOnCheckedChangeListener((b,v)->{prefs.edit().putBoolean("record",v).apply();if(PhoneService.instance!=null)cmd("autorecord",v);});gap(c,8);add(c,action("注册 / 重新连接",Color.WHITE,ACCENT,()->{if(state().equals("active")||state().equals("ringing")||state().equals("dialing")){toast("请先结束通话");return;}try{String h=host.getText().toString().trim(),u=user.getText().toString().trim(),dm=domain.getText().toString().trim(),tr=modes[transport.getSelectedItemPosition()];int p=Integer.parseInt(port.getText().toString());if(h.isEmpty()||u.isEmpty()||dm.isEmpty()||p<1||p>65535)throw new IllegalArgumentException("检查地址、账号和端口");String pw=submittedPassword(password,CredentialStore.account(h,dm,u));if(pw==null)return;pending=new JSONObject().put("host",h).put("port",p).put("domain",dm).put("user",u).put("password",pw).put("transport",tr).put("record",record.isChecked());prefs.edit().putString("host",h).putString("port",""+p).putString("domain",dm).putString("user",u).putString("transport",tr).putBoolean("record",record.isChecked()).apply();password.setText("");password.setHint(passwordHint());requestStart();}catch(Exception e){toast(e.getMessage());}}),match,48);gap(c,7);add(c,action("注销并关闭后台服务",RED,0xffffe6ec,()->{if(PhoneService.instance!=null)PhoneService.instance.disconnectAndStop();}),match,48);add(list,c,match,wrap);gap(list,10);LinearLayout recordCard=card();add(recordCard,txt("通话录音",20,INK,true),match,wrap);add(recordCard,record,match,48);add(recordCard,txt("开启后从下一次通话起，自动录下双方声音并合成一个文件。关闭时，通话中也可点“录音”手动录制。在“通话”页点记录可播放、导出或删除，每分钟约占 3 MB。录音前请告知对方并遵守当地法律。",12,SECOND,false),match,wrap);add(list,recordCard,match,wrap);gap(list,10);add(list,backgroundSettings(),match,wrap);gap(list,10);add(list,soundSettings(),match,wrap);gap(list,10);LinearLayout islandSettings=card();add(islandSettings,txt("通话灵动岛",18,INK,true),match,wrap);
        Switch inApp=new Switch(this);inApp.setText("应用内显示实时通话声纹");inApp.setChecked(prefs.getBoolean("call_island",true));add(islandSettings,inApp,match,48);inApp.setOnCheckedChangeListener((b,v)->{prefs.edit().putBoolean("call_island",v).apply();refresh();});
        Switch overlay=new Switch(this);overlay.setText("后台悬浮灵动岛（需悬浮窗权限）");overlay.setChecked(prefs.getBoolean("call_island_overlay",false));add(islandSettings,overlay,match,wrap);overlay.setOnCheckedChangeListener((b,v)->{prefs.edit().putBoolean("call_island_overlay",v).apply();if(v&&!android.provider.Settings.canDrawOverlays(this))requestOverlay();});
        add(islandSettings,action("管理悬浮窗权限",ACCENT,0xffe9eafb,this::requestOverlay),match,48);add(islandSettings,txt("仅在通话、呼叫或来电期间显示；声纹由实时音频振幅生成，不新增录音。后台悬浮窗默认关闭，锁屏时隐藏。",12,SECOND,false),match,wrap);add(list,islandSettings,match,wrap);gap(list,10);LinearLayout logs=card();add(logs,txt("运行日志",18,INK,true),match,wrap);dynamic=column();add(logs,dynamic,match,wrap);add(list,logs,match,wrap);gap(list,10);LinearLayout about=card();add(about,txt("LineFacet · Android",18,INK,true),match,wrap);add(about,txt(BuildConfig.VERSION_NAME+"\n由戴戴的Linux开发 · GPLv3\n©2026"+(java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)>2026?"-"+java.util.Calendar.getInstance().get(java.util.Calendar.YEAR):""),14,SECOND,false),match,wrap);gap(about,8);updateButton=action(UpdateDialogs.label(),ACCENT,0xffe9eafb,()->updates.pressed());add(about,updateButton,match,48);add(list,about,match,wrap);flex(body,scroll(list),false,1);}
    private LinearLayout soundSettings(){
        LinearLayout c=card();add(c,txt("铃声与提示音",20,INK,true),match,wrap);
        Switch k=new Switch(this);k.setText("拨号键音 · 钢琴（使用媒体音量）");k.setChecked(prefs.getBoolean("piano_keys",true));k.setOnCheckedChangeListener((b,v)->{prefs.edit().putBoolean("piano_keys",v).apply();if(v&&piano!=null)piano.key(this,"1",state().equals("active"));});add(c,k,match,48);
        add(c,txt("点击名称立即使用，右侧播放按钮仅试听。导入的铃声排在列表最后，长按可删除。",12,SECOND,false),match,wrap);
        toneSection(c,ToneLibrary.RING,"来电铃声");gap(c,12);toneSection(c,ToneLibrary.SMS,"短信提示音");
        gap(c,8);add(c,txt("铃声独立保存，静音 / 振动及勿扰时不播放；短信音在后台收信时同样生效。",12,SECOND,false),match,wrap);return c;
    }
    private void toneSection(LinearLayout c,String kind,String title){
        gap(c,8);add(c,txt(title,17,INK,true),match,wrap);gap(c,4);
        gap(c,4);add(c,action(ToneLibrary.RING.equals(kind)?"＋ 从手机文件导入来电铃声":"＋ 从手机文件导入短信铃声",ACCENT,0xffe9eafb,()->pickAudio(kind)),match,48);
        gap(c,4);add(c,action("从手机系统铃声导入",ACCENT,0xffe9eafb,()->pickSystemTone(kind)),match,48);gap(c,4);
        LinearLayout list=column();toneLists.put(kind,list);add(c,list,match,wrap);populateTones(kind);
    }
    private final class ToneOption {
        final String id,name;final LinearLayout selectArea;final TextView check,label;
        ToneOption(String id,String name,LinearLayout selectArea,TextView check,TextView label){this.id=id;this.name=name;this.selectArea=selectArea;this.check=check;this.label=label;}
        void mark(boolean selected){check.setText(selected?"✓":"○");check.setTextColor(selected?ACCENT:SECOND);label.setTextColor(selected?ACCENT:INK);label.setTypeface(Typeface.DEFAULT,selected?Typeface.BOLD:Typeface.NORMAL);selectArea.setBackground(bg(selected?0xffe9e6ff:Color.TRANSPARENT,16));selectArea.setSelected(selected);selectArea.setContentDescription(name+(selected?"，当前已选中":"，点击设为铃声"));}
    }
    private void populateTones(String kind){
        LinearLayout list=toneLists.get(kind);if(list==null)return;
        // A list rebuild (e.g. after importing audio) must release any old play button.
        stopPreview();list.removeAllViews();toneOptions.put(kind,new java.util.ArrayList<>());
        addToneOption(list,kind,"system","系统默认");addToneOption(list,kind,"silent","无声");
        String[] presets=ToneLibrary.names(kind);for(int i=0;i<presets.length;i++)addToneOption(list,kind,"builtin:"+i,presets[i]);
        JSONArray imported=ToneLibrary.imports(this,kind);for(int i=0;i<imported.length();i++){JSONObject o=imported.optJSONObject(i);if(o!=null&&!o.optString("id").isEmpty())addToneOption(list,kind,o.optString("id"),o.optString("name"));}
        markToneSelection(kind);
    }
    private void addToneOption(LinearLayout list,String kind,String id,String name){
        LinearLayout line=row();line.setPadding(0,dp(2),0,dp(2));
        LinearLayout choice=row();choice.setMinimumHeight(dp(52));choice.setPadding(dp(8),dp(4),dp(6),dp(4));
        TextView check=txt("○",20,SECOND,true);check.setGravity(Gravity.CENTER);add(choice,check,28,wrap);
        TextView label=txt(name,15,INK,false);label.setMaxLines(2);label.setEllipsize(android.text.TextUtils.TruncateAt.END);choice.addView(label,new LinearLayout.LayoutParams(0,wrap,1));
        line.addView(choice,new LinearLayout.LayoutParams(0,wrap,1));
        ToneOption option=new ToneOption(id,name,choice,check,label);toneOptions.get(kind).add(option);
        choice.setFocusable(true);choice.setOnClickListener(v->{prefs.edit().putString("tone_"+kind,id).apply();markToneSelection(kind);});
        if(id.startsWith("file:"))choice.setOnLongClickListener(v->{new AlertDialog.Builder(this).setTitle("删除导入的铃声？").setMessage(name).setNegativeButton("取消",null).setPositiveButton("删除",(d,w)->{ToneLibrary.deleteImport(this,kind,id);toast("已删除");}).show();return true;});
        gap(line,6);
        TextView play=action("▶",ACCENT,0xffefedff,()->{});play.setTextSize(18);play.setContentDescription("播放 "+name);play.setFocusable(true);
        play.setOnClickListener(v->previewTone(kind,id,play));
        if("silent".equals(id)){play.setText("—");play.setContentDescription("无声，不可播放");play.setEnabled(false);play.setFocusable(false);play.setAlpha(.45f);}
        add(line,play,48,48);add(list,line,match,wrap);
    }
    private void markToneSelection(String kind){java.util.List<ToneOption> options=toneOptions.get(kind);if(options==null)return;String selected=ToneLibrary.selected(this,kind);for(ToneOption option:options)option.mark(option.id.equals(selected));}
    private void stopPreview(){MediaPlayer old=preview;preview=null;ToneLibrary.release(old);if(previewButton!=null){previewButton.setText("▶");Object description=previewButton.getTag();previewButton.setContentDescription(description instanceof String?(String)description:"播放铃声");previewButton=null;}}
    private void previewTone(String kind,String id,TextView button){
        boolean toggleOff=previewButton==button;stopPreview();if(toggleOff)return;
        if(CallIsland.visibleFor(state())){toast("请结束通话后试听");return;}
        if(ToneLibrary.mediaMuted(this))toast("媒体音量为 0，请按音量键调高");
        try{preview=ToneLibrary.preview(this,kind,id);if(preview!=null){previewButton=button;button.setTag(button.getContentDescription().toString());button.setText("■");button.setContentDescription("停止播放 "+ToneLibrary.label(this,kind,id));preview.setOnCompletionListener(p->{if(preview==p)stopPreview();});preview.setOnErrorListener((p,what,extra)->{if(preview==p){stopPreview();toast("音频播放失败");}return true;});}}catch(Exception e){stopPreview();toast("无法播放："+e.getMessage());}
    }
    private void pickSystemTone(String kind){stopPreview();boolean ring=ToneLibrary.RING.equals(kind);Intent i=new Intent(android.media.RingtoneManager.ACTION_RINGTONE_PICKER).putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_TYPE,ring?android.media.RingtoneManager.TYPE_RINGTONE:android.media.RingtoneManager.TYPE_NOTIFICATION).putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT,true).putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT,true);try{startActivityForResult(i,ring?SYSTEM_RING:SYSTEM_SMS);}catch(Exception e){toast("系统铃声选择器不可用，可通过导入选取音频");}}
    private void pickAudio(String kind){stopPreview();Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_MIME_TYPES,new String[]{"audio/*","application/ogg","application/x-ogg","application/octet-stream"});try{startActivityForResult(i,ToneLibrary.RING.equals(kind)?IMPORT_RING:IMPORT_SMS);}catch(Exception e){toast("没有可用的音频文件选择器");}}
    @Override protected void onActivityResult(int request,int result,Intent data){super.onActivityResult(request,result,data);if(result!=RESULT_OK||data==null)return;if(request==EXPORT_RECORDING){if(data.getData()!=null&&!exportPath.isEmpty())writeExport(data.getData());return;}boolean system=request==SYSTEM_RING||request==SYSTEM_SMS;if(!system&&request!=IMPORT_RING&&request!=IMPORT_SMS)return;String kind=(request==IMPORT_RING||request==SYSTEM_RING)?ToneLibrary.RING:ToneLibrary.SMS;android.net.Uri uri=system?data.getParcelableExtra(android.media.RingtoneManager.EXTRA_RINGTONE_PICKED_URI):data.getData();if(system&&(uri==null||android.media.RingtoneManager.isDefault(uri))){prefs.edit().putString("tone_"+kind,uri==null?"silent":"system").apply();markToneSelection(kind);return;}if(uri==null)return;toast("正在导入音频");new Thread(()->{try{ToneLibrary.importAudio(getApplicationContext(),kind,uri);runOnUiThread(()->{if(!isDestroyed()){markToneSelection(kind);toast("导入成功，已设为当前声音");}});}catch(Exception e){runOnUiThread(()->{if(!isDestroyed())toast("导入失败："+e.getMessage());});}},"linefacet-tone-import").start();}
    private void requestOverlay(){try{startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,android.net.Uri.parse("package:"+getPackageName())));}catch(Exception e){toast("请在系统设置中手动授权悬浮窗");}}
    private void requestStart(){if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},7);return;}if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED&&!prefs.getBoolean("notificationAsked",false)){prefs.edit().putBoolean("notificationAsked",true).apply();requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},8);return;}startPhone();}
    private void startPhone(){if(pending==null)return;Intent i=new Intent(this,PhoneService.class).putExtra("config",pending.toString());pending=null;if(Build.VERSION.SDK_INT>=26)startForegroundService(i);else startService(i);toast("正在连接，请查看顶部状态");select(0);}
    @Override public void onRequestPermissionsResult(int r,String[] p,int[] result){super.onRequestPermissionsResult(r,p,result);if(r==7&&result.length>0&&result[0]==PackageManager.PERMISSION_GRANTED)requestStart();else if(r==8)startPhone();else if(r==7){pending=null;toast("需要麦克风权限才能通话");}}
    private void toast(String s){Toast.makeText(this,s,Toast.LENGTH_SHORT).show();}
}
