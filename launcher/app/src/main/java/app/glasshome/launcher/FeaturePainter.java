package app.glasshome.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.ComposeShader;
import android.graphics.LightingColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;

import java.util.Arrays;
import java.util.Objects;

/**
 * Draws a feature full screen, for a browse page's hero and for detail pages: the artwork (or, for
 * a game, the two teams' colours and logos), scrims for legibility, and the text block at the
 * left, laid out bottom-up from its button row so it always ends where the caller wants.
 */
final class FeaturePainter {
    private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint image = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final TextPaint title = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint meta = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint factLabel = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint factValue = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint note = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint score = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint teamName = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint teamRecord = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint status = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint logoShadow = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF rect = new RectF();
    /** Every paint the text block and a game's logos and score draw with, for {@link #setFade}. */
    private final Paint[] fading = {title, meta, factLabel, factValue, note, score, teamName, teamRecord, status, fill,
            logoShadow, image};
    private float fade = 1f;
    /** The hero's info pods, story and pill buttons, as FirePlayer draws them (see {@link #drawHero}). */
    final HeroLook look;

    FeaturePainter(Context c) {
        style(title, c, 700, 72, 0xFFFFFFFF);
        title.setLetterSpacing(-0.02f);
        style(meta, c, 500, 24, 0xCCFFFFFF);
        for (TextPaint t : new TextPaint[] {title, meta}) t.setShadowLayer(Ui.px(10), 0, Ui.px(1), 0x99000000);
        // A detail page's facts and note: the story's colour and shadow, a step quieter (FirePlayer's source line)
        style(factLabel, c, 500, FACT_TEXT, 0x99C9CDD0);
        style(factValue, c, 500, FACT_TEXT, HeroLook.STORY);
        style(note, c, 500, FACT_TEXT, 0xB3C9CDD0);
        for (TextPaint t : new TextPaint[] {factLabel, factValue, note}) {
            t.setShadowLayer(Ui.px(7), 0, Ui.px(2), HeroLook.STORY_SHADOW);
        }
        style(score, c, 700, 92, 0xFFFFFFFF);
        score.setTextAlign(Paint.Align.CENTER);
        score.setShadowLayer(Ui.px(16), 0, Ui.px(2), 0x80000000);
        style(teamName, c, 600, 30, 0xFFFFFFFF);
        teamName.setTextAlign(Paint.Align.CENTER);
        teamName.setShadowLayer(Ui.px(10), 0, Ui.px(1), 0x80000000);
        style(teamRecord, c, 500, 22, 0xA6FFFFFF);
        teamRecord.setTextAlign(Paint.Align.CENTER);
        style(status, c, 600, 26, 0xFFFFFFFF);
        status.setTextAlign(Paint.Align.CENTER);
        look = new HeroLook(c);
    }

    /**
     * Fades what {@link #drawHero}, {@link #drawDetail} and {@link #drawGame} draw next, shadows included (1 is opaque).
     * Each paint's colour filter scales its alpha, which costs nothing extra, where fading the block
     * as a group would mean an offscreen layer.
     */
    void setFade(float alpha) {
        look.setFade(alpha);
        if (alpha == fade) return;
        fade = alpha;
        // One filter per step, made once: a hero fading in no longer makes one on every frame
        ColorFilter filter = HeroLook.fadeFilter(alpha);
        for (Paint p : fading) p.setColorFilter(filter);
    }

    static void style(TextPaint p, Context c, int weight, float size, int color) {
        p.setTypeface(Fonts.inter(c, weight));
        p.setTextSize(Ui.px(size));
        p.setColor(color);
    }

    // ---- Background -------------------------------------------------------------------------

    /** The artwork centre-cropped, a game's colours, or a neutral gradient; then the scrims. */
    void drawBackground(Canvas c, int w, int h, PageModel.Feature f, Bitmap art) {
        drawBackground(c, w, h, f, art, 0f, 1f);
    }

    /**
     * As above, darkened by {@code dim} (0–1) and drawn at {@code alpha} over what is already there.
     * It is a single pass over the screen: the scrims are multiplied into the background's own
     * shader and the dimming is its colour filter, where each used to be another full-screen layer
     * for the TV's small GPU to blend.
     */
    void drawBackground(Canvas c, int w, int h, PageModel.Feature f, Bitmap art, float dim, float alpha) {
        bg.setShader(background(w, h, f, art));
        int keep = Math.round(255 * (1f - Math.max(0f, Math.min(1f, dim))));
        if (keep != dimKeep) {
            dimKeep = keep;
            dimFilter = keep >= 255 ? null : new LightingColorFilter(0xFF000000 | keep * 0x010101, 0);
        }
        bg.setColorFilter(dimFilter);
        bg.setAlpha(Math.round(255 * alpha));
        c.drawRect(0, 0, w, h, bg);
        bg.setShader(null);
        bg.setColorFilter(null);
        bg.setAlpha(255);
    }

    private static final Object NEUTRAL = new Object();
    private final Object[] slotWhat = new Object[3];
    private final int[] slotSize = new int[3];
    private final Shader[] slotShader = new Shader[3];
    private int slotNext, dimKeep = 255;
    private ColorFilter dimFilter;
    private Shader scrimLeft, scrimBottom;
    private int scrimW, scrimH;

    /** Lets go of the pictures (another app is in front); the shaders are made again when next drawn. */
    void release() {
        Arrays.fill(slotWhat, null);
        Arrays.fill(slotShader, null);
    }

    /** The background with its scrims as one shader, kept for the last few pictures (a crossfade draws two). */
    private Shader background(int w, int h, PageModel.Feature f, Bitmap art) {
        Object what = art != null ? art : f != null && f.game != null ? f.game.id : NEUTRAL;
        int size = w << 16 | h;
        for (int i = 0; i < slotShader.length; i++) {
            if (slotShader[i] != null && slotSize[i] == size && Objects.equals(slotWhat[i], what)) return slotShader[i];
        }
        Shader base;
        if (art != null) {
            BitmapShader s = new BitmapShader(art, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            float k = Math.max(w / (float) art.getWidth(), h / (float) art.getHeight());
            Matrix m = new Matrix();
            m.setScale(k, k);
            m.postTranslate((w - art.getWidth() * k) / 2f, (h - art.getHeight() * k) / 2f);
            s.setLocalMatrix(m);
            base = s;
        } else if (f != null && f.game != null) {
            Shader shader = gamePicture(w, h, f.game);
            slotWhat[slotNext] = what;
            slotSize[slotNext] = size;
            slotShader[slotNext] = shader;
            slotNext = (slotNext + 1) % slotShader.length;
            return shader;
        } else {
            base = new LinearGradient(0, 0, w, h, 0xFF101216, 0xFF262B34, Shader.TileMode.CLAMP);
        }
        if (w != scrimW || h != scrimH) {
            scrimW = w;
            scrimH = h;
            Shader[] s = scrims(w, h);
            scrimLeft = s[0];
            scrimBottom = s[1];
        }
        Shader shader = new ComposeShader(new ComposeShader(base, scrimLeft, PorterDuff.Mode.MULTIPLY), scrimBottom, PorterDuff.Mode.MULTIPLY);
        slotWhat[slotNext] = what;
        slotSize[slotNext] = size;
        slotShader[slotNext] = shader;
        slotNext = (slotNext + 1) % slotShader.length;
        return shader;
    }

    /**
     * A game's colours, glows and scrims, drawn once into a picture a quarter the size and scaled
     * up: as shaders composed for every pixel of every frame (five gradients) they kept the TV's GPU
     * at some 30 ms a frame while a game's page was up, and over 100 ms as it faded in. Gradients
     * this smooth look the same scaled.
     */
    private Shader gamePicture(int w, int h, Sports.Game g) {
        int sw = Math.max(1, w / 4), sh = Math.max(1, h / 4);
        Bitmap small = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888);
        Canvas sc = new Canvas(small);
        Shader[] layers = teamShaders(sw, sh, g);
        Shader base = layers[0];
        for (int i = 1; i < layers.length; i++) base = new ComposeShader(base, layers[i], PorterDuff.Mode.SRC_OVER);
        Shader[] s = scrims(sw, sh);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new ComposeShader(new ComposeShader(base, s[0], PorterDuff.Mode.MULTIPLY), s[1], PorterDuff.Mode.MULTIPLY));
        sc.drawRect(0, 0, sw, sh, p);
        BitmapShader picture = new BitmapShader(small, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        Matrix m = new Matrix();
        m.setScale(w / (float) sw, h / (float) sh);
        picture.setLocalMatrix(m);
        return picture;
    }

    /** Black at {@code alpha} over a picture leaves 1 - alpha of it: that as an opaque grey, to multiply by. */
    static int through(int alpha) {
        return 0xFF000000 | (255 - alpha) * 0x010101;
    }

    /** The left and bottom scrims, each as the share of the picture it lets through, to multiply by. */
    static Shader[] scrims(int w, int h) {
        return new Shader[] {
                new LinearGradient(0, 0, w * 0.70f, 0, new int[] {through(0xD9), through(0x8C), through(0)},
                        new float[] {0f, 0.45f, 1f}, Shader.TileMode.CLAMP),
                new LinearGradient(0, h * 0.40f, 0, h, new int[] {through(0), through(0x4D), through(0xC7)},
                        new float[] {0f, 0.43f, 1f}, Shader.TileMode.CLAMP)};
    }

    /** The away team's colour on the left blending into the home team's on the right, each glowing behind its logo. */
    static Shader[] teamShaders(int w, int h, Sports.Game g) {
        return teamShaders(w, h, g, false);
    }

    /** As above; {@code clear} leaves the dark side transparent instead, for something to show through it. */
    static Shader[] teamShaders(int w, int h, Sports.Game g, boolean clear) {
        int a = teamTone(g.away.color, HERO_TONE), b = teamTone(g.home.color, HERO_TONE);
        return new Shader[] {
                new LinearGradient(0, 0, w, h * 0.3f, new int[] {clear ? withAlpha(a, 0) : 0xFF07080B, a, b},
                        new float[] {0f, 0.55f, 1f}, Shader.TileMode.CLAMP),
                new RadialGradient(w * 0.573f, h * 0.39f, w * 0.24f, withAlpha(g.away.color, 0x70), withAlpha(g.away.color, 0), Shader.TileMode.CLAMP),
                new RadialGradient(w * 0.88f, h * 0.39f, w * 0.24f, withAlpha(g.home.color, 0x70), withAlpha(g.home.color, 0), Shader.TileMode.CLAMP),
        };
    }

    /** How light a team's colour may be behind the hero's text, and behind a score card's. */
    static final float HERO_TONE = 0.26f, CARD_TONE = 0.32f;

    /**
     * A team's colour behind white text: darkened only as far as {@code light} (luminance, 0-1)
     * asks, so a bright colour keeps its hue and life (orange stays orange) and one already that
     * dark (navy, maroon, black) is left as the team wears it. Gold may stay a little lighter,
     * as darkened as far as the others it turns brown.
     */
    static int teamTone(int color, float light) {
        float l = Sports.luminance(color);
        float[] hsv = new float[3];
        Color.colorToHSV(color, hsv);
        if (hsv[0] >= 35f && hsv[0] <= 70f && hsv[1] > 0.4f) light *= 1.35f;
        return l <= light ? color | 0xFF000000 : shade(color, light / l);
    }

    static int shade(int color, float f) {
        int r = Math.round(((color >> 16) & 0xFF) * f), g = Math.round(((color >> 8) & 0xFF) * f), b = Math.round((color & 0xFF) * f);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | (alpha << 24);
    }

    /** Both logos large on the right, with the score (or "@") between them and the game's state underneath. */
    void drawGame(Canvas c, Sports.Game g, Bitmap away, Bitmap home, float centreY) {
        float size = Ui.px(220), ax = Ui.px(1100), hx = Ui.px(1690), mid = (ax + hx) / 2f;
        drawLogo(c, away, ax, centreY, size);
        drawLogo(c, home, hx, centreY, size);
        float nameY = centreY + size / 2f + Ui.px(58);
        c.drawText(g.away.label(), ax, nameY, teamName);
        c.drawText(g.home.label(), hx, nameY, teamName);
        if (!g.away.record.isEmpty()) c.drawText(g.away.record, ax, nameY + Ui.px(36), teamRecord);
        if (!g.home.record.isEmpty()) c.drawText(g.home.record, hx, nameY + Ui.px(36), teamRecord);
        Paint.FontMetrics fm = score.getFontMetrics();
        float baseline = centreY - (fm.ascent + fm.descent) / 2f;
        if (g.live() || g.over()) {
            float gap = Ui.px(58);
            // Three-digit scores (basketball) shrink to fit between the logos, both alike, still centred on them
            float room = mid - gap - (ax + size / 2f + Ui.px(20));
            float widest = Math.max(score.measureText(g.away.score), score.measureText(g.home.score));
            if (widest > room) score.setTextSize(score.getTextSize() * room / widest);
            Paint.FontMetrics sm = score.getFontMetrics();
            float scoreBaseline = centreY - (sm.ascent + sm.descent) / 2f;
            score.setAlpha(g.over() && !g.away.winner && g.home.winner ? 140 : 255);
            score.setTextAlign(Paint.Align.RIGHT);
            c.drawText(g.away.score, mid - gap, scoreBaseline, score);
            score.setAlpha(g.over() && !g.home.winner && g.away.winner ? 140 : 255);
            score.setTextAlign(Paint.Align.LEFT);
            c.drawText(g.home.score, mid + gap, scoreBaseline, score);
            score.setAlpha(255);
            score.setTextAlign(Paint.Align.CENTER);
            score.setTextSize(Ui.px(60));
            c.drawText("–", mid, baseline - Ui.px(8), score);
            score.setTextSize(Ui.px(92));
            drawState(c, g, mid, centreY + Ui.px(92));
        } else {
            status.setTextSize(Ui.px(44));
            status.setColor(0xB3FFFFFF);
            c.drawText("@", mid, baseline - Ui.px(4), status);
            status.setTextSize(Ui.px(26));
            status.setColor(0xFFFFFFFF);
        }
    }

    /** "● LIVE  Q3 4:12" in a red pill, or a quiet "Final". */
    private void drawState(Canvas c, Sports.Game g, float cx, float cy) {
        String text = g.live() ? "LIVE  " + g.status : g.status;
        float w = status.measureText(text) + Ui.px(40), h = Ui.px(46);
        rect.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f);
        fill.setColor(g.live() ? 0xE6E5262B : 0x40FFFFFF);
        c.drawRoundRect(rect, h / 2f, h / 2f, fill);
        Paint.FontMetrics fm = status.getFontMetrics();
        c.drawText(text, cx, cy - (fm.ascent + fm.descent) / 2f, status);
    }

    private void drawLogo(Canvas c, Bitmap logo, float cx, float cy, float size) {
        if (logo == null) return;
        float s = size / Math.max(logo.getWidth(), logo.getHeight());
        float lw = logo.getWidth() * s, lh = logo.getHeight() * s;
        rect.set(cx - lw / 2f, cy - lh / 2f, cx + lw / 2f, cy + lh / 2f);
        c.drawBitmap(logo, null, rect, logoShadow);
    }

    // ---- Hero -------------------------------------------------------------------------------

    /**
     * A browse page's hero as FirePlayer's banner lays it out (VodHeader), from {@code bottom} (the bottom of the
     * buttons) upwards: the pill buttons, two lines of story over them, the row of info pods over that, and on top the
     * title's logo, or its name. {@code focus}: how far each button is towards its focused look, or null for none.
     */
    void drawHero(Canvas c, float left, float bottom, PageModel.Feature f, Bitmap logo, HeroLook.PillFocus focus, float textWidth) {
        float y = bottom;
        if (!f.actions.isEmpty()) {
            look.drawActions(c, left, bottom, f.actions, focus);
            y -= Ui.px(HeroLook.PILL_H + HeroLook.BUTTONS_GAP);
        }
        drawHeading(c, left, y, f, logo, textWidth, HeroLook.STORY_LINES);
    }

    /** Lines of story a detail page has room for (FirePlayer's title page shows three). */
    static final int DETAIL_STORY_LINES = 3;
    /** A detail page's facts ("Starring", "Director") and its note: their text, and the pitch of their lines. */
    static final int FACT_TEXT = 24, FACT_PITCH = 36, FACTS_GAP = 12;

    /**
     * A detail page in the hero's look, from {@code bottom} (the bottom of its pill buttons) upwards: the buttons, a
     * quiet note over them (where else it streams, or that it is being checked), who is in it and who made it, then
     * as the hero has them three lines of story, the info pods, and the title's logo or its name. Each step down reads
     * quieter than the one above, as on FirePlayer's title page.
     */
    void drawDetail(Canvas c, float left, float bottom, PageModel.Feature f, Bitmap logo, HeroLook.PillFocus focus, float textWidth) {
        float y = bottom;
        if (!f.actions.isEmpty()) {
            look.drawActions(c, left, bottom, f.actions, focus);
            y -= Ui.px(HeroLook.PILL_H + HeroLook.BUTTONS_GAP);
        }
        Paint.FontMetrics m = heroMetrics;
        factValue.getFontMetrics(m);
        float pitch = Ui.px(FACT_PITCH);
        boolean any = false;
        if (f.note != null && !f.note.isEmpty()) {
            c.drawText(fitted(f.note, note, textWidth), left, y - m.descent, note);
            y -= pitch;
            any = true;
        }
        if (!f.facts.isEmpty()) {
            if (any) y -= Ui.px(FACTS_GAP);
            for (int i = f.facts.size() - 1; i >= 0; i--) {
                String[] fact = f.facts.get(i);
                String name = fact[0] + "   ";
                float lw = factLabel.measureText(name);
                c.drawText(name, left, y - m.descent, factLabel);
                c.drawText(TextUtils.ellipsize(fact[1], factValue, textWidth - lw, TextUtils.TruncateAt.END).toString(),
                        left + lw, y - m.descent, factValue);
                y -= pitch;
            }
            any = true;
        }
        if (any) y -= Ui.px(FACTS_GAP);
        drawHeading(c, left, y, f, logo, textWidth, DETAIL_STORY_LINES);
    }

    /** From {@code y} upwards: {@code lines} of story, the info pods (or the meta line), and the logo or the name. */
    private void drawHeading(Canvas c, float left, float y, PageModel.Feature f, Bitmap logo, float textWidth, int lines) {
        StaticLayout story = look.story(f.body, Math.round(textWidth), lines);
        if (story != null) {
            y -= story.getHeight();
            c.save();
            c.translate(left, y);
            story.draw(c);
            c.restore();
            y -= Ui.px(HeroLook.STORY_GAP);
        }
        if (!f.pods.isEmpty()) {
            y -= Ui.px(HeroLook.POD_H);
            look.drawPods(c, f.pods, left, y, textWidth);
            y -= Ui.px(HeroLook.TITLE_GAP);
        } else if (!f.meta.isEmpty()) {
            // Nothing to make pods of: the meta line as it was
            Paint.FontMetrics m = heroMetrics;
            meta.getFontMetrics(m);
            c.drawText(fitted(f.meta, meta, textWidth), left, y - m.descent, meta);
            y -= m.descent - m.ascent + Ui.px(HeroLook.TITLE_GAP);
        }
        if (logo != null) {
            float maxW = Ui.px(600), maxH = Ui.px(190);
            float s = Math.min(maxW / logo.getWidth(), maxH / logo.getHeight());
            float lw = logo.getWidth() * s, lh = logo.getHeight() * s;
            rect.set(left, y - lh, left + lw, y);
            c.drawBitmap(logo, null, rect, image);
        } else {
            // Long titles step down in size before anything is cut; a game's must clear the team logos
            float limit = f.game != null ? textWidth : Ui.px(1100);
            String text = heroTitle(f.title, limit);
            title.setTextSize(heroTitleSize);
            title.getFontMetrics(heroMetrics);
            c.drawText(text, left, y - heroMetrics.descent, title);
            title.setTextSize(Ui.px(72));
        }
    }

    private final Paint.FontMetrics heroMetrics = new Paint.FontMetrics();

    // The heroes' titles fitted to their room, worked out once per title rather than on every frame of a fade or a
    // scroll: the last two, as a hero changing draws two at once
    private final String[] heroTitleOf = new String[2], heroTitleText = new String[2];
    private final float[] heroTitleLimit = new float[2], heroTitleSizes = new float[2];
    private int heroTitleNext;
    private float heroTitleSize;

    private String heroTitle(String name, float limit) {
        for (int i = 0; i < heroTitleOf.length; i++) {
            if (name.equals(heroTitleOf[i]) && limit == heroTitleLimit[i]) {
                heroTitleSize = heroTitleSizes[i];
                return heroTitleText[i];
            }
        }
        title.setTextSize(Ui.px(72));
        float tw = title.measureText(name);
        if (tw > limit) title.setTextSize(Math.max(Ui.px(50), Ui.px(72) * limit / tw));
        int i = heroTitleNext;
        heroTitleNext = (i + 1) % heroTitleOf.length;
        heroTitleOf[i] = name;
        heroTitleLimit[i] = limit;
        heroTitleSizes[i] = heroTitleSize = title.getTextSize();
        heroTitleText[i] = TextUtils.ellipsize(name, title, limit, TextUtils.TruncateAt.END).toString();
        title.setTextSize(Ui.px(72));
        return heroTitleText[i];
    }

    private String fittedOf, fittedText;
    private float fittedWidth;

    private String fitted(String text, TextPaint p, float width) {
        if (!text.equals(fittedOf) || width != fittedWidth) {
            fittedOf = text;
            fittedWidth = width;
            fittedText = TextUtils.ellipsize(text, p, width, TextUtils.TruncateAt.END).toString();
        }
        return fittedText;
    }
}
