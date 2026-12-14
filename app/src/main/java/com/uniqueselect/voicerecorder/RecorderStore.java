package com.uniqueselect.voicerecorder;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.media.MediaMetadataRetriever;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;
import android.provider.MediaStore;
import android.provider.OpenableColumns;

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
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class RecorderStore {
    static final String PREFS = "voice_recorder_prefs";
    static final String PREF_THEME = "theme_color";
    static final String DEFAULT_THEME = "#A855F7";

    private static final String PREF_FORMAT = "rec_format";
    private static final String PREF_SAMPLE_RATE = "rec_sample_rate";
    private static final String PREF_BITRATE = "rec_bitrate";
    private static final String PREF_CHANNELS = "rec_channels";
    private static final String PREF_SOURCE = "rec_source";
    private static final String PREF_KEEP_SCREEN = "rec_keep_screen";
    private static final String PREF_AUTO_EXPORT = "rec_auto_export";
    private static final String INDEX_FILE = "recordings_index.json";

    private RecorderStore() {}

    static synchronized File getRecordingsDir(Context context) {
        File dir = new File(context.getFilesDir(), "recordings");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    static synchronized File getTempDir(Context context) {
        File dir = new File(context.getCacheDir(), "rec_temp");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    static String getThemeColor(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(PREF_THEME, DEFAULT_THEME);
    }

    static void saveThemeColor(Context context, String hex) {
        if (hex == null || !hex.matches("#[0-9a-fA-F]{6}")) return;
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(PREF_THEME, hex.toUpperCase(Locale.US)).apply();
    }

    static JSONObject getSettings(Context context) {
        SharedPreferences p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        JSONObject o = new JSONObject();
        try {
            o.put("format", p.getString(PREF_FORMAT, "m4a"));
            o.put("sampleRate", p.getInt(PREF_SAMPLE_RATE, 48000));
            o.put("bitrate", p.getInt(PREF_BITRATE, 128000));
            o.put("channels", p.getInt(PREF_CHANNELS, 1));
            o.put("source", p.getString(PREF_SOURCE, "mic"));
            o.put("keepScreenOn", p.getBoolean(PREF_KEEP_SCREEN, true));
            o.put("autoExport", p.getBoolean(PREF_AUTO_EXPORT, false));
        } catch (Exception ignored) {}
        return o;
    }

    static void saveSettings(Context context, String jsonStr) {
        try {
            JSONObject o = new JSONObject(jsonStr);
            String fmt = o.optString("format", "m4a").toLowerCase(Locale.US);
            if (!"m4a".equals(fmt) && !"wav".equals(fmt) && !"3gp".equals(fmt)) fmt = "m4a";

            int sr = o.optInt("sampleRate", 48000);
            if (sr != 16000 && sr != 24000 && sr != 44100 && sr != 48000) sr = 48000;

            int br = o.optInt("bitrate", 128000);
            if (br != 64000 && br != 128000 && br != 192000 && br != 256000) br = 128000;

            int ch = o.optInt("channels", 1);
            if (ch != 1 && ch != 2) ch = 1;

            String src = o.optString("source", "mic");
            if (!"mic".equals(src) && !"voice".equals(src) && !"camcorder".equals(src) && !"unprocessed".equals(src)) {
                src = "mic";
            }

            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(PREF_FORMAT, fmt)
                    .putInt(PREF_SAMPLE_RATE, sr)
                    .putInt(PREF_BITRATE, br)
                    .putInt(PREF_CHANNELS, ch)
                    .putString(PREF_SOURCE, src)
                    .putBoolean(PREF_KEEP_SCREEN, o.optBoolean("keepScreenOn", true))
                    .putBoolean(PREF_AUTO_EXPORT, o.optBoolean("autoExport", false))
                    .apply();
        } catch (Exception ignored) {}
    }

    static synchronized List<JSONObject> loadAll(Context context) {
        File dir = getRecordingsDir(context);
        JSONArray raw = readIndexArray(context);
        Map<String, JSONObject> byFile = new HashMap<>();

        for (int i = 0; i < raw.length(); i++) {
            JSONObject obj = raw.optJSONObject(i);
            if (obj == null) continue;
            String fn = obj.optString("fileName", "");
            if (fn.isEmpty()) continue;
            File f = new File(dir, fn);
            if (f.exists() && f.isFile() && f.length() > 0) {
                try {
                    obj.put("sizeBytes", f.length());
                    if (obj.optLong("durationMs", 0L) <= 0L) {
                        obj.put("durationMs", probeDurationMs(f));
                    }
                } catch (Exception ignored) {}
                byFile.put(fn, obj);
            }
        }

        File[] files = dir.listFiles();
        boolean dirty = false;
        if (files != null) {
            for (File f : files) {
                if (!f.isFile() || f.length() == 0) continue;
                String name = f.getName();
                if (!byFile.containsKey(name)) {
                    JSONObject item = buildDiscoveredItem(f);
                    byFile.put(name, item);
                    dirty = true;
                }
            }
        }

        List<JSONObject> list = new ArrayList<>(byFile.values());
        Collections.sort(list, new Comparator<JSONObject>() {
            @Override
            public int compare(JSONObject a, JSONObject b) {
                long ta = a.optLong("createdAt", 0L);
                long tb = b.optLong("createdAt", 0L);
                return Long.compare(tb, ta);
            }
        });

        if (dirty || list.size() != raw.length()) {
            writeIndexList(context, list);
        }
        return list;
    }

    static synchronized JSONObject findById(Context context, String id) {
        if (id == null || id.isEmpty()) return null;
        List<JSONObject> list = loadAll(context);
        for (JSONObject o : list) {
            if (id.equals(o.optString("id"))) return o;
        }
        return null;
    }

    static synchronized File getFileForId(Context context, String id) {
        JSONObject item = findById(context, id);
        if (item == null) return null;
        String fn = item.optString("fileName", "");
        if (fn.isEmpty()) return null;
        File f = new File(getRecordingsDir(context), fn);
        return f.exists() ? f : null;
    }

    static synchronized JSONObject addRecording(
            Context context,
            File file,
            String customTitle,
            String format,
            int sampleRate,
            int bitrate,
            int channels,
            long durationMs,
            JSONArray bookmarks,
            JSONArray peaks
    ) {
        List<JSONObject> list = loadAll(context);
        long now = System.currentTimeMillis();
        String title = customTitle == null ? "" : customTitle.trim();
        if (title.isEmpty()) {
            title = "Recording " + new SimpleDateFormat("MMM dd, HH:mm", Locale.US).format(new Date(now));
        }
        if (durationMs <= 0L) {
            durationMs = probeDurationMs(file);
        }
        JSONObject item = new JSONObject();
        try {
            item.put("id", "rec_" + now + "_" + (int) (Math.random() * 9000 + 1000));
            item.put("title", title);
            item.put("fileName", file.getName());
            item.put("format", format == null ? detectExt(file.getName()) : format.toLowerCase(Locale.US));
            item.put("sampleRate", sampleRate);
            item.put("bitrate", bitrate);
            item.put("channels", channels);
            item.put("durationMs", Math.max(0L, durationMs));
            item.put("sizeBytes", file.length());
            item.put("createdAt", now);
            item.put("starred", false);
            item.put("bookmarks", bookmarks != null ? bookmarks : new JSONArray());
            item.put("peaks", peaks != null ? peaks : defaultPeaks());
        } catch (Exception ignored) {}
        list.add(0, item);
        writeIndexList(context, list);
        return item;
    }

    static synchronized boolean renameRecording(Context context, String id, String newTitle) {
        if (id == null || newTitle == null) return false;
        String clean = newTitle.trim();
        if (clean.isEmpty()) return false;
        List<JSONObject> list = loadAll(context);
        for (JSONObject o : list) {
            if (id.equals(o.optString("id"))) {
                try {
                    o.put("title", clean);
                    writeIndexList(context, list);
                    return true;
                } catch (Exception ignored) {}
            }
        }
        return false;
    }

    static synchronized boolean toggleStar(Context context, String id) {
        if (id == null) return false;
        List<JSONObject> list = loadAll(context);
        for (JSONObject o : list) {
            if (id.equals(o.optString("id"))) {
                try {
                    boolean next = !o.optBoolean("starred", false);
                    o.put("starred", next);
                    writeIndexList(context, list);
                    return next;
                } catch (Exception ignored) {}
            }
        }
        return false;
    }

    static synchronized JSONObject addBookmark(Context context, String id, long timeMs, String label) {
        if (id == null) return null;
        List<JSONObject> list = loadAll(context);
        for (JSONObject o : list) {
            if (id.equals(o.optString("id"))) {
                try {
                    JSONArray marks = o.optJSONArray("bookmarks");
                    if (marks == null) marks = new JSONArray();
                    JSONObject m = new JSONObject();
                    m.put("id", "bm_" + System.currentTimeMillis() + "_" + marks.length());
                    m.put("timeMs", Math.max(0L, timeMs));
                    String cleanLabel = (label == null || label.trim().isEmpty())
                            ? ("Bookmark " + (marks.length() + 1))
                            : label.trim();
                    m.put("label", cleanLabel);
                    marks.put(m);
                    o.put("bookmarks", marks);
                    writeIndexList(context, list);
                    return o;
                } catch (Exception ignored) {}
            }
        }
        return null;
    }

    static synchronized JSONObject removeBookmark(Context context, String id, String bookmarkId) {
        if (id == null || bookmarkId == null) return null;
        List<JSONObject> list = loadAll(context);
        for (JSONObject o : list) {
            if (id.equals(o.optString("id"))) {
                try {
                    JSONArray marks = o.optJSONArray("bookmarks");
                    if (marks == null) return o;
                    JSONArray next = new JSONArray();
                    for (int i = 0; i < marks.length(); i++) {
                        JSONObject m = marks.optJSONObject(i);
                        if (m != null && !bookmarkId.equals(m.optString("id"))) {
                            next.put(m);
                        }
                    }
                    o.put("bookmarks", next);
                    writeIndexList(context, list);
                    return o;
                } catch (Exception ignored) {}
            }
        }
        return null;
    }

    static synchronized boolean deleteRecording(Context context, String id) {
        if (id == null) return false;
        List<JSONObject> list = loadAll(context);
        File dir = getRecordingsDir(context);
        boolean removed = false;
        for (int i = list.size() - 1; i >= 0; i--) {
            JSONObject o = list.get(i);
            if (id.equals(o.optString("id"))) {
                String fn = o.optString("fileName", "");
                if (!fn.isEmpty()) {
                    File f = new File(dir, fn);
                    if (f.exists()) f.delete();
                }
                list.remove(i);
                removed = true;
            }
        }
        if (removed) {
            writeIndexList(context, list);
        }
        return removed;
    }

    static synchronized JSONObject importFromUri(Context context, Uri uri) {
        if (uri == null) return null;
        String displayName = queryDisplayName(context, uri);
        String ext = detectExt(displayName);
        if (ext.isEmpty()) ext = "m4a";
        long now = System.currentTimeMillis();
        String safeFileName = "IMP_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date(now))
                + "_" + (int) (Math.random() * 900 + 100) + "." + ext;
        File outFile = new File(getRecordingsDir(context), safeFileName);
        try {
            InputStream is = context.getContentResolver().openInputStream(uri);
            if (is == null) return null;
            try {
                OutputStream os = new FileOutputStream(outFile);
                try {
                    byte[] buf = new byte[16384];
                    int r;
                    while ((r = is.read(buf)) != -1) {
                        os.write(buf, 0, r);
                    }
                    os.flush();
                } finally {
                    os.close();
                }
            } finally {
                is.close();
            }
            if (!outFile.exists() || outFile.length() == 0) {
                outFile.delete();
                return null;
            }
            String title = stripExt(displayName);
            if (title.isEmpty()) title = "Imported Clip";
            long dur = probeDurationMs(outFile);
            return addRecording(context, outFile, title, ext, 44100, 128000, 1, dur, new JSONArray(), defaultPeaks());
        } catch (Exception e) {
            if (outFile.exists()) outFile.delete();
            return null;
        }
    }

    static String exportToDeviceStorage(Context context, String id) {
        JSONObject item = findById(context, id);
        if (item == null) return "NOT_FOUND";
        File src = new File(getRecordingsDir(context), item.optString("fileName", ""));
        if (!src.exists()) return "NOT_FOUND";

        String title = sanitizeFilePart(item.optString("title", "Recording"));
        String ext = detectExt(src.getName());
        if (ext.isEmpty()) ext = "m4a";
        String exportName = title + "." + ext;
        String mime = mimeForExt(ext);

        if (Build.VERSION.SDK_INT >= 29) {
            try {
                ContentResolver resolver = context.getContentResolver();
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Audio.Media.DISPLAY_NAME, exportName);
                cv.put(MediaStore.Audio.Media.MIME_TYPE, mime);
                cv.put(MediaStore.Audio.Media.TITLE, item.optString("title", title));
                String relDir = Build.VERSION.SDK_INT >= 31
                        ? "Recordings/Voice Recorder"
                        : (Environment.DIRECTORY_MUSIC + "/Voice Recorder");
                cv.put(MediaStore.MediaColumns.RELATIVE_PATH, relDir);
                cv.put(MediaStore.MediaColumns.IS_PENDING, 1);

                Uri dest = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cv);
                if (dest == null) return "ERROR";
                try {
                    OutputStream os = resolver.openOutputStream(dest);
                    if (os == null) return "ERROR";
                    try {
                        copyFileToStream(src, os);
                    } finally {
                        os.close();
                    }
                    cv.clear();
                    cv.put(MediaStore.MediaColumns.IS_PENDING, 0);
                    resolver.update(dest, cv, null, null);
                    return "OK:" + relDir + "/" + exportName;
                } catch (Exception e) {
                    try { resolver.delete(dest, null, null); } catch (Exception ignored) {}
                    return "ERROR";
                }
            } catch (Exception e) {
                return "ERROR";
            }
        } else {
            if (Build.VERSION.SDK_INT >= 23 && context.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                return "NEEDS_PERMISSION";
            }
            try {
                File pubDir = new File(
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
                        "Voice Recorder");
                if (!pubDir.exists()) pubDir.mkdirs();
                File dst = new File(pubDir, exportName);
                if (dst.exists()) {
                    dst = new File(pubDir, title + "_" + (System.currentTimeMillis() % 10000) + "." + ext);
                }
                OutputStream os = new FileOutputStream(dst);
                try {
                    copyFileToStream(src, os);
                } finally {
                    os.close();
                }
                MediaScannerConnection.scanFile(context, new String[]{dst.getAbsolutePath()}, new String[]{mime}, null);
                return "OK:Music/Voice Recorder/" + dst.getName();
            } catch (Exception e) {
                return "ERROR";
            }
        }
    }

    static void copyFileToStream(File src, OutputStream os) throws Exception {
        InputStream is = new FileInputStream(src);
        try {
            byte[] buf = new byte[16384];
            int r;
            while ((r = is.read(buf)) != -1) {
                os.write(buf, 0, r);
            }
            os.flush();
        } finally {
            is.close();
        }
    }

    static long getAvailableStorageBytes(Context context) {
        try {
            File dir = getRecordingsDir(context);
            StatFs stat = new StatFs(dir.getAbsolutePath());
            return stat.getAvailableBytes();
        } catch (Exception e) {
            return 0L;
        }
    }

    static long probeDurationMs(File file) {
        if (file == null || !file.exists()) return 0L;
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        try {
            mmr.setDataSource(file.getAbsolutePath());
            String dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            return dur != null ? Math.max(0L, Long.parseLong(dur)) : 0L;
        } catch (Exception e) {
            return 0L;
        } finally {
            try { mmr.release(); } catch (Exception ignored) {}
        }
    }

    private static JSONObject buildDiscoveredItem(File f) {
        String name = f.getName();
        String ext = detectExt(name);
        if (ext.isEmpty()) ext = "m4a";
        JSONObject item = new JSONObject();
        try {
            long ts = f.lastModified() > 0 ? f.lastModified() : System.currentTimeMillis();
            item.put("id", "rec_" + ts + "_" + Math.abs(name.hashCode() % 10000));
            item.put("title", stripExt(name));
            item.put("fileName", name);
            item.put("format", ext);
            item.put("sampleRate", 44100);
            item.put("bitrate", 128000);
            item.put("channels", 1);
            item.put("durationMs", probeDurationMs(f));
            item.put("sizeBytes", f.length());
            item.put("createdAt", ts);
            item.put("starred", false);
            item.put("bookmarks", new JSONArray());
            item.put("peaks", defaultPeaks());
        } catch (Exception ignored) {}
        return item;
    }

    private static JSONArray defaultPeaks() {
        JSONArray arr = new JSONArray();
        int[] pattern = {24, 42, 65, 50, 78, 88, 60, 46, 72, 92, 64, 38, 55, 76, 84, 52};
        for (int i = 0; i < 48; i++) {
            arr.put(pattern[i % pattern.length]);
        }
        return arr;
    }

    private static String queryDisplayName(Context context, Uri uri) {
        String name = "";
        Cursor c = null;
        try {
            c = context.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (c != null && c.moveToFirst()) {
                name = c.getString(0);
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        if (name == null || name.trim().isEmpty()) {
            String last = uri.getLastPathSegment();
            name = last != null ? new File(last).getName() : "imported_audio.m4a";
        }
        return name;
    }

    static String detectExt(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return "";
        return name.substring(dot + 1).toLowerCase(Locale.US);
    }

    private static String stripExt(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static String sanitizeFilePart(String raw) {
        String s = raw == null ? "Recording" : raw.replaceAll("[^a-zA-Z0-9._ -]", "_").trim();
        return s.isEmpty() ? "Recording" : s;
    }

    static String mimeForExt(String ext) {
        if ("wav".equals(ext)) return "audio/wav";
        if ("3gp".equals(ext)) return "audio/3gpp";
        if ("mp3".equals(ext)) return "audio/mpeg";
        if ("ogg".equals(ext)) return "audio/ogg";
        return "audio/mp4";
    }

    private static JSONArray readIndexArray(Context context) {
        File f = new File(context.getFilesDir(), INDEX_FILE);
        if (!f.exists()) return new JSONArray();
        try {
            FileInputStream fis = new FileInputStream(f);
            try {
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int r;
                while ((r = fis.read(buf)) != -1) {
                    baos.write(buf, 0, r);
                }
                return new JSONArray(new String(baos.toByteArray(), StandardCharsets.UTF_8));
            } finally {
                fis.close();
            }
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    private static void writeIndexList(Context context, List<JSONObject> list) {
        JSONArray arr = new JSONArray();
        for (JSONObject o : list) {
            arr.put(o);
        }
        File f = new File(context.getFilesDir(), INDEX_FILE);
        File tmp = new File(context.getFilesDir(), INDEX_FILE + ".tmp");
        try {
            FileOutputStream fos = new FileOutputStream(tmp);
            try {
                fos.write(arr.toString().getBytes(StandardCharsets.UTF_8));
                fos.flush();
            } finally {
                fos.close();
            }
            if (f.exists()) f.delete();
            tmp.renameTo(f);
        } catch (Exception ignored) {
            if (tmp.exists()) tmp.delete();
        }
    }
}
