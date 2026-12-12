package com.onebit.mobileserver;

import android.content.Context;
import android.util.Base64;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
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
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.ArrayList;
import java.util.List;

public class TunnelManager {
    public interface Listener {
        void onStatus(String status);
        void onLiveUrl(String url);
        void onError(String error);
    }

    private final Context context;
    private volatile Process process;
    private volatile boolean stopped = false;

    public TunnelManager(Context context) {
        this.context = context.getApplicationContext();
    }

    /**
     * Generates a Cloudflare Argo Tunnel browser redirect login URL (no token required)
     * and returns { loginUrl, transferUrl } so the user can approve via browser redirect.
     */
    public static String[] createBrowserLoginSession() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        KeyPair kp = kpg.generateKeyPair();
        String pubB64 = Base64.encodeToString(kp.getPublic().getEncoded(), Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
        String callback = "https://login.cloudflareaccess.org/" + pubB64;
        String loginUrl = "https://dash.cloudflare.com/argotunnel?aud=&callback=" + URLEncoder.encode(callback, "UTF-8");
        String transferUrl = "https://login.cloudflareaccess.org/transfer/" + pubB64;
        return new String[]{loginUrl, transferUrl};
    }

    public static String pollBrowserLoginCert(String transferUrl, int maxSeconds) {
        long deadline = System.currentTimeMillis() + (maxSeconds * 1000L);
        while (System.currentTimeMillis() < deadline) {
            try {
                HttpURLConnection conn = (HttpURLConnection) new URL(transferUrl).openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(8000);
                int code = conn.getResponseCode();
                if (code == 200) {
                    String body = readAll(conn.getInputStream());
                    if (body != null && body.contains("BEGIN")) {
                        return body;
                    }
                }
                conn.disconnect();
            } catch (Exception ignored) {
            }
            try {
                Thread.sleep(2000);
            } catch (InterruptedException e) {
                break;
            }
        }
        return null;
    }

    public void startQuickTunnel(int localPort, Listener listener) {
        stopped = false;
        new Thread(() -> {
            try {
                File binary = new File(context.getApplicationInfo().nativeLibraryDir, "libcloudflared.so");
                if (!binary.exists()) {
                    listener.onError("cloudflared binary missing (ARM64 device required)");
                    return;
                }

                // Step 1: Register quick tunnel via Java (uses Android native DNS!)
                listener.onStatus("Requesting Cloudflare tunnel...");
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
                if (code < 200 || code >= 300) {
                    listener.onError("Tunnel API failed (HTTP " + code + ")");
                    return;
                }

                JSONObject root = new JSONObject(respStr);
                JSONObject res = root.getJSONObject("result");
                String tunnelId = res.getString("id");
                String hostname = res.getString("hostname");
                String accountTag = res.getString("account_tag");
                String secret = res.getString("secret");
                String publicUrl = "https://" + hostname;

                // Step 2: Write credentials & config to cacheDir
                File credsFile = new File(context.getCacheDir(), "tunnel_creds.json");
                JSONObject creds = new JSONObject();
                creds.put("AccountTag", accountTag);
                creds.put("TunnelID", tunnelId);
                creds.put("TunnelSecret", secret);
                writeFile(credsFile, creds.toString());

                File configFile = new File(context.getCacheDir(), "tunnel_config.yml");
                String yaml = "tunnel: " + tunnelId + "\n"
                        + "credentials-file: " + credsFile.getAbsolutePath() + "\n"
                        + "protocol: http2\n"
                        + "ingress:\n"
                        + "  - hostname: " + hostname + "\n"
                        + "    service: http://127.0.0.1:" + localPort + "\n"
                        + "  - service: http_status:404\n";
                writeFile(configFile, yaml);

                // Step 3: Resolve Cloudflare edge IPs from Java (bypasses Go /etc/resolv.conf bug on Android!)
                listener.onStatus("Resolving Cloudflare edge...");
                List<String> edgeIps = resolveEdgeIps();
                if (edgeIps.isEmpty()) {
                    // Fallback well-known Cloudflare Argo Tunnel anycast edge IPs
                    edgeIps.add("198.41.192.77:7844");
                    edgeIps.add("198.41.192.107:7844");
                    edgeIps.add("198.41.200.13:7844");
                    edgeIps.add("198.41.200.63:7844");
                }

                // Step 4: Launch libcloudflared.so with explicit --edge IPs (zero DNS needed in Go)
                List<String> cmd = new ArrayList<>();
                cmd.add(binary.getAbsolutePath());
                cmd.add("tunnel");
                cmd.add("--config");
                cmd.add(configFile.getAbsolutePath());
                cmd.add("--edge-ip-version");
                cmd.add("4");
                cmd.add("--no-autoupdate");
                int limit = Math.min(4, edgeIps.size());
                for (int i = 0; i < limit; i++) {
                    cmd.add("--edge");
                    cmd.add(edgeIps.get(i));
                }
                cmd.add("run");
                cmd.add(tunnelId);

                listener.onStatus("Connecting to Cloudflare...");
                ProcessBuilder pb = new ProcessBuilder(cmd);
                pb.directory(context.getCacheDir());
                pb.redirectErrorStream(true);
                pb.environment().put("HOME", context.getFilesDir().getAbsolutePath());
                process = pb.start();

                boolean announced = false;
                try (BufferedReader br = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null && !stopped) {
                        if (!announced && (line.contains("Registered tunnel connection") || line.contains("Connection registered"))) {
                            announced = true;
                            listener.onLiveUrl(publicUrl);
                            listener.onStatus("Live on Cloudflare Tunnel");
                        }
                    }
                }

                if (!stopped && !announced) {
                    listener.onError("Tunnel disconnected before connecting.");
                }
            } catch (Exception e) {
                if (!stopped) {
                    listener.onError("Tunnel error: " + e.getMessage());
                }
            }
        }, "TunnelThread").start();
    }

    public void stop() {
        stopped = true;
        Process p = process;
        process = null;
        if (p != null) {
            p.destroy();
        }
    }

    private List<String> resolveEdgeIps() {
        List<String> out = new ArrayList<>();
        String[] hosts = new String[]{"region1.v2.argotunnel.com", "region2.v2.argotunnel.com"};
        for (String h : hosts) {
            try {
                InetAddress[] addrs = InetAddress.getAllByName(h);
                for (InetAddress a : addrs) {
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
