package club.daishenghui.linefacet;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import android.view.Surface;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;

/**
 * Shrinks pictures and videos before they are sent, to save space and bandwidth, without dropping frames.
 * Pictures are rotated upright (EXIF), scaled so the long side is at most {@link #IMG_LONG}px and re-encoded
 * as JPEG. Videos are re-encoded to H.264 at a capped resolution/bitrate while every frame is kept and the
 * audio track is copied through untouched. Anything that cannot be processed is sent unchanged.
 */
final class MediaPrep {
    private MediaPrep(){}
    static final int IMG_LONG=1600, IMG_QUALITY=85;
    static final int VIDEO_LONG=1280;                 // long side cap for re-encoded video
    private static final long TRANSCODE_TIMEOUT_US=10_000;

    /** The bytes to send, with the (possibly changed) name and MIME type. */
    static final class Out { final byte[] data; final String name, mime; Out(byte[] d,String n,String m){data=d;name=n;mime=m;} }

    /** Returns processed bytes for an image, or null to send the original unchanged. */
    static byte[] image(Context c, Uri uri){
        try{
            BitmapFactory.Options bounds=new BitmapFactory.Options();bounds.inJustDecodeBounds=true;
            try(InputStream in=c.getContentResolver().openInputStream(uri)){BitmapFactory.decodeStream(in,null,bounds);}
            int w=bounds.outWidth,h=bounds.outHeight;if(w<=0||h<=0)return null;
            BitmapFactory.Options opt=new BitmapFactory.Options();int sample=1;while(Math.max(w,h)/sample>IMG_LONG*2)sample<<=1;opt.inSampleSize=sample;
            Bitmap bm;try(InputStream in=c.getContentResolver().openInputStream(uri)){bm=BitmapFactory.decodeStream(in,null,opt);}
            if(bm==null)return null;
            int rot=exifRotation(c,uri);
            int bw=bm.getWidth(),bh=bm.getHeight();float scale=Math.min(1f,(float)IMG_LONG/Math.max(bw,bh));
            Matrix m=new Matrix();if(scale<1f)m.postScale(scale,scale);if(rot!=0)m.postRotate(rot);
            if(!m.isIdentity()){Bitmap n=Bitmap.createBitmap(bm,0,0,bw,bh,m,true);if(n!=bm)bm.recycle();bm=n;}
            ByteArrayOutputStream bos=new ByteArrayOutputStream();bm.compress(Bitmap.CompressFormat.JPEG,IMG_QUALITY,bos);bm.recycle();
            return bos.toByteArray();
        }catch(Throwable t){AppLog.w("图片压缩失败，按原图发送",t instanceof Exception?(Exception)t:new Exception(t));return null;}
    }

    private static int exifRotation(Context c, Uri uri){
        try(InputStream in=c.getContentResolver().openInputStream(uri)){
            int e=new android.media.ExifInterface(in).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION,1);
            return e==6?90:e==3?180:e==8?270:0;
        }catch(Throwable t){return 0;}
    }

    /** Re-encode a video to a capped H.264 MP4 (audio copied). Writes to {@code out}; returns true on success. */
    static boolean video(Context c, Uri uri, File out){
        MediaExtractor ex=null;MediaCodec decoder=null,encoder=null;MediaMuxer muxer=null;Surface surface=null;
        try{
            ex=new MediaExtractor();try(android.content.res.AssetFileDescriptor afd=c.getContentResolver().openAssetFileDescriptor(uri,"r")){
                if(afd==null)return false;ex.setDataSource(afd.getFileDescriptor());
            }
            int vTrack=-1,aTrack=-1;MediaFormat vFmt=null,aFmt=null;
            for(int i=0;i<ex.getTrackCount();i++){MediaFormat f=ex.getTrackFormat(i);String mime=f.getString(MediaFormat.KEY_MIME);
                if(mime!=null&&mime.startsWith("video/")&&vTrack<0){vTrack=i;vFmt=f;}
                else if(mime!=null&&mime.startsWith("audio/")&&aTrack<0){aTrack=i;aFmt=f;}}
            if(vTrack<0||vFmt==null)return false;
            int iw=vFmt.getInteger(MediaFormat.KEY_WIDTH),ih=vFmt.getInteger(MediaFormat.KEY_HEIGHT);
            int rotation=0;try{rotation=vFmt.getInteger(MediaFormat.KEY_ROTATION);}catch(Exception ignore){}
            // Already small enough and no outsized bitrate: keep the original (no quality loss, no work).
            int inBitrate=0;try{inBitrate=vFmt.getInteger(MediaFormat.KEY_BIT_RATE);}catch(Exception ignore){}
            if(Math.max(iw,ih)<=VIDEO_LONG&&(inBitrate==0||inBitrate<=2_800_000))return false;
            float s=Math.min(1f,(float)VIDEO_LONG/Math.max(iw,ih));
            int tw=even(Math.round(iw*s)),th=even(Math.round(ih*s));
            int fps=30;try{fps=vFmt.getInteger(MediaFormat.KEY_FRAME_RATE);}catch(Exception ignore){}if(fps<=0||fps>60)fps=30;
            int bitrate=(int)Math.max(800_000L,Math.min(3_200_000L,(long)tw*th*3));

            MediaFormat enc=MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,tw,th);
            enc.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            enc.setInteger(MediaFormat.KEY_BIT_RATE,bitrate);enc.setInteger(MediaFormat.KEY_FRAME_RATE,fps);
            enc.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,2);
            encoder=MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);encoder.configure(enc,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);
            surface=encoder.createInputSurface();encoder.start();

            decoder=MediaCodec.createDecoderByType(vFmt.getString(MediaFormat.KEY_MIME));decoder.configure(vFmt,surface,null,0);decoder.start();
            ex.selectTrack(vTrack);

            muxer=new MediaMuxer(out.getAbsolutePath(),MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            if(rotation!=0)muxer.setOrientationHint(rotation);
            int outV=-1,outA=-1;boolean muxing=false;
            if(aTrack>=0&&aFmt!=null)outA=muxer.addTrack(aFmt);   // audio copied through

            MediaCodec.BufferInfo dInfo=new MediaCodec.BufferInfo(),eInfo=new MediaCodec.BufferInfo();
            boolean inDone=false,decDone=false,encDone=false;
            while(!encDone){
                // feed compressed video into the decoder
                if(!inDone){int idx=decoder.dequeueInputBuffer(TRANSCODE_TIMEOUT_US);
                    if(idx>=0){ByteBuffer b=decoder.getInputBuffer(idx);int sz=b==null?-1:ex.readSampleData(b,0);
                        if(sz<0){decoder.queueInputBuffer(idx,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);inDone=true;}
                        else{decoder.queueInputBuffer(idx,0,sz,ex.getSampleTime(),0);ex.advance();}}}
                // decoder -> encoder input surface
                if(!decDone){int o=decoder.dequeueOutputBuffer(dInfo,TRANSCODE_TIMEOUT_US);
                    if(o>=0){boolean eos=(dInfo.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0;decoder.releaseOutputBuffer(o,dInfo.size>0);
                        if(eos){decDone=true;encoder.signalEndOfInputStream();}}}
                // drain the encoder into the muxer
                int o=encoder.dequeueOutputBuffer(eInfo,TRANSCODE_TIMEOUT_US);
                while(o>=0){
                    if(o==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){outV=muxer.addTrack(encoder.getOutputFormat());muxer.start();muxing=true;}
                    else{ByteBuffer enc2=encoder.getOutputBuffer(o);
                        if((eInfo.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)!=0)eInfo.size=0;
                        if(enc2!=null&&eInfo.size>0&&muxing){enc2.position(eInfo.offset);enc2.limit(eInfo.offset+eInfo.size);muxer.writeSampleData(outV,enc2,eInfo);}
                        encoder.releaseOutputBuffer(o,false);
                        if((eInfo.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0){encDone=true;break;}}
                    o=encoder.dequeueOutputBuffer(eInfo,0);
                }
                if(o==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){outV=muxer.addTrack(encoder.getOutputFormat());muxer.start();muxing=true;}
            }
            // copy the audio track unchanged
            if(outA>=0){ex.unselectTrack(vTrack);ex.selectTrack(aTrack);ex.seekTo(0,MediaExtractor.SEEK_TO_CLOSEST_SYNC);
                ByteBuffer buf=ByteBuffer.allocate(256*1024);MediaCodec.BufferInfo ai=new MediaCodec.BufferInfo();
                while(true){int sz=ex.readSampleData(buf,0);if(sz<0)break;ai.offset=0;ai.size=sz;ai.presentationTimeUs=ex.getSampleTime();ai.flags=ex.getSampleFlags();muxer.writeSampleData(outA,buf,ai);ex.advance();}}
            return muxing;
        }catch(Throwable t){AppLog.w("视频压缩失败，按原片发送",t instanceof Exception?(Exception)t:new Exception(t));return false;}
        finally{
            try{if(decoder!=null){decoder.stop();decoder.release();}}catch(Throwable ignore){}
            try{if(encoder!=null){encoder.stop();encoder.release();}}catch(Throwable ignore){}
            try{if(muxer!=null){muxer.stop();muxer.release();}}catch(Throwable ignore){}
            try{if(surface!=null)surface.release();}catch(Throwable ignore){}
            try{if(ex!=null)ex.release();}catch(Throwable ignore){}
        }
    }

    private static int even(int v){v=Math.max(2,v);return v%2==0?v:v-1;}

    static boolean is_audio(String mime){return mime!=null&&mime.startsWith("audio/");}
    /** Already-compressed audio we leave alone (re-encoding would only lose quality). */
    static boolean compressed_audio(String mime){
        if(mime==null)return false;mime=mime.toLowerCase(java.util.Locale.US);
        return mime.contains("mp4a")||mime.contains("aac")||mime.contains("opus")||mime.contains("ogg")||mime.contains("mpeg")||mime.contains("mp3")||mime.contains("amr");
    }

    /** Re-encode an audio file to AAC (M4A) at a low bitrate; writes to {@code out}; true on success. */
    static boolean audio(Context c, Uri uri, File out){
        MediaExtractor ex=null;MediaCodec dec=null,enc=null;MediaMuxer mux=null;
        try{
            ex=new MediaExtractor();try(android.content.res.AssetFileDescriptor afd=c.getContentResolver().openAssetFileDescriptor(uri,"r")){
                if(afd==null)return false;ex.setDataSource(afd.getFileDescriptor());
            }
            int aTrack=-1;MediaFormat src=null;
            for(int i=0;i<ex.getTrackCount();i++){MediaFormat f=ex.getTrackFormat(i);String m=f.getString(MediaFormat.KEY_MIME);if(m!=null&&m.startsWith("audio/")){aTrack=i;src=f;break;}}
            if(aTrack<0||src==null)return false;
            String srcMime=src.getString(MediaFormat.KEY_MIME);
            int rate=src.containsKey(MediaFormat.KEY_SAMPLE_RATE)?src.getInteger(MediaFormat.KEY_SAMPLE_RATE):44100;
            int ch=src.containsKey(MediaFormat.KEY_CHANNEL_COUNT)?src.getInteger(MediaFormat.KEY_CHANNEL_COUNT):1;
            int bitrate=ch<=1?32000:48000;
            ex.selectTrack(aTrack);
            dec=MediaCodec.createDecoderByType(srcMime);dec.configure(src,null,null,0);dec.start();
            MediaFormat encFmt=MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC,rate,ch);
            encFmt.setInteger(MediaFormat.KEY_AAC_PROFILE,MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            encFmt.setInteger(MediaFormat.KEY_BIT_RATE,bitrate);
            encFmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE,64*1024);
            enc=MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);enc.configure(encFmt,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);enc.start();
            mux=new MediaMuxer(out.getAbsolutePath(),MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int[] outT={-1};boolean[] muxing={false};
            MediaCodec.BufferInfo dInfo=new MediaCodec.BufferInfo(),eInfo=new MediaCodec.BufferInfo();
            boolean inDone=false,decDone=false,encDone=false;
            while(!encDone){
                if(!inDone){int idx=dec.dequeueInputBuffer(TRANSCODE_TIMEOUT_US);
                    if(idx>=0){ByteBuffer b=dec.getInputBuffer(idx);int sz=b==null?-1:ex.readSampleData(b,0);
                        if(sz<0){dec.queueInputBuffer(idx,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);inDone=true;}
                        else{dec.queueInputBuffer(idx,0,sz,ex.getSampleTime(),0);ex.advance();}}}
                if(!decDone){int o=dec.dequeueOutputBuffer(dInfo,TRANSCODE_TIMEOUT_US);
                    if(o>=0){ByteBuffer pcm=dec.getOutputBuffer(o);boolean eos=(dInfo.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0;
                        if(pcm!=null&&dInfo.size>0)feedAacEncoder(enc,mux,pcm,dInfo,eInfo,outT,muxing);
                        dec.releaseOutputBuffer(o,false);
                        if(eos){int ei;do{ei=enc.dequeueInputBuffer(TRANSCODE_TIMEOUT_US);drainAac(enc,mux,eInfo,outT,muxing);}while(ei<0);enc.queueInputBuffer(ei,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);decDone=true;}}}
                if(drainAac(enc,mux,eInfo,outT,muxing))encDone=true;
            }
            return muxing[0];
        }catch(Throwable t){AppLog.w("音频压缩失败，按原文件发送",t instanceof Exception?(Exception)t:new Exception(t));return false;}
        finally{
            try{if(dec!=null){dec.stop();dec.release();}}catch(Throwable ignore){}
            try{if(enc!=null){enc.stop();enc.release();}}catch(Throwable ignore){}
            try{if(mux!=null){mux.stop();mux.release();}}catch(Throwable ignore){}
            try{if(ex!=null)ex.release();}catch(Throwable ignore){}
        }
    }
    /** Push decoded PCM into the AAC encoder, draining its output when input buffers are busy. */
    private static void feedAacEncoder(MediaCodec enc,MediaMuxer mux,ByteBuffer pcm,MediaCodec.BufferInfo dInfo,MediaCodec.BufferInfo eInfo,int[] outT,boolean[] muxing){
        pcm.position(dInfo.offset);pcm.limit(dInfo.offset+dInfo.size);
        while(pcm.hasRemaining()){
            int ei=enc.dequeueInputBuffer(TRANSCODE_TIMEOUT_US);
            if(ei<0){drainAac(enc,mux,eInfo,outT,muxing);continue;}
            ByteBuffer eb=enc.getInputBuffer(ei);if(eb==null){enc.queueInputBuffer(ei,0,0,dInfo.presentationTimeUs,0);continue;}
            eb.clear();int n=Math.min(eb.remaining(),pcm.remaining());int oldLimit=pcm.limit();pcm.limit(pcm.position()+n);eb.put(pcm);pcm.limit(oldLimit);
            enc.queueInputBuffer(ei,0,n,dInfo.presentationTimeUs,0);
        }
    }
    /** Drain one round of AAC encoder output into the muxer; returns true on end-of-stream. */
    private static boolean drainAac(MediaCodec enc,MediaMuxer mux,MediaCodec.BufferInfo eInfo,int[] outT,boolean[] muxing){
        int o=enc.dequeueOutputBuffer(eInfo,0);boolean end=false;
        while(o>=0){
            if(o==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){outT[0]=mux.addTrack(enc.getOutputFormat());mux.start();muxing[0]=true;}
            else{ByteBuffer d=enc.getOutputBuffer(o);
                if((eInfo.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)!=0)eInfo.size=0;
                if(d!=null&&eInfo.size>0&&muxing[0]){d.position(eInfo.offset);d.limit(eInfo.offset+eInfo.size);mux.writeSampleData(outT[0],d,eInfo);}
                enc.releaseOutputBuffer(o,false);
                if((eInfo.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0){end=true;break;}}
            o=enc.dequeueOutputBuffer(eInfo,0);
        }
        return end;
    }

    /** Swap a file name's extension (keeps the base name). */
    static String rename(String name,String ext){int dot=name.lastIndexOf('.');String base=dot>0?name.substring(0,dot):name;return base+"."+ext;}
}
