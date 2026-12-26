package club.daishenghui.linefacet;
import javax.crypto.KeyGenerator;import javax.crypto.SecretKey;

public final class PasswordCipherTest {
    private static int count;
    private static void check(boolean ok,String what){if(!ok)throw new AssertionError(what);count++;}
    private static boolean fails(SecretKey key,String account,String sealed){try{PasswordCipher.open(key,account,sealed);return false;}catch(java.security.GeneralSecurityException e){return true;}}
    private static SecretKey key()throws Exception{KeyGenerator g=KeyGenerator.getInstance("AES");g.init(256);return g.generateKey();}
    public static void main(String[] args)throws Exception{
        SecretKey k=key();String account="192.168.1.100\nNexusLink\n1001";
        for(String pw:new String[]{"a","Secret-123"," 前后空格 ","密码🔐\"\\'"})check(pw.equals(PasswordCipher.open(k,account,PasswordCipher.seal(k,account,pw))),"round trip");
        String one=PasswordCipher.seal(k,account,"Secret-123"),two=PasswordCipher.seal(k,account,"Secret-123");
        check(!one.contains("Secret"),"no plaintext");check(!one.equals(two),"fresh IV");
        check(fails(k,"evil.example\nNexusLink\n1001",one),"other account");check(fails(key(),account,one),"other key");
        char last=one.charAt(one.length()-1);check(fails(k,account,one.substring(0,one.length()-1)+(last=='0'?'1':'0')),"tampered");
        for(String bad:new String[]{"","x","ab.c","zz.zz"})check(fails(k,account,bad),"malformed");
        System.out.println("PasswordCipher: "+count+" assertions passed");
    }
}
