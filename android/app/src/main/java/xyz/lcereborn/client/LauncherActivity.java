package xyz.lcereborn.client;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

public class LauncherActivity extends Activity {
    private static final int REQ_BASE_DIR = 1001;
    private static final int REQ_UPDATE_DIR = 1002;
    private static final int REQ_SHADER_ZIP = 1003;

    private EditText basePathInput;
    private EditText updatePathInput;
    private TextView statusText;
    private ProgressBar progressBar;
    private Button downloadButton;
    private Button actionButton;
    private Button liveButton;
    private TextView liveStatusText;
    private String liveToken = "";
    private String liveUsername = "";
    private volatile boolean livePolling = false;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private volatile boolean busy = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            android.view.WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(lp);
        }
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        buildUi();
        ensureResourcesCopied();
        refreshReadyState();
        restoreLiveSession();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        livePolling = false;
        executor.shutdownNow();
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics()));
    }

    private GradientDrawable box(int fillColor, int borderColor, int borderPx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fillColor);
        d.setStroke(borderPx, borderColor);
        return d;
    }

    private android.graphics.drawable.Drawable makeBevel(int topLeft, int bottomRight, int fill, int outerBorder) {
        GradientDrawable outer = new GradientDrawable();
        outer.setColor(outerBorder);
        GradientDrawable hi = new GradientDrawable();
        hi.setColor(topLeft);
        GradientDrawable lo = new GradientDrawable();
        lo.setColor(bottomRight);
        GradientDrawable inner = new GradientDrawable();
        inner.setColor(fill);

        LayerDrawable ld = new LayerDrawable(new android.graphics.drawable.Drawable[] { outer, hi, lo, inner });
        int b = dp(1);
        int b2 = dp(2);
        ld.setLayerInset(1, b, b, b, b);
        ld.setLayerInset(2, b2, b2, b, b);
        ld.setLayerInset(3, b2, b2, b2, b2);
        return ld;
    }

    private Button makeLceButton(String text, boolean primary) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[] { android.R.attr.state_pressed },
                makeBevel(0xFFA0A8F0, 0xFF3E4898, 0xFF7B86D6, 0xFF1A1A1A));
        bg.addState(new int[] { android.R.attr.state_focused },
                makeBevel(0xFFA0A8F0, 0xFF3E4898, 0xFF7B86D6, 0xFF1A1A1A));
        if (primary) {
            b.setTextColor(0xFFEAEAEA);
            bg.addState(new int[] {}, makeBevel(0xFF7A7A7A, 0xFF3B3B3B, 0xFF5D5D5D, 0xFF1A1A1A));
        } else {
            b.setTextColor(0xFF222222);
            bg.addState(new int[] {}, makeBevel(0xFFC8C8C8, 0xFF6A6A6A, 0xFFA4A4A4, 0xFF1A1A1A));
        }
        b.setBackground(bg);
        b.setPadding(dp(16), dp(8), dp(16), dp(8));
        return b;
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF222222);
        root.setPadding(dp(18), dp(14), dp(18), dp(14));
        root.setGravity(Gravity.CENTER);

        LinearLayout window = new LinearLayout(this);
        window.setOrientation(LinearLayout.HORIZONTAL);
        window.setBackground(makeBevel(0xFFFFFFFF, 0xFF555555, 0xFFDCDCDC, 0xFF000000));
        window.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT));

        // Left info pane (matches LCEReborn Launcher)
        ScrollView leftScroll = new ScrollView(this);
        LinearLayout.LayoutParams leftParams = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.36f);
        leftScroll.setLayoutParams(leftParams);
        leftScroll.setBackgroundColor(0xFFDCDCDC);

        LinearLayout leftPane = new LinearLayout(this);
        leftPane.setOrientation(LinearLayout.VERTICAL);
        leftPane.setPadding(dp(18), dp(18), dp(16), dp(18));

        // Minecraft crafting table icon + "LCE Reborn" title row
        LinearLayout brandRow = new LinearLayout(this);
        brandRow.setOrientation(LinearLayout.HORIZONTAL);
        brandRow.setGravity(Gravity.CENTER_VERTICAL);

        ImageView iconView = new ImageView(this);
        LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(dp(40), dp(40));
        iconParams.setMargins(0, 0, dp(10), 0);
        iconView.setLayoutParams(iconParams);
        iconView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        try (InputStream in = getAssets().open("resources/launcher_icon.png")) {
            Bitmap bmp = BitmapFactory.decodeStream(in);
            if (bmp != null) {
                iconView.setImageBitmap(bmp);
            }
        } catch (IOException ignored) {
        }
        brandRow.addView(iconView);

        TextView brand = new TextView(this);
        brand.setText("LCE Reborn");
        brand.setTextColor(0xFF222222);
        brand.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        brand.setTypeface(Typeface.DEFAULT_BOLD);
        brandRow.addView(brand);
        leftPane.addView(brandRow);

        TextView headline = new TextView(this);
        headline.setText("Bring your own game.");
        headline.setTextColor(0xFF2B2B2B);
        headline.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        headline.setTypeface(Typeface.DEFAULT_BOLD);
        headline.setPadding(0, dp(14), 0, dp(8));
        leftPane.addView(headline);

        TextView desc = new TextView(this);
        desc.setText(
                "LCEReborn runs Minecraft: Wii U Edition on Android from your own copy of the game, "
                + "or you can tap Download & install to fetch and verify the game data automatically.\n\n"
                + "DLC packs and custom .pck packs work too: once the game is set up, copy each "
                + "pack's folder into the packs folder.");
        desc.setTextColor(0xFF333333);
        desc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        desc.setTypeface(Typeface.DEFAULT_BOLD);
        leftPane.addView(desc);

        liveStatusText = new TextView(this);
        liveStatusText.setText("LCE Live: Not signed in");
        liveStatusText.setTextColor(0xFF222222);
        liveStatusText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        liveStatusText.setTypeface(Typeface.DEFAULT_BOLD);
        liveStatusText.setPadding(0, dp(14), 0, 0);
        leftPane.addView(liveStatusText);

        leftScroll.addView(leftPane);
        window.addView(leftScroll);

        // Right recessed grey pane (scrollable on short screens, fills height on tall screens)
        ScrollView rightScroll = new ScrollView(this);
        rightScroll.setFillViewport(true);
        LinearLayout.LayoutParams rightParams = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.64f);
        rightParams.setMargins(dp(4), dp(8), dp(8), dp(8));
        rightScroll.setLayoutParams(rightParams);
        rightScroll.setBackground(makeBevel(0xFF4A4A4A, 0xFFFFFFFF, 0xFF9E9E9E, 0xFF3A3A3A));

        LinearLayout rightContainer = new LinearLayout(this);
        rightContainer.setOrientation(LinearLayout.VERTICAL);
        rightContainer.setLayoutParams(new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        rightContainer.setPadding(dp(14), dp(10), dp(14), dp(10));

        // Section 1: Base game
        rightContainer.addView(makeSectionTitle("1. Base game"));
        rightContainer.addView(makeSectionSubtitle("The extracted title folder of Minecraft: Wii U Edition, with code, content and meta inside."));
        basePathInput = makePathInput("...\\Minecraft Wii U Edition [Game]");
        rightContainer.addView(makeBrowseRow(basePathInput, REQ_BASE_DIR));
        rightContainer.addView(makeSectionSubtitle("Choose the base game's folder."));

        // Section 2: Update 688
        TextView s2 = makeSectionTitle("2. Update 688");
        s2.setPadding(0, dp(6), 0, 0);
        rightContainer.addView(s2);
        rightContainer.addView(makeSectionSubtitle("The extracted folder of the game's update, version 688."));
        updatePathInput = makePathInput("...\\Minecraft Wii U Edition [Update]");
        rightContainer.addView(makeBrowseRow(updatePathInput, REQ_UPDATE_DIR));
        rightContainer.addView(makeSectionSubtitle("Choose the update's folder."));

        // Status & retro LCE progress bar
        statusText = new TextView(this);
        statusText.setTextColor(0xFF1F1F1F);
        statusText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        statusText.setTypeface(Typeface.DEFAULT_BOLD);
        statusText.setPadding(0, dp(6), 0, dp(4));
        statusText.setText("Choose your game folders or tap Download & install.");
        rightContainer.addView(statusText);

        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setProgress(0);
        android.graphics.drawable.Drawable track = makeBevel(0xFF1A1A1A, 0xFF555555, 0xFF2B2B2B, 0xFF000000);
        android.graphics.drawable.Drawable fill = new android.graphics.drawable.ClipDrawable(
                makeBevel(0xFF8CFF66, 0xFF2D8A1A, 0xFF4EC92E, 0xFF1A4D10),
                Gravity.START,
                android.graphics.drawable.ClipDrawable.HORIZONTAL);
        LayerDrawable progDrawable = new LayerDrawable(new android.graphics.drawable.Drawable[] { track, fill });
        progDrawable.setId(0, android.R.id.background);
        progDrawable.setId(1, android.R.id.progress);
        progDrawable.setLayerInset(1, dp(2), dp(2), dp(2), dp(2));
        progressBar.setProgressDrawable(progDrawable);
        progressBar.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(16)));
        progressBar.setVisibility(View.GONE);
        rightContainer.addView(progressBar);

        // Spacer
        View spacer = new View(this);
        spacer.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(6), 1.0f));
        rightContainer.addView(spacer);

        // Bottom button row
        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.END);

        liveButton = makeLceButton("Live Sign In", false);
        LinearLayout.LayoutParams liveParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        liveParams.setMargins(0, 0, dp(8), 0);
        liveButton.setLayoutParams(liveParams);
        liveButton.setOnClickListener(v -> onLiveButtonClicked());
        btnRow.addView(liveButton);

        downloadButton = makeLceButton("Download & install", false);
        LinearLayout.LayoutParams dlParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        dlParams.setMargins(0, 0, dp(8), 0);
        downloadButton.setLayoutParams(dlParams);
        downloadButton.setOnClickListener(v -> startAutomaticDownload());
        btnRow.addView(downloadButton);

        actionButton = makeLceButton("Play", true);
        actionButton.setOnClickListener(v -> launchGame());
        btnRow.addView(actionButton);

        rightContainer.addView(btnRow);
        rightScroll.addView(rightContainer);
        window.addView(rightScroll);
        root.addView(window);
        setContentView(root);
    }

    private TextView makeSectionTitle(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(0xFF222222);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        return tv;
    }

    private TextView makeSectionSubtitle(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(0xFF3A3A3A);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tv.setPadding(0, dp(2), 0, dp(6));
        return tv;
    }

    private EditText makePathInput(String initial) {
        EditText et = new EditText(this);
        et.setText(initial);
        et.setSingleLine(true);
        et.setTextColor(0xFFE0E0E0);
        et.setBackgroundColor(0xFF000000);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        et.setPadding(dp(8), dp(6), dp(8), dp(6));
        return et;
    }

    private LinearLayout makeBrowseRow(EditText input, int reqCode) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout.LayoutParams inParams = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f);
        inParams.setMargins(0, 0, dp(8), 0);
        input.setLayoutParams(inParams);
        row.addView(input);

        Button browse = makeLceButton("Browse...", false);
        browse.setOnClickListener(v -> {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            startActivityForResult(intent, reqCode);
        });
        row.addView(browse);
        return row;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        Uri uri = data.getData();
        if (requestCode == REQ_SHADER_ZIP) {
            importShaderZip(uri);
            return;
        }
        String display = formatDisplayPath(uri.toString());
        if (requestCode == REQ_BASE_DIR) {
            basePathInput.setText(display);
        } else if (requestCode == REQ_UPDATE_DIR) {
            updatePathInput.setText(display);
        }
    }

    private void importShaderZip(Uri uri) {
        setStatus("Importing shader pack...", -2);
        executor.execute(() -> {
            try {
                String filename = "shaderpack.zip";
                try (android.database.Cursor c = getContentResolver().query(uri, null, null, null, null)) {
                    if (c != null && c.moveToFirst()) {
                        int idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                        if (idx >= 0) {
                            String name = c.getString(idx);
                            if (name != null && !name.isEmpty()) filename = name;
                        }
                    }
                }
                if (!filename.toLowerCase().endsWith(".zip")) {
                    filename += ".zip";
                }
                File outDir = new File(getBaseAppDir(), "saves/shaderpacks");
                outDir.mkdirs();
                File outFile = new File(outDir, filename);
                try (InputStream in = getContentResolver().openInputStream(uri);
                     BufferedOutputStream out = new BufferedOutputStream(new FileOutputStream(outFile))) {
                    if (in == null) throw new IOException("Cannot open selected file");
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                    }
                }
                setStatus("Imported shader pack: " + filename, -1);
            } catch (Exception e) {
                setStatus("Shader import failed: " + e.getMessage(), -1);
            }
        });
    }

    private String formatDisplayPath(String raw) {
        String decoded = Uri.decode(raw);
        int colon = decoded.lastIndexOf(':');
        if (colon >= 0 && colon + 1 < decoded.length()) {
            decoded = decoded.substring(colon + 1);
        }
        decoded = decoded.replace("/storage/emulated/0/", "");
        decoded = decoded.replace('/', '\\');
        while (decoded.startsWith("\\")) {
            decoded = decoded.substring(1);
        }
        return "...\\" + decoded;
    }

    private File getBaseAppDir() {
        File ext = getExternalFilesDir(null);
        return ext != null ? ext : getFilesDir();
    }

    private void ensureResourcesCopied() {
        File resOut = new File(getBaseAppDir(), "resources");
        if (new File(resOut, "game-downloads.json").exists()) {
            return;
        }
        executor.execute(() -> copyAssetDir("resources", resOut));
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

    private void refreshReadyState() {
        File mediaArc = new File(getBaseAppDir(), "content/Common/Media/MediaWiiU.arc");
        boolean hasContent = mediaArc.isFile();
        actionButton.setText(hasContent ? "Play" : "Play (Launch)");
    }

    private void setStatus(String msg, int progress) {
        mainHandler.post(() -> {
            statusText.setText(msg);
            if (progress >= 0) {
                progressBar.setVisibility(View.VISIBLE);
                progressBar.setIndeterminate(false);
                progressBar.setProgress(progress);
            } else if (progress == -2) {
                progressBar.setVisibility(View.VISIBLE);
                progressBar.setIndeterminate(true);
            } else {
                progressBar.setVisibility(View.INVISIBLE);
            }
        });
    }

    private void startAutomaticDownload() {
        if (busy) return;
        busy = true;
        downloadButton.setEnabled(false);
        actionButton.setEnabled(false);
        setStatus("Reading game-downloads.json...", -2);

        executor.execute(() -> {
            try {
                String jsonStr = readAssetText("resources/game-downloads.json");
                JSONObject manifest = new JSONObject(jsonStr);
                File dlDir = new File(getBaseAppDir(), "downloads/game-files");
                File contentDir = new File(getBaseAppDir(), "content");
                dlDir.mkdirs();
                contentDir.mkdirs();

                File baseExtracted = downloadAndExtractEntry("Base game", manifest.getJSONObject("base"), dlDir);
                File updateExtracted = downloadAndExtractEntry("Update 688", manifest.getJSONObject("update"), dlDir);

                setStatus("Installing Base game content...", -2);
                copyDirectory(baseExtracted, contentDir);
                setStatus("Installing Update 688 content...", -2);
                copyDirectory(updateExtracted, contentDir);

                setStatus("Game data installed and verified! Tap Play to launch.", 100);
            } catch (Exception e) {
                setStatus("Download failed: " + e.getMessage(), -1);
            } finally {
                busy = false;
                mainHandler.post(() -> {
                    downloadButton.setEnabled(true);
                    actionButton.setEnabled(true);
                    refreshReadyState();
                });
            }
        });
    }

    private String readAssetText(String path) throws IOException {
        try (InputStream in = getAssets().open(path);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private File downloadAndExtractEntry(String label, JSONObject entry, File dlRoot) throws Exception {
        String url = entry.getString("url");
        String expectedSha = entry.getString("sha256").toLowerCase();
        long expectedSize = entry.optLong("size", -1);
        File entryDir = new File(dlRoot, expectedSha);
        File extractedDir = new File(entryDir, "extracted");
        entryDir.mkdirs();
        File zipFile = new File(entryDir, expectedSha + ".zip");

        // Reuse previously downloaded zip from legacy downloads/<sha>.zip if present
        File legacyZip = new File(getBaseAppDir(), "downloads/" + expectedSha + ".zip");
        if (!zipFile.exists() && legacyZip.exists()) {
            legacyZip.renameTo(zipFile);
        }

        if (!zipFile.exists() || (expectedSize > 0 && zipFile.length() != expectedSize)) {
            setStatus("Downloading " + label + "...", 0);
            downloadGoogleDriveOrHttp(url, zipFile, label, expectedSize);
        }

        setStatus("Verifying SHA-256 for " + label + "...", -2);
        String actualSha = sha256File(zipFile);
        if (!actualSha.equalsIgnoreCase(expectedSha)) {
            zipFile.delete();
            throw new IOException(label + " checksum mismatch");
        }

        setStatus("Extracting " + label + "...", -2);
        extractedDir.mkdirs();
        unzipSafe(zipFile, extractedDir);
        return extractedDir;
    }

    private void copyDirectory(File src, File dst) throws IOException {
        if (src.isDirectory()) {
            dst.mkdirs();
            File[] children = src.listFiles();
            if (children != null) {
                for (File child : children) {
                    copyDirectory(child, new File(dst, child.getName()));
                }
            }
        } else if (src.isFile()) {
            if (dst.getParentFile() != null) {
                dst.getParentFile().mkdirs();
            }
            try (InputStream in = new BufferedInputStream(new FileInputStream(src));
                 BufferedOutputStream out = new BufferedOutputStream(new FileOutputStream(dst))) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
            }
        }
    }

    private void downloadGoogleDriveOrHttp(String rawUrl, File outFile, String label, long expectedSize) throws IOException {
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
            throw new IOException("HTTP " + code + " for " + label);
        }

        long total = conn.getContentLengthLong();
        if (total <= 0) total = expectedSize;

        try (InputStream in = new BufferedInputStream(conn.getInputStream());
             FileOutputStream fos = new FileOutputStream(outFile)) {
            byte[] buf = new byte[65536];
            long readTotal = 0;
            int n;
            int lastPct = -1;
            while ((n = in.read(buf)) > 0) {
                fos.write(buf, 0, n);
                readTotal += n;
                if (total > 0) {
                    int pct = (int) Math.min(100, (readTotal * 100L) / total);
                    if (pct != lastPct) {
                        lastPct = pct;
                        setStatus("Downloading " + label + "... " + pct + "%", pct);
                    }
                }
            }
        } finally {
            conn.disconnect();
        }
    }

    private String sha256File(File file) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    private void unzipSafe(File zipFile, File destDir) throws IOException {
        String destCanonical = destDir.getCanonicalPath() + File.separator;
        try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(new FileInputStream(zipFile)))) {
            ZipEntry entry;
            byte[] buf = new byte[65536];
            while ((entry = zis.getNextEntry()) != null) {
                String name = entry.getName().replace('\\', '/');
                int contentIdx = name.indexOf("/content/");
                if (contentIdx < 0) {
                    zis.closeEntry();
                    continue;
                }
                String rel = name.substring(contentIdx + "/content/".length());
                if (rel.isEmpty()) {
                    zis.closeEntry();
                    continue;
                }
                File out = new File(destDir, rel);
                if (!out.getCanonicalPath().startsWith(destCanonical)) {
                    throw new IOException("Unsafe zip path: " + entry.getName());
                }
                if (entry.isDirectory()) {
                    out.mkdirs();
                } else {
                    if (out.getParentFile() != null) {
                        out.getParentFile().mkdirs();
                    }
                    try (BufferedOutputStream bos = new BufferedOutputStream(new FileOutputStream(out))) {
                        int n;
                        while ((n = zis.read(buf)) > 0) {
                            bos.write(buf, 0, n);
                        }
                    }
                }
                zis.closeEntry();
            }
        }
    }

    private void updateLiveUi() {
        mainHandler.post(() -> {
            if (!liveToken.isEmpty() && !liveUsername.isEmpty()) {
                liveStatusText.setText("LCE Live: " + liveUsername);
                liveButton.setText("Live Sign Out");
            } else {
                liveStatusText.setText("LCE Live: Not signed in");
                liveButton.setText("Live Sign In");
            }
            liveButton.setEnabled(true);
        });
    }

    private void restoreLiveSession() {
        android.content.SharedPreferences prefs = getSharedPreferences("lce_live", MODE_PRIVATE);
        String savedToken = prefs.getString("token", "");
        String savedName = prefs.getString("username", "");
        if (savedToken.isEmpty()) {
            updateLiveUi();
            return;
        }
        liveToken = savedToken;
        liveUsername = savedName;
        updateLiveUi();

        executor.execute(() -> {
            try {
                HttpURLConnection conn = (HttpURLConnection) new URL("https://api.lcereborn.xyz/v1/me").openConnection();
                conn.setRequestMethod("GET");
                conn.setRequestProperty("Authorization", "Bearer " + savedToken);
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(10000);
                int code = conn.getResponseCode();
                if (code == 200) {
                    String body = readStream(conn.getInputStream());
                    JSONObject obj = new JSONObject(body);
                    String name = obj.optString("username", savedName);
                    liveUsername = name;
                    prefs.edit().putString("username", name).apply();
                } else if (code == 401 || code == 403) {
                    liveToken = "";
                    liveUsername = "";
                    prefs.edit().clear().apply();
                }
                conn.disconnect();
            } catch (Exception ignored) {
            }
            updateLiveUi();
        });
    }

    private void onLiveButtonClicked() {
        if (!liveToken.isEmpty()) {
            signOutLive();
        } else {
            startLiveSignIn();
        }
    }

    private void signOutLive() {
        String tok = liveToken;
        liveToken = "";
        liveUsername = "";
        livePolling = false;
        getSharedPreferences("lce_live", MODE_PRIVATE).edit().clear().apply();
        updateLiveUi();
        setStatus("Signed out of LCE Live.", -1);

        executor.execute(() -> {
            try {
                HttpURLConnection conn = (HttpURLConnection) new URL("https://api.lcereborn.xyz/v1/sessions/current").openConnection();
                conn.setRequestMethod("DELETE");
                conn.setRequestProperty("Authorization", "Bearer " + tok);
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(8000);
                conn.getResponseCode();
                conn.disconnect();
            } catch (Exception ignored) {
            }
        });
    }

    private void startLiveSignIn() {
        liveButton.setEnabled(false);
        setStatus("Starting LCE Live browser sign-in...", -2);
        executor.execute(() -> {
            try {
                HttpURLConnection startConn = (HttpURLConnection) new URL("https://api.lcereborn.xyz/v1/device/start").openConnection();
                startConn.setRequestMethod("POST");
                startConn.setRequestProperty("Content-Type", "application/json");
                startConn.setDoOutput(true);
                startConn.setConnectTimeout(10000);
                startConn.setReadTimeout(10000);
                startConn.getOutputStream().write("{}".getBytes(StandardCharsets.UTF_8));
                int code = startConn.getResponseCode();
                String resp = readStream(code >= 400 ? startConn.getErrorStream() : startConn.getInputStream());
                startConn.disconnect();

                JSONObject data = new JSONObject(resp);
                String deviceCode = data.optString("device_code", "");
                String userCode = data.optString("user_code", "");
                if (code < 200 || code >= 300 || deviceCode.isEmpty() || userCode.isEmpty()) {
                    setStatus("Could not start LCE Live sign-in (HTTP " + code + ").", -1);
                    updateLiveUi();
                    return;
                }

                String authUrl = "https://lcereborn.xyz/authorize?v=2#" + userCode;
                setStatus("Confirm sign-in in browser. Code: " + userCode, -2);
                mainHandler.post(() -> {
                    try {
                        Intent browser = new Intent(Intent.ACTION_VIEW, Uri.parse(authUrl));
                        startActivity(browser);
                    } catch (Exception e) {
                        setStatus("Could not open browser: " + e.getMessage(), -1);
                    }
                });

                livePolling = true;
                long deadline = System.currentTimeMillis() + 5 * 60 * 1000L;
                while (livePolling && System.currentTimeMillis() < deadline) {
                    Thread.sleep(3000);
                    if (!livePolling) break;
                    HttpURLConnection poll = (HttpURLConnection) new URL("https://api.lcereborn.xyz/v1/device/token").openConnection();
                    poll.setRequestMethod("POST");
                    poll.setRequestProperty("Content-Type", "application/json");
                    poll.setDoOutput(true);
                    poll.setConnectTimeout(10000);
                    poll.setReadTimeout(10000);
                    JSONObject body = new JSONObject();
                    body.put("device_code", deviceCode);
                    poll.getOutputStream().write(body.toString().getBytes(StandardCharsets.UTF_8));
                    int pCode = poll.getResponseCode();
                    String pResp = readStream(pCode >= 400 ? poll.getErrorStream() : poll.getInputStream());
                    poll.disconnect();

                    if (pCode == 202) {
                        continue;
                    }
                    livePolling = false;
                    if (pCode == 201) {
                        JSONObject ans = new JSONObject(pResp);
                        String token = ans.optString("token", "");
                        JSONObject userObj = ans.optJSONObject("user");
                        String username = userObj != null ? userObj.optString("username", "") : "";
                        if (!token.isEmpty() && !username.isEmpty()) {
                            liveToken = token;
                            liveUsername = username;
                            getSharedPreferences("lce_live", MODE_PRIVATE).edit()
                                    .putString("token", token)
                                    .putString("username", username)
                                    .apply();
                            setStatus("Signed in to LCE Live as " + username + "!", -1);
                            updateLiveUi();
                            return;
                        }
                    }
                    setStatus("LCE Live sign-in was declined or expired.", -1);
                    updateLiveUi();
                    return;
                }
                if (livePolling) {
                    livePolling = false;
                    setStatus("LCE Live sign-in timed out.", -1);
                    updateLiveUi();
                }
            } catch (Exception e) {
                livePolling = false;
                setStatus("LCE Live sign-in failed: " + e.getMessage(), -1);
                updateLiveUi();
            }
        });
    }

    private String readStream(InputStream in) throws IOException {
        if (in == null) return "";
        try (InputStream s = in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = s.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private void launchGame() {
        Intent intent = new Intent(this, LCERebornActivity.class);
        startActivity(intent);
    }
}
