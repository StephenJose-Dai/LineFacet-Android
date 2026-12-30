package club.daishenghui.linefacet;
import android.app.Activity;import android.content.*;import android.graphics.*;import android.graphics.drawable.GradientDrawable;import android.os.*;import android.text.*;import android.text.style.*;import android.view.*;import android.widget.*;
import java.io.*;

/** Shown before the first use and after important changes. Until it is accepted, nothing connects to the network. Also opened from About, for reading only. */
public final class TermsActivity extends Activity {
    /** Raise when the text in res/raw/terms.txt changes in an important way; everybody is then asked again. */
    static final int VERSION=10;
    private static final int INK=0xff202445,SECOND=0xff666b8c,ACCENT=0xff634af1;
    static boolean accepted(Context c){return c.getSharedPreferences("linefacet",MODE_PRIVATE).getInt("terms_version",0)>=VERSION;}
    private int dp(float x){return (int)(getResources().getDisplayMetrics().density*x+.5f);}
    @Override protected void onCreate(Bundle saved){
        super.onCreate(saved);boolean reading=getIntent().getBooleanExtra("read",false);getWindow().setStatusBarColor(0xff426bf0);getWindow().setNavigationBarColor(0xfffafaff);getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setBackgroundColor(0xfffafaff);TextView title=text("LineFacet 使用条款与隐私说明",19,Color.WHITE,true);title.setPadding(dp(18),dp(14),dp(18),dp(14));title.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,new int[]{0xff376de9,0xff8051f6}));root.addView(title,new LinearLayout.LayoutParams(-1,-2));
        LinearLayout page=new LinearLayout(this);page.setOrientation(LinearLayout.VERTICAL);page.setPadding(dp(18),dp(12),dp(18),dp(16));ScrollView scroll=new ScrollView(this);scroll.addView(page,new ScrollView.LayoutParams(-1,-2));root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        TextView body=text("",15,INK,false);body.setText(format(read()));body.setLineSpacing(dp(4),1);body.setTextIsSelectable(true);page.addView(body);
        LinearLayout buttons=new LinearLayout(this);buttons.setPadding(dp(14),dp(8),dp(14),dp(12));
        if(reading)buttons.addView(button("关闭",ACCENT,Color.WHITE,this::finish),new LinearLayout.LayoutParams(0,-2,1));
        else{
            buttons.addView(button("不同意并退出",0xffe9eafb,ACCENT,this::decline),new LinearLayout.LayoutParams(0,-2,1));buttons.addView(new View(this),new LinearLayout.LayoutParams(dp(10),1));
            buttons.addView(button("同意并继续",ACCENT,Color.WHITE,this::accept),new LinearLayout.LayoutParams(0,-2,1));
        }
        root.addView(buttons,new LinearLayout.LayoutParams(-1,-2));setContentView(root);
    }
    private void accept(){
        getSharedPreferences("linefacet",MODE_PRIVATE).edit().putInt("terms_version",VERSION).putLong("terms_time",System.currentTimeMillis()).putBoolean("location_asked",true).putBoolean("notificationAsked",true).putBoolean("phoneAsked",true).commit();
        // One agreement covers everything; Android still shows its own question for each permission, one after the other.
        java.util.List<String> need=new java.util.ArrayList<>();for(String p:permissions())if(checkSelfPermission(p)!=android.content.pm.PackageManager.PERMISSION_GRANTED)need.add(p);
        if(need.isEmpty())open();else requestPermissions(need.toArray(new String[0]),1);
    }
    private static java.util.List<String> permissions(){
        java.util.List<String> all=new java.util.ArrayList<>(java.util.Arrays.asList(android.Manifest.permission.ACCESS_FINE_LOCATION,android.Manifest.permission.ACCESS_COARSE_LOCATION,android.Manifest.permission.RECORD_AUDIO,android.Manifest.permission.READ_PHONE_STATE));
        if(Build.VERSION.SDK_INT>=26)all.add(android.Manifest.permission.READ_PHONE_NUMBERS);
        if(Build.VERSION.SDK_INT>=33)all.add(android.Manifest.permission.POST_NOTIFICATIONS);return all;
    }
    @Override public void onRequestPermissionsResult(int r,String[] p,int[] result){super.onRequestPermissionsResult(r,p,result);open();}
    private void open(){if(isFinishing())return;startActivity(new Intent(this,MainActivity.class));finish();}
    /** Also stops a service left running by an earlier version. */
    private void decline(){if(PhoneService.instance!=null)PhoneService.instance.disconnectAndStop();else KeepAlive.online(this,false);finishAndRemoveTask();}
    private TextView text(String s,float size,int color,boolean bold){TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setTextColor(color);if(bold)t.setTypeface(Typeface.DEFAULT,Typeface.BOLD);return t;}
    private TextView button(String s,int fill,int color,Runnable run){TextView t=text(s,15,color,true);t.setGravity(Gravity.CENTER);t.setMinHeight(dp(48));GradientDrawable g=new GradientDrawable();g.setColor(fill);g.setCornerRadius(dp(24));t.setBackground(g);t.setClickable(true);t.setFocusable(true);t.setOnClickListener(v->run.run());return t;}
    private String read(){try(InputStream in=getResources().openRawResource(R.raw.terms)){ByteArrayOutputStream b=new ByteArrayOutputStream();byte[] a=new byte[8192];int n;while((n=in.read(a))!=-1)b.write(a,0,n);return b.toString("UTF-8");}catch(IOException e){throw new IllegalStateException(e);}}
    /** "# " starts a heading and **text** is bold. */
    private static CharSequence format(String s){
        SpannableStringBuilder out=new SpannableStringBuilder();
        for(String line:s.replace("\r","").trim().split("\n")){
            boolean heading=line.startsWith("# ");String[] parts=(heading?line.substring(2):line).split("\\*\\*",-1);int from=out.length();for(int i=0;i<parts.length;i++){int at=out.length();out.append(parts[i]);if(i%2==1)out.setSpan(new StyleSpan(Typeface.BOLD),at,out.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);}
            if(heading){out.setSpan(new StyleSpan(Typeface.BOLD),from,out.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);out.setSpan(new RelativeSizeSpan(1.15f),from,out.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);}out.append('\n');
        }
        return out;
    }
}
