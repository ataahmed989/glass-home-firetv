package app.glasshome.launcher;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Glass Home: the focused app's content fills the screen, a fixed glass dock holds the focused
 * row of tiles with the next row peeking below, a weather card sits to the right of the content,
 * and a time/profile capsule sits in the corner. A glass tab bar at the top switches between
 * Home and the Movies, TV Shows and Sports pages.
 *
 * Remote navigation is handled in one place ({@link #dispatchKeyEvent}) across these zones: the
 * app grid, the hero's "Open …" action, the weather card, the profile capsule, the tab bar, a
 * browse page, and the overlays (detailed forecast, home-screen settings, a title's details, and a Continue
 * Watching title's details and episodes).
 * Arrows and Select are consumed there, so the framework's own focus search never moves focus a
 * second time; the ☰ (Menu) key goes to the tab bar; Back goes through {@link #onBackPressed};
 * Home is left to the system.
 */
public final class HomeActivity extends Activity implements AppAdapter.Listener, ShelfPage.Listener {
    private static final String STATE_FOCUS = "focus";
    private static final String STATE_FOCUS_KEY = "focus_key";
    private static final long WEATHER_EVERY_MS = 15 * 60 * 1000L;
    /** A failed fetch is tried again after these waits, the last one from then on (the network is often only just back). */
    private static final long[] WEATHER_RETRIES_MS = {10_000L, 30_000L, 2 * 60_000L, 5 * 60_000L};
    private int weatherRetries;
    private static final long CATALOG_REFRESH_MS = 2 * 60 * 1000L;
    private static final long SPORTS_LIVE_MS = 60 * 1000L, SPORTS_IDLE_MS = 10 * 60 * 1000L;
    private static final long FEATURED_WAIT_MS = 1200;
    /** How long "Open …" waits for a title's link before opening the app itself. */
    private static final long LINK_WAIT_MS = 2000;
    /** "Open …" waiting for a title's link (main thread only); null when nothing is waiting. */
    private Runnable linkWait;
    /** How long after another app takes the screen Glass Home's given-up pictures are collected. */
    private static final long COLLECT_AFTER_MS = 10_000;
    /**
     * Behind another app, Glass Home's GPU cache is emptied of what it has not drawn lately (see
     * {@link #trimGpuCache}). One switch: should the Home button come back slower for it, false.
     */
    static final boolean TRIM_GPU_WHEN_HIDDEN = true;
    /** After the collection, once what it freed has gone unused for the GPU cache's 30 s, and a second more. */
    static final long GPU_TRIM_AFTER_MS = COLLECT_AFTER_MS + 31_000;
    /**
     * Behind a film or show (something playing sound), Glass Home is looked at this often, and once it has played
     * this long it also lets go of what it kept on the GPU for a quick way back, and its pictures in memory; the
     * player needs that memory more. When the sound stops, the way back's pictures go on the GPU again.
     */
    static final long PLAYING_CHECK_MS = 30_000, PLAYING_TRIM_AFTER_MS = 60_000;
    /** Tests stand in for the TV here: whether something plays (null: the TV's sound says), and the GPU let go. */
    static java.util.function.BooleanSupplier playingProbe;
    static Runnable playbackTrimmer;
    /** The cover over the trip back goes after this regardless (it also goes on any key). */
    private static final long SHOWN_FALLBACK_MS = 1500;
    /** Once the screen has been still this long (focus and the tile's sway settled), its frame is kept for the Home button. */
    private static final long SNAPSHOT_IDLE_MS = 2800;
    /**
     * Back from an app, what comes over the network is fetched again this long after Glass Home resumed, once the
     * remote has rested {@link #RETURN_IDLE_MS} (at the latest {@link #RETURN_REFRESH_MAX_MS} after the return): at
     * 600 ms, the answers rebuilt rows and pages just as the first presses came.
     */
    private static final long RESUME_REFRESH_MS = 1500;
    static final long RETURN_IDLE_MS = 1200, RETURN_REFRESH_MAX_MS = 8000;
    private static final long RETURN_WEATHER_MS = 3000;
    /** Glass Home first shown (not back from an app): nothing is in use yet, so its first fetch isn't put off. */
    private static final long FIRST_REFRESH_MS = 600;

    enum Zone { GRID, HERO, WEATHER, CAPSULE, OVERLAY, SETTINGS, TEAMS, KEY, TABS, PAGE, PAGE_DETAIL, CONTROL, SOURCE, SOURCES, UPDATE, TILE_MENU, HOME_ROW,
        DETAILS, EPISODES }

    static final int HOME = 0, MOVIES = 1, TV = 2, SPORTS = 3;

    /**
     * Threads for work out of sight, a little behind the screen's own: on four small cores, what comes back over the
     * network after a return (pages, scores, weather) shared them evenly with the remote's focus moves. Not as far
     * back as Android's background priority, which also moves a thread onto fewer cores.
     */
    static java.util.concurrent.ThreadFactory behind(String name) {
        return r -> new Thread(() -> {
            android.os.Process.setThreadPriority(BEHIND_PRIORITY);
            r.run();
        }, name);
    }
    static final int BEHIND_PRIORITY = 4;

    private final ExecutorService worker = Executors.newSingleThreadExecutor(behind("GlassHomeWorker"));
    private final ExecutorService network = Executors.newSingleThreadExecutor(behind("GlassHomeNet"));
    private final ExecutorService pagesNet = Executors.newFixedThreadPool(2, behind("GlassHomePages"));
    /** Look-ups of titles' links (one at a time, apart from the pages' own loading). */
    private final ExecutorService linksNet = Executors.newSingleThreadExecutor(behind("GlassHomeLinks"));
    /**
     * FirePlayer's lists of a show's episodes: one call can take seconds (FirePlayer asks the provider, and TMDB the
     * first time), so on a thread of its own, never holding up the Continue Watching row or the glass's backdrops.
     */
    private final ExecutorService episodeCalls = Executors.newSingleThreadExecutor(behind("GlassHomeEpisodes"));
    private final Handler main = new Handler(Looper.getMainLooper());

    private HomeConfig config;
    private HomeSettings settings;
    private HomeLocation location;
    private LocationDialog locationDialog;
    private List<Backgrounds.Entry> backgrounds = new ArrayList<>();
    private Bitmap background;
    /** The background's depth mask, for the ones whose picture stands in front of the clock; else null. */
    private Backgrounds.DepthMask backgroundDepth;
    /**
     * Built with the background, once per choice: its slide, its glass backdrop and the clock's
     * frost (the backdrop blurred again), so coming back to it from a featured title redraws nothing.
     * Never recycled: the glass holds the backdrop.
     */
    private HeroSlide backgroundSlide;
    private Bitmap backgroundSmall, backgroundFrost;
    private String backgroundName;
    private HomeClock clock;
    private final java.util.Map<String, Bitmap> thumbnails = new java.util.HashMap<>();
    private SettingsPanel panel;
    private int screenW, screenH;
    private HeroStage stage;
    private WidgetPanel weather;
    private WeatherDetail detail;
    private RecyclerView grid;
    private AppAdapter adapter;
    private GlassDock dock;
    private Glass dockGlass, capsuleGlass, weatherGlass, tabGlass;
    private ClockCapsule capsule;
    private NavSounds navSounds;
    private TabBar tabs;
    private final ShelfPage[] pages = new ShelfPage[4];   // index by tab; [HOME] stays null
    private final int[] pageGeneration = new int[4];
    /**
     * FirePlayer's Continue Watching, as last asked (main thread only): Home's row, and (a newer FirePlayer) those of its
     * Movies and TV Shows pages, shown atop Movies and TV Shows (an older FirePlayer's: the films and shows of Home's).
     */
    private ContinueWatching.Lists continueLists = ContinueWatching.Lists.NONE;
    private int continueGeneration;
    /** Each entry's TMDB artwork by its key ("movie/…", "tv/…"): its address, or "" for none; and those being looked up. */
    private final Map<String, String> continueArt = new HashMap<>();
    private final Set<String> continueArtPending = new HashSet<>();
    /** Artwork lookups that failed for want of the network are asked again on their own, less often each time. */
    private int continueArtTries;
    private boolean continueArtRetryPosted;
    /**
     * A lookup missed for want of the network whose retry couldn't run (Home went out of sight, or a page without the
     * list was in front): it's asked again once the list is back in view (TMDB only; FirePlayer isn't asked).
     */
    private boolean continueArtOwed;
    private final Runnable continueArtRetry = () -> {
        this.continueArtRetryPosted = false;
        if (this.resumed && !isDestroyed() && wantsContinue(this.page)) lookUpContinueArt(this.continueLists.all());
        else this.continueArtOwed = true;
    };
    private ContinueWatching.Watcher continueWatcher;
    /**
     * FirePlayer's profiles as it last listed them (main thread only), asked each time Settings opens and never at
     * start-up: with two or more, Settings offers which one's Continue Watching Glass Home shows.
     */
    private List<ContinueWatching.Profile> fireplayerProfiles = Collections.emptyList();
    static final String FIREPLAYER_PROFILE = "FIREPLAYER PROFILE";
    /**
     * Home's own Continue Watching row beneath the apps (films and episodes together), peeking under the dock while
     * the last row of apps is in it; GONE when FirePlayer has nothing to continue or the row is switched off.
     */
    private ShelfPage homeRow;
    /** Darkens Home's background while the page is moved up to its Continue Watching row. */
    private View homeDim;
    /** 0 with the apps in the dock, 1 with Home moved up to its Continue Watching row. */
    private float homeLift, homeLiftTarget;
    /** A title was opened from Home's Continue Watching row: the trip back from it comes back to the row. */
    private boolean openedFromRow;
    private ValueAnimator liftAnim;
    /** How far Home moves up for its Continue Watching row, and how dark its background gets then (as on the shelves). */
    private static final int HOME_LIFT = 356;
    /** The row's extra room under the dock once Home has moved up to it. */
    private static final int HOME_ROW_ROOM = 30;
    private static final float HOME_DIM = 0.6f;
    /** FirePlayer's list changed: asked again a moment later, once whatever changed it has settled. */
    private static final long CONTINUE_SETTLE_MS = 250;
    private final Runnable continueChanged = () -> {
        if (this.resumed && wantsContinue(this.page)) refreshContinue();
        else {
            this.continueStale = true;
            this.continueNoticed = true;
        }
    };
    /** FirePlayer's list may have changed since it was last asked (or never was): Home asks again when it comes back. */
    private boolean continueStale = true;
    /**
     * FirePlayer said its list changed while Home was away, or a title was opened from here: FirePlayer is running, so
     * the list is asked for as Home comes back (onResume). Stale for another reason (never asked, no answer, FirePlayer
     * updated), it's asked with the rest of the return, once keys are quiet: asking may start FirePlayer.
     */
    private boolean continueNoticed;
    /** When FirePlayer's list was last asked for (uptime): asked since Home came back, the return doesn't ask again. */
    private long continueAskedAt = Long.MIN_VALUE;
    /**
     * FirePlayer couldn't answer (being updated, or restarting): what was shown stays, and it's asked again a little
     * later, a few times at most and only while a page that shows the list is in front; after that, when Home comes back.
     */
    private static final long CONTINUE_RETRY_MS = 3000;
    private static final int CONTINUE_RETRIES = 3;
    private int continueRetries;
    private final Runnable continueRetry = () -> {
        if (this.resumed && !isDestroyed() && wantsContinue(this.page)) refreshContinue(true);
    };
    /** FirePlayer was updated (or installed) while Home was up: its list is asked for once it has settled. */
    private static final long CONTINUE_AFTER_UPDATE_MS = 2000;
    private final Runnable continueAfterUpdate = () -> {
        if (this.resumed && !isDestroyed() && wantsContinue(this.page)) refreshContinue();
    };
    /** The page whose Continue Watching card has its menu open, and that card's entry; or null. */
    private ShelfPage menuPage;
    private ContinueWatching.Item menuItem;
    /** The menu's glass frosts a page (a card's menu was last open), not Home. */
    private boolean menuGlassOnPage;
    /**
     * A Continue Watching title's details (its card's menu, Details), and its show's episodes from there; their own
     * glass, frosting whatever they were opened over. The card keeps focus underneath, for the way back.
     */
    private DetailsWindow infoWindow;
    private EpisodesWindow episodesWindow;
    private Glass infoGlass;
    /** Where the details were opened (Home's row or a page) and for which entry; null when they aren't open. */
    private ShelfPage infoPage;
    private ContinueWatching.Item infoItem;
    /** The show's name for the episodes window: TMDB's once it has answered, else the entry's. */
    private String infoShowName = "";
    /** The show's episodes, once FirePlayer has listed them (null until then, or when it couldn't); and whether it's being asked. */
    private List<ContinueWatching.Episode> infoEpisodes;
    private boolean infoEpisodesAsking, infoTmdbEpisodeAsked;
    /** Each opening (and closing) of the details: an answer for an earlier one is dropped. */
    private int infoGeneration;
    private DetailView titleDetail;
    private ControlCenter control;
    private Glass controlGlass, panelGlass, sourceGlass, sourcesGlass;
    private SourceButton sourceButton;
    private SourcesPanel sources;
    private Glass promptGlass;
    /** Where the TMDB API key is typed, over Home Screen settings. */
    private TmdbKeyWindow keyWindow;
    private TeamsWindow teamsWindow;
    private UpdatePrompt prompt;
    /**
     * Glass Home looks for an update when it starts and, should the TV stay on, when Home comes back
     * at most every {@link #UPDATE_EVERY_MS} (a check that failed is tried again after
     * {@link #UPDATE_RETRY_MS}); each newer release is offered once (Home Screen settings can always
     * look again). Static: one Glass Home process, however often its activity is made.
     */
    static long offeredCode;
    static long updateCheckedAt, updateTriedAt;
    /** A release found while something else was open, offered once Home is free. */
    static Updater.Release pendingUpdate;
    /** A download under way: Update again shows its progress rather than starting another. */
    static boolean downloading;
    /** The Home activity there is now (main thread only): a download reports to it, whichever one started it. */
    private static HomeActivity current;
    /** A finished download no Home in front was there to hand over: handed over when Home comes back. */
    static java.io.File readyApk;
    /** When the update alert last came up (uptime): a press that began before it is no answer to it. */
    private long promptShownAt;
    private static final String CHECKING = "Checking for updates";
    /** Checks asked for from settings: an answer whose ask a later one took over counts as unasked. */
    private int asks;
    /** How long after Home comes up it asks GitHub, out of the way of its first frames. */
    static final long UPDATE_CHECK_MS = 4000;
    static final long UPDATE_EVERY_MS = 6 * 60 * 60 * 1000L, UPDATE_RETRY_MS = 60 * 1000L;
    private final Runnable updateCheck = () -> checkForUpdate(false);
    /** Offers {@link #pendingUpdate} as soon as Home is free, looking again every second till then. */
    private final Runnable offerPending = new Runnable() {
        @Override
        public void run() {
            if (pendingUpdate == null) return;
            if (homeIsFree()) offerUpdate(pendingUpdate);
            else if (resumed) main.postDelayed(this, 1000);   // in the background, onResume looks again
        }
    };
    private int page = HOME;
    private boolean barHidden;

    // Focus memory
    private int lastFocused;
    private String lastFocusedKey;
    private int lastDockColumn;
    private Zone lastZone = Zone.GRID;
    private Zone homeZone = Zone.GRID;   // where focus was on Home, for coming back down from the tabs

    private final Runnable commitTab = () -> showPage(tabs.selected(), false);
    private final Runnable sportsTick = new Runnable() {
        @Override
        public void run() {
            if (page == SPORTS && resumed) loadPage(SPORTS);
        }
    };

    // Remote input
    private boolean selectArmed;
    // Menu went down here and is not yet up: acted on when it comes up, unless it was held (see dispatchKeyEvent)
    private boolean menuArmed;
    private long lastStepTime;
    /** Holding Select this long on a tile brings up its menu (Move, Hide from Home, App Info). */
    static final long TILE_HOLD_MS = 600;
    /** The app whose tile is being moved (its menu's Move), or null. */
    private String moving;
    private long movingId = RecyclerView.NO_ID;
    private TileMenu tileMenu;
    private Glass menuGlass;
    private ReorderMotion reorder;
    private HomeLayoutManager layoutManager;
    private long tileMenuShownAt;
    /** Every app that can be opened, hidden from Home or not, by key. */
    private Map<String, AppEntry> installed = new HashMap<>();
    /** Apps changed while a tile was being moved: loaded again once it is put down. */
    private boolean reloadAfterMove;
    /** Select held on a tile: it sinks a little before its menu opens. */
    private final Runnable pressIn = () -> {
        TileView t = focusedTile();
        if (t != null && selectArmed && moving == null && zone() == Zone.GRID) t.setPressing(true);
    };

    private int appsGeneration;
    private int backdropGeneration;
    private int featuredGeneration;
    private boolean resumed;
    /**
     * Glass Home has been out of sight (onStop) since it was last in front: back from another app,
     * rather than from a trip through Amazon's home (the Home button pressed on Home), which only pauses it.
     */
    private boolean stopped = true;
    private boolean teamsFetching;
    /** When your teams' scores last came (elapsed realtime, which counts the TV's sleep), and whether one was playing. */
    private long teamsFetchedAt = Long.MIN_VALUE / 2;
    private boolean teamsLive;
    /** When a key last came (uptime), and when Glass Home last came to the front. */
    private long lastKeyAt = Long.MIN_VALUE / 2;
    private long resumedAt;
    /** Glass Home has been in front before (since it started): later fetches wait for the remote to rest. */
    private boolean everResumed;
    /** Whether Glass Home is the screen in front (for HomeButtonService); set on the main thread. */
    static volatile boolean inFront;

    // What fills the screen behind Home: the background, or the focused streaming app's featured titles
    private String presentedKey;
    private AppEntry presentedApp;
    private AppEntry pendingApp;
    private List<HeroSlide> slides;
    private int slideIndex;

    private final Runnable presentPending = () -> {
        if (pendingApp != null) present(pendingApp);
    };

    private final Runnable takeSnapshot = () -> {
        if (!resumed || !homeAsTheHomeButtonLeavesIt()) return;
        snapshotSlide = stage.current();
        snapshotAsked = lastFocused;
        HomeSnapshot.capture(this);
        snapshotDue = false;
        snapshotStale = false;
    };
    /** Home's snapshot as Glass Home is paused, copied once onPause has returned (see onPause). */
    private final Runnable pauseSnapshot = () -> {
        if (stopped || resumed) return;
        snapshotSlide = stage.current();
        snapshotAsked = lastFocused;
        HomeSnapshot.capture(this);
    };
    /** Where on the apps Home's snapshot shows it (copies are only made there, not lifted): asked for, and come in. */
    private int snapshotAsked = -1, snapshotFocus = -1;
    /** The slide on the stage when Home's snapshot was last copied (see {@link #retimeSnapshot}). */
    private HeroSlide snapshotSlide;
    /** Whether the snapshot is drawn again with the time (Glass Home in front) or without it. */
    private boolean snapshotWithTime;
    /** The tiles were rearranged since the snapshot was copied: it can't stand in for Home until copied again. */
    private boolean snapshotStale;
    /** Home has been drawn since its snapshot was last copied (see {@link #snapshotLater}). */
    private boolean snapshotDue;

    /** In case the window's "shown" report does not come: the cover goes regardless, a while after Glass Home resumed. */
    private final Runnable shownFallback = HomeButtonService::glassHomeShown;

    /** A streaming app's featured titles are slow to come: the plain background takes over meanwhile. */
    private final Runnable featuredLate = () -> {
        if (slides == null) showBackground();
    };

    private final Runnable advanceSlide = new Runnable() {
        @Override
        public void run() {
            if (slides == null || slides.size() < 2 || Ui.reducedMotion) return;
            slideIndex = (slideIndex + 1) % slides.size();
            showSlide(slides.get(slideIndex), Ui.SLIDE_FADE_MS);
            main.postDelayed(this, Ui.SLIDE_INTERVAL_MS);
        }
    };

    private final Runnable weatherTick = new Runnable() {
        @Override
        public void run() {
            refreshWeather();
            main.postDelayed(this, WEATHER_EVERY_MS);
        }
    };

    private final BroadcastReceiver packageReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            android.net.Uri data = intent.getData();
            String pkg = data == null ? null : data.getSchemeSpecificPart();
            loadApps(pkg);
            // A FirePlayer just updated: Home may have asked it for its list mid-update, so it's asked again
            String action = intent.getAction();
            if (FirePlayer.is(pkg) && !Intent.ACTION_PACKAGE_CHANGED.equals(action)) {
                // Added, removed or replaced: FirePlayer 2.0 may have come or gone, and the list with it
                FirePlayer.chooseLater(context);
            }
            if (FirePlayer.is(pkg)
                    && (Intent.ACTION_PACKAGE_REPLACED.equals(action) || Intent.ACTION_PACKAGE_ADDED.equals(action)
                        || Intent.ACTION_PACKAGE_REMOVED.equals(action))) {
                continueStale = true;
                continueNoticed = false;   // the update ended FirePlayer: asking may start it again
                main.removeCallbacks(continueAfterUpdate);
                main.postDelayed(continueAfterUpdate, CONTINUE_AFTER_UPDATE_MS);
            }
        }
    };

    private final BroadcastReceiver timeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            capsule.updateTime();
            clock.timeChanged();
            weather.invalidate();   // re-checks staleness
            // In front: the time drawn into the snapshot again; where Home doesn't look as the snapshot does
            // (a browse page, a panel), the time it has is old from now on and comes out
            if (resumed && !retimeSnapshot(true)) blankSnapshot();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // Each copy of Home for the Home button's cover is made without the time (see retimeSnapshot)
        // The time comes in as the cover (which has none) goes
        HomeButtonService.coverGone = () -> {
            if (clock.timeAlpha() < 1f) {
                main.removeCallbacks(timeIn);
                main.post(timeIn);
            }
            // Stopped while a cover was up (nothing is drawn into the snapshot during a trip): the time comes out now
            if (stopped) main.post(() -> {
                if (stopped) blankSnapshot();
            });
        };
        HomeSnapshot.copied = () -> {
            snapshotFocus = snapshotAsked;
            if (resumed) makeBlanks();
            else blankSnapshot();
        };
        Rect window = getWindowManager().getCurrentWindowMetrics().getBounds();
        screenW = window.width();
        screenH = window.height();
        Ui.init(screenW);
        config = HomeConfig.load(this);
        settings = new HomeSettings(this);
        location = settings.location();
        backgrounds = Backgrounds.list(this);
        Ui.reducedMotion = config.reduceMotion || !ValueAnimator.areAnimatorsEnabled();
        if (savedInstanceState != null) {
            lastFocused = savedInstanceState.getInt(STATE_FOCUS, 0);
            lastFocusedKey = savedInstanceState.getString(STATE_FOCUS_KEY);
        }
        lastDockColumn = lastFocused % Ui.COLUMNS;

        setContentView(buildViews());
        if (savedInstanceState == null && getIntent().getBooleanExtra(RestartActivity.EXTRA_RESTART, false)) {
            getIntent().removeExtra(RestartActivity.EXTRA_RESTART);
            recheckLocation();
        }
        navSounds = new NavSounds(this);
        // Anything drawn (a key, the clock turning, the weather…) leaves Home's snapshot behind
        getWindow().getDecorView().getViewTreeObserver().addOnDrawListener(() -> snapshotDue = true);
        loadProfile();
        loadApps();
        // Anything FirePlayer adds or takes away while a page is shown comes straight to its row
        continueWatcher = new ContinueWatching.Watcher(this, main, () -> {
            main.removeCallbacks(continueChanged);
            main.postDelayed(continueChanged, CONTINUE_SETTLE_MS);
        });

        IntentFilter packages = new IntentFilter();
        packages.addAction(Intent.ACTION_PACKAGE_ADDED);
        packages.addAction(Intent.ACTION_PACKAGE_REMOVED);
        packages.addAction(Intent.ACTION_PACKAGE_CHANGED);
        packages.addAction(Intent.ACTION_PACKAGE_REPLACED);
        packages.addDataScheme("package");
        registerReceiver(packageReceiver, packages);
        IntentFilter time = new IntentFilter(Intent.ACTION_TIME_TICK);
        time.addAction(Intent.ACTION_TIME_CHANGED);
        time.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        time.addAction(Intent.ACTION_DATE_CHANGED);
        registerReceiver(timeReceiver, time);
        IntentFilter warm = new IntentFilter(ACTION_WARM);
        if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(warmReceiver, warm, Context.RECEIVER_EXPORTED);
        else registerReceiver(warmReceiver, warm);
    }

    // ---- Updates ----------------------------------------------------------------------------

    /**
     * Asks GitHub for the newest release. On its own (at start) only a newer one is shown, and only
     * once; asked from Home Screen settings ({@code asked}), it says what it found either way.
     */
    private void checkForUpdate(boolean asked) {
        if (!asked) {
            long now = Clock.now();
            if (updateCheckedAt != 0 && now - updateCheckedAt < UPDATE_EVERY_MS) return;
            if (updateTriedAt != 0 && now - updateTriedAt < UPDATE_RETRY_MS) return;
            updateTriedAt = now;
        }
        int ask = asked ? ++asks : 0;
        if (asked) {
            prompt.ask(CHECKING, "", new String[0], new Runnable[0], null);
            showPrompt();
        }
        network.execute(() -> {
            Updater.Release found = null;
            try {
                found = Updater.fetchLatest();
            } catch (java.io.IOException e) {
                // said below, when asked
            }
            Updater.Release release = found;
            main.post(() -> {
                if (release != null) updateCheckedAt = Clock.now();
                if (isDestroyed()) return;
                // Asked from settings, the answer comes up at once, but only while "Checking for updates" is still there
                boolean mine = asked && ask == asks;
                boolean waiting = mine && prompt.isOpen() && CHECKING.equals(prompt.heading());
                if (Updater.isNewer(this, release) && (mine || release.versionCode > offeredCode)) {
                    offeredCode = Math.max(offeredCode, release.versionCode);
                    if (waiting || homeIsFree()) offerUpdate(release);
                    else {
                        pendingUpdate = release;
                        main.removeCallbacks(offerPending);
                        main.postDelayed(offerPending, 1000);
                    }
                } else if (waiting) {
                    if (release != null) {
                        prompt.ask("Glass Home is up to date", "You have version " + Updater.installedName(this) + ".",
                                new String[] {"OK"}, new Runnable[] {this::hidePrompt}, null);
                    } else {
                        prompt.ask("Couldn't check for updates", "Check the TV's internet connection, then try again.",
                                new String[] {"OK"}, new Runnable[] {this::hidePrompt}, null);
                    }
                }
            });
        });
    }

    /** Nothing open over Home, and Home in front: an update may be offered now. */
    private boolean homeIsFree() {
        if (!resumed || moving != null) return false;
        switch (zone()) {
            case OVERLAY:
            case SETTINGS:
            case TEAMS:
            case KEY:
            case CONTROL:
            case SOURCES:
            case PAGE_DETAIL:
            case UPDATE:
            case TILE_MENU:
            case DETAILS:
            case EPISODES:
                return false;
            default:
                return true;
        }
    }

    private void offerUpdate(Updater.Release release) {
        pendingUpdate = null;
        if (downloading) {
            prompt.showProgress("Downloading update", -1);
            showPrompt();
            return;
        }
        prompt.ask("Update available", "Glass Home " + release.name + " is ready to install.",
                new String[] {"Update", "Later"}, new Runnable[] {() -> startUpdate(release), this::hidePrompt}, null);
        showPrompt();
    }

    private void showPrompt() {
        // Nothing else of a tile's stays up under an alert
        if (tileMenu.isOpen()) closeTileMenu(false, false);
        if (moving != null) placeTile(false);
        cancelPressIn();
        // A press already under way (Select on a tile, Back) belongs to what was in front before
        selectArmed = false;
        menuArmed = false;
        promptShownAt = SystemClock.uptimeMillis();
        if (!prompt.isOpen()) {
            if (zone() != Zone.UPDATE) lastZone = zone();
            prompt.setVisibility(View.VISIBLE);
            prompt.setAlpha(Ui.reducedMotion ? 1f : 0f);
            prompt.animate().alpha(1f).setDuration(Ui.reducedMotion ? 0 : 200).setInterpolator(Ui.EASE).withLayer().start();
        }
        prompt.requestFocus();
    }

    private void hidePrompt() {
        prompt.animate().cancel();
        prompt.setVisibility(View.GONE);
        restoreFocus();
    }

    /** Downloads the release and hands it to Fire OS's installer, once Glass Home may install apps. */
    private void startUpdate(Updater.Release release) {
        if (downloading) {
            prompt.showProgress("Downloading update", -1);
            return;
        }
        if (!Updater.canInstall(this)) {
            prompt.ask("Allow updates", "Turn on Glass Home on the next screen, then choose Update again.",
                    new String[] {"Open settings", "Later"}, new Runnable[] {this::openInstallPermission, this::hidePrompt}, null);
            return;
        }
        downloading = true;
        prompt.showProgress("Downloading update", -1);
        // Its own thread: the download takes a while, and the browse pages and weather share the network one.
        // It reports to the Home activity there is then, not this one, which may be gone by the time it ends
        Context app = getApplicationContext();
        Handler ui = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            try {
                java.io.File apk = Updater.download(app, release, pct -> ui.post(() -> {
                    HomeActivity a = current;
                    if (a != null && a.prompt.isOpen() && a.prompt.showingProgress()) a.prompt.showProgress("Downloading update", pct);
                }));
                ui.post(() -> {
                    downloading = false;
                    HomeActivity a = current;
                    // Not over another app: the installer waits for Home to come back
                    if (a != null && a.resumed) a.install(apk);
                    else readyApk = apk;
                });
            } catch (java.io.IOException e) {
                ui.post(() -> {
                    downloading = false;
                    HomeActivity a = current;
                    if (a == null || a.isDestroyed()) return;
                    a.prompt.ask("Update failed", "The update couldn't be downloaded. Try again later.",
                            new String[] {"OK"}, new Runnable[] {a::hidePrompt}, null);
                    a.showPrompt();
                });
            }
        }, "Glass Home update").start();
    }

    private void install(java.io.File apk) {
        if (isDestroyed()) return;
        if (prompt.isOpen()) hidePrompt();
        // Fire OS's installer comes up over Home: that is no Home press
        HomeButtonService.opening("installer");
        try {
            startActivity(Updater.installIntent(this, apk));
        } catch (ActivityNotFoundException | SecurityException | IllegalArgumentException e) {
            prompt.ask("Update failed", "Fire OS couldn't open its installer.", new String[] {"OK"},
                    new Runnable[] {this::hidePrompt}, null);
            showPrompt();
        }
    }

    static final String RESTART_ROW = "Restart Glass Home";

    /**
     * Settings, Restart Glass Home: closes and comes back fresh, with nothing kept in memory (pictures, failed
     * downloads, connections, anything stuck); settings, app order and hidden apps stay. See {@link RestartActivity}.
     */
    private void restartGlassHome() {
        closeSettings();
        try {
            startActivity(new Intent(this, RestartActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(RestartActivity.EXTRA_PID, android.os.Process.myPid()));
            overridePendingTransition(0, 0);
            finish();
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(this, "Glass Home couldn't restart", Toast.LENGTH_SHORT).show();
        }
    }

    private void openInstallPermission() {
        hidePrompt();
        HomeButtonService.opening("settings");
        try {
            startActivity(Updater.installPermissionSettings(this));
        } catch (ActivityNotFoundException | SecurityException e) {
            prompt.ask("Allow updates", "On the Fire TV, open Settings, My Fire TV, Developer options, Install unknown apps, "
                    + "and turn on Glass Home. Then choose Update again.", new String[] {"OK"}, new Runnable[] {this::hidePrompt}, null);
            showPrompt();
        }
    }

    private View buildViews() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);
        root.setClipChildren(false);

        stage = new HeroStage(this);
        root.addView(stage, match());
        homeDim = new View(this);
        homeDim.setBackgroundColor(0xFF000000);
        homeDim.setAlpha(0f);
        root.addView(homeDim, match());

        // The Lock Screen's clock, over the background and under everything else
        clock = new HomeClock(this);
        clock.setScreen(screenW, screenH);
        android.graphics.RectF clockFrame = HomeClock.frame();
        FrameLayout.LayoutParams clockLp = new FrameLayout.LayoutParams(Math.round(clockFrame.width()), Math.round(clockFrame.height()));
        clockLp.leftMargin = Math.round(clockFrame.left);
        clockLp.topMargin = Math.round(clockFrame.top);
        root.addView(clock, clockLp);

        weatherGlass = new Glass(config.blurGlass, 0xDB1E2636);
        weather = new WidgetPanel(this, weatherGlass);
        weather.setLayout(settings.widgetLayout());
        // The widgets' view reaches PAD past them on every side (see WidgetPanel)
        int pad = Ui.px(WidgetPanel.PAD);
        FrameLayout.LayoutParams wl = new FrameLayout.LayoutParams(Ui.px(Ui.WEATHER_W) + 2 * pad, Ui.px(Ui.WEATHER_H) + 2 * pad);
        wl.leftMargin = Ui.px(Ui.WEATHER_LEFT) - pad;
        wl.topMargin = Ui.px(Ui.WEATHER_TOP) - pad;
        root.addView(weather, wl);

        dockGlass = new Glass(config.blurGlass, 0xA61C1E25);
        dock = new GlassDock(dockGlass);
        adapter = new AppAdapter(this);
        grid = new RecyclerView(this);
        layoutManager = new HomeLayoutManager(this);
        grid.setLayoutManager(layoutManager);
        grid.setAdapter(adapter);
        // ReorderMotion moves the cells while apps are arranged; an ItemAnimator would fight it
        grid.setItemAnimator(null);
        reorder = new ReorderMotion(grid);
        layoutManager.setHooks(reorder);
        adapter.setOnRecycled(reorder::forget);
        grid.setHasFixedSize(true);
        grid.setClipChildren(false);
        grid.setClipToPadding(false);
        grid.setOverScrollMode(View.OVER_SCROLL_NEVER);
        grid.setVerticalScrollBarEnabled(false);
        grid.setItemViewCacheSize(24);
        grid.addItemDecoration(dock);
        // Row 0 starts in the dock at y = 801; the bottom padding lets the last row reach the dock too
        grid.setPadding(Ui.px(Ui.GRID_SIDE), Ui.px(Ui.DOCK_ROW_TOP), Ui.px(Ui.GRID_SIDE),
                Math.max(0, screenH - Ui.px(Ui.DOCK_ROW_TOP) - Ui.px(Ui.ROW_PITCH)));
        grid.getViewTreeObserver().addOnPreDrawListener(() -> {
            fadeRowsAboveDock();
            placeHomeRow();
            return true;
        });
        root.addView(grid, match());
        homeRow = new ShelfPage(this, "Continue Watching", true);
        homeRow.setModel(new PageModel());
        homeRow.setListener(this);
        // However focus comes to the row (a trip back, Android handing focus back to it), Home moves up to show it:
        // never the row's card under focus with only its edge peeking beneath the dock
        homeRow.setOnFocusChangeListener((v, has) -> {
            if (!has || page != HOME || homeLiftTarget >= 1f) return;
            lastZone = Zone.HOME_ROW;
            homeZone = Zone.HOME_ROW;
            setBarHidden(true);
            animateLift(1f, false);
        });
        homeRow.setVisibility(View.GONE);
        root.addView(homeRow, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ShelfPage.embeddedHeight(), Gravity.TOP));
        // Over the tiles, under everything else: a tile's menu
        menuGlass = new Glass(config.blurGlass, 0xE62A2E36);
        tileMenu = new TileMenu(this, menuGlass);
        root.addView(tileMenu, new FrameLayout.LayoutParams(TileMenu.width(), TileMenu.height(), Gravity.TOP | Gravity.START));

        // The browse pages cover Home completely while they are shown
        String[] names = {null, "Movies", "TV Shows", "Sports"};
        for (int p = MOVIES; p <= SPORTS; p++) {
            pages[p] = new ShelfPage(this, names[p]);
            pages[p].setListener(this);
            pages[p].setVisibility(View.GONE);
            root.addView(pages[p], match());
        }

        // Darker glass than the dock: the capsule's white text must hold up over bright skies
        capsuleGlass = new Glass(config.blurGlass, 0xB31C1E23);
        capsule = new ClockCapsule(this, capsuleGlass);
        FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.px(Ui.CAPSULE_H), Gravity.TOP | Gravity.END);
        cl.topMargin = Ui.px(Ui.CAPSULE_TOP);
        cl.rightMargin = Ui.px(Ui.CAPSULE_RIGHT);
        root.addView(capsule, cl);
        capsule.updateTime();

        // The Sources button mirrors the capsule in the top-left corner
        sourceGlass = new Glass(config.blurGlass, 0xB31C1E23);
        sourceButton = new SourceButton(this, sourceGlass);
        FrameLayout.LayoutParams sl = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.px(Ui.CAPSULE_H), Gravity.TOP | Gravity.START);
        sl.topMargin = Ui.px(Ui.CAPSULE_TOP);
        sl.leftMargin = Ui.px(Ui.CAPSULE_RIGHT);
        root.addView(sourceButton, sl);

        tabGlass = new Glass(config.blurGlass, 0xB31C1E23);
        tabs = new TabBar(this, tabGlass);
        FrameLayout.LayoutParams tl = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.px(Ui.CAPSULE_H), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        tl.topMargin = Ui.px(Ui.CAPSULE_TOP);
        root.addView(tabs, tl);

        // Overlays, above everything else
        detail = new WeatherDetail(this, weatherGlass, location);
        root.addView(detail, match());
        titleDetail = new DetailView(this);
        root.addView(titleDetail, match());
        // A Continue Watching title's details and episodes: the same glass as Home Screen settings, over a tile's menu
        infoGlass = new Glass(config.blurGlass, 0xE6181A20);
        infoWindow = new DetailsWindow(this, infoGlass);
        root.addView(infoWindow, match());
        // The focused episode sits under a pane of the dock's glass, as the focused apps do
        episodesWindow = new EpisodesWindow(this, infoGlass, dockGlass);
        root.addView(episodesWindow, match());
        controlGlass = new Glass(config.blurGlass, 0xE62A2E36);
        control = new ControlCenter(this, controlGlass);
        control.setListener(this::onControl);
        root.addView(control, match());
        panelGlass = new Glass(config.blurGlass, 0xE6181A20);
        panel = new SettingsPanel(this, panelGlass);
        panel.setListener(new SettingsPanel.Listener() {
            @Override
            public void onChosen(SettingsPanel.Option option) {
                onSettingChosen(option);
            }

            @Override
            public void onMoved(SettingsPanel.Option moved, List<SettingsPanel.Option> order) {
                if (STACK_SECTION.equals(moved.section)) saveStackPages();
            }
        });
        root.addView(panel, match());
        teamsWindow = new TeamsWindow(this, panelGlass, pagesNet);
        teamsWindow.setListener(new TeamsWindow.Listener() {
            @Override
            public void onFollowed(List<String> followed) {
                settings.setFollowedTeams(followed);
            }

            @Override
            public void onClosed(boolean changed) {
                teamsClosed(changed);
                refreshSettingsRows();
                panel.requestFocus();
            }
        });
        root.addView(teamsWindow, match());
        sourcesGlass = new Glass(config.blurGlass, 0xE62A2E36);
        sources = new SourcesPanel(this, sourcesGlass);
        sources.setListener(this::onSource);
        root.addView(sources, match());
        promptGlass = new Glass(config.blurGlass, 0xE62A2E36);
        prompt = new UpdatePrompt(this, promptGlass);
        root.addView(prompt, match());
        keyWindow = new TmdbKeyWindow(this, promptGlass);
        keyWindow.setListener(new TmdbKeyWindow.Listener() {
            @Override
            public void onSave(String typed) {
                saveTmdbKey(typed);
            }

            @Override
            public void onCancel() {
                closeKeyWindow();
            }
        });
        root.addView(keyWindow, match());
        current = this;
        return root;
    }

    private static FrameLayout.LayoutParams match() {
        return new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }

    /** Rows that have moved up past the dock fade out, so they never cover the app content. */
    private void fadeRowsAboveDock() {
        float dockTop = Ui.px(Ui.DOCK_ROW_TOP), fade = Ui.px(Ui.ROW_PITCH) * 0.6f;
        for (int i = 0; i < grid.getChildCount(); i++) {
            View cell = grid.getChildAt(i);
            float top = cell.getTop() + cell.getTranslationY();
            float alpha = top >= dockTop - 1 ? 1f : Math.max(0f, 1f - (dockTop - top) / fade);
            if (cell.getAlpha() != alpha) cell.setAlpha(alpha);
        }
    }

    private void loadProfile() {
        File file = new File(getExternalFilesDir(null), "avatar.png");
        Bitmap avatar = file.isFile() ? BitmapFactory.decodeFile(file.getPath()) : null;
        capsule.setProfile(avatar, config.profileInitial);
    }

    // ---- Focused-app content ----------------------------------------------------------------

    private boolean featuredTitles() {
        return settings.featuredTitles(!config.tmdbApiKey.isEmpty());
    }

    /**
     * Home shows the user's constant background and nothing about the focused app itself, so moving
     * between apps changes nothing behind them. With "Featured titles" on, a streaming app swaps in a
     * TMDB slideshow once its artwork has loaded (what was showing stays until then, for a moment at
     * most); if that fails, the background stays.
     */
    private void present(AppEntry app) {
        main.removeCallbacks(presentPending);
        pendingApp = null;
        if (app.key.equals(presentedKey)) return;
        presentedKey = app.key;
        presentedApp = app;
        main.removeCallbacks(advanceSlide);
        main.removeCallbacks(featuredLate);
        slides = null;
        final int generation = ++featuredGeneration;

        Brand brand = Brand.of(app.key, app.label);
        Backgrounds.Entry chosen = Backgrounds.find(backgrounds, settings.backgroundName());
        boolean ready = background != null && chosen != null && chosen.name.equals(backgroundName);
        if (chosen == null) {
            showSlide(HeroSlide.backdrop(null), Ui.CONTENT_FADE_MS);   // no backgrounds at all: plain graphite
        } else if (!ready) {
            loadBackground(chosen);
        }
        if (featuredTitles() && brand.kind == Brand.Kind.FEATURED) {
            loadFeatured(app, brand, generation);
            main.postDelayed(featuredLate, FEATURED_WAIT_MS);
        } else {
            showBackground();
        }
    }

    /** The constant background; when it is already showing (moving between apps), nothing redraws. */
    private void showBackground() {
        if (background == null) return;   // still decoding: it shows once ready
        HeroSlide current = stage.current();
        if (current != null && !current.isFeatured() && current.background == background) return;
        showSlide(backgroundSlide, Ui.CONTENT_FADE_MS);
    }

    /** Decodes the chosen background off the main thread, then re-presents the current app over it. */
    private void loadBackground(Backgrounds.Entry entry) {
        if (entry == null) return;
        worker.execute(() -> {
            Bitmap b = Backgrounds.decode(this, entry, screenW);
            Backgrounds.DepthMask depthMask = Backgrounds.depth(this, entry, HomeClock.frame(), screenW, screenH);
            HeroSlide slide = b == null ? null : HeroSlide.backdrop(b);
            Bitmap small = slide == null ? null : Backdrop.render(slide);
            Bitmap frost = small == null ? null : HomeClock.frost(small);
            main.post(() -> {
                Backgrounds.Entry chosen = Backgrounds.find(backgrounds, settings.backgroundName());
                if (b == null || chosen == null || !chosen.name.equals(entry.name)) return;
                background = b;
                backgroundDepth = depthMask;
                backgroundSlide = slide;
                backgroundSmall = small;
                backgroundFrost = frost;
                backgroundName = entry.name;
                // The browse pages settle on the same picture once their banner scrolls away
                for (int p = MOVIES; p <= SPORTS; p++) pages[p].setHomeBackground(b);
                // A featured slide already showing stays; otherwise the background shows now
                HeroSlide current = stage.current();
                if (current == null || !current.isFeatured()) showBackground();
            });
        });
    }

    private void representCurrentApp() {
        if (presentedApp == null) return;
        presentedKey = null;
        present(presentedApp);
    }

    /** Applies a hero update that is still waiting out its dwell time (used when focus leaves the grid). */
    private void flushPendingPresent() {
        if (pendingApp != null) present(pendingApp);
    }

    private void loadFeatured(AppEntry app, Brand brand, int generation) {
        network.execute(() -> {
            List<FeaturedTitles.Title> titles;
            try {
                titles = FeaturedTitles.load(this, config.tmdbApiKey, app.key, brand.tmdbProviders);
            } catch (Exception e) {
                return;   // branded presentation stays
            }
            for (FeaturedTitles.Title t : titles) {
                if (generation != featuredGeneration) return;
                HeroSlide slide;
                try {
                    slide = HeroSlide.featured(app.key, brand, FeaturedTitles.backdrop(this, t), t);
                } catch (Exception e) {
                    continue;
                }
                // Its glass frost is made now, with the picture, so the glass is right as soon as it shows
                // (not when focus has moved on meanwhile: the slide won't be shown)
                if (generation != featuredGeneration) return;
                try {
                    slide.frost = Backdrop.render(slide);
                } catch (RuntimeException | OutOfMemoryError e) {
                    // made when it is shown, as before
                }
                main.post(() -> addFeaturedSlide(slide, generation));
            }
        });
    }

    /** Package-private so tests can supply a featured slide without network access. */
    void addFeaturedSlide(HeroSlide slide, int generation) {
        if (generation != featuredGeneration) return;
        if (slides == null) {
            slides = new ArrayList<>();
            slideIndex = 0;
            slides.add(slide);
            showSlide(slide, Ui.CONTENT_FADE_MS);
            scheduleSlides();
        } else {
            slides.add(slide);
        }
    }

    int featuredGeneration() {
        return featuredGeneration;
    }

    /** The backdrop the Home glass shows now (tests). */
    Bitmap homeBackdrop() {
        return homeBackdrop;
    }

    private void scheduleSlides() {
        main.removeCallbacks(advanceSlide);
        if (resumed && page == HOME && !Ui.reducedMotion) main.postDelayed(advanceSlide, Ui.SLIDE_INTERVAL_MS);
    }

    /** Crossfades only the content; the glass picks up the new background once its blur is ready. */
    private void showSlide(HeroSlide slide, long fadeMs) {
        stage.show(slide, Ui.reducedMotion ? 0 : fadeMs);
        clock.setSlide(slide, slide.background != null && slide.background == background ? backgroundDepth : null,
                slide == backgroundSlide ? backgroundFrost : null);
        refreshHomeBackdrop();
        // Home's snapshot follows the slideshow once the new slide has settled
        snapshotLater(fadeMs + SNAPSHOT_IDLE_MS);
    }

    /**
     * Home's snapshot is copied again once Home has rested for {@code ms}, or as Glass Home goes to
     * the back before then; one copied while nothing has been drawn since is used as it is.
     */
    private void snapshotLater(long ms) {
        main.removeCallbacks(takeSnapshot);
        main.postDelayed(takeSnapshot, ms);
    }

    /**
     * The minute turned (or the time, the zone or the date changed): Home's snapshot shows the time
     * again, so that the Home button's cover never brings back the time Home was left at (an hour
     * old, after a film) only for the right one to fade in a second later. Behind another app nothing
     * else copies it again; in front, with no slideshow and no key pressed, the next copy can be
     * long in coming too, and the cover kept ready over Home shows the snapshot as it is.
     *
     * Now each copy is made without the time instead (as soon as it comes in): the cover shows the
     * clock's place empty and the capsule without its time, and the time is there once Home is.
     *
     * Only the clock and the capsule are drawn again, in software, into the snapshot itself: in each
     * one's box the stage as it lies beneath (so no old digits remain), then the view (not the time),
     * with whatever lies over the box (the tab bar, over the clock's) left as copied. The rest of the
     * frame stays as copied. A few ms a minute; never while a cover is up for a trip, or a copy is
     * being made into the frame, and only while Home is as the snapshot shows it (the same slide,
     * settled). Each box is drawn into a copy of its own first: should anything fail, the snapshot
     * stays as it was.
     */
    private boolean retimeSnapshot(boolean withTime) {
        if (isDestroyed() || HomeButtonService.tripInProgress()) return false;
        Bitmap shot = HomeSnapshot.drawable();
        Rect[] boxes = snapshotBoxes(shot);
        if (boxes == null) return false;
        Rect clockBox = boxes[0], capsuleBox = boxes[1];
        try {
            // The boxes without the time are kept too, before anything is drawn: whenever Glass Home is
            // left later, from wherever, they take the time out (see blankSnapshot)
            snapshotWithTime = false;
            Bitmap clockNone = retimed(shot, clock, new Rect(clockBox)), capsuleNone = retimed(shot, capsule, new Rect(capsuleBox));
            keepBlanks(clockNone, clockBox, capsuleNone, capsuleBox);
            Bitmap clockPatch = clockNone, capsulePatch = capsuleNone;
            if (withTime) {
                snapshotWithTime = true;
                clockPatch = retimed(shot, clock, new Rect(clockBox));
                capsulePatch = retimed(shot, capsule, new Rect(capsuleBox));
            }
            if (clockPatch == null && capsulePatch == null) return false;
            drawPatches(shot, clockPatch, clockBox, capsulePatch, capsuleBox);
            return true;
        } catch (RuntimeException | OutOfMemoryError e) {
            return false;   // the snapshot stays as it was copied
        }
    }

    /**
     * The clock's and the capsule's boxes in the snapshot (window coordinates), when Home still looks
     * as the snapshot shows it, so they can be drawn again over it; null otherwise.
     */
    private Rect[] snapshotBoxes(Bitmap shot) {
        View decor = getWindow().peekDecorView();
        if (shot == null || decor == null || shot.getWidth() != decor.getWidth() || shot.getHeight() != decor.getHeight()) return null;
        HeroSlide slide = stage.current();
        if (slide == null || slide != snapshotSlide || stage.hiddenSlide() != null || !homeAsTheHomeButtonLeavesIt()) return null;
        Rect clockBox = windowRect(clock), capsuleBox = windowRect(capsule);
        if (capsule.isLayoutRequested()) {
            // A time of another width: Glass Home out of sight lays nothing out, so the capsule is
            // measured here as its parent would (by its right edge), and drawn over both its boxes
            capsule.measure(View.MeasureSpec.makeMeasureSpec(decor.getWidth(), View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(capsule.getHeight(), View.MeasureSpec.EXACTLY));
            capsule.layout(capsule.getRight() - capsule.getMeasuredWidth(), capsule.getTop(), capsule.getRight(), capsule.getBottom());
            capsuleBox.union(windowRect(capsule));
        }
        // Kept to the snapshot, so each box and what is drawn into it are the same size
        if (!clockBox.intersect(0, 0, shot.getWidth(), shot.getHeight())) clockBox.setEmpty();
        if (!capsuleBox.intersect(0, 0, shot.getWidth(), shot.getHeight())) capsuleBox.setEmpty();
        return new Rect[] {clockBox, capsuleBox};
    }

    private void drawPatches(Bitmap shot, Bitmap clockPatch, Rect clockBox, Bitmap capsulePatch, Rect capsuleBox) {
        Canvas c = new Canvas(shot);
        Paint copy = new Paint();
        copy.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC));
        if (clockPatch != null) c.drawBitmap(clockPatch, Math.max(0, clockBox.left), Math.max(0, clockBox.top), copy);
        if (capsulePatch != null) c.drawBitmap(capsulePatch, Math.max(0, capsuleBox.left), Math.max(0, capsuleBox.top), copy);
        HomeSnapshot.redrawn();
    }

    /** The snapshot's clock and capsule boxes without the time, made while Home matched it, and for which copy. */
    private Bitmap clockBlank, capsuleBlank;
    private final Rect clockBlankAt = new Rect(), capsuleBlankAt = new Rect();
    private int blanksFor = -1;

    private void keepBlanks(Bitmap clockNone, Rect clockBox, Bitmap capsuleNone, Rect capsuleBox) {
        clockBlank = clockNone;
        capsuleBlank = capsuleNone;
        clockBlankAt.set(clockBox);
        capsuleBlankAt.set(capsuleBox);
        blanksFor = HomeSnapshot.copies;
    }

    /** A copy has come in with Home in front (it keeps its time): its boxes without the time are made now. */
    private void makeBlanks() {
        Bitmap shot = HomeSnapshot.drawable();
        Rect[] boxes = snapshotBoxes(shot);
        if (boxes == null) return;
        try {
            snapshotWithTime = false;
            keepBlanks(retimed(shot, clock, new Rect(boxes[0])), boxes[0], retimed(shot, capsule, new Rect(boxes[1])), boxes[1]);
        } catch (RuntimeException | OutOfMemoryError e) {
            // none kept: blankSnapshot can only do what retimeSnapshot can
        }
    }

    /**
     * Glass Home behind another app: no time in the snapshot, whatever Home shows by now (left from
     * Movies, a Continue Watching card, a panel or the hero, Home no longer looks as the snapshot does,
     * and the boxes kept while it did take the time out instead).
     */
    private void blankSnapshot() {
        if (retimeSnapshot(false) || isDestroyed() || HomeButtonService.tripInProgress()) return;
        Bitmap shot = HomeSnapshot.drawable();
        if (shot == null || blanksFor != HomeSnapshot.copies || (clockBlank == null && capsuleBlank == null)) return;
        try {
            drawPatches(shot, clockBlank, clockBlankAt, capsuleBlank, capsuleBlankAt);
        } catch (RuntimeException | OutOfMemoryError e) {
            // the snapshot stays as it was
        }
    }

    /**
     * {@code box} of the snapshot (window coordinates, clipped to the snapshot here) with {@code view}
     * drawn again over the stage, and what lies over it as copied; null when something other than
     * the stage lies beneath it, or something covers it whole.
     */
    private Bitmap retimed(Bitmap shot, View view, Rect box) {
        ViewGroup root = (ViewGroup) view.getParent();
        if (!shows(view) || view.getAlpha() != 1f || !box.intersect(0, 0, shot.getWidth(), shot.getHeight())) return null;
        int index = root.indexOfChild(view);
        for (int i = 0; i < root.getChildCount(); i++) {
            View other = root.getChildAt(i);
            if (i == index || other == stage || !shows(other)) continue;
            if (other == grid) {
                // Only its cells: the rows above the dock are faded out, and the dock is far below
                for (int j = 0; j < grid.getChildCount(); j++) {
                    View cell = grid.getChildAt(j);
                    if (i < index && shows(cell) && Rect.intersects(windowRect(cell), box)) return null;
                }
                continue;
            }
            Rect r = windowRect(other);
            if (Rect.intersects(r, box) && (i < index || r.contains(box))) return null;
        }
        Bitmap patch = Bitmap.createBitmap(box.width(), box.height(), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(patch);
        c.translate(-box.left, -box.top);
        c.drawBitmap(shot, 0, 0, null);
        c.clipRect(box);
        // What lies over the box stays as copied
        for (int i = index + 1; i < root.getChildCount(); i++) {
            View above = root.getChildAt(i);
            if (!shows(above)) continue;
            if (above == grid) {
                for (int j = 0; j < grid.getChildCount(); j++) if (shows(grid.getChildAt(j))) c.clipOutRect(windowRect(grid.getChildAt(j)));
            } else {
                c.clipOutRect(windowRect(above));
            }
        }
        if (root.getBackground() != null) drawAt(c, root, true);
        drawAt(c, stage, false);
        // Without the time: the clock leaves the stage beneath it, the capsule its glass and avatar
        if (snapshotWithTime) {
            drawAt(c, view, false);
        } else if (view == capsule) {
            capsule.timeHidden = true;
            try {
                drawAt(c, view, false);
            } finally {
                capsule.timeHidden = false;
            }
        } else if (view != clock) {
            drawAt(c, view, false);
        }
        return patch;
    }

    /** {@code view}, or only its background, drawn where it is on screen. */
    private static void drawAt(Canvas c, View view, boolean backgroundOnly) {
        int[] at = new int[2];
        view.getLocationInWindow(at);
        int saved = c.save();
        c.translate(at[0], at[1]);
        if (backgroundOnly) {
            view.getBackground().draw(c);
        } else {
            // A view in a layer of its own (the capsule) is drawn into one here too, then laid over what is beneath, as on screen
            if (view.getLayerType() != View.LAYER_TYPE_NONE) c.saveLayer(0, 0, view.getWidth(), view.getHeight(), null);
            view.draw(c);
        }
        c.restoreToCount(saved);
    }

    private static boolean shows(View v) {
        return v.getVisibility() == View.VISIBLE && v.getAlpha() > 0f;
    }

    private static Rect windowRect(View v) {
        int[] at = new int[2];
        v.getLocationInWindow(at);
        return new Rect(at[0], at[1], at[0] + v.getWidth(), at[1] + v.getHeight());
    }

    private void refreshHomeBackdrop() {
        HeroSlide slide = stage.current();
        if (slide == null) return;
        final int generation = ++backdropGeneration;
        // A frost made already (the background's own, the one on now, or a featured slide's made as it
        // loaded) goes on with the scene, in the same frame; only another is rendered first
        Bitmap ready = slide == backgroundSlide && backgroundSmall != null ? backgroundSmall
                : slide == homeBackdropSlide && homeBackdrop != null ? homeBackdrop : slide.frost;
        if (ready != null) {
            applyHomeBackdrop(ready, generation, slide);
            return;
        }
        worker.execute(() -> {
            Bitmap small = Backdrop.render(slide);
            small.prepareToDraw();   // onto the GPU now, not in the first frame that draws it
            main.post(() -> applyHomeBackdrop(small, generation, slide));
        });
    }

    /** The backdrop the Home glass shows now, and the slide it was made from. */
    private Bitmap homeBackdrop;
    private HeroSlide homeBackdropSlide;

    private void applyHomeBackdrop(Bitmap small, int generation, HeroSlide slide) {
        if (generation != backdropGeneration) return;
        homeBackdrop = small;
        homeBackdropSlide = slide;
        dockGlass.setBackdrop(small, screenW, screenH);
        if (menuPage == null) {
            menuGlass.setBackdrop(small, screenW, screenH);
            menuGlassOnPage = false;
        }
        tileMenu.invalidate();
        weatherGlass.setBackdrop(small, screenW, screenH);
        if (page == HOME) setBarBackdrop(small);
        if (infoPage != null && infoPage == homeRow) {
            // The details over Home's row frost Home as it is now
            infoGlass.setBackdrop(small, screenW, screenH);
            infoWindow.invalidate();
            episodesWindow.invalidate();
        }
        grid.invalidate();
        weather.invalidate();
        detail.invalidate();
    }

    /** The tab bar and the capsule sample whatever page is behind them. */
    private void setBarBackdrop(Bitmap small) {
        capsuleGlass.setBackdrop(small, screenW, screenH);
        tabGlass.setBackdrop(small, screenW, screenH);
        controlGlass.setBackdrop(small, screenW, screenH);
        panelGlass.setBackdrop(small, screenW, screenH);
        sourceGlass.setBackdrop(small, screenW, screenH);
        sourcesGlass.setBackdrop(small, screenW, screenH);
        promptGlass.setBackdrop(small, screenW, screenH);
        capsule.invalidate();
        sourceButton.invalidate();
        tabs.invalidate();
        // Open panels drew their glass with the old frost (an invalidate on one that isn't shown does nothing)
        control.invalidate();
        panel.invalidate();
        keyWindow.invalidate();
        sources.invalidate();
        prompt.invalidate();
    }

    /** Only the explicit Restart Glass Home action rechecks an automatic selection. */
    private void recheckLocation() {
        HomeLocation original = location;
        if (original.mode != HomeLocation.Mode.AUTOMATIC) return;
        pagesNet.execute(() -> {
            try {
                HomeLocation found = HomeLocation.detect();
                main.post(() -> {
                    if (isDestroyed() || isFinishing() || original != location || locationDialog != null) return;
                    if (!original.encode().equals(found.encode())) changeLocation(found);
                });
            } catch (Exception e) {
                // Keep the last good place, even when the TV restarts offline.
                main.post(() -> {
                    if (resumed && original == location) Toast.makeText(this,
                            "Location unavailable. Keeping " + original.city, Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    private void changeLocation(HomeLocation place) {
        HomeLocation previous = location;
        settings.setLocation(place);
        location = place;
        if (panel.isOpen()) refreshSettingsRows();
        if (place.sameForecast(previous) && place.label().equals(previous.label())) return;
        weather.setLocation(place);
        detail.setLocation(place);
        main.removeCallbacks(weatherRetry);
        weatherRetries = 0;
        main.removeCallbacks(weatherTick);
        if (resumed) main.post(weatherTick);
    }

    // ---- Weather ----------------------------------------------------------------------------

    /** A failed fetch is tried again a while later (WEATHER_RETRIES_MS): one retry waiting at most, and only while Home is in front (onResume fetches again). */
    private final Runnable weatherRetry = this::refreshWeather;

    private void refreshWeather() {
        main.removeCallbacks(weatherRetry);
        java.io.File keep = new java.io.File(getFilesDir(), "weather.json");
        HomeLocation place = location;
        boolean none = weather.data() == null;
        network.execute(() -> {
            // Nothing shown yet (Home just started): the last reading kept, with its time, while the new one comes
            Weather.Data kept = none ? Weather.kept(keep, place) : null;
            if (kept != null) main.post(() -> {
                if (!place.sameForecast(location) || weather.data() != null) return;
                weather.setData(kept);
                detail.setData(kept, false);
            });
            try {
                Weather.Data data = Weather.fetch(keep, place);
                main.post(() -> {
                    if (!place.sameForecast(location) || isDestroyed()) return;
                    main.removeCallbacks(weatherRetry);
                    weatherRetries = 0;
                    weather.setData(data);
                    detail.setData(data, false);
                });
            } catch (Exception e) {
                main.post(() -> {
                    if (!place.sameForecast(location) || isDestroyed()) return;
                    weather.setFailed();
                    detail.setData(weather.data(), weather.hasFailed());
                    main.removeCallbacks(weatherRetry);
                    long wait = WEATHER_RETRIES_MS[Math.min(weatherRetries++, WEATHER_RETRIES_MS.length - 1)];
                    if (resumed) main.postDelayed(weatherRetry, wait);
                });
            }
        });
    }

    /** Select on a widget: the forecast for weather and the date, the game's page, or back into the show. */
    private void openWidget(WidgetPanel.Kind kind) {
        switch (kind) {
            case GAME:
                Sports.Game g = weather.game();
                if (g != null) {
                    Set<String> installed = installedKeys();
                    showDetail(Sports.feature(g, installed, appNames(installed), true), Sports.CREDIT);
                }
                return;
            case PRAYER:
                // Everything it has is on the widget already
                return;
            default:
                openDetail();
        }
    }

    /**
     * Your teams' next game for the widgets: only their leagues are fetched, every ten minutes,
     * or every minute while one of them is playing.
     */
    private void refreshMyTeams() {
        main.removeCallbacks(teamsTick);
        teamsFetching = true;
        final List<String> teams = followedTeams();
        pagesNet.execute(() -> {
            List<Sports.Game> games = new ArrayList<>();
            for (Sports.League league : Sports.leaguesFor(teams)) {
                try {
                    games.addAll(Sports.fetch(this, league));
                } catch (Exception ignored) {
                    // that league is left out this time
                }
            }
            Sports.Game next = Sports.nextFor(games, teams);
            main.post(() -> {
                weather.setGame(next);
                teamsFetching = false;
                teamsFetchedAt = SystemClock.elapsedRealtime();
                teamsLive = next != null && next.live();
                if (!stopped) main.postDelayed(teamsTick, next != null && next.live() ? SPORTS_LIVE_MS : SPORTS_IDLE_MS);
            });
        });
    }

    private final Runnable teamsTick = this::refreshMyTeams;

    private void openDetail() {
        detail.setData(weather.data(), weather.hasFailed());
        detail.setVisibility(View.VISIBLE);
        detail.setAlpha(Ui.reducedMotion ? 1f : 0f);
        detail.animate().alpha(1f).setDuration(Ui.reducedMotion ? 0 : 200).setInterpolator(Ui.EASE).withLayer().start();
        detail.requestFocus();
    }

    private void closeDetail() {
        detail.animate().cancel();
        detail.setVisibility(View.GONE);
        weather.requestFocus();
    }

    // ---- Apps -------------------------------------------------------------------------------

    /** Tile art already decoded, by app key, with the stamp it was decoded under (worker thread only). */
    private final Map<String, CachedArt> artCache = new HashMap<>();

    private static final class CachedArt {
        final Bitmap art;
        final TileLayers layers;
        final String stamp;

        CachedArt(Bitmap art, TileLayers layers, String stamp) {
            this.art = art;
            this.layers = layers;
            this.stamp = stamp;
        }
    }

    private void loadApps() {
        loadApps(null);
    }

    /**
     * Loads the apps and their tiles' art. Art decoded before is used again while its files, the
     * app's name and its update time stay the same (see {@link ArtLoader#stamp}), so the broadcasts
     * that come as apps update (during playback, often) decode only what changed; {@code changed}
     * is the app a broadcast named, decoded again regardless, or null.
     */
    private void loadApps(String changed) {
        final int generation = ++appsGeneration;
        final int artWidth = Math.round(Ui.tileW() * Ui.FOCUS_SCALE);
        final List<String> arranged = settings.appOrder();
        final Set<String> hiddenHere = settings.hiddenApps();
        worker.execute(() -> {
            // Hidden apps are only off Home: the browse pages still offer them to watch on
            List<AppEntry> all = AppRepository.load(this, config, arranged, new HashSet<>());
            Map<String, AppEntry> everyApp = new HashMap<>();
            List<AppEntry> apps = new ArrayList<>();
            for (AppEntry app : all) {
                everyApp.put(app.key, app);
                if (!hiddenHere.contains(app.key)) apps.add(app);
            }
            // The app a broadcast was about is decoded again whatever its stamp says
            if (changed != null) artCache.remove(changed);
            for (AppEntry app : apps) {
                String stamp = ArtLoader.stamp(this, app, artWidth);
                CachedArt cached = artCache.get(app.key);
                if (cached != null && cached.stamp.equals(stamp)) {
                    app.layers = cached.layers;
                    app.art = cached.art;
                    continue;
                }
                // A layered tile never draws the flat picture: only apps without layers decode one
                app.layers = ArtLoader.loadLayers(this, app, artWidth);
                app.art = app.layers == null ? ArtLoader.load(this, app, artWidth) : null;
                artCache.put(app.key, new CachedArt(app.art, app.layers, stamp));
            }
            // Gone apps' art goes (never recycled: a tile still bound may be drawing it); hidden ones' stays
            artCache.keySet().retainAll(everyApp.keySet());
            main.post(() -> {
                if (generation != appsGeneration) return;
                // Not under a tile being moved (the order loaded would undo the move): once it is put down
                if (moving != null) {
                    reloadAfterMove = true;
                    return;
                }
                // Rearranged or hidden meanwhile: this load's order is out of date
                if (!arranged.equals(settings.appOrder()) || !hiddenHere.equals(settings.hiddenApps())) {
                    loadApps();
                    return;
                }
                if (tileMenu.isOpen() || adapter.menuKey() != null) {
                    closeTileMenu(false, false);
                    selectArmed = false;   // a press begun on the menu is no press on the tile
                }
                installed = everyApp;
                boolean wasInGrid = zone() == Zone.GRID;
                // Focus elsewhere (Continue Watching's row, the hero): the row of apps in the dock stays there through
                // the reload. Rebuilt with no tile focused, the grid went back to its first row, and the Continue
                // Watching row, hung beneath the last, was pushed half off the screen (an app updated meanwhile).
                int docked = focusedPosition() == RecyclerView.NO_POSITION ? dockedRowStart() : RecyclerView.NO_POSITION;
                adapter.setApps(apps);
                if (docked != RecyclerView.NO_POSITION && !apps.isEmpty()) {
                    int lastRow = (apps.size() - 1) / Ui.COLUMNS * Ui.COLUMNS;
                    // The Continue Watching row hangs beneath the last row of apps, wherever that is now
                    int row = zone() == Zone.HOME_ROW || homeLift > 0f ? lastRow : Math.min(docked, lastRow);
                    layoutManager.scrollToPositionWithOffset(row, 0);
                }
                // If the remembered app is gone, or its row got shorter, land on the nearest one
                int index = lastFocusedKey == null ? -1 : adapter.indexOf(lastFocusedKey);
                lastFocused = index >= 0 ? index : Math.max(0, Math.min(lastFocused, apps.size() - 1));
                lastDockColumn = Math.max(0, Math.min(lastDockColumn, Math.min(Ui.COLUMNS, apps.size()) - 1));
                presentedKey = null;
                if (prompt.isOpen()) {
                    if (!apps.isEmpty()) present(adapter.get(lastFocused));
                } else if (wasInGrid || lastZone == Zone.GRID) {
                    focusGrid(lastFocused);
                } else if (!apps.isEmpty()) {
                    present(adapter.get(lastFocused));
                }
            });
        });
    }

    private void launch(AppEntry app) {
        openedFromRow = false;
        // Some of Amazon's screens pass through its launcher on their way up; that is not the Home button
        HomeButtonService.opening(app.key);
        try {
            startActivity(app.launchIntent, openingAnimation());
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(this, app.label + " couldn't be opened", Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * An app opens with a short fade over Home, which holds still beneath it: no copy of the tile
     * is drawn first, and nothing is scaled while the app starts (it stuttered on the TV).
     */
    private Bundle openingAnimation() {
        if (Ui.reducedMotion) return ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle();
        return ActivityOptions.makeCustomAnimation(this, R.anim.app_enter, R.anim.app_exit).toBundle();
    }

    /** Opens an app by its key, if it is installed. */
    private void launch(String key) {
        AppEntry app = installed.get(key);
        if (app != null) launch(app);
    }

    private Set<String> installedKeys() {
        return new HashSet<>(installed.keySet());
    }

    private static Map<String, String> appNames(Set<String> keys) {
        Map<String, String> names = new HashMap<>();
        for (String k : keys) names.put(k, Brand.of(k, k).name);
        return names;
    }

    // ---- Tabs and browse pages ----------------------------------------------------------------

    private ShelfPage currentPage() {
        return page == HOME ? null : pages[page];
    }

    /** Moves the tab selection; the page follows once the selection rests (or at once). */
    private void selectTab(int index, boolean dwell) {
        tabs.select(index);
        main.removeCallbacks(commitTab);
        if (dwell && !Ui.reducedMotion) main.postDelayed(commitTab, Ui.TAB_DWELL_MS);
        else commitTab.run();
    }

    /** Applies a tab change that is still waiting out its dwell. */
    private void flushTab() {
        main.removeCallbacks(commitTab);
        if (tabs.selected() != page) showPage(tabs.selected(), false);
    }

    /** The Home button from another tab: straight to Home, the tab and the bar already in place, nothing fading. */
    private void showHomeAtOnce() {
        main.removeCallbacks(commitTab);
        tabs.select(HOME, false);
        showPage(HOME, true);
        setBarHidden(false, true);
    }

    private void showPage(int p, boolean atOnce) {
        main.removeCallbacks(commitTab);
        if (p == page) return;
        int old = page;
        page = p;
        // Back towards Home a page fades away over what is beneath for longer: its first frames go on
        // readying the page to be blended, and a short fade then reads as a cut
        long fade = Ui.reducedMotion || atOnce ? 0 : p < old ? Ui.PAGE_BACK_FADE_MS : Ui.PAGE_FADE_MS;
        // Each page covers the whole screen, the browse pages over Home in tab order. Only what lies
        // over the other fades (the new page in over the old, or the old out over the new) while the
        // one beneath stays as it is, so the screen never dims towards black on the way and only one
        // page at a time is blended.
        for (int q = HOME; q <= SPORTS; q++) {
            if (q == p) continue;
            for (View v : pageViews(q)) {
                if (v.getVisibility() != View.VISIBLE) continue;
                if (q > p) fadeOut(v, fade);
                else hideAfter(v, fade);
            }
        }
        for (View v : pageViews(p)) fadeIn(v, p > old ? fade : 0);
        if (old == HOME) {
            // Covered by a page: Home settles back down beneath it, its row hidden (focus comes back to the row by Down from the tabs)
            main.postDelayed(() -> {
                if (page == HOME) return;
                animateLift(0f, true);
                homeRow.setVisibility(View.GONE);
            }, fade);
        } else if (p == HOME) {
            homeRow.setVisibility(homeRowCards() ? View.VISIBLE : View.GONE);
            // Back before the page's settle ran: the fade-in showed the clock and widgets in full, but Home is still up
            if (homeLift > 0f) applyLift(homeLift);
            placeHomeRow();
        }
        setBarHidden(false, atOnce);
        main.removeCallbacks(sportsTick);
        if (p == HOME) {
            main.removeCallbacks(advanceSlide);
            scheduleSlides();
            refreshHomeBackdrop();
            // FirePlayer's list changed (or artwork was owed) while another page was in front: Home's row catches up.
            // Not on the Home button's way back, before onResume: resumeRefresh and onResume see to it then.
            if (resumed && wantsContinue(HOME)) {
                if (continueStale) refreshContinue();
                else if (continueArtOwed) lookUpContinueArt(continueLists.all());
            }
        } else {
            main.removeCallbacks(advanceSlide);   // Home's slideshow rests while it is covered
            ShelfPage sp = pages[p];
            // At once, loading or not: the bar never keeps the frost of the page it came from
            setBarBackdrop(sp.barBackdrop());
            if (!sp.hasModel() || sp.age() > (p == SPORTS ? SPORTS_LIVE_MS : CATALOG_REFRESH_MS)) loadPage(p);
            else if (p == SPORTS) scheduleSports();
            if (wantsContinue(p)) refreshContinue();
        }
    }

    /**
     * Page fades run through GPU layers: each view is drawn once and then only blended, where a
     * translucent view would otherwise be drawn into a buffer of its own on every frame.
     */
    private static void fadeIn(View v, long ms) {
        v.animate().cancel();
        if (v.getVisibility() != View.VISIBLE) {
            v.setAlpha(ms > 0 ? 0f : 1f);
            v.setVisibility(View.VISIBLE);
        }
        if (ms > 0) v.animate().alpha(1f).setDuration(ms).setInterpolator(Ui.EASE).withLayer().withEndAction(null).start();
        else v.setAlpha(1f);
    }

    private static void fadeOut(View v, long ms) {
        v.animate().cancel();
        if (ms <= 0) {
            v.setVisibility(View.GONE);
            return;
        }
        v.animate().alpha(0f).setDuration(ms).setInterpolator(Ui.EASE).withLayer().withEndAction(() -> v.setVisibility(View.GONE)).start();
    }

    /**
     * Leaves a page as it is, beneath the one fading in over it, and takes it away once that one
     * covers it: an animation of nothing and without a layer, for its end (a cancelled one has none).
     */
    private static void hideAfter(View v, long ms) {
        v.animate().cancel();
        if (ms <= 0) {
            v.setVisibility(View.GONE);
            return;
        }
        v.animate().alpha(v.getAlpha()).setDuration(ms).withEndAction(() -> v.setVisibility(View.GONE)).start();
    }

    /** What page {@code p} is on screen: Home's hero, widgets and apps, or a browse page. */
    private View[] pageViews(int p) {
        return p == HOME ? new View[] {stage, clock, weather, grid} : new View[] {pages[p]};
    }

    /** Loads (or refreshes) a browse page off the main thread; a page keeps its old content if this fails. */
    private void loadPage(int p) {
        ShelfPage sp = pages[p];
        final int generation = ++pageGeneration[p];
        final Set<String> installed = installedKeys();
        if (p != SPORTS && config.tmdbApiKey.isEmpty()) {
            sp.setMessage(sp.name + " needs a TMDB API key: add one in Home Screen settings");
            return;
        }
        if (!sp.hasModel()) sp.setMessage("Loading " + sp.name + "…");
        pagesNet.execute(() -> {
            PageModel model;
            try {
                if (p == SPORTS) {
                    Map<Sports.League, List<Sports.Game>> games = new java.util.LinkedHashMap<>();
                    for (Sports.League league : Sports.leaguesToShow(followedTeams())) {
                        try {
                            games.put(league, Sports.fetch(this, league));
                        } catch (Exception e) {
                            games.put(league, new ArrayList<>());
                        }
                    }
                    model = Sports.page(games, followedTeams(), installed, appNames(installed));
                    if (model.hero.isEmpty() && model.shelves.isEmpty()) throw new java.io.IOException("no games");
                    List<Sports.Game> all = new ArrayList<>();
                    for (List<Sports.Game> l : games.values()) all.addAll(l);
                    Sports.Game next = Sports.nextFor(all, followedTeams());
                    main.post(() -> weather.setGame(next));
                } else {
                    model = Catalog.page(new Tmdb(this, config.tmdbApiKey), p == TV, installed);
                }
            } catch (Exception e) {
                main.post(() -> {
                    if (generation == pageGeneration[p] && !sp.hasModel()) {
                        sp.setMessage(sp.name + " couldn't load. Check the internet connection.");
                    }
                    if (p == SPORTS) scheduleSports();
                });
                return;
            }
            final PageModel ready = model;
            main.post(() -> {
                if (generation != pageGeneration[p]) return;
                sp.setModel(ready);
                if (p == SPORTS) scheduleSports();
            });
        });
    }

    /** Live games refresh every minute while Sports is on screen; otherwise every ten. */
    private void scheduleSports() {
        main.removeCallbacks(sportsTick);
        if (page != SPORTS || !resumed) return;
        boolean live = false;
        PageModel m = pages[SPORTS].model();
        if (m != null) {
            for (PageModel.Shelf s : m.shelves) for (PageModel.Card c : s.cards) live |= c.game != null && c.game.live();
        }
        main.postDelayed(sportsTick, live ? SPORTS_LIVE_MS : SPORTS_IDLE_MS);
    }

    // ---- Continue Watching ------------------------------------------------------------------

    private static boolean isContinuePage(int p) {
        return p == MOVIES || p == TV;
    }

    /** Pages showing FirePlayer's Continue Watching: Movies, TV Shows, and Home unless its row is switched off. */
    private boolean wantsContinue(int p) {
        return isContinuePage(p) || (p == HOME && settings.homeContinue());
    }

    /**
     * Asks FirePlayer for its Continue Watching (off the main thread: it is another app) and puts
     * it atop Movies and TV Shows and in Home's row, then looks up the artwork of entries new to it. Asked when
     * Movies or TV Shows is opened or comes back, when FirePlayer says it changed, and when Home comes back only if
     * FirePlayer said so meanwhile (or after a title was resumed); not otherwise, as asking starts FirePlayer if it
     * isn't running, and this TV is short of memory.
     */
    private void refreshContinue() {
        refreshContinue(false);
    }

    private void refreshContinue(boolean retry) {
        final int generation = ++continueGeneration;
        continueArtTries = 0;
        continueStale = false;
        continueNoticed = false;
        continueAskedAt = SystemClock.uptimeMillis();
        main.removeCallbacks(continueRetry);
        // A notice still settling is answered by this ask (it reads the list as it is now); a later one asks again
        main.removeCallbacks(continueChanged);
        if (!retry) continueRetries = 0;
        continueWatcher.watch();   // FirePlayer may have come since it was last tried
        String profile = settings.fireplayerProfile();
        runOff(worker, () -> {
            ContinueWatching.Lists lists = ContinueWatching.query(this, profile);
            // Another profile's empty list: FirePlayer still lists it, or it was deleted there (let go of below)
            List<ContinueWatching.Profile> listed = lists != null && lists.profileUnconfirmed() ? ContinueWatching.profiles(this) : null;
            main.post(() -> {
                if (generation != continueGeneration || isDestroyed()) return;
                // The query chose the FirePlayer, and FirePlayer the profile: their list is the one watched (a compare, as a rule)
                if (lists != null) continueWatcher.answered(lists.profile);
                else continueWatcher.follow();
                if (lists == null) {
                    // No answer: the row keeps what it had, and FirePlayer is asked again
                    continueStale = true;
                    if (continueRetries++ < CONTINUE_RETRIES) main.postDelayed(continueRetry, CONTINUE_RETRY_MS);
                    return;
                }
                continueRetries = 0;
                if (listed != null) fireplayerProfilesAnswered(listed);
                showContinue(lists);
                lookUpContinueArt(lists.all());
            });
        });
    }

    /** Runs {@code task} on {@code pool}, unless Glass Home is closing. */
    private void runOff(ExecutorService pool, Runnable task) {
        if (isDestroyed() || pool.isShutdown()) return;
        try {
            pool.execute(task);
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // closing
        }
    }

    private void showContinue(ContinueWatching.Lists lists) {
        if (menuPage != null) {
            // Its card gone from FirePlayer meanwhile, or moved from under the menu: the menu goes
            boolean home = menuPage == homeRow;
            int was = indexOf(continueRow(continueLists, menuItem, home), menuItem.id);
            if (indexOf(continueRow(lists, menuItem, home), menuItem.id) != was) closeTileMenu(true, false);
        }
        continueLists = lists;
        if (infoItem != null) {
            // The details stay open whatever comes; their entry, if still there, with where it was left now
            for (ContinueWatching.Item i : lists.all()) {
                if (i.id.equals(infoItem.id) && i.episode == infoItem.episode) {
                    infoItem = i;
                    infoWindow.setItem(i);
                    episodesWindow.setItem(i);
                    break;
                }
            }
        }
        pages[MOVIES].setTopShelf(continueShelf(tabItems(lists, false)));
        pages[TV].setTopShelf(continueShelf(tabItems(lists, true)));
        showHomeRow();
    }

    private List<ContinueWatching.Item> continueRow(ContinueWatching.Lists lists, ContinueWatching.Item item, boolean home) {
        return home ? homeItems(lists) : tabItems(lists, item.episode);
    }

    /** Home's row: FirePlayer Home's, one card per title. */
    private List<ContinueWatching.Item> homeItems(ContinueWatching.Lists lists) {
        return ContinueWatching.forHome(onePerTitle(lists.home));
    }

    /**
     * The Movies tab's row (with {@code shows}, TV Shows'): FirePlayer's Movies (TV Shows) page's, in its order; from an
     * older FirePlayer, the films (shows) of Home's. One card per title.
     */
    private List<ContinueWatching.Item> tabItems(ContinueWatching.Lists lists, boolean shows) {
        return ContinueWatching.of(onePerTitle(lists.tab(shows)), shows);
    }

    /** One card per TMDB title: the copy (or the show's episode) watched last (see ContinueWatching.onePerTitle). */
    private List<ContinueWatching.Item> onePerTitle(List<ContinueWatching.Item> items) {
        return ContinueWatching.onePerTitle(items, this::titleKey);
    }

    /**
     * The TMDB title an entry is: the id FirePlayer matched it to, or the one Glass Home found by its name; else (not
     * found, no TMDB key) its name, in letters and digits only, and its year.
     */
    private String titleKey(ContinueWatching.Item item) {
        String kind = item.episode ? "tv/" : "movie/";
        long id = item.tmdbId > 0 ? item.tmdbId : continueTmdb.getOrDefault(item.artKey(), 0L);
        if (id > 0) return kind + id;
        String name = item.title == null ? "" : item.title.toLowerCase(java.util.Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
        return kind + "?" + name + (item.year > 0 ? "|" + item.year : "");
    }

    /** TMDB ids found by name for entries FirePlayer sent without one, by their art key. Main thread. */
    private final Map<String, Long> continueTmdb = new HashMap<>();

    /** Home's row: films and shows together, one card per show; gone (and nothing peeks) when there's none or it's off. */
    private void showHomeRow() {
        PageModel.Shelf s = settings.homeContinue() ? continueShelf(homeItems(continueLists)) : null;
        // As Movies and TV Shows are fed: focus stays with its card when FirePlayer reorders, a removed card's gap closes
        homeRow.setTopShelf(s);
        if (s == null && (zone() == Zone.HOME_ROW || homeLift > 0f || homeZone == Zone.HOME_ROW)) {
            boolean there = zone() == Zone.HOME_ROW;
            leaveHomeRow(false);
            if (there) focusGrid(lastFocused);
        }
        homeRow.setVisibility(s == null || page != HOME ? View.GONE : View.VISIBLE);
        placeHomeRow();
    }

    /** A Continue Watching row of {@code items}; null if there are none. */
    private PageModel.Shelf continueShelf(List<ContinueWatching.Item> items) {
        if (items.isEmpty()) return null;
        PageModel.Shelf s = new PageModel.Shelf("Continue Watching", PageModel.Style.CONTINUE);
        for (ContinueWatching.Item item : items) {
            PageModel.Card c = new PageModel.Card();
            c.id = item.id;
            c.title = item.title;
            c.subtitle = item.caption();
            c.progress = item.progress();
            String art = continueArt.get(item.artKey());
            c.imageUrl = art == null || art.isEmpty() ? null : art;
            c.ref = item;
            s.cards.add(c);
        }
        return s;
    }

    /**
     * The backdrops of entries not seen before, from TMDB by their ids, or by their names where
     * FirePlayer sent without one (no TMDB key there, TMDB not sure, an older FirePlayer); the rows take
     * them as they come.
     */
    private void lookUpContinueArt(List<ContinueWatching.Item> items) {
        if (config.tmdbApiKey.isEmpty()) return;
        continueArtOwed = false;
        List<ContinueWatching.Item> missing = new ArrayList<>();
        for (ContinueWatching.Item item : items) {
            String key = item.artKey();
            if (!continueArt.containsKey(key) && continueArtPending.add(key)) missing.add(item);
        }
        if (missing.isEmpty()) return;
        runOff(pagesNet, () -> {
            Tmdb tmdb = new Tmdb(this, config.tmdbApiKey);
            Map<String, String> found = new HashMap<>();
            Map<String, Long> ids = new HashMap<>();
            boolean missed = false;
            for (ContinueWatching.Item item : missing) {
                try {
                    Tmdb.Title t = item.tmdbId > 0 ? tmdb.byId(item.tmdbId, item.episode)
                            : tmdb.find(item.title, item.year, item.episode);
                    String url = t == null ? null : t.backdropUrl("w780");
                    // Found by name: its TMDB id groups its copies (see titleKey)
                    if (t != null && item.tmdbId <= 0 && t.id > 0) ids.put(item.artKey(), t.id);
                    // No artwork, or nothing by exactly its name: a title card, without asking again each time
                    found.put(item.artKey(), url == null ? "" : url);
                } catch (java.io.IOException e) {
                    // TMDB has no such title: a title card, without asking again each time
                    if (String.valueOf(e.getMessage()).startsWith("HTTP 404")) found.put(item.artKey(), "");
                    // No network, or TMDB busy: asked again shortly (below). A refused token is not asked again on its own
                    else if (!(e instanceof Net.HttpError) || ((Net.HttpError) e).code >= 500
                            || ((Net.HttpError) e).code == 408 || ((Net.HttpError) e).code == 429) missed = true;
                } catch (Exception ignored) {
                    missed = true;
                }
            }
            boolean again = missed;
            main.post(() -> {
                for (ContinueWatching.Item item : missing) continueArtPending.remove(item.artKey());
                continueArt.putAll(found);
                continueTmdb.putAll(ids);
                if (!found.isEmpty()) showContinue(continueLists);
                // A card left on its title card for want of the network gets its picture once it is back: 5 s, 10 s,
                // 20 s ... up to 2 minutes apart, then every 10 minutes while it is shown; from the start on each refresh
                if (again) {
                    main.removeCallbacks(continueArtRetry);
                    long wait = continueArtTries < 8 ? Math.min(120_000L, 5_000L << continueArtTries) : 600_000L;
                    continueArtTries = Math.min(continueArtTries + 1, 8);
                    main.postDelayed(continueArtRetry, wait);
                    continueArtRetryPosted = true;
                } else if (!continueArtRetryPosted) {
                    continueArtTries = 0;
                }
            });
        });
    }

    /** Select on a Continue Watching card: FirePlayer's player, where it was left. */
    private void resumeContinue(ContinueWatching.Item item) {
        continueStale = true;   // where it was left changes as it plays
        continueNoticed = true;
        openedFromRow = page == HOME && homeRow.isFocused();
        HomeButtonService.opening(FirePlayer.current());
        try {
            startActivity(ContinueWatching.resumeIntent(item.id, continueLists.profile), openingAnimation());
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(this, "FirePlayer couldn't be opened", Toast.LENGTH_SHORT).show();
        }
    }

    /** Remove: the card goes at once (its row closes the gap), and FirePlayer is told. */
    private void removeContinue(ContinueWatching.Item item) {
        // Every copy of the title goes: the card stands for all of them, and an older one would come up in its place
        String title = titleKey(item);
        Set<String> gone = new LinkedHashSet<>();
        for (ContinueWatching.Item i : continueLists.all()) if (i.id.equals(item.id) || titleKey(i).equals(title)) gone.add(i.id);
        gone.add(item.id);
        continueGeneration++;   // an answer on its way from before this would bring the card back
        String profile = continueLists.profile;   // the profile the cards came from
        showContinue(continueLists.without(gone));
        runOff(worker, () -> {
            for (String id : gone) ContinueWatching.delete(this, id, profile);
        });
    }

    private static int indexOf(List<ContinueWatching.Item> items, String id) {
        for (int i = 0; i < items.size(); i++) if (items.get(i).id.equals(id)) return i;
        return -1;
    }

    /** Where the card under focus is: Home's Continue Watching row, or the page shown. */
    private ShelfPage cardPage() {
        return page == HOME && homeRow.isFocused() ? homeRow : currentPage();
    }

    // ---- Home's Continue Watching row -------------------------------------------------------

    /** Whether Home has its row to go down to. */
    private boolean homeRowShown() {
        return homeRowHasCards();
    }

    private boolean homeRowHasCards() {
        return homeRow != null && homeRow.getVisibility() == View.VISIBLE && homeRowCards();
    }

    private boolean homeRowCards() {
        return homeRow != null && homeRow.hasModel() && homeRow.shelfCount() > 0;
    }

    /**
     * The row hangs beneath the last row of apps: its title and the tops of its cards peek under the dock while that
     * row is in it, as the next row of apps does; further up the apps, it is below the screen.
     */
    private void placeHomeRow() {
        if (homeRow == null || homeRow.getVisibility() != View.VISIBLE) return;
        int count = adapter.getItemCount();
        // Where the last row of apps is, from any row laid out (the last one may be recycled mid-scroll)
        View cell = grid.getChildCount() == 0 ? null : grid.getChildAt(0);
        int at = cell == null ? RecyclerView.NO_POSITION : grid.getChildAdapterPosition(cell);
        float y;
        if (count == 0 || at == RecyclerView.NO_POSITION) {
            y = 2 * screenH;
        } else {
            float lastTop = cell.getTop() + ((count - 1) / Ui.COLUMNS - at / Ui.COLUMNS) * (float) Ui.px(Ui.ROW_PITCH);
            y = grid.getTop() + lastTop + Ui.px(Ui.DOCK_BOTTOM - Ui.DOCK_ROW_TOP + 4) - ShelfPage.embeddedTitleTop()
                    + grid.getTranslationY() + Ui.px(HOME_ROW_ROOM) * homeLift;
        }
        if (homeRow.getTranslationY() != y) homeRow.setTranslationY(y);
    }

    /** Down from the last row of apps: Home moves up, the background dims, the clock and widgets go, the first card has focus. */
    private void enterHomeRow(boolean fromApps) {
        if (fromApps) homeRow.resetShelf();
        homeRow.requestFocus();
        lastZone = Zone.HOME_ROW;
        homeZone = Zone.HOME_ROW;
        setBarHidden(true);
        animateLift(1f, false);
    }

    /** Back on the row (from the tabs, or Glass Home coming back). */
    private void focusHomeRow() {
        if (!homeRowHasCards()) {
            homeZone = Zone.GRID;
            focusGrid(lastFocused);
            return;
        }
        enterHomeRow(false);
    }

    /** Home settles back down onto its apps (focus is moved by the caller). */
    private void leaveHomeRow(boolean animate) {
        if (homeZone == Zone.HOME_ROW) homeZone = Zone.GRID;
        if (lastZone == Zone.HOME_ROW) lastZone = Zone.GRID;
        if (page == HOME) setBarHidden(false, !animate);
        animateLift(0f, !animate);
    }

    private void animateLift(float to, boolean atOnce) {
        homeLiftTarget = to;
        if (liftAnim != null) liftAnim.cancel();
        if (atOnce || Ui.reducedMotion || homeLift == to) {
            applyLift(to);
            return;
        }
        liftAnim = ValueAnimator.ofFloat(homeLift, to);
        liftAnim.setDuration(Ui.SCROLL_MS);
        liftAnim.setInterpolator(Ui.EASE);
        liftAnim.addUpdateListener(a -> applyLift((float) a.getAnimatedValue()));
        liftAnim.start();
    }

    private void applyLift(float t) {
        homeLift = t;
        float dy = -Ui.px(HOME_LIFT) * t;
        grid.setTranslationY(dy);
        clock.setTranslationY(dy);
        clock.setAlpha(1f - t);
        weather.setTranslationY(dy);
        weather.setAlpha(1f - t);
        homeDim.setAlpha(HOME_DIM * t);
        dock.dim = HOME_DIM * t;
        grid.invalidate();
        placeHomeRow();
    }

    /** How far Home is moved up for its Continue Watching row, 0 to 1 (tests). */
    float homeLift() {
        return homeLift;
    }

    /** How much of the clock shows (tests): none with Home moved up to its row. */
    float clockAlpha() {
        return clock.getAlpha();
    }

    ShelfPage homeRow() {
        return homeRow;
    }

    /** How many apps the grid holds (tests). */
    int appCount() {
        return adapter.getItemCount();
    }

    /** The Continue Watching entry under focus on the page shown, or null. */
    private ContinueWatching.Item focusedContinueItem() {
        ShelfPage sp = cardPage();
        PageModel.Card card = sp == null ? null : sp.focusedCard();
        return card != null && card.ref instanceof ContinueWatching.Item ? (ContinueWatching.Item) card.ref : null;
    }

    /**
     * Held Select on a Continue Watching card: the same glass card as a tile's, unfolding under it,
     * with Resume, Details and Remove. The card keeps focus and the rest of the page dims back.
     */
    private void openCardMenu() {
        ShelfPage sp = cardPage();
        ContinueWatching.Item item = focusedContinueItem();
        android.graphics.RectF card = new android.graphics.RectF();
        if (item == null || !sp.focusedCardBounds(card)) return;
        // Home's row sits wherever Home has moved it; a page fills the screen
        if (sp == homeRow) card.offset(0, homeRow.getTop() + homeRow.getTranslationY());
        tileMenuShownAt = SystemClock.uptimeMillis();
        menuArmed = false;
        menuPage = sp;
        menuItem = item;
        sp.setMenuOpen(true, true);
        if (sp != homeRow) {
            // Its glass frosts the page behind it, not Home (until a tile's menu opens on Home again)
            menuGlass.setBackdrop(sp.sceneBackdrop(), screenW, screenH);
            menuGlassOnPage = true;
        } else {
            if (menuGlassOnPage && homeBackdrop != null) menuGlass.setBackdrop(homeBackdrop, screenW, screenH);
            menuGlassOnPage = false;
        }
        // Remove, the one that can't be undone, last
        tileMenu.show(card.centerX(), card.top, card.bottom, card.width(), new String[] {"Resume", "Details", "Remove"}, new Runnable[] {
                () -> {
                    closeTileMenu(true, false);
                    resumeContinue(item);
                },
                () -> {
                    closeTileMenu(true, false);
                    openInfo(sp, item);
                },
                () -> {
                    closeTileMenu(true, false);
                    removeContinue(item);
                }});
    }

    // ---- A Continue Watching title's details and episodes ------------------------------------

    private static final String TMDB_UNREACHABLE = "Couldn't reach TMDB just now.";
    private static final String TMDB_NO_TOKEN = "More details need a TMDB API key: add one in Home Screen settings.";

    /**
     * Details, on a Continue Watching card's menu: the details window comes in over the card (which keeps focus
     * beneath it, raised for the way back) with what the card knows, and fills in from TMDB. For a show FirePlayer can
     * list, its episodes are asked for now, once, for "This episode" and the Episodes window both.
     */
    private void openInfo(ShelfPage sp, ContinueWatching.Item item) {
        final int generation = ++infoGeneration;
        infoPage = sp;
        infoItem = item;
        infoShowName = item.title;
        infoEpisodes = null;
        infoEpisodesAsking = false;
        infoTmdbEpisodeAsked = false;
        // Its glass frosts what it opened over: Home as it is (kept so, see applyHomeBackdrop), or the page
        infoGlass.setBackdrop(sp == homeRow ? homeBackdrop : sp.sceneBackdrop(), screenW, screenH);
        episodesWindow.disappear(0);
        infoWindow.show(item, item.listsEpisodes);
        infoWindow.appear(200);
        loadAbout(generation, item);
        if (item.listsEpisodes) loadEpisodes(generation, item);
        else if (item.episode) loadTmdbEpisode(generation, item);
    }

    /** The film's or show's TMDB id: FirePlayer's, else the title TMDB has by exactly its name (0 for none). */
    private static long tmdbIdOf(Tmdb tmdb, ContinueWatching.Item item) throws Exception {
        if (item.tmdbId > 0) return item.tmdbId;
        Tmdb.Title t = tmdb.find(item.title, item.year, item.episode);
        return t == null ? 0 : t.id;
    }

    /** What TMDB says of it (the same answer the card's artwork came from, so usually cached), or why there's nothing. */
    private void loadAbout(int generation, ContinueWatching.Item item) {
        if (config.tmdbApiKey.isEmpty()) {
            infoWindow.setStatus(TMDB_NO_TOKEN);
            return;
        }
        String none = "TMDB has no details for this " + (item.episode ? "show." : "film.");
        runOff(pagesNet, () -> {
            Tmdb.About about = null;
            String why = null;
            try {
                Tmdb tmdb = new Tmdb(this, config.tmdbApiKey);
                long id = tmdbIdOf(tmdb, item);
                if (id > 0) about = tmdb.about(id, item.episode);
                if (about == null) why = none;
            } catch (Net.HttpError e) {
                why = e.code == 404 ? none : TMDB_UNREACHABLE;
            } catch (Exception e) {
                why = TMDB_UNREACHABLE;
            }
            Tmdb.About found = about;
            String status = why;
            main.post(() -> {
                if (generation != infoGeneration || isDestroyed()) return;
                if (found == null) {
                    infoWindow.setStatus(status);
                    return;
                }
                infoWindow.setAbout(found);
                infoShowName = found.name;
                episodesWindow.setShowName(found.name);
            });
        });
    }

    /**
     * The show's episodes from FirePlayer (only for one it said it can list): the one it was left on goes on "This
     * episode", and the list is kept for the Episodes window. Without that one, TMDB's is asked for instead.
     */
    private void loadEpisodes(int generation, ContinueWatching.Item item) {
        infoEpisodesAsking = true;
        String profile = continueLists.profile;
        runOff(episodeCalls, () -> {
            List<ContinueWatching.Episode> list = ContinueWatching.episodes(this, item.id, profile);
            main.post(() -> {
                if (generation != infoGeneration || isDestroyed()) return;
                infoEpisodesAsking = false;
                infoEpisodes = list;
                ContinueWatching.Episode its = ContinueWatching.itsEpisode(list, infoItem);
                if (its != null) infoWindow.setEpisode(its);
                else loadTmdbEpisode(generation, infoItem);
                if (episodesWindow.isOpen()) {
                    if (list != null) episodesWindow.setEpisodes(list);
                    else episodesWindow.setFailed();
                }
            });
        });
    }

    /**
     * The episode it was left on as TMDB has it, for "This episode" when FirePlayer can't say (an older one, or its
     * list lacks it). Anything failing leaves the card with what the entry says of it.
     */
    private void loadTmdbEpisode(int generation, ContinueWatching.Item item) {
        if (infoTmdbEpisodeAsked || config.tmdbApiKey.isEmpty() || item == null || item.season <= 0 || item.number <= 0) return;
        infoTmdbEpisodeAsked = true;
        runOff(pagesNet, () -> {
            ContinueWatching.Episode found = null;
            try {
                Tmdb tmdb = new Tmdb(this, config.tmdbApiKey);
                long id = tmdbIdOf(tmdb, item);
                for (Tmdb.Episode e : id > 0 ? tmdb.season(id, item.season) : new ArrayList<Tmdb.Episode>()) {
                    if (e.number == item.number) {
                        found = ContinueWatching.fromTmdb(e);
                        break;
                    }
                }
            } catch (Exception ignored) {
                // the card keeps what the entry says of it
            }
            ContinueWatching.Episode e = found;
            if (e == null) return;
            main.post(() -> {
                // FirePlayer's own, should it have come meanwhile, stays
                if (generation != infoGeneration || isDestroyed() || infoWindow.hasListedEpisode()) return;
                infoWindow.setEpisode(e);
            });
        });
    }

    /** Resume, in the details: they go at once, focus is the card's again, and FirePlayer plays on where it was left. */
    private void resumeFromInfo() {
        ContinueWatching.Item item = infoItem;
        if (item == null) return;
        closeInfo(false);
        resumeContinue(item);
    }

    /** Episodes, in the details: the episodes window takes their place, from FirePlayer's list if it came. */
    private void openEpisodes() {
        ContinueWatching.Item item = infoItem;
        if (item == null || !item.listsEpisodes) return;
        episodesWindow.open(infoShowName, item);
        episodesWindow.replace(infoWindow, 120, 180);
        if (infoEpisodes != null) episodesWindow.setEpisodes(infoEpisodes);
        else if (!infoEpisodesAsking) loadEpisodes(infoGeneration, item);
    }

    /** Select on the episodes window's "Couldn't get…": FirePlayer is asked again. */
    private void retryEpisodes() {
        if (infoItem == null) return;
        episodesWindow.setLoading();
        if (!infoEpisodesAsking) loadEpisodes(infoGeneration, infoItem);
    }

    /** Back from the episodes: the details again, Episodes focused. */
    private void closeEpisodes() {
        infoWindow.setButton(1);
        infoWindow.replace(episodesWindow, 120, 180);
    }

    /**
     * An episode chosen: both windows go at once and focus is the card's again. The one FirePlayer marks as the one the
     * show was left on resumes where it was left; any other plays in FirePlayer from where it left that one (else its
     * start).
     */
    private void playEpisode(ContinueWatching.Episode episode) {
        ContinueWatching.Item item = infoItem;
        ShelfPage from = infoPage;
        if (item == null) return;
        closeInfo(false);
        if (ContinueWatching.resumes(episode)) {
            resumeContinue(item);
            return;
        }
        continueStale = true;   // the show's entry moves to this episode once it has played a while
        continueNoticed = true;
        openedFromRow = from == homeRow && page == HOME;
        HomeButtonService.opening(FirePlayer.current());
        try {
            startActivity(ContinueWatching.playEpisodeIntent(item.id, episode.id, continueLists.profile), openingAnimation());
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(this, "FirePlayer couldn't be opened", Toast.LENGTH_SHORT).show();
        }
    }

    /** Back in the details (they fade; anything else closes them at once): focus is the card's again. */
    private void closeInfo(boolean animate) {
        ShelfPage from = infoPage;
        hideInfo(animate);
        focusCard(from);
    }

    /** The details and episodes windows go; what they asked for and haven't heard back is dropped. */
    private void hideInfo(boolean animate) {
        infoGeneration++;
        infoWindow.disappear(animate ? 120 : 0);
        episodesWindow.disappear(animate ? 120 : 0);
        infoPage = null;
        infoItem = null;
        infoEpisodes = null;
        infoEpisodesAsking = false;
    }

    /** Focus on the Continue Watching card the details were opened from: Home's row (Home still up to show it), or the page. */
    private void focusCard(ShelfPage from) {
        if (from == homeRow && page == HOME) focusHomeRow();
        else focusPage();
    }

    /** The details window and the episodes window (tests). */
    DetailsWindow infoWindow() {
        return infoWindow;
    }

    EpisodesWindow episodesWindow() {
        return episodesWindow;
    }

    private void closeCardMenu(boolean animate) {
        tileMenu.dismiss(animate);
        menuPage.setMenuOpen(false, animate);
        menuPage = null;
        menuItem = null;
        // Its glass keeps the page's frost while it folds away; Home's comes back with Home's own menu
    }

    /** While browsing the shelves, the tab bar and the capsule slide up out of the way. */
    private void setBarHidden(boolean hidden) {
        setBarHidden(hidden, false);
    }

    private void setBarHidden(boolean hidden, boolean atOnce) {
        if (hidden == barHidden && !atOnce) return;
        barHidden = hidden;
        float y = hidden ? -Ui.px(Ui.BAR_HIDE_Y) : 0f;
        long ms = Ui.reducedMotion || atOnce ? 0 : Ui.SCROLL_MS;
        for (View v : new View[] {tabs, capsule, sourceButton}) {
            v.animate().cancel();
            if (ms == 0) {
                v.setTranslationY(y);
                v.setAlpha(hidden ? 0f : 1f);
            } else {
                v.animate().translationY(y).alpha(hidden ? 0f : 1f).setDuration(ms).setInterpolator(Ui.EASE).start();
            }
        }
    }

    @Override
    public void onAction(ShelfPage source, PageModel.Feature feature, PageModel.Action action) {
        if (action.details) openDetails(source, feature.ref);
        else if (action.appKey != null) open(feature.ref, action.appKey);
    }

    /** "Open …" on a film or show: into the app at that title when its link is known, otherwise the app. */
    private void open(Object ref, String app) {
        if (Sports.FIREPLAYER_LIVE.equals(app)) {
            openFireplayerLive();
            return;
        }
        if (!(ref instanceof Tmdb.Title)) {
            launch(app);
            return;
        }
        Tmdb.Title t = (Tmdb.Title) ref;
        if (AppLinks.lookedUp(t)) {
            openLink(app, AppLinks.known(t, app));
            return;
        }
        // Not looked up yet (it usually is, from when the title came on screen): wait a moment for it
        if (linkWait != null) return;   // pressed again while waiting
        final Runnable[] wait = new Runnable[1];
        wait[0] = () -> {
            if (linkWait != wait[0]) return;
            linkWait = null;
            if (resumed) launch(app);
        };
        if (!lookUpLinks(() -> {
            String link = null;
            try {
                link = AppLinks.lookUp(this, t).get(app);
            } catch (Exception ignored) {
                // the app opens instead
            }
            final String found = link;
            main.post(() -> {
                if (linkWait != wait[0]) return;
                linkWait = null;
                main.removeCallbacks(wait[0]);
                if (resumed) openLink(app, found);   // not if Glass Home was left meanwhile
            });
        })) {
            launch(app);
            return;
        }
        linkWait = wait[0];
        main.postDelayed(wait[0], LINK_WAIT_MS);
    }

    /** FirePlayer's extra naming the page it opens on, and its Live TV page. */
    static final String FIREPLAYER_TAB = "app.fireplayer.extra.TAB", FIREPLAYER_LIVE_TAB = "live";

    /** Sports' "Open FirePlayer": FirePlayer (the one Glass Home talks to, if it is here) on its Live TV page. */
    private void openFireplayerLive() {
        String pkg = FirePlayer.current();
        AppEntry app = installed.get(pkg);
        if (app == null) app = installed.get(FirePlayer.V1.equals(pkg) ? FirePlayer.NEXT : FirePlayer.V1);
        if (app == null) return;
        Intent intent = new Intent(app.launchIntent)
                .putExtra(FIREPLAYER_TAB, FIREPLAYER_LIVE_TAB)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        openedFromRow = false;
        HomeButtonService.opening(app.key);
        try {
            startActivity(intent, openingAnimation());
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(this, app.label + " couldn't be opened", Toast.LENGTH_SHORT).show();
        }
    }

    /** "Open …" stops waiting for its link: Back, Home, or Glass Home left. */
    private void cancelLinkWait() {
        if (linkWait == null) return;
        main.removeCallbacks(linkWait);
        linkWait = null;
    }

    /** Runs a look-up of links, unless Glass Home is closing; false if it was not run. */
    private boolean lookUpLinks(Runnable lookUp) {
        if (isDestroyed() || linksNet.isShutdown()) return false;
        try {
            linksNet.execute(lookUp);
            return true;
        } catch (java.util.concurrent.RejectedExecutionException e) {
            return false;
        }
    }

    private void openLink(String app, String link) {
        Intent intent = link == null ? null : AppLinks.intent(this, app, link);
        if (intent == null) {
            launch(app);
            return;
        }
        HomeButtonService.opening(app);
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException e) {
            launch(app);
        }
    }

    /** Looks up where a film or show is in each of its apps while it is on screen, so "Open …" is instant. */
    private void prefetchLinks(Object ref) {
        if (!(ref instanceof Tmdb.Title) || AppLinks.lookedUp((Tmdb.Title) ref)) return;
        Tmdb.Title t = (Tmdb.Title) ref;
        if (!t.detailed || (t.streamingApps.isEmpty() && t.storeApps.isEmpty())) return;
        lookUpLinks(() -> {
            try {
                AppLinks.lookUp(this, t);
            } catch (Exception ignored) {
                // tried again when "Open …" is pressed
            }
        });
    }

    @Override
    public void onCard(ShelfPage source, PageModel.Shelf shelf, PageModel.Card card) {
        if (card.ref instanceof ContinueWatching.Item) {
            resumeContinue((ContinueWatching.Item) card.ref);
            return;
        }
        openDetails(source, card.ref);
    }

    @Override
    public void onHeroShown(ShelfPage source) {
        if (source != currentPage()) return;
        setBarBackdrop(source.barBackdrop());
        PageModel.Feature hero = source.currentHero();
        if (hero != null) prefetchLinks(hero.ref);
    }

    @Override
    public void onBackdropChanged(ShelfPage source) {
        if (source == currentPage()) setBarBackdrop(source.barBackdrop());
    }

    @Override
    public void onScrolled(ShelfPage source, boolean intoShelves) {
        if (source != currentPage()) return;
        setBarHidden(intoShelves);
        // Down among the shelves the bars are over Home's background, not the hero's (they show there when chosen)
        setBarBackdrop(source.barBackdrop());
    }

    /** Opens the detail page at once with what is known, then fills in where to watch. */
    private void openDetails(ShelfPage source, Object ref) {
        final Set<String> installed = installedKeys();
        if (ref instanceof Sports.Game) {
            showDetail(Sports.feature((Sports.Game) ref, installed, appNames(installed), true), Sports.CREDIT);
            return;
        }
        if (!(ref instanceof Tmdb.Title)) return;
        Tmdb.Title t = (Tmdb.Title) ref;
        if (t.detailed) {
            showDetail(Catalog.feature(t, true), Tmdb.CREDIT);
            prefetchLinks(t);
            return;
        }
        PageModel.Feature preview = new PageModel.Feature();
        preview.ref = t;
        preview.label = t.series ? "Series" : "Movie";
        preview.title = t.name;
        preview.meta = t.meta();
        preview.pods.addAll(HeroLook.pods(t));   // as the hero had them, while the rest is fetched
        preview.body = t.overview;
        preview.imageUrl = t.backdropUrl("w1280");
        preview.note = "Checking where to watch…";
        showDetail(preview, Tmdb.CREDIT);
        pagesNet.execute(() -> {
            try {
                new Tmdb(this, config.tmdbApiKey).details(t);
                main.post(() -> {
                    if (titleDetail.isOpen() && titleDetail.feature() != null && titleDetail.feature().ref == t) {
                        titleDetail.show(Catalog.feature(t, true), Tmdb.CREDIT);
                    }
                    prefetchLinks(t);   // now that it is known where it streams
                });
            } catch (Exception e) {
                main.post(() -> {
                    if (titleDetail.isOpen() && titleDetail.feature() == preview) {
                        preview.note = "Couldn't check where to watch.";
                        titleDetail.invalidate();
                    }
                });
            }
        });
    }

    private void showDetail(PageModel.Feature f, String credit) {
        titleDetail.show(f, credit);
        if (!titleDetail.isOpen()) {
            titleDetail.setVisibility(View.VISIBLE);
            titleDetail.setAlpha(Ui.reducedMotion ? 1f : 0f);
            titleDetail.animate().alpha(1f).setDuration(Ui.reducedMotion ? 0 : 200).setInterpolator(Ui.EASE).withLayer().start();
        }
        setBarHidden(true);
        titleDetail.requestFocus();
    }

    private void closeDetailPage() {
        cancelLinkWait();
        titleDetail.animate().cancel();
        titleDetail.setVisibility(View.GONE);
        focusPage();
    }

    private void focusTabs() {
        flushPendingPresent();
        setBarHidden(false);
        tabs.requestFocus();
        lastZone = Zone.TABS;
    }

    private void focusPage() {
        ShelfPage sp = currentPage();
        if (sp == null) {
            focusHomeContent();
            return;
        }
        sp.requestFocus();
        setBarHidden(sp.scrolledIntoShelves());
        lastZone = Zone.PAGE;
    }

    /** Back down from the tabs or the capsule to wherever focus last was on Home. */
    private void focusHomeContent() {
        if (homeZone == Zone.HOME_ROW) {
            focusHomeRow();
            return;
        }
        setBarHidden(false);
        if (homeZone == Zone.HERO && stage.hasAction()) focusHero();
        else if (homeZone == Zone.WEATHER) focusWeather();
        else focusGrid(lastFocused);
    }

    /** ☰ goes to the tab bar from anywhere (closing whatever is open); pressed there, it goes back down. */
    private void onMenu() {
        if (moving != null) placeTile(true);
        switch (zone()) {
            case TILE_MENU:
                closeTileMenu(false, false);
                break;
            case TABS:
                flushTab();
                focusPage();
                return;
            case OVERLAY:
                detail.animate().cancel();
                detail.setVisibility(View.GONE);
                break;
            case KEY:
                keyWindow.close();
                // and Settings under it
            case TEAMS:
                teamsClosed(teamsWindow.close());
                // and Settings under it
            case SETTINGS:
                panel.animate().cancel();
                panel.setVisibility(View.GONE);
                break;
            case CONTROL:
                hideControlCenter();
                break;
            case SOURCES:
                hideSources();
                break;
            case UPDATE:
                prompt.animate().cancel();
                prompt.setVisibility(View.GONE);
                break;
            case PAGE_DETAIL:
                cancelLinkWait();
                titleDetail.animate().cancel();
                titleDetail.setVisibility(View.GONE);
                break;
            case DETAILS:
            case EPISODES:
                hideInfo(false);
                break;
            default:
                break;
        }
        focusTabs();
    }

    @Override
    public void onLaunch(AppEntry app, int position) {
        lastFocused = position;
        launch(app);
    }

    @Override
    public void onFocused(AppEntry app, int position) {
        lastFocused = position;
        lastFocusedKey = app.key;
        lastZone = Zone.GRID;
        homeZone = Zone.GRID;
        // However focus came back to the apps (Up from the row, Back from Sources or the capsule), Home settles down
        if (homeLift > 0f && (liftAnim == null || !liftAnim.isRunning() || homeLiftTarget > 0f)) leaveHomeRow(true);
        if (position < Ui.COLUMNS) lastDockColumn = position;
        // The hero follows only once focus has rested; moving on cancels the pending update
        main.removeCallbacks(presentPending);
        pendingApp = app;
        if (presentedKey == null) present(app);
        else main.postDelayed(presentPending, Ui.HERO_DWELL_MS);
    }

    // ---- Focus zones ------------------------------------------------------------------------

    Zone zone() {
        if (prompt.isOpen()) return Zone.UPDATE;
        if (tileMenu.isOpen()) return Zone.TILE_MENU;
        if (episodesWindow != null && episodesWindow.isOpen()) return Zone.EPISODES;
        if (infoWindow != null && infoWindow.isOpen()) return Zone.DETAILS;
        if (keyWindow.isOpen()) return Zone.KEY;
        if (teamsWindow.isOpen()) return Zone.TEAMS;
        if (panel.isOpen()) return Zone.SETTINGS;
        if (sources.isOpen()) return Zone.SOURCES;
        if (control.isOpen()) return Zone.CONTROL;
        if (detail.isOpen()) return Zone.OVERLAY;
        if (titleDetail.isOpen()) return Zone.PAGE_DETAIL;
        if (tabs.isFocused()) return Zone.TABS;
        if (capsule.isFocused()) return Zone.CAPSULE;
        if (sourceButton.isFocused()) return Zone.SOURCE;
        if (page != HOME) return Zone.PAGE;
        if (stage.isFocused()) return Zone.HERO;
        if (homeRow != null && homeRow.isFocused()) return Zone.HOME_ROW;
        if (weather.isFocused()) return Zone.WEATHER;
        return Zone.GRID;
    }

    int page() {
        return page;
    }

    ShelfPage pageView(int p) {
        return pages[p];
    }

    /** The first app of the row in the dock (the nearest to it, mid-glide), or NO_POSITION with none laid out. */
    private int dockedRowStart() {
        int best = RecyclerView.NO_POSITION;
        int bestGap = Integer.MAX_VALUE;
        int dockTop = Ui.px(Ui.DOCK_ROW_TOP);
        for (int i = 0; i < grid.getChildCount(); i++) {
            View child = grid.getChildAt(i);
            int pos = grid.getChildAdapterPosition(child);
            if (pos == RecyclerView.NO_POSITION) continue;
            int gap = Math.abs(child.getTop() - dockTop);
            if (gap < bestGap) {
                bestGap = gap;
                best = pos / Ui.COLUMNS * Ui.COLUMNS;
            }
        }
        return best;
    }

    int focusedPosition() {
        View cell = grid.getFocusedChild();
        return cell == null ? RecyclerView.NO_POSITION : grid.getChildAdapterPosition(cell);
    }

    private void focusGrid(int position) {
        int count = adapter.getItemCount();
        if (count == 0) return;
        int target = Math.max(0, Math.min(position, count - 1));
        RecyclerView.ViewHolder holder = grid.findViewHolderForAdapterPosition(target);
        if (holder != null) {
            ((AppAdapter.Holder) holder).tile.requestFocus();
            return;
        }
        // Not laid out yet (right after loading, or the apps changed while Home was away): scroll it in, then focus it
        // once it is, frame by frame for a moment, unless focus has been moved on meanwhile. Before, one look on the
        // next message could come before the layout and leave focus where it was: on the Continue Watching row with
        // Home already settled down beneath it.
        grid.scrollToPosition(target);
        focusGridLater(target, getCurrentFocus(), 0);
    }

    private void focusGridLater(int target, View was, int tries) {
        grid.postOnAnimation(() -> {
            if (getCurrentFocus() != was) return;
            RecyclerView.ViewHolder h = grid.findViewHolderForAdapterPosition(target);
            if (h != null) ((AppAdapter.Holder) h).tile.requestFocus();
            else if (tries < GRID_FOCUS_FRAMES) focusGridLater(target, was, tries + 1);
        });
    }

    /** How many frames a tile not laid out yet is waited for (about half a second). */
    private static final int GRID_FOCUS_FRAMES = 30;

    private void focusHero() {
        stage.requestFocus();
        lastZone = Zone.HERO;
        homeZone = Zone.HERO;
    }

    private void focusWeather() {
        weather.requestFocus();
        lastZone = Zone.WEATHER;
        homeZone = Zone.WEATHER;
    }

    /** Into the widgets from {@code direction} (Glances picks the square nearest to where focus came from). */
    private void focusWeather(int direction) {
        weather.enter(direction);
        focusWeather();
    }

    private void focusCapsule() {
        capsule.requestFocus();
        lastZone = Zone.CAPSULE;
    }

    private void focusSource() {
        setBarHidden(false);
        sourceButton.requestFocus();
        lastZone = Zone.SOURCE;
    }

    // ---- Sources ----------------------------------------------------------------------------

    private void openSources() {
        sources.setLook(settings.sourcesLook());
        sources.setSources(SourcesPanel.sample());
        sources.setVisibility(View.VISIBLE);
        sources.setAlpha(Ui.reducedMotion ? 1f : 0f);
        sources.animate().alpha(1f).setDuration(Ui.reducedMotion ? 0 : 200).setInterpolator(Ui.EASE).withLayer().start();
        sourceButton.setOpen(true);
        sources.requestFocus();
    }

    private void hideSources() {
        sources.animate().cancel();
        sources.setVisibility(View.GONE);
        sourceButton.setOpen(false);
    }

    private void closeSources() {
        hideSources();
        focusSource();
    }

    /** Switching the TV's input waits on how the TV can be told (see SourcesPanel); for now the menu closes. */
    private void onSource(SourcesPanel.Source source) {
        closeSources();
        if (!source.current) Toast.makeText(this, "Switching to " + source.title + " isn't set up yet", Toast.LENGTH_SHORT).show();
    }

    // ---- Settings ---------------------------------------------------------------------------

    private void openSettings() {
        backgrounds = Backgrounds.list(this);
        // Opens on the first row, Updates, not on the chosen background
        panel.setOptions(settingsOptions(), 0);
        panel.setVisibility(View.VISIBLE);
        panel.setAlpha(Ui.reducedMotion ? 1f : 0f);
        panel.animate().alpha(1f).setDuration(Ui.reducedMotion ? 0 : 200).setInterpolator(Ui.EASE).withLayer().start();
        panel.requestFocus();
        askFireplayerProfiles();
    }

    /** Settings' rows, as things stand (backgrounds as last listed). */
    private List<SettingsPanel.Option> settingsOptions() {
        boolean tmdb = !config.tmdbApiKey.isEmpty();
        Backgrounds.Entry chosen = Backgrounds.find(backgrounds, settings.backgroundName());
        List<SettingsPanel.Option> options = new ArrayList<>();
        // Checking for an update and clearing the cache come first, as the most used
        Updater.Release known = Updater.latest;
        options.add(SettingsPanel.Option.action("UPDATES", "Glass Home " + Updater.installedName(this),
                Updater.isNewer(this, known) ? known.name + " is ready to install"
                        : known != null ? "Up to date: select to check again" : "Select to check for an update"));
        // Only what the title doesn't already say goes under it: a state, or why a switch can't be used
        options.add(SettingsPanel.Option.action("STORAGE", "Clear Cache", ""));
        options.add(SettingsPanel.Option.action("STORAGE", RESTART_ROW, ""));
        // Movies, TV Shows and featured titles all need the key, so it comes before them
        options.add(SettingsPanel.Option.action(TMDB_SECTION, TMDB_ROW, tmdbStatus(tmdb, KeyShare.fireplayerTrusted(this)))
                .status(tmdb ? "Active" : "Inactive", tmdb));
        options.add(SettingsPanel.Option.toggle("FEATURED TITLES", "Featured on streaming apps",
                tmdb ? "" : "Needs a TMDB API key (above)",
                tmdb, featuredTitles()));
        for (Backgrounds.Entry e : backgrounds) {
            boolean isChosen = chosen != null && e.name.equals(chosen.name);
            options.add(SettingsPanel.Option.choice("BACKGROUND", e.title, "", e.name,
                    thumbnails.computeIfAbsent(e.name, n -> Backgrounds.thumbnail(this, e)), isChosen));
        }
        String layout = settings.widgetLayout();
        options.add(SettingsPanel.Option.choice("WIDGETS", "Smart Stack",
                "", WidgetPanel.STACK, null,
                WidgetPanel.STACK.equals(layout)));
        options.add(SettingsPanel.Option.choice("WIDGETS", "Glances",
                "", WidgetPanel.GLANCES, null,
                WidgetPanel.GLANCES.equals(layout)));
        options.add(SettingsPanel.Option.action("WIDGETS", "Location", location.mode.label + "  ·  " + location.label()));
        addStackPages(options);
        options.add(SettingsPanel.Option.action(SPORTS_SECTION, TEAMS_ROW, teamsSummary()));
        String sourcesLook = settings.sourcesLook();
        options.add(SettingsPanel.Option.choice("SOURCES", "Tiles",
                "", SourcesPanel.TILES, null,
                !SourcesPanel.LIST.equals(sourcesLook)));
        options.add(SettingsPanel.Option.choice("SOURCES", "List",
                "", SourcesPanel.LIST, null,
                SourcesPanel.LIST.equals(sourcesLook)));
        // Sleep can be turned off here, which gives its grant back (if it was given over ADB), so the launcher can always be uninstalled
        boolean sleepAvailable = SystemControls.sleepAvailable(this);
        options.add(SettingsPanel.Option.toggle("CONTROL CENTER", "Allow Sleep",
                sleepAvailable ? "" : "Needs the Home service, set up over ADB",
                sleepAvailable, SystemControls.canSleep(this)));
        options.add(SettingsPanel.Option.toggle("CONTROL CENTER", MEMORY_ROW,
                "", true, settings.showSystemStats()));
        // Glass Home can turn its service back on itself when allowed to (see HomeServiceRecovery)
        boolean redirect = homeButtonServiceOn() || HomeServiceRecovery.allowed(this);
        options.add(SettingsPanel.Option.toggle("HOME BUTTON", "Home Button Opens Glass Home",
                redirect ? "" : "Turned on during setup over ADB",
                redirect, redirect && settings.homeButtonOpensGlassHome()));
        // Held Menu is seen by the Home service, so it needs that too (or the grant to turn it back on)
        boolean fireplayer = HomeButtonService.launchIntent(this, FirePlayer.current()) != null;
        boolean hold = fireplayer && (homeButtonServiceOn() || HomeServiceRecovery.allowed(this));
        options.add(SettingsPanel.Option.toggle("REMOTE", MENU_HOLD_ROW,
                !fireplayer ? "FirePlayer isn't installed" : hold ? "" : "Needs the Home service, set up over ADB",
                hold, hold && settings.menuHoldOpensFirePlayer()));
        addFireplayerProfiles(options);
        options.add(SettingsPanel.Option.toggle("HOME ROW", "Continue Watching on Home", "", true, settings.homeContinue()));
        Set<String> hiddenHere = settings.hiddenApps();
        options.add(SettingsPanel.Option.action("APPS", "Hidden Apps",
                hiddenHere.isEmpty() ? "None" : hiddenHere.size() + " hidden: select to show them again",
                !hiddenHere.isEmpty()));
        boolean arranged = !settings.appOrder().isEmpty();
        options.add(SettingsPanel.Option.action("APPS", "Original Order",
                arranged ? "Puts the apps back in Glass Home's order" : "Hold Select on an app to move it", arranged));
        options.add(SettingsPanel.Option.action("FIRE OS", "Amazon Apps Turned Off", cleanupSummary()));
        return options;
    }

    /** The teams followed: chosen in Settings, else apps.json's, else Glass Home's own. */
    List<String> followedTeams() {
        List<String> chosen = settings.followedTeams();
        return chosen != null ? chosen : config.favoriteTeams;
    }

    static final String STACK_SECTION = "STACK PAGES", PRAYER_SECTION = "PRAYER TIMES", SPORTS_SECTION = "SPORTS";
    static final String TEAMS_ROW = "Sports Teams", METHOD_ROW = "Calculation", ASR_ROW = "Asr";

    /**
     * The Smart Stack's widgets, in their order, each with a switch; held Select moves one. With prayer times on, how
     * they are reckoned comes after them.
     */
    private void addStackPages(List<SettingsPanel.Option> options) {
        boolean glances = WidgetPanel.GLANCES.equals(settings.widgetLayout());
        boolean prayerOn = false;
        for (String entry : settings.stackPages()) {
            boolean on = !entry.startsWith("-");
            String name = on ? entry : entry.substring(1);
            SettingsPanel.Option o;
            switch (name) {
                case "WEATHER":
                    o = SettingsPanel.Option.toggle(STACK_SECTION, "Weather",
                            glances ? "Conditions, then sunrise and sunset beside them" : "Conditions and the next hours", true, on)
                            .icon(R.drawable.ic_weather);
                    break;
                case "GAME":
                    o = SettingsPanel.Option.toggle(STACK_SECTION, "Next Game", "Your teams' next or live game", true, on)
                            .icon(R.drawable.ic_trophy);
                    break;
                case "DATE":
                    o = SettingsPanel.Option.toggle(STACK_SECTION, "Date", glances ? "Today's date" : "With sunrise and sunset", true, on)
                            .icon(R.drawable.ic_calendar);
                    break;
                case "PRAYER":
                    o = SettingsPanel.Option.toggle(STACK_SECTION, "Prayer Times",
                            glances ? "The next prayer, in place of sunrise and sunset" : "The next prayer, for " + location.label(), true, on)
                            .icon(R.drawable.ic_head_moon);
                    prayerOn = on;
                    break;
                default:
                    continue;
            }
            options.add(o.movable(name));
        }
        if (!prayerOn) return;
        PrayerTimes.Method method = PrayerTimes.Method.of(settings.prayerMethod());
        options.add(SettingsPanel.Option.action(PRAYER_SECTION, METHOD_ROW, method.full + ": select to change"));
        boolean hanafi = settings.prayerHanafi();
        options.add(SettingsPanel.Option.action(PRAYER_SECTION, ASR_ROW,
                hanafi ? "Hanafi: select for the standard time" : "Standard: select for the Hanafi time"));
    }

    /** Settings › Sports Teams: the leagues, then their teams, over Settings. */
    private void openTeams() {
        teamsWindow.open(followedTeams());
    }

    /**
     * The teams window has closed: if a team was followed or unfollowed, the widgets' next game is looked up again, and
     * Sports, if it has been shown, is fetched again for the leagues now wanted (it keeps what it shows meanwhile).
     */
    private void teamsClosed(boolean changed) {
        if (!changed) return;
        refreshMyTeams();
        if (pages[SPORTS] != null && pages[SPORTS].hasModel()) loadPage(SPORTS);
    }

    /** "3 teams followed: select to choose", or how to start. */
    private String teamsSummary() {
        int n = 0;
        for (String t : followedTeams()) if (!t.endsWith(":*")) n++;
        return n == 0 ? "Choose teams to follow" : n + (n == 1 ? " team" : " teams") + " followed: select to choose";
    }

    /** The Smart Stack's widgets as Settings shows them now (their order, which are on), saved and shown. */
    private void saveStackPages() {
        List<String> pages = new ArrayList<>();
        for (int i = 0; i < panel.optionCount(); i++) {
            SettingsPanel.Option o = panel.option(i);
            if (STACK_SECTION.equals(o.section) && o.movable()) pages.add(o.checked ? o.key : "-" + o.key);
        }
        settings.setStackPages(pages);
        weather.pagesChanged();
    }

    /** Settings' rows made again (a row came or went), focus kept on the row it was on. */
    private void refreshSettingsRows() {
        int at = panel.focusedIndex();
        panel.setOptions(settingsOptions(), at);
    }

    /**
     * Which FirePlayer profile's Continue Watching Glass Home shows: only with two or more profiles (one profile, or a
     * FirePlayer without them, shows nothing here). The saved one is checked, or the first when none is saved or it is
     * no longer listed.
     */
    private void addFireplayerProfiles(List<SettingsPanel.Option> options) {
        if (fireplayerProfiles.size() < 2) return;
        String saved = settings.fireplayerProfile();
        boolean listed = false;
        for (ContinueWatching.Profile p : fireplayerProfiles) listed |= p.id.equals(saved);
        for (ContinueWatching.Profile p : fireplayerProfiles) {
            boolean checked = listed ? p.id.equals(saved) : p.first;
            options.add(SettingsPanel.Option.choice(FIREPLAYER_PROFILE, p.name, "", p.id, null, checked));
        }
    }

    /**
     * Asks FirePlayer for its profiles (off the main thread; once each time Settings opens, never at start-up), and
     * shows them if they came or changed while Settings is open. A saved profile FirePlayer no longer lists is let go,
     * but only on a real answer (one listing the first profile): no answer, or an older FirePlayer's none, keeps it.
     */
    private void askFireplayerProfiles() {
        runOff(worker, () -> {
            List<ContinueWatching.Profile> got = ContinueWatching.profiles(this);
            if (got != null) main.post(() -> fireplayerProfilesAnswered(got));
        });
    }

    private void fireplayerProfilesAnswered(List<ContinueWatching.Profile> got) {
        if (isDestroyed()) return;
        boolean real = false, listed = false;
        String saved = settings.fireplayerProfile();
        for (ContinueWatching.Profile p : got) {
            real |= p.first;
            listed |= p.id.equals(saved);
        }
        if (real && saved != null && !listed) {
            settings.setFireplayerProfile(null);
            continueStale = true;   // FirePlayer already answers the first's for it; asked again as Home next shows it
            continueWatcher.answered(null);   // the first's changes are the ones watched from now
        }
        if (got.equals(fireplayerProfiles)) return;
        fireplayerProfiles = Collections.unmodifiableList(new ArrayList<>(got));
        if (!panel.isOpen()) return;
        // Focus stays on its row, wherever the profiles put it
        int at = panel.focusedIndex();
        SettingsPanel.Option was = at < panel.optionCount() ? panel.option(at) : null;
        List<SettingsPanel.Option> options = settingsOptions();
        int start = at;
        if (was != null) {
            for (int i = 0; i < options.size(); i++) {
                SettingsPanel.Option o = options.get(i);
                if (o.section.equals(was.section) && o.title.equals(was.title) && java.util.Objects.equals(o.value, was.value)) {
                    start = i;
                    break;
                }
            }
        }
        panel.setOptions(options, start);
    }

    /** Clears Glass Home's cache off the main thread; settings stay open and say how much went. */
    private void clearCache() {
        boolean keepUpdates = downloading;
        worker.execute(() -> {
            long freed = CacheCleaner.clear(this, keepUpdates);
            main.post(() -> {
                ImageCache.get(this).clearMemory();
                if (isDestroyed()) return;
                Toast.makeText(this, freed > 0 ? "Cache cleared: " + CacheCleaner.size(freed) + " freed" : "The cache was already empty",
                        Toast.LENGTH_SHORT).show();
            });
        });
    }

    private void closeSettings() {
        if (locationDialog != null) locationDialog.dismiss();
        if (keyWindow.isOpen()) keyWindow.close();
        if (teamsWindow.isOpen()) teamsClosed(teamsWindow.close());
        panel.animate().cancel();
        panel.setVisibility(View.GONE);
        focusCapsule();
    }

    // ---- TMDB API key -----------------------------------------------------------------------

    static final String TMDB_SECTION = "TMDB", TMDB_ROW = "TMDB API Key";

    /** The key's row: whether one is set, and, with FirePlayer installed, that it's the one key for both. */
    static String tmdbStatus(boolean set, boolean fireplayer) {
        if (set) return fireplayer ? "Shared with FirePlayer · select to change it" : "Select to change it";
        return fireplayer ? "Add one here or in FirePlayer, and both use it"
                : "Movies, TV Shows and featured titles need one";
    }
    /** Bumped as the key window opens or closes, so a check that comes back late finds it isn't wanted. */
    private int keyCheckGeneration;

    private void openKeyWindow() {
        keyCheckGeneration++;
        // The window sits high on the screen: Fire TV's keyboard comes up over Home, which stays where it is
        getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
        keyWindow.open(!config.tmdbApiKey.isEmpty(), KeyShare.fireplayerTrusted(this));
    }

    private void closeKeyWindow() {
        keyCheckGeneration++;
        keyWindow.close();
        if (panel.isOpen()) panel.requestFocus();
        else focusCapsule();
    }

    /**
     * Save: the key as typed or pasted (tidied), checked with TMDB first. A key TMDB turns down stays in the field to be
     * put right; when TMDB can't be reached it's kept anyway, and the pages say so if it's wrong. The key itself is
     * never logged or shown again.
     */
    private void saveTmdbKey(String typed) {
        String key = Tmdb.cleanKey(typed);
        if (key.isEmpty()) {
            keyWindow.setStatus("Type or paste the key first", true);
            return;
        }
        if (key.length() < 16) {
            keyWindow.setStatus("That's too short for a TMDB key", true);
            return;
        }
        int generation = ++keyCheckGeneration;
        keyWindow.setBusy(true);
        keyWindow.setStatus("Checking the key with TMDB…", false);
        runOff(pagesNet, () -> {
            int verdict = Tmdb.checkKey(this, key);
            main.post(() -> keyChecked(generation, key, verdict));
        });
    }

    private void keyChecked(int generation, String key, int verdict) {
        if (isDestroyed() || generation != keyCheckGeneration || !keyWindow.isOpen()) return;
        keyWindow.setBusy(false);
        if (verdict == Tmdb.KEY_REFUSED) {
            keyWindow.setStatus("TMDB didn't accept that key. Check it and try again", true);
            return;
        }
        if (!keepTmdbKey(key)) return;
        Toast.makeText(this, verdict == Tmdb.KEY_OK ? "TMDB key saved"
                : "TMDB key saved. TMDB couldn't be reached to check it", Toast.LENGTH_LONG).show();
    }

    /**
     * Keeps {@code key} as saved now, and everything that uses it starts using it; FirePlayer is given it at once (see
     * {@link KeyShare}). False if it couldn't be kept. There's no removing it: a key, once saved, stays (in both apps),
     * and a new one replaces it.
     */
    private boolean keepTmdbKey(String key) {
        try {
            KeyShare.saveTyped(this, key);
        } catch (java.io.IOException e) {
            keyWindow.setBusy(false);
            keyWindow.setStatus("The key couldn't be saved", true);
            return false;
        }
        keyWindow.close();
        // Settings again, focus still on the key's row, which now says whether one is set
        useKey(true);
        syncKey(true);
        return true;
    }

    /**
     * The key kept now is used: by Settings' row (its focus kept, or put on the row when {@code toRow}), by Movies and TV
     * Shows as they're next shown (the one on screen at once), and by featured titles. With {@code toRow} false, the key
     * window, if it's open, stays as it is.
     */
    private void useKey(boolean toRow) {
        config = HomeConfig.load(this);
        if (panel.isOpen() && (toRow || !keyWindow.isOpen())) {
            List<SettingsPanel.Option> options = settingsOptions();
            int at = toRow ? 0 : Math.min(Math.max(panel.focusedIndex(), 0), options.size() - 1);
            if (toRow) for (int i = 0; i < options.size(); i++) if (TMDB_SECTION.equals(options.get(i).section)) at = i;
            boolean hadFocus = panel.hasFocus() || toRow;
            panel.setOptions(options, at);
            if (hadFocus) panel.requestFocus();
        } else if (toRow) {
            focusCapsule();
        }
        if (page == MOVIES || page == TV) loadPage(page);
        representCurrentApp();
    }

    // ---- The key shared with FirePlayer --------------------------------------------------------

    /** Home's last look at FirePlayer's key (uptime ms); looked at again on coming back, at most this often. */
    private long keySyncedAt = Long.MIN_VALUE / 2;
    private static final long KEY_SYNC_EVERY_MS = 10_000;
    private static final android.os.Handler MAIN = new android.os.Handler(android.os.Looper.getMainLooper());

    /**
     * Glass Home's key and FirePlayer's made one, off the main thread ({@link KeyShare#sync}): on coming back to Home,
     * and at once ({@code now}) after a key is saved here. One FirePlayer had, or a newer one, is used here at once.
     */
    private void syncKey(boolean now) {
        long t = SystemClock.uptimeMillis();
        if (!now && t - keySyncedAt < KEY_SYNC_EVERY_MS) return;
        keySyncedAt = t;
        Context app = getApplicationContext();
        runOff(pagesNet, () -> {
            if (KeyShare.sync(app) != null) main.post(() -> {
                if (!isDestroyed()) useKey(false);
            });
        });
    }

    /** FirePlayer gave Glass Home a key (its provider, on a binder thread): used at once if Home is up. */
    static void keyShared() {
        MAIN.post(() -> {
            HomeActivity home = current;
            if (home != null && !home.isDestroyed()) home.useKey(false);
        });
    }

    // ---- Arranging apps ---------------------------------------------------------------------

    private static final String MEMORY_ROW = "Memory & Storage";
    private static final String MENU_HOLD_ROW = "Hold Menu for FirePlayer";

    /** Select held this long on a tile before it starts to sink (the menu opens at {@link #TILE_HOLD_MS}). */
    static final long PRESS_IN_MS = 150;

    private TileView focusedTile() {
        int pos = focusedPosition();
        RecyclerView.ViewHolder h = pos == RecyclerView.NO_POSITION ? null : grid.findViewHolderForAdapterPosition(pos);
        return h instanceof AppAdapter.Holder ? ((AppAdapter.Holder) h).tile : null;
    }

    private void cancelPressIn() {
        main.removeCallbacks(pressIn);
        for (AppAdapter.Holder h : holders()) h.tile.setPressing(false);
    }

    private List<AppAdapter.Holder> holders() {
        List<AppAdapter.Holder> out = new ArrayList<>();
        for (int i = 0; i < grid.getChildCount(); i++) {
            RecyclerView.ViewHolder h = grid.getChildViewHolder(grid.getChildAt(i));
            if (h instanceof AppAdapter.Holder) out.add((AppAdapter.Holder) h);
        }
        return out;
    }

    /** A row still gliding into the dock is put there at once, so what is drawn round its tile lines up. */
    private void snapRowToDock(View cell) {
        grid.stopScroll();
        int dy = cell.getTop() - Ui.px(Ui.DOCK_ROW_TOP);
        if (dy != 0) grid.scrollBy(0, dy);
    }

    /**
     * Held Select on a tile: a small glass card unfolds from under it, Move and More Options. The
     * tile rises a little to make room and keeps focus; the other tiles dim.
     */
    private void openTileMenu() {
        int pos = focusedPosition();
        RecyclerView.ViewHolder vh = pos == RecyclerView.NO_POSITION ? null : grid.findViewHolderForAdapterPosition(pos);
        if (!(vh instanceof AppAdapter.Holder)) return;
        AppAdapter.Holder h = (AppAdapter.Holder) vh;
        snapRowToDock(h.itemView);
        AppEntry app = adapter.get(pos);
        tileMenuShownAt = SystemClock.uptimeMillis();
        menuArmed = false;
        adapter.setMenuKey(app.key);
        for (AppAdapter.Holder x : holders()) x.tile.setMenuState(x == h, x != h, true);
        h.name.animate().cancel();
        h.name.animate().alpha(0f).setDuration(Ui.reducedMotion ? 0 : 120).setInterpolator(Ui.EASE).start();
        if (menuGlassOnPage && homeBackdrop != null) menuGlass.setBackdrop(homeBackdrop, screenW, screenH);
        menuGlassOnPage = false;
        float cx = grid.getX() + h.itemView.getLeft() + h.tile.getLeft() + h.tile.getWidth() / 2f;
        float cy = grid.getY() + h.itemView.getTop() + h.tile.getTop() + h.tile.getHeight() / 2f - Ui.px(Ui.MENU_RISE);
        float half = h.tile.getHeight() * Ui.FOCUS_SCALE / 2f;
        tileMenu.show(cx, cy - half, cy + half, () -> {
            closeTileMenu(true, true);
            startMoving(app);
        }, () -> {
            closeTileMenu(true, false);
            openAppMenu(app);
        });
    }

    /** Folds a tile's menu away; the tile settles back (and its name returns unless it is to be moved). */
    private void closeTileMenu(boolean animate, boolean intoMove) {
        if (menuPage != null) {
            closeCardMenu(animate);
            return;
        }
        if (!tileMenu.isOpen() && adapter.menuKey() == null) return;
        tileMenu.dismiss(animate);
        adapter.setMenuKey(null);
        for (AppAdapter.Holder x : holders()) x.tile.setMenuState(false, false, animate);
        if (!intoMove) showFocusedName(animate);
        if (!animate) fadeRowsAboveDock();
    }

    private void showFocusedName(boolean animate) {
        int pos = focusedPosition();
        RecyclerView.ViewHolder vh = pos == RecyclerView.NO_POSITION ? null : grid.findViewHolderForAdapterPosition(pos);
        if (!(vh instanceof AppAdapter.Holder)) return;
        View name = ((AppAdapter.Holder) vh).name;
        name.animate().cancel();
        if (!animate || Ui.reducedMotion) name.setAlpha(1f);
        else name.animate().alpha(1f).setStartDelay(60).setDuration(180).setInterpolator(Ui.EASE).start();
    }

    /** The full menu for a tile, in a glass alert like the others: Move, Hide from Home, App Info. */
    private void openAppMenu(AppEntry app) {
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        labels.add("Move");
        actions.add(() -> {
            hidePrompt();
            startMoving(app);
        });
        labels.add("Hide from Home");
        actions.add(() -> hideApp(app));
        if (!AppEntry.SETTINGS.equals(app.key)) {
            labels.add("App Info");
            actions.add(() -> openAppInfo(app));
        }
        labels.add("Cancel");
        actions.add(this::hidePrompt);
        prompt.ask(app.label, "", labels.toArray(new String[0]), actions.toArray(new Runnable[0]), null);
        showPrompt();
    }

    /**
     * The tile lifts and jiggles, as in iOS's jiggle mode, and the others recede a little; the
     * arrows then carry it along and the others make room.
     */
    private void startMoving(AppEntry app) {
        int i = adapter.indexOf(app.key);
        if (i < 0) return;
        grid.stopScroll();
        moving = app.key;
        movingId = adapter.getItemId(i);
        adapter.setMovingKey(app.key);
        for (AppAdapter.Holder x : holders()) {
            x.tile.setRole(x.getItemId() == movingId ? TileView.LIFTED : TileView.RECEDED, true);
            if (x.getItemId() == movingId) {
                x.name.animate().cancel();
                x.name.setAlpha(0f);
            }
        }
        reorder.liftedId = movingId;
        reorder.active = true;
        reorder.onIdle = () -> {
            if (moving == null) {
                reorder.active = false;
                layoutManager.setArranging(false);
            }
        };
        layoutManager.setArranging(true);
    }

    /** The arrows carry the tile along, the others making room; a fresh press it can't follow bumps it against the edge. */
    private void moveTile(int direction, boolean fresh) {
        int from = adapter.indexOf(moving), count = adapter.getItemCount(), to = from;
        if (from < 0) {
            placeTile(false);
            return;
        }
        switch (direction) {
            case View.FOCUS_LEFT:
                if (from > 0) to = from - 1;
                break;
            case View.FOCUS_RIGHT:
                if (from + 1 < count) to = from + 1;
                break;
            case View.FOCUS_UP:
                if (from >= Ui.COLUMNS) to = from - Ui.COLUMNS;
                break;
            default:
                if (from + Ui.COLUMNS < count) to = from + Ui.COLUMNS;
                else if (from / Ui.COLUMNS < (count - 1) / Ui.COLUMNS) to = count - 1;
                break;
        }
        if (to == from) {
            if (fresh) nudge(direction);
            return;
        }
        reorder.noteMove(adapter.itemIds());
        adapter.move(from, to);
        lastFocused = to;
        if (to < Ui.COLUMNS) lastDockColumn = to;
    }

    private void nudge(int direction) {
        RecyclerView.ViewHolder vh = grid.findViewHolderForItemId(movingId);
        if (vh == null) return;
        float v = Ui.px(520);
        float vx = direction == View.FOCUS_LEFT ? -v : direction == View.FOCUS_RIGHT ? v : 0;
        float vy = direction == View.FOCUS_UP ? -v : direction == View.FOCUS_DOWN ? v : 0;
        reorder.kick(vh.itemView, vx, vy);
    }

    /** Puts the moving tile down where it is, and keeps the order. */
    private void placeTile(boolean animate) {
        if (moving == null) return;
        moving = null;
        adapter.setMovingKey(null);
        for (AppAdapter.Holder x : holders()) x.tile.setRole(TileView.NONE, animate);
        showFocusedName(animate);
        settings.setAppOrder(adapter.keys());
        snapshotStale = true;
        movingId = RecyclerView.NO_ID;
        reorder.liftedId = RecyclerView.NO_ID;
        if (!animate) reorder.finishNow();
        if (reorder.isIdle()) {
            reorder.active = false;
            layoutManager.setArranging(false);
        }
        if (reloadAfterMove) {
            reloadAfterMove = false;
            loadApps();
        }
    }

    /** Leaving (the Home button, another app): a tile's menu closes and a moving tile is put down, at once. */
    private void dropArranging() {
        cancelPressIn();
        if (tileMenu.isOpen()) selectArmed = false;
        if (tileMenu.isOpen() || adapter.menuKey() != null || menuPage != null) closeTileMenu(false, false);
        if (moving != null) placeTile(false);
    }

    boolean isMovingTile() {
        return moving != null;
    }

    TileMenu tileMenu() {
        return tileMenu;
    }

    ReorderMotion reorderMotion() {
        return reorder;
    }


    private void hideApp(AppEntry app) {
        hidePrompt();
        Set<String> hidden = settings.hiddenApps();
        hidden.add(app.key);
        settings.setHiddenApps(hidden);
        loadApps();
    }

    /** Fire TV's page for the app: storage, clearing its cache or data, force stop, uninstall. */
    private void openAppInfo(AppEntry app) {
        hidePrompt();
        SystemControls.open(this, new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                android.net.Uri.fromParts("package", app.key, null)));
    }

    /** The hidden apps, a few at a time, each with a button to put it back on Home. */
    private void showHiddenApps() {
        Set<String> hidden = settings.hiddenApps();
        if (hidden.isEmpty()) {
            restoreFocus();
            return;
        }
        List<String> keys = new ArrayList<>(hidden);
        int n = Math.min(keys.size(), 5);
        String[] labels = new String[n + 1];
        Runnable[] actions = new Runnable[n + 1];
        for (int i = 0; i < n; i++) {
            String key = keys.get(i);
            labels[i] = "Show " + appLabel(key);
            actions[i] = () -> {
                Set<String> now = settings.hiddenApps();
                now.remove(key);
                settings.setHiddenApps(now);
                loadApps();
                if (now.isEmpty()) hidePrompt();
                else showHiddenApps();
            };
        }
        labels[n] = "Done";
        actions[n] = this::hidePrompt;
        prompt.ask("Hidden Apps", "Choose an app to put it back on Home.", labels, actions, null);
        showPrompt();
    }

    private String appLabel(String key) {
        if (AppEntry.SETTINGS.equals(key)) return "Settings";
        try {
            PackageManager pm = getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(key, 0)).toString();
        } catch (PackageManager.NameNotFoundException e) {
            return Brand.of(key, key).name;
        }
    }

    private void askOriginalOrder() {
        prompt.ask("Use the original order?", "The apps go back to Glass Home's order. Hidden apps stay hidden.",
                new String[] {"Original Order", "Cancel"}, new Runnable[] {() -> {
                    settings.setAppOrder(new ArrayList<>());
                    loadApps();
                    hidePrompt();
                }, this::hidePrompt}, null);
        showPrompt();
    }

    // ---- Fire OS cleanup --------------------------------------------------------------------

    /** After the update check on coming back, so an update is offered first. */
    static final long CLEANUP_CHECK_MS = UPDATE_CHECK_MS + 3000;
    private FireOsCleanup.Status cleanup;

    /** Each Amazon app Fire OS turns back on is told once, when Home is free. */
    private final Runnable cleanupCheck = () -> worker.execute(() -> {
        FireOsCleanup.Status status = checkCleanup();
        main.post(() -> {
            cleanup = status;
            if (isDestroyed()) return;
            Set<String> noticed = settings.cleanupNoticed();
            // One turned off again since is told again, should it come back
            if (noticed.retainAll(status.backOn)) settings.setCleanupNoticed(noticed);
            if (!noticed.containsAll(status.backOn) && homeIsFree()) showCleanup(false);
        });
    });

    /** Checks the Amazon apps, remembering those seen turned off. */
    private FireOsCleanup.Status checkCleanup() {
        Set<String> seen = settings.cleanupSeenOff();
        int before = seen.size();
        FireOsCleanup.Status status = FireOsCleanup.check(this, seen);
        if (seen.size() != before) settings.setCleanupSeenOff(seen);
        return status;
    }

    /** What became of the Amazon apps turned off at setup; {@code asked} from Home Screen settings, looked at afresh. */
    private void showCleanup(boolean asked) {
        if (asked || cleanup == null) cleanup = checkCleanup();
        FireOsCleanup.Status status = cleanup;
        if (status.backOn.isEmpty()) {
            prompt.ask("Amazon apps are still off", status.off == 0
                            ? "None of the Amazon apps turned off at setup are on this TV."
                            : "All " + status.off + " Amazon apps turned off at setup are still off.",
                    new String[] {"OK"}, new Runnable[] {this::hidePrompt}, null);
        } else {
            prompt.ask("Fire OS turned apps back on", "Fire OS has turned " + FireOsCleanup.describe(this, status.backOn)
                            + " back on, as it can after an update. Glass Home can't turn them off itself: that takes ADB from a computer.",
                    new String[] {"OK"}, new Runnable[] {this::hidePrompt}, null);
            settings.setCleanupNoticed(new LinkedHashSet<>(status.backOn));
        }
        showPrompt();
    }

    private String cleanupSummary() {
        if (cleanup == null) cleanup = checkCleanup();
        if (!cleanup.backOn.isEmpty()) return cleanup.backOn.size() + " turned back on by Fire OS: select for more";
        return cleanup.off == 0 ? "None of them are on this TV" : "All " + cleanup.off + " are still off";
    }

    // ---- Control Center ---------------------------------------------------------------------

    private void openControlCenter() {
        control.setStatus(SystemControls.canSleep(this), SystemControls.networkStatus(this), SystemControls.wifiBars(this),
                "", SystemControls.sleepMinutesLeft(this));
        SystemControls.bluetoothStatus(this, status -> main.post(() -> control.setBluetooth(status)));
        if (settings.showSystemStats()) {
            long[] m = SystemControls.memory(this), d = SystemControls.storage();
            control.setStats(m[0], m[1], d[0], d[1]);
        } else {
            control.setStats(0, 0, 0, 0);
        }
        control.reset();
        control.setVisibility(View.VISIBLE);
        control.setAlpha(Ui.reducedMotion ? 1f : 0f);
        // Faded as one GPU layer, drawn once: faded as itself, its scrim and glass were drawn offscreen every frame
        control.animate().alpha(1f).setDuration(Ui.reducedMotion ? 0 : 200).setInterpolator(Ui.EASE).withLayer().start();
        capsule.setControlOpen(true);
        // The panel takes the widgets' place while it is open
        weather.animate().alpha(0f).setDuration(Ui.reducedMotion ? 0 : 200).withLayer().start();
        control.requestFocus();
    }

    private void hideControlCenter() {
        hideControlCenter(false);
    }

    private void hideControlCenter(boolean atOnce) {
        control.animate().cancel();
        control.setVisibility(View.GONE);
        capsule.setControlOpen(false);
        weather.animate().cancel();
        if (atOnce || Ui.reducedMotion) weather.setAlpha(1f - homeLift);
        else weather.animate().alpha(1f - homeLift).setDuration(200).withLayer().start();
    }

    private void closeControlCenter() {
        hideControlCenter();
        capsule.setItem(ClockCapsule.CONTROL);
        focusCapsule();
    }

    private static final int[] TIMER_STEPS = {15, 30, 60, 90};

    private void onControl(ControlCenter.Item item) {
        switch (item) {
            case SLEEP:
                if (SystemControls.sleepNow(this)) closeControlCenter();
                else Toast.makeText(this, "Sleep is off, or needs the Home service (Home Screen settings)", Toast.LENGTH_LONG).show();
                return;
            case TIMER:
                if (!SystemControls.canSleep(this)) {
                    Toast.makeText(this, "The sleep timer needs Sleep (Home Screen settings)", Toast.LENGTH_LONG).show();
                    return;
                }
                // Off → 15 → 30 → 60 → 90 minutes → off
                int left = SystemControls.sleepMinutesLeft(this), next = 0;
                for (int step : TIMER_STEPS) {
                    if (step > left + 1) {
                        next = step;
                        break;
                    }
                }
                SystemControls.setSleepTimer(this, next);
                control.setTimerMinutes(next);
                return;
            case WIFI:
                SystemControls.open(this, SystemControls.wifiSettings());
                return;
            case BLUETOOTH:
                SystemControls.open(this, SystemControls.bluetoothSettings());
                return;
            case MIRRORING:
                // Fire TV's mirroring screen (open to other apps); failing that, Display & Sounds, where it can be enabled
                List<Intent> mirror = new ArrayList<>();
                mirror.add(SystemControls.mirroring(this));
                mirror.addAll(java.util.Arrays.asList(SystemControls.displaySettings()));
                SystemControls.open(this, mirror.toArray(new Intent[0]));
                return;
            case ACCESSIBILITY:
                SystemControls.open(this, SystemControls.accessibilitySettings());
                return;
            case DISPLAY:
                SystemControls.open(this, SystemControls.displaySettings());
                return;
            default:
                hideControlCenter();
                capsule.setItem(ClockCapsule.PROFILE);
                openSettings();
        }
    }

    /** From the capsule, Down returns to the page underneath: the widgets on Home. */
    private void leaveCapsuleDown() {
        if (page == HOME) focusWeather(View.FOCUS_DOWN);
        else focusPage();
    }

    /** Whether HomeButtonService has been turned on (over ADB; Fire TV has no screen for it). */
    private boolean homeButtonServiceOn() {
        String enabled = android.provider.Settings.Secure.getString(getContentResolver(),
                android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return enabled != null && enabled.contains(getPackageName() + "/" + HomeButtonService.class.getName());
    }

    private void onSettingChosen(SettingsPanel.Option option) {
        if (option.action && "WIDGETS".equals(option.section)) {
            locationDialog = new LocationDialog(this, location, pagesNet, this::changeLocation);
            locationDialog.setOnDismissListener(dialog -> {
                if (locationDialog == dialog) locationDialog = null;
            });
            locationDialog.show();
            return;
        }
        if (option.action && TMDB_SECTION.equals(option.section)) {
            openKeyWindow();
            return;
        }
        if (option.toggle && STACK_SECTION.equals(option.section)) {
            int on = 0;
            for (int i = 0; i < panel.optionCount(); i++) {
                SettingsPanel.Option o = panel.option(i);
                if (STACK_SECTION.equals(o.section) && o.checked) on++;
            }
            if (on == 0) {
                // One widget always shows
                option.checked = true;
                panel.invalidate();
                Toast.makeText(this, "One widget stays on", Toast.LENGTH_SHORT).show();
                return;
            }
            saveStackPages();
            if ("PRAYER".equals(option.key)) refreshSettingsRows();   // its reckoning's rows come or go
            return;
        }
        if (option.action && PRAYER_SECTION.equals(option.section)) {
            if (METHOD_ROW.equals(option.title)) {
                settings.setPrayerMethod(PrayerTimes.Method.of(settings.prayerMethod()).next().name());
            } else {
                settings.setPrayerHanafi(!settings.prayerHanafi());
            }
            weather.setPrayer(PrayerTimes.forHome(settings));
            refreshSettingsRows();
            return;
        }
        if (option.action && SPORTS_SECTION.equals(option.section)) {
            openTeams();
            return;
        }
        if (option.action && option.section.equals("APPS")) {
            closeSettings();
            if (option.title.equals("Hidden Apps")) showHiddenApps();
            else askOriginalOrder();
            return;
        }
        if (option.action && option.section.equals("FIRE OS")) {
            closeSettings();
            showCleanup(true);
            return;
        }
        if (option.toggle && MEMORY_ROW.equals(option.title)) {
            settings.setShowSystemStats(option.checked);
            return;
        }
        if (option.action && RESTART_ROW.equals(option.title)) {
            restartGlassHome();
            return;
        }
        if (option.action && option.section.equals("STORAGE")) {
            clearCache();
            return;
        }
        if (option.action && option.section.equals("UPDATES")) {
            closeSettings();
            checkForUpdate(true);
            return;
        }
        if (option.toggle && option.section.equals("HOME BUTTON")) {
            settings.setHomeButtonOpensGlassHome(option.checked);
            if (option.checked) HomeServiceRecovery.restore(this);   // Fire OS may have turned the service off meanwhile
            return;
        }
        if (option.toggle && option.section.equals("REMOTE")) {
            settings.setMenuHoldOpensFirePlayer(option.checked);
            if (option.checked) HomeServiceRecovery.restore(this);   // Fire OS may have turned the service off meanwhile
            return;
        }
        if (option.toggle && option.section.equals("CONTROL CENTER")) {
            if (option.checked) {
                SystemControls.allowSleep(this);
            } else {
                SystemControls.releaseSleep(this);
                SystemControls.setSleepTimer(this, 0);
            }
            return;
        } else if (option.toggle && option.section.equals("HOME ROW")) {
            settings.setHomeContinue(option.checked);
            if (option.checked) refreshContinue();
            else showHomeRow();
            return;
        } else if (option.toggle) {
            settings.setFeaturedTitles(option.checked);
        } else if (option.section.equals("WIDGETS")) {
            settings.setWidgetLayout(option.value);
            weather.setLayout(option.value);
            return;
        } else if (option.section.equals("SOURCES")) {
            settings.setSourcesLook(option.value);
            return;
        } else if (option.section.equals(FIREPLAYER_PROFILE)) {
            chooseFireplayerProfile(option.value);
            return;
        } else {
            settings.setBackground(option.value);
            if (!option.value.equals(backgroundName)) {
                background = null;
                backgroundSlide = null;
                backgroundSmall = backgroundFrost = null;
            }
        }
        representCurrentApp();
    }

    /**
     * Another FirePlayer profile chosen: its Continue Watching fills Home, Movies and TV Shows. The last one's cards go at
     * once, so another person's never linger, and the new one's list is asked for and watched.
     */
    private void chooseFireplayerProfile(String id) {
        boolean first = false;
        for (ContinueWatching.Profile p : fireplayerProfiles) if (p.id.equals(id)) first = p.first;
        String chosen = first ? null : id;
        if (java.util.Objects.equals(chosen, settings.fireplayerProfile())) return;   // already the one shown
        settings.setFireplayerProfile(chosen);
        showContinue(ContinueWatching.Lists.NONE);
        continueStale = true;
        refreshContinue();
        continueWatcher.answered(chosen);   // its list is the one watched from now (FirePlayer's answer confirms it)
    }

    /** Puts focus back where it was: the remembered app (and with it the scroll position), the hero or the weather card. */
    private void restoreFocus() {
        grid.post(() -> {
            // An alert asking about an update keeps focus, whatever was focused before it
            if (prompt.isOpen()) {
                prompt.requestFocus();
                return;
            }
            switch (lastZone) {
                case OVERLAY:
                    if (detail.isOpen()) detail.requestFocus();
                    else focusWeather();
                    break;
                case KEY:
                    if (keyWindow.isOpen()) keyWindow.focusField();
                    else if (panel.isOpen()) panel.requestFocus();
                    else focusCapsule();
                    break;
                case TEAMS:
                    if (teamsWindow.isOpen()) teamsWindow.requestFocus();
                    else if (panel.isOpen()) panel.requestFocus();
                    else focusCapsule();
                    break;
                case SETTINGS:
                    if (panel.isOpen()) panel.requestFocus();
                    else focusCapsule();
                    break;
                case CAPSULE:
                    focusCapsule();
                    break;
                case SOURCE:
                    focusSource();
                    break;
                case SOURCES:
                    if (sources.isOpen()) sources.requestFocus();
                    else focusSource();
                    break;
                case UPDATE:
                    if (prompt.isOpen()) prompt.requestFocus();
                    else if (page != HOME) focusPage();
                    else focusGrid(lastFocused);
                    break;
                case TABS:
                    focusTabs();
                    break;
                case CONTROL:
                    if (control.isOpen()) control.requestFocus();
                    else focusCapsule();
                    break;
                case HOME_ROW:
                    if (page == HOME) focusHomeRow();
                    else focusPage();
                    break;
                case PAGE:
                    focusPage();
                    break;
                case PAGE_DETAIL:
                    if (titleDetail.isOpen()) titleDetail.requestFocus();
                    else focusPage();
                    break;
                case DETAILS:
                case EPISODES:
                    // The details (or episodes) keep the remote while open; focus itself is their card's, beneath them
                    if (infoPage != null) focusCard(infoPage);
                    else if (page != HOME) focusPage();
                    else focusGrid(lastFocused);
                    break;
                case HERO:
                    if (stage.hasAction()) focusHero();
                    else focusGrid(lastFocused);
                    break;
                case WEATHER:
                    focusWeather();
                    break;
                default:
                    if (focusedPosition() != lastFocused) focusGrid(lastFocused);
                    break;
            }
        });
    }

    // ---- Remote input -----------------------------------------------------------------------

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        lastKeyAt = SystemClock.uptimeMillis();
        // Android's own copy of a key already played from those kept (it can pass a key on after the service took
        // it, when the main thread was slow to answer): played once is enough
        if (playedAlready(event)) return true;
        // The arrow still held stops repeating when it comes up, or when another key goes down (as Android's own would)
        if (stillHeld != null) {
            boolean same = event.getKeyCode() == stillHeld.getKeyCode();
            if (same ? event.getAction() == KeyEvent.ACTION_UP
                    : event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                stopHeldRepeat();
            }
        }
        HomeButtonService.homeBusy();
        snapshotLater(SNAPSHOT_IDLE_MS);
        int code = event.getKeyCode();
        int direction = direction(code);
        if (direction != 0) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) cancelPressIn();
            if (event.getAction() == KeyEvent.ACTION_DOWN && acceptStep(event)) {
                String before = focusSignature();
                if (moving != null && zone() == Zone.GRID) moveTile(direction, event.getRepeatCount() == 0);
                else move(direction);
                // Fire TV's faint tick when focus moved on the Home page (not the browse pages)
                if (page == HOME && tabs.selected() == HOME && !before.equals(focusSignature())) navSounds.play(direction);
            }
            return true;
        }
        // A press begun before the update alert came up (Select, Menu, Back) is no answer to it, whenever it reaches here
        if (zone() == Zone.UPDATE && event.getDownTime() < promptShownAt
                && (isSelect(code) || code == KeyEvent.KEYCODE_MENU || code == KeyEvent.KEYCODE_BACK)) {
            return true;
        }
        // Likewise Back or ☰ begun before a tile's menu opened
        if (zone() == Zone.TILE_MENU && event.getDownTime() < tileMenuShownAt
                && (code == KeyEvent.KEYCODE_MENU || code == KeyEvent.KEYCODE_BACK)) {
            return true;
        }
        if (isSelect(code)) {
            // Activate on release, once per press; holding Select does not repeat it
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (event.getRepeatCount() == 0) {
                    selectArmed = true;
                    if (moving == null && zone() == Zone.GRID) main.postDelayed(pressIn, PRESS_IN_MS);
                } else if (selectArmed && moving == null && zone() == Zone.GRID
                        && event.getEventTime() - event.getDownTime() >= TILE_HOLD_MS) {
                    // Held on a tile: its menu, and the release that follows is no press
                    selectArmed = false;
                    main.removeCallbacks(pressIn);
                    openTileMenu();
                } else if (selectArmed && zone() == Zone.SETTINGS && !panel.isMoving()
                        && event.getEventTime() - event.getDownTime() >= TILE_HOLD_MS && panel.startMove()) {
                    // Held on one of the Smart Stack's widgets: it lifts, to be put in order
                    selectArmed = false;
                } else if (selectArmed && (zone() == Zone.PAGE || zone() == Zone.HOME_ROW) && focusedContinueItem() != null
                        && event.getEventTime() - event.getDownTime() >= TILE_HOLD_MS) {
                    // Likewise on a Continue Watching card (other cards keep their press on release)
                    selectArmed = false;
                    openCardMenu();
                }
            } else if (event.getAction() == KeyEvent.ACTION_UP) {
                boolean fire = selectArmed && !event.isCanceled();
                selectArmed = false;
                cancelPressIn();
                if (fire) activate();
            }
            return true;
        }
        if (code == KeyEvent.KEYCODE_MENU) {
            // The remote's ☰ button: once per press, to the tab bar and back. On release, as holding it
            // opens FirePlayer (HomeButtonService), and nothing here should move first
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (event.getRepeatCount() == 0) menuArmed = true;
            } else if (event.getAction() == KeyEvent.ACTION_UP) {
                // Held, FirePlayer is opening for it: whatever the Home service did, as only it opens FirePlayer
                boolean held = event.getDownTime() == HomeButtonService.menuHoldTaken;
                boolean fire = menuArmed && !event.isCanceled() && !held;
                menuArmed = false;
                if (fire) onMenu();
            }
            return true;
        }
        int step = stackStep(code);
        if (step != 0 && zone() == Zone.WEATHER && WidgetPanel.STACK.equals(weather.layout())) {
            // Play/Pause on the Smart Stack scrolls it, once per press; elsewhere the media keys keep their usual job
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) weather.turn(step);
            return true;
        }
        return super.dispatchKeyEvent(event);   // Back reaches onBackPressed; Home is never handled here
    }

    /** Play/Pause and fast-forward turn the Smart Stack to the next widget, rewind to the previous. */
    private static int stackStep(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                return 1;
            case KeyEvent.KEYCODE_MEDIA_REWIND:
                return -1;
            default:
                return 0;
        }
    }

    /** Navigation ticks asked for so far (tests). */
    int navTicks() {
        return navSounds.requests;
    }

    /** Where focus is, as far as the arrows can move it: unchanged after a move, nothing moved. */
    private String focusSignature() {
        return zone() + "/" + focusedPosition() + "/" + capsule.item() + "/" + tabs.selected() + "/" + weather.focusedKind()
                + "/" + panel.focusedIndex() + "/" + control.focusedItem() + "/" + tileMenu.isOpen() + tileMenu.focusedIndex()
                + "/" + (homeRow == null ? -1 : homeRow.focusedColumn()) + "/" + infoWindow.focusedButton() + "/" + episodesWindow.focusKey();
    }

    private static int direction(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT: return View.FOCUS_LEFT;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return View.FOCUS_RIGHT;
            case KeyEvent.KEYCODE_DPAD_UP: return View.FOCUS_UP;
            case KeyEvent.KEYCODE_DPAD_DOWN: return View.FOCUS_DOWN;
            default: return 0;
        }
    }

    private static boolean isSelect(int code) {
        return code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                || code == KeyEvent.KEYCODE_NUMPAD_ENTER || code == KeyEvent.KEYCODE_BUTTON_A;
    }

    /**
     * A fresh press always moves. While a direction is held, the remote's auto-repeat is paced:
     * nothing for the first 300 ms, then one step per 110 ms however fast repeats arrive, so a
     * hold glides tile by tile without skipping.
     */
    private boolean acceptStep(KeyEvent event) {
        long t = event.getEventTime();
        freshPress = event.getRepeatCount() == 0;
        if (event.getRepeatCount() == 0) {
            lastStepTime = t;
            return true;
        }
        if (t - event.getDownTime() < Ui.KEY_REPEAT_DELAY_MS || t - lastStepTime < Ui.KEY_REPEAT_MS) return false;
        lastStepTime = t;
        return true;
    }

    private void move(int direction) {
        switch (zone()) {
            case OVERLAY:
                return;   // arrows stay inside the overlay; Back closes it
            case SETTINGS:
                if (panel.isMoving()) {
                    // A lifted widget goes up or down past its neighbours
                    if (direction == View.FOCUS_UP) panel.moveRow(-1);
                    else if (direction == View.FOCUS_DOWN) panel.moveRow(1);
                    return;
                }
                // A fresh press past either end goes round to the other; a held key stops there (as in FirePlayer)
                if (direction == View.FOCUS_UP) panel.moveFocus(-1, freshPress);
                else if (direction == View.FOCUS_DOWN) panel.moveFocus(1, freshPress);
                return;
            case KEY:
                keyWindow.move(direction);
                return;
            case TEAMS:
                teamsWindow.move(direction, freshPress);
                return;
            case PAGE_DETAIL:
                if (direction == View.FOCUS_LEFT) titleDetail.left();
                else if (direction == View.FOCUS_RIGHT) titleDetail.right();
                return;
            case DETAILS:
                // Along the buttons; Up and Down stay in the window
                if (direction == View.FOCUS_LEFT) infoWindow.left();
                else if (direction == View.FOCUS_RIGHT) infoWindow.right();
                return;
            case EPISODES:
                episodesWindow.move(direction);
                return;
            case TABS:
                // Moving along the tabs selects them; the page follows once the selection rests
                if (direction == View.FOCUS_LEFT && tabs.selected() > 0) {
                    selectTab(tabs.selected() - 1, true);
                } else if (direction == View.FOCUS_LEFT) {
                    flushTab();
                    focusSource();
                } else if (direction == View.FOCUS_RIGHT) {
                    if (tabs.selected() < tabs.count() - 1) {
                        selectTab(tabs.selected() + 1, true);
                    } else {
                        capsule.setItem(ClockCapsule.CONTROL);
                        focusCapsule();
                    }
                } else if (direction == View.FOCUS_DOWN) {
                    flushTab();
                    focusPage();
                }
                return;
            case PAGE:
                ShelfPage sp = currentPage();
                if (direction == View.FOCUS_UP) {
                    if (!sp.up()) focusTabs();
                } else if (direction == View.FOCUS_DOWN) {
                    sp.down();
                } else if (direction == View.FOCUS_LEFT) {
                    sp.left();
                } else {
                    sp.right(freshPress);
                }
                return;
            case HOME_ROW:
                if (direction == View.FOCUS_UP) {
                    // Back to the last row of apps, where focus came from
                    leaveHomeRow(true);
                    focusGrid(lastFocused);
                } else if (direction == View.FOCUS_LEFT) {
                    homeRow.left();
                } else if (direction == View.FOCUS_RIGHT) {
                    homeRow.right(freshPress);
                }
                return;
            case HERO:
                if (direction == View.FOCUS_RIGHT) focusWeather(View.FOCUS_RIGHT);
                else if (direction == View.FOCUS_UP) focusTabs();
                else if (direction == View.FOCUS_DOWN) focusGrid(lastFocused);
                return;
            case WEATHER:
                // Glances moves between its squares first; the Smart Stack turns with Right
                if (weather.move(direction)) return;
                if (direction == View.FOCUS_LEFT && stage.hasAction()) {
                    focusHero();
                } else if (direction == View.FOCUS_UP) {
                    capsule.setItem(ClockCapsule.CONTROL);
                    focusCapsule();
                }
                else if (direction == View.FOCUS_DOWN) focusGrid(lastFocused);
                return;
            case CAPSULE:
                // Control Center and the avatar take focus in turn; the capsule sits at the right end of
                // the top bar, so Up from it ends on the tabs too
                if (direction == View.FOCUS_DOWN) leaveCapsuleDown();
                else if (direction == View.FOCUS_UP) focusTabs();
                else if (direction == View.FOCUS_RIGHT && capsule.item() == ClockCapsule.CONTROL) capsule.setItem(ClockCapsule.PROFILE);
                else if (direction == View.FOCUS_LEFT && capsule.item() == ClockCapsule.PROFILE) capsule.setItem(ClockCapsule.CONTROL);
                else if (direction == View.FOCUS_LEFT) focusTabs();
                return;
            case CONTROL:
                if (!control.move(direction) && direction == View.FOCUS_UP) closeControlCenter();
                return;
            case SOURCE:
                // The button sits at the left end of the top bar: Right goes along to the tabs
                if (direction == View.FOCUS_RIGHT || direction == View.FOCUS_UP) focusTabs();
                else if (direction == View.FOCUS_DOWN) focusPage();
                return;
            case SOURCES:
                if (!sources.move(direction)) closeSources();
                return;
            case UPDATE:
                if (direction == View.FOCUS_UP) prompt.move(-1);
                else if (direction == View.FOCUS_DOWN) prompt.move(1);
                return;
            case TILE_MENU:
                if (direction == View.FOCUS_UP) tileMenu.move(-1);
                else if (direction == View.FOCUS_DOWN) tileMenu.move(1);
                return;
            default:
                moveInGrid(direction);
        }
    }

    /** Adjacent tile left/right, same column up/down, and no wrapping at row or grid edges. */
    /** The arrow being handled was just pressed, not held: only then does a row of apps wrap round. */
    private boolean freshPress = true;

    private void moveInGrid(int direction) {
        int count = adapter.getItemCount();
        if (count == 0) {
            if (direction == View.FOCUS_UP) focusWeather(View.FOCUS_UP);
            return;
        }
        int pos = focusedPosition();
        if (pos == RecyclerView.NO_POSITION) {
            focusGrid(lastFocused);
            return;
        }
        int column = pos % Ui.COLUMNS, row = pos / Ui.COLUMNS, target = pos;
        switch (direction) {
            case View.FOCUS_LEFT:
                // Past either end of a row of apps, round to its other end
                if (column > 0) target = pos - 1;
                else if (freshPress) target = Math.min(row * Ui.COLUMNS + Ui.COLUMNS - 1, count - 1);
                break;
            case View.FOCUS_RIGHT:
                if (column < Ui.COLUMNS - 1 && pos + 1 < count) target = pos + 1;
                else if (freshPress) target = row * Ui.COLUMNS;
                break;
            case View.FOCUS_UP:
                if (row == 0) {
                    // Into the hero if it has an action, otherwise the widgets
                    flushPendingPresent();
                    if (stage.hasAction()) focusHero();
                    else focusWeather(View.FOCUS_UP);
                    return;
                }
                target = pos - Ui.COLUMNS;
                break;
            case View.FOCUS_DOWN:
                if (pos + Ui.COLUMNS < count) target = pos + Ui.COLUMNS;
                else if ((row + 1) * Ui.COLUMNS < count) target = count - 1;   // shorter row: its nearest tile
                else if (homeRowShown()) {
                    // Below the last row of apps: Home's Continue Watching
                    enterHomeRow(true);
                    return;
                }
                break;
            default:
                break;
        }
        if (target != pos) focusGrid(target);
    }

    private void activate() {
        switch (zone()) {
            case OVERLAY:
                return;
            case SETTINGS:
                panel.choose();
                return;
            case KEY:
                keyWindow.choose();
                return;
            case TEAMS:
                teamsWindow.choose();
                return;
            case CAPSULE:
                if (capsule.item() == ClockCapsule.CONTROL) openControlCenter();
                else openSettings();
                return;
            case SOURCE:
                openSources();
                return;
            case SOURCES:
                sources.choose();
                return;
            case UPDATE:
                prompt.choose();
                return;
            case TILE_MENU:
                tileMenu.choose();
                return;
            case CONTROL:
                control.select();
                return;
            case TABS:
                flushTab();
                focusPage();
                return;
            case PAGE:
                currentPage().select();
                return;
            case HOME_ROW:
                homeRow.select();
                return;
            case DETAILS:
                if (infoWindow.focusedButton() == 1) openEpisodes();
                else resumeFromInfo();
                return;
            case EPISODES:
                if (episodesWindow.failed()) {
                    retryEpisodes();
                    return;
                }
                ContinueWatching.Episode chosen = episodesWindow.select();
                if (chosen != null) playEpisode(chosen);
                return;
            case PAGE_DETAIL:
                PageModel.Action a = titleDetail.focusedAction();
                if (a != null && a.appKey != null) open(titleDetail.feature() == null ? null : titleDetail.feature().ref, a.appKey);
                return;
            case HERO:
                if (presentedApp != null) launch(presentedApp);
                return;
            case WEATHER:
                openWidget(weather.focusedKind());
                return;
            default:
                if (moving != null) {
                    placeTile(true);
                    return;
                }
                int pos = focusedPosition();
                if (pos != RecyclerView.NO_POSITION) onLaunch(adapter.get(pos), pos);
        }
    }

    /**
     * Back unwinds one level: an overlay; a page's shelves back to its hero, then to the tab bar,
     * then to Home; on Home, the hero, weather or capsule back to the apps, then lower rows; at
     * the root it behaves as usual.
     */
    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        switch (zone()) {
            case OVERLAY:
                closeDetail();
                return;
            case SETTINGS:
                if (panel.isMoving()) panel.drop();   // a lifted widget put down where it is
                else closeSettings();
                return;
            case KEY:
                closeKeyWindow();
                return;
            case TEAMS:
                teamsWindow.back();
                return;
            case CONTROL:
                closeControlCenter();
                return;
            case SOURCES:
                closeSources();
                return;
            case TILE_MENU:
                closeTileMenu(true, false);
                return;
            case UPDATE:
                Runnable then = prompt.backAction();
                hidePrompt();
                if (then != null) then.run();
                return;
            case PAGE_DETAIL:
                closeDetailPage();
                return;
            case DETAILS:
                closeInfo(true);
                return;
            case EPISODES:
                closeEpisodes();
                return;
            case PAGE:
                if (!currentPage().back()) focusTabs();
                return;
            case HOME_ROW:
                // To the top of Home
                leaveHomeRow(true);
                homeRow.resetShelf();
                focusGrid(lastDockColumn);
                return;
            case TABS:
                if (page != HOME) {
                    selectTab(HOME, false);
                    focusTabs();
                } else {
                    focusHomeContent();
                }
                return;
            case CAPSULE:
            case SOURCE:
                if (page == HOME) focusGrid(lastFocused);
                else focusTabs();
                return;
            case HERO:
            case WEATHER:
                focusGrid(lastFocused);
                return;
            default:
                if (moving != null) {
                    placeTile(true);
                    return;
                }
                if (focusedPosition() >= Ui.COLUMNS) {
                    focusGrid(lastDockColumn);
                    return;
                }
                // A home screen has nothing behind it. On Fire TV, Glass Home is the home screen when the Home
                // button leads here, even though Fire OS still names Amazon's launcher as the default
                if (isDefaultHome() || (homeButtonServiceOn() && settings.homeButtonOpensGlassHome())) return;
                super.onBackPressed();
        }
    }

    private boolean isDefaultHome() {
        Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        ResolveInfo info = getPackageManager().resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
        return info != null && info.activityInfo != null && getPackageName().equals(info.activityInfo.packageName);
    }

    /**
     * Back from an app, what comes over the network (scores, a browse page) is fetched again once
     * the first frames are drawn, so that its answer does not land while Home comes in.
     */
    private final Runnable resumeRefresh = new Runnable() {
        @Override
        public void run() {
            if (!resumed || isFinishing() || isDestroyed()) return;
            long now = SystemClock.uptimeMillis();
            long quiet = now - lastKeyAt;
            if (quiet < RETURN_IDLE_MS && now - resumedAt < RETURN_REFRESH_MAX_MS) {
                main.postDelayed(this, RETURN_IDLE_MS - quiet);
                return;
            }
            refreshAfterReturn();
        }
    };

    private void refreshAfterReturn() {
        // A page is fetched again only once it is due, as showPage does: the answer rebuilds every row of it
        if (page != HOME && pages[page].hasModel()) {
            if (pages[page].age() > (page == SPORTS ? SPORTS_LIVE_MS : CATALOG_REFRESH_MS)) loadPage(page);
            else if (page == SPORTS) scheduleSports();   // its live scores' timer went with the pause
        }
        // Movies and TV Shows ask each time they come back; Home only if FirePlayer said its list changed meanwhile,
        // as asking starts FirePlayer if Fire OS has closed it. Not again when it was asked as Home came back (onResume)
        if (wantsContinue(page) && (page != HOME || continueStale) && continueAskedAt < resumedAt) refreshContinue();
        // Your teams' scores only once due (every ten minutes, every minute while one plays), not on every return
        if (!teamsFetching) {
            long since = SystemClock.elapsedRealtime() - teamsFetchedAt;
            long every = teamsLive ? SPORTS_LIVE_MS : SPORTS_IDLE_MS;
            main.removeCallbacks(teamsTick);
            if (since >= every) refreshMyTeams();
            else main.postDelayed(teamsTick, every - since);
        }
        HomeServiceRecovery.restore(this);
    }

    // ---- Lifecycle --------------------------------------------------------------------------

    @Override
    protected void onResume() {
        super.onResume();
        main.removeCallbacks(pauseSnapshot);
        boolean back = stopped;
        stopped = false;
        resumed = true;
        inFront = true;
        resumedAt = SystemClock.uptimeMillis();
        focusedSinceResume = hasWindowFocus();
        boolean shownBefore = everResumed;
        everResumed = true;
        // Artwork that missed the network and whose retry was dropped as Home left: tried again from the start soon
        // (here, not in resumeRefresh, which a Home-button trip can skip)
        if (continueArtOwed && wantsContinue(page)) {
            continueArtTries = 0;
            main.removeCallbacks(continueArtRetry);
            main.postDelayed(continueArtRetry, RESUME_REFRESH_MS);
            continueArtRetryPosted = true;
        }
        HomeButtonService.glassHomeResumed();
        // A key saved in FirePlayer meanwhile (or FirePlayer just installed): the two made one
        syncKey(false);
        capsule.updateTime();
        clock.start();
        restoreFocus();
        openedFromRow = false;
        // FirePlayer said its list changed while Home was away (a film played on, a Remove there), or a title was opened
        // from here: asked now, off the main thread, rather than with the rest of the return (resumeRefresh), so the row
        // never shows for a moment a title taken off meanwhile, or the old order. Not on Home's first showing, nor when
        // the list is stale only for another reason (FirePlayer may not be running: resumeRefresh asks, keys quiet)
        if (back && shownBefore && continueStale && continueNoticed && wantsContinue(page)) refreshContinue();
        // A newer Glass Home on GitHub: looked for once Home is up, and offered when nothing is open
        current = this;
        main.postDelayed(updateCheck, UPDATE_CHECK_MS);
        main.removeCallbacks(cleanupCheck);
        main.postDelayed(cleanupCheck, CLEANUP_CHECK_MS);
        main.removeCallbacks(offerPending);
        if (pendingUpdate != null) main.postDelayed(offerPending, UPDATE_CHECK_MS / 4);
        if (readyApk != null && !downloading && readyApk.isFile()) {
            // Downloaded while Home was away: Fire OS's installer now
            java.io.File apk = readyApk;
            readyApk = null;
            main.post(() -> { if (resumed) install(apk); else readyApk = apk; });
        }
        scheduleSlides();
        main.removeCallbacks(weatherTick);
        weatherRetries = 0;   // back on Home: a failure is tried again soon, as at first
        long age = System.currentTimeMillis() - weather.lastUpdated();
        // Long out of date: fetched again once Home has settled, out of the way of the first presses
        main.postDelayed(weatherTick, age > 10 * 60 * 1000L ? (shownBefore ? RETURN_WEATHER_MS : FIRST_REFRESH_MS) : WEATHER_EVERY_MS - age);
        // Back from a trip through Amazon's home (the Home button pressed on Home), nothing else has run
        // meanwhile: nothing is fetched again, and the scores' timer kept going
        main.removeCallbacks(resumeRefresh);
        if (back || (!teamsFetching && !main.hasCallbacks(teamsTick))) main.postDelayed(resumeRefresh, shownBefore ? RESUME_REFRESH_MS : FIRST_REFRESH_MS);
        main.removeCallbacks(shownFallback);
        main.postDelayed(shownFallback, SHOWN_FALLBACK_MS);
        snapshotLater(SNAPSHOT_IDLE_MS);
    }

    /**
     * Glass Home's window is shown in front: whatever covered the trip back (see HomeButtonService)
     * can go. Not sooner: on the TV the window comes in some 350-500 ms after Glass Home's first
     * frame, and a cover fading meanwhile fades over black.
     */
    @Override
    public void onEnterAnimationComplete() {
        super.onEnterAnimationComplete();
        windowShown();
    }

    /**
     * The window has focus: it is in front and shown. The Fire TV Stick 4K Max doesn't always tell
     * of the enter animation on a trip back (the cover then stayed its full 2 s), so this counts too.
     */
    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            focusedSinceResume = true;
            HomeButtonService.tripLanded();
            windowShown();
            replayHeldKeys();
        } else {
            stopHeldRepeat();
        }
    }

    /**
     * Arrows and Select pressed after Glass Home came back but before its window had focus: Android drops those
     * (on the TV, the first presses for up to a couple of seconds after a film). The Home button service sees each key
     * first and keeps them here, and they are played as soon as the window has focus.
     */
    private final List<KeyEvent> heldKeys = new ArrayList<>();
    /** The window has had focus since Glass Home last came to the front. */
    private boolean focusedSinceResume;
    static final long TYPE_AHEAD_MS = 3000;

    /** Main thread, from the Home button service: true if the key is kept for later (see {@link #heldKeys}). */
    static boolean holdUntilFocused(KeyEvent event) {
        HomeActivity a = current;
        if (a == null || a.isFinishing() || a.isDestroyed() || a.hasWindowFocus()) return false;
        // The up of a press kept here is kept too, whenever it comes; any other up is not Glass Home's
        if (event.getAction() == KeyEvent.ACTION_UP) {
            if (!a.holdsDown(event)) return false;
            a.heldKeys.add(new KeyEvent(event));
            return true;
        }
        // On the way back, from the start of the trip (Amazon's home has focus meanwhile, under the cover): arrows are
        // kept, Select too, but only so that it doesn't reach Amazon's home (Home may not come back where the cover
        // shows it, so it is not played)
        boolean onItsWay = HomeButtonService.keysForGlassHome();
        if (!onItsWay && (!inFront || !a.resumed)) return false;
        // Fire OS passes a key the service was slow to answer on to the window with focus: that one isn't kept as well
        if (onItsWay && SystemClock.uptimeMillis() - event.getEventTime() > PASSED_ON_MS) return false;
        // Only on the way back, before the window first has focus: later, focus elsewhere is another window's (the
        // quick menu, Alexa) over Glass Home, and the keys are its own
        if (!onItsWay && (a.focusedSinceResume || a.lostTop || SystemClock.uptimeMillis() - a.resumedAt > TYPE_AHEAD_MS)) return false;
        if (!(typedAhead(event.getKeyCode()) || onItsWay && selects(event.getKeyCode()))) return false;
        // Full: on a trip the press is dropped rather than left to Amazon's home under the cover
        if (a.heldKeys.size() >= (onItsWay ? 64 : 16)) return onItsWay;
        a.heldKeys.add(new KeyEvent(event));
        return true;
    }

    /** Fire OS waits this long for the service's answer on a key, then passes it on (500 ms), less a margin. */
    static final long PASSED_ON_MS = 450;

    /** The trip back was overtaken (another window came up): what was kept for Glass Home goes. Main thread. */
    static void dropHeldKeys() {
        HomeActivity a = current;
        if (a != null && !a.hasWindowFocus()) a.heldKeys.clear();
    }

    /** Select, kept only on a trip on its way (played as a press: held, it is the card's menu, and that waits for focus). */
    private static boolean selects(int code) {
        return code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER;
    }

    /** Whether Glass Home's window has focus now. Main thread. */
    static boolean focusedNow() {
        HomeActivity a = current;
        return a != null && a.hasWindowFocus();
    }

    private boolean holdsDown(KeyEvent up) {
        for (KeyEvent e : heldKeys) {
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getKeyCode() == up.getKeyCode() && e.getDownTime() == up.getDownTime()) return true;
        }
        return false;
    }

    /**
     * Arrows only. Select is left as it was: a press kept here is played without its repeats, and Select held is the
     * card's and tile's menu.
     */
    private static boolean typedAhead(int code) {
        return code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT || code == KeyEvent.KEYCODE_DPAD_UP
                || code == KeyEvent.KEYCODE_DPAD_DOWN;
    }

    private void replayHeldKeys() {
        if (heldKeys.isEmpty()) return;
        List<KeyEvent> keys = new ArrayList<>(heldKeys);
        heldKeys.clear();
        long now = SystemClock.uptimeMillis();
        KeyEvent open = null;
        played.clear();
        for (KeyEvent e : keys) {
            if (now - e.getEventTime() > TYPE_AHEAD_MS) continue;
            if (selects(e.getKeyCode())) continue;   // kept only to keep it from Amazon's home (holdUntilFocused)
            dispatchKeyEvent(e);
            played.add(e);
            playedAt = now;
            if (e.getAction() == KeyEvent.ACTION_DOWN) open = e;
            else if (open != null && e.getKeyCode() == open.getKeyCode() && e.getDownTime() == open.getDownTime()) open = null;
        }
        // An arrow still held: Android makes no repeats of a press it never had, so they are made here till it comes up
        if (open != null) {
            stillHeld = open;
            stillHeldRepeats = 0;
            main.removeCallbacks(heldRepeat);
            main.postDelayed(heldRepeat, Math.max(0, open.getDownTime() + Ui.KEY_REPEAT_DELAY_MS - now));
        }
    }

    /** Keys played from those kept, and when: a copy of one coming later is dropped (see dispatchKeyEvent). */
    private final List<KeyEvent> played = new ArrayList<>();
    private long playedAt;
    private static final long PLAYED_COPY_MS = 1500;

    private boolean playedAlready(KeyEvent e) {
        if (played.isEmpty()) return false;
        if (SystemClock.uptimeMillis() - playedAt > PLAYED_COPY_MS) {
            played.clear();
            return false;
        }
        for (KeyEvent p : played) {
            // A replay is the same object (dispatched before it is listed); a copy has the same times and key
            if (p != e && p.getDownTime() == e.getDownTime() && p.getEventTime() == e.getEventTime() && p.getAction() == e.getAction()
                    && p.getKeyCode() == e.getKeyCode() && p.getRepeatCount() == e.getRepeatCount()) {
                played.remove(p);
                return true;
            }
        }
        return false;
    }

    private void stopHeldRepeat() {
        stillHeld = null;
        main.removeCallbacks(heldRepeat);
    }

    private KeyEvent stillHeld;
    private int stillHeldRepeats;
    private final Runnable heldRepeat = new Runnable() {
        @Override
        public void run() {
            KeyEvent down = stillHeld;
            long now = SystemClock.uptimeMillis();
            // Its up was missed somehow: never more than a few seconds of it
            if (down == null || !resumed || now - down.getDownTime() > HELD_REPEAT_MAX_MS) {
                stillHeld = null;
                return;
            }
            dispatchKeyEvent(KeyEvent.changeTimeRepeat(down, now, ++stillHeldRepeats));
            main.postDelayed(this, Ui.KEY_REPEAT_MS);
        }
    };
    private static final long HELD_REPEAT_MAX_MS = 6000;

    private void windowShown() {
        HomeButtonService.glassHomeShown();
    }

    /** After the Home button's trip, the time fades in once the cover (which shows none) has gone. */
    private final Runnable timeIn = () -> fadeTime(1f);
    private ValueAnimator timeAnim;
    /** When Glass Home last went out of sight; a Home press on Home brings it back far sooner than this. */
    private long stoppedAt = Long.MIN_VALUE / 2;
    static final long FROM_APP_MS = 1500;
    static final long TIME_IN_MS = 350;

    private void fadeTime(float to) {
        if (timeAnim != null) timeAnim.cancel();
        float from = clock.timeAlpha();
        if (to == from) return;
        if (to == 0f || Ui.reducedMotion) {
            clock.setTimeAlpha(to);
            capsule.setTimeAlpha(to);
            return;
        }
        timeAnim = ValueAnimator.ofFloat(from, to).setDuration(TIME_IN_MS);
        timeAnim.setInterpolator(Ui.EASE);
        timeAnim.addUpdateListener(a -> {
            float v = (float) a.getAnimatedValue();
            clock.setTimeAlpha(v);
            capsule.setTimeAlpha(v);
        });
        timeAnim.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator a) {
                // In front the cover may show the time again: it is the time now
                if (resumed && clock.timeAlpha() == 1f) retimeSnapshot(true);
            }
        });
        timeAnim.start();
    }

    /** Brought forward by the Home button (see HomeButtonService): back to Home with everything closed. */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (!intent.getBooleanExtra(HomeButtonService.EXTRA_HOME_BUTTON, false)) return;
        // Back from another app the cover shows no time: none until the cover has gone
        // (onEnterAnimationComplete), at the latest when it must have. Home pressed on Home keeps it.
        if (SystemClock.uptimeMillis() - stoppedAt > FROM_APP_MS) {
            fadeTime(0f);
            main.removeCallbacks(timeIn);
            main.postDelayed(timeIn, HomeButtonService.COVER_MAX_MS);
        }
        cancelLinkWait();
        dropArranging();
        // Everything changes at once, under the snapshot of Home that covers the trip back (see HomeSnapshot)
        if (locationDialog != null) locationDialog.dismiss();
        if (keyWindow.isOpen()) keyWindow.close();
        if (teamsWindow.isOpen()) teamsClosed(teamsWindow.close());
        if (panel.isOpen()) {
            panel.animate().cancel();
            panel.setVisibility(View.GONE);
        }
        if (control.isOpen()) hideControlCenter(true);
        if (detail.isOpen()) {
            detail.animate().cancel();
            detail.setVisibility(View.GONE);
        }
        if (titleDetail.isOpen()) {
            titleDetail.animate().cancel();
            titleDetail.setVisibility(View.GONE);
        }
        hideInfo(false);
        if (prompt.isOpen()) {
            prompt.animate().cancel();
            prompt.setVisibility(View.GONE);
        }
        if (page != HOME) showHomeAtOnce();
        // Back from a title opened on Home's Continue Watching row (Fire OS can pass through Amazon's home on the
        // way, which comes here as the Home button would): that row again, with Home moved up to show it
        boolean backToRow = openedFromRow && SystemClock.uptimeMillis() - stoppedAt > FROM_APP_MS && homeRowHasCards();
        openedFromRow = false;
        if (backToRow) {
            homeRow.requestFocus();
            lastZone = Zone.HOME_ROW;
            homeZone = Zone.HOME_ROW;
            setBarHidden(true, true);
            animateLift(1f, true);
            return;
        }
        if (homeLift > 0f || zone() == Zone.HOME_ROW || homeZone == Zone.HOME_ROW) {
            // From Home's Continue Watching row: the top of Home, at once, under the cover
            leaveHomeRow(false);
            homeRow.resetShelf();
            // Home as its snapshot (the cover over this trip) shows it, so nothing moves as the cover goes: where Home
            // last rested on the apps, or the top row
            int n = adapter.getItemCount();
            lastFocused = snapshotFocus >= 0 && snapshotFocus < n ? snapshotFocus : lastDockColumn;
            focusGrid(lastFocused);
        }
        lastZone = Zone.GRID;
        homeZone = Zone.GRID;
    }

    /**
     * Whether the screen is as the Home button brings it back (the Home tab, nothing open, focus on
     * the apps), so a snapshot of it can stand in for Glass Home while Fire OS makes the trip.
     */
    private boolean showingHomeAsTheHomeButtonLeavesIt() {
        return homeAsTheHomeButtonLeavesIt() && !snapshotStale;
    }

    private boolean homeAsTheHomeButtonLeavesIt() {
        return page == HOME && zone() == Zone.GRID && !barHidden && moving == null && homeLift == 0f;
    }

    /** Glass Home lost the top spot and has not been paused since. */
    private boolean lostTop;

    /** Losing the top spot comes before the pause: the Home button's cover goes up then (see HomeButtonService#losingTop). */
    @Override
    public void onTopResumedActivityChanged(boolean top) {
        super.onTopResumedActivityChanged(top);
        if (!resumed) return;
        if (!top) {
            dropArranging();
            lostTop = true;
            heldKeys.clear();
            HomeButtonService.losingTop(showingHomeAsTheHomeButtonLeavesIt());
        } else if (lostTop) {
            lostTop = false;
            HomeButtonService.glassHomeShown();   // never left after all: the cover goes again
        }
    }

    @Override
    protected void onPause() {
        heldKeys.clear();
        played.clear();
        stopHeldRepeat();
        main.removeCallbacks(continueArtRetry);
        if (continueArtRetryPosted) continueArtOwed = true;   // asked again when Home is back (onResume)
        continueArtRetryPosted = false;
        dropArranging();
        clock.stop();
        main.removeCallbacks(resumeRefresh);
        main.removeCallbacks(updateCheck);
        main.removeCallbacks(cleanupCheck);
        main.removeCallbacks(offerPending);
        resumed = false;
        inFront = false;
        lostTop = false;
        cancelLinkWait();
        main.removeCallbacks(shownFallback);
        main.removeCallbacks(takeSnapshot);
        // Leaving without opening anything is the Home button, as a rule: Home's snapshot covers Amazon's home at once
        HomeButtonService.leftUnexpectedly(showingHomeAsTheHomeButtonLeavesIt());
        // The snapshot shows Home as it is now: copied again only if Home has been drawn since (focus
        // moved on to the app just opened, the clock turned…), as its stand-in on the way back must match it.
        // Just after the pause rather than in it: the copy waits on the GPU, and the app being opened
        // only comes up once Glass Home has said it is paused
        if (snapshotDue && showingHomeAsTheHomeButtonLeavesIt()) {
            snapshotDue = false;
            main.post(pauseSnapshot);
        }
        if (zone() != Zone.UPDATE) lastZone = zone();   // showPrompt kept the zone under the alert
        selectArmed = false;
        menuArmed = false;
        // Nothing animates or polls while another app is in front
        main.removeCallbacks(advanceSlide);
        main.removeCallbacks(weatherTick);
        main.removeCallbacks(weatherRetry);
        main.removeCallbacks(sportsTick);
        super.onPause();
    }

    @Override
    protected void onStart() {
        super.onStart();
        ImageCache.get(this).resume();
        main.removeCallbacks(collect);
        main.removeCallbacks(gpuTrim);
        main.removeCallbacks(playingCheck);
        playingSince = 0;
        // Back from a film that had the GPU let go of: what Home draws first goes back on it now, before the first
        // frame (on the TV that frame took over 2 s, uploading everything while the remote waited)
        if (playbackTrimmed && warmWayBack) putWayBackOnGpu();
        playbackTrimmed = false;
    }

    /**
     * FirePlayer is closing (Back pressed in it, see {@link #warmReceiver}): if a film had Glass Home let go of the
     * GPU, the way back's pictures go back on it now, while FirePlayer goes, rather than in Home's first frame.
     */
    private void warmForReturn() {
        if (!stopped || resumed || isDestroyed()) return;
        if (playbackTrimmed) playingSince = 0;   // another let-go needs another minute of playing
        playbackTrimmed = false;
        // Always: Fire OS lets go of a hidden window's pictures on the GPU too, and sending them in Home's first frame
        // back took 220 ms of it (Fire TV Stick 4K Plus); already there, nothing is sent
        if (warmWayBack) putWayBackOnGpu();
    }

    /** A trip back to Glass Home has started (the Home button service): the way back's pictures go on the GPU now. */
    static void tripStarting() {
        HomeActivity a = current;
        if (a != null) a.main.post(a::warmForReturn);
    }

    /**
     * Whether memory is short enough to have HWUI let go of what Glass Home has on the GPU behind another app. It costs
     * the trip back: the first frame then rebuilt its layers in 0.5 s rather than 0.15 s (Fire TV Stick 4K Plus), so only
     * when the app in front may need the memory (the Fire TV Stick 4K Max had 120 MB left during a film).
     */
    private boolean memoryShort() {
        ActivityManager am = getSystemService(ActivityManager.class);
        if (am == null) return true;
        ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(info);
        return info.lowMemory || info.availMem < GPU_LET_GO_UNDER_BYTES;
    }
    static final long GPU_LET_GO_UNDER_BYTES = 350L * 1024 * 1024;

    /** Sent by FirePlayer as it closes. */
    static final String ACTION_WARM = "app.glasshome.launcher.action.WARM";
    private final BroadcastReceiver warmReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            HomeButtonService.playerClosing();
            warmForReturn();
        }
    };

    /**
     * Out of sight, Glass Home keeps little: the TV has under 2 GB for Fire OS and every app. The
     * Home button service keeps this process in the foreground as far as Android is concerned, so
     * Android never says that Glass Home's screen is hidden (onTrimMemory with UI_HIDDEN does not
     * come); it lets go here instead, once another app has the screen.
     */
    @Override
    protected void onStop() {
        super.onStop();
        stopped = true;
        stoppedAt = SystemClock.uptimeMillis();
        // Behind another app the cover could come to show an old time: none at all, from now on
        blankSnapshot();
        main.removeCallbacks(teamsTick);
        ImageCache.get(this).pause();
        // What is let go of behind another app goes with the collection, not now: memory is only freed then anyway,
        // and back sooner (a quick trip), everything is still decoded and drawn as it was
        main.removeCallbacks(collect);
        main.postDelayed(collect, COLLECT_AFTER_MS);
        // Only from Home as it is with nothing open: what goes back on the GPU is what that draws
        main.removeCallbacks(gpuTrim);
        warmWayBack = TRIM_GPU_WHEN_HIDDEN && page == HOME && !titleDetail.isOpen() && !panel.isOpen() && !control.isOpen()
                && !infoWindow.isOpen() && !episodesWindow.isOpen();
        if (warmWayBack) main.postDelayed(gpuTrim, GPU_TRIM_AFTER_MS);
        main.removeCallbacks(playingCheck);
        playingSince = 0;
        playbackTrimmed = false;
        if (TRIM_GPU_WHEN_HIDDEN) main.postDelayed(playingCheck, PLAYING_CHECK_MS);
        HomeButtonService.glassHomeHidden();
    }

    /**
     * The pictures given up are freed (with their copies on the GPU) only once collected, which an
     * app sitting idle behind another may not do for hours. Not at once: the app just opened is starting.
     */
    private final Runnable collect = () -> {
        if (!stopped || resumed || isDestroyed()) return;
        trimHidden();
        worker.execute(() -> Runtime.getRuntime().gc());
    };

    /** Out of sight a while: the pictures and frosts not needed for the way back go. */
    private void trimHidden() {
        ImageCache.get(this).trimMemory();
        for (int p = MOVIES; p <= SPORTS; p++) pages[p].trimMemory();
        homeRow.trimMemory();
        // Frosts made ahead for featured titles go behind another app, but the one on now (others are made again when shown)
        if (slides != null) {
            HeroSlide on = stage.current();
            for (HeroSlide sl : slides) if (sl != on) sl.frost = null;
        }
        titleDetail.trimMemory();
        infoWindow.trimMemory();
        episodesWindow.trimMemory();
    }

    private final Runnable gpuTrim = this::trimGpuCache;
    // Whether the way back's pictures are kept on the GPU behind another app (Home as it is, nothing open; see onStop)
    private boolean warmWayBack;
    // Behind another app: since when something has been playing (0: nothing), and whether that let go of the GPU
    private long playingSince;
    private boolean playbackTrimmed;
    private final Runnable playingCheck = this::checkPlaying;

    /**
     * Behind another app, every {@link #PLAYING_CHECK_MS}: once something has played {@link #PLAYING_TRIM_AFTER_MS}
     * (and the usual trim has had its turn), lets go of the GPU and the pictures in memory; once it stops, puts the
     * way back's pictures on the GPU again, so the Home button is as quick as before.
     */
    private void checkPlaying() {
        if (!stopped || resumed || isDestroyed()) return;
        long now = SystemClock.uptimeMillis();
        if (somethingPlays()) {
            if (playingSince == 0) playingSince = now;
            if (!playbackTrimmed && now - playingSince >= PLAYING_TRIM_AFTER_MS && now - stoppedAt >= GPU_TRIM_AFTER_MS
                    && !HomeButtonService.tripInProgress()) {
                playbackTrimmed = true;
                trimForPlayback();
            }
        } else {
            playingSince = 0;
            if (playbackTrimmed) {
                playbackTrimmed = false;
                if (warmWayBack) trimGpuCache();
            }
        }
        main.postDelayed(playingCheck, PLAYING_CHECK_MS);
    }

    private boolean somethingPlays() {
        if (playingProbe != null) return playingProbe.getAsBoolean();
        android.media.AudioManager audio = getSystemService(android.media.AudioManager.class);
        return audio != null && audio.isMusicActive();
    }

    /** What a film needs more than Glass Home: its pictures in memory, and everything it has on the GPU. */
    private void trimForPlayback() {
        // The pictures Home showed last stay (a quarter of the cache, most recent first): emptied, Home's row came
        // back grey and filled in one picture at a time while the remote was in use
        ImageCache.get(this).trimMemory();
        if (playbackTrimmer != null) {
            playbackTrimmer.run();
            return;
        }
        worker.execute(() -> Runtime.getRuntime().gc());
        // The GPU only when what comes back first can be put back on it before then (Home as it was left, see
        // putWayBackOnGpu): left from a page or a window, it all had to be uploaded in the first frame back
        if (!warmWayBack || !memoryShort()) return;
        try {
            new android.graphics.HardwareRenderer().destroy();
        } catch (Throwable ignored) {
            // An older renderer: the GPU keeps them, as before
        }
    }
    /** Tests stand in for the GPU here: given what would be put back on it. Null on the TV. */
    static java.util.function.Consumer<List<Bitmap>> gpuTrimmer;

    /**
     * Nothing ever trims Glass Home's GPU cache behind another app (Fire OS sends no onTrimMemory,
     * see onStop), so the textures of everything it once drew stay there, memory the app in front
     * may need. Making and destroying a renderer of its own has HWUI let go of every resource unused
     * for 30 s; what the way back to Home draws first (its snapshot, the background, the glass's
     * backdrop, the tiles on screen, the widgets' logos, the avatar) is then put back at once, so
     * the trip back has nothing to upload. Not the clock: the minute redraws it while hidden.
     */
    private void trimGpuCache() {
        if (!stopped || resumed || isDestroyed() || HomeButtonService.tripInProgress()) return;
        if (!memoryShort()) return;   // kept: see memoryShort
        List<Bitmap> drawn = wayBack();
        if (gpuTrimmer != null) {
            gpuTrimmer.accept(drawn);
            return;
        }
        try {
            new android.graphics.HardwareRenderer().destroy();
        } catch (Throwable t) {
            return;
        }
        for (Bitmap b : drawn) b.prepareToDraw();
    }

    /** What the way back to Home draws first, each once: see {@link #trimGpuCache}. */
    private List<Bitmap> wayBack() {
        List<Bitmap> warm = new ArrayList<>();
        warm.add(HomeSnapshot.latest());
        HeroSlide slide = stage.current();
        if (slide != null) warm.add(slide.background);
        warm.add(homeBackdrop);
        for (AppAdapter.Holder h : holders()) h.tile.warm(warm);
        weather.warm(warm);
        capsule.warm(warm);
        List<Bitmap> drawn = new ArrayList<>();
        for (Bitmap b : warm) if (b != null && !b.isRecycled() && !drawn.contains(b)) drawn.add(b);
        return drawn;
    }

    /** The way back's pictures on the GPU again (uploaded by the render thread, in the background), nothing let go. */
    private void putWayBackOnGpu() {
        List<Bitmap> drawn = wayBack();
        if (gpuWarmer != null) {
            gpuWarmer.accept(drawn);
            return;
        }
        for (Bitmap b : drawn) b.prepareToDraw();
    }
    /** Tests stand in for the GPU here: given what would be put back on it. Null on the TV. */
    static java.util.function.Consumer<List<Bitmap>> gpuWarmer;

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_UI_HIDDEN) ImageCache.get(this).trimMemory();
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt(STATE_FOCUS, lastFocused);
        outState.putString(STATE_FOCUS_KEY, lastFocusedKey);
    }

    @Override
    protected void onDestroy() {
        if (locationDialog != null) locationDialog.dismiss();
        if (current == this) current = null;
        main.removeCallbacks(continueArtRetry);
        main.removeCallbacks(collect);
        main.removeCallbacks(resumeRefresh);
        main.removeCallbacks(weatherRetry);
        main.removeCallbacks(pauseSnapshot);
        main.removeCallbacks(gpuTrim);
        main.removeCallbacks(playingCheck);
        main.removeCallbacks(continueChanged);
        main.removeCallbacks(continueRetry);
        main.removeCallbacks(continueAfterUpdate);
        continueWatcher.stop();
        unregisterReceiver(packageReceiver);
        unregisterReceiver(timeReceiver);
        unregisterReceiver(warmReceiver);
        worker.shutdownNow();
        network.shutdownNow();
        pagesNet.shutdownNow();
        linksNet.shutdownNow();
        episodeCalls.shutdownNow();
        navSounds.release();
        super.onDestroy();
    }
}
