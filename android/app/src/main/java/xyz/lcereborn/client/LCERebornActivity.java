package xyz.lcereborn.client;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import org.libsdl.app.SDLActivity;

public class LCERebornActivity extends SDLActivity {
    public static final String ACTION_STOP_GAME = "xyz.lcereborn.client.ACTION_STOP_GAME";

    private LiveBridge liveBridge;
    private BroadcastReceiver stopReceiver;

    @Override
    protected String[] getLibraries() {
        return new String[] {
            "main"
        };
    }

    @Override
    protected String[] getArguments() {
        Intent intent = getIntent();
        if (intent != null) {
            String[] customArgs = intent.getStringArrayExtra("lce_args");
            if (customArgs != null && customArgs.length > 0) {
                return customArgs;
            }
        }
        String baseDir = getExternalFilesDir(null) != null
            ? getExternalFilesDir(null).getAbsolutePath()
            : getFilesDir().getAbsolutePath();
        return new String[] {
            "--content-dir", baseDir + "/content",
            "--save-dir", baseDir + "/saves",
            "--resource-dir", baseDir + "/resources",
            "--log-dir", baseDir + "/logs"
        };
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Intent intent = getIntent();
        String liveDirFromEnv = null;
        if (intent != null) {
            String[] envKeys = intent.getStringArrayExtra("lce_env_keys");
            String[] envValues = intent.getStringArrayExtra("lce_env_values");
            if (envKeys != null && envValues != null) {
                int count = Math.min(envKeys.length, envValues.length);
                for (int i = 0; i < count; i++) {
                    if (envKeys[i] != null && envValues[i] != null) {
                        try {
                            android.system.Os.setenv(envKeys[i], envValues[i], true);
                            if ("LCE_LIVE_DIR".equals(envKeys[i])) {
                                liveDirFromEnv = envValues[i];
                            }
                        } catch (Exception ignored) {
                        }
                    }
                }
            }
        }

        String liveToken = (intent != null && intent.hasExtra("lce_live_token"))
            ? intent.getStringExtra("lce_live_token")
            : getSharedPreferences("lce_live", MODE_PRIVATE).getString("token", "");

        if (liveToken != null && !liveToken.isEmpty()) {
            java.io.File liveDir;
            if (liveDirFromEnv != null && !liveDirFromEnv.isEmpty()) {
                liveDir = new java.io.File(liveDirFromEnv);
            } else {
                String baseDir = getExternalFilesDir(null) != null
                    ? getExternalFilesDir(null).getAbsolutePath()
                    : getFilesDir().getAbsolutePath();
                liveDir = new java.io.File(baseDir, "live");
            }
            liveDir.mkdirs();
            try {
                android.system.Os.setenv("LCE_LIVE_DIR", liveDir.getAbsolutePath(), true);
            } catch (Exception ignored) {
            }
            liveBridge = new LiveBridge(liveDir, liveToken);
            liveBridge.start();
        }

        stopReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent i) {
                finish();
            }
        };
        IntentFilter filter = new IntentFilter(ACTION_STOP_GAME);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(stopReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(stopReceiver, filter);
        }

        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(lp);
        }
        hideSystemBars();
        capSurfaceResolutionTo1080p();
    }

    @Override
    public void finish() {
        Intent result = new Intent();
        result.putExtra("lce_exit_code", 0);
        result.putExtra("lce_crashed", false);
        setResult(RESULT_OK, result);
        super.finish();
    }

    @Override
    protected void onDestroy() {
        if (stopReceiver != null) {
            try {
                unregisterReceiver(stopReceiver);
            } catch (Exception ignored) {
            }
            stopReceiver = null;
        }
        if (liveBridge != null) {
            liveBridge.stop();
            liveBridge = null;
        }
        super.onDestroy();
    }

    private void capSurfaceResolutionTo1080p() {
        if (mSurface == null) return;
        android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
        getWindowManager().getDefaultDisplay().getRealMetrics(dm);
        int w = Math.max(dm.widthPixels, dm.heightPixels);
        int h = Math.min(dm.widthPixels, dm.heightPixels);
        if (h > 1080) {
            int targetH = 1080;
            int targetW = Math.round((float) w * targetH / (float) h);
            targetW = (targetW + 1) & ~1;
            mSurface.getHolder().setFixedSize(targetW, targetH);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            hideSystemBars();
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
}
