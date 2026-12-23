// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;

public class ConfigSyncTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void syncTimesRoundTrip() {
        final ConfigSync.SyncTimes times = new ConfigSync.SyncTimes(1700000000123L, 42L);
        assertEquals("1700000000123:42", times.toString());

        final ConfigSync.SyncTimes parsed = ConfigSync.SyncTimes.parse(times.toString());
        assertEquals(1700000000123L, parsed.userFileMs);
        assertEquals(42L, parsed.privateFileMs);
    }

    @Test
    public void neverSyncedAndMalformedTimesHaveZeroTimes() {
        for (String input : new String[] {null, "", "123", "123:abc", "abc:456", "1:2:3", ":"}) {
            final ConfigSync.SyncTimes times = ConfigSync.SyncTimes.parse(input);
            assertEquals(0, times.userFileMs);
            assertEquals(0, times.privateFileMs);
        }
    }

    @Test
    public void onlySyncedFilesMissingFromTheUserFolderWereDeleted() {
        assertTrue(ConfigSync.wasDeletedByUser(false, true, true));
        // A new file DOSBox wrote
        assertFalse(ConfigSync.wasDeletedByUser(false, true, false));
        assertFalse(ConfigSync.wasDeletedByUser(true, true, true));
        assertFalse(ConfigSync.wasDeletedByUser(true, false, true));
    }

    @Test
    public void copyCopiesEverything() throws IOException {
        // Larger than the copy buffer
        final byte[] data = new byte[200 * 1024 + 17];
        new Random(1).nextBytes(data);
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        ConfigSync.copy(new ByteArrayInputStream(data), out);
        assertArrayEquals(data, out.toByteArray());
    }

    @Test(expected = IOException.class)
    public void copyFailsWithoutAStream() throws IOException {
        ConfigSync.copy(null, new ByteArrayOutputStream());
    }

    @Test
    public void copyStreamClosesInputWhenOutputFailsToOpen() {
        final AtomicBoolean closed = new AtomicBoolean(false);
        final InputStream tracked = new ByteArrayInputStream(new byte[] {1, 2, 3}) {
            @Override
            public void close() throws IOException {
                closed.set(true);
                super.close();
            }
        };
        try {
            IoUtils.copyStream(() -> tracked, () -> {
                throw new IOException("disk full");
            });
        } catch (IOException expected) {
            // Expected
        }
        assertTrue("InputStream must be closed when output fails to open", closed.get());
    }

    @Test
    public void copyToFileAtomicallyReplacesFileAndPreservesOriginalOnFailure() throws IOException {
        final File target = new File(tempFolder.getRoot(), "nested/dosbox-staging.conf");
        final byte[] original = "original content".getBytes(StandardCharsets.UTF_8);
        IoUtils.copyToFileAtomically(() -> new ByteArrayInputStream(original), target);
        assertArrayEquals(original, Files.readAllBytes(target.toPath()));

        // A failing write must leave the original intact and clean up temp files
        try {
            IoUtils.copyToFileAtomically(() -> new InputStream() {
                @Override
                public int read() throws IOException {
                    throw new IOException("read interrupted");
                }
            }, target);
        } catch (IOException expected) {
            // Expected
        }
        assertArrayEquals(original, Files.readAllBytes(target.toPath()));
        assertEquals(1, target.getParentFile().listFiles().length);
    }

    @Test
    public void clearDirectoryRemovesNestedEntriesButKeepsRoot() throws IOException {
        final File root = tempFolder.newFolder("private");
        final File nested = new File(root, "soundcanvas-roms/rom.bin");
        IoUtils.copyToFileAtomically(
                () -> new ByteArrayInputStream(new byte[] {9, 8, 7}), nested);
        assertTrue(nested.isFile());

        IoUtils.clearDirectory(root);
        assertTrue(root.isDirectory());
        assertEquals(0, root.listFiles().length);
    }
}
