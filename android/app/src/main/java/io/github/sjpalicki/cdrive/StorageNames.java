// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import android.content.Context;
import android.net.Uri;
import android.provider.DocumentsContract;

// Readable names and document IDs for folders picked with the Storage Access
// Framework.
//
// The external storage provider (internal storage and SD cards) uses document
// IDs like "primary:DOSBox/Applications", made of a volume, a colon and the
// path on the volume.
public final class StorageNames {
    public static final String EXTERNAL_STORAGE_AUTHORITY =
            "com.android.externalstorage.documents";

    // The MIME type of files of no particular type
    static final String BINARY_MIME_TYPE = "application/octet-stream";

    private static final String PRIMARY_VOLUME = "primary";
    private static final String HOME_VOLUME = "home";
    private static final char VOLUME_SEPARATOR = ':';
    private static final char PATH_SEPARATOR = '/';

    private StorageNames() {}

    public static boolean isSupported(Uri uri) {
        return uri != null && EXTERNAL_STORAGE_AUTHORITY.equals(uri.getAuthority());
    }

    // "primary:DOSBox/Applications/DOOM" is shown as
    // "Internal storage/DOSBox/Applications/DOOM"
    public static String describeTree(Context context, Uri treeUri) {
        return describeDocumentId(context, DocumentsContract.getTreeDocumentId(treeUri));
    }

    public static String describeDocumentId(Context context, String documentId) {
        return describeDocumentId(
                documentId,
                context.getString(R.string.internal_storage),
                context.getString(R.string.documents_storage),
                volume -> context.getString(R.string.sd_card, volume));
    }

    static String describeDocumentId(String documentId, String internalLabel,
                                     String documentsLabel,
                                     java.util.function.Function<String, String> sdCardFormatter) {
        final int colon = documentId.indexOf(VOLUME_SEPARATOR);
        if (colon < 0) {
            return documentId;
        }
        final String volume = documentId.substring(0, colon);
        final String relative = documentId.substring(colon + 1);
        final String volumeName;
        if (PRIMARY_VOLUME.equals(volume)) {
            volumeName = internalLabel;
        } else if (HOME_VOLUME.equals(volume)) {
            volumeName = documentsLabel;
        } else {
            volumeName = sdCardFormatter.apply(volume);
        }
        return relative.isEmpty() ? volumeName : volumeName + PATH_SEPARATOR + relative;
    }

    // The document ID of a file or folder inside the given folder, for
    // example "primary:DOSBox" and "Applications" give
    // "primary:DOSBox/Applications", and "primary:" and "DOSBox" give
    // "primary:DOSBox"
    static String childDocumentId(String parentId, String relativePath) {
        if (relativePath.isEmpty()) {
            return parentId;
        }
        if (parentId.endsWith(String.valueOf(VOLUME_SEPARATOR))) {
            return parentId + relativePath;
        }
        return parentId + PATH_SEPARATOR + relativePath;
    }

    // The name of the document's folder or file, for example "DOOM" for
    // "primary:Games/DOOM" and "Games" for "primary:Games"
    static String lastPathComponent(String documentId) {
        final int start = Math.max(documentId.lastIndexOf(PATH_SEPARATOR),
                                   documentId.indexOf(VOLUME_SEPARATOR));
        return documentId.substring(start + 1);
    }
}
