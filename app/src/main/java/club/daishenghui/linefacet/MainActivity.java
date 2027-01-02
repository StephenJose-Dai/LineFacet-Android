package club.daishenghui.linefacet;
import android.Manifest;import android.app.*;import android.content.*;import android.content.pm.PackageManager;import android.content.res.Configuration;import android.graphics.Color;import android.graphics.Typeface;import android.graphics.drawable.GradientDrawable;import android.media.MediaPlayer;import android.os.*;import android.text.InputType;import android.view.*;import android.widget.*;import org.json.*;import java.io.File;import java.util.Locale;

/** Adaptive native Android UI. Layout is based on actual available width and height in dp. */
public final class MainActivity extends Activity {
    private static final int INK=0xff202445,SECOND=0xff666b8c,ACCENT=0xff634af1,LIGHT=0xffeef0fc,WHITE=0xfffafaff,GREEN=0xff19b967,RED=0xffdc465d;
    private final Handler timer=new Handler(Looper.getMainLooper());private LinearLayout root,body,nav,detailPane;private TextView status,account,number,callButton,videoButton,conferenceButton,hang,callBack;private LinearLayout callCard;private Runnable backgroundStatus;private LinearLayout dynamic;private int page=0;private String digits="",lastRender="",lastState="";private boolean volumeWarned=false,wide,expanded,shortScreen,waitingVideo;private Runnable pendingCamera,pendingCameraDeny;private String chatPeer="";private final java.util.ArrayList<String> smsTo=new java.util.ArrayList<>();private final java.util.Map<String,String> drafts=new java.util.HashMap<>();private JSONObject pending;private MediaPlayer player;private android.content.SharedPreferences prefs;
    private CallIsland island;
    private static final int MORE=5,TONE_RING=6,TONE_SMS=7,TONE_WAIT=8,BLOCK=9,CHAT=10,NEW_SMS=11,ABOUT=12,VOICEMAIL=13;
    /** Pages that fill the screen, without title bar and navigation. */
    private static boolean full(int page){return page==CHAT||page==NEW_SMS||page==VOICEMAIL;}
    private static int tab(int page){return full(page)?2:page==MORE?5:Math.min(page,4);}
    private static int tonePageOf(String kind){return ToneLibrary.RING.equals(kind)?TONE_RING:ToneLibrary.WAIT.equals(kind)?TONE_WAIT:TONE_SMS;}
    private CallScreen callScreen;private BackdropView backdrop;private static Backdrops.Choice callPhoto;private PowerManager.WakeLock nearEar;
    /** The user collapsed the call screen to use other pages; a new call always opens it again. */
    private static boolean callHidden;
    private final CallScreen.Host callHost=new CallScreen.Host(){
        @Override public void command(String name,Object... args){cmd(name,args);}
        @Override public boolean toggleSpeaker(){PhoneService s=PhoneService.instance;return s!=null&&s.toggleSpeaker();}
        @Override public void key(String k){MainActivity.this.key(k);}
        @Override public void conference(boolean members){conferenceUi(members);}
        @Override public void minimize(){
            KeyguardManager k=(KeyguardManager)getSystemService(KEYGUARD_SERVICE);if(!k.isKeyguardLocked()){callHidden=true;refresh();return;}
            // Other pages must not be visible above the lock screen.
            if(Build.VERSION.SDK_INT>=26)k.requestDismissKeyguard(MainActivity.this,new KeyguardManager.KeyguardDismissCallback(){@Override public void onDismissSucceeded(){callHidden=true;refresh();}});else toast("请先解锁手机");
        }
    };
    private UpdateDialogs updates;private TextView updateButton;private boolean visible;
    private ToneLibrary.Piano piano;private MediaPlayer preview;
    private final java.util.Map<String,LinearLayout> toneLists=new java.util.HashMap<>();
    private final java.util.Map<String,java.util.List<ToneOption>> toneOptions=new java.util.HashMap<>();
    private final SharedPreferences.OnSharedPreferenceChangeListener toneListener=(p,key)->{
        for(String kind:TONES)if(("tone_"+kind).equals(key))markToneSelection(kind);else if(("tones_"+kind).equals(key))populateTones(kind);
    };private static final String[] TONES={ToneLibrary.RING,ToneLibrary.SMS,ToneLibrary.WAIT};
    /** Request codes: the position in TONES is added. ONE_ codes import a sound for the contact being edited. */
    private static final int IMPORT_TONE=40,SYSTEM_TONE=50,ONE_TONE=60,PICK_PHOTO=70,PICK_FILE=71,TAKE_PHOTO=72;
    private String pendingMessageId="";private String pendingMessageText="";private long pendingMessageAt;
    private final String[] labels={"拨号","通话","短信","联系人","设置","更多"};
    int dp(float x){return (int)(getResources().getDisplayMetrics().density*x+.5f);}private int match=-1,wrap=-2;
    GradientDrawable oval(int fill){GradientDrawable g=new GradientDrawable();g.setShape(GradientDrawable.OVAL);g.setColor(fill);return g;}
    GradientDrawable bg(int fill,float radius){GradientDrawable g=new GradientDrawable();g.setColor(fill);g.setCornerRadius(dp(radius));return g;}
    GradientDrawable gradient(int a,int b,float radius){GradientDrawable g=new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{a,b});g.setCornerRadius(dp(radius));return g;}
    LinearLayout column(){LinearLayout x=new LinearLayout(this);x.setOrientation(LinearLayout.VERTICAL);return x;}
    LinearLayout row(){LinearLayout x=new LinearLayout(this);x.setOrientation(LinearLayout.HORIZONTAL);x.setGravity(Gravity.CENTER_VERTICAL);return x;}
    TextView txt(String s,float size,int color,boolean bold){TextView t=new TextView(this);t.setText(Lang.L(s));t.setTextSize(size);t.setTextColor(color);if(bold)t.setTypeface(Typeface.DEFAULT,Typeface.BOLD);return t;}
    /** A round button showing one symbol (send arrow, emoji, paper clip): the symbol is sized in dp, not sp, and
     *  drawn without font padding, so large system fonts or display sizes can't push it out of its circle. */
    TextView glyph(String s,int color,int fill,float size,Runnable run){TextView t=action(s,color,fill,run);t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP,size);t.setIncludeFontPadding(false);t.setPadding(0,0,0,0);t.setMinHeight(0);t.setMinWidth(0);return t;}
    TextView action(String s,int color,int fill,Runnable run){TextView t=txt(s,15,color,true);t.setGravity(Gravity.CENTER);t.setMinHeight(dp(48));t.setPadding(dp(8),dp(5),dp(8),dp(5));t.setBackground(bg(fill,24));t.setClickable(true);t.setOnClickListener(v->run.run());pressed(t);return t;}
    /** Gives way a little while touched, so that a tap is seen to be noticed. */
    static void pressed(View v){v.setOnTouchListener((x,e)->{int a=e.getActionMasked();if(a==MotionEvent.ACTION_DOWN){x.setScaleX(.97f);x.setScaleY(.97f);}else if(a==MotionEvent.ACTION_UP||a==MotionEvent.ACTION_CANCEL){x.setScaleX(1);x.setScaleY(1);}return false;});}
    void add(LinearLayout p,View v,int w,int h){p.addView(v,new LinearLayout.LayoutParams(w<0?w:dp(w),h<0?h:dp(h)));}
    private void flex(LinearLayout p,View v,boolean horizontal,float weight){p.addView(v,new LinearLayout.LayoutParams(horizontal?0:match,horizontal?match:0,weight));}
    void gap(LinearLayout p,int size){add(p,new View(this),p.getOrientation()==0?size:1,p.getOrientation()==0?1:size);}
    LinearLayout card(){LinearLayout l=column();l.setPadding(dp(14),dp(12),dp(14),dp(12));l.setBackground(bg(WHITE,23));l.setElevation(dp(2));return l;}
    private ScrollView scroll(LinearLayout child){ScrollView s=new ScrollView(this);s.setFillViewport(false);s.setClipToPadding(false);s.addView(child,new ScrollView.LayoutParams(match,wrap));return s;}
    private JSONObject snap(){return PhoneService.snapshot;}private String state(){return snap().optString("state","offline");}
    private JSONArray arr(String key){JSONArray a=snap().optJSONArray(key);return a==null?new JSONArray():a;}
    /** False while the terms page has to be shown first. A call in progress is never interrupted by it. */
    private boolean ready;
    /** What build() last showed: the app, or only the sign-in page. */
    private boolean signedIn,located;private static boolean guideShown;private TextView loginStatus,loginButton;private String loginProblem="",lastSignedOut="";private boolean loginTried;private long loginAt;private final String[] loginDraft=new String[4];
    @Override public void onCreate(Bundle saved){super.onCreate(saved);ready=TermsActivity.accepted(this)||CallIsland.visibleFor(state());if(!ready){startActivity(new Intent(this,TermsActivity.class));finish();return;}if(!PermissionActivity.allGranted(this)&&!CallIsland.visibleFor(state())){startActivity(new Intent(this,PermissionActivity.class));finish();return;}prefs=getSharedPreferences("linefacet",MODE_PRIVATE);Lang.init(this);prefs.registerOnSharedPreferenceChangeListener(toneListener);loadOfflineHistory();piano=new ToneLibrary.Piano(this);if(saved!=null){page=saved.getInt("page");exportPath=saved.getString("exportPath","");digits=saved.getString("digits","");chatPeer=saved.getString("chatPeer","");if(saved.getStringArrayList("smsTo")!=null)smsTo.addAll(saved.getStringArrayList("smsTo"));Bundle kept=saved.getBundle("drafts");if(kept!=null)for(String k:kept.keySet())drafts.put(k,kept.getString(k,""));for(int i=0;i<4;i++)loginDraft[i]=saved.getString("login"+i);loginTried=saved.getBoolean("loginTried");loginAt=SystemClock.elapsedRealtime();loginProblem=saved.getString("loginProblem","");pendingMessageId=saved.getString("pendingMessageId","");pendingMessageText=saved.getString("pendingMessageText","");pendingMessageAt=saved.getLong("pendingMessageAt",0);}getWindow().setStatusBarColor(0xff426bf0);getWindow().setNavigationBarColor(LIGHT);getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);if(saved==null&&getIntent().getBooleanExtra("open_dialer",false)){page=0;callHidden=false;}else if(saved==null&&getIntent().getBooleanExtra("open_sms",false)){page=CHAT;chatPeer=getIntent().getStringExtra("sms_peer")==null?"":getIntent().getStringExtra("sms_peer");}if(saved==null)callPhoto=null;updates=new UpdateDialogs(this);build();timer.post(tick);if(saved==null)updates.started();}
    @Override protected void onStart(){super.onStart();if(!ready)return;visible=true;PhoneService.activityStarted();KeepAlive.quit(this,false);Position.recheck();if(PhoneService.instance!=null)try{Intent i=new Intent(this,PhoneService.class).setAction("FOREGROUND");if(Build.VERSION.SDK_INT>=26)startForegroundService(i);else startService(i);}catch(IllegalStateException|SecurityException ignored){}else KeepAlive.resume(this);Backdrops.prepare(this);if(voicemail!=null)voicemail.resume();}
    @Override protected void onPause(){if(hidePassword!=null)hidePassword.run();super.onPause();}
    @Override protected void onStop(){if(!ready){super.onStop();return;}visible=false;PhoneService.callShown=false;holdNearEar(false);PhoneService.activityStopped();Position.follow(this,false);stopPreview();if(voicemail!=null)voicemail.suspend();super.onStop();}
    @Override protected void onNewIntent(Intent i){super.onNewIntent(i);if(!ready)return;setIntent(i);if(i.getBooleanExtra("open_dialer",false)){callHidden=false;refresh();}else if(i.getBooleanExtra("open_sms",false))openChat(i.getStringExtra("sms_peer")==null?"":i.getStringExtra("sms_peer"));}
    @Override public void onSaveInstanceState(Bundle b){for(int i=0;i<4;i++)b.putString("login"+i,loginDraft[i]);b.putBoolean("loginTried",loginTried);b.putString("loginProblem",loginProblem);b.putString("chatPeer",chatPeer);b.putStringArrayList("smsTo",smsTo);Bundle kept=new Bundle();for(java.util.Map.Entry<String,String> d:drafts.entrySet())kept.putString(d.getKey(),d.getValue());b.putBundle("drafts",kept);b.putInt("page",page);b.putString("exportPath",exportPath);b.putString("digits",digits);b.putString("pendingMessageId",pendingMessageId);b.putString("pendingMessageText",pendingMessageText);b.putLong("pendingMessageAt",pendingMessageAt);super.onSaveInstanceState(b);}
    @Override protected void onDestroy(){if(!ready){super.onDestroy();return;}updates.close();timer.removeCallbacks(tick);prefs.unregisterOnSharedPreferenceChangeListener(toneListener);stopPreview();if(piano!=null)piano.close();if(player!=null){player.release();player=null;}super.onDestroy();}
    private long resumed;
    private final Runnable tick=new Runnable(){public void run(){if(KeepAlive.quit(MainActivity.this)&&!CallIsland.visibleFor(state())){finishAndRemoveTask();return;}refresh();if(signedIn&&visible&&PhoneService.instance==null&&SystemClock.elapsedRealtime()-resumed>2000){resumed=SystemClock.elapsedRealtime();KeepAlive.resume(MainActivity.this);}if(updateButton!=null)updateButton.setText(UpdateDialogs.label());String problem=PhoneService.problem;if(!problem.isEmpty()){PhoneService.problem="";if(!signedIn)loginProblem=SignIn.explain(problem);else if(visible)toast(problem);}if(visible)updates.tick(CallIsland.visibleFor(state()));timer.postDelayed(this,visible?450:2000);}};
    private void loadOfflineHistory(){if(PhoneService.instance!=null)return;try{PhoneService.snapshot=new JSONObject().put("state","offline").put("detail","未注册").put("calls",Records.newest(this,"call")).put("messages",Records.newest(this,"message"));}catch(JSONException ignored){}}
    private void select(int p){stopPreview();page=p;build();}
    /** Only a conversation that has already begun may continue without location. */
    private boolean mayUse(){String s=state();return Position.ready(this)||s.equals("active")||s.equals("dialing");}
    /** Phones that draw under the system bars (edge-to-edge, gesture navigation): keep the bottom bar, the send button and the
     * header clear of them. Elsewhere the insets are 0 and nothing changes. */
    private int insetTop,insetLeft,insetRight,insetBottom,coverTop,coverLeft,coverRight,coverBottom;private LinearLayout headBar;private int headBase;
    /** Keeps the page inside what the user can actually see. Besides the window insets (which some phones
     *  consume or report as 0 while still drawing the app under the navigation / gesture bar), the visible
     *  display frame is measured: whatever part of the page lies outside it — system bars, a gesture bar,
     *  a keyboard the window was not resized for — becomes padding, so the bottom tabs and the send button
     *  are never cut off. */
    private void fitHead(){
        if(root==null)return;boolean head=headBar!=null&&headBar.getVisibility()==View.VISIBLE&&headBar.getLayoutParams()!=null;
        int t=Math.max(insetTop,coverTop),l=Math.max(insetLeft,coverLeft),r=Math.max(insetRight,coverRight),b=Math.max(insetBottom,coverBottom);
        if(root.getPaddingLeft()!=l||root.getPaddingTop()!=(head?0:t)||root.getPaddingRight()!=r||root.getPaddingBottom()!=b)root.setPadding(l,head?0:t,r,b);
        if(head&&headBar.getLayoutParams().height!=dp(headBase)+t){headBar.setPadding(dp(15),dp(7)+t,dp(12),dp(7));headBar.getLayoutParams().height=dp(headBase)+t;headBar.requestLayout();}
    }
    private void measureCover(){
        View f=root==null?null:(View)root.getParent();if(f==null||f.getWidth()==0)return;
        android.graphics.Rect v=new android.graphics.Rect();f.getWindowVisibleDisplayFrame(v);int[] at=new int[2];f.getLocationOnScreen(at);
        if(v.width()<=0||v.height()<=0)return;
        // Some phones (HyperOS / MIUI gesture navigation) lay the page out past the bottom edge of the screen
        // or under the gesture bar; the real screen size and the gesture area bound what can be seen.
        android.util.DisplayMetrics real=new android.util.DisplayMetrics();getWindowManager().getDefaultDisplay().getRealMetrics(real);
        int limit=Math.min(v.bottom,real.heightPixels);
        if(Build.VERSION.SDK_INT>=29&&f.getRootWindowInsets()!=null)limit=Math.min(limit,real.heightPixels-f.getRootWindowInsets().getMandatorySystemGestureInsets().bottom);
        int t=clampCover(v.top-at[1]),l=clampCover(v.left-at[0]),r=clampCover(at[0]+f.getWidth()-v.right),b=clampCover(at[1]+f.getHeight()-limit);
        if(t!=coverTop||l!=coverLeft||r!=coverRight||b!=coverBottom){coverTop=t;coverLeft=l;coverRight=r;coverBottom=b;root.post(this::fitHead);}
    }
    private int clampCover(int px){return px<=0?0:Math.min(px,getResources().getDisplayMetrics().heightPixels/2);}
    /** Largest text size (dp, at most max) at which s fits in width dp — labels keep their size whatever
     *  the system font scale, and long ones (English) shrink instead of being cut off. */
    float fitDp(String s,float width,float max){android.graphics.Paint p=new android.graphics.Paint();float size=max;while(size>8){p.setTextSize(size);if(p.measureText(s)<=width)break;size-=.5f;}return size;}
    private void build(){headBar=null;signedIn=SignIn.active(this);located=mayUse();voicemail=null;records=null;chat=null;newSms=null;detailPane=null;number=null;region=null;hidePassword=null;backgroundStatus=null;callCard=null;updateButton=null;stopPreview();toneLists.clear();toneOptions.clear();Configuration c=getResources().getConfiguration();wide=c.screenWidthDp>=600||c.orientation==Configuration.ORIENTATION_LANDSCAPE;expanded=c.screenWidthDp>=840;shortScreen=c.screenHeightDp<500;root=column();root.setBackground(gradient(0xffdce4ff,0xfff4f0ff,0));FrameLayout frame=new FrameLayout(this);frame.addView(root,new FrameLayout.LayoutParams(match,match));backdrop=new BackdropView(this);backdrop.setVisibility(View.GONE);frame.addView(backdrop,new FrameLayout.LayoutParams(match,match));callScreen=new CallScreen(this,c.screenHeightDp<480&&c.screenWidthDp>c.screenHeightDp,c.screenHeightDp,callHost);callScreen.setVisibility(View.GONE);frame.addView(callScreen,new FrameLayout.LayoutParams(match,match));setContentView(frame);frame.setOnApplyWindowInsetsListener((v,i)->{insetTop=i.getSystemWindowInsetTop();insetLeft=i.getSystemWindowInsetLeft();insetRight=i.getSystemWindowInsetRight();insetBottom=i.getSystemWindowInsetBottom();fitHead();return i;});frame.getViewTreeObserver().addOnGlobalLayoutListener(this::measureCover);getWindow().setStatusBarColor(0xff426bf0);getWindow().setNavigationBarColor(LIGHT);getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);if(!located){locationPage();return;}if(!signedIn){loginPage();return;}
        LinearLayout head=row();head.setPadding(dp(15),dp(7),dp(12),dp(7));head.setBackground(gradient(0xff376de9,0xff8051f6,0));ImageView logo=new ImageView(this);logo.setImageResource(R.drawable.ic_linefacet);add(head,logo,34,34);gap(head,9);TextView brand=txt("LineFacet",24,Color.WHITE,true);brand.setSingleLine(true);brand.setEllipsize(android.text.TextUtils.TruncateAt.END);head.addView(brand,new LinearLayout.LayoutParams(0,wrap,1));island=new CallIsland(this);island.setVisibility(View.GONE);island.setOnClickListener(v->{callHidden=false;refresh();});add(head,island,wide?176:150,42);status=action("未注册",Color.WHITE,0xff6e77dd,()->{if(CallIsland.visibleFor(state())){callHidden=false;refresh();}else select(4);});add(head,status,wrap,wrap);add(root,head,match,shortScreen?52:62);headBar=head;headBase=shortScreen?52:62;boolean full=full(page);head.setVisibility(full?View.GONE:View.VISIBLE);fitHead();
        LinearLayout main=wide?row():column();main.setGravity(Gravity.TOP);if(!full)main.setPadding(dp(10),dp(10),dp(10),dp(8));flex(root,main,false,1);
        // Bottom navigation: each tab is a rounded "bubble" with a clean vector icon above its label. The
        // selected one is a raised accent gradient pill (white icon+text); the others are flat and muted.
        nav=wide?column():row();nav.setGravity(Gravity.CENTER);nav.setBackground(bg(0xfff1f1fb,26));nav.setPadding(dp(5),dp(5),dp(5),dp(5));nav.setClipToPadding(false);nav.setClipChildren(false);
        int[] icons={R.drawable.ic_nav_dial,R.drawable.ic_nav_call,R.drawable.ic_nav_sms,R.drawable.ic_nav_contacts,R.drawable.ic_nav_settings,R.drawable.ic_nav_more};
        for(int i=0;i<labels.length;i++){final int pos=i;boolean on=i==tab(page);int fg=on?Color.WHITE:SECOND;
            LinearLayout item=column();item.setGravity(Gravity.CENTER);item.setPadding(dp(2),dp(7),dp(2),dp(6));item.setContentDescription(labels[i]);
            if(on){item.setBackground(gradient(0xff5b6ef5,0xff8a5cf6,20));item.setElevation(dp(3));}else item.setBackground(bg(Color.TRANSPARENT,20));
            ImageView ic=new ImageView(this);ic.setImageResource(icons[i]);ic.setColorFilter(fg);LinearLayout.LayoutParams ip=new LinearLayout.LayoutParams(dp(22),dp(22));ip.bottomMargin=dp(3);item.addView(ic,ip);
            TextView lab=txt(labels[i],12,fg,false);float cell=wide?(expanded?108:76)-16:(c.screenWidthDp-10f)/labels.length-10;lab.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP,fitDp(Lang.L(labels[i]),cell,wide&&shortScreen?11:12));lab.setGravity(Gravity.CENTER);lab.setSingleLine(true);lab.setIncludeFontPadding(false);lab.setEllipsize(android.text.TextUtils.TruncateAt.END);item.addView(lab,new LinearLayout.LayoutParams(wrap,wrap));
            item.setClickable(true);item.setOnClickListener(v->select(pos));pressed(item);
            LinearLayout.LayoutParams lp=wide?new LinearLayout.LayoutParams(match,0,1):new LinearLayout.LayoutParams(0,wrap,1);int m=dp(3);lp.setMargins(m,m,m,m);lp.gravity=Gravity.CENTER;nav.addView(item,lp);}
        // height follows the content (icon + label + padding is ~71dp at normal font size, more with large
        // fonts or display size): a fixed 65dp cut the labels off
        if(full){}else if(wide){add(main,nav,expanded?108:76,match);gap(main,10);}else{nav.setMinimumHeight(dp(65));add(root,nav,match,-2);}
        body=column();flex(main,body,wide,1);detailPane=null;dynamic=null;status.setText(label(state()));
        if(page==0){dialPage();}else if(page==1){historyPage();}else if(page==2){messagePage();}else if(page==3){contactsPage();}else if(page==CHAT){chat=new SmsPages.Conversation(this,chatPeer);flex(body,chat,false,1);((NotificationManager)getSystemService(NOTIFICATION_SERVICE)).cancel(13);}else if(page==NEW_SMS){newSms=new SmsPages.NewMessage(this,smsTo);flex(body,newSms,false,1);}else if(page==ABOUT)aboutPage();else if(page==TONE_RING)tonePage(ToneLibrary.RING);else if(page==TONE_SMS)tonePage(ToneLibrary.SMS);else if(page==TONE_WAIT)tonePage(ToneLibrary.WAIT);else if(page==BLOCK)flex(body,scroll(new BlockPage(this,()->select(4)).view),false,1);else if(page==MORE)morePage();else if(page==VOICEMAIL)voicemailPage();else settingsPage();lastRender="";refresh();}
    private void aboutPage(){AboutPage p=new AboutPage(this,()->select(4),()->updates.pressed());updateButton=p.updateButton;dynamic=p.logs;flex(body,scroll(p.view),false,1);}
    private String label(String s){switch(s){case "ready":return "● "+Lang.L("已注册");case "registering":return "◌ "+Lang.L("注册中");case "dialing":return "● "+Lang.L("呼叫中");case "ringing":return "● "+Lang.L("来电");case "active":return "● "+Lang.L("通话中");default:return snap().optBoolean("retrying")?"◌ "+Lang.L("重连中"):"○ "+Lang.L("未注册");}}
    private TextView region;
    private void dialPage(){
        int height=getResources().getConfiguration().screenHeightDp;LinearLayout work=wide?row():column();work.setGravity(Gravity.TOP);flex(body,work,false,1);
        LinearLayout above=column();callCard=column();callBack=action("返回通话界面",Color.WHITE,ACCENT,()->{callHidden=false;refresh();});callCard.setVisibility(View.GONE);add(callCard,callBack,match,48);gap(callCard,7);add(above,callCard,match,wrap);detailPane=column();flex(above,scroll(detailPane),false,1);
        LinearLayout dial=card();dial.setPadding(dp(12),dp(9),dp(12),dp(9));boolean letters=!shortScreen;
        if(wide){flex(work,dial,true,expanded?1.05f:1);gap(work,10);flex(work,above,true,1);}
        else{flex(work,above,false,1);gap(work,8);int free=height-62-65-18,tall=Math.max(290,Math.min(430,(int)(free*.66f)));letters=tall>=350;add(work,dial,match,tall);}
        LinearLayout line=row();line.setBackground(bg(0xffe9eafb,28));LinearLayout shown=column();shown.setGravity(Gravity.CENTER_VERTICAL);shown.setPadding(dp(16),0,dp(4),0);number=txt("",shortScreen?25:30,INK,true);number.setSingleLine();number.setEllipsize(android.text.TextUtils.TruncateAt.START);number.setIncludeFontPadding(false);add(shown,number,match,wrap);region=txt("",12,ACCENT,true);region.setSingleLine();add(shown,region,match,wrap);shown.setOnLongClickListener(v->{pasteNumber();return true;});line.addView(shown,new LinearLayout.LayoutParams(0,match,1));
        TextView del=action("⌫",ACCENT,Color.TRANSPARENT,()->{if(!digits.isEmpty())digits=digits.substring(0,digits.length()-1);updateNumber();});del.setContentDescription("删除一位，长按清空");del.setOnLongClickListener(v->{digits="";updateNumber();return true;});add(line,del,52,match);add(dial,line,match,shortScreen?45:56);gap(dial,6);
        String[] keys={"1","2","3","4","5","6","7","8","9","*","0","#"};String[] marks={"","ABC","DEF","GHI","JKL","MNO","PQRS","TUV","WXYZ","","+",""};for(int r=0;r<4;r++){LinearLayout rr=row();flex(dial,rr,false,1);for(int col=0;col<3;col++){int i=r*3+col;LinearLayout k=column();k.setGravity(Gravity.CENTER);k.setBackground(bg(0xffeff0ff,30));k.setElevation(dp(1));TextView a=txt(keys[i],letters?28:24,INK,true);a.setIncludeFontPadding(false);a.setGravity(Gravity.CENTER);add(k,a,match,wrap);if(letters&&!marks[i].isEmpty()){TextView b=txt(marks[i],i==10?14:11,i==10?ACCENT:SECOND,i==10);b.setIncludeFontPadding(false);b.setGravity(Gravity.CENTER);add(k,b,match,wrap);}LinearLayout.LayoutParams kp=new LinearLayout.LayoutParams(0,match,1);kp.setMargins(dp(3),dp(3),dp(3),dp(3));rr.addView(k,kp);k.setContentDescription(i==10?"0，长按输入加号":keys[i]);k.setSoundEffectsEnabled(false);k.setOnClickListener(v->key(keys[i]));if(i==10)k.setOnLongClickListener(v->{key("+");return true;});}}
        gap(dial,6);LinearLayout actions=row();callButton=action("☎  拨打",Color.WHITE,GREEN,this::callAction);actions.addView(callButton,new LinearLayout.LayoutParams(0,dp(48),1));
        videoButton=action("🎥",Color.WHITE,ACCENT,this::videoCallAction);videoButton.setContentDescription("视频通话（仅限分机互打）");LinearLayout.LayoutParams vp=new LinearLayout.LayoutParams(dp(60),dp(48));vp.leftMargin=dp(7);actions.addView(videoButton,vp);videoButton.setVisibility(snap().optBoolean("video_allowed")?View.VISIBLE:View.GONE);
        conferenceButton=action("👥",Color.WHITE,ACCENT,this::conferenceAction);conferenceButton.setContentDescription("发起多方会议（仅限分机）");LinearLayout.LayoutParams cfp=new LinearLayout.LayoutParams(dp(60),dp(48));cfp.leftMargin=dp(7);actions.addView(conferenceButton,cfp);conferenceButton.setVisibility(Conference.offered(snap())?View.VISIBLE:View.GONE);
        hang=action("挂断",Color.WHITE,RED,()->{if(state().equals("ringing")){callHidden=false;refresh();}else cmd("hangup");});LinearLayout.LayoutParams hp=new LinearLayout.LayoutParams(dp(64),dp(48));hp.leftMargin=dp(7);actions.addView(hang,hp);add(dial,actions,match,48);updateNumber();
    }
    /** Above the keypad: recent calls, or what fits the digits typed so far. */
    /** Signed out by the server (another device took over, or the administrator): back to the login page with the
     *  reason, once any call is over; not signed in again by itself (server doc 多设备登录 §3–4). */
    private boolean signedOut(){
        String so=snap().isNull("signed_out")?"":snap().optString("signed_out","");if(so.isEmpty()){lastSignedOut="";return false;}
        if(!signedIn||so.equals(lastSignedOut)||CallIsland.visibleFor(state()))return false;
        lastSignedOut=so;loginProblem=so;loginTried=false;KeepAlive.online(this,false);SignIn.set(this,false);page=0;build();return true;
    }
    /** Another device of this extension is in a call: only emergency numbers can be dialled here. */
    private void otherCallBanner(){
        if(snap().isNull("other_call"))return;String d=snap().optString("other_call","");if(d.isEmpty())return;
        TextView t=txt("此分机正在 "+d+" 上通话，本机只能拨打紧急号码，短信照常使用",13,0xffc04a00,false);t.setPadding(dp(12),dp(8),dp(12),dp(8));t.setBackground(bg(0xfffff1e6,12));add(detailPane,t,match,wrap);gap(detailPane,8);
    }
    private void dialTop(){
        if(detailPane==null)return;detailPane.removeAllViews();otherCallBanner();
        if(digits.isEmpty()||state().equals("active")){
            if(!state().equals("active")){add(detailPane,action("＋  拨打国外号码",ACCENT,WHITE,this::pickCountry),match,46);gap(detailPane,8);}
            recent(detailPane,arr("calls"),false,wide?3:8);if(expanded){gap(detailPane,8);recent(detailPane,arr("messages"),true,3);}return;
        }
        java.util.List<DialSearch.Hit> hits=DialSearch.find(this,digits);JSONObject known=Contacts.find(this,digits);
        if(!hits.isEmpty()){
            LinearLayout c=card();c.setPadding(dp(10),dp(6),dp(10),dp(6));for(DialSearch.Hit h:hits){
                LinearLayout r=row();r.setPadding(dp(4),dp(7),dp(4),dp(7));Avatars.Badge face=new Avatars.Badge(this);face.show(Avatars.of(this,h.contact));add(r,face,42,42);gap(r,11);LinearLayout words=column();TextView name=txt(h.contact.optString("name"),17,INK,true),num=txt(CallScreen.shortNumber(h.number),14,SECOND,false);for(TextView t:new TextView[]{name,num}){t.setSingleLine();t.setEllipsize(android.text.TextUtils.TruncateAt.END);add(words,t,match,wrap);}r.addView(words,new LinearLayout.LayoutParams(0,wrap,1));
                TextView go=txt("☎",19,Color.WHITE,true);go.setGravity(Gravity.CENTER);go.setBackground(bg(GREEN,20));add(r,go,40,40);r.setClickable(true);r.setFocusable(true);r.setContentDescription("呼叫 "+name.getText()+"，"+num.getText());r.setOnClickListener(v->callTo(h.number));add(c,r,match,wrap);
            }add(detailPane,c,match,wrap);gap(detailPane,8);
        }
        if(known!=null){add(detailPane,capsuleRow("✉","发送短信",()->writeTo(digits)),match,wrap);return;}
        LinearLayout c=card();c.setPadding(dp(10),dp(4),dp(10),dp(4));String typed=digits;add(c,capsuleRow("＋","新建联系人",()->editContact(null,typed)),match,wrap);add(c,capsuleRow("☺","添加到联系人",()->addToContact(typed)),match,wrap);add(c,capsuleRow("✉","发送短信",()->writeTo(typed)),match,wrap);add(detailPane,c,match,wrap);
    }
    private LinearLayout capsuleRow(String icon,String title,Runnable run){LinearLayout r=row();r.setPadding(dp(4),dp(7),dp(4),dp(7));TextView i=txt(icon,18,ACCENT,true);i.setGravity(Gravity.CENTER);i.setIncludeFontPadding(false);i.setBackground(bg(0xffe9e6ff,18));add(r,i,36,36);gap(r,12);r.addView(txt(title,16,ACCENT,true),new LinearLayout.LayoutParams(0,wrap,1));add(r,txt("›",22,SECOND,false),wrap,wrap);r.setClickable(true);r.setFocusable(true);r.setContentDescription(title);r.setOnClickListener(v->run.run());return r;}
    /** The number goes to a contact that already exists; the editor opens so that the user can check it. */
    private void addToContact(String phone){
        java.util.List<JSONObject> all=Contacts.all(this);if(all.isEmpty()){toast("还没有联系人，请新建");editContact(null,phone);return;}
        pick("添加到联系人","搜索姓名或号码",q->{java.util.List<Choice> out=new java.util.ArrayList<>();for(JSONObject o:all){String numbers=android.text.TextUtils.join("  ·  ",Contacts.numbers(o));if(Records.contains(q,o.optString("name"),numbers))out.add(new Choice(o.optString("name"),numbers,Avatars.of(this,o),()->editContact(o,phone)));}return out;});
    }
    private void pickCountry(){
        pick("选择国家或地区","搜索名称或国家码",q->{java.util.List<Choice> out=new java.util.ArrayList<>();for(String[] c:Countries.ALL)if(Records.contains(q,c[1],"+"+c[0]))out.add(new Choice(c[1],"+"+c[0],null,()->{digits=Countries.apply(c[0],digits);updateNumber();}));return out;});
    }
    private static final class Choice {final String title,detail;final Avatars.Face face;final Runnable run;Choice(String title,String detail,Avatars.Face face,Runnable run){this.title=title;this.detail=detail;this.face=face;this.run=run;}}
    /** Card with a search field and a list; choosing closes it. */
    private void pick(String title,String hint,java.util.function.Function<String,java.util.List<Choice>> find){
        Sheet d=new Sheet(this,title);LinearLayout c=d.card(null);EditText search=capsule(hint,"");add(c,search,match,wrap);gap(c,6);LinearLayout list=column();add(c,list,match,wrap);
        Runnable fill=()->{list.removeAllViews();java.util.List<Choice> found=find.apply(search.getText().toString());if(found.isEmpty())add(list,txt("没有找到",14,SECOND,false),match,48);for(Choice x:found){
            LinearLayout r=row();r.setMinimumHeight(dp(52));r.setPadding(dp(6),dp(6),dp(6),dp(6));if(x.face!=null){Avatars.Badge b=new Avatars.Badge(this);b.show(x.face);add(r,b,40,40);gap(r,11);LinearLayout words=column();add(words,txt(x.title,16,INK,true),match,wrap);add(words,txt(x.detail,13,SECOND,false),match,wrap);r.addView(words,new LinearLayout.LayoutParams(0,wrap,1));}
            else{r.addView(txt(x.title,16,INK,false),new LinearLayout.LayoutParams(0,wrap,1));add(r,txt(x.detail,16,ACCENT,true),wrap,wrap);}r.setClickable(true);r.setFocusable(true);r.setOnClickListener(v->{d.dismiss();x.run.run();});add(list,r,match,wrap);}};
        search.addTextChangedListener(new android.text.TextWatcher(){@Override public void beforeTextChanged(CharSequence s,int a,int b,int e){}@Override public void onTextChanged(CharSequence s,int a,int b,int e){}@Override public void afterTextChanged(android.text.Editable s){fill.run();}});fill.run();d.open();
    }
    /** Like the Android dialer: long-press the number to paste a copied number; a tap does nothing. */
    private void pasteNumber(){
        ClipboardManager cm=(ClipboardManager)getSystemService(CLIPBOARD_SERVICE);ClipData clip=cm==null?null:cm.getPrimaryClip();CharSequence t=clip!=null&&clip.getItemCount()>0?clip.getItemAt(0).coerceToText(this):null;
        String add=t==null?"":Numbers.clean(t.toString());if(add.isEmpty()){toast("剪贴板里没有可粘贴的号码");return;}digits+=add;updateNumber();
    }
    private void key(String k){if(piano!=null)piano.key(this,k,state().equals("active"));if(!volumeWarned&&!state().equals("active")&&ToneLibrary.Piano.enabled(this)&&ToneLibrary.mediaMuted(this)){volumeWarned=true;toast("媒体音量为 0，按音量键调高后可听到钢琴音");}if(state().equals("active")){if(!k.equals("+"))cmd("dtmf",k);}else if(digits.length()<128){digits+=k;updateNumber();}}
    private String topFor;
    private void updateNumber(){
        if(number==null)return;boolean active=state().equals("active");number.setText(active?"通话按键 · DTMF":digits.isEmpty()?"输入号码或姓名拼音":digits);number.setTextColor(digits.isEmpty()&&!active?SECOND:INK);number.setTextSize(digits.isEmpty()||active?shortScreen?17:19:shortScreen?24:29);
        String where=active?"":Countries.of(digits);region.setText(where.isEmpty()?"":"国际号码 · "+where);region.setVisibility(where.isEmpty()?View.GONE:View.VISIBLE);
        String now=digits+active;if(!now.equals(topFor)||detailPane.getChildCount()==0){topFor=now;dialTop();}
    }
    private void offerPhone(String to,String why){new AlertDialog.Builder(this).setTitle(to+" 没有接通").setMessage(why+"。要改用手机卡拨打吗？").setNegativeButton("取消",null).setPositiveButton("用手机卡拨打",(d,w)->phoneApp(to)).show();}
    private void phoneApp(String to){try{startActivity(new Intent(Intent.ACTION_DIAL,android.net.Uri.parse("tel:"+to)));}catch(ActivityNotFoundException|SecurityException e){toast("这台设备没有电话功能");}}
/** A call that waits for the connection. */
    private String waiting="";private long waitingSince;
    private void callAction(){callAction(false);}
    /** The video button only dials an extension on the LAN; a camera permission is requested first. */
    private void videoCallAction(){
        String s=state();if(s.equals("ringing")){callHidden=false;refresh();return;}if(CallIsland.visibleFor(s))return;if(digits.isEmpty()){toast("请输入号码");return;}
        if(!snap().optBoolean("video_allowed")){toast("当前账户不支持视频通话");return;}
        ensureCamera(()->callAction(true));
    }
    private String own(){return prefs.getString("user","");}
    private final Conference.Cmd conferenceCmd=this::cmd;
    /** 👥 on the dialer: pick extensions and start a server-mixed conference (voice or video). */
    private void conferenceAction(){
        if(CallIsland.visibleFor(state())){callHidden=false;refresh();return;}
        if(!Conference.offered(snap())){toast("服务器未开启会议功能");return;}
        if(!state().equals("ready")){toast("没有连接到服务器");return;}
        Conference.start(this,snap(),own(),conferenceCmd,this::ensureCamera);
    }
    /** From the call screen: 加人 (also turns a two-party extension call into a conference) or 成员. */
    private void conferenceUi(boolean members){
        if(members)Conference.members(this,snap(),own(),conferenceCmd);else Conference.add(this,snap(),own(),snap().optString("peer"),conferenceCmd);
    }
    private String upgradeShown="";private AlertDialog upgradeDialog;
    /** The server refused this version: explain once per refusal, keep the account, offer update and retry. */
    private void checkUpgrade(){
        JSONObject u=snap().optJSONObject("upgrade");
        if(u==null){upgradeShown="";if(upgradeDialog!=null&&upgradeDialog.isShowing())upgradeDialog.dismiss();upgradeDialog=null;return;}
        String key=u.toString();if(key.equals(upgradeShown)||!visible)return;upgradeShown=key;
        upgradeDialog=Conference.upgrade(this,u,()->{PhoneService p=PhoneService.instance;if(p!=null){p.retryLogin();toast("正在重新登录");}},()->AppUpdater.check(this,true));
    }
    private boolean versionRefused(){return snap().optJSONObject("upgrade")!=null;}
    private void callAction(boolean video){
        String s=state();if(s.equals("ringing")){callHidden=false;refresh();return;}if(CallIsland.visibleFor(s))return;if(digits.isEmpty()){toast("请输入号码");return;}if(CallScreen.shortNumber(digits).equals(prefs.getString("user",""))){toast("不能拨打自己的分机");return;}
        digits=Numbers.clean(digits);String to=Numbers.emergency(digits)?Numbers.key(digits):digits;
        // Version too low: the server will not take calls until the app is updated, but 110/119/120 still work by SIM.
        if(versionRefused()){if(Numbers.emergency(to))offerPhone(to,Lang.L("版本太低，网络电话暂时不能用"));else{upgradeShown="";checkUpgrade();}return;}
        if(call(to,video))return;
        if(PhoneService.instance==null){if(Numbers.emergency(to))offerPhone(to,"没有连接到服务器");else toast("没有连接到服务器");return;}waiting=to;waitingVideo=video;waitingSince=SystemClock.elapsedRealtime();toast("正在连接，连上后自动拨打");
    }
    private boolean call(String to){return call(to,false);}
    private boolean call(String to,boolean video){
        PhoneService p=PhoneService.instance;if(p==null||!p.dial(to,Numbers.emergency(to)?Position.uri():"",video&&!Numbers.emergency(to)))return false;waiting="";Contacts.used(this,to);refresh();return true;
    }
    /** Run the action once the camera permission is held, asking for it if needed. */
    private void ensureCamera(Runnable then){
        if(checkSelfPermission(Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED){then.run();return;}
        pendingCamera=then;requestPermissions(new String[]{Manifest.permission.CAMERA},14);
    }
    private void dialWaiting(){
        if(waiting.isEmpty())return;String to=waiting;if(state().equals("ready")){call(to,waitingVideo);return;}if(CallIsland.visibleFor(state())){waiting="";return;}if(SystemClock.elapsedRealtime()-waitingSince<12_000)return;waiting="";if(Numbers.emergency(to))offerPhone(to,"连接不上服务器");else toast("连接不上服务器，没有拨出");
    }
    private double udpAsked=-1;
    /** The server refused a call because of the transport. Changing it means giving up encryption, so the user decides. */
    private void offerUdp(){
        double at=snap().optDouble("needs_udp",0);if(udpAsked<0){udpAsked=System.currentTimeMillis()/1000d-15;}if(!visible||at<=udpAsked||CallIsland.visibleFor(state()))return;udpAsked=at;String to=lastPeer,mode=prefs.getString("transport","UDP");
        new AlertDialog.Builder(this).setTitle("改用 UDP 才能通话").setMessage("服务器只允许 UDP 连接拨打电话，现在用的是 "+mode+"。"+("TLS".equals(mode)?"UDP 不加密，在外网使用时建议先连接 VPN。":"")).setNegativeButton("取消",null).setPositiveButton("改用 UDP 并重拨",(d,w)->{PhoneService p=PhoneService.instance;if(p==null)return;p.useUdp();waiting=to;waitingSince=SystemClock.elapsedRealtime();toast("正在重新连接");}).show();
    }
    private void cmd(String name,Object... args){
        if(name.equals("answer")&&args.length>0&&Boolean.TRUE.equals(args[0])){answerVideo();return;}
        if(name.equals("add_video")){addVideo();return;}
        send(name,args);
    }
    /** Tell the engine whether the camera permission is held, so it may accept an incoming add-video re-INVITE. */
    private void sendCameraState(){if(PhoneService.instance!=null)send("camera",checkSelfPermission(Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED);}
    /** The peer asks to turn the call into a video call: accept (camera permission first) or decline. The
     *  engine answered 180 Ringing and holds the final answer until then; no choice in 45 s = declined,
     *  and the dialog closes by itself if the other side withdraws (CANCEL). The voice keeps going meanwhile. */
    private AlertDialog videoAsk;
    private void videoRequest(){
        boolean on=snap().optBoolean("video_request");
        if(on&&videoAsk==null){videoAsk=new AlertDialog.Builder(this).setTitle(Lang.L("对方请求打开视频")).setMessage(Lang.L("接受后会打开摄像头，通话继续；45 秒内不选择视为拒绝。")).setCancelable(false)
            .setNegativeButton(Lang.L("拒绝"),(d,w)->{videoAsk=null;send("video_answer",false);})
            .setPositiveButton(Lang.L("接受"),(d,w)->{videoAsk=null;acceptVideo();}).show();}
        else if(!on&&videoAsk!=null){try{videoAsk.dismiss();}catch(Exception ignore){}videoAsk=null;}
    }
    private void acceptVideo(){
        Runnable go=()->{send("camera",true);send("video_answer",true);};
        if(checkSelfPermission(Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED){go.run();return;}
        pendingCamera=go;pendingCameraDeny=()->{toast("没有摄像头权限，无法开启视频");send("video_answer",false);};requestPermissions(new String[]{Manifest.permission.CAMERA},14);
    }
    /** Upgrade the current voice call to video: get the camera permission first, like a video dial. */
    private void addVideo(){
        if(checkSelfPermission(Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED){send("add_video");return;}
        pendingCamera=()->send("add_video");pendingCameraDeny=()->toast("没有摄像头权限，无法开启视频");requestPermissions(new String[]{Manifest.permission.CAMERA},14);
    }
    private void send(String name,Object... args){PhoneService s=PhoneService.instance;if(s==null){toast("SIP 未启动");return;}JSONArray a=new JSONArray();for(Object x:args)a.put(x);s.command(name,a);}
    /** Answer a video call: get the camera permission first, but if it is refused still answer with audio. */
    private void answerVideo(){
        if(checkSelfPermission(Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED){send("answer",true);return;}
        pendingCamera=()->send("answer",true);pendingCameraDeny=()->send("answer",false);requestPermissions(new String[]{Manifest.permission.CAMERA},14);
    }
    private void refresh(){if(mayUse()!=located){build();return;}if(!located)return;checkUpgrade();if(signedOut())return;videoRequest();syncGroups();if(SignIn.active(this)!=signedIn){page=0;build();return;}if(!signedIn){syncLogin();return;}loginTried=false;loginProblem="";if(status==null)return;checkMessageResult();dialWaiting();offerUdp();if(visible)Locations.watch(this,snap());String s=state();if(preview!=null&&CallIsland.visibleFor(s))stopPreview();boolean showIsland=CallIsland.visibleFor(s)&&prefs.getBoolean("call_island",true);island.setVisibility(showIsland?View.VISIBLE:View.GONE);status.setVisibility(showIsland?View.GONE:View.VISIBLE);if(showIsland)island.update(snap());status.setText(label(s));if(!s.equals(lastState)){boolean was=CallIsland.visibleFor(lastState),now=CallIsland.visibleFor(s);if(s.equals("active"))sendCameraState();if(now&&!was&&!lastState.isEmpty()){callHidden=false;CallScreen.reset();callPhoto=null;}if(was&&!now){callHidden=false;callPhoto=null;backdrop.set(null);Backdrops.prepare(this);String why=snap().optString("detail");if(visible&&!why.startsWith("已取消")&&(why.contains("失败")||why.contains("中断")||why.contains("未确认"))&&!why.contains("要求使用 UDP")){if(Numbers.emergency(lastPeer))offerPhone(Numbers.key(lastPeer),why);else if(!why.contains("呼叫失败"))toast(why);}}if(now!=was)overLockScreen(now);lastState=s;setVolumeControlStream(s.equals("active")||s.equals("dialing")?android.media.AudioManager.STREAM_VOICE_CALL:s.equals("ringing")?android.media.AudioManager.STREAM_RING:android.media.AudioManager.STREAM_MUSIC);}
        if(page==0&&callCard!=null){boolean active=s.equals("active");updateNumber();boolean busy=active||s.equals("dialing")||s.equals("ringing");callButton.setText(s.equals("ringing")?"☎  来电":"☎  拨打");callButton.setEnabled(!busy||s.equals("ringing"));callButton.setAlpha(callButton.isEnabled()?1:.5f);hang.setVisibility(busy&&!s.equals("ringing")?View.VISIBLE:View.GONE);callCard.setVisibility(busy?View.VISIBLE:View.GONE);if(videoButton!=null)videoButton.setVisibility(!busy&&snap().optBoolean("video_allowed")?View.VISIBLE:View.GONE);if(conferenceButton!=null)conferenceButton.setVisibility(!busy&&Conference.offered(snap())?View.VISIBLE:View.GONE);}
        syncCallScreen(s);if(s.equals("ready")&&visible&&located&&!guideShown&&!GuideActivity.seen(this)){guideShown=true;startActivity(new Intent(this,GuideActivity.class));}else if(s.equals("ready"))suggestBackground();
        String sig=page+":"+BrandIcons.version+":"+snap().opt("other_call")+":"+arr("calls").toString()+":"+arr("messages").toString()+":"+(page==ABOUT?AppLog.version:0);if(!sig.equals(lastRender)){lastRender=sig;if(page==0&&detailPane!=null)dialTop();else if(records!=null)records.reload();else if(chat!=null)chat.reload();else if(page==ABOUT&&dynamic!=null){dynamic.removeAllViews();java.util.List<String> logs=AppLog.recent();if(logs.isEmpty())add(dynamic,txt("暂无日志",12,SECOND,false),match,wrap);for(String line:logs.subList(Math.max(0,logs.size()-60),logs.size()))add(dynamic,txt(line,12,SECOND,false),match,wrap);}}}
    /** Only a call may appear above the lock screen; everything else in the app stays behind it. */
    @SuppressWarnings("deprecation")
    private void overLockScreen(boolean on){
        if(Build.VERSION.SDK_INT>=27){setShowWhenLocked(on);setTurnScreenOn(on);}
        else{int f=WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED|WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON;if(on)getWindow().addFlags(f);else getWindow().clearFlags(f);}
    }
    /** Asked once, after the first successful registration. */
    private void suggestBackground(){
        if(!visible||!GuideActivity.seen(this)||prefs.getBoolean("background_asked",false)||!KeepAlive.enabled(this)||KeepAlive.unrestricted(this))return;prefs.edit().putBoolean("background_asked",true).apply();
        new AlertDialog.Builder(this).setTitle("允许 LineFacet 在后台运行？").setNegativeButton("以后再说",null).setPositiveButton("去允许",(d,w)->KeepAlive.askUnrestricted(this)).show();
    }
    private LinearLayout formatRow(){
        LinearLayout r=row();add(r,txt("录音格式",15,INK,false),wrap,wrap);Spinner s=new Spinner(this);s.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,AudioConverter.NAMES));s.setSelection(Math.max(0,java.util.Arrays.asList(AudioConverter.FORMATS).indexOf(Recordings.format(this))));r.addView(s,new LinearLayout.LayoutParams(0,dp(48),1));
        s.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){@Override public void onItemSelected(AdapterView<?> p,View v,int i,long id){prefs.edit().putString("recording_format",AudioConverter.FORMATS[i]).apply();}@Override public void onNothingSelected(AdapterView<?> p){}});return r;
    }
    private LinearLayout storageSettings(){
        LinearLayout c=card();add(c,txt("存储空间",20,INK,true),match,wrap);TextView sizes=txt("正在计算…",14,SECOND,false);sizes.setLineSpacing(dp(3),1);add(c,sizes,match,wrap);gap(c,8);
        Runnable measure=()->new Thread(()->{long rec=Recordings.size(Recordings.root(this)),cache=cacheSize(),log=AppLog.size(),db=Recordings.size(new File(getFilesDir(),"history.sqlite3"));runOnUiThread(()->sizes.setText("录音  "+AppUpdater.size(rec)+"\n通话和短信记录  "+AppUpdater.size(db)+"\n缓存  "+AppUpdater.size(cache)+"\n日志  "+AppUpdater.size(log)));},"linefacet-size").start();measure.run();
        add(c,action("清理缓存和日志",ACCENT,0xffe9eafb,()->{
            if(AppUpdater.state==AppUpdater.DOWNLOADING||AppUpdater.state==AppUpdater.READY){toast("正在更新，请稍后再清理");return;}
            new Thread(()->{for(File d:cacheFolders())Recordings.delete(d);AppLog.clear();runOnUiThread(()->{if(isDestroyed())return;toast("已清理");measure.run();Backdrops.prepare(this);});},"linefacet-clean").start();
        }),match,48);
        return c;
    }
    private File[] cacheFolders(){return new File[]{new File(getCacheDir(),"backdrops"),new File(getCacheDir(),"updates")};}
    private long cacheSize(){long n=0;for(File f:cacheFolders())n+=Recordings.size(f);return n;}
    private LinearLayout backdropSettings(){
        LinearLayout c=card();add(c,txt("通话背景",20,INK,true),match,wrap);String[] names={"动态和静态交替","静态图片","动态图片","不使用图片"},ids={Backdrops.MIXED,Backdrops.STILL,Backdrops.MOVING,Backdrops.NONE};
        Spinner s=new Spinner(this);s.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,names));s.setSelection(Math.max(0,java.util.Arrays.asList(ids).indexOf(Backdrops.mode(this))));add(c,s,match,48);
        s.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){@Override public void onItemSelected(AdapterView<?> p,View v,int i,long id){if(!ids[i].equals(Backdrops.mode(MainActivity.this))){prefs.edit().putString("call_backdrop",ids[i]).apply();Backdrops.prepare(MainActivity.this);}}@Override public void onNothingSelected(AdapterView<?> p){}});
        add(c,txt("来电和通话时显示必应每日图片，每次更换。图片会提前下载好，每张约 0.5 MB。",12,SECOND,false),match,wrap);return c;
    }
    private LinearLayout backgroundSettings(){
        LinearLayout c=card();add(c,txt("后台常驻",20,INK,true),match,wrap);
        Switch keep=new Switch(this);keep.setText("锁屏和后台保持在线");keep.setChecked(KeepAlive.enabled(this));add(c,keep,match,48);
        TextView note=txt("",12,SECOND,false);add(c,note,match,wrap);gap(c,6);
        TextView battery=action("",ACCENT,0xffe9eafb,()->KeepAlive.askUnrestricted(this));add(c,battery,match,48);gap(c,5);
        TextView lock=action("允许锁屏显示来电",ACCENT,0xffe9eafb,()->KeepAlive.askLockScreen(this));add(c,lock,match,48);gap(c,5);
        if(!Position.always(this)){add(c,action("始终允许定位",ACCENT,0xffe9eafb,()->Position.askAlways(this)),match,48);gap(c,5);}add(c,action("打开自启动设置",ACCENT,0xffe9eafb,()->KeepAlive.openAutoStart(this)),match,48);gap(c,5);add(c,action("锁屏弹出来电权限",ACCENT,0xffe9eafb,()->KeepAlive.openPopup(this)),match,48);
        backgroundStatus=()->{
            boolean free=KeepAlive.unrestricted(this);battery.setText(free?"✓ 已允许后台运行":"允许后台运行（建议）");battery.setEnabled(!free);battery.setAlpha(free?.6f:1);lock.setVisibility(KeepAlive.mayShowOnLockScreen(this)?View.GONE:View.VISIBLE);
            note.setText("未记住密码，重启手机后需要重新登录");note.setVisibility(CredentialStore.has(this)?View.GONE:View.VISIBLE);
        };backgroundStatus.run();
        keep.setOnCheckedChangeListener((b,v)->{prefs.edit().putBoolean("keep_alive",v).apply();KeepAlive.schedule(this,15*60_000L);if(PhoneService.instance!=null)PhoneService.instance.holdAwake();});return c;
    }
    @Override protected void onResume(){super.onResume();if(backgroundStatus!=null)backgroundStatus.run();}
    private String lastPeer="";
    private void syncCallScreen(String s){
        if(CallIsland.visibleFor(s))lastPeer=s.equals("ringing")?"":snap().optString("peer");
        boolean helping=CallIsland.visibleFor(s)&&!s.equals("ringing")&&Numbers.emergency(snap().optString("peer"));Position.follow(this,visible&&(helping||!CallIsland.visibleFor(s)&&page==0&&Numbers.emergency(digits)));callScreen.place(helping?Position.text():"");
        boolean show=CallIsland.visibleFor(s)&&!callHidden;
        if(show)callScreen.update(snap(),Contacts.label(this,snap().optString("peer")),Avatars.of(this,snap().optString("peer")),PhoneService.instance!=null&&PhoneService.instance.speakerEnabled());
        if(show){if(callPhoto==null)callPhoto=Backdrops.next(this);if(callPhoto==null)Backdrops.prepare(this);backdrop.set(callPhoto);}
        if(show!=(callScreen.getVisibility()==View.VISIBLE)){
            backdrop.setVisibility(show?View.VISIBLE:View.GONE);
            callScreen.setVisibility(show?View.VISIBLE:View.GONE);root.setVisibility(show?View.INVISIBLE:View.VISIBLE);
            getWindow().setStatusBarColor(show?Color.TRANSPARENT:0xff426bf0);getWindow().setNavigationBarColor(show?Color.TRANSPARENT:LIGHT);getWindow().getDecorView().setSystemUiVisibility(show?View.SYSTEM_UI_FLAG_LAYOUT_STABLE|View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION:View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);callScreen.requestApplyInsets();
            if(show)((android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(callScreen.getWindowToken(),0);
        }
        PhoneService.callShown=visible&&show&&s.equals("ringing");
        int bright=WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;if(show&&s.equals("ringing"))getWindow().addFlags(bright);else getWindow().clearFlags(bright);
        holdNearEar(visible&&show&&!s.equals("ringing")&&PhoneService.instance!=null&&!PhoneService.instance.speakerEnabled());
    }
    /** Turns the screen off while the phone is held to the ear, so the cheek cannot press buttons. */
    private void holdNearEar(boolean on){
        if(nearEar==null){if(!on)return;PowerManager pm=(PowerManager)getSystemService(POWER_SERVICE);if(!pm.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK))return;nearEar=pm.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK,"linefacet:call");nearEar.setReferenceCounted(false);}
        if(on!=nearEar.isHeld()){if(on)nearEar.acquire();else nearEar.release(PowerManager.RELEASE_FLAG_WAIT_FOR_NO_PROXIMITY);}
    }
    @Override public void onBackPressed(){if(callScreen!=null&&callScreen.getVisibility()==View.VISIBLE){if(!callScreen.back())callHost.minimize();return;}if(!signedIn){super.onBackPressed();return;}if(records!=null&&records.back())return;if(page==VOICEMAIL){select(MORE);return;}if(full(page)){select(2);return;}if(page>4){select(4);return;}super.onBackPressed();}
    private RecordList records;
    private void historyPage(){records=new RecordList(this,RecordList.CALLS,this::callOptions);flex(body,records,false,1);}
    private SmsPages.Conversation chat;private SmsPages.NewMessage newSms;private String smsProgress="";private VoicemailPage voicemail;private String voicemailOpenId;
    private void morePage(){LinearLayout list=column();add(list,entry("语音留言","查看、播放、管理服务器上的语音留言",()->select(VOICEMAIL)),match,wrap);flex(body,scroll(list),false,1);}
    private void voicemailPage(){voicemail=new VoicemailPage(this,voicemailOpenId);voicemailOpenId=null;flex(body,voicemail,false,1);}
    /** Open the voicemail page and play a specific message, from a tapped missed-call notice. */
    void openVoicemail(String id){voicemailOpenId=id;select(VOICEMAIL);}
    private void messagePage(){
        records=new RecordList(this,RecordList.MESSAGES,o->openChat(Records.peer(o,true)));FrameLayout box=new FrameLayout(this);box.addView(records,new FrameLayout.LayoutParams(match,match));flex(body,box,false,1);
        TextView add=action("＋",Color.WHITE,ACCENT,()->select(NEW_SMS));add.setTextSize(28);add.setBackground(gradient(0xff4f6df0,0xff7a4df5,30));add.setElevation(dp(6));add.setContentDescription("新建短信");FrameLayout.LayoutParams p=new FrameLayout.LayoutParams(dp(60),dp(60));p.gravity=Gravity.BOTTOM|Gravity.END;p.setMargins(0,0,dp(16),dp(16));box.addView(add,p);
        TextView group=action("群",Color.WHITE,ACCENT,()->Groups.create(this));groupFab=group;group.setVisibility(Groups.mayCreate()?View.VISIBLE:View.GONE);group.setTextSize(18);group.setBackground(gradient(0xff7a5cf0,0xff9b6bf5,26));group.setElevation(dp(6));group.setContentDescription("新建群组（只限分机）");FrameLayout.LayoutParams gp=new FrameLayout.LayoutParams(dp(52),dp(52));gp.gravity=Gravity.BOTTOM|Gravity.END;gp.setMargins(0,0,dp(20),dp(88));box.addView(group,gp);
    }
    void openChat(String peer){chatPeer=Groups.is(peer)?peer:CallScreen.shortNumber(peer);select(CHAT);}
    void groupCmd(String name,Object... args){cmd(name,args);}
    private String lastCreated=null;boolean createdHere;
    /** The engine's groups (titles, members) and opening a group just created here. */
    private TextView groupFab;private String shownReads=null;private final java.util.Set<String> purged=new java.util.HashSet<>();
    /** Reads asked for with 查看已读 arrive in the snapshot (group_reads). Recalled attachments: the local copies go. */
    private void syncGroupExtras(){
        if(groupFab!=null)groupFab.setVisibility(Groups.mayCreate()?View.VISIBLE:View.GONE);
        JSONObject r=snap().optJSONObject("group_reads");String sig=r==null?"":r.toString();
        if(shownReads==null)shownReads=sig;else if(!sig.equals(shownReads)){shownReads=sig;if(r!=null&&wantReads){wantReads=false;Groups.showReads(this,r);}}
        JSONArray p=snap().optJSONArray("purge_files");if(p!=null)for(int i=0;i<p.length();i++){String id=p.optString(i);if(purged.add(id)){java.io.File f=Media.local(this,id);if(f!=null&&!f.delete())AppLog.w("撤回的附件没有删掉："+id,null);}}
    }
    boolean wantReads;
    private String kindsSeen="";
    /** The answer to op=number (or signing in / out) changes which buttons a conversation shows: build it again. */
    private void syncNumberKinds(){
        String sig=registered()+":"+snap().optString("number_kinds")+":"+snap().optString("file_service");
        if(sig.equals(kindsSeen))return;boolean first=kindsSeen.isEmpty();kindsSeen=sig;
        if(!first&&page==CHAT&&chat!=null&&!chat.typing())build();
    }
    private void syncGroups(){Groups.update(snap());syncGroupExtras();syncNumberKinds();String c=snap().optString("group_created","");if(lastCreated==null){lastCreated=c;return;}if(!c.equals(lastCreated)){lastCreated=c;if(createdHere&&!c.isEmpty()){createdHere=false;openChat(Groups.PREFIX+c);}}}
    /** Messages count as read only while the conversation is really on the screen. */
    boolean reading(){return visible&&!CallIsland.visibleFor(state());}
    String draft(String key){String s=drafts.get(key);return s==null?"":s;}
    void draft(String key,String text){if(text.isEmpty())drafts.remove(key);else drafts.put(key,text);}
    boolean sendingSms(){return !pendingMessageId.isEmpty();}
    String smsProgress(){return smsProgress;}
    void sendSms(java.util.List<String> to,String text){
        // messages also go out during a call (server doc 多设备登录 §6)
        if(sendingSms())return;if(!(state().equals("ready")||CallIsland.visibleFor(state()))||PhoneService.instance==null){toast("未连接服务器，暂时不能发送");return;}
        pendingMessageId=java.util.UUID.randomUUID().toString();pendingMessageText=text;pendingMessageAt=SystemClock.elapsedRealtime();smsProgress=to.size()>1?"正在发送 0/"+to.size()+"…":"正在发送…";cmd("messages",new JSONArray(to),text,pendingMessageId);syncComposer();
    }
    private void syncComposer(){if(chat!=null&&chat.composer!=null)chat.composer.sync();if(newSms!=null)newSms.composer.sync();}
    private void checkMessageResult(){
        if(!sendingSms())return;JSONObject r=snap().optJSONObject("message_result");boolean mine=r!=null&&pendingMessageId.equals(r.optString("request"));
        if(mine&&!r.optBoolean("finished")){String now="正在发送 "+r.optInt("done")+"/"+r.optInt("total")+"…";if(!now.equals(smsProgress)){smsProgress=now;pendingMessageAt=SystemClock.elapsedRealtime();syncComposer();}return;}
        if(!mine&&PhoneService.instance!=null&&SystemClock.elapsedRealtime()-pendingMessageAt<30000)return;
        String text=pendingMessageText;pendingMessageId="";pendingMessageText="";smsProgress="";if(!mine){toast("没有收到发送结果，请先核对短信记录再重试");syncComposer();return;}
        // Every text is in its conversation now, also one that did not get through; there it can be sent again.
        JSONArray failed=r.optJSONArray("failed");int bad=failed==null?0:failed.length(),all=r.optInt("total");boolean fromNew=draft("new").equals(text);for(java.util.Iterator<String> i=drafts.values().iterator();i.hasNext();)if(i.next().equals(text))i.remove();
        if(bad>0)toast(all==1?"短信未送达":"已发送 "+(all-bad)+" 人，"+bad+" 人未送达");else if(all>1)toast("已发送给 "+all+" 人");
        if(page==NEW_SMS&&fromNew){java.util.List<String> to=new java.util.ArrayList<>(smsTo);smsTo.clear();if(to.size()==1)openChat(to.get(0));else select(2);return;}
        if(fromNew)smsTo.clear();if(chat!=null&&chat.composer!=null&&chat.composer.text.getText().toString().equals(text))chat.composer.text.setText("");syncComposer();
    }
    /** Name and number of contacts for what is typed: name, pinyin digits or number. */
    java.util.List<String[]> people(String typed){
        java.util.List<String[]> out=new java.util.ArrayList<>();for(JSONObject o:Contacts.all(this))for(String n:Contacts.numbers(o))if(Records.contains(typed,o.optString("name"),n))out.add(new String[]{o.optString("name"),n});if(typed.matches("[0-9]+"))for(DialSearch.Hit h:DialSearch.find(this,typed)){boolean known=false;for(String[] x:out)known|=x[1].equals(h.number);if(!known)out.add(new String[]{h.contact.optString("name"),h.number});}return out;
    }
    LinearLayout personRow(String name,String number,String mark){
        LinearLayout r=row();r.setPadding(dp(8),dp(7),dp(8),dp(7));Avatars.Badge face=new Avatars.Badge(this);face.show(Avatars.of(this,number));add(r,face,42,42);gap(r,11);LinearLayout words=column();add(words,txt(name,16,INK,true),match,wrap);add(words,txt(number,13,SECOND,false),match,wrap);r.addView(words,new LinearLayout.LayoutParams(0,wrap,1));TextView m=txt(mark,20,ACCENT,true);m.setGravity(Gravity.CENTER);add(r,m,36,36);r.setTag(m);r.setClickable(true);r.setFocusable(true);r.setContentDescription(name+"，"+number);return r;
    }
    /** Contacts with a mark for each number chosen. to is changed only when the user confirms. */
    void pickPeople(java.util.List<String> to,Runnable done){
        java.util.List<String> chosen=new java.util.ArrayList<>(to);Sheet d=new Sheet(this,"选择联系人");LinearLayout c=d.card(null);EditText search=capsule("搜索姓名或号码","");add(c,search,match,wrap);gap(c,6);LinearLayout list=column();add(c,list,match,wrap);
        Runnable fill=()->{list.removeAllViews();java.util.List<String[]> found=people(search.getText().toString().trim());if(found.isEmpty())add(list,txt(Contacts.all(this).isEmpty()?"还没有联系人":"没有找到",14,SECOND,false),match,48);for(String[] x:found){
            java.util.function.Supplier<String> have=()->{for(String n:chosen)if(Contacts.sameNumber(n,x[1]))return n;return null;};LinearLayout r=personRow(x[0],x[1],have.get()!=null?"✓":"○");r.setOnClickListener(v->{String old=have.get();if(old!=null)chosen.remove(old);else if(chosen.size()>=Chats.PEOPLE){toast("一次最多发给 "+Chats.PEOPLE+" 人");return;}else chosen.add(x[1]);((TextView)r.getTag()).setText(old==null?"✓":"○");});add(list,r,match,wrap);}};
        search.addTextChangedListener(new android.text.TextWatcher(){@Override public void beforeTextChanged(CharSequence s,int a,int b,int e){}@Override public void onTextChanged(CharSequence s,int a,int b,int e){}@Override public void afterTextChanged(android.text.Editable s){fill.run();}});fill.run();d.button("取消",false,d::dismiss).button("确定",true,()->{to.clear();to.addAll(chosen);d.dismiss();done.run();}).open();
    }
    void chatMenu(String peer,java.util.List<JSONObject> messages){
        // the group entry only when both ends are SIP extensions (server doc 群组短信 §1)
        final boolean groupEntry=Groups.mayCreate()&&Boolean.TRUE.equals(peerExtension(CallScreen.shortNumber(peer)));
        menu(Contacts.nameOrNumber(this,peer),m->{addressMenu(m,peer);if(groupEntry)m.add("发起群聊",()->Groups.create(this,CallScreen.shortNumber(peer)));if(!messages.isEmpty())m.add("删除整个会话…",()->{java.util.List<String> ids=new java.util.ArrayList<>();for(JSONObject o:messages)ids.add(o.optString("id"));RecordList.delete(this,RecordList.MESSAGES,ids,()->{},()->select(2));});});
    }
    private void recent(LinearLayout out,JSONArray a,boolean messages,int limit){LinearLayout c=card();add(c,txt(messages?"短信记录":"通话记录",19,INK,true),match,wrap);if(a.length()==0)add(c,txt("暂无记录",14,SECOND,false),match,48);for(int i=0;i<Math.min(a.length(),limit);i++){JSONObject o=a.optJSONObject(i);if(o==null)continue;String target=o.optString("target"),src=o.optString("source"),dir=o.optString("direction");String peer=messages?(dir.contains("入")||dir.equals("inbound")?src:target):target;LinearLayout entry=column();entry.setPadding(dp(7),dp(10),dp(7),dp(10));entry.setBackground(bg(i%2==0?0xfff0f1fc:WHITE,15));LinearLayout top=row();Avatars.Badge face=new Avatars.Badge(this);face.show(Avatars.of(this,peer));add(top,face,34,34);gap(top,9);top.addView(txt((messages?"":dir+"  ")+Contacts.nameOrNumber(this,peer),16,INK,true),new LinearLayout.LayoutParams(0,wrap,1));add(entry,top,match,wrap);if(messages){boolean incoming=dir.contains("入")||dir.equals("inbound");TextView bubble=txt(o.optString("text"),15,INK,false);bubble.setPadding(dp(10),dp(7),dp(10),dp(7));bubble.setBackground(bg(incoming?0xffe9eaf3:0xffe0ddff,16));bubble.setTextIsSelectable(true);LinearLayout.LayoutParams bp=new LinearLayout.LayoutParams(wrap,wrap);bp.gravity=incoming?Gravity.START:Gravity.END;entry.addView(bubble,bp);}if(!messages&&!Contacts.label(this,peer).isEmpty())add(entry,txt(CallScreen.shortNumber(peer),14,SECOND,false),match,wrap);add(entry,txt(Records.time(o)+" · "+o.optString("state").replace("（非送达证明）","")+(messages?"":" · "+o.optInt("duration")+" 秒"),12,SECOND,false),match,wrap);entry.setOnClickListener(v->{if(messages)writeTo(peer);else callOptions(o);});gap(c,4);add(c,entry,match,wrap);}add(out,c,match,wrap);}
    interface Menu {void add(String name,Runnable run);}
    /** Every pop-up menu of the app: a card at the bottom with capsule buttons (like WeChat's action sheet);
     *  destructive entries in red, 取消 apart at the end. */
    void menu(String title,java.util.function.Consumer<Menu> fill){
        java.util.List<String> names=new java.util.ArrayList<>();java.util.List<Runnable> runs=new java.util.ArrayList<>();fill.accept((n,r)->{names.add(Lang.L(n));runs.add(r);});
        if(names.isEmpty())return;
        android.app.Dialog d=new android.app.Dialog(this);d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout card=column();card.setBackground(bg(0xfff6f7fc,26));card.setPadding(dp(14),dp(12),dp(14),dp(14));card.setClipToOutline(true);
        if(title!=null&&!title.isEmpty()){TextView t=txt(title,13,SECOND,false);t.setGravity(Gravity.CENTER);t.setSingleLine();t.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);t.setPadding(dp(8),dp(2),dp(8),dp(10));add(card,t,match,wrap);}
        ScrollView sv=new ScrollView(this);LinearLayout list=column();
        for(int i=0;i<names.size();i++){final Runnable r=runs.get(i);String n=names.get(i);boolean danger=n.matches(".*(删除|移除|撤回|退出|解散|拦截|黑名单).*")&&!n.contains("移出黑名单");
            TextView b=action(n,danger?RED:INK,Color.WHITE,()->{d.dismiss();r.run();});b.setTextSize(16);b.setBackground(bg(Color.WHITE,24));
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(match,dp(48));lp.topMargin=i==0?0:dp(8);list.addView(b,lp);}
        sv.addView(list);add(card,sv,match,wrap);
        TextView cancel=action("取消",SECOND,0xffe9eaf5,d::dismiss);cancel.setTextSize(16);cancel.setBackground(bg(0xffe9eaf5,24));LinearLayout.LayoutParams cp=new LinearLayout.LayoutParams(match,dp(48));cp.topMargin=dp(14);card.addView(cancel,cp);
        FrameLayout root=new FrameLayout(this);root.setPadding(dp(10),0,dp(10),dp(10));root.addView(card,new FrameLayout.LayoutParams(match,wrap,Gravity.BOTTOM));
        d.setContentView(root);android.view.Window w=d.getWindow();
        if(w!=null){w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));w.setLayout(match,wrap);w.setGravity(Gravity.BOTTOM);w.setDimAmount(.35f);}
        int h=getResources().getDisplayMetrics().heightPixels;sv.post(()->{if(sv.getHeight()>h*0.6){sv.getLayoutParams().height=(int)(h*0.6);sv.requestLayout();}});
        d.show();
    }
    private void reloadRecords(){if(records!=null)records.reload();if(chat!=null)chat.reload();lastRender="";refresh();}
    private void addressMenu(Menu m,String peer){JSONObject known=Contacts.find(this,peer);if(known==null&&!Numbers.hidden(peer)){m.add("新建联系人",()->editContact(null,CallScreen.shortNumber(peer)));m.add("添加到联系人",()->addToContact(CallScreen.shortNumber(peer)));}else if(known!=null)m.add("编辑联系人",()->editContact(known,""));
        if(Numbers.hidden(peer))return;if(Blocker.listed(this,peer))m.add("移出黑名单",()->{Blocker.remove(this,Blocker.NUMBERS,Numbers.key(peer));toast("已移出黑名单");});else m.add("加入黑名单",()->block(peer));}
    private void block(String peer){
        String key=Numbers.key(peer);new AlertDialog.Builder(this).setTitle("拦截 "+key+"？").setMessage("以后这个号码的来电会自动拒接，短信不再提醒。可在“设置 > 骚扰拦截”中恢复。").setNegativeButton("取消",null).setPositiveButton("拦截",(d,w)->{
            Blocker.add(this,Blocker.NUMBERS,key);if(!Blocker.is(this,Blocker.ON))Blocker.set(this,Blocker.ON,true);toast("已加入黑名单");}).show();
    }
    void blockedOptions(JSONObject o,String peer,Runnable changed){
        boolean sms=!o.optString("source").isEmpty();menu(Contacts.nameOrNumber(this,peer),m->{if(Blocker.listed(this,peer))m.add("移出黑名单",()->{Blocker.remove(this,Blocker.NUMBERS,Numbers.key(peer));toast("已移出黑名单");changed.run();});
            if(!Numbers.hidden(peer)){m.add("回拨",()->callTo(peer));m.add("发短信",()->writeTo(peer));if(Contacts.find(this,peer)==null)m.add("新建联系人",()->editContact(null,CallScreen.shortNumber(peer)));}
            if(sms)m.add("复制内容",()->{((ClipboardManager)getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("短信",o.optString("text")));toast("已复制");});m.add("删除记录",()->Records.delete(this,java.util.Collections.singletonList(o.optString("id")),false,n->changed.run()));});
    }
    private void writeTo(String peer){openChat(peer);}
    /** Opens the dial page and calls at once, like the phone's own contact list. */
    void callTo(String peer){if(CallIsland.visibleFor(state())){toast("请先结束通话");return;}digits=peer;select(0);callAction();}
    private void callOptions(JSONObject o){
        String peer=o.optString("target");menu(Contacts.nameOrNumber(this,peer),m->{
            String meeting=o.optString("conference");
            if(!meeting.isEmpty()&&Conference.offered(snap()))m.add("回到会议",()->{if(!state().equals("ready")){toast(CallIsland.visibleFor(state())?"请先结束通话":"没有连接到服务器");return;}cmd("rejoin",meeting,false);});
            if(Conference.title(peer)==null){m.add("回拨",()->callTo(peer));m.add("发短信",()->writeTo(peer));}else if(Conference.offered(snap()))m.add("再开一次会议",()->{if(!state().equals("ready")){toast("没有连接到服务器");return;}cmd("conference",new JSONArray(java.util.Arrays.asList(CallScreen.shortNumber(peer).split("\\*"))),false);});
            File all=Recordings.find(o,Recordings.ALL),mine=Recordings.find(o,Recordings.MINE),theirs=Recordings.find(o,Recordings.THEIRS);
            if(all!=null){m.add("播放完整通话录音",()->play(o,all));m.add("导出完整通话录音",()->exportRecording(o,all));}if(mine!=null)m.add("只听我方声音",()->play(o,mine));if(theirs!=null)m.add("只听对方声音",()->play(o,theirs));
            addressMenu(m,peer);if(Recordings.finished(o))m.add("删除…",()->RecordList.delete(this,RecordList.CALLS,java.util.Collections.singletonList(o.optString("id")),()->{},this::reloadRecords));
        });
    }
    /** Held (or tapped, for plain files) attachment: download to Downloads, save somewhere else, add a picture
     *  to the stickers, delete. */
    boolean hasFileService(){return !snap().optString("file_service","").isEmpty();}
    boolean enterSends(){return prefs.getBoolean("enter_sends",false);}
    boolean busyCall(){return CallIsland.visibleFor(state());}
    /** A file message to one number, or to every member of a group (peer "group:<id>"). */
    /** Text to a group, with the people picked in the @ list. */
    void sendGroupText(String peer,String text,java.util.List<String> mentions){sendGroupText(peer,text,mentions,0);}
    /** @所有人 goes as "all": true (owner and administrators only); reply: the seq of the quoted message. */
    void sendGroupText(String peer,String text,java.util.List<String> mentions,int reply){
        if(PhoneService.instance==null){toast("未连接服务器，暂时不能发送");return;}
        java.util.List<String> who=new java.util.ArrayList<>(mentions);boolean everyone=who.remove("all");
        cmd("group_send",Groups.id(peer),text,new JSONArray(who),everyone,reply);
    }
    void sendFileMessage(String peer,String id,String meta){sendFileMessage(peer,id,meta,"",false);}
    void sendFileMessage(String peer,String id,String meta,String tag,boolean voice){
        if(peer.startsWith("group:")){cmd("group_file",peer.substring(6),id,meta,voice,"",JSONObject.NULL,tag);return;}
        cmd("file",peer,id,meta,JSONObject.NULL,tag,voice);
    }
    /** Server doc 文件短信 §4: the attachment shows in the conversation at once ("正在上传", local preview), the
     *  upload runs, then the file message goes out ({"id":..} or {"id":..,"voice":true}). A failed upload keeps
     *  the bubble with the reason and 重新发送. */
    void sendAttachment(String peer,String name,String mime0,byte[] data,int voiceSecs,String again){
        if(PhoneService.instance==null){toast("未连接服务器，暂时不能发送");return;}
        final FileSms client=fileClient();if(client==null){toast("当前账户暂不支持文件短信");return;}
        final boolean voice=voiceSecs>0;final String tag=again!=null?again:Media.newTag();
        // the kind from the file's content (a video with a generic or missing mime type is still a video)
        final String[] km=voice?new String[]{"audio",mime0}:MediaKind.forSending(name,mime0==null?"":mime0,data);
        final String kind=km[0],mime=km[1];
        if(again==null){
            Media.keepSent(this,tag,data);
            try{JSONObject m=new JSONObject().put("name",name).put("kind",kind).put("mime",mime).put("size",data.length);if(voice)m.put("voice",true).put("duration",voiceSecs);cmd("file_begin",peer,tag,m.toString());}catch(Exception ignore){}
        }
        new Thread(()->{try{
            if(!client.login())throw new java.io.IOException("文件服务登录失败，请检查账户或密码");
            JSONObject info=client.upload(name,data,mime);final String id=info.optString("id");
            if(!id.matches("[0-9a-f]{32}"))throw new java.io.IOException("服务器没有返回文件标识");
            Media.keepSent(this,id,data);
            if(!info.has("name"))info.put("name",name);if(!info.has("kind"))info.put("kind",kind);if(voice){info.put("voice",true);if(!info.has("duration"))info.put("duration",voiceSecs);}
            final String meta=info.toString();
            runOnUiThread(()->{if(!isDestroyed())sendFileMessage(peer,id,meta,tag,voice);});
        }catch(Exception|OutOfMemoryError e){final String m=e.getMessage()==null?"上传失败":e.getMessage();runOnUiThread(()->cmd("file_failed",tag,m));}},"linefacet-file-upload").start();
    }
    /** 重新发送 for an attachment whose upload or message failed: the local copy is uploaded again. */
    void resendAttachment(JSONObject o){
        JSONObject f=o.optJSONObject("file");if(f==null)return;String peer=Records.peer(o,true);
        String id=f.optString("id"),tag=f.optString("tag");
        if(id.matches("[0-9a-f]{32}")&&!o.optString("state").startsWith("上传失败")){sendFileMessage(peer,id,f.toString(),tag,f.optBoolean("voice"));return;}   // uploaded; only the message failed
        java.io.File local=Media.local(this,tag);byte[] data=local==null?null:Media.read(local);
        if(data==null){toast("本机已没有这个附件，请重新选择");return;}
        cmd("file_begin_again",tag);
        sendAttachment(peer,f.optString("name","file"),f.optString("mime","application/octet-stream"),data,f.optBoolean("voice")?Math.max(1,f.optInt("duration",Media.voiceSeconds(f))):0,tag);
    }
    /** Upload a recorded voice message (WAV) and send it like any file. */
    void sendVoice(String peer,byte[] wav,int secs){
        if(PhoneService.instance==null){toast("未连接服务器，暂时不能发送");return;}
        sendAttachment(peer,Media.voiceName(secs),"audio/wav",wav,Math.max(1,secs),null);
    }
    void fileOptions(JSONObject o){
        JSONObject f=o.optJSONObject("file");if(f==null)return;final String id=f.optString("id"),nm=f.optString("name"),kind=Media.kindOf(this,f);
        menu(Media.isVoice(f)?"语音消息":kind.equals("image")?"图片":kind.equals("video")?"视频":nm.isEmpty()?"文件":nm,m->{
            m.add("下载",()->Media.download(this,id,nm));m.add("另存为…",()->Media.saveAs(this,id,nm));
            if(kind.equals("image"))m.add("收藏为表情",()->favoriteImage(id));
            if(!Media.isVoice(f))m.add(kind.equals("video")?"播放":kind.equals("audio")?"播放":kind.equals("image")?"查看":"打开",()->Media.openAuto(this,id,nm,null,this::reloadRecords));
            if(id.matches("[0-9a-f]{32}")&&hasFileService())m.add("转发给分机…",()->forwardFile(f));
            m.add("删除…",()->RecordList.delete(this,RecordList.MESSAGES,java.util.Collections.singletonList(o.optString("id")),()->{},this::reloadRecords));});
    }
    /** server doc 文件短信 §3: a received file may be sent on to other extensions by the same id (no upload). */
    private void forwardFile(JSONObject f){
        EditText to=field(Lang.L("分机号"),"",false);to.setInputType(android.text.InputType.TYPE_CLASS_PHONE);LinearLayout box=column();box.setPadding(dp(20),dp(8),dp(20),0);add(box,to,match,wrap);
        new AlertDialog.Builder(this).setTitle(Lang.L("转发给分机")).setView(box).setNegativeButton(Lang.L("取消"),null).setPositiveButton(Lang.L("发送"),(d,w)->{
            String n=CallScreen.shortNumber(to.getText().toString().trim());if(!Groups.extension(n)){toast("只能转发给分机号码");return;}
            sendFileMessage(n,f.optString("id"),f.toString(),"",f.optBoolean("voice"));toast("已转发");}).show();
    }
    /** Save a copy of a local file where the user chooses (the copy is removed once written). */
    void saveCopyAs(java.io.File f,String name){
        try{java.io.File dir=new java.io.File(getCacheDir(),"files");dir.mkdirs();java.io.File tmp=new java.io.File(dir,String.valueOf(System.nanoTime()));Media.copy(f,tmp);pendingDownload=tmp;exportPath=name;
            startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_TITLE,name),EXPORT_FILE);}
        catch(Exception e){toast("没有可用的保存位置");}
    }
    void messageOptions(JSONObject o){
        String peer=Records.peer(o,true);boolean mine=!Records.incoming(o);if(Groups.is(peer)&&!o.optBoolean("event")){groupMessageOptions(o,peer,mine);return;}menu(Chats.when(o,true),m->{if(mine&&!Chats.sending(o)&&!o.optBoolean("event")&&o.optJSONObject("file")==null)m.add("重新发送",()->{if(Groups.is(peer))sendGroupText(peer,o.optString("text"),new java.util.ArrayList<>());else sendSms(java.util.Collections.singletonList(CallScreen.shortNumber(peer)),o.optString("text"));});m.add("复制内容",()->{((ClipboardManager)getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("短信",o.optString("text")));toast("已复制");});
            m.add("删除…",()->RecordList.delete(this,RecordList.MESSAGES,java.util.Collections.singletonList(o.optString("id")),()->{},this::reloadRecords));});
    }
    /** A message in a group: 回复, 撤回 (our own within the server's minutes; owner and administrators also others'),
     *  查看已读 (our own), 复制, 删除 (this phone only). */
    private void groupMessageOptions(JSONObject o,String peer,boolean mine){
        final String gid=Groups.id(peer);JSONObject g=Groups.find(gid);final int seq=o.optInt("seq");boolean recalled=o.optBoolean("recalled"),live=Groups.active(g)&&seq>0&&!recalled;
        String me=Groups.me(this);boolean adm=g!=null&&Groups.admin(g,me);
        long age=Long.MAX_VALUE;try{age=(System.currentTimeMillis()-new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX",java.util.Locale.US).parse(o.optString("time")).getTime())/60000;}catch(Exception ignore){}
        int minutes=Groups.recallMinutes();boolean mayRecall=live&&((mine&&(minutes<=0||age<minutes))||(adm&&!mine));
        menu(Chats.when(o,true),m->{
            if(live&&Groups.muted(this,g).isEmpty())m.add("回复",()->{if(chat!=null)chat.replyTo(o);});
            if(mayRecall)m.add("撤回",()->new AlertDialog.Builder(this).setMessage(Lang.L("撤回这条消息？所有成员那里都会显示“已撤回”。")).setNegativeButton(Lang.L("取消"),null).setPositiveButton(Lang.L("撤回"),(d,w)->cmd("group_recall",gid,seq)).show());
            if(mine&&live){m.add("查看已读",()->{wantReads=true;cmd("group_reads",gid,seq);});}
            if(mine&&!Chats.sent(o)&&!Chats.sending(o)&&o.optJSONObject("file")==null&&!recalled)m.add("重新发送",()->sendGroupText(peer,o.optString("text"),new java.util.ArrayList<>()));
            if(!recalled)m.add("复制内容",()->{((ClipboardManager)getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("短信",o.optString("caption",o.optString("text"))));toast("已复制");});
            m.add("删除…",()->RecordList.delete(this,RecordList.MESSAGES,java.util.Collections.singletonList(o.optString("id")),()->{},this::reloadRecords));});
    }
    private static boolean hasDetails(JSONObject o){return !Contacts.details(o).trim().isEmpty();}
    /** Card with everything saved about a contact; tapping an entry opens the matching app, holding it copies. */
    private void showContact(JSONObject o){
        Sheet d=new Sheet(this,o.optString("name"));LinearLayout numbers=d.card("号码");for(String n:Contacts.numbers(o))detail(numbers,"",n,()->{d.dismiss();callTo(n);});LinearLayout c=d.card("资料");
        for(String[] x:Contacts.DETAILS){String v=o.optString(x[0]);if(v.isEmpty())continue;Runnable run=null;
            if(x[0].equals("email"))run=()->open(new Intent(Intent.ACTION_SENDTO,android.net.Uri.fromParts("mailto",v,null)));else if(x[0].equals("address"))run=()->open(new Intent(Intent.ACTION_VIEW,android.net.Uri.parse("geo:0,0?q="+android.net.Uri.encode(v))));else if(x[0].equals("website"))run=()->open(new Intent(Intent.ACTION_VIEW,android.net.Uri.parse(v.matches("(?i)https?://.*")?v:"https://"+v)));detail(c,x[1],v,run);}
        d.button("关闭",false,d::dismiss).button("编辑",true,()->{d.dismiss();editContact(o,"");});d.open();
    }
    private void open(Intent i){try{startActivity(i);}catch(ActivityNotFoundException|SecurityException e){toast("没有可以打开它的应用");}}
    private void detail(LinearLayout to,String label,String value,Runnable run){
        LinearLayout l=column();l.setPadding(dp(6),dp(7),dp(6),dp(7));if(!label.isEmpty())add(l,txt(label,12,SECOND,false),match,wrap);add(l,txt(value,16,run==null?INK:ACCENT,run!=null),match,wrap);l.setFocusable(true);if(run!=null)l.setOnClickListener(v->run.run());
        l.setOnLongClickListener(v->{((ClipboardManager)getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText(label,value));toast("已复制");return true;});add(to,l,match,wrap);
    }
    private void contactOptions(JSONObject o){
        java.util.List<String> numbers=Contacts.numbers(o);menu(o.optString("name"),m->{m.add(numbers.size()>1?"拨打…":"拨打  "+(numbers.isEmpty()?"":numbers.get(0)),()->chooseNumber(o,"选择要拨打的号码",this::callTo));m.add(numbers.size()>1?"发短信…":"发短信",()->chooseNumber(o,"选择收短信的号码",this::writeTo));if(hasDetails(o))m.add("查看资料",()->showContact(o));m.add("编辑",()->editContact(o,""));m.add("删除…",()->RecordList.delete(this,RecordList.CONTACTS,java.util.Collections.singletonList(o.optString("id")),()->{},this::reloadRecords));});
    }
    /** With several numbers the user picks one; the number used last comes first. */
    private void chooseNumber(JSONObject contact,String title,java.util.function.Consumer<String> then){
        java.util.List<String> n=Contacts.numbers(contact);if(n.isEmpty()){toast("该联系人没有号码");return;}if(n.size()==1){then.accept(n.get(0));return;}
        String last=contact.optString("last");boolean known=n.remove(last);if(known)n.add(0,last);String[] rows=n.toArray(new String[0]);if(known)rows[0]=last+"（上次使用）";
        new AlertDialog.Builder(this).setTitle(contact.optString("name")+" · "+title).setItems(rows,(d,w)->then.accept(n.get(w))).setNegativeButton("取消",null).show();
    }
    private static final int EXPORT_RECORDING=31,EXPORT_LOG=32,EXPORT_FILE=33;private String exportPath="";private java.io.File pendingDownload;private String filePeer="";
    private void exportRecording(JSONObject call,File f){exportPath=f.getAbsolutePath();String name=Recordings.name(call,f);saveAs(name,AudioConverter.mime(name),EXPORT_RECORDING);}
    private void saveAs(String name,String type,int request){try{startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(type).putExtra(Intent.EXTRA_TITLE,name),request);}catch(Exception e){toast("没有可用的文件保存器");}}
    void exportLogs(){saveAs("LineFacet-log-"+new java.text.SimpleDateFormat("yyyyMMdd-HHmmss",Locale.ROOT).format(new java.util.Date())+".nllog","application/octet-stream",EXPORT_LOG);}
    private interface Export {void to(java.io.OutputStream out)throws Exception;}
    private void writeExport(android.net.Uri uri,String what,Export source){
        toast("正在导出"+what);new Thread(()->{String message;try(java.io.OutputStream out=getContentResolver().openOutputStream(uri)){if(out==null)throw new java.io.IOException("无法写入文件");source.to(out);message=what+"已导出";}catch(Exception|OutOfMemoryError e){AppLog.w(what+"导出失败",e);message="导出失败："+e.getMessage();}String text=message;runOnUiThread(()->{if(!isDestroyed())toast(text);});},"linefacet-export").start();
    }
    private void play(JSONObject call,File f){
        if(!f.isFile()){toast("录音不存在");return;}try{if(player!=null)player.release();player=new MediaPlayer();Recordings.load(player,f);player.prepare();player.start();Runnable stop=()->{if(player!=null){player.release();player=null;}};new AlertDialog.Builder(this).setTitle("正在播放").setMessage(Recordings.name(call,f)).setPositiveButton("停止",null).setOnDismissListener(d->stop.run()).show();}catch(Exception|OutOfMemoryError e){AppLog.w("录音播放失败",e);toast("无法播放："+e.getMessage());}
    }
    private void contactsPage(){
        add(body,action("＋ 新建联系人",Color.WHITE,ACCENT,()->editContact(null,"")),match,48);gap(body,8);records=new RecordList(this,RecordList.CONTACTS,this::contactOptions);flex(body,records,false,1);
    }
    /** known is null for a new contact; phone is a number to add, or "". */
    private void editContact(JSONObject known,String phone){
        String id=known==null?"":known.optString("id");ContactLook look=new ContactLook(known);Sheet d=new Sheet(this,known==null?"新建联系人":"编辑联系人");
        LinearLayout hero=column();hero.setGravity(Gravity.CENTER_HORIZONTAL);hero.setPadding(dp(16),dp(18),dp(16),dp(16));hero.setBackground(gradient(0xff4a72ee,0xff8f59f5,24));Avatars.Badge face=new Avatars.Badge(this);FrameLayout ring=new FrameLayout(this);ring.setBackground(bg(0x66ffffff,48));ring.setPadding(dp(4),dp(4),dp(4),dp(4));ring.addView(face,new FrameLayout.LayoutParams(match,match));add(hero,ring,96,96);gap(hero,10);
        TextView change=action("",Color.WHITE,0x40ffffff,()->{});change.setTextSize(14);change.setMinHeight(dp(40));add(hero,change,150,40);LinearLayout.LayoutParams hp=new LinearLayout.LayoutParams(match,wrap);hp.bottomMargin=dp(10);d.content.addView(hero,hp);
        LinearLayout basic=d.card("姓名");EditText n=capsule("输入姓名",known==null?"":known.optString("name"));add(basic,n,match,wrap);LinearLayout phones=d.card("号码"),list=column();add(phones,list,match,wrap);java.util.List<EditText> fields=new java.util.ArrayList<>();
        java.util.function.Consumer<String> addField=value->{
            LinearLayout line=row();line.setPadding(0,0,0,dp(8));EditText e=capsule("手机号码或分机",value);e.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);line.addView(e,new LinearLayout.LayoutParams(0,wrap,1));gap(line,8);TextView remove=action("✕",RED,0xffffe9ed,()->{if(fields.size()==1)e.setText("");else{fields.remove(e);list.removeView(line);}});remove.setMinHeight(dp(44));remove.setContentDescription("移除这个号码");add(line,remove,44,44);fields.add(e);add(list,line,match,wrap);
        };
        java.util.List<String> numbers=known==null?new java.util.ArrayList<>():Contacts.numbers(known);if(!phone.isEmpty())numbers.add(phone);for(String x:numbers)addField.accept(x);if(fields.isEmpty())addField.accept("");
        add(phones,action("＋  添加号码",ACCENT,0xffe9eafb,()->{addField.accept("");fields.get(fields.size()-1).requestFocus();}),match,46);
        Runnable paint=()->{
            boolean own=look.photo!=null||Avatars.load(this,look.values.get("avatar"))!=null;JSONObject o=new JSONObject();JSONArray typed=new JSONArray();for(EditText e:fields)typed.put(e.getText().toString().trim());
            try{o.put("name",n.getText().toString()).put("numbers",typed).put("avatar",look.values.get("avatar"));}catch(JSONException ignored){}face.show(look.photo!=null?Avatars.picture(look.photo):Avatars.of(this,o));change.setText(own?"更换或移除头像":"设置头像");
        };
        View.OnClickListener choose=v->{Runnable pick=()->pickPhoto(b->{look.photo=b;paint.run();});if(look.photo==null&&Avatars.load(this,look.values.get("avatar"))==null){pick.run();return;}menu("头像",m->{m.add("更换",pick);m.add("移除",()->{look.photo=null;look.values.put("avatar","");look.changed.add("avatar");paint.run();});});};
        ring.setOnClickListener(choose);ring.setContentDescription("设置头像");change.setOnClickListener(choose);n.setOnFocusChangeListener((v,on)->{if(!on)paint.run();});paint.run();
        LinearLayout more=d.card("更多信息"),shown=column(),rest=column();add(more,shown,match,wrap);java.util.Map<String,EditText> details=new java.util.LinkedHashMap<>();TextView[] open={null};
        for(String[] x:Contacts.DETAILS){
            String value=known==null?"":known.optString(x[0]);EditText e=capsule(x[2],value);if(x[0].equals("email"))e.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);else if(x[0].equals("website"))e.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);else if(x[0].equals("address")||x[0].equals("note")){e.setSingleLine(false);e.setMaxLines(4);e.setPadding(dp(18),dp(10),dp(18),dp(10));}
            LinearLayout line=labelled(x[1],e);line.setPadding(0,0,0,dp(8));add(value.isEmpty()?rest:shown,line,match,wrap);details.put(x[0],e);
        }
        boolean any=shown.getChildCount()>0;if(rest.getChildCount()>0){open[0]=action(any?"＋  添加其他信息":"＋  公司、邮箱、住址、博客等",ACCENT,0xffe9eafb,()->{open[0].setVisibility(View.GONE);rest.setVisibility(View.VISIBLE);});add(more,open[0],match,46);add(more,rest,match,wrap);rest.setVisibility(View.GONE);}
        LinearLayout sounds=d.card("专属声音");for(String kind:new String[]{ToneLibrary.RING,ToneLibrary.WAIT}){
            TextView[] value={null};Runnable show=()->value[0].setText(look.values.get(kind).isEmpty()?"默认":ToneLibrary.label(this,kind,look.values.get(kind)));
            LinearLayout line=valueRow(ToneLibrary.title(kind),()->chooseTone(kind,look.values.get(kind),x->{look.values.put(kind,x);look.changed.add(kind);show.run();}));line.setBackground(bg(0xfff0f1fc,25));line.setPadding(dp(18),0,dp(14),0);value[0]=(TextView)line.getTag();show.run();add(sounds,line,match,wrap);gap(sounds,8);
        }
        Runnable[] save={null};
        d.setOnDismissListener(x->{photoTarget=null;toneTarget=null;});d.button("取消",false,d::dismiss).button("保存",true,()->save[0].run());d.open();
        // Set here, so the dialog stays open while something is missing or being asked.
        save[0]=()->{
            String name=n.getText().toString().trim();java.util.List<String> typed=new java.util.ArrayList<>();for(EditText e:fields){String x=Numbers.clean(e.getText().toString());if(!x.isEmpty())typed.add(x);}if(name.isEmpty()||typed.isEmpty()){toast("姓名和号码不能为空");return;}String mail=details.get("email").getText().toString().trim();if(!mail.isEmpty()&&!mail.matches("[^@\\s]+@[^@\\s]+")){toast("邮箱格式不正确");return;}
            for(java.util.Map.Entry<String,EditText> e:details.entrySet()){String v=e.getValue().getText().toString().trim();if(!v.equals(look.values.get(e.getKey()))){look.values.put(e.getKey(),v);look.changed.add(e.getKey());}}
            java.util.List<JSONObject> same=Contacts.named(this,name,id);Runnable separate=()->saveSeparately(d,id,name,typed,look);boolean renamed=known==null||!known.optString("name").trim().equalsIgnoreCase(name);if(same.isEmpty()||!renamed){separate.run();return;}
            if(same.size()==1){JSONObject o=same.get(0);new AlertDialog.Builder(this).setTitle("合并联系人").setMessage("“"+name+"”已存在（"+android.text.TextUtils.join("、",Contacts.numbers(o))+"），您是否想要合并？").setPositiveButton("是",(x,w)->mergeContact(d,o,id,typed,look)).setNegativeButton("否",(x,w)->separate.run()).show();return;}
            String[] rows=new String[same.size()+1];for(int i=0;i<same.size();i++)rows[i]="合并到："+android.text.TextUtils.join("、",Contacts.numbers(same.get(i)));rows[same.size()]="不合并，单独保存";
            new AlertDialog.Builder(this).setTitle("已有 "+same.size()+" 个“"+name+"”，您是否想要合并？").setItems(rows,(x,w)->{if(w==same.size())separate.run();else mergeContact(d,same.get(w),id,typed,look);}).show();
        };
    }
    /** A number belongs to one contact only, otherwise an incoming call could not be named. */
    private boolean numberTaken(java.util.List<String> numbers,String... allowed){for(String x:numbers){JSONObject o=Contacts.find(this,x);if(o!=null&&!java.util.Arrays.asList(allowed).contains(o.optString("id"))){toast("号码 "+x+" 已保存在“"+o.optString("name")+"”中");return true;}}return false;}
    /** Picture, sounds and details while a contact is being edited; stored only when the user saves. */
    private static final class ContactLook {
        final java.util.Map<String,String> values=new java.util.HashMap<>();final java.util.Set<String> changed=new java.util.HashSet<>();android.graphics.Bitmap photo;
        ContactLook(JSONObject o){for(String k:new String[]{"avatar",ToneLibrary.RING,ToneLibrary.WAIT})values.put(k,o==null?"":o.optString(k));for(String[] d:Contacts.DETAILS)values.put(d[0],o==null?"":o.optString(d[0]));}
    }
    /** target: the contact that keeps what it already has, unless it was changed just now; null when there is none. */
    private void saveLook(String id,ContactLook look,JSONObject target){
        if(look.photo!=null)try{look.values.put("avatar",Avatars.save(this,look.photo));look.changed.add("avatar");}catch(java.io.IOException e){toast("头像保存失败："+e.getMessage());}
        java.util.Map<String,String> out=new java.util.HashMap<>();for(java.util.Map.Entry<String,String> e:look.values.entrySet())if(target==null||look.changed.contains(e.getKey())||target.optString(e.getKey()).isEmpty())out.put(e.getKey(),e.getValue());Contacts.style(this,id,out);
    }
    /** Kept only while the editor is open; the choice is lost when Android restarts the app meanwhile. */
    private java.util.function.Consumer<android.graphics.Bitmap> photoTarget;private java.util.function.Consumer<String> toneTarget;
    private void pickPhoto(java.util.function.Consumer<android.graphics.Bitmap> then){photoTarget=then;try{startActivityForResult(new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"),PICK_PHOTO);}catch(Exception e){toast("没有可用的图片选择器");}}

    // ---- File short messages (images / recordings / video / other files, extension-to-extension) ----
    /** A ready HTTP file client, or null when the account/server does not offer file SMS. */
    FileSms fileClient(){
        String header=snap().optString("file_service","");if(header.isEmpty())return null;
        String host=prefs.getString("host",""),domain=prefs.getString("domain",""),user=prefs.getString("user","");
        if(host.isEmpty()||user.isEmpty())return null;String base=FileSms.base(header,host);if(base.isEmpty())return null;
        String pass;try{pass=CredentialStore.load(this,CredentialStore.account(host,domain,user));}catch(Exception e){return null;}if(pass==null)return null;
        return new FileSms(base,user,pass);
    }
    /** Rich features (emoji + file sending) only when the server offers file SMS and the peer accepts files.
     *  The authoritative answer is GET /v1/numbers/{peer}; until it returns we show a heuristic (extension-like
     *  number) and rebuild the page if the server disagrees. */
    private final java.util.Map<String,Boolean> numbersCache=java.util.Collections.synchronizedMap(new java.util.HashMap<>());
    private final java.util.Set<String> numbersPending=java.util.Collections.synchronizedSet(new java.util.HashSet<>());
    /** This phone's account is a SIP extension (short number), not an outside line. */
    boolean ownExtension(){return prefs.getString("user","").matches("\\d{1,7}");}
    /** Both ends are SIP extensions: emoji, attachments, voice messages and groups. Between an extension and an
     *  outside number there is only plain text. */
    boolean extensionChat(String peer){
        if(peer==null||!ownExtension()||!registered())return false;
        if(Groups.is(peer))return true;
        if(Numbers.system(peer)||Numbers.hidden(peer))return false;
        String key=CallScreen.shortNumber(peer);
        Boolean ext=peerExtension(key);
        if(ext!=null)return ext;
        // the server could not answer op=number: the file service's answer (files:true), if there is one
        JSONObject m=snap().optJSONObject("number_kinds");
        if(m!=null&&m.has(key)&&!snap().optString("file_service","").isEmpty()){Boolean c=numbersCache.get(key);if(c!=null)return c;checkNumberAllowsFiles(peer,key,false);}
        return false;   // no answer yet: hidden
    }
    /** Registered with the server now (idle or in a call). Not signed in: no group entry, emoji or attachments. */
    boolean registered(){String s=state();return s.equals("ready")||busyCall();}
    private final java.util.Set<String> numberAsked=new java.util.HashSet<>();
    /** op=number (server doc 群组短信 §1): TRUE extension, FALSE outside, null not known (yet). Asked once per number. */
    Boolean peerExtension(String key){
        JSONObject m=snap().optJSONObject("number_kinds");
        if(m!=null&&m.has(key)){Object v=m.opt(key);return v instanceof Boolean?(Boolean)v:null;}
        if(registered()&&PhoneService.instance!=null&&numberAsked.add(key))send("number_check",key);
        return null;
    }
    boolean fileSmsEnabled(String peer){
        if(peer==null||snap().optString("file_service","").isEmpty()||!extensionChat(peer))return false;
        return true;   // both ends are extensions and the server has the file service
    }
    private void checkNumberAllowsFiles(String peer,String key,boolean provisional){
        if(numbersPending.contains(key))return;final FileSms client=fileClient();if(client==null)return;
        numbersPending.add(key);
        new Thread(()->{
            boolean ok=false;try{if(client.login())ok=client.numberAllowsFiles(peer);}catch(Throwable ignore){}
            final boolean res=ok;numbersCache.put(key,res);numbersPending.remove(key);
            runOnUiThread(()->{if(!isDestroyed()&&res!=provisional&&page==CHAT&&chat!=null)build();});
        },"linefacet-numbers").start();
    }
    /** 位置: send where I am now, or share it live (filled in by Locations). */
    /** Read receipts: the other side's messages shown here that carry an id and were not acknowledged yet. */
    void sendReadReceipts(String peer,java.util.List<JSONObject> msgs){
        if(PhoneService.instance==null)return;boolean any=false;
        for(JSONObject o:msgs)if(Records.incoming(o)&&!o.optString("rid").isEmpty()&&!o.optBoolean("read")){any=true;break;}
        if(any)send("mark_read",peer);
    }
    /** Live location sharing (Locations): start / update / stop to one extension. */
    void liveLocation(String peer,String op,double lat,double lon,double acc,String session){if(PhoneService.instance!=null)send("live_location",peer,op,lat,lon,acc,session);}
    /** 相册: pictures and videos from the gallery (the system photo picker where there is one). */
    void pickMedia(String peer){
        if(!(state().equals("ready")||busyCall())||PhoneService.instance==null){toast("未连接服务器，暂时不能发送");return;}
        if(fileClient()==null){toast("当前账户暂不支持文件短信");return;}
        filePeer=peer;
        try{
            Intent i=Build.VERSION.SDK_INT>=33?new Intent(android.provider.MediaStore.ACTION_PICK_IMAGES):new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_MIME_TYPES,new String[]{"image/*","video/*"});
            startActivityForResult(i,PICK_FILE);
        }catch(Exception e){try{startActivityForResult(new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"),PICK_FILE);}catch(Exception e2){toast("没有可用的相册");}}
    }
    /** 拍摄: the camera app takes a photo into our one capture file, which is then sent like a picked picture. */
    void takePhoto(String peer){
        if(!(state().equals("ready")||busyCall())||PhoneService.instance==null){toast("未连接服务器，暂时不能发送");return;}
        if(fileClient()==null){toast("当前账户暂不支持文件短信");return;}
        filePeer=peer;java.io.File f=CaptureProvider.file(this);f.delete();
        android.net.Uri out=CaptureProvider.uri(this);
        Intent i=new Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE).putExtra(android.provider.MediaStore.EXTRA_OUTPUT,out).addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION|Intent.FLAG_GRANT_READ_URI_PERMISSION);
        i.setClipData(android.content.ClipData.newRawUri("photo",out));
        try{startActivityForResult(i,TAKE_PHOTO);}catch(Exception e){toast("没有可用的相机应用");}
    }
    private void sendCapturedPhoto(){
        java.io.File f=CaptureProvider.file(this);final String peer=filePeer;filePeer="";if(!f.isFile()||f.length()==0||peer.isEmpty()){toast("没有拍到照片");return;}
        final String name="IMG_"+new java.text.SimpleDateFormat("yyyyMMdd_HHmmss",java.util.Locale.ROOT).format(new java.util.Date())+".jpg";
        new Thread(()->{try{
            byte[] img=MediaPrep.image(MainActivity.this,android.net.Uri.fromFile(f));if(img==null)img=readAll(android.net.Uri.fromFile(f));final byte[] data=img;f.delete();
            runOnUiThread(()->{if(!isDestroyed())sendAttachment(peer,name,"image/jpeg",data,0,null);});
        }catch(Exception|OutOfMemoryError e){runOnUiThread(()->toast("照片读取失败"));}},"linefacet-photo").start();
    }
    /** Pick any file and send it to an extension. */
    void sendFile(String peer){
        if(!(state().equals("ready")||busyCall())||PhoneService.instance==null){toast("未连接服务器，暂时不能发送");return;}
        if(fileClient()==null){toast("当前账户暂不支持文件短信");return;}
        filePeer=peer;try{startActivityForResult(new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),PICK_FILE);}catch(Exception e){toast("没有可用的文件选择器");}
    }
    private void uploadAndSend(android.net.Uri uri){
        final String peer=filePeer;filePeer="";if(peer.isEmpty())return;final FileSms client=fileClient();if(client==null){toast("当前账户暂不支持文件短信");return;}
        final long max=FileSms.maxBytes(snap().optString("file_service",""));
        String nm="file";long sz=-1;
        try(android.database.Cursor c=getContentResolver().query(uri,null,null,null,null)){if(c!=null&&c.moveToFirst()){int ni=c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);if(ni>=0&&!c.isNull(ni))nm=c.getString(ni);int si=c.getColumnIndex(android.provider.OpenableColumns.SIZE);if(si>=0&&!c.isNull(si))sz=c.getLong(si);}}catch(Exception ignore){}
        String mime=getContentResolver().getType(uri);final String fname=nm,fmime=(mime==null||mime.isEmpty())?"application/octet-stream":mime;
        if(fmime.startsWith("video/"))toast("正在压缩视频…");
        new Thread(()->{try{
            // Shrink pictures/videos before sending (keeps every frame); anything else goes as-is.
            byte[] data;String sendName=fname,sendMime=fmime;
            if(fmime.startsWith("image/")){byte[] img=MediaPrep.image(MainActivity.this,uri);if(img!=null){data=img;sendMime="image/jpeg";sendName=MediaPrep.rename(fname,"jpg");}else data=readAll(uri);}
            else if(fmime.startsWith("video/")){java.io.File tmp=new java.io.File(getCacheDir(),"vid_"+System.nanoTime()+".mp4");boolean ok=MediaPrep.video(MainActivity.this,uri,tmp)&&tmp.length()>0;if(ok){data=readAll(android.net.Uri.fromFile(tmp));sendMime="video/mp4";sendName=MediaPrep.rename(fname,"mp4");}else data=readAll(uri);tmp.delete();}
            else if(MediaPrep.is_audio(fmime)&&!MediaPrep.compressed_audio(fmime)){java.io.File tmp=new java.io.File(getCacheDir(),"aud_"+System.nanoTime()+".m4a");boolean ok=MediaPrep.audio(MainActivity.this,uri,tmp)&&tmp.length()>0;if(ok){data=readAll(android.net.Uri.fromFile(tmp));sendMime="audio/mp4";sendName=MediaPrep.rename(fname,"m4a");}else data=readAll(uri);tmp.delete();}
            else data=readAll(uri);
            if(max>0&&data.length>max){final String msg="文件过大，最多 "+SmsPages.human(max);runOnUiThread(()->{if(!isDestroyed())toast(msg);});return;}
            final String fn=sendName,fm=sendMime;final byte[] ready=data;
            runOnUiThread(()->{if(!isDestroyed())sendAttachment(peer,fn,fm,ready,0,null);});
        }catch(Exception|OutOfMemoryError e){final String m=e.getMessage();runOnUiThread(()->{if(!isDestroyed())toast(m==null?"上传失败":m);});}},"linefacet-file-upload").start();
    }
    private byte[] readAll(android.net.Uri uri) throws java.io.IOException {
        java.io.ByteArrayOutputStream bos=new java.io.ByteArrayOutputStream();try(java.io.InputStream is=getContentResolver().openInputStream(uri)){if(is==null)throw new java.io.IOException("无法读取文件");byte[] buf=new byte[65536];int n;while((n=is.read(buf))>0)bos.write(buf,0,n);}return bos.toByteArray();
    }
    /** Download a received file to a cache file, then let the user save it where they like. */
    void downloadFile(String id,String name){
        final FileSms client=fileClient();if(client==null){toast("当前账户暂不支持文件短信");return;}
        if(!id.matches("[0-9a-f]{32}")){toast("文件标识无效");return;}final String nm=(name==null||name.isEmpty())?id:name;toast("正在下载…");
        new Thread(()->{try{
            if(!client.login()){runOnUiThread(()->{if(!isDestroyed())toast("文件服务登录失败");});return;}
            java.io.File dir=new java.io.File(getCacheDir(),"files");dir.mkdirs();java.io.File out=new java.io.File(dir,String.valueOf(System.nanoTime()));client.download(id,out);
            runOnUiThread(()->{if(isDestroyed())return;pendingDownload=out;exportPath=nm;try{startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_TITLE,nm),EXPORT_FILE);}catch(Exception e){toast("已下载到应用缓存，但没有可用的保存位置");}});
        }catch(Exception|OutOfMemoryError e){final String m=e.getMessage();runOnUiThread(()->{if(!isDestroyed())toast(m==null?"下载失败":m);});}},"linefacet-file-download").start();
    }
    /** Favorite a received image as a sticker: fetch its info + original bytes and store them locally. */
    void favoriteImage(String id){
        final FileSms client=fileClient();if(client==null){toast("当前账户暂不支持文件短信");return;}
        if(!id.matches("[0-9a-f]{32}")){toast("文件标识无效");return;}
        if(Stickers.has(this,id)){toast("已在收藏中");return;}toast("正在收藏…");
        new Thread(()->{try{
            if(!client.login()){runOnUiThread(()->{if(!isDestroyed())toast("文件服务登录失败");});return;}
            org.json.JSONObject info=client.info(id);
            java.io.File tmp=new java.io.File(getCacheDir(),"sticker_"+System.nanoTime());client.download(id,tmp);byte[] data=readAll(android.net.Uri.fromFile(tmp));tmp.delete();
            Stickers.add(this,info,data);
            runOnUiThread(()->{if(!isDestroyed()){toast("已收藏为表情");syncComposer();}});
        }catch(Exception|OutOfMemoryError e){final String m=e.getMessage();runOnUiThread(()->{if(!isDestroyed())toast(m==null?"收藏失败":m);});}},"linefacet-fav").start();
    }
    /** Send a favorited sticker: reuse the server copy if it still exists, otherwise re-upload the stored bytes. */
    void sendSticker(String peer,String id){
        if(!(state().equals("ready")||busyCall())||PhoneService.instance==null){toast("未连接服务器，暂时不能发送");return;}
        final FileSms client=fileClient();if(client==null){toast("当前账户暂不支持文件短信");return;}
        if(!id.matches("[0-9a-f]{32}")){toast("文件标识无效");return;}toast("正在发送…");
        new Thread(()->{try{
            if(!client.login()){runOnUiThread(()->{if(!isDestroyed())toast("文件服务登录失败");});return;}
            String sendId=id;String meta;
            org.json.JSONObject info=null;try{info=client.info(id);}catch(Exception ignore){}
            // server doc 文件短信 §3: only a file still in its original state is sent again by id; a compacted or gone
            // one is uploaded again from the local copy (when there is none, a compact one still goes by id)
            boolean original=info!=null&&"original".equals(info.optString("state","original"));java.io.File local=Stickers.bytesFile(this,id);
            boolean gone=info==null||"gone".equals(info.optString("state"))||(!original&&local.isFile());
            if(gone){
                java.io.File bf=Stickers.bytesFile(this,id);if(!bf.isFile())throw new Exception("该表情已失效");
                byte[] data=readAll(android.net.Uri.fromFile(bf));
                org.json.JSONObject saved=null;org.json.JSONArray a=Stickers.list(this);for(int i=0;i<a.length();i++)if(id.equals(a.optJSONObject(i).optString("id"))){saved=a.optJSONObject(i);break;}
                String nm=saved==null?"sticker.jpg":saved.optString("name","sticker.jpg"),mime=saved==null?"image/jpeg":saved.optString("mime","image/jpeg");
                org.json.JSONObject up=client.upload(nm,data,mime);sendId=up.optString("id");meta=up.toString();
            }else meta=info.toString();
            final String fid=sendId,fmeta=meta;
            try{java.io.File sf=Stickers.bytesFile(this,id);if(sf.isFile()&&fid.matches("[0-9a-f]{32}"))Media.copy(sf,Media.sent(this,fid));}catch(Exception ignore){}
            runOnUiThread(()->{if(isDestroyed())return;if(!fid.matches("[0-9a-f]{32}")){toast("发送失败");return;}sendFileMessage(peer,fid,fmeta);toast("已发送");});
        }catch(Exception|OutOfMemoryError e){final String m=e.getMessage();runOnUiThread(()->{if(!isDestroyed())toast(m==null?"发送失败":m);});}},"linefacet-sticker").start();
    }
    java.io.File stickerBytes(String id){return Stickers.bytesFile(this,id);}
    org.json.JSONArray stickerList(){return Stickers.list(this);}
    // Inline thumbnails for received image messages: cached per file id, fetched once in the background.
    private final android.util.LruCache<String,android.graphics.Bitmap> previewCache=new android.util.LruCache<>(40);
    private final java.util.Set<String> previewPending=java.util.Collections.synchronizedSet(new java.util.HashSet<>());
    android.graphics.Bitmap filePreview(String id){
        if(id==null||!id.matches("[0-9a-f]{32}"))return null;
        android.graphics.Bitmap b=previewCache.get(id);if(b!=null)return b;
        b=Media.thumb(this,id,480);if(b!=null){previewCache.put(id,b);return b;}   // our own send: no download
        if(previewPending.contains(id))return null;
        final FileSms client=fileClient();if(client==null)return null;
        previewPending.add(id);
        new Thread(()->{try{
            if(!client.login())return;
            byte[] data=client.preview(id);android.graphics.Bitmap bm=android.graphics.BitmapFactory.decodeByteArray(data,0,data.length);
            if(bm!=null){previewCache.put(id,bm);runOnUiThread(()->{if(!isDestroyed()&&chat!=null)chat.reload();});}
        }catch(Throwable ignore){}finally{previewPending.remove(id);}},"linefacet-preview").start();
        return null;
    }
    private void cropPhoto(android.net.Uri uri){
        if(photoTarget==null){toast("请重新打开联系人，再选一次图片");return;}
        new Thread(()->{try{android.graphics.Bitmap b=Avatars.open(getApplicationContext(),uri);runOnUiThread(()->{
            java.util.function.Consumer<android.graphics.Bitmap> then=photoTarget;if(isDestroyed()||then==null)return;Avatars.Crop crop=new Avatars.Crop(this,b);
            new AlertDialog.Builder(this).setTitle("拖动或双指缩放").setView(crop).setNegativeButton("取消",null).setPositiveButton("使用",(d,w)->then.accept(crop.result())).show();
        });}catch(Exception|OutOfMemoryError e){runOnUiThread(()->{if(!isDestroyed())toast("无法使用这张图片："+e.getMessage());});}},"linefacet-photo").start();
    }
    /** One contact's own sound. "" follows the settings. */
    private void chooseTone(String kind,String current,java.util.function.Consumer<String> then){
        java.util.List<String> ids=new java.util.ArrayList<>(),names=new java.util.ArrayList<>();ids.add("");names.add("默认（"+ToneLibrary.label(this,kind,ToneLibrary.selected(this,kind))+"）");if(ToneLibrary.RING.equals(kind)){ids.add("system");names.add("系统铃声");}ids.add("silent");names.add("无声");
        JSONArray own=ToneLibrary.imports(this,kind);for(int i=0;i<own.length();i++){JSONObject o=own.optJSONObject(i);if(o!=null){ids.add(o.optString("id"));names.add(o.optString("name"));}}String[] built=ToneLibrary.names(kind);for(int i=0;i<built.length;i++){ids.add("builtin:"+i);names.add(built[i]);}
        int[] at={Math.max(0,ids.indexOf(current))};
        new AlertDialog.Builder(this).setTitle(ToneLibrary.title(kind)).setSingleChoiceItems(names.toArray(new String[0]),at[0],(d,w)->{at[0]=w;previewTone(kind,ids.get(w).isEmpty()?ToneLibrary.selected(this,kind):ids.get(w));})
            .setNegativeButton("取消",null).setPositiveButton("确定",(d,w)->then.accept(ids.get(at[0]))).setNeutralButton("从文件添加",(d,w)->{toneTarget=then;pickAudio(kind,ONE_TONE);}).setOnDismissListener(d->stopPreview()).show();
    }
    private void saveSeparately(Dialog d,String id,String name,java.util.List<String> numbers,ContactLook look){if(numberTaken(numbers,id))return;saveLook(Contacts.save(this,id,name,numbers),look,null);d.dismiss();toast("已保存");reloadRecords();}
    private void mergeContact(Dialog d,JSONObject target,String id,java.util.List<String> numbers,ContactLook look){if(numberTaken(numbers,id,target.optString("id")))return;saveLook(target.optString("id"),look,target);Contacts.merge(this,target,id,numbers);d.dismiss();toast("已合并到“"+target.optString("name")+"”");reloadRecords();}
    int sideWidth(){return wide?(expanded?108:76)+10:0;}
    /** Input inside a capsule, for cards. */
    EditText capsule(String hint,String value){EditText e=field(Lang.L(hint),value,false);capsule(e);return e;}
    private void capsule(EditText e){e.setTextSize(16);e.setBackground(bg(0xfff0f1fc,25));e.setPadding(dp(18),0,dp(18),0);e.setMinHeight(dp(50));e.setHintTextColor(0xff9a9fba);}
    EditText field(String hint,String value,boolean secret){EditText e=new EditText(this);e.setTextSize(15);e.setTextColor(INK);e.setHint(hint);e.setText(value);e.setSingleLine(true);if(secret)e.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);return e;}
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
    /** The only page while location is not allowed or switched off. The service is offline meanwhile. */
    private void locationPage(){
        status=null;callScreen=null;backdrop=null;island=null;loginStatus=null;Position.follow(this,false);LinearLayout page=welcome("请开启定位，才能使用");
        LinearLayout c=welcomeCard(page);TextView why=txt("您的位置和 IP 地址会持续发送给您登录的服务器，拨打 110、120 等紧急电话时用来确定您在哪里。定位关闭时，收不到电话和短信。",15,INK,false);why.setLineSpacing(dp(4),1);add(c,why,match,wrap);gap(c,16);
        boolean allowed=Position.allowed(this),on=Position.on(this);TextView first=action(allowed?"✓ 已允许定位":"允许精确定位",allowed?GREEN:Color.WHITE,allowed?0xffe3f7ec:ACCENT,()->Position.ask(this)),second=action(on?"✓ 定位服务已开启":"打开手机的定位服务",on?GREEN:Color.WHITE,on?0xffe3f7ec:ACCENT,()->Position.turnOn(this));first.setEnabled(!allowed);second.setEnabled(!on);add(c,first,match,52);gap(c,10);add(c,second,match,52);gap(c,14);
        add(c,action("紧急电话",RED,0xffffe9ed,()->{try{startActivity(new Intent(Intent.ACTION_DIAL));}catch(ActivityNotFoundException e){toast("这台设备没有电话功能");}}),match,48);
        Runnable watch=new Runnable(){@Override public void run(){if(located||isDestroyed()||c.getWindowToken()==null)return;if(Position.allowed(MainActivity.this)!=allowed||Position.on(MainActivity.this)!=on){Position.recheck();build();}else timer.postDelayed(this,500);}};timer.postDelayed(watch,500);
    }
    /** Coloured page with the logo, before the app itself can be used. */
    private LinearLayout welcome(String text){
        root.setBackground(gradient(0xff376de9,0xff8051f6,0));getWindow().setStatusBarColor(0xff3d6cea);getWindow().setNavigationBarColor(0xff8051f6);getWindow().getDecorView().setSystemUiVisibility(0);
        LinearLayout page=column();page.setGravity(Gravity.CENTER_HORIZONTAL);page.setPadding(dp(18),dp(shortScreen?14:34),dp(18),dp(24));LinearLayout holder=column();holder.setGravity(Gravity.CENTER);holder.addView(page,new LinearLayout.LayoutParams(match,wrap));ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);scroll.addView(holder,new FrameLayout.LayoutParams(match,wrap));flex(root,scroll,false,1);
        ImageView logo=new ImageView(this);logo.setImageResource(R.drawable.ic_linefacet);add(page,logo,shortScreen?52:76,shortScreen?52:76);gap(page,8);TextView title=txt("LineFacet",28,Color.WHITE,true),hint=txt(text,15,0xffe4e2ff,false);for(TextView t:new TextView[]{title,hint}){t.setGravity(Gravity.CENTER);add(page,t,match,wrap);}gap(page,shortScreen?12:22);return page;
    }
    private LinearLayout welcomeCard(LinearLayout page){LinearLayout c=column();c.setBackground(bg(0xffffffff,30));c.setElevation(dp(6));c.setPadding(dp(18),dp(18),dp(18),dp(18));page.addView(c,new LinearLayout.LayoutParams(Math.min(getResources().getDisplayMetrics().widthPixels-dp(36),dp(440)),wrap));return c;}
    /** The only page before signing in. */
    private void loginPage(){
        status=null;callScreen=null;backdrop=null;island=null;LinearLayout c=welcomeCard(welcome("登录 SIP 账户后即可使用"));
        String[] keys={"host","port","domain","user"},defaults={"","5060","NexusLink",""},names={"服务器地址","SIP 端口","认证域","分机账号"},hints={"例如 192.168.1.100","5060","NexusLink","例如 1001"};EditText[] f=new EditText[4];
        for(int i=0;i<4;i++){int at=i;f[i]=capsule(hints[i],loginDraft[i]!=null?loginDraft[i]:prefs.getString(keys[i],defaults[i]));f[i].addTextChangedListener(new android.text.TextWatcher(){@Override public void beforeTextChanged(CharSequence s,int a,int b,int e){}@Override public void onTextChanged(CharSequence s,int a,int b,int e){}@Override public void afterTextChanged(android.text.Editable s){loginDraft[at]=s.toString();}});}
        f[0].setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);f[1].setInputType(InputType.TYPE_CLASS_NUMBER);
        add(c,labelled(names[0],f[0]),match,wrap);gap(c,10);LinearLayout two=row();two.addView(labelled(names[1],f[1]),new LinearLayout.LayoutParams(0,wrap,1));gap(two,10);two.addView(labelled(names[2],f[2]),new LinearLayout.LayoutParams(0,wrap,1.5f));add(c,two,match,wrap);gap(c,10);add(c,labelled(names[3],f[3]),match,wrap);gap(c,10);
        EditText password=passwordField();capsule(password);add(c,labelled("密码",passwordRow(password)),match,wrap);gap(c,10);
        String[] modes={"UDP","TCP","TLS"};String[] mode={prefs.getString("transport","UDP")};LinearLayout tabs=row();tabs.setBackground(bg(0xfff0f1fc,25));tabs.setPadding(dp(4),dp(4),dp(4),dp(4));TextView[] tab=new TextView[3];Runnable mark=()->{for(int i=0;i<3;i++){boolean on=modes[i].equals(mode[0]);tab[i].setBackground(bg(on?ACCENT:Color.TRANSPARENT,21));tab[i].setTextColor(on?Color.WHITE:SECOND);tab[i].setSelected(on);}};
        for(int i=0;i<3;i++){String m=modes[i];tab[i]=action(m,SECOND,Color.TRANSPARENT,()->{mode[0]=m;mark.run();});tab[i].setMinHeight(dp(42));tabs.addView(tab[i],new LinearLayout.LayoutParams(0,dp(42),1));}mark.run();add(c,labelled("传输协议",tabs),match,wrap);gap(c,6);Switch remember=rememberSwitch(password);add(c,remember,match,48);gap(c,8);
        loginButton=action("连接",Color.WHITE,ACCENT,()->{
            if(loginTried&&loginProblem.isEmpty())return;try{String h=f[0].getText().toString().trim(),u=f[3].getText().toString().trim(),dm=f[2].getText().toString().trim(),number=f[1].getText().toString().trim();int p=number.matches("[0-9]{1,5}")?Integer.parseInt(number):0;
                if(h.isEmpty()||u.isEmpty()||dm.isEmpty()||p<1||p>65535){loginProblem=h.isEmpty()?"请填写服务器地址":u.isEmpty()?"请填写分机账号":dm.isEmpty()?"请填写认证域":"端口应为 1 到 65535";syncLogin();return;}
                String pw=submittedPassword(password,CredentialStore.account(h,dm,u));if(pw==null)return;boolean record=prefs.getBoolean("record",false);pending=new JSONObject().put("host",h).put("port",p).put("domain",dm).put("user",u).put("password",pw).put("transport",mode[0]).put("record",record);
                prefs.edit().putString("host",h).putString("port",""+p).putString("domain",dm).putString("user",u).putString("transport",mode[0]).apply();Contacts.useAccount(this,Contacts.account(this));password.setText("");password.setHint(passwordHint());requestStart();}catch(JSONException e){toast(e.getMessage());}
        });loginButton.setTextSize(17);loginButton.setBackground(gradient(0xff4f6df0,0xff7a4df5,27));add(c,loginButton,match,54);
        loginStatus=txt("",14,SECOND,false);loginStatus.setGravity(Gravity.CENTER);loginStatus.setPadding(0,dp(12),0,0);add(c,loginStatus,match,wrap);syncLogin();
    }
    private LinearLayout labelled(String name,View field){LinearLayout l=column();TextView t=txt(name,13,SECOND,true);t.setPadding(dp(6),0,0,dp(5));add(l,t,match,wrap);add(l,field,match,wrap);return l;}
    private void syncLogin(){
        if(loginStatus==null)return;JSONObject refusal=snap().optJSONObject("upgrade");if(refusal!=null&&loginTried)loginProblem=Conference.upgradeLine(refusal);
        if(loginTried&&loginProblem.isEmpty()&&SystemClock.elapsedRealtime()-loginAt>30000)loginProblem="连接超时，请检查服务器地址后重试";boolean busy=(loginTried&&loginProblem.isEmpty())||(loginProblem.isEmpty()&&(state().equals("registering")||snap().optBoolean("retrying")));String text=busy?"正在连接服务器…":!loginProblem.isEmpty()?loginProblem:"";
        loginButton.setText(busy?"正在连接…":"连接");loginButton.setAlpha(busy?.6f:1);loginStatus.setText(text);loginStatus.setTextColor(busy?SECOND:RED);loginStatus.setVisibility(text.isEmpty()?View.GONE:View.VISIBLE);
    }
    private LinearLayout accountSettings(){
        LinearLayout c=card();add(c,txt("SIP 账户",20,INK,true),match,wrap);gap(c,4);add(c,txt("分机 "+prefs.getString("user",""),17,INK,true),match,wrap);add(c,txt(prefs.getString("host","")+":"+prefs.getString("port","5060")+" · "+prefs.getString("transport","UDP")+" · "+prefs.getString("domain",""),13,SECOND,false),match,wrap);gap(c,10);
        LinearLayout r=row();r.addView(action("重新连接",ACCENT,0xffe9eafb,this::reconnect),new LinearLayout.LayoutParams(0,dp(48),1));gap(r,10);r.addView(action("退出登录",RED,0xffffe6ec,this::signOut),new LinearLayout.LayoutParams(0,dp(48),1));add(c,r,match,wrap);return c;
    }
    /** Reconnect: tell a running service to re-register, or restart it from the saved account when it was stopped
     *  (after “退出软件”/“退出登录” the service is gone, so a plain reconnect command would just report “SIP 未启动”). */
    private void reconnect(){
        if(CallIsland.visibleFor(state())){toast("请先结束通话");return;}
        if(PhoneService.ending()){toast("正在断开，请稍候再试");timer.postDelayed(this::reconnect,400);return;}
        if(PhoneService.instance!=null){cmd("reconnect");return;}
        if(!CredentialStore.has(this)){toast("请先登录");return;}
        KeepAlive.quit(this,false);KeepAlive.online(this,true);
        try{Intent i=new Intent(this,PhoneService.class).setAction("RESUME");if(Build.VERSION.SDK_INT>=26)startForegroundService(i);else startService(i);toast("正在重新连接");}catch(IllegalStateException|SecurityException e){toast("系统暂不允许启动，请重新打开应用");}
        refresh();
    }
    private void signOut(){
        new AlertDialog.Builder(this).setTitle("退出登录？").setMessage("退出后收不到电话和短信，需要重新登录才能使用。通话记录、短信和联系人会保留。").setNegativeButton("取消",null).setPositiveButton("退出",(d,w)->{loginProblem="";loginTried=false;PhoneService s=PhoneService.instance;if(s!=null)s.disconnectAndStop();else{KeepAlive.online(this,false);SignIn.set(this,false);}refresh();}).show();
    }
    private void quitApp(){
        if(CallIsland.visibleFor(state())){toast("请先结束通话");return;}new AlertDialog.Builder(this).setTitle("退出软件？").setMessage("退出后收不到电话和短信，再次打开时自动连接。").setNegativeButton("取消",null).setPositiveButton("退出",(d,w)->{PhoneService s=PhoneService.instance;if(s!=null)s.quit();else KeepAlive.quit(this,true);finishAndRemoveTask();}).show();
    }
    private LinearLayout entry(String title,String detail,Runnable open){LinearLayout c=card(),line=row(),words=column();add(words,txt(title,18,INK,true),match,wrap);add(words,txt(detail,12,SECOND,false),match,wrap);line.addView(words,new LinearLayout.LayoutParams(0,wrap,1));add(line,txt("›",24,SECOND,false),wrap,wrap);add(c,line,match,wrap);c.setClickable(true);c.setFocusable(true);c.setOnClickListener(v->open.run());return c;}
    private void settingsPage(){
        LinearLayout list=column();add(list,accountSettings(),match,wrap);gap(list,10);
        final String[] langCodes={"auto","simp","trad","en"},langNames={"跟随系统","简体中文","繁體中文","English"};
        String curCode=Lang.prefMode(this);String curName=langNames[0];for(int i=0;i<langCodes.length;i++)if(langCodes[i].equals(curCode))curName=langNames[i];
        add(list,entry("语言 / Language",curName,()->menu("语言 / Language",m->{for(int i=0;i<langCodes.length;i++){final String code=langCodes[i];m.add(langNames[i],()->{Lang.setMode(this,code);recreate();});}})),match,wrap);gap(list,10);
        add(list,entry("骚扰拦截","黑名单、短信关键词、拦截记录",()->select(BLOCK)),match,wrap);gap(list,10);
        Switch record=new Switch(this);record.setText("自动录制每次通话");record.setChecked(prefs.getBoolean("record",false));record.setOnCheckedChangeListener((b,v)->{prefs.edit().putBoolean("record",v).apply();if(PhoneService.instance!=null)cmd("autorecord",v);});LinearLayout recordCard=card();add(recordCard,txt("通话录音",20,INK,true),match,wrap);add(recordCard,record,match,48);gap(recordCard,6);add(recordCard,formatRow(),match,wrap);add(list,recordCard,match,wrap);gap(list,10);
        // Messages: what the Enter key does (the keyboard's Enter key follows it too; synced with the computer).
        Switch enter=new Switch(this);enter.setText(Lang.L("回车键发送消息（关闭时回车换行）"));enter.setChecked(enterSends());enter.setOnCheckedChangeListener((b,v)->prefs.edit().putBoolean("enter_sends",v).apply());LinearLayout smsCard=card();add(smsCard,txt("短信",20,INK,true),match,wrap);add(smsCard,enter,match,wrap);add(list,smsCard,match,wrap);gap(list,10);
        add(list,backgroundSettings(),match,wrap);gap(list,10);add(list,backdropSettings(),match,wrap);gap(list,10);add(list,soundSettings(),match,wrap);gap(list,10);LinearLayout islandSettings=card();add(islandSettings,txt("通话灵动岛",18,INK,true),match,wrap);
        Switch inApp=new Switch(this);inApp.setText("应用内显示实时通话声纹");inApp.setChecked(prefs.getBoolean("call_island",true));add(islandSettings,inApp,match,48);inApp.setOnCheckedChangeListener((b,v)->{prefs.edit().putBoolean("call_island",v).apply();refresh();});
        Switch overlay=new Switch(this);overlay.setText("后台悬浮灵动岛（需悬浮窗权限）");overlay.setChecked(prefs.getBoolean("call_island_overlay",false));add(islandSettings,overlay,match,wrap);overlay.setOnCheckedChangeListener((b,v)->{prefs.edit().putBoolean("call_island_overlay",v).apply();if(v&&!android.provider.Settings.canDrawOverlays(this))requestOverlay();});
        add(islandSettings,action("管理悬浮窗权限",ACCENT,0xffe9eafb,this::requestOverlay),match,48);add(list,islandSettings,match,wrap);gap(list,10);add(list,storageSettings(),match,wrap);gap(list,10);add(list,entry("关于 LineFacet","检查更新、运行日志、本机信息",()->select(ABOUT)),match,wrap);gap(list,10);TextView quit=action("退出软件",RED,WHITE,this::quitApp);add(list,quit,match,52);gap(list,10);flex(body,scroll(list),false,1);}
    private LinearLayout soundSettings(){
        LinearLayout c=card();add(c,txt("铃声与提示音",20,INK,true),match,wrap);
        Switch k=new Switch(this);k.setText("拨号键音 · 钢琴（使用媒体音量）");k.setChecked(prefs.getBoolean("piano_keys",true));k.setOnCheckedChangeListener((b,v)->{prefs.edit().putBoolean("piano_keys",v).apply();if(v&&piano!=null)piano.key(this,"1",state().equals("active"));});add(c,k,match,48);
        
        for(String[] v:new String[][]{{"vibrate_ring","来电震动"},{"vibrate_sms","短信震动"}}){Switch x=new Switch(this);x.setText(v[1]);x.setChecked(prefs.getBoolean(v[0],true));x.setOnCheckedChangeListener((b,on)->{prefs.edit().putBoolean(v[0],on).apply();if(on)ToneLibrary.vibrate(this,new long[]{0,250},-1,android.media.AudioAttributes.USAGE_NOTIFICATION);});add(c,x,match,48);}
        gap(c,6);for(String kind:TONES)toneSection(c,kind,ToneLibrary.title(kind));
        return c;
    }
    /** Same shape as the phone's own sound settings: one row with the current name that opens the list. */
    private LinearLayout valueRow(String title,Runnable open){LinearLayout r=row();r.setMinimumHeight(dp(52));add(r,txt(title,15,INK,false),wrap,wrap);TextView v=txt("",14,SECOND,false);v.setGravity(Gravity.END);v.setSingleLine();v.setEllipsize(android.text.TextUtils.TruncateAt.END);v.setPadding(dp(14),0,dp(8),0);r.addView(v,new LinearLayout.LayoutParams(0,wrap,1));add(r,txt("›",22,SECOND,false),wrap,wrap);r.setTag(v);r.setClickable(true);r.setFocusable(true);r.setOnClickListener(x->open.run());return r;}
    private void toneSection(LinearLayout c,String kind,String title){LinearLayout r=valueRow(title,()->select(tonePageOf(kind)));((TextView)r.getTag()).setText(ToneLibrary.label(this,kind,ToneLibrary.selected(this,kind)));add(c,r,match,wrap);}
    private void tonePage(String kind){
        LinearLayout view=column(),head=row();TextView back=action("‹  设置",ACCENT,0xffe9eafb,()->select(4));back.setContentDescription("返回设置");add(head,back,92,44);TextView title=txt(ToneLibrary.title(kind),19,INK,true);title.setPadding(dp(14),0,0,0);add(head,title,wrap,wrap);add(view,head,match,wrap);gap(view,8);
        LinearLayout more=card();more.setPadding(dp(14),dp(2),dp(14),dp(2));add(more,valueRow("从手机文件添加",()->pickAudio(kind,IMPORT_TONE)),match,wrap);if(!ToneLibrary.WAIT.equals(kind))add(more,valueRow("从系统铃声选择",()->pickSystemTone(kind)),match,wrap);add(view,more,match,wrap);gap(view,8);
        LinearLayout c=card();c.setPadding(dp(8),dp(4),dp(8),dp(8));LinearLayout list=column();toneLists.put(kind,list);add(c,list,match,wrap);add(view,c,match,wrap);gap(view,10);populateTones(kind);flex(body,scroll(view),false,1);
    }
    private void toneHeader(LinearLayout list,String s){TextView t=txt(s,13,SECOND,true);t.setPadding(dp(8),dp(12),dp(8),dp(4));add(list,t,match,wrap);}
    private final class ToneOption {
        final String id,name;final LinearLayout selectArea;final TextView check,label;
        ToneOption(String id,String name,LinearLayout selectArea,TextView check,TextView label){this.id=id;this.name=name;this.selectArea=selectArea;this.check=check;this.label=label;}
        void mark(boolean selected){check.setText(selected?"✓":"○");check.setTextColor(selected?ACCENT:SECOND);label.setTextColor(selected?ACCENT:INK);label.setTypeface(Typeface.DEFAULT,selected?Typeface.BOLD:Typeface.NORMAL);selectArea.setBackground(bg(selected?0xffe9e6ff:Color.TRANSPARENT,16));selectArea.setSelected(selected);selectArea.setContentDescription(name+(selected?"，当前已选中":"，点击设为铃声"));}
    }
    private void populateTones(String kind){
        LinearLayout list=toneLists.get(kind);if(list==null)return;
        // A list rebuild (e.g. after importing audio) must release any old play button.
        stopPreview();list.removeAllViews();toneOptions.put(kind,new java.util.ArrayList<>());
        toneHeader(list,"默认");if(!ToneLibrary.WAIT.equals(kind))addToneOption(list,kind,"system","跟随系统");addToneOption(list,kind,"silent","无");
        JSONArray imported=ToneLibrary.imports(this,kind);if(imported.length()>0)toneHeader(list,"我添加的 · 长按删除");for(int i=0;i<imported.length();i++){JSONObject o=imported.optJSONObject(i);if(o!=null&&!o.optString("id").isEmpty())addToneOption(list,kind,o.optString("id"),o.optString("name"));}
        toneHeader(list,"内置");String[] presets=ToneLibrary.names(kind);for(int i=0;i<presets.length;i++)addToneOption(list,kind,"builtin:"+i,presets[i]);
        markToneSelection(kind);
    }
    private void addToneOption(LinearLayout list,String kind,String id,String name){
        LinearLayout line=row();line.setPadding(0,dp(2),0,dp(2));
        LinearLayout choice=row();choice.setMinimumHeight(dp(52));choice.setPadding(dp(8),dp(4),dp(6),dp(4));
        TextView check=txt("○",20,SECOND,true);check.setGravity(Gravity.CENTER);add(choice,check,28,wrap);
        TextView label=txt(name,15,INK,false);label.setMaxLines(2);label.setEllipsize(android.text.TextUtils.TruncateAt.END);choice.addView(label,new LinearLayout.LayoutParams(0,wrap,1));
        line.addView(choice,new LinearLayout.LayoutParams(0,wrap,1));
        ToneOption option=new ToneOption(id,name,choice,check,label);toneOptions.get(kind).add(option);
        choice.setFocusable(true);choice.setOnClickListener(v->{prefs.edit().putString("tone_"+kind,id).apply();markToneSelection(kind);previewTone(kind,id);});
        if(id.startsWith("file:"))choice.setOnLongClickListener(v->{new AlertDialog.Builder(this).setTitle("删除导入的铃声？").setMessage(name).setNegativeButton("取消",null).setPositiveButton("删除",(d,w)->{ToneLibrary.deleteImport(this,kind,id);toast("已删除");}).show();return true;});
        add(list,line,match,wrap);
    }
    private void markToneSelection(String kind){java.util.List<ToneOption> options=toneOptions.get(kind);if(options==null)return;String selected=ToneLibrary.selected(this,kind);for(ToneOption option:options)option.mark(option.id.equals(selected));}
    private String previewing="";
    private void stopPreview(){MediaPlayer old=preview;preview=null;previewing="";ToneLibrary.release(old);}
    /** Choosing a sound plays it, as on the phone's own page; tapping it again stops. */
    private void previewTone(String kind,String id){
        boolean again=(kind+id).equals(previewing);stopPreview();if(again||"silent".equals(id)||CallIsland.visibleFor(state()))return;if(ToneLibrary.mediaMuted(this))toast("媒体音量为 0，请按音量键调高");
        try{preview=ToneLibrary.preview(this,kind,id);if(preview!=null){previewing=kind+id;preview.setOnCompletionListener(p->{if(preview==p)stopPreview();});preview.setOnErrorListener((p,what,extra)->{if(preview==p){stopPreview();toast("音频播放失败");}return true;});}}catch(Exception e){stopPreview();toast("无法播放："+e.getMessage());}
    }
    private void pickSystemTone(String kind){stopPreview();boolean ring=ToneLibrary.RING.equals(kind);Intent i=new Intent(android.media.RingtoneManager.ACTION_RINGTONE_PICKER).putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_TYPE,ring?android.media.RingtoneManager.TYPE_RINGTONE:android.media.RingtoneManager.TYPE_NOTIFICATION).putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT,true).putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT,true);try{startActivityForResult(i,SYSTEM_TONE+java.util.Arrays.asList(TONES).indexOf(kind));}catch(Exception e){toast("系统铃声选择器不可用，可通过导入选取音频");}}
    private void pickAudio(String kind,int request){stopPreview();Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_MIME_TYPES,new String[]{"audio/*","application/ogg","application/x-ogg","application/octet-stream"});try{startActivityForResult(i,request+java.util.Arrays.asList(TONES).indexOf(kind));}catch(Exception e){toast("没有可用的音频文件选择器");}}
    @Override protected void onActivityResult(int request,int result,Intent data){super.onActivityResult(request,result,data);if(request==TAKE_PHOTO){if(result==RESULT_OK)sendCapturedPhoto();return;}if(result!=RESULT_OK||data==null)return;if(request==EXPORT_RECORDING){File f=new File(exportPath);if(data.getData()!=null&&!exportPath.isEmpty())writeExport(data.getData(),"录音",out->Recordings.export(f,out));return;}if(request==EXPORT_LOG){if(data.getData()!=null)writeExport(data.getData(),"日志",out->out.write(AppLog.export()));return;}if(request==PICK_PHOTO){if(data.getData()!=null)cropPhoto(data.getData());return;}if(request==PICK_FILE){if(data.getData()!=null)uploadAndSend(data.getData());return;}if(request==EXPORT_FILE){final java.io.File src=pendingDownload;pendingDownload=null;if(data.getData()!=null&&src!=null)writeExport(data.getData(),"文件",out->{try(java.io.InputStream in=new java.io.FileInputStream(src)){byte[] b=new byte[65536];int n;while((n=in.read(b))>0)out.write(b,0,n);}src.delete();});return;}int group=request/10*10;if(request%10>=TONES.length||group!=IMPORT_TONE&&group!=SYSTEM_TONE&&group!=ONE_TONE)return;boolean system=group==SYSTEM_TONE,one=group==ONE_TONE;String kind=TONES[request%10];android.net.Uri uri=system?data.getParcelableExtra(android.media.RingtoneManager.EXTRA_RINGTONE_PICKED_URI):data.getData();if(system&&(uri==null||android.media.RingtoneManager.isDefault(uri))){prefs.edit().putString("tone_"+kind,uri==null?"silent":"system").apply();markToneSelection(kind);return;}if(uri==null)return;toast("正在导入音频");new Thread(()->{try{String added=ToneLibrary.importAudio(getApplicationContext(),kind,uri,!one);runOnUiThread(()->{if(isDestroyed())return;if(one){if(toneTarget!=null){toneTarget.accept(added);toast("已添加，保存联系人后生效");}else toast("已添加到铃声列表，请重新选择");return;}markToneSelection(kind);toast("导入成功，已设为当前声音");});}catch(Exception e){runOnUiThread(()->{if(!isDestroyed())toast("导入失败："+e.getMessage());});}},"linefacet-tone-import").start();}
    private void requestOverlay(){try{startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,android.net.Uri.parse("package:"+getPackageName())));}catch(Exception e){toast("请在系统设置中手动授权悬浮窗");}}
    private void requestStart(){if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},7);return;}if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED&&!prefs.getBoolean("notificationAsked",false)){prefs.edit().putBoolean("notificationAsked",true).apply();requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},8);return;}if(Build.VERSION.SDK_INT<29&&checkSelfPermission(Manifest.permission.READ_PHONE_STATE)!=PackageManager.PERMISSION_GRANTED&&!prefs.getBoolean("phoneAsked",false)){prefs.edit().putBoolean("phoneAsked",true).apply();requestPermissions(new String[]{Manifest.permission.READ_PHONE_STATE},12);return;}startPhone();}
    private void startPhone(){if(pending==null)return;loginProblem="";loginTried=true;loginAt=SystemClock.elapsedRealtime();if(PhoneService.ending()){syncLogin();timer.postDelayed(this::startPhone,300);return;}SignIn.set(this,false);Intent i=new Intent(this,PhoneService.class).putExtra("config",pending.toString());pending=null;if(Build.VERSION.SDK_INT>=26)startForegroundService(i);else startService(i);refresh();}
    @Override public void onRequestPermissionsResult(int r,String[] p,int[] result){super.onRequestPermissionsResult(r,p,result);if(r==Position.REQUEST){Position.recheck();return;}
        if(r==14){Runnable ok=pendingCamera,no=pendingCameraDeny;pendingCamera=pendingCameraDeny=null;boolean granted=result.length>0&&result[0]==PackageManager.PERMISSION_GRANTED;sendCameraState();if(granted){if(ok!=null)ok.run();}else{if(no!=null)no.run();else toast("需要摄像头权限才能视频通话");}return;}if(r==7&&result.length>0&&result[0]==PackageManager.PERMISSION_GRANTED)requestStart();else if(r==8||r==12)requestStart();else if(r==7){pending=null;toast("需要麦克风权限才能通话");}}
    void toast(String s){if(s==null||s.trim().isEmpty())return;String t=Lang.L(s);if(t==null||t.trim().isEmpty())t=s;Toast.makeText(this,t,Toast.LENGTH_SHORT).show();}
}
