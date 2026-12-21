package app.glasshome.launcher;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** The user's home-screen choices, kept on the device. */
final class HomeSettings {
    private final SharedPreferences prefs;

    HomeSettings(Context context) {
        prefs = context.getSharedPreferences("home", Context.MODE_PRIVATE);
    }

    HomeLocation location() {
        return HomeLocation.decode(prefs.getString("location", null));
    }

    void setLocation(HomeLocation location) {
        prefs.edit().putString("location", location.encode()).apply();
    }

    /** "Featured on …" titles on the streaming apps: on by default, and only possible with a TMDB token. */
    boolean featuredTitles(boolean tmdbAvailable) {
        return tmdbAvailable && prefs.getBoolean("featured", true);
    }

    void setFeaturedTitles(boolean on) {
        prefs.edit().putBoolean("featured", on).apply();
    }

    /** Whether Home shows FirePlayer's Continue Watching beneath the apps. */
    boolean homeContinue() {
        return prefs.getBoolean("home_continue", true);
    }

    void setHomeContinue(boolean on) {
        prefs.edit().putBoolean("home_continue", on).apply();
    }

    /** The FirePlayer profile whose Continue Watching Glass Home shows; null until another is chosen: the first. */
    String fireplayerProfile() {
        return prefs.getString("fireplayer_profile", null);
    }

    /** Null, or the first profile, takes the choice away: Glass Home then asks as it did before profiles. */
    void setFireplayerProfile(String id) {
        if (ContinueWatching.isFirst(id)) prefs.edit().remove("fireplayer_profile").apply();
        else prefs.edit().putString("fireplayer_profile", id).apply();
    }

    /** The constant background behind every app; null until chosen, which means the first one. */
    String backgroundName() {
        return prefs.getString("background", null);
    }

    void setBackground(String name) {
        prefs.edit().putString("background", name).apply();
    }

    /** The widgets' layout: {@link WidgetPanel#STACK} (the default) or {@link WidgetPanel#GLANCES}. */
    String widgetLayout() {
        return prefs.getString("widgets", WidgetPanel.STACK);
    }

    void setWidgetLayout(String layout) {
        prefs.edit().putString("widgets", layout).apply();
    }

    /** Sleep turned off in Home Screen settings (it is on wherever it can work, unless turned off). */
    boolean sleepOff() {
        return prefs.getBoolean("sleep_off", false);
    }

    void setSleepOff(boolean off) {
        prefs.edit().putBoolean("sleep_off", off).apply();
    }

    /**
     * Holding the remote's Menu button opens FirePlayer (see {@link HomeButtonService}); on unless turned off. The same
     * stored choice as when the hold opened TiviMate.
     */
    boolean menuHoldOpensFirePlayer() {
        return prefs.getBoolean("menu_hold", true);
    }

    void setMenuHoldOpensFirePlayer(boolean on) {
        prefs.edit().putBoolean("menu_hold", on).apply();
    }

    /** How the Sources menu looks: {@link SourcesPanel#TILES} (the default) or {@link SourcesPanel#LIST}. */
    String sourcesLook() {
        return prefs.getString("sources", SourcesPanel.TILES);
    }

    void setSourcesLook(String look) {
        prefs.edit().putString("sources", look).apply();
    }

    /** The widget the Smart Stack was left on ({@link WidgetPanel.Kind} name), or null for the first. */
    String stackWidget() {
        return prefs.getString("stack_widget", null);
    }

    void setStackWidget(String kind) {
        // At once (not later): the stack opens on it next time, even if Glass Home is closed right after
        prefs.edit().putString("stack_widget", kind).commit();
    }

    /**
     * The Smart Stack's pages in their order, each {@link WidgetPanel.Kind} name, "-" before one turned off (Home
     * Screen settings, Smart Stack). Weather, your next game and the date are on; prayer times are off until turned on.
     */
    List<String> stackPages() {
        String s = prefs.getString("stack_pages", "");
        return s.isEmpty() ? new ArrayList<>(DEFAULT_STACK_PAGES) : new ArrayList<>(Arrays.asList(s.split(",")));
    }

    void setStackPages(List<String> pages) {
        prefs.edit().putString("stack_pages", String.join(",", pages)).apply();
    }

    static final List<String> DEFAULT_STACK_PAGES = java.util.Collections.unmodifiableList(
            Arrays.asList("WEATHER", "GAME", "DATE", "-PRAYER"));

    /** How the prayer times are reckoned ({@link PrayerTimes.Method} name); null: ISNA. */
    String prayerMethod() {
        return prefs.getString("prayer_method", null);
    }

    void setPrayerMethod(String method) {
        prefs.edit().putString("prayer_method", method).apply();
    }

    /** Asr by the Hanafi reckoning (a shadow twice its height) rather than the standard one. */
    boolean prayerHanafi() {
        return prefs.getBoolean("prayer_hanafi", false);
    }

    void setPrayerHanafi(boolean on) {
        prefs.edit().putBoolean("prayer_hanafi", on).apply();
    }

    /**
     * The teams followed, as "league:ABBR" (see {@link Sports}), chosen in Home Screen settings, Sports Teams; null until
     * then (apps.json's, or Glass Home's own, are used).
     */
    List<String> followedTeams() {
        if (!prefs.contains("teams")) return null;
        String s = prefs.getString("teams", "");
        return s.isEmpty() ? new ArrayList<>() : new ArrayList<>(Arrays.asList(s.split(",")));
    }

    void setFollowedTeams(List<String> teams) {
        prefs.edit().putString("teams", String.join(",", teams)).apply();
    }

    /** Whether the remote's Home button brings up Glass Home (on) or leaves Amazon's home screen (off). */
    boolean homeButtonOpensGlassHome() {
        return prefs.getBoolean("home_button", true);
    }

    void setHomeButtonOpensGlassHome(boolean on) {
        prefs.edit().putBoolean("home_button", on).apply();
    }

    /** When the sleep timer goes off (ms since the epoch), or 0 when it is off. */
    long sleepAt() {
        return prefs.getLong("sleep_at", 0L);
    }

    void setSleepAt(long millis) {
        prefs.edit().putLong("sleep_at", millis).apply();
    }

    /** The apps' order as last arranged on the TV (hold Select on a tile, Move); empty until then. */
    List<String> appOrder() {
        String s = prefs.getString("app_order", "");
        return s.isEmpty() ? new ArrayList<>() : new ArrayList<>(Arrays.asList(s.split(",")));
    }

    void setAppOrder(List<String> keys) {
        prefs.edit().putString("app_order", String.join(",", keys)).apply();
    }

    /** Apps hidden from Home on the TV (hold Select on a tile, Hide from Home). */
    Set<String> hiddenApps() {
        String s = prefs.getString("hidden_apps", "");
        return s.isEmpty() ? new LinkedHashSet<>() : new LinkedHashSet<>(Arrays.asList(s.split(",")));
    }

    void setHiddenApps(Set<String> keys) {
        prefs.edit().putString("hidden_apps", String.join(",", keys)).apply();
    }

    /** Free memory and storage at the foot of Control Center; on unless turned off. */
    boolean showSystemStats() {
        return prefs.getBoolean("system_stats", true);
    }

    void setShowSystemStats(boolean on) {
        prefs.edit().putBoolean("system_stats", on).apply();
    }

    /** The Amazon apps Fire OS had turned back on when the user was last told, so each change is told once. */
    Set<String> cleanupNoticed() {
        String s = prefs.getString("cleanup_noticed", "");
        return s.isEmpty() ? new LinkedHashSet<>() : new LinkedHashSet<>(Arrays.asList(s.split(",")));
    }

    void setCleanupNoticed(Set<String> packages) {
        prefs.edit().putString("cleanup_noticed", String.join(",", packages)).apply();
    }

    /** The Amazon apps Glass Home has seen turned off: only these can be reported as turned back on. */
    Set<String> cleanupSeenOff() {
        String s = prefs.getString("cleanup_seen_off", "");
        return s.isEmpty() ? new LinkedHashSet<>() : new LinkedHashSet<>(Arrays.asList(s.split(",")));
    }

    void setCleanupSeenOff(Set<String> packages) {
        prefs.edit().putString("cleanup_seen_off", String.join(",", packages)).apply();
    }
}
