package club.daishenghui.linefacet;
import android.content.Context;import android.media.*;import org.json.JSONObject;import java.io.*;import java.util.concurrent.*;

/** Files of one recorded call: the complete recording plus one file per side, in any supported format, all encrypted. The names on disk are the same for every call; name() makes the readable one. */
final class Recordings {
    static final String ALL="call",MINE="uplink",THEIRS="downlink";private static final String PCM=".nlrec",OTHER=".nlmeta";private static final ExecutorService worker=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"linefacet-convert");t.setPriority(Thread.MIN_PRIORITY);return t;});
    private Recordings(){}
    static boolean finished(JSONObject call){return !call.optString("end").isEmpty();}
    static File root(Context c){return new File(c.getFilesDir(),"recordings");}
    /** call.wav for call.wav.nlrec; other names, from older versions, unchanged. */
    private static String plain(File f){String n=f.getName();return n.endsWith(PCM)?n.substring(0,n.length()-PCM.length()):n.endsWith(OTHER)?n.substring(0,n.length()-OTHER.length()):n;}
    private static String part(File f){String n=plain(f);int dot=n.lastIndexOf('.');String base=dot<0?n:n.substring(0,dot);return base.endsWith("-我方")||base.equals(MINE)?MINE:base.endsWith("-对方")||base.equals(THEIRS)?THEIRS:ALL;}
    static String extension(File f){String n=plain(f);return n.substring(n.lastIndexOf('.')+1);}
    /** Null when there is no such file. */
    static File find(JSONObject call,String part){
        String dir=call.optString("recording");File[] all=dir.isEmpty()||!finished(call)?null:new File(dir).listFiles();if(all==null)return null;
        for(File f:all)if(!f.getName().endsWith(".part")&&f.length()>44&&part(f).equals(part))return f;return null;
    }
    /** 年月日时分秒-主叫-被叫, with the side for a single one. */
    static String name(JSONObject call,File f){String p=part(f);return Numbers.recording(call.optString("time"),Records.incoming(call),call.optString("account"),call.optString("target"))+(p.equals(MINE)?"-我方":p.equals(THEIRS)?"-对方":"")+"."+extension(f);}
    private static NlCrypt.Audio pcm(File f)throws IOException{try{String n=plain(f);return new NlCrypt.Audio(NlCrypt.file(f),Vault.key(),n,binding(f,n));}catch(java.security.GeneralSecurityException e){throw new IOException(e.getMessage(),e);}}
    /** As in vault.py. */
    private static byte[] binding(File f,String name){return NlCrypt.binding("LineFacet-recording-v1",f.getParentFile().getName()+"/"+name);}
    private static String place(File f){return "recording:"+f.getParentFile().getName()+"/"+plain(f);}
    private static byte[] open(File f)throws IOException{try{return NlCrypt.open(Vault.key(),place(f),Vault.read(f));}catch(java.security.GeneralSecurityException e){throw new IOException("录音已损坏或密钥不符",e);}}
    static void load(MediaPlayer p,File f)throws IOException{String n=f.getName();if(n.endsWith(PCM))p.setDataSource(new MemoryAudio(pcm(f)));else if(n.endsWith(OTHER))p.setDataSource(new MemoryAudio(open(f)));else p.setDataSource(f.getPath());}
    /** The readable recording, for a place the user has chosen. */
    static void export(File f,OutputStream out)throws IOException{
        String n=f.getName();if(n.endsWith(OTHER)){out.write(open(f));return;}
        if(n.endsWith(PCM))try(NlCrypt.Audio a=pcm(f)){byte[] b=new byte[32768];long at=0;int k;while((k=a.read(at,b,0,b.length))>0){out.write(b,0,k);at+=k;}return;}
        try(InputStream in=new FileInputStream(f)){byte[] b=new byte[32768];int k;while((k=in.read(b))!=-1)out.write(b,0,k);}
    }
    static String format(Context c){return c.getSharedPreferences("linefacet",Context.MODE_PRIVATE).getString("recording_format","wav");}
    /** Runs after the call has ended. If a conversion fails, the WAV stays and remains playable. */
    static void convert(Context context,JSONObject call){
        Context c=context.getApplicationContext();String format=format(c);if("wav".equals(format)||call.optString("recording").isEmpty())return;
        worker.execute(()->{for(String part:new String[]{ALL,MINE,THEIRS}){File f=find(call,part);if(f!=null&&f.getName().endsWith(PCM)&&"wav".equals(extension(f)))try{convert(f,format);}catch(Exception|OutOfMemoryError e){AppLog.w("录音转换失败，保留 WAV",e);PhoneService.problem="录音转换为 "+format.toUpperCase(java.util.Locale.ROOT)+" 失败，已保留 WAV";return;}}});
    }
    private static void convert(File f,String format)throws Exception{
        byte[] out;try(NlCrypt.Audio a=pcm(f)){out=AudioConverter.convert(a.pcm(),a.rate,a.pcmLength(),format);}
        File to=new File(f.getParentFile(),part(f)+"."+format+OTHER);Vault.write(to,NlCrypt.seal(Vault.key(),place(to),out));if(!f.delete())AppLog.w("原录音未能删除");
    }
    /** Encrypts recordings of versions before 26.12.270032. The readable file goes only after the encrypted one has been read back. */
    static void protect(Context context){
        Context c=context.getApplicationContext();worker.execute(()->{int n=0;File[] calls=root(c).listFiles();if(calls!=null)for(File dir:calls){File[] all=dir.listFiles();if(all!=null)for(File f:all)if(f.getName().matches(".*\\.(wav|mp3|m4a|amr)")&&f.length()>44)try{protect(f);n++;}catch(Exception|OutOfMemoryError e){AppLog.w("旧录音加密失败，稍后重试",e);}}if(n>0)AppLog.i("已加密 "+n+" 个旧录音文件");});
    }
    private static void protect(File f)throws Exception{
        String name=part(f)+"."+extension(f);boolean wav=name.endsWith(".wav");File to=new File(f.getParentFile(),name+(wav?PCM:OTHER)),part=new File(to.getPath()+".tmp.part");
        if(wav){
            try(InputStream in=new BufferedInputStream(new FileInputStream(f),65536)){
                byte[] h=new byte[44];new DataInputStream(in).readFully(h);if(h[0]!='R'||h[22]!=1||h[34]!=16||h[36]!='d')throw new IOException("录音格式不受支持");int rate=h[24]&255|(h[25]&255)<<8|(h[26]&255)<<16;
                try(FileOutputStream out=new FileOutputStream(part)){NlCrypt.Writer w=new NlCrypt.Writer(out,Vault.key(),rate,name,binding(to,name));byte[] b=new byte[32768];int k;while((k=in.read(b))!=-1)w.write(b,0,k);w.finish();out.getFD().sync();}
                if(!part.renameTo(to))throw new IOException("无法保存录音");
            }finally{part.delete();}
            long same=0;try(NlCrypt.Audio a=pcm(to);InputStream old=new BufferedInputStream(new FileInputStream(f),65536);InputStream now=new BufferedInputStream(a.pcm(),32768)){new DataInputStream(old).readFully(new byte[44]);for(int x;(x=now.read())!=-1;same++)if(old.read()!=x)throw new IOException("录音校验失败");}if(same!=(f.length()-44&~1L))throw new IOException("录音校验失败");
        }else{byte[] data=Vault.read(f);Vault.write(to,NlCrypt.seal(Vault.key(),place(to),data));if(!java.util.Arrays.equals(open(to),data))throw new IOException("录音校验失败");}
        if(!f.delete())throw new IOException("原录音未能删除");
    }
    static void delete(File dir){File[] all=dir.listFiles();if(all!=null)for(File f:all)f.delete();dir.delete();}
    static long size(File f){if(f.isFile())return f.length();long n=0;File[] all=f.listFiles();if(all!=null)for(File x:all)n+=size(x);return n;}
}
