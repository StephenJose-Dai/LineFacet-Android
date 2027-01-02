package club.daishenghui.linefacet;
import android.Manifest;import android.app.Activity;import android.app.NotificationManager;import android.content.*;import android.content.pm.PackageManager;import android.graphics.*;import android.graphics.drawable.GradientDrawable;import android.net.Uri;import android.os.*;import android.provider.Settings;import android.view.*;import android.widget.*;
import java.util.*;

/**
 * 授权检查: after the terms and before the login page. Every permission LineFacet needs is listed with its state;
 * the login page only opens when all of them are granted. 一键授权 asks Android for the missing ones (one agreement
 * covers all, Android still asks each); a permission refused for good ("不再询问") is granted in the system settings,
 * and the page checks again when the user comes back.
 */
public final class PermissionActivity extends Activity {
    private static final int INK=0xff202445,SECOND=0xff666b8c,ACCENT=0xff634af1,GREEN=0xff1f9d55,RED=0xffe5484d;
    /** What LineFacet needs and why, in the order shown. Notifications on Android 12 and older are a setting, not a permission. */
    static final class Need{final String name,why;final String[] perms;Need(String n,String w,String... p){name=n;why=w;perms=p;}}
    static List<Need> needs(){
        List<Need> l=new ArrayList<>();
        l.add(new Need("麦克风","通话时让对方听到你的声音、录制语音消息",Manifest.permission.RECORD_AUDIO));
        l.add(new Need("摄像头","视频通话、拍照和录像发送",Manifest.permission.CAMERA));
        l.add(new Need("位置","发送位置、共享实时位置，紧急呼叫时告诉接警员你在哪里",Manifest.permission.ACCESS_FINE_LOCATION,Manifest.permission.ACCESS_COARSE_LOCATION));
        l.add(Build.VERSION.SDK_INT>=26?new Need("电话","识别本机通话状态，来电时避免冲突",Manifest.permission.READ_PHONE_STATE,Manifest.permission.READ_PHONE_NUMBERS):new Need("电话","识别本机通话状态，来电时避免冲突",Manifest.permission.READ_PHONE_STATE));
        l.add(Build.VERSION.SDK_INT>=33?new Need("通知","来电、新短信和未接来电提醒",Manifest.permission.POST_NOTIFICATIONS):new Need("通知","来电、新短信和未接来电提醒"));
        return l;
    }
    static boolean granted(Context c,Need n){
        if(n.perms.length==0)return ((NotificationManager)c.getSystemService(NOTIFICATION_SERVICE)).areNotificationsEnabled();
        for(String p:n.perms)if(c.checkSelfPermission(p)!=PackageManager.PERMISSION_GRANTED)return false;
        return true;
    }
    static boolean allGranted(Context c){for(Need n:needs())if(!granted(c,n))return false;return true;}
    static List<String> missingPermissions(Context c){List<String> out=new ArrayList<>();for(Need n:needs())for(String p:n.perms)if(c.checkSelfPermission(p)!=PackageManager.PERMISSION_GRANTED)out.add(p);return out;}

    private LinearLayout list;private TextView go,hint;private boolean asked;
    private int dp(float x){return (int)(getResources().getDisplayMetrics().density*x+.5f);}

    @Override protected void onCreate(Bundle saved){
        super.onCreate(saved);Lang.init(this);asked=saved!=null&&saved.getBoolean("asked");
        getWindow().setStatusBarColor(0xff426bf0);getWindow().setNavigationBarColor(0xfffafaff);getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setBackgroundColor(0xfffafaff);
        TextView title=text("授权检查",19,Color.WHITE,true);title.setPadding(dp(18),dp(14),dp(18),dp(14));title.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,new int[]{0xff376de9,0xff8051f6}));root.addView(title,new LinearLayout.LayoutParams(-1,-2));
        LinearLayout page=new LinearLayout(this);page.setOrientation(LinearLayout.VERTICAL);page.setPadding(dp(16),dp(14),dp(16),dp(16));
        TextView intro=text(Lang.L("LineFacet 需要下面这些权限才能正常通话和收发消息。全部授权后才能登录。"),14,SECOND,false);intro.setLineSpacing(dp(3),1);page.addView(intro);
        list=new LinearLayout(this);list.setOrientation(LinearLayout.VERTICAL);LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(12);page.addView(list,lp);
        hint=text("",13,RED,false);hint.setLineSpacing(dp(3),1);LinearLayout.LayoutParams hp=new LinearLayout.LayoutParams(-1,-2);hp.topMargin=dp(10);page.addView(hint,hp);
        ScrollView scroll=new ScrollView(this);scroll.addView(page,new ScrollView.LayoutParams(-1,-2));root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout buttons=new LinearLayout(this);buttons.setPadding(dp(14),dp(8),dp(14),dp(12));
        buttons.addView(button(Lang.L("退出"),0xffe9eafb,ACCENT,this::finishAndRemoveTask),new LinearLayout.LayoutParams(0,-2,1));buttons.addView(new View(this),new LinearLayout.LayoutParams(dp(10),1));
        go=button("",ACCENT,Color.WHITE,this::grant);buttons.addView(go,new LinearLayout.LayoutParams(0,-2,2));
        root.addView(buttons,new LinearLayout.LayoutParams(-1,-2));setContentView(root);
    }
    @Override protected void onSaveInstanceState(Bundle out){super.onSaveInstanceState(out);out.putBoolean("asked",asked);}
    /** Back from the system settings (or the first time): check again; all granted opens the login page. */
    @Override protected void onResume(){super.onResume();if(allGranted(this)){open();return;}render();}

    private void render(){
        list.removeAllViews();
        for(Need n:needs()){
            boolean ok=granted(this,n);
            LinearLayout row=new LinearLayout(this);row.setOrientation(LinearLayout.HORIZONTAL);row.setGravity(Gravity.CENTER_VERTICAL);row.setPadding(dp(14),dp(12),dp(14),dp(12));
            GradientDrawable g=new GradientDrawable();g.setColor(Color.WHITE);g.setCornerRadius(dp(16));g.setStroke(dp(1),ok?0xffdcefe3:0xfff6d3d4);row.setBackground(g);
            LinearLayout words=new LinearLayout(this);words.setOrientation(LinearLayout.VERTICAL);
            words.addView(text(Lang.L(n.name),16,INK,true));TextView why=text(Lang.L(n.why),12.5f,SECOND,false);why.setPadding(0,dp(2),0,0);words.addView(why);
            row.addView(words,new LinearLayout.LayoutParams(0,-2,1));
            TextView state=text(Lang.L(ok?"已授权":"未授权"),13,ok?GREEN:RED,true);state.setPadding(dp(12),dp(5),dp(12),dp(5));GradientDrawable sg=new GradientDrawable();sg.setColor(ok?0xffe6f6ec:0xfffdeaea);sg.setCornerRadius(dp(14));state.setBackground(sg);
            row.addView(state,new LinearLayout.LayoutParams(-2,-2));
            row.setContentDescription(Lang.L(n.name)+"，"+Lang.L(ok?"已授权":"未授权"));
            LinearLayout.LayoutParams rp=new LinearLayout.LayoutParams(-1,-2);rp.bottomMargin=dp(8);list.addView(row,rp);
        }
        boolean settings=needsSettings();
        go.setText(Lang.L(settings?"去系统设置授权":"一键授权"));
        StringBuilder miss=new StringBuilder();for(Need n:needs())if(!granted(this,n))miss.append(miss.length()==0?"":"、").append(Lang.L(n.name));
        hint.setText(asked&&miss.length()>0?Lang.L("还没有授权：")+miss+(settings?Lang.L("。系统不再弹出询问，请在系统设置的“权限”里打开，回来后会自动检查。"):Lang.L("。必须全部授权后才能进行下一步。")):"");
    }
    /** Something Android will not ask again (refused with 不再询问, or notifications switched off): only the settings can grant it. */
    private boolean needsSettings(){
        if(!asked)return false;
        for(String p:missingPermissions(this))if(!shouldShowRequestPermissionRationale(p))return true;
        for(Need n:needs())if(n.perms.length==0&&!granted(this,n))return true;
        return false;
    }
    private void grant(){
        if(needsSettings()){openSettings();return;}
        List<String> miss=missingPermissions(this);
        if(miss.isEmpty()){asked=true;if(allGranted(this))open();else openSettings();return;}
        requestPermissions(miss.toArray(new String[0]),2);
    }
    @Override public void onRequestPermissionsResult(int r,String[] p,int[] result){
        super.onRequestPermissionsResult(r,p,result);asked=true;
        // 同意 grants everything, but what Android really granted is checked again here
        if(allGranted(this))open();else render();
    }
    private void openSettings(){
        boolean notifications=missingPermissions(this).isEmpty();
        Intent i=notifications&&Build.VERSION.SDK_INT>=26?new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,getPackageName())
                :new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.fromParts("package",getPackageName(),null));
        try{startActivity(i);}catch(ActivityNotFoundException e){startActivity(new Intent(Settings.ACTION_SETTINGS));}
    }
    private void open(){if(isFinishing())return;startActivity(new Intent(this,MainActivity.class));finish();}
    private TextView text(String s,float size,int color,boolean bold){TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setTextColor(color);if(bold)t.setTypeface(Typeface.DEFAULT,Typeface.BOLD);return t;}
    private TextView button(String s,int fill,int color,Runnable run){TextView t=text(s,15,color,true);t.setGravity(Gravity.CENTER);t.setMinHeight(dp(48));GradientDrawable g=new GradientDrawable();g.setColor(fill);g.setCornerRadius(dp(24));t.setBackground(g);t.setClickable(true);t.setFocusable(true);t.setOnClickListener(v->run.run());return t;}
}
