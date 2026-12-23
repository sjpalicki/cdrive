// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.util.Log;

import androidx.documentfile.provider.DocumentFile;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

// Keeps the Config folder in the user's CDrive folder in step with DOSBox's
// private config directory, which DOSBox reads with normal file paths.
//
// A file is copied in the direction it changed since the last sync; if it
// changed on both sides, the user's folder wins.
public final class ConfigSync {
    private static final String TAG = LogTags.DOSBOX;
    private static final String PREFS = "config_sync";

    // The Config folder the saved times belong to; not a valid file path
    private static final String KEY_FOLDER = ":folder";

    // DOSBox uses $XDG_CONFIG_HOME/dosbox, see src/platform/android/android.cpp
    private static final String PRIVATE_CONFIG_DIR = "config/dosbox";

    private static final String[] CHILD_COLUMNS = {
        Document.COLUMN_DOCUMENT_ID,
        Document.COLUMN_DISPLAY_NAME,
        Document.COLUMN_MIME_TYPE,
        Document.COLUMN_LAST_MODIFIED,
    };
    private static final int COL_DOCUMENT_ID = 0;
    private static final int COL_DISPLAY_NAME = 1;
    private static final int COL_MIME_TYPE = 2;
    private static final int COL_LAST_MODIFIED = 3;

    private static final String[] MODIFIED_COLUMNS = {Document.COLUMN_LAST_MODIFIED};
    private static final int COL_SINGLE_LAST_MODIFIED = 0;

    private ConfigSync() {}

    public static File privateConfigDir(Context context) {
        return new File(context.getFilesDir(), PRIVATE_CONFIG_DIR);
    }

    // Syncs with the Config folder of the user's CDrive folder, if there is one
    public static void sync(Context context) {
        final Uri treeUri = DosboxFolder.get(context);
        if (treeUri != null) {
            final Uri configUri = DosboxFolder.getConfigUri(context);
            if (configUri != null) {
                syncTree(context, treeUri, DocumentsContract.getDocumentId(configUri), configUri);
                return;
            }
        }
        sync(context, DosboxFolder.getConfigDir(context));
    }

    public static synchronized void sync(Context context, DocumentFile configDir) {
        if (configDir == null || !configDir.isDirectory()) {
            return;
        }
        final Uri configUri = configDir.getUri();
        final Uri treeUri = DosboxFolder.get(context);
        if (treeUri != null && DocumentsContract.isDocumentUri(context, configUri)) {
            syncTree(context, treeUri, DocumentsContract.getDocumentId(configUri), configUri);
            return;
        }
        syncLegacyDocumentFile(context, configDir);
    }

    private static final class SafFile {
        final Uri uri;
        final long lastModifiedMs;

        SafFile(Uri uri, long lastModifiedMs) {
            this.uri = uri;
            this.lastModifiedMs = lastModifiedMs;
        }
    }

    private static synchronized void syncTree(Context context, Uri treeUri,
                                              String configDocId, Uri configUri) {
        final ContentResolver resolver = context.getContentResolver();
        if (!isDirectory(resolver, configUri)) {
            return;
        }
        final File privateDir = privateConfigDir(context);
        if (!privateDir.isDirectory() && !privateDir.mkdirs()) {
            Log.e(TAG, "Cannot create " + privateDir);
            return;
        }
        final SharedPreferences state = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        final SharedPreferences.Editor editor = state.edit();

        final String folder = configUri.toString();
        final String lastFolder = state.getString(KEY_FOLDER, null);
        final boolean isSameFolder = lastFolder == null || folder.equals(lastFolder);
        if (!isSameFolder) {
            // Switching CDrive folders must not leak old configs/ROMs into the new folder
            IoUtils.clearDirectory(privateDir);
            editor.clear();
        }
        editor.putString(KEY_FOLDER, folder);

        final Map<String, SafFile> userFiles = new HashMap<>();
        final Map<String, String> userDirs = new HashMap<>();
        userDirs.put("", configDocId);
        collectTree(resolver, treeUri, configDocId, "", userFiles, userDirs);

        final Map<String, File> privateFiles = new HashMap<>();
        collect(privateDir, "", privateFiles);

        final Set<String> paths = new HashSet<>(userFiles.keySet());
        paths.addAll(privateFiles.keySet());

        if (isSameFolder) {
            pruneStaleSyncKeys(state, editor, paths);
        }

        for (String path : paths) {
            final SafFile userFile = userFiles.get(path);
            final File privateFile = privateFiles.get(path);

            final String saved = isSameFolder ? state.getString(path, null) : null;
            final SyncTimes last = SyncTimes.parse(saved);
            final boolean userChanged = userFile != null
                    && userFile.lastModifiedMs != last.userFileMs;
            final boolean privateChanged = privateFile != null
                    && privateFile.lastModified() != last.privateFileMs;
            try {
                if (wasDeletedByUser(userFile != null, privateFile != null, saved != null)) {
                    // DOSBox creates its config and mapper files again with
                    // the defaults the next time it starts
                    if (privateFile.delete()) {
                        editor.remove(path);
                    }
                } else if (userFile != null && (privateFile == null || userChanged)) {
                    final File target = new File(privateDir, path);
                    IoUtils.copyToFileAtomically(
                            () -> resolver.openInputStream(userFile.uri), target);
                    editor.putString(path, new SyncTimes(userFile.lastModifiedMs,
                                                         target.lastModified()).toString());
                } else if (privateFile != null && (userFile == null || privateChanged)) {
                    final Uri targetUri = (userFile != null)
                            ? userFile.uri
                            : createTreeFile(resolver, treeUri, userDirs, path);
                    if (targetUri == null) {
                        continue;
                    }
                    IoUtils.copyStream(
                            () -> new FileInputStream(privateFile),
                            () -> resolver.openOutputStream(targetUri, "wt"));
                    final long userModified = queryLastModified(resolver, targetUri);
                    editor.putString(path, new SyncTimes(userModified,
                                                         privateFile.lastModified()).toString());
                }
            } catch (IOException e) {
                Log.e(TAG, "Cannot sync config file " + path, e);
            }
        }
        editor.apply();
    }

    // Fallback path when sync(Context, DocumentFile) is called with a non-tree DocumentFile
    private static void syncLegacyDocumentFile(Context context, DocumentFile configDir) {
        final File privateDir = privateConfigDir(context);
        if (!privateDir.isDirectory() && !privateDir.mkdirs()) {
            Log.e(TAG, "Cannot create " + privateDir);
            return;
        }
        final SharedPreferences state = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        final SharedPreferences.Editor editor = state.edit();

        final String folder = configDir.getUri().toString();
        final String lastFolder = state.getString(KEY_FOLDER, null);
        final boolean isSameFolder = lastFolder == null || folder.equals(lastFolder);
        if (!isSameFolder) {
            IoUtils.clearDirectory(privateDir);
            editor.clear();
        }
        editor.putString(KEY_FOLDER, folder);
        final ContentResolver resolver = context.getContentResolver();

        final Map<String, DocumentFile> userFiles = new HashMap<>();
        collectLegacy(configDir, "", userFiles);
        final Map<String, File> privateFiles = new HashMap<>();
        collect(privateDir, "", privateFiles);

        final Set<String> paths = new HashSet<>(userFiles.keySet());
        paths.addAll(privateFiles.keySet());

        if (isSameFolder) {
            pruneStaleSyncKeys(state, editor, paths);
        }

        for (String path : paths) {
            final DocumentFile userFile = userFiles.get(path);
            final File privateFile = privateFiles.get(path);

            final String saved = isSameFolder ? state.getString(path, null) : null;
            final SyncTimes last = SyncTimes.parse(saved);
            final boolean userChanged = userFile != null
                    && userFile.lastModified() != last.userFileMs;
            final boolean privateChanged = privateFile != null
                    && privateFile.lastModified() != last.privateFileMs;
            try {
                if (wasDeletedByUser(userFile != null, privateFile != null, saved != null)) {
                    if (privateFile.delete()) {
                        editor.remove(path);
                    }
                } else if (userFile != null && (privateFile == null || userChanged)) {
                    final File target = new File(privateDir, path);
                    IoUtils.copyToFileAtomically(
                            () -> resolver.openInputStream(userFile.getUri()), target);
                    editor.putString(path, new SyncTimes(userFile.lastModified(),
                                                         target.lastModified()).toString());
                } else if (privateFile != null && (userFile == null || privateChanged)) {
                    final DocumentFile target = (userFile != null)
                            ? userFile
                            : createLegacyFile(configDir, path);
                    if (target == null) {
                        continue;
                    }
                    IoUtils.copyStream(
                            () -> new FileInputStream(privateFile),
                            () -> resolver.openOutputStream(target.getUri(), "wt"));
                    editor.putString(path, new SyncTimes(target.lastModified(),
                                                         privateFile.lastModified()).toString());
                }
            } catch (IOException e) {
                Log.e(TAG, "Cannot sync config file " + path, e);
            }
        }
        editor.apply();
    }

    // Removes saved timestamps for files that no longer exist on either side so a
    // recreated private file isn't mistakenly treated as deleted by the user.
    static void pruneStaleSyncKeys(SharedPreferences state, SharedPreferences.Editor editor,
                                   Set<String> activePaths) {
        for (String key : state.getAll().keySet()) {
            if (!KEY_FOLDER.equals(key) && !activePaths.contains(key)) {
                editor.remove(key);
            }
        }
    }

    // A file that was synced before and is gone from the user's folder was
    // deleted there, so its private copy goes too instead of coming back
    static boolean wasDeletedByUser(boolean hasUserFile, boolean hasPrivateFile,
                                    boolean wasSynced) {
        return !hasUserFile && hasPrivateFile && wasSynced;
    }

    // The modification times of a file on both sides at the last sync, saved
    // as "<user file time>:<private file time>"
    static final class SyncTimes {
        private static final String SEPARATOR = ":";
        private static final int EXPECTED_PARTS = 2;

        final long userFileMs;
        final long privateFileMs;

        SyncTimes(long userFileMs, long privateFileMs) {
            this.userFileMs = userFileMs;
            this.privateFileMs = privateFileMs;
        }

        // Files that were never synced (or have malformed saved values) get 0 timestamps
        static SyncTimes parse(String saved) {
            if (saved == null) {
                return new SyncTimes(0, 0);
            }
            final String[] parts = saved.split(SEPARATOR, -1);
            if (parts.length != EXPECTED_PARTS) {
                return new SyncTimes(0, 0);
            }
            try {
                return new SyncTimes(Long.parseLong(parts[0]), Long.parseLong(parts[1]));
            } catch (NumberFormatException e) {
                return new SyncTimes(0, 0);
            }
        }

        @Override
        public String toString() {
            return userFileMs + SEPARATOR + privateFileMs;
        }
    }

    private static boolean isDirectory(ContentResolver resolver, Uri documentUri) {
        final String[] columns = {Document.COLUMN_MIME_TYPE};
        try (Cursor cursor = resolver.query(documentUri, columns, null, null, null)) {
            return cursor != null && cursor.moveToFirst()
                    && Document.MIME_TYPE_DIR.equals(cursor.getString(0));
        } catch (Exception e) {
            return false;
        }
    }

    private static long queryLastModified(ContentResolver resolver, Uri documentUri) {
        try (Cursor cursor = resolver.query(documentUri, MODIFIED_COLUMNS, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                return cursor.getLong(COL_SINGLE_LAST_MODIFIED);
            }
        } catch (Exception e) {
            Log.w(TAG, "Cannot read modification time for " + documentUri, e);
        }
        return 0;
    }

    // Single bulk query per directory instead of N+1 DocumentFile IPCs
    private static void collectTree(ContentResolver resolver, Uri treeUri, String dirDocId,
                                    String prefix, Map<String, SafFile> files,
                                    Map<String, String> dirs) {
        final Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
                treeUri, dirDocId);
        try (Cursor cursor = resolver.query(childrenUri, CHILD_COLUMNS, null, null, null)) {
            if (cursor == null) {
                return;
            }
            while (cursor.moveToNext()) {
                final String docId = cursor.getString(COL_DOCUMENT_ID);
                final String name = cursor.getString(COL_DISPLAY_NAME);
                if (docId == null || name == null || name.isEmpty()) {
                    continue;
                }
                final String mimeType = cursor.getString(COL_MIME_TYPE);
                final long lastModified = cursor.getLong(COL_LAST_MODIFIED);
                final String path = prefix + name;
                if (Document.MIME_TYPE_DIR.equals(mimeType)) {
                    dirs.put(path, docId);
                    collectTree(resolver, treeUri, docId, path + "/", files, dirs);
                } else {
                    final Uri uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
                    files.put(path, new SafFile(uri, lastModified));
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Cannot list config directory " + dirDocId, e);
        }
    }

    private static Uri createTreeFile(ContentResolver resolver, Uri treeUri,
                                      Map<String, String> dirs, String path) {
        final String[] parts = path.split("/");
        String dirPath = "";
        String parentDocId = dirs.get("");
        if (parentDocId == null) {
            return null;
        }
        for (int i = 0; i < parts.length - 1; ++i) {
            final String nextPath = dirPath.isEmpty() ? parts[i] : dirPath + "/" + parts[i];
            String childDocId = dirs.get(nextPath);
            if (childDocId == null) {
                try {
                    final Uri parentUri = DocumentsContract.buildDocumentUriUsingTree(
                            treeUri, parentDocId);
                    final Uri created = DocumentsContract.createDocument(
                            resolver, parentUri, Document.MIME_TYPE_DIR, parts[i]);
                    if (created == null) {
                        return null;
                    }
                    childDocId = DocumentsContract.getDocumentId(created);
                    dirs.put(nextPath, childDocId);
                } catch (Exception e) {
                    Log.w(TAG, "Cannot create config subfolder " + nextPath, e);
                    return null;
                }
            }
            parentDocId = childDocId;
            dirPath = nextPath;
        }
        try {
            final Uri parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId);
            return DocumentsContract.createDocument(
                    resolver, parentUri, StorageNames.BINARY_MIME_TYPE, parts[parts.length - 1]);
        } catch (Exception e) {
            Log.w(TAG, "Cannot create config file " + path, e);
            return null;
        }
    }

    private static void collectLegacy(DocumentFile dir, String prefix,
                                      Map<String, DocumentFile> files) {
        for (DocumentFile file : dir.listFiles()) {
            final String name = file.getName();
            if (name == null || name.isEmpty()) {
                continue;
            }
            final String path = prefix + name;
            if (file.isDirectory()) {
                collectLegacy(file, path + "/", files);
            } else {
                files.put(path, file);
            }
        }
    }

    private static void collect(File dir, String prefix, Map<String, File> files) {
        final File[] children = dir.listFiles();
        if (children == null) {
            return;
        }
        for (File file : children) {
            final String path = prefix + file.getName();
            if (file.isDirectory()) {
                collect(file, path + "/", files);
            } else {
                files.put(path, file);
            }
        }
    }

    private static DocumentFile createLegacyFile(DocumentFile root, String path) {
        DocumentFile dir = root;
        final String[] parts = path.split("/");
        for (int i = 0; i < parts.length - 1; ++i) {
            DocumentFile child = dir.findFile(parts[i]);
            if (child == null) {
                child = dir.createDirectory(parts[i]);
            }
            if (child == null) {
                return null;
            }
            dir = child;
        }
        return dir.createFile(StorageNames.BINARY_MIME_TYPE, parts[parts.length - 1]);
    }

    static void copy(InputStream in, OutputStream out) throws IOException {
        IoUtils.copy(in, out);
    }
}
