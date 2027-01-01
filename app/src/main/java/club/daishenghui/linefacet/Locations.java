package club.daishenghui.linefacet;

import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.LruCache;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 位置 (like WeChat): send where I am as a message, or share my live position with one extension.
 *
 * A sent location is an ordinary text message, readable anywhere (also by an old client or a phone's SMS app):
 * <pre>[位置] 名称\n地址\nhttps://uri.amap.com/marker?position=经度,纬度&name=名称&coordinate=wgs84</pre>
 * and LineFacet shows it as a card with a small map. Live sharing goes over SIP MESSAGE
 * application/vnd.linefacet.location+json (docs/server/实时位置共享.md); nothing of it is stored.
 */
final class Locations {
    private Locations() {}
    private static final Handler ui = new Handler(Looper.getMainLooper());
    private static final ExecutorService net = Executors.newFixedThreadPool(3);

    /** The 位置 tile of the ⊕ panel. {@code send} sends a text into the conversation (private or group). */
    static void menu(MainActivity a, String peer, Consumer<String> send) {
        boolean live = !Groups.is(peer);
        a.menu("位置", m -> {
            m.add("发送位置", () -> pickAndSend(a, send));
            if (live) m.add("共享实时位置", () -> shareLive(a, peer));
        });
    }

    // ------------------------------------------------------------------ message text

    static final class Place { double lat, lon; String name = "", address = ""; }
    private static final Pattern LINK = Pattern.compile("https://uri\\.amap\\.com/marker\\?position=(-?[0-9.]+),(-?[0-9.]+)(?:&name=([^&\\s]*))?[^\\s]*");

    static String text(Place p) {
        String name = p.name.isEmpty() ? Lang.L("我的位置") : p.name;
        String enc;
        try { enc = URLEncoder.encode(name, "UTF-8").replace("+", "%20"); } catch (Exception e) { enc = ""; }
        return "[位置] " + name + "\n" + (p.address.isEmpty() ? coords(p.lat, p.lon) : p.address) + "\n"
                + String.format(Locale.ROOT, "https://uri.amap.com/marker?position=%.6f,%.6f&name=%s&coordinate=wgs84&callnative=0", p.lon, p.lat, enc);
    }

    /** A location message, or null for any other text. */
    static Place parse(String text) {
        if (text == null || !text.startsWith("[位置]")) return null;
        Matcher m = LINK.matcher(text);
        if (!m.find()) return null;
        Place p = new Place();
        try { p.lon = Double.parseDouble(m.group(1)); p.lat = Double.parseDouble(m.group(2)); } catch (NumberFormatException e) { return null; }
        if (Math.abs(p.lat) > 90 || Math.abs(p.lon) > 180) return null;
        String[] lines = text.substring(0, m.start()).split("\n");
        p.name = lines[0].replaceFirst("^\\[位置]\\s*", "").trim();
        if (lines.length > 1) p.address = lines[1].trim();
        if (p.name.isEmpty() && m.group(3) != null) try { p.name = URLDecoder.decode(m.group(3), "UTF-8"); } catch (Exception ignored) {}
        return p;
    }

    static String coords(double lat, double lon) { return String.format(Locale.ROOT, "%.5f, %.5f", lat, lon); }

    /** The card inside a message bubble: map, name, address; tap opens a map app (or AMap in the browser). */
    static View card(MainActivity a, Place p, Runnable longPress) {
        LinearLayout c = a.column();
        c.setBackground(a.bg(Color.WHITE, 16));
        c.setClipToOutline(true);
        TextView name = a.txt(p.name.isEmpty() ? "位置" : p.name, 15, 0xff202445, true);
        name.setSingleLine(); name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        name.setPadding(a.dp(12), a.dp(10), a.dp(12), 0);
        c.addView(name, new LinearLayout.LayoutParams(-1, -2));
        TextView addr = a.txt(p.address.isEmpty() ? coords(p.lat, p.lon) : p.address, 12, 0xff8a8fa8, false);
        addr.setSingleLine(); addr.setEllipsize(android.text.TextUtils.TruncateAt.END);
        addr.setPadding(a.dp(12), a.dp(2), a.dp(12), a.dp(8));
        c.addView(addr, new LinearLayout.LayoutParams(-1, -2));
        MapView map = new MapView(a);
        map.interactive = false;
        map.center(p.lat, p.lon, 16);
        map.pin(p.lat, p.lon, 0xffe8453c, "");
        c.addView(map, new LinearLayout.LayoutParams(-1, a.dp(120)));
        c.setOnClickListener(v -> open(a, p));
        map.setOnClickListener(v -> open(a, p));
        if (longPress != null) { c.setOnLongClickListener(v -> { longPress.run(); return true; }); map.setOnLongClickListener(v -> { longPress.run(); return true; }); }
        c.setContentDescription("位置：" + name.getText() + "，" + addr.getText() + "，点一下打开地图");
        return c;
    }

    static void open(MainActivity a, Place p) {
        String label = p.name.isEmpty() ? "位置" : p.name;
        try {
            a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(String.format(Locale.ROOT, "geo:%.6f,%.6f?q=%.6f,%.6f(%s)", p.lat, p.lon, p.lat, p.lon, Uri.encode(label)))));
        } catch (ActivityNotFoundException e) {
            try { a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(linkOf(p)))); }
            catch (ActivityNotFoundException e2) { a.toast("没有可以打开地图的应用"); }
        }
    }
    private static String linkOf(Place p) { String t = text(p); return t.substring(t.lastIndexOf('\n') + 1); }

    // ------------------------------------------------------------------ where am I

    /** One fresh position (GNSS or network), or null after about 15 s. Asks for the permission first. */
    static void fix(MainActivity a, Consumer<Location> done) {
        if (!Position.allowed(a)) { a.toast("请先允许定位权限"); Position.ask(a); done.accept(null); return; }
        if (!Position.on(a)) { a.toast("请先打开手机定位"); Position.turnOn(a); done.accept(null); return; }
        LocationManager m = (LocationManager) a.getSystemService(Context.LOCATION_SERVICE);
        if (m == null) { done.accept(null); return; }
        final Location[] best = {null};
        final boolean[] over = {false};
        final List<LocationListener> ls = new ArrayList<>();
        Runnable finish = () -> {
            if (over[0]) return; over[0] = true;
            for (LocationListener l : ls) try { m.removeUpdates(l); } catch (RuntimeException ignored) {}
            done.accept(best[0]);
        };
        try {
            for (String p : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER}) {
                if (!m.getAllProviders().contains(p)) continue;
                Location last = m.getLastKnownLocation(p);
                if (last != null && ageMs(last) < 120_000 && (best[0] == null || last.getAccuracy() < best[0].getAccuracy())) best[0] = last;
                LocationListener l = loc -> {
                    if (best[0] == null || loc.getAccuracy() <= best[0].getAccuracy() || ageMs(best[0]) > 30_000) best[0] = loc;
                    if (loc.getAccuracy() <= 50) finish.run();
                };
                ls.add(l);
                if (m.isProviderEnabled(p)) m.requestLocationUpdates(p, 1000, 0, l, Looper.getMainLooper());
            }
        } catch (SecurityException e) { finish.run(); return; }
        if (best[0] != null && best[0].getAccuracy() <= 30 && ageMs(best[0]) < 20_000) { finish.run(); return; }
        ui.postDelayed(finish, best[0] != null ? 6000 : 15000);
    }
    private static long ageMs(Location l) { return (SystemClock.elapsedRealtimeNanos() - l.getElapsedRealtimeNanos()) / 1_000_000; }

    /** Name and address of a position (the phone's own geocoder; OpenStreetMap when the phone has none). */
    static void name(Context c, double lat, double lon, Consumer<String[]> done) {
        net.execute(() -> {
            String name = "", address = "";
            try {
                if (Geocoder.isPresent()) {
                    List<Address> r = new Geocoder(c, Locale.CHINA).getFromLocation(lat, lon, 1);
                    if (r != null && !r.isEmpty()) {
                        Address x = r.get(0);
                        address = x.getAddressLine(0) == null ? "" : x.getAddressLine(0);
                        name = first(x.getFeatureName(), x.getThoroughfare(), x.getSubLocality(), x.getLocality());
                        if (name.matches("[0-9\\-号]*")) name = first(x.getThoroughfare() == null ? null : x.getThoroughfare() + (x.getSubThoroughfare() == null ? "" : x.getSubThoroughfare()), x.getSubLocality(), x.getLocality());
                    }
                }
            } catch (Exception e) { AppLog.w("无法查询地址：" + e.getClass().getSimpleName()); }
            if (address.isEmpty()) try {
                HttpURLConnection h = (HttpURLConnection) new URL(String.format(Locale.ROOT, "https://nominatim.openstreetmap.org/reverse?format=jsonv2&zoom=18&accept-language=zh-CN&lat=%.6f&lon=%.6f", lat, lon)).openConnection();
                h.setConnectTimeout(6000); h.setReadTimeout(6000);
                h.setRequestProperty("User-Agent", "LineFacet/" + BuildConfig.VERSION_NAME);
                try (InputStream in = h.getInputStream()) {
                    JSONObject o = new JSONObject(new String(readAll(in), "UTF-8"));
                    address = o.optString("display_name");
                    name = o.optString("name");
                    if (name.isEmpty() && !address.isEmpty()) name = address.split(",")[0].trim();
                    // Nominatim writes small→large with commas; reverse it into the usual Chinese order
                    String[] parts = address.split(",\\s*");
                    StringBuilder b = new StringBuilder();
                    for (int i = parts.length - 1; i >= 0; i--) if (!parts[i].matches("[0-9]{5,6}|中国")) b.append(parts[i]);
                    if (b.length() > 0) address = b.toString();
                }
            } catch (Exception e) { AppLog.w("无法联网查询地址：" + e.getClass().getSimpleName()); }
            String n = name, ad = address;
            ui.post(() -> done.accept(new String[]{n, ad}));
        });
    }
    private static String first(String... s) { for (String x : s) if (x != null && !x.trim().isEmpty()) return x.trim(); return ""; }
    private static byte[] readAll(InputStream in) throws java.io.IOException {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream(); byte[] b = new byte[8192]; int n;
        while ((n = in.read(b)) > 0) o.write(b, 0, n);
        return o.toByteArray();
    }

    // ------------------------------------------------------------------ 发送位置

    /** Full-screen map at my position (drag to move the pin, like WeChat), the name and address, then 发送. */
    static void pickAndSend(MainActivity a, Consumer<String> send) {
        Dialog d = new Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        FrameLayout root = new FrameLayout(a);
        MapView map = new MapView(a);
        root.addView(map, new FrameLayout.LayoutParams(-1, -1));
        map.centerPin = true;
        TextView top = a.txt("发送位置", 17, 0xff202445, true);
        top.setGravity(Gravity.CENTER);
        top.setBackground(a.bg(0xf2ffffff, 24));
        FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(-2, a.dp(44), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        tp.topMargin = a.dp(18); top.setPadding(a.dp(22), 0, a.dp(22), 0);
        root.addView(top, tp);
        TextView back = a.txt("✕", 20, 0xff202445, true);
        back.setGravity(Gravity.CENTER); back.setBackground(a.oval(0xf2ffffff));
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(a.dp(44), a.dp(44), Gravity.TOP | Gravity.START);
        bp.topMargin = a.dp(18); bp.leftMargin = a.dp(14);
        root.addView(back, bp);
        back.setOnClickListener(v -> d.dismiss()); back.setContentDescription("关闭");

        LinearLayout card = a.column();
        card.setBackground(a.bg(Color.WHITE, 26));
        card.setPadding(a.dp(18), a.dp(14), a.dp(18), a.dp(16));
        TextView name = a.txt("正在定位…", 17, 0xff202445, true);
        name.setSingleLine(); name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        TextView addr = a.txt("", 13, 0xff8a8fa8, false);
        addr.setMaxLines(2);
        card.addView(name, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(-1, -2); ap.topMargin = a.dp(4);
        card.addView(addr, ap);
        LinearLayout row = a.row(); row.setGravity(Gravity.CENTER_VERTICAL);
        TextView mine = a.action("回到我的位置", 0xff634af1, 0xffeeebff, null);
        TextView go = a.action("发送", Color.WHITE, 0xff19b967, null);
        go.setEnabled(false); go.setAlpha(.5f);
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(0, a.dp(46), 1); mp.rightMargin = a.dp(10);
        row.addView(mine, mp);
        row.addView(go, new LinearLayout.LayoutParams(0, a.dp(46), 1));
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2); rp.topMargin = a.dp(14);
        card.addView(row, rp);
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        cp.setMargins(a.dp(12), 0, a.dp(12), a.dp(16));
        root.addView(card, cp);

        final Place place = new Place();
        final double[] here = {Double.NaN, Double.NaN};
        final int[] ask = {0};
        Runnable lookup = () -> {
            int n = ++ask[0];
            place.lat = map.lat(); place.lon = map.lon(); place.name = ""; place.address = "";
            name.setText(Lang.L("正在查询地址…")); addr.setText(coords(place.lat, place.lon));
            go.setEnabled(true); go.setAlpha(1f);
            name(a, place.lat, place.lon, r -> {
                if (n != ask[0]) return;
                place.name = r[0]; place.address = r[1];
                name.setText(r[0].isEmpty() ? Lang.L("地图上选定的位置") : r[0]);
                addr.setText(r[1].isEmpty() ? coords(place.lat, place.lon) : r[1]);
            });
        };
        map.moved = () -> { ui.removeCallbacksAndMessages(map); ui.postAtTime(lookup, map, SystemClock.uptimeMillis() + 600); };
        mine.setOnClickListener(v -> { if (!Double.isNaN(here[0])) { map.center(here[0], here[1], 17); lookup.run(); } });
        go.setOnClickListener(v -> { d.dismiss(); send.accept(text(place)); });

        d.setContentView(root);
        d.setOnDismissListener(x -> ui.removeCallbacksAndMessages(map));
        d.show();
        fix(a, l -> {
            if (!d.isShowing()) return;
            if (l == null) { name.setText(Lang.L("无法确定当前位置")); addr.setText(Lang.L("可以拖动地图，选一个位置发送")); map.center(39.9087, 116.3975, 11); return; }
            here[0] = l.getLatitude(); here[1] = l.getLongitude();
            map.center(here[0], here[1], 17);
            map.me(here[0], here[1], l.getAccuracy());
            lookup.run();
        });
    }

    // ------------------------------------------------------------------ 共享实时位置

    private static final Set<String> shown = new HashSet<>();
    private static String sharingWith = "";
    private static int lastError;

    /** From MainActivity.refresh(): someone started sharing with us → offer to watch it (once per share). */
    static void watch(MainActivity a, JSONObject snap) {
        JSONObject in = snap.optJSONObject("live_in");
        Set<String> now = new HashSet<>();
        if (in != null) for (java.util.Iterator<String> it = in.keys(); it.hasNext(); ) now.add(it.next());
        for (String p : now) {
            if (shown.contains(p) || p.equals(sharingWith)) continue;
            shown.add(p);
            a.menu(Contacts.label(a, p) + Lang.L(" 正在和你共享实时位置"), m -> {
                m.add("查看并共享我的位置", () -> shareLive(a, p));
            });
        }
        shown.retainAll(now);
    }

    /** Both positions on one map; mine goes out every 5 s until 结束共享 (or the screen is closed). */
    static void shareLive(MainActivity a, String peer) {
        if (!sharingWith.isEmpty()) { a.toast("已经在和 " + Contacts.label(a, sharingWith) + " 共享位置"); return; }
        if (!Position.allowed(a)) { a.toast("请先允许定位权限"); Position.ask(a); return; }
        if (!Position.on(a)) { a.toast("请先打开手机定位"); Position.turnOn(a); return; }
        LocationManager lm = (LocationManager) a.getSystemService(Context.LOCATION_SERVICE);
        if (lm == null) return;
        sharingWith = peer; shown.add(peer);
        String session = java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        JSONObject err0 = PhoneService.snapshot.optJSONObject("live_error");
        lastError = err0 == null ? 0 : err0.optInt("id");

        Dialog d = new Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        FrameLayout root = new FrameLayout(a);
        MapView map = new MapView(a);
        root.addView(map, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout head = a.column();
        head.setBackground(a.bg(0xf2ffffff, 24));
        head.setPadding(a.dp(18), a.dp(10), a.dp(18), a.dp(10));
        TextView title = a.txt(Lang.L("与 ") + Contacts.label(a, peer) + Lang.L(" 共享实时位置"), 16, 0xff202445, true);
        title.setGravity(Gravity.CENTER); title.setSingleLine(); title.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        TextView status = a.txt("正在定位…", 12, 0xff8a8fa8, false);
        status.setGravity(Gravity.CENTER);
        head.addView(title, new LinearLayout.LayoutParams(-1, -2));
        head.addView(status, new LinearLayout.LayoutParams(-1, -2));
        FrameLayout.LayoutParams hp = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        hp.setMargins(a.dp(14), a.dp(18), a.dp(14), 0);
        root.addView(head, hp);
        LinearLayout bottom = a.row();
        TextView fit = a.action("看全部", 0xff634af1, Color.WHITE, null);
        fit.setBackground(a.bg(Color.WHITE, 24));
        TextView end = a.action("结束共享", Color.WHITE, 0xffdc465d, null);
        end.setBackground(a.bg(0xffdc465d, 24));
        LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(0, a.dp(48), 1); fp.rightMargin = a.dp(12);
        bottom.addView(fit, fp);
        bottom.addView(end, new LinearLayout.LayoutParams(0, a.dp(48), 1));
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        bp.setMargins(a.dp(16), 0, a.dp(16), a.dp(22));
        root.addView(bottom, bp);

        final Location[] mine = {null};
        final long[] sentAt = {0};
        final boolean[] started = {false}, fitted = {false};
        LocationListener l = loc -> mine[0] = loc;
        try {
            for (String p : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER})
                if (lm.getAllProviders().contains(p) && lm.isProviderEnabled(p)) {
                    Location last = lm.getLastKnownLocation(p);
                    if (last != null && ageMs(last) < 120_000 && mine[0] == null) mine[0] = last;
                    lm.requestLocationUpdates(p, 2000, 0, l, Looper.getMainLooper());
                }
        } catch (SecurityException e) { sharingWith = ""; a.toast("没有定位权限"); return; }

        Runnable tick = new Runnable() {
            @Override public void run() {
                if (!d.isShowing()) return;
                Location me = mine[0];
                long now = SystemClock.elapsedRealtime();
                if (me != null && now - sentAt[0] >= 5000) {
                    sentAt[0] = now;
                    a.liveLocation(peer, started[0] ? "update" : "start", me.getLatitude(), me.getLongitude(), me.getAccuracy(), session);
                    started[0] = true;
                }
                JSONObject snap = PhoneService.snapshot;
                JSONObject in = snap.optJSONObject("live_in"), them = in == null ? null : in.optJSONObject(peer);
                map.clearPins();
                if (me != null) map.me(me.getLatitude(), me.getLongitude(), me.getAccuracy());
                if (them != null) map.pin(them.optDouble("lat"), them.optDouble("lon"), 0xff634af1, Contacts.label(a, peer));
                if (!fitted[0] && me != null) { map.fit(them == null ? 17 : 0); fitted[0] = them != null; }
                JSONObject err = snap.optJSONObject("live_error");
                if (err != null && err.optInt("id") != lastError && peer.equals(err.optString("peer"))) {
                    lastError = err.optInt("id");
                    status.setText(err.optString("text")); status.setTextColor(0xffdc465d);
                } else if (me == null) {
                    status.setText(Lang.L("正在定位…")); status.setTextColor(0xff8a8fa8);
                } else if (status.getCurrentTextColor() != 0xffdc465d || them != null) {
                    status.setTextColor(0xff8a8fa8);
                    status.setText(them != null ? Lang.L("对方正在共享 · 我的位置每 5 秒更新") : Lang.L("我的位置每 5 秒更新 · 等待对方加入"));
                }
                ui.postDelayed(this, 1000);
            }
        };
        fit.setOnClickListener(v -> map.fit(17));
        end.setOnClickListener(v -> d.dismiss());
        d.setContentView(root);
        d.setOnDismissListener(x -> {
            try { lm.removeUpdates(l); } catch (RuntimeException ignored) {}
            ui.removeCallbacks(tick);
            if (started[0]) a.liveLocation(peer, "stop", 0, 0, 0, session);
            sharingWith = "";
            a.toast("已结束位置共享");
        });
        d.show();
        ui.post(tick);
    }

    // ------------------------------------------------------------------ the map

    /**
     * A small tile map (AMap raster tiles, which use GCJ-02 inside China; positions are WGS-84 and converted for
     * drawing). Drag to move, pinch or double-tap to zoom. Tiles are cached in memory.
     */
    static final class MapView extends View {
        private static final LruCache<String, Bitmap> tiles = new LruCache<String, Bitmap>(48 * 1024 * 1024) {
            @Override protected int sizeOf(String k, Bitmap b) { return b.getByteCount(); }
        };
        private static final Set<String> loading = new HashSet<>();
        boolean interactive = true, centerPin;
        Runnable moved;
        private double cx, cy;      // centre in world pixels at zoom z (GCJ-02 Web Mercator)
        private double z = 16;
        private final List<double[]> pins = new ArrayList<>();
        private final List<String> labels = new ArrayList<>();
        private double[] me;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final android.view.ScaleGestureDetector scale;
        private final android.view.GestureDetector gestures;
        private final float density;

        MapView(Context c) {
            super(c);
            density = c.getResources().getDisplayMetrics().density;
            setBackgroundColor(0xfff2efe9);
            scale = new android.view.ScaleGestureDetector(c, new android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override public boolean onScale(android.view.ScaleGestureDetector d) { zoomBy(Math.log(d.getScaleFactor()) / Math.log(2)); return true; }
            });
            gestures = new android.view.GestureDetector(c, new android.view.GestureDetector.SimpleOnGestureListener() {
                @Override public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) { cx += dx / k(); cy += dy / k(); invalidate(); changed(); return true; }
                @Override public boolean onDoubleTap(MotionEvent e) { zoomBy(1); return true; }
                @Override public boolean onSingleTapConfirmed(MotionEvent e) { return performClick(); }
                @Override public void onLongPress(MotionEvent e) { performLongClick(); }
            });
        }
        /** Tiles are 256 px; drawn at the screen's density so the labels stay readable. */
        private float k() { return Math.max(1f, density / 1.5f); }
        private void changed() { if (moved != null) moved.run(); }
        private void zoomBy(double dz) {
            double nz = Math.max(3, Math.min(18, z + dz));
            double f = Math.pow(2, nz - z);
            cx *= f; cy *= f; z = nz;
            invalidate(); changed();
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (!interactive) { return super.onTouchEvent(e); }
            getParent().requestDisallowInterceptTouchEvent(true);
            scale.onTouchEvent(e);
            if (!scale.isInProgress()) gestures.onTouchEvent(e);
            return true;
        }

        void center(double lat, double lon, double zoom) {
            z = zoom; double[] w = world(lat, lon, z); cx = w[0]; cy = w[1]; invalidate();
        }
        double lat() { return unworld(cx, cy, z)[0]; }
        double lon() { return unworld(cx, cy, z)[1]; }
        void pin(double lat, double lon, int color, String label) { pins.add(new double[]{lat, lon, color}); labels.add(label); invalidate(); }
        void me(double lat, double lon, float acc) { me = new double[]{lat, lon, acc}; invalidate(); }
        void clearPins() { pins.clear(); labels.clear(); me = null; }

        /** Everything in view; {@code single} is the zoom when there is only one point. */
        void fit(double single) {
            List<double[]> pts = new ArrayList<>(pins);
            if (me != null) pts.add(me);
            if (pts.isEmpty()) return;
            if (pts.size() == 1 || getWidth() == 0) { center(pts.get(0)[0], pts.get(0)[1], single > 0 ? single : 16); return; }
            for (double zz = 18; zz >= 3; zz--) {
                double minx = 1e18, miny = 1e18, maxx = -1e18, maxy = -1e18;
                for (double[] p : pts) { double[] w = world(p[0], p[1], zz); minx = Math.min(minx, w[0]); maxx = Math.max(maxx, w[0]); miny = Math.min(miny, w[1]); maxy = Math.max(maxy, w[1]); }
                if ((maxx - minx) * k() < getWidth() * 0.7 && (maxy - miny) * k() < getHeight() * 0.55) { z = zz; cx = (minx + maxx) / 2; cy = (miny + maxy) / 2; invalidate(); return; }
            }
        }

        @Override protected void onDraw(Canvas c) {
            super.onDraw(c);
            int w = getWidth(), h = getHeight();
            int iz = (int) Math.round(z);
            double f = Math.pow(2, iz - z);                 // fractional zoom: draw the nearest level scaled
            float ts = (float) (256 / f * k());
            double ox = cx * f, oy = cy * f;                // centre at level iz
            int n = 1 << iz;
            int tx0 = (int) Math.floor((ox - w / 2.0 / k() * f) / 256), ty0 = (int) Math.floor((oy - h / 2.0 / k() * f) / 256);
            int tx1 = (int) Math.floor((ox + w / 2.0 / k() * f) / 256), ty1 = (int) Math.floor((oy + h / 2.0 / k() * f) / 256);
            for (int ty = ty0; ty <= ty1; ty++) {
                if (ty < 0 || ty >= n) continue;
                for (int tx = tx0; tx <= tx1; tx++) {
                    int x = ((tx % n) + n) % n;
                    float sx = (float) (w / 2.0 + (tx * 256 - ox) / f * k()), sy = (float) (h / 2.0 + (ty * 256 - oy) / f * k());
                    Bitmap b = tile(iz, x, ty);
                    if (b != null) c.drawBitmap(b, null, new RectF(sx, sy, sx + ts, sy + ts), paint);
                }
            }
            if (me != null) {
                float[] p = screen(me[0], me[1]);
                double mpp = 156543.03392 * Math.cos(Math.toRadians(me[0])) / Math.pow(2, z) / k();
                float r = (float) Math.min(Math.max(me[2] / mpp, 0), Math.max(w, h));
                paint.setStyle(Paint.Style.FILL); paint.setColor(0x224a8cf7); c.drawCircle(p[0], p[1], r, paint);
                paint.setColor(Color.WHITE); c.drawCircle(p[0], p[1], 9 * density, paint);
                paint.setColor(0xff3b82f6); c.drawCircle(p[0], p[1], 6.5f * density, paint);
            }
            for (int i = 0; i < pins.size(); i++) {
                double[] pt = pins.get(i);
                float[] p = screen(pt[0], pt[1]);
                drawPin(c, p[0], p[1], (int) pt[2]);
                String lb = labels.get(i);
                if (lb != null && !lb.isEmpty()) {
                    paint.setTextSize(12 * density); paint.setTextAlign(Paint.Align.CENTER);
                    float tw = paint.measureText(lb) + 16 * density;
                    paint.setColor(0xee202445);
                    c.drawRoundRect(new RectF(p[0] - tw / 2, p[1] - 62 * density, p[0] + tw / 2, p[1] - 40 * density), 11 * density, 11 * density, paint);
                    paint.setColor(Color.WHITE); c.drawText(lb, p[0], p[1] - 47 * density, paint);
                }
            }
            if (centerPin) drawPin(c, w / 2f, h / 2f, 0xff19b967);
            paint.setTextSize(9 * density); paint.setTextAlign(Paint.Align.RIGHT); paint.setColor(0x99000000);
            c.drawText("© 高德地图", w - 6 * density, h - 5 * density, paint);
        }
        private void drawPin(Canvas c, float x, float y, int color) {
            float s = density;
            Path p = new Path();
            p.moveTo(x, y);
            p.cubicTo(x - 4 * s, y - 12 * s, x - 13 * s, y - 18 * s, x - 13 * s, y - 27 * s);
            p.arcTo(new RectF(x - 13 * s, y - 40 * s, x + 13 * s, y - 14 * s), 180, 180);
            p.cubicTo(x + 13 * s, y - 18 * s, x + 4 * s, y - 12 * s, x, y);
            p.close();
            paint.setStyle(Paint.Style.FILL); paint.setColor(0x33000000); c.drawOval(new RectF(x - 6 * s, y - 2 * s, x + 6 * s, y + 2 * s), paint);
            paint.setColor(color); c.drawPath(p, paint);
            paint.setColor(Color.WHITE); c.drawCircle(x, y - 27 * s, 5 * s, paint);
        }
        private float[] screen(double lat, double lon) {
            double[] wp = world(lat, lon, z);
            return new float[]{(float) (getWidth() / 2.0 + (wp[0] - cx) * k()), (float) (getHeight() / 2.0 + (wp[1] - cy) * k())};
        }

        private Bitmap tile(int zz, int x, int y) {
            String key = zz + "/" + x + "/" + y;
            Bitmap b = tiles.get(key);
            if (b != null) return b;
            synchronized (loading) { if (!loading.add(key)) return null; }
            net.execute(() -> {
                Bitmap got = null;
                try {
                    HttpURLConnection h = (HttpURLConnection) new URL(String.format(Locale.ROOT,
                            "https://webrd0%d.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=8&x=%d&y=%d&z=%d", 1 + ((x + y) & 3), x, y, zz)).openConnection();
                    h.setConnectTimeout(6000); h.setReadTimeout(8000);
                    try (InputStream in = h.getInputStream()) { got = BitmapFactory.decodeStream(in); }
                } catch (Exception ignored) {}
                Bitmap g = got;
                ui.post(() -> {
                    synchronized (loading) { loading.remove(key); }
                    if (g != null) { tiles.put(key, g); invalidate(); }
                });
            });
            return null;
        }

        // WGS-84 → GCJ-02 (AMap tiles) → Web Mercator pixels, and back
        static double[] world(double lat, double lon, double zoom) {
            double[] g = gcj(lat, lon);
            double s = 256 * Math.pow(2, zoom);
            double sin = Math.sin(Math.toRadians(Math.max(-85.0511, Math.min(85.0511, g[0]))));
            return new double[]{(g[1] + 180) / 360 * s, (0.5 - Math.log((1 + sin) / (1 - sin)) / (4 * Math.PI)) * s};
        }
        static double[] unworld(double x, double y, double zoom) {
            double s = 256 * Math.pow(2, zoom);
            double lon = x / s * 360 - 180;
            double lat = Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * y / s))));
            // GCJ → WGS by one fixed-point step (error under a metre)
            double[] g = gcj(lat, lon);
            return new double[]{lat - (g[0] - lat), lon - (g[1] - lon)};
        }
        static double[] gcj(double lat, double lon) {
            if (lon < 72.004 || lon > 137.8347 || lat < 0.8293 || lat > 55.8271) return new double[]{lat, lon};
            double a = 6378245.0, ee = 0.00669342162296594323;
            double x = lon - 105.0, y = lat - 35.0;
            double dLat = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * Math.sqrt(Math.abs(x))
                    + (20.0 * Math.sin(6.0 * x * Math.PI) + 20.0 * Math.sin(2.0 * x * Math.PI)) * 2.0 / 3.0
                    + (20.0 * Math.sin(y * Math.PI) + 40.0 * Math.sin(y / 3.0 * Math.PI)) * 2.0 / 3.0
                    + (160.0 * Math.sin(y / 12.0 * Math.PI) + 320 * Math.sin(y * Math.PI / 30.0)) * 2.0 / 3.0;
            double dLon = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * Math.sqrt(Math.abs(x))
                    + (20.0 * Math.sin(6.0 * x * Math.PI) + 20.0 * Math.sin(2.0 * x * Math.PI)) * 2.0 / 3.0
                    + (20.0 * Math.sin(x * Math.PI) + 40.0 * Math.sin(x / 3.0 * Math.PI)) * 2.0 / 3.0
                    + (150.0 * Math.sin(x / 12.0 * Math.PI) + 300.0 * Math.sin(x / 30.0 * Math.PI)) * 2.0 / 3.0;
            double rad = lat / 180.0 * Math.PI, magic = Math.sin(rad);
            magic = 1 - ee * magic * magic;
            double sq = Math.sqrt(magic);
            dLat = (dLat * 180.0) / ((a * (1 - ee)) / (magic * sq) * Math.PI);
            dLon = (dLon * 180.0) / (a / sq * Math.cos(rad) * Math.PI);
            return new double[]{lat + dLat, lon + dLon};
        }
    }
}
