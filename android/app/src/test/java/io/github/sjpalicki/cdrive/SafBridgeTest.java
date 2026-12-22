// SPDX-FileCopyrightText:  2026-2026 The DOSBox Staging Team
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class SafBridgeTest {

    @Test
    public void rootPath() {
        assertEquals("/saf/0", SafBridge.rootPath(0));
        assertEquals("/saf/12", SafBridge.rootPath(12));
    }

    @Test
    public void normaliseDropsEmptyAndCurrentDirectoryComponents() {
        assertEquals("GAMES/DOOM", SafBridge.normalise("GAMES//./DOOM/"));
        assertEquals("", SafBridge.normalise("/./"));
        assertEquals("", SafBridge.normalise(""));
    }

    @Test
    public void normaliseResolvesParentDirectoryComponents() {
        assertEquals("GAMES/game.ins", SafBridge.normalise("GAMES/DOSBOX/../game.ins"));
        assertEquals("game.ins", SafBridge.normalise("A/B/../../game.ins"));
        // Never out of the folder
        assertEquals("game.ins", SafBridge.normalise("../../game.ins"));
    }

    @Test
    public void parentPathAndFileName() {
        assertEquals("/saf/0/GAMES", SafBridge.parentPath("/saf/0/GAMES/DOOM.EXE"));
        assertEquals("/saf/0/GAMES", SafBridge.parentPath("/saf/0/GAMES/DOOM/"));
        assertEquals("DOOM.EXE", SafBridge.fileName("/saf/0/GAMES/DOOM.EXE"));
        assertEquals("DOOM", SafBridge.fileName("/saf/0/GAMES/DOOM/"));
    }

    @Test
    public void openModeFollowsTheAccessMode() {
        assertEquals("r", SafBridge.openMode(0));
        assertEquals("w", SafBridge.openMode(SafBridge.O_WRONLY));
        assertEquals("rw", SafBridge.openMode(SafBridge.O_RDWR));
    }

    @Test
    public void openModeTruncatesAndAppends() {
        assertEquals("wt", SafBridge.openMode(SafBridge.O_WRONLY | SafBridge.O_TRUNC));
        assertEquals("rwt", SafBridge.openMode(SafBridge.O_RDWR | SafBridge.O_TRUNC));
        assertEquals("wa", SafBridge.openMode(SafBridge.O_WRONLY | SafBridge.O_APPEND));
        // Truncating wins over appending
        assertEquals("wt", SafBridge.openMode(SafBridge.O_WRONLY | SafBridge.O_TRUNC
                                              | SafBridge.O_APPEND));
        // Creating a file doesn't change the mode
        assertEquals("w", SafBridge.openMode(SafBridge.O_WRONLY | SafBridge.O_CREAT));
    }

    @Test
    public void flagsMatchLinux() {
        // From the Linux <fcntl.h>, which DOSBox's open() calls use
        assertEquals(00000003, SafBridge.O_ACCMODE);
        assertEquals(00000001, SafBridge.O_WRONLY);
        assertEquals(00000002, SafBridge.O_RDWR);
        assertEquals(00000100, SafBridge.O_CREAT);
        assertEquals(00000200, SafBridge.O_EXCL);
        assertEquals(00001000, SafBridge.O_TRUNC);
        assertEquals(00002000, SafBridge.O_APPEND);
    }
}
