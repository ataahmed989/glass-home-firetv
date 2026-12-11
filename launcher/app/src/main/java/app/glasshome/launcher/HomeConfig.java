package app.glasshome.launcher;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * App order and options from apps.json. A copy of it in the app's private files (written with
 * {@code adb shell run-as}; Fire OS lets ADB into nothing else) or in its external files folder
 * overrides the bundled one.
 */
final class HomeConfig {
    final List<String> order = new ArrayList<>();
    final Set<String> hidden = new HashSet<>();
    final boolean blurGlass;
    final boolean reduceMotion;
    final String profileInitial;
    final String tmdbApiKey;
    /** Sports teams to follow, as "league:ABBR" (e.g. "nfl:CIN"); Cincinnati and Ohio teams by default. */
    final List<String> favoriteTeams = new ArrayList<>();

    private HomeConfig(JSONObject json) {
        this(json, null);
    }

    /** With {@code savedKey}, the TMDB key typed in Settings (null if none was), in place of apps.json's. */
    private HomeConfig(JSONObject json, String savedKey) {
        JSONArray teams = json.optJSONArray("favorite_teams");
        if (teams == null) favoriteTeams.addAll(Sports.DEFAULT_TEAMS);
        for (int i = 0; teams != null && i < teams.length(); i++) favoriteTeams.add(teams.optString(i));
        JSONArray o = json.optJSONArray("order");
        for (int i = 0; o != null && i < o.length(); i++) order.add(o.optString(i));
        JSONArray h = json.optJSONArray("hidden");
        for (int i = 0; h != null && i < h.length(); i++) hidden.add(h.optString(i));
        blurGlass = !"tint".equals(json.optString("glass", "blur"));
        reduceMotion = json.optBoolean("reduce_motion", false);
        profileInitial = json.optString("profile_initial", "");
        tmdbApiKey = savedKey != null ? savedKey : json.optString("tmdb_api_key", "").trim();
    }

    static HomeConfig load(Context context) {
        File external = context.getExternalFilesDir(null);
        File[] custom = {new File(context.getFilesDir(), "apps.json"), external == null ? null : new File(external, "apps.json")};
        String saved = savedTmdbKey(context);
        try {
            for (File f : custom) {
                if (f != null && f.isFile()) {
                    HomeConfig config = new HomeConfig(new JSONObject(read(new FileInputStream(f))), saved);
                    try {
                        config.placeNewApps(new HomeConfig(new JSONObject(read(context.getAssets().open("apps.json")))).order);
                    } catch (Exception e) {
                        // the copy's own order stands
                    }
                    return config;
                }
            }
            return new HomeConfig(new JSONObject(read(context.getAssets().open("apps.json"))), saved);
        } catch (Exception e) {
            try {
                return new HomeConfig(new JSONObject(read(context.getAssets().open("apps.json"))), saved);
            } catch (Exception fatal) {
                return new HomeConfig(new JSONObject(), saved);
            }
        }
    }

    /**
     * The TMDB key typed in Home Screen settings lives in a file of its own in the app's private files, not in a copy
     * of apps.json (which would hold back the bundled order and options from then on). It wins over apps.json's key;
     * empty, the key was removed there.
     */
    private static final String TMDB_KEY_FILE = "tmdb_api_key";

    private static String savedTmdbKey(Context context) {
        File f = new File(context.getFilesDir(), TMDB_KEY_FILE);
        if (!f.isFile()) return null;
        try {
            return read(new FileInputStream(f)).trim();
        } catch (IOException e) {
            return null;
        }
    }

    /** Keeps the key typed in Settings ("" once it's removed there), whole or not at all. */
    static void saveTmdbKey(Context context, String key) throws IOException {
        Net.write(new File(context.getFilesDir(), TMDB_KEY_FILE), key.trim().getBytes(StandardCharsets.UTF_8));
    }

    /**
     * A copy's order dates from when it was written: apps the bundled order has gained since
     * (SmartTube, after FirePlayer) take their place in it, after the app they follow there, rather
     * than at the end with the apps nobody placed.
     */
    void placeNewApps(List<String> bundled) {
        placeNew(order, bundled);
    }

    /** Puts each of {@code from}'s keys missing from {@code order} after the one it follows in {@code from}. */
    static void placeNew(List<String> order, List<String> from) {
        for (int i = 0; i < from.size(); i++) {
            String app = from.get(i);
            if (order.contains(app)) continue;
            int at = 0;
            for (int j = i - 1; j >= 0; j--) {
                int k = order.indexOf(from.get(j));
                if (k >= 0) {
                    at = k + 1;
                    break;
                }
            }
            order.add(at, app);
        }
    }

    private static String read(InputStream in) throws IOException {
        try (InputStream s = in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            for (int n; (n = s.read(buf)) > 0; ) out.write(buf, 0, n);
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }
}
