// SPDX-FileCopyrightText:  2026-2026 The DOSBox Staging Team
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.documentfile.provider.DocumentFile;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

// Keeps the Config folder in the user's DOSBox folder in step with DOSBox's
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

    private static final int COPY_BUFFER_SIZE = 64 * 1024;

    private ConfigSync() {}

    public static File privateConfigDir(Context context) {
        return new File(context.getFilesDir(), PRIVATE_CONFIG_DIR);
    }

    // Syncs with the Config folder of the user's DOSBox folder, if there is one
    public static void sync(Context context) {
        sync(context, DosboxFolder.getConfigDir(context));
    }

    public static synchronized void sync(Context context, DocumentFile configDir) {
        if (configDir == null || !configDir.isDirectory()) {
            return;
        }
        final File privateDir = privateConfigDir(context);
        if (!privateDir.isDirectory() && !privateDir.mkdirs()) {
            Log.e(TAG, "Cannot create " + privateDir);
            return;
        }
        final SharedPreferences state = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        final SharedPreferences.Editor editor = state.edit();

        // The saved times belong to one Config folder; in another one, files
        // that are missing were never there rather than deleted
        final String folder = configDir.getUri().toString();
        final String lastFolder = state.getString(KEY_FOLDER, null);
        // Times saved before the folder was recorded belong to this one
        final boolean isSameFolder = lastFolder == null || folder.equals(lastFolder);
        if (!isSameFolder) {
            editor.clear();
        }
        editor.putString(KEY_FOLDER, folder);
        final ContentResolver resolver = context.getContentResolver();

        final Map<String, DocumentFile> userFiles = new HashMap<>();
        collect(configDir, "", userFiles);
        final Map<String, File> privateFiles = new HashMap<>();
        collect(privateDir, "", privateFiles);

        final Set<String> paths = new HashSet<>(userFiles.keySet());
        paths.addAll(privateFiles.keySet());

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
                    // DOSBox creates its config and mapper files again with
                    // the defaults the next time it starts
                    if (privateFile.delete()) {
                        editor.remove(path);
                    }
                } else if (userFile != null && (privateFile == null || userChanged)) {
                    final File target = new File(privateDir, path);
                    copy(resolver.openInputStream(userFile.getUri()), target);
                    editor.putString(path, new SyncTimes(userFile.lastModified(),
                                                         target.lastModified()).toString());
                } else if (privateFile != null && (userFile == null || privateChanged)) {
                    final DocumentFile target = (userFile != null) ? userFile
                                                                   : createFile(configDir, path);
                    if (target == null) {
                        continue;
                    }
                    copy(new FileInputStream(privateFile),
                         resolver.openOutputStream(target.getUri(), "wt"));
                    editor.putString(path, new SyncTimes(target.lastModified(),
                                                         privateFile.lastModified()).toString());
                }
            } catch (IOException e) {
                Log.e(TAG, "Cannot sync config file " + path, e);
            }
        }
        editor.apply();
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

        final long userFileMs;
        final long privateFileMs;

        SyncTimes(long userFileMs, long privateFileMs) {
            this.userFileMs = userFileMs;
            this.privateFileMs = privateFileMs;
        }

        // Files that were never synced have the times 0
        static SyncTimes parse(String saved) {
            if (saved == null) {
                return new SyncTimes(0, 0);
            }
            final String[] parts = saved.split(SEPARATOR);
            return new SyncTimes(Long.parseLong(parts[0]), Long.parseLong(parts[1]));
        }

        @Override
        public String toString() {
            return userFileMs + SEPARATOR + privateFileMs;
        }
    }

    private static void collect(DocumentFile dir, String prefix, Map<String, DocumentFile> files) {
        for (DocumentFile file : dir.listFiles()) {
            final String path = prefix + file.getName();
            if (file.isDirectory()) {
                collect(file, path + "/", files);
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

    private static DocumentFile createFile(DocumentFile root, String path) {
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

    private static void copy(InputStream in, File target) throws IOException {
        final File parent = target.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("Cannot create " + parent);
        }
        copy(in, new FileOutputStream(target));
    }

    static void copy(InputStream in, OutputStream out) throws IOException {
        if (in == null || out == null) {
            throw new IOException("Cannot open the file");
        }
        try (InputStream input = in; OutputStream output = out) {
            final byte[] buffer = new byte[COPY_BUFFER_SIZE];
            int count;
            while ((count = input.read(buffer)) > 0) {
                output.write(buffer, 0, count);
            }
        }
    }
}
