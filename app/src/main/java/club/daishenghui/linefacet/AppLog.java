package club.daishenghui.linefacet;
import android.content.*;import android.os.Build;import java.io.*;import java.nio.charset.StandardCharsets;import java.text.SimpleDateFormat;import java.util.*;import java.util.concurrent.*;

/** Running log. Encrypted on disk and limited in size and age, so it cannot fill the phone. */
public final class AppLog {
    static final String[] LEVELS={"ERROR","WARN","INFO","DEBUG"};private static final int ERROR=0,WARN=1,INFO=2,DEBUG=3;
    /** At most FILES files of about LIMIT bytes, none older than DAYS. */
    static final int LIMIT=256<<10,FILES=4,DAYS=7,SHOWN=200;private static final int LINE=2000,WAITING=64<<10;
    private static final ScheduledExecutorService disk=Executors.newSingleThreadScheduledExecutor(r->{Thread t=new Thread(r,"linefacet-log");t.setDaemon(true);t.setPriority(Thread.MIN_PRIORITY);return t;});
    private static final ArrayDeque<String> recent=new ArrayDeque<>();private static final StringBuilder waiting=new StringBuilder();private static Context app;private static volatile int level=INFO;private static boolean planned;private static String last="";private static int repeats;
    /** Raised with every change, so that a page knows when to show the log again. */
    static volatile int version;
    private AppLog(){}
    static synchronized void use(Context c){
        if(app!=null)return;app=c.getApplicationContext();level=Math.max(ERROR,Math.min(DEBUG,prefs().getInt("log_level",INFO)));Thread.UncaughtExceptionHandler old=Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t,e)->{try{e("程序异常退出（"+t.getName()+"）",e);save();}catch(Throwable ignored){}if(old!=null)old.uncaughtException(t,e);});
        disk.execute(AppLog::tidy);i("启动 LineFacet "+BuildConfig.VERSION_NAME+"，Android "+Build.VERSION.RELEASE+"，"+Build.BRAND+" "+Build.MODEL);
    }
    private static SharedPreferences prefs(){return app.getSharedPreferences("linefacet",Context.MODE_PRIVATE);}
    static int level(){return level;}
    static void level(int l){i("日志等级 "+LEVELS[level]+" → "+LEVELS[l]);level=l;prefs().edit().putInt("log_level",l).apply();}
    static void e(String s,Throwable t){add(ERROR,s,t);}
    static void w(String s,Throwable t){add(WARN,s,t);}
    static void w(String s){add(WARN,s,null);}
    static void i(String s){add(INFO,s,null);}
    static void d(String s){if(level>=DEBUG)add(DEBUG,s,null);}
    /** Called by the Python engine. */
    public static void engine(String level,String s){add(Math.max(ERROR,Arrays.asList(LEVELS).indexOf(level.toUpperCase(Locale.ROOT))),s,null);}
    private static void add(int l,String s,Throwable t){
        if(l>level)return;if(t!=null){StringWriter w=new StringWriter();t.printStackTrace(new PrintWriter(w));s+="\n"+w;}s=s.trim();if(s.length()>LINE)s=s.substring(0,LINE)+"…";
        synchronized(AppLog.class){
            // A server that cannot be reached would otherwise repeat the same line all night.
            if((l+s).equals(last)){repeats++;return;}settle();last=l+s;put(l,s);
            if(app!=null&&!planned){planned=true;try{disk.schedule(AppLog::save,l<=WARN?0:3,TimeUnit.SECONDS);}catch(RejectedExecutionException ignored){}}
        }
    }
    private static void settle(){if(repeats>0){put(INFO,"上一条重复 "+repeats+" 次");repeats=0;}}
    private static void put(int l,String s){
        String line=new SimpleDateFormat("MM-dd HH:mm:ss.SSS",Locale.ROOT).format(new Date())+" "+LEVELS[l]+" "+s;recent.add(line);if(recent.size()>SHOWN)recent.remove();waiting.append(line).append('\n');if(waiting.length()>WAITING)waiting.delete(0,waiting.length()-WAITING);version++;
    }
    static synchronized List<String> recent(){return new ArrayList<>(recent);}
    private static File folder(){File f=new File(app.getFilesDir(),"logs");f.mkdirs();return f;}
    private static File file(int age){return new File(folder(),age+".log");}
    static long size(){return app==null?0:Recordings.size(folder());}
    /** One encrypted line for each time it is saved. Without the key nothing is written. */
    private static void save(){
        String text;synchronized(AppLog.class){planned=false;text=waiting.toString();waiting.setLength(0);}if(text.isEmpty())return;
        synchronized(disk){try{
            String line=Vault.seal("log",text);File now=file(0);if(now.length()+line.length()>LIMIT)tidyBefore();try(FileOutputStream out=new FileOutputStream(now,true)){out.write((line+"\n").getBytes(StandardCharsets.US_ASCII));}
        }catch(Exception e){android.util.Log.w("LineFacet","日志无法保存："+e.getClass().getSimpleName());}}
    }
    private static void tidyBefore(){tidy();file(FILES-1).delete();for(int i=FILES-2;i>=0;i--)file(i).renameTo(file(i+1));}
    private static void tidy(){synchronized(disk){long old=System.currentTimeMillis()-DAYS*86_400_000L;for(int i=0;i<FILES;i++)if(file(i).lastModified()<old)file(i).delete();}}
    static void clear(){synchronized(AppLog.class){recent.clear();waiting.setLength(0);last="";repeats=0;version++;}synchronized(disk){for(int i=0;i<FILES;i++)file(i).delete();}}
    static void flush(){synchronized(AppLog.class){settle();}save();}
    /** Everything kept, readable only with the developer's private key. */
    static byte[] export()throws Exception{
        flush();StringBuilder out=new StringBuilder("LineFacet "+BuildConfig.VERSION_NAME+" · Android "+Build.VERSION.RELEASE+" (API "+Build.VERSION.SDK_INT+") · "+Build.BRAND+" "+Build.MODEL+" · "+LEVELS[level]+"\n");
        synchronized(disk){for(int i=FILES-1;i>=0;i--)if(file(i).isFile())for(String line:new String(Vault.read(file(i)),StandardCharsets.US_ASCII).split("\n"))try{out.append(Vault.open("log",line));}catch(Exception e){out.append("（一段日志无法解密）\n");}}
        String pem;try(InputStream in=app.getResources().openRawResource(R.raw.log_public_key)){pem=new String(NlCrypt.all(in,1<<16),StandardCharsets.US_ASCII);}return LogCipher.seal(pem,out.toString().getBytes(StandardCharsets.UTF_8));
    }
}
