package app.glasshome.launcher;

import static android.view.KeyEvent.KEYCODE_DPAD_DOWN;
import static android.view.KeyEvent.KEYCODE_DPAD_LEFT;
import static android.view.KeyEvent.KEYCODE_DPAD_RIGHT;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.graphics.RectF;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowChoreographer;

import java.time.Duration;

/**
 * Moving along a shelf, as FirePlayer's rows move: a spring that keeps its speed when a press sends it further, so
 * presses in quick succession carry the shelf along without it ever jumping, ahead or back.
 */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = 30, qualifiers = "w960dp-h540dp-land-xhdpi")
public class ShelfMotionTest {
    /**
     * From here on, frames at 60 Hz that come only as the test moves the clock on (by default Robolectric runs an
     * animation's frames one after another, moving its clock itself), so what a glide does frame by frame can be
     * followed. Set once Home is up: laying it out the first time needs Robolectric's own frames.
     */
    static void framesAt60Hz() {
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
    }

    /** One frame at 60 Hz. */
    private static final int FRAME_MS = 16;
    /** A Top 10 shelf's pitch: rank, poster and gap (the screen here is 1920 px wide, so design px are px). */
    private static final float POSTER_PITCH = 124 + 222 + 22;

    private static ShelfPage onTopTen(TestHome h) throws Exception {
        h.menu();
        h.press(KEYCODE_DPAD_RIGHT);
        h.waitForPage(HomeActivity.MOVIES);
        ShelfPage movies = h.page(HomeActivity.MOVIES);
        h.press(KEYCODE_DPAD_DOWN);
        h.press(KEYCODE_DPAD_DOWN);
        assertEquals("on the Top 10", 0, movies.focusedRow());
        assertEquals(0, movies.focusedColumn());
        assertEquals(0f, movies.rowOffset(0), 0.01f);
        framesAt60Hz();
        return movies;
    }

    @Test
    public void rapidRightPressesNeverMoveTheShelfBack() throws Exception {
        TestHome h = TestHome.withTmdb();
        ShelfPage movies = onTopTen(h);
        float last = movies.rowOffset(0), fastest = 0f;
        int frames = 0;
        // Six presses three frames apart, far quicker than the shelf settles
        for (int press = 0; press < 6; press++) {
            h.tap(KEYCODE_DPAD_RIGHT);
            for (int f = 0; f < 3; f++) {
                TestHome.advance(FRAME_MS);
                float x = movies.rowOffset(0);
                assertTrue("frame " + frames + ": back from " + last + " to " + x, x >= last - 0.01f);
                fastest = Math.max(fastest, x - last);
                last = x;
                frames++;
            }
        }
        assertEquals(6, movies.focusedColumn());
        assertTrue("still on its way", movies.gliding());
        assertTrue("under way, not waiting for the last press: " + last, last > POSTER_PITCH);
        // It carries on to the sixth card without overshooting it
        for (int f = 0; f < 120 && movies.gliding(); f++) {
            TestHome.advance(FRAME_MS);
            float x = movies.rowOffset(0);
            assertTrue("settling: back from " + last + " to " + x, x >= last - 0.01f);
            assertTrue("past the sixth card: " + x, x <= 6 * POSTER_PITCH + 0.5f);
            fastest = Math.max(fastest, x - last);
            last = x;
        }
        assertFalse("settled", movies.gliding());
        assertEquals(6 * POSTER_PITCH, movies.rowOffset(0), 0.5f);
        assertTrue("never a jump: at most " + fastest + " px in a frame", fastest < POSTER_PITCH);

        // Settled, the chosen card is grown at the left as before
        RectF r = new RectF();
        assertTrue(movies.focusedCardBounds(r));
        assertEquals(106 + 124, r.left, 1f);
        assertEquals(222 * 1.14f, r.width(), 1f);
    }

    @Test
    public void turningBackMidwayGlidesRoundWithoutAJump() throws Exception {
        TestHome h = TestHome.withTmdb();
        ShelfPage movies = onTopTen(h);
        for (int i = 0; i < 3; i++) h.tap(KEYCODE_DPAD_RIGHT);
        for (int f = 0; f < 6; f++) TestHome.advance(FRAME_MS);
        float before = movies.rowOffset(0);
        assertTrue(before > 0f && before < 3 * POSTER_PITCH);
        h.tap(KEYCODE_DPAD_LEFT);
        assertEquals(2, movies.focusedColumn());
        float last = before, biggest = 0f;
        for (int f = 0; f < 120 && movies.gliding(); f++) {
            TestHome.advance(FRAME_MS);
            float x = movies.rowOffset(0);
            biggest = Math.max(biggest, Math.abs(x - last));
            last = x;
        }
        assertEquals(2 * POSTER_PITCH, movies.rowOffset(0), 0.5f);
        assertTrue("a glide, not a jump: at most " + biggest + " px in a frame", biggest < POSTER_PITCH / 2f);
    }

    @Test
    public void downAndUpGlideThePageFromWhereItIs() throws Exception {
        TestHome h = TestHome.withTmdb();
        ShelfPage movies = onTopTen(h);
        float top = movies.getChildAt(2).getTranslationY();
        h.tap(KEYCODE_DPAD_DOWN);
        h.tap(KEYCODE_DPAD_DOWN);
        assertEquals(2, movies.focusedRow());
        float last = top;
        for (int f = 0; f < 120; f++) {
            TestHome.advance(FRAME_MS);
            float y = movies.getChildAt(2).getTranslationY();
            assertTrue("the shelves only move up: " + last + " to " + y, y <= last + 0.01f);
            last = y;
        }
        assertTrue("scrolled", last < top);
    }
}
