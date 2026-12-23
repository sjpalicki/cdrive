// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

// An application in the library: a folder (mounted as drive C:), an optional
// icon, config files loaded in order, and an optional per-game controller
// profile. All are content URIs from the Storage Access Framework.
public class GameEntry {
    public String id = UUID.randomUUID().toString();
    public String name = "";
    public String folderUri = "";
    public String iconUri = "";
    public String controllerProfileUri = "";
    public List<String> configUris = new ArrayList<>();

    public GameEntry copy() {
        final GameEntry entry = new GameEntry();
        entry.id = id;
        entry.name = name;
        entry.folderUri = folderUri;
        entry.iconUri = iconUri;
        entry.controllerProfileUri = controllerProfileUri;
        entry.configUris = new ArrayList<>(configUris);
        return entry;
    }

    public JSONObject toJson() throws JSONException {
        final JSONObject json = new JSONObject();
        json.put("id", id);
        json.put("name", name);
        json.put("folder", folderUri);
        json.put("icon", iconUri);
        json.put("controller_profile", controllerProfileUri);
        json.put("configs", new JSONArray(configUris));
        return json;
    }

    public static GameEntry fromJson(JSONObject json) {
        final GameEntry entry = new GameEntry();
        entry.id = json.optString("id", entry.id);
        entry.name = json.optString("name");
        entry.folderUri = json.optString("folder");
        entry.iconUri = json.optString("icon");
        entry.controllerProfileUri = json.optString("controller_profile");
        final JSONArray configs = json.optJSONArray("configs");
        if (configs != null) {
            for (int i = 0; i < configs.length(); ++i) {
                entry.configUris.add(configs.optString(i));
            }
        }
        return entry;
    }
}
