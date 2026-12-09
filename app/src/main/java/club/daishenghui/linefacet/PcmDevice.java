package club.daishenghui.linefacet;
import android.media.*;
import android.media.audiofx.AcousticEchoCanceler;
import java.util.Arrays;

/** Blocking 16-bit little-endian mono PCM device used from the SIP worker. */
public final class PcmDevice {
    private final AudioRecord recorder;
    private final AudioTrack player;
    private AcousticEchoCanceler aec;
    private volatile boolean running;
    public PcmDevice(boolean capture, int rate, int frameBytes) {
        if(capture){
            int n=AudioRecord.getMinBufferSize(rate,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT);
            if(n<=0)throw new IllegalStateException("麦克风不支持当前采样率");
            recorder=new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION,rate,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT,Math.max(n,frameBytes*4));player=null;
            if(recorder.getState()!=AudioRecord.STATE_INITIALIZED){recorder.release();throw new IllegalStateException("麦克风初始化失败");}
            if(AcousticEchoCanceler.isAvailable())try{aec=AcousticEchoCanceler.create(recorder.getAudioSessionId());if(aec!=null)aec.setEnabled(true);}catch(Exception ignored){}
        }else{
            recorder=null;int n=AudioTrack.getMinBufferSize(rate,AudioFormat.CHANNEL_OUT_MONO,AudioFormat.ENCODING_PCM_16BIT);
            if(n<=0)throw new IllegalStateException("扬声器不支持当前采样率");
            player=new AudioTrack.Builder().setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()).setAudioFormat(new AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()).setBufferSizeInBytes(Math.max(n,frameBytes*4)).setTransferMode(AudioTrack.MODE_STREAM).build();
            if(player.getState()!=AudioTrack.STATE_INITIALIZED){player.release();throw new IllegalStateException("音频输出初始化失败");}
        }
    }
    public void start(){if(recorder!=null)recorder.startRecording();else player.play();running=true;}
    public byte[] read(int size){byte[] b=new byte[size];int pos=0;while(running&&pos<size){int n=recorder.read(b,pos,size-pos,AudioRecord.READ_BLOCKING);if(n<=0)break;pos+=n;}if(pos>0)VoiceLevels.push(true,b,pos);return Arrays.copyOf(b,pos);}
    public void write(byte[] b){int pos=0;while(running&&pos<b.length){int n=player.write(b,pos,b.length-pos,AudioTrack.WRITE_BLOCKING);if(n<=0)break;pos+=n;}if(pos>0)VoiceLevels.push(false,b,pos);}
    public void stop(){running=false;VoiceLevels.clear(recorder!=null);try{if(recorder!=null)recorder.stop();else{player.pause();player.flush();}}catch(IllegalStateException ignored){}}
    public void close(){stop();if(aec!=null){aec.release();aec=null;}if(recorder!=null)recorder.release();else player.release();}
}
