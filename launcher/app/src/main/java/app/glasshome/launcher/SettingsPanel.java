package app.glasshome.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.Choreographer;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * Home-screen settings, opened from the profile capsule: a "Featured titles" switch and the
 * constant background, chosen from the user's images with a preview of each. Up/Down move, Select
 * toggles or chooses, Back closes. It is the only focus target while open.
 *
 * <p>It moves as FirePlayer's lists do: the white highlight glides to the next row and the list
 * glides to keep it in the middle, both critically damped and keeping their speed when the next
 * press comes mid-way. A press past either end goes round to the other; a held key stops there.
 */
final class SettingsPanel extends View {
    static final class Option {
        final boolean toggle;      // a switch, rather than one choice of several
        final boolean action;      // a row that does something when chosen (checks for updates), neither
        final String section, title, subtitle, value;
        final Bitmap thumb;
        final boolean enabled;
        boolean checked;

        private Option(boolean toggle, String section, String title, String subtitle, String value, Bitmap thumb,
                       boolean enabled, boolean checked) {
            this(toggle, false, section, title, subtitle, value, thumb, enabled, checked);
        }

        private Option(boolean toggle, boolean action, String section, String title, String subtitle, String value,
                       Bitmap thumb, boolean enabled, boolean checked) {
            this.toggle = toggle;
            this.action = action;
            this.section = section;
            this.title = title;
            this.subtitle = subtitle;
            this.value = value;
            this.thumb = thumb;
            this.enabled = enabled;
            this.checked = checked;
        }

        static Option toggle(String section, String title, String subtitle, boolean enabled, boolean on) {
            return new Option(true, section, title, subtitle, null, null, enabled, on);
        }

        static Option action(String section, String title, String subtitle) {
            return action(section, title, subtitle, true);
        }

        static Option action(String section, String title, String subtitle, boolean enabled) {
            return new Option(false, true, section, title, subtitle, null, null, enabled, false);
        }

        static Option choice(String section, String title, String subtitle, String value, Bitmap thumb, boolean chosen) {
            return new Option(false, section, title, subtitle, value, thumb, true, chosen);
        }
    }

    interface Listener {
        void onChosen(Option option);
    }

    private final Glass glass;
    private final Paint scrim = new Paint();
    private final Paint row = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mark = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint thumbRim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint heading, section, title, subtitle;
    private final RectF rect = new RectF();
    private final Matrix matrix = new Matrix();
    private final List<Option> options = new ArrayList<>();
    private Listener listener;
    private int focused;
    // Where each row sits in the list (from its top, before scrolling), worked out when the rows change
    private float[] rowY = new float[0], rowHs = new float[0];
    private boolean[] headed = new boolean[0];
    private float listH;
    // The list's scroll and the highlight's place and height glide to where focus is
    private final Glide scroll = new Glide(SCROLL_OMEGA), highlightY = new Glide(HIGHLIGHT_OMEGA),
            highlightH = new Glide(HIGHLIGHT_OMEGA);
    private final Choreographer.FrameCallback frame = this::onFrame;
    private boolean framing;
    private long lastFrameNanos;

    SettingsPanel(Context context, Glass glass) {
        super(context);
        this.glass = glass;
        setFocusable(true);
        setDefaultFocusHighlightEnabled(false);
        setVisibility(GONE);
        scrim.setColor(0x73000000);
        mark.setStyle(Paint.Style.STROKE);
        mark.setStrokeWidth(Math.max(2f, Ui.px(3)));
        mark.setStrokeCap(Paint.Cap.ROUND);
        mark.setStrokeJoin(Paint.Join.ROUND);
        thumbRim.setStyle(Paint.Style.STROKE);
        thumbRim.setStrokeWidth(Math.max(1f, Ui.px(1.5f)));
        heading = text(context, 600, 34, 0xFFFFFFFF);
        section = text(context, 600, 15, 0xA6FFFFFF);
        section.setLetterSpacing(0.14f);
        title = text(context, 500, 24, 0xFFFFFFFF);
        subtitle = text(context, 400, 17, 0xA6FFFFFF);
    }

    private static TextPaint text(Context c, int weight, int size, int color) {
        TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        p.setTypeface(Fonts.inter(c, weight));
        p.setTextSize(Ui.px(size));
        p.setColor(color);
        return p;
    }

    void setListener(Listener l) {
        listener = l;
    }

    /** Rebuilds the list and puts focus on {@code start} (or the nearest available row below it), there at once. */
    void setOptions(List<Option> list, int start) {
        options.clear();
        options.addAll(list);
        layoutRows();
        focused = Math.max(0, Math.min(start, options.size() - 1));
        if (!options.isEmpty() && !options.get(focused).enabled) moveFocus(1, false);
        retarget(true, true);
    }

    /** Where each row sits, with a heading wherever the group changes; a row with nothing under its title is one line. */
    private void layoutRows() {
        int n = options.size();
        rowY = new float[n];
        rowHs = new float[n];
        headed = new boolean[n];
        float sectionH = Ui.px(46), y = 0;
        String last = null;
        for (int i = 0; i < n; i++) {
            Option o = options.get(i);
            String group = groupOf(o.section);
            if (!group.equals(last)) {
                y += sectionH;
                headed[i] = true;
                last = group;
            }
            rowY[i] = y;
            rowHs[i] = rowHeight(o);
            y += rowHs[i];
        }
        listH = y;
    }

    boolean isOpen() {
        return getVisibility() == VISIBLE;
    }

    int focusedIndex() {
        return focused;
    }

    int optionCount() {
        return options.size();
    }

    Option option(int index) {
        return options.get(index);
    }

    /** Moves within the list, skipping options that are unavailable; stops at the ends. */
    void moveFocus(int delta) {
        moveFocus(delta, false);
    }

    /**
     * Moves within the list, skipping options that are unavailable. With {@code wrap} (a fresh press) a step past
     * either end goes round to the other, as FirePlayer's lists do; without it (a held key) it stops at the end rather
     * than spinning round and round. Whether focus moved.
     */
    boolean moveFocus(int delta, boolean wrap) {
        int n = options.size();
        if (n == 0) return false;
        int i = focused;
        boolean wrapped = false;
        for (int steps = 0; steps < n; steps++) {
            i += delta;
            if (i < 0 || i >= n) {
                if (!wrap) return false;
                i = (i + n) % n;
                wrapped = true;
            }
            if (options.get(i).enabled) break;
        }
        if (i == focused || !options.get(i).enabled) return false;
        focused = i;
        // Round to the other end, the highlight is there at once and the list glides back to it
        retarget(false, wrapped);
        return true;
    }

    /** The highlight's top within the list now, and where it is going (tests). */
    float highlightTop() {
        return highlightY.value;
    }

    float highlightTarget() {
        return highlightY.target;
    }

    /** The list's scroll now, and where it is going (tests). */
    float scrollNow() {
        return scroll.value;
    }

    float scrollTarget() {
        return scroll.target;
    }

    /** Whether anything is still gliding. */
    boolean gliding() {
        return framing;
    }

    // ---- Glides -----------------------------------------------------------------------------

    private static final float SCROLL_OMEGA = 20f, HIGHLIGHT_OMEGA = 26f;

    /**
     * A critically damped glide whose target can move mid-way, keeping its speed (FirePlayer's Spring, solved exactly
     * per frame, so a slow frame never overshoots).
     */
    static final class Glide {
        final float omega;
        float value, velocity, target;

        Glide(float omega) {
            this.omega = omega;
        }

        void snap(float to) {
            value = target = to;
            velocity = 0f;
        }

        /** Moves on by {@code dt} seconds; false once it has come to rest on its target. */
        boolean step(float dt) {
            float x = value - target, k = velocity + omega * x, e = (float) Math.exp(-omega * dt);
            float nx = (x + k * dt) * e;
            velocity = (velocity - omega * k * dt) * e;
            value = target + nx;
            if (Math.abs(nx) < 0.5f && Math.abs(velocity) < 0.5f * omega) {
                snap(target);
                return false;
            }
            return true;
        }
    }

    /** Points the glides at the focused row (and the scroll that centres it), or puts them there at once. */
    private void retarget(boolean snapScroll, boolean snapHighlight) {
        if (options.isEmpty()) {
            scroll.snap(0);
            highlightY.snap(0);
            highlightH.snap(0);
            invalidate();
            return;
        }
        float s = centredScroll();
        boolean instant = Ui.reducedMotion || !isOpen() || getHeight() == 0;
        if (snapScroll || instant) scroll.snap(s);
        else scroll.target = s;
        if (snapHighlight || instant) {
            highlightY.snap(rowY[focused]);
            highlightH.snap(rowHs[focused]);
        } else {
            highlightY.target = rowY[focused];
            highlightH.target = rowHs[focused];
        }
        if (!framing && (scroll.value != scroll.target || highlightY.value != highlightY.target
                || highlightH.value != highlightH.target)) {
            framing = true;
            lastFrameNanos = 0;
            Choreographer.getInstance().postFrameCallback(frame);
        }
        invalidate();
    }

    private void onFrame(long nanos) {
        if (!framing) return;
        // A late frame moves it on by at most two frames' worth, so it never leaps
        float dt = lastFrameNanos == 0 ? FRAME : Math.max(0.001f, Math.min(2 * FRAME, (nanos - lastFrameNanos) / 1e9f));
        lastFrameNanos = nanos;
        boolean moving = scroll.step(dt) | highlightY.step(dt) | highlightH.step(dt);
        invalidate();
        if (moving && isOpen()) {
            Choreographer.getInstance().postFrameCallback(frame);
        } else {
            framing = false;
            if (moving) retarget(true, true);   // closed mid-way: where it was going
        }
    }

    private static final float FRAME = 1f / 60f;

    /** The scroll that puts the focused row in the middle of the list's window, as far as the list allows. */
    private float centredScroll() {
        float view = listView();
        float s = rowY[focused] + (rowHs[focused] - Ui.px(8)) / 2f - view / 2f;
        return Math.max(0, Math.min(s, Math.max(0, listH - view)));
    }

    /** The height of the part of the panel the list shows. */
    private float listView() {
        float header = Ui.px(92), footer = Ui.px(20), top = Ui.px(138), margin = Ui.px(40);
        float panelH = Math.min(header + listH + footer, getHeight() - margin - top);
        return Math.max(0, panelH - header - footer);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        retarget(true, true);
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility != VISIBLE && framing) {
            framing = false;
            Choreographer.getInstance().removeFrameCallback(frame);
            retarget(true, true);
        }
    }

    void choose() {
        if (focused < 0 || focused >= options.size() || !options.get(focused).enabled) return;
        Option o = options.get(focused);
        if (o.toggle) {
            o.checked = !o.checked;
        } else if (!o.action) {
            // One choice per section: picking a background leaves the widget layout alone, and so on
            for (Option other : options) if (!other.toggle && other.section.equals(o.section)) other.checked = other == o;
        }
        invalidate();
        if (listener != null) listener.onChosen(o);
    }

    @Override
    protected void onDraw(Canvas c) {
        c.drawRect(0, 0, getWidth(), getHeight(), scrim);
        float pad = Ui.px(32), sectionH = Ui.px(46), header = Ui.px(92), footer = Ui.px(20);
        // Hangs under the status capsule, like Control Center; a longer list scrolls inside it
        float top = Ui.px(138), view = listView();
        float panelH = header + view + footer;
        float left = getWidth() - Ui.px(56) - Ui.px(640), right = getWidth() - Ui.px(56);
        float bottom = top + panelH, listTop = top + header, listBottom = bottom - footer;
        float maxScroll = Math.max(0, listH - view);
        float scrolled = Math.max(0, Math.min(scroll.value, maxScroll));
        rect.set(left, top, right, bottom);
        glass.draw(c, rect, Ui.px(40), getLeft(), getTop(), 0.35f);
        c.drawText("Home Screen", left + pad, top + Ui.px(62), heading);

        int layer = c.saveLayer(left, listTop, right, listBottom, null);
        c.clipRect(left, listTop, right, listBottom);
        // The white highlight, under the rows, wherever its glide has got to
        float hiTop = highlightY.value, hiH = highlightH.value;
        if (!options.isEmpty() && hiH > 0) {
            float y = listTop + hiTop - scrolled;
            rect.set(left + Ui.px(16), y, right - Ui.px(16), y + hiH - Ui.px(8));
            row.setColor(0xF2FFFFFF);
            c.drawRoundRect(rect, Ui.px(18), Ui.px(18), row);
        }
        for (int i = 0; i < options.size(); i++) {
            Option o = options.get(i);
            float y = listTop + rowY[i] - scrolled;
            float rowH = rowHs[i];
            if (headed[i]) {
                c.drawText(groupOf(o.section), left + pad, y - sectionH + Ui.px(32), section);
            }
            if (y > listBottom || y + rowH < listTop) continue;
            // How much of the row the highlight covers: its ink turns dark as the highlight arrives
            float covered = Math.min(rowY[i] + rowH, hiTop + hiH) - Math.max(rowY[i], hiTop);
            float lit = Math.max(0f, Math.min(1f, covered / rowH));
            boolean f = lit > 0.5f;
            int ink = mix(o.enabled ? 0xFFFFFFFF : 0x66FFFFFF, 0xFF111317, lit);
            title.setColor(ink);
            subtitle.setColor(mix(o.enabled ? 0xA6FFFFFF : 0x4DFFFFFF, 0xB3111317, lit));
            float textLeft = left + pad + Ui.px(44);
            float textRight = right - pad - (o.toggle ? Ui.px(76) : o.thumb != null ? Ui.px(124) : 0);
            float midY = y + (rowH - Ui.px(8)) / 2f;
            if (hasSubtitle(o)) {
                c.drawText(TextUtils.ellipsize(o.title, title, textRight - textLeft, TextUtils.TruncateAt.END).toString(),
                        textLeft, y + Ui.px(31), title);
                c.drawText(TextUtils.ellipsize(o.subtitle, subtitle, textRight - textLeft, TextUtils.TruncateAt.END).toString(),
                        textLeft, y + Ui.px(56), subtitle);
            } else {
                Paint.FontMetrics fm = title.getFontMetrics();
                c.drawText(TextUtils.ellipsize(o.title, title, textRight - textLeft, TextUtils.TruncateAt.END).toString(),
                        textLeft, midY - (fm.ascent + fm.descent) / 2f, title);
            }
            if (o.toggle) {
                drawSwitch(c, right - pad - Ui.px(60), midY, o.checked, o.enabled, f);
            } else {
                if (o.checked) drawCheck(c, left + pad + Ui.px(14), midY, ink);
                if (o.thumb != null) drawThumb(c, o.thumb, right - pad - Ui.px(112), midY - Ui.px(32), Ui.px(112), Ui.px(63), f);
            }
        }
        // Where more of the list lies beyond an edge, the rows fade out into it instead of being cut (the fade
        // comes in as the list scrolls away from the edge)
        float fade = Ui.px(40);
        float topFade = Math.min(1f, scrolled / fade), bottomFade = Math.min(1f, (maxScroll - scrolled) / fade);
        if (topFade > 0.01f) {
            mask.setShader(new LinearGradient(0, listTop, 0, listTop + fade, alpha(1f - topFade), 0xFF000000, Shader.TileMode.CLAMP));
            c.drawRect(left, listTop, right, listTop + fade, mask);
        }
        if (bottomFade > 0.01f) {
            mask.setShader(new LinearGradient(0, listBottom - fade, 0, listBottom, 0xFF000000, alpha(1f - bottomFade), Shader.TileMode.CLAMP));
            c.drawRect(left, listBottom - fade, right, listBottom, mask);
        }
        c.restoreToCount(layer);
    }

    private static int alpha(float a) {
        return Math.round(Math.max(0f, Math.min(1f, a)) * 255f) << 24;
    }

    /** {@code from} turned {@code t} of the way to {@code to}, channel by channel. */
    static int mix(int from, int to, float t) {
        if (t <= 0f) return from;
        if (t >= 1f) return to;
        int out = 0;
        for (int shift = 0; shift < 32; shift += 8) {
            int a = (from >>> shift) & 0xFF, b = (to >>> shift) & 0xFF;
            out |= Math.round(a + (b - a) * t) << shift;
        }
        return out;
    }

    private final Paint mask = new Paint();

    /**
     * The heading a row goes under: sections of a row or two share one, so the list has fewer
     * headings (what each row does, and its section, stay the same).
     */
    static String groupOf(String section) {
        switch (section) {
            case "UPDATES":
            case "STORAGE":
                return "GLASS HOME";
            case "FEATURED TITLES":
                return "BACKGROUND";
            case "HOME BUTTON":
            case "REMOTE":
            case "CONTROL CENTER":
                return "REMOTE & CONTROL CENTER";
            case "FIRE OS":
            case "HOME ROW":
                return "APPS";
            case "FIREPLAYER PROFILE":
                return "FIREPLAYER";
            default:
                return section;
        }
    }

    private static boolean hasSubtitle(Option o) {
        return o.subtitle != null && !o.subtitle.isEmpty();
    }

    /** A row with a line under its title, or a picture beside it, is taller than one with its title alone. */
    private static float rowHeight(Option o) {
        return hasSubtitle(o) || o.thumb != null ? Ui.px(76) : Ui.px(60);
    }

    {
        mask.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN));
    }

    private void drawCheck(Canvas c, float cx, float cy, int color) {
        mark.setColor(color);
        c.drawLine(cx - Ui.px(9), cy, cx - Ui.px(2), cy + Ui.px(8), mark);
        c.drawLine(cx - Ui.px(2), cy + Ui.px(8), cx + Ui.px(11), cy - Ui.px(9), mark);
    }

    private void drawSwitch(Canvas c, float left, float cy, boolean on, boolean enabled, boolean focused) {
        float w = Ui.px(60), h = Ui.px(34);
        rect.set(left, cy - h / 2f, left + w, cy + h / 2f);
        int onColor = 0xFF34C759, offColor = focused ? 0x33111317 : 0x40FFFFFF;
        track.setColor(on ? onColor : offColor);
        if (!enabled) track.setAlpha(90);
        c.drawRoundRect(rect, h / 2f, h / 2f, track);
        track.setColor(0xFFFFFFFF);
        if (!enabled) track.setAlpha(140);
        float knob = h / 2f - Ui.px(3);
        c.drawCircle(on ? rect.right - h / 2f : rect.left + h / 2f, cy, knob, track);
    }

    private void drawThumb(Canvas c, Bitmap b, float left, float top, float w, float h, boolean focused) {
        BitmapShader shader = new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        float s = Math.max(w / b.getWidth(), h / b.getHeight());
        matrix.setScale(s, s);
        matrix.postTranslate(left + (w - b.getWidth() * s) / 2f, top + (h - b.getHeight() * s) / 2f);
        shader.setLocalMatrix(matrix);
        thumbPaint.setShader(shader);
        rect.set(left, top, left + w, top + h);
        c.drawRoundRect(rect, Ui.px(10), Ui.px(10), thumbPaint);
        thumbRim.setColor(focused ? 0x33111317 : 0x40FFFFFF);
        c.drawRoundRect(rect, Ui.px(10), Ui.px(10), thumbRim);
    }
}
