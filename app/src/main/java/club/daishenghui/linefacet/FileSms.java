package club.daishenghui.linefacet;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Locale;
import org.json.JSONObject;

/**
 * HTTP client for the file-SMS service (Linefacet V26.12.273000+). Uses HTTP Digest (MD5, qop=auth)
 * with the SIP extension/password. Uploading a file also creates the server's audit copy. A cheap GET
 * (login) obtains the Digest nonce first so the upload only transfers once. Blocking; call off the UI
 * thread. The base URL comes from the X-LineFacet-Files header host/port (see FileSms.base()).
 */
final class FileSms {
    private final String base, user, pass;
    private String realm = "", nonce = "", opaque = "", qop = "";
    private int nc;

    FileSms(String base, String user, String pass) { this.base = base; this.user = user; this.pass = pass; }

    /** Build base URL from the X-LineFacet-Files header ("http;port=8769;max=..") and the SIP server host. */
    static String base(String header, String serverHost) {
        if (header == null || header.isEmpty() || serverHost == null || serverHost.isEmpty()) return "";
        String scheme = header.split(";")[0].trim();
        if (!scheme.equals("http") && !scheme.equals("https")) return "";
        int port = 0;
        for (String p : header.split(";")) {
            String t = p.trim();
            if (t.startsWith("port=")) try { port = Integer.parseInt(t.substring(5).trim()); } catch (Exception ignored) {}
        }
        return port > 0 ? scheme + "://" + serverHost + ":" + port : "";
    }

    static long maxBytes(String header) {
        if (header == null) return 0;
        for (String p : header.split(";")) {
            String t = p.trim();
            if (t.startsWith("max=")) try { return Long.parseLong(t.substring(4).trim()); } catch (Exception ignored) {}
        }
        return 0;
    }

    static final class Resp { final int code; final byte[] body; Resp(int c, byte[] b) { code = c; body = b; } }

    private static String md5(String s) throws IOException {
        try {
            byte[] d = MessageDigest.getInstance("MD5").digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format(Locale.US, "%02x", b));
            return sb.toString();
        } catch (Exception e) { throw new IOException("MD5"); }
    }

    private String authHeader(String method, String uri) throws IOException {
        if (nonce.isEmpty()) return null;
        nc++;
        String cnonce = Long.toHexString(new SecureRandom().nextLong());
        String ncv = String.format(Locale.US, "%08x", nc);
        String ha1 = md5(user + ":" + realm + ":" + pass);
        String ha2 = md5(method + ":" + uri);
        boolean authQop = qop.contains("auth");
        String resp = authQop ? md5(ha1 + ":" + nonce + ":" + ncv + ":" + cnonce + ":auth:" + ha2)
                              : md5(ha1 + ":" + nonce + ":" + ha2);
        StringBuilder h = new StringBuilder();
        h.append("Digest username=\"").append(user).append("\", realm=\"").append(realm)
         .append("\", nonce=\"").append(nonce).append("\", uri=\"").append(uri)
         .append("\", response=\"").append(resp).append("\", algorithm=MD5");
        if (authQop) h.append(", qop=auth, nc=").append(ncv).append(", cnonce=\"").append(cnonce).append("\"");
        if (!opaque.isEmpty()) h.append(", opaque=\"").append(opaque).append("\"");
        return h.toString();
    }

    private void parseChallenge(String header) {
        if (header == null) return;
        realm = field(header, "realm"); nonce = field(header, "nonce");
        opaque = field(header, "opaque"); qop = field(header, "qop");
    }

    private static String field(String h, String key) {
        int i = h.indexOf(key + "=");
        if (i < 0) return "";
        i += key.length() + 1;
        if (i < h.length() && h.charAt(i) == '"') { int e = h.indexOf('"', i + 1); return e < 0 ? "" : h.substring(i + 1, e); }
        int e = i; while (e < h.length() && h.charAt(e) != ',' && h.charAt(e) != ' ') e++;
        return h.substring(i, e);
    }

    /** One request with Digest; on 401 it refreshes the challenge and retries once. */
    private Resp request(String method, String uri, byte[] body, String contentType) throws IOException {
        for (int attempt = 0; attempt < 2; attempt++) {
            HttpURLConnection h = (HttpURLConnection) new URL(base + uri).openConnection();
            h.setConnectTimeout(8000); h.setReadTimeout(130000); h.setRequestMethod(method);
            String a = authHeader(method, uri);
            if (a != null) h.setRequestProperty("Authorization", a);
            if (body != null) {
                h.setDoOutput(true); h.setFixedLengthStreamingMode(body.length);
                if (contentType != null) h.setRequestProperty("Content-Type", contentType);
            }
            try {
                if (body != null) try (OutputStream os = h.getOutputStream()) { os.write(body); }
                int code = h.getResponseCode();
                if (code == 401 && attempt == 0) { parseChallenge(h.getHeaderField("WWW-Authenticate")); h.disconnect(); continue; }
                byte[] out = readAll(code < 400 ? h.getInputStream() : h.getErrorStream());
                return new Resp(code, out);
            } finally { h.disconnect(); }
        }
        throw new IOException("auth retry exhausted");
    }

    private static byte[] readAll(InputStream in) throws IOException {
        if (in == null) return new byte[0];
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192]; int n; long total = 0;
        try (InputStream s = in) { while ((n = s.read(buf)) != -1) { bos.write(buf, 0, n); if ((total += n) > 200L * 1024 * 1024) throw new IOException("响应过大"); } }
        return bos.toByteArray();
    }

    /** Any JSON request on the same service (settings sync, see SettingsSync). */
    Resp json(String method, String uri, byte[] body) throws IOException { return request(method, uri, body, body == null ? null : "application/json"); }

    /** Cheap GET to complete Digest login before an upload. */
    boolean login() throws IOException { return request("GET", "/v1/files/limits", null, null).code == 200; }

    boolean numberAllowsFiles(String number) throws IOException {
        Resp r = request("GET", "/v1/numbers/" + URLEncoder.encode(number, "UTF-8"), null, null);
        if (r.code != 200) return false;
        try { return new JSONObject(new String(r.body, "UTF-8")).optBoolean("files", false); } catch (Exception e) { return false; }
    }

    /** Upload raw bytes; returns the server file info (id, kind, mime, …) on 201, else throws with the code. */
    JSONObject upload(String name, byte[] data, String mime) throws IOException {
        Resp r = request("POST", "/v1/files?name=" + URLEncoder.encode(name, "UTF-8"), data, mime);
        if (r.code == 201) try { return new JSONObject(new String(r.body, "UTF-8")); } catch (Exception e) { throw new IOException("上传响应无法解析"); }
        throw new IOException("上传失败 " + r.code + "：" + errOf(r.body));
    }

    void download(String id, File out) throws IOException {
        Resp r = request("GET", "/v1/files/" + id, null, null);
        if (r.code != 200) throw new IOException("下载失败 " + r.code + "：" + errOf(r.body));
        try (OutputStream os = new FileOutputStream(out)) { os.write(r.body); }
    }

    byte[] preview(String id) throws IOException {
        Resp r = request("GET", "/v1/files/" + id + "/preview", null, null);
        if (r.code != 200) throw new IOException("预览不可用 " + r.code);
        return r.body;
    }

    JSONObject info(String id) throws IOException {
        Resp r = request("GET", "/v1/files/" + id + "/info", null, null);
        if (r.code != 200) throw new IOException("信息获取失败 " + r.code);
        try { return new JSONObject(new String(r.body, "UTF-8")); } catch (Exception e) { throw new IOException("解析失败"); }
    }

    private static String errOf(byte[] body) {
        try { return new JSONObject(new String(body, "UTF-8")).optString("error"); } catch (Exception e) { return ""; }
    }
}
