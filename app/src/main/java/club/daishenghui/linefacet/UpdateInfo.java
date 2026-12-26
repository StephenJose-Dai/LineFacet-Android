package club.daishenghui.linefacet;
import org.json.*;import java.util.*;import java.util.regex.*;

/** Contents of update.json, which the release workflow attaches to every GitHub release. */
final class UpdateInfo {
    static final String MANIFEST="update.json";
    private static final Pattern VERSION=Pattern.compile("[Vv]?(\\d{2})\\.(\\d{1,2})\\.(\\d{1,6})(?:-[A-Za-z0-9]+)?");
    static final class Apk {String abi,name,sha256;long size;int pieceSize;final List<String> pieces=new ArrayList<>();}
    final String version,notes,repo;final int code;final List<Apk> files=new ArrayList<>();final List<String> mirrors=new ArrayList<>();private final String source;
    private UpdateInfo(String text,String repo)throws JSONException{
        source=text;this.repo=repo;JSONObject o=new JSONObject(text);version=o.getString("version");notes=o.optString("notes");code=code(version);
        if(o.getInt("schema")!=1||code<=0||o.getInt("versionCode")!=code)throw new JSONException("版本信息无效");
        JSONArray m=o.optJSONArray("mirrors");for(int i=0;m!=null&&i<m.length();i++)mirrors.add(m.getString(i));
        JSONArray a=o.getJSONArray("files");
        for(int i=0;i<a.length();i++){
            JSONObject f=a.getJSONObject(i);Apk x=new Apk();x.abi=f.getString("abi");x.name=f.getString("name");x.size=f.getLong("size");x.sha256=f.getString("sha256");x.pieceSize=f.getInt("pieceSize");
            JSONArray p=f.getJSONArray("pieces");for(int k=0;k<p.length();k++)x.pieces.add(p.getString(k));
            if(!validName(x.name)||x.size<=0||x.size>1L<<30||x.pieceSize<65536||x.pieceSize>8<<20||x.pieces.size()!=(x.size+x.pieceSize-1)/x.pieceSize||!x.sha256.matches("[0-9a-f]{64}"))throw new JSONException("安装包信息无效");
            files.add(x);
        }
    }
    static UpdateInfo parse(String text,String repo)throws JSONException{return new UpdateInfo(text,repo);}
    String text(){return source;}
    static boolean validName(String name){return name!=null&&name.matches("[A-Za-z0-9_][A-Za-z0-9._-]{0,120}\\.apk");}
    /** Must match version_code() in tools/release.py and versionCodeOf in app/build.gradle. Returns 0 when invalid. */
    static int code(String version){
        Matcher m=VERSION.matcher(version);if(!m.matches())return 0;int year=Integer.parseInt(m.group(1)),month=Integer.parseInt(m.group(2));
        return month<1||month>12?0:(year*12+month)*1000000+Integer.parseInt(m.group(3));
    }
    /** The smallest package for this device, or the universal one. */
    Apk choose(String[] abis){for(String abi:abis)for(Apk f:files)if(f.abi.equals(abi))return f;for(Apk f:files)if(f.abi.equals("universal"))return f;return null;}
    /** Direct GitHub first, then every mirror as a prefix of the same address. */
    static List<String> sources(String url,Collection<String> mirrors){
        LinkedHashSet<String> out=new LinkedHashSet<>();out.add(url);
        for(String m:mirrors)if(m.matches("https://[A-Za-z0-9.-]+(/[A-Za-z0-9._/-]*)?"))out.add(m.replaceAll("/+$","")+"/"+url);
        return new ArrayList<>(out);
    }
    static String latestManifest(String repo){return "https://github.com/"+repo+"/releases/latest/download/"+MANIFEST;}
    String url(Apk f){return "https://github.com/"+repo+"/releases/download/"+version+"/"+f.name;}
}
