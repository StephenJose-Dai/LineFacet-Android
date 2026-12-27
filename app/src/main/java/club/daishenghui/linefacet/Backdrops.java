package club.daishenghui.linefacet;
import android.content.*;import org.json.*;import java.io.*;import java.net.*;import java.util.*;

/** Keeps a few Bing photos ready, so each call can show a different one at once, even without a network. */
final class Backdrops {
    static final String MIXED="mixed",STILL="still",MOVING="moving",NONE="none";
    private static final String[] HOSTS={"https://www.bing.com","https://cn.bing.com"},MARKETS={"zh-CN","en-US","ja-JP","de-DE"};
    private static final int READY=4,KEEP=8;private static final long LIST_AGE=6*3600_000L;
    static final class Choice {final List<File> files=new ArrayList<>();boolean moving;String credit="";}
    private static volatile boolean working;private static volatile long retryAt;
    private Backdrops(){}
    private static SharedPreferences prefs(Context c){return c.getSharedPreferences("linefacet_backdrops",Context.MODE_PRIVATE);}
    static String mode(Context c){return c.getSharedPreferences("linefacet",Context.MODE_PRIVATE).getString("call_backdrop",MIXED);}
    private static File directory(Context c){File d=new File(c.getCacheDir(),"backdrops");d.mkdirs();return d;}
    private static List<String> strings(Context c,String key){List<String> out=new ArrayList<>();try{JSONArray a=new JSONArray(prefs(c).getString(key,"[]"));for(int i=0;i<a.length();i++)out.add(a.getString(i));}catch(JSONException ignored){}return out;}
    private static JSONObject photos(Context c){try{return new JSONObject(prefs(c).getString("photos","{}"));}catch(JSONException e){return new JSONObject();}}
    private static List<String> cached(Context c){List<String> out=new ArrayList<>();String[] n=directory(c).list();if(n!=null)for(String s:n)if(s.endsWith(".jpg"))out.add(s.substring(0,s.length()-4));return out;}
    private static File file(Context c,String key){return new File(directory(c),key+".jpg");}
    /** The backdrop for a new call; null while nothing has been downloaded yet. */
    static synchronized Choice next(Context c){
        String mode=mode(c);if(NONE.equals(mode))return null;List<String> have=cached(c),shown=strings(c,"shown");String key=BingPhotos.pick(have,shown,new Random());if(key==null)return null;
        boolean was=prefs(c).getBoolean("moving",false);Choice out=new Choice();out.moving=MOVING.equals(mode)||MIXED.equals(mode)&&!was;out.files.add(file(c,key));JSONObject p=photos(c).optJSONObject(key);if(p!=null)out.credit=p.optString("credit");
        // A moving backdrop also fades to photos that were already shown, so unseen ones stay new for later calls.
        if(out.moving)for(int i=shown.size()-1;i>=0&&out.files.size()<3;i--){String s=shown.get(i);if(!s.equals(key)&&have.contains(s))out.files.add(file(c,s));}
        shown.remove(key);shown.add(key);while(shown.size()>60)shown.remove(0);prefs(c).edit().putString("shown",new JSONArray(shown).toString()).putBoolean("moving",out.moving).apply();return out;
    }
    /** Downloads what is missing in the background. Cheap to call often. */
    static void prepare(Context context){
        Context c=context.getApplicationContext();if(working||System.currentTimeMillis()<retryAt||NONE.equals(mode(c)))return;working=true;
        Thread t=new Thread(()->{boolean ok=false;try{ok=fill(c);}catch(Exception e){AppLog.w("通话背景更新失败："+e);}finally{if(!ok)retryAt=System.currentTimeMillis()+60_000;working=false;}},"linefacet-backdrop");t.setDaemon(true);t.setPriority(Thread.MIN_PRIORITY);t.start();
    }
    private static boolean fill(Context c)throws Exception{
        long now=System.currentTimeMillis();if(now-prefs(c).getLong("listed",0)>LIST_AGE||photos(c).length()==0)refreshList(c,now);
        JSONObject photos=photos(c);List<String> shown=strings(c,"shown"),have=cached(c),recent=shown.subList(Math.max(0,shown.size()-20),shown.size());int ready=0;for(String s:have)if(!shown.contains(s))ready++;
        List<String> wanted=new ArrayList<>();for(Iterator<String> i=photos.keys();i.hasNext();){String s=i.next();if(!have.contains(s)&&!recent.contains(s))wanted.add(s);}Random random=new Random();
        boolean tablet=c.getResources().getConfiguration().smallestScreenWidthDp>=600;int failures=0;
        while(ready<READY&&!wanted.isEmpty()&&failures<3){
            String key=BingPhotos.pick(wanted,shown,random);wanted.remove(key);
            try{File part=new File(directory(c),key+".part");byte[] b=get(BingPhotos.url(HOSTS[0],photos.getJSONObject(key).getString("base"),tablet?1920:1080,tablet?1200:1920),12<<20);
                android.graphics.BitmapFactory.Options o=new android.graphics.BitmapFactory.Options();o.inJustDecodeBounds=true;android.graphics.BitmapFactory.decodeByteArray(b,0,b.length,o);if(o.outWidth<600||o.outHeight<600)throw new IOException("图片无效");
                try(FileOutputStream f=new FileOutputStream(part)){f.write(b);}if(!part.renameTo(file(c,key)))throw new IOException("无法保存图片");have.add(key);ready++;if(shown.contains(key))forget(c,key);
            }catch(IOException|JSONException e){failures++;}
        }
        // Photos shown longest ago go first; unseen ones are always kept.
        List<String> old=new ArrayList<>();for(String s:strings(c,"shown"))if(have.contains(s))old.add(s);for(int extra=have.size()-KEEP;extra>0&&old.size()>2;extra--)file(c,old.remove(0)).delete();
        return failures==0;
    }
    /** Every photo has had its turn: this one counts as new again. */
    private static synchronized void forget(Context c,String key){List<String> s=strings(c,"shown");s.remove(key);prefs(c).edit().putString("shown",new JSONArray(s).toString()).apply();}
    private static void refreshList(Context c,long now)throws Exception{
        JSONObject out=new JSONObject();IOException last=null;
        for(String market:MARKETS)for(int skip:new int[]{0,8})for(String host:HOSTS)try{
            JSONArray a=new JSONObject(new String(get(BingPhotos.list(host,market,skip),1<<20),"UTF-8")).getJSONArray("images");
            for(int i=0;i<a.length();i++){JSONObject o=a.getJSONObject(i);String base=o.optString("urlbase"),key=BingPhotos.key(base);if(key!=null&&!out.has(key))out.put(key,new JSONObject().put("base",base).put("credit",o.optString("copyright")));}break;
        }catch(IOException e){last=e;}catch(JSONException e){last=new IOException(e);}
        if(out.length()==0)throw last==null?new IOException("没有可用图片"):last;prefs(c).edit().putString("photos",out.toString()).putLong("listed",now).apply();
    }
    static byte[] get(String url,int limit)throws IOException{
        HttpURLConnection h=(HttpURLConnection)new URL(url).openConnection();h.setConnectTimeout(8000);h.setReadTimeout(12000);h.setRequestProperty("User-Agent","Mozilla/5.0 (Linux; Android) LineFacet");
        try{if(h.getResponseCode()!=200)throw new IOException("HTTP "+h.getResponseCode());ByteArrayOutputStream b=new ByteArrayOutputStream();byte[] a=new byte[16384];int n;InputStream in=h.getInputStream();while((n=in.read(a))!=-1){b.write(a,0,n);if(b.size()>limit)throw new IOException("文件过大");}return b.toByteArray();}finally{h.disconnect();}
    }
}
