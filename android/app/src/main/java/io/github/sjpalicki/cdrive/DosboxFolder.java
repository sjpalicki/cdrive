// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.util.Log;

import androidx.documentfile.provider.DocumentFile;

import java.util.HashSet;
import java.util.Set;

// The user's CDrive folder, picked once on first start. It holds:
//
//   Config/         the same files as DOSBox's config folder on Windows:
//                   dosbox-staging.conf, the mapper file, and the folders
//                   below (DOSBox writes its files on the first run)
//   Applications/   the default place for DOS games and programs
//   Captures/       screenshots and audio and video recordings
public final class DosboxFolder {
    private static final String TAG = LogTags.DOSBOX;

    public static final String CONFIG = "Config";
    public static final String APPLICATIONS = "Applications";
    public static final String CAPTURES = "Captures";

    private static final String[] CONFIG_SUBFOLDERS = {
        // Matches the folders DOSBox creates in its config folder on desktop
        "mt32-roms", "soundcanvas-roms", "soundfonts", "plugins", "shaders", "webserver",
    };

    private static final String PREFS = "dosbox_folder";
    private static final String KEY_URI = "tree_uri";

    private DosboxFolder() {}

    public static Uri get(Context context) {
        final String uri = prefs(context).getString(KEY_URI, null);
        return (uri != null) ? Uri.parse(uri) : null;
    }

    // Takes the folder the user picked and creates the subfolders
    public static boolean set(Context context, Uri treeUri) {
        keepAccess(context, treeUri);
        final DocumentFile root = DocumentFile.fromTreeUri(context, treeUri);
        if (root == null || !root.isDirectory()) {
            return false;
        }
        final DocumentFile config = findOrCreateDir(root, CONFIG);
        if (config == null
                || findOrCreateDir(root, APPLICATIONS) == null
                || findOrCreateDir(root, CAPTURES) == null) {
            return false;
        }
        for (String name : CONFIG_SUBFOLDERS) {
            findOrCreateDir(config, name);
        }
        prefs(context).edit().putString(KEY_URI, treeUri.toString()).apply();
        return true;
    }

    // Takes the folder the user picked, creates the subfolders and copies the
    // config files between it and DOSBox's private config folder. Slow, so
    // call it off the main thread.
    public static boolean setUp(Context context, Uri treeUri) {
        if (!set(context, treeUri)) {
            return false;
        }
        ConfigSync.sync(context);
        releaseUnusedPermissions(context);
        return true;
    }

    // Creates folders added in later versions of the app
    public static void ensureConfigSubfolders(Context context) {
        final DocumentFile root = getRoot(context);
        if (root != null) {
            findOrCreateDir(root, CAPTURES);
        }
        final DocumentFile config = getConfigDir(context);
        if (config == null) {
            return;
        }
        for (String name : CONFIG_SUBFOLDERS) {
            findOrCreateDir(config, name);
        }
    }

    public static DocumentFile getConfigDir(Context context) {
        final DocumentFile root = getRoot(context);
        return (root != null) ? root.findFile(CONFIG) : null;
    }

    // Direct document URI for Config/ without performing a SAF findFile() query
    public static Uri getConfigUri(Context context) {
        return getSubfolderUri(context, CONFIG);
    }

    // Where the folder picker starts when adding an application
    public static Uri getApplicationsUri(Context context) {
        return getSubfolderUri(context, APPLICATIONS);
    }

    private static Uri getSubfolderUri(Context context, String subfolder) {
        final Uri tree = get(context);
        if (tree == null) {
            return null;
        }
        final String id = StorageNames.childDocumentId(
                DocumentsContract.getTreeDocumentId(tree), subfolder);
        return DocumentsContract.buildDocumentUriUsingTree(tree, id);
    }

    private static DocumentFile getRoot(Context context) {
        final Uri tree = get(context);
        return (tree != null) ? DocumentFile.fromTreeUri(context, tree) : null;
    }

    static void keepAccess(Context context, Uri uri) {
        final int flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
        try {
            context.getContentResolver().takePersistableUriPermission(uri, flags);
        } catch (SecurityException e) {
            // Read-only or non-persistable providers may reject write or all persistable grants
            try {
                context.getContentResolver().takePersistableUriPermission(
                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (SecurityException fallbackError) {
                Log.w(TAG, "Cannot persist access to " + uri, fallbackError);
            }
        }
    }

    // Releases persisted SAF permissions that are no longer referenced by the root
    // folder or any saved game entry so the app doesn't exhaust Android's grant quota.
    static void releaseUnusedPermissions(Context context) {
        final Set<Uri> inUse = new HashSet<>();
        final Uri root = get(context);
        if (root != null) {
            inUse.add(root);
        }
        final GameLibrary library = new GameLibrary(context);
        for (GameEntry entry : library.getGames()) {
            if (entry.folderUri != null && !entry.folderUri.isEmpty()) {
                inUse.add(Uri.parse(entry.folderUri));
            }
            if (entry.iconUri != null && !entry.iconUri.isEmpty()) {
                inUse.add(Uri.parse(entry.iconUri));
            }
            if (entry.controllerProfileUri != null && !entry.controllerProfileUri.isEmpty()) {
                inUse.add(Uri.parse(entry.controllerProfileUri));
            }
            for (String config : entry.configUris) {
                if (config != null && !config.isEmpty()) {
                    inUse.add(Uri.parse(config));
                }
            }
        }
        final ContentResolver resolver = context.getContentResolver();
        for (UriPermission permission : resolver.getPersistedUriPermissions()) {
            final Uri uri = permission.getUri();
            if (inUse.contains(uri)) {
                continue;
            }
            int flags = 0;
            if (permission.isReadPermission()) {
                flags |= Intent.FLAG_GRANT_READ_URI_PERMISSION;
            }
            if (permission.isWritePermission()) {
                flags |= Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
            }
            if (flags == 0) {
                continue;
            }
            try {
                resolver.releasePersistableUriPermission(uri, flags);
            } catch (SecurityException e) {
                Log.w(TAG, "Cannot release permission for " + uri, e);
            }
        }
    }

    private static DocumentFile findOrCreateDir(DocumentFile parent, String name) {
        final DocumentFile existing = parent.findFile(name);
        if (existing != null) {
            return existing.isDirectory() ? existing : null;
        }
        return parent.createDirectory(name);
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
