package club.daishenghui.linefacet;

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.view.Surface;

import java.nio.ByteBuffer;

/**
 * Decodes received H.264 access units (pulled from VideoLink) and renders them to a Surface with
 * MediaCodec. Fed Annex B units whose keyframes carry SPS+PPS, so the decoder picks up the real
 * dimensions in-band; a lost or late unit is dropped and a keyframe (requested over RTCP) recovers.
 */
public final class H264Decoder {
    private final Surface surface;
    private volatile boolean closed;
    private Thread loop;

    public H264Decoder(Surface surface) { this.surface = surface; }

    public void start() { closed = false; loop = new Thread(this::run, "lf-h264-dec"); loop.start(); }

    public void release() {
        closed = true;
        Thread t = loop; loop = null;
        if (t != null) try { t.join(600); } catch (InterruptedException ignored) {}
    }

    private void run() {
        MediaCodec codec = null;
        try {
            MediaFormat f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 640, 480);
            try { f.setInteger(MediaFormat.KEY_LOW_LATENCY, 1); } catch (Exception ignored) {}
            codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            codec.configure(f, surface, null, 0);
            // Fill the whole surface and crop the overflow, keeping the aspect ratio, instead of letterboxing
            // (otherwise a portrait screen showing a differently-shaped frame leaves the background on the sides).
            try { codec.setVideoScalingMode(MediaCodec.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING); } catch (Exception ignored) {}
            codec.start();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            while (!closed) {
                byte[] au = VideoLink.pollDecode();
                if (au != null) {
                    int idx = codec.dequeueInputBuffer(10_000);
                    if (idx >= 0) {
                        ByteBuffer in = codec.getInputBuffer(idx);
                        if (in != null) { in.clear(); in.put(au); codec.queueInputBuffer(idx, 0, au.length, System.nanoTime() / 1000, 0); }
                    }
                    // no free input buffer: drop this unit, a keyframe will recover
                }
                int o = codec.dequeueOutputBuffer(info, au != null ? 0 : 10_000);
                while (o >= 0) { codec.releaseOutputBuffer(o, true); o = codec.dequeueOutputBuffer(info, 0); }
            }
        } catch (Exception e) {
            if (!closed) AppLog.w("视频解码失败", e);
        } finally {
            if (codec != null) { try { codec.stop(); } catch (Exception ignored) {} try { codec.release(); } catch (Exception ignored) {} }
        }
    }
}
