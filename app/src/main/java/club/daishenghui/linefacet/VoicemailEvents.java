package club.daishenghui.linefacet;
import android.content.Context;import android.os.*;import android.util.Base64;
import org.json.*;import java.io.*;import java.net.*;import java.util.Random;

/**
 * Live voicemail updates. The channel is the user's choice (docs 5): WebSocket (recommended) or SSE. Both deliver the
 * same events (only ids). Reconnects with growing backoff; the caller reloads the list on connect. Receive only;
 * marking and deleting go through the REST interface.
 */
final class VoicemailEvents {
    interface Sink {void created(String id);void changed(String id);void deleted(String id);void reload();void connected(boolean on);void unauthorized();}
    private final Context c;private final Sink sink;private final Handler ui=new Handler(Looper.getMainLooper());
    private volatile boolean running;private Thread thread;private volatile String cursor;
    /** Set once a candidate port has upgraded/connected; established distinguishes a connect failure (probe the
     *  next port) from a drop after a good connection (just reconnect). chosenPort is reused once one works. */
    private volatile boolean established;private int chosenPort=-1;
    VoicemailEvents(Context c,Sink sink){this.c=c.getApplicationContext();this.sink=sink;}
    void start(){if(running||!Voicemail.configured(c))return;running=true;thread=new Thread(this::loop,"linefacet-voicemail-events");thread.setDaemon(true);thread.start();}
    void stop(){running=false;Thread t=thread;if(t!=null)t.interrupt();thread=null;}

    private void loop(){
        int delay=1000;
        while(running){
            try{boolean ok="ws".equals(Voicemail.realtime(c))?websocket():sse();if(!ok)return;delay=1000;}
            catch(Unauthorized u){post(sink::unauthorized);return;}
            catch(Busy b){delay=60000;}// too many live connections server-wide: back off and lean on refresh-on-open
            catch(Exception e){if(running)AppLog.w("留言实时连接中断："+e.getClass().getSimpleName());}
            finally{post(()->sink.connected(false));}
            if(!running)break;
            try{Thread.sleep(delay+(long)(Math.random()*500));}catch(InterruptedException e){break;}
            delay=Math.min(delay*2,60000);
        }
    }
    private static final class Unauthorized extends IOException {}
    private static final class Busy extends IOException {}
    private void post(Runnable r){ui.post(r);}

    /** Try each candidate port until one connects; on a post-connect drop just return (reconnect reuses it). */
    private boolean probe(String channel,Connector conn)throws IOException {
        int[] cands=chosenPort>0?new int[]{chosenPort}:Voicemail.realtimeCandidates(c,channel);
        IOException last=null;
        for(int port:cands){
            established=false;
            try{return conn.run(port);}
            catch(Unauthorized|Busy e){throw e;}
            catch(IOException e){if(established)throw e;last=e;if(chosenPort>0)chosenPort=-1;if(!running)break;}
        }
        if(last!=null)throw last;return true;
    }
    private interface Connector {boolean run(int port)throws IOException;}

    // --- SSE (docs 5.3) ---
    private boolean sse()throws IOException {return probe("sse",this::sseOn);}
    private boolean sseOn(int port)throws IOException {
        HttpURLConnection h=(HttpURLConnection)new URL(Voicemail.scheme(c)+"://"+Voicemail.host(c)+":"+port+"/v1/voicemail/events").openConnection();
        h.setConnectTimeout(8000);h.setReadTimeout(0);h.setRequestProperty("Authorization","Bearer "+Voicemail.token(c));h.setRequestProperty("Accept","text/event-stream");
        if(cursor!=null)h.setRequestProperty("Last-Event-ID",cursor);
        try{
            int code=h.getResponseCode();
            if(code==401||code==403)throw new Unauthorized();
            if(code==429)throw new Busy();
            if(code>=400)throw new IOException("HTTP "+code);
            established=true;chosenPort=port;
            post(()->sink.connected(true));
            BufferedReader r=new BufferedReader(new InputStreamReader(h.getInputStream(),"UTF-8"));
            String line,event=null;StringBuilder data=new StringBuilder();
            while(running&&(line=r.readLine())!=null){
                if(line.isEmpty()){if(event!=null)sseEvent(event,data.toString());event=null;data.setLength(0);continue;}
                if(line.charAt(0)==':')continue;
                int i=line.indexOf(':');String f=i<0?line:line.substring(0,i),v=i<0?"":line.substring(i+1).trim();
                if(f.equals("event"))event=v;else if(f.equals("data"))data.append(v);else if(f.equals("id"))cursor=v;
            }
        }finally{h.disconnect();}
        return true;
    }
    private void sseEvent(String event,String data){
        String id=id(data);
        switch(event){
            case "ready":if(refresh(data))post(sink::reload);break;
            case "voicemail_created":post(()->sink.created(id));break;
            case "voicemail_state_changed":post(()->sink.changed(id));break;
            case "voicemail_deleted":post(()->sink.deleted(id));break;
            default:break;
        }
    }

    // --- WebSocket (docs 5.1), a compact client so no extra library is needed ---
    private boolean websocket()throws IOException {return probe("ws",this::websocketOn);}
    private boolean websocketOn(int port)throws IOException {
        String host=Voicemail.host(c);boolean tls=Voicemail.scheme(c).equals("https");
        Socket sock=tls?((javax.net.ssl.SSLSocketFactory)javax.net.ssl.SSLSocketFactory.getDefault()).createSocket(host,port):new Socket(host,port);
        try{
            sock.setSoTimeout(0);OutputStream out=sock.getOutputStream();InputStream in=new BufferedInputStream(sock.getInputStream());
            byte[] rnd=new byte[16];new Random().nextBytes(rnd);String key=Base64.encodeToString(rnd,Base64.NO_WRAP);
            String path="/v1/voicemail/ws"+(cursor!=null?"?after="+URLEncoder.encode(cursor,"UTF-8"):"");
            out.write(("GET "+path+" HTTP/1.1\r\nHost: "+host+":"+port+"\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Key: "+key+"\r\nSec-WebSocket-Protocol: linefacet.voicemail.v1\r\nAuthorization: Bearer "+Voicemail.token(c)+"\r\n\r\n").getBytes("UTF-8"));out.flush();
            String status=readLine(in);boolean unauth=status!=null&&status.contains(" 401");
            String l;while((l=readLine(in))!=null&&!l.isEmpty()){}// skip the rest of the handshake response
            if(unauth)throw new Unauthorized();
            if(status==null||!status.contains(" 101"))throw new IOException("握手失败："+status);
            established=true;chosenPort=port;
            post(()->sink.connected(true));
            while(running){
                int b0=in.read();if(b0<0)break;int opcode=b0&0x0f;int b1=in.read();if(b1<0)break;boolean masked=(b1&0x80)!=0;long len=b1&0x7f;
                if(len==126)len=((long)(in.read()&255)<<8)|(in.read()&255);else if(len==127){len=0;for(int i=0;i<8;i++)len=(len<<8)|(in.read()&255);}
                byte[] mask=new byte[4];if(masked)for(int i=0;i<4;i++)mask[i]=(byte)in.read();
                if(len>65536){sock.close();throw new IOException("帧过大");}
                byte[] payload=new byte[(int)len];int read=0;while(read<payload.length){int n=in.read(payload,read,payload.length-read);if(n<0)break;read+=n;}
                if(masked)for(int i=0;i<payload.length;i++)payload[i]^=mask[i&3];
                if(opcode==0x8){int code=payload.length>=2?((payload[0]&255)<<8)|(payload[1]&255):0;if(code==1008)throw new Unauthorized();if(code==1013)post(sink::reload);break;}
                else if(opcode==0x9)writeFrame(out,0xA,payload);// ping -> pong
                else if(opcode==0x1)wsText(new String(payload,0,payload.length,"UTF-8"));
            }
        }finally{try{sock.close();}catch(IOException ignored){}}
        return true;
    }
    /** A masked client frame; the server requires masking for client->server frames. */
    private void writeFrame(OutputStream out,int opcode,byte[] payload)throws IOException {
        synchronized(out){
            out.write(0x80|opcode);int n=payload.length;byte[] mask=new byte[4];new Random().nextBytes(mask);
            if(n<126)out.write(0x80|n);else{out.write(0x80|126);out.write((n>>8)&255);out.write(n&255);}
            out.write(mask);byte[] b=payload.clone();for(int i=0;i<b.length;i++)b[i]^=mask[i&3];out.write(b);out.flush();
        }
    }
    private void wsText(String text){
        String type="",event="",data="";try{JSONObject m=new JSONObject(text);type=m.optString("type");event=m.optString("event");String cur=m.optString("cursor");if(!cur.isEmpty())cursor=cur;data=m.optString("data");JSONObject dj=m.optJSONObject("data");if(dj!=null)data=dj.toString();}catch(JSONException e){return;}
        if(type.equals("ready")){post(sink::reload);return;}
        if(type.equals("reset")){cursor=null;post(sink::reload);return;}
        if(!type.equals("event"))return;
        String id=id(data);
        switch(event){
            case "voicemail.created":post(()->sink.created(id));break;
            case "voicemail.state_changed":post(()->sink.changed(id));break;
            case "voicemail.deleted":post(()->sink.deleted(id));break;
            default:break;
        }
    }
    private static String id(String data){try{return new JSONObject(data).optString("message_id");}catch(JSONException e){return "";}}
    private static boolean refresh(String data){try{return new JSONObject(data).optBoolean("refresh",true);}catch(JSONException e){return true;}}
    private static String readLine(InputStream in)throws IOException {
        ByteArrayOutputStream b=new ByteArrayOutputStream();int ch;while((ch=in.read())!=-1){if(ch=='\n')break;if(ch!='\r')b.write(ch);}
        return b.size()==0&&ch==-1?null:b.toString("UTF-8");
    }
}
