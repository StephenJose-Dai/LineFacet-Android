package club.daishenghui.linefacet;
import android.app.*;import android.content.*;import android.graphics.Color;import android.net.Uri;import android.os.*;import android.provider.Settings;import android.widget.*;
import java.util.Locale;

/** Update prompts of one screen. Everything is driven by AppUpdater state through tick(). */
final class UpdateDialogs {
    private final Activity activity;private Dialog dialog;private int shown=-1;private ProgressBar bar;private TextView amount,speed;
    private static boolean hidden,launched,askedPermission;
    UpdateDialogs(Activity a){activity=a;}
    void started(){if(!AppUpdater.continueInstall(activity))AppUpdater.check(activity,false);}
    /** Called about twice a second while the screen is visible. Nothing is shown during a call. */
    void tick(boolean busy){
        if(activity.isFinishing()||activity.isDestroyed())return;
        String m=AppUpdater.message;if(!m.isEmpty()){AppUpdater.message="";Toast.makeText(activity,m,Toast.LENGTH_LONG).show();}
        int state=AppUpdater.state;
        if(shown==AppUpdater.DOWNLOADING&&state!=AppUpdater.DOWNLOADING)close();
        if(busy)return;
        if(state==AppUpdater.DOWNLOADING){launched=false;if(shown==state)progress();else if(!hidden&&dialog==null)showProgress();}
        else if(state==AppUpdater.READY){
            if(dialog!=null||launched)return;
            if(AppUpdater.mayInstall(activity)){AppUpdater.forgetInstall(activity);launch();}else if(!askedPermission)askPermission();
        }else if(state==AppUpdater.FAILED){if(dialog==null)showError();}
        else if(AppUpdater.offer!=null&&dialog==null)showOffer(AppUpdater.offer);
    }
    /** The button in settings: continues whatever is in progress, otherwise checks now. */
    void pressed(){
        int s=AppUpdater.state;hidden=false;
        if(s==AppUpdater.READY){launched=false;askedPermission=false;}
        else if(s==AppUpdater.IDLE&&AppUpdater.offer==null){AppUpdater.check(activity,true);if(AppUpdater.state==AppUpdater.CHECKING)Toast.makeText(activity,"正在检查更新",Toast.LENGTH_SHORT).show();}
    }
    static String label(){
        int s=AppUpdater.state;UpdateDownloader d=AppUpdater.downloader;
        if(s==AppUpdater.CHECKING)return "正在检查更新…";if(s==AppUpdater.READY)return "安装新版本";
        if(s==AppUpdater.DOWNLOADING&&d!=null)return "正在下载 "+percent(d.received(),d.total())+"%";
        return "检查更新";
    }
    void close(){Dialog d=dialog;dialog=null;shown=-1;bar=null;if(d!=null)try{d.dismiss();}catch(RuntimeException ignored){}}
    private void show(int kind,AlertDialog d){dialog=d;shown=kind;d.setOnDismissListener(x->{if(dialog==x){dialog=null;shown=-1;}});d.show();}
    private int dp(int n){return (int)(activity.getResources().getDisplayMetrics().density*n+.5f);}
    private static int percent(long a,long b){return b<=0?0:(int)(a*100/b);}
    /** Release notes are Markdown; show them as plain readable text. */
    static String plain(String notes){return notes.replace("\r","").replaceAll("(?m)^#{1,6}\\s*","").replaceAll("(?m)^(\\s*)[-*]\\s+","$1• ").replace("**","").replace("`","").trim();}
    private void showOffer(UpdateInfo info){
        UpdateInfo.Apk apk=info.choose(Build.SUPPORTED_ABIS);String notes=plain(info.notes);
        show(10,new AlertDialog.Builder(activity).setTitle("发现新版本 "+info.version).setMessage("当前版本："+BuildConfig.VERSION_NAME+(apk==null?"":"\n安装包大小："+AppUpdater.size(apk.size))+"\n\n更新内容：\n"+(notes.isEmpty()?"未填写":notes)+"\n\n是否更新？")
            .setNegativeButton("以后再说",(d,w)->AppUpdater.offer=null).setPositiveButton("立即更新",(d,w)->{hidden=false;launched=false;askedPermission=false;AppUpdater.download(activity,info);}).setOnCancelListener(d->AppUpdater.offer=null).create());
    }
    private void showProgress(){
        LinearLayout box=new LinearLayout(activity);box.setOrientation(LinearLayout.VERTICAL);box.setPadding(dp(24),dp(14),dp(24),dp(4));
        bar=new ProgressBar(activity,null,android.R.attr.progressBarStyleHorizontal);bar.setMax(1000);amount=new TextView(activity);amount.setTextSize(16);amount.setTextColor(0xff202445);speed=new TextView(activity);speed.setTextSize(14);speed.setTextColor(0xff666b8c);
        box.addView(bar,new LinearLayout.LayoutParams(-1,dp(24)));box.addView(amount);box.addView(speed);UpdateInfo i=AppUpdater.current;
        AlertDialog d=new AlertDialog.Builder(activity).setTitle("正在下载 "+(i==null?"新版本":i.version)).setView(box).setNegativeButton("取消下载",(x,w)->AppUpdater.cancel()).setPositiveButton("后台下载",(x,w)->{hidden=true;Toast.makeText(activity,"下载完成后会打开安装界面，进度可在关于中查看",Toast.LENGTH_LONG).show();}).create();
        d.setCanceledOnTouchOutside(false);d.setOnCancelListener(x->hidden=true);show(AppUpdater.DOWNLOADING,d);progress();
    }
    private void progress(){
        UpdateDownloader d=AppUpdater.downloader;if(d==null||bar==null)return;long got=d.received(),all=d.total(),rate=d.speed();int sources=d.activeSources();
        bar.setProgress((int)(got*1000/all));amount.setText(AppUpdater.size(got)+" / "+AppUpdater.size(all)+"  ·  "+percent(got,all)+"%");
        long left=rate>0?(all-got)/rate:-1;String eta=left<0?"":left<60?"  ·  剩余约 "+Math.max(1,left)+" 秒":"  ·  剩余约 "+(left+59)/60+" 分钟";
        speed.setText(got>=all?"正在校验安装包…":sources==0?"正在连接下载源…":"速度 "+AppUpdater.size(rate)+"/s"+eta+"\n正在使用 "+sources+" 个下载源");
    }
    private void showError(){
        UpdateInfo i=AppUpdater.current;AlertDialog.Builder b=new AlertDialog.Builder(activity).setTitle("更新未完成").setMessage(AppUpdater.error).setNegativeButton("关闭",(d,w)->AppUpdater.dismissError()).setOnCancelListener(d->AppUpdater.dismissError());
        if(i!=null)b.setPositiveButton("重试",(d,w)->{hidden=false;AppUpdater.download(activity,i);});show(11,b.create());
    }
    private void askPermission(){
        askedPermission=true;
        show(12,new AlertDialog.Builder(activity).setTitle("允许安装更新").setMessage("新版本已下载。请在接下来的系统页面打开“允许来自此来源的应用”，返回后会自动开始安装。").setNegativeButton("以后再说",null).setPositiveButton("去设置",(d,w)->{
            AppUpdater.rememberInstall(activity);try{activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+activity.getPackageName())));}catch(ActivityNotFoundException e){Toast.makeText(activity,"请在系统设置中允许本应用安装应用",Toast.LENGTH_LONG).show();}
        }).create());
    }
    private void launch(){launched=true;try{AppUpdater.install(activity);}catch(ActivityNotFoundException e){Toast.makeText(activity,"系统没有可用的安装程序",Toast.LENGTH_LONG).show();}}
}
