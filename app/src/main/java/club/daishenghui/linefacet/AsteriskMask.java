package club.daishenghui.linefacet;
import android.text.method.PasswordTransformationMethod;import android.view.View;

/** Shows every character as '*', without briefly revealing the last one. Extending the platform class keeps copy/cut disabled. */
final class AsteriskMask extends PasswordTransformationMethod {
    @Override public CharSequence getTransformation(CharSequence source,View view){return new Stars(source);}
    private static final class Stars implements CharSequence {
        private final CharSequence source;
        Stars(CharSequence source){this.source=source;}
        @Override public int length(){return source.length();}
        @Override public char charAt(int i){return '*';}
        @Override public CharSequence subSequence(int from,int to){return stars(to-from);}
        @Override public String toString(){return stars(length());}
        private static String stars(int n){char[] c=new char[n];java.util.Arrays.fill(c,'*');return new String(c);}
    }
}
