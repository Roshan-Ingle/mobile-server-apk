package com.onebit.mobileserver;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.TimeUnit;

public class NodeRunner {
    public interface LogListener {
        void onLog(String line);
        void onExit(int code);
    }

    private final Context context;
    private final String siteId;
    private final Uri treeUri;
    private final int port;
    private final String preferredEntry;
    private volatile Process process;
    private volatile boolean stopped = false;
    private final Deque<String> recentLogs = new ArrayDeque<>();

    public NodeRunner(Context context, String siteId, Uri treeUri, int port, String preferredEntry) {
        this.context = context.getApplicationContext();
        this.siteId = siteId;
        this.treeUri = treeUri;
        this.port = port;
        this.preferredEntry = preferredEntry;
    }

    public void start(LogListener listener) {
        stopped = false;
        new Thread(() -> {
            try {
                String nativeDir = context.getApplicationInfo().nativeLibraryDir;
                File nodeExec = new File(nativeDir, "libnodeexec.so");
                if (!nodeExec.exists()) {
                    appendLog(listener, "[ERR] Node.js binary missing (ARM64 required)");
                    listener.onExit(1);
                    return;
                }

                File workDir = new File(new File(context.getFilesDir(), "node_sites"), siteId);
                if (!workDir.exists()) workDir.mkdirs();

                appendLog(listener, "[INFO] Syncing folder to local Node runtime...");
                String rootId = DocumentsContract.getTreeDocumentId(treeUri);
                syncTree(rootId, workDir);
                if (stopped) return;

                File entry = resolveEntryFile(workDir);
                if (entry == null || !entry.exists()) {
                    appendLog(listener, "[ERR] Entry JS file not found (expected " + preferredEntry + " / index.js / server.js)");
                    listener.onExit(1);
                    return;
                }

                if (stopped) return;
                appendLog(listener, "[INFO] Starting node " + entry.getName() + " on PORT=" + port);
                ProcessBuilder pb = new ProcessBuilder(nodeExec.getAbsolutePath(), entry.getAbsolutePath());
                pb.directory(workDir);
                pb.redirectErrorStream(true);
                Map<String, String> env = pb.environment();
                env.put("LD_LIBRARY_PATH", nativeDir);
                env.put("PORT", String.valueOf(port));
                env.put("HOST", "0.0.0.0");
                env.put("HOME", workDir.getAbsolutePath());
                env.put("TMPDIR", context.getCacheDir().getAbsolutePath());
                env.put("NODE_ENV", "production");

                Process started = pb.start();
                if (stopped) {
                    started.destroyForcibly();
                    return;
                }
                process = started;

                try (BufferedReader br = new BufferedReader(new InputStreamReader(started.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null && !stopped) {
                        appendLog(listener, line);
                    }
                }
                int code = started.waitFor();
                if (!stopped) {
                    appendLog(listener, "[EXIT] Node exited with code " + code);
                    listener.onExit(code);
                }
            } catch (Exception e) {
                if (!stopped) {
                    appendLog(listener, "[ERR] " + e.getMessage());
                    listener.onExit(1);
                }
            }
        }, "NodeRunner-" + siteId).start();
    }

    public void stop() {
        stopped = true;
        Process p = process;
        process = null;
        if (p != null) {
            p.destroy();
            try {
                if (!p.waitFor(1200, TimeUnit.MILLISECONDS)) {
                    p.destroyForcibly();
                }
            } catch (InterruptedException ignored) {
                p.destroyForcibly();
            }
        }
    }

    public static void cleanupSiteDir(Context ctx, String siteId) {
        if (siteId == null || siteId.isEmpty()) return;
        File workDir = new File(new File(ctx.getFilesDir(), "node_sites"), siteId);
        if (workDir.exists()) deleteRecursive(workDir);
    }

    public synchronized String getLogsText() {
        StringBuilder sb = new StringBuilder();
        for (String s : recentLogs) {
            sb.append(s).append('\n');
        }
        return sb.toString();
    }

    private synchronized void appendLog(LogListener listener, String line) {
        if (recentLogs.size() >= 80) recentLogs.removeFirst();
        recentLogs.addLast(line);
        if (listener != null) listener.onLog(line);
    }

    private File resolveEntryFile(File dir) {
        if (preferredEntry != null && !preferredEntry.trim().isEmpty()) {
            File f = new File(dir, preferredEntry.trim());
            if (f.exists() && f.isFile()) return f;
        }
        File pkg = new File(dir, "package.json");
        if (pkg.exists()) {
            try (FileInputStream fis = new FileInputStream(pkg)) {
                byte[] data = new byte[(int) Math.min(pkg.length(), 65536)];
                int n = fis.read(data);
                if (n > 0) {
                    JSONObject o = new JSONObject(new String(data, 0, n, StandardCharsets.UTF_8));
                    String main = o.optString("main", "");
                    if (!main.isEmpty()) {
                        File f = new File(dir, main);
                        if (f.exists() && f.isFile()) return f;
                    }
                }
            } catch (Exception ignored) {
            }
        }
        String[] candidates = new String[]{"index.js", "server.js", "app.js", "main.js", "index.mjs", "server.mjs"};
        for (String c : candidates) {
            File f = new File(dir, c);
            if (f.exists() && f.isFile()) return f;
        }
        return null;
    }

    private void syncTree(String parentDocId, File destDir) throws Exception {
        if (stopped) return;
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId);
        String[] proj = new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE
        };
        try (Cursor c = context.getContentResolver().query(childrenUri, proj, null, null, null)) {
            if (c == null) return;
            while (c.moveToNext()) {
                if (stopped) return;
                String docId = c.getString(0);
                String name = c.getString(1);
                String mime = c.getString(2);
                long size = c.isNull(3) ? -1L : c.getLong(3);
                if (name == null || name.isEmpty() || name.equals(".git")) continue;
                File target = new File(destDir, name);
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    target.mkdirs();
                    syncTree(docId, target);
                } else {
                    if (target.exists() && size > 0 && target.length() == size && destDir.getAbsolutePath().contains("node_modules")) {
                        continue;
                    }
                    Uri docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
                    try (InputStream in = context.getContentResolver().openInputStream(docUri);
                         FileOutputStream out = new FileOutputStream(target)) {
                        if (in != null) {
                            byte[] buf = new byte[16384];
                            int n;
                            while ((n = in.read(buf)) != -1) {
                                if (stopped) return;
                                out.write(buf, 0, n);
                            }
                        }
                    }
                }
            }
        }
    }

    private static void deleteRecursive(File f) {
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File child : children) deleteRecursive(child);
            }
        }
        f.delete();
    }
}
