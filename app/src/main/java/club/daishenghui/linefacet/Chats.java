package club.daishenghui.linefacet;
import android.content.*;import org.json.*;import java.util.*;

/** Messages grouped by number, and what has been read. */
final class Chats {
    /** One conversation; messages are newest first. */
    static final class Chat {final String key,peer;final List<JSONObject> messages=new ArrayList<>();int unread;Chat(String key,String peer){this.key=key;this.peer=peer;}JSONObject last(){return messages.get(0);}}
    /** Longest text sent as one long SMS in China. Each part holds 67 characters, a single SMS 70. */
    static final int LIMIT=500,PEOPLE=20;
    private Chats(){}
    /** The same for 13800138000, +8613800138000 and sip:13800138000@server. */
    static String key(String peer){if(Groups.is(peer))return peer;return Numbers.hidden(peer)?"":Numbers.key(peer);}
    static List<Chat> group(List<JSONObject> newestFirst,JSONObject read){
        Map<String,Chat> all=new LinkedHashMap<>();for(JSONObject o:newestFirst){String peer=Records.peer(o,true),key=key(peer);Chat c=all.get(key);if(c==null)all.put(key,c=new Chat(key,CallScreen.shortNumber(peer)));c.messages.add(o);if(Records.incoming(o)&&!o.optBoolean("read")&&time(o).compareTo(readUntil(read,key))>0)c.unread++;}
        return new ArrayList<>(all.values());
    }
    private static String time(JSONObject o){String t=o.optString("time");return t.substring(0,Math.min(19,t.length()));}
    private static String readUntil(JSONObject read,String key){String all=read.optString(" all"),one=read.optString(key);return one.compareTo(all)>0?one:all;}
    private static SharedPreferences prefs(Context c){return c.getSharedPreferences("linefacet",Context.MODE_PRIVATE);}
    private static JSONObject read;
    static synchronized JSONObject read(Context c){
        if(read!=null)return read;String s=prefs(c).getString("sms_read","");try{if(!s.isEmpty())return read=new JSONObject(Vault.open("sms_read",s));}catch(JSONException|java.security.GeneralSecurityException e){AppLog.w("短信已读状态无法读取",e);}
        // Everything from before this version counts as read.
        read=new JSONObject();try{read.put(" all",new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss",Locale.ROOT).format(new Date()));}catch(JSONException ignored){}store(c);return read;
    }
    private static void store(Context c){try{prefs(c).edit().putString("sms_read",Vault.seal("sms_read",read.toString())).apply();}catch(java.security.GeneralSecurityException e){AppLog.w("短信已读状态无法保存",e);}}
    static synchronized void markRead(Context c,Chat chat){if(chat.unread==0)return;try{read(c).put(chat.key,time(chat.last()));}catch(JSONException ignored){}chat.unread=0;store(c);}
    /** Parts of an SMS; an emoji counts as two characters. */
    static int parts(String text){int n=text.length();return n<=70?1:(n+66)/67;}
    /** The line shown for a message in the list: in a group, who wrote it, and [有人@我]. */
    static String preview(Context c,JSONObject o){
        String t=o.optString("text");if(o.optString("group").isEmpty()||o.optBoolean("event"))return t;
        String who=Records.incoming(o)?Contacts.label(c,o.optString("source")):"";if(Records.incoming(o)&&who.isEmpty())who=CallScreen.shortNumber(o.optString("source"));
        return (o.optBoolean("mention")?Lang.L("[有人@我] "):"")+(Records.incoming(o)?who+": ":"")+t;
    }
    static boolean sent(JSONObject o){return o.optString("state").contains("已受理");}
    /** The other side was offline: kept, sent again by itself when it is back (no failure). */
    static boolean sending(JSONObject o){String s=o.optString("state");return s.equals("等待应答")||s.equals("正在上传");}
    static final String QUEUED="暂时连不上服务端，恢复后自动发送";
    /** The server never answered: kept on this phone and sent by itself after login (same Call-ID). */
    static boolean queued(JSONObject o){return QUEUED.equals(o.optString("state"));}
    static boolean uploading(JSONObject o){return o.optString("state").equals("正在上传");}
    /** 16:15, 昨天 16:15, 12月24日 or 2025年12月25日. full: always with the time of day. */
    static String when(JSONObject o,String today,String yesterday,boolean full){
        String t=time(o);if(t.length()<16)return t;String day=t.substring(0,10),clock=t.substring(11,16);if(day.equals(today))return clock;if(day.equals(yesterday))return "昨天 "+clock;
        String s=Integer.parseInt(day.substring(5,7))+"月"+Integer.parseInt(day.substring(8,10))+"日";if(!day.substring(0,4).equals(today.substring(0,4)))s=day.substring(0,4)+"年"+s;return full?s+" "+clock:s;
    }
    static String when(JSONObject o,boolean full){java.text.SimpleDateFormat f=new java.text.SimpleDateFormat("yyyy-MM-dd",Locale.ROOT);Calendar c=Calendar.getInstance();String today=f.format(c.getTime());c.add(Calendar.DATE,-1);return when(o,today,f.format(c.getTime()),full);}
    /** Typed or pasted numbers, separated by commas, semicolons, spaces between numbers or lines. invalid receives what cannot be a number. */
    static List<String> numbers(String typed,List<String> invalid){
        List<String> out=new ArrayList<>();for(String part:typed.split("[,，;；、\\n]+")){part=part.trim();if(part.isEmpty())continue;String whole=Numbers.clean(part);
            // "138 0013 8000" is one number, "13800138000 13900139000" are two.
            String[] words=part.split("\\s+");boolean several=words.length>1;for(String w:words)several&=Numbers.clean(w).matches("\\+?[0-9]{7,15}");
            for(String n:several?words:new String[]{whole}){n=Numbers.clean(n);if(n.matches("[A-Za-z0-9_.+*#-]{1,64}|sip:[A-Za-z0-9_.+*#-]{1,64}@[A-Za-z0-9_.:\\[\\]-]{1,255}"))out.add(n);else invalid.add(n);}}
        return Contacts.distinct(out);
    }
}
