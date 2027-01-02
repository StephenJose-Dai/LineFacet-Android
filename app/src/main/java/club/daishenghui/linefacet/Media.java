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
    static void fetch(MainActivity a, String id, Done done) { fetch(a, id, done, false, null); }

    /** The same without any toast (background look at a file); `failed` runs on the main thread on failure. */
    static void fetchQuiet(MainActivity a, String id, Done done, Runnable failed) { fetch(a, id, done, true, failed); }

    private static void fetch(MainActivity a, String id, Done done, boolean quiet, Runnable failed) {
        File have = local(a, id);
        if (have != null) { done.file(have); return; }
        FileSms client = a.fileClient();
        if (client == null) { if (!quiet) a.toast("当前账户暂不支持文件短信"); if (failed != null) failed.run(); return; }
        if (!quiet) a.toast("正在加载…");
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
                a.runOnUiThread(() -> { if (failed != null) failed.run(); if (!a.isDestroyed() && !quiet) a.toast(m == null ? "加载失败" : m); });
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
            if (o.outWidth <= 0) return videoFrame(f, maxPx);   // a video: its first picture
            int s = 1; while (Math.max(o.outWidth, o.outHeight) / (s * 2) >= maxPx) s *= 2;
            BitmapFactory.Options d = new BitmapFactory.Options(); d.inSampleSize = s;
            return BitmapFactory.decodeFile(f.getAbsolutePath(), d);
        } catch (Throwable t) { return null; }
    }

    /** The first picture of a local video, at most maxPx wide or high (null for anything else). */
    static Bitmap videoFrame(File f, int maxPx) {
        android.media.MediaMetadataRetriever r = new android.media.MediaMetadataRetriever();
        try {
            r.setDataSource(f.getAbsolutePath());
            Bitmap b = r.getFrameAtTime(0, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            if (b == null) return null;
            int m = Math.max(b.getWidth(), b.getHeight());
            if (m <= maxPx) return b;
            float k = maxPx / (float) m;
            return Bitmap.createScaledBitmap(b, Math.max(1, Math.round(b.getWidth() * k)), Math.max(1, Math.round(b.getHeight() * k)), true);
        } catch (Throwable t) { return null; } finally { try { r.release(); } catch (Throwable ignored) {} }
    }

    private static final java.util.Map<String, Integer> seconds = new java.util.concurrent.ConcurrentHashMap<>();
    /** A video's length in seconds: from the message ("duration"), else from the local file; -1 unknown. */
    static int videoSeconds(Context c, JSONObject f) {
        int d = f.optInt("duration", -1);
        if (d >= 0) return d;
        String id = f.optString("id");
        Integer s = seconds.get(id);
        if (s != null) return s;
        File file = local(c, id);
        if (file == null) return -1;
        android.media.MediaMetadataRetriever r = new android.media.MediaMetadataRetriever();
        int v = -1;
        try { r.setDataSource(file.getAbsolutePath()); String ms = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION); if (ms != null) v = (int) Math.round(Long.parseLong(ms) / 1000.0); }
        catch (Throwable ignored) {} finally { try { r.release(); } catch (Throwable ignored) {} }
        seconds.put(id, v);
        return v;
    }

    // ------------------------------------------------------------------ viewing

    /** Full-screen picture: pinch or double-tap to zoom, drag to move, tap to close. */
    static void viewImage(MainActivity a, String id) { viewImage(a, id, null); }

    /** What an attachment really is (decided from its content when possible): see MediaKind. */
    static String kindOf(Context c, org.json.JSONObject f) { return MediaKind.of(c, f); }

    /** Tap on an attachment whose kind was not known for sure: fetch it, look at it, open it the right way. */
    static void openAuto(MainActivity a, String id, String name, Runnable menu, Runnable changed) {
        fetch(a, id, f -> {
            String k = MediaKind.look(a, id, f);
            if (changed != null) changed.run();
            switch (k) {
                case "video": playVideo(a, id, menu); break;
                case "image": viewImage(a, id, menu); break;
                case "audio": Voice.toggle(a, id, changed == null ? () -> {} : changed); break;
                default: a.toast("这个文件手机里打不开，可以长按选“下载”后用其他应用打开");
            }
        });
    }

    /** The picture full screen; holding it opens the same menu as holding the message (download, save as…). */
    static void viewImage(MainActivity a, String id, Runnable menu) {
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
            z.longPress = menu;
            d.setContentView(z);
            d.show();
        });
    }

    /** Plays a video in the app (no other app needed). */
    static void playVideo(MainActivity a, String id) { playVideo(a, id, null); }

    /**
     * Plays a video in the app, like WeChat: the picture whole and centred on black, a round ✕ at the top
     * right, at the bottom a play / pause triangle, the time, a progress bar to drag and the length. While it
     * plays the controls hide after 2 s without a touch; a tap shows or hides them. At the end the triangle
     * (at the bottom or in the middle) plays it again. Holding the picture opens the message menu.
     */
    static void playVideo(MainActivity a, String id, Runnable menu) {
        fetch(a, id, f -> {
            Dialog d = new Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
            android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
            FrameLayout box = new FrameLayout(a); box.setBackgroundColor(Color.BLACK);
            VideoView v = new VideoView(a);
            box.addView(v, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));

            ImageView big = new ImageView(a); big.setImageResource(R.drawable.ic_player_play);
            int bp = a.dp(20); big.setPadding(bp + a.dp(3), bp, bp - a.dp(3), bp);
            android.graphics.drawable.GradientDrawable ring = new android.graphics.drawable.GradientDrawable();
            ring.setShape(android.graphics.drawable.GradientDrawable.OVAL); ring.setColor(0x73000000); ring.setStroke(a.dp(2), 0xddffffff);
            big.setBackground(ring); big.setVisibility(android.view.View.GONE); big.setContentDescription("播放");
            box.addView(big, new FrameLayout.LayoutParams(a.dp(76), a.dp(76), Gravity.CENTER));

            ImageView close = new ImageView(a); close.setImageResource(R.drawable.ic_player_close);
            int cp = a.dp(9); close.setPadding(cp, cp, cp, cp); close.setBackground(a.oval(0x66000000)); close.setContentDescription("关闭");
            FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(a.dp(42), a.dp(42), Gravity.TOP | Gravity.END);
            clp.setMargins(0, a.dp(28), a.dp(16), 0);
            box.addView(close, clp);

            android.widget.LinearLayout bar = new android.widget.LinearLayout(a);
            bar.setGravity(Gravity.CENTER_VERTICAL); bar.setPadding(a.dp(8), a.dp(28), a.dp(16), a.dp(22));
            bar.setBackground(new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x00000000, 0xb0000000}));
            ImageView play = new ImageView(a); play.setImageResource(R.drawable.ic_player_pause);
            int pp = a.dp(10); play.setPadding(pp, pp, pp, pp); play.setContentDescription("暂停");
            bar.addView(play, new android.widget.LinearLayout.LayoutParams(a.dp(44), a.dp(44)));
            android.widget.TextView cur = a.txt("0:00", 12, Color.WHITE, false);
            bar.addView(cur, new android.widget.LinearLayout.LayoutParams(-2, -2));
            android.widget.SeekBar seek = new android.widget.SeekBar(a);
            android.content.res.ColorStateList white = android.content.res.ColorStateList.valueOf(Color.WHITE);
            seek.setProgressTintList(white); seek.setThumbTintList(white); seek.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0x66ffffff));
            bar.addView(seek, new android.widget.LinearLayout.LayoutParams(0, a.dp(36), 1));
            android.widget.TextView total = a.txt("0:00", 12, Color.WHITE, false);
            bar.addView(total, new android.widget.LinearLayout.LayoutParams(-2, -2));
            box.addView(bar, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));

            final boolean[] done = {false}, dragging = {false}, shown = {true};
            Runnable hide = () -> { if (v.isPlaying() && !dragging[0]) { shown[0] = false; close.animate().alpha(0f).setDuration(200); bar.animate().alpha(0f).setDuration(200); } };
            Runnable showControls = () -> {
                shown[0] = true; close.animate().alpha(1f).setDuration(150); bar.animate().alpha(1f).setDuration(150);
                ui.removeCallbacks(hide); ui.postDelayed(hide, 2000);
            };
            Runnable sync = () -> {
                boolean playing = v.isPlaying();
                play.setImageResource(playing ? R.drawable.ic_player_pause : R.drawable.ic_player_play);
                play.setContentDescription(playing ? "暂停" : "播放");
                big.setVisibility(playing ? android.view.View.GONE : android.view.View.VISIBLE);
                if (!playing) { ui.removeCallbacks(hide); shown[0] = true; close.setAlpha(1f); bar.setAlpha(1f); }
            };
            Runnable toggle = () -> {
                if (v.isPlaying()) v.pause();
                else { if (done[0]) { v.seekTo(0); done[0] = false; } v.start(); }
                sync.run(); showControls.run();
            };
            Runnable tick = new Runnable() {
                @Override public void run() {
                    if (!d.isShowing()) return;
                    int dur = Math.max(0, v.getDuration()), pos = done[0] ? dur : Math.max(0, v.getCurrentPosition());
                    if (!dragging[0]) { seek.setMax(Math.max(1, dur)); seek.setProgress(pos); cur.setText(clock(pos)); }
                    total.setText(clock(dur));
                    ui.postDelayed(this, 250);
                }
            };
            play.setOnClickListener(x -> toggle.run());
            big.setOnClickListener(x -> toggle.run());
            close.setOnClickListener(x -> d.dismiss());
            android.view.View.OnClickListener tap = x -> { if (shown[0] && v.isPlaying()) hide.run(); else showControls.run(); };
            box.setOnClickListener(tap); v.setOnClickListener(tap);
            bar.setOnClickListener(x -> showControls.run());
            if (menu != null) { box.setOnLongClickListener(x -> { menu.run(); return true; }); v.setOnLongClickListener(x -> { menu.run(); return true; }); }
            seek.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(android.widget.SeekBar s, int p, boolean user) { if (user) cur.setText(clock(p)); }
                @Override public void onStartTrackingTouch(android.widget.SeekBar s) { dragging[0] = true; ui.removeCallbacks(hide); }
                @Override public void onStopTrackingTouch(android.widget.SeekBar s) {
                    dragging[0] = false; done[0] = false; v.seekTo(s.getProgress()); if (!v.isPlaying()) v.start(); sync.run(); showControls.run();
                }
            });
            v.setVideoURI(Uri.fromFile(f));
            v.setOnPreparedListener(p -> { v.start(); sync.run(); showControls.run(); });
            v.setOnCompletionListener(p -> { done[0] = true; sync.run(); });
            v.setOnErrorListener((p, w, e) -> { a.toast("这个视频的格式手机播放不了，可以长按选“下载”后用其他应用打开"); d.dismiss(); if (menu != null) menu.run(); return true; });
            d.setContentView(box);
            d.setOnDismissListener(x -> { ui.removeCallbacksAndMessages(null); v.stopPlayback(); });
            d.show();
            ui.post(tick);
        });
    }

    private static String clock(int ms) { int s = Math.max(0, ms) / 1000; return s / 60 + ":" + String.format(java.util.Locale.ROOT, "%02d", s % 60); }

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
                // it turned out to be a video (some phones mark their videos as audio): play the picture too
                if ("video".equals(MediaKind.look(a, id, f))) { changed.run(); playVideo(a, id, null); return; }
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
        Runnable longPress;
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
                @Override public void onLongPress(MotionEvent e) { if (longPress != null) longPress.run(); }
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
