package club.daishenghui.linefacet;
import android.app.ActivityManager;import android.app.usage.StorageStatsManager;import android.content.Context;import android.os.*;import android.os.storage.StorageManager;
import java.util.Locale;

/** Read on demand for the About page; nothing is stored or sent. */
final class DeviceInfo {
    final String brand,model,cpu,system,version;final long ramTotal,ramUsed,romTotal,romUsed;
    DeviceInfo(Context c){
        brand=brandName(Build.BRAND.isEmpty()?Build.MANUFACTURER:Build.BRAND);String market=first("ro.product.marketname","ro.config.marketing_name","ro.vendor.oplus.market.name","ro.vivo.market.name");model=market.isEmpty()?Build.MODEL:market+"（"+Build.MODEL+"）";
        String chip=Build.VERSION.SDK_INT>=31&&!Build.UNKNOWN.equals(Build.SOC_MODEL)?" · "+Build.SOC_MODEL:"";cpu=architecture(Build.SUPPORTED_ABIS[0])+" · "+Runtime.getRuntime().availableProcessors()+" 核"+chip;
        String[] s=system();system=s[0];version=s[1];
        ActivityManager.MemoryInfo m=new ActivityManager.MemoryInfo();((ActivityManager)c.getSystemService(Context.ACTIVITY_SERVICE)).getMemoryInfo(m);ramTotal=m.totalMem;ramUsed=m.totalMem-m.availMem;
        long total=0,free=0;
        if(Build.VERSION.SDK_INT>=26)try{StorageStatsManager x=(StorageStatsManager)c.getSystemService(Context.STORAGE_STATS_SERVICE);total=x.getTotalBytes(StorageManager.UUID_DEFAULT);free=x.getFreeBytes(StorageManager.UUID_DEFAULT);}catch(Exception ignored){}
        if(total<=0){StatFs f=new StatFs(Environment.getDataDirectory().getPath());total=f.getTotalBytes();free=f.getAvailableBytes();}
        romTotal=total;romUsed=total-free;
    }
    static String architecture(String abi){switch(abi){case "arm64-v8a":return "ARM v8（64 位）";case "armeabi-v7a":return "ARM v7（32 位）";case "x86_64":return "x86_64（64 位）";case "x86":return "x86（32 位）";default:return abi;}}
    static String brandName(String b){
        String[][] names={{"xiaomi","小米"},{"redmi","红米 Redmi"},{"poco","POCO"},{"huawei","华为"},{"honor","荣耀"},{"oppo","OPPO"},{"oneplus","一加"},{"realme","真我 realme"},{"vivo","vivo"},{"iqoo","iQOO"},{"samsung","三星"},{"meizu","魅族"},{"zte","中兴"},{"nubia","努比亚"},{"lenovo","联想"},{"motorola","摩托罗拉"},{"google","Google"},{"sony","索尼"}};
        for(String[] n:names)if(n[0].equalsIgnoreCase(b))return n[1];return b.isEmpty()?"未知":b.substring(0,1).toUpperCase(Locale.ROOT)+b.substring(1);
    }
    /** The vendor system when it identifies itself, always together with the Android version. */
    private static String[] system(){
        String android="Android "+Build.VERSION.RELEASE+"（API "+Build.VERSION.SDK_INT+"）",v;
        if(!(v=property("hw_sc.build.platform.version")).isEmpty())return new String[]{"HarmonyOS",v+" · 兼容 "+android};
        if(!(v=property("ro.mi.os.version.name")).isEmpty())return new String[]{"Xiaomi HyperOS",v.replaceFirst("^OS","")+" · "+android};
        if(!(v=property("ro.miui.ui.version.name")).isEmpty())return new String[]{"MIUI",v.replaceFirst("^V","")+" · "+android};
        if(!(v=property("ro.build.version.magic")).isEmpty())return new String[]{"MagicOS",v+" · "+android};
        if(!(v=property("ro.build.version.emui")).isEmpty())return new String[]{"EMUI",v.replaceFirst("(?i)^EmotionUI_","")+" · "+android};
        if(!(v=first("ro.build.version.oplusrom.display","ro.build.version.oplusrom","ro.build.version.opporom")).isEmpty())return new String[]{"ColorOS",v.replaceFirst("(?i)^V","")+" · "+android};
        if(!(v=property("ro.vivo.os.version")).isEmpty()){String n=property("ro.vivo.os.name");return new String[]{n.isEmpty()?"OriginOS":n,v+" · "+android};}
        return new String[]{"Android",Build.VERSION.RELEASE+"（API "+Build.VERSION.SDK_INT+"）"};
    }
    private static String first(String... keys){for(String k:keys){String v=property(k);if(!v.isEmpty())return v;}return "";}
    private static String property(String key){try{Object v=Class.forName("android.os.SystemProperties").getMethod("get",String.class).invoke(null,key);return v==null?"":v.toString().trim();}catch(Exception e){return "";}}
    /** RAM is counted in 1024s and storage in 1000s, the way phone makers label them. */
    static String size(long bytes,boolean storage){double g=storage?bytes/1e9:bytes/1073741824.0;return String.format(Locale.ROOT,g>=100?"%.0f GB":"%.1f GB",g);}
}
