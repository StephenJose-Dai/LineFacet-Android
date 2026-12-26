package club.daishenghui.linefacet;
import android.content.*;import android.content.pm.*;import android.os.*;
import java.io.*;import java.util.*;

/** Update state shared by all screens, so a rotation or closed dialog does not interrupt a download. */
final class AppUpdater {
    static final int IDLE=0,CHECKING=1,DOWNLOADING=2,READY=3,FAILED=4;
    static volatile int state=IDLE;
    /** A found version waiting for the user's answer. */
    static volatile UpdateInfo offer;
    /** One-time text for the screen, e.g. "已是最新版本". */
    static volatile String message="";
    static volatile String error="";static volatile UpdateInfo current;static volatile UpdateDownloader downloader;static volatile File ready;
    private static volatile int job;
    private AppUpdater(){}
    private static SharedPreferences prefs(Context c){return c.getSharedPreferences("linefacet_update",Context.MODE_PRIVATE);}
    static List<String> mirrors(){List<String> a=new ArrayList<>();for(String s:BuildConfig.UPDATE_MIRRORS.split(","))if(!s.trim().isEmpty())a.add(s.trim());return a;}
    static synchronized void check(Context context,boolean manual){
        if(state==CHECKING||state==DOWNLOADING||state==READY)return;
        String repo=BuildConfig.UPDATE_REPO;if(repo.isEmpty()){if(manual)message="本机自行编译的版本未设置更新仓库，无法检查更新";return;}
        Context c=context.getApplicationContext();state=CHECKING;error="";
        thread(()->{
            try{
                UpdateInfo found=UpdateDownloader.newest(UpdateInfo.sources(UpdateInfo.latestManifest(repo),mirrors()),t->UpdateInfo.parse(t,repo),(a,b)->Integer.compare(a.code,b.code),2500,12000);
                state=IDLE;
                if(found.code>BuildConfig.VERSION_CODE)offer=found;
                else{clean(c,null);if(manual)message="已是最新版本 "+BuildConfig.VERSION_NAME;}
            }catch(Exception e){state=IDLE;if(manual)message="检查更新失败："+e.getMessage();}
        });
    }
    static synchronized void download(Context context,UpdateInfo info){
        if(state==DOWNLOADING)return;Context c=context.getApplicationContext();offer=null;current=info;ready=null;error="";
        UpdateInfo.Apk apk=info.choose(Build.SUPPORTED_ABIS);if(apk==null){fail("没有适合本机处理器的安装包");return;}
        File target=new File(ApkProvider.directory(c),apk.name);clean(c,apk.name);
        if(!target.isFile()&&!new File(target.getPath()+".part").isFile()&&target.getParentFile().getUsableSpace()<apk.size+(16L<<20)){fail("存储空间不足，需要约 "+size(apk.size));return;}
        LinkedHashSet<String> mirrors=new LinkedHashSet<>(info.mirrors);mirrors.addAll(mirrors());
        UpdateDownloader d=new UpdateDownloader(target,apk.size,apk.sha256,apk.pieceSize,apk.pieces,UpdateInfo.sources(info.url(apk),mirrors));downloader=d;state=DOWNLOADING;final int id=++job;
        thread(()->{
            String problem=null;boolean stopped=false;
            try{d.run();problem=verify(c,target,info);if(problem!=null)target.delete();}
            catch(UpdateDownloader.Cancelled e){stopped=true;}catch(Exception e){problem="下载失败："+e.getMessage();}
            synchronized(AppUpdater.class){if(id!=job)return;downloader=null;if(stopped)state=IDLE;else if(problem!=null)fail(problem);else{ready=target;state=READY;}}
        });
    }
    static synchronized void cancel(){UpdateDownloader d=downloader;job++;downloader=null;state=IDLE;if(d!=null)thread(d::cancel);}
    static void dismissError(){if(state==FAILED)state=IDLE;}
    private static void fail(String why){error=why;state=FAILED;}
    /** Checks package, version and signing certificate before the system installer is opened. The system checks the signature again. */
    @SuppressWarnings("deprecation")
    private static String verify(Context c,File f,UpdateInfo info){
        PackageManager pm=c.getPackageManager();PackageInfo next=pm.getPackageArchiveInfo(f.getPath(),PackageManager.GET_SIGNATURES);
        if(next==null)return "安装包无法识别，请重试";
        if(!c.getPackageName().equals(next.packageName)||next.versionCode!=info.code||next.versionCode<=BuildConfig.VERSION_CODE)return "安装包与发布信息不一致，已停止安装";
        try{
            Signature[] mine=pm.getPackageInfo(c.getPackageName(),PackageManager.GET_SIGNATURES).signatures,other=next.signatures;
            if(mine!=null&&other!=null&&other.length>0&&!new HashSet<>(Arrays.asList(mine)).equals(new HashSet<>(Arrays.asList(other))))return "新版本与当前应用的签名不同，无法直接覆盖。如当前是旧的调试版，请先卸载，再安装正式版";
        }catch(PackageManager.NameNotFoundException e){return "无法核对应用签名";}
        return null;
    }
    static boolean mayInstall(Context c){return Build.VERSION.SDK_INT<26||c.getPackageManager().canRequestPackageInstalls();}
    static void install(Context c)throws ActivityNotFoundException{
        File f=ready;if(f==null||!f.isFile()){state=IDLE;ready=null;return;}
        c.startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(ApkProvider.uri(c,f),ApkProvider.TYPE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_ACTIVITY_NEW_TASK));
    }
    /** Android may close the app when the install permission is granted; remember to continue on the next start. */
    static void rememberInstall(Context c){UpdateInfo i=current;if(i!=null)prefs(c).edit().putString("continue",i.text()).commit();}
    static void forgetInstall(Context c){prefs(c).edit().remove("continue").apply();}
    static boolean continueInstall(Context c){
        String text=prefs(c).getString("continue","");if(text.isEmpty())return false;forgetInstall(c);if(state!=IDLE||!mayInstall(c))return false;
        try{UpdateInfo i=UpdateInfo.parse(text,BuildConfig.UPDATE_REPO);if(i.code<=BuildConfig.VERSION_CODE)return false;download(c,i);return true;}catch(Exception e){return false;}
    }
    private static void clean(Context c,String keep){File[] all=ApkProvider.directory(c).listFiles();if(all!=null)for(File f:all)if(keep==null||!f.getName().equals(keep)&&!f.getName().equals(keep+".part"))f.delete();}
    static String size(long bytes){return bytes<1<<20?String.format(Locale.ROOT,"%.0f KB",bytes/1024.0):String.format(Locale.ROOT,"%.1f MB",bytes/1048576.0);}
    private static void thread(Runnable r){Thread t=new Thread(r,"linefacet-updater");t.setDaemon(true);t.start();}
}
