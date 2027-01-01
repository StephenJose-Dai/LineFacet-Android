package club.daishenghui.linefacet;

import android.app.Dialog;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Matrix;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaPlayer;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.MediaController;
import android.widget.VideoView;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pictures, videos, voice messages and files in the message pages: a local copy of what we sent (so our own
 * attachments show at once), downloaded originals, the full-screen picture viewer, the video player, voice
 * recording and playback, and saving to the Downloads folder.
 */
final class Media {
    private Media() {}

    /** Voice messages are WAV files named voice-&lt;unix time&gt;-&lt;seconds&gt;s.wav (both apps record and play them). */
    private static final Pattern VOICE = Pattern.compile("voice-\\d+-(\\d{1,3})s\\.(wav|m4a|ogg|opus|aac|mp3)", Pattern.CASE_INSENSITIVE);
    static final int VOICE_MAX = 60;

    static boolean isVoice(JSONObject file) {
        return file != null && (file.optBoolean("voice") || VOICE.matcher(file.optString("name")).matches());
    }

    static int voiceSeconds(JSONObject file) {
        Matcher m = VOICE.matcher(file == null ? "" : file.optString("name"));
        if (m.matches()) return Integer.parseInt(m.group(1));
        return (int) Math.round(file == null ? 0 : file.optDouble("duration", 0));
    }

    static String voiceName(int seconds) {
        return "voice-" + (System.currentTimeMillis() / 1000) + "-" + Math.max(1, seconds) + "s.wav";
    }

    // ------------------------------------------------------------------ local copies

    private static boolean valid(String id) { return id != null && id.matches("[0-9a-f]{32}"); }

    /** A name for an attachment while it uploads: it is shown (and kept for 重新发送) under this until the server gives its id. */
    static String newTag() {
        byte[] b = new byte[16]; new java.security.SecureRandom().nextBytes(b);
        StringBuilder s = new StringBuilder(); for (byte x : b) s.append(String.format("%02x", x & 0xff)); return s.toString();
    }

    static byte[] read(File f) {
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream(); byte[] buf = new byte[65536]; int n;
            while ((n = in.read(buf)) > 0) o.write(buf, 0, n); return o.toByteArray();
        } catch (IOException | OutOfMemoryError e) { return null; }
    }

    static File sent(Context c, String id) { File d = new File(c.getFilesDir(), "sent"); d.mkdirs(); return new File(d, id); }

    static File cached(Context c, String id) { File d = new File(c.getCacheDir(), "originals"); d.mkdirs(); return new File(d, id); }

    /** Keep what we just uploaded, so our own bubble shows the picture / plays the voice without downloading. */
    static void keepSent(Context c, String id, byte[] data) {
        if (!valid(id) || data == null) return;
        try (OutputStream o = new FileOutputStream(sent(c, id))) { o.write(data); } catch (IOException e) { AppLog.w("发送的附件无法保存到本机", e); }
    }

    /** The local file for this id, if we sent or already downloaded it. */
    static File local(Context c, String id) {
        if (!valid(id)) return null;
        File f = sent(c, id);
        if (f.isFile() && f.length() > 0) return f;
        f = cached(c, id);
        return f.isFile() && f.length() > 0 ? f : null;
    }

    interface Done { void file(File f); }

    /** The original of a file message: the local copy, or downloaded once into the cache. */
    static void fetch(MainActivity a, String id, Done done) {
        File have = local(a, id);
        if (have != null) { done.file(have); return; }
        FileSms client = a.fileClient();
        if (client == null) { a.toast("当前账户暂不支持文件短信"); return; }
        a.toast("正在加载…");
        new Thread(() -> {
            try {
                if (!client.login()) throw new IOException("文件服务登录失败");
                File tmp = new File(a.getCacheDir(), "dl_" + System.nanoTime());
                client.download(id, tmp);
                File out = cached(a, id);
                if (!tmp.renameTo(out)) { copy(tmp, out); tmp.delete(); }
                a.runOnUiThread(() -> { if (!a.isDestroyed()) done.file(out); });
            } catch (Exception | OutOfMemoryError e) {
                String m = e.getMessage();
                a.runOnUiThread(() -> { if (!a.isDestroyed()) a.toast(m == null ? "加载失败" : m); });
            }
        }, "linefacet-fetch").start();
    }

    static void copy(File from, File to) throws IOException {
        try (InputStream in = new FileInputStream(from); OutputStream out = new FileOutputStream(to)) {
            byte[] b = new byte[65536]; int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
        }
    }

    /** A small picture of a local image (our own sends), for the bubble. */
    static Bitmap thumb(Context c, String id, int maxPx) {
        File f = local(c, id);
        if (f == null) return null;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options(); o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            if (o.outWidth <= 0) return null;
            int s = 1; while (Math.max(o.outWidth, o.outHeight) / (s * 2) >= maxPx) s *= 2;
            BitmapFactory.Options d = new BitmapFactory.Options(); d.inSampleSize = s;
            return BitmapFactory.decodeFile(f.getAbsolutePath(), d);
        } catch (Throwable t) { return null; }
    }

    // ------------------------------------------------------------------ viewing

    /** Full-screen picture: pinch or double-tap to zoom, drag to move, tap to close. */
    static void viewImage(MainActivity a, String id) {
        fetch(a, id, f -> {
            Bitmap b;
            try {
                BitmapFactory.Options o = new BitmapFactory.Options(); o.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(f.getAbsolutePath(), o);
                int s = 1; while (Math.max(o.outWidth, o.outHeight) / (s * 2) >= 2560) s *= 2;
                BitmapFactory.Options d = new BitmapFactory.Options(); d.inSampleSize = s;
                b = BitmapFactory.decodeFile(f.getAbsolutePath(), d);
            } catch (Throwable t) { b = null; }
            if (b == null) { a.toast("无法显示这张图片"); return; }
            Dialog d = new Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
            Zoom z = new Zoom(a, b, d::dismiss);
            d.setContentView(z);
            d.show();
        });
    }

    /** Plays a video in the app (no other app needed). */
    static void playVideo(MainActivity a, String id) {
        fetch(a, id, f -> {
            Dialog d = new Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
            FrameLayout box = new FrameLayout(a); box.setBackgroundColor(Color.BLACK);
            VideoView v = new VideoView(a);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER);
            box.addView(v, lp);
            MediaController mc = new MediaController(a); mc.setAnchorView(v); v.setMediaController(mc);
            v.setVideoURI(Uri.fromFile(f));
            v.setOnPreparedListener(p -> v.start());
            v.setOnErrorListener((p, w, e) -> { a.toast("无法播放这个视频"); d.dismiss(); return true; });
            box.setOnClickListener(x -> d.dismiss());
            d.setContentView(box);
            d.setOnDismissListener(x -> v.stopPlayback());
            d.show();
        });
    }

    /** Saves straight into the phone's Downloads folder. */
    static void download(MainActivity a, String id, String name) {
        fetch(a, id, f -> {
            String nm = name == null || name.isEmpty() ? id : name.replaceAll("[\\\\/:*?\"<>|]", "_");
            try {
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues v = new ContentValues();
                    v.put(MediaStore.MediaColumns.DISPLAY_NAME, nm);
                    v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/LineFacet");
                    Uri uri = a.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                    if (uri == null) throw new IOException("无法写入下载文件夹");
                    try (OutputStream out = a.getContentResolver().openOutputStream(uri); InputStream in = new FileInputStream(f)) {
                        byte[] b = new byte[65536]; int n;
                        while ((n = in.read(b)) > 0) out.write(b, 0, n);
                    }
                } else {
                    File dir = new File(a.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "LineFacet"); dir.mkdirs();
                    copy(f, new File(dir, nm));
                }
                a.toast(Lang.L("已下载到“下载/LineFacet”：") + nm);
            } catch (Exception e) {
                a.toast(e.getMessage() == null ? "下载失败" : e.getMessage());
            }
        });
    }

    /** Lets the user choose where to save it. */
    static void saveAs(MainActivity a, String id, String name) {
        fetch(a, id, f -> a.saveCopyAs(f, name == null || name.isEmpty() ? id : name));
    }

    // ------------------------------------------------------------------ voice

    /** One voice message plays at a time; the bubble shows ■ while it plays. */
    static final class Voice {
        private static MediaPlayer player; private static String playing = "";
        static boolean playing(String id) { return id.equals(playing); }
        static void toggle(MainActivity a, String id, Runnable changed) {
            if (playing(id)) { stop(); changed.run(); return; }
            fetch(a, id, f -> {
                stop();
                try {
                    MediaPlayer p = new MediaPlayer();
                    p.setDataSource(f.getAbsolutePath());
                    p.setOnCompletionListener(x -> { stop(); changed.run(); });
                    p.prepare(); p.start();
                    player = p; playing = id; changed.run();
                } catch (Exception e) { a.toast("无法播放这条语音"); stop(); changed.run(); }
            });
        }
        static void stop() {
            if (player != null) { try { player.stop(); } catch (Exception ignore) {} player.release(); }
            player = null; playing = "";
        }
    }

    /** Records 16 kHz mono PCM into a WAV file in memory (at most VOICE_MAX seconds). */
    static final class Recorder {
        static final int RATE = 16000;
        private AudioRecord rec; private Thread thread; private final ByteArrayOutputStream pcm = new ByteArrayOutputStream();
        private volatile boolean on; private long started;

        boolean start() {
            int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            if (min <= 0) return false;
            try {
                rec = new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, RATE));
                if (rec.getState() != AudioRecord.STATE_INITIALIZED) { rec.release(); rec = null; return false; }
                rec.startRecording();
            } catch (Exception e) { rec = null; return false; }
            on = true; started = System.currentTimeMillis();
            thread = new Thread(() -> {
                byte[] b = new byte[3200];
                while (on) {
                    int n = rec.read(b, 0, b.length);
                    if (n > 0) synchronized (pcm) { if (pcm.size() < RATE * 2 * VOICE_MAX) pcm.write(b, 0, n); }
                }
            }, "linefacet-voice-rec");
            thread.start();
            return true;
        }

        int seconds() { return on ? (int) ((System.currentTimeMillis() - started) / 1000) : 0; }

        /** Stops and returns the WAV bytes, or null if nothing (or less than a second) was recorded. */
        byte[] stop() {
            halt();
            byte[] raw; synchronized (pcm) { raw = pcm.toByteArray(); }
            if (raw.length < RATE * 2) return null;
            return wav(raw, RATE);
        }

        int recordedSeconds() { synchronized (pcm) { return Math.max(1, Math.round(pcm.size() / (RATE * 2f))); } }

        void cancel() { halt(); synchronized (pcm) { pcm.reset(); } }

        private void halt() {
            on = false;
            try { if (thread != null) thread.join(500); } catch (InterruptedException ignore) {}
            if (rec != null) { try { rec.stop(); } catch (Exception ignore) {} rec.release(); rec = null; }
        }
    }

    static byte[] wav(byte[] pcm, int rate) {
        ByteArrayOutputStream o = new ByteArrayOutputStream(pcm.length + 44);
        int len = pcm.length;
        writeStr(o, "RIFF"); writeInt(o, 36 + len); writeStr(o, "WAVE"); writeStr(o, "fmt ");
        writeInt(o, 16); writeShort(o, 1); writeShort(o, 1); writeInt(o, rate); writeInt(o, rate * 2); writeShort(o, 2); writeShort(o, 16);
        writeStr(o, "data"); writeInt(o, len);
        o.write(pcm, 0, len);
        return o.toByteArray();
    }
    private static void writeStr(ByteArrayOutputStream o, String s) { for (char c : s.toCharArray()) o.write(c); }
    private static void writeInt(ByteArrayOutputStream o, int v) { o.write(v); o.write(v >> 8); o.write(v >> 16); o.write(v >> 24); }
    private static void writeShort(ByteArrayOutputStream o, int v) { o.write(v); o.write(v >> 8); }

    // ------------------------------------------------------------------ zoomable picture

    private static final class Zoom extends ImageView {
        private final Matrix m = new Matrix(); private final ScaleGestureDetector scale; private final android.view.GestureDetector gestures;
        private final Bitmap b; private float base = 1;

        Zoom(Context c, Bitmap b, Runnable close) {
            super(c);
            this.b = b;
            setBackgroundColor(Color.BLACK); setImageBitmap(b); setScaleType(ScaleType.MATRIX);
            setContentDescription(Lang.L("图片，点一下关闭"));
            scale = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override public boolean onScale(ScaleGestureDetector d) { zoom(d.getScaleFactor(), d.getFocusX(), d.getFocusY()); return true; }
            });
            gestures = new android.view.GestureDetector(c, new android.view.GestureDetector.SimpleOnGestureListener() {
                @Override public boolean onSingleTapConfirmed(MotionEvent e) { close.run(); return true; }
                @Override public boolean onDoubleTap(MotionEvent e) { if (current() > base * 1.5f) fit(); else zoom(2.5f, e.getX(), e.getY()); return true; }
                @Override public boolean onScroll(MotionEvent a, MotionEvent e, float dx, float dy) { m.postTranslate(-dx, -dy); setImageMatrix(m); return true; }
            });
        }

        @Override protected void onSizeChanged(int w, int h, int ow, int oh) { super.onSizeChanged(w, h, ow, oh); fit(); }

        private void fit() {
            int w = getWidth(), h = getHeight(); if (w == 0 || h == 0) return;
            base = Math.min(w / (float) b.getWidth(), h / (float) b.getHeight());
            m.reset(); m.postScale(base, base); m.postTranslate((w - b.getWidth() * base) / 2, (h - b.getHeight() * base) / 2); setImageMatrix(m);
        }

        private float current() { float[] v = new float[9]; m.getValues(v); return v[Matrix.MSCALE_X]; }

        private void zoom(float k, float x, float y) {
            float now = current(), next = Math.max(base, Math.min(base * 6, now * k));
            m.postScale(next / now, next / now, x, y); setImageMatrix(m);
        }

        @Override public boolean onTouchEvent(MotionEvent e) { scale.onTouchEvent(e); if (!scale.isInProgress()) gestures.onTouchEvent(e); return true; }
    }

    /** A bubble-sized text for a voice message: ▶ 12″ with the width growing with the length. */
    static String voiceLabel(boolean playing, int seconds) {
        return (playing ? "■  " : "▶  ") + seconds + "″";
    }

    static int voiceWidthDp(int seconds) { return 90 + Math.min(150, seconds * 4); }
}
