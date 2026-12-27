package club.daishenghui.linefacet;
import java.io.*;import java.util.*;

/** Arguments: path of pinyin.bin. Prints "key" lines for comparison with blocking.py when a second argument is given. */
public final class DialTest {
    private static int count;
    private static void check(boolean ok,String what){if(!ok)throw new AssertionError(what);count++;}
    public static void main(String[] args)throws Exception{
        if(args.length>1){PrintStream out=new PrintStream(System.out,true,"UTF-8");for(String s:args[1].split("\\|",-1))out.println(Numbers.key(s));return;}
        Pinyin p;try(InputStream in=new FileInputStream(args[0])){p=new Pinyin(in);}
        for(String t:new String[]{"97","9","94264726","942","9426","972"})check(p.match("张三",t)>0,"张三 "+t);check(p.match("张三","97")==3,"whole name");check(p.match("张三丰","97")==2,"start of name");check(p.match("老张三","97")==1,"inside the name");
        for(String t:new String[]{"","96","1","0","979","97*","+97"})check(p.match("张三",t)==0,"no match "+t);
        check(p.match("曾国藩","943")>0&&p.match("单田芳","742")>0&&p.match("重庆火锅","24")>0&&p.match("吕布","52")>0&&p.match("吕布","5828")>0,"several readings and ü");
        check(p.match("Tom Smith","87")==3&&p.match("Tom Smith","866")>0&&p.match("Tom Smith","76484")>0&&p.match("王经理A","9552")>0,"latin letters");check(p.match("","2")==0&&p.match("😀","2")==0,"nothing to match");
        long from=System.nanoTime();for(int i=0;i<2000;i++)p.match("欧阳某某"+i,"682");check((System.nanoTime()-from)/1e6<1500,"fast enough for 2000 contacts");

        for(String s:new String[]{"13800138000","+8613800138000","008613800138000","8613800138000","013800138000","138 0013 8000","138-0013-8000","sip:+8613800138000@NexusLink","SIP:13800138000@10.0.0.1"})check(Numbers.key(s).equals("13800138000"),s+" "+Numbers.key(s));
        check(Numbers.key("0081 90-1234-5678").equals("+819012345678")&&Numbers.key("+819012345678").equals("+819012345678"),"abroad");check(Numbers.key("+862166668888").equals("02166668888")&&Numbers.key("+861088886666").equals("01088886666")&&Numbers.key("+864008001234").equals("4008001234")&&Numbers.key("02166668888").equals("02166668888")&&Numbers.key("1202").equals("1202")&&Numbers.key("8612").equals("8612")&&Numbers.key("+8695588").equals("95588"),"short numbers");
        check(Numbers.clean("+81 (90) 1234-5678").equals("+819012345678")&&Numbers.clean(" sip:1202@host-1.lan ").equals("sip:1202@host-1.lan"),"clean");check(Numbers.hidden("anonymous")&&Numbers.hidden("sip:Anonymous@anonymous.invalid")&&Numbers.hidden("")&&!Numbers.hidden("1202"),"hidden");

        check(Countries.of("+819012").equals("日本")&&Countries.of("0081").equals("日本")&&Countries.of("+85212").equals("中国香港")&&Countries.of("+7999").contains("俄罗斯")&&Countries.of("+99").isEmpty()&&Countries.of("021666").isEmpty()&&Countries.of("").isEmpty(),"country names");
        check(Countries.apply("81","").equals("+81")&&Countries.apply("81","09012345678").equals("+819012345678")&&Countries.apply("39","0612345").equals("+390612345")&&Countries.apply("82","+819012").equals("+829012")&&Countries.apply("82","+81").equals("+82"),"country choice");
        Set<String> codes=new HashSet<>();for(String[] c:Countries.ALL)check(codes.add(c[0])&&c[0].matches("[1-9][0-9]{0,2}"),"code "+c[0]);System.out.println("Dialling: "+count+" assertions passed");
    }
}
