package club.daishenghui.linefacet;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.MediaMetadataRetriever;

import org.json.JSONObject;

import java.io.File;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What an attachment is — "voice", "video", "audio", "image" or "file" — decided automatically:
 * <ol>
 * <li>once the file is on the phone (sent by us, or downloaded), from its content (Sniff, then the phone's own
 *     media reader); the answer is remembered by file id;</li>
 * <li>before that, from the server's type, the mime type and the name (many video and audio formats, not only MP4);</li>
 * <li>when the name cannot settle it (an MP4 / 3GP / MKV / WebM / Ogg that may hold only sound, a file with no
 *     name), small files (≤ 50 MB) are fetched in the background and looked at, and the bubble changes by itself.</li>
 * </ol>
 */
final class MediaKind {
    private MediaKind() {}
    private static final long PROBE_MAX = 50L << 20;
    private static final Map<String, String> known = new ConcurrentHashMap<>();
    private static final Set<String> probing = Collections.synchronizedSet(new HashSet<>());

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("media_kind", Context.MODE_PRIVATE); }

    static String of(Context c, JSONObject f) {
        if (f == null) return "file";
        if (Media.isVoice(f)) return "voice";
        String id = f.optString("id", f.optString("tag"));
        String k = remembered(c, id);
        if (k != null) return k;
        File local = Media.local(c, id);
        if (local != null) {
            k = look(c, id, local);
            if (k != null) return k;
        }
        return byMeta(f);
    }

    /** From what the message says about the file. */
    static String byMeta(JSONObject f) {
        String kind = f.optString("kind"), mime = f.optString("mime").toLowerCase(java.util.Locale.ROOT), name = f.optString("name");
        if (mime.startsWith("video/")) return "video";
        if (mime.startsWith("image/")) return "image";
        if (kind.equals("video") || kind.equals("image")) return kind;
        String byName = Sniff.byName(name);
        if (byName != null) {
            // a video container the server called audio: a picture size means there is a picture
            if (byName.equals("video") && kind.equals("audio") && Sniff.ambiguous(name) && f.optInt("width") <= 0 && f.optInt("height") <= 0 && !name.toLowerCase(java.util.Locale.ROOT).endsWith(".mp4")) return "audio";
            return byName;
        }
        if (mime.startsWith("audio/") || kind.equals("audio")) return f.optInt("width") > 0 ? "video" : "audio";
        return "file";
    }

    /** Whether it is worth fetching the file in the background to see what it is. */
    static boolean unsure(Context c, JSONObject f) {
        if (f == null || Media.isVoice(f)) return false;
        String id = f.optString("id");
        if (!id.matches("[0-9a-f]{32}") || remembered(c, id) != null || Media.local(c, id) != null) return false;
        long size = f.optLong("size");
        if (size <= 0 || size > PROBE_MAX) return false;
        String kind = f.optString("kind"), mime = f.optString("mime"), name = f.optString("name");
        if (mime.startsWith("video/") || mime.startsWith("image/") || kind.equals("video") || kind.equals("image")) return false;
        String byName = Sniff.byName(name);
        return byName == null || Sniff.ambiguous(name);
    }

    /** Fetches quietly, looks, remembers; `changed` runs on the main thread when the answer differs. */
    static void probe(MainActivity a, JSONObject f, Runnable changed) {
        if (!unsure(a, f)) return;
        String id = f.optString("id");
        if (!probing.add(id)) return;
        String before = byMeta(f);
        Media.fetchQuiet(a, id, file -> {
            probing.remove(id);
            String k = look(a, id, file);
            if (k != null && !k.equals(before)) changed.run();
        }, () -> probing.remove(id));
    }

    /** The content of a local file; remembered. */
    static String look(Context c, String id, File f) {
        String k = Sniff.file(f);
        if (k == null || k.equals("audio") || k.equals("video")) {
            // the phone's own reader knows containers Sniff does not (and confirms a picture track)
            String r = retriever(f);
            if (r != null) k = r;
        }
        if (k == null) k = "file";
        remember(c, id, k);
        return k;
    }

    static String retriever(File f) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(f.getAbsolutePath());
            if ("yes".equals(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO))) return "video";
            if ("yes".equals(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))) return "audio";
            return null;
        } catch (Exception e) {
            return null;
        } finally {
            try { r.release(); } catch (Exception ignored) {}
        }
    }

    private static String remembered(Context c, String id) {
        if (id == null || id.isEmpty()) return null;
        String k = known.get(id);
        if (k == null) { k = prefs(c).getString(id, null); if (k != null) known.put(id, k); }
        return k;
    }

    private static void remember(Context c, String id, String k) {
        if (id == null || id.isEmpty()) return;
        known.put(id, k);
        SharedPreferences p = prefs(c);
        if (p.getAll().size() > 2000) p.edit().clear().apply();
        p.edit().putString(id, k).apply();
    }

    /** For sending: the kind and a better mime type when the picker's is missing or generic. */
    static String[] forSending(String name, String mime, byte[] data) {
        String k = null;
        if (data != null) k = Sniff.bytes(data, Math.min(data.length, 1 << 20));
        if (k == null) k = mime.startsWith("audio/") ? "audio" : mime.startsWith("image/") ? "image" : mime.startsWith("video/") ? "video" : Sniff.byName(name);
        if (k == null) k = "file";
        String m = mime;
        if (m == null || m.isEmpty() || m.equals("application/octet-stream") || !m.startsWith(k + "/") && !k.equals("file")) {
            String e = Sniff.ext(name);
            String guess = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(e);
            m = guess != null && guess.startsWith(k + "/") ? guess : k.equals("file") ? (m == null || m.isEmpty() ? "application/octet-stream" : m) : k + "/" + (k.equals("video") ? "mp4" : k.equals("audio") ? "mpeg" : "jpeg");
        }
        return new String[]{k, m};
    }
}
