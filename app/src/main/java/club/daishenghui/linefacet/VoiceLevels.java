package club.daishenghui.linefacet;

/** Short-lived amplitude envelopes, no PCM storage. One ring per direction. */
public final class VoiceLevels {
    private static final int N=12;
    private static final float[][] history=new float[2][N];
    private static final int[] next=new int[2];
    private static final long[] last=new long[2];
    private static final long STALE=180_000_000L;
    private VoiceLevels(){}
    public static float amplitude(byte[] pcm,int length){
        int n=Math.min(pcm.length,Math.max(0,length))/2;
        if(n==0)return 0;
        double sum=0,mean=0;
        for(int i=0;i<n;i++){int s=(short)((pcm[2*i]&255)|(pcm[2*i+1]<<8));double x=s/32768.0;sum+=x*x;mean+=x;}
        mean/=n;
        double rms=Math.sqrt(Math.max(0,sum/n-mean*mean));
        double db=20*Math.log10(Math.max(1e-7,rms));
        return (float)Math.max(0,Math.min(1,(db+45)/36));
    }
    public static synchronized void push(boolean uplink,byte[] pcm,int length){
        int d=uplink?0:1;long now=System.nanoTime();
        if(now-last[d]>STALE){java.util.Arrays.fill(history[d],0);next[d]=0;}
        history[d][next[d]]=amplitude(pcm,length);next[d]=(next[d]+1)%N;last[d]=now;
    }
    public static synchronized void clear(boolean uplink){int d=uplink?0:1;java.util.Arrays.fill(history[d],0);next[d]=0;last[d]=0;}
    public static synchronized void sample(float[] out,boolean muted,boolean held){
        long now=System.nanoTime();
        for(int i=0;i<out.length;i++){
            int age=out.length-1-i;float v=0;
            if(!held&&age<N){for(int d=0;d<2;d++)if(!(d==0&&muted)&&last[d]!=0&&now-last[d]<STALE){v=Math.max(v,history[d][(next[d]-1-age+N)%N]);}}
            out[i]=v;
        }
    }
}
