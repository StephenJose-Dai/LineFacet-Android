package club.daishenghui.linefacet;
import java.io.*;

/** MP3 output through the bundled Shine encoder; Android itself has no MP3 encoder. No Android dependency. */
final class Mp3 {
    private static native long open(int rate,int bitrate);
    private static native int samples(long handle);
    private static native byte[] encode(long handle,short[] pcm);
    private static native byte[] flush(long handle);
    private static native void close(long handle);
    private static boolean loaded;
    private Mp3(){}
    private static synchronized void load()throws IOException{if(loaded)return;try{System.loadLibrary("linefacet_mp3");loaded=true;}catch(UnsatisfiedLinkError e){throw new IOException("MP3 编码器不可用",e);}}
    /** in: raw mono 16-bit little-endian PCM. */
    static void write(InputStream in,int rate,int bitrate,OutputStream out)throws IOException{
        load();long h=open(rate,bitrate);if(h==0)throw new IOException("MP3 参数不受支持");
        try{
            int n=samples(h);byte[] raw=new byte[n*2];short[] pcm=new short[n];
            while(true){
                int got=0;while(got<raw.length){int k=in.read(raw,got,raw.length-got);if(k<0)break;got+=k;}if(got==0)break;java.util.Arrays.fill(raw,got,raw.length,(byte)0);
                for(int i=0;i<n;i++)pcm[i]=(short)(raw[2*i]&255|raw[2*i+1]<<8);put(out,encode(h,pcm));if(got<raw.length)break;
            }
            put(out,flush(h));
        }finally{close(h);}
    }
    private static void put(OutputStream out,byte[] b)throws IOException{if(b==null)throw new IOException("MP3 编码失败");out.write(b);}
}
