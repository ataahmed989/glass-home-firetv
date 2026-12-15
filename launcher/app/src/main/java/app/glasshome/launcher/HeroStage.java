package app.glasshome.launcher;

import android.content.Context;
import android.graphics.Rect;
import android.widget.FrameLayout;

/**
 * Two {@link HeroLayer}s; a new slide fades in over the old one, which is then hidden to save
 * overdraw. The stage itself is the hero's single focus target, so slideshow changes never move
 * focus: only the drawn content changes underneath it.
 */
final class HeroStage extends FrameLayout {
    private HeroLayer front, back;

    HeroStage(Context context) {
        super(context);
        back = new HeroLayer(context);
        front = new HeroLayer(context);
        back.setVisibility(INVISIBLE);
        addView(back, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        addView(front, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        setFocusable(true);
        setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        setDefaultFocusHighlightEnabled(false);
    }

    /** Only featured slides have an action ("Open …"); otherwise focus skips the hero. */
    boolean hasAction() {
        HeroSlide s = front.getSlide();
        return s != null && s.isFeatured();
    }

    /** The "Open …" button takes on its focused look, or gives it up, over 140 ms (both layers while a slide fades in). */
    @Override
    protected void onFocusChanged(boolean gainFocus, int direction, Rect previouslyFocusedRect) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect);
        front.setActionFocused(gainFocus, true);
        if (back.getSlide() != null) back.setActionFocused(gainFocus, true);
    }

    HeroSlide current() {
        return front.getSlide();
    }

    void show(HeroSlide slide, long fadeMs) {
        if (front.getSlide() == slide) return;
        HeroLayer incoming = back;
        back = front;
        front = incoming;
        front.animate().cancel();
        front.setSlide(slide);
        // The incoming slide's button is as focus has it at once (it fades in whole); the outgoing one keeps its look
        // under it until covered, so the focused button never blinks out in between
        front.setActionFocused(isFocused(), false);
        front.setVisibility(VISIBLE);
        front.bringToFront();
        if (fadeMs <= 0 || back.getSlide() == null) {
            front.setAlpha(1f);
            hide(back);
            return;
        }
        front.setAlpha(0f);
        final HeroLayer outgoing = back;
        // withLayer: the slide is rendered once into a GPU layer and only its alpha changes per frame
        front.animate().alpha(1f).setDuration(fadeMs).withLayer()
                .withEndAction(() -> { if (outgoing != front) hide(outgoing); })
                .start();
    }

    /** Hidden, a layer lets go of its slide too, so its picture (and that picture's copy on the GPU) can go. */
    private static void hide(HeroLayer layer) {
        layer.setVisibility(INVISIBLE);
        layer.setSlide(null);
        layer.setActionFocused(false, false);
    }

    /** How far the shown slide's "Open …" button is towards its focused look, 0 to 1 (tests). */
    float actionFocus() {
        return front.actionFocus();
    }

    /** The hidden layer's slide: null once a change has settled (tests). */
    HeroSlide hiddenSlide() {
        return back.getSlide();
    }
}
