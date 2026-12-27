package club.daishenghui.linefacet;
import java.util.*;

/**
 * Service numbers of well-known institutions. Only the sender's number counts, never the text of a message:
 * anybody can write 【工商银行】 into a message, and a logo beside it would make a scam look genuine.
 */
final class Brands {
    static final class Brand {
        /** app: number of the institution's official app in the App Store, the source of its logo; 0 when there is none. */
        final String number,name,text;final int color;final long app;
        Brand(String number,String name,String text,int color,long app){this.number=number;this.name=name;this.text=text;this.color=0xff000000|color;this.app=app;}
    }
    private static final Map<String,Brand> ALL=new HashMap<>();
    private static void add(String number,String name,String text,int color,long app){ALL.put(number,new Brand(number,name,text,color,app));}
    static{
        // Banks
        add("95588","工商银行","工",0xc7000b,423514795L);add("95533","建设银行","建",0x0066b3,391965015L);add("95599","农业银行","农",0x009882,515651240L);add("95566","中国银行","中",0xb81c22,399608199L);
        add("95559","交通银行","交",0x1d2088,337876534L);add("95580","邮储银行","邮",0x007f3e,493489515L);add("95555","招商银行","招",0xc8152d,392899425L);add("95558","中信银行","信",0xd7000f,422844108L);
        add("95595","光大银行","光",0x6a1685,447733826L);add("95568","民生银行","民",0x0f7bbf,523091708L);add("95528","浦发银行","浦",0x0a3a82,471855847L);add("95561","兴业银行","兴",0x004186,433592972L);
        add("95577","华夏银行","华",0xe60012,1473728816L);add("95508","广发银行","广",0xc7161d,1121886234L);add("95511","中国平安","平",0xf05a23,1085016815L);
        add("95526","北京银行","京",0xd7000f,0);add("95594","上海银行","沪",0x1b3f8b,0);add("95574","宁波银行","甬",0xf39800,0);add("95541","渤海银行","渤",0x005bac,0);add("95516","中国银联","联",0x00508e,600273928L);
        // Carriers
        add("10086","中国移动","移",0x0085d0,583700738L);add("10010","中国联通","联",0xe60012,416457422L);add("10000","中国电信","电",0x0066b3,513836029L);
        // Payment, shopping
        add("95188","支付宝","支",0x1677ff,333206289L);add("95118","京东","京",0xe1251b,414245413L);
        // Delivery
        add("95338","顺丰速运","顺",0x222222,899529698L);add("95311","中通快递","中",0x1e5fd6,713517954L);add("95554","圆通速递","圆",0x5b2d90,997202015L);add("95543","申通快递","申",0xe8611a,6450159953L);
        add("95546","韵达快递","韵",0xd9a400,1449217869L);add("950616","京东快递","京",0xe1251b,1550540905L);add("11183","邮政 EMS","邮",0x00693e,1242727213L);
        // Travel, insurance, public services
        add("12306","铁路 12306","铁",0x1b6fc2,564818797L);add("95583","中国国航","航",0xc30d23,361964929L);add("95530","东方航空","东",0x003a7d,419275564L);add("95539","南方航空","南",0x0f7dc2,460310138L);
        add("95519","中国人寿","寿",0x007a4d,765577833L);add("95518","中国人保","保",0xd7000f,710189980L);add("95500","太平洋保险","太",0x0a56a5,956403465L);
        add("95598","国家电网","电",0x00706b,1438998315L);add("12123","交管 12123","交",0x1a5fd0,1039727169L);
    }
    /** These also send from their own number with digits added, such as 1008611. */
    private static final List<String> EXTENDED=Arrays.asList("10086","10010","10000");
    private Brands(){}
    static Collection<Brand> all(){return ALL.values();}
    /** number: digits as shown to the user, optionally with the country code of China. Null for everything else. */
    static Brand find(String number){
        String n=number==null?"":number.replaceAll("[\\s-]","");for(String code:new String[]{"+86","0086"})if(n.startsWith(code)){n=n.substring(code.length());break;}
        Brand b=ALL.get(n);if(b==null&&n.startsWith("86"))b=ALL.get(n.substring(2));if(b!=null)return b;
        if(n.matches("[0-9]{6,10}"))for(String s:EXTENDED)if(n.startsWith(s))return ALL.get(s);return null;
    }
}
