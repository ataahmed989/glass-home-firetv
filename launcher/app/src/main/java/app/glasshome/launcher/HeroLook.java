package app.glasshome.launcher;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.graphics.Shader;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.Interpolator;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * FirePlayer's cinematic hero, drawn straight onto the hero's canvas in Glass Home's Inter: under the title (or its
 * logo) a row of info pods (FirePlayer's InfoPods: "2026", a PG-13 badge, "Action", "★ 7.2", "2h 7m"), two lines of
 * story, and the pill buttons (its ActionPill), at rest its calm glass control and focused its Icy Mist + Sky Rim, the
 * change crossfading over 140 ms as the pill grows 4 %. Sizes are FirePlayer's dp at density 2: 1 dp is 2 design px.
 *
 * Nothing here is laid out: a draw measures what it draws. Only whole pods show, the last ones going when the row
 * has no room for them, never one cut short. The pills' shadows are blurred once per pill size and kept.
 */
final class HeroLook {
    // ---- Sizes, design px (FirePlayer's VodSizes.HEADER_*, InfoPods and Buttons, in dp x 2) ----
    static final int POD_H = 40, POD_PAD = 18, POD_GAP = 12, POD_RADIUS = 8, POD_TEXT = 24, STAR = 22, STAR_GAP = 6;
    static final int BADGE_RIM_W = 2;
    static final int PILL_H = 68, PILL_PAD = 28, PILL_GAP = 24, PILL_TEXT = 26, ICON = 30, ICON_GAP = 14;
    static final int STORY_TEXT = 26, STORY_LINE_GAP = 4, STORY_LINES = 2;
    /** Under the title (or logo) to the pods, and under the pods to the story (VodSizes.HEADER_FACTS_GAP, HEADER_STORY_GAP). */
    static final int TITLE_GAP = 8, STORY_GAP = 8;
    /** Under the story to the buttons. */
    static final int BUTTONS_GAP = 30;

    // ---- Colours (FirePlayer's colors.xml, GlassStyle and GlassDrawable) ----
    static final int TEXT = 0xFFF4F2EE, STORY = 0xFFC9CDD0, INK_FOCUSED = 0xFF111315;
    static final int STORY_SHADOW = 0xA6000000;
    /** The calm glass of a control at rest (Glass.railShade), its hairline, its top highlight and its sheen. */
    static final int GLASS = 0x94373E44, HAIRLINE = 0x26FFFFFF, HIGHLIGHT = 0x40FFFFFF, SHEEN = 0x0DFFFFFF;
    static final float SHEEN_SHARE = 0.45f;
    static final int BADGE_RIM = 0xB3FFFFFF, LIVE = 0xF2E5262B;
    static final int REST_SHADOW = 0x33000000, FOCUS_SHADOW = 0x59000000;
    static final float REST_SHADOW_DY = 4, REST_SHADOW_SIGMA = 8, FOCUS_SHADOW_DY = 10, FOCUS_SHADOW_SIGMA = 14;
    /** Icy Mist + Sky Rim: the navy band with the sky rim round it, the mist 7 px inside, its highlight and shine. */
    static final int FOCUS_BAND = 0xFF1B2F4B, FOCUS_RIM = 0xFF86B8EC, FOCUS_SHINE = 0xFFF4F9FF, FOCUS_HIGHLIGHT = 0xFFFFFFFF;
    static final int[] FOCUS_BODY = {0xFFEEF5FF, 0xFFDFEBFA, 0xFFCCDDF4};
    static final float[] FOCUS_BODY_STOPS = {0f, 0.55f, 1f};
    static final float FOCUS_RIM_W = 4, FOCUS_INSET = 7, FOCUS_SHINE_W = 2, FOCUS_CRESCENT = 2, REST_CRESCENT = 1.5f;
    /** How much a focused pill grows (Tokens.GROW_PILL), and how long its look takes to change (Tokens.FADE_MS). */
    static final float FOCUS_SCALE = 1.04f;
    static final long FOCUS_MS = 140;

    /** One info pod: its words and what kind it is. */
    static final class Pod {
        /** A plain fact; the parental rating, an outline only and bold; a rating after a star; a game on now, in red. */
        static final int PLAIN = 0, BADGE = 1, STAR = 2, LIVE = 3;
        final String text;
        final int kind;

        Pod(String text, int kind) {
            this.text = text;
            this.kind = kind;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Pod && ((Pod) o).kind == kind && ((Pod) o).text.equals(text);
        }

        @Override
        public int hashCode() {
            return text.hashCode() * 31 + kind;
        }

        /** As a plain facts line writes it ("★ 7.2", "[PG-13]", "LIVE"). */
        @Override
        public String toString() {
            return kind == STAR ? "★ " + text : kind == BADGE ? "[" + text + "]" : text;
        }
    }

    // ---- Pods from what the page knows ---------------------------------------------------------

    /** A film's or series' pods, in FirePlayer's order: year, age rating, two genres, rating, then its length. */
    static List<Pod> pods(Tmdb.Title t) {
        List<Pod> out = new ArrayList<>();
        add(out, t.year(), Pod.PLAIN);
        add(out, t.certification, Pod.BADGE);
        for (String g : Tmdb.genreList(t.genres, t.series, 2)) add(out, g, Pod.PLAIN);
        if (t.vote > 0) add(out, rating(t.vote), Pod.STAR);
        if (t.series) {
            if (t.seasons > 0) add(out, t.seasons == 1 ? "1 Season" : t.seasons + " Seasons", Pod.PLAIN);
        } else if (t.minutes > 0) {
            add(out, runtime(t.minutes), Pod.PLAIN);
        }
        return out;
    }

    /** A Continue Watching title's, as TMDB has it (its details window): as a film's or series' on the hero. */
    static List<Pod> pods(Tmdb.About a) {
        List<Pod> out = new ArrayList<>();
        add(out, a.year, Pod.PLAIN);
        add(out, a.ageRating, Pod.BADGE);
        for (int i = 0; i < a.genres.size() && i < 2; i++) add(out, a.genres.get(i), Pod.PLAIN);
        if (a.rating > 0) add(out, rating(a.rating), Pod.STAR);
        if (a.series) {
            if (a.seasons > 0) add(out, a.seasons == 1 ? "1 Season" : a.seasons + " Seasons", Pod.PLAIN);
        } else if (a.minutes > 0) {
            add(out, runtime(a.minutes), Pod.PLAIN);
        }
        return out;
    }

    /** A featured title on Home: its year, series or film, two genres and its rating. */
    static List<Pod> pods(FeaturedTitles.Title t) {
        List<Pod> out = new ArrayList<>();
        add(out, t.year, Pod.PLAIN);
        add(out, t.kind, Pod.PLAIN);
        for (String g : Tmdb.genreList(t.genres, "Series".equals(t.kind), 2)) add(out, g, Pod.PLAIN);
        if (t.vote > 0) add(out, rating(t.vote), Pod.STAR);
        return out;
    }

    /** A game's: LIVE in red while it is on, its league, the clock or when it starts, its channels, then the round. */
    static List<Pod> pods(Sports.Game g) {
        List<Pod> out = new ArrayList<>();
        if (g.live()) out.add(new Pod("LIVE", Pod.LIVE));
        if (g.league != null) add(out, g.league.name, Pod.PLAIN);
        // "Oct 25  ·  1:00 PM" is two facts, two pods
        for (String part : g.when().split("\\s+·\\s+")) add(out, part, Pod.PLAIN);
        for (int i = 0; i < g.networks.size() && i < 2; i++) add(out, g.networks.get(i), Pod.PLAIN);
        add(out, !g.note.isEmpty() ? g.note : g.week, Pod.PLAIN);
        return out;
    }

    private static void add(List<Pod> out, String text, int kind) {
        if (text == null) return;
        String t = text.trim();
        if (!t.isEmpty()) out.add(new Pod(t, kind));
    }

    /** TMDB's 0-10 score with one decimal, as FirePlayer writes a rating. */
    static String rating(double vote) {
        return String.format(Locale.ROOT, "%.1f", vote);
    }

    /** "2h 7m", "45m", "2h": FirePlayer's way of writing a length. */
    static String runtime(int minutes) {
        int h = minutes / 60, m = minutes % 60;
        if (h == 0) return m + "m";
        return m == 0 ? h + "h" : h + "h " + m + "m";
    }

    /**
     * How many of the pods {@code widths} wide fit, from the first, in a row {@code room} wide with {@code gap}
     * between two (InfoPodsFit.shown): only whole pods, so the first that would cross the end goes, and every one after.
     */
    static int fit(float[] widths, int count, float gap, float room) {
        float end = 0f;
        for (int i = 0; i < count; i++) {
            float next = (i == 0 ? 0f : end + gap) + widths[i];
            if (next > room) return i;
            end = next;
        }
        return count;
    }

    // ---- Painting ----------------------------------------------------------------------------

    private final TextPaint podText = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint boldText = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint pillText = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint story = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shaded = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shade = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint starPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint[] fading = {podText, boldText, pillText, story, fill, stroke, shaded, shade, starPaint};
    private final Path star = new Path(), play = new Path();
    private final RectF box = new RectF();
    private final Paint.FontMetrics metrics = new Paint.FontMetrics();
    private float[] widths = new float[8];
    private float fade = 1f;
    private final float hairline;

    HeroLook(Context c) {
        FeaturePainter.style(podText, c, 500, POD_TEXT, TEXT);
        FeaturePainter.style(boldText, c, 700, POD_TEXT, TEXT);
        FeaturePainter.style(pillText, c, 600, PILL_TEXT, TEXT);
        FeaturePainter.style(story, c, 400, STORY_TEXT, STORY);
        story.setShadowLayer(Ui.px(7), 0, Ui.px(2), STORY_SHADOW);
        stroke.setStyle(Paint.Style.STROKE);
        starPaint.setStyle(Paint.Style.FILL_AND_STROKE);
        starPaint.setStrokeJoin(Paint.Join.ROUND);
        starPaint.setColor(TEXT);
        hairline = Math.max(1f, Ui.pxf(1));
        // FirePlayer's ic_star_filled and ic_play, from their 24-unit boxes
        float k = Ui.pxf(STAR) / 24f;
        float[] pts = {12, 2.8f, 14.8f, 8.6f, 21.2f, 9.5f, 16.6f, 14, 17.7f, 20.3f, 12, 17.3f, 6.3f, 20.3f, 7.4f, 14, 2.8f, 9.5f, 9.2f, 8.6f};
        star.moveTo(pts[0] * k, pts[1] * k);
        for (int i = 2; i < pts.length; i += 2) star.lineTo(pts[i] * k, pts[i + 1] * k);
        star.close();
        starPaint.setStrokeWidth(2 * k);
        float p = Ui.pxf(ICON) / 24f;
        play.moveTo(8 * p, 4.8f * p);
        play.lineTo(8 * p, 19.2f * p);
        play.quadTo(8 * p, 20.9f * p, 9.5f * p, 20.06f * p);
        play.lineTo(21 * p, 12.86f * p);
        play.quadTo(22.4f * p, 12 * p, 21 * p, 11.14f * p);
        play.lineTo(9.5f * p, 3.94f * p);
        play.quadTo(8 * p, 3.1f * p, 8 * p, 4.8f * p);
        play.close();
    }

    /** Fades what is drawn next, shadows included (1: opaque), as {@link FeaturePainter#setFade} does. */
    void setFade(float alpha) {
        if (alpha == fade) return;
        fade = alpha;
        ColorFilter filter = fadeFilter(alpha);
        for (Paint p : fading) p.setColorFilter(filter);
    }

    private static final ColorFilter[] FADES = new ColorFilter[256];

    /** A filter that scales alpha by {@code alpha}, one per step of 1/255, made once; null for none. */
    static ColorFilter fadeFilter(float alpha) {
        int a = Math.round(255 * Math.max(0f, Math.min(1f, alpha)));
        if (a >= 255) return null;
        if (FADES[a] == null) {
            FADES[a] = new ColorMatrixColorFilter(new float[] {
                    1, 0, 0, 0, 0,
                    0, 1, 0, 0, 0,
                    0, 0, 1, 0, 0,
                    0, 0, 0, a / 255f, 0});
        }
        return FADES[a];
    }

    // ---- Story -------------------------------------------------------------------------------

    private final String[] storyText = new String[2];
    private final int[] storyWidth = new int[2], storyLines = new int[2];
    private final StaticLayout[] storyLayout = new StaticLayout[2];
    private int storyNext;

    /**
     * The story in two lines at most, cut short with an ellipsis (VodHeader's story): the last two kept, as a hero
     * changing draws two at once. Null when there is none.
     */
    StaticLayout story(String text, int width) {
        return story(text, width, STORY_LINES);
    }

    /** The story in its look, in {@code lines} at most (a detail page has room for more than the hero). */
    StaticLayout story(String text, int width, int lines) {
        if (text == null || text.isEmpty() || width <= 0 || lines <= 0) return null;
        for (int i = 0; i < storyText.length; i++) {
            if (storyText[i] != null && storyText[i].equals(text) && storyWidth[i] == width && storyLines[i] == lines) {
                return storyLayout[i];
            }
        }
        StaticLayout l = StaticLayout.Builder.obtain(text, 0, text.length(), story, width)
                .setMaxLines(lines).setEllipsize(TextUtils.TruncateAt.END)
                .setLineSpacing(Ui.px(STORY_LINE_GAP), 1f).setAlignment(Layout.Alignment.ALIGN_NORMAL).build();
        storyText[storyNext] = text;
        storyWidth[storyNext] = width;
        storyLines[storyNext] = lines;
        storyLayout[storyNext] = l;
        storyNext = (storyNext + 1) % storyText.length;
        return l;
    }

    // ---- Pods --------------------------------------------------------------------------------

    /** A pod's width, whole pixels so its edges are sharp: its words (and star) with its padding at both ends. */
    float podWidth(Pod p) {
        float words = (p.kind == Pod.BADGE || p.kind == Pod.LIVE ? boldText : podText).measureText(p.text);
        float starW = p.kind == Pod.STAR ? Ui.pxf(STAR) + Ui.pxf(STAR_GAP) : 0f;
        return (float) Math.ceil(2 * Ui.pxf(POD_PAD) + starW + words);
    }

    /** The pods that fit whole in {@code room} from {@code left}, their tops at {@code top}. Returns how many show. */
    int drawPods(Canvas c, List<Pod> pods, float left, float top, float room) {
        int n = pods.size();
        if (n == 0) return 0;
        if (widths.length < n) widths = new float[n];
        for (int i = 0; i < n; i++) widths[i] = podWidth(pods.get(i));
        float gap = Ui.pxf(POD_GAP), h = Ui.pxf(POD_H), r = Ui.pxf(POD_RADIUS), pad = Ui.pxf(POD_PAD);
        int shown = fit(widths, n, gap, room);
        // The words' line centred in the pod, so its capitals sit in the middle too
        podText.getFontMetrics(metrics);
        float baseline = top + (h - (metrics.descent - metrics.ascent)) / 2f - metrics.ascent;
        float x = left;
        for (int i = 0; i < shown; i++) {
            Pod p = pods.get(i);
            float w = widths[i];
            box.set(x, top, x + w, top + h);
            if (p.kind == Pod.BADGE) {
                // The parental rating: no fill, its outline inside its edge, its words bold
                float bw = Math.max(1f, Ui.pxf(BADGE_RIM_W));
                stroke.setStrokeWidth(bw);
                stroke.setColor(BADGE_RIM);
                box.inset(bw / 2f, bw / 2f);
                c.drawRoundRect(box, r - bw / 2f, r - bw / 2f, stroke);
            } else if (p.kind == Pod.LIVE) {
                fill.setColor(LIVE);
                c.drawRoundRect(box, r, r, fill);
            } else {
                // The rail's glass, with the glass hairline round it
                fill.setColor(GLASS);
                c.drawRoundRect(box, r, r, fill);
                stroke.setStrokeWidth(hairline);
                stroke.setColor(HAIRLINE);
                box.inset(hairline / 2f, hairline / 2f);
                c.drawRoundRect(box, r - hairline / 2f, r - hairline / 2f, stroke);
            }
            float tx = x + pad;
            if (p.kind == Pod.STAR) {
                c.save();
                c.translate(tx, top + (h - Ui.pxf(STAR)) / 2f);
                c.drawPath(star, starPaint);
                c.restore();
                tx += Ui.pxf(STAR) + Ui.pxf(STAR_GAP);
            }
            c.drawText(p.text, tx, baseline, p.kind == Pod.BADGE || p.kind == Pod.LIVE ? boldText : podText);
            x += w + gap;
        }
        return shown;
    }

    // ---- Pills -------------------------------------------------------------------------------

    /** A pill's width, whole pixels: its padding at both ends, the play icon and its gap if it has one, its words. */
    int pillWidth(String label, boolean icon) {
        float w = 2 * Ui.pxf(PILL_PAD) + (icon ? Ui.pxf(ICON) + Ui.pxf(ICON_GAP) : 0f) + pillText.measureText(label);
        return (int) Math.ceil(w);
    }

    /** A row of pill buttons from {@code left}, their bottoms at {@code bottom}; returns where the last one ends. */
    float drawActions(Canvas c, float left, float bottom, List<PageModel.Action> actions, PillFocus focus) {
        float x = left, gap = Ui.pxf(PILL_GAP);
        for (int i = 0; i < actions.size(); i++) {
            PageModel.Action a = actions.get(i);
            x = drawPill(c, x, bottom, a.label, !a.details, focus == null ? 0f : focus.level(i)) + gap;
        }
        return actions.isEmpty() ? left : x - gap;
    }

    /**
     * One pill, its left edge at {@code left} and its bottom at {@code bottom}: {@code focus} 0 is the calm glass at
     * rest, 1 the Icy Mist + Sky Rim, between them the two crossfading as the pill grows about its middle. Returns its
     * right edge (at rest size).
     */
    float drawPill(Canvas c, float left, float bottom, String label, boolean icon, float focus) {
        int w = pillWidth(label, icon);
        float h = Ui.pxf(PILL_H);
        Art art = art(w, h);
        c.save();
        if (focus > 0f) {
            float s = 1f + (FOCUS_SCALE - 1f) * focus;
            c.scale(s, s, left + w / 2f, bottom - h / 2f);
        }
        c.translate(left, bottom - h);
        if (focus < 1f) drawRest(c, art, w, h, 1f - focus);
        if (focus > 0f) drawFocused(c, art, w, h, focus);
        int ink = blend(TEXT, INK_FOCUSED, focus);
        float x = Ui.pxf(PILL_PAD), cy = h / 2f;
        if (icon) {
            fill.setColor(ink);
            c.save();
            c.translate(x, cy - Ui.pxf(ICON) / 2f);
            c.drawPath(play, fill);
            c.restore();
            x += Ui.pxf(ICON) + Ui.pxf(ICON_GAP);
        }
        pillText.setColor(ink);
        pillText.getFontMetrics(metrics);
        c.drawText(label, x, cy - (metrics.ascent + metrics.descent) / 2f, pillText);
        c.restore();
        return left + w;
    }

    /** FirePlayer's calm glass control: its shadow, the glass, a faint light from above, the hairline and the highlight. */
    private void drawRest(Canvas c, Art a, float w, float h, float k) {
        float r = h / 2f;
        shade.setColor(REST_SHADOW);
        shade.setAlpha(Math.round((REST_SHADOW >>> 24) * k));
        c.drawBitmap(a.restShadow, -a.restPad, -a.restPad, shade);
        box.set(0, 0, w, h);
        fill.setColor(faded(GLASS, k));
        c.drawRoundRect(box, r, r, fill);
        shaded.setShader(a.sheen);
        shaded.setAlpha(Math.round(255 * k));
        c.drawRoundRect(box, r, r, shaded);
        shaded.setShader(null);
        stroke.setStrokeWidth(hairline);
        stroke.setColor(faded(HAIRLINE, k));
        box.inset(hairline / 2f, hairline / 2f);
        c.drawRoundRect(box, r - hairline / 2f, r - hairline / 2f, stroke);
        fill.setColor(faded(HIGHLIGHT, k));
        c.drawPath(a.restCrescent, fill);
    }

    /** Icy Mist + Sky Rim: its shadow, the navy band and sky rim, the mist, the mist's highlight and its bright edge. */
    private void drawFocused(Canvas c, Art a, float w, float h, float k) {
        float r = h / 2f;
        shade.setColor(FOCUS_SHADOW);
        shade.setAlpha(Math.round((FOCUS_SHADOW >>> 24) * k));
        c.drawBitmap(a.focusShadow, -a.focusPad, -a.focusPad, shade);
        box.set(0, 0, w, h);
        fill.setColor(faded(FOCUS_BAND, k));
        c.drawRoundRect(box, r, r, fill);
        float rim = Ui.pxf(FOCUS_RIM_W);
        stroke.setStrokeWidth(rim);
        stroke.setColor(faded(FOCUS_RIM, k));
        box.inset(rim / 2f, rim / 2f);
        c.drawRoundRect(box, r - rim / 2f, r - rim / 2f, stroke);
        float in = Ui.pxf(FOCUS_INSET), mr = Math.max(0f, r - in);
        box.set(in, in, w - in, h - in);
        shaded.setShader(a.mist);
        shaded.setAlpha(Math.round(255 * k));
        c.drawRoundRect(box, mr, mr, shaded);
        shaded.setShader(null);
        fill.setColor(faded(FOCUS_HIGHLIGHT, k));
        c.drawPath(a.mistCrescent, fill);
        float shine = Ui.pxf(FOCUS_SHINE_W);
        stroke.setStrokeWidth(shine);
        stroke.setColor(faded(FOCUS_SHINE, k));
        box.inset(shine / 2f, shine / 2f);
        c.drawRoundRect(box, Math.max(0f, mr - shine / 2f), Math.max(0f, mr - shine / 2f), stroke);
    }

    static int faded(int color, float k) {
        return Math.round((color >>> 24) * k) << 24 | (color & 0xFFFFFF);
    }

    /** {@code a} to {@code b} by {@code t}, channel by channel. */
    static int blend(int a, int b, float t) {
        if (t <= 0f) return a;
        if (t >= 1f) return b;
        int r = 0;
        for (int shift = 0; shift <= 24; shift += 8) {
            int x = (a >>> shift) & 0xFF, y = (b >>> shift) & 0xFF;
            r |= Math.round(x + (y - x) * t) << shift;
        }
        return r;
    }

    /** What a pill of one size needs that is the same every time it is drawn: kept for the last few sizes. */
    private static final class Art {
        Bitmap restShadow, focusShadow;
        int restPad, focusPad;
        Path restCrescent, mistCrescent;
        Shader sheen, mist;
    }

    private static final Map<Long, Art> ARTS = new LinkedHashMap<Long, Art>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, Art> eldest) {
            return size() > 8;
        }
    };

    /** Main thread only, as every hero draws there. */
    private static Art art(int w, float h) {
        long key = (long) w << 32 | Math.round(h);
        Art a = ARTS.get(key);
        if (a != null) return a;
        a = new Art();
        float r = h / 2f;
        a.restPad = pad(REST_SHADOW_DY, REST_SHADOW_SIGMA);
        a.restShadow = shadow(w, h, r, a.restPad, Ui.pxf(REST_SHADOW_DY), Ui.pxf(REST_SHADOW_SIGMA));
        a.focusPad = pad(FOCUS_SHADOW_DY, FOCUS_SHADOW_SIGMA);
        a.focusShadow = shadow(w, h, r, a.focusPad, Ui.pxf(FOCUS_SHADOW_DY), Ui.pxf(FOCUS_SHADOW_SIGMA));
        a.restCrescent = crescent(new RectF(0, 0, w, h), r, Ui.pxf(REST_CRESCENT));
        a.sheen = new LinearGradient(0, 0, 0, h * SHEEN_SHARE, SHEEN, SHEEN & 0x00FFFFFF, Shader.TileMode.CLAMP);
        float in = Ui.pxf(FOCUS_INSET);
        RectF mist = new RectF(in, in, w - in, h - in);
        a.mist = css(160f, mist, FOCUS_BODY, FOCUS_BODY_STOPS);
        a.mistCrescent = crescent(mist, Math.max(0f, r - in), Ui.pxf(FOCUS_CRESCENT));
        ARTS.put(key, a);
        return a;
    }

    private static int pad(float dy, float sigma) {
        return (int) Math.ceil(Ui.pxf(3 * sigma + Math.abs(dy)));
    }

    /**
     * A soft shadow of the pill, moved down by {@code dy} and blurred to {@code sigma}, as an alpha mask with room round
     * it: outside the pill only (FirePlayer cuts its shadows out of the body, so the glass never shows its own).
     */
    private static Bitmap shadow(int w, float h, float r, int pad, float dy, float sigma) {
        Bitmap b = Bitmap.createBitmap(w + 2 * pad, Math.round(h) + 2 * pad, Bitmap.Config.ALPHA_8);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        // The radius whose blur has this sigma (Skia: sigma = 0.57735 radius + 0.5)
        p.setMaskFilter(new BlurMaskFilter(Math.max(0.5f, (sigma - 0.5f) / 0.57735f), BlurMaskFilter.Blur.NORMAL));
        c.drawRoundRect(new RectF(pad, pad + dy, pad + w, pad + h + dy), r, r, p);
        Paint cut = new Paint(Paint.ANTI_ALIAS_FLAG);
        cut.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_OUT));
        c.drawRoundRect(new RectF(pad, pad, pad + w, pad + h), r, r, cut);
        return b;
    }

    /** A thin line along the top inside edge that follows the curve: the shape less itself moved down by {@code d}. */
    private static Path crescent(RectF rect, float r, float d) {
        Path line = new Path();
        line.addRoundRect(rect, r, r, Path.Direction.CW);
        Path lower = new Path();
        RectF moved = new RectF(rect);
        moved.offset(0, d);
        lower.addRoundRect(moved, r, r, Path.Direction.CW);
        if (!line.op(lower, Path.Op.DIFFERENCE)) line.reset();
        return line;
    }

    /** A gradient at a CSS angle (0 towards the top, 90 towards the right) spanning the box the way CSS does. */
    static LinearGradient css(float angle, RectF rect, int[] colors, float[] stops) {
        double rad = Math.toRadians(angle);
        float dx = (float) Math.sin(rad), dy = (float) -Math.cos(rad);
        float half = (rect.width() * Math.abs(dx) + rect.height() * Math.abs(dy)) / 2f;
        float cx = rect.centerX(), cy = rect.centerY();
        return new LinearGradient(cx - dx * half, cy - dy * half, cx + dx * half, cy + dy * half, colors, stops, Shader.TileMode.CLAMP);
    }

    // ---- Focus -------------------------------------------------------------------------------

    /**
     * Which pill of a row has focus, and how far each has gone towards its focused look: the new one comes in and the
     * old one goes out together over {@link #FOCUS_MS}, decelerating (FirePlayer's focusEffect), each from wherever it
     * was, so a quick press mid-way carries on smoothly. {@code onChange} redraws whatever shows the pills.
     */
    static final class PillFocus {
        private static final Interpolator EASE = new DecelerateInterpolator(1.4f);
        private final Runnable onChange;
        private float[] from = new float[4], to = new float[4];
        private float t = 1f;
        private int index = -1;
        private ValueAnimator anim;

        PillFocus(Runnable onChange) {
            this.onChange = onChange;
        }

        /** How far pill {@code i} is towards its focused look, 0 to 1. */
        float level(int i) {
            return i < 0 || i >= to.length ? 0f : from[i] + (to[i] - from[i]) * t;
        }

        /** The pill with focus, or -1. */
        int focused() {
            return index;
        }

        boolean animating() {
            return anim != null && anim.isRunning();
        }

        /** Focus to pill {@code i} (-1: none), changing over {@link #FOCUS_MS}, or at once. */
        void focus(int i, boolean animate) {
            boolean instant = !animate || Ui.reducedMotion;
            if (i == index && !(instant && animating())) return;
            if (i >= to.length) {
                float[] f = new float[i + 4], g = new float[i + 4];
                for (int k = 0; k < to.length; k++) {
                    f[k] = level(k);
                    g[k] = to[k];
                }
                from = f;
                to = g;
                t = 0f;
            }
            for (int k = 0; k < to.length; k++) {
                from[k] = level(k);
                to[k] = k == i ? 1f : 0f;
            }
            index = i;
            if (anim != null) anim.cancel();
            if (instant) {
                System.arraycopy(to, 0, from, 0, to.length);
                t = 1f;
                onChange.run();
                return;
            }
            t = 0f;
            anim = ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(FOCUS_MS);
            anim.setInterpolator(EASE);
            anim.addUpdateListener(a -> {
                t = (float) a.getAnimatedValue();
                onChange.run();
            });
            anim.start();
            onChange.run();
        }
    }
}
