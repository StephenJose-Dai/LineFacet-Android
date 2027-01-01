package club.daishenghui.linefacet;
import android.content.Context;import android.database.Cursor;import android.database.sqlite.SQLiteDatabase;import android.os.*;import org.json.*;import java.io.File;import java.util.*;

/** Call and message records on this phone. While the service runs, only the engine touches the database. */
final class Records {
    interface Result<T>{void done(T value);}
    private static final Handler ui=new Handler(Looper.getMainLooper());
    private Records(){}
    static void load(Context context,String kind,Result<List<JSONObject>> result){
        Context c=context.getApplicationContext();PhoneService s=PhoneService.instance;Runnable direct=()->deliver(parse(readDirect(c,kind,-1).toString()),result);
        if(s==null||!s.engine(b->deliver(parse(b.callAttr("records",kind).toString()),result),direct))new Thread(direct,"linefacet-records").start();
    }
    static void delete(Context context,Collection<String> ids,boolean recordingOnly,Result<Integer> result){
        Context c=context.getApplicationContext();PhoneService s=PhoneService.instance;String list=new JSONArray(ids).toString();Runnable direct=()->{int n=deleteDirect(c,ids,recordingOnly);ui.post(()->result.done(n));};
        if(s==null||!s.engine(b->{int n=b.callAttr("delete",list,recordingOnly).toInt();ui.post(()->result.done(n));},direct))new Thread(direct,"linefacet-records").start();
    }
    private static void deliver(List<JSONObject> rows,Result<List<JSONObject>> result){ui.post(()->result.done(rows));}
    private static List<JSONObject> parse(String text){List<JSONObject> out=new ArrayList<>();try{JSONArray a=new JSONArray(text);for(int i=0;i<a.length();i++)out.add(a.getJSONObject(i));}catch(JSONException ignored){}return out;}
    private static SQLiteDatabase open(Context c,int mode){File f=new File(c.getFilesDir(),"history.sqlite3");return f.isFile()?SQLiteDatabase.openDatabase(f.getPath(),null,mode):null;}
    private static JSONArray readDirect(Context c,String kind,int limit){
        JSONArray a=new JSONArray();try(SQLiteDatabase db=open(c,SQLiteDatabase.OPEN_READONLY)){if(db!=null)try(Cursor r=db.rawQuery("SELECT id,data FROM records WHERE kind=? ORDER BY rowid DESC LIMIT "+limit,new String[]{kind})){while(r.moveToNext())try{a.put(new JSONObject(Vault.open("record:"+r.getString(0),r.getString(1))));}catch(java.security.GeneralSecurityException ignored){}}}catch(Exception e){AppLog.w("读取记录失败",e);}return a;
    }
    private static int deleteDirect(Context c,Collection<String> ids,boolean recordingOnly){
        int n=0;File root=Recordings.root(c);
        try(SQLiteDatabase db=open(c,SQLiteDatabase.OPEN_READWRITE)){if(db==null)return 0;try(Cursor r=db.rawQuery("PRAGMA secure_delete=ON",null)){r.moveToFirst();}for(String id:ids){String data=null;try(Cursor r=db.rawQuery("SELECT data FROM records WHERE id=?",new String[]{id})){if(r.moveToNext())data=r.getString(0);}if(data==null)continue;
            JSONObject o=new JSONObject(Vault.open("record:"+id,data));String dir=o.optString("recording");if(!dir.isEmpty()&&root.getCanonicalFile().equals(new File(dir).getCanonicalFile().getParentFile()))Recordings.delete(new File(dir));
            if(recordingOnly)db.execSQL("UPDATE records SET data=? WHERE id=?",new Object[]{Vault.seal("record:"+id,o.put("recording","").toString()),id});else db.delete("records","id=?",new String[]{id});n++;}}catch(Exception e){AppLog.w("删除记录失败",e);}return n;
    }
    /** Newest calls and messages for the time before the service has started. */
    static JSONArray newest(Context c,String kind){return readDirect(c,kind,100);}
    static boolean incoming(JSONObject o){String d=o.optString("direction");return d.contains("入")||d.equals("inbound");}
    static String peer(JSONObject o,boolean message){if(message&&!o.optString("group").isEmpty())return Groups.PREFIX+o.optString("group");return message&&incoming(o)?o.optString("source"):o.optString("target");}
    /** 2026-12-26T17:05:09+08:00 as 2026-12-26 17:05:09. */
    static String time(JSONObject o){String t=o.optString("time");return t.length()>=19?t.substring(0,19).replace('T',' '):t;}
    static boolean contains(String query,String... fields){String q=query.trim().toLowerCase(Locale.ROOT);if(q.isEmpty())return true;for(String f:fields)if(f!=null&&f.toLowerCase(Locale.ROOT).contains(q))return true;return false;}
}
