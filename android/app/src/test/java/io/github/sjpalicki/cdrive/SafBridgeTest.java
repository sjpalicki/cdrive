// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

public class SafBridgeTest {

    private static final Path SAF_FS_CPP =
            Paths.get("..", "..", "src", "platform", "android", "saf_fs.cpp");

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
    public void normaliseSafPathHandlesRootsAndEdgeCases() {
        assertEquals("/saf/0", SafBridge.normaliseSafPath("/saf/0"));
        assertEquals("/saf/0", SafBridge.normaliseSafPath("/saf/0/"));
        assertEquals("/saf/0", SafBridge.normaliseSafPath("/saf/0/A/.."));
        assertEquals("/saf/0/DOOM.EXE", SafBridge.normaliseSafPath("/saf/0/../../DOOM.EXE"));
        assertNull(SafBridge.normaliseSafPath(null));
        assertNull(SafBridge.normaliseSafPath("/tmp/foo"));
        assertNull(SafBridge.normaliseSafPath("/saf/abc/foo"));
        assertNull(SafBridge.normaliseSafPath("/saf/-1/foo"));
    }

    @Test
    public void parentPathAndFileName() {
        assertEquals("/saf/0/GAMES", SafBridge.parentPath("/saf/0/GAMES/DOOM.EXE"));
        assertEquals("/saf/0/GAMES", SafBridge.parentPath("/saf/0/GAMES/DOOM/"));
        assertEquals("/saf/0/GAMES", SafBridge.parentPath("/saf/0/GAMES/SUB/../DOOM.EXE"));
        assertEquals("DOOM.EXE", SafBridge.fileName("/saf/0/GAMES/DOOM.EXE"));
        assertEquals("DOOM", SafBridge.fileName("/saf/0/GAMES/DOOM/"));
        assertEquals("DOOM.EXE", SafBridge.fileName("/saf/0/GAMES/SUB/../DOOM.EXE"));
    }

    @Test
    public void rootHasNoParentPathOrFileName() {
        assertNull(SafBridge.parentPath("/saf/0"));
        assertNull(SafBridge.parentPath("/saf/0/"));
        assertNull(SafBridge.parentPath("/saf/0/GAMES/.."));
        assertEquals("", SafBridge.fileName("/saf/0"));
        assertEquals("", SafBridge.fileName("/saf/0/"));
        assertEquals("", SafBridge.fileName("/saf/0/GAMES/.."));
    }

    @Test
    public void openModeFollowsTheAccessMode() {
        assertEquals("r", SafBridge.openMode(SafBridge.OPEN_READ));
        assertEquals("w", SafBridge.openMode(SafBridge.OPEN_WRITE));
        assertEquals("rw", SafBridge.openMode(SafBridge.OPEN_READ_WRITE));
    }

    @Test
    public void openModeTruncatesAndAppends() {
        assertEquals("wt", SafBridge.openMode(SafBridge.OPEN_WRITE | SafBridge.OPEN_TRUNCATE));
        assertEquals("rwt", SafBridge.openMode(SafBridge.OPEN_READ_WRITE | SafBridge.OPEN_TRUNCATE));
        assertEquals("wa", SafBridge.openMode(SafBridge.OPEN_WRITE | SafBridge.OPEN_APPEND));
        // ContentResolver has no "rwa"; saf_fs.cpp applies O_APPEND on the detached fd
        assertEquals("rw", SafBridge.openMode(SafBridge.OPEN_READ_WRITE | SafBridge.OPEN_APPEND));
        // Truncating wins over appending
        assertEquals("wt", SafBridge.openMode(SafBridge.OPEN_WRITE | SafBridge.OPEN_TRUNCATE
                                              | SafBridge.OPEN_APPEND));
        // Creating a file doesn't change the mode
        assertEquals("w", SafBridge.openMode(SafBridge.OPEN_WRITE | SafBridge.OPEN_CREATE));
    }

    @Test
    public void flagsAndErrorCodesMatchNativeSafBridge() throws IOException {
        final String source = new String(Files.readAllBytes(SAF_FS_CPP), StandardCharsets.UTF_8);
        assertTrue(source.contains("OpenRead      = " + SafBridge.OPEN_READ));
        assertTrue(source.contains("OpenWrite     = 1 << 0"));
        assertEquals(1 << 0, SafBridge.OPEN_WRITE);
        assertTrue(source.contains("OpenReadWrite = 1 << 1"));
        assertEquals(1 << 1, SafBridge.OPEN_READ_WRITE);
        assertTrue(source.contains("OpenCreate    = 1 << 2"));
        assertEquals(1 << 2, SafBridge.OPEN_CREATE);
        assertTrue(source.contains("OpenExclusive = 1 << 3"));
        assertEquals(1 << 3, SafBridge.OPEN_EXCLUSIVE);
        assertTrue(source.contains("OpenTruncate  = 1 << 4"));
        assertEquals(1 << 4, SafBridge.OPEN_TRUNCATE);
        assertTrue(source.contains("OpenAppend    = 1 << 5"));
        assertEquals(1 << 5, SafBridge.OPEN_APPEND);

        assertTrue(source.contains("StatusOk       = " + SafBridge.STATUS_OK));
        assertTrue(source.contains("ErrIo          = " + SafBridge.ERR_IO));
        assertTrue(source.contains("ErrNoEntry     = " + SafBridge.ERR_NO_ENTRY));
        assertTrue(source.contains("ErrExists      = " + SafBridge.ERR_EXISTS));
        assertTrue(source.contains("ErrIsDir       = " + SafBridge.ERR_IS_DIR));
        assertTrue(source.contains("ErrNotDir      = " + SafBridge.ERR_NOT_DIR));
        assertTrue(source.contains("ErrNotEmpty    = " + SafBridge.ERR_NOT_EMPTY));
        assertTrue(source.contains("ErrAccess      = " + SafBridge.ERR_ACCESS));
        assertTrue(source.contains("ErrInvalid     = " + SafBridge.ERR_INVALID));
        assertTrue(source.contains("ErrCrossDevice = " + SafBridge.ERR_CROSS_DEVICE));
    }
}
