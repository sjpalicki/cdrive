// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.io.ByteArrayOutputStream;

public class IconLoaderTest {

    @Test
    public void selectsHighestBitDepthMeetingTargetResolution() {
        final byte[] ico = buildIco(
                new int[][] {
                    {16, 16, 4},
                    {32, 32, 8},
                    {48, 48, 32},
                    {48, 48, 8},
                },
                new byte[][] {
                    {1, 2, 3, 4},
                    {5, 6, 7, 8},
                    {9, 10, 11, 12, 13},
                    {14, 15, 16, 17},
                });

        final IconLoader.IcoEntry best = IconLoader.selectBestIcoEntry(ico, 48);
        assertNotNull(best);
        assertEquals(48, best.width);
        assertEquals(48, best.height);
        assertEquals(32, best.bitCount);

        final byte[] wrapped = IconLoader.extractBestIcoImage(ico, 48);
        assertNotNull(wrapped);
        // Header (6) + 1 entry (16) + 5 payload bytes
        assertEquals(27, wrapped.length);
        assertEquals(1, wrapped[4]); // count = 1
        assertEquals(22, wrapped[6 + 12]); // imageOffset = 22
        assertEquals(9, wrapped[22]);
        assertEquals(13, wrapped[26]);
    }

    @Test
    public void extractsEmbeddedPngDirectlyWhenBestEntryIsPng() {
        final byte[] fakePng = {
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x11, 0x22
        };
        final byte[] ico = buildIco(
                new int[][] {
                    {16, 16, 8},
                    {0, 0, 32}, // 0 == 256x256 in ICO format
                },
                new byte[][] {
                    {1, 2, 3, 4},
                    fakePng,
                });

        final IconLoader.IcoEntry best = IconLoader.selectBestIcoEntry(ico, 144);
        assertNotNull(best);
        assertEquals(256, best.width);
        assertEquals(256, best.height);
        assertArrayEquals(fakePng, IconLoader.extractBestIcoImage(ico, 144));
    }

    @Test
    public void rejectsNonIcoOrTruncatedData() {
        assertNull(IconLoader.selectBestIcoEntry(null, 48));
        assertNull(IconLoader.selectBestIcoEntry(new byte[] {0, 0, 1}, 48));
        assertNull(IconLoader.selectBestIcoEntry(
                new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A}, 48));
    }

    @Test
    public void computeInSampleSizeDownsamplesLargeBitmaps() {
        assertEquals(1, IconLoader.computeInSampleSize(48, 48, 48));
        assertEquals(1, IconLoader.computeInSampleSize(90, 90, 48));
        assertEquals(2, IconLoader.computeInSampleSize(128, 128, 48));
        assertEquals(4, IconLoader.computeInSampleSize(512, 512, 96));
    }

    @Test
    public void sanitizeConfigFilenamePreventsPathInjection() {
        assertEquals("dosbox.conf", LauncherActivity.sanitizeConfigFilename("dosbox.conf"));
        assertEquals("foo.conf",
                     LauncherActivity.sanitizeConfigFilename("primary:CDrive/Configs/foo.conf"));
        assertEquals("my_game.conf",
                     LauncherActivity.sanitizeConfigFilename("C:\\Games\\my game.conf"));
        assertEquals("config.conf", LauncherActivity.sanitizeConfigFilename(".."));
        assertEquals("config.conf", LauncherActivity.sanitizeConfigFilename(""));
        assertEquals("config.conf", LauncherActivity.sanitizeConfigFilename(null));
    }

    private static byte[] buildIco(int[][] specs, byte[][] payloads) {
        final int count = specs.length;
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        // Header: reserved=0, type=1, count
        out.write(0);
        out.write(0);
        out.write(1);
        out.write(0);
        out.write(count & 0xFF);
        out.write((count >>> 8) & 0xFF);

        int offset = 6 + count * 16;
        for (int i = 0; i < count; ++i) {
            final int width = specs[i][0];
            final int height = specs[i][1];
            final int bpp = specs[i][2];
            final int size = payloads[i].length;
            out.write(width & 0xFF);
            out.write(height & 0xFF);
            out.write(0); // color count
            out.write(0); // reserved
            out.write(1);
            out.write(0); // planes
            out.write(bpp & 0xFF);
            out.write((bpp >>> 8) & 0xFF);
            writeIntLE(out, size);
            writeIntLE(out, offset);
            offset += size;
        }
        for (byte[] payload : payloads) {
            out.write(payload, 0, payload.length);
        }
        return out.toByteArray();
    }

    private static void writeIntLE(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF);
        out.write((v >>> 8) & 0xFF);
        out.write((v >>> 16) & 0xFF);
        out.write((v >>> 24) & 0xFF);
    }
}
