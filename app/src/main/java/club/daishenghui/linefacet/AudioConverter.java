package club.daishenghui.linefacet;
import android.media.*;import java.io.*;import java.nio.ByteBuffer;

/** Turns a finished recording into the format chosen in settings. */
final class AudioConverter {
    static final String[] FORMATS={"wav","mp3","m4a","amr"},NAMES={"WAV · 无损，约 1 MB/分钟","MP3 · 通用，约 0.24 MB/分钟","M4A（AAC）· 较小，约 0.18 MB/分钟","AMR · 最小，约 0.1 MB/分钟"};
    private AudioConverter(){}
    static String mime(String name){String n=name.toLowerCase(java.util.Locale.ROOT);return n.endsWith(".mp3")?"audio/mpeg":n.endsWith(".m4a")?"audio/mp4":n.endsWith(".amr")?"audio/amr":"audio/x-wav";}
    /** Works in memory only. in: mono 16-bit samples, length bytes in total. */
    static byte[] convert(InputStream pcm,int rate,int length,String format)throws IOException{
        try(InputStream in=new BufferedInputStream(pcm,32768)){
            byte[] out;if("mp3".equals(format)){ByteArrayOutputStream o=new ByteArrayOutputStream();Mp3.write(in,rate,32,o);out=o.toByteArray();}
            else if("m4a".equals(format))out=codec(in,rate,"audio/mp4a-latm",24000);else if("amr".equals(format))out=codec(in,rate,"audio/3gpp",12200);else throw new IOException("未知格式");
            long expected=length*1000L/(2L*rate),actual=duration(out);if(actual<expected*9/10-500)throw new IOException("转换结果不完整");return out;
        }catch(RuntimeException e){throw new IOException("系统编码器出错："+e.getMessage(),e);}
    }
    private static long duration(byte[] audio)throws IOException{
        MediaMetadataRetriever r=new MediaMetadataRetriever();try{r.setDataSource(new MemoryAudio(audio));String s=r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);return s==null?0:Long.parseLong(s);}finally{try{r.release();}catch(Exception ignored){}}
    }
    /** AAC goes into an MP4 container; AMR is a plain file of frames after a short signature. */
    private static byte[] codec(InputStream in,int rate,String mime,int bitrate)throws IOException{
        boolean aac=mime.equals("audio/mp4a-latm");MediaFormat f=MediaFormat.createAudioFormat(mime,rate,1);f.setInteger(MediaFormat.KEY_BIT_RATE,bitrate);if(aac)f.setInteger(MediaFormat.KEY_AAC_PROFILE,MediaCodecInfo.CodecProfileLevel.AACObjectLC);
        MediaCodec c=MediaCodec.createEncoderByType(mime);Mp4 mp4=new Mp4();byte[] config=null;ByteArrayOutputStream file=new ByteArrayOutputStream();
        try{
            c.configure(f,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);c.start();if(!aac)file.write("#!AMR\n".getBytes("US-ASCII"));
            MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();byte[] raw=new byte[4096];long samples=0;boolean fed=false;int idle=0;
            while(true){
                if(!fed){int i=c.dequeueInputBuffer(5000);if(i>=0){ByteBuffer b=c.getInputBuffer(i);b.clear();int want=Math.min(raw.length,b.remaining())&~1,got=0;while(got<want){int k=in.read(raw,got,want-got);if(k<0)break;got+=k;}got&=~1;b.put(raw,0,got);long at=samples*1_000_000/rate;samples+=got/2;fed=got==0;c.queueInputBuffer(i,0,got,at,fed?MediaCodec.BUFFER_FLAG_END_OF_STREAM:0);}}
                int o=c.dequeueOutputBuffer(info,5000);
                if(o==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){if(aac){ByteBuffer b=c.getOutputFormat().getByteBuffer("csd-0");config=new byte[b.remaining()];b.duplicate().get(config);}}
                else if(o>=0){
                    idle=0;ByteBuffer b=c.getOutputBuffer(o);if((info.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0&&info.size>0){b.position(info.offset);b.limit(info.offset+info.size);byte[] a=new byte[info.size];b.get(a);if(aac)mp4.add(a);else file.write(a);}
                    c.releaseOutputBuffer(o,false);if((info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0)break;
                }else if(fed&&++idle>1000)throw new IOException("编码器没有响应");
            }
            if(!aac)return file.toByteArray();if(config==null)throw new IOException("编码器没有输出");return mp4.file(rate,config,bitrate);
        }finally{try{c.stop();}catch(RuntimeException ignored){}c.release();}
    }
}
