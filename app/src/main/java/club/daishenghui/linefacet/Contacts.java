package club.daishenghui.linefacet;
import android.content.*;import org.json.*;import java.util.*;

/** Contacts saved in this app, each with one or more numbers, and optionally a picture ("avatar"), a ringtone ("ring"), a waiting tone ("wait") and the DETAILS. Shared by the call screen, notifications and lists. */
final class Contacts {
    private Contacts(){}
    private static SharedPreferences prefs(Context c){return c.getSharedPreferences("linefacet",Context.MODE_PRIVATE);}
    /** The key could not be used just now. Saving would then replace the whole list, so it is refused. */
    private static boolean locked;
    private static JSONArray read(Context c){
        String s=prefs(c).getString("contacts","[]");locked=false;try{return new JSONArray(Vault.open("contacts",s));}catch(JSONException e){return new JSONArray();}
        catch(java.security.GeneralSecurityException e){
            AppLog.e("联系人无法解密",e);try{Vault.key();}catch(java.security.GeneralSecurityException later){locked=true;return new JSONArray();}
            prefs(c).edit().putString("contacts_unreadable",s).remove("contacts").apply();return new JSONArray();// Another phone's key: this can never be opened here.
        }
    }
    private static void write(Context c,JSONArray a){
        if(!locked)try{prefs(c).edit().putString("contacts",Vault.seal("contacts",a.toString())).apply();Blocker.send(c);ContactsSync.changed(c);return;}catch(java.security.GeneralSecurityException e){AppLog.e("联系人无法保存",e);}PhoneService.problem="系统密钥库暂时不可用，联系人没有保存";
    }
    /** The whole list, as the contacts sync left it. */
    static void replace(Context c,List<JSONObject> list){write(c,new JSONArray(list));Avatars.prune(c,list);}
    /** Saves this one contact (same id) as it is now. */
    static void keep(Context c,JSONObject one){List<JSONObject> list=all(c);for(int i=0;i<list.size();i++)if(list.get(i).optString("id").equals(one.optString("id")))list.set(i,one);write(c,new JSONArray(list));}
    /** Each extension has its own contacts: signing in with another one puts the current list aside and takes out that
     *  extension's (the list from before belongs to the first extension that signs in). Nothing is uploaded for the wrong one. */
    static synchronized void useAccount(Context c,String account){
        SharedPreferences p=prefs(c);String owner=p.getString("contacts_owner","");if(account.isEmpty()||account.equals(owner))return;
        SharedPreferences.Editor e=p.edit().putString("contacts_owner",account);
        if(!owner.isEmpty()){
            String mine=p.getString("contacts",""),theirs=p.getString("contacts@"+account,"");
            if(mine.isEmpty())e.remove("contacts@"+owner);else e.putString("contacts@"+owner,mine);
            if(theirs.isEmpty())e.remove("contacts");else e.putString("contacts",theirs);
            e.remove("contacts@"+account);SettingsSync.forget(c);
        }
        e.commit();indexed=null;ContactsSync.changed(c);
    }
    static String account(Context c){SharedPreferences p=prefs(c);String u=p.getString("user",""),h=p.getString("host","");return u.isEmpty()?"":(u+"@"+h).toLowerCase(Locale.ROOT);}
    /** Encrypts the list of versions before 26.12.270032. */
    static void protect(Context c){String s=prefs(c).getString("contacts","");if(!s.isEmpty()&&!Vault.sealed(s))write(c,read(c));}
    /** Sorted by name. Entries from older versions get an id on first use. */
    static List<JSONObject> all(Context c){
        JSONArray a=read(c);List<JSONObject> out=new ArrayList<>();boolean changed=false;
        for(int i=0;i<a.length();i++){JSONObject o=a.optJSONObject(i);if(o==null)continue;if(o.optString("id").isEmpty())try{o.put("id",UUID.randomUUID().toString());changed=true;}catch(JSONException ignored){}out.add(o);}
        if(changed)write(c,new JSONArray(out));java.text.Collator order=java.text.Collator.getInstance(Locale.CHINA);Collections.sort(out,(x,y)->order.compare(x.optString("name"),y.optString("name")));return out;
    }
    /** Older versions stored a single "number". */
    static List<String> numbers(JSONObject o){
        List<String> out=new ArrayList<>();JSONArray a=o.optJSONArray("numbers");if(a!=null)for(int i=0;i<a.length();i++){String n=a.optString(i);if(!n.isEmpty())out.add(n);}if(out.isEmpty()&&!o.optString("number").isEmpty())out.add(o.optString("number"));return out;
    }
    static boolean sameNumber(String a,String b){String x=Numbers.key(a);return a.equals(b)||!x.isEmpty()&&x.equals(Numbers.key(b));}
    /** Keeps the order and drops repeats, so 1202 and sip:1202@server count once. */
    static List<String> distinct(Collection<String> in){List<String> out=new ArrayList<>();for(String n:in){boolean known=false;for(String o:out)known|=sameNumber(o,n);if(!known)out.add(n);}return out;}
    /** Adds a contact when id is empty, otherwise changes that one. Returns its id. */
    static String save(Context c,String id,String name,Collection<String> numbers){
        try{List<JSONObject> list=all(c);JSONObject o=null;for(JSONObject x:list)if(x.optString("id").equals(id))o=x;if(o==null){o=new JSONObject().put("id",UUID.randomUUID().toString());list.add(o);}
            List<String> n=distinct(numbers);o.put("name",name).put("numbers",new JSONArray(n)).put("number",n.isEmpty()?"":n.get(0));write(c,new JSONArray(list));return o.optString("id");}catch(JSONException e){throw new IllegalStateException(e);}
    }
    /** Optional details: key, name, hint. */
    static final String[][] DETAILS={{"company","公司","就职公司"},{"title","职位","职位或部门"},{"email","邮箱","name@example.com"},{"address","住址","省市区、街道、门牌号"},{"website","博客或网站","https://"},{"birthday","生日","例如 1990-05-20"},{"note","备注","其他需要记住的信息"}};
    static String details(JSONObject o){StringBuilder s=new StringBuilder();for(String[] d:DETAILS)s.append(o.optString(d[0])).append(' ');return s.toString();}
    /** One line under the numbers. */
    static String work(JSONObject o){String c=o.optString("company"),t=o.optString("title");return c.isEmpty()||t.isEmpty()?c+t:c+" · "+t;}
    /** Changes the picture, sounds and details of one contact. Empty values remove them. */
    static void style(Context c,String id,Map<String,String> values){
        try{List<JSONObject> list=all(c);for(JSONObject o:list)if(o.optString("id").equals(id))for(Map.Entry<String,String> e:values.entrySet())if(e.getValue().isEmpty())o.remove(e.getKey());else o.put(e.getKey(),e.getValue());write(c,new JSONArray(list));Avatars.prune(c,list);}catch(JSONException e){throw new IllegalStateException(e);}
    }
    /** The contact's own sound of this kind (ToneLibrary.RING or WAIT), or "" to use the one from the settings. */
    static String tone(Context c,String peer,String kind){JSONObject o=find(c,peer);String id=o==null?"":o.optString(kind);return ToneLibrary.exists(c,id)?id:"";}
    /** Other contacts with this name. id: the contact being edited, or "". */
    static List<JSONObject> named(Context c,String name,String id){List<JSONObject> out=new ArrayList<>();for(JSONObject o:all(c))if(!o.optString("id").equals(id)&&o.optString("name").trim().equalsIgnoreCase(name.trim()))out.add(o);return out;}
    /** Adds the numbers to target; the contact being edited, if any, is absorbed by it. */
    static void merge(Context c,JSONObject target,String edited,Collection<String> numbers){List<String> all=numbers(target);all.addAll(numbers);save(c,target.optString("id"),target.optString("name"),all);if(!edited.isEmpty()&&!edited.equals(target.optString("id")))delete(c,Collections.singletonList(edited));}
    /** Remembered so that the number used last is offered first. */
    static void used(Context c,String number){try{List<JSONObject> list=all(c);for(JSONObject o:list)for(String n:numbers(o))if(sameNumber(n,number)){o.put("last",n);write(c,new JSONArray(list));return;}}catch(JSONException ignored){}}
    static int delete(Context c,Collection<String> ids){List<JSONObject> list=all(c),kept=new ArrayList<>();for(JSONObject o:list)if(!ids.contains(o.optString("id")))kept.add(o);write(c,new JSONArray(kept));Avatars.prune(c,kept);return list.size()-kept.size();}
    private static String indexed;private static Map<String,JSONObject> index;
    /** Called several times a second during a call, so the list is read again only after a change. Do not change the result. */
    static synchronized JSONObject find(Context c,String peer){
        String now=prefs(c).getString("contacts","[]");if(!now.equals(indexed)){index=new HashMap<>();for(JSONObject o:all(c))for(String n:numbers(o)){String k=Numbers.key(n);if(!k.isEmpty()&&!index.containsKey(k))index.put(k,o);}indexed=now;}
        return index.get(Numbers.key(peer));
    }
    /** The saved name, or "" when the number is not a contact. */
    static String name(Context c,String peer){JSONObject o=find(c,peer);return o==null?"":o.optString("name");}
    /** The saved name, otherwise the institution this service number belongs to, otherwise "". */
    static String label(Context c,String peer){if(Groups.is(peer))return Groups.title(peer);String n=name(c,peer);if(!n.isEmpty())return n;Brands.Brand b=Brands.find(CallScreen.shortNumber(peer));return b==null?"":b.name;}
    static String nameOrNumber(Context c,String peer){if(Numbers.system(peer))return "未接来电";String meeting=Conference.title(peer);if(meeting!=null)return meeting;String n=label(c,peer);return n.isEmpty()?Numbers.hidden(peer)?"未知号码":CallScreen.shortNumber(peer):n;}
}
