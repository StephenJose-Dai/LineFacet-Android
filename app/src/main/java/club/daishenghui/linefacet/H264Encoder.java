package club.daishenghui.linefacet;

import android.content.Context;
import android.graphics.ImageFormat;
import android.hardware.camera2.*;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Size;
import android.view.Surface;
import android.view.WindowManager;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Captures with Camera2, rotates each frame upright (the Linefacet PC client ignores video-orientation,
 * so the picture must be rotated before encoding, not signalled) and encodes H.264 with MediaCodec.
 * Encoded Annex B access units go to VideoLink; keyframes carry SPS+PPS. The engine moves them over RTP.
 * open(front, preview) also renders the live camera to a preview Surface for the local self-view.
 */
public final class H264Encoder {
    private static final int W = 1280, H = 720, FPS = 20, BITRATE = 1_200_000, GOP = 2;
    private final CameraManager cams;
    private HandlerThread thread; private Handler handler;
    private CameraDevice device; private CameraCaptureSession session;
    private ImageReader reader; private MediaCodec codec;
    private Surface preview; private byte[] csd;              // cached SPS+PPS (Annex B)
    private int gen, rot, outW, outH; private boolean front = true; private volatile boolean closed;
    private final ByteArrayOutputStream au = new ByteArrayOutputStream(64 * 1024);

    public H264Encoder() { cams = (CameraManager) App.get().getSystemService(Context.CAMERA_SERVICE); }

    public synchronized void open(boolean useFront, Surface previewSurface) {
        closed = false; front = useFront; preview = previewSurface; VideoLink.front(useFront);
        if (handler == null) { thread = new HandlerThread("lf-h264-enc"); thread.start(); handler = new Handler(thread.getLooper()); }
        final int g = ++gen; handler.post(() -> start(g));
    }
    public synchronized void flip() { open(!front, preview); }
    public void forceKeyframe() { Handler h = handler; if (h != null) h.post(this::requestSync); }
    public synchronized void release() {
        closed = true; gen++; Handler h = handler;
        if (h != null) h.post(this::teardown);
        HandlerThread t = thread; thread = null; handler = null; if (t != null) t.quitSafely();
    }

    private void requestSync() {
        try { if (codec != null) { android.os.Bundle b = new android.os.Bundle(); b.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0); codec.setParameters(b); } } catch (Exception ignored) {}
    }

    private void teardown() {
        try { if (session != null) session.close(); } catch (Exception ignored) {}
        try { if (device != null) device.close(); } catch (Exception ignored) {}
        try { if (codec != null) { codec.stop(); codec.release(); } } catch (Exception ignored) {}
        try { if (reader != null) reader.close(); } catch (Exception ignored) {}
        session = null; device = null; codec = null; reader = null; csd = null;
    }

    private void start(int g) {
        if (g != gen) return; teardown();
        try {
            String id = pickCamera(front);
            if (id == null) { AppLog.w("找不到摄像头", null); return; }
            CameraCharacteristics cc = cams.getCameraCharacteristics(id);
            Size cap = pickSize(cc);
            Integer so = cc.get(CameraCharacteristics.SENSOR_ORIENTATION);
            int sensor = so == null ? 0 : so;
            rot = front ? (sensor + deviceDegrees()) % 360 : (sensor - deviceDegrees() + 360) % 360;
            boolean swap = rot % 180 != 0;
            outW = swap ? cap.getHeight() : cap.getWidth();
            outH = swap ? cap.getWidth() : cap.getHeight();
            startCodec();
            reader = ImageReader.newInstance(cap.getWidth(), cap.getHeight(), ImageFormat.YUV_420_888, 2);
            reader.setOnImageAvailableListener(r -> onFrame(r, g), handler);
            List<Surface> targets = new ArrayList<>(); targets.add(reader.getSurface());
            if (preview != null) targets.add(preview);
            openCamera(id, g, targets);
        } catch (SecurityException e) { AppLog.w("没有摄像头权限", e); }
        catch (Exception e) { AppLog.w("打开编码器失败", e); }
    }

    private void startCodec() throws Exception {
        MediaFormat f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, outW, outH);
        f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
        f.setInteger(MediaFormat.KEY_BIT_RATE, BITRATE);
        f.setInteger(MediaFormat.KEY_FRAME_RATE, FPS);
        f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, GOP);
        f.setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR);
        try { f.setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileConstrainedBaseline); f.setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.AVCLevel31); } catch (Exception ignored) {}
        codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        codec.start();
    }

    @SuppressWarnings("MissingPermission")
    private void openCamera(String id, int g, List<Surface> targets) throws Exception {
        cams.openCamera(id, new CameraDevice.StateCallback() {
            @Override public void onOpened(CameraDevice cam) {
                if (g != gen) { cam.close(); return; }
                device = cam;
                try {
                    cam.createCaptureSession(targets, new CameraCaptureSession.StateCallback() {
                        @Override public void onConfigured(CameraCaptureSession s) {
                            if (g != gen) { s.close(); return; }
                            session = s;
                            try {
                                CaptureRequest.Builder b = cam.createCaptureRequest(CameraDevice.TEMPLATE_RECORD);
                                for (Surface t : targets) b.addTarget(t);
                                b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO);
                                s.setRepeatingRequest(b.build(), null, handler);
                            } catch (Exception e) { AppLog.w("预览启动失败", e); }
                        }
                        @Override public void onConfigureFailed(CameraCaptureSession s) { AppLog.w("摄像头会话失败", null); }
                    }, handler);
                } catch (Exception e) { AppLog.w("创建会话失败", e); }
            }
            @Override public void onDisconnected(CameraDevice cam) { cam.close(); if (device == cam) device = null; }
            @Override public void onError(CameraDevice cam, int err) { cam.close(); AppLog.w("摄像头错误 " + err, null); }
        }, handler);
    }

    private void onFrame(ImageReader r, int g) {
        Image img = null;
        try {
            img = r.acquireLatestImage();
            if (img == null || g != gen || closed || codec == null) return;
            byte[] i420 = toI420(img);
            int w = img.getWidth(), hh = img.getHeight();
            byte[] up = rot == 0 ? i420 : rotateI420(i420, w, hh, rot);
            if (VideoLink.takeForceKey()) requestSync();
            feed(up, img.getTimestamp() / 1000);   // ns -> us
            drain();
        } catch (Exception e) {
            // never let one frame kill the session
        } finally { if (img != null) img.close(); }
    }

    private void feed(byte[] i420, long ptsUs) {
        try {
            int idx = codec.dequeueInputBuffer(0);
            if (idx < 0) return;
            Image in = codec.getInputImage(idx);
            if (in == null) { codec.queueInputBuffer(idx, 0, 0, ptsUs, 0); return; }
            fillI420(in, i420, outW, outH);
            codec.queueInputBuffer(idx, 0, outW * outH * 3 / 2, ptsUs, 0);
        } catch (Exception ignored) {}
    }

    private void drain() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        while (true) {
            int idx;
            try { idx = codec.dequeueOutputBuffer(info, 0); } catch (Exception e) { return; }
            if (idx < 0) return;
            ByteBuffer out = codec.getOutputBuffer(idx);
            if (out != null && info.size > 0) {
                byte[] data = new byte[info.size]; out.position(info.offset); out.get(data);
                if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                    csd = data;                                   // SPS+PPS, keep for every keyframe
                } else {
                    boolean key = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                    au.reset();
                    if (key && csd != null) au.write(csd, 0, csd.length);
                    au.write(data, 0, data.length);
                    VideoLink.pushEncoded(au.toByteArray(), info.presentationTimeUs);
                }
            }
            codec.releaseOutputBuffer(idx, false);
        }
    }

    // ---- helpers ----
    private int deviceDegrees() {
        try {
            WindowManager wm = (WindowManager) App.get().getSystemService(Context.WINDOW_SERVICE);
            switch (wm.getDefaultDisplay().getRotation()) {
                case Surface.ROTATION_90: return 90; case Surface.ROTATION_180: return 180; case Surface.ROTATION_270: return 270; default: return 0;
            }
        } catch (Exception e) { return 0; }
    }
    private String pickCamera(boolean f) throws CameraAccessException {
        int want = f ? CameraCharacteristics.LENS_FACING_FRONT : CameraCharacteristics.LENS_FACING_BACK; String any = null;
        for (String id : cams.getCameraIdList()) {
            Integer lf = cams.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING);
            if (lf == null) continue; if (any == null) any = id; if (lf == want) return id;
        }
        return any;
    }
    private Size pickSize(CameraCharacteristics cc) {
        try {
            StreamConfigurationMap m = cc.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            Size best = null; long target = (long) W * H;
            for (Size s : m.getOutputSizes(ImageFormat.YUV_420_888)) {
                if (s.getWidth() > W || s.getHeight() > H) continue;
                if (best == null || Math.abs((long) s.getWidth() * s.getHeight() - target) < Math.abs((long) best.getWidth() * best.getHeight() - target)) best = s;
            }
            return best != null ? best : new Size(640, 480);
        } catch (Exception e) { return new Size(640, 480); }
    }

    /** YUV_420_888 -> I420 planar (Y, then U, then V), honouring strides. */
    private static byte[] toI420(Image img) {
        int w = img.getWidth(), h = img.getHeight(); Image.Plane[] p = img.getPlanes();
        byte[] out = new byte[w * h * 3 / 2];
        copyPlane(p[0].getBuffer(), p[0].getRowStride(), p[0].getPixelStride(), w, h, out, 0);
        int cw = w / 2, ch = h / 2;
        copyPlane(p[1].getBuffer(), p[1].getRowStride(), p[1].getPixelStride(), cw, ch, out, w * h);
        copyPlane(p[2].getBuffer(), p[2].getRowStride(), p[2].getPixelStride(), cw, ch, out, w * h + cw * ch);
        return out;
    }
    private static void copyPlane(ByteBuffer b, int rowStride, int pixStride, int w, int h, byte[] out, int off) {
        int pos = off;
        for (int row = 0; row < h; row++) {
            int base = row * rowStride;
            if (pixStride == 1) { for (int c = 0; c < w; c++) out[pos++] = b.get(base + c); }
            else { for (int c = 0; c < w; c++) out[pos++] = b.get(base + c * pixStride); }
        }
    }
    /** Rotate an I420 buffer by 90/180/270 (no mirror; the transmitted picture must look normal). */
    private static byte[] rotateI420(byte[] in, int w, int h, int rotation) {
        byte[] out = new byte[in.length]; int cw = w / 2, ch = h / 2, ys = w * h, us = ys + cw * ch;
        rotPlane(in, 0, w, h, out, 0, rotation);
        rotPlane(in, ys, cw, ch, out, ys, rotation);
        rotPlane(in, us, cw, ch, out, us, rotation);
        return out;
    }
    private static void rotPlane(byte[] in, int inOff, int w, int h, byte[] out, int outOff, int rotation) {
        for (int j = 0; j < h; j++) for (int i = 0; i < w; i++) {
            int oi, oj, ow = (rotation % 180 != 0) ? h : w;
            if (rotation == 90) { oi = h - 1 - j; oj = i; }
            else if (rotation == 180) { oi = w - 1 - i; oj = h - 1 - j; }
            else { oi = j; oj = w - 1 - i; }      // 270
            out[outOff + oj * ow + oi] = in[inOff + j * w + i];
        }
    }
    /** Copy I420 into a MediaCodec flexible-YUV input image, honouring its plane strides. */
    private static void fillI420(Image img, byte[] i420, int w, int h) {
        Image.Plane[] p = img.getPlanes(); int cw = w / 2, ch = h / 2;
        writePlane(p[0], i420, 0, w, h);
        writePlane(p[1], i420, w * h, cw, ch);
        writePlane(p[2], i420, w * h + cw * ch, cw, ch);
    }
    private static void writePlane(Image.Plane plane, byte[] src, int off, int w, int h) {
        ByteBuffer b = plane.getBuffer(); int rowStride = plane.getRowStride(), pix = plane.getPixelStride(), pos = off;
        for (int row = 0; row < h; row++) {
            int base = row * rowStride;
            if (pix == 1) { b.position(base); b.put(src, pos, w); pos += w; }
            else { for (int c = 0; c < w; c++) b.put(base + c * pix, src[pos++]); }
        }
    }
}
