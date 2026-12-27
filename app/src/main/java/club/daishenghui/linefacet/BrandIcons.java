package club.daishenghui.linefacet;
import android.content.*;import android.graphics.*;import org.json.*;import java.io.*;import java.net.*;import java.util.*;import java.util.concurrent.*;

/** Logos of institutions: the icon of their official app, asked from Apple's public lookup service once and then kept on the phone. */
final class BrandIcons {
    private static final int SIZE=192;private static final long MAX_AGE=90L*24*3600_000,RETRY=10*60_000L;
    private static final ExecutorService worker=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"linefacet-brand");t.setDaemon(true);t.setPriority(Thread.MIN_PRIORITY);return t;});
    private static final Map<Long,Bitmap> loaded=new ConcurrentHashMap<>();private static final Map<Long,Long> asked=new ConcurrentHashMap<>();
    /** Goes up when a logo has arrived, so that lists on the screen can be drawn again. */
    static volatile int version;
    private BrandIcons(){}
    static boolean enabled(Context c){return c.getSharedPreferences("linefacet",Context.MODE_PRIVATE).getBoolean("brand_icons",true);}
    private static File file(Context c,long app){File d=new File(c.getFilesDir(),"brands");d.mkdirs();return new File(d,app+".png");}
    /** Null until the logo has been downloaded; starts the download when needed. */
    static Bitmap get(Context context,Brands.Brand b){
        if(b.app==0||!enabled(context)||!TermsActivity.accepted(context))return null;Bitmap have=loaded.get(b.app);if(have!=null)return have;
        Context c=context.getApplicationContext();File f=file(c,b.app);if(f.isFile())have=BitmapFactory.decodeFile(f.getPath());if(have!=null)loaded.put(b.app,have);
        if(have==null||System.currentTimeMillis()-f.lastModified()>MAX_AGE)fetch(c,b.app);return have;
    }
    private static void fetch(Context c,long app){
        long now=System.currentTimeMillis();Long last=asked.get(app);if(last!=null&&now-last<RETRY)return;asked.put(app,now);
        worker.execute(()->{try{
            JSONArray found=new JSONObject(new String(Backdrops.get("https://itunes.apple.com/lookup?id="+app+"&country=cn",1<<20),"UTF-8")).getJSONArray("results");
            if(found.length()==0||found.getJSONObject(0).optLong("trackId")!=app)throw new IOException("没有找到图标");URL icon=new URL(found.getJSONObject(0).getString("artworkUrl512"));
            if(!icon.getProtocol().equals("https")||!icon.getHost().endsWith(".mzstatic.com"))throw new IOException("图标地址无效");
            byte[] b=Backdrops.get(icon.toString(),4<<20);Bitmap full=BitmapFactory.decodeByteArray(b,0,b.length);if(full==null||full.getWidth()<SIZE/2)throw new IOException("图标无效");
            Bitmap small=Bitmap.createScaledBitmap(full,SIZE,SIZE,true);File f=file(c,app),part=new File(f.getPath()+".part");try(FileOutputStream out=new FileOutputStream(part)){small.compress(Bitmap.CompressFormat.PNG,100,out);}
            if(!part.renameTo(f))throw new IOException("无法保存图标");loaded.put(app,small);version++;
        }catch(Exception e){AppLog.w("机构标志下载失败："+e);}});
    }
}
