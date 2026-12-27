package club.daishenghui.linefacet;
import android.content.Context;import java.io.*;

/**
 * The sounds that come with the app (res/raw/*.nlrec), made by tools/encrypt_tones.py. Every installation has to open the same
 * files, so their key is part of the source, as on the server: it stops playing or replacing them directly, not somebody who
 * reads this source. Sounds added by the user are protected by the key of the installation instead (Vault).
 */
final class BuiltinAudio {
    static final String KEY="bb9b9409b32eb1ca5bc6f211f3623562bac79246d905e0854d250b93e9e309ee";
    private BuiltinAudio(){}
    private static NlCrypt.Audio open(Context c,int id)throws IOException{
        byte[] key=new byte[32];for(int i=0;i<32;i++)key[i]=(byte)Integer.parseInt(KEY.substring(2*i,2*i+2),16);String name=c.getResources().getResourceEntryName(id);
        try(InputStream in=c.getResources().openRawResource(id)){return new NlCrypt.Audio(NlCrypt.bytes(NlCrypt.all(in,1<<24)),key,name,NlCrypt.binding("Linefacet-prompt-v1",name));}
    }
    static MemoryAudio source(Context c,int id)throws IOException{return new MemoryAudio(open(c,id));}
    static final class Pcm {final byte[] data;final int rate;Pcm(byte[] data,int rate){this.data=data;this.rate=rate;}}
    static Pcm pcm(Context c,int id)throws IOException{try(NlCrypt.Audio a=open(c,id)){return new Pcm(NlCrypt.all(a.pcm(),1<<24),a.rate);}}
}
