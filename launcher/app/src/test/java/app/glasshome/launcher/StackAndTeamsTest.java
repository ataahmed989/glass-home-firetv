package app.glasshome.launcher;

import static android.view.KeyEvent.KEYCODE_DPAD_CENTER;
import static android.view.KeyEvent.KEYCODE_DPAD_DOWN;
import static android.view.KeyEvent.KEYCODE_DPAD_RIGHT;
import static android.view.KeyEvent.KEYCODE_DPAD_UP;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.content.Intent;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import app.glasshome.launcher.HomeActivity.Zone;
import app.glasshome.launcher.WidgetPanel.Kind;

/**
 * Home Screen settings › Smart Stack (which widgets, in what order, prayer times among them) and Sports Teams, and
 * Sports' "Open FirePlayer". Times and scores are the recorded ones of 20 October 2026.
 */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = 30, qualifiers = "w960dp-h540dp-land-xhdpi")
public class StackAndTeamsTest {

    private static TestHome home() throws Exception {
        Fixtures.install();
        TestHome h = TestHome.withTmdb();
        h.loadSampleWeather();
        for (int i = 0; i < 200 && h.weather.game() == null; i++) {
            Thread.sleep(25);
            TestHome.idle();
        }
        return h;
    }

    private static void openSettings(TestHome h) throws Exception {
        h.press(KEYCODE_DPAD_UP);
        h.press(KEYCODE_DPAD_UP);
        h.press(KEYCODE_DPAD_RIGHT);
        h.press(KEYCODE_DPAD_CENTER);
        assertEquals(Zone.SETTINGS, h.zone());
    }

    /** Down to the row titled {@code title} (in {@code section} when given). */
    private static int focusRow(TestHome h, String section, String title) throws Exception {
        for (int i = 0; i < h.panel.optionCount() + 2; i++) {
            SettingsPanel.Option o = h.panel.option(h.panel.focusedIndex());
            if (o.title.equals(title) && (section == null || section.equals(o.section))) return h.panel.focusedIndex();
            h.press(KEYCODE_DPAD_DOWN);
        }
        throw new AssertionError("no row " + title);
    }

    private static HomeSettings settings(TestHome h) {
        return new HomeSettings(h.activity);
    }

    @Test
    public void widgetsStartAsBeforeWithPrayerTimesOff() throws Exception {
        TestHome h = home();
        assertEquals(Arrays.asList(Kind.WEATHER, Kind.GAME, Kind.DATE), h.weather.order());
        assertEquals("the weather's second square fills the fourth glance",
                Arrays.asList(Kind.WEATHER, Kind.SUN, Kind.GAME, Kind.DATE), h.weather.glances());
        openSettings(h);
        int weather = focusRow(h, HomeActivity.STACK_SECTION, "Weather");
        assertTrue(h.panel.option(weather).toggle && h.panel.option(weather).checked);
        assertTrue(h.panel.option(weather + 1).checked);
        assertTrue(h.panel.option(weather + 2).checked);
        assertEquals("Prayer Times", h.panel.option(weather + 3).title);
        assertFalse("off at first", h.panel.option(weather + 3).checked);
        h.capture("settings-stack-pages.png");
    }

    @Test
    public void prayerTimesTurnOnTakeTheSunsGlanceAndAreKept() throws Exception {
        TestHome h = home();
        openSettings(h);
        int prayer = focusRow(h, HomeActivity.STACK_SECTION, "Prayer Times");
        h.press(KEYCODE_DPAD_CENTER);
        assertTrue(h.panel.option(prayer).checked);
        assertEquals("its reckoning's rows come in under it", HomeActivity.METHOD_ROW, h.panel.option(prayer + 1).title);
        assertEquals(HomeActivity.ASR_ROW, h.panel.option(prayer + 2).title);
        assertEquals(Arrays.asList(Kind.WEATHER, Kind.GAME, Kind.DATE, Kind.PRAYER), h.weather.order());
        assertEquals("four widgets on: prayer times take the sun's square",
                Arrays.asList(Kind.WEATHER, Kind.GAME, Kind.DATE, Kind.PRAYER), h.weather.glances());
        assertTrue(h.weather.stackPages().contains(Kind.PRAYER));
        assertEquals(Arrays.asList("WEATHER", "GAME", "DATE", "PRAYER"), settings(h).stackPages());
        h.capture("settings-prayer.png");

        // Calculation goes round its methods
        h.press(KEYCODE_DPAD_DOWN);
        h.press(KEYCODE_DPAD_CENTER);
        assertEquals("MWL", settings(h).prayerMethod());
        h.back();
        h.back();

        // Up to the stack and round to the prayer page
        h.press(KEYCODE_DPAD_UP);
        assertEquals(Zone.WEATHER, h.zone());
        for (int i = 0; i < 4 && h.weather.focusedKind() != Kind.PRAYER; i++) h.press(KEYCODE_DPAD_RIGHT);
        assertEquals(Kind.PRAYER, h.weather.focusedKind());
        h.capture("widgets-stack-prayer.png");
        // Its list of times keeps clear of the page dots beside it, however many pages there are
        int w = h.weather.getWidth(), ht = h.weather.getHeight();
        android.graphics.RectF times = WidgetPanel.prayerPanel(w, new android.graphics.RectF());
        assertEquals("the same margin each side", times.left, w - times.right, 0.5f);
        for (int pages = 2; pages <= 4; pages++) {
            android.graphics.RectF dots = WidgetPanel.dotsBounds(pages, w, ht, new android.graphics.RectF());
            assertTrue(pages + " pages: dots overlap the times", dots.left - times.right >= Ui.px(10));
        }
        h.press(KEYCODE_DPAD_CENTER);
        assertEquals("nothing opens from it: it is all on its face", Zone.WEATHER, h.zone());
    }

    @Test
    public void oneWidgetAlwaysStaysOn() throws Exception {
        TestHome h = home();
        openSettings(h);
        int weather = focusRow(h, HomeActivity.STACK_SECTION, "Weather");
        h.press(KEYCODE_DPAD_CENTER);
        h.press(KEYCODE_DPAD_DOWN);
        h.press(KEYCODE_DPAD_CENTER);
        h.press(KEYCODE_DPAD_DOWN);
        h.press(KEYCODE_DPAD_CENTER);
        assertFalse(h.panel.option(weather).checked);
        assertFalse(h.panel.option(weather + 1).checked);
        assertTrue("the last one on can't be turned off", h.panel.option(weather + 2).checked);
        assertEquals(Collections.singletonList(Kind.DATE), h.weather.order());
    }

    @Test
    public void holdingSelectLiftsAWidgetToMoveIt() throws Exception {
        TestHome h = home();
        openSettings(h);
        int weather = focusRow(h, HomeActivity.STACK_SECTION, "Weather");
        h.hold(KEYCODE_DPAD_CENTER, HomeActivity.TILE_HOLD_MS + 100, 50);
        assertTrue(h.panel.isMoving());
        h.capture("settings-stack-moving.png");
        h.press(KEYCODE_DPAD_DOWN);
        h.press(KEYCODE_DPAD_DOWN);
        assertEquals("Weather", h.panel.option(weather + 2).title);
        assertEquals(weather + 2, h.panel.focusedIndex());
        h.press(KEYCODE_DPAD_DOWN);
        h.press(KEYCODE_DPAD_DOWN);
        assertEquals("it stays among the widgets", "Weather", h.panel.option(weather + 3).title);
        h.press(KEYCODE_DPAD_CENTER);
        assertFalse("Select puts it down", h.panel.isMoving());
        assertEquals(Arrays.asList("GAME", "DATE", "-PRAYER", "WEATHER"), settings(h).stackPages());
        assertEquals(Arrays.asList(Kind.GAME, Kind.DATE, Kind.WEATHER), h.weather.order());
        h.back();
        assertEquals("Back closes Settings once nothing is lifted", Zone.CAPSULE, h.zone());
    }

    @Test
    public void sportsTeamsAreFollowedLeagueByLeague() throws Exception {
        TestHome h = home();
        openSettings(h);
        focusRow(h, HomeActivity.SPORTS_SECTION, HomeActivity.TEAMS_ROW);
        h.press(KEYCODE_DPAD_CENTER);
        assertEquals(Zone.TEAMS, h.zone());
        TeamsWindow teams = TestHome.find(h.activity.getWindow().getDecorView(), TeamsWindow.class);
        assertNull("the leagues first", teams.league());
        TestHome.settleImages();
        h.capture("teams-1-leagues.png");

        // NBA, top left; its teams are written in, so they're there at once
        h.press(KEYCODE_DPAD_CENTER);
        assertEquals("nba", teams.league());
        assertFalse(teams.loading());
        h.press(KEYCODE_DPAD_RIGHT);   // Celtics
        h.press(KEYCODE_DPAD_CENTER);
        assertTrue(teams.followed().contains("nba:BOS"));
        assertTrue("kept at once", settings(h).followedTeams().contains("nba:BOS"));
        TestHome.settleImages();
        h.capture("teams-2-nba.png");
        h.press(KEYCODE_DPAD_CENTER);
        assertFalse("Select again unfollows", teams.followed().contains("nba:BOS"));
        h.press(KEYCODE_DPAD_CENTER);

        h.back();
        assertNull("Back to the leagues", teams.league());
        assertEquals("on the league it came from", 0, teams.focusedIndex());

        // The national teams, bottom row
        h.press(KEYCODE_DPAD_UP);
        assertEquals("a fresh press round to the bottom", 9, teams.focusedIndex());
        h.press(KEYCODE_DPAD_RIGHT);
        assertEquals(10, teams.focusedIndex());
        h.press(KEYCODE_DPAD_CENTER);
        assertEquals(Sports.INTL, teams.league());
        h.press(KEYCODE_DPAD_CENTER);   // USA
        assertTrue(teams.followed().contains("intl:USA"));

        h.back();
        h.back();
        assertEquals("closed onto Settings", Zone.SETTINGS, h.zone());
        List<String> kept = settings(h).followedTeams();
        assertTrue(kept.contains("nba:BOS"));
        assertTrue(kept.contains("intl:USA"));
        for (String t : Sports.DEFAULT_TEAMS) assertTrue("what was followed before is kept: " + t, kept.contains(t));
        String summary = h.panel.option(h.panel.focusedIndex()).subtitle;
        assertTrue(summary, summary.contains("followed"));
        assertTrue("following a national team brings in its competitions", Sports.followsNational(kept));
    }

    @Test
    public void gamesOnTvOfferFirePlayersLiveTv() throws Exception {
        Sports.Game g = new Sports.Game();
        g.networks.add("ESPN");
        Map<String, String> labels = Collections.singletonMap("ar.tvplayer.tv", "TiviMate");
        Set<String> both = new HashSet<>(Arrays.asList("app.fireplayer", "ar.tvplayer.tv"));
        List<PageModel.Action> actions = Sports.watchActions(g, both, labels);
        assertEquals(1, actions.size());
        assertEquals("Open FirePlayer", actions.get(0).label);
        assertEquals(Sports.FIREPLAYER_LIVE, actions.get(0).appKey);
        List<PageModel.Action> tivimate = Sports.watchActions(g, Collections.singleton("ar.tvplayer.tv"), labels);
        assertEquals("without FirePlayer, TiviMate as before", "Open TiviMate", tivimate.get(0).label);

        TestHome h = home();
        PageModel.Feature f = new PageModel.Feature();
        h.activity.onAction(null, f, actions.get(0));
        Intent started = shadowOf(h.activity).getNextStartedActivity();
        assertNotNull(started);
        assertEquals("app.fireplayer", started.getComponent().getPackageName());
        assertEquals(HomeActivity.FIREPLAYER_LIVE_TAB, started.getStringExtra(HomeActivity.FIREPLAYER_TAB));
        assertTrue((started.getFlags() & Intent.FLAG_ACTIVITY_CLEAR_TOP) != 0);
    }
}
