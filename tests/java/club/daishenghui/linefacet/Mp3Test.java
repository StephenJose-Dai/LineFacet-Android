package club.daishenghui.linefacet;
import java.io.*;

/** Usage: Mp3Test output.mp3 ; writes ten seconds of a 440 Hz tone sampled at 8 kHz. */
public final class Mp3Test {
    public static void main(String[] a)throws Exception{
        byte[] pcm=new byte[8000*10*2+6];for(int i=0;i<pcm.length/2;i++){int v=(int)(12000*Math.sin(2*Math.PI*440*i/8000));pcm[2*i]=(byte)v;pcm[2*i+1]=(byte)(v>>8);}
        ByteArrayOutputStream out=new ByteArrayOutputStream();Mp3.write(new ByteArrayInputStream(pcm),8000,32,out);byte[] b=out.toByteArray();
        if((b[0]&255)!=0xff||(b[1]&0xe0)!=0xe0||Math.abs(b.length-40000)>1500)throw new AssertionError("size "+b.length);
        try{Mp3.write(new ByteArrayInputStream(pcm),8000,33,out);throw new AssertionError("bad bitrate accepted");}catch(IOException expected){}
        try(FileOutputStream f=new FileOutputStream(a[0])){f.write(b);}System.out.println("Mp3: "+b.length+" bytes for 10 s");
    }
}
