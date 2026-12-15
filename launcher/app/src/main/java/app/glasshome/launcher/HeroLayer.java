package app.glasshome.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.ComposeShader;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.Shader;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.View;

/**
 * Draws one {@link HeroSlide} full screen: the background, and for a featured title its text in
 * the content column on the left (x 106–1415), in FirePlayer's cinematic layout ({@link HeroLook}); the column to its
 * right is reserved for the widgets.
 */
final class HeroLayer extends View {
    private final Paint background = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final TextPaint title = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint meta = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint credit = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final HeroLook look;
    /** The "Open …" button's focus: its look changes over 140 ms as the hero takes or loses focus. */
    private final HeroLook.PillFocus action = new HeroLook.PillFocus(this::invalidate);
    private HeroSlide slide;
    private String titleText = "", openText = "";
    private final Paint.FontMetrics metrics = new Paint.FontMetrics();

    HeroLayer(Context context) {
        super(context);
        setWillNotDraw(false);
        style(title, context, 650, 64, 0xFFFFFFFF);
        title.setLetterSpacing(-0.02f);
        style(meta, context, 500, 24, 0xB8FFFFFF);
        style(credit, context, 400, 16, 0x73FFFFFF);
        // A soft shadow under the title, for artwork with bright patches (the story has FirePlayer's own)
        for (TextPaint t : new TextPaint[] {title, meta}) t.setShadowLayer(Ui.px(10), 0, Ui.px(1), 0x99000000);
        look = new HeroLook(context);
    }

    private static void style(TextPaint p, Context c, int weight, int size, int color) {
        p.setTypeface(Fonts.inter(c, weight));
        p.setTextSize(Ui.px(size));
        p.setColor(color);
    }

    HeroSlide getSlide() {
        return slide;
    }

    /**
     * The hero's only action is the "Open …" button on featured slides; it lights up when the hero has focus, its
     * look crossfading and the pill growing over 140 ms ({@code animate}), or at once (a slide fading in).
     */
    void setActionFocused(boolean focused, boolean animate) {
        action.focus(focused ? 0 : -1, animate);
    }

    /** How far the "Open …" button is towards its focused look, 0 to 1 (tests). */
    float actionFocus() {
        return action.level(0);
    }

    void setSlide(HeroSlide s) {
        slide = s;
        titleText = s == null || s.title == null ? "" : TextUtils.ellipsize(s.title, title, Ui.px(1180), TextUtils.TruncateAt.END).toString();
        openText = s == null || s.brand == null ? "" : "Open " + s.brand.name;
        invalidate();
    }

    /**
     * Background and scrims only, in one pass (the scrims multiply into the picture's shader rather
     * than being layers of their own); also used at 240x135 to build the glass backdrop.
     */
    static void drawBackground(Canvas c, int w, int h, HeroSlide s, Paint p) {
        Shader picture;
        if (s.background != null) {
            Bitmap b = s.background;
            float scale = Math.max(w / (float) b.getWidth(), h / (float) b.getHeight());
            BitmapShader art = new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            Matrix m = new Matrix();
            m.setScale(scale, scale);
            m.postTranslate((w - b.getWidth() * scale) / 2f, (h - b.getHeight() * scale) / 2f);
            art.setLocalMatrix(m);
            picture = art;
            if (s.isFeatured()) {
                // Left scrim keeps the featured text readable on bright artwork
                picture = new ComposeShader(picture, new LinearGradient(0, 0, w * 0.70f, 0,
                        new int[] {FeaturePainter.through(0xD9), FeaturePainter.through(0x8C), FeaturePainter.through(0)},
                        new float[] {0f, 0.45f, 1f}, Shader.TileMode.CLAMP), PorterDuff.Mode.MULTIPLY);
            }
        } else {
            // Until the background has decoded: quiet graphite, never the app's colours
            picture = new LinearGradient(0, 0, w, h, 0xFF16181E, 0xFF0B0C10, Shader.TileMode.CLAMP);
        }
        // Dark gradient toward the bottom, behind the dock
        p.setShader(new ComposeShader(picture, new LinearGradient(0, h * 0.40f, 0, h,
                new int[] {FeaturePainter.through(0), FeaturePainter.through(0x4D), FeaturePainter.through(0xC7)},
                new float[] {0f, 0.43f, 1f}, Shader.TileMode.CLAMP), PorterDuff.Mode.MULTIPLY));
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (slide == null) return;
        drawBackground(canvas, getWidth(), getHeight(), slide, background);
        if (slide.isFeatured()) drawFeatured(canvas);
    }

    /**
     * FirePlayer's banner, laid out bottom-up from y = 735 so the block always ends just above the dock: the "Open …"
     * button, two lines of story over it, the info pods over those and the title on top.
     */
    private void drawFeatured(Canvas canvas) {
        float x = Ui.px(Ui.CONTENT_LEFT);
        float y = Ui.px(Ui.CONTENT_BOTTOM);
        // "▶ Open Netflix": opens the app itself (catalogue titles carry no deep link)
        float buttonRight = look.drawPill(canvas, x, y, openText, true, action.level(0));
        Paint.FontMetrics fm = metrics;
        credit.getFontMetrics(fm);
        canvas.drawText("Images and data: TMDB", buttonRight + Ui.px(24),
                y - Ui.px(HeroLook.PILL_H) / 2f - (fm.ascent + fm.descent) / 2f, credit);
        y -= Ui.px(HeroLook.PILL_H + HeroLook.BUTTONS_GAP);
        StaticLayout story = look.story(slide.body, Ui.px(1000));
        if (story != null) {
            y -= story.getHeight();
            canvas.save();
            canvas.translate(x, y);
            story.draw(canvas);
            canvas.restore();
            y -= Ui.px(HeroLook.STORY_GAP);
        }
        if (!slide.pods.isEmpty()) {
            y -= Ui.px(HeroLook.POD_H);
            look.drawPods(canvas, slide.pods, x, y, Ui.px(1000));
            y -= Ui.px(HeroLook.TITLE_GAP);
        } else if (slide.meta != null && !slide.meta.isEmpty()) {
            Paint.FontMetrics m = metrics;
            meta.getFontMetrics(m);
            canvas.drawText(slide.meta, x, y - m.descent, meta);
            y -= m.descent - m.ascent + Ui.px(HeroLook.TITLE_GAP);
        }
        title.getFontMetrics(metrics);
        canvas.drawText(titleText, x, y - metrics.descent, title);
    }
}
