package club.daishenghui.linefacet;
public final class VoiceLevelsTest {
    private static byte[] tone(int amp){byte[] pcm=new byte[320];for(int i=0;i<160;i++){int s=(int)(amp*Math.sin(i*0.25));pcm[2*i]=(byte)s;pcm[2*i+1]=(byte)(s>>8);}return pcm;}
    private static void require(boolean ok,String label){if(!ok)throw new AssertionError(label);}
    public static void main(String[] args)throws Exception{
        float[] v=new float[7];byte[] silence=new byte[320],quiet=tone(1200),loud=tone(16000);
        require(VoiceLevels.amplitude(silence,320)==0,"silence");
        require(VoiceLevels.amplitude(loud,320)>VoiceLevels.amplitude(quiet,320),"levels");
        VoiceLevels.push(true,loud,320);VoiceLevels.sample(v,false,false);require(v[6]>.5,"mic");
        VoiceLevels.sample(v,true,false);require(v[6]==0,"mute");
        VoiceLevels.push(false,quiet,320);VoiceLevels.sample(v,true,false);require(v[6]>0,"remote");
        VoiceLevels.sample(v,false,true);require(v[6]==0,"hold");
        VoiceLevels.clear(true);VoiceLevels.sample(v,false,false);require(v[6]>0&&v[6]<.6,"clear mic");
        Thread.sleep(240);VoiceLevels.sample(v,false,false);require(v[6]==0,"stale");
        VoiceLevels.push(false,loud,320);VoiceLevels.clear(false);VoiceLevels.sample(v,false,false);require(v[6]==0,"clear remote");
        System.out.println("VoiceLevels: 9 assertions passed");
    }
}
