package com.uniqueselect.voicerecorder;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {
    private static final String REPO_URL = "https://github.com/uniqueselect/Voice-Recorder/";
    private static final int REQUEST_MIC_PERMS = 9101;
    private static final int REQUEST_STORAGE_EXPORT = 9102;
    private static final int REQUEST_IMPORT_AUDIO = 9103;
    private static final int REQUEST_CREATE_EXPORT = 9104;

    private FrameLayout rootContainer;
    private WebView webView;
    private boolean pageReady;
    private volatile boolean modalOpen;

    private RecorderService recorderService;
    private boolean serviceBound;
    private boolean pendingStartRecord;
    private String pendingStartTitle = "";
    private String pendingExportId = "";
    private final RecorderBridge bridge = new RecorderBridge();

    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            RecorderService.LocalBinder b = (RecorderService.LocalBinder) service;
            recorderService = b.getService();
            serviceBound = true;
            recorderService.setStateListener(new RecorderService.StateListener() {
                @Override
                public void onStateUpdate(final String stateJson) {
                    updateKeepScreenFlag(stateJson);
                    notifyJs("if(window.onNativeState) onNativeState(" + stateJson + ");");
                }

                @Override
                public void onRecordingSaved(final String itemJson) {
                    notifyJs("if(window.onNativeSaved) onNativeSaved(" + itemJson + ");");
                }

                @Override
                public void onToast(final String message) {
                    notifyJs("if(window.showToast) showToast(" + JSONObject.quote(message) + ");");
                }
            });
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            serviceBound = false;
            recorderService = null;
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        int bgColor = Color.rgb(12, 15, 20);
        setBars(bgColor);
        getWindow().setBackgroundDrawable(new ColorDrawable(bgColor));

        rootContainer = new FrameLayout(this);
        rootContainer.setBackgroundColor(bgColor);

        webView = new WebView(this);
        webView.setBackgroundColor(bgColor);
        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        rootContainer.addView(webView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));
        setContentView(rootContainer);

        applySystemBarInsets();

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setDatabaseEnabled(true);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);

        webView.addJavascriptInterface(bridge, "AndroidRecorder");
        webView.setWebChromeClient(new WebChromeClient());
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                pageReady = true;
                String theme = RecorderStore.getThemeColor(MainActivity.this);
                String state = recorderService != null ? recorderService.getStateJson() : "{}";
                String js = "if(window.nativeReady) nativeReady("
                        + JSONObject.quote(theme) + "," + state + ");";
                webView.evaluateJavascript(js, null);
            }
        });

        webView.loadUrl("file:///android_asset/webroot/index.html");

        Intent svc = new Intent(this, RecorderService.class);
        bindService(svc, connection, Context.BIND_AUTO_CREATE);
    }

    private void updateKeepScreenFlag(final String stateJson) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try {
                    JSONObject o = new JSONObject(stateJson);
                    String rs = o.optString("recState", "IDLE");
                    boolean keep = RecorderStore.getSettings(MainActivity.this).optBoolean("keepScreenOn", true);
                    if (keep && ("RECORDING".equals(rs) || "PAUSED".equals(rs))) {
                        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                    } else {
                        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                    }
                } catch (Exception ignored) {}
            }
        });
    }

    private void applySystemBarInsets() {
        if (Build.VERSION.SDK_INT >= 20) {
            rootContainer.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
                @Override
                public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                    int left = 0, top = 0, right = 0, bottom = 0;
                    if (Build.VERSION.SDK_INT >= 30) {
                        android.graphics.Insets bars = insets.getInsets(
                                WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
                        left = bars.left;
                        top = bars.top;
                        right = bars.right;
                        bottom = bars.bottom;
                    } else {
                        left = insets.getSystemWindowInsetLeft();
                        top = insets.getSystemWindowInsetTop();
                        right = insets.getSystemWindowInsetRight();
                        bottom = insets.getSystemWindowInsetBottom();
                    }
                    v.setPadding(left, top, right, bottom);
                    return insets;
                }
            });
            rootContainer.requestApplyInsets();
        }
    }

    private void setBars(int bgColor) {
        if (Build.VERSION.SDK_INT >= 21) {
            try {
                Window window = getWindow();
                window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
                window.setStatusBarColor(bgColor);
                window.setNavigationBarColor(bgColor);
            } catch (Exception ignored) {}
        }
    }

    @Override
    public void onBackPressed() {
        if (modalOpen && pageReady && webView != null) {
            webView.evaluateJavascript("if(window.closeTopModal) closeTopModal();", null);
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (pageReady) {
            notifyJs("if(window.refreshAll) refreshAll();");
        }
    }

    @Override
    protected void onDestroy() {
        if (serviceBound) {
            if (recorderService != null) {
                recorderService.setStateListener(null);
            }
            unbindService(connection);
            serviceBound = false;
        }
        if (webView != null) {
            webView.removeJavascriptInterface("AndroidRecorder");
            webView.destroy();
        }
        super.onDestroy();
    }

    private boolean hasMicPermission() {
        return Build.VERSION.SDK_INT < 23
                || checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasNotifPermission() {
        return Build.VERSION.SDK_INT < 33
                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestMicPermissions() {
        if (Build.VERSION.SDK_INT < 23) return;
        List<String> list = new ArrayList<>();
        if (!hasMicPermission()) list.add(Manifest.permission.RECORD_AUDIO);
        if (Build.VERSION.SDK_INT >= 33 && !hasNotifPermission()) {
            list.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!list.isEmpty()) {
            requestPermissions(list.toArray(new String[0]), REQUEST_MIC_PERMS);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_MIC_PERMS) {
            if (hasMicPermission() && pendingStartRecord) {
                pendingStartRecord = false;
                startRecordingInternal(pendingStartTitle);
            } else {
                pendingStartRecord = false;
            }
            notifyJs("if(window.refreshAll) refreshAll();");
        } else if (requestCode == REQUEST_STORAGE_EXPORT && !pendingExportId.isEmpty()) {
            String id = pendingExportId;
            pendingExportId = "";
            String res = RecorderStore.exportToDeviceStorage(this, id);
            if (res.startsWith("OK:")) {
                notifyJs("if(window.showToast) showToast(" + JSONObject.quote("Exported to " + res.substring(3)) + ");");
            } else {
                launchDocumentExport(id);
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();

        if (requestCode == REQUEST_IMPORT_AUDIO) {
            JSONObject item = RecorderStore.importFromUri(this, uri);
            if (item != null) {
                notifyJs("if(window.refreshAll) refreshAll();"
                        + "if(window.showToast) showToast(" + JSONObject.quote("Imported: " + item.optString("title")) + ");");
            } else {
                notifyJs("if(window.showToast) showToast('Could not import audio file');");
            }
        } else if (requestCode == REQUEST_CREATE_EXPORT && !pendingExportId.isEmpty()) {
            File src = RecorderStore.getFileForId(this, pendingExportId);
            pendingExportId = "";
            if (src != null) {
                try {
                    OutputStream os = getContentResolver().openOutputStream(uri);
                    if (os != null) {
                        try {
                            RecorderStore.copyFileToStream(src, os);
                        } finally {
                            os.close();
                        }
                        notifyJs("if(window.showToast) showToast('Recording exported');");
                    }
                } catch (Exception e) {
                    notifyJs("if(window.showToast) showToast('Export failed');");
                }
            }
        }
    }

    private void startRecordingInternal(String title) {
        if (recorderService == null) return;
        Intent svc = new Intent(this, RecorderService.class);
        if (Build.VERSION.SDK_INT >= 26) {
            startForegroundService(svc);
        } else {
            startService(svc);
        }
        recorderService.startRecording(title);
    }

    private void launchDocumentExport(String id) {
        JSONObject item = RecorderStore.findById(this, id);
        if (item == null) return;
        pendingExportId = id;
        String ext = item.optString("format", "m4a");
        String title = item.optString("title", "Recording").replaceAll("[^a-zA-Z0-9._ -]", "_").trim();
        if (title.isEmpty()) title = "Recording";
        try {
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType(RecorderStore.mimeForExt(ext));
            intent.putExtra(Intent.EXTRA_TITLE, title + "." + ext);
            startActivityForResult(intent, REQUEST_CREATE_EXPORT);
        } catch (Exception e) {
            pendingExportId = "";
            notifyJs("if(window.showToast) showToast('No file saver available');");
        }
    }

    private void notifyJs(final String script) {
        if (!pageReady || webView == null) return;
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (webView != null) {
                    webView.evaluateJavascript(script, null);
                }
            }
        });
    }

    private final class RecorderBridge {
        @JavascriptInterface
        public String getSnapshot() {
            JSONObject res = new JSONObject();
            try {
                List<JSONObject> list = RecorderStore.loadAll(MainActivity.this);
                JSONArray arr = new JSONArray();
                long totalBytes = 0L;
                for (JSONObject item : list) {
                    arr.put(item);
                    totalBytes += item.optLong("sizeBytes", 0L);
                }
                res.put("hasMic", hasMicPermission());
                res.put("recordings", arr);
                res.put("usedBytes", totalBytes);
                res.put("freeBytes", RecorderStore.getAvailableStorageBytes(MainActivity.this));
                res.put("settings", RecorderStore.getSettings(MainActivity.this));
                res.put("state", recorderService != null
                        ? new JSONObject(recorderService.getStateJson())
                        : new JSONObject());
            } catch (Exception ignored) {}
            return res.toString();
        }

        @JavascriptInterface
        public void requestMicPermission() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    requestMicPermissions();
                }
            });
        }

        @JavascriptInterface
        public void startRecording(final String title) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (!hasMicPermission()) {
                        pendingStartRecord = true;
                        pendingStartTitle = title == null ? "" : title;
                        requestMicPermissions();
                        return;
                    }
                    startRecordingInternal(title);
                }
            });
        }

        @JavascriptInterface
        public void pauseRecording() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (recorderService != null) recorderService.pauseRecording();
                }
            });
        }

        @JavascriptInterface
        public void resumeRecording() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (recorderService != null) recorderService.resumeRecording();
                }
            });
        }

        @JavascriptInterface
        public void stopRecording() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (recorderService != null) recorderService.stopAndSaveRecording();
                }
            });
        }

        @JavascriptInterface
        public void discardRecording() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (recorderService != null) recorderService.discardRecording();
                }
            });
        }

        @JavascriptInterface
        public void addLiveBookmark(final String label) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (recorderService != null) recorderService.addLiveBookmark(label);
                }
            });
        }

        @JavascriptInterface
        public void playClip(final String id, final long seekMs) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (recorderService != null) recorderService.playRecording(id, seekMs);
                }
            });
        }

        @JavascriptInterface
        public void pausePlayback() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (recorderService != null) recorderService.pausePlayback();
                }
            });
        }

        @JavascriptInterface
        public void resumePlayback() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (recorderService != null) recorderService.resumePlayback();
                }
            });
        }

        @JavascriptInterface
        public void seekPlayback(final long posMs) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (recorderService != null) recorderService.seekPlayback(posMs);
                }
            });
        }

        @JavascriptInterface
        public void setPlaybackSpeed(final float speed) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (recorderService != null) recorderService.setPlaybackSpeed(speed);
                }
            });
        }

        @JavascriptInterface
        public void stopPlayback() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (recorderService != null) recorderService.stopPlayback();
                }
            });
        }

        @JavascriptInterface
        public boolean renameRecording(String id, String title) {
            return RecorderStore.renameRecording(MainActivity.this, id, title);
        }

        @JavascriptInterface
        public boolean toggleStar(String id) {
            return RecorderStore.toggleStar(MainActivity.this, id);
        }

        @JavascriptInterface
        public String addBookmark(String id, long timeMs, String label) {
            JSONObject updated = RecorderStore.addBookmark(MainActivity.this, id, timeMs, label);
            return updated != null ? updated.toString() : "";
        }

        @JavascriptInterface
        public String removeBookmark(String id, String bookmarkId) {
            JSONObject updated = RecorderStore.removeBookmark(MainActivity.this, id, bookmarkId);
            return updated != null ? updated.toString() : "";
        }

        @JavascriptInterface
        public boolean deleteRecording(final String id) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (recorderService != null) {
                        try {
                            JSONObject s = new JSONObject(recorderService.getStateJson());
                            if (id.equals(s.optString("playId"))) {
                                recorderService.stopPlayback();
                            }
                        } catch (Exception ignored) {}
                    }
                }
            });
            return RecorderStore.deleteRecording(MainActivity.this, id);
        }

        @JavascriptInterface
        public String trimRecording(String id, long startMs, long endMs, boolean replaceOriginal) {
            JSONObject srcMeta = RecorderStore.findById(MainActivity.this, id);
            File srcFile = RecorderStore.getFileForId(MainActivity.this, id);
            if (srcMeta == null || srcFile == null) return "";
            String fmt = srcMeta.optString("format", "m4a");
            String ext = "wav".equalsIgnoreCase(fmt) ? "wav" : "m4a";
            String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
            File outFile = new File(RecorderStore.getRecordingsDir(MainActivity.this), "TRIM_" + stamp + "." + ext);
            boolean ok = AudioProcessor.trimAudio(srcFile, outFile, ext, startMs, endMs);
            if (!ok) return "";
            String baseTitle = srcMeta.optString("title", "Recording");
            String newTitle = replaceOriginal ? baseTitle : (baseTitle + " (Trim)");
            long dur = Math.max(200L, endMs - startMs);
            JSONObject created = RecorderStore.addRecording(
                    MainActivity.this, outFile, newTitle, ext,
                    srcMeta.optInt("sampleRate", 48000),
                    srcMeta.optInt("bitrate", 128000),
                    srcMeta.optInt("channels", 1),
                    dur,
                    new JSONArray(),
                    srcMeta.optJSONArray("peaks")
            );
            if (replaceOriginal && created != null) {
                RecorderStore.deleteRecording(MainActivity.this, id);
            }
            return created != null ? created.toString() : "";
        }

        @JavascriptInterface
        public void shareRecording(final String id) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    JSONObject item = RecorderStore.findById(MainActivity.this, id);
                    File file = RecorderStore.getFileForId(MainActivity.this, id);
                    if (item == null || file == null) {
                        Toast.makeText(MainActivity.this, "Recording not found.", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    try {
                        Uri uri = RecordingShareProvider.getUriForFile(file.getName());
                        String mime = RecorderStore.mimeForExt(item.optString("format", "m4a"));
                        Intent send = new Intent(Intent.ACTION_SEND);
                        send.setType(mime);
                        send.putExtra(Intent.EXTRA_STREAM, uri);
                        send.putExtra(Intent.EXTRA_SUBJECT, item.optString("title", "Voice Recording"));
                        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        startActivity(Intent.createChooser(send, "Share Recording"));
                    } catch (Exception e) {
                        Toast.makeText(MainActivity.this, "No app available to share audio.", Toast.LENGTH_SHORT).show();
                    }
                }
            });
        }

        @JavascriptInterface
        public void exportRecording(final String id) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    String res = RecorderStore.exportToDeviceStorage(MainActivity.this, id);
                    if (res.startsWith("OK:")) {
                        notifyJs("if(window.showToast) showToast(" + JSONObject.quote("Saved to " + res.substring(3)) + ");");
                    } else if ("NEEDS_PERMISSION".equals(res) && Build.VERSION.SDK_INT >= 23 && Build.VERSION.SDK_INT <= 28) {
                        pendingExportId = id;
                        requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQUEST_STORAGE_EXPORT);
                    } else {
                        launchDocumentExport(id);
                    }
                }
            });
        }

        @JavascriptInterface
        public void exportAllRecordings() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    List<JSONObject> list = RecorderStore.loadAll(MainActivity.this);
                    if (list.isEmpty()) {
                        notifyJs("if(window.showToast) showToast('No recordings to export');");
                        return;
                    }
                    int count = 0;
                    for (JSONObject o : list) {
                        String r = RecorderStore.exportToDeviceStorage(MainActivity.this, o.optString("id"));
                        if (r.startsWith("OK:")) count++;
                    }
                    if (count > 0) {
                        notifyJs("if(window.showToast) showToast(" + JSONObject.quote("Exported " + count + " recording(s)") + ");");
                    } else {
                        notifyJs("if(window.showToast) showToast('Export individual clip from details');");
                    }
                }
            });
        }

        @JavascriptInterface
        public void importAudio() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                        intent.addCategory(Intent.CATEGORY_OPENABLE);
                        intent.setType("audio/*");
                        startActivityForResult(intent, REQUEST_IMPORT_AUDIO);
                    } catch (Exception e) {
                        Toast.makeText(MainActivity.this, "No audio file picker available.", Toast.LENGTH_SHORT).show();
                    }
                }
            });
        }

        @JavascriptInterface
        public void saveSettings(String jsonStr) {
            RecorderStore.saveSettings(MainActivity.this, jsonStr);
        }

        @JavascriptInterface
        public String getThemeColor() {
            return RecorderStore.getThemeColor(MainActivity.this);
        }

        @JavascriptInterface
        public void saveThemeColor(String hex) {
            RecorderStore.saveThemeColor(MainActivity.this, hex);
        }

        @JavascriptInterface
        public void copyText(String text) {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("Voice Recorder", text == null ? "" : text));
            }
        }

        @JavascriptInterface
        public void setModalOpen(boolean open) {
            modalOpen = open;
        }

        @JavascriptInterface
        public void openRepository() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(REPO_URL)));
                    } catch (Exception ignored) {
                        Toast.makeText(MainActivity.this, "No browser available.", Toast.LENGTH_SHORT).show();
                    }
                }
            });
        }
    }
}
