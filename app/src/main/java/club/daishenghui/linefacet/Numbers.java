package club.daishenghui.linefacet;

/** The same number is written in several ways: 138 0013 8000, +8613800138000 and 008613800138000. */
final class Numbers {
    private Numbers(){}
    /** 1202 for sip:1202@server; other text unchanged. */
    static String user(String peer){String s=peer.replaceFirst("(?i)^sips?:","");int at=s.indexOf('@');return at>0?s.substring(0,at):s;}
    /** Typed or pasted text as it is dialled: without spaces, hyphens and brackets. SIP addresses stay as they are. */
    static String clean(String typed){String s=typed.trim();return s.contains("@")||s.matches("(?i)sips?:.*")?s:s.replaceAll("[\\s()（）\\u00a0\\u2010-\\u2015-]","").replace('＋','+');}
    /** Equal for all ways to write one number. Must match key() in blocking.py. */
    static String key(String peer){
        String s=clean(user(clean(peer)));if(s.matches("00[1-9][0-9]{6,}"))s="+"+s.substring(2);
        if(s.matches("\\+86[0-9*]{3,}")){s=s.substring(3);if(s.matches("(10[0-9]|(?!400|800)[2-9][0-9]{2})[0-9]{7,8}"))s="0"+s;}else if(s.matches("861[3-9][0-9]{9}"))s=s.substring(2);
        return s.matches("01[3-9][0-9]{9}")?s.substring(1):s;
    }
    /** Name of an exported recording: 年月日时分秒-主叫-被叫. Characters that file systems reject become _. */
    static String recording(String time,boolean incoming,String account,String target){String me=name(account),other=name(target);return time.substring(0,Math.min(19,time.length())).replaceAll("[^0-9]","")+"-"+(incoming?other+"-"+me:me+"-"+other);}
    private static String name(String peer){String s=user(peer).replaceAll("[^A-Za-z0-9+.]","_");return s.isEmpty()?"unknown":s.substring(0,Math.min(64,s.length()));}
    /** Police, fire, ambulance, traffic accidents, rescue at sea, coast guard, and 112. */
    static boolean emergency(String peer){return key(peer).matches("110|112|119|120|122|12395|95110|911|999|000|08|118|995|996|997|998");}
    /** Notifications the server sends from a fixed sender; the user cannot reply to these. */
    static boolean system(String peer){return user(peer).trim().equalsIgnoreCase("missed-calls");}
    /** The caller withheld the number. */
    static boolean hidden(String peer){return user(peer).trim().toLowerCase(java.util.Locale.ROOT).matches("|anonymous|unknown|unavailable|restricted|private|withheld");}
}
