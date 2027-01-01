package club.daishenghui.linefacet;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * What a file really is — "video", "audio" or "image" (null: something else / cannot tell) — from its
 * content, not its name: MP4 / MOV / 3GP / M4A (by the tracks inside), MKV / WebM, AVI, WMV / WMA, FLV,
 * MPEG-TS / PS, Ogg (Theora or Vorbis / Opus), RealMedia, raw H.264 / H.265, MP3, AAC, FLAC, WAV, AMR, AIFF,
 * CAF, APE, MIDI, JPEG, PNG, GIF, BMP, WebP, HEIC / AVIF, TIFF. The same rules as the desktop client (sniff.rs).
 * Plain Java (no Android classes), so it is unit tested on the build machine.
 */
final class Sniff {
    private Sniff() {}

    private static final String[] VIDEO_EXT = {"mp4", "m4v", "mov", "qt", "3gp", "3g2", "3gpp", "mkv", "webm", "avi", "wmv", "asf", "flv", "f4v", "ts", "mts", "m2ts", "m2t", "mpg", "mpeg", "mpe", "m1v", "m2v", "vob", "ogv", "rm", "rmvb", "divx", "xvid", "dv", "mxf", "h264", "264", "h265", "265", "hevc", "y4m"};
    private static final String[] AUDIO_EXT = {"mp3", "m4a", "m4b", "aac", "wav", "wave", "ogg", "oga", "opus", "flac", "amr", "awb", "wma", "mka", "ape", "aif", "aiff", "aifc", "caf", "mid", "midi", "ac3", "eac3", "dts", "wv", "spx", "mp2", "mpa", "au", "snd", "ra", "3ga"};
    private static final String[] IMAGE_EXT = {"jpg", "jpeg", "jpe", "jfif", "png", "gif", "bmp", "webp", "heic", "heif", "avif", "tif", "tiff", "ico"};

    static String ext(String name) {
        if (name == null) return "";
        int i = name.lastIndexOf('.');
        return i < 0 ? "" : name.substring(i + 1).toLowerCase(Locale.ROOT);
    }

    /** From the file name alone. */
    static String byName(String name) {
        String e = ext(name);
        if (e.isEmpty()) return null;
        for (String x : VIDEO_EXT) if (x.equals(e)) return "video";
        for (String x : AUDIO_EXT) if (x.equals(e)) return "audio";
        for (String x : IMAGE_EXT) if (x.equals(e)) return "image";
        return null;
    }

    /** Containers that may hold only sound or also a picture: the name alone does not settle these. */
    static boolean ambiguous(String name) {
        String e = ext(name);
        return e.isEmpty() || e.equals("mp4") || e.equals("3gp") || e.equals("3gpp") || e.equals("3g2") || e.equals("mkv") || e.equals("webm")
                || e.equals("ogg") || e.equals("asf") || e.equals("rm") || e.equals("ts") || e.equals("mpg") || e.equals("mpeg") || e.equals("bin") || e.equals("dat");
    }

    /** The whole file: reads the head (and for MP4-family files the track list, wherever it is). */
    static String file(File f) {
        if (f == null || !f.isFile()) return null;
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
            long len = r.length();
            byte[] head = new byte[(int) Math.min(len, 1 << 20)];
            r.readFully(head);
            if (isoBmff(head, head.length)) {
                String brand = brandKind(head);
                if ("image".equals(brand)) return "image";
                String t = isoTracks(r, len);
                if (t != null) return t;
                return brand != null ? brand : "video";
            }
            return bytes(head, head.length);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** From the first bytes of a file (as much as is at hand; 64 KB or more is best). */
    static String bytes(byte[] b, int n) {
        n = Math.min(n, b.length);
        if (n < 4) return null;
        // pictures
        if (u(b, 0) == 0xFF && u(b, 1) == 0xD8 && u(b, 2) == 0xFF) return "image";
        if (at(b, n, 0, new byte[]{(byte) 0x89, 'P', 'N', 'G'})) return "image";
        if (ascii(b, n, 0, "GIF8")) return "image";
        if (ascii(b, n, 0, "II*\0") || ascii(b, n, 0, "MM\0*")) return "image";
        if (ascii(b, n, 0, "BM") && n > 14 && u(b, 6) == 0 && u(b, 7) == 0 && u(b, 8) == 0 && u(b, 9) == 0) return "image";
        // MP4 family: by the tracks found in these bytes, else by the brand
        if (isoBmff(b, n)) {
            String brand = brandKind(b);
            if ("image".equals(brand)) return "image";
            String t = handlers(b, 0, n);
            if (t != null) return t;
            return brand != null ? brand : "video";
        }
        if (ascii(b, n, 0, "RIFF") && n >= 12) {
            if (ascii(b, n, 8, "AVI ")) return "video";
            if (ascii(b, n, 8, "WAVE")) return "audio";
            if (ascii(b, n, 8, "WEBP")) return "image";
            if (ascii(b, n, 8, "CDXA")) return "video";
            return null;
        }
        // Matroska / WebM: a video track has a CodecID V_…
        if (u(b, 0) == 0x1A && u(b, 1) == 0x45 && u(b, 2) == 0xDF && u(b, 3) == 0xA3) {
            if (indexOf(b, n, "V_".getBytes(StandardCharsets.US_ASCII), 0x86) >= 0) return "video";
            if (indexOf(b, n, "A_".getBytes(StandardCharsets.US_ASCII), 0x86) >= 0) return "audio";
            return "video";
        }
        // ASF: WMV has a video stream object, WMA only audio
        if (at(b, n, 0, new byte[]{0x30, 0x26, (byte) 0xB2, 0x75, (byte) 0x8E, 0x66, (byte) 0xCF, 0x11})) {
            byte[] video = {(byte) 0xC0, (byte) 0xEF, 0x19, (byte) 0xBC, 0x4D, 0x5B, (byte) 0xCF, 0x11, (byte) 0xA8, (byte) 0xFD, 0x00, (byte) 0x80, 0x5F, 0x5C, 0x44, 0x2B};
            return indexOf(b, n, video, -1) >= 0 ? "video" : "audio";
        }
        if (ascii(b, n, 0, "FLV") && n > 4) return (u(b, 4) & 1) != 0 ? "video" : "audio";
        if (ascii(b, n, 0, ".RMF")) return indexOf(b, n, "VIDO".getBytes(StandardCharsets.US_ASCII), -1) >= 0 ? "video" : "audio";
        if (ascii(b, n, 0, ".ra\u00fd")) return "audio";
        if (ascii(b, n, 0, "OggS")) {
            // Theora (or any other picture codec announced as "video") = a video; Vorbis / Opus / FLAC / Speex = sound
            if (indexOf(b, n, "theora".getBytes(StandardCharsets.US_ASCII), -1) >= 0 || indexOf(b, n, "\u0001video".getBytes(StandardCharsets.ISO_8859_1), -1) >= 0) return "video";
            return "audio";
        }
        // MPEG transport stream (sync byte every 188 bytes) and program stream
        if (n >= 189 * 2 && u(b, 0) == 0x47 && u(b, 188) == 0x47 && (n < 377 || u(b, 376) == 0x47)) return "video";
        if (n >= 193 && u(b, 4) == 0x47 && u(b, 196) == 0x47) return "video"; // M2TS (4-byte time codes)
        if (u(b, 0) == 0 && u(b, 1) == 0 && u(b, 2) == 1 && (u(b, 3) == 0xBA || u(b, 3) == 0xB3)) return "video";
        // raw H.264 / H.265 Annex B
        if (u(b, 0) == 0 && u(b, 1) == 0 && (u(b, 2) == 1 || u(b, 2) == 0 && u(b, 3) == 1)) {
            int nal = u(b, u(b, 2) == 1 ? 3 : 4);
            if ((nal & 0x1F) == 7 || (nal & 0x1F) == 9 || ((nal >> 1) & 0x3F) == 32 || ((nal >> 1) & 0x3F) == 35) return "video";
        }
        if (ascii(b, n, 0, "DVD") || ascii(b, n, 0, "YUV4MPEG2")) return "video";
        // sound
        if (ascii(b, n, 0, "ID3") || ascii(b, n, 0, "fLaC") || ascii(b, n, 0, "#!AMR") || ascii(b, n, 0, "MThd") || ascii(b, n, 0, "caff")
                || ascii(b, n, 0, "MAC ") || ascii(b, n, 0, "wvpk") || ascii(b, n, 0, ".snd") || ascii(b, n, 0, "#!SILK")) return "audio";
        if (ascii(b, n, 0, "FORM") && n >= 12 && (ascii(b, n, 8, "AIFF") || ascii(b, n, 8, "AIFC"))) return "audio";
        if (u(b, 0) == 0x0B && u(b, 1) == 0x77) return "audio"; // AC-3
        if (u(b, 0) == 0xFF && (u(b, 1) & 0xE0) == 0xE0 && (u(b, 1) & 0x06) != 0 || u(b, 0) == 0xFF && (u(b, 1) & 0xF6) == 0xF0) return "audio"; // MP3 / ADTS AAC
        return null;
    }

    // ---------------------------------------------------------------- ISO base media (MP4, MOV, 3GP, M4A, HEIC)

    private static boolean isoBmff(byte[] b, int n) {
        if (n < 12) return false;
        if (ascii(b, n, 4, "ftyp")) return true;
        // old QuickTime files start with other atoms
        return ascii(b, n, 4, "moov") || ascii(b, n, 4, "mdat") || ascii(b, n, 4, "wide") || ascii(b, n, 4, "free") || ascii(b, n, 4, "skip");
    }

    /** "audio" for M4A-type brands, "image" for HEIC / AVIF, null otherwise. */
    private static String brandKind(byte[] b) {
        if (b.length < 12 || !ascii(b, b.length, 4, "ftyp")) return null;
        String major = new String(b, 8, 4, StandardCharsets.ISO_8859_1);
        if (major.equals("M4A ") || major.equals("M4B ") || major.equals("M4P ") || major.equals("F4A ")) return "audio";
        if (major.equals("heic") || major.equals("heix") || major.equals("heim") || major.equals("heis") || major.equals("mif1") || major.equals("msf1") || major.equals("avif") || major.equals("avis")) return "image";
        return null;
    }

    /** Searches `hdlr` boxes: a 'vide' handler = video, only 'soun' = audio. */
    private static String handlers(byte[] b, int from, int n) {
        boolean sound = false;
        byte[] h = {'h', 'd', 'l', 'r'};
        int i = from;
        while ((i = indexOf(b, n, h, -1, i)) >= 0) {
            if (i + 16 <= n) {
                String t = new String(b, i + 12, 4, StandardCharsets.ISO_8859_1);
                if (t.equals("vide")) return "video";
                if (t.equals("soun")) sound = true;
            }
            i += 4;
        }
        return sound ? "audio" : null;
    }

    /** Walks the top-level boxes to the moov box (at the start or the end) and reads its track handlers. */
    private static String isoTracks(RandomAccessFile r, long len) throws IOException {
        long pos = 0;
        for (int k = 0; k < 64 && pos + 8 <= len; k++) {
            r.seek(pos);
            long size = r.readInt() & 0xFFFFFFFFL;
            byte[] t = new byte[4];
            r.readFully(t);
            long header = 8;
            if (size == 1) { size = r.readLong(); header = 16; } else if (size == 0) size = len - pos;
            if (size < header) return null;
            if (new String(t, StandardCharsets.ISO_8859_1).equals("moov")) {
                int m = (int) Math.min(size, 32L << 20);
                byte[] moov = new byte[m];
                r.seek(pos);
                r.readFully(moov);
                return handlers(moov, 0, m);
            }
            pos += size;
        }
        return null;
    }

    // ---------------------------------------------------------------- bytes

    private static int u(byte[] b, int i) { return i < b.length ? b[i] & 0xFF : -1; }
    private static boolean ascii(byte[] b, int n, int at, String s) { return at(b, n, at, s.getBytes(StandardCharsets.ISO_8859_1)); }
    private static boolean at(byte[] b, int n, int at, byte[] s) {
        if (at + s.length > n) return false;
        for (int i = 0; i < s.length; i++) if (b[at + i] != s[i]) return false;
        return true;
    }
    private static int indexOf(byte[] b, int n, byte[] s, int before) { return indexOf(b, n, s, before, 0); }
    /** First index of `s` at or after `from`; with `before` >= 0, only where the byte two places before is `before`
     *  (a Matroska element id followed by a one-byte size). */
    private static int indexOf(byte[] b, int n, byte[] s, int before, int from) {
        outer:
        for (int i = Math.max(0, from); i + s.length <= n; i++) {
            for (int j = 0; j < s.length; j++) if (b[i + j] != s[j]) continue outer;
            if (before >= 0 && (i < 2 || (b[i - 2] & 0xFF) != before)) continue;
            return i;
        }
        return -1;
    }
}
