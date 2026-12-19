// SPDX-FileCopyrightText:  2026-2026 The DOSBox Staging Team
// SPDX-License-Identifier: GPL-2.0-or-later

package io.github.sjpalicki.cdrive;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;

import java.util.ArrayList;
import java.util.List;

// The list of applications, kept in the app's private preferences
public class GameLibrary {
    private static final String TAG = LogTags.DOSBOX;
    private static final String PREFS = "library";
    private static final String KEY_GAMES = "games_v2";

    private final SharedPreferences prefs;
    private final List<GameEntry> games = new ArrayList<>();

    public GameLibrary(Context context) {
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        try {
            final JSONArray array = new JSONArray(prefs.getString(KEY_GAMES, "[]"));
            for (int i = 0; i < array.length(); ++i) {
                games.add(GameEntry.fromJson(array.getJSONObject(i)));
            }
        } catch (JSONException e) {
            Log.e(TAG, "Cannot read the library", e);
        }
    }

    public List<GameEntry> getGames() {
        return games;
    }

    // Adds the entry, or replaces the one with the same ID
    public void put(GameEntry entry) {
        for (int i = 0; i < games.size(); ++i) {
            if (games.get(i).id.equals(entry.id)) {
                games.set(i, entry);
                save();
                return;
            }
        }
        games.add(entry);
        save();
    }

    public void remove(GameEntry entry) {
        games.removeIf(game -> game.id.equals(entry.id));
        save();
    }

    private void save() {
        final JSONArray array = new JSONArray();
        try {
            for (GameEntry game : games) {
                array.put(game.toJson());
            }
        } catch (JSONException e) {
            Log.e(TAG, "Cannot save the library", e);
            return;
        }
        prefs.edit().putString(KEY_GAMES, array.toString()).apply();
    }
}
