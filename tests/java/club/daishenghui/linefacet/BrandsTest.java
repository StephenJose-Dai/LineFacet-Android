package club.daishenghui.linefacet;
import java.util.*;

public final class BrandsTest {
    private static int count;
    private static void check(boolean ok,String what){if(!ok)throw new AssertionError(what);count++;}
    private static String name(String n){Brands.Brand b=Brands.find(n);return b==null?"":b.name;}
    public static void main(String[] args){
        for(String n:new String[]{"95588","+8695588","008695588","8695588","+86 95588"})check(name(n).equals("工商银行"),n);
        for(String n:new String[]{"10086","1008611","+8610086","10086999"})check(name(n).equals("中国移动"),n);
        // Bulk-SMS ports can end in any digits their owner likes, and anybody may write a bank's name into the text.
        for(String n:new String[]{null,"","1201","9558","955881","106980095588","1069800095588","13800095588","工商银行","95588abc","+195588","13910086000","021-95588"})check(name(n).isEmpty(),"no logo for "+n);
        Set<Long> apps=new HashSet<>();for(Brands.Brand b:Brands.all()){check(b.text.length()==1&&!b.name.isEmpty()&&Brands.find(b.number)==b,b.number);check(b.app==0||apps.add(b.app),"app used twice: "+b.name);}
        check("490154203237518".equals(DeviceIds.imei("49-015420-323751-8")),"valid IMEI");for(String s:new String[]{"","490154203237519","49015420323751","000000000000000","49015420323751a"})check(DeviceIds.imei(s)==null,"IMEI "+s);
        check("3C:22:FB:12:34:56".equals(DeviceIds.mac("3c-22-fb-12-34-56"))&&"3C:22:FB:12:34:56".equals(DeviceIds.mac("3c22fb123456")),"valid MAC");for(String s:new String[]{"","02:00:00:00:00:00","00:00:00:00:00:00","FF:FF:FF:FF:FF:FF","3C:22:FB:12:34","3C:22:FB:12:34:5G"})check(DeviceIds.mac(s)==null,"MAC "+s);
        check("+8613800138000".equals(DeviceIds.phone("+86 138 0013 8000"))&&"13800138000".equals(DeviceIds.phone("13800138000")),"valid phone");
        for(String s:new String[]{null,"","abc","+86abc","00000","1234","+1234567890123456"})check(DeviceIds.phone(s)==null,"phone "+s);
        System.out.println("Brands and device numbers: "+count+" assertions passed");
    }
}
