package club.daishenghui.linefacet;
import android.content.*;import org.json.*;import java.util.*;

/** The user's own rules against unwanted calls and messages on this phone, in addition to those of the server. The engine applies them. */
final class Blocker {
    static final String ON="block_on",CALLS="block_calls",SMS="block_sms",HIDDEN="block_hidden",STRANGERS="block_strangers",NUMBERS="block_numbers",WORDS="block_words";
    private Blocker(){}
    private static SharedPreferences prefs(Context c){return c.getSharedPreferences("linefacet",Context.MODE_PRIVATE);}
    static boolean is(Context c,String key){return prefs(c).getBoolean(key,key.equals(ON)||key.equals(CALLS)||key.equals(SMS));}
    static void set(Context c,String key,boolean on){prefs(c).edit().putBoolean(key,on).apply();send(c);}
    static List<String> list(Context c,String key){List<String> out=new ArrayList<>();try{JSONArray a=new JSONArray(prefs(c).getString(key,"[]"));for(int i=0;i<a.length();i++)out.add(a.getString(i));}catch(JSONException ignored){}return out;}
    private static void store(Context c,String key,List<String> values){prefs(c).edit().putString(key,new JSONArray(values).toString()).apply();send(c);}
    /** Digits, optionally with * for any further digits, such as 400*. Null when it cannot be a rule. */
    static String rule(String typed){String s=Numbers.key(typed);return s.matches("[+]?[0-9A-Za-z_.*#-]{1,64}")&&s.matches(".*[0-9A-Za-z].*")?s:null;}
    /** False when it is already there. */
    static boolean add(Context c,String key,String value){List<String> l=list(c,key);if(l.contains(value))return false;l.add(value);store(c,key,l);return true;}
    static void remove(Context c,String key,String value){List<String> l=list(c,key);if(l.remove(value))store(c,key,l);}
    /** Only rules for exactly this number, not patterns that happen to cover it. */
    static boolean listed(Context c,String peer){return list(c,NUMBERS).contains(Numbers.key(peer));}
    /** Everything the engine needs; contacts are never treated as strangers. */
    static JSONObject rules(Context c){
        JSONObject o=new JSONObject();try{for(String k:new String[]{ON,CALLS,SMS,HIDDEN,STRANGERS})o.put(k.substring(6),is(c,k));o.put("numbers",new JSONArray(list(c,NUMBERS))).put("words",new JSONArray(list(c,WORDS)));
            JSONArray known=new JSONArray();for(JSONObject x:Contacts.all(c))for(String n:Contacts.numbers(x))known.put(Numbers.key(n));o.put("contacts",known);}catch(JSONException e){throw new IllegalStateException(e);}return o;
    }
    static void send(Context c){PhoneService s=PhoneService.instance;if(s!=null)s.command("block",new JSONArray().put(rules(c)));}
}
