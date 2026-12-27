package club.daishenghui.linefacet;
import java.util.*;import java.util.regex.*;

/** Rules for Bing's daily photos. No Android dependency. */
final class BingPhotos {
    private static final Pattern BASE=Pattern.compile("/th\\?id=OHR\\.([A-Za-z0-9-]+)_[A-Za-z0-9_-]+");
    private BingPhotos(){}
    /** The photo's own name, equal in every market, or null when the address is not a daily photo. */
    static String key(String base){Matcher m=BASE.matcher(base);return m.matches()?m.group(1):null;}
    /** Cropped by Bing from the original, which has no watermark; the ready-made 1920x1200 files do have one. */
    static String url(String host,String base,int width,int height){return host+base+"_UHD.jpg&w="+width+"&h="+height+"&rs=1&c=4";}
    static String list(String host,String market,int skip){return host+"/HPImageArchive.aspx?format=js&idx="+skip+"&n=8&mkt="+market;}
    /** A photo not shown before; when all have been shown, the one shown longest ago. shown is oldest first. */
    static String pick(Collection<String> available,List<String> shown,Random random){
        List<String> fresh=new ArrayList<>(available);fresh.removeAll(shown);if(!fresh.isEmpty())return fresh.get(random.nextInt(fresh.size()));
        String best=null;int at=Integer.MAX_VALUE;for(String s:available){int i=shown.lastIndexOf(s);if(i<at){at=i;best=s;}}return best;
    }
}
