package com.onebit.mobileserver;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class LocalHttpServer {
    public interface LogCallback {
        void onLog(String line);
    }

    private final Context context;
    private final Uri treeUri;
    private final int port;
    private final LogCallback logger;
    private volatile boolean running = false;
    private ServerSocket serverSocket;
    private ExecutorService pool;

    private static final Map<String, String> MIME = new HashMap<>();
    static {
        MIME.put("html", "text/html; charset=utf-8");
        MIME.put("htm", "text/html; charset=utf-8");
        MIME.put("css", "text/css; charset=utf-8");
        MIME.put("js", "application/javascript; charset=utf-8");
        MIME.put("mjs", "application/javascript; charset=utf-8");
        MIME.put("json", "application/json; charset=utf-8");
        MIME.put("txt", "text/plain; charset=utf-8");
        MIME.put("md", "text/markdown; charset=utf-8");
        MIME.put("xml", "application/xml; charset=utf-8");
        MIME.put("svg", "image/svg+xml");
        MIME.put("png", "image/png");
        MIME.put("jpg", "image/jpeg");
        MIME.put("jpeg", "image/jpeg");
        MIME.put("gif", "image/gif");
        MIME.put("webp", "image/webp");
        MIME.put("ico", "image/x-icon");
        MIME.put("woff", "font/woff");
        MIME.put("woff2", "font/woff2");
        MIME.put("ttf", "font/ttf");
        MIME.put("mp3", "audio/mpeg");
        MIME.put("wav", "audio/wav");
        MIME.put("ogg", "audio/ogg");
        MIME.put("mp4", "video/mp4");
        MIME.put("webm", "video/webm");
        MIME.put("pdf", "application/pdf");
        MIME.put("zip", "application/zip");
        MIME.put("apk", "application/vnd.android.package-archive");
        MIME.put("wasm", "application/wasm");
    }

    public LocalHttpServer(Context context, Uri treeUri, int port, LogCallback logger) {
        this.context = context.getApplicationContext();
        this.treeUri = treeUri;
        this.port = port;
        this.logger = logger;
    }

    private void log(String msg) {
        if (logger != null) logger.onLog("[http] " + msg);
    }

    public void start() throws IOException {
        if (running) return;
        serverSocket = new ServerSocket();
        serverSocket.setReuseAddress(true);
        serverSocket.bind(new InetSocketAddress("0.0.0.0", port), 50);
        running = true;
        pool = Executors.newCachedThreadPool();
        log("Listening on 0.0.0.0:" + port);
        pool.execute(() -> {
            while (running) {
                try {
                    Socket client = serverSocket.accept();
                    ExecutorService currentPool = pool;
                    if (currentPool != null && !currentPool.isShutdown()) {
                        currentPool.execute(() -> handleClient(client));
                    } else {
                        client.close();
                    }
                } catch (IOException e) {
                    if (running) {
                        log("Accept error: " + e.getMessage());
                    }
                }
            }
        });
    }

    public void stop() {
        running = false;
        try {
            if (serverSocket != null) serverSocket.close();
        } catch (IOException ignored) {
        }
        if (pool != null) {
            pool.shutdownNow();
            pool = null;
        }
    }

    private void handleClient(Socket socket) {
        OutputStream out = null;
        boolean[] headersSent = new boolean[]{false};
        try {
            socket.setSoTimeout(20000);
            BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            out = socket.getOutputStream();

            String requestLine = reader.readLine();
            if (requestLine == null || requestLine.isEmpty()) return;

            String line;
            int headerCount = 0;
            while ((line = reader.readLine()) != null && !line.isEmpty()) {
                headerCount++;
                if (headerCount > 100) {
                    sendText(out, 431, "Request Header Fields Too Large", "431 Too Many Headers", headersSent);
                    return;
                }
            }

            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                sendText(out, 400, "Bad Request", "400 Bad Request", headersSent);
                return;
            }

            String method = parts[0].toUpperCase(Locale.US);
            if (!"GET".equals(method) && !"HEAD".equals(method)) {
                sendText(out, 405, "Method Not Allowed", "405 Method Not Allowed", headersSent);
                return;
            }

            String rawTarget = parts[1];
            int qIdx = rawTarget.indexOf('?');
            if (qIdx >= 0) rawTarget = rawTarget.substring(0, qIdx);

            String decodedPath;
            try {
                decodedPath = decodeUriPath(rawTarget);
            } catch (IllegalArgumentException badPct) {
                sendText(out, 400, "Bad Request", "400 Malformed URL encoding", headersSent);
                return;
            }

            if (decodedPath.contains("..") || decodedPath.indexOf('\0') >= 0) {
                sendText(out, 403, "Forbidden", "403 Forbidden", headersSent);
                return;
            }

            boolean headOnly = "HEAD".equals(method);
            servePath(out, rawTarget, decodedPath, headOnly, headersSent);
        } catch (Exception e) {
            log("Request error: " + e.getMessage());
            if (out != null && !headersSent[0]) {
                try {
                    sendText(out, 500, "Internal Server Error", "Server error: " + e.getMessage(), headersSent);
                } catch (Exception ignored) {
                }
            }
        } finally {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    /**
     * RFC 3986 percent-decoding that preserves '+' literally instead of turning it into space.
     */
    static String decodeUriPath(String s) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%') {
                if (i + 2 >= s.length()) throw new IllegalArgumentException("Incomplete percent escape");
                int hi = Character.digit(s.charAt(i + 1), 16);
                int lo = Character.digit(s.charAt(i + 2), 16);
                if (hi < 0 || lo < 0) throw new IllegalArgumentException("Invalid hex in percent escape");
                baos.write((hi << 4) | lo);
                i += 2;
            } else {
                byte[] utf8 = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
                baos.write(utf8, 0, utf8.length);
            }
        }
        return new String(baos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static class DocEntry {
        final String docId;
        final String name;
        final String mime;
        final long size;
        final boolean isDir;

        DocEntry(String docId, String name, String mime, long size) {
            this.docId = docId;
            this.name = name != null ? name : "";
            this.mime = mime != null ? mime : "";
            this.size = size;
            this.isDir = DocumentsContract.Document.MIME_TYPE_DIR.equals(this.mime);
        }
    }

    private void servePath(OutputStream out, String rawPath, String path, boolean headOnly, boolean[] headersSent) throws IOException {
        String rootId = DocumentsContract.getTreeDocumentId(treeUri);
        String clean = path;
        while (clean.startsWith("/")) clean = clean.substring(1);
        while (clean.endsWith("/")) clean = clean.substring(0, clean.length() - 1);

        String currentId = rootId;
        DocEntry currentEntry = new DocEntry(rootId, "", DocumentsContract.Document.MIME_TYPE_DIR, 0);

        if (!clean.isEmpty()) {
            String[] segments = clean.split("/");
            for (String seg : segments) {
                if (seg.isEmpty()) continue;
                DocEntry child = findChild(currentId, seg);
                if (child == null) {
                    log("404 /" + clean);
                    sendText(out, 404, "Not Found", "404 Not Found: /" + clean, headersSent);
                    return;
                }
                currentId = child.docId;
                currentEntry = child;
            }
        }

        if (currentEntry.isDir) {
            if (!clean.isEmpty() && !rawPath.endsWith("/")) {
                String loc = rawPath.replace("\r", "").replace("\n", "") + "/";
                String headers = "HTTP/1.1 301 Moved Permanently\r\n"
                        + "Location: " + loc + "\r\n"
                        + "Content-Length: 0\r\n"
                        + "Connection: close\r\n\r\n";
                headersSent[0] = true;
                out.write(headers.getBytes(StandardCharsets.UTF_8));
                out.flush();
                return;
            }
            DocEntry indexFile = findChild(currentId, "index.html");
            if (indexFile != null && !indexFile.isDir) {
                log("200 /" + (clean.isEmpty() ? "index.html" : clean + "/index.html"));
                streamDoc(out, indexFile, headOnly, headersSent);
                return;
            }
            log("200 DIR /" + clean);
            sendDirectoryListing(out, currentId, clean.isEmpty() ? "/" : "/" + clean + "/", headOnly, headersSent);
            return;
        }

        log("200 /" + clean);
        streamDoc(out, currentEntry, headOnly, headersSent);
    }

    private DocEntry findChild(String parentDocId, String targetName) {
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId);
        String[] projection = new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE
        };
        try (Cursor c = context.getContentResolver().query(childrenUri, projection, null, null, null)) {
            if (c == null) return null;
            while (c.moveToNext()) {
                String name = c.getString(1);
                if (targetName.equals(name)) {
                    long size = c.isNull(3) ? -1L : c.getLong(3);
                    return new DocEntry(c.getString(0), name, c.getString(2), size);
                }
            }
        } catch (Exception e) {
            log("SAF query error: " + e.getMessage());
        }
        return null;
    }

    private List<DocEntry> listChildren(String parentDocId) {
        List<DocEntry> list = new ArrayList<>();
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId);
        String[] projection = new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE
        };
        try (Cursor c = context.getContentResolver().query(childrenUri, projection, null, null, null)) {
            if (c != null) {
                while (c.moveToNext()) {
                    String name = c.getString(1);
                    if (name == null || name.isEmpty()) continue;
                    long size = c.isNull(3) ? 0L : c.getLong(3);
                    list.add(new DocEntry(c.getString(0), name, c.getString(2), size));
                }
            }
        } catch (Exception e) {
            log("SAF list error: " + e.getMessage());
        }
        Collections.sort(list, (a, b) -> {
            if (a.isDir != b.isDir) return a.isDir ? -1 : 1;
            return a.name.compareToIgnoreCase(b.name);
        });
        return list;
    }

    private void streamDoc(OutputStream out, DocEntry entry, boolean headOnly, boolean[] headersSent) throws IOException {
        Uri docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, entry.docId);
        String contentType = guessMime(entry.name, entry.mime);

        if (headOnly) {
            StringBuilder headers = new StringBuilder();
            headers.append("HTTP/1.1 200 OK\r\n");
            headers.append("Content-Type: ").append(contentType).append("\r\n");
            if (entry.size >= 0) {
                headers.append("Content-Length: ").append(entry.size).append("\r\n");
            }
            headers.append("Accept-Ranges: none\r\n");
            headers.append("Access-Control-Allow-Origin: *\r\n");
            headers.append("Cache-Control: no-cache\r\n");
            headers.append("Connection: close\r\n\r\n");
            headersSent[0] = true;
            out.write(headers.toString().getBytes(StandardCharsets.UTF_8));
            out.flush();
            return;
        }

        InputStream in = context.getContentResolver().openInputStream(docUri);
        if (in == null) {
            sendText(out, 500, "Internal Server Error", "Cannot open file", headersSent);
            return;
        }
        try {
            StringBuilder headers = new StringBuilder();
            headers.append("HTTP/1.1 200 OK\r\n");
            headers.append("Content-Type: ").append(contentType).append("\r\n");
            if (entry.size >= 0) {
                headers.append("Content-Length: ").append(entry.size).append("\r\n");
            }
            headers.append("Accept-Ranges: none\r\n");
            headers.append("Access-Control-Allow-Origin: *\r\n");
            headers.append("Cache-Control: no-cache\r\n");
            headers.append("Connection: close\r\n\r\n");
            headersSent[0] = true;
            out.write(headers.toString().getBytes(StandardCharsets.UTF_8));
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            out.flush();
        } finally {
            in.close();
        }
    }

    private void sendDirectoryListing(OutputStream out, String dirId, String displayPath, boolean headOnly, boolean[] headersSent) throws IOException {
        List<DocEntry> entries = listChildren(dirId);
        StringBuilder html = new StringBuilder();
        html.append("<!doctype html><html><head><meta charset='utf-8'>")
                .append("<meta name='viewport' content='width=device-width,initial-scale=1'>")
                .append("<title>Index of ").append(escapeHtml(displayPath)).append("</title>")
                .append("<style>body{background:#0f1115;color:#e3e6ec;font-family:ui-monospace,monospace;max-width:640px;margin:0 auto;padding:24px}")
                .append("h1{font-size:15px;border-bottom:1px solid #2e3442;padding-bottom:12px;margin-bottom:16px}")
                .append("a{display:flex;justify-content:space-between;color:#e3e6ec;text-decoration:none;padding:10px 12px;border-bottom:1px solid #181b22;font-size:13px}")
                .append("a:hover{background:#181b22}span.m{color:#9aa0ae}</style></head><body>")
                .append("<h1>Index of ").append(escapeHtml(displayPath)).append("</h1>");

        if (!"/".equals(displayPath)) {
            html.append("<a href='../'><span>../</span><span class='m'>DIR</span></a>");
        }
        for (DocEntry e : entries) {
            String href = URLEncoder.encode(e.name, "UTF-8").replace("+", "%20") + (e.isDir ? "/" : "");
            String label = escapeHtml(e.name + (e.isDir ? "/" : ""));
            String meta = e.isDir ? "DIR" : formatSize(e.size);
            html.append("<a href='").append(href).append("'><span>").append(label)
                    .append("</span><span class='m'>").append(meta).append("</span></a>");
        }
        html.append("</body></html>");

        byte[] body = html.toString().getBytes(StandardCharsets.UTF_8);
        String headers = "HTTP/1.1 200 OK\r\n"
                + "Content-Type: text/html; charset=utf-8\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Connection: close\r\n\r\n";
        headersSent[0] = true;
        out.write(headers.getBytes(StandardCharsets.UTF_8));
        if (!headOnly) out.write(body);
        out.flush();
    }

    private void sendText(OutputStream out, int code, String reason, String msg, boolean[] headersSent) throws IOException {
        byte[] body = msg.getBytes(StandardCharsets.UTF_8);
        String headers = "HTTP/1.1 " + code + " " + reason + "\r\n"
                + "Content-Type: text/plain; charset=utf-8\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Connection: close\r\n\r\n";
        headersSent[0] = true;
        out.write(headers.getBytes(StandardCharsets.UTF_8));
        out.write(body);
        out.flush();
    }

    private String guessMime(String name, String fallback) {
        int dot = name.lastIndexOf('.');
        if (dot >= 0 && dot < name.length() - 1) {
            String ext = name.substring(dot + 1).toLowerCase(Locale.US);
            String m = MIME.get(ext);
            if (m != null) return m;
        }
        return (fallback != null && !fallback.isEmpty()) ? fallback : "application/octet-stream";
    }

    private String escapeHtml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private String formatSize(long b) {
        if (b < 0) return "";
        if (b < 1024) return b + " B";
        if (b < 1048576) return String.format(Locale.US, "%.1f KB", b / 1024.0);
        return String.format(Locale.US, "%.1f MB", b / 1048576.0);
    }
}
