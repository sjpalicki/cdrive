// SPDX-FileCopyrightText:  2026-2026 The DOSBox Staging Team
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.provider.DocumentsContract;

import androidx.documentfile.provider.DocumentFile;

// The user's DOSBox folder, picked once on first start. It holds:
//
//   Config/         the same files as DOSBox's config folder on Windows:
//                   dosbox-staging.conf, the mapper file, and the folders
//                   below (DOSBox writes its files on the first run)
//   Applications/   the default place for DOS games and programs
//   Captures/       screenshots and audio and video recordings
public final class DosboxFolder {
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
        if (config == null || findOrCreateDir(root, APPLICATIONS) == null) {
            return false;
        }
        findOrCreateDir(root, CAPTURES);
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

    // Where the folder picker starts when adding an application
    public static Uri getApplicationsUri(Context context) {
        final Uri tree = get(context);
        if (tree == null) {
            return null;
        }
        final String id = StorageNames.childDocumentId(
                DocumentsContract.getTreeDocumentId(tree), APPLICATIONS);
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
            // Read-only documents only grant read access
            context.getContentResolver().takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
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
