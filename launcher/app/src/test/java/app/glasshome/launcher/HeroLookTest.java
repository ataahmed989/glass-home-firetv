package app.glasshome.launcher;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Looper;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowChoreographer;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** The hero's info pods and buttons, as FirePlayer has them: what the pods say, and how a button takes focus. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = 30, qualifiers = "w960dp-h540dp-land-xhdpi")
public class HeroLookTest {
    /**
     * Frames at 60 Hz that come only as the test moves the clock on (by default Robolectric runs an animation's frames
     * one after another, moving its clock itself), so what a glide does frame by frame can be followed.
     */
    @Before
    public void framesAt60Hz() {
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
    }

    private static HeroLook.Pod plain(String t) {
        return new HeroLook.Pod(t, HeroLook.Pod.PLAIN);
    }

    @Test
    public void aFilmsPodsComeFromItsFieldsInFirePlayersOrder() {
        Tmdb.Title t = new Tmdb.Title(1, false, "Film", "", null, null, "2026-03-04", new int[] {28, 35, 18});
        t.certification = "PG-13";
        t.vote = 7.84;
        t.minutes = 127;
        assertEquals(Arrays.asList(plain("2026"), new HeroLook.Pod("PG-13", HeroLook.Pod.BADGE), plain("Action"),
                plain("Comedy"), new HeroLook.Pod("7.8", HeroLook.Pod.STAR), plain("2h 7m")), HeroLook.pods(t));
    }

    @Test
    public void aSeriesShowsItsSeasonsAndLeavesOutWhatItLacks() {
        Tmdb.Title t = new Tmdb.Title(2, true, "Series", "", null, null, "2024-01-01", new int[] {18, 80, 9648});
        t.seasons = 3;
        assertEquals(Arrays.asList(plain("2024"), plain("Drama"), plain("Crime"), plain("3 Seasons")), HeroLook.pods(t));
        t.seasons = 1;
        t.vote = 6.0;
        assertEquals("[2024, Drama, Crime, ★ 6.0, 1 Season]", HeroLook.pods(t).toString());
    }

    @Test
    public void aFeaturedTitleOnHome() {
        FeaturedTitles.Title t = new FeaturedTitles.Title("Show", "2026", "Series", "", "/b.jpg", new int[] {18}, 7.44);
        assertEquals("[2026, Series, Drama, ★ 7.4]", HeroLook.pods(t).toString());
        FeaturedTitles.Title bare = new FeaturedTitles.Title("Show", "2026", "Series", "", "/b.jpg");
        assertEquals("[2026, Series]", HeroLook.pods(bare).toString());
    }

    @Test
    public void aGameShowsLiveInRedThenLeagueClockAndChannels() {
        Sports.Game g = new Sports.Game();
        g.league = new Sports.League("nba", "basketball/nba", "NBA", false);
        g.state = "in";
        g.status = "Q3 4:12";
        g.networks.addAll(Arrays.asList("ESPN", "ABC", "TNT"));
        List<HeroLook.Pod> pods = HeroLook.pods(g);
        assertEquals(new HeroLook.Pod("LIVE", HeroLook.Pod.LIVE), pods.get(0));
        assertEquals("only two channels", "[LIVE, NBA, Q3 4:12, ESPN, ABC]", pods.toString());

        g.state = "post";
        g.status = "";
        g.note = "Game 7";
        assertEquals("[NBA, Final, ESPN, ABC, Game 7]", HeroLook.pods(g).toString());
    }

    @Test
    public void lengthsAndScoresAreWrittenAsFirePlayerWritesThem() {
        assertEquals("2h 7m", HeroLook.runtime(127));
        assertEquals("45m", HeroLook.runtime(45));
        assertEquals("2h", HeroLook.runtime(120));
        assertEquals("8.0", HeroLook.rating(7.96));
    }

    @Test
    public void onlyWholePodsFit() {
        float[] w = {100, 100, 100};
        assertEquals(3, HeroLook.fit(w, 3, 10, 320));
        assertEquals("the one that would cross the end goes", 2, HeroLook.fit(w, 3, 10, 319));
        assertEquals(0, HeroLook.fit(w, 3, 10, 99));

        // Drawn, the pods shown fit their room whole
        HeroLook look = new HeroLook(RuntimeEnvironment.getApplication());
        List<HeroLook.Pod> pods = Arrays.asList(plain("2026"), new HeroLook.Pod("PG-13", HeroLook.Pod.BADGE),
                plain("Action"), plain("Comedy"), new HeroLook.Pod("7.8", HeroLook.Pod.STAR), plain("2h 7m"));
        Canvas c = new Canvas(Bitmap.createBitmap(1920, 100, Bitmap.Config.ARGB_8888));
        float room = look.podWidth(pods.get(0)) + Ui.px(HeroLook.POD_GAP) + look.podWidth(pods.get(1)) + Ui.px(HeroLook.POD_GAP)
                + look.podWidth(pods.get(2)) / 2f;
        assertEquals(2, look.drawPods(c, pods, 0, 0, room));
        assertEquals(pods.size(), look.drawPods(c, pods, 0, 0, Ui.px(1000)));
    }

    @Test
    public void aButtonTakesFocusOver140msFromWhereverItIs() {
        AtomicInteger redraws = new AtomicInteger();
        HeroLook.PillFocus focus = new HeroLook.PillFocus(redraws::incrementAndGet);
        focus.focus(1, true);
        assertEquals(1, focus.focused());
        assertEquals("not lit at once", 0f, focus.level(1), 0.01f);
        advance(70);
        float half = focus.level(1);
        assertTrue("partway at 70 ms: " + half, half > 0.3f && half < 1f);
        assertEquals(0f, focus.level(0), 0f);

        // Focus moves on mid-way: each button carries on from where it is, nothing jumps
        focus.focus(0, true);
        assertEquals(half, focus.level(1), 0.02f);
        advance(160);
        assertFalse(focus.animating());
        assertEquals(1f, focus.level(0), 0f);
        assertEquals(0f, focus.level(1), 0f);
        assertTrue("each step drew the hero again", redraws.get() > 4);

        // Without animation, at once
        focus.focus(-1, false);
        assertEquals(0f, focus.level(0), 0f);
        assertEquals(-1, focus.focused());
    }

    private static void advance(long ms) {
        for (long t = 0; t < ms; t += 10) shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10));
    }
}
