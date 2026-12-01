package xyz.lcereborn.client;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

public class AndroidGameDownloader {
    public interface Callback {
        void onProgress(String message, long done, long total);
        void onReady(String key, String extractedRoot);
        void onFinished(boolean succeeded, String error);
    }

    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private Thread worker;

    public void start(String manifestPath, String cacheDirPath, String key, Callback callback) {
        cancelled.set(false);
        worker = new Thread(() -> runDownload(manifestPath, cacheDirPath, key, callback), "LceGameDownload-" + key);
        worker.setDaemon(true);
        worker.start();
    }

    public void cancel() {
        cancelled.set(true);
        if (worker != null) {
            worker.interrupt();
        }
    }

    private void runDownload(String manifestPath, String cacheDirPath, String key, Callback cb) {
        try {
            String jsonStr = readFileText(new File(manifestPath));
            JSONObject manifest = new JSONObject(jsonStr);
            if (!manifest.has(key)) {
                cb.onFinished(false, "Manifest entry not found: " + key);
                return;
            }
            JSONObject entry = manifest.getJSONObject(key);
            String label = "base".equals(key) ? "Base game" : "Update 688";
            String url = entry.getString("url");
            String expectedSha = entry.getString("sha256").toLowerCase();
            long expectedSize = entry.optLong("size", -1);

            File cacheRoot = new File(cacheDirPath);
            File entryDir = new File(cacheRoot, expectedSha);
            File extractedDir = new File(entryDir, "extracted");
            entryDir.mkdirs();

            File existingRoot = findTitleRoot(extractedDir);
            if (existingRoot != null) {
                cb.onReady(key, existingRoot.getCanonicalPath());
                cb.onFinished(true, "");
                return;
            }

            File zipFile = new File(entryDir, expectedSha + ".zip");
            if (!zipFile.exists() || (expectedSize > 0 && zipFile.length() != expectedSize)) {
                cb.onProgress("Downloading " + label + "...", 0, Math.max(0, expectedSize));
                downloadHttp(url, zipFile, label, expectedSize, cb);
            }
            if (cancelled.get()) {
                cb.onFinished(false, "Cancelled.");
                return;
            }

            cb.onProgress("Verifying " + label + "...", 0, zipFile.length());
            String actualSha = sha256File(zipFile, label, cb);
            if (cancelled.get()) {
                cb.onFinished(false, "Cancelled.");
                return;
            }
            if (!actualSha.equalsIgnoreCase(expectedSha)) {
                zipFile.delete();
                cb.onFinished(false, label + " checksum mismatch. Try again.");
                return;
            }

            cb.onProgress("Unpacking " + label + "...", 0, 0);
            extractedDir.mkdirs();
            unzipFull(zipFile, extractedDir);
            if (cancelled.get()) {
                cb.onFinished(false, "Cancelled.");
                return;
            }

            File titleRoot = findTitleRoot(extractedDir);
            if (titleRoot == null) {
                cb.onFinished(false, "Extracted " + label + " does not contain code/content/meta.");
                return;
            }
            cb.onReady(key, titleRoot.getCanonicalPath());
            cb.onFinished(true, "");
        } catch (Exception e) {
            cb.onFinished(false, cancelled.get() ? "Cancelled." : (e.getMessage() != null ? e.getMessage() : e.toString()));
        }
    }

    private File findTitleRoot(File dir) {
        if (dir == null || !dir.isDirectory()) return null;
        if (new File(dir, "meta/meta.xml").isFile() && new File(dir, "content").isDirectory()) {
            return dir;
        }
        File[] children = dir.listFiles();
        if (children != null) {
            for (File child : children) {
                if (child.isDirectory()) {
                    File found = findTitleRoot(child);
                    if (found != null) return found;
                }
            }
        }
        return null;
    }

    private String readFileText(File file) throws IOException {
        try (InputStream in = new BufferedInputStream(new FileInputStream(file));
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private void downloadHttp(String rawUrl, File outFile, String label, long expectedSize, Callback cb) throws IOException {
        String downloadUrl = rawUrl;
        Matcher m = Pattern.compile("/file/d/([^/]+)").matcher(rawUrl);
        if (m.find()) {
            String fileId = m.group(1);
            downloadUrl = "https://drive.usercontent.google.com/download?id=" + fileId + "&export=download&confirm=t";
        }
        HttpURLConnection conn = (HttpURLConnection) new URL(downloadUrl).openConnection();
        conn.setInstanceFollowRedirects(true);
        conn.setConnectTimeout(20000);
        conn.setReadTimeout(30000);
        int code = conn.getResponseCode();
        if (code != HttpURLConnection.HTTP_OK) {
            conn.disconnect();
            throw new IOException("HTTP " + code + " downloading " + label);
        }
        long total = conn.getContentLengthLong();
        if (total <= 0) total = expectedSize;

        File tmpFile = new File(outFile.getParentFile(), outFile.getName() + ".part");
        try (InputStream in = new BufferedInputStream(conn.getInputStream());
             FileOutputStream fos = new FileOutputStream(tmpFile)) {
            byte[] buf = new byte[65536];
            long readTotal = 0;
            long lastReport = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                if (cancelled.get()) {
                    throw new IOException("Cancelled.");
                }
                fos.write(buf, 0, n);
                readTotal += n;
                long now = System.currentTimeMillis();
                if (now - lastReport >= 200) {
                    lastReport = now;
                    String msg = total > 0
                        ? String.format("Downloading %s: %.2f / %.2f GB", label, readTotal / 1e9, total / 1e9)
                        : String.format("Downloading %s: %.2f GB", label, readTotal / 1e9);
                    cb.onProgress(msg, readTotal, Math.max(0, total));
                }
            }
        } finally {
            conn.disconnect();
        }
        if (outFile.exists()) outFile.delete();
        if (!tmpFile.renameTo(outFile)) {
            throw new IOException("Could not finalize downloaded archive");
        }
    }

    private String sha256File(File file, String label, Callback cb) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        long total = file.length();
        long done = 0;
        long lastReport = 0;
        try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) {
                if (cancelled.get()) throw new IOException("Cancelled.");
                md.update(buf, 0, n);
                done += n;
                long now = System.currentTimeMillis();
                if (now - lastReport >= 250) {
                    lastReport = now;
                    cb.onProgress(String.format("Verifying %s: %.2f / %.2f GB", label, done / 1e9, total / 1e9), done, total);
                }
            }
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private void unzipFull(File zipFile, File destDir) throws IOException {
        String destCanonical = destDir.getCanonicalPath() + File.separator;
        try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(new FileInputStream(zipFile)))) {
            ZipEntry entry;
            byte[] buf = new byte[65536];
            while ((entry = zis.getNextEntry()) != null) {
                if (cancelled.get()) throw new IOException("Cancelled.");
                String name = entry.getName().replace('\\', '/');
                if (name.isEmpty() || name.startsWith("/") || name.contains("..")) {
                    zis.closeEntry();
                    continue;
                }
                File out = new File(destDir, name);
                if (!out.getCanonicalPath().startsWith(destCanonical)) {
                    throw new IOException("Unsafe zip path: " + entry.getName());
                }
                if (entry.isDirectory()) {
                    out.mkdirs();
                } else {
                    if (out.getParentFile() != null) out.getParentFile().mkdirs();
                    try (BufferedOutputStream bos = new BufferedOutputStream(new FileOutputStream(out))) {
                        int n;
                        while ((n = zis.read(buf)) > 0) bos.write(buf, 0, n);
                    }
                }
                zis.closeEntry();
            }
        }
    }
}
