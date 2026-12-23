// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

// File access for DOSBox to folders picked with the Storage Access Framework.
//
// DOSBox sees each granted folder ("root") as a virtual path, "/saf/<index>",
// and its file system calls on those paths end up here (see
// src/platform/android/saf_fs.cpp). Only the external storage provider
// (internal storage and SD cards) is supported, as its document IDs are
// predictable paths, which avoids looking up every path component.
public final class SafBridge {
    private static final String TAG = LogTags.CDRIVE;
    private static final String PREFIX = "/saf/";

    // Platform-independent open flags translated from <fcntl.h> in saf_fs.cpp
    static final int OPEN_READ = 0;
    static final int OPEN_WRITE = 1 << 0;
    static final int OPEN_READ_WRITE = 1 << 1;
    static final int OPEN_ACCESS_MASK = OPEN_WRITE | OPEN_READ_WRITE;
    static final int OPEN_CREATE = 1 << 2;
    static final int OPEN_EXCLUSIVE = 1 << 3;
    static final int OPEN_TRUNCATE = 1 << 4;
    static final int OPEN_APPEND = 1 << 5;

    // Status/error codes returned to saf_fs.cpp (open() returns >= 0 fd on success)
    static final int STATUS_OK = 0;
    static final int ERR_IO = -1;
    static final int ERR_NO_ENTRY = -2;
    static final int ERR_EXISTS = -3;
    static final int ERR_IS_DIR = -4;
    static final int ERR_NOT_DIR = -5;
    static final int ERR_NOT_EMPTY = -6;
    static final int ERR_ACCESS = -7;
    static final int ERR_INVALID = -8;
    static final int ERR_CROSS_DEVICE = -9;

    // The fields of the arrays stat() returns; must match saf_fs.cpp
    static final int STAT_IS_DIRECTORY = 0;
    static final int STAT_SIZE_BYTES = 1;
    static final int STAT_LAST_MODIFIED_MS = 2;
    private static final int NUM_STAT_FIELDS = 3;

    // The prefixes of the entries list() returns; must match saf_fs.cpp
    static final String DIRECTORY_ENTRY_PREFIX = "d/";
    static final String FILE_ENTRY_PREFIX = "f/";

    // Bounded LRU cache for stat results from directory listings and queries
    private static final int MAX_STAT_CACHE_ENTRIES = 4096;
    private static final int INITIAL_CACHE_CAPACITY = 64;
    private static final float CACHE_LOAD_FACTOR = 0.75f;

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

    // File info from recent listings/stats, keyed case-insensitively and cleared on changes
    private static final Map<String, long[]> statCache =
            new LinkedHashMap<String, long[]>(INITIAL_CACHE_CAPACITY, CACHE_LOAD_FACTOR, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, long[]> eldest) {
                    return size() > MAX_STAT_CACHE_ENTRIES;
                }
            };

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
        int rootIndex;
        Uri tree;
        String treeDocumentId;
        String documentId;
        String relativePath;

        Location parent() {
            if (relativePath.isEmpty()) {
                return null;
            }
            final int slash = relativePath.lastIndexOf('/');
            final String parentRel = (slash < 0) ? "" : relativePath.substring(0, slash);
            return withRelativePath(parentRel);
        }

        String name() {
            if (relativePath.isEmpty()) {
                return "";
            }
            final int slash = relativePath.lastIndexOf('/');
            return (slash < 0) ? relativePath : relativePath.substring(slash + 1);
        }

        Location child(String childName) {
            final String childRel = relativePath.isEmpty()
                    ? childName
                    : relativePath + "/" + childName;
            return withRelativePath(normalise(childRel));
        }

        private Location withRelativePath(String rel) {
            final Location other = new Location();
            other.rootIndex = rootIndex;
            other.tree = tree;
            other.treeDocumentId = treeDocumentId;
            other.relativePath = rel;
            other.documentId = StorageNames.childDocumentId(treeDocumentId, rel);
            return other;
        }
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

    // Normalises a full "/saf/<index>/..." path without requiring init()
    static String normaliseSafPath(String path) {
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
        if (index < 0) {
            return null;
        }
        final String relative = normalise((slash < 0) ? "" : rest.substring(slash + 1));
        return relative.isEmpty() ? PREFIX + index : PREFIX + index + "/" + relative;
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
        location.rootIndex = index;
        location.tree = roots.get(index);
        location.treeDocumentId = DocumentsContract.getTreeDocumentId(location.tree);
        location.relativePath = normalise((slash < 0) ? "" : rest.substring(slash + 1));
        location.documentId = StorageNames.childDocumentId(
                location.treeDocumentId, location.relativePath);
        return location;
    }

    private static Uri documentUri(Location location) {
        return DocumentsContract.buildDocumentUriUsingTree(location.tree, location.documentId);
    }

    // Returns the normalised parent SAF path, or null for a root ("/saf/<index>") or invalid path
    static String parentPath(String path) {
        final String normalised = normaliseSafPath(path);
        if (normalised == null) {
            return null;
        }
        final String rest = normalised.substring(PREFIX.length());
        final int slash = rest.indexOf('/');
        if (slash < 0) {
            return null;
        }
        return normalised.substring(0, normalised.lastIndexOf('/'));
    }

    // Returns the final path component after normalisation, or "" for a root or invalid path
    static String fileName(String path) {
        final String normalised = normaliseSafPath(path);
        if (normalised == null) {
            return "";
        }
        final String rest = normalised.substring(PREFIX.length());
        final int slash = rest.indexOf('/');
        if (slash < 0) {
            return "";
        }
        return normalised.substring(normalised.lastIndexOf('/') + 1);
    }

    // The ContentResolver mode for platform-independent OPEN_* flags
    static String openMode(int flags) {
        final int access = flags & OPEN_ACCESS_MASK;
        final boolean truncate = (flags & OPEN_TRUNCATE) != 0;
        if (access == OPEN_READ_WRITE) {
            // Android's ContentResolver doesn't support "rwa"; saf_fs.cpp
            // applies O_APPEND to the detached fd when OPEN_APPEND is set
            return truncate ? "rwt" : "rw";
        }
        if (access == OPEN_WRITE) {
            return truncate ? "wt" : ((flags & OPEN_APPEND) != 0 ? "wa" : "w");
        }
        return "r";
    }

    private static String cacheKey(Location location) {
        return location.tree + "|" + location.documentId.toLowerCase(Locale.ROOT);
    }

    private static long[] statLocation(Location location) {
        if (resolver == null || location == null) {
            return null;
        }
        final String key = cacheKey(location);
        final long[] cached = statCache.get(key);
        if (cached != null) {
            return cached;
        }
        try (Cursor cursor = resolver.query(documentUri(location), STAT_COLUMNS,
                                            null, null, null)) {
            if (cursor == null || !cursor.moveToFirst()) {
                return null;
            }
            final long[] info = toStat(cursor.getString(STAT_MIME_TYPE_COLUMN),
                                       cursor.getLong(STAT_SIZE_COLUMN),
                                       cursor.getLong(STAT_LAST_MODIFIED_COLUMN));
            statCache.put(key, info);
            return info;
        } catch (Exception e) {
            return null;
        }
    }

    private static String[] listLocation(Location location) {
        if (resolver == null || location == null) {
            return null;
        }
        final Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
                location.tree, location.documentId);

        final List<String> entries = new ArrayList<>();
        try (Cursor cursor = resolver.query(childrenUri, LIST_COLUMNS, null, null, null)) {
            if (cursor == null) {
                return null;
            }
            while (cursor.moveToNext()) {
                final String name = cursor.getString(LIST_NAME_COLUMN);
                if (name == null || name.isEmpty()) {
                    continue;
                }
                final long[] info = toStat(cursor.getString(LIST_MIME_TYPE_COLUMN),
                                           cursor.getLong(LIST_SIZE_COLUMN),
                                           cursor.getLong(LIST_LAST_MODIFIED_COLUMN));
                entries.add((isDirectory(info) ? DIRECTORY_ENTRY_PREFIX : FILE_ENTRY_PREFIX)
                            + name);

                statCache.put(cacheKey(location.child(name)), info);
            }
        } catch (Exception e) {
            return null;
        }
        return entries.toArray(new String[0]);
    }

    // Called from native code

    // Returns { is_directory, size_bytes, last_modified_ms }, or null if the
    // path doesn't exist
    public static synchronized long[] stat(String path) {
        return statLocation(resolve(path));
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
        return listLocation(resolve(path));
    }

    // Opens a file with OPEN_* flags; returns a file descriptor (>= 0) or a negative ERR_* code
    public static synchronized int open(String path, int flags) {
        if (resolver == null) {
            return ERR_IO;
        }
        final Location location = resolve(path);
        if (location == null) {
            return ERR_NO_ENTRY;
        }
        final long[] info = statLocation(location);
        if (info != null && isDirectory(info)) {
            return ERR_IS_DIR;
        }
        final boolean create = (flags & OPEN_CREATE) != 0;
        if (info != null && create && (flags & OPEN_EXCLUSIVE) != 0) {
            return ERR_EXISTS;
        }
        final int access = flags & OPEN_ACCESS_MASK;
        if (access != OPEN_READ || create) {
            statCache.clear();
        }

        Uri uri = documentUri(location);
        if (info == null) {
            if (!create) {
                return ERR_NO_ENTRY;
            }
            final Location parent = location.parent();
            if (parent == null || statLocation(parent) == null) {
                return ERR_NO_ENTRY;
            }
            uri = createDocument(parent, location.name(), StorageNames.BINARY_MIME_TYPE);
            if (uri == null) {
                return ERR_ACCESS;
            }
        }

        try {
            final ParcelFileDescriptor descriptor =
                    resolver.openFileDescriptor(uri, openMode(flags));
            return (descriptor != null) ? descriptor.detachFd() : ERR_IO;
        } catch (Exception e) {
            Log.w(TAG, "Cannot open " + path + ": " + e);
            return ERR_ACCESS;
        }
    }

    private static Uri createDocument(Location parent, String name, String mimeType) {
        if (parent == null || name.isEmpty()) {
            return null;
        }
        try {
            return DocumentsContract.createDocument(resolver, documentUri(parent),
                                                    mimeType, name);
        } catch (Exception e) {
            Log.w(TAG, "Cannot create " + name + " in " + parent.documentId + ": " + e);
            return null;
        }
    }

    public static synchronized int mkdir(String path) {
        if (resolver == null) {
            return ERR_IO;
        }
        final Location location = resolve(path);
        if (location == null) {
            return ERR_NO_ENTRY;
        }
        if (location.relativePath.isEmpty() || statLocation(location) != null) {
            return ERR_EXISTS;
        }
        final Location parent = location.parent();
        final long[] parentInfo = statLocation(parent);
        if (parentInfo == null) {
            return ERR_NO_ENTRY;
        }
        if (!isDirectory(parentInfo)) {
            return ERR_NOT_DIR;
        }
        statCache.clear();
        return createDocument(parent, location.name(), Document.MIME_TYPE_DIR) != null
                ? STATUS_OK
                : ERR_ACCESS;
    }

    public static synchronized int rmdir(String path) {
        if (resolver == null) {
            return ERR_IO;
        }
        final Location location = resolve(path);
        if (location == null) {
            return ERR_NO_ENTRY;
        }
        if (location.relativePath.isEmpty()) {
            return ERR_ACCESS;
        }
        final long[] info = statLocation(location);
        if (info == null) {
            return ERR_NO_ENTRY;
        }
        if (!isDirectory(info)) {
            return ERR_NOT_DIR;
        }
        final String[] entries = listLocation(location);
        if (entries == null) {
            return ERR_IO;
        }
        if (entries.length > 0) {
            return ERR_NOT_EMPTY;
        }
        return deleteLocation(location, path);
    }

    public static synchronized int unlink(String path) {
        if (resolver == null) {
            return ERR_IO;
        }
        final Location location = resolve(path);
        if (location == null) {
            return ERR_NO_ENTRY;
        }
        final long[] info = statLocation(location);
        if (info == null) {
            return ERR_NO_ENTRY;
        }
        if (isDirectory(info)) {
            return ERR_IS_DIR;
        }
        return deleteLocation(location, path);
    }

    private static int deleteLocation(Location location, String path) {
        statCache.clear();
        try {
            return DocumentsContract.deleteDocument(resolver, documentUri(location))
                    ? STATUS_OK
                    : ERR_ACCESS;
        } catch (Exception e) {
            Log.w(TAG, "Cannot delete " + path + ": " + e);
            return ERR_ACCESS;
        }
    }

    public static synchronized int rename(String oldPath, String newPath) {
        if (resolver == null) {
            return ERR_IO;
        }
        final Location from = resolve(oldPath);
        final Location to = resolve(newPath);
        if (from == null || to == null) {
            return ERR_NO_ENTRY;
        }
        if (!from.tree.equals(to.tree)) {
            return ERR_CROSS_DEVICE;
        }
        if (from.relativePath.isEmpty() || to.relativePath.isEmpty()) {
            return ERR_INVALID;
        }
        final long[] fromInfo = statLocation(from);
        if (fromInfo == null) {
            return ERR_NO_ENTRY;
        }
        if (from.relativePath.equals(to.relativePath)) {
            return STATUS_OK;
        }

        final Location fromParent = from.parent();
        final Location toParent = to.parent();
        final long[] toParentInfo = statLocation(toParent);
        if (toParentInfo == null) {
            return ERR_NO_ENTRY;
        }
        if (!isDirectory(toParentInfo)) {
            return ERR_NOT_DIR;
        }

        // On case-insensitive external storage, deleting a case-only target
        // would delete the source file itself
        final boolean sameCaseInsensitive = from.relativePath.equalsIgnoreCase(to.relativePath);
        if (!sameCaseInsensitive) {
            final long[] toInfo = statLocation(to);
            if (toInfo != null) {
                if (isDirectory(fromInfo) != isDirectory(toInfo)) {
                    return isDirectory(toInfo) ? ERR_IS_DIR : ERR_NOT_DIR;
                }
                if (isDirectory(toInfo)) {
                    final String[] entries = listLocation(to);
                    if (entries == null) {
                        return ERR_IO;
                    }
                    if (entries.length > 0) {
                        return ERR_NOT_EMPTY;
                    }
                }
                // ExternalStorageProvider appends " (1)" instead of overwriting,
                // so remove the existing destination first for POSIX semantics
                final int deleteStatus = deleteLocation(to, newPath);
                if (deleteStatus != STATUS_OK) {
                    return deleteStatus;
                }
            }
        }

        statCache.clear();
        Uri uri = documentUri(from);
        Uri movedUri = null;
        try {
            if (!fromParent.relativePath.equalsIgnoreCase(toParent.relativePath)) {
                movedUri = DocumentsContract.moveDocument(resolver, uri,
                                                          documentUri(fromParent),
                                                          documentUri(toParent));
                if (movedUri == null) {
                    return ERR_ACCESS;
                }
                uri = movedUri;
            }
            if (!from.name().equals(to.name())) {
                final Uri renamed = DocumentsContract.renameDocument(resolver, uri, to.name());
                if (renamed == null) {
                    if (movedUri != null) {
                        rollbackMove(movedUri, toParent, fromParent);
                    }
                    return ERR_ACCESS;
                }
            }
            return STATUS_OK;
        } catch (Exception e) {
            if (movedUri != null) {
                rollbackMove(movedUri, toParent, fromParent);
            }
            Log.w(TAG, "Cannot rename " + oldPath + " to " + newPath + ": " + e);
            return ERR_ACCESS;
        }
    }

    private static void rollbackMove(Uri uri, Location currentParent, Location originalParent) {
        try {
            DocumentsContract.moveDocument(resolver, uri,
                                           documentUri(currentParent),
                                           documentUri(originalParent));
        } catch (Exception e) {
            Log.w(TAG, "Cannot roll back move of " + uri + ": " + e);
        }
    }
}
