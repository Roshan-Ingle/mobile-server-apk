package com.onebit.mobileserver;

import android.content.Context;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

public class TunnelManager {
    public interface Listener {
        void onStatus(String status);
        void onLiveUrl(String url);
        void onError(String error);
        void onLog(String line);
    }

    public static class CertInfo {
        public final String accountId;
        public final String zoneId;
        public final String apiToken;

        CertInfo(String accountId, String zoneId, String apiToken) {
            this.accountId = accountId;
            this.zoneId = zoneId;
            this.apiToken = apiToken;
        }
    }

    private final Context context;
    private final String siteId;
    private volatile Process process;
    private volatile boolean stopped = false;
    private volatile boolean reconnectRequested = false;

    public TunnelManager(Context context, String siteId) {
        this.context = context.getApplicationContext();
        this.siteId = siteId;
    }

    public static File getCertFile(Context ctx) {
        return new File(new File(ctx.getFilesDir(), ".cloudflared"), "cert.pem");
    }

    public static void cleanupSiteMeta(Context ctx, String siteId) {
        if (siteId == null || siteId.isEmpty()) return;
        new File(ctx.getFilesDir(), "named_" + siteId + ".json").delete();
        new File(ctx.getCacheDir(), "creds_" + siteId + ".json").delete();
        new File(ctx.getCacheDir(), "config_" + siteId + ".yml").delete();
    }

    public static CertInfo loadCertInfo(Context ctx) {
        File f = getCertFile(ctx);
        if (!f.exists()) return null;
        try (FileInputStream fis = new FileInputStream(f)) {
            String pem = readAll(fis);
            StringBuilder b64 = new StringBuilder();
            for (String line : pem.split("\n")) {
                String t = line.trim();
                if (t.isEmpty() || t.startsWith("-----")) continue;
                b64.append(t);
            }
            byte[] decoded = Base64.decode(b64.toString(), Base64.DEFAULT);
            JSONObject obj = new JSONObject(new String(decoded, StandardCharsets.UTF_8));
            String acc = obj.optString("accountID", "");
            String zone = obj.optString("zoneID", "");
            String tok = obj.optString("apiToken", "");
            if (!acc.isEmpty() && !tok.isEmpty()) {
                return new CertInfo(acc, zone, tok);
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    public static String[] createBrowserLoginSession() throws Exception {
        byte[] keyBytes = new byte[32];
        new SecureRandom().nextBytes(keyBytes);
        String tokenKey = Base64.encodeToString(keyBytes, Base64.URL_SAFE | Base64.NO_WRAP);
        String callback = "https://login.cloudflareaccess.org/" + tokenKey;
        String loginUrl = "https://dash.cloudflare.com/argotunnel?aud=&callback=" + URLEncoder.encode(callback, "UTF-8");
        return new String[]{loginUrl, callback};
    }

    public static String pollBrowserLoginCert(String pollUrl, int maxSeconds) {
        long deadline = System.currentTimeMillis() + (maxSeconds * 1000L);
        while (System.currentTimeMillis() < deadline) {
            try {
                HttpURLConnection conn = (HttpURLConnection) new URL(pollUrl).openConnection();
                conn.setRequestMethod("GET");
                conn.setRequestProperty("User-Agent", "cloudflared/2025.11.0");
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(45000);
                int code = conn.getResponseCode();
                if (code == 200) {
                    String body = readAll(conn.getInputStream());
                    conn.disconnect();
                    if (body != null && !body.trim().isEmpty()) {
                        return body;
                    }
                } else {
                    conn.disconnect();
                }
            } catch (Exception ignored) {
            }
            try {
                Thread.sleep(1500);
            } catch (InterruptedException e) {
                break;
            }
        }
        return null;
    }

    public void start(int localPort, String customDomain, Listener listener) {
        stopped = false;
        new Thread(() -> {
            int backoffSec = 3;
            while (!stopped) {
                reconnectRequested = false;
                try {
                    File binary = new File(context.getApplicationInfo().nativeLibraryDir, "libcloudflared.so");
                    if (!binary.exists()) {
                        listener.onError("cloudflared binary missing (ARM64 device required)");
                        return;
                    }

                    String tunnelId;
                    String hostname;
                    String accountTag;
                    String secret;

                    String cleanDomain = customDomain == null ? "" : customDomain.trim().toLowerCase(Locale.US)
                            .replaceFirst("^https?://", "").replaceAll("/.*$", "");

                    if (!cleanDomain.isEmpty()) {
                        CertInfo cert = loadCertInfo(context);
                        if (cert == null) {
                            listener.onError("Tap CF Login first for custom domain");
                            return;
                        }
                        listener.onStatus("Configuring " + cleanDomain + "...");
                        String[] named = provisionNamedTunnel(cert, cleanDomain, listener);
                        tunnelId = named[0];
                        accountTag = named[1];
                        secret = named[2];
                        hostname = cleanDomain;
                    } else {
                        listener.onStatus("Requesting Quick Tunnel...");
                        String[] quick = provisionQuickTunnel();
                        tunnelId = quick[0];
                        hostname = quick[1];
                        accountTag = quick[2];
                        secret = quick[3];
                    }

                    if (stopped) break;

                    String publicUrl = "https://" + hostname;
                    File credsFile = new File(context.getCacheDir(), "creds_" + siteId + ".json");
                    JSONObject creds = new JSONObject();
                    creds.put("AccountTag", accountTag);
                    creds.put("TunnelID", tunnelId);
                    creds.put("TunnelSecret", secret);
                    writeFile(credsFile, creds.toString());

                    File configFile = new File(context.getCacheDir(), "config_" + siteId + ".yml");
                    String yaml = "tunnel: " + tunnelId + "\n"
                            + "credentials-file: " + credsFile.getAbsolutePath() + "\n"
                            + "protocol: http2\n"
                            + "ingress:\n"
                            + "  - hostname: " + hostname + "\n"
                            + "    service: http://127.0.0.1:" + localPort + "\n"
                            + "  - service: http_status:404\n";
                    writeFile(configFile, yaml);

                    listener.onStatus("Resolving Cloudflare edge...");
                    List<String> edgeIps = resolveEdgeIps();
                    if (edgeIps.isEmpty()) {
                        edgeIps.add("198.41.192.77:7844");
                        edgeIps.add("198.41.192.107:7844");
                    }

                    List<String> cmd = new ArrayList<>();
                    cmd.add(binary.getAbsolutePath());
                    cmd.add("tunnel");
                    cmd.add("--config");
                    cmd.add(configFile.getAbsolutePath());
                    cmd.add("--ha-connections");
                    cmd.add("1");
                    cmd.add("--protocol");
                    cmd.add("http2");
                    cmd.add("--edge-ip-version");
                    cmd.add("4");
                    cmd.add("--no-autoupdate");
                    int limit = Math.min(2, edgeIps.size());
                    for (int i = 0; i < limit; i++) {
                        cmd.add("--edge");
                        cmd.add(edgeIps.get(i));
                    }
                    cmd.add("run");
                    cmd.add(tunnelId);

                    if (stopped) break;

                    listener.onStatus("Connecting...");
                    ProcessBuilder pb = new ProcessBuilder(cmd);
                    pb.directory(context.getCacheDir());
                    pb.redirectErrorStream(true);
                    pb.environment().put("HOME", context.getFilesDir().getAbsolutePath());
                    Process started = pb.start();
                    if (stopped) {
                        started.destroyForcibly();
                        break;
                    }
                    process = started;

                    boolean connected = false;
                    try (BufferedReader br = new BufferedReader(new InputStreamReader(started.getInputStream(), StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = br.readLine()) != null && !stopped) {
                            listener.onLog("[cf] " + line);
                            if (!connected && (line.contains("Registered tunnel connection") || line.contains("Connection registered"))) {
                                connected = true;
                                backoffSec = 3;
                                listener.onLiveUrl(publicUrl);
                                listener.onStatus("Live (Low-Power HTTP/2)");
                            }
                        }
                    }
                    started.waitFor();
                } catch (Exception e) {
                    listener.onLog("[cf-err] " + e.getMessage());
                    if (!stopped && !reconnectRequested) {
                        listener.onStatus("Reconnecting in " + backoffSec + "s...");
                    }
                }

                if (stopped) break;
                if (!reconnectRequested) {
                    try {
                        Thread.sleep(backoffSec * 1000L);
                    } catch (InterruptedException ignored) {
                    }
                    backoffSec = Math.min(backoffSec * 2, 30);
                } else {
                    listener.onStatus("Network changed - reconnecting...");
                    try {
                        Thread.sleep(1500);
                    } catch (InterruptedException ignored) {
                    }
                }
            }
        }, "Tunnel-" + siteId).start();
    }

    public void triggerReconnect() {
        if (stopped) return;
        reconnectRequested = true;
        killProcess(process);
    }

    public void stop() {
        stopped = true;
        Process p = process;
        process = null;
        killProcess(p);
    }

    private static void killProcess(Process p) {
        if (p == null) return;
        p.destroy();
        try {
            if (!p.waitFor(1000, TimeUnit.MILLISECONDS)) {
                p.destroyForcibly();
            }
        } catch (InterruptedException ignored) {
            p.destroyForcibly();
        }
    }

    private String[] provisionQuickTunnel() throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL("https://api.trycloudflare.com/tunnel").openConnection();
        conn.setRequestMethod("POST");
        conn.setRequestProperty("Content-Type", "application/json");
        conn.setRequestProperty("User-Agent", "cloudflared/2025.11.0");
        conn.setDoOutput(true);
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(15000);
        try (OutputStream os = conn.getOutputStream()) {
            os.write("{}".getBytes(StandardCharsets.UTF_8));
        }
        int code = conn.getResponseCode();
        String respStr = readAll(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream());
        conn.disconnect();
        if (code < 200 || code >= 300) throw new Exception("Quick Tunnel API HTTP " + code);

        JSONObject res = new JSONObject(respStr).getJSONObject("result");
        return new String[]{
                res.getString("id"),
                res.getString("hostname"),
                res.getString("account_tag"),
                res.getString("secret")
        };
    }

    private String[] provisionNamedTunnel(CertInfo cert, String hostname, Listener listener) throws Exception {
        String tunnelName = "ms-" + hostname.replaceAll("[^a-z0-9-]", "-");
        if (tunnelName.length() > 45) tunnelName = tunnelName.substring(0, 45);

        File savedMeta = new File(context.getFilesDir(), "named_" + siteId + ".json");
        if (savedMeta.exists()) {
            try (FileInputStream fis = new FileInputStream(savedMeta)) {
                JSONObject cached = new JSONObject(readAll(fis));
                if (hostname.equalsIgnoreCase(cached.optString("hostname"))) {
                    return new String[]{
                            cached.getString("tunnelId"),
                            cached.getString("accountTag"),
                            cached.getString("secret")
                    };
                }
            } catch (Exception ignored) {
            }
        }

        byte[] rawSecret = new byte[32];
        new SecureRandom().nextBytes(rawSecret);
        String secretB64 = Base64.encodeToString(rawSecret, Base64.NO_WRAP);

        String uniqueName = tunnelName + "-" + (System.currentTimeMillis() % 10000);
        JSONObject createBody = new JSONObject();
        createBody.put("name", uniqueName);
        createBody.put("tunnel_secret", secretB64);
        createBody.put("config_src", "local");

        JSONObject createResp = cfApi(
                "POST",
                "https://api.cloudflare.com/client/v4/accounts/" + cert.accountId + "/cfd_tunnel",
                cert.apiToken,
                createBody.toString()
        );
        String tunnelId = createResp.getJSONObject("result").getString("id");
        String targetCname = tunnelId + ".cfargotunnel.com";

        if (cert.zoneId != null && !cert.zoneId.isEmpty()) {
            listener.onStatus("Updating DNS CNAME for " + hostname + "...");
            JSONObject dnsList = cfApi(
                    "GET",
                    "https://api.cloudflare.com/client/v4/zones/" + cert.zoneId + "/dns_records?name=" + URLEncoder.encode(hostname, "UTF-8"),
                    cert.apiToken,
                    null
            );
            JSONArray recs = dnsList.optJSONArray("result");
            JSONObject dnsBody = new JSONObject();
            dnsBody.put("type", "CNAME");
            dnsBody.put("name", hostname);
            dnsBody.put("content", targetCname);
            dnsBody.put("proxied", true);
            dnsBody.put("ttl", 1);

            if (recs != null && recs.length() > 0) {
                String recId = recs.getJSONObject(0).getString("id");
                cfApi(
                        "PUT",
                        "https://api.cloudflare.com/client/v4/zones/" + cert.zoneId + "/dns_records/" + recId,
                        cert.apiToken,
                        dnsBody.toString()
                );
            } else {
                cfApi(
                        "POST",
                        "https://api.cloudflare.com/client/v4/zones/" + cert.zoneId + "/dns_records",
                        cert.apiToken,
                        dnsBody.toString()
                );
            }
        }

        JSONObject toSave = new JSONObject();
        toSave.put("hostname", hostname);
        toSave.put("tunnelId", tunnelId);
        toSave.put("accountTag", cert.accountId);
        toSave.put("secret", secretB64);
        writeFile(savedMeta, toSave.toString());

        return new String[]{tunnelId, cert.accountId, secretB64};
    }

    private JSONObject cfApi(String method, String url, String token, String jsonBody) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod(method);
        conn.setRequestProperty("Authorization", "Bearer " + token);
        conn.setRequestProperty("Content-Type", "application/json");
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(15000);
        if (jsonBody != null) {
            conn.setDoOutput(true);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
            }
        }
        int code = conn.getResponseCode();
        String respStr = readAll(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream());
        conn.disconnect();
        if (code < 200 || code >= 300) {
            throw new Exception("Cloudflare API HTTP " + code + ": " + respStr.substring(0, Math.min(120, respStr.length())));
        }
        return new JSONObject(respStr);
    }

    private List<String> resolveEdgeIps() {
        List<String> out = new ArrayList<>();
        for (String h : new String[]{"region1.v2.argotunnel.com", "region2.v2.argotunnel.com"}) {
            try {
                for (InetAddress a : InetAddress.getAllByName(h)) {
                    if (a instanceof Inet4Address) {
                        String entry = a.getHostAddress() + ":7844";
                        if (!out.contains(entry)) out.add(entry);
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    private static void writeFile(File f, String content) throws Exception {
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(content.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String readAll(InputStream in) throws Exception {
        if (in == null) return "";
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) != -1) baos.write(buf, 0, n);
        return baos.toString("UTF-8");
    }
}
