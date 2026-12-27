package club.daishenghui.linefacet;
import java.io.*;import java.nio.charset.StandardCharsets;import java.util.*;

/** M4A file in memory. Android's own muxer needs a file on disk, which would leave an unencrypted copy of the call there. */
final class Mp4 {
    private static final int SAMPLES=1024;private final ByteArrayOutputStream data=new ByteArrayOutputStream();private final List<Integer> sizes=new ArrayList<>();
    void add(byte[] frame){data.write(frame,0,frame.length);sizes.add(frame.length);}
    /** config: AudioSpecificConfig from the encoder. */
    byte[] file(int rate,byte[] config,int bitrate)throws IOException{
        byte[] ftyp=box("ftyp",text("M4A "),n(0),text("M4A "),text("mp42"),text("isom"));int duration=sizes.size()*SAMPLES,offset=ftyp.length+8;
        byte[] matrix=cat(n(0x10000),n(0),n(0),n(0),n(0x10000),n(0),n(0),n(0),n(0x40000000));
        byte[] decoder=descriptor(4,cat(new byte[]{0x40,0x15,0,0,0},n(bitrate),n(bitrate),descriptor(5,config))),esds=box("esds",n(0),descriptor(3,cat(new byte[]{0,1,0},decoder,descriptor(6,new byte[]{2}))));
        byte[] mp4a=box("mp4a",new byte[6],s(1),new byte[8],s(1),s(16),new byte[4],n(rate<<16),esds);ByteArrayOutputStream table=new ByteArrayOutputStream();for(int x:sizes)table.write(n(x));
        byte[] stbl=box("stbl",box("stsd",n(0),n(1),mp4a),box("stts",n(0),n(1),n(sizes.size()),n(SAMPLES)),box("stsc",n(0),n(1),n(1),n(sizes.size()),n(1)),box("stsz",n(0),n(0),n(sizes.size()),table.toByteArray()),box("stco",n(0),n(1),n(offset)));
        byte[] minf=box("minf",box("smhd",n(0),n(0)),box("dinf",box("dref",n(0),n(1),box("url ",n(1)))),stbl),mdia=box("mdia",box("mdhd",n(0),n(0),n(0),n(rate),n(duration),s(0x55c4),s(0)),box("hdlr",n(0),n(0),text("soun"),new byte[12],text("Sound\0")),minf);
        byte[] trak=box("trak",box("tkhd",n(7),n(0),n(0),n(1),n(0),n(duration),new byte[8],s(0),s(0),s(0x100),s(0),matrix,n(0),n(0)),mdia),moov=box("moov",box("mvhd",n(0),n(0),n(0),n(rate),n(duration),n(0x10000),s(0x100),new byte[10],matrix,new byte[24],n(2)),trak);
        return cat(ftyp,n(data.size()+8),text("mdat"),data.toByteArray(),moov);
    }
    private static byte[] cat(byte[]... p){return NlCrypt.join(p);}
    private static byte[] n(int v){return new byte[]{(byte)(v>>24),(byte)(v>>16),(byte)(v>>8),(byte)v};}
    private static byte[] s(int v){return new byte[]{(byte)(v>>8),(byte)v};}
    private static byte[] text(String t){return t.getBytes(StandardCharsets.US_ASCII);}
    private static byte[] box(String type,byte[]... p){byte[] b=cat(p);return cat(n(b.length+8),text(type),b);}
    private static byte[] descriptor(int tag,byte[] b){return cat(new byte[]{(byte)tag,(byte)b.length},b);}
}
