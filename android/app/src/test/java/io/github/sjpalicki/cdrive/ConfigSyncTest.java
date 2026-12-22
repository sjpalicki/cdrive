// SPDX-FileCopyrightText:  2026-2026 The DOSBox Staging Team
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Random;

public class ConfigSyncTest {

    @Test
    public void syncTimesRoundTrip() {
        final ConfigSync.SyncTimes times = new ConfigSync.SyncTimes(1700000000123L, 42L);
        assertEquals("1700000000123:42", times.toString());

        final ConfigSync.SyncTimes parsed = ConfigSync.SyncTimes.parse(times.toString());
        assertEquals(1700000000123L, parsed.userFileMs);
        assertEquals(42L, parsed.privateFileMs);
    }

    @Test
    public void neverSyncedFilesHaveZeroTimes() {
        final ConfigSync.SyncTimes times = ConfigSync.SyncTimes.parse(null);
        assertEquals(0, times.userFileMs);
        assertEquals(0, times.privateFileMs);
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
}
