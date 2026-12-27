package club.daishenghui.linefacet;
import java.util.*;

public final class BingPhotosTest {
    private static int count;
    private static void check(boolean ok,String what){if(!ok)throw new AssertionError(what);count++;}
    public static void main(String[] args){
        check("GreenlandAurora".equals(BingPhotos.key("/th?id=OHR.GreenlandAurora_ZH-CN4310467098")),"key");
        check(BingPhotos.key("/th?id=OHR.Hamnoy_JA-JP6367932792").equals(BingPhotos.key("/th?id=OHR.Hamnoy_EN-US3177203529")),"same photo in two markets");
        for(String bad:new String[]{"","https://evil.example/x.jpg","/th?id=OHR.A_B&x=1","/th?id=OHR.../../x_1"})check(BingPhotos.key(bad)==null,"rejected "+bad);
        check(BingPhotos.url("https://www.bing.com","/th?id=OHR.A_EN-US1",1080,1920).equals("https://www.bing.com/th?id=OHR.A_EN-US1_UHD.jpg&w=1080&h=1920&rs=1&c=4"),"url");
        List<String> have=Arrays.asList("a","b","c","d"),shown=new ArrayList<>();Random r=new Random(1);
        for(int i=0;i<4;i++){String s=BingPhotos.pick(have,shown,r);check(!shown.contains(s),"no repeat");shown.add(s);}
        for(int i=0;i<8;i++){String s=BingPhotos.pick(have,shown,r);check(s.equals(shown.get(shown.size()-4)),"oldest first");shown.add(s);}
        check(BingPhotos.pick(new ArrayList<>(),shown,r)==null,"nothing available");System.out.println("BingPhotos: "+count+" assertions passed");
    }
}
