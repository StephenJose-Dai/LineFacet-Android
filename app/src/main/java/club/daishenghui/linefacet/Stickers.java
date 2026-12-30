package club.daishenghui.linefacet;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;

/**
 * Favorited images that can be re-sent as stickers. Each sticker keeps the server file info
 * (id/name/kind/mime/size) in private preferences and a copy of the original bytes under
 * filesDir/stickers/&lt;id&gt;, so it can be re-uploaded if the server copy is ever purged.
 * Only images are favorited, per the server spec (收藏對方發送的圖片).
 */
final class Stickers {
    private static final String FILE="linefacet_stickers",KEY="list";
    private static final int MAX=60;
    private Stickers(){}

    private static SharedPreferences sp(Context c){return c.getSharedPreferences(FILE,Context.MODE_PRIVATE);}
    private static File dir(Context c){File d=new File(c.getFilesDir(),"stickers");d.mkdirs();return d;}
    static File bytesFile(Context c,String id){return new File(dir(c),id);}

    static JSONArray list(Context c){
        try{return new JSONArray(sp(c).getString(KEY,"[]"));}catch(Exception e){return new JSONArray();}
    }
    static boolean has(Context c,String id){
        JSONArray a=list(c);for(int i=0;i<a.length();i++)if(id.equals(a.optJSONObject(i).optString("id")))return true;return false;
    }
    /** Save an image favorite with its original bytes. Newest first; bounded to MAX. */
    static void add(Context c,JSONObject info,byte[] original) throws Exception {
        String id=info.optString("id");if(!id.matches("[0-9a-f]{32}"))throw new Exception("文件标识无效");
        try(OutputStream os=new FileOutputStream(bytesFile(c,id))){os.write(original);}
        JSONObject meta=new JSONObject();
        for(String k:new String[]{"id","name","kind","mime","size","width","height"})if(info.has(k))meta.put(k,info.opt(k));
        if(meta.optString("kind").isEmpty())meta.put("kind","image");
        JSONArray a=list(c),out=new JSONArray();out.put(meta);
        for(int i=0;i<a.length()&&out.length()<MAX;i++){JSONObject o=a.optJSONObject(i);if(o!=null&&!id.equals(o.optString("id")))out.put(o);}
        sp(c).edit().putString(KEY,out.toString()).apply();
    }
    static void remove(Context c,String id){
        JSONArray a=list(c),out=new JSONArray();
        for(int i=0;i<a.length();i++){JSONObject o=a.optJSONObject(i);if(o!=null&&!id.equals(o.optString("id")))out.put(o);}
        sp(c).edit().putString(KEY,out.toString()).apply();bytesFile(c,id).delete();
    }
}
