// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class StorageNamesTest {

    @Test
    public void childDocumentIdOfAVolumeRoot() {
        assertEquals("primary:DOSBox", StorageNames.childDocumentId("primary:", "DOSBox"));
    }

    @Test
    public void childDocumentIdOfAFolder() {
        assertEquals("primary:DOSBox/Applications",
                     StorageNames.childDocumentId("primary:DOSBox", "Applications"));
        assertEquals("1234-5678:Games/DOOM/SAVES",
                     StorageNames.childDocumentId("1234-5678:Games", "DOOM/SAVES"));
    }

    @Test
    public void childDocumentIdWithoutAPathIsTheParent() {
        assertEquals("primary:DOSBox", StorageNames.childDocumentId("primary:DOSBox", ""));
    }

    @Test
    public void lastPathComponent() {
        assertEquals("DOOM", StorageNames.lastPathComponent("primary:Games/DOOM"));
        assertEquals("Games", StorageNames.lastPathComponent("primary:Games"));
        assertEquals("", StorageNames.lastPathComponent("primary:"));
    }

    @Test
    public void describeDocumentIdHandlesPrimaryHomeAndSdCard() {
        assertEquals("Internal storage/CDrive/Applications",
                     StorageNames.describeDocumentId("primary:CDrive/Applications",
                             "Internal storage", "Documents", v -> "SD card (" + v + ")"));
        assertEquals("Internal storage",
                     StorageNames.describeDocumentId("primary:",
                             "Internal storage", "Documents", v -> "SD card (" + v + ")"));
        assertEquals("Documents/CDrive",
                     StorageNames.describeDocumentId("home:CDrive",
                             "Internal storage", "Documents", v -> "SD card (" + v + ")"));
        assertEquals("Documents",
                     StorageNames.describeDocumentId("home:",
                             "Internal storage", "Documents", v -> "SD card (" + v + ")"));
        assertEquals("SD card (1234-5678)/Games/DOOM",
                     StorageNames.describeDocumentId("1234-5678:Games/DOOM",
                             "Internal storage", "Documents", v -> "SD card (" + v + ")"));
        assertEquals("plain-id",
                     StorageNames.describeDocumentId("plain-id",
                             "Internal storage", "Documents", v -> "SD card (" + v + ")"));
    }
}
