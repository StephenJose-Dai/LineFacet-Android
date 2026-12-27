package club.daishenghui.linefacet;
import java.util.Locale;

/** Checks an IMEI or MAC address read from the phone; some phones return placeholders. */
final class DeviceIds {
    private DeviceIds(){}
    /** The 15 digits, or null when they cannot be an IMEI. The last digit is a check digit, so a typing error is noticed. */
    static String imei(String typed){
        String s=typed.replaceAll("[\\s/-]","");if(!s.matches("[0-9]{15}")||s.matches("(.)\\1*"))return null;int sum=0;
        for(int i=0;i<15;i++){int d=s.charAt(i)-'0';if(i%2==1){d*=2;if(d>9)d-=9;}sum+=d;}return sum%10==0?s:null;
    }
    /** The phone's own number as +86..., or null. Keeps only + and digits; refuses an empty or absurd value. */
    static String phone(String typed){
        if(typed==null)return null;String s=typed.replaceAll("[\\s()\u00a0-]","").replace("\uff0b","+");
        if(!s.matches("\\+?[0-9]{5,15}")||s.replaceAll("[^0-9]","").matches("0+"))return null;return s;
    }
    /** AA:BB:CC:DD:EE:FF, or null. Android's placeholder and group addresses are refused. */
    static String mac(String typed){
        String s=typed.replaceAll("[\\s:.-]","").toUpperCase(Locale.ROOT);if(!s.matches("[0-9A-F]{12}")||s.equals("020000000000")||s.equals("000000000000")||(Integer.parseInt(s.substring(0,2),16)&1)==1)return null;
        return s.replaceAll("(..)(?=.)","$1:");
    }
}
