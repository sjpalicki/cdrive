// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

// Safe stream-copying and atomic file helpers shared across storage and launcher code.
final class IoUtils {
    private static final int COPY_BUFFER_SIZE = 64 * 1024;
    private static final String TEMP_PREFIX_FALLBACK = "tmp";
    private static final String TEMP_SUFFIX = ".tmp";
    private static final int MIN_TEMP_PREFIX_LENGTH = 3;

    @FunctionalInterface
    interface InputStreamSupplier {
        InputStream open() throws IOException;
    }

    @FunctionalInterface
    interface OutputStreamSupplier {
        OutputStream open() throws IOException;
    }

    private IoUtils() {}

    // Opens the input stream before the output stream and guarantees both are
    // closed even if opening the output stream throws or either returns null.
    static void copyStream(InputStreamSupplier inSupplier, OutputStreamSupplier outSupplier)
            throws IOException {
        try (InputStream in = inSupplier.open()) {
            if (in == null) {
                throw new IOException("Cannot open the input stream");
            }
            try (OutputStream out = outSupplier.open()) {
                if (out == null) {
                    throw new IOException("Cannot open the output stream");
                }
                transfer(in, out);
            }
        }
    }

    // Copies already-opened streams and closes whichever ones are non-null.
    static void copy(InputStream in, OutputStream out) throws IOException {
        try (InputStream input = in; OutputStream output = out) {
            if (input == null || output == null) {
                throw new IOException("Cannot open the file");
            }
            transfer(input, output);
        }
    }

    // Writes to a temporary sibling file and renames it over target so an
    // interrupted write never leaves a half-written file behind.
    static void copyToFileAtomically(InputStreamSupplier inSupplier, File target)
            throws IOException {
        final File parent = target.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("Cannot create " + parent);
        }
        final String base = target.getName();
        final String prefix = (base.length() >= MIN_TEMP_PREFIX_LENGTH)
                ? base + "."
                : TEMP_PREFIX_FALLBACK + ".";
        final File temp = File.createTempFile(prefix, TEMP_SUFFIX, parent);
        boolean replaced = false;
        try {
            copyStream(inSupplier, () -> new FileOutputStream(temp));
            if (temp.renameTo(target)) {
                replaced = true;
            } else {
                // On some filesystems renameTo fails if the destination exists
                if (target.exists() && !target.delete()) {
                    throw new IOException("Cannot replace " + target);
                }
                if (!temp.renameTo(target)) {
                    throw new IOException("Cannot move " + temp + " to " + target);
                }
                replaced = true;
            }
        } finally {
            if (!replaced && temp.exists()) {
                // Best-effort cleanup of the partial temp file
                //noinspection ResultOfMethodCallIgnored
                temp.delete();
            }
        }
    }

    // Deletes all files and subdirectories inside dir without deleting dir itself.
    static void clearDirectory(File dir) {
        final File[] children = dir.listFiles();
        if (children == null) {
            return;
        }
        for (File child : children) {
            deleteRecursively(child);
        }
    }

    static void deleteRecursively(File file) {
        if (file == null || !file.exists()) {
            return;
        }
        if (file.isDirectory()) {
            clearDirectory(file);
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    private static void transfer(InputStream in, OutputStream out) throws IOException {
        final byte[] buffer = new byte[COPY_BUFFER_SIZE];
        int count;
        while ((count = in.read(buffer)) > 0) {
            out.write(buffer, 0, count);
        }
    }
}
