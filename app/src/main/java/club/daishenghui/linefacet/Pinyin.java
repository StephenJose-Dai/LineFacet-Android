package club.daishenghui.linefacet;
import java.io.*;import java.util.*;

/** Finds names from the digits of a phone keypad: 97 and 94264726 both find 张三. */
final class Pinyin {
    private static final int FIRST=0x4e00,LAST=0x9fa5;private static final String KEYS="22233344455566677778889999";
    private final String[] syllables;private final byte[] table;private final int offset;
    Pinyin(InputStream in)throws IOException{
        ByteArrayOutputStream b=new ByteArrayOutputStream();byte[] a=new byte[8192];int n;while((n=in.read(a))!=-1)b.write(a,0,n);table=b.toByteArray();int line=0;while(table[line]!='\n')line++;
        syllables=new String(table,0,line,"US-ASCII").split(" ");offset=line+1;for(int i=0;i<syllables.length;i++)syllables[i]=digits(syllables[i]);
    }
    private static String digits(String latin){StringBuilder s=new StringBuilder();for(char c:latin.toLowerCase(Locale.ROOT).toCharArray())s.append(c>='a'&&c<='z'?KEYS.charAt(c-'a'):c);return s.toString();}
    /** One entry for each Chinese character or Latin word, holding all its readings as keypad digits. */
    List<String[]> parts(String name){
        List<String[]> out=new ArrayList<>();StringBuilder word=new StringBuilder();
        for(char c:(name+" ").toCharArray()){
            boolean latin=c<128&&Character.isLetterOrDigit(c);if(latin){word.append(c);continue;}if(word.length()>0){out.add(new String[]{digits(word.toString())});word.setLength(0);}
            if(c<FIRST||c>LAST)continue;List<String> r=new ArrayList<>();for(int i=0;i<3;i++){int at=offset+((c-FIRST)*3+i)*2,v=(table[at]&255)<<8|table[at+1]&255;if(v>0&&!r.contains(syllables[v-1]))r.add(syllables[v-1]);}if(!r.isEmpty())out.add(r.toArray(new String[0]));
        }
        return out;
    }
    /** 0: no match. Higher is better: from the start of the name, and the whole name. */
    int match(String name,String typed){
        if(!typed.matches("[2-9]+"))return 0;List<String[]> p=parts(name);
        for(int from=0;from<p.size();from++){int end=follow(p,from,typed);if(end>0)return from==0?end==p.size()?3:2:1;}return 0;
    }
    /** Each part takes its first digit or all of its digits; the last one may be incomplete. Returns the part after the match, 0 for none. */
    private static int follow(List<String[]> p,int at,String typed){
        if(at==p.size())return 0;int best=0;
        for(String r:p.get(at)){
            if(r.startsWith(typed))best=Math.max(best,at+1);
            if(typed.startsWith(r)&&typed.length()>r.length())best=Math.max(best,follow(p,at+1,typed.substring(r.length())));
            if(r.length()>1&&typed.length()>1&&typed.charAt(0)==r.charAt(0))best=Math.max(best,follow(p,at+1,typed.substring(1)));
        }
        return best;
    }
}
