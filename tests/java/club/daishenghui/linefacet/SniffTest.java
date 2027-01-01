package club.daishenghui.linefacet;

/** Prints "name kind byName" for each file given (driven by tests/test_media_kind.py). */
public class SniffTest {
    public static void main(String[] args) {
        for (String p : args) {
            java.io.File f = new java.io.File(p);
            System.out.println(f.getName() + " " + Sniff.file(f) + " " + Sniff.byName(f.getName()));
        }
    }
}
