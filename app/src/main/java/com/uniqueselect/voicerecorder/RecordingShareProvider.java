package com.uniqueselect.voicerecorder;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.Locale;

public class RecordingShareProvider extends ContentProvider {
    public static final String AUTHORITY = "com.uniqueselect.voicerecorder.provider";

    @Override
    public boolean onCreate() {
        return true;
    }

    public static Uri getUriForFile(String fileName) {
        String safe = new File(fileName == null ? "" : fileName).getName();
        return new Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath(safe)
                .build();
    }

    private File resolveSafeFile(Uri uri) throws FileNotFoundException {
        if (getContext() == null || uri == null) {
            throw new FileNotFoundException("Invalid context or URI");
        }
        String last = uri.getLastPathSegment();
        if (last == null || last.trim().isEmpty()) {
            throw new FileNotFoundException("Missing file name");
        }
        String safeName = new File(last).getName();
        File dir = RecorderStore.getRecordingsDir(getContext());
        File target = new File(dir, safeName);
        if (!target.exists() || !target.isFile()) {
            throw new FileNotFoundException("Recording not found: " + safeName);
        }
        return target;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        File file;
        try {
            file = resolveSafeFile(uri);
        } catch (FileNotFoundException e) {
            return null;
        }
        String[] cols = projection != null && projection.length > 0
                ? projection
                : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor cursor = new MatrixCursor(cols, 1);
        Object[] row = new Object[cols.length];
        for (int i = 0; i < cols.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) {
                row[i] = file.getName();
            } else if (OpenableColumns.SIZE.equals(cols[i])) {
                row[i] = file.length();
            } else {
                row[i] = null;
            }
        }
        cursor.addRow(row);
        return cursor;
    }

    @Override
    public String getType(Uri uri) {
        String name = uri != null && uri.getLastPathSegment() != null
                ? uri.getLastPathSegment().toLowerCase(Locale.US)
                : "";
        if (name.endsWith(".wav")) return "audio/wav";
        if (name.endsWith(".3gp")) return "audio/3gpp";
        if (name.endsWith(".mp3")) return "audio/mpeg";
        if (name.endsWith(".ogg")) return "audio/ogg";
        if (name.endsWith(".m4a") || name.endsWith(".aac")) return "audio/mp4";
        return "audio/*";
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File file = resolveSafeFile(uri);
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("Read-only provider");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only provider");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only provider");
    }
}
