package app.glasshome.launcher;

import android.content.ContentProviderClient;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * FirePlayer's Continue Watching: the films and episodes played there lately and not finished
 * (TiviMate plays its VODs in FirePlayer), which Glass Home shows at the top of Movies and TV
 * Shows. FirePlayer keeps the list and offers it through a content provider; an entry here is only
 * what the row shows and an opaque id that FirePlayer resumes by. No FirePlayer, or one without the
 * provider, is an empty list.
 *
 * The provider is reached through an unstable client: should FirePlayer be stopped while it is
 * being asked (Fire OS stops apps freely on this TV), the question fails rather than Glass Home.
 *
 * Newer FirePlayers also say where each entry plays from (the provider's address, for the details window), whether
 * they can list a show's episodes, list them ({@link #episodes}) and play any one of them ({@link #playEpisodeIntent}),
 * and send their Movies and TV Shows pages' rows with Home's ({@link Lists}). What an older FirePlayer lacks (a column,
 * a path) is simply absent, and means "not offered": nothing else is checked.
 *
 * Time left is written as FirePlayer writes it on its cards (its Captions): "1h 12m left", "23m left", "S2 E5 · 23m
 * left".
 */
final class ContinueWatching {
    static final String ACTION_RESUME = "app.fireplayer.action.RESUME";
    static final String EXTRA_ID = "app.fireplayer.extra.CONTINUE_ID";
    /** Plays another episode of an entry's show: {@link #EXTRA_ID} and {@link #EXTRA_EPISODE_ID} (newer FirePlayers only). */
    static final String ACTION_PLAY_EPISODE = "app.fireplayer.action.PLAY_EPISODE";
    static final String EXTRA_EPISODE_ID = "app.fireplayer.extra.EPISODE_ID";
    /** The most the row shows of each kind (FirePlayer keeps no more). */
    static final int MAX = 20;
    /** Asks a newer FirePlayer for its three lists at once ({@link Lists}); an older one answers it as it does items. */
    static final String LISTS = "lists";
    /** The column that names a row's list in that answer, and its names; an older FirePlayer's answer hasn't it. */
    static final String LIST = "list", HOME = "home", MOVIES = "movies", SHOWS = "shows";
    /**
     * FirePlayer's profiles (newer FirePlayers): their list is at {@link #PROFILES_PATH}; a profile's Continue Watching is
     * asked for with {@link #PARAM_PROFILE}, and played in with {@link #EXTRA_PROFILE}. The first profile ({@link
     * #FIRST_PROFILE}, FirePlayer's fixed id for it) is asked for and played in without either, exactly as before
     * profiles, so an older FirePlayer is asked the same as ever.
     */
    static final String PROFILES_PATH = "profiles", PARAM_PROFILE = "profile", EXTRA_PROFILE = "app.fireplayer.extra.PROFILE";
    static final String FIRST_PROFILE = "1";

    /** Whether {@code profile} is the first profile: null (none chosen, or an older FirePlayer) or its id. */
    static boolean isFirst(String profile) {
        return profile == null || FIRST_PROFILE.equals(profile);
    }

    /** One of FirePlayer's profiles, as its list names it; {@code first} is the one that is always there. */
    static final class Profile {
        final String id, name;
        final boolean first;

        Profile(String id, String name, boolean first) {
            this.id = id;
            this.name = name == null ? "" : name;
            this.first = first;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof Profile)) return false;
            Profile p = (Profile) o;
            return id.equals(p.id) && name.equals(p.name) && first == p.first;
        }

        @Override
        public int hashCode() {
            return id.hashCode() * 31 + name.hashCode() + (first ? 1 : 0);
        }
    }

    static final class Item {
        final String id, title, episodeTitle;
        final boolean episode;
        final int year, season, number;
        final long tmdbId, positionMs, durationMs, lastWatched;
        /**
         * Where FirePlayer plays it from, as its own details show it ("tv.example.com:8080": the provider's address, never
         * a login or path); null from an older FirePlayer, or a link it can't name. Shown on screen, never logged.
         */
        final String source;
        /** An episode whose show FirePlayer can list ({@link #episodes}) and play any episode of; never a film. */
        final boolean listsEpisodes;

        Item(String id, boolean episode, String title, int year, int season, int number, String episodeTitle,
                long tmdbId, long positionMs, long durationMs, long lastWatched) {
            this(id, episode, title, year, season, number, episodeTitle, tmdbId, positionMs, durationMs, lastWatched, null, false);
        }

        Item(String id, boolean episode, String title, int year, int season, int number, String episodeTitle,
                long tmdbId, long positionMs, long durationMs, long lastWatched, String source, boolean listsEpisodes) {
            this.id = id;
            this.episode = episode;
            this.title = title;
            this.year = year;
            this.season = season;
            this.number = number;
            this.episodeTitle = episodeTitle;
            this.tmdbId = tmdbId;
            this.positionMs = positionMs;
            this.durationMs = durationMs;
            this.lastWatched = lastWatched;
            this.source = address(source);
            this.listsEpisodes = episode && listsEpisodes;
        }

        /** How far it has been watched, 0 to 1; -1 when its length isn't known. */
        float progress() {
            if (durationMs <= 0) return -1f;
            return Math.max(0f, Math.min(1f, positionMs / (float) durationMs));
        }

        /**
         * As FirePlayer's card says it: "1h 12m left", or for an episode "S2 E5 · 23m left" (a special "S0 E5 · 23m
         * left", a show gone on to an episode not yet played "S3 E1"); "" when there's nothing to say.
         */
        String caption() {
            String left = timeLeft();
            if (!episode) return left;
            String where = numbered(season, number);
            if (where.isEmpty()) return left;
            return left.isEmpty() ? where : where + " · " + left;
        }

        /**
         * "1h 12m left", "23m left", "2h left", as FirePlayer's: to the nearest minute (a half up), at least one; ""
         * when its length isn't known.
         */
        String timeLeft() {
            if (durationMs <= 0) return "";
            // At most 100 hours (nothing runs that long; a garbled length can't overflow)
            long left = Math.min(Math.max(0, durationMs - Math.max(0, positionMs)), 100 * 3_600_000L);
            long minutes = Math.max(1, (left + 30_000) / 60_000);
            long h = minutes / 60, m = minutes % 60;
            return (h == 0 ? m + "m" : m == 0 ? h + "h" : h + "h " + m + "m") + " left";
        }

        /**
         * A title of FirePlayer's own Films & Shows (its ids start "vod-"), numbered as FirePlayer numbers it: season 0
         * is Specials. Another app's video (older FirePlayers list them) has season 0 for one FirePlayer didn't know.
         */
        boolean library() {
            return id.startsWith("vod-");
        }

        /**
         * Episode {@code season}/{@code number} of this entry's show as its card and details write it: FirePlayer's own
         * "S2 E5" (a special "S0 E5"); for another app's video, {@link ContinueWatching#where}. "" for none.
         */
        String numbered(int season, int number) {
            if (!library()) return where(season, number);
            return season > 0 || number > 0 ? "S" + season + " E" + number : "";
        }

        /**
         * Its artwork's key in TMDB: the film's or the show's id ("movie/1284186"), or, when
         * FirePlayer didn't match it, the name and year it is searched for by ("tv?The Last of Us (2025)").
         */
        String artKey() {
            String kind = episode ? "tv" : "movie";
            if (tmdbId > 0) return kind + "/" + tmdbId;
            return kind + "?" + title + (year > 0 ? " (" + year + ")" : "");
        }
    }

    /**
     * A provider's address as FirePlayer sends it ("tv.example.com:8080"), kept to that alone should anything else
     * come with it (a scheme, a login, a path): only the host and port are ever shown. Null for none.
     */
    static String address(String source) {
        if (source == null) return null;
        String s = source.trim();
        int scheme = s.indexOf("://");
        if (scheme >= 0) s = s.substring(scheme + 3);
        for (char end : new char[] {'/', '?', '#', ' '}) {
            int i = s.indexOf(end);
            if (i >= 0) s = s.substring(0, i);
        }
        int login = s.lastIndexOf('@');
        if (login >= 0) s = s.substring(login + 1);
        return s.isEmpty() ? null : s;
    }

    /** "S2 E5", "E5" without a season, or "". */
    static String where(int season, int number) {
        return season > 0 && number > 0 ? "S" + season + " E" + number : number > 0 ? "E" + number : "";
    }

    /**
     * An episode of an entry's show, as FirePlayer lists it ({@link #episodes}): what its Episodes sheet shows, and the
     * provider's id for it, handed back to play it. One from TMDB ({@link #fromTmdb}) has no id and can't be played.
     */
    static final class Episode {
        /** The provider's id for it (opaque); "" for one that came from TMDB. */
        final String id;
        /** As FirePlayer shows them (TMDB's numbering when it paired the show); season 0 is Specials. */
        final int season, number, runtimeMin;
        /** "" when there is none; {@code still} is a picture's address, or null. */
        final String name, overview, still, airDate;
        /** Where it was left in FirePlayer, 0 for never. */
        final long positionMs;
        /** The entry's own episode (FirePlayer marks at most one). */
        final boolean current;

        Episode(String id, int season, int number, String name, String overview, String still, int runtimeMin,
                String airDate, long positionMs, boolean current) {
            this.id = id == null ? "" : id;
            this.season = season;
            this.number = number;
            this.name = name == null ? "" : name.trim();
            this.overview = overview == null ? "" : overview.trim();
            this.still = still == null || still.isEmpty() ? null : still;
            this.runtimeMin = Math.max(0, runtimeMin);
            this.airDate = airDate == null ? "" : airDate.trim();
            this.positionMs = Math.max(0, positionMs);
            this.current = current;
        }

        /** How far it has been watched, 0 to 1; -1 when it hasn't been, or its length isn't known. */
        float progress() {
            if (positionMs <= 0 || runtimeMin <= 0) return -1f;
            return Math.min(1f, positionMs / (runtimeMin * 60000f));
        }
    }

    /** An episode as Glass Home's own TMDB has it, for the details window's "This episode" when FirePlayer can't list them. */
    static Episode fromTmdb(Tmdb.Episode e) {
        return new Episode("", e.season, e.number, e.name, e.overview, e.still, e.runtime, e.airDate, 0, true);
    }

    /** Whether {@code e} is the episode {@code item} was left on: FirePlayer's mark, or the same season and number. */
    static boolean isItsEpisode(Episode e, Item item) {
        return e.current || (item.number > 0 && e.season == item.season && e.number == item.number);
    }

    /**
     * Whether choosing {@code e} resumes the entry: one FirePlayer listed only when it marked it the entry's own, as
     * the season and number may be TMDB's here and the provider's on the entry, and a copy has the same ones; one
     * from TMDB (no id) can only be.
     */
    static boolean resumes(Episode e) {
        return e.id.isEmpty() || e.current;
    }

    /** The episode {@code item} was left on, of its show's {@code episodes}; null if they don't have it. */
    static Episode itsEpisode(List<Episode> episodes, Item item) {
        if (episodes == null) return null;
        for (Episode e : episodes) if (e.current) return e;
        for (Episode e : episodes) if (isItsEpisode(e, item)) return e;
        return null;
    }

    private ContinueWatching() {}

    /**
     * FirePlayer's Continue Watching ({@link #query}): Home's row, and from a newer FirePlayer its Movies and TV Shows
     * pages' rows too, each in FirePlayer's order. An older FirePlayer sends Home's alone (with all else it offers), and
     * the tabs take theirs from it ({@link #tab}), as they always have.
     */
    static final class Lists {
        static final Lists NONE = new Lists(Collections.emptyList(), null, null, null);

        /** FirePlayer Home's row; from an older FirePlayer, everything it offers. */
        final List<Item> home;
        /** FirePlayer's Movies and TV Shows pages' rows; null from a FirePlayer that doesn't send them. */
        final List<Item> movies, shows;
        /**
         * The FirePlayer profile these are of, as FirePlayer answered: null for the first profile (and from a FirePlayer
         * without profiles). What is done with them (resume, remove, episodes) is done in it.
         */
        final String profile;

        Lists(List<Item> home, List<Item> movies, List<Item> shows) {
            this(home, movies, shows, null);
        }

        Lists(List<Item> home, List<Item> movies, List<Item> shows, String profile) {
            this.home = Collections.unmodifiableList(home);
            this.movies = movies == null ? null : Collections.unmodifiableList(movies);
            this.shows = shows == null ? null : Collections.unmodifiableList(shows);
            this.profile = isFirst(profile) ? null : profile;
        }

        /** What the Movies tab (with {@code episodes}, TV Shows) takes its row from: its FirePlayer page's, else Home's. */
        List<Item> tab(boolean episodes) {
            List<Item> own = episodes ? shows : movies;
            return own != null ? own : home;
        }

        /** Every entry of the three (one in two lists twice). */
        List<Item> all() {
            List<Item> out = new ArrayList<>(home);
            if (movies != null) out.addAll(movies);
            if (shows != null) out.addAll(shows);
            return out;
        }

        /**
         * Whether FirePlayer's profile list is worth asking for after this answer: another profile's, and empty. A profile
         * deleted in FirePlayer is answered with the first's list, named by its rows; with none, the answer still reads as
         * the deleted profile's, so its changes alone would be watched and the first's never heard.
         */
        boolean profileUnconfirmed() {
            return profile != null && home.isEmpty() && (movies == null || movies.isEmpty()) && (shows == null || shows.isEmpty());
        }

        /** These lists without the entries whose ids are in {@code ids}. */
        Lists without(Set<String> ids) {
            return new Lists(without(home, ids), without(movies, ids), without(shows, ids), profile);
        }

        private static List<Item> without(List<Item> items, Set<String> ids) {
            if (items == null) return null;
            List<Item> out = new ArrayList<>();
            for (Item i : items) if (!ids.contains(i.id)) out.add(i);
            return out;
        }
    }

    /**
     * Everything FirePlayer offers, newest first ({@link Lists}): in one ask, its Home row and (a newer FirePlayer) its
     * Movies and TV Shows pages' rows. {@link Lists#NONE} without FirePlayer. Null when FirePlayer is there but couldn't
     * answer (being updated, or its process restarting): that isn't an empty list, and is asked again. Off the main
     * thread: it is another app.
     */
    static Lists query(Context context) {
        return query(context, null);
    }

    /**
     * As {@link #query(Context)}, of FirePlayer's profile {@code profile} (null: the first, asked as before profiles).
     * FirePlayer answers a profile it doesn't have with the first's, and says which it answered (its "profile" column):
     * {@link Lists#profile}.
     */
    static Lists query(Context context, String profile) {
        String pkg = FirePlayer.get(context);
        Uri items = FirePlayer.items(pkg);
        try (ContentProviderClient client = context.getContentResolver().acquireUnstableContentProviderClient(items)) {
            // No FirePlayer, or one without Continue Watching; but one that's installed may be in the middle of an update
            if (client == null) return installed(context, pkg) ? null : Lists.NONE;
            // An older FirePlayer answers this as it answers items: Home's row alone, without the column naming the list
            Uri lists = withProfile(items.buildUpon().appendQueryParameter(LISTS, "all"), profile).build();
            try (Cursor c = client.query(lists, null, null, null, null)) {
                if (c == null) return null;
                int list = c.getColumnIndex(LIST);
                // The profile that answered; an empty answer from a FirePlayer with profiles is of the one asked for (it
                // names no row), so a new profile's first title is still noticed. No column: a FirePlayer without profiles
                int profileColumn = c.getColumnIndex(PARAM_PROFILE);
                String answered = profileColumn < 0 ? null : profile;
                boolean named = false;
                List<Item> home = new ArrayList<>();
                List<Item> movies = list < 0 ? null : new ArrayList<>(), shows = list < 0 ? null : new ArrayList<>();
                while (c.moveToNext()) {
                    Item item;
                    String name;
                    try {
                        item = read(c);
                        name = list < 0 ? HOME : c.getString(list);
                    } catch (RuntimeException e) {
                        continue;   // a row FirePlayer filled oddly (text where a number goes): the others still show
                    }
                    if (item == null) continue;
                    if (!named && profileColumn >= 0) {
                        answered = optionalText(c, PARAM_PROFILE);
                        named = true;
                    }
                    if (HOME.equals(name)) home.add(item);
                    else if (MOVIES.equals(name)) movies.add(item);
                    else if (SHOWS.equals(name)) shows.add(item);
                    // a list of a later FirePlayer's: not one of Glass Home's
                }
                return new Lists(home, movies, shows, answered);
            }
        } catch (Exception e) {
            // FirePlayer stopped while answering (an update, Fire OS closing it): not an answer
            return null;
        }
    }

    /** {@code uri} asking for profile {@code profile}: unchanged for the first, as it was asked before profiles. */
    private static Uri.Builder withProfile(Uri.Builder uri, String profile) {
        return isFirst(profile) ? uri : uri.appendQueryParameter(PARAM_PROFILE, profile);
    }

    /**
     * FirePlayer's profiles, in its order: from a FirePlayer without profiles, none (an empty list); null when FirePlayer
     * couldn't be asked (being updated, or its process restarting), which is no answer rather than none. Without
     * FirePlayer, none. Off the main thread: it is another app.
     */
    static List<Profile> profiles(Context context) {
        String pkg = FirePlayer.get(context);
        Uri items = FirePlayer.items(pkg);
        Uri uri = Uri.parse("content://" + FirePlayer.authority(pkg) + "/" + PROFILES_PATH);
        try (ContentProviderClient client = context.getContentResolver().acquireUnstableContentProviderClient(items)) {
            if (client == null) return installed(context, pkg) ? null : Collections.emptyList();
            try (Cursor c = client.query(uri, null, null, null, null)) {
                if (c == null) return null;
                List<Profile> out = new ArrayList<>();
                // An older FirePlayer answers this path as it answers items, or with nothing: no names, no profiles
                if (c.getColumnIndex("name") < 0) return out;
                while (c.moveToNext()) {
                    try {
                        String id = text(c, "id");
                        if (id == null || id.isEmpty()) continue;
                        out.add(new Profile(id, text(c, "name"), number(c, "first") == 1));
                    } catch (RuntimeException e) {
                        // a row filled oddly: the others still count
                    }
                }
                return out;
            }
        } catch (Exception e) {
            return null;   // FirePlayer stopped while answering (an update, Fire OS closing it)
        }
    }

    /** FirePlayer is installed (with or without Continue Watching). */
    private static boolean installed(Context context, String pkg) {
        try {
            context.getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    private static Item read(Cursor c) {
        String id = text(c, "id"), kind = text(c, "kind"), title = text(c, "title");
        if (id == null || id.isEmpty() || title == null || title.isEmpty()) return null;
        boolean episode;
        if ("movie".equals(kind)) episode = false;
        else if ("episode".equals(kind)) episode = true;
        else return null;
        // "source" and "has_episodes" come from newer FirePlayers; an older one's rows have neither (null, false)
        return new Item(id, episode, title, (int) number(c, "year"), (int) number(c, "season"), (int) number(c, "episode"),
                text(c, "episode_title"), number(c, "tmdb_id"), number(c, "position_ms"), number(c, "duration_ms"),
                number(c, "last_watched"), optionalText(c, "source"), optionalNumber(c, "has_episodes") == 1);
    }

    /** A column only newer FirePlayers have: null when it's missing or odd, never a reason to drop the row. */
    private static String optionalText(Cursor c, String column) {
        try {
            return text(c, column);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static long optionalNumber(Cursor c, String column) {
        try {
            return number(c, column);
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private static String text(Cursor c, String column) {
        int i = c.getColumnIndex(column);
        return i < 0 || c.isNull(i) ? null : c.getString(i);
    }

    private static long number(Cursor c, String column) {
        int i = c.getColumnIndex(column);
        return i < 0 || c.isNull(i) ? 0 : c.getLong(i);
    }

    /** The films (or, with {@code episodes}, the shows) among {@code items}, in their order; an id once. */
    static List<Item> of(List<Item> items, boolean episodes) {
        List<Item> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Item i : items) {
            if (i.episode == episodes && out.size() < MAX && seen.add(i.id)) out.add(i);
        }
        return Collections.unmodifiableList(out);
    }

    /**
     * One entry per title: copies of a film (or a show) from other playlists or in other qualities are one TMDB title,
     * and only the one watched last stays, where it comes in FirePlayer's order. {@code titleOf} names an entry's
     * title: its TMDB id when matched, else its name and year.
     */
    static List<Item> onePerTitle(List<Item> items, java.util.function.Function<Item, String> titleOf) {
        Map<String, Item> latest = new HashMap<>();
        for (Item i : items) {
            String key = titleOf.apply(i);
            Item had = latest.get(key);
            if (had == null || i.lastWatched > had.lastWatched) latest.put(key, i);
        }
        List<Item> out = new ArrayList<>();
        for (Item i : items) if (latest.get(titleOf.apply(i)) == i) out.add(i);
        return Collections.unmodifiableList(out);
    }

    /** Films and shows together for Home's row, in FirePlayer's order (most recently watched first); an id once. */
    static List<Item> forHome(List<Item> items) {
        List<Item> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Item i : items) {
            if (out.size() < MAX && seen.add((i.episode ? "s:" : "f:") + i.id)) out.add(i);
        }
        return Collections.unmodifiableList(out);
    }

    /** Takes an entry off the list (for an episode, its show); false if FirePlayer couldn't be asked. Off the main thread. */
    static boolean delete(Context context, String id) {
        return delete(context, id, null);
    }

    /** As {@link #delete(Context, String)}, from profile {@code profile}'s list (null: the first's). */
    static boolean delete(Context context, String id, String profile) {
        Uri items = FirePlayer.items(FirePlayer.get(context));
        try (ContentProviderClient client = context.getContentResolver().acquireUnstableContentProviderClient(items)) {
            if (client == null) return false;
            client.delete(withProfile(Uri.withAppendedPath(items, id).buildUpon(), profile).build(), null, null);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Every episode FirePlayer has for the show of entry {@code id} (an episode it said {@link Item#listsEpisodes}
     * of), by season and then number: the list its own Episodes sheet shows. Null when FirePlayer couldn't list them
     * (no answer, the entry gone, the provider out of reach with nothing saved): an empty answer means the same. Off
     * the main thread, and it may take a while: FirePlayer may ask the provider, and TMDB the first time.
     */
    static List<Episode> episodes(Context context, String id) {
        return episodes(context, id, null);
    }

    /** As {@link #episodes(Context, String)}, with where profile {@code profile} left each (null: the first). */
    static List<Episode> episodes(Context context, String id, String profile) {
        Uri items = FirePlayer.items(FirePlayer.get(context));
        Uri uri = withProfile(items.buildUpon().appendPath(id).appendPath("episodes"), profile).build();
        List<Episode> out = new ArrayList<>();
        try (ContentProviderClient client = context.getContentResolver().acquireUnstableContentProviderClient(items)) {
            if (client == null) return null;
            try (Cursor c = client.query(uri, null, null, null, null)) {
                if (c == null) return null;
                while (c.moveToNext()) {
                    try {
                        Episode e = readEpisode(c);
                        if (e != null) out.add(e);
                    } catch (RuntimeException e) {
                        // a row filled oddly: the others still show
                    }
                }
            }
        } catch (Exception e) {
            return null;   // FirePlayer stopped while answering (an update, Fire OS closing it)
        }
        return out.isEmpty() ? null : out;
    }

    private static Episode readEpisode(Cursor c) {
        String id = text(c, "episode_id");
        if (id == null || id.isEmpty()) return null;   // nothing to play it by
        return new Episode(id, (int) number(c, "season"), (int) number(c, "episode"), text(c, "name"), text(c, "overview"),
                text(c, "image"), (int) number(c, "runtime_min"), text(c, "air_date"), number(c, "position_ms"),
                number(c, "current") == 1);
    }

    /**
     * Opens FirePlayer's player on another episode of entry {@code id}'s show (its episode {@code episodeId}, from
     * {@link #episodes}), from where FirePlayer left that one, else its start. An older FirePlayer has nothing that
     * answers it: starting it fails, rather than playing anything else.
     */
    static Intent playEpisodeIntent(String id, String episodeId) {
        return playEpisodeIntent(id, episodeId, null);
    }

    /** As {@link #playEpisodeIntent(String, String)}, in FirePlayer's profile {@code profile} (null: the first). */
    static Intent playEpisodeIntent(String id, String episodeId, String profile) {
        return inProfile(new Intent(ACTION_PLAY_EPISODE).setPackage(FirePlayer.current()).putExtra(EXTRA_ID, id)
                .putExtra(EXTRA_EPISODE_ID, episodeId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK), profile);
    }

    /** Opens FirePlayer's player on the entry, where it was left. */
    static Intent resumeIntent(String id) {
        return resumeIntent(id, null);
    }

    /** As {@link #resumeIntent(String)}, in FirePlayer's profile {@code profile} (null: the first). */
    static Intent resumeIntent(String id, String profile) {
        return inProfile(new Intent(ACTION_RESUME).setPackage(FirePlayer.current()).putExtra(EXTRA_ID, id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK), profile);   // a player left behind from another title never stands in for this one
    }

    /** {@code intent} naming profile {@code profile}; for the first, as it was before profiles (FirePlayer's default). */
    private static Intent inProfile(Intent intent, String profile) {
        return isFirst(profile) ? intent : intent.putExtra(EXTRA_PROFILE, profile);
    }

    /** Where FirePlayer tells of changes to profile {@code profile}'s list: items for the first, as before profiles. */
    static Uri changesOf(String pkg, String profile) {
        if (isFirst(profile)) return FirePlayer.items(pkg);
        return Uri.parse("content://" + FirePlayer.authority(pkg) + "/" + PROFILES_PATH).buildUpon().appendPath(profile).build();
    }

    /**
     * Calls {@code onChange} (on {@code handler}'s thread) whenever FirePlayer's list changes: the list of the profile
     * last answered ({@link #answered}), items for the first. A profile's own address is also told when FirePlayer's
     * profiles change (Android tells a parent's notice to its descendants' observers), so a profile deleted in
     * FirePlayer is asked again, answered with the first's, and watched as such.
     */
    static final class Watcher {
        private final ContentResolver resolver;
        private final ContentObserver observer;
        private boolean registered;
        /** The list last watched, or tried: the chosen FirePlayer's. */
        private Uri items;
        /** The profile FirePlayer last answered with (null: the first). */
        private String profile;

        Watcher(Context context, Handler handler, Runnable onChange) {
            resolver = context.getContentResolver();
            observer = new ContentObserver(handler) {
                @Override
                public void onChange(boolean selfChange) {
                    onChange.run();
                }
            };
        }

        /**
         * Starts watching, if it isn't already. Android refuses to watch a provider that isn't there
         * (FirePlayer not installed yet, or an older one), so this is tried again whenever the list is.
         */
        void watch() {
            Uri want = changesOf(FirePlayer.current(), profile);
            if (registered && want.equals(items)) return;
            stop();
            items = want;
            try {
                resolver.registerContentObserver(want, true, observer);
                registered = true;
            } catch (SecurityException e) {
                // no provider yet
            }
        }

        /** Watches again if another FirePlayer has been chosen since it was last tried (nothing is asked otherwise). */
        void follow() {
            if (!changesOf(FirePlayer.current(), profile).equals(items)) watch();
        }

        /** FirePlayer answered with profile {@code profile}'s list (null: the first's): its changes are the ones watched. */
        void answered(String profile) {
            this.profile = isFirst(profile) ? null : profile;
            follow();
        }

        void stop() {
            if (!registered) return;
            registered = false;
            resolver.unregisterContentObserver(observer);
        }
    }
}
