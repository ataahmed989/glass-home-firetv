package app.glasshome.launcher;

import static android.view.KeyEvent.KEYCODE_DPAD_CENTER;
import static android.view.KeyEvent.KEYCODE_DPAD_DOWN;
import static android.view.KeyEvent.KEYCODE_DPAD_LEFT;
import static android.view.KeyEvent.KEYCODE_DPAD_RIGHT;
import static android.view.KeyEvent.KEYCODE_DPAD_UP;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.Application;
import android.content.ComponentName;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.provider.Settings;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import app.glasshome.launcher.ContinueWatchingTest.FakeFirePlayer;
import app.glasshome.launcher.HomeActivity.Zone;

/**
 * The profile capsule and the settings it opens: a "Featured titles" switch (needs a TMDB
 * token) and the constant background, chosen from the five bundled images.
 */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = 30, qualifiers = "w960dp-h540dp-land-xhdpi")
public class SettingsTest {

    @Before
    public void reset() {
        FakeFirePlayer.reset();
    }

    @After
    public void restore() {
        FakeFirePlayer.reset();
    }

    @Test
    public void capsuleIsReachableAndUnavailableOptionsAreSkipped() throws Exception {
        TestHome h = new TestHome();
        h.press(KEYCODE_DPAD_UP);
        assertEquals(Zone.WEATHER, h.zone());
        h.press(KEYCODE_DPAD_UP);
        assertEquals(Zone.CAPSULE, h.zone());
        assertEquals("lands on Control Center first", ClockCapsule.CONTROL, h.capsule.item());
        h.press(KEYCODE_DPAD_RIGHT);
        assertEquals("then the avatar", Zone.CAPSULE, h.zone());
        assertEquals(ClockCapsule.PROFILE, h.capsule.item());
        h.press(KEYCODE_DPAD_RIGHT);
        assertEquals("right edge of the screen", ClockCapsule.PROFILE, h.capsule.item());

        h.press(KEYCODE_DPAD_CENTER);
        assertEquals(Zone.SETTINGS, h.zone());
        // Updates, Clear Cache and Restart first; then the TMDB key, the featured switch (no key here, so unavailable)
        // and the backgrounds
        assertEquals(HomeActivity.TMDB_ROW, h.panel.option(3).title);
        assertTrue(h.panel.option(3).enabled);
        assertEquals("Movies, TV Shows and featured titles need one", h.panel.option(3).subtitle);
        assertEquals("Inactive", h.panel.option(3).status); assertFalse(h.panel.option(3).statusOn);
        assertFalse(h.panel.option(4).enabled);
        assertEquals("Night Dunes", h.panel.option(5).title);
        assertEquals("Glow", h.panel.option(6).title);
        assertEquals("Blue Apple", h.panel.option(8).title);
        assertEquals("starts at the top, on Updates", 0, h.panel.focusedIndex());
        assertTrue(h.panel.option(5).checked);
        h.press(KEYCODE_DPAD_DOWN);
        assertEquals(1, h.panel.focusedIndex());
        h.press(KEYCODE_DPAD_DOWN);
        assertEquals("Restart Glass Home, beneath Clear Cache", 2, h.panel.focusedIndex());
        assertEquals("Restart Glass Home", h.panel.option(2).title);
        h.press(KEYCODE_DPAD_DOWN);
        assertEquals("the TMDB key, beneath Restart", 3, h.panel.focusedIndex());
        h.press(KEYCODE_DPAD_DOWN);
        assertEquals("the unavailable switch is skipped", 5, h.panel.focusedIndex());
        assertEquals("Smart Stack", h.panel.option(9).title);
        assertEquals("Glances", h.panel.option(10).title);
        assertTrue("Smart Stack is the default", h.panel.option(9).checked);
        // The Smart Stack's widgets, each a switch, then the teams to follow
        assertEquals("Location", h.panel.option(11).title);
        assertEquals("Weather", h.panel.option(12).title);
        assertEquals("Next Game", h.panel.option(13).title);
        assertEquals("Date", h.panel.option(14).title);
        assertEquals("Prayer Times", h.panel.option(15).title);
        assertTrue(h.panel.option(12).toggle && h.panel.option(12).checked);
        assertFalse("prayer times are off at first", h.panel.option(15).checked);
        assertEquals(HomeActivity.TEAMS_ROW, h.panel.option(16).title);
        assertEquals("Tiles", h.panel.option(17).title);
        assertEquals("List", h.panel.option(18).title);
        assertFalse("Sleep's permission is not granted here", h.panel.option(19).enabled);
        assertTrue("Updates, first", h.panel.option(0).action);
        int last = h.panel.optionCount() - 1;
        assertEquals(26, last);
        h.hold(KEYCODE_DPAD_DOWN, 4000, 50);
        assertEquals("a held key stops at the last option", last, h.panel.focusedIndex());
        h.press(KEYCODE_DPAD_DOWN);
        assertEquals("a fresh press goes round to the top", 0, h.panel.focusedIndex());
        h.press(KEYCODE_DPAD_UP);
        assertEquals("and back round to the bottom", last, h.panel.focusedIndex());
        h.hold(KEYCODE_DPAD_UP, 4000, 50);
        assertEquals("a held key stops at the top", 0, h.panel.focusedIndex());
        h.press(KEYCODE_DPAD_LEFT);
        assertEquals(Zone.SETTINGS, h.zone());

        h.back();
        assertEquals("Back closes Settings onto the capsule", Zone.CAPSULE, h.zone());
        h.back();
        assertEquals(Zone.GRID, h.zone());
        assertEquals(0, h.focused());
    }

    @Test
    public void theChosenBackgroundStaysBehindEveryApp() throws Exception {
        TestHome h = new TestHome();
        TestHome.settle();
        Bitmap dunes = h.stage.current().background;
        assertNotNull("Night Dunes by default", dunes);
        assertFalse(h.stage.current().isFeatured());

        h.press(KEYCODE_DPAD_UP);
        h.press(KEYCODE_DPAD_UP);
        h.press(KEYCODE_DPAD_RIGHT);
        h.press(KEYCODE_DPAD_CENTER);
        while (h.panel.focusedIndex() < 6) h.press(KEYCODE_DPAD_DOWN);
        assertEquals("Glow", h.panel.option(6).title);
        h.press(KEYCODE_DPAD_CENTER);
        TestHome.settle();
        assertTrue(h.panel.option(6).checked);
        assertFalse(h.panel.option(5).checked);
        Bitmap glow = h.stage.current().background;
        assertNotNull(glow);
        assertNotSame(dunes, glow);
        h.capture("9-settings-panel.png");

        h.back();
        h.back();
        for (int i = 0; i < 4; i++) h.press(KEYCODE_DPAD_RIGHT);   // Apple TV, after TiviMate, Netflix, Prime Video and Max
        TestHome.advance(Ui.HERO_DWELL_MS + 50);
        TestHome.settle();
        assertEquals(4, h.focused());
        assertSame("the same background behind another app", glow, h.stage.current().background);
        SharedPreferences prefs = h.activity.getSharedPreferences("home", 0);
        assertEquals("3-glow.jpg", prefs.getString("background", ""));
        h.capture("10-glow-appletv.png");
    }

    /** Once a change of background or slide has settled, the layer hidden beneath lets go of the old picture. */
    @Test
    public void theHiddenLayerLetsGoOfItsPicture() throws Exception {
        TestHome h = new TestHome();
        TestHome.settle();
        h.press(KEYCODE_DPAD_UP);
        h.press(KEYCODE_DPAD_UP);
        h.press(KEYCODE_DPAD_RIGHT);
        h.press(KEYCODE_DPAD_CENTER);
        while (h.panel.focusedIndex() < 6) h.press(KEYCODE_DPAD_DOWN);   // Glow, after the chosen Night Dunes
        h.press(KEYCODE_DPAD_CENTER);
        TestHome.advance(Ui.CONTENT_FADE_MS + 100);
        TestHome.settle();
        assertTrue(h.panel.option(6).checked);
        assertNull("the old background is let go", h.stage.hiddenSlide());

        h.back();
        h.back();
        h.injectFeaturedSlide(h.focusedKey(), "Netflix");
        TestHome.advance(Ui.CONTENT_FADE_MS + 100);
        TestHome.settle();
        assertTrue(h.stage.current().isFeatured());
        assertNull(h.stage.hiddenSlide());
        h.press(KEYCODE_DPAD_RIGHT);
        TestHome.advance(Ui.HERO_DWELL_MS + Ui.CONTENT_FADE_MS + 100);
        TestHome.settle();
        assertFalse(h.stage.current().isFeatured());
        assertNull("the featured title is let go", h.stage.hiddenSlide());
    }

    @Test
    public void featuredTitlesSwitchIsAvailableWithAToken() throws Exception {
        // A placeholder token in the app's own config: enough to enable the switch (no network needed here)
        Application app = RuntimeEnvironment.getApplication();
        JSONObject cfg;
        try (InputStream in = app.getAssets().open("apps.json")) {
            cfg = new JSONObject(Weather.read(in));
        }
        cfg.put("tmdb_api_key", "placeholder-token");
        try (FileOutputStream out = new FileOutputStream(new File(app.getExternalFilesDir(null), "apps.json"))) {
            out.write(cfg.toString().getBytes(StandardCharsets.UTF_8));
        }
        TestHome h = new TestHome();
        h.press(KEYCODE_DPAD_UP);
        h.press(KEYCODE_DPAD_UP);
        h.press(KEYCODE_DPAD_RIGHT);
        h.press(KEYCODE_DPAD_CENTER);
        assertEquals("Select to change it", h.panel.option(3).subtitle);
        assertEquals("Active", h.panel.option(3).status); assertTrue(h.panel.option(3).statusOn);
        assertTrue(h.panel.option(4).enabled);
        assertTrue("on by default", h.panel.option(4).checked);
        while (h.panel.focusedIndex() < 4) h.press(KEYCODE_DPAD_DOWN);
        assertEquals(4, h.panel.focusedIndex());
        TestHome.advance(400);
        h.capture("tmdb-status-active-unfocused.png");
        h.press(KEYCODE_DPAD_CENTER);
        assertFalse(h.panel.option(4).checked);
        assertFalse(h.activity.getSharedPreferences("home", 0).getBoolean("featured", true));
        assertTrue("choosing the switch leaves the background choice alone", h.panel.option(5).checked);
    }

    /**
     * Home Button switched off, then the TV restarted and Fire OS turned the Home service off: with
     * the ADB grant that lets Glass Home turn it back on, the switch still works, and does so.
     */
    @Test
    public void theHomeButtonCanBeTurnedBackOnAfterARestart() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        shadowOf(app).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS);
        new HomeSettings(app).setHomeButtonOpensGlassHome(false);
        Settings.Secure.putString(app.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, null);
        TestHome h = new TestHome();
        h.press(KEYCODE_DPAD_UP);
        h.press(KEYCODE_DPAD_UP);
        h.press(KEYCODE_DPAD_RIGHT);
        h.press(KEYCODE_DPAD_CENTER);
        assertEquals("Home Button Opens Glass Home", h.panel.option(21).title);
        assertTrue(h.panel.option(21).enabled);
        assertFalse(h.panel.option(21).checked);
        while (h.panel.focusedIndex() < 21) h.press(KEYCODE_DPAD_DOWN);
        assertEquals(21, h.panel.focusedIndex());
        h.press(KEYCODE_DPAD_CENTER);

        assertTrue(new HomeSettings(app).homeButtonOpensGlassHome());
        assertEquals(new ComponentName(app, HomeButtonService.class).flattenToString(),
                Settings.Secure.getString(app.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES));
    }

    /** Clear Cache empties Glass Home's own cache and says how much it freed. */
    @Test
    public void clearCacheEmptiesTheCache() throws Exception {
        TestHome h = new TestHome();
        java.io.File junk = new java.io.File(new java.io.File(h.activity.getCacheDir(), "img"), "old-artwork");
        junk.getParentFile().mkdirs();
        java.nio.file.Files.write(junk.toPath(), new byte[300 * 1024]);
        h.press(KEYCODE_DPAD_UP);
        h.press(KEYCODE_DPAD_UP);
        h.press(KEYCODE_DPAD_RIGHT);
        h.press(KEYCODE_DPAD_CENTER);
        assertEquals("Clear Cache", h.panel.option(1).title);
        while (h.panel.focusedIndex() < 1) h.press(KEYCODE_DPAD_DOWN);
        h.press(KEYCODE_DPAD_CENTER);
        for (int i = 0; i < 5; i++) TestHome.settle();
        assertFalse(junk.exists());
        assertTrue("the folder stays", junk.getParentFile().isDirectory());
        assertEquals("settings stay open", Zone.SETTINGS, h.zone());
        String said = org.robolectric.shadows.ShadowToast.getTextOfLatestToast();
        assertTrue(said, said.startsWith("Cache cleared: "));
    }

    @Test
    public void restartGlassHomeClosesAndHandsOverToTheRestart() throws Exception {
        TestHome h = new TestHome();
        h.press(KEYCODE_DPAD_UP);
        h.press(KEYCODE_DPAD_UP);
        h.press(KEYCODE_DPAD_RIGHT);
        h.press(KEYCODE_DPAD_CENTER);
        while (h.panel.focusedIndex() < 2) h.press(KEYCODE_DPAD_DOWN);
        assertEquals(HomeActivity.RESTART_ROW, h.panel.option(2).title);
        h.press(KEYCODE_DPAD_CENTER);
        android.content.Intent started = org.robolectric.Shadows.shadowOf(h.activity).getNextStartedActivity();
        assertNotNull(started);
        assertEquals(RestartActivity.class.getName(), started.getComponent().getClassName());
        assertEquals(android.os.Process.myPid(), started.getIntExtra(RestartActivity.EXTRA_PID, -1));
        assertTrue("Glass Home closes for the restart", h.activity.isFinishing());
    }

    // ---- FirePlayer's profiles ----------------------------------------------------------------

    private static final long MIN = 60_000L;

    /**
     * FirePlayer with {@code profiles} ("id:Name", the first one first; none: a FirePlayer without profiles), one film
     * on the first profile's list and one on the second's.
     */
    private static void withFirePlayer(String... profiles) {
        long t = Fixtures.RECORDED_AT;
        FakeFirePlayer.rows.add(new Object[] {"m1", "movie", "Sacrifice", 2026, 0, 0, null, 1284186, 28 * MIN, 100 * MIN, t});
        FakeFirePlayer.profileRows.put("2", Collections.synchronizedList(new ArrayList<>(Collections.singletonList(
                new Object[] {"p2m1", "movie", "Animals", 2026, 0, 0, null, 1236045, 10 * MIN, 106 * MIN, t}))));
        if (profiles.length > 0) {
            List<Object[]> list = new ArrayList<>();
            for (int i = 0; i < profiles.length; i++) {
                String[] p = profiles[i].split(":");
                list.add(FakeFirePlayer.profile(p[0], p[1], i == 0));
            }
            FakeFirePlayer.profiles = list;
        }
        org.robolectric.Robolectric.setupContentProvider(FakeFirePlayer.class, FirePlayer.authority(FirePlayer.V1));
    }

    /** Settings opened from the capsule, and FirePlayer's answer about its profiles arrived. */
    private static void openSettings(TestHome h) throws InterruptedException {
        h.press(KEYCODE_DPAD_UP);
        h.press(KEYCODE_DPAD_UP);
        h.press(KEYCODE_DPAD_RIGHT);
        h.press(KEYCODE_DPAD_CENTER);
        assertEquals(Zone.SETTINGS, h.zone());
        TestHome.settle();
    }

    /** Settings closed onto the capsule, and opened again from it. */
    private static void reopenSettings(TestHome h) throws InterruptedException {
        h.back();
        assertEquals(Zone.CAPSULE, h.zone());
        h.press(KEYCODE_DPAD_CENTER);
        assertEquals(Zone.SETTINGS, h.zone());
        TestHome.settle();
    }

    /** The indexes of Settings' profile rows. */
    private static List<Integer> profileRows(TestHome h) {
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < h.panel.optionCount(); i++) {
            if (h.panel.option(i).section.equals(HomeActivity.FIREPLAYER_PROFILE)) out.add(i);
        }
        return out;
    }

    private static List<String> titles(TestHome h, List<Integer> rows) {
        List<String> out = new ArrayList<>();
        for (int i : rows) out.add(h.panel.option(i).title + (h.panel.option(i).checked ? " ✓" : ""));
        return out;
    }

    private static void choose(TestHome h, int index) throws InterruptedException {
        while (h.panel.focusedIndex() < index) h.press(KEYCODE_DPAD_DOWN);
        assertEquals(index, h.panel.focusedIndex());
        h.press(KEYCODE_DPAD_CENTER);
        for (int i = 0; i < 3; i++) TestHome.settle();
    }

    private static List<String> homeRowIds(TestHome h) {
        List<String> out = new ArrayList<>();
        ShelfPage row = h.activity.homeRow();
        if (row.model() == null || row.model().shelves.isEmpty()) return out;
        for (PageModel.Card c : row.model().shelves.get(0).cards) out.add(c.id);
        return out;
    }

    private static SharedPreferences prefs() {
        return RuntimeEnvironment.getApplication().getSharedPreferences("home", 0);
    }

    @Test
    public void profileSectionHiddenWithFewerThanTwo() throws Exception {
        withFirePlayer("1:Max");
        TestHome h = new TestHome();
        TestHome.settle();
        assertEquals("never asked at start-up", 0, FakeFirePlayer.profileQueries);
        openSettings(h);
        assertEquals("asked as Settings opens", 1, FakeFirePlayer.profileQueries);
        assertTrue("one profile: nothing to choose", profileRows(h).isEmpty());
        reopenSettings(h);
        assertEquals("asked each time Settings opens", 2, FakeFirePlayer.profileQueries);
        assertTrue(profileRows(h).isEmpty());
    }

    @Test
    public void profileSectionHiddenWithAFirePlayerWithoutProfiles() throws Exception {
        withFirePlayer();
        TestHome h = new TestHome();
        openSettings(h);
        assertTrue(profileRows(h).isEmpty());
        assertEquals("no rows added for it", 26, h.panel.optionCount() - 1);
    }

    @Test
    public void profileSectionListsProfilesWithFirstCheckedByDefault() throws Exception {
        withFirePlayer("1:Max", "2:Sam", "3:Alex");
        TestHome h = new TestHome();
        openSettings(h);
        List<Integer> rows = profileRows(h);
        assertEquals(Arrays.asList("Max ✓", "Sam", "Alex"), titles(h, rows));
        assertEquals("FIREPLAYER", SettingsPanel.groupOf(HomeActivity.FIREPLAYER_PROFILE));
        assertEquals("beside Continue Watching on Home", "Continue Watching on Home",
                h.panel.option(rows.get(rows.size() - 1) + 1).title);
        assertEquals("focus stays where Settings opened", 0, h.panel.focusedIndex());
        for (int i : rows) assertTrue(h.panel.option(i).subtitle.isEmpty());
        while (h.panel.focusedIndex() < rows.get(0)) h.press(KEYCODE_DPAD_DOWN);
        h.capture("settings-fireplayer-profiles.png");
    }

    @Test
    public void choosingAProfileSavesRefreshesAndDoesNotChangeBackground() throws Exception {
        withFirePlayer("1:Max", "2:Sam");
        TestHome h = new TestHome();
        TestHome.settle();
        Bitmap background = h.stage.current().background;
        openSettings(h);
        List<Integer> rows = profileRows(h);
        int asked = FakeFirePlayer.queries;
        choose(h, rows.get(1));
        assertEquals("2", prefs().getString("fireplayer_profile", null));
        assertEquals(Arrays.asList("Max", "Sam ✓"), titles(h, rows));
        assertTrue("its list asked for", FakeFirePlayer.queries > asked);
        assertEquals("2", FakeFirePlayer.askedProfiles.get(FakeFirePlayer.askedProfiles.size() - 1));
        assertEquals("its cards on Home", Collections.singletonList("p2m1"), homeRowIds(h));
        assertFalse("the background stays", prefs().contains("background"));
        assertSame(background, h.stage.current().background);
        assertEquals(Zone.SETTINGS, h.zone());
    }

    @Test
    public void choosingFirstRemovesThePref() throws Exception {
        new HomeSettings(RuntimeEnvironment.getApplication()).setFireplayerProfile("2");
        withFirePlayer("1:Max", "2:Sam");
        TestHome h = new TestHome();
        openSettings(h);
        List<Integer> rows = profileRows(h);
        assertEquals(Arrays.asList("Max", "Sam ✓"), titles(h, rows));
        choose(h, rows.get(0));
        assertFalse(prefs().contains("fireplayer_profile"));
        assertNull("the first asked for as before profiles",
                FakeFirePlayer.askedProfiles.get(FakeFirePlayer.askedProfiles.size() - 1));
        assertEquals(Collections.singletonList("m1"), homeRowIds(h));
    }

    @Test
    public void unlistedSavedProfileFallsBackToFirst() throws Exception {
        new HomeSettings(RuntimeEnvironment.getApplication()).setFireplayerProfile("7");
        withFirePlayer("1:Max", "2:Sam");
        TestHome h = new TestHome();
        openSettings(h);
        assertEquals(Arrays.asList("Max ✓", "Sam"), titles(h, profileRows(h)));
        assertFalse("a profile FirePlayer no longer has is let go", prefs().contains("fireplayer_profile"));
    }

    @Test
    public void noAnswerOrOldFirePlayerKeepsTheSavedProfile() throws Exception {
        new HomeSettings(RuntimeEnvironment.getApplication()).setFireplayerProfile("2");
        withFirePlayer();
        FakeFirePlayer.failingProfiles = true;
        TestHome h = new TestHome();
        openSettings(h);
        assertEquals("no answer", 1, FakeFirePlayer.profileQueries);
        assertTrue(profileRows(h).isEmpty());
        assertEquals("2", prefs().getString("fireplayer_profile", null));

        // An older FirePlayer: none listed, which isn't a real answer either
        FakeFirePlayer.failingProfiles = false;
        reopenSettings(h);
        assertTrue(profileRows(h).isEmpty());
        assertEquals("2", prefs().getString("fireplayer_profile", null));

        // A list without the first profile isn't a real answer
        FakeFirePlayer.profiles = Collections.singletonList(FakeFirePlayer.profile("3", "Alex", false));
        reopenSettings(h);
        assertEquals("2", prefs().getString("fireplayer_profile", null));
    }
}
