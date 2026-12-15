package app.glasshome.launcher;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.BlurMaskFilter;
import android.graphics.Color;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LightingColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.Choreographer;
import android.view.View;
import android.view.ViewGroup;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * One tvOS-style browse page (Movies, TV Shows, Sports): a full-screen hero carousel with the first
 * shelf peeking below it, then shelves of cards. Moving down scrolls the hero away and settles the
 * focused shelf near the top, while the hero's picture gives way to Home's own background, darkened;
 * moving along a shelf slides it. The whole page is one focus target that keeps its own position
 * (a hero button, or a shelf and card), moved by HomeActivity's remote handling.
 *
 * The page draws itself in parts, each a child view: the background and the hero's text ({@link Layer}), and one
 * {@link Shelf} per shelf, whose cards are each a view of their own ({@link Cell}) on a strip that slides. The GPU
 * redraws only the parts that changed: scrolling moves the shelves without drawing them again, and sliding a shelf
 * moves its strip, so only the card growing and the one settling back are drawn again (FirePlayer's rows move the
 * same way). Cards are drawn by hand rather than laid out.
 *
 * Every motion is a glide ({@link Glide}): a critically damped spring stepped once per frame, that keeps its speed
 * when a new press sends it further. Presses in quick succession, or a held D-pad, carry a shelf along card by card
 * without ever jumping it to where the last press was going, or back.
 */
final class ShelfPage extends ViewGroup {
    interface Listener {
        void onAction(ShelfPage page, PageModel.Feature feature, PageModel.Action action);

        void onCard(ShelfPage page, PageModel.Shelf shelf, PageModel.Card card);

        /** The hero's artwork changed, so the glass above it needs a new backdrop. */
        void onHeroShown(ShelfPage page);

        /** Focus moved into the shelves (the top bar steps aside) or back to the hero. */
        void onScrolled(ShelfPage page, boolean intoShelves);

        /** The hero's artwork has come in after it was shown: the glass above it needs its backdrop again. */
        default void onBackdropChanged(ShelfPage page) {
        }
    }

    // Geometry in design px (1920 wide)
    private static final int LEFT = 106, RIGHT = 1814;
    private static final int HERO_BOTTOM = 800;         // bottom of the hero's button row
    private static final int FIRST_ROW_TOP = 880;       // the first shelf peeks below the hero
    private static final int FOCUS_ROW_TOP = 170;       // a focused shelf settles here
    /** How dark the background gets at the top edge once the page is down among the shelves. */
    private static final int TOP_DIM = 0x33000000;
    private static final int TITLE_H = 56, CAPTION_H = 78, ROW_GAP = 30;
    private static final int CARD_W = 372, CARD_H = 209, CARD_GAP = 32;
    private static final int POSTER_W = 222, POSTER_H = 333, RANK_W = 124, POSTER_GAP = 22;
    private static final int RADIUS = 14;
    /**
     * How much bigger the chosen card is. It grows from its top-left corner, so it stays under the shelf's title and
     * clear of it, and the cards after it move along to make room (as Prime Video's rows do).
     */
    private static final float CARD_SCALE = 1.14f;
    /** The white outline round the chosen card: its gap from the card, and its width. */
    private static final float RING_GAP = 5f, RING_W = 4f;
    private static final long HERO_EVERY_MS = 8000, HERO_FADE_MS = 650;
    /** Room around a shelf's own band for its focused card to grow into and cast its shadow. */
    private static final int ROW_MARGIN = 40;
    /** Room round a card in its own view, for its growth, ring and shadow. */
    private static final int CELL_PAD = 64;
    /** How far Home's background is darkened under the shelves. */
    private static final float SHELF_DIM = 0.6f;
    /** The parts of the page that are not shelves (shelves are numbered from 0). */
    private static final int BACKDROP = -2, HERO = -1;
    /**
     * The glides, FirePlayer's (RowMotion, VodPage): a shelf's place and the page's scroll settle in about 0.3 s
     * (omega 14), the chosen card's growth a touch quicker (16).
     */
    static final float ROW_OMEGA = 14f, GROW_OMEGA = 16f, SCROLL_OMEGA = 14f;
    private static final float FRAME = 1f / 60f;
    /** On Sports, Home's background shows through the dark side of a game's colours. */
    static boolean seeThroughGames = true;

    final String name;
    private final FeaturePainter painter;
    private final ImageCache images;
    private Listener listener;
    private PageModel model;
    /** Continue Watching, kept above the other shelves across refreshes (see {@link #setTopShelf}); or null. */
    private PageModel.Shelf top;
    // A card taken off the top shelf: it fades where it was while the cards on one side of it close the gap (those
    // after it, or, when focus is after it, those before it, so the chosen card stays still)
    private PageModel.Card gone;
    private Labels goneLabels;
    private int goneAt;
    private boolean goneLeft;
    private float goneFocus, gapT = 1f;
    private ValueAnimator gapAnim;
    // A card's menu is open (see HomeActivity): the rest of the page dims back, the card's caption makes way
    private float menuT;
    private ValueAnimator menuAnim;
    private static final float MENU_DIM = 0.5f;
    private String message = "";
    private long loadedAt;

    // Focus: row -1 is the hero (button = its focused button); otherwise a shelf and its column
    private int row = -1, button;
    private int[] cols = new int[0];
    /** Each shelf's place (how far its strip has slid, px) and how far its chosen card has grown (0 to 1). */
    private Glide[] pos = new Glide[0], grow = new Glide[0];
    private float[] rowTop = new float[0];   // screen px, before scrolling
    private final Glide scroll = new Glide(SCROLL_OMEGA, 0.5f);
    private float scrollY;
    private ValueAnimator heroAnim;
    /** The shelf focus is on while the page has focus (its chosen card grows), and its card; or MIN_VALUE. */
    private int focusRow = Integer.MIN_VALUE, focusCol;
    private int hero, heroFrom = -1;
    private float heroFade = 1f;
    private boolean intoShelves;
    /** The hero's buttons: which has focus, and how far each is towards its focused look. */
    private final HeroLook.PillFocus heroPills;

    private final Choreographer.FrameCallback frame = this::onFrame;
    private boolean framing;
    private long lastFrameNanos;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint art = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sheen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint shelfTitle = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint cardTitle = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint cardSub = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint rank = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint messagePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint credit = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint abbr = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint bigScore = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint chip = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Matrix matrix = new Matrix();
    /** Card pictures' shaders, for the cards drawn lately (a shader holds its picture, so the cache is kept small). */
    private static final int MAX_SHADERS = 48;
    private final Map<Bitmap, BitmapShader> shaders = new LinkedHashMap<Bitmap, BitmapShader>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Bitmap, BitmapShader> eldest) {
            return size() > MAX_SHADERS;
        }
    };
    /** The hero's logos come in: only the hero's text is drawn again. */
    private final Runnable heroArt;
    /** The hero's artwork come in: the page draws it, and the bars' glass is frosted from it (it was graphite). */
    private final Runnable heroArtIn;

    // The parts, and what each was last drawn with, so that only parts that change are redrawn
    private final Layer backdropLayer, heroLayer;
    private Shelf[] rows = new Shelf[0];
    private boolean[] rowDrawn = new boolean[0];   // false: too far off screen to have been drawn
    private float drawnShown = -1f, drawnTextAlpha = -1f;

    // Home's own background, which the page settles on under the shelves
    private Bitmap home;
    private BitmapShader homeShader;
    private int homeShaderW, homeShaderH;
    private final Paint homePaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint colourPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final ColorFilter[] dimFilters = new ColorFilter[256];
    /** Games' colours by game, made over Home's background (clear on their dark side) and on their own. */
    private final Map<String, Bitmap> clearColours = new LinkedHashMap<>(), darkColours = new LinkedHashMap<>();
    private final Runnable advance = new Runnable() {
        @Override
        public void run() {
            if (model != null && model.hero.size() > 1 && !(isFocused() && row == -1)) showHero((hero + 1) % model.hero.size());
            schedule();
        }
    };

    /**
     * A single shelf laid into Home's own page (Home's Continue Watching): no backdrop, no hero and no scrolling of its
     * own; Home places and moves it.
     */
    private final boolean embedded;

    ShelfPage(Context context, String name) {
        this(context, name, false);
    }

    ShelfPage(Context context, String name, boolean embedded) {
        super(context);
        this.name = name;
        this.embedded = embedded;
        painter = new FeaturePainter(context);
        images = ImageCache.get(context);
        setFocusable(true);
        setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        setDefaultFocusHighlightEnabled(false);
        setContentDescription(name);
        setChildrenDrawingOrderEnabled(true);
        backdropLayer = new Layer(BACKDROP);
        heroLayer = new Layer(HERO);
        addView(backdropLayer);
        addView(heroLayer);
        heroArt = heroLayer::invalidate;
        heroArtIn = () -> {
            backdropLayer.invalidate();
            if (listener != null && model != null) listener.onBackdropChanged(this);
        };
        heroPills = new HeroLook.PillFocus(heroLayer::invalidate);
        FeaturePainter.style(shelfTitle, context, 600, 28, 0xF2FFFFFF);
        FeaturePainter.style(cardTitle, context, 500, 22, 0xF2FFFFFF);
        FeaturePainter.style(cardSub, context, 400, 19, 0x99FFFFFF);
        FeaturePainter.style(rank, context, 800, 250, 0xFFFFFFFF);
        rank.setTextAlign(Paint.Align.RIGHT);
        rank.setLetterSpacing(-0.06f);
        FeaturePainter.style(messagePaint, context, 500, 30, 0xB3FFFFFF);
        FeaturePainter.style(credit, context, 400, 17, 0x73FFFFFF);
        FeaturePainter.style(abbr, context, 700, 22, 0xFFFFFFFF);
        abbr.setTextAlign(Paint.Align.CENTER);
        FeaturePainter.style(bigScore, context, 700, 44, 0xFFFFFFFF);
        bigScore.setTextAlign(Paint.Align.CENTER);
        FeaturePainter.style(chip, context, 700, 15, 0xFFFFFFFF);
        FeaturePainter.style(titleCard, context, 600, 30, 0xE6FFFFFF);
        titleCard.setTextAlign(Paint.Align.CENTER);
        chip.setLetterSpacing(0.06f);
        shadow.setColor(0xFF000000);
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(Math.max(1.5f, Ui.px(2f)));
        ring.setStyle(Paint.Style.STROKE);
        ring.setColor(Color.WHITE);
    }

    void setListener(Listener l) {
        listener = l;
    }

    /** Another app is in front: gives back the pictures that are made again when next drawn. */
    void trimMemory() {
        painter.release();
        clearColours.clear();
        darkColours.clear();
        shaders.clear();
    }

    /** Home's own background, which the page settles on once the hero has scrolled away. */
    void setHomeBackground(Bitmap b) {
        if (b == home) return;
        home = b;
        homeShader = null;
        shelvesFrost = null;
        heroFrost = null;   // a game's frost shows this background through its colours
        frostTicket++;      // and one on its way was made with the old one
        frostPending = false;
        clearColours.clear();   // a game's colours are clear where this shows through
        backdropLayer.invalidate();
        if (listener != null && model != null) listener.onHeroShown(this);
    }

    // ---- Parts ------------------------------------------------------------------------------

    /** The backdrop or the hero's text, drawn by the page; each covers the page. */
    private final class Layer extends View {
        final int part;

        Layer(int part) {
            super(ShelfPage.this.getContext());
            this.part = part;
        }

        @Override
        protected void onDraw(Canvas c) {
            if (part == BACKDROP) drawBackdrop(c);
            else drawHero(c);
        }
    }

    /**
     * Shelf {@code part} in its own band, ROW_MARGIN above the shelf to ROW_MARGIN below it: its title, and its cards
     * on a {@link Strip} that slides. A shelf far off screen is left blank until it comes near (see applyScroll), so
     * it does not ask for its artwork early.
     */
    private final class Shelf extends ViewGroup {
        int part;
        PageModel.Shelf shelf;
        final Strip strip;

        Shelf(int part) {
            super(ShelfPage.this.getContext());
            this.part = part;
            strip = new Strip(this);
            addView(strip);
        }

        /** Shows {@code s}: the strip's cards are kept and only told what they show now. */
        void bind(int r, PageModel.Shelf s) {
            part = r;
            if (shelf != s) {
                boolean restyled = shelf == null || shelf.style != s.style;
                shelf = s;
                invalidate();
                if (restyled) requestLayout();
            }
            strip.bind(s);
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int w = MeasureSpec.getSize(widthSpec), h = MeasureSpec.getSize(heightSpec);
            setMeasuredDimension(w, h);
            strip.measure(MeasureSpec.makeMeasureSpec(strip.contentWidth(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            strip.layout(0, 0, strip.getMeasuredWidth(), strip.getMeasuredHeight());
        }

        @Override
        protected void dispatchDraw(Canvas c) {
            if (model == null || part >= model.shelves.size() || shelf == null) return;
            rowDrawn[part] = near(part);
            if (!rowDrawn[part]) return;
            c.drawText(shelf.title, Ui.px(LEFT), Ui.px(ROW_MARGIN) + Ui.px(36), shelfTitle);
            super.dispatchDraw(c);
        }
    }

    /**
     * A shelf's cards at fixed places, card i at i x the shelf's pitch, wider than the screen: the shelf's glide moves
     * it with translationX alone, and nothing is laid out as it slides. Only the cards near what the screen shows are
     * drawn (and so ask for their artwork), worked out again as a card comes in or goes. The card growing most is
     * drawn last, above its neighbours; a card taken away is drawn here, under the others, as it fades.
     */
    private final class Strip extends ViewGroup {
        final Shelf owner;
        /** The cards drawn when it was last drawn (first to last), and the one drawn last. */
        int first = 0, last = -1, top = -1;
        /** The artwork of the card taken away come in. */
        final Runnable arrived = this::invalidate;

        Strip(Shelf owner) {
            super(ShelfPage.this.getContext());
            this.owner = owner;
            setChildrenDrawingOrderEnabled(true);
            setWillNotDraw(false);
        }

        void bind(PageModel.Shelf s) {
            int n = s.cards.size();
            boolean changed = getChildCount() != n;
            while (getChildCount() > n) removeViewAt(getChildCount() - 1);
            while (getChildCount() < n) addView(new Cell(owner));
            for (int i = 0; i < n; i++) ((Cell) getChildAt(i)).bind(i, s.cards.get(i));
            if (changed) requestLayout();
            invalidate();
        }

        int contentWidth() {
            PageModel.Shelf s = owner.shelf;
            int n = s == null ? 0 : s.cards.size();
            return Math.round(Ui.px(LEFT) + n * (s == null ? 0 : pitch(s))) + cellWidth(s);
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int w = MeasureSpec.getSize(widthSpec), h = MeasureSpec.getSize(heightSpec);
            setMeasuredDimension(w, h);
            int cw = cellWidth(owner.shelf);
            for (int i = 0; i < getChildCount(); i++) {
                getChildAt(i).measure(MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
            }
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            if (owner.shelf == null) return;
            float pitch = pitch(owner.shelf);
            for (int i = 0; i < getChildCount(); i++) {
                View c = getChildAt(i);
                int x = Math.round(Ui.px(LEFT) + i * pitch) - Ui.px(CELL_PAD);
                c.layout(x, 0, x + c.getMeasuredWidth(), c.getMeasuredHeight());
            }
        }

        @Override
        protected int getChildDrawingOrder(int count, int i) {
            int t = top;
            if (t < 0 || t >= count || i < t) return i;
            return i == count - 1 ? t : i + 1;
        }

        @Override
        protected void dispatchDraw(Canvas c) {
            PageModel.Shelf s = owner.shelf;
            if (s == null) return;
            int r = owner.part;
            first = firstShown(r);
            last = lastShown(r);
            if (r == 0 && s == ShelfPage.this.top && gone != null) {
                // Where it was: the cards after it are numbered one less when those before it close the gap
                float x = Ui.px(LEFT) + goneAt * pitch(s) - (goneLeft ? pitch(s) + growth(s) * goneFocus : 0f);
                drawGone(c, s, x, Ui.px(ROW_MARGIN + TITLE_H), arrived);
            }
            super.dispatchDraw(c);
            // Ask for the next card's artwork before it slides in
            if (last + 1 < s.cards.size()) prefetch(s, s.cards.get(last + 1));
        }

        @Override
        protected boolean drawChild(Canvas canvas, View child, long drawingTime) {
            int i = ((Cell) child).index;
            if (i < first || i > last) return false;
            return super.drawChild(canvas, child, drawingTime);
        }
    }

    /** One card, drawn by the page in a view of its own with room round it; it moves along its strip by translationX. */
    private final class Cell extends View {
        final Shelf owner;
        int index;
        PageModel.Card card;
        Labels labels;
        /** How far it is grown and ringed (FirePlayer's share), 0 to 1; how much of its captions shows. */
        float share, captions = 1f;
        /** Its artwork come in: this card alone is drawn again. */
        final Runnable arrived = this::invalidate;

        Cell(Shelf owner) {
            super(ShelfPage.this.getContext());
            this.owner = owner;
        }

        void bind(int i, PageModel.Card c) {
            index = i;
            if (card != c) {
                card = c;
                labels = null;
                invalidate();
            }
        }

        void setShare(float s) {
            if (s == share) return;
            share = s;
            invalidate();
        }

        void setCaptions(float c) {
            if (c == captions) return;
            captions = c;
            invalidate();
        }

        /** Faded as a whole (the menu dims it) without an offscreen layer: its parts hardly overlap. */
        @Override
        public boolean hasOverlappingRendering() {
            return false;
        }

        @Override
        protected void onDraw(Canvas c) {
            PageModel.Shelf s = owner.shelf;
            if (s == null || card == null) return;
            if (labels == null) labels = new Labels(s, card);
            drawCard(c, s, card, labels, Ui.px(CELL_PAD), Ui.px(ROW_MARGIN + TITLE_H), share, captions, arrived);
        }
    }

    /** What a card says, fitted to its width once (not on every frame of a slide): its captions and its rank. */
    private final class Labels {
        final String title, subtitle, rankText;
        final float rankSize;
        /** Its artwork, at the size it is drawn. */
        final ImageCache.Ref art;
        /** Its name on a card with no artwork; worked out when first needed. */
        String plain;

        Labels(PageModel.Shelf s, PageModel.Card card) {
            boolean poster = s.style == PageModel.Style.RANKED;
            float w = Ui.px(poster ? POSTER_W : CARD_W);
            art = new ImageCache.Ref(card.imageUrl, cardImageWidth(s), false);
            title = TextUtils.ellipsize(card.title, cardTitle, w, TextUtils.TruncateAt.END).toString();
            subtitle = card.subtitle.isEmpty() ? "" : TextUtils.ellipsize(card.subtitle, cardSub, w, TextUtils.TruncateAt.END).toString();
            if (poster) {
                // The rank stands just left of the poster, tucked a little behind it; "10" is narrowed to fit
                rankText = String.valueOf(card.rank);
                float room = Ui.px(RANK_W + 6) + Ui.px(10);
                rank.setTextSize(Ui.px(230));
                float tw = rank.measureText(rankText);
                rankSize = tw > room ? Ui.px(230) * room / tw : Ui.px(230);
            } else {
                rankText = "";
                rankSize = 0f;
            }
        }
    }

    private int cellWidth(PageModel.Shelf s) {
        float item = s != null && s.style == PageModel.Style.RANKED ? Ui.px(RANK_W) + Ui.px(POSTER_W) * CARD_SCALE : Ui.px(CARD_W) * CARD_SCALE;
        return Math.round(item + 2 * Ui.px(CELL_PAD) * CARD_SCALE);
    }

    /** The first and last card of shelf {@code r} that can show on screen where its glide is now. */
    private int firstShown(int r) {
        PageModel.Shelf s = model.shelves.get(r);
        float x = pos[r].value;
        // One more on the left: a gap closing moves cards along from there
        int f = (int) Math.floor((x - Ui.px(LEFT) + Ui.px(CELL_PAD) - cellWidth(s)) / pitch(s)) - 1;
        return Math.max(0, f);
    }

    private int lastShown(int r) {
        PageModel.Shelf s = model.shelves.get(r);
        float x = pos[r].value, w = getWidth() > 0 ? getWidth() : Ui.px(Ui.DESIGN_WIDTH);
        int l = (int) Math.floor((w + x - Ui.px(LEFT) + Ui.px(CELL_PAD)) / pitch(s));
        return Math.min(s.cards.size() - 1, l);
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int w = MeasureSpec.getSize(widthSpec), h = MeasureSpec.getSize(heightSpec);
        setMeasuredDimension(w, h);
        for (int i = 0; i < getChildCount(); i++) {
            View v = getChildAt(i);
            int lh = v instanceof Shelf ? Math.round(rowHeight(model.shelves.get(((Shelf) v).part))) + 2 * Ui.px(ROW_MARGIN) : h;
            v.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(lh, MeasureSpec.EXACTLY));
        }
    }

    /** The backdrop and the hero's text cover the page; each shelf sits in its band, moved up by the scroll. */
    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        for (int i = 0; i < getChildCount(); i++) {
            View v = getChildAt(i);
            int y = v instanceof Shelf ? Math.round(rowTop[((Shelf) v).part]) - Ui.px(ROW_MARGIN) : 0;
            v.layout(0, y, v.getMeasuredWidth(), y + v.getMeasuredHeight());
        }
    }

    /** The shelf with the focused card draws last, so the card's growth and shadow lie over its neighbours. */
    @Override
    protected int getChildDrawingOrder(int count, int i) {
        int focused = focusRow >= 0 && focusRow < rows.length ? 2 + focusRow : -1;
        if (focused < 0 || i < focused) return i;
        return i == count - 1 ? focused : i + 1;
    }

    /** Everything drawn again: new content, or the page's focus come or gone. */
    private void invalidateAll() {
        backdropLayer.invalidate();
        heroLayer.invalidate();
        for (Shelf s : rows) invalidateShelf(s);
        invalidate();
    }

    private static void invalidateShelf(Shelf s) {
        s.invalidate();
        s.strip.invalidate();
        for (int i = 0; i < s.strip.getChildCount(); i++) s.strip.getChildAt(i).invalidate();
    }

    /**
     * After a scroll: the shelves move with it without being drawn again, a shelf coming near the
     * screen is drawn for the first time, and the backdrop and hero text redraw while they change.
     */
    private void applyScroll() {
        for (int r = 0; r < rows.length; r++) {
            rows[r].setTranslationY(-scrollY);
            if (!rowDrawn[r] && near(r)) rows[r].invalidate();
        }
        float shown = shelvesShown();
        if (shown != drawnShown) backdropLayer.invalidate();
        float textAlpha = heroTextAlpha();
        if (textAlpha > 0f || drawnTextAlpha != 0f) heroLayer.invalidate();
        invalidate();   // the top fade and the credit line
    }

    /** Within a screen of the visible area: drawn, and asking for its artwork. */
    private boolean near(int r) {
        float top = rowTop[r] - scrollY, h = getHeight() > 0 ? getHeight() : Ui.px(1080);
        return top < 2 * h && top + rowHeight(model.shelves.get(r)) > -h;
    }

    /** 0 while the hero is on screen, 1 once its banner has scrolled away. */
    private float shelvesShown() {
        return Math.min(1f, scrollY / Ui.px(700));
    }

    private float heroTextAlpha() {
        return 1f - Math.min(1f, scrollY / Ui.px(420));
    }

    // ---- Motion -----------------------------------------------------------------------------

    /**
     * Shelf {@code r} where its glides are now, with translations only: its strip slid to its place, and each card
     * grown by its share of the chosen card's growth and moved along by the growth of those before it (FirePlayer's
     * RowMotion). Between two cards the growth passes from one to the next as the shelf slides. Only a card whose
     * growth changed is drawn again, and the strip only when a card comes into view or goes, or another draws on top.
     */
    private void applyRow(int r) {
        if (model == null || r < 0 || r >= rows.length || r >= pos.length) return;
        PageModel.Shelf s = model.shelves.get(r);
        Strip strip = rows[r].strip;
        float p = pitch(s), x = pos[r].value, g = grow[r].value, f = x / p, growth = growth(s);
        strip.setTranslationX(-x);
        boolean closing = r == 0 && s == top && gone != null;
        float gap = closing ? gapWidth(s) : 0f;
        boolean menuRow = r == focusRow && menuT > 0f;
        int most = -1;
        float best = 0f;
        for (int i = 0; i < strip.getChildCount(); i++) {
            Cell cell = (Cell) strip.getChildAt(i);
            float share = Math.max(0f, 1f - Math.abs(i - f)) * g;
            float shift = growth * g * Math.max(0f, Math.min(1f, i - f));
            if (closing) shift += goneLeft ? (i < goneAt ? -gap : 0f) : (i >= goneAt ? gap : 0f);
            cell.setTranslationX(shift);
            cell.setShare(share);
            boolean chosen = r == focusRow && i == cols[r];
            cell.setCaptions(chosen ? 1f - menuT : 1f);
            // While a card's menu is open, the shelf's other cards dim back
            cell.setAlpha(menuRow && !chosen ? 1f - MENU_DIM * menuT : 1f);
            if (share > best) {
                best = share;
                most = i;
            }
        }
        if (most != strip.top || firstShown(r) != strip.first || lastShown(r) != strip.last || closing) strip.invalidate();
        strip.top = most;
    }

    private void applyRows() {
        for (int r = 0; r < rows.length; r++) applyRow(r);
    }

    /** How wide the gap left by a card taken away still is: its place (and its growth, if it was chosen), closing. */
    private float gapWidth(PageModel.Shelf s) {
        return (pitch(s) + growth(s) * goneFocus) * (1f - gapT);
    }

    /** Starts the frame callback that steps the glides, if it isn't running. */
    private void kick() {
        if (framing) return;
        framing = true;
        lastFrameNanos = 0;
        Choreographer.getInstance().postFrameCallback(frame);
    }

    private void onFrame(long nanos) {
        if (!framing) return;
        if (!isAttachedToWindow()) {
            // Gone from the screen mid-way: where it was going
            framing = false;
            settleGlides();
            return;
        }
        // A late frame moves it on by at most two frames' worth, so it never leaps
        float dt = lastFrameNanos == 0 ? FRAME : Math.max(0.001f, Math.min(2 * FRAME, (nanos - lastFrameNanos) / 1e9f));
        lastFrameNanos = nanos;
        boolean moving = false;
        if (scroll.moving()) {
            moving = scroll.step(dt);
            scrollY = scroll.value;
            applyScroll();
        }
        for (int r = 0; r < pos.length; r++) {
            if (!pos[r].moving() && !grow[r].moving()) continue;
            boolean m = pos[r].step(dt);
            m |= grow[r].step(dt);
            moving |= m;
            applyRow(r);
        }
        if (moving) Choreographer.getInstance().postFrameCallback(frame);
        else framing = false;
    }

    /** Every glide straight to where it is going. */
    private void settleGlides() {
        scroll.snap(scroll.target);
        scrollY = scroll.value;
        for (int r = 0; r < pos.length; r++) {
            pos[r].snap(pos[r].target);
            grow[r].snap(grow[r].target);
        }
        if (model != null) {
            applyScroll();
            applyRows();
        }
    }

    private static Glide rowGlide() {
        return new Glide(ROW_OMEGA, 0.25f);
    }

    private static Glide growGlide() {
        return new Glide(GROW_OMEGA, 0.001f);
    }

    /** Where shelf {@code r} has slid to, px (tests). */
    float rowOffset(int r) {
        return r >= 0 && r < pos.length ? pos[r].value : 0f;
    }

    /** Whether anything on the page is still gliding (tests). */
    boolean gliding() {
        return framing;
    }

    /** How far card {@code i} of shelf {@code r} is grown, 0 to 1: its share of the shelf's growth where the shelf is now. */
    private float share(int r, int i) {
        if (r < 0 || r >= pos.length) return 0f;
        float f = pos[r].value / pitch(model.shelves.get(r));
        return Math.max(0f, 1f - Math.abs(i - f)) * grow[r].value;
    }

    // ---- Content ----------------------------------------------------------------------------

    /** New content; on a refresh the focused shelf and card stay where they were, and what was gliding glides on. */
    void setModel(PageModel m) {
        boolean first = model == null;
        if (top != null && (m.shelves.isEmpty() || m.shelves.get(0) != top)) m.shelves.add(0, top);
        model = m;
        heroArts.clear();
        endGap();
        message = "";
        loadedAt = Clock.now();
        prepareScoreCards();
        int n = m.shelves.size();
        int[] oldCols = cols;
        Glide[] oldPos = pos, oldGrow = grow;
        cols = new int[n];
        pos = new Glide[n];
        grow = new Glide[n];
        for (int i = 0; i < n; i++) {
            pos[i] = i < oldPos.length ? oldPos[i] : rowGlide();
            grow[i] = i < oldGrow.length ? oldGrow[i] : growGlide();
            if (i < oldCols.length) cols[i] = Math.min(oldCols[i], Math.max(0, m.shelves.get(i).cards.size() - 1));
            // The chosen card stays at the left (see setCol)
            float target = cols[i] * pitch(m.shelves.get(i));
            if (first || i >= oldPos.length) pos[i].snap(target);
            else pos[i].target = target;
        }
        layoutRows();
        rebuildParts();
        if (hero >= m.hero.size()) hero = 0;
        heroFrom = -1;
        heroFade = 1f;
        if (row >= n || (row >= 0 && !focusable(row))) row = -1;
        if (row == -1 && m.hero.isEmpty()) row = next(-1, 1);
        if (row == -1) button = Math.min(button, Math.max(0, heroActions() - 1));
        scroll.snap(targetScroll());
        scrollY = scroll.value;
        markFocus(!first);
        updatePills(false);
        schedule();
        applyScroll();
        applyRows();
        invalidateAll();
        kick();
        if (listener != null) listener.onHeroShown(this);
        prefetchNextHero();
    }

    /** What the score cards show, worked out once per game when it comes rather than on every frame. */
    private void prepareScoreCards() {
        Map<Sports.Game, ScoreCard> kept = new java.util.HashMap<>(scoreCards);
        scoreCards.clear();
        for (PageModel.Shelf s : model.shelves) {
            if (s.style != PageModel.Style.SCORE) continue;
            for (PageModel.Card card : s.cards) {
                if (card.game == null) continue;
                ScoreCard known = kept.get(card.game);
                if (known != null) scoreCards.put(card.game, known);
                else scoreCard(card.game);
            }
        }
    }

    /** A shelf view per shelf, after the backdrop and the hero's text: those there already are kept, and told what they show. */
    private void rebuildParts() {
        int n = model.shelves.size();
        Shelf[] old = rows;
        Shelf[] next = new Shelf[n];
        for (int r = 0; r < n; r++) {
            Shelf s = r < old.length ? old[r] : null;
            if (s == null) {
                s = new Shelf(r);
                addView(s);
            }
            s.bind(r, model.shelves.get(r));
            next[r] = s;
        }
        for (int r = n; r < old.length; r++) removeView(old[r]);
        rows = next;
        rowDrawn = new boolean[n];
        requestLayout();
        applyMenu();
    }

    /**
     * Continue Watching, above the other shelves (null or empty: none), kept there when the page's
     * content is refreshed. Focus stays on the shelf and card it was on: a card taken away has the
     * cards on one side of it close the gap, focus passing to the one that takes its place; the shelf taken
     * away whole has the shelves below move up, focus passing to the next.
     */
    void setTopShelf(PageModel.Shelf s) {
        if (s != null && s.cards.isEmpty()) s = null;
        PageModel.Shelf old = top;
        top = s;
        if (model == null) return;
        boolean had = old != null && !model.shelves.isEmpty() && model.shelves.get(0) == old;
        if (had && s != null) {
            replaceTop(old, s);
            return;
        }
        if (!had && s == null) return;
        endGap();
        float h = rowHeight(had ? old : s);
        int shift = had ? -1 : 1;
        if (had) model.shelves.remove(0);
        else model.shelves.add(0, s);
        int n = model.shelves.size();
        int[] oldCols = cols;
        Glide[] oldPos = pos, oldGrow = grow;
        cols = new int[n];
        pos = new Glide[n];
        grow = new Glide[n];
        for (int i = 0; i < n; i++) {
            int from = i - shift;
            if (from >= 0 && from < oldCols.length) {
                cols[i] = oldCols[from];
                pos[i] = oldPos[from];
                grow[i] = oldGrow[from];
            } else {
                pos[i] = rowGlide();
                grow[i] = growGlide();
            }
        }
        layoutRows();
        rebuildParts();
        if (embedded) {
            // Home's row: its one shelf come or gone, at its first card
            row = model.shelves.isEmpty() ? -1 : 0;
            focusRow = Integer.MIN_VALUE;
            markFocus(false);
            applyScroll();
            applyRows();
            invalidateAll();
            return;
        }
        if (row < 0) {
            focusRow = Integer.MIN_VALUE;
            markFocus(false);
            applyScroll();
            applyRows();
            invalidateAll();
            return;
        }
        if (!had) row++;
        else if (row > 0) row--;
        if (!focusable(row)) {
            // The shelf that went was the only one
            focusRow = Integer.MIN_VALUE;
            setRow(model.hero.isEmpty() ? next(-1, 1) : -1);
            invalidateAll();
            return;
        }
        // The page stays still on screen, then the shelf below glides up into the place of one taken away; a shelf
        // that had focus keeps its growth, one that takes focus over grows in
        scroll.value += shift * h;
        scroll.target += shift * h;
        scrollY = scroll.value;
        markFocus(true);
        animateScroll();
        applyScroll();
        applyRows();
        invalidateAll();
    }

    /** The top shelf's cards changed; one taken away closes its gap. */
    private void replaceTop(PageModel.Shelf old, PageModel.Shelf s) {
        model.shelves.set(0, s);
        if (sameCards(old, s)) {
            // Only what they show changed (artwork come, FirePlayer's answer after a Remove): a gap
            // still closing, or the shelf sliding, carries on
            rows[0].bind(0, s);
            applyRow(0);
            return;
        }
        endGap();
        int k = removedIndex(old, s);
        int col = cols[0];
        String focusedId = col < old.cards.size() ? old.cards.get(col).id : null;
        if (k >= 0 && !Ui.reducedMotion) {
            gone = old.cards.get(k);
            goneLabels = new Labels(old, gone);
            goneAt = k;
            goneFocus = share(0, k);
            // Focus after it: the cards before it close the gap, so the chosen one stays where it is
            goneLeft = col > k;
            gapT = 0f;
            gapAnim = ValueAnimator.ofFloat(0f, 1f);
            gapAnim.setDuration(Ui.SCROLL_MS);
            gapAnim.setInterpolator(Ui.EASE);
            gapAnim.addUpdateListener(a -> {
                gapT = (float) a.getAnimatedValue();
                if (gapT >= 1f) gone = null;
                applyRow(0);
                if (rows.length > 0) rows[0].strip.invalidate();
            });
            gapAnim.start();
        }
        if (k >= 0 && col > k) {
            col--;
            // The cards after it are numbered one less: the shelf's place moves with them, so nothing jumps
            float p = pitch(s);
            pos[0].value -= p;
            pos[0].target -= p;
        } else if (k < 0) {
            // Otherwise focus stays with its card, wherever that is now
            for (int i = 0; focusedId != null && i < s.cards.size(); i++) if (focusedId.equals(s.cards.get(i).id)) col = i;
        }
        cols[0] = Math.max(0, Math.min(col, s.cards.size() - 1));
        rows[0].bind(0, s);
        if (row == 0) {
            if (!Objects.equals(focusedId, s.cards.get(cols[0]).id)) {
                // The card in its place takes focus, growing in as the gap closes
                grow[0].snap(0f);
            }
            setCol(cols[0]);
        } else {
            animateRow(0, cols[0] * pitch(s));
        }
        applyRow(0);
    }

    private static boolean sameCards(PageModel.Shelf a, PageModel.Shelf b) {
        if (a.cards.size() != b.cards.size()) return false;
        for (int i = 0; i < a.cards.size(); i++) {
            if (!Objects.equals(a.cards.get(i).id, b.cards.get(i).id)) return false;
        }
        return true;
    }

    /** The index of the one card {@code s} lacks of {@code old}'s, the others the same in order; else -1. */
    private static int removedIndex(PageModel.Shelf old, PageModel.Shelf s) {
        if (old.cards.size() != s.cards.size() + 1) return -1;
        int k = 0;
        while (k < s.cards.size() && Objects.equals(old.cards.get(k).id, s.cards.get(k).id)) k++;
        for (int i = k; i < s.cards.size(); i++) {
            if (!Objects.equals(old.cards.get(i + 1).id, s.cards.get(i).id)) return -1;
        }
        return k;
    }

    private void endGap() {
        if (gapAnim != null) gapAnim.cancel();
        boolean was = gone != null;
        gone = null;
        gapT = 1f;
        if (was && rows.length > 0) {
            applyRow(0);
            rows[0].strip.invalidate();
        }
    }

    /** A card taken off the top shelf is still fading while the gap closes (tests). */
    boolean closingGap() {
        return gone != null;
    }

    /** The top shelf (Continue Watching), or null. */
    PageModel.Shelf topShelf() {
        return top;
    }

    /** The card focus is on, or null on the hero. */
    PageModel.Card focusedCard() {
        if (model == null || row < 0 || row >= model.shelves.size()) return null;
        PageModel.Shelf s = model.shelves.get(row);
        return cols[row] < s.cards.size() ? s.cards.get(cols[row]) : null;
    }

    /** Where the focused card is on screen, grown as focus grows it (for the menu held Select brings up); false on the hero. */
    boolean focusedCardBounds(RectF out) {
        if (focusedCard() == null) return false;
        PageModel.Shelf s = model.shelves.get(row);
        boolean poster = s.style == PageModel.Style.RANKED;
        float w = Ui.px(poster ? POSTER_W : CARD_W), h = Ui.px(poster ? POSTER_H : CARD_H);
        float x = Ui.px(LEFT) + cols[row] * pitch(s) - pos[row].value + (poster ? Ui.px(RANK_W) : 0);
        float y = rowTop[row] - targetScroll() + Ui.px(TITLE_H);
        float g = (CARD_SCALE - 1f) * share(row, cols[row]);
        out.set(x, y, x + w + w * g, y + h + h * g);
        return true;
    }

    /** A card's menu opened or closed over the page: the rest dims back while it is open. */
    void setMenuOpen(boolean open, boolean animate) {
        if (menuAnim != null) menuAnim.cancel();
        float to = open ? 1f : 0f;
        if (!animate || Ui.reducedMotion) {
            menuT = to;
            applyMenu();
            return;
        }
        menuAnim = ValueAnimator.ofFloat(menuT, to);
        menuAnim.setDuration(Ui.FOCUS_MS);
        menuAnim.setInterpolator(Ui.EASE);
        menuAnim.addUpdateListener(a -> {
            menuT = (float) a.getAnimatedValue();
            applyMenu();
        });
        menuAnim.start();
    }

    /** Shelves other than the focused one dim as views (no drawing again); the focused one dims its other cards. */
    private void applyMenu() {
        for (int r = 0; r < rows.length; r++) rows[r].setAlpha(r == focusRow ? 1f : 1f - MENU_DIM * menuT);
        for (int r = 0; r < rows.length; r++) applyRow(r);
    }

    boolean menuOpen() {
        return menuT > 0f;
    }

    void setMessage(String text) {
        message = text;
        if (model == null) backdropLayer.invalidate();
    }

    int shelfCount() {
        return model == null ? 0 : model.shelves.size();
    }

    boolean hasModel() {
        return model != null;
    }

    long age() {
        return model == null ? Long.MAX_VALUE : Clock.now() - loadedAt;
    }

    PageModel model() {
        return model;
    }

    PageModel.Feature currentHero() {
        return model == null || model.hero.isEmpty() ? null : model.hero.get(hero);
    }

    int focusedRow() {
        return row;
    }

    int focusedColumn() {
        return row < 0 ? button : cols[row];
    }

    boolean scrolledIntoShelves() {
        return intoShelves;
    }

    private void layoutRows() {
        int n = model.shelves.size();
        rowTop = new float[n];
        float y = embedded ? Ui.px(ROW_MARGIN) : Ui.px(FIRST_ROW_TOP);
        for (int i = 0; i < n; i++) {
            rowTop[i] = y;
            y += rowHeight(model.shelves.get(i));
        }
    }

    private float rowHeight(PageModel.Shelf s) {
        int body = s.style == PageModel.Style.RANKED ? POSTER_H : CARD_H;
        return Ui.px(TITLE_H + body + CAPTION_H + ROW_GAP);
    }

    private float pitch(PageModel.Shelf s) {
        return s.style == PageModel.Style.RANKED ? Ui.px(RANK_W + POSTER_W + POSTER_GAP) : Ui.px(CARD_W + CARD_GAP);
    }

    private boolean focusable(int r) {
        return r >= 0 && r < model.shelves.size() && !model.shelves.get(r).cards.isEmpty();
    }

    /** The next shelf with cards in {@code dir}, or -1 for the hero when going up past the first. */
    private int next(int from, int dir) {
        for (int r = from + dir; r >= 0 && r < model.shelves.size(); r += dir) if (focusable(r)) return r;
        return dir < 0 ? -1 : from;
    }

    private int heroActions() {
        PageModel.Feature f = currentHero();
        return f == null ? 0 : f.actions.size();
    }

    // ---- Navigation (called by HomeActivity) -------------------------------------------------

    /** False when already at the top, so the caller moves focus on to the tab bar. */
    boolean up() {
        if (model == null || row == -1) return false;
        int target = next(row, -1);
        if (target == -1 && model.hero.isEmpty()) return false;
        setRow(target);
        return true;
    }

    void down() {
        if (model == null) return;
        int target = next(row, 1);
        if (target != row) setRow(target);
    }

    void left() {
        if (model == null) return;
        if (row == -1) {
            if (button > 0) {
                button--;
                updatePills(true);
            } else if (hero > 0) {
                showHero(hero - 1);
            }
            return;
        }
        if (cols[row] > 0) setCol(cols[row] - 1);
    }

    /** {@code fresh}: a new press, not the remote held down; only that goes from the last card back to the first. */
    void right(boolean fresh) {
        if (model == null) return;
        if (row == -1) {
            if (button < heroActions() - 1) {
                button++;
                updatePills(true);
            } else if (hero < model.hero.size() - 1) {
                showHero(hero + 1);
            }
            return;
        }
        int last = model.shelves.get(row).cards.size() - 1;
        if (cols[row] < last) setCol(cols[row] + 1);
        else if (fresh && last > 0) setCol(0);
    }

    void select() {
        if (model == null || listener == null) return;
        if (row == -1) {
            PageModel.Feature f = currentHero();
            if (f != null && button < f.actions.size()) listener.onAction(this, f, f.actions.get(button));
        } else {
            PageModel.Shelf s = model.shelves.get(row);
            listener.onCard(this, s, s.cards.get(cols[row]));
        }
    }

    /** Back from the shelves returns to the hero first; false when there is nothing left to unwind. */
    boolean back() {
        if (model == null || row == -1 || model.hero.isEmpty()) return false;
        setRow(-1);
        return true;
    }

    /** An embedded shelf back at its first card, as when Home goes back to its top. */
    void resetShelf() {
        if (model == null || cols.length == 0) return;
        cols[0] = 0;
        pos[0].snap(0f);
        markFocus(false);
        applyRow(0);
    }

    /** An embedded shelf's height, its room for the chosen card's growth included. */
    static int embeddedHeight() {
        return Ui.px(2 * ROW_MARGIN + TITLE_H + CARD_H + CAPTION_H + ROW_GAP);
    }

    /** How far below an embedded shelf's top its title's band starts. */
    static int embeddedTitleTop() {
        return Ui.px(ROW_MARGIN);
    }

    /** Back to the hero's first button, scrolled to the top (when the tab is chosen again). */
    void reset() {
        if (model == null) return;
        if (!model.hero.isEmpty()) {
            button = 0;
            setRow(-1);
        }
    }

    private void setRow(int r) {
        row = r;
        if (r == -1) button = 0;
        markFocus(true);
        updatePills(true);
        animateScroll();
        boolean into = r >= 0;
        if (!embedded && into != intoShelves) {
            intoShelves = into;
            if (listener != null) listener.onScrolled(this, into);
        }
        schedule();
    }

    private void setCol(int c) {
        cols[row] = c;
        markFocus(true);
        // The chosen card stays at the left, under the shelf's title; the cards before it slide off that side
        animateRow(row, c * pitch(model.shelves.get(row)));
    }

    private float targetScroll() {
        if (embedded || row < 0 || model == null) return 0f;
        return rowTop[row] - Ui.px(FOCUS_ROW_TOP);
    }

    /** The page glides to the focused shelf from wherever it is, at the speed it has. */
    private void animateScroll() {
        float target = targetScroll();
        if (Ui.reducedMotion) {
            scroll.snap(target);
            scrollY = target;
            applyScroll();
            return;
        }
        scroll.target = target;
        kick();
    }

    /**
     * Slides shelf {@code r} to {@code target}: sent further while it is still sliding, it carries on at the speed it
     * has (it is never put at the last press's place first). Only that shelf's strip moves.
     */
    private void animateRow(int r, float target) {
        if (Ui.reducedMotion) {
            pos[r].snap(target);
            applyRow(r);
            return;
        }
        pos[r].target = target;
        kick();
    }

    /**
     * The focused shelf's chosen card grows in while the one focus left settles back, each glide from where it is;
     * along a shelf the growth goes with the slide from card to card (see applyRow).
     */
    private void markFocus(boolean animate) {
        int newRow = isFocused() ? row : Integer.MIN_VALUE;
        boolean rowChanged = newRow != focusRow;
        focusRow = newRow;
        focusCol = newRow >= 0 ? cols[newRow] : 0;
        if (rowChanged) {
            invalidate();   // the focused shelf draws last
            if (menuT > 0f) applyMenu();
        }
        boolean instant = !animate || Ui.reducedMotion;
        for (int r = 0; r < grow.length; r++) {
            float target = r == newRow ? 1f : 0f;
            if (instant) {
                if (grow[r].value != target || grow[r].moving()) {
                    grow[r].snap(target);
                    applyRow(r);
                }
            } else if (grow[r].target != target) {
                grow[r].target = target;
            }
        }
        if (!instant) kick();
    }

    /** The hero's buttons: the chosen one lit while the hero has focus, the change crossfading over 140 ms. */
    private void updatePills(boolean animate) {
        boolean on = model != null && isFocused() && row == -1 && !model.hero.isEmpty();
        heroPills.focus(on ? button : -1, animate);
    }

    /** How far hero button {@code i} is towards its focused look, 0 to 1 (tests). */
    float heroButtonFocus(int i) {
        return heroPills.level(i);
    }

    @Override
    protected void onFocusChanged(boolean gainFocus, int direction, android.graphics.Rect previouslyFocusedRect) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect);
        markFocus(true);
        updatePills(true);
        schedule();
    }

    // ---- Hero carousel ----------------------------------------------------------------------

    private void showHero(int index) {
        if (model == null || index == hero || index < 0 || index >= model.hero.size()) return;
        heroFrom = hero;
        hero = index;
        button = 0;
        updatePills(false);
        if (heroAnim != null) heroAnim.cancel();
        if (Ui.reducedMotion) {
            heroFade = 1f;
            heroFrom = -1;
        } else {
            heroFade = 0f;
            heroAnim = ValueAnimator.ofFloat(0f, 1f);
            heroAnim.setDuration(HERO_FADE_MS);
            heroAnim.setInterpolator(Ui.EASE);
            heroAnim.addUpdateListener(a -> {
                heroFade = (float) a.getAnimatedValue();
                if (heroFade >= 1f) heroFrom = -1;
                backdropLayer.invalidate();
                heroLayer.invalidate();
            });
            heroAnim.start();
        }
        backdropLayer.invalidate();
        heroLayer.invalidate();
        if (listener != null) listener.onHeroShown(this);
        prefetchNextHero();
    }

    /** The next hero's artwork, decoded ahead (it turns every 8 s), so it and the glass above it are right as it shows. */
    private void prefetchNextHero() {
        if (model == null || model.hero.size() < 2 || getWidth() <= 0) return;
        PageModel.Feature next = model.hero.get((hero + 1) % model.hero.size());
        if (next.game == null && next.imageUrl != null) images.get(next.imageUrl, getWidth(), false, null);
    }

    /**
     * The hero turns over every 8 s while it is not being looked at closely, and holds still under
     * the shelves, where it is too dim to follow and a new picture would only slow the browsing. It
     * holds still too while another app is in front: back, the page shows the hero it was left on,
     * whose picture is kept, and not one whose picture was given back meanwhile.
     */
    private void schedule() {
        removeCallbacks(advance);
        if (model != null && model.hero.size() > 1 && !intoShelves && !Ui.reducedMotion && isAttachedToWindow() && getVisibility() == VISIBLE
                && getWindowVisibility() == VISIBLE) {
            postDelayed(advance, HERO_EVERY_MS);
        }
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        schedule();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        schedule();
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(advance);
        if (framing) {
            framing = false;
            Choreographer.getInstance().removeFrameCallback(frame);
            settleGlides();
        }
        super.onDetachedFromWindow();
    }

    // ---- The bars' glass --------------------------------------------------------------------

    /** The last hero frost made, and what it was made from: a tab switch back, or the bar coming back, reuses it. */
    private Bitmap heroFrost;
    private Object heroFrostOf, heroFrostArt;
    /** A frost being blurred off the main thread, and what it is of; a newer one, or a new background, outdates it. */
    private boolean frostPending;
    private Object frostPendingOf, frostPendingArt;
    private int frostTicket;
    private final Handler main = new Handler(Looper.getMainLooper());
    private static ExecutorService frostThread;

    /** One background thread shared by the pages, for blurring their heroes' frost. */
    private static synchronized ExecutorService frostThread() {
        if (frostThread == null) {
            frostThread = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "hero-frost");
                t.setDaemon(true);
                t.setPriority(Thread.NORM_PRIORITY - 1);
                return t;
            });
        }
        return frostThread;
    }

    /**
     * A small blurred copy of the hero's background, for the glass of the bars above it. While the page is still
     * loading that is the page's plain background, so the bar never keeps the frost of the page it came from.
     *
     * The page's first frost is made at once. After that, a new hero's is blurred off the main thread, so a hero
     * turning over never holds up a frame: the frost before it is given meanwhile, and once the new one is ready
     * the listener hears {@link Listener#onBackdropChanged} and asks again.
     */
    Bitmap backdrop() {
        PageModel.Feature f = currentHero();
        boolean game = f != null && f.game != null;
        Bitmap art = f == null || game ? null : images.peek(f.imageUrl, getWidth());
        if (heroFrost != null && heroFrostOf == f && heroFrostArt == art) return heroFrost;
        if (frostPending && frostPendingOf == f && frostPendingArt == art) return heroFrost;
        Bitmap small = Bitmap.createBitmap(Backdrop.W, Backdrop.H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(small);
        if (game) {
            drawHeroPicture(c, Backdrop.W, Backdrop.H, f, 0f, 1f);   // a game's colours need no artwork
        } else {
            painter.drawBackground(c, Backdrop.W, Backdrop.H, f, art);
        }
        if (heroFrost == null) {
            Backdrop.blur(small, Backdrop.RADIUS);
            frostTicket++;
            frostPending = false;
            heroFrost = small;
            heroFrostOf = f;
            heroFrostArt = art;
            return small;
        }
        int ticket = ++frostTicket;
        frostPending = true;
        frostPendingOf = f;
        frostPendingArt = art;
        frostThread().execute(() -> {
            Backdrop.blur(small, Backdrop.RADIUS);
            main.post(() -> {
                if (ticket != frostTicket) return;   // outdated while it was blurred
                frostPending = false;
                heroFrost = small;
                heroFrostOf = f;
                heroFrostArt = art;
                if (listener != null && model != null) listener.onBackdropChanged(this);
            });
        });
        return heroFrost;
    }

    /**
     * What the glass of the bars above the page shows: the hero's background while the hero is up, and once the page
     * has scrolled down to the shelves, what is behind them there (Home's own background, darkened), not the hero's
     * picture that has scrolled away.
     */
    Bitmap barBackdrop() {
        return intoShelves && model != null ? shelvesBackdrop() : backdrop();
    }

    /** The shelves' background, blurred small; made once for each background. */
    private Bitmap shelvesFrost;

    private Bitmap shelvesBackdrop() {
        if (shelvesFrost != null) return shelvesFrost;
        Bitmap small = Bitmap.createBitmap(Backdrop.W, Backdrop.H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(small);
        drawHome(c, Backdrop.W, Backdrop.H, SHELF_DIM);
        // Made for the small size: the screen's own is made again for the next frame
        homeShader = null;
        // The same darker top as on the page, under the bar
        if (getHeight() > 0) {
            float k = Backdrop.H / (float) getHeight();
            c.save();
            c.scale(Backdrop.W / (float) getWidth(), k);
            drawTopDim(c, getWidth(), Ui.px(FOCUS_ROW_TOP - 10), 1f);
            c.restore();
        }
        Backdrop.blur(small, Backdrop.RADIUS);
        // Graphite until Home's background has loaded: not kept, so the picture is used once it is there
        if (home != null) shelvesFrost = small;
        return small;
    }

    /** A small blurred copy of what is behind the shelves as they are now, for glass over them (a card's menu). */
    Bitmap sceneBackdrop() {
        Bitmap small = Bitmap.createBitmap(Backdrop.W, Backdrop.H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(small);
        if (getWidth() > 0 && getHeight() > 0) c.scale(Backdrop.W / (float) getWidth(), Backdrop.H / (float) getHeight());
        drawBackdrop(c);
        Backdrop.blur(small, Backdrop.RADIUS);
        return small;
    }

    // ---- Drawing ----------------------------------------------------------------------------

    /**
     * The backdrop: the hero's background, which gives way to Home's own background, darkened, as the
     * banner scrolls away. Browsing the shelves then draws only that one picture behind them.
     */
    private void drawBackdrop(Canvas c) {
        if (embedded) return;   // Home's own background shows through
        int w = getWidth(), h = getHeight();
        if (model == null) {
            painter.drawBackground(c, w, h, null, null);
            if (!message.isEmpty()) c.drawText(message, Ui.px(LEFT), Ui.px(HERO_BOTTOM) - Ui.px(20), messagePaint);
            drawSkeleton(c);
            return;
        }
        float shown = shelvesShown();
        drawnShown = shown;
        if (shown > 0f) drawHome(c, w, h, SHELF_DIM);
        if (shown < 1f) drawHeroBackground(c, w, h, SHELF_DIM * shown, 1f - shown);
    }

    /** The hero's background, darkened by {@code dim}, at {@code alpha}; a new one fades in over the old. */
    private void drawHeroBackground(Canvas c, int w, int h, float dim, float alpha) {
        PageModel.Feature cur = currentHero();
        if (heroFrom >= 0 && heroFrom < model.hero.size() && heroFade < 1f) {
            drawHeroPicture(c, w, h, model.hero.get(heroFrom), dim, alpha);
            drawHeroPicture(c, w, h, cur, dim, alpha * heroFade);
        } else {
            drawHeroPicture(c, w, h, cur, dim, alpha);
        }
    }

    /**
     * One hero's background under its scrims: its artwork, or for a game the teams' colours. Over
     * Home's background, a game's colours are clear on their dark side, so that background shows
     * through it (see {@link #seeThroughGames}).
     */
    private void drawHeroPicture(Canvas c, int w, int h, PageModel.Feature f, float dim, float alpha) {
        if (f == null || f.game == null) {
            painter.drawBackground(c, w, h, f, heroArt(f, w), dim, alpha);
            return;
        }
        boolean clear = seeThroughGames && home != null;
        if (clear) painter.drawBackground(c, w, h, null, home, dim, alpha);
        colourPaint.setColorFilter(dimFilter(dim));
        colourPaint.setAlpha(Math.round(255 * alpha));
        rect.set(0, 0, w, h);
        c.drawBitmap(teamColours(f.game, clear), null, rect, colourPaint);
    }

    private Bitmap heroArt(PageModel.Feature f, int w) {
        if (f == null || f.imageUrl == null) return null;
        // The screen's own size through the cache of named pictures; a small copy (the bars' frost) asks directly
        return w == getWidth() ? images.get(heroArt(f).picture, heroArtIn) : images.get(f.imageUrl, w, false, heroArtIn);
    }

    /**
     * A game's colours with the hero's scrims multiplied in, drawn once into a small image: they are
     * soft gradients, so a quarter of the screen's size loses nothing when drawn full size, and the
     * GPU then draws one image instead of working out five gradients for every pixel on every frame.
     * The scrims darken the colours but not their coverage, so where they are clear the picture
     * under them takes the same scrims from its own pass.
     */
    private Bitmap teamColours(Sports.Game g, boolean clear) {
        Map<String, Bitmap> made = clear ? clearColours : darkColours;
        Bitmap b = made.get(g.id);
        if (b != null) return b;
        int w = Backdrop.W, h = Backdrop.H;
        b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint();
        for (Shader s : FeaturePainter.teamShaders(w, h, g, clear)) {
            p.setShader(s);
            c.drawRect(0, 0, w, h, p);
        }
        p.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.MULTIPLY));
        for (Shader s : FeaturePainter.scrims(w, h)) {
            p.setShader(s);
            c.drawRect(0, 0, w, h, p);
        }
        if (made.size() >= 4) made.remove(made.keySet().iterator().next());
        made.put(g.id, b);
        return b;
    }

    /** Home's own background, centre-cropped and darkened by {@code dim}; graphite until it has loaded. */
    private void drawHome(Canvas c, int w, int h, float dim) {
        if (home == null) {
            painter.drawBackground(c, w, h, null, null, dim, 1f);
            return;
        }
        if (homeShader == null || homeShaderW != w || homeShaderH != h) {
            homeShader = new BitmapShader(home, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            float k = Math.max(w / (float) home.getWidth(), h / (float) home.getHeight());
            Matrix m = new Matrix();
            m.setScale(k, k);
            m.postTranslate((w - home.getWidth() * k) / 2f, (h - home.getHeight() * k) / 2f);
            homeShader.setLocalMatrix(m);
            homeShaderW = w;
            homeShaderH = h;
        }
        homePaint.setShader(homeShader);
        homePaint.setColorFilter(dimFilter(dim));
        c.drawRect(0, 0, w, h, homePaint);
    }

    /** Multiplies colour by 1 - {@code dim}, leaving alpha alone; one filter per step, made once. */
    private ColorFilter dimFilter(float dim) {
        int keep = Math.round(255 * (1f - Math.max(0f, Math.min(1f, dim))));
        if (keep >= 255) return null;
        if (dimFilters[keep] == null) dimFilters[keep] = new LightingColorFilter(0xFF000000 | keep * 0x010101, 0);
        return dimFilters[keep];
    }

    /** The hero's text, which scrolls up with it and fades on the way. */
    private void drawHero(Canvas c) {
        if (embedded) return;
        float alpha = heroTextAlpha();
        drawnTextAlpha = alpha;
        if (model != null && alpha > 0f) drawHeroText(c, alpha);
    }

    /** Above the shelves: the credit line after the last one, and the fade at the top of the screen. */
    @Override
    protected void dispatchDraw(Canvas c) {
        super.dispatchDraw(c);
        if (model == null) return;
        int w = getWidth(), h = getHeight();
        if (!model.credit.isEmpty() && rowTop.length > 0) {
            float end = rowTop[rowTop.length - 1] + rowHeight(model.shelves.get(rowTop.length - 1)) - scrollY;
            if (end < h) c.drawText(model.credit, Ui.px(LEFT), end + Ui.px(10), credit);
        }
        float scrolled = shelvesShown();
        if (scrolled > 0f) {
            // The shelf above the focused one fades into the background at the top edge instead of
            // being cut off: the background is drawn again over it there, clear toward the shelves
            float fadeH = Ui.px(FOCUS_ROW_TOP - 10);
            int layer = c.saveLayerAlpha(0, 0, w, fadeH, Math.round(255 * scrolled));
            c.clipRect(0, 0, w, fadeH);
            drawChild(c, backdropLayer, getDrawingTime());
            if (topFadeShader == null || topFadeH != fadeH) {
                topFadeShader = new LinearGradient(0, 0, 0, fadeH,
                        new int[] {0xFF000000, 0xF2000000, 0x00000000}, new float[] {0f, 0.6f, 1f}, Shader.TileMode.CLAMP);
                topFadeH = fadeH;
            }
            topFade.setShader(topFadeShader);
            c.drawRect(0, 0, w, fadeH, topFade);
            c.restoreToCount(layer);
            drawTopDim(c, w, fadeH, scrolled);
        }
    }

    /** Keeps the background where the gradient is, so it covers the shelf above with itself. */
    private final Paint topFade = new Paint();
    {
        topFade.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
    }

    private Shader topFadeShader, topDimShader;
    private float topFadeH, topDimH;
    private final Paint topDim = new Paint();

    /**
     * The background a little darker toward the top edge, under the bar, but not black: the
     * picture still shows there. The bar's glass frosts the same ({@link #shelvesBackdrop}).
     */
    private void drawTopDim(Canvas c, int w, float fadeH, float alpha) {
        if (topDimShader == null || topDimH != fadeH) {
            topDimShader = new LinearGradient(0, 0, 0, fadeH, TOP_DIM, 0x00000000, Shader.TileMode.CLAMP);
            topDimH = fadeH;
        }
        topDim.setShader(topDimShader);
        topDim.setAlpha(Math.round(255 * alpha));
        c.drawRect(0, 0, w, fadeH, topDim);
    }

    /** The hero's logo or name, pods, story and buttons, as FirePlayer lays them out; a new hero fades in over the old. */
    private void drawHeroText(Canvas c, float alpha) {
        if (model.hero.isEmpty()) return;
        float shift = -scrollY;
        if (heroFrom >= 0 && heroFade < 1f) {
            drawHeroBlock(c, model.hero.get(heroFrom), shift, alpha * (1f - heroFade), null);
            drawHeroBlock(c, currentHero(), shift, alpha * heroFade, heroPills);
        } else {
            drawHeroBlock(c, currentHero(), shift, alpha, heroPills);
        }
        if (model.hero.size() > 1) drawDots(c, shift, alpha);
    }

    /** A hero's pictures, named once (the hero is drawn on every frame of a scroll or a fade). */
    private static final class HeroArt {
        final ImageCache.Ref picture, logo, away, home;

        HeroArt(PageModel.Feature f, int width) {
            picture = new ImageCache.Ref(f.imageUrl, width, false);
            logo = new ImageCache.Ref(f.logoUrl, Ui.px(600), true);
            away = f.game == null ? null : new ImageCache.Ref(Sports.logo(f.game.away.logo, 300), Ui.px(220), true);
            home = f.game == null ? null : new ImageCache.Ref(Sports.logo(f.game.home.logo, 300), Ui.px(220), true);
        }
    }

    private final Map<PageModel.Feature, HeroArt> heroArts = new java.util.IdentityHashMap<>();

    private HeroArt heroArt(PageModel.Feature f) {
        int w = getWidth();
        HeroArt a = heroArts.get(f);
        if (a == null || a.picture.width != w) {
            if (heroArts.size() > 32) heroArts.clear();
            a = new HeroArt(f, w);
            heroArts.put(f, a);
        }
        return a;
    }

    private void drawHeroBlock(Canvas c, PageModel.Feature f, float shift, float alpha, HeroLook.PillFocus focus) {
        if (f == null || alpha <= 0.01f) return;
        HeroArt pictures = heroArt(f);
        painter.setFade(alpha < 0.99f ? alpha : 1f);
        c.save();
        c.translate(0, shift);
        if (f.game != null) {
            Bitmap away = images.get(pictures.away, heroArt);
            Bitmap home = images.get(pictures.home, heroArt);
            painter.drawGame(c, f.game, away, home, Ui.px(400));
        }
        Bitmap logo = images.get(pictures.logo, heroArt);
        painter.drawHero(c, Ui.px(LEFT), Ui.px(HERO_BOTTOM), f, logo, focus, Ui.px(f.game != null ? 820 : 880));
        c.restore();
        painter.setFade(1f);
    }

    /** Where the hero is among its titles: the current one a short bar, the others dots (FirePlayer's). */
    private void drawDots(Canvas c, float shift, float alpha) {
        int n = model.hero.size();
        float d = Ui.px(10), gap = Ui.px(10), current = Ui.px(28);
        float total = (n - 1) * (d + gap) + current;
        float x = Ui.px(RIGHT) - total, cy = Ui.px(HERO_BOTTOM) - Ui.px(32) + shift;
        for (int i = 0; i < n; i++) {
            float w = i == hero ? current : d;
            fill.setColor(i == hero ? 0xFFFFFFFF : 0x59FFFFFF);
            fill.setAlpha(Math.round(fill.getAlpha() * alpha));
            rect.set(x, cy - d / 2f, x + w, cy + d / 2f);
            c.drawRoundRect(rect, d / 2f, d / 2f, fill);
            x += w + gap;
        }
    }

    /** The card taken away, fading and shrinking a little where it was while the gap closes. */
    private void drawGone(Canvas c, PageModel.Shelf s, float x, float top, Runnable onLoaded) {
        float fade = Math.max(0f, 1f - gapT * 1.6f);
        if (fade <= 0f || gone == null) return;
        float w = Ui.px(CARD_W), h = Ui.px(CARD_H), k = 1f - 0.12f * gapT;
        int saved = c.saveLayerAlpha(x - w, top - h, x + 2 * w, top + 2 * h, Math.round(255 * fade));
        c.scale(k, k, x + w / 2f, top + h / 2f);
        drawCard(c, s, gone, goneLabels, x, top, goneFocus, 1f, onLoaded);
        c.restoreToCount(saved);
    }

    /** How much wider the chosen card is than the others. */
    private static float growth(PageModel.Shelf s) {
        return (CARD_SCALE - 1f) * Ui.px(s.style == PageModel.Style.RANKED ? POSTER_W : CARD_W);
    }

    private void prefetch(PageModel.Shelf s, PageModel.Card card) {
        if (card.imageUrl != null) images.get(card.imageUrl, cardImageWidth(s), false, null);
    }

    private int cardImageWidth(PageModel.Shelf s) {
        return Math.round((s.style == PageModel.Style.RANKED ? Ui.px(POSTER_W) : Ui.px(CARD_W)) * CARD_SCALE);
    }

    /**
     * One card at {@code x}, grown by {@code focus}; {@code captions} is how much its title and line underneath show.
     * Its artwork arriving runs {@code onLoaded}, which draws again only what shows it.
     */
    private void drawCard(Canvas c, PageModel.Shelf s, PageModel.Card card, Labels labels, float x, float top, float focus,
            float captions, Runnable onLoaded) {
        float w, h;
        float ix = x;
        if (s.style == PageModel.Style.RANKED) {
            w = Ui.px(POSTER_W);
            h = Ui.px(POSTER_H);
            ix = x + Ui.px(RANK_W);
            // The rank stands just left of the poster, tucked a little behind it (sized with the card's labels)
            rank.setTextSize(labels.rankSize);
            c.drawText(labels.rankText, ix + Ui.px(10), top + h - Ui.px(2), rank);
        } else {
            w = Ui.px(CARD_W);
            h = Ui.px(CARD_H);
        }
        CardShaders look = cardShaders(w, h);
        float scale = 1f + (CARD_SCALE - 1f) * focus;
        c.save();
        c.scale(scale, scale, ix, top);
        // Cards draw in their own coordinates, so their gradients are built once per size and reused
        c.translate(ix, top);
        rect.set(0, 0, w, h);
        float r = Ui.px(RADIUS);
        if (focus > 0f) {
            // The shadow, blurred once per card size, then the card's black base
            Bitmap shade = shadowFor(s.style == PageModel.Style.RANKED, w, h, r);
            float pad = (shade.getWidth() - w) / 2f;
            shadowPaint.setAlpha(Math.round(150 * focus));
            c.drawBitmap(shade, -pad, Ui.px(SHADOW_DROP) - pad, shadowPaint);
            c.drawRoundRect(rect, r, r, shadow);
        }
        switch (s.style) {
            case SCORE:
                drawScoreCard(c, card.game, w, h, r, onLoaded);
                break;
            case CONTINUE:
                Bitmap b = images.get(labels.art, onLoaded);
                if (b != null) drawBitmap(c, b, rect, r);
                else if (card.imageUrl != null) drawImage(c, null, rect, r, onLoaded);   // its artwork is on the way
                else drawTitleCard(c, labels, card.title, look, w, h, r);
                drawProgress(c, card.progress, look, w, h, r);
                break;
            default:
                drawImage(c, labels.art, rect, r, onLoaded);
                break;
        }
        rect.set(0, 0, w, h);
        if (focus > 0f) {
            sheen.setShader(look.sheen);
            sheen.setAlpha(Math.round(255 * focus));
            c.drawRoundRect(rect, r, r, sheen);
        }
        rim.setColor(0x1FFFFFFF);
        float in = rim.getStrokeWidth() / 2f;
        rect.inset(in, in);
        c.drawRoundRect(rect, r - in, r - in, rim);
        if (focus > 0f) {
            // A white outline just off the card, with a dark gap between, drawn at the same width however big the card
            float ringW = Ui.px(RING_W) / scale, out = (Ui.px(RING_GAP) + Ui.px(RING_W) / 2f) / scale;
            ring.setStrokeWidth(ringW);
            ring.setAlpha(Math.round(255 * focus));
            rect.set(-out, -out, w + out, h + out);
            c.drawRoundRect(rect, r + out, r + out, ring);
        }
        c.restore();
        if (captions <= 0f) return;
        if (captions < 1f) {
            cardTitle.setAlpha(Math.round(0xF2 * captions));
            cardSub.setAlpha(Math.round(0x99 * captions));
        }
        // Captions move down with the grown card instead of being covered by it
        float capTop = top + h * scale;
        c.drawText(labels.title, ix, capTop + Ui.px(34), cardTitle);
        if (!labels.subtitle.isEmpty()) c.drawText(labels.subtitle, ix, capTop + Ui.px(62), cardSub);
        cardTitle.setAlpha(0xF2);
        cardSub.setAlpha(0x99);
    }

    private final TextPaint titleCard = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint progressPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    /** A card's gradients, made once for each card size (cards and posters). */
    private static final class CardShaders {
        final float w, h;
        final Shader sheen, plain, progressShade, progressBlue;

        CardShaders(float w, float h) {
            this.w = w;
            this.h = h;
            sheen = new LinearGradient(0, 0, 0, h * 0.55f, 0x2EFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP);
            plain = new LinearGradient(0, 0, w, h, 0xFF363A42, 0xFF1E2025, Shader.TileMode.CLAMP);
            progressShade = new LinearGradient(0, h * 0.55f, 0, h, 0x00000000, 0x8C000000, Shader.TileMode.CLAMP);
            float bottom = h - Ui.px(16);
            progressBlue = new LinearGradient(0, bottom - Ui.px(6), 0, bottom, 0xFF4DB0FF, 0xFF0088FF, Shader.TileMode.CLAMP);
        }
    }

    private CardShaders cardLook, posterLook;

    private CardShaders cardShaders(float w, float h) {
        if (cardLook != null && cardLook.w == w && cardLook.h == h) return cardLook;
        if (posterLook != null && posterLook.w == w && posterLook.h == h) return posterLook;
        CardShaders made = new CardShaders(w, h);
        if (h == Ui.px(POSTER_H)) posterLook = made;
        else cardLook = made;
        return made;
    }

    /** A card with no artwork (FirePlayer couldn't match it on TMDB): its title, centred on graphite. */
    private void drawTitleCard(Canvas c, Labels labels, String title, CardShaders look, float w, float h, float radius) {
        fill.setColor(0xFF000000);   // opaque: a shader takes the paint's alpha
        fill.setShader(look.plain);
        c.drawRoundRect(rect, radius, radius, fill);
        fill.setShader(null);
        if (labels.plain == null) labels.plain = TextUtils.ellipsize(title, titleCard, w - Ui.px(48), TextUtils.TruncateAt.END).toString();
        c.drawText(labels.plain, w / 2f, h * 0.46f - (titleCard.ascent() + titleCard.descent()) / 2f, titleCard);
    }

    /**
     * How far it has been watched: a thin blue bar (Control Center's blue, lit a little brighter
     * at its top edge, as glass catches light) on a faint frosted track near the card's foot, over
     * a soft shade so it reads on bright artwork too.
     */
    private void drawProgress(Canvas c, float progress, CardShaders look, float w, float h, float radius) {
        if (progress < 0f) return;
        progressPaint.setColor(0xFF000000);
        progressPaint.setShader(look.progressShade);
        c.drawRoundRect(rect, radius, radius, progressPaint);
        progressPaint.setShader(null);
        float side = Ui.px(18), bar = Ui.px(6), bottom = h - Ui.px(16), track = w - 2 * side;
        RectF r = chipBox;
        r.set(side, bottom - bar, side + track, bottom);
        progressPaint.setColor(0x59FFFFFF);
        c.drawRoundRect(r, bar / 2f, bar / 2f, progressPaint);
        r.right = side + Math.max(bar, track * progress);
        progressPaint.setColor(0xFF000000);
        progressPaint.setShader(look.progressBlue);
        c.drawRoundRect(r, bar / 2f, bar / 2f, progressPaint);
        progressPaint.setShader(null);
        rect.set(0, 0, w, h);
    }

    private static final int SHADOW_BLUR = 26, SHADOW_DROP = 14;
    private static Bitmap cardShadow, posterShadow;   // shared by the pages; main thread only
    private final Paint shadowPaint = new Paint(Paint.FILTER_BITMAP_FLAG);

    /**
     * A focused card's shadow: its shape in black, blurred once in software and kept as an alpha
     * mask with room for the blur to spread. Drawn as a bitmap, it costs the GPU a texture where a
     * shadow layer would blur it again on every frame of the focus animation.
     */
    private static Bitmap shadowFor(boolean poster, float w, float h, float r) {
        Bitmap b = poster ? posterShadow : cardShadow;
        if (b != null) return b;
        int pad = 2 * Ui.px(SHADOW_BLUR);
        b = Bitmap.createBitmap(Math.round(w) + 2 * pad, Math.round(h) + 2 * pad, Bitmap.Config.ALPHA_8);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        // The same blur a shadow layer of this radius uses
        p.setMaskFilter(new BlurMaskFilter(Ui.px(SHADOW_BLUR), BlurMaskFilter.Blur.NORMAL));
        new Canvas(b).drawRoundRect(new RectF(pad, pad, pad + w, pad + h), r, r, p);
        if (poster) posterShadow = b;
        else cardShadow = b;
        return b;
    }

    private void drawImage(Canvas c, ImageCache.Ref art, RectF r, float radius, Runnable onLoaded) {
        Bitmap b = images.get(art, onLoaded);
        if (b == null) {
            fill.setColor(0x1AFFFFFF);
            c.drawRoundRect(r, radius, radius, fill);
            return;
        }
        drawBitmap(c, b, r, radius);
    }

    /** Centre-crops {@code b} into the rounded rect. */
    private void drawBitmap(Canvas c, Bitmap b, RectF r, float radius) {
        BitmapShader shader = shaders.get(b);
        if (shader == null) {
            shader = new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            shaders.put(b, shader);
        }
        float s = Math.max(r.width() / b.getWidth(), r.height() / b.getHeight());
        matrix.setScale(s, s);
        matrix.postTranslate(r.left + (r.width() - b.getWidth() * s) / 2f, r.top + (r.height() - b.getHeight() * s) / 2f);
        shader.setLocalMatrix(matrix);
        art.setShader(shader);
        c.drawRoundRect(r, radius, radius, art);
        art.setShader(null);
    }

    /**
     * What a score card shows that only changes with its game, worked out once when the game
     * arrives (see {@link #setModel}) instead of on every frame: the status line and chips fitted
     * to the card, the size the score fits at, the logos' addresses and the card's colours.
     */
    private final class ScoreCard {
        final String status, leftChip, rightChip;
        final ImageCache.Ref awayLogo, homeLogo;
        final float leftChipW, rightChipW, scoreSize;
        final int leftChipColor;
        final Shader teams;

        ScoreCard(Sports.Game g, float w, float h) {
            // Status along the bottom: the clock while live, "Final", or when it starts
            bigScore.setTextSize(Ui.px(19));
            status = TextUtils.ellipsize(g.live() || g.over() ? g.status : Sports.startText(g.start), bigScore,
                    w - Ui.px(40), TextUtils.TruncateAt.END).toString();
            // Scores shrink to fit between the logos (basketball reaches three digits)
            float logo = Ui.px(SCORE_LOGO), ax = w * 0.17f, room = w / 2f - Ui.px(16) - (ax + logo / 2f + Ui.px(8));
            bigScore.setTextSize(Ui.px(44));
            float widest = Math.max(bigScore.measureText(g.away.score), bigScore.measureText(g.home.score));
            scoreSize = widest > room ? Ui.px(44) * room / widest : Ui.px(44);
            leftChip = chipText(g.live() ? "LIVE" : g.league.name.length() <= 4 ? g.league.name : "");
            leftChipColor = g.live() ? 0xF2E5262B : 0x40000000;
            rightChip = chipText(g.network().toUpperCase());
            leftChipW = chip.measureText(leftChip) + Ui.px(18);
            rightChipW = chip.measureText(rightChip) + Ui.px(18);
            awayLogo = new ImageCache.Ref(Sports.logo(g.away.logo, 160), Math.round(logo), true);
            homeLogo = new ImageCache.Ref(Sports.logo(g.home.logo, 160), Math.round(logo), true);
            // Each team's own colour, a little deeper towards the split down the middle
            int away = FeaturePainter.teamTone(g.away.color, FeaturePainter.CARD_TONE);
            int home = FeaturePainter.teamTone(g.home.color, FeaturePainter.CARD_TONE);
            teams = new LinearGradient(0, 0, w, h,
                    new int[] {away, FeaturePainter.shade(away, 0.88f), FeaturePainter.shade(home, 0.88f), home},
                    new float[] {0f, 0.48f, 0.52f, 1f}, Shader.TileMode.CLAMP);
        }

        private String chipText(String text) {
            return TextUtils.ellipsize(text, chip, Ui.px(150), TextUtils.TruncateAt.END).toString();
        }
    }

    private static final int SCORE_LOGO = 76;
    /** Each game's score card, by the game it shows (a refresh brings new games, and so new cards). */
    private final Map<Sports.Game, ScoreCard> scoreCards = new java.util.HashMap<>();
    private Shader scoreShade, logoHalo;
    private final Paint halo = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF chipBox = new RectF(), logoBox = new RectF();

    private ScoreCard scoreCard(Sports.Game g) {
        ScoreCard card = scoreCards.get(g);
        if (card == null) {
            card = new ScoreCard(g, Ui.px(CARD_W), Ui.px(CARD_H));
            scoreCards.put(g, card);
        }
        return card;
    }

    /** A game: the teams' colours split down the card, both logos, the score or the start time, the channel. */
    private void drawScoreCard(Canvas c, Sports.Game g, float w, float h, float radius, Runnable onLoaded) {
        ScoreCard card = scoreCard(g);
        if (scoreShade == null) scoreShade = new LinearGradient(0, 0, 0, h, 0x14FFFFFF, 0x40000000, Shader.TileMode.CLAMP);
        rect.set(0, 0, w, h);
        fill.setColor(0xFF000000);   // opaque: the paint keeps the alpha of whatever it drew last, which would show through
        fill.setShader(card.teams);
        c.drawRoundRect(rect, radius, radius, fill);
        fill.setShader(scoreShade);
        c.drawRoundRect(rect, radius, radius, fill);
        fill.setShader(null);
        RectF r = rect;
        float logo = Ui.px(SCORE_LOGO), ly = h * 0.42f;
        float ax = w * 0.17f, hx = w - w * 0.17f, mid = w / 2f;
        // A soft shadow behind each logo, which is often in the very colour it stands on
        if (logoHalo == null) {
            logoHalo = new android.graphics.RadialGradient(0, 0, logo * 0.8f, 0x66000000, 0x00000000, Shader.TileMode.CLAMP);
        }
        halo.setShader(logoHalo);
        drawHalo(c, ax, ly, logo);
        drawHalo(c, hx, ly, logo);
        drawLogo(c, card.awayLogo, ax, ly, logo, onLoaded);
        drawLogo(c, card.homeLogo, hx, ly, logo, onLoaded);
        c.drawText(g.away.abbr, ax, ly + logo / 2f + Ui.px(30), abbr);
        c.drawText(g.home.abbr, hx, ly + logo / 2f + Ui.px(30), abbr);
        bigScore.setTextSize(g.live() || g.over() ? card.scoreSize : Ui.px(44));
        bigScore.getFontMetrics(scoreMetrics);
        float base = ly - (scoreMetrics.ascent + scoreMetrics.descent) / 2f;
        if (g.live() || g.over()) {
            bigScore.setTextAlign(Paint.Align.RIGHT);
            bigScore.setAlpha(g.over() && g.home.winner ? 150 : 255);
            c.drawText(g.away.score, mid - Ui.px(16), base, bigScore);
            bigScore.setTextAlign(Paint.Align.LEFT);
            bigScore.setAlpha(g.over() && g.away.winner ? 150 : 255);
            c.drawText(g.home.score, mid + Ui.px(16), base, bigScore);
            bigScore.setAlpha(255);
            bigScore.setTextAlign(Paint.Align.CENTER);
        } else {
            bigScore.setTextSize(Ui.px(26));
            bigScore.setAlpha(200);
            c.drawText("@", mid, base, bigScore);
            bigScore.setAlpha(255);
        }
        bigScore.setTextSize(Ui.px(19));
        c.drawText(card.status, mid, r.bottom - Ui.px(18), bigScore);
        bigScore.setTextSize(Ui.px(44));
        float chipY = r.top + Ui.px(14);
        drawChip(c, card.leftChip, card.leftChipW, r.left + Ui.px(14), chipY, card.leftChipColor, true);
        drawChip(c, card.rightChip, card.rightChipW, r.right - Ui.px(14), chipY, 0x4D000000, false);
    }

    private void drawHalo(Canvas c, float x, float y, float logo) {
        c.save();
        c.translate(x, y);
        c.drawCircle(0, 0, logo * 0.8f, halo);
        c.restore();
    }

    private final Paint.FontMetrics scoreMetrics = new Paint.FontMetrics(), chipMetrics = new Paint.FontMetrics();

    /** A small label in a rounded box, {@code w} wide, from {@code x} rightwards or leftwards. */
    private void drawChip(Canvas c, String text, float w, float x, float top, int color, boolean fromLeft) {
        if (text.isEmpty()) return;
        float h = Ui.px(26), left = fromLeft ? x : x - w;
        chipBox.set(left, top, left + w, top + h);
        fill.setColor(color);
        c.drawRoundRect(chipBox, Ui.px(7), Ui.px(7), fill);
        chip.getFontMetrics(chipMetrics);
        c.drawText(text, left + Ui.px(9), top + h / 2f - (chipMetrics.ascent + chipMetrics.descent) / 2f, chip);
    }

    /** A team's logo, at the address worked out with its card. */
    private void drawLogo(Canvas c, ImageCache.Ref logo, float cx, float cy, float size, Runnable onLoaded) {
        Bitmap b = images.get(logo, onLoaded);
        if (b == null) return;
        float s = size / Math.max(b.getWidth(), b.getHeight());
        logoBox.set(cx - b.getWidth() * s / 2f, cy - b.getHeight() * s / 2f, cx + b.getWidth() * s / 2f, cy + b.getHeight() * s / 2f);
        c.drawBitmap(b, null, logoBox, art);
    }

    /** Before content arrives: quiet placeholders where the first shelf will be. */
    private void drawSkeleton(Canvas c) {
        float top = Ui.px(FIRST_ROW_TOP + TITLE_H);
        fill.setColor(0x14FFFFFF);
        rect.set(Ui.px(LEFT), Ui.px(FIRST_ROW_TOP + 14), Ui.px(LEFT + 260), Ui.px(FIRST_ROW_TOP + 40));
        c.drawRoundRect(rect, Ui.px(8), Ui.px(8), fill);
        for (int i = 0; i < 5; i++) {
            float x = Ui.px(LEFT) + i * Ui.px(CARD_W + CARD_GAP);
            rect.set(x, top, x + Ui.px(CARD_W), top + Ui.px(CARD_H));
            c.drawRoundRect(rect, Ui.px(RADIUS), Ui.px(RADIUS), fill);
        }
    }
}
