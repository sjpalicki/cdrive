// SPDX-FileCopyrightText:  2026-2026 The DOSBox Staging Team
// SPDX-License-Identifier: GPL-2.0-or-later

package io.github.sjpalicki.cdrive;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.util.Log;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

// File access for DOSBox to folders picked with the Storage Access Framework.
//
// DOSBox sees each granted folder ("root") as a virtual path, "/saf/<index>",
// and its file system calls on those paths end up here (see
// src/platform/android/saf_fs.cpp). Only the external storage provider
// (internal storage and SD cards) is supported, as its document IDs are
// predictable paths, which avoids looking up every path component.
public final class SafBridge {
    private static final String TAG = LogTags.DOSBOX;
    private static final String PREFIX = "/saf/";

    // From the Linux <fcntl.h>
    static final int O_ACCMODE = 3;
    static final int O_WRONLY = 1;
    static final int O_RDWR = 2;
    static final int O_CREAT = 0100;
    static final int O_EXCL = 0200;
    static final int O_TRUNC = 01000;
    static final int O_APPEND = 02000;

    // The fields of the arrays stat() returns; must match saf_fs.cpp
    static final int STAT_IS_DIRECTORY = 0;
    static final int STAT_SIZE_BYTES = 1;
    static final int STAT_LAST_MODIFIED_MS = 2;
    private static final int NUM_STAT_FIELDS = 3;

    // The prefixes of the entries list() returns; must match saf_fs.cpp
    static final String DIRECTORY_ENTRY_PREFIX = "d/";
    static final String FILE_ENTRY_PREFIX = "f/";

    // The columns of the queries, in the order of their indices
    private static final String[] STAT_COLUMNS = {
        Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED,
    };
    private static final int STAT_MIME_TYPE_COLUMN = 0;
    private static final int STAT_SIZE_COLUMN = 1;
    private static final int STAT_LAST_MODIFIED_COLUMN = 2;

    private static final String[] LIST_COLUMNS = {
        Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
        Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED,
    };
    private static final int LIST_NAME_COLUMN = 0;
    private static final int LIST_MIME_TYPE_COLUMN = 1;
    private static final int LIST_SIZE_COLUMN = 2;
    private static final int LIST_LAST_MODIFIED_COLUMN = 3;

    private static ContentResolver resolver;
    private static List<Uri> roots = new ArrayList<>();

    // File info from the last directory listings, cleared on every change
    private static final Map<String, long[]> statCache = new HashMap<>();

    private SafBridge() {}

    public static synchronized void init(Context context, String[] rootUris) {
        resolver = context.getContentResolver();
        roots = new ArrayList<>();
        if (rootUris != null) {
            for (String uri : rootUris) {
                roots.add(Uri.parse(uri));
            }
        }
        statCache.clear();
    }

    public static String rootPath(int index) {
        return PREFIX + index;
    }

    // Path resolution

    private static final class Location {
        Uri tree;
        String documentId;
        String relativePath;
    }

    // Drops empty and "." path components and resolves ".." ones, which
    // can't lead out of the folder
    static String normalise(String path) {
        final List<String> parts = new ArrayList<>();
        for (String part : path.split("/")) {
            if (part.isEmpty() || part.equals(".")) {
                continue;
            }
            if (part.equals("..")) {
                if (!parts.isEmpty()) {
                    parts.remove(parts.size() - 1);
                }
                continue;
            }
            parts.add(part);
        }
        return String.join("/", parts);
    }

    private static Location resolve(String path) {
        if (path == null || !path.startsWith(PREFIX)) {
            return null;
        }
        final String rest = path.substring(PREFIX.length());
        final int slash = rest.indexOf('/');
        final String indexText = (slash < 0) ? rest : rest.substring(0, slash);
        final int index;
        try {
            index = Integer.parseInt(indexText);
        } catch (NumberFormatException e) {
            return null;
        }
        if (index < 0 || index >= roots.size()) {
            return null;
        }
        final Location location = new Location();
        location.tree = roots.get(index);
        location.relativePath = normalise((slash < 0) ? "" : rest.substring(slash + 1));

        location.documentId = StorageNames.childDocumentId(
                DocumentsContract.getTreeDocumentId(location.tree), location.relativePath);
        return location;
    }

    private static Uri documentUri(Location location) {
        return DocumentsContract.buildDocumentUriUsingTree(location.tree, location.documentId);
    }

    private static String withoutTrailingSlash(String path) {
        return path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
    }

    static String parentPath(String path) {
        final String trimmed = withoutTrailingSlash(path);
        return trimmed.substring(0, trimmed.lastIndexOf('/'));
    }

    static String fileName(String path) {
        final String trimmed = withoutTrailingSlash(path);
        return trimmed.substring(trimmed.lastIndexOf('/') + 1);
    }

    // The ContentResolver mode for POSIX open() flags
    static String openMode(int flags) {
        final int access = flags & O_ACCMODE;
        final boolean truncate = (flags & O_TRUNC) != 0;
        if (access == O_RDWR) {
            return truncate ? "rwt" : "rw";
        }
        if (access == O_WRONLY) {
            return truncate ? "wt" : ((flags & O_APPEND) != 0 ? "wa" : "w");
        }
        return "r";
    }

    private static String cacheKey(Location location) {
        return location.tree + "|" + location.documentId;
    }

    // Called from native code

    // Returns { is_directory, size_bytes, last_modified_ms }, or null if the
    // path doesn't exist
    public static synchronized long[] stat(String path) {
        final Location location = resolve(path);
        if (location == null) {
            return null;
        }
        final long[] cached = statCache.get(cacheKey(location));
        if (cached != null) {
            return cached;
        }
        try (Cursor cursor = resolver.query(documentUri(location), STAT_COLUMNS,
                                            null, null, null)) {
            if (cursor == null || !cursor.moveToFirst()) {
                return null;
            }
            return toStat(cursor.getString(STAT_MIME_TYPE_COLUMN),
                          cursor.getLong(STAT_SIZE_COLUMN),
                          cursor.getLong(STAT_LAST_MODIFIED_COLUMN));
        } catch (Exception e) {
            return null;
        }
    }

    private static long[] toStat(String mimeType, long size, long lastModified) {
        final boolean isDir = Document.MIME_TYPE_DIR.equals(mimeType);
        final long[] info = new long[NUM_STAT_FIELDS];
        info[STAT_IS_DIRECTORY] = isDir ? 1 : 0;
        info[STAT_SIZE_BYTES] = isDir ? 0 : size;
        info[STAT_LAST_MODIFIED_MS] = lastModified;
        return info;
    }

    private static boolean isDirectory(long[] info) {
        return info[STAT_IS_DIRECTORY] != 0;
    }

    // Returns the entries as "d/<name>" for directories and "f/<name>" for
    // files, or null if the path isn't a directory
    public static synchronized String[] list(String path) {
        final Location location = resolve(path);
        if (location == null) {
            return null;
        }
        final Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
                location.tree, location.documentId);
        final String basePath = path.endsWith("/") ? path : path + "/";

        final List<String> entries = new ArrayList<>();
        try (Cursor cursor = resolver.query(childrenUri, LIST_COLUMNS, null, null, null)) {
            if (cursor == null) {
                return null;
            }
            while (cursor.moveToNext()) {
                final String name = cursor.getString(LIST_NAME_COLUMN);
                final long[] info = toStat(cursor.getString(LIST_MIME_TYPE_COLUMN),
                                           cursor.getLong(LIST_SIZE_COLUMN),
                                           cursor.getLong(LIST_LAST_MODIFIED_COLUMN));
                entries.add((isDirectory(info) ? DIRECTORY_ENTRY_PREFIX : FILE_ENTRY_PREFIX)
                            + name);

                final Location child = resolve(basePath + name);
                if (child != null) {
                    statCache.put(cacheKey(child), info);
                }
            }
        } catch (Exception e) {
            return null;
        }
        return entries.toArray(new String[0]);
    }

    // Opens a file with POSIX open() flags; returns a file descriptor or -1
    public static synchronized int open(String path, int flags) {
        final Location location = resolve(path);
        if (location == null) {
            return -1;
        }
        final long[] info = stat(path);
        if (info != null && isDirectory(info)) {
            return -1;
        }
        final boolean create = (flags & O_CREAT) != 0;
        if (info != null && create && (flags & O_EXCL) != 0) {
            return -1;
        }
        final int access = flags & O_ACCMODE;
        if (access != 0 || create) {
            statCache.clear();
        }

        Uri uri = documentUri(location);
        if (info == null) {
            if (!create) {
                return -1;
            }
            uri = createDocument(path, StorageNames.BINARY_MIME_TYPE);
            if (uri == null) {
                return -1;
            }
        }

        try {
            final ParcelFileDescriptor descriptor =
                    resolver.openFileDescriptor(uri, openMode(flags));
            return (descriptor != null) ? descriptor.detachFd() : -1;
        } catch (Exception e) {
            Log.w(TAG, "Cannot open " + path + ": " + e);
            return -1;
        }
    }

    private static Uri createDocument(String path, String mimeType) {
        final Location parent = resolve(parentPath(path));
        if (parent == null) {
            return null;
        }
        try {
            return DocumentsContract.createDocument(resolver, documentUri(parent),
                                                    mimeType, fileName(path));
        } catch (Exception e) {
            Log.w(TAG, "Cannot create " + path + ": " + e);
            return null;
        }
    }

    public static synchronized boolean mkdir(String path) {
        if (stat(path) != null) {
            return false;
        }
        statCache.clear();
        return createDocument(path, Document.MIME_TYPE_DIR) != null;
    }

    public static synchronized boolean rmdir(String path) {
        final long[] info = stat(path);
        if (info == null || !isDirectory(info)) {
            return false;
        }
        final String[] entries = list(path);
        if (entries == null || entries.length > 0) {
            return false;
        }
        return delete(path);
    }

    public static synchronized boolean unlink(String path) {
        final long[] info = stat(path);
        if (info == null || isDirectory(info)) {
            return false;
        }
        return delete(path);
    }

    private static boolean delete(String path) {
        statCache.clear();
        final Location location = resolve(path);
        try {
            return location != null
                    && DocumentsContract.deleteDocument(resolver, documentUri(location));
        } catch (Exception e) {
            Log.w(TAG, "Cannot delete " + path + ": " + e);
            return false;
        }
    }

    public static synchronized boolean rename(String oldPath, String newPath) {
        final Location from = resolve(oldPath);
        final Location to = resolve(newPath);
        if (from == null || to == null || !from.tree.equals(to.tree) || stat(oldPath) == null) {
            return false;
        }
        statCache.clear();
        try {
            Uri uri = documentUri(from);
            final String oldParent = parentPath(oldPath);
            final String newParent = parentPath(newPath);
            if (!normalise(oldParent).equals(normalise(newParent))) {
                uri = DocumentsContract.moveDocument(resolver, uri,
                                                     documentUri(resolve(oldParent)),
                                                     documentUri(resolve(newParent)));
                if (uri == null) {
                    return false;
                }
            }
            final String newName = fileName(newPath);
            if (!fileName(oldPath).equals(newName)) {
                uri = DocumentsContract.renameDocument(resolver, uri, newName);
            }
            return uri != null;
        } catch (Exception e) {
            Log.w(TAG, "Cannot rename " + oldPath + " to " + newPath + ": " + e);
            return false;
        }
    }
}
