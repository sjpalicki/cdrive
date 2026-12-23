// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;

import java.util.Arrays;

public class GameEntryTest {

    private static GameEntry sampleEntry() {
        final GameEntry entry = new GameEntry();
        entry.name = "DOOM";
        entry.folderUri = "content://folder";
        entry.iconUri = "content://icon";
        entry.controllerProfileUri = "content://doom_controller.cfg";
        entry.configUris.addAll(Arrays.asList("content://a.conf", "content://b.conf"));
        return entry;
    }

    @Test
    public void jsonRoundTrip() throws JSONException {
        final GameEntry entry = sampleEntry();
        final GameEntry copy = GameEntry.fromJson(new JSONObject(entry.toJson().toString()));
        assertEquals(entry.id, copy.id);
        assertEquals(entry.name, copy.name);
        assertEquals(entry.folderUri, copy.folderUri);
        assertEquals(entry.iconUri, copy.iconUri);
        assertEquals(entry.controllerProfileUri, copy.controllerProfileUri);
        assertEquals(entry.configUris, copy.configUris);
    }

    @Test
    public void missingFieldsGetDefaults() throws JSONException {
        final GameEntry entry = GameEntry.fromJson(new JSONObject("{\"name\": \"Keen\"}"));
        assertEquals("Keen", entry.name);
        assertFalse(entry.id.isEmpty());
        assertEquals("", entry.folderUri);
        assertEquals("", entry.iconUri);
        assertEquals("", entry.controllerProfileUri);
        assertTrue(entry.configUris.isEmpty());
    }

    @Test
    public void newEntriesHaveUniqueIds() {
        assertNotEquals(new GameEntry().id, new GameEntry().id);
    }

    @Test
    public void copyIsIndependent() {
        final GameEntry entry = sampleEntry();
        final GameEntry copy = entry.copy();
        copy.configUris.add("content://c.conf");
        copy.controllerProfileUri = "";
        assertEquals(2, entry.configUris.size());
        assertEquals("content://doom_controller.cfg", entry.controllerProfileUri);
        assertEquals(entry.id, copy.id);
    }
}
