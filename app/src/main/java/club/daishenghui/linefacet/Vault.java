package club.daishenghui.linefacet;
import android.content.*;import android.util.Base64;import java.io.*;import java.nio.charset.StandardCharsets;import java.security.*;import javax.crypto.SecretKey;

/**
 * The key for everything stored about calls, messages, contacts, imported sounds and logs. It is random for each
 * installation and lies on disk only encrypted by a key that never leaves the Android Keystore, so copied files stay
 * unreadable, also on another phone. Public parts are called by vault.py.
 */
public final class Vault {
    private static final String ALIAS="linefacet_data",FILE="linefacet_vault",TEXT="nlmeta1:";private static Context app;private static byte[] key;
    private Vault(){}
    /** Called first by every way into the app. */
    static synchronized void use(Context c){if(app==null)app=c.getApplicationContext();}
    static synchronized byte[] key()throws GeneralSecurityException{
        if(key!=null)return key;if(app==null)throw new GeneralSecurityException("密钥尚未准备好");
        try{
            SharedPreferences p=app.getSharedPreferences(FILE,Context.MODE_PRIVATE);String saved=p.getString("key",null);SecretKey guard=CredentialStore.key(ALIAS,saved==null);
            // The Keystore answered, but its key is gone, e.g. after copying the app to another phone: nothing can open the old data any more.
            if(guard==null){p.edit().putString("lost",saved).remove("key").commit();saved=null;guard=CredentialStore.key(ALIAS,true);AppLog.e("系统密钥已丢失，旧的加密内容无法再打开",null);}
            if(saved!=null)return key=Base64.decode(PasswordCipher.open(guard,ALIAS,saved),Base64.NO_WRAP);
            byte[] fresh=NlCrypt.random(32);if(!p.edit().putString("key",PasswordCipher.seal(guard,ALIAS,Base64.encodeToString(fresh,Base64.NO_WRAP))).commit())throw new GeneralSecurityException("密钥无法保存");return key=fresh;
        }catch(GeneralSecurityException e){throw e;}catch(Exception e){throw new GeneralSecurityException("系统密钥库不可用："+e.getClass().getSimpleName(),e);}
    }
    private static String text(byte[] b){return Base64.encodeToString(b,Base64.NO_WRAP);}
    private static byte[] bytes(String s){return Base64.decode(s,Base64.NO_WRAP);}
    public static String encrypt(String nonce,String data,String aad)throws GeneralSecurityException{return text(NlCrypt.encrypt(key(),bytes(nonce),bytes(data),bytes(aad)));}
    public static String decrypt(String nonce,String data,String aad)throws GeneralSecurityException{return text(NlCrypt.decrypt(key(),bytes(nonce),bytes(data),bytes(aad)));}
    public static String seal(String name,String s)throws GeneralSecurityException{return TEXT+text(NlCrypt.seal(key(),name,s.getBytes(StandardCharsets.UTF_8)));}
    /** Text from versions before 26.12.270032 is returned as it is. */
    public static String open(String name,String s)throws GeneralSecurityException{if(!s.startsWith(TEXT))return s;byte[] b;try{b=bytes(s.substring(TEXT.length()));}catch(IllegalArgumentException e){throw new GeneralSecurityException("加密内容格式无效",e);}return new String(NlCrypt.open(key(),name,b),StandardCharsets.UTF_8);}
    static boolean sealed(String s){return s.startsWith(TEXT);}

    /** Converts what older versions stored unencrypted. Interrupted work continues with the next start. */
    static void protect(Context c){Contacts.protect(c);new Thread(()->ToneLibrary.protect(c.getApplicationContext()),"linefacet-protect").start();}
    static byte[] read(File f)throws IOException{try(InputStream in=new FileInputStream(f)){return NlCrypt.all(in,256L<<20);}}
    /** Complete or not at all. */
    static void write(File f,byte[] data)throws IOException{
        File part=new File(f.getPath()+".part");try{try(FileOutputStream out=new FileOutputStream(part)){out.write(data);out.getFD().sync();}if(!part.renameTo(f))throw new IOException("无法保存文件");}finally{part.delete();}
    }
}
