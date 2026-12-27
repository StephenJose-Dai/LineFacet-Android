package club.daishenghui.linefacet;

import java.util.ArrayDeque;

/**
 * Pipe between the native H.264 codec (Java) and the SIP engine (Python) for a video call.
 * Encoder -> engine: encoded Annex B access units with their presentation time, pulled in order by
 * the engine's VideoSession and sent over RTP. Engine -> decoder: received access units queued for
 * the decoder to render. A keyframe flag lets either side ask the local encoder for an IDR (on
 * connect, camera switch, or an RTCP PLI/FIR from the peer). Order matters for H.264, so these are
 * FIFO queues; on overflow we drop and force a keyframe rather than send broken references.
 */
public final class VideoLink {
    private VideoLink() {}
    private static final int MAX = 60;
    private static final ArrayDeque<byte[]> outQ = new ArrayDeque<>();   // encoded, to send
    private static final ArrayDeque<Long> outPts = new ArrayDeque<>();
    private static final ArrayDeque<byte[]> inQ = new ArrayDeque<>();    // received, to decode
    private static volatile boolean forceKey, front = true, active;
    private static volatile long lastPts;

    // ---- encoder side (Java) ----
    static synchronized void pushEncoded(byte[] au, long ptsUs) {
        if (outQ.size() >= MAX) { outQ.clear(); outPts.clear(); forceKey = true; }
        outQ.add(au); outPts.add(ptsUs);
    }
    static synchronized byte[] pollDecode() { return inQ.poll(); }
    static boolean takeForceKey() { boolean f = forceKey; forceKey = false; return f; }

    // ---- engine side (Python, via jclass) ----
    public static synchronized byte[] encodedFrame() {
        byte[] a = outQ.poll(); Long p = outPts.poll(); lastPts = p == null ? 0 : p; return a;
    }
    public static long encodedPts() { return lastPts; }
    public static synchronized void decode(byte[] au) {
        if (inQ.size() >= MAX) inQ.clear();
        inQ.add(au);
    }
    public static void forceKeyframe() { forceKey = true; }
    public static synchronized void clear() { outQ.clear(); outPts.clear(); inQ.clear(); forceKey = false; }

    // ---- shared flags ----
    static void active(boolean on) { active = on; if (!on) clear(); }
    public static boolean active() { return active; }
    static void front(boolean f) { front = f; }
    public static boolean front() { return front; }
}
