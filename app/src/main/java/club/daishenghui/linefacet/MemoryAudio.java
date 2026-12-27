package club.daishenghui.linefacet;
import android.media.MediaDataSource;import java.io.IOException;

/** Lets Android play decrypted sound without a readable copy on disk. */
final class MemoryAudio extends MediaDataSource {
    private final byte[] data;private final NlCrypt.Audio recording;
    MemoryAudio(byte[] data){this.data=data;recording=null;}
    MemoryAudio(NlCrypt.Audio recording){data=null;this.recording=recording;}
    @Override public long getSize(){return recording!=null?recording.size():data.length;}
    @Override public int readAt(long at,byte[] into,int off,int n)throws IOException{
        if(recording!=null)return recording.read(at,into,off,n);if(n==0)return 0;if(at>=data.length)return -1;int k=(int)Math.min(n,data.length-at);System.arraycopy(data,(int)at,into,off,k);return k;
    }
    @Override public void close()throws IOException{if(recording!=null)recording.close();}
}
