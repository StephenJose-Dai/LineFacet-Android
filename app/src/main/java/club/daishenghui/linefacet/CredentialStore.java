package club.daishenghui.linefacet;
import android.content.Context;import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;import android.security.keystore.KeyProperties;
import java.security.GeneralSecurityException;import java.security.KeyStore;
import javax.crypto.KeyGenerator;import javax.crypto.SecretKey;

/** Remembered SIP password: ciphertext in private preferences, non-exportable AES key in Android Keystore. */
final class CredentialStore {
    private static final String STORE="AndroidKeyStore",ALIAS="linefacet_sip_password",FILE="linefacet_credentials";
    private CredentialStore(){}
    private static SharedPreferences prefs(Context c){return c.getSharedPreferences(FILE,Context.MODE_PRIVATE);}
    /** The password is only ever released for the server, realm and user it was entered for. */
    static String account(String host,String domain,String user){return host+"\n"+domain+"\n"+user;}
    static boolean has(Context c){return prefs(c).contains("sealed");}
    static boolean save(Context c,String account,String password){
        for(int attempt=0;attempt<2;attempt++){
            try{
                String sealed=PasswordCipher.seal(key(true),account,password);
                if(prefs(c).edit().putString("account",account).putString("sealed",sealed).commit())return true;
            }catch(Exception e){android.util.Log.w("LineFacet","密码加密保存失败："+e.getClass().getSimpleName());}
            clear(c);// Never leave an older password behind; a damaged key is recreated on the second attempt.
        }
        return false;
    }
    /** Returns null when nothing is saved for this account; throws when the saved text cannot be decrypted. */
    static String load(Context c,String account)throws GeneralSecurityException{
        SharedPreferences p=prefs(c);String sealed=p.getString("sealed",null);
        if(sealed==null||!account.equals(p.getString("account","")))return null;
        try{
            SecretKey key=key(false);if(key==null)throw new GeneralSecurityException("密钥不存在");
            return PasswordCipher.open(key,account,sealed);
        }catch(GeneralSecurityException e){throw e;}catch(Exception e){throw new GeneralSecurityException(e);}
    }
    static void clear(Context c){
        prefs(c).edit().clear().commit();
        try{KeyStore s=KeyStore.getInstance(STORE);s.load(null);s.deleteEntry(ALIAS);}catch(Exception e){android.util.Log.w("LineFacet","密钥删除失败："+e.getClass().getSimpleName());}
    }
    private static SecretKey key(boolean create)throws Exception{
        KeyStore s=KeyStore.getInstance(STORE);s.load(null);
        SecretKey existing=(SecretKey)s.getKey(ALIAS,null);if(existing!=null||!create)return existing;
        KeyGenerator g=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,STORE);
        g.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build());
        return g.generateKey();
    }
}
