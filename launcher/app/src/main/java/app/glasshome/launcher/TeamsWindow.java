package app.glasshome.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.Choreographer;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;

/**
 * Home Screen settings › Sports Teams: the leagues as circles of their logos; one opens its teams, and Select on a
 * team follows or unfollows it. It sits where Settings does, the same size and glass. Nothing is kept once it closes:
 * the teams of a league are only listed (and their logos asked for) while that league is open.
 */
final class TeamsWindow extends View {
    interface Listener {
        /** A team followed or unfollowed: every followed team as they now are, to be kept. */
        void onFollowed(List<String> followed);

        /** Back from the leagues: closed, and whether any team was followed or unfollowed while it was open. */
        void onClosed(boolean changed);
    }

    private static final float SCROLL_OMEGA = 20f, FRAME = 1f / 60f;
    private static final long FOCUS_MS = 140;
    private static final int REST_FILL = 0x94373E44, HAIRLINE = 0x26FFFFFF, MIST = 0xFFE4EEFA, RIM = 0xFF86B8EC,
            ACCENT = 0xFF3D8BFF, INK = 0xFF111315;

    private final Glass glass;
    private final Executor net;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint(Paint.ANTI_ALIAS_FLAG),
            check = new Paint(Paint.ANTI_ALIAS_FLAG), bitmap = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final TextPaint heading, hint, name, under, mono, message;
    private final RectF rect = new RectF();
    private final Path tick = new Path();
    private final DecelerateInterpolator decelerate = new DecelerateInterpolator(1.4f);
    private final Runnable invalidator = this::invalidate;
    private Listener listener;

    private final Set<String> followed = new LinkedHashSet<>();
    private boolean changed;
    /** The league open, or null on the leagues. */
    private TeamCatalog.Group group;
    /** Its teams; null while they load, empty if they couldn't be. */
    private List<TeamCatalog.Team> teams;
    private boolean failed;
    /** Bumped as a league opens or the window closes, so a list that comes in late is dropped. */
    private int generation;
    private String[] labels;
    private float labelsFor;

    private int focus, prevFocus = -1, leagueFocus;
    private long focusNanos;
    private final SettingsPanel.Glide scroll = new SettingsPanel.Glide(SCROLL_OMEGA);
    private final Choreographer.FrameCallback frame = this::onFrame;
    private boolean framing;
    private long lastFrameNanos;

    TeamsWindow(Context context, Glass glass, Executor net) {
        super(context);
        this.glass = glass;
        this.net = net;
        setFocusable(true);
        setDefaultFocusHighlightEnabled(false);
        setVisibility(GONE);
        line.setStyle(Paint.Style.STROKE);
        check.setStyle(Paint.Style.STROKE);
        check.setStrokeCap(Paint.Cap.ROUND);
        check.setStrokeJoin(Paint.Join.ROUND);
        check.setColor(0xFFFFFFFF);
        heading = text(context, 600, 34, 0xFFFFFFFF);
        hint = text(context, 600, 15, 0x66FFFFFF);
        hint.setLetterSpacing(0.14f);
        hint.setTextAlign(Paint.Align.RIGHT);
        name = text(context, 500, 20, 0xFFFFFFFF);
        name.setTextAlign(Paint.Align.CENTER);
        under = text(context, 400, 15, 0x66FFFFFF);
        under.setTextAlign(Paint.Align.CENTER);
        mono = text(context, 700, 26, 0xFFFFFFFF);
        mono.setTextAlign(Paint.Align.CENTER);
        message = text(context, 400, 20, 0xA6FFFFFF);
        message.setTextAlign(Paint.Align.CENTER);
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

    boolean isOpen() {
        return getVisibility() == VISIBLE;
    }

    /** Opens on the leagues, with {@code following} (every key kept, those it doesn't list included). */
    void open(List<String> following) {
        followed.clear();
        if (following != null) followed.addAll(following);
        changed = false;
        group = null;
        teams = null;
        leagueFocus = 0;
        setFocus(0, true);
        setVisibility(VISIBLE);
        setAlpha(Ui.reducedMotion ? 1f : 0f);
        animate().alpha(1f).setDuration(Ui.reducedMotion ? 0 : 200).setInterpolator(Ui.EASE).withLayer().start();
        requestFocus();
    }

    /** Back: from a league to the leagues (true), or, on the leagues, closed (false, and the listener told). */
    boolean back() {
        if (group != null) {
            showLeagues();
            return true;
        }
        boolean was = close();
        if (listener != null) listener.onClosed(was);
        return false;
    }

    /** Gone at once, holding nothing; whether any team was followed or unfollowed while it was open. */
    boolean close() {
        boolean was = changed;
        changed = false;
        generation++;
        animate().cancel();
        setVisibility(GONE);
        group = null;
        teams = null;
        labels = null;
        stopFrames();
        return was;
    }

    // ---- What it shows ----------------------------------------------------------------------

    private boolean onLeagues() {
        return group == null;
    }

    private int count() {
        if (onLeagues()) return TeamCatalog.GROUPS.size();
        return teams == null ? 0 : teams.size();
    }

    private int columns() {
        return onLeagues() ? 3 : 4;
    }

    private float diameter() {
        return Ui.px(onLeagues() ? 116 : 92);
    }

    private float cellH() {
        return Ui.px(onLeagues() ? 204 : 160);
    }

    private void showLeagues() {
        generation++;
        group = null;
        teams = null;
        failed = false;
        labels = null;
        setFocus(leagueFocus, true);
    }

    private void openLeague(int index) {
        leagueFocus = index;
        group = TeamCatalog.GROUPS.get(index);
        labels = null;
        failed = false;
        int asked = ++generation;
        if (!group.fetched()) {
            teams = loadNow(group);
            setFocus(0, true);
            return;
        }
        teams = null;
        setFocus(0, true);
        final TeamCatalog.Group g = group;
        final Context app = getContext().getApplicationContext();
        net.execute(() -> {
            List<TeamCatalog.Team> list;
            try {
                list = g.teams(app);
            } catch (Exception e) {
                list = null;
            }
            final List<TeamCatalog.Team> got = list;
            post(() -> {
                if (asked != generation) return;
                teams = got == null ? Collections.emptyList() : got;
                failed = got == null || got.isEmpty();
                labels = null;
                setFocus(0, true);
            });
        });
    }

    private List<TeamCatalog.Team> loadNow(TeamCatalog.Group g) {
        try {
            return g.teams(getContext());
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }

    /** How many of a league's teams are followed. */
    private int followedIn(TeamCatalog.Group g) {
        String prefix = g.key + ":";
        int n = 0;
        for (String key : followed) if (key.startsWith(prefix)) n++;
        return n;
    }

    // ---- Keys -------------------------------------------------------------------------------

    /**
     * D-pad within the grid. A fresh press past the top or bottom goes round to the other end, as Settings does; a held
     * key stops there. Left and Right stop at the ends of a row.
     */
    void move(int direction, boolean freshPress) {
        int n = count();
        if (n == 0) return;
        int cols = columns(), col = focus % cols, row = focus / cols, rows = (n + cols - 1) / cols;
        int to = focus;
        if (direction == View.FOCUS_LEFT) {
            if (col > 0) to = focus - 1;
        } else if (direction == View.FOCUS_RIGHT) {
            if (col < cols - 1 && focus + 1 < n) to = focus + 1;
        } else if (direction == View.FOCUS_UP) {
            if (row > 0) to = focus - cols;
            else if (freshPress && rows > 1) to = Math.min(n - 1, (rows - 1) * cols + col);
        } else if (direction == View.FOCUS_DOWN) {
            if (row < rows - 1) to = Math.min(n - 1, focus + cols);
            else if (freshPress && rows > 1) to = col;
        }
        if (to == focus) return;
        // Round to the other end, the list is there at once (as Settings' highlight is)
        boolean jumped = Math.abs(to / cols - row) > 1;
        setFocus(to, jumped);
    }

    void choose() {
        if (onLeagues()) {
            openLeague(focus);
            return;
        }
        if (teams == null) return;
        if (failed) {
            if (group.fetched()) openLeague(leagueFocus);   // try again
            return;
        }
        if (focus >= teams.size()) return;
        String key = teams.get(focus).key;
        if (!followed.remove(key)) followed.add(key);
        changed = true;
        invalidate();
        if (listener != null) listener.onFollowed(new ArrayList<>(followed));
    }

    /** The followed teams as they are now (tests). */
    List<String> followed() {
        return new ArrayList<>(followed);
    }

    /** The league open, or null (tests). */
    String league() {
        return group == null ? null : group.key;
    }

    int focusedIndex() {
        return focus;
    }

    /** Whether a league's list is still coming (tests). */
    boolean loading() {
        return group != null && teams == null;
    }

    // ---- Motion -----------------------------------------------------------------------------

    private void setFocus(int to, boolean snap) {
        int n = count();
        to = n == 0 ? 0 : Math.max(0, Math.min(to, n - 1));
        prevFocus = snap ? -1 : focus;
        focus = to;
        focusNanos = snap || Ui.reducedMotion ? 0 : System.nanoTime();
        float s = centredScroll();
        if (snap || Ui.reducedMotion || getHeight() == 0) scroll.snap(s);
        else scroll.target = s;
        startFrames();
        invalidate();
    }

    private float listTop() {
        return Ui.px(138) + Ui.px(92);
    }

    private float listBottom() {
        return getHeight() - Ui.px(40) - Ui.px(20);
    }

    private float contentH() {
        int rows = (count() + columns() - 1) / columns();
        return rows * cellH();
    }

    private float centredScroll() {
        float view = listBottom() - listTop();
        float s = (focus / columns()) * cellH() + cellH() / 2f - view / 2f;
        return Math.max(0, Math.min(s, Math.max(0, contentH() - view)));
    }

    /** How lit cell {@code i} is: the focused one rising to 1 over 140 ms, the one before falling to 0. */
    private float lit(int i, long now) {
        if (i != focus && i != prevFocus) return 0f;
        float t = focusNanos == 0 ? 1f : Math.min(1f, (now - focusNanos) / (FOCUS_MS * 1_000_000f));
        float eased = decelerate.getInterpolation(t);
        return i == focus ? eased : 1f - eased;
    }

    private boolean focusSettled(long now) {
        return focusNanos == 0 || now - focusNanos >= FOCUS_MS * 1_000_000L;
    }

    private void startFrames() {
        if (framing || !isOpen()) return;
        framing = true;
        lastFrameNanos = 0;
        Choreographer.getInstance().postFrameCallback(frame);
    }

    private void stopFrames() {
        if (!framing) return;
        framing = false;
        Choreographer.getInstance().removeFrameCallback(frame);
        scroll.snap(scroll.target);
    }

    private void onFrame(long nanos) {
        if (!framing) return;
        float dt = lastFrameNanos == 0 ? FRAME : Math.max(0.001f, Math.min(2 * FRAME, (nanos - lastFrameNanos) / 1e9f));
        lastFrameNanos = nanos;
        boolean moving = scroll.value != scroll.target && scroll.step(dt);
        invalidate();
        if ((moving || !focusSettled(System.nanoTime())) && isOpen()) {
            Choreographer.getInstance().postFrameCallback(frame);
        } else {
            framing = false;
            focusNanos = 0;
            prevFocus = -1;
            scroll.snap(scroll.target);
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        scroll.snap(centredScroll());
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility != VISIBLE) stopFrames();
    }

    // ---- Drawing ----------------------------------------------------------------------------

    @Override
    protected void onDraw(Canvas c) {
        float pad = Ui.px(32), right = getWidth() - Ui.px(56), left = right - Ui.px(640);
        float top = Ui.px(138), bottom = getHeight() - Ui.px(40);
        rect.set(left, top, right, bottom);
        glass.draw(c, rect, Ui.px(40), getLeft(), getTop(), 0.35f);
        c.drawText(onLeagues() ? "Sports Teams" : group.name, left + pad, top + Ui.px(62), heading);
        String note;
        if (onLeagues()) note = followed.isEmpty() ? "CHOOSE A LEAGUE" : followingCount() + " FOLLOWING";
        else note = "BACK FOR LEAGUES";
        c.drawText(note, right - pad, top + Ui.px(58), hint);

        float listTop = listTop(), listBottom = listBottom();
        if (!onLeagues() && (teams == null || failed)) {
            String m = teams == null ? "Loading teams…" : "Couldn't load the teams. Select to try again";
            c.drawText(m, (left + right) / 2f, (listTop + listBottom) / 2f, message);
            return;
        }
        int n = count(), cols = columns();
        float cellW = (right - left - 2 * pad) / cols, cellH = cellH(), d = diameter();
        ensureLabels(cellW - Ui.px(12));
        long now = System.nanoTime();
        int save = c.save();
        c.clipRect(left, listTop, right, listBottom);
        for (int i = 0; i < n; i++) {
            float y = listTop + (i / cols) * cellH - scroll.value;
            if (y > listBottom || y + cellH < listTop) continue;
            float cx = left + pad + (i % cols + 0.5f) * cellW, cy = y + Ui.px(16) + d / 2f;
            float lit = lit(i, now);
            if (onLeagues()) {
                TeamCatalog.Group g = TeamCatalog.GROUPS.get(i);
                int count = followedIn(g);
                drawCircle(c, cx, cy, d, lit, g.logo, g.monogram, false);
                drawLabel(c, cx, cy + d / 2f + Ui.px(40), labels[i], lit);
                under.setColor(count > 0 ? 0xFF9CC3FF : 0x66FFFFFF);
                c.drawText(count > 0 ? count + " following" : "None followed", cx, cy + d / 2f + Ui.px(66), under);
            } else {
                TeamCatalog.Team t = teams.get(i);
                boolean on = followed.contains(t.key);
                drawCircle(c, cx, cy, d, lit, t.logo, t.key.substring(t.key.indexOf(':') + 1), on);
                drawLabel(c, cx, cy + d / 2f + Ui.px(38), labels[i], lit);
            }
        }
        c.restoreToCount(save);
    }

    private int followingCount() {
        int n = 0;
        for (TeamCatalog.Group g : TeamCatalog.GROUPS) n += followedIn(g);
        return n;
    }

    /** The names, cut to fit their cells once per list rather than on every frame. */
    private void ensureLabels(float width) {
        if (labels != null && labelsFor == width && labels.length == count()) return;
        int n = count();
        labels = new String[n];
        labelsFor = width;
        for (int i = 0; i < n; i++) {
            String s = onLeagues() ? TeamCatalog.GROUPS.get(i).name : teams.get(i).name;
            labels[i] = TextUtils.ellipsize(s, name, width, TextUtils.TruncateAt.END).toString();
        }
    }

    private void drawLabel(Canvas c, float cx, float baseline, String label, float lit) {
        name.setColor(SettingsPanel.mix(0xB3FFFFFF, 0xFFFFFFFF, lit));
        name.setFakeBoldText(lit > 0.5f);
        c.drawText(label, cx, baseline, name);
        name.setFakeBoldText(false);
    }

    /**
     * A logo in a glass circle; focused, it grows a little and turns FirePlayer's mist with its sky rim. A followed team
     * has a blue ring and a blue check.
     */
    private void drawCircle(Canvas c, float cx, float cy, float d, float lit, String logo, String monogram, boolean on) {
        float r = d / 2f * (1f + 0.08f * lit);
        fill.setColor(SettingsPanel.mix(REST_FILL, MIST, lit));
        c.drawCircle(cx, cy, r, fill);
        if (lit > 0f) {
            line.setStrokeWidth(Ui.px(3));
            line.setColor((Math.round(lit * 255) << 24) | (RIM & 0xFFFFFF));
            c.drawCircle(cx, cy, r + Ui.px(1.5f), line);
        } else {
            line.setStrokeWidth(Math.max(1f, Ui.px(1.5f)));
            line.setColor(on ? ACCENT : HAIRLINE);
            if (on) line.setStrokeWidth(Ui.px(3));
            c.drawCircle(cx, cy, r, line);
        }
        Bitmap b = logo == null ? null
                : ImageCache.get(getContext()).get(Sports.logo(logo, 160), Math.round(d * 0.7f), true, invalidator);
        if (b != null) {
            float side = r * 2f * 0.64f, scale = Math.min(side / b.getWidth(), side / b.getHeight());
            float w = b.getWidth() * scale, h = b.getHeight() * scale;
            rect.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f);
            c.drawBitmap(b, null, rect, bitmap);
        } else {
            mono.setColor(SettingsPanel.mix(0xFFFFFFFF, INK, lit));
            mono.setTextSize(Ui.px(monogram.length() > 3 ? 22 : 26) * (1f + 0.08f * lit));
            Paint.FontMetrics fm = mono.getFontMetrics();
            c.drawText(monogram, cx, cy - (fm.ascent + fm.descent) / 2f, mono);
        }
        if (on) {
            float br = Ui.px(15), bx = cx + r * 0.72f, by = cy - r * 0.72f;
            fill.setColor(0xFF181A20);
            c.drawCircle(bx, by, br + Ui.px(3), fill);
            fill.setColor(ACCENT);
            c.drawCircle(bx, by, br, fill);
            check.setStrokeWidth(Ui.px(3));
            tick.rewind();
            tick.moveTo(bx - br * 0.42f, by + br * 0.02f);
            tick.lineTo(bx - br * 0.1f, by + br * 0.34f);
            tick.lineTo(bx + br * 0.46f, by - br * 0.32f);
            c.drawPath(tick, check);
        }
    }
}
