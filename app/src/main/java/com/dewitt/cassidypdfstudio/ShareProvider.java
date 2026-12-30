package com.dewitt.cassidypdfstudio;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * Minimal share provider: serves generated files that live in
 * cacheDir/shared to the share sheet, per-URI grant only.
 * Not exported. Path traversal is rejected by canonical-path check.
 */
public class ShareProvider extends ContentProvider {

    static Uri uriFor(File file) {
        return Uri.parse("content://com.dewitt.cassidypdfstudio.files/"
                + Uri.encode(file.getName()));
    }

    private File resolve(Uri uri) throws FileNotFoundException {
        try {
            File dir = new File(getContext().getCacheDir(), "shared");
            String name = Uri.decode(uri.getLastPathSegment());
            if (name == null || name.contains("/") || name.contains("\\")
                    || name.contains("..")) {
                throw new FileNotFoundException("bad name");
            }
            File f = new File(dir, name);
            if (!f.getCanonicalPath().startsWith(
                    dir.getCanonicalPath() + File.separator)) {
                throw new FileNotFoundException("outside shared dir");
            }
            return f;
        } catch (FileNotFoundException e) {
            throw e;
        } catch (Throwable t) {
            throw new FileNotFoundException(String.valueOf(t));
        }
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode)
            throws FileNotFoundException {
        File f = resolve(uri);
        if (!f.isFile()) throw new FileNotFoundException(f.getName());
        return ParcelFileDescriptor.open(f,
                ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        MatrixCursor c = new MatrixCursor(new String[]{
                OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
        try {
            File f = resolve(uri);
            c.addRow(new Object[]{f.getName(), f.length()});
        } catch (Throwable ignored) {
        }
        return c;
    }

    @Override
    public String getType(Uri uri) {
        String n = uri.getLastPathSegment();
        if (n != null && n.toLowerCase().endsWith(".pdf")) {
            return "application/pdf";
        }
        if (n != null && n.toLowerCase().endsWith(".png")) return "image/png";
        if (n != null && (n.toLowerCase().endsWith(".jpg")
                || n.toLowerCase().endsWith(".jpeg"))) return "image/jpeg";
        return "application/octet-stream";
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection,
                      String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }
}
