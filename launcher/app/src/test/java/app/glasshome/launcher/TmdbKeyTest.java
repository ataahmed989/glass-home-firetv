package app.glasshome.launcher;

import static android.view.KeyEvent.KEYCODE_DPAD_CENTER;
import static android.view.KeyEvent.KEYCODE_DPAD_DOWN;
import static android.view.KeyEvent.KEYCODE_DPAD_RIGHT;
import static android.view.KeyEvent.KEYCODE_DPAD_UP;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.view.inputmethod.EditorInfo;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowToast;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import app.glasshome.launcher.HomeActivity.Zone;

/**
 * Home Screen settings: the TMDB API key typed or pasted on the TV (checked with TMDB, kept in a file of its own), and
 * the list's glide and wrap-around.
 */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = 30, qualifiers = "w960dp-h540dp-land-xhdpi")
public class TmdbKeyTest {
    /** Stand-ins for keys, of each kind (a v3 key is 32 characters, a v4 token far longer). */
    private static final String V3 = "0123456789abcdef0123456789abcdef";
    private static final String V4 = "eyJhbGciOiJIUzI1NiJ9.stand-in-read-access-token-long-enough-for-a-bearer.0000";

    private final List<String> asked = new ArrayList<>();
    private final List<String> bearers = new ArrayList<>();

    /** TMDB answering the key check with {@code code} (0: TMDB can't be reached); everything else as recorded. */
    private void tmdbAnswers(int code) {
        Net.Fetcher recorded = Net.fetcher;
        Net.fetcher = (url, bearer) -> {
            if (!url.startsWith(Tmdb.API + "configuration")) return recorded.get(url, bearer);
            asked.add(url);
            bearers.add(bearer);
            if (code == 0) throw new IOException("no network");
            if (code / 100 != 2) throw new Net.HttpError(code, "api.themoviedb.org");
            return "{\"images\":{}}".getBytes(StandardCharsets.UTF_8);
        };
    }

    private static File keyFile() {
        return new File(RuntimeEnvironment.getApplication().getFilesDir(), "tmdb_api_key");
    }

    private static String savedKey() throws IOException {
        return new String(Files.readAllBytes(keyFile().toPath()), StandardCharsets.UTF_8);
    }

    private static TmdbKeyWindow window(TestHome h) {
        return TestHome.find(h.activity.getWindow().getDecorView(), TmdbKeyWindow.class);
    }

    private static void openSettings(TestHome h) throws InterruptedException {
        h.press(KEYCODE_DPAD_UP);
        h.press(KEYCODE_DPAD_UP);
        h.press(KEYCODE_DPAD_RIGHT);   // from Control Center to the avatar
        h.press(KEYCODE_DPAD_CENTER);
        assertEquals(Zone.SETTINGS, h.zone());
    }

    /** Settings open, down to the key's row, and Select. */
    private static TmdbKeyWindow openKeyWindow(TestHome h) throws InterruptedException {
        openSettings(h);
        while (h.panel.focusedIndex() < 3) h.press(KEYCODE_DPAD_DOWN);
        assertEquals(HomeActivity.TMDB_ROW, h.panel.option(3).title);
        h.press(KEYCODE_DPAD_CENTER);
        assertEquals(Zone.KEY, h.zone());
        return window(h);
    }

    @Test
    public void aKeyTypedInSettingsIsCheckedSavedAndUsed() throws Exception {
        TestHome h = new TestHome();
        tmdbAnswers(200);
        TmdbKeyWindow w = openKeyWindow(h);
        assertTrue("typing goes straight into the field", w.field().hasFocus());
        assertEquals(0, w.focusedIndex());
        assertArrayEquals("no key yet, so nothing to remove",
                new String[] {TmdbKeyWindow.SAVE, TmdbKeyWindow.CANCEL}, w.buttons());
        assertEquals("the keyboard's Done saves", EditorInfo.IME_ACTION_DONE,
                w.field().getImeOptions() & EditorInfo.IME_MASK_ACTION);
        TestHome.settle();
        h.capture("tmdb-key-window.png");

        // Pasted from TMDB's page, with its "Bearer " and a line break
        w.type("  Bearer " + V4 + "\n");
        h.press(KEYCODE_DPAD_DOWN);
        assertEquals("Save", 1, w.focusedIndex());
        h.press(KEYCODE_DPAD_CENTER);
        for (int i = 0; i < 3; i++) TestHome.settle();

        assertEquals("checked once with TMDB", 1, asked.size());
        assertEquals("a long token goes as a bearer header", V4, bearers.get(0));
        assertFalse("never in the address", asked.get(0).contains(V4));
        assertEquals("kept tidied, in its own file", V4, savedKey());
        assertFalse("apps.json is left alone", new File(RuntimeEnvironment.getApplication().getFilesDir(), "apps.json").exists());
        assertEquals("TMDB key saved", ShadowToast.getTextOfLatestToast());
        assertEquals("back in Settings", Zone.SETTINGS, h.zone());
        assertEquals("on the key's row", 3, h.panel.focusedIndex());
        assertEquals("Select to change it", h.panel.option(3).subtitle);
        assertEquals("Active", h.panel.option(3).status); assertTrue(h.panel.option(3).statusOn);
        TestHome.advance(400);
        h.capture("tmdb-status-active.png");
        assertTrue("the featured switch can be used now", h.panel.option(4).enabled);
        assertEquals("", h.panel.option(4).subtitle);
        assertEquals("let go of", "", w.typed());

        // And it's what Glass Home uses from now on, after a restart too
        assertEquals(V4, HomeConfig.load(h.activity).tmdbApiKey);
    }

    @Test
    public void aShortKeyGoesInTheAddressAndTheKeyboardsDoneSaves() throws Exception {
        TestHome h = new TestHome();
        tmdbAnswers(200);
        TmdbKeyWindow w = openKeyWindow(h);
        w.type("\"" + V3 + "\"");
        w.field().onEditorAction(EditorInfo.IME_ACTION_DONE);
        for (int i = 0; i < 3; i++) TestHome.settle();
        assertEquals(1, asked.size());
        assertTrue("a v3 key goes as api_key", asked.get(0).contains("api_key=" + V3));
        assertEquals(null, bearers.get(0));
        assertEquals(V3, savedKey());
        assertEquals(Zone.SETTINGS, h.zone());
    }

    @Test
    public void aKeyTmdbTurnsDownStaysToBePutRight() throws Exception {
        TestHome h = new TestHome();
        tmdbAnswers(401);
        TmdbKeyWindow w = openKeyWindow(h);
        w.type(V3);
        h.press(KEYCODE_DPAD_DOWN);
        h.press(KEYCODE_DPAD_CENTER);
        for (int i = 0; i < 3; i++) TestHome.settle();
        assertEquals("still in the window", Zone.KEY, h.zone());
        assertEquals("TMDB didn't accept that key. Check it and try again", w.status());
        assertEquals("what was typed stays", V3, w.typed());
        assertFalse("nothing kept", keyFile().exists());
        assertFalse(w.busy());
        h.capture("tmdb-key-refused.png");
        h.back();
        assertEquals("Back cancels, back to Settings", Zone.SETTINGS, h.zone());
        assertEquals(3, h.panel.focusedIndex());
        assertEquals("Movies, TV Shows and featured titles need one", h.panel.option(3).subtitle);
        assertEquals("Inactive", h.panel.option(3).status); assertFalse(h.panel.option(3).statusOn);
        TestHome.advance(400);
        h.capture("tmdb-status-inactive.png");
    }

    @Test
    public void withTmdbOutOfReachTheKeyIsKeptAnyway() throws Exception {
        TestHome h = new TestHome();
        tmdbAnswers(0);
        TmdbKeyWindow w = openKeyWindow(h);
        w.type(V3);
        h.press(KEYCODE_DPAD_DOWN);
        h.press(KEYCODE_DPAD_CENTER);
        for (int i = 0; i < 3; i++) TestHome.settle();
        assertEquals(V3, savedKey());
        assertEquals("TMDB key saved. TMDB couldn't be reached to check it", ShadowToast.getTextOfLatestToast());
        assertEquals(Zone.SETTINGS, h.zone());
    }

    @Test
    public void nothingTypedOrTooShortIsntSent() throws Exception {
        TestHome h = new TestHome();
        tmdbAnswers(200);
        TmdbKeyWindow w = openKeyWindow(h);
        h.press(KEYCODE_DPAD_DOWN);
        h.press(KEYCODE_DPAD_CENTER);
        assertEquals("Type or paste the key first", w.status());
        w.type("abc");
        h.press(KEYCODE_DPAD_CENTER);
        assertEquals("That's too short for a TMDB key", w.status());
        assertTrue(asked.isEmpty());
        assertEquals(Zone.KEY, h.zone());
    }

    @Test
    public void aSavedKeyCanBeReplacedNotRemoved() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        HomeConfig.saveTmdbKey(app, V3);
        TestHome h = new TestHome();
        tmdbAnswers(200);
        TmdbKeyWindow w = openKeyWindow(h);
        assertEquals("never shows the saved key", "", w.typed());
        assertArrayEquals("a key, once saved, stays: a new one replaces it",
                new String[] {TmdbKeyWindow.SAVE, TmdbKeyWindow.CANCEL}, w.buttons());
        h.press(KEYCODE_DPAD_DOWN);
        h.press(KEYCODE_DPAD_RIGHT);
        assertEquals("Cancel", 2, w.focusedIndex());
        h.press(KEYCODE_DPAD_RIGHT);
        assertEquals("stops at the last button", 2, w.focusedIndex());
        h.press(KEYCODE_DPAD_CENTER);
        assertEquals("Cancel leaves it be", V3, savedKey());
        assertEquals(Zone.SETTINGS, h.zone());

        openKeyWindowAgain(h);
        w.type(V4);
        h.press(KEYCODE_DPAD_DOWN);
        h.press(KEYCODE_DPAD_CENTER);
        for (int i = 0; i < 3; i++) TestHome.settle();
        assertEquals("the new one in its place", V4, savedKey());
        assertEquals(V4, HomeConfig.load(h.activity).tmdbApiKey);
        assertEquals(Zone.SETTINGS, h.zone());
        assertEquals("Select to change it", h.panel.option(3).subtitle);
        assertEquals("Active", h.panel.option(3).status); assertTrue(h.panel.option(3).statusOn);
    }

    private static void openKeyWindowAgain(TestHome h) throws InterruptedException {
        assertEquals(3, h.panel.focusedIndex());
        h.press(KEYCODE_DPAD_CENTER);
        assertEquals(Zone.KEY, h.zone());
    }

    @Test
    public void menuClosesTheKeyWindowAndSettings() throws Exception {
        TestHome h = new TestHome();
        TmdbKeyWindow w = openKeyWindow(h);
        w.type(V3);
        h.menu();
        assertFalse(w.isOpen());
        assertFalse(h.panel.isOpen());
        assertEquals(Zone.TABS, h.zone());
        assertFalse(keyFile().exists());
    }

    @Test
    public void cleanKeyTakesWhatTmdbsPageShows() {
        assertEquals(V3, Tmdb.cleanKey(" " + V3 + " "));
        assertEquals(V3, Tmdb.cleanKey("api_key=" + V3));
        assertEquals(V4, Tmdb.cleanKey("Authorization: Bearer " + V4));
        assertEquals(V4, Tmdb.cleanKey("'" + V4.substring(0, 30) + "\n" + V4.substring(30) + "'"));
        assertEquals("", Tmdb.cleanKey("  \n"));
        assertEquals("", Tmdb.cleanKey(null));
    }

    // ---- The list's glide and wrap-around -------------------------------------------------------

    @Test
    public void theHighlightGlidesAndTheListKeepsItInTheMiddle() throws Exception {
        TestHome h = new TestHome();
        openSettings(h);
        TestHome.settle();
        SettingsPanel p = h.panel;
        assertEquals("starts at rest, at the top", 0f, p.scrollNow(), 0f);
        float from = p.highlightTop();
        framesAsOnATv();
        h.tap(KEYCODE_DPAD_DOWN);
        assertEquals(1, p.focusedIndex());
        assertNotEquals("on its way to the next row", from, p.highlightTarget(), 0.5f);
        assertTrue("not there at once", Math.abs(p.highlightTop() - p.highlightTarget()) > 1f);
        assertTrue(p.gliding());
        TestHome.settle();
        assertFalse("comes to rest", p.gliding());
        assertEquals(p.highlightTarget(), p.highlightTop(), 0f);
        ShadowChoreographer.setPaused(false);

        // Further down, the list scrolls to keep the focused row in the middle
        while (p.focusedIndex() < 12) h.press(KEYCODE_DPAD_DOWN);
        TestHome.settle();
        assertTrue("scrolled", p.scrollNow() > 0f);
        assertEquals(p.scrollTarget(), p.scrollNow(), 0f);
        h.capture("settings-scrolled.png");

        // Round past the end: the highlight is on the top row at once, and the list glides back up to it
        h.hold(KEYCODE_DPAD_DOWN, 4000, 50);
        assertEquals(p.optionCount() - 1, p.focusedIndex());
        TestHome.settle();
        float bottom = p.scrollNow();
        framesAsOnATv();
        h.tap(KEYCODE_DPAD_DOWN);
        assertEquals(0, p.focusedIndex());
        assertEquals("the highlight is there at once", p.highlightTarget(), p.highlightTop(), 0f);
        assertEquals("the list glides back", bottom, p.scrollNow(), 1f);
        assertEquals(0f, p.scrollTarget(), 0f);
        ShadowChoreographer.setPaused(false);
        TestHome.settle();
        assertEquals(0f, p.scrollNow(), 0f);
    }

    /** Frames come as a TV's do, one each 16 ms as the clock moves on (not all at once, moving the clock on themselves). */
    private static void framesAsOnATv() {
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
    }

    @Test
    public void heldKeysStopAtTheEnds() throws Exception {
        TestHome h = new TestHome();
        openSettings(h);
        int last = h.panel.optionCount() - 1;
        h.hold(KEYCODE_DPAD_DOWN, 4000, 50);
        assertEquals("held Down runs to the bottom and stays there", last, h.panel.focusedIndex());
        h.hold(KEYCODE_DPAD_UP, 4000, 50);
        assertEquals("held Up runs to the top and stays there", 0, h.panel.focusedIndex());
        h.press(KEYCODE_DPAD_UP);
        assertEquals("a fresh press goes round", last, h.panel.focusedIndex());
        h.press(KEYCODE_DPAD_DOWN);
        assertEquals("and back", 0, h.panel.focusedIndex());
    }

    @Test
    public void wrappingSkipsRowsThatCantBeUsed() {
        Application app = RuntimeEnvironment.getApplication();
        SettingsPanel p = new SettingsPanel(app, new Glass(false, 0xE6181A20));
        List<SettingsPanel.Option> rows = new ArrayList<>();
        rows.add(SettingsPanel.Option.toggle("A", "off", "", false, false));
        rows.add(SettingsPanel.Option.action("A", "one", ""));
        rows.add(SettingsPanel.Option.action("B", "two", ""));
        rows.add(SettingsPanel.Option.toggle("B", "off too", "", false, false));
        p.setOptions(rows, 0);
        assertEquals("starts on the first that can be used", 1, p.focusedIndex());
        assertFalse("held, it stops", p.moveFocus(-1, false));
        assertTrue(p.moveFocus(-1, true));
        assertEquals("round past the unusable ones at either end", 2, p.focusedIndex());
        assertTrue(p.moveFocus(1, true));
        assertEquals(1, p.focusedIndex());
    }

    @Test
    public void mixTurnsOneColourIntoAnother() {
        assertEquals(0xFFFFFFFF, SettingsPanel.mix(0xFFFFFFFF, 0xFF111317, 0f));
        assertEquals(0xFF111317, SettingsPanel.mix(0xFFFFFFFF, 0xFF111317, 1f));
        assertEquals(0xFF88898B, SettingsPanel.mix(0xFFFFFFFF, 0xFF111317, 0.5f));
        assertEquals("alpha too", 0x80000000, SettingsPanel.mix(0x00000000, 0xFF000000, 0.5f));
    }
}
