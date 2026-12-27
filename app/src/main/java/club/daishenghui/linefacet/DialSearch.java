package club.daishenghui.linefacet;
import android.content.Context;import org.json.JSONObject;import java.io.InputStream;import java.util.*;

/** Contacts for what is being typed on the keypad, by name (first letters or full pinyin) or number. */
final class DialSearch {
    static final class Hit {final JSONObject contact;final String number;final int score;Hit(JSONObject contact,String number,int score){this.contact=contact;this.number=number;this.score=score;}}
    private static Pinyin pinyin;
    private DialSearch(){}
    private static Pinyin pinyin(Context c){if(pinyin==null)try(InputStream in=c.getResources().openRawResource(R.raw.pinyin)){pinyin=new Pinyin(in);}catch(java.io.IOException e){throw new IllegalStateException(e);}return pinyin;}
    static List<Hit> find(Context c,String typed){return find(pinyin(c),Contacts.all(c),typed);}
    /** Best first. A name brings all numbers of the contact, the one used last in front. */
    static List<Hit> find(Pinyin p,List<JSONObject> contacts,String typed){
        List<Hit> out=new ArrayList<>();String key=Numbers.key(typed);if(key.isEmpty())return out;
        for(JSONObject o:contacts){
            int name=p.match(o.optString("name"),typed);List<String> numbers=Contacts.numbers(o);String last=o.optString("last");if(numbers.remove(last))numbers.add(0,last);
            for(String n:numbers){String k=Numbers.key(n);int s=k.equals(key)?10:k.startsWith(key)?4:key.length()>1&&k.contains(key)?1:0;s=Math.max(s,name*2);if(s>0)out.add(new Hit(o,n,s));}
        }
        Collections.sort(out,(x,y)->y.score-x.score);return out.size()>20?new ArrayList<>(out.subList(0,20)):out;
    }
}
