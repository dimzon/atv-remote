/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.File;
import java.io.FileNotFoundException;
import java.util.List;
import java.util.Locale;

/**
 * Framework-only read-only provider for exported .pstr remotes.
 * Replaces androidx FileProvider (project forbids AndroidX runtime libs).
 * Files live in cacheDir/ir_share/<token>.pstr and are exposed only via
 * temporary URI permission grants from ACTION_SEND.
 */
public final class IrShareProvider extends ContentProvider {
    public static final String MIME = "application/octet-stream";
    static final String DIR = "ir_share";
    private static final String PATH = "p";
    private static final int MAX_NAME_LEN = 80;

    static String authority(android.content.Context context) {
        return context.getPackageName() + ".irshare";
    }

    static File shareDir(android.content.Context context) {
        File dir = new File(context.getCacheDir(), DIR);
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir;
    }

    static Uri buildUri(android.content.Context context, String token, String displayName) {
        return new Uri.Builder()
                .scheme("content")
                .authority(authority(context))
                .appendPath(PATH)
                .appendPath(token)
                .appendQueryParameter("name", displayName)
                .build();
    }

    /**
     * Produces a safe display name ending with .pstr from a remote name.
     * Used both for the provider's DISPLAY_NAME and for the user-facing filename.
     */
    static String sanitizeDisplayName(String remoteName) {
        String base = remoteName == null ? "" : remoteName.trim();
        if (base.toLowerCase(Locale.US).endsWith(".pstr")) {
            base = base.substring(0, base.length() - 5);
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < base.length() && out.length() < MAX_NAME_LEN; i++) {
            char c = base.charAt(i);
            if (c < 0x20 || c == 0x7f || c == '/' || c == '\\' || c == ':'
                    || c == '*' || c == '?' || c == '"' || c == '<' || c == '>'
                    || c == '|') {
                out.append('_');
            } else {
                out.append(c);
            }
        }
        String clean = out.toString().trim();
        if (clean.isEmpty()) {
            clean = "remote";
        }
        return clean + ".pstr";
    }

    private static boolean isSafeToken(String token) {
        if (token == null || token.isEmpty() || token.length() > 64) {
            return false;
        }
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '_' || c == '-';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private File fileForUri(Uri uri) {
        if (uri == null) {
            return null;
        }
        List<String> segments = uri.getPathSegments();
        if (segments == null || segments.size() != 2 || !PATH.equals(segments.get(0))) {
            return null;
        }
        String token = segments.get(1);
        if (!isSafeToken(token)) {
            return null;
        }
        return new File(shareDir(getContext()), token + ".pstr");
    }

    private static String displayNameFor(Uri uri, File file) {
        String requested = uri.getQueryParameter("name");
        if (requested == null || requested.trim().isEmpty()) {
            return sanitizeDisplayName(file.getName());
        }
        return sanitizeDisplayName(requested);
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        File file = fileForUri(uri);
        String[] columns = projection != null ? projection
                : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor cursor = new MatrixCursor(columns, 1);
        if (file == null || !file.isFile()) {
            return cursor;
        }
        Object[] row = new Object[columns.length];
        String displayName = displayNameFor(uri, file);
        for (int i = 0; i < columns.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(columns[i])) {
                row[i] = displayName;
            } else if (OpenableColumns.SIZE.equals(columns[i])) {
                row[i] = file.length();
            }
        }
        cursor.addRow(row);
        return cursor;
    }

    @Override
    public String getType(Uri uri) {
        return MIME;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) {
            throw new FileNotFoundException("Unsupported mode: " + mode);
        }
        File file = fileForUri(uri);
        if (file == null || !file.isFile()) {
            throw new FileNotFoundException("No such export");
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("read-only");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("read-only");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("read-only");
    }
}
