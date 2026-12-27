package club.daishenghui.linefacet;
import java.io.*;import java.nio.ByteBuffer;import java.nio.charset.StandardCharsets;import java.security.*;import java.util.*;
import javax.crypto.Cipher;import javax.crypto.spec.*;

/**
 * The file encryption of the Linefacet server (app/recorder.py and app/archive_metadata.py), AES-256-GCM:
 * NLREC4 for PCM audio in separately authenticated blocks, NLMETA1 for everything else.
 * A file that was changed, cut short or exchanged for another one does not open. No Android dependency.
 */
final class NlCrypt {
    static final int BLOCK=16000,HEADER=54;private static final byte[] META=ascii("NLMETA1"),REC=ascii("NLREC4");private static final SecureRandom random=new SecureRandom();
    private NlCrypt(){}
    private static byte[] ascii(String s){return s.getBytes(StandardCharsets.UTF_8);}
    static byte[] random(int n){byte[] b=new byte[n];random.nextBytes(b);return b;}
    static byte[] join(byte[]... parts){int n=0;for(byte[] p:parts)n+=p.length;byte[] out=new byte[n];int at=0;for(byte[] p:parts){System.arraycopy(p,0,out,at,p.length);at+=p.length;}return out;}
    static byte[] encrypt(byte[] key,byte[] nonce,byte[] data,byte[] aad)throws GeneralSecurityException{return run(Cipher.ENCRYPT_MODE,key,nonce,data,aad);}
    static byte[] decrypt(byte[] key,byte[] nonce,byte[] data,byte[] aad)throws GeneralSecurityException{return run(Cipher.DECRYPT_MODE,key,nonce,data,aad);}
    private static byte[] run(int mode,byte[] key,byte[] nonce,byte[] data,byte[] aad)throws GeneralSecurityException{if(key.length!=32)throw new InvalidKeyException("密钥长度错误");Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(mode,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,nonce));c.updateAAD(aad);return c.doFinal(data);}

    /** NLMETA1: the name is authenticated, so one item cannot stand in for another. */
    static byte[] seal(byte[] key,String name,byte[] data)throws GeneralSecurityException{byte[] nonce=random(12);return join(META,nonce,encrypt(key,nonce,data,join(META,ascii(name))));}
    static boolean sealed(byte[] b){return b.length>=META.length+28&&Arrays.equals(Arrays.copyOf(b,META.length),META);}
    static byte[] open(byte[] key,String name,byte[] b)throws GeneralSecurityException{
        if(!sealed(b))throw new GeneralSecurityException("加密内容格式无效");int at=META.length;return decrypt(key,Arrays.copyOfRange(b,at,at+12),Arrays.copyOfRange(b,at+12,b.length),join(META,ascii(name)));
    }
    /** Ties a recording to its place. */
    static byte[] binding(String label,String name){try{return MessageDigest.getInstance("SHA-256").digest(ascii(label+"\0"+name));}catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}}
    private static byte[] nonce(byte[] header,int count){return ByteBuffer.allocate(12).put(header,6,8).putInt(count).array();}
    private static byte[] aad(byte[] header,String name,int count,char kind){return join(header,ascii(name),ByteBuffer.allocate(6).put((byte)0).putInt(count).put((byte)kind).array());}

    /** Encrypts mono 16-bit PCM as it is written. The stream is closed by the caller. */
    static final class Writer {
        private final OutputStream out;private final byte[] key,header,block=new byte[BLOCK];private final String name;private int filled,count;
        Writer(OutputStream out,byte[] key,int rate,String name,byte[] binding)throws IOException{this.out=out;this.key=key;this.name=name;header=join(REC,random(8),ByteBuffer.allocate(8).putInt(rate).putShort((short)1).putShort((short)2).array(),binding);out.write(header);}
        void write(byte[] b,int off,int n)throws IOException{while(n>0){int k=Math.min(n,BLOCK-filled);System.arraycopy(b,off,block,filled,k);filled+=k;off+=k;n-=k;if(filled==BLOCK)flush();}}
        private void flush()throws IOException{if(filled==0)return;put(Arrays.copyOf(block,filled),'D');count++;filled=0;}
        private void put(byte[] data,char kind)throws IOException{try{byte[] c=encrypt(key,nonce(header,count),data,aad(header,name,count,kind));out.write(ByteBuffer.allocate(4).putInt(kind=='F'?0:c.length).array());out.write(c);}catch(GeneralSecurityException e){throw new IOException("录音加密失败",e);}}
        void finish()throws IOException{filled&=~1;flush();put(new byte[0],'F');}
    }
    interface Bytes extends Closeable {long length()throws IOException;void read(long at,byte[] into)throws IOException;}
    static Bytes bytes(byte[] b){return new Bytes(){@Override public long length(){return b.length;}@Override public void read(long at,byte[] into)throws IOException{if(at+into.length>b.length)throw new EOFException();System.arraycopy(b,(int)at,into,0,into.length);}@Override public void close(){}};}
    static Bytes file(File f)throws IOException{RandomAccessFile r=new RandomAccessFile(f,"r");return new Bytes(){@Override public long length()throws IOException{return r.length();}@Override public void read(long at,byte[] into)throws IOException{r.seek(at);r.readFully(into);}@Override public void close()throws IOException{r.close();}};}

    /** An encrypted recording that reads like a WAV file. Only the block being played is ever in memory. */
    static final class Audio implements Closeable {
        final int rate;private final Bytes in;private final byte[] key,header=new byte[HEADER],wav;private final String name;private final long[] at;private final int[] start;private final int length;private byte[] block;private int loaded=-1;
        Audio(Bytes in,byte[] key,String name,byte[] binding)throws IOException{
            this.in=in;this.key=key;this.name=name;
            try{
                if(in.length()<HEADER+20)throw new IOException("录音文件不完整");in.read(0,header);ByteBuffer h=ByteBuffer.wrap(header,14,8);rate=h.getInt();
                if(!Arrays.equals(Arrays.copyOf(header,6),REC)||rate<1||rate>384000||h.getShort()!=1||h.getShort()!=2)throw new IOException("录音文件格式无效");if(!MessageDigest.isEqual(Arrays.copyOfRange(header,22,54),binding))throw new IOException("录音文件不属于这条记录");
                List<Long> places=new ArrayList<>();List<Integer> starts=new ArrayList<>();long pos=HEADER,pcm=0,end=in.length();byte[] four=new byte[4];
                while(true){
                    in.read(pos,four);int size=ByteBuffer.wrap(four).getInt();pos+=4;
                    if(size==0){byte[] tag=new byte[16];in.read(pos,tag);try{decrypt(key,nonce(header,places.size()),tag,aad(header,name,places.size(),'F'));}catch(GeneralSecurityException e){throw new IOException("录音已损坏或密钥不符",e);}if(pos+16!=end)throw new IOException("录音文件末尾有多余内容");break;}
                    if(size<18||size>1<<26||(size&1)!=0||pcm+size>Integer.MAX_VALUE-44)throw new IOException("录音分块无效");places.add(pos);starts.add((int)pcm);pcm+=size-16;pos+=size;
                }
                at=new long[places.size()];start=new int[at.length+1];for(int i=0;i<at.length;i++){at[i]=places.get(i);start[i]=starts.get(i);}start[at.length]=(int)pcm;length=(int)pcm;wav=wavHeader(rate,length);
            }catch(IOException|RuntimeException e){in.close();throw e;}
        }
        long size(){return 44L+length;}
        int pcmLength(){return length;}
        /** Bytes of the WAV file from this position, or -1 at the end. */
        synchronized int read(long pos,byte[] into,int off,int n)throws IOException{
            if(n==0)return 0;if(pos>=size())return -1;if(pos<44){int k=Math.min(n,44-(int)pos);System.arraycopy(wav,(int)pos,into,off,k);return k;}
            int p=(int)(pos-44),i=Arrays.binarySearch(start,p);if(i<0)i=-i-2;load(i);int from=p-start[i],k=Math.min(n,block.length-from);System.arraycopy(block,from,into,off,k);return k;
        }
        private void load(int i)throws IOException{
            if(i==loaded)return;byte[] c=new byte[start[i+1]-start[i]+16];in.read(at[i],c);try{block=decrypt(key,nonce(header,i),c,aad(header,name,i,'D'));loaded=i;}catch(GeneralSecurityException e){loaded=-1;throw new IOException("录音已损坏",e);}
        }
        /** The samples only, without the WAV header. */
        InputStream pcm(){return new InputStream(){long pos=44;@Override public int read()throws IOException{byte[] b=new byte[1];return read(b,0,1)<0?-1:b[0]&255;}@Override public int read(byte[] b,int off,int n)throws IOException{int k=Audio.this.read(pos,b,off,n);if(k>0)pos+=k;return k;}};}
        @Override public void close()throws IOException{in.close();}
    }
    static byte[] wavHeader(int rate,int pcm){return ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN).put(ascii("RIFF")).putInt(36+pcm).put(ascii("WAVEfmt ")).putInt(16).putShort((short)1).putShort((short)1).putInt(rate).putInt(rate*2).putShort((short)2).putShort((short)16).put(ascii("data")).putInt(pcm).array();}
    static byte[] all(InputStream in,long limit)throws IOException{ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] b=new byte[16384];int n;while((n=in.read(b))!=-1){if(out.size()+n>limit)throw new IOException("文件过大");out.write(b,0,n);}return out.toByteArray();}
}
