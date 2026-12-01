package xyz.lcereborn.client;

import android.content.Intent;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;

import org.qtproject.qt.android.bindings.QtActivity;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

public class QtLauncherActivity extends QtActivity {
    public static final String ACTION_STOP_GAME = "xyz.lcereborn.client.ACTION_STOP_GAME";
    private static final int REQ_GAME = 2001;

    private static volatile QtLauncherActivity sInstance;
    private static AndroidGameDownloader sDownloader;

    public static native void nativeOnGameFinished(int exitCode, boolean crashed);
    public static native void nativeOnDownloadProgress(String message, long done, long total);
    public static native void nativeOnDownloadReady(String key, String extractedPath);
    public static native void nativeOnDownloadFinished(boolean succeeded, String error);

    @Override
    public void onCreate(Bundle savedInstanceState) {
        sInstance = this;
        configureQtDisplayScale();
        ensureResourcesCopied();
        applyEdgeToEdgeCutout();
        super.onCreate(savedInstanceState);
        applyEdgeToEdgeCutout();
        hideSystemBars();
    }

    private void applyEdgeToEdgeCutout() {
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            getWindow().setDecorFitsSystemWindows(false);
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            getWindow().setAttributes(lp);
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(lp);
        }
    }

    @Override
    protected void onDestroy() {
        if (sDownloader != null) {
            sDownloader.cancel();
            sDownloader = null;
        }
        if (sInstance == this) {
            sInstance = null;
        }
        super.onDestroy();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            hideSystemBars();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_GAME) {
            int exitCode = 0;
            boolean crashed = false;
            if (data != null) {
                exitCode = data.getIntExtra("lce_exit_code", 0);
                crashed = data.getBooleanExtra("lce_crashed", false);
            }
            try {
                nativeOnGameFinished(exitCode, crashed);
            } catch (UnsatisfiedLinkError ignored) {
            }
        }
    }

    private void configureQtDisplayScale() {
        try {
            android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
            getWindowManager().getDefaultDisplay().getRealMetrics(dm);
            int physW = Math.max(dm.widthPixels, dm.heightPixels);
            int physH = Math.min(dm.widthPixels, dm.heightPixels);
            if (physW > 0 && physH > 0) {
                float scale = Math.min(physW / 1280.0f, physH / 720.0f);
                float maxScale = Math.max(1.0f, dm.density);
                scale = Math.max(0.5f, Math.min(scale, maxScale));
                android.system.Os.setenv("QT_ENABLE_HIGHDPI_SCALING", "0", true);
                android.system.Os.setenv("QT_SCALE_FACTOR", String.format(java.util.Locale.US, "%.3f", scale), true);
            }
        } catch (Exception ignored) {
        }
    }

    private void hideSystemBars() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    private File resolveBaseDir() {
        File ext = getExternalFilesDir(null);
        return ext != null ? ext : getFilesDir();
    }

    private void ensureResourcesCopied() {
        File resOut = new File(resolveBaseDir(), "resources");
        if (new File(resOut, "game-downloads.json").isFile() && new File(resOut, "ui").isDirectory()) {
            return;
        }
        copyAssetDir("resources", resOut);
    }

    private void copyAssetDir(String assetPath, File outDir) {
        try {
            String[] list = getAssets().list(assetPath);
            if (list == null || list.length == 0) {
                if (outDir.getParentFile() != null) {
                    outDir.getParentFile().mkdirs();
                }
                try (InputStream in = getAssets().open(assetPath);
                     FileOutputStream out = new FileOutputStream(outDir)) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                    }
                }
            } else {
                outDir.mkdirs();
                for (String child : list) {
                    copyAssetDir(assetPath + "/" + child, new File(outDir, child));
                }
            }
        } catch (IOException ignored) {
        }
    }

    public static String getBaseAppDir() {
        QtLauncherActivity activity = sInstance;
        if (activity == null) return "";
        return activity.resolveBaseDir().getAbsolutePath();
    }

    public static boolean launchGame(String[] args, String[] envKeys, String[] envValues, String liveToken) {
        QtLauncherActivity activity = sInstance;
        if (activity == null) return false;
        activity.runOnUiThread(() -> {
            Intent intent = new Intent(activity, LCERebornActivity.class);
            intent.putExtra("lce_args", args);
            intent.putExtra("lce_env_keys", envKeys);
            intent.putExtra("lce_env_values", envValues);
            if (liveToken != null && !liveToken.isEmpty()) {
                intent.putExtra("lce_live_token", liveToken);
            }
            activity.startActivityForResult(intent, REQ_GAME);
        });
        return true;
    }

    public static void stopGame() {
        QtLauncherActivity activity = sInstance;
        if (activity == null) return;
        Intent intent = new Intent(ACTION_STOP_GAME);
        intent.setPackage(activity.getPackageName());
        activity.sendBroadcast(intent);
    }

    public static void startGameDownload(String manifestPath, String cacheDir, String key) {
        if (sDownloader != null) {
            sDownloader.cancel();
        }
        sDownloader = new AndroidGameDownloader();
        sDownloader.start(manifestPath, cacheDir, key, new AndroidGameDownloader.Callback() {
            @Override
            public void onProgress(String message, long done, long total) {
                try {
                    nativeOnDownloadProgress(message, done, total);
                } catch (UnsatisfiedLinkError ignored) {
                }
            }

            @Override
            public void onReady(String readyKey, String extractedRoot) {
                try {
                    nativeOnDownloadReady(readyKey, extractedRoot);
                } catch (UnsatisfiedLinkError ignored) {
                }
            }

            @Override
            public void onFinished(boolean succeeded, String error) {
                try {
                    nativeOnDownloadFinished(succeeded, error != null ? error : "");
                } catch (UnsatisfiedLinkError ignored) {
                }
            }
        });
    }

    public static void cancelGameDownload() {
        if (sDownloader != null) {
            sDownloader.cancel();
            sDownloader = null;
        }
    }

    public static String extractZipOverlay(String zipPathOrUri, String destDirPath) {
        QtLauncherActivity activity = sInstance;
        if (activity == null) {
            return "Launcher activity is not available.";
        }
        File destDir = new File(destDirPath);
        destDir.mkdirs();
        try {
            String destCanonical = destDir.getCanonicalPath() + File.separator;
            InputStream rawStream;
            if (zipPathOrUri != null && zipPathOrUri.startsWith("content://")) {
                rawStream = activity.getContentResolver().openInputStream(android.net.Uri.parse(zipPathOrUri));
                if (rawStream == null) {
                    return "Could not open the selected TU80 zip file.";
                }
            } else {
                rawStream = new java.io.FileInputStream(zipPathOrUri);
            }
            int extractedCount = 0;
            try (java.util.zip.ZipInputStream zis = new java.util.zip.ZipInputStream(new java.io.BufferedInputStream(rawStream))) {
                java.util.zip.ZipEntry entry;
                byte[] buf = new byte[65536];
                String[] knownRoots = new String[] { "Common/", "WiiU/", "music/", "custom-villages/" };
                while ((entry = zis.getNextEntry()) != null) {
                    String name = entry.getName().replace('\\', '/');
                    while (name.startsWith("/")) {
                        name = name.substring(1);
                    }
                    if (name.isEmpty() || name.contains("..")) {
                        zis.closeEntry();
                        continue;
                    }
                    String rel = null;
                    for (String root : knownRoots) {
                        if (name.startsWith(root)) {
                            rel = name;
                            break;
                        }
                        int idx = name.indexOf("/" + root);
                        if (idx >= 0) {
                            rel = name.substring(idx + 1);
                            break;
                        }
                    }
                    if (rel == null) {
                        int contentIdx = name.indexOf("/content/");
                        int assetsIdx = name.indexOf("/assets/");
                        if (contentIdx >= 0) {
                            rel = name.substring(contentIdx + "/content/".length());
                        } else if (assetsIdx >= 0) {
                            rel = name.substring(assetsIdx + "/assets/".length());
                        } else {
                            rel = name;
                        }
                    }
                    if (rel.isEmpty()) {
                        zis.closeEntry();
                        continue;
                    }
                    File out = new File(destDir, rel);
                    if (!out.getCanonicalPath().startsWith(destCanonical)) {
                        return "Unsafe path in zip archive: " + entry.getName();
                    }
                    if (entry.isDirectory()) {
                        out.mkdirs();
                    } else {
                        if (out.getParentFile() != null) {
                            out.getParentFile().mkdirs();
                        }
                        try (java.io.BufferedOutputStream bos = new java.io.BufferedOutputStream(new FileOutputStream(out))) {
                            int n;
                            while ((n = zis.read(buf)) > 0) {
                                bos.write(buf, 0, n);
                            }
                        }
                        extractedCount++;
                    }
                    zis.closeEntry();
                }
            }
            if (extractedCount == 0) {
                return "The selected TU80 zip archive contains no files.";
            }
            return "";
        } catch (Exception e) {
            return "Failed to extract TU80 zip: " + (e.getMessage() != null ? e.getMessage() : e.toString());
        }
    }
}
