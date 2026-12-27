package club.daishenghui.linefacet;
import java.io.*;import java.nio.file.*;import java.util.*;

/** With "exchange DIR" it swaps files with tests/test_vault.py, which reads them with the server's own code. */
public final class NlCryptTest {
    private static int checks;
    private static void ok(boolean v,String what){checks++;if(!v)throw new AssertionError(what);}
    interface Act {void run()throws Exception;}
    private static void refused(Act a,String what){try{a.run();}catch(Exception e){checks++;return;}throw new AssertionError(what);}
    static byte[] record(byte[] key,byte[] pcm,String name,byte[] bind,int step)throws IOException{ByteArrayOutputStream o=new ByteArrayOutputStream();NlCrypt.Writer w=new NlCrypt.Writer(o,key,8000,name,bind);for(int i=0;i<pcm.length;i+=step)w.write(pcm,i,Math.min(step,pcm.length-i));w.finish();return o.toByteArray();}
    static byte[] wav(NlCrypt.Audio a)throws IOException{ByteArrayOutputStream o=new ByteArrayOutputStream();byte[] b=new byte[777];int n;while((n=a.read(o.size(),b,0,b.length))>0)o.write(b,0,n);return o.toByteArray();}
    public static void main(String[] a)throws Exception{
        byte[] key=new byte[32];Arrays.fill(key,(byte)7);byte[] bind=NlCrypt.binding("x","y");
        if(a.length>1&&a[0].equals("exchange")){
            Path d=Paths.get(a[1]);byte[] pcm=Files.readAllBytes(d.resolve("pcm"));Files.write(d.resolve("java.wav.nlrec"),record(key,pcm,"java.wav",bind,320));Files.write(d.resolve("java.meta"),NlCrypt.seal(key,"call.log","来自 Java".getBytes("UTF-8")));
            ok(new String(NlCrypt.open(key,"call.log",Files.readAllBytes(d.resolve("python.meta"))),"UTF-8").equals("来自 Python"),"NLMETA1 from Python");
            try(NlCrypt.Audio r=new NlCrypt.Audio(NlCrypt.file(d.resolve("python.wav.nlrec").toFile()),key,"python.wav",bind)){ok(Arrays.equals(NlCrypt.all(r.pcm(),1<<26),pcm),"NLREC4 from Python");}
            String pem=new String(Files.readAllBytes(d.resolve("public.pem")),"UTF-8");Files.write(d.resolve("java.nllog"),LogCipher.seal(pem,"日志 1\n日志 2".getBytes("UTF-8")));System.out.println("exchange OK");return;
        }
        byte[] pcm=new byte[100_002];new Random(1).nextBytes(pcm);byte[] f=record(key,pcm,"c.wav",bind,321);
        try(NlCrypt.Audio r=new NlCrypt.Audio(NlCrypt.bytes(f),key,"c.wav",bind)){
            byte[] w=wav(r);ok(w.length==44+pcm.length&&r.size()==w.length,"length");ok(Arrays.equals(Arrays.copyOfRange(w,44,w.length),pcm),"content");ok(r.rate==8000,"rate");
            byte[] b=new byte[10];ok(r.read(44+NlCrypt.BLOCK-4,b,0,10)==4,"stops at a block edge");ok(r.read(44+50_000,b,0,10)==10&&b[0]==pcm[50_000],"random access");ok(r.read(w.length,b,0,10)==-1,"end");
        }
        ok(new String(f,"ISO-8859-1").indexOf(new String(pcm,40,40,"ISO-8859-1"))<0,"no plain audio");
        for(int i:new int[]{8,16,30,60,NlCrypt.HEADER+NlCrypt.BLOCK+30,f.length-3}){byte[] bad=f.clone();bad[i]^=1;refused(()->{try(NlCrypt.Audio r=new NlCrypt.Audio(NlCrypt.bytes(bad),key,"c.wav",bind)){wav(r);}},"changed byte "+i);}
        for(int cut:new int[]{1,20,NlCrypt.BLOCK,f.length-60})refused(()->new NlCrypt.Audio(NlCrypt.bytes(Arrays.copyOf(f,f.length-cut)),key,"c.wav",bind),"cut "+cut);
        refused(()->new NlCrypt.Audio(NlCrypt.bytes(f),key,"d.wav",bind),"other name");refused(()->new NlCrypt.Audio(NlCrypt.bytes(f),key,"c.wav",NlCrypt.binding("x","z")),"other call");refused(()->new NlCrypt.Audio(NlCrypt.bytes(f),new byte[32],"c.wav",bind),"other key");
        byte[] m=NlCrypt.seal(key,"record:1","短信".getBytes("UTF-8"));ok(new String(NlCrypt.open(key,"record:1",m),"UTF-8").equals("短信"),"meta");ok(!Arrays.equals(m,NlCrypt.seal(key,"record:1","短信".getBytes("UTF-8"))),"fresh nonce");refused(()->NlCrypt.open(key,"record:2",m),"other record");m[m.length-1]^=1;refused(()->NlCrypt.open(key,"record:1",m),"changed meta");
        ok(Numbers.recording("2026-12-26T17:05:09+08:00",false,"1201","1202").equals("20261226170509-1201-1202"),"name out");ok(Numbers.recording("2026-12-26T17:05:09+08:00",true,"1201","sip:1202@192.168.1.2").equals("20261226170509-1202-1201"),"name in");ok(Numbers.recording("2026-12-26T17:05:09+08:00",false,"1201","*98#/../x").equals("20261226170509-1201-_98__.._x"),"name cleaned");
        for(String e:new String[]{"110","120","119","122","+86110","sip:110@192.168.1.2","1 1 0"})ok(Numbers.emergency(e),"emergency "+e);for(String e:new String[]{"1100","10086","1110","95588","","12110110"})ok(!Numbers.emergency(e),"not emergency "+e);
        System.out.println("NlCrypt: "+checks+" checks passed");
    }
}
