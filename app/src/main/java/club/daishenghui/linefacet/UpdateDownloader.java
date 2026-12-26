package club.daishenghui.linefacet;
import java.io.*;import java.net.*;import java.security.MessageDigest;import java.util.*;import java.util.concurrent.atomic.*;

/**
 * Downloads one file from several addresses at once. The file is split into pieces; each source
 * fetches the next free piece, so fast sources do most of the work. Every piece is checked against
 * its SHA-256 before it is written, so a broken or dishonest mirror is dropped immediately.
 * An interrupted download continues from the pieces already on disk. No Android dependency.
 */
final class UpdateDownloader {
    static final class Cancelled extends IOException {Cancelled(){super("已取消");}}
    private static final class Rejected extends IOException {Rejected(String s){super(s);}}
    private final File target,part;private final long size;private final String sha256;private final int pieceSize;private final List<String> pieces,urls;
    private final BitSet done=new BitSet();private final ArrayDeque<Integer> waiting=new ArrayDeque<>();
    private final Map<Integer,Integer> running=new LinkedHashMap<>();private final long[] progress;private final List<String> noRange=new ArrayList<>();
    private final AtomicLong network=new AtomicLong();private final AtomicInteger active=new AtomicInteger();private final ArrayDeque<long[]> samples=new ArrayDeque<>();
    private final Set<HttpURLConnection> open=Collections.synchronizedSet(new HashSet<>());
    private volatile boolean cancelled;private RandomAccessFile out;private IOException diskError;private String lastError="";
    int connectTimeout=8000,readTimeout=10000;

    UpdateDownloader(File target,long size,String sha256,int pieceSize,List<String> pieces,List<String> urls){
        this.target=target;part=new File(target.getPath()+".part");this.size=size;this.sha256=sha256;this.pieceSize=pieceSize;this.pieces=pieces;this.urls=urls;progress=new long[pieces.size()];
    }
    long total(){return size;}
    synchronized long received(){long n=0;for(long p:progress)n+=p;return Math.min(n,size);}
    int activeSources(){return active.get();}
    /** Bytes per second over roughly the last three seconds. */
    synchronized long speed(){
        long now=System.nanoTime(),bytes=network.get();samples.add(new long[]{now,bytes});
        while(samples.size()>2&&now-samples.peek()[0]>3_000_000_000L)samples.poll();
        long[] first=samples.peek();double seconds=(now-first[0])/1e9;return seconds<.2?0:(long)((bytes-first[1])/seconds);
    }
    /** May close sockets, so do not call it on the Android main thread. */
    void cancel(){cancelled=true;synchronized(open){for(HttpURLConnection c:open)c.disconnect();}synchronized(this){notifyAll();}}

    /** Blocks until the verified file is in place. */
    void run()throws IOException{
        if(target.isFile()&&target.length()==size&&sha256.equals(hash(target))){synchronized(this){for(int i=0;i<progress.length;i++)progress[i]=length(i);}return;}
        target.delete();out=new RandomAccessFile(part,"rw");
        try{
            out.setLength(size);resume();
            List<Thread> workers=new ArrayList<>();for(String url:urls){Thread t=new Thread(()->work(url),"linefacet-update");t.setDaemon(true);workers.add(t);t.start();}
            synchronized(this){
                while(!complete()&&!cancelled&&diskError==null){boolean alive=false;for(Thread t:workers)alive|=t.isAlive();if(!alive)break;try{wait(200);}catch(InterruptedException e){cancelled=true;}}
            }
            if(!complete()&&!cancelled&&diskError==null)for(String url:noRange){try{whole(url);}catch(IOException e){lastError=text(e);}if(complete()||cancelled)break;}
        }finally{synchronized(this){boolean ok=complete();RandomAccessFile f=out;out=null;f.close();if(!ok)notifyAll();}}
        if(cancelled)throw new Cancelled();
        if(diskError!=null)throw new IOException("写入失败，请检查存储空间："+text(diskError));
        if(!complete())throw new IOException("所有下载源都无法完成下载"+(lastError.isEmpty()?"":"（"+lastError+"）"));
        if(!sha256.equals(hash(part))){part.delete();throw new IOException("安装包校验失败，请重试");}
        if(!part.renameTo(target))throw new IOException("无法保存安装包");
    }
    private synchronized boolean complete(){return done.cardinality()==pieces.size();}
    private int length(int i){return (int)Math.min(pieceSize,size-(long)i*pieceSize);}
    private void resume()throws IOException{
        byte[] b=new byte[pieceSize];
        for(int i=0;i<pieces.size();i++){if(cancelled)return;int n=length(i);out.seek((long)i*pieceSize);out.readFully(b,0,n);boolean ok=pieces.get(i).equals(hash(b,n));synchronized(this){if(ok){done.set(i);progress[i]=n;}else waiting.add(i);}}
    }
    /** A free piece, or near the end a copy of one that another source is still working on; -1 when nothing is left. */
    private synchronized int next(Set<Integer> mine){
        while(!cancelled&&diskError==null&&out!=null&&!complete()){
            Integer i=waiting.poll();
            if(i==null)for(Map.Entry<Integer,Integer> e:running.entrySet())if(e.getValue()<3&&!mine.contains(e.getKey())){i=e.getKey();break;}
            if(i!=null){running.merge(i,1,Integer::sum);return i;}
            try{wait(200);}catch(InterruptedException e){return -1;}
        }
        return -1;
    }
    private synchronized void release(int i,boolean ok){
        int left=running.getOrDefault(i,1)-1;if(left>0)running.put(i,left);else running.remove(i);
        if(!ok&&!done.get(i)&&left<=0){progress[i]=0;waiting.addFirst(i);}notifyAll();
    }
    private void work(String url){
        int failures=0;boolean counted=false;Set<Integer> recent=new HashSet<>();
        try{
            while(true){
                int i=next(recent);if(i<0)return;boolean ok=false;recent.clear();recent.add(i);
                try{if(!counted){counted=true;active.incrementAndGet();}ok=fetch(url,i);failures=0;}
                catch(Rejected e){note(e);return;}
                catch(IOException|RuntimeException e){note(e);if(++failures>=3)return;}
                finally{release(i,ok);}
                if(!ok&&failures>0)try{Thread.sleep(300L*failures);}catch(InterruptedException e){return;}
            }
        }finally{if(counted)active.decrementAndGet();}
    }
    private synchronized void note(Exception e){if(!cancelled)lastError=text(e);}
    private static String text(Exception e){return e.getMessage()==null?e.getClass().getSimpleName():e.getMessage();}
    private HttpURLConnection connect(String url)throws IOException{
        HttpURLConnection c=(HttpURLConnection)new URL(url).openConnection();c.setConnectTimeout(connectTimeout);c.setReadTimeout(readTimeout);c.setUseCaches(false);
        c.setRequestProperty("User-Agent","LineFacet-Android");c.setRequestProperty("Accept-Encoding","identity");open.add(c);if(cancelled)throw new Cancelled();return c;
    }
    private boolean fetch(String url,int i)throws IOException{
        int n=length(i);long from=(long)i*pieceSize;HttpURLConnection c=connect(url);
        try{
            c.setRequestProperty("Range","bytes="+from+"-"+(from+n-1));int status=c.getResponseCode();
            if(status==200){synchronized(this){noRange.add(url);}throw new Rejected("下载源不支持分段下载");}
            if(status!=206){if(status>=400&&status<500&&status!=408&&status!=429)throw new Rejected("HTTP "+status);throw new IOException("HTTP "+status);}
            String range=c.getHeaderField("Content-Range");if(range==null||!range.startsWith("bytes "+from+"-")||!range.endsWith("/"+size))throw new Rejected("下载源的文件不一致");
            byte[] b=new byte[n];if(!read(c.getInputStream(),b,n,i))return false;
            if(!pieces.get(i).equals(hash(b,n)))throw new Rejected("下载源的内容校验失败");
            store(i,b,n);return true;
        }finally{open.remove(c);c.disconnect();}
    }
    /** False when another source has finished this piece first. */
    private boolean read(InputStream in,byte[] b,int n,int piece)throws IOException{
        int pos=0;while(pos<n){
            int k=in.read(b,pos,Math.min(32768,n-pos));if(k<0)throw new EOFException("连接中断");pos+=k;network.addAndGet(k);
            synchronized(this){if(cancelled)throw new Cancelled();if(done.get(piece))return false;progress[piece]=Math.max(progress[piece],pos);}
        }
        return true;
    }
    private synchronized void store(int i,byte[] b,int n){
        if(done.get(i)||out==null)return;
        try{out.seek((long)i*pieceSize);out.write(b,0,n);done.set(i);progress[i]=n;}catch(IOException e){diskError=e;}
    }
    /** Fallback for a server that ignores Range: read the file once from the start. */
    private void whole(String url)throws IOException{
        HttpURLConnection c=connect(url);
        try{
            if(c.getResponseCode()!=200)throw new IOException("HTTP "+c.getResponseCode());
            active.set(1);InputStream in=c.getInputStream();byte[] b=new byte[pieceSize];
            for(int i=0;i<pieces.size();i++){
                int n=length(i),pos=0;while(pos<n){int k=in.read(b,pos,n-pos);if(k<0)throw new EOFException("连接中断");pos+=k;network.addAndGet(k);if(cancelled)throw new Cancelled();synchronized(this){progress[i]=Math.max(progress[i],pos);}}
                if(!pieces.get(i).equals(hash(b,n)))throw new IOException("下载源的内容校验失败");store(i,b,n);if(diskError!=null)return;
            }
        }finally{active.set(0);open.remove(c);c.disconnect();}
    }
    private static String hash(byte[] b,int n){MessageDigest d=digest();d.update(b,0,n);return hex(d.digest());}
    static String hash(File f)throws IOException{MessageDigest d=digest();try(InputStream in=new FileInputStream(f)){byte[] b=new byte[65536];int n;while((n=in.read(b))!=-1)d.update(b,0,n);}return hex(d.digest());}
    private static MessageDigest digest(){try{return MessageDigest.getInstance("SHA-256");}catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}}
    private static String hex(byte[] a){StringBuilder s=new StringBuilder();for(byte x:a)s.append(Character.forDigit(x>>4&15,16)).append(Character.forDigit(x&15,16));return s.toString();}

    /** Reads a small text file from all addresses in parallel and returns the first good direct answer, else the newest from mirrors. */
    interface Parser<T>{T parse(String text)throws Exception;}
    static <T> T newest(List<String> urls,Parser<T> parser,Comparator<T> order,int graceMs,int limitMs)throws IOException{
        final Object lock=new Object();final List<T> found=new ArrayList<>(),direct=new ArrayList<>();final int[] left={urls.size()},missing={0};long start=System.nanoTime();
        for(int k=0;k<urls.size();k++){
            final boolean first=k==0;final String url=urls.get(k);Thread t=new Thread(()->{
                T value=null;boolean absent=false;
                try{
                    HttpURLConnection c=(HttpURLConnection)new URL(url).openConnection();c.setConnectTimeout(limitMs);c.setReadTimeout(limitMs);c.setUseCaches(false);c.setRequestProperty("User-Agent","LineFacet-Android");c.setRequestProperty("Cache-Control","no-cache");
                    try{int status=c.getResponseCode();absent=first&&status==404;if(status==200){ByteArrayOutputStream b=new ByteArrayOutputStream();byte[] a=new byte[8192];int n;InputStream in=c.getInputStream();while((n=in.read(a))!=-1){b.write(a,0,n);if(b.size()>1<<20)throw new IOException("too large");}value=parser.parse(b.toString("UTF-8"));}}finally{c.disconnect();}
                }catch(Exception ignored){}
                synchronized(lock){if(value!=null){found.add(value);if(first)direct.add(value);}if(absent)missing[0]=1;left[0]--;lock.notifyAll();}
            },"linefacet-update-check");t.setDaemon(true);t.start();
        }
        synchronized(lock){
            long firstAt=0;
            while(left[0]>0&&direct.isEmpty()){
                long now=System.nanoTime(),spent=(now-start)/1_000_000;if(!found.isEmpty()&&firstAt==0)firstAt=now;
                long wait=limitMs-spent;if(firstAt!=0)wait=Math.min(wait,graceMs-(now-firstAt)/1_000_000);if(missing[0]==1&&found.isEmpty())wait=Math.min(wait,graceMs);
                if(wait<=0||missing[0]==1&&found.isEmpty()&&spent>graceMs)break;
                try{lock.wait(wait);}catch(InterruptedException e){break;}
            }
            if(!direct.isEmpty())return direct.get(0);
            if(!found.isEmpty())return Collections.max(found,order);
            throw new IOException(missing[0]==1?"仓库还没有发布版本":"无法连接更新服务器，请检查网络");
        }
    }
}
