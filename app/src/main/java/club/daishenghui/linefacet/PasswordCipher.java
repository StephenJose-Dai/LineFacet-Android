package club.daishenghui.linefacet;
import java.nio.charset.StandardCharsets;import java.security.GeneralSecurityException;
import javax.crypto.Cipher;import javax.crypto.SecretKey;import javax.crypto.spec.GCMParameterSpec;

/** AES-GCM sealing of one password. No Android dependency, so it can be tested on a plain JVM. */
final class PasswordCipher {
    private static final String MODE="AES/GCM/NoPadding";
    private PasswordCipher(){}
    /** Returns hex(iv).hex(ciphertext+tag). The account is authenticated, so the text only opens for that account. */
    static String seal(SecretKey key,String account,String password)throws GeneralSecurityException{
        Cipher c=Cipher.getInstance(MODE);c.init(Cipher.ENCRYPT_MODE,key);// The key store generates a fresh IV.
        c.updateAAD(account.getBytes(StandardCharsets.UTF_8));
        return hex(c.getIV())+"."+hex(c.doFinal(password.getBytes(StandardCharsets.UTF_8)));
    }
    static String open(SecretKey key,String account,String sealed)throws GeneralSecurityException{
        int dot=sealed.indexOf('.');if(dot<1)throw new GeneralSecurityException("密文格式错误");
        Cipher c=Cipher.getInstance(MODE);c.init(Cipher.DECRYPT_MODE,key,new GCMParameterSpec(128,bytes(sealed.substring(0,dot))));
        c.updateAAD(account.getBytes(StandardCharsets.UTF_8));
        return new String(c.doFinal(bytes(sealed.substring(dot+1))),StandardCharsets.UTF_8);
    }
    private static String hex(byte[] data){StringBuilder s=new StringBuilder(data.length*2);for(byte b:data)s.append(Character.forDigit(b>>4&15,16)).append(Character.forDigit(b&15,16));return s.toString();}
    private static byte[] bytes(String s)throws GeneralSecurityException{
        if(s.length()%2!=0)throw new GeneralSecurityException("密文格式错误");
        byte[] out=new byte[s.length()/2];
        for(int i=0;i<out.length;i++){int a=Character.digit(s.charAt(i*2),16),b=Character.digit(s.charAt(i*2+1),16);if(a<0||b<0)throw new GeneralSecurityException("密文格式错误");out[i]=(byte)(a<<4|b);}
        return out;
    }
}
