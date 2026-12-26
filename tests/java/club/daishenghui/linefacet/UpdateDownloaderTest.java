package club.daishenghui.linefacet;
import com.sun.net.httpserver.*;import java.io.*;import java.net.InetSocketAddress;import java.nio.file.*;import java.security.MessageDigest;import java.util.*;import java.util.concurrent.*;import java.util.concurrent.atomic.*;

public final class UpdateDownloaderTest {
    static final int PIECE=65536;static int count;static byte[] data;static List<String> pieces=new ArrayList<>();static String whole;static File dir;
    static void check(boolean ok,String what){if(!ok)throw new AssertionError(what);count++;}
    static String sha(byte[] b,int from,int n)throws Exception{MessageDigest d=MessageDigest.getInstance("SHA-256");d.update(b,from,n);StringBuilder s=new StringBuilder();for(byte x:d.digest())s.append(String.format("%02x",x));return s.toString();}
    /** kind: ok, slow, tamper, norange, drop, 404, 503, wrongsize */
    static final class Source {
        final HttpServer server;final AtomicInteger requests=new AtomicInteger();final AtomicLong sent=new AtomicLong();final String url;
        Source(String kind,int delay)throws IOException{
            server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);server.setExecutor(Executors.newCachedThreadPool(r->{Thread t=new Thread(r);t.setDaemon(true);return t;}));url="http://127.0.0.1:"+server.getAddress().getPort()+"/a.apk";
            server.createContext("/",x->{
                requests.incrementAndGet();
                try{
                    if(kind.equals("404")||kind.equals("503")){x.sendResponseHeaders(Integer.parseInt(kind),-1);return;}
                    String r=x.getRequestHeaders().getFirst("Range");int a=0,b=data.length-1,status=200;
                    if(r!=null&&!kind.equals("norange")){String[] p=r.substring(6).split("-");a=Integer.parseInt(p[0]);b=Integer.parseInt(p[1]);status=206;x.getResponseHeaders().set("Content-Range","bytes "+a+"-"+b+"/"+(kind.equals("wrongsize")?data.length+1:data.length));}
                    byte[] part=Arrays.copyOfRange(data,a,b+1);if(kind.equals("tamper"))part[part.length/2]^=1;
                    x.sendResponseHeaders(status,part.length);OutputStream o=x.getResponseBody();int limit=kind.equals("drop")?part.length/2:part.length;
                    for(int i=0;i<limit;i+=8192){if(delay>0)Thread.sleep(delay);int n=Math.min(8192,limit-i);o.write(part,i,n);o.flush();sent.addAndGet(n);}
                }catch(IOException|InterruptedException ignored){}finally{x.close();}
            });server.start();
        }
    }
    static UpdateDownloader job(File f,Source... s){List<String> u=new ArrayList<>();for(Source x:s)u.add(x.url);UpdateDownloader d=new UpdateDownloader(f,data.length,whole,PIECE,pieces,u);d.connectTimeout=2000;d.readTimeout=2000;return d;}
    static File file(String n){return new File(dir,n+".apk");}
    static void good(File f)throws Exception{check(Arrays.equals(data,Files.readAllBytes(f.toPath())),"content "+f);check(!new File(f.getPath()+".part").exists(),"part removed");}
    static String fails(UpdateDownloader d){try{d.run();return null;}catch(IOException e){return e.getMessage();}}
    public static void main(String[] z)throws Exception{
        dir=Files.createTempDirectory("update").toFile();data=new byte[PIECE*24+1234];new Random(1).nextBytes(data);
        for(int i=0;i<data.length;i+=PIECE)pieces.add(sha(data,i,Math.min(PIECE,data.length-i)));whole=sha(data,0,data.length);
        Source fast=new Source("ok",1),second=new Source("ok",2);UpdateDownloader d=job(file("a"),fast,second);d.run();good(file("a"));
        check(fast.sent.get()>PIECE*4&&second.sent.get()>PIECE*4,"both sources used");check(d.received()==d.total(),"progress complete");
        Source tamper=new Source("tamper",0),wrong=new Source("wrongsize",0),gone=new Source("404",0),busy=new Source("503",0),drop=new Source("drop",0),ok=new Source("ok",3);
        job(file("b"),tamper,wrong,gone,busy,drop,ok).run();good(file("b"));check(tamper.requests.get()==1&&wrong.requests.get()==1&&gone.requests.get()==1,"bad sources dropped at once");
        Source crawl=new Source("ok",400),quick=new Source("ok",1);long t=System.nanoTime();job(file("c"),crawl,quick).run();good(file("c"));check((System.nanoTime()-t)/1e9<2.5,"slow source does not hold the end");
        job(file("d"),new Source("norange",0)).run();good(file("d"));
        String m=fails(job(file("e"),new Source("404",0),new Source("tamper",0)));check(m!=null&&m.contains("所有下载源"),"all fail: "+m);check(!file("e").exists(),"no file after failure");
        Source half=new Source("ok",8);UpdateDownloader c=job(file("f"),half);Thread w=new Thread(()->{try{c.run();throw new AssertionError();}catch(UpdateDownloader.Cancelled e){count++;}catch(IOException e){throw new AssertionError(e);}});w.start();
        long seen=0,speed=0;while(c.received()<PIECE*8){long r=c.received();check(r>=seen,"progress grows");seen=r;speed=Math.max(speed,c.speed());Thread.sleep(50);}check(speed>200_000&&speed<2_000_000,"speed "+speed);
        c.cancel();w.join(3000);check(!w.isAlive(),"cancel is prompt");
        Source rest=new Source("ok",0);job(file("f"),rest).run();good(file("f"));check(rest.sent.get()<=data.length-PIECE*7,"resumed, sent "+rest.sent.get());
        Source unused=new Source("ok",0);job(file("f"),unused).run();check(unused.requests.get()==0,"finished file reused");
        manifest();System.out.println("UpdateDownloader: "+count+" assertions passed");System.exit(0);
    }
    static String text(int status,String body,int delay)throws IOException{
        HttpServer s=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);s.setExecutor(Executors.newCachedThreadPool());
        s.createContext("/",x->{try{Thread.sleep(delay);}catch(InterruptedException e){}byte[] b=body.getBytes("UTF-8");x.sendResponseHeaders(status,b.length==0?-1:b.length);if(b.length>0)x.getResponseBody().write(b);x.close();});s.start();return "http://127.0.0.1:"+s.getAddress().getPort()+"/";
    }
    static Integer ask(String... urls)throws IOException{return UpdateDownloader.newest(Arrays.asList(urls),Integer::parseInt,(a,b)->Integer.compare(a,b),400,1500);}
    static void manifest()throws Exception{
        check(ask(text(200,"5",0),text(200,"9",300))==5,"direct answer wins");
        check(ask(text(200,"7",5000),text(200,"5",0),text(200,"6",100))==6,"newest mirror when direct is slow");
        check(ask(text(503,"",0),text(200,"<html>",0),text(200,"4",200))==4,"bad answers ignored");
        for(String[] c:new String[][]{{"404","还没有发布"},{"503","无法连接"}})try{ask(text(Integer.parseInt(c[0]),"",0),text(404,"",0));check(false,"must fail");}catch(IOException e){check(e.getMessage().contains(c[1]),e.getMessage());}
    }
}
