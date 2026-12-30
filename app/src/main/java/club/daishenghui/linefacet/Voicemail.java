package club.daishenghui.linefacet;
import android.content.Context;import android.content.SharedPreferences;
import org.json.*;import java.io.*;import java.net.*;

/**
 * Remote voicemail over the server's HTTP(S) API (docs: 远程留言访问). The base URL may be http:// (no certificate,
 * for a LAN or VPN) or https:// (system-trusted certificate). The token is kept encrypted; it never goes into logs.
 * All calls here are blocking and must run off the main thread.
 */
final class Voicemail {
    private Voicemail(){}
    static SharedPreferences prefs(Context c){return c.getSharedPreferences("linefacet",Context.MODE_PRIVATE);}
    /** What the user typed, empty when they left it to follow the SIP server. */
    // The connection is chosen in pieces so each can be set: scheme (http/https), host, port, and the realtime channel (ws/sse).
    static String scheme(Context c){return prefs(c).getString("vm_scheme","http");}
    static void scheme(Context c,String s){prefs(c).edit().putString("vm_scheme","https".equals(s)?"https":"http").apply();}
    static String rawHost(Context c){return prefs(c).getString("vm_host","");}
    /** The host actually used: the user's own if set, otherwise the SIP server's host (IP or domain). */
    static String host(Context c){String h=rawHost(c).trim();return h.isEmpty()?prefs(c).getString("host","").trim():h;}
    static void host(Context c,String h){prefs(c).edit().putString("vm_host",h.trim()).apply();}
    static String port(Context c){String p=prefs(c).getString("vm_port","8766").trim();return p.isEmpty()?"8766":p;}
    static void port(Context c,String p){prefs(c).edit().putString("vm_port",p.trim()).apply();}
    /** Realtime (WebSocket/SSE) port, which the server often puts on a different port than the REST API.
     *  Empty means "work it out": HTTP 端口 + 1 for WebSocket, + 2 for SSE (matching the usual server layout). */
    static String rtPortRaw(Context c){return prefs(c).getString("vm_rt_port","").trim();}
    static void rtPort(Context c,String p){prefs(c).edit().putString("vm_rt_port",p.trim()).apply();}
    static int realtimePort(Context c){int[] a=realtimeCandidates(c,realtime(c));return a.length>0?a[0]:8766;}
    /** Ports to try for the realtime channel, in order. When the user set an explicit port, just that one;
     *  otherwise the client probes a few likely ports automatically (servers often put WebSocket/SSE on a
     *  different port than the REST API) so nothing is hardwired: WS tries HTTP+1, +2, same; SSE +2, +1, same. */
    static int[] realtimeCandidates(Context c,String channel){
        String raw=rtPortRaw(c);
        if(!raw.isEmpty()){try{int p=Integer.parseInt(raw);if(p>=1&&p<=65535)return new int[]{p};}catch(NumberFormatException ignore){}}
        int base;try{base=Integer.parseInt(port(c));}catch(NumberFormatException e){base=8766;}
        boolean sse="sse".equals(channel);
        java.util.LinkedHashSet<Integer> set=new java.util.LinkedHashSet<>();
        for(int off:new int[]{sse?2:1,sse?1:2,0}){int p=base+off;if(p>=1&&p<=65535)set.add(p);}
        int[] out=new int[set.size()];int i=0;for(int p:set)out[i++]=p;return out;
    }
    /** Realtime channel: "ws" (WebSocket) or "sse". */
    static String realtime(Context c){return "sse".equals(prefs(c).getString("vm_realtime","ws"))?"sse":"ws";}
    static void realtime(Context c,String r){prefs(c).edit().putString("vm_realtime","sse".equals(r)?"sse":"ws").apply();}
    /** REST base, e.g. http://192.168.1.10:8766 — empty when there is no host yet. */
    static String base(Context c){String h=host(c);return h.isEmpty()?"":scheme(c)+"://"+h+":"+port(c);}
    /** Realtime REST base (for SSE), on the realtime port. */
    static String realtimeBase(Context c){String h=host(c);return h.isEmpty()?"":scheme(c)+"://"+h+":"+realtimePort(c);}
    /** WebSocket base, ws:// for http and wss:// for https, on the realtime port. */
    static String wsBase(Context c){String h=host(c);return h.isEmpty()?"":(scheme(c).equals("https")?"wss":"ws")+"://"+h+":"+realtimePort(c);}
    static String token(Context c){String s=prefs(c).getString("vm_token","");if(s.isEmpty())return "";try{return Vault.open("vm_token",s);}catch(Exception e){return "";}}
    static void token(Context c,String t){try{prefs(c).edit().putString("vm_token",t.isEmpty()?"":Vault.seal("vm_token",t)).apply();}catch(Exception e){AppLog.w("留言令牌保存失败",e);}}
    static boolean configured(Context c){return !host(c).isEmpty()&&!token(c).isEmpty();}

    /** An HTTP error carrying the server's `error` code (see the doc's error table) for precise handling. */
    static final class Fail extends IOException {
        final int code;final String error;
        Fail(int code,String error){super("HTTP "+code+(error.isEmpty()?"":" "+error));this.code=code;this.error=error;}
        /** A short message to show the user. */
        String tip(){
            switch(error){case "unauthorized":return "令牌无效或已过期，请向管理员重新获取";case "forbidden":return "令牌没有这个权限";
                case "source_ip_denied":return "你的网络地址不被允许，请联系管理员";case "audio_busy":return "这条留言正在使用，请稍后";
                case "audio_unavailable":return "录音缺失或损坏";case "not_found":return "留言不存在";}
            if(code==401)return "令牌无效或已过期，请向管理员重新获取";if(code==429)return "操作太频繁，请稍后再试";
            if(code>=500)return "服务器出错，请稍后再试";return "连接失败（"+code+"）";
        }
    }

    private static HttpURLConnection open(Context c,String method,String path)throws IOException {
        if(!configured(c))throw new IOException("未设置留言服务器或令牌");
        HttpURLConnection h=(HttpURLConnection)new URL(base(c)+path).openConnection();
        h.setConnectTimeout(8000);h.setReadTimeout(30000);h.setRequestMethod(method);h.setRequestProperty("Authorization","Bearer "+token(c));h.setRequestProperty("Accept","application/json");
        return h;
    }
    private static String readAll(InputStream in,long limit)throws IOException {
        if(in==null)return "";ByteArrayOutputStream b=new ByteArrayOutputStream();byte[] a=new byte[8192];int n;while((n=in.read(a))!=-1){b.write(a,0,n);if(b.size()>limit)throw new IOException("返回内容过大");}return b.toString("UTF-8");
    }
    private static JSONObject result(HttpURLConnection h)throws IOException {
        try{
            int code=h.getResponseCode();String body=readAll(code<400?h.getInputStream():h.getErrorStream(),1<<20);
            if(code>=400){String err="";try{err=new JSONObject(body).optString("error");}catch(JSONException ignored){}throw new Fail(code,err);}
            try{return body.isEmpty()?new JSONObject():new JSONObject(body);}catch(JSONException e){throw new IOException("返回格式错误");}
        }finally{h.disconnect();}
    }

    static JSONObject profile(Context c)throws IOException {return result(open(c,"GET","/v1/voicemail/profile"));}
    static JSONObject list(Context c,String cursor)throws IOException {
        String q="/v1/voicemail/messages?limit=50"+(cursor==null||cursor.isEmpty()?"":"&cursor="+URLEncoder.encode(cursor,"UTF-8"));return result(open(c,"GET",q));
    }
    /** POST is used instead of PATCH, which the doc allows and which some Android stacks mishandle. */
    static void markRead(Context c,String id,boolean heard)throws IOException {
        HttpURLConnection h=open(c,"POST","/v1/voicemail/messages/"+id+"/read");h.setDoOutput(true);h.setRequestProperty("Content-Type","application/json");
        h.getOutputStream().write(("{\"heard\":"+heard+"}").getBytes("UTF-8"));result(h);
    }
    static void delete(Context c,String id)throws IOException {result(open(c,"DELETE","/v1/voicemail/messages/"+id));}

    /** Downloads the whole recording to a private cache file first (as the doc requires), then returns it. */
    static File download(Context c,String id)throws IOException {
        File dir=new File(c.getCacheDir(),"voicemail");dir.mkdirs();File f=new File(dir,id+".wav");if(f.isFile()&&f.length()>44)return f;
        HttpURLConnection h=open(c,"GET","/v1/voicemail/messages/"+id+"/audio");h.setRequestProperty("Accept","audio/wav");
        try{
            int code=h.getResponseCode();if(code>=400){String err="";try{err=new JSONObject(readAll(h.getErrorStream(),1<<16)).optString("error");}catch(Exception ignored){}throw new Fail(code,err);}
            File part=new File(dir,id+".part");
            try(InputStream in=h.getInputStream();OutputStream out=new FileOutputStream(part)){byte[] a=new byte[8192];int n;long total=0;while((n=in.read(a))!=-1){out.write(a,0,n);total+=n;if(total>30L*1024*1024)throw new IOException("录音过大");}}
            if(f.exists())f.delete();if(!part.renameTo(f)){part.delete();throw new IOException("保存失败");}return f;
        }finally{h.disconnect();}
    }
    static void forget(Context c,String id){File f=new File(new File(c.getCacheDir(),"voicemail"),id+".wav");if(f.exists())f.delete();}
    static void forgetAll(Context c){File dir=new File(c.getCacheDir(),"voicemail");File[] fs=dir.listFiles();if(fs!=null)for(File f:fs)f.delete();}
}
