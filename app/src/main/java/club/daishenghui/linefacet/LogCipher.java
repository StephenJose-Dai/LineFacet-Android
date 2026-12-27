package club.daishenghui.linefacet;
import java.io.*;import java.nio.charset.StandardCharsets;import java.security.*;import java.security.spec.*;import javax.crypto.Cipher;import javax.crypto.spec.*;

/**
 * Exported logs: the text as NLMETA1 (AES-256-GCM, as on the server) with a new key for each file, and that key
 * encrypted for the developer (RSA-OAEP, SHA-256). The app holds only the public half, so it cannot open an export itself.
 * Read with tools/logs.py. No Android dependency.
 */
final class LogCipher {
    private static final byte[] MAGIC="NLLOG1".getBytes(StandardCharsets.US_ASCII);
    private LogCipher(){}
    static byte[] seal(String pem,byte[] text)throws GeneralSecurityException{
        byte[] der=decode(pem.replaceAll("-----[^-]+-----|\\s",""));PublicKey to=KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der));byte[] key=NlCrypt.random(32);
        Cipher c=Cipher.getInstance("RSA/ECB/OAEPPadding");c.init(Cipher.ENCRYPT_MODE,to,new OAEPParameterSpec("SHA-256","MGF1",MGF1ParameterSpec.SHA256,PSource.PSpecified.DEFAULT));byte[] wrapped=c.doFinal(key);
        return NlCrypt.join(MAGIC,new byte[]{(byte)(wrapped.length>>8),(byte)wrapped.length},wrapped,NlCrypt.seal(key,"log",text));
    }
    /** java.util.Base64 needs Android 8. */
    static byte[] decode(String s){
        String a="ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";ByteArrayOutputStream out=new ByteArrayOutputStream();int bits=0,have=0;
        for(char ch:s.toCharArray()){int v=a.indexOf(ch);if(v<0)continue;bits=bits<<6|v;have+=6;if(have>=8){have-=8;out.write(bits>>have);}}return out.toByteArray();
    }
}
