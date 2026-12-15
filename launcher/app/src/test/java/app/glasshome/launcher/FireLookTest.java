package app.glasshome.launcher;

import static android.view.KeyEvent.KEYCODE_DPAD_DOWN;
import static android.view.KeyEvent.KEYCODE_DPAD_RIGHT;
import static android.view.KeyEvent.KEYCODE_DPAD_UP;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowChoreographer;

import java.time.Duration;

import app.glasshome.launcher.HomeActivity.Zone;

/**
 * The heroes in FirePlayer's look: logo or name, info pods, two lines of story and pill buttons, the focused one in
 * Icy Mist with its sky rim. Renders each to screenshots/ (fire-*.png) for comparison with FirePlayer.
 */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = 30, qualifiers = "w960dp-h540dp-land-xhdpi")
public class FireLookTest {
    /**
     * From here on, frames at 60 Hz that come only as the test moves the clock on (by default Robolectric runs an
     * animation's frames one after another, moving its clock itself), so what a glide does frame by frame can be
     * followed. Set once Home is up: laying it out the first time needs Robolectric's own frames.
     */
    static void framesAt60Hz() {
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
    }

    @Test
    public void homesFeaturedButtonLightsWithFocus() throws Exception {
        TestHome h = new TestHome();
        h.press(KEYCODE_DPAD_RIGHT);
        TestHome.advance(Ui.HERO_DWELL_MS + 50);
        h.injectFeaturedSlide("com.netflix.ninja", "Netflix", new int[] {18, 80}, 7.4);
        TestHome.settle();
        assertEquals("[2026, Series, Drama, Crime, ★ 7.4]", h.stage.current().pods.toString());
        assertEquals("at rest while the apps have focus", 0f, h.stage.actionFocus(), 0f);
        h.capture("fire-home-featured-unfocused.png");

        h.press(KEYCODE_DPAD_UP);
        assertEquals(Zone.HERO, h.zone());
        assertEquals("lit once the hero has focus", 1f, h.stage.actionFocus(), 0f);
        h.capture("fire-home-featured-focused.png");

        // Leaving, it settles back over 140 ms rather than at once
        framesAt60Hz();
        h.tap(KEYCODE_DPAD_DOWN);
        int frames = 0;
        for (; frames < 30 && h.stage.actionFocus() == 1f; frames++) TestHome.advance(16);
        float mid = h.stage.actionFocus();
        assertTrue("partway a frame after focus left: " + mid, mid > 0f && mid < 1f);
        TestHome.advance(200);
        assertEquals(Zone.GRID, h.zone());
        assertEquals(0f, h.stage.actionFocus(), 0f);
    }

    @Test
    public void moviesHeroHasPodsAndPillButtons() throws Exception {
        TestHome h = TestHome.withTmdb();
        h.menu();
        h.press(KEYCODE_DPAD_RIGHT);
        h.waitForPage(HomeActivity.MOVIES);
        ShelfPage movies = h.page(HomeActivity.MOVIES);
        PageModel.Feature f = movies.currentHero();
        assertNotNull(f);
        assertTrue("pods from the title's own fields: " + f.pods, f.pods.size() >= 3);
        assertEquals("the year first", HeroLook.Pod.PLAIN, f.pods.get(0).kind);
        assertEquals("unfocused, no button is lit", 0f, movies.heroButtonFocus(0), 0f);

        h.press(KEYCODE_DPAD_DOWN);
        assertEquals(-1, movies.focusedRow());
        TestHome.settleImages();
        assertEquals(1f, movies.heroButtonFocus(0), 0f);
        h.capture("fire-movies-hero-focused.png");

        h.press(KEYCODE_DPAD_RIGHT);
        assertEquals(1, movies.focusedColumn());
        assertEquals(0f, movies.heroButtonFocus(0), 0f);
        assertEquals(1f, movies.heroButtonFocus(1), 0f);
        h.capture("fire-movies-hero-details-focused.png");
    }

    @Test
    public void sportsHeroShowsTheGameInPods() throws Exception {
        TestHome h = new TestHome();
        h.menu();
        h.tap(KEYCODE_DPAD_RIGHT);
        h.tap(KEYCODE_DPAD_RIGHT);
        h.tap(KEYCODE_DPAD_RIGHT);
        TestHome.advance(Ui.TAB_DWELL_MS + 20);
        h.waitForPage(HomeActivity.SPORTS);
        ShelfPage sports = h.page(HomeActivity.SPORTS);
        PageModel.Feature f = sports.currentHero();
        assertNotNull(f.game);
        assertEquals(HeroLook.pods(f.game), f.pods);
        h.press(KEYCODE_DPAD_DOWN);
        TestHome.settleImages();
        h.capture("fire-sports-hero-game.png");
    }

    @Test
    public void aShelfMidGlide() throws Exception {
        TestHome h = TestHome.withTmdb();
        h.menu();
        h.press(KEYCODE_DPAD_RIGHT);
        h.waitForPage(HomeActivity.MOVIES);
        ShelfPage movies = h.page(HomeActivity.MOVIES);
        h.press(KEYCODE_DPAD_DOWN);
        h.press(KEYCODE_DPAD_DOWN);
        h.press(KEYCODE_DPAD_DOWN);
        assertEquals(1, movies.focusedRow());
        TestHome.settleImages();
        framesAt60Hz();
        h.tap(KEYCODE_DPAD_RIGHT);
        h.tap(KEYCODE_DPAD_RIGHT);
        for (int f = 0; f < 9; f++) TestHome.advance(16);
        assertTrue("still gliding", movies.gliding());
        h.capture("fire-shelf-mid-glide.png");
    }
}
