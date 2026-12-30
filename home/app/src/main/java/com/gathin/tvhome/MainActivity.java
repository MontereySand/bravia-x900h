package com.gathin.tvhome;

import android.app.Activity;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.os.UserManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ApplicationInfo;
import android.content.pm.ResolveInfo;
import android.content.pm.ChangedPackages;
import android.content.res.Resources;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.Editable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.style.CharacterStyle;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.SoundEffectConstants;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextClock;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DefaultItemAnimator;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * tvOS style home: black, a pinned dock row, an app grid, and one glass highlight that tracks the focused tile.
 */
public class MainActivity extends Activity implements AppAdapter.TileListener {
    private BroadcastReceiver unlock;
    private boolean firstTile = true;

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(LauncherLocale.wrap(base));
    }


    /** Sent by the "library" action word of app_keys: open the App library over Home. */
    static final String ACTION_APP_LIBRARY = "com.gathin.tvhome.action.APP_LIBRARY";
    /** The system input switcher, forwarded here by InputsRequestActivity while handle_view_inputs is on. */
    static final String ACTION_VIEW_INPUTS = "com.android.tv.action.VIEW_INPUTS";
    /** Tiles per row and dock slots, fixed for this layout. */
    private int columns;
    private static final long MINUTE_MS = 60_000L;
    private static final long STATS_MS = 10_000L;
    /**
     * 2025-01-01. TVs without a clock battery boot at the epoch (08:00 in China) and keep it until network
     * time arrives; the clock, date and greeting stay hidden before then.
     */
    private static final long TIME_VALID_AFTER_MS = 1_735_689_600_000L;
    private String liveTvPkg;
    private boolean homeIgnoreChannelKeys;
    /** Idle time on Home before ClockActivity; 0 is off (config.xml, home_idle_clock_minutes). */
    private long idleClockMs;
    /** Back on Home opens ClockActivity (config.xml, back_opens_clock). */
    private boolean backOpensClock;
    private final Runnable showIdleClock = () -> {
        if (canShowIdleClock()) startActivity(new Intent(this, ClockActivity.class));
    };
    private String liveTvAction;
    private String liveTvInputId;
    private String inputAction;
    private List<String> inputSources;
    private String inputUriScheme;
    private String sourcePanelService;
    private String sourcePanelAction;
    private String sourcePanelExtra;
    private boolean coocaaSources;

    private AppAdapter adapter;
    private RecyclerView grid;
    private View btnLibraryTop, inputsAnchor;
    private final OkPress gridPress = new OkPress();
    private long gridHoldDownTime = -1;
    private enum GridTransition { IDLE, FADING_OUT, LAYOUT, FADING_IN }
    private GridTransition gridTransition = GridTransition.IDLE;
    private int targetGridColumns;
    private boolean restoreGridTile, focusAfterGridLayout;
    private long gridArtDeadline;
    private RecyclerView.ItemAnimator gridItemAnimator;
    private final ViewTreeObserver.OnPreDrawListener gridReady = this::checkGridReady;
    private final Runnable gridArtTimeout = () -> this.grid.invalidate();
    private final Runnable fireGridHold = () -> {
        if (gridPress.active() && btnLibraryTop.hasFocus() && hasWindowFocus()) {
            btnLibraryTop.performLongClick();
        }
    };
    private FrameLayout root;
    private GlassView glass;
    private TextView heroName;
    /** The top shelf: heroName, plus the cinematic shelf's "Last opened" line and dock position dots. */
    private View hero;
    private boolean heroShown;
    private TextView greeting;
    private View clockBlock;
    private ViewTreeObserver.OnPreDrawListener clockAlignment;
    private TextView stats;
    private List<RaceWeekend.Race> raceCalendar;
    private View racePanel;
    private TextView raceKicker, raceHeadline, raceSessions;
    /** game_day: each team's next game from an add-on, rotating in the race panel; null when the key is off. */
    private GameDay gameDay;
    private View raceBar;
    private LinearLayout racePager;
    private long rotationStart;
    private long lastEndedRead;
    private final Runnable turnTick = this::updatePanel;
    /** config.xml show_stats, overridable by a theme. Off: the line is gone and nothing is read. */
    private boolean showStats;
    /** config.xml inputs_connected_only: the Inputs menu lists only connected inputs, the rest behind "More inputs". */
    private boolean inputsConnectedOnly;
    /** config.xml inputs_cec_state_only: only CEC device rows show a connection state, bare HDMI ports none. */
    private boolean inputsCecStateOnly;
    /** greeting_name: said after the greeting, which is shown in capitals. */
    private String greetingName = "";
    private Motion.Highlight glassMotion;
    private float glassTargetX, glassTargetY;
    private int glassCardW;   // width of the tile the glass was last fitted to
    /**
     * The focused tile's rect in root coordinates as {@link #onTileFocused} last fitted the glass to it. The size
     * alone cannot say whether the glass is on its tile: a cold start can run onTileFocused once the tile has its
     * final width but before the grid has its top padding, which leaves the right size at the old Y.
     */
    private final Rect glassCardRect = new Rect();
    private boolean glassShown;
    private final Rect tileRect = new Rect();
    private final Rect revealRect = new Rect();
    // Static so they survive the activity being destroyed while another app is open (low-memory TVs,
    // or Developer options → "Don't keep activities"); they only reset when the process dies.
    private static int lastFocused = 0;
    /** App of the last focused tile, so focus follows it when the app list changes. */
    private static String lastFocusedKey;
    private float density;
    /** Module cards (res/values/config.xml, module_cards): discovered on resume, shown only after the owner's Show. */
    private boolean moduleCards;
    /** config settings_key_keycodes / settings_key_panel, so the Settings button works on Home without HomeKeyService. */
    private int[] settingsKeycodes = new int[0];
    private boolean settingsKeyPanel;
    private boolean settingsKeyClearTask;
    /** boot_to_live_tv: open the Live TV app on the first Home of each boot. */
    private boolean bootToLiveTv;
    /** The input in the Live TV tile's launch_actions ("input:<id>"), opened at power-on instead of the Live TV app. */
    private String bootInputId;
    /** A previously saved startup app may open on the first Home of a boot. */
    private boolean openOnStartChoice;
    /** open_on_start_network_wait, in ms; the boot's app while it waits for the network, and until when. */
    private long openOnStartWaitMs;
    /** open_on_start_on_wake: wakeReceiver is registered for this activity's life. */
    private boolean openOnStartOnWake;
    private volatile Intent startPending;
    private long startDeadline;
    /** Opens the boot's app once the network is validated (networkCallback posts this) or the wait is over. */
    private final Runnable openWhenOnline = new Runnable() {
        @Override
        public void run() {
            if (startPending == null) return;
            if (!OpenOnStart.opensNow(OpenOnStart.online(MainActivity.this), SystemClock.elapsedRealtime(),
                    startDeadline)) return;
            handler.removeCallbacks(this);   // the deadline's run, when the network came first
            Intent i = startPending;
            startPending = null;
            open(i, true);
        }
    };
    private final BroadcastReceiver wakeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            openStartAppOnWake();
        }
    };
    /** wait_storage: true until storage has mounted or the timeout fires, then false for the rest of the process. */
    private boolean waitingForStorage;
    private final Runnable storageTimeout = () -> onStorageMounted();
    private final BroadcastReceiver storageReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            onStorageMounted();
        }
    };
    /** hidden_apps as the adapter sees them (config.xml or a theme's config.json): a hidden app gets no card either. */
    private Set<String> hiddenApps = Collections.emptySet();
    /** library_excluded_apps: packages the App library catalogue never offers. */
    private Set<String> libraryExcludedApps = Collections.emptySet();
    private List<Cards.Card> cards = Collections.emptyList();
    /** The grid has been laid out and focused since the last resume; the card prompt waits for this. */
    private boolean tilesReady;
    private boolean restoreGridButton;
    private Dialog cardPrompt;
    /** Set when a decision could not be saved: no more prompts until the next resume, instead of asking in a loop. */
    private boolean promptsPaused;
    /** Between onStop and onStart: Home was fully covered by an app, not just by the translucent quick panel. */
    private boolean stopped;
    private boolean returningToHome;
    private static final int APP_HANDOFF_MS = 80;
    private boolean launchedTile;
    private View launchShade;
    private boolean userLeaving;
    private boolean coverReturn;
    private boolean revealed;
    private final HomeReveal reveal = new HomeReveal();
    private final ColorDrawable cover = new ColorDrawable(Color.BLACK);
    private final ViewTreeObserver.OnPreDrawListener revealCheck = this::checkReveal;
    private final Runnable revealTimeout = this::recoverReveal;
    private final Runnable revealFrame = this::fadeHome;
    private long revealStart = -1;
    private DockDecoration dockDecoration;
    private View revealTarget;
    private int revealPosition;
    private final Rect revealBounds = new Rect();
    private long blockedDownTime = -1;
    /** Between onStart and onStop: Home is (at least partly) on screen. */
    private boolean started;
    /**
     * Between onResume and onPause: Home is in front. The idle clock only runs then; a key's ACTION_UP can still
     * reach Home after onPause, when that key opened another app, and must not start the clock over the app.
     */
    private boolean resumed;
    /** Some Home between onResume and onPause, for HomeKeyService's second look after a stock_home_redirect. */
    static volatile boolean inFront;
    /** Rebuild the tiles on the way back to Home only when apps changed meanwhile (TileRefresh). */
    private final TileRefresh tileRefresh = new TileRefresh();
    /** PackageManager's change counter at the last rebuild, to catch a package broadcast that never arrived. */
    private int packageSequence;
    /** Popup owned by Home (so onPause can close it). */
    private PopupWindow openPopup;
    /** An app menu started a Move or Add to dock operation. */
    private boolean reordering;
    private final OkPress reorderConfirm = new OkPress();
    /** Key of the tile being carried in reorder mode, or null. */
    private String movingKey;
    /** Tile order when reorder mode started, to save only when something moved. */
    private List<String> orderAtStart;
    /**
     * fill_dock false: tiles in the dock when reorder mode started, plus those carried into it since
     * (#499). A grid app that only slid into a free slot, which reorder mode does not show, is not one of them.
     */
    private Set<String> dockInSession;
    /** fill_dock false: how many dock slots held an app when reorder mode started. */
    private int dockedAtStart;
    /** dock_apps as loaded (config.xml or a theme): a saved Order only applies while these are unchanged. */
    private List<String> dockApps;
    /** fill_dock false: the dock can have empty slots, which reorder mode leaves out and restores afterwards. */
    private boolean fillDockLeavesSlots;
    private AppLibraryDialog appLibrary;
    private View libraryBackdrop;
    private View.OnLayoutChangeListener pendingFocusLayout;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ConnectivityManager.NetworkCallback networkCallback = new ConnectivityManager.NetworkCallback() {
        @Override
        public void onCapabilitiesChanged(@NonNull Network network, @NonNull NetworkCapabilities caps) {
            if (startPending != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                handler.post(openWhenOnline);
            }
        }
    };
    private final IntentFilter packageFilter = new IntentFilter();
    private final BroadcastReceiver packageReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            // Updates send REMOVED followed by ADDED; keep the tile until the new APK is ready.
            if (Intent.ACTION_PACKAGE_REMOVED.equals(intent.getAction())
                    && intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return;
            // In the background this only marks the tiles stale; onResume rebuilds them once.
            if (!tileRefresh.onPackagesChanged()) return;
            reloadApps(false);
            if (appLibrary != null) appLibrary.refresh();
        }
    };
    // Right after boot the clock is often wrong until network time arrives; don't wait a minute to catch up.
    private final IntentFilter timeFilter = new IntentFilter(Intent.ACTION_TIME_CHANGED);
    private final BroadcastReceiver timeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            updateClockVisibility();
            clockRefresh.start();   // the wall clock was set: line the redraw up with the new minute
        }
    };
    /** Keeps the Home clocks moving on Android before 12 when the firmware stops ACTION_TIME_TICK (see ClockRefresh). */
    private ClockRefresh clockRefresh;
    private final Runnable minuteTick = new Runnable() {
        @Override
        public void run() {
            updateGreeting();
            updatePanel();
            handler.postDelayed(this, MINUTE_MS);
        }
    };

    private java.util.Map<Integer, String> homeAppKeys = java.util.Collections.emptyMap();
    private java.util.Map<Integer, String> homeHoldAppKeys = java.util.Collections.emptyMap();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) {
            lastFocusedKey = savedInstanceState.getString("focusedApp");
            lastFocused = savedInstanceState.getInt("focusedSlot");
            restoreGridButton = savedInstanceState.getBoolean("gridButton");
            gridHoldDownTime = savedInstanceState.getLong("gridHoldDownTime", -1);
        }
        setContentView(R.layout.activity_main);
        root = findViewById(R.id.root);
        root.addOnLayoutChangeListener((view, l, t, r, b, ol, ot, or, ob) -> {
            cover.setBounds(0, 0, r - l, b - t);
            revealTarget = null;
        });
        coverHome();
        if (getSystemService(UserManager.class).isUserUnlocked()) {
            buildHome(Config.load(this), savedInstanceState);
            return;
        }
        // Direct Boot can draw the black window, but not a partial Home before user storage opens.
        root.setVisibility(View.INVISIBLE);
        unlock = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                if (started) finishUnlock();
            }
        };
        IntentFilter filter = new IntentFilter(Intent.ACTION_USER_UNLOCKED);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(unlock, filter, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(unlock, filter);
    }

    private void finishUnlock() {
        if (unlock == null || !getSystemService(UserManager.class).isUserUnlocked()) return;
        Config cfg = Config.load(this);
        unregisterReceiver(unlock);
        unlock = null;
        buildHome(cfg, null);
        startHome();
        if (resumed) resumeHome();
    }

    private void buildHome(Config cfg, Bundle savedInstanceState) {
        density = getResources().getDisplayMetrics().density;
        homeAppKeys = RemoteKeys.parseAppKeys(cfg.appKeys);
        homeHoldAppKeys = RemoteKeys.parseHoldAppKeys(cfg.appKeys);
        // restore_key_services: after a force stop, put back the remote's accessibility helpers that Android took
        // off the list (opt-in, requires WRITE_SECURE_SETTINGS).
        if (cfg.restoreKeyServices) ServiceRepair.restore(this);
        applyViewInputsHandler(cfg.handleViewInputs);
        settingsKeycodes = cfg.settingsKeycodes;
        settingsKeyPanel = cfg.settingsKeyPanel;
        settingsKeyClearTask = cfg.settingsKeyClearTask;
        columns = cfg.columns;
        liveTvPkg = cfg.liveTvPackage;
        homeIgnoreChannelKeys = cfg.homeIgnoreChannelKeys;
        idleClockMs = cfg.homeIdleClockMinutes * MINUTE_MS;
        backOpensClock = cfg.backOpensClock;
        bootToLiveTv = cfg.bootToLiveTv;
        bootInputId = LaunchActions.inputId(cfg.launchActions.get(cfg.liveTvPackage));
        openOnStartChoice = cfg.openOnStartChoice;
        openOnStartWaitMs = cfg.openOnStartNetworkWait * 1000L;
        openOnStartOnWake = OpenOnStart.onWake(cfg.openOnStartChoice, cfg.openOnStartOnWake);
        liveTvAction = cfg.liveTvAction;
        liveTvInputId = cfg.liveTvInputId;
        inputAction = cfg.inputAction;
        inputSources = cfg.inputSources;
        inputUriScheme = cfg.inputUriScheme;
        sourcePanelService = cfg.sourcePanelService;
        sourcePanelAction = cfg.sourcePanelAction;
        sourcePanelExtra = cfg.sourcePanelExtra;
        coocaaSources = cfg.coocaaSources;

        root.setBackgroundColor(Color.BLACK);
        glass = findViewById(R.id.glass);
        glass.enableHalo();
        heroName = findViewById(R.id.heroName);
        hero = findViewById(R.id.hero);
        if (!cfg.dockTitle) hero.setVisibility(View.GONE);
        greeting = findViewById(R.id.greeting);
        clockBlock = findViewById(R.id.leftBlock);
        clockRefresh = new ClockRefresh(clockBlock);
        TextClock clock = findViewById(R.id.clock);
        SpannableString time = new SpannableString("h:mm");
        time.setSpan(new CharacterStyle() {
            @Override public void updateDrawState(@NonNull TextPaint paint) {
                // Centre the colon visually between the lining digits, not on the text baseline.
                paint.baselineShift -= Math.round(paint.getTextSize() * .065f);
            }
        }, 1, 2, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        clock.setFormat12Hour(time);
        clock.setFormat24Hour(time);
        if (!cfg.showGreeting) greeting.setVisibility(View.GONE);
        stats = findViewById(R.id.stats);
        raceCalendar = cfg.raceCalendar;
        racePanel = findViewById(R.id.racePanel);
        raceKicker = findViewById(R.id.raceKicker);
        raceHeadline = findViewById(R.id.raceHeadline);
        raceSessions = findViewById(R.id.raceSessions);
        raceBar = findViewById(R.id.raceBar);
        racePager = findViewById(R.id.racePager);
        gameDay = GameDay.create(this, cfg.gameDay, handler, this::updatePanel);
        // The rotation runs on the clock that never jumps: setting the TV's time must not stall or stretch a turn.
        rotationStart = SystemClock.elapsedRealtime();
        showStats = cfg.showStats;
        inputsConnectedOnly = cfg.inputsConnectedOnly;
        inputsCecStateOnly = cfg.inputsCecStateOnly;
        greetingName = cfg.greetingName;
        moduleCards = cfg.moduleCards;
        hiddenApps = new HashSet<>(cfg.hiddenApps);
        libraryExcludedApps = new HashSet<>(cfg.libraryExcludedApps);

        grid = findViewById(R.id.grid);
        grid.setLayoutManager(new GridLayoutManager(this, columns, RecyclerView.VERTICAL, false) {

            @Override
            public void onLayoutChildren(@NonNull RecyclerView.Recycler recycler, @NonNull RecyclerView.State state) {
                // Compute the anchor before RecyclerView positions children, never by scrolling after layout.
                if (!state.isPreLayout() && getWidth() > 0 && getHeight() > 0) {
                    int top = dockPadding(getWidth() - getPaddingLeft() - getPaddingRight(), getHeight());
                    if (getPaddingTop() != top) {
                        grid.setPadding(getPaddingLeft(), top, getPaddingRight(), getPaddingBottom());
                    }
                }
                super.onLayoutChildren(recycler, state);
            }

            /**
             * Every "bring this tile on screen" scroll lands here, both RecyclerView's own on focus and
             * onTileFocused's. The stock version treats the grid's top padding as the visible top, but that
             * padding only pushes the dock down the screen: grid rows scroll up into it. With the stock rule,
             * Up into a row above the padding dragged that row down to the padding line, cut it off at the
             * bottom of the screen and could scroll the focused tile out entirely, dropping focus into the
             * top bar. Grid tiles now scroll just enough to show the rect between the grid's top edge and its
             * bottom; dock tiles are left to onTileFocused, which parks the dock row on the padding line.
             */
            @Override
            public boolean requestChildRectangleOnScreen(@NonNull RecyclerView parent, @NonNull View child,
                                                         @NonNull Rect rect, boolean immediate,
                                                         boolean focusedChildVisible) {
                if (getPosition(child) < columns) return false;
                int top = child.getTop() + rect.top;
                int bottom = top + rect.height();
                // Leave fully visible rows in place; stop a newly scrolled-in row clear of the bottom edge.
                int limitBottom = getHeight() - getPaddingBottom();
                int dy;
                if (top < 0) dy = top;
                else if (bottom <= getHeight()) dy = 0;
                else dy = Math.min(top, bottom - limitBottom);
                if (dy == 0) {
                    parent.stopScroll();
                    return false;
                }
                Motion.scroll(parent, 0, dy, tilesReady() && !immediate);
                return true;
            }
        });
        grid.setHasFixedSize(true);
        if (Motion.enabled(true)) {
            DefaultItemAnimator moves = new DefaultItemAnimator() {
                @Override public boolean animateMove(@NonNull RecyclerView.ViewHolder holder,
                        int fromX, int fromY, int toX, int toY) {
                    // RecyclerView resets the interpolator while it prepares each pending move.
                    boolean moving = super.animateMove(holder, fromX, fromY, toX, toY);
                    if (moving) holder.itemView.animate().setInterpolator(Motion.LINEAR);
                    return moving;
                }
            };
            moves.setSupportsChangeAnimations(false);   // dock label rebinds must not crossfade the tile
            moves.setMoveDuration(Motion.FOCUS_MS);
            moves.setAddDuration(0);
            moves.setRemoveDuration(0);
            grid.setItemAnimator(moves);
        } else {
            grid.setItemAnimator(null);
        }
        // Tiles that scroll out while reordering come back from the view cache without a rebind; set their
        // dimming again whenever one attaches, so alpha matches the current mode.
        grid.addOnChildAttachStateChangeListener(new RecyclerView.OnChildAttachStateChangeListener() {
            @Override
            public void onChildViewAttachedToWindow(@NonNull View v) {
                v.setAlpha(tileAlpha(grid.getChildAdapterPosition(v)));
            }

            @Override
            public void onChildViewDetachedFromWindow(@NonNull View v) {
            }
        });
        dockDecoration = new DockDecoration(columns, density);
        grid.addItemDecoration(dockDecoration);
        adapter = new AppAdapter(this, this, columns, cfg);
        adapter.setArtReadyListener(() -> {
            if (started && resumed && (reveal.pending() || gridTransition == GridTransition.LAYOUT)) {
                root.postInvalidateOnAnimation();
            }
        });
        dockApps = cfg.dockApps;
        fillDockLeavesSlots = !cfg.fillDock;
        Order savedOrder = Order.load(Order.file(this));
        adapter.setSavedOrder(Order.ranks(savedOrder, dockApps), Order.docked(savedOrder, dockApps));
        grid.setAdapter(adapter);

        grid.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            revealTarget = null;
            if (tilesReady) grid.post(this::refitGlass);
        });

        // Keep the glass glued to its tile while the grid scrolls.
        grid.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                if (!glassShown) return;
                glassTargetX -= dx;
                glassTargetY -= dy;
                glassMotion.scroll(dx, dy);
            }
        });

        // game_day: the panel above the dock rides up with the cards instead of being covered by them, and fades
        // out by the time it reaches the clock. The grid's own offset is read, so a jump (Home, a restored focus)
        // lands right too.
        if (gameDay != null) {
            View clockBlock = findViewById(R.id.leftBlock);
            grid.addOnScrollListener(new RecyclerView.OnScrollListener() {
                @Override
                public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                    int shift = rv.canScrollVertically(-1) ? rv.computeVerticalScrollOffset() : 0;
                    racePanel.setTranslationY(-shift);
                    int room = Math.max(1, racePanel.getTop() - clockBlock.getBottom());
                    racePanel.setAlpha(Math.max(0f, 1f - shift / (float) room));
                }
            });
        }

        glassMotion = new Motion.Highlight(glass, false);
        inputsAnchor = findViewById(R.id.inputsAnchor);
        btnLibraryTop = findViewById(R.id.btnLibraryTop);
        alignClockToLibrary(clock);
        View endButton = btnLibraryTop;
        endButton.setOnClickListener(v -> onLibraryRequested());
        endButton.setOnLongClickListener(v -> toggleColumns());
        endButton.setOnFocusChangeListener((view, focused) -> {
            if (!focused) clearGridPress();
        });
        endButton.setOnKeyListener((v, code, event) -> {
            if (isOkKey(code)) {
                if (event.getAction() == KeyEvent.ACTION_DOWN && !event.isCanceled()) {
                    if (event.getRepeatCount() == 0 && !gridPress.matches(event)) {
                        clearGridPress();
                        gridPress.start(event);
                        v.setPressed(true);
                        v.postDelayed(fireGridHold, ViewConfiguration.getLongPressTimeout());
                    }
                    return true;
                }
                boolean tap = released(event) && gridPress.matches(event);
                clearGridPress();
                if (tap) v.performClick();
                return true;
            }
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (gridTransition != GridTransition.IDLE) focusAfterGridLayout = true;
                else focusTile(lastFocused);
            }
            return code == KeyEvent.KEYCODE_DPAD_DOWN || code == KeyEvent.KEYCODE_DPAD_UP
                    || code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT;
        });

        // Hide the glass when focus leaves the tiles.
        // Taken off in onDestroy: recreate() keeps the window, and a listener left on it held every earlier Home.
        getWindow().getDecorView().getViewTreeObserver().addOnGlobalFocusChangeListener(glassFocusListener);

        packageFilter.addAction(Intent.ACTION_PACKAGE_ADDED);
        packageFilter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        packageFilter.addAction(Intent.ACTION_PACKAGE_CHANGED);
        packageFilter.addDataScheme("package");
        timeFilter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        // Registered for the activity's whole life, not only while it is started: an app installed or updated while
        // another app is in front must still mark the tiles stale, or Home would have to rebuild on every return.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(packageReceiver, packageFilter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(packageReceiver, packageFilter);
        }
        if (openOnStartOnWake) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(wakeReceiver, new IntentFilter(Intent.ACTION_SCREEN_ON), Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(wakeReceiver, new IntentFilter(Intent.ACTION_SCREEN_ON));
            }
        }
        if (cfg.waitStorage) {
            waitingForStorage = true;
            IntentFilter storageFilter = new IntentFilter();
            storageFilter.addAction(Intent.ACTION_MEDIA_MOUNTED);
            storageFilter.addDataScheme("file");
            registerReceiver(storageReceiver, storageFilter);
            handler.postDelayed(storageTimeout, 10_000);
        }

        // From the application, not this activity: on Android 12 a ConnectivityManager keeps the context it was
        // made with (its static sInstance, and the callback Messenger the system holds), so every recreate() left
        // the previous Home and its bitmaps behind.
        if (openOnStartWaitMs > 0) {
            ConnectivityManager cm = getApplicationContext().getSystemService(ConnectivityManager.class);
            if (cm != null) cm.registerDefaultNetworkCallback(networkCallback);
        }
        // A recreate keeps the launch intent; do not reopen a request already handled by the old window.
        if (savedInstanceState == null && !openLibraryIfAsked(getIntent())) {
            openInputsIfAsked(getIntent());
        }
    }

    /**
     * handle_view_inputs: switch InputsRequestActivity, the VIEW_INPUTS handler, on or off. It is disabled in the
     * manifest, so a TV with its own input picker never sees it; only the sets that need it turn it on. Written
     * only when the state differs, so an ordinary start does not touch the package manager.
     */
    private void applyViewInputsHandler(boolean on) {
        ComponentName handler = new ComponentName(this, InputsRequestActivity.class);
        PackageManager pm = getPackageManager();
        int want = on ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED : PackageManager.COMPONENT_ENABLED_STATE_DEFAULT;
        if (pm.getComponentEnabledSetting(handler) != want) {
            pm.setComponentEnabledSetting(handler, want, PackageManager.DONT_KILL_APP);
        }
    }

    /** A configured system VIEW_INPUTS request, independent of the grid's Library and columns controls. */
    private boolean openInputsIfAsked(Intent intent) {
        if (intent == null || !ACTION_VIEW_INPUTS.equals(intent.getAction())) return false;
        setIntent(new Intent(Intent.ACTION_MAIN));
        Runnable openInputs = () -> {
            if (!isFinishing() && !isDestroyed() && openPopup == null) showInputs();
        };
        if (inputsAnchor.isLaidOut()) {
            inputsAnchor.post(openInputs);
        } else {
            inputsAnchor.getViewTreeObserver().addOnGlobalLayoutListener(new ViewTreeObserver.OnGlobalLayoutListener() {
                @Override public void onGlobalLayout() {
                    inputsAnchor.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                    inputsAnchor.post(openInputs);
                }
            });
        }
        return true;
    }

    /** Handles the configured remote shortcut without making it open again on recreate. */
    private boolean openLibraryIfAsked(Intent intent) {
        if (intent == null || !ACTION_APP_LIBRARY.equals(intent.getAction())) return false;
        setIntent(new Intent(Intent.ACTION_MAIN));
        getWindow().getDecorView().post(() -> {
            if (!isFinishing() && !isDestroyed()) onLibraryRequested();
        });
        return true;
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("focusedApp", lastFocusedKey);
        out.putInt("focusedSlot", lastFocused);
        out.putBoolean("gridButton", restoreGridButton || btnLibraryTop != null && btnLibraryTop.hasFocus());
        out.putLong("gridHoldDownTime", gridHoldDownTime);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (unlock != null) return;
        if (openLibraryIfAsked(intent)) return;
        if (openInputsIfAsked(intent)) return;
        if (intent == null || !intent.hasCategory(Intent.CATEGORY_HOME)) return;
        // Only a second HOME on the launcher goes to the first tile. Return like Back otherwise.
        if (stopped || returningToHome) {
            tileRefresh.onHomeAgain();
            return;
        }
        if (gameDay != null) gameDay.read();
        if (tilesReady) {
            lastFocusedKey = adapter.keyAt(0);
            lastFocused = 0;
            tilesReady = false;
            restoreFocus();
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        // Covers unlock during inflation and while stopped behind another activity.
        if (unlock != null) finishUnlock();
        else startHome();
    }

    private void startHome() {
        returningToHome = stopped;
        stopped = false;
        if ((!revealed || coverReturn) && !reveal.pending()) coverHome();
        coverReturn = false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(timeReceiver, timeFilter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(timeReceiver, timeFilter);
        }
        updateClockVisibility();
        clockRefresh.start();   // with timeReceiver: while Home is visible, paused or not
        tileRefresh.onStart();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        if (unlock != null) finishUnlock();
        else resumeHome();
    }

    private void resumeHome() {
        inFront = true;
        launchedTile = userLeaving = false;
        clearLaunchShade();
        root.setVisibility(View.VISIBLE);
        restartIdleClock();
        promptsPaused = false;
        if (grid.getAdapter() == null) grid.setAdapter(adapter);   // dropped by onTrimMemory
        switch (tileRefresh.onResume(tileRefresh.needsPackageCheck() && packagesChangedSinceRebuild())) {
            case REBUILD:
                tilesReady = false;
                reloadApps(true);
                break;
            case REFOCUS:
                tilesReady = false;
                reloadApps(true, false);
                break;
            default:
                break;
        }
        returningToHome = false;
        updateRevealWindow();
        if (openLiveTvAfterBoot()) return;
        updateGreeting();
        updatePanel();
        if (showStats) startStats();
        if (gameDay != null) gameDay.start();
        handler.postDelayed(minuteTick, MINUTE_MS);
    }

    private void coverHome() {
        reveal.begin();
        cover.setAlpha(255);
        cover.setBounds(0, 0, root.getWidth(), root.getHeight());
        root.getOverlay().add(cover);
        root.getViewTreeObserver().addOnPreDrawListener(revealCheck);
    }

    private void updateRevealWindow() {
        if (!reveal.pending()) return;
        handler.removeCallbacks(revealTimeout);
        revealTarget = null;
        if (!resumed || !started || unlock != null) return;
        if (hasWindowFocus()) handler.postDelayed(revealTimeout, 1000);
        root.invalidate();   // A popup may own focus before Home ever receives it.
    }

    private boolean modalShowing() {
        return (openPopup != null && openPopup.isShowing()) || (cardPrompt != null && cardPrompt.isShowing());
    }

    /** This listener never blocks a draw. The opaque window and overlay can hand off black immediately. */
    private boolean checkReveal() {
        if (!reveal.pending() || unlock != null || !started || !resumed) return true;
        boolean laidOut = root.isLaidOut() && root.getWidth() > 0 && root.getHeight() > 0
                && grid.isLaidOut() && grid.getWidth() > 0 && grid.getHeight() > 0
                && !root.isLayoutRequested() && !grid.isLayoutRequested() && !grid.hasPendingAdapterUpdates();
        if (laidOut && modalShowing()) {
            startReveal(false);
            return true;
        }
        View focus = getCurrentFocus();
        int position = focusedTilePosition();
        boolean complete = laidOut && hasWindowFocus() && tilesReady && readyControl(focus, position);
        if (reveal.ready(complete, focus == revealTarget && position == revealPosition && revealBounds.equals(tileRect))) {
            startReveal(true);
        } else if (complete) {
            revealTarget = focus;
            revealPosition = position;
            revealBounds.set(tileRect);
            root.postInvalidateOnAnimation();
        }
        return true;
    }

    private boolean readyControl(View focus, int position) {
        if (focus == null || !focus.isShown() || !focus.isLaidOut() || focus.isLayoutRequested()
                || focus.getWidth() <= 0 || focus.getHeight() <= 0) return false;
        boolean card = focus.getId() == R.id.card;
        if (card ? position < 0 || position >= adapter.appCount() || position != lastFocused : focus != btnLibraryTop) {
            return false;
        }
        tileRect.set(0, 0, focus.getWidth(), focus.getHeight());
        root.offsetDescendantRectToMyCoords(focus, tileRect);
        if (!adapter.isArtReady(grid)) return false;
        if (!card) return true;
        if (!glassShown || !glassCardRect.equals(tileRect)) {
            onTileFocused(position, focus);
            root.postInvalidateOnAnimation();
            return false;
        }
        return glass.isShown() && !glass.isLayoutRequested() && glass.getAlpha() == 1f
                && glass.getWidth() == glass.getLayoutParams().width && glass.getHeight() == glass.getLayoutParams().height
                && glass.getTranslationX() == glassTargetX && glass.getTranslationY() == glassTargetY;
    }

    /** A lost focus callback must not leave an unlocked, foreground launcher covered forever. */
    private void recoverReveal() {
        if (!reveal.pending() || unlock != null || !started || !resumed || !hasWindowFocus()) return;
        boolean modal = modalShowing();
        if (!modal) {
            tilesReady = false;
            if (getCurrentFocus() != btnLibraryTop) focusTile(lastFocused);
            if (focusedTilePosition() < 0 && getCurrentFocus() != btnLibraryTop) firstTopButton().requestFocus();
            tilesReady = true;
        }
        startReveal(!modal);
    }

    private void stopWaiting() {
        reveal.cancel();
        revealTarget = null;
        handler.removeCallbacks(revealTimeout);
        ViewTreeObserver tree = root.getViewTreeObserver();
        if (tree.isAlive()) tree.removeOnPreDrawListener(revealCheck);
    }

    private void startReveal(boolean animate) {
        stopWaiting();
        if (!Motion.enabled(animate)) {
            finishReveal();
            return;
        }
        revealStart = SystemClock.uptimeMillis();
        root.postOnAnimation(revealFrame);
    }

    private void fadeHome() {
        if (revealStart < 0) return;
        float u = Math.min(1f, (SystemClock.uptimeMillis() - revealStart) / (float) APP_HANDOFF_MS);
        if (u >= 1f) {
            finishReveal();
            return;
        }
        cover.setAlpha(Math.round(255f * (1f - u)));
        root.postOnAnimation(revealFrame);
    }

    private void finishReveal() {
        cancelReveal();
        if (!revealed) {
            revealed = true;
            android.util.Log.i("TvHome", "First Home revealed");
        }
    }

    private void cancelReveal() {
        if (reveal.pending()) stopWaiting();
        revealStart = -1;
        root.removeCallbacks(revealFrame);
        root.getOverlay().remove(cover);
    }

    /** Rebuilds the tiles (and the module cards), then puts focus back where it was. */
    private void reloadApps(boolean animate) {
        reloadApps(animate, true);
    }

    /** @param rebuild false keeps the tiles as they are and only puts focus back (TileRefresh.Action.REFOCUS). */
    private void reloadApps(boolean animate, boolean rebuild) {
        cancelPendingFocusScroll();
        // Capture the app before rebinding can move focus and overwrite its key.
        final String returnKey = lastFocusedKey;
        final int returnSlot = lastFocused;
        final boolean restoreFocus = gridTransition == GridTransition.IDLE
                && appLibrary == null && (animate || grid.hasFocus());
        if (restoreFocus) {
            hideGlass();
            hero.animate().cancel();
            heroShown = false;
            hero.setAlpha(0f);
        }
        if (rebuild) {
            reloadTiles();
            int locked = LibraryApps.lockedColumns(adapter.homeAppCount(), columns);
            if (gridTransition == GridTransition.IDLE && !revealed && locked != 0 && locked != columns) {
                setColumnLayout(locked);
                reloadTiles();
            }
        }

        if (restoreFocus) {
            restoreFocus();
        } else {
            // A package change must not steal focus from a top button or the Inputs popup.
            int pos = adapter.positionOf(returnKey);
            lastFocused = Math.max(0, Math.min(pos >= 0 ? pos : returnSlot, adapter.appCount() - 1));
            lastFocusedKey = adapter.keyAt(lastFocused);
            if (pos < 0) hideHero();
            // A newly installed app may have brought a card with it.
            tilesReady = true;
            showCardPrompt();
        }
        if (rebuild) syncAutomaticColumns();
    }

    /** True when PackageManager reports apps changed since the last rebuild (one binder call). */
    private boolean packagesChangedSinceRebuild() {
        ChangedPackages changed = getPackageManager().getChangedPackages(packageSequence);
        return changed != null && !changed.getPackageNames().isEmpty();
    }

    private int currentPackageSequence(int since) {
        ChangedPackages changed = getPackageManager().getChangedPackages(since);
        return changed != null ? changed.getSequenceNumber() : since;
    }

    /**
     * Rebuilds the tiles; the module cards the owner chose to show stand in for their app's tile.
     * Every step into the card code runs under CardFeature: if it fails, the tiles are the ordinary
     * ones and cards stay off for this process.
     */
    private void reloadTiles() {
        revealTarget = null;
        if (reordering) endReorder();   // an app installed or removed while reordering: keep the order so far
        // Read these before reload(): rebinding can move focus to the first tile and overwrite them.
        final String returnKey = lastFocusedKey;
        final int returnSlot = lastFocused;
        final List<Cards.Card> none = Collections.emptyList();
        // One LEANBACK query for both the tiles and the card checks.
        final List<ResolveInfo> leanback = getPackageManager().queryIntentActivities(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER), 0);
        cards = moduleCards ? CardFeature.run(() -> Cards.discover(this, hiddenApps,
                () -> Cards.load(Cards.storeFile(this)), leanback), none) : none;
        adapter.reload(cards.isEmpty() ? none : CardFeature.run(() -> Cards.shown(cards), none), leanback);
        lastFocusedKey = returnKey;
        lastFocused = returnSlot;
        packageSequence = currentPackageSequence(packageSequence);
    }

    /**
     * Return to the app we left from, or the same slot if that app is gone. Always refocus: after
     * reload() the view that holds focus may no longer show the app it had.
     */
    private void restoreFocus() {
        int found = adapter.positionOf(lastFocusedKey);
        int target = Math.max(0, Math.min(found >= 0 ? found : lastFocused, adapter.appCount() - 1));
        grid.stopScroll();
        final boolean top = restoreGridButton;
        if (!top && adapter.appCount() > 0) {
            GridLayoutManager layout = (GridLayoutManager) grid.getLayoutManager();
            if (target < columns) {
                layout.scrollToPositionWithOffset(0, 0);
            } else if (grid.findViewHolderForAdapterPosition(target) == null) {
                grid.scrollToPosition(target);
            }
        }
        grid.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                grid.getViewTreeObserver().removeOnPreDrawListener(this);
                if (gridTransition != GridTransition.IDLE) return true;
                restoreGridButton = false;
                if (top) {
                    lastFocused = target;
                    lastFocusedKey = adapter.keyAt(target);
                    focusLibrary();
                } else focusTile(target);
                tilesReady = true;
                if (reveal.pending()) root.postInvalidateOnAnimation();
                showCardPrompt();
                // The focus outline may have acquired its real dimensions in this pass.
                return !root.isLayoutRequested();
            }
        });
        grid.invalidate();
    }

    @Override public boolean tilesReady() {
        return tilesReady && !reveal.pending() && gridTransition == GridTransition.IDLE;
    }

    /** Any key on Home restarts the countdown to the idle clock. */
    @Override
    public void onUserInteraction() {
        super.onUserInteraction();
        if (unlock == null) restartIdleClock();
    }

    private boolean canShowIdleClock() {
        return resumed && hasWindowFocus() && !modalShowing() && idleClockMs > 0;
    }

    private void restartIdleClock() {
        root.removeCallbacks(showIdleClock);
        if (canShowIdleClock()) root.postDelayed(showIdleClock, idleClockMs);
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (revealed && !reveal.pending()) userLeaving = true;
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        if (unlock != null) return;
        updateRevealWindow();
        if (revealStart >= 0) finishReveal();
        if (!launchedTile) clearLaunchShade();
        inFront = false;
        // No UP reaches a paused Home, so a vendor-key hold it saw go down would still open its app later.
        // Only Home's own share is dropped: a key service that saw the same DOWN keeps its hold.
        RemoteKeys.release(this);
        cancelHoldOk();
        clearGridPress();
        finishGridChange(false);
        root.removeCallbacks(showIdleClock);
        endReorder();   // Home or another app while reordering keeps the order so far
        if (grid.getItemAnimator() != null) grid.getItemAnimator().endAnimations();
        if (glassShown) glassMotion.move(glassTargetX, glassTargetY, false);
        hero.animate().cancel();
        handler.removeCallbacks(minuteTick);
        handler.removeCallbacks(openWhenOnline);
        startPending = null;   // leaving Home before the network came back: the boot's app stays closed
        stopStats();
        if (gameDay != null) gameDay.stop();
        handler.removeCallbacks(turnTick);
        cancelPendingFocusScroll();
        // Nothing of ours stays on screen over another app; an undecided prompt simply returns next time.
        if (cardPrompt != null) cardPrompt.dismiss();
        if (appLibrary != null) appLibrary.close();
        if (libraryBackdrop != null) Motion.fade(libraryBackdrop, 0f, false);
        if (openPopup != null) openPopup.dismiss();
    }

    @Override
    protected void onStop() {
        super.onStop();
        started = false;
        cancelReveal();
        if (unlock != null) return;
        coverReturn = revealed && (launchedTile || userLeaving);
        launchedTile = userLeaving = false;
        unregisterReceiver(timeReceiver);
        clockRefresh.stop();
        handler.removeCallbacks(clockCheck);
        stopped = true;
        tileRefresh.onStop();
        // With a key helper on, the process stays in the foreground: Android sends RUNNING_LOW once, often while
        // Home is still in front (which keeps everything), and calls onTrimMemory again only when the level
        // changes. Read the level now that Home is gone, so the tiles go even when the callback came too early.
        android.app.ActivityManager.RunningAppProcessInfo state = new android.app.ActivityManager.RunningAppProcessInfo();
        android.app.ActivityManager.getMyMemoryState(state);
        if (MemoryTrimPolicy.shouldRelease(state.lastTrimLevel, started)) onTrimMemory(state.lastTrimLevel);
    }

    /**
     * Another app needs the memory while Home is in the background: let go of every tile's artwork, and
     * rebuild it when Home comes back. Not at UI_HIDDEN, the ordinary trip to an app, where keeping the
     * tiles is what makes the return instant.
     */
    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (unlock != null) return;
        // RUNNING_LOW and CRITICAL also arrive while Home is visible when an accessibility service keeps the
        // process in the foreground; never blank the screen the owner is looking at.
        if (!MemoryTrimPolicy.shouldRelease(level, started)) return;
        adapter.clearArt();
        // Detach the adapter too: with Home stopped no layout pass runs, so the tile views (and the bitmaps
        // they hold) would stay attached until Home comes back. setAdapter(null) recycles them now.
        grid.setAdapter(null);
        grid.getRecycledViewPool().clear();
        tileRefresh.invalidate();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (unlock != null) return;
        restartIdleClock();
        updateRevealWindow();
        if (revealStart >= 0 && modalShowing()) finishReveal();
        if (hasFocus) {
            showCardPrompt();
        } else {
            if (!launchedTile) clearLaunchShade();
            cancelHoldOk();   // a dialog or another window took the remote while OK was held
            clearGridPress();
            reorderConfirm.clear();
        }
    }

    /** Hides the glass when focus leaves the tiles (added in onCreate, removed in onDestroy). */
    private final ViewTreeObserver.OnGlobalFocusChangeListener glassFocusListener = (oldF, newF) -> {
        revealTarget = null;
        cancelHoldOk();
        reorderConfirm.clear();
        boolean onTile = newF != null && newF.getId() == R.id.card;
        if (!onTile) {
            hideGlass();
            hideHero();
        }
    };

    private void onStorageMounted() {
        if (!waitingForStorage) return;
        waitingForStorage = false;
        handler.removeCallbacks(storageTimeout);
        unregisterReceiver(storageReceiver);
        reloadApps(false);
        if (appLibrary != null) appLibrary.refresh();
    }

    @Override
    protected void onDestroy() {
        cancelReveal();
        super.onDestroy();
        if (unlock != null) {
            unregisterReceiver(unlock);
            return;
        }
        ViewTreeObserver tree = getWindow().getDecorView().getViewTreeObserver();
        if (tree.isAlive()) {
            tree.removeOnGlobalFocusChangeListener(glassFocusListener);
            if (clockAlignment != null) tree.removeOnPreDrawListener(clockAlignment);
        }
        RemoteKeys.release(this);
        cancelHoldOk();
        if (gameDay != null) gameDay.shutdown();
        unregisterReceiver(packageReceiver);
        if (openOnStartOnWake) unregisterReceiver(wakeReceiver);
        if (waitingForStorage) {
            handler.removeCallbacks(storageTimeout);
            unregisterReceiver(storageReceiver);
            waitingForStorage = false;
        }
        finishGridChange(false);
        adapter.setArtReadyListener(null);
        adapter.clear();
        grid.setAdapter(null);
        if (openOnStartWaitMs > 0) {
            ConnectivityManager cm = getApplicationContext().getSystemService(ConnectivityManager.class);
            if (cm != null) cm.unregisterNetworkCallback(networkCallback);
        }
    }

    /**
     * A Settings button sent as a keycode (settings_key_keycodes, e.g. 83 on TCL Google TV remotes) opens the same
     * thing HomeKeyService would. While that service runs it consumes the key first; without it (not enabled,
     * or switched off by a force-stop) the stock launcher that used to handle the key is gone, and the button did
     * nothing even on Home.
     */
    private boolean handleSettingsKey(KeyEvent event) {
        for (int code : settingsKeycodes) {
            if (event.getKeyCode() != code) continue;
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) {
                Intent settings = settingsKeyPanel ? new Intent(this, QuickSettingsActivity.class)
                        : systemIntent(Settings.ACTION_SETTINGS);
                // settings_key_clear_task, as in HomeKeyService: Back from Settings goes Home, not to a vendor page.
                if (settingsKeyClearTask && !settingsKeyPanel) settings.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK);
                open(settings);
            }
            return true;
        }
        return false;
    }

    // ---- reorder ---------------------------------------------------------------------------------

    /**
     * Reorder mode (app hold menu). While it is on, every key comes here first:
     * - nothing carried: arrows move focus as usual; OK on a tile picks it up instead of opening the app;
     *   Back ends the mode and saves the order.
     * - a tile carried: arrows move it; Back (or OK) puts it down and the mode stays on for the next one.
     * Other keys (volume, Home) pass through; leaving the launcher ends the mode and saves.
     */
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (unlock != null) return super.dispatchKeyEvent(event);
        int key = event.getKeyCode();
        if (isOkKey(key) && event.getDownTime() == gridHoldDownTime) {
            if (event.getAction() == KeyEvent.ACTION_UP) gridHoldDownTime = -1;
            return true;
        }
        if (gridPress.active() && !isOkKey(key) && event.getAction() == KeyEvent.ACTION_DOWN) clearGridPress();
        if (isOkKey(key) || key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN
                || key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT
                || key == KeyEvent.KEYCODE_MENU || key == KeyEvent.KEYCODE_SPACE || key == KeyEvent.KEYCODE_TAB
                || key == KeyEvent.KEYCODE_BACK || key == KeyEvent.KEYCODE_ESCAPE) {
            if (reveal.pending()) {
                blockedDownTime = event.getDownTime();
                return true;
            }
            if (event.getDownTime() == blockedDownTime) return true;
            if (revealStart >= 0 && event.getAction() == KeyEvent.ACTION_DOWN) finishReveal();
        }
        // A real key, not onUserInteraction: that also runs when the firmware starts Live TV over Home at power-on.
        if (event.getAction() == KeyEvent.ACTION_DOWN) HomeKeyService.keyOnHome();
        if (homeIgnoreChannelKeys && RemoteKeys.isChannelKey(event.getKeyCode())) return true;
        // Vendor keys (TCL Netflix button, 4062) never reach the key services, only the focused window, so their
        // "hold:" entries run here too or nowhere. Only while resumed: onPause releases Home's holds, and a DOWN
        // taken after that would arm one nothing releases.
        if (resumed && event.getKeyCode() >= 1000 && RemoteKeys.handle(this, event, homeAppKeys.get(event.getKeyCode()),
                homeHoldAppKeys.get(event.getKeyCode()))) return true;
        if (handleSettingsKey(event)) return true;
        if (gridTransition != GridTransition.IDLE && grid.hasFocus()
                && (isOkKey(key) || key >= KeyEvent.KEYCODE_DPAD_UP && key <= KeyEvent.KEYCODE_DPAD_RIGHT)) return true;
        if (holdOk(event)) return true;
        if (!reordering && openPopup == null && cardPrompt == null
                && event.getKeyCode() == KeyEvent.KEYCODE_MENU) {
            int position = focusedTilePosition();
            if (position >= 0 && position < adapter.appCount()
                    && !getPackageName().equals(adapter.packageAt(position))) {
                if (RemoteKeys.menuReleased(event.getAction(), event.getFlags())) {
                    onTileLongPress(position, getCurrentFocus());
                }
                return true;
            }
        }
        if (!reordering) {
            if (pendingFocusLayout != null && event.getAction() == KeyEvent.ACTION_DOWN
                    && event.getKeyCode() >= KeyEvent.KEYCODE_DPAD_UP
                    && event.getKeyCode() <= KeyEvent.KEYCODE_DPAD_RIGHT) cancelPendingFocusScroll();
            return super.dispatchKeyEvent(event);
        }
        int code = event.getKeyCode();
        boolean ok = isOkKey(code);
        boolean back = code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE;
        if (movingKey != null) {
            switch (code) {
                case KeyEvent.KEYCODE_DPAD_LEFT:
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                case KeyEvent.KEYCODE_DPAD_UP:
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    if (event.getAction() == KeyEvent.ACTION_DOWN) moveBy(code);
                    return true;
                default:
                    if (ok || back) {
                        if (confirmedReorderKey(event)) endReorder();
                        return true;
                    }
                    return super.dispatchKeyEvent(event);
            }
        }
        if (back) {
            if (confirmedReorderKey(event)) endReorder();
            return true;
        }
        int pos = focusedTilePosition();
        if (ok && grid.hasFocus()) {
            // RecyclerView can briefly report NO_POSITION during a move or rebind. Still consume
            // OK on the grid: falling through would let the focused card open its app in reorder mode.
            if (confirmedReorderKey(event) && pos >= 0) pickUp(pos);
            return true;
        }
        return super.dispatchKeyEvent(event);   // arrows navigate; OK on a top-bar pill works as usual
    }

    private static boolean released(KeyEvent event) {
        return event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled();
    }

    /** Adapter position of the focused tile, or -1 when focus is not on a tile. */
    private int focusedTilePosition() {
        View f = getCurrentFocus();
        if (f == null || f.getId() != R.id.card || !(f.getParent() instanceof View)) return -1;
        return grid.getChildAdapterPosition((View) f.getParent());
    }

    /** Starts grid reorder. False when there is nothing to move. */
    private boolean beginReorder() {
        if (adapter.movableCount() < 2) return false;
        // Before the reload below: once it has dropped the empty slots, the dock row also shows grid apps.
        dockInSession = new HashSet<>();
        dockedAtStart = adapter.dockFilled();
        for (int i = 0; i < Math.min(dockedAtStart, adapter.movableCount()); i++) dockInSession.add(adapter.keyAt(i));
        adapter.setReordering(true);
        if (adapter.hasEmptySlots()) reloadTiles();   // every position must hold a tile that can move
        reordering = true;
        orderAtStart = adapter.movableKeys();
        return true;
    }

    private boolean confirmedReorderKey(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN && !event.isCanceled()) {
            if (event.getRepeatCount() == 0) reorderConfirm.start(event);
            else if (!reorderConfirm.matches(event)) reorderConfirm.clear();
            return false;
        }
        boolean confirmed = released(event) && reorderConfirm.matches(event);
        reorderConfirm.clear();
        return confirmed;
    }

    private void pickUp(int pos) {
        if (pos >= adapter.movableCount()) return;
        movingKey = adapter.keyAt(pos);
        dimOthers();
    }

    /** Applies tileAlpha to every attached tile (carried tile bright; the rest dim while reordering). */
    private void dimOthers() {
        for (int i = 0; i < grid.getChildCount(); i++) {
            View item = grid.getChildAt(i);
            item.setAlpha(tileAlpha(grid.getChildAdapterPosition(item)));
        }
    }

    /** The carried tile stays bright. */
    private float tileAlpha(int pos) {
        if (movingKey != null) {
            return pos != RecyclerView.NO_POSITION && movingKey.equals(adapter.keyAt(pos)) ? 1f : 0.45f;
        }
        return reordering ? 0.45f : 1f;
    }

    /** Ends the mode and saves the order if it changed since the mode started. */
    private void endReorder() {
        if (!reordering) return;
        reorderConfirm.clear();
        movingKey = null;
        reordering = false;
        dimOthers();
        adapter.setReordering(false);
        List<String> keys = adapter.movableKeys();
        List<String> before = orderAtStart;
        orderAtStart = null;
        // fill_dock false: the dock is what the owner put there, saved with its size, so the empty slots that
        // come back after the mode go after it (#499). With fill_dock true every dock slot holds an app anyway.
        int docked = -1;
        if (fillDockLeavesSlots) {
            docked = DockSlots.dockCount(keys, columns, dockInSession);
            keys = DockSlots.dockFirst(keys, columns, dockInSession);
        }
        dockInSession = null;
        if (!keys.equals(before) || (fillDockLeavesSlots && docked != dockedAtStart)) {
            Order order = new Order(Order.dockKey(dockApps), keys, docked);
            if (Order.save(Order.file(this), order)) {
                adapter.setSavedOrder(Order.ranks(order, dockApps), Order.docked(order, dockApps));
            } else {
                Toast.makeText(this, R.string.reorder_not_saved, Toast.LENGTH_SHORT).show();
            }
        }
        if (fillDockLeavesSlots) reloadTiles();   // the empty dock slots left out while reordering come back
    }

    /**
     * Moves the carried tile one step. Left and Right wrap across rows, like a list; Up and Down move a whole row,
     * and Down into a short last row lands on its last tile. Nothing moves past either end or up into the top bar.
     */
    private void moveBy(int keyCode) {
        int from = adapter.positionOf(movingKey);
        int n = adapter.movableCount();
        if (from < 0 || from >= n) {
            endReorder();
            return;
        }
        int to;
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) to = from - 1;
        else if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) to = from + 1;
        else if (keyCode == KeyEvent.KEYCODE_DPAD_UP) to = from - columns;
        else if (from + columns < n) to = from + columns;
        else to = from / columns < (n - 1) / columns ? n - 1 : from;
        if (to < 0 || to >= n || to == from) return;
        keepScroll(() -> adapter.move(from, to));
        // The owner carries this tile: where it lands decides whether it is in the dock, not dock_apps (#499).
        if (to < columns) dockInSession.add(movingKey);
        else dockInSession.remove(movingKey);
        focusAfterLayout(to, true);
    }

    /**
     * Applies an adapter change without the grid jumping. After a move the layout manager anchors on the focused
     * tile, keeping it at its old place on screen and shifting every other row; pinning the first visible row at its
     * current offset as the next layout's anchor keeps the scroll where it was. onTileFocused still scrolls
     * afterwards if the moved tile itself ends up off screen.
     */
    private void keepScroll(Runnable change) {
        GridLayoutManager lm = (GridLayoutManager) grid.getLayoutManager();
        int first = lm.findFirstVisibleItemPosition();
        View firstView = first != RecyclerView.NO_POSITION ? lm.findViewByPosition(first) : null;
        int offset = firstView == null ? 0 : lm.getDecoratedTop(firstView) - grid.getPaddingTop();
        change.run();
        if (firstView != null) lm.scrollToPositionWithOffset(first, offset);
    }

    /** One destination per layout: a second move replaces the first, even before the first frame. */
    private void focusAfterLayout(int position, boolean afterMove) {
        cancelPendingFocusScroll();
        pendingFocusLayout = (view, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            grid.removeOnLayoutChangeListener(pendingFocusLayout);
            pendingFocusLayout = null;
            if (!resumed || appLibrary != null) return;
            if (afterMove || grid.findViewHolderForAdapterPosition(position) != null) focusTile(position);
            if (afterMove) dimOthers();
        };
        grid.addOnLayoutChangeListener(pendingFocusLayout);
        grid.requestLayout();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (appLibrary != null) appLibrary.close();
        else if (backOpensClock) startActivity(new Intent(this, ClockActivity.class));
    }

    // ---- glass highlight -------------------------------------------------------------------------

    private void onLibraryRequested() {
        if (appLibrary != null) return;
        endReorder();
        if (openPopup != null) openPopup.dismiss();
        if (libraryBackdrop == null) {
            libraryBackdrop = new View(this);
            libraryBackdrop.setBackgroundColor(0x8C000000);
            libraryBackdrop.setAlpha(0f);
            libraryBackdrop.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            addContentView(libraryBackdrop, new ViewGroup.LayoutParams(-1, -1));
        }
        appLibrary = new AppLibraryDialog(this, libraryBackdrop, true, false, adapter::homePosition,
                () -> beginGridChange(false, true), () -> {
            appLibrary = null;
            openPopup = null;
            if (!isFinishing() && !isDestroyed()) focusLibrary();
        }, libraryExcludedApps);
        openPopup = appLibrary.popup;
        appLibrary.show();
        if (reveal.pending()) root.invalidate();
    }

    @Override
    public void onTileLaunch(Intent intent, String label) {
        if (launchShade != null || !resumed || !hasWindowFocus() || gridTransition != GridTransition.IDLE) return;
        View shade = new View(this);
        shade.setBackgroundColor(Color.BLACK);
        shade.setAlpha(0f);
        shade.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        launchShade = shade;
        addContentView(shade, new ViewGroup.LayoutParams(-1, -1));
        Runnable afterBlack = () -> {
            if (launchShade != shade || !resumed || !hasWindowFocus()) return;
            try {
                startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION));
                overridePendingTransition(0, 0);
                launchedTile = true;
            } catch (ActivityNotFoundException | SecurityException unavailable) {
                clearLaunchShade();
                Toast.makeText(this, getString(R.string.cant_open, label), Toast.LENGTH_SHORT).show();
            }
        };
        Runnable commitBlack = () -> {
            if (Build.VERSION.SDK_INT >= 29 && shade.isHardwareAccelerated()) {
                shade.getViewTreeObserver().registerFrameCommitCallback(() -> shade.post(afterBlack));
                shade.invalidate();
            } else {
                shade.postOnAnimation(afterBlack);
            }
        };
        if (Motion.enabled(true)) {
            shade.animate().alpha(1f).setDuration(APP_HANDOFF_MS).setInterpolator(Motion.LINEAR)
                    .withEndAction(commitBlack).start();
        } else {
            shade.setAlpha(1f);
            commitBlack.run();
        }
    }

    private void clearLaunchShade() {
        if (launchShade == null) return;
        launchShade.animate().cancel();
        ((ViewGroup) launchShade.getParent()).removeView(launchShade);
        launchShade = null;
    }

    @Override
    public void onTileFocused(int position, View card) {
        if (gridTransition != GridTransition.IDLE) return;
        lastFocused = position;
        lastFocusedKey = adapter.keyAt(position);
        // Focus restored before the first layout (cold start): the tile has no size yet, and the glass
        // would be sized to 2*pad. Run again once the tile is laid out.
        if (card.getWidth() == 0) {
            card.post(() -> {
                if (card.isFocused() && card.getWidth() > 0) onTileFocused(position, card);
            });
            return;
        }
        // Never log the app or tile position.
        if (firstTile && card.isFocused()) {
            firstTile = false;
            android.util.Log.i("TvHome", "First tile focused");
        }
        // Tile rect in root coordinates, using layout positions (ignores the scale animation).
        Rect r = tileRect;
        r.set(0, 0, card.getWidth(), card.getHeight());
        root.offsetDescendantRectToMyCoords(card, r);
        float pad = 6f * density;        // matches GlassView's glow inset
        float scale = adapter.focusScale();
        float w = card.getWidth() * scale + 2 * pad;
        float h = card.getHeight() * scale + 2 * pad;
        float x = r.exactCenterX() - w / 2f;
        float y = r.exactCenterY() - h / 2f;

        ViewGroup.LayoutParams lp = glass.getLayoutParams();
        if (lp.width != (int) w || lp.height != (int) h || card.getWidth() != glassCardW) {
            lp.width = (int) w;
            lp.height = (int) h;
            glass.setLayoutParams(lp);
            // GlassView draws its slab inset by pad, i.e. exactly over the zoomed tile: same corners as the tile.
            glass.setRadius(AppAdapter.cornerRadius(card.getWidth(), density) * scale);
        }
        glassCardW = card.getWidth();
        glassCardRect.set(r);
        glassTargetX = x;
        glassTargetY = y;
        glassMotion.move(x, y, glassShown && tilesReady());
        if (!glassShown || !tilesReady()) {
            Motion.fade(glass, 1f, tilesReady());
            glassShown = true;
        }
        View item = (View) card.getParent();
        if (position < columns) {
            // Park the dock on its padding line, but don't scroll for a one-pixel layout mismatch.
            int dy = grid.getLayoutManager().getDecoratedTop(item) - grid.getPaddingTop();
            boolean scroll = Math.abs(dy) > (int) (8 * density);
            if (scroll) Motion.scroll(grid, 0, dy, tilesReady);
            else grid.stopScroll();
            showHero(card.getContentDescription(), scroll ? r.top - dy : r.top);
        } else {
            if (heroShown) Motion.fade(hero, 0f, false);
            heroShown = false;
            revealRect.set(0, -(int) pad * 2, item.getWidth(), item.getHeight() + (int) pad);
            grid.requestChildRectangleOnScreen(item, revealRect, !Motion.enabled(true));
        }
    }

    private int dockPadding(int inner, int height) {
        int width = AppAdapter.tileWidthPx(inner, columns, density);
        int item = AppAdapter.itemHeightPx(AppAdapter.tileHeightPx(width), density);
        int top = height - item - (int) (AppAdapter.DOCK_EXTRA_DP * density)
                - (int) (AppAdapter.BOTTOM_ROOM_DP * density);
        return Math.max(top, hero.getMeasuredHeight() + (int) (40 * density));
    }

    /** Refits the glass to the focused holder once the grid layout and tile dimensions settle. */
    private void refitGlass() {
        if (isDestroyed() || adapter.appCount() == 0) return;
        int pos = Math.max(0, Math.min(lastFocused, adapter.appCount() - 1));
        RecyclerView.ViewHolder vh = grid.findViewHolderForAdapterPosition(pos);
        View card = vh == null ? null : vh.itemView.findViewById(R.id.card);
        if (card == null || card.getWidth() <= 0 || !card.isFocused()) return;
        float pad = 6f * density;
        float scale = adapter.focusScale();
        int w = (int) (card.getWidth() * scale + 2 * pad);
        int h = (int) (card.getHeight() * scale + 2 * pad);
        // A resize can move the tile without changing its width.
        Rect r = tileRect;
        r.set(0, 0, card.getWidth(), card.getHeight());
        root.offsetDescendantRectToMyCoords(card, r);
        if (!glassShown || card.getWidth() != glassCardW || glass.getWidth() != w || glass.getHeight() != h
                || !glassCardRect.equals(r)) {
            onTileFocused(pos, card);
        }
    }

    // ---- top shelf -------------------------------------------------------------------------------

    private void showHero(CharSequence label, float dockTopInRoot) {
        boolean changed = !TextUtils.equals(label, heroName.getText());
        if (changed) heroName.setText(label);
        hero.setY(dockTopInRoot - 40 * density - hero.getHeight());
        if (heroShown && changed && Motion.enabled(true)) hero.setAlpha(0.65f);
        Motion.fade(hero, 1f, true);
        heroShown = true;
    }

    private void hideHero() {
        heroShown = false;
        Motion.fade(hero, 0f, true);
    }

    private void hideGlass() {
        if (!glassShown) return;
        glassShown = false;
        glassMotion.hide();
    }

    // ---- optional system stats (config.xml show_stats) --------------------------------------------

    /** Background reader. Started only while Home is resumed and show_stats is on. */
    private HandlerThread statsThread;
    /** The current run's handler; a run whose handler is no longer this one stops (volatile: read off-thread). */
    private volatile Handler statsBg;

    private void startStats() {
        if (statsThread != null) return;
        stats.setVisibility(View.VISIBLE);
        cpuTotalPrev = -1;
        idlePrev = -1;
        procStatDead = false;
        statsThread = new HandlerThread("stats");
        statsThread.start();
        // Each start gets its own handler, held by its task: stopStats on the main thread can clear the field
        // at any moment without the reader tripping over it.
        Handler bg = new Handler(statsThread.getLooper());
        statsBg = bg;
        bg.post(new Runnable() {
            @Override
            public void run() {
                if (statsBg != bg) return;
                String line = readStatsLine();
                handler.post(() -> {
                    if (showStats && stats != null && statsBg == bg) stats.setText(line);
                });
                if (statsBg == bg) bg.postDelayed(this, STATS_MS);
            }
        });
    }

    private void stopStats() {
        if (statsThread == null) return;
        statsBg.removeCallbacksAndMessages(null);
        statsThread.quit();
        statsThread = null;
        statsBg = null;
        // Paused (the quick panel or an app on top): keep the last line on screen. Taking it away moved the grid up
        // under a glass highlight that stayed put.
        if (!showStats) stats.setVisibility(View.GONE);
    }

    /** One quiet line, e.g. "CPU 8%  ·  Memory 430 MB free  ·  Storage 3.1 GB free". Runs off the main thread. */
    private static void appendStat(StringBuilder line, String part) {
        if (line.length() > 0) line.append("  ·  ");
        line.append(part);
    }

    private String readStatsLine() {
        int cpu = cpuPercent();
        // cpu < 0 on the first call after a resume (needs two samples to compute a delta).
        // The 200 ms wait that used to force a second sample here landed in the system draw-burst,
        // producing a falsely high figure (77–99 %) on an idle device (#4545). The line already
        // omits CPU when cpu < 0, so the first tick shows memory and storage only; CPU appears
        // correctly from the second poll after a full STATS_MS window.
        //
        // Android 8 and later hide /proc/stat from apps on many TVs: then the line leaves CPU out rather than
        // showing a dash that never fills in.
        StringBuilder line = new StringBuilder();
        if (cpu >= 0) line.append(getString(R.string.stats_cpu, cpu));
        long[] mem = memUsedOfTotalMb();
        if (mem != null) appendStat(line, getString(R.string.stats_memory, mem[0], mem[1]));
        String free = formatGb(getResources(), Environment.getDataDirectory().getFreeSpace());
        if (!free.isEmpty()) appendStat(line, getString(R.string.stats_storage, free));
        return StatsText.forLocale(line.toString(), getResources().getConfiguration().getLocales().get(0));
    }

    // -1: need another sample. -2: this source cannot be read (Android 9 hides /proc/stat from apps).
    private static final int CPU_UNREADABLE = -2;
    private long cpuTotalPrev = -1, cpuIdlePrev = -1;
    private boolean procStatDead;
    private long idlePrev = -1, wallPrev = -1;

    private int cpuPercent() {
        if (!procStatDead) {
            int fromStat = cpuFromProcStat();
            if (fromStat != CPU_UNREADABLE) return fromStat;
            procStatDead = true;
            idlePrev = -1;
        }
        return cpuFromIdle();
    }

    private int cpuFromProcStat() {
        String s = readFirstLine("/proc/stat");
        if (s == null || !s.startsWith("cpu")) return CPU_UNREADABLE;
        long[] result = parseProcStatLine(s, cpuTotalPrev, cpuIdlePrev);
        if (result == null) return CPU_UNREADABLE;
        cpuTotalPrev = result[0];
        cpuIdlePrev  = result[1];
        return (int) result[2];
    }

    /**
     * Pure parser for a /proc/stat "cpu ..." line. prev[0]=totalPrev, prev[1]=idlePrev (both -1 on
     * first call). Returns {newTotal, newIdle, busyPercent} or null on parse error; busyPercent is
     * -1 when only the first sample has been taken (delta not yet available). Package-visible for
     * unit tests.
     */
    static long[] parseProcStatLine(String s, long totalPrev, long idlePrev) {
        String[] t = s.trim().split("\\s+");
        if (t.length < 5) return null;
        try {
            long user = Long.parseLong(t[1]), nice = Long.parseLong(t[2]), sys = Long.parseLong(t[3]);
            long idle = Long.parseLong(t[4]);
            long iowait = t.length > 5 ? Long.parseLong(t[5]) : 0;
            long irq    = t.length > 6 ? Long.parseLong(t[6]) : 0;
            long soft   = t.length > 7 ? Long.parseLong(t[7]) : 0;
            long total  = user + nice + sys + idle + iowait + irq + soft;
            long idleAll = idle + iowait;
            if (totalPrev < 0) return new long[]{total, idleAll, -1};
            long dt = total - totalPrev, di = idleAll - idlePrev;
            if (dt <= 0) return new long[]{total, idleAll, -1};
            int busy = (int) Math.round((dt - di) * 100.0 / dt);
            return new long[]{total, idleAll, Math.max(0, Math.min(100, busy))};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Busy percent from cpuidle time (microseconds) across the cores. -1 until the second sample. */
    private int cpuFromIdle() {
        long idle = 0;
        int cores = 0;
        for (int i = 0; i < 8; i++) {
            boolean any = false;
            for (int state = 0; state < 8; state++) {
                String t = readFirstLine("/sys/devices/system/cpu/cpu" + i
                        + "/cpuidle/state" + state + "/time");
                if (t == null) break;
                try {
                    idle += Long.parseLong(t.trim());
                    any = true;
                } catch (NumberFormatException e) {
                    break;
                }
            }
            if (!any) break;
            cores++;
        }
        if (cores == 0) return -1;
        long wall = SystemClock.elapsedRealtime() * 1000L;
        if (idlePrev < 0) {
            idlePrev = idle;
            wallPrev = wall;
            return -1;
        }
        long di = idle - idlePrev;
        long dw = (wall - wallPrev) * cores;
        idlePrev = idle;
        wallPrev = wall;
        if (dw <= 0) return -1;
        int busy = (int) Math.round((dw - di) * 100.0 / dw);
        return Math.max(0, Math.min(100, busy));
    }

    /** RAM usage as {used, total} in MB (MemInfo.usedOfTotalMb); null when /proc/meminfo cannot be read. */
    private long[] memUsedOfTotalMb() {
        java.util.List<String> lines = new java.util.ArrayList<>();
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader("/proc/meminfo"))) {
            for (String line; (line = r.readLine()) != null;) lines.add(line);
        } catch (IOException ignored) {
            return null;
        }
        return MemInfo.usedOfTotalMb(lines);
    }

    private static String readFirstLine(String path) {
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(path))) {
            return r.readLine();
        } catch (IOException e) {
            return null;
        }
    }

    private static String formatGb(Resources res, long bytes) {
        if (bytes <= 0) return "";
        double gb = bytes / (1024.0 * 1024 * 1024);
        return gb >= 10 ? res.getString(R.string.storage_gb_whole, gb)
                : res.getString(R.string.storage_gb_decimal, gb);
    }

    // ---- navigation ------------------------------------------------------------------------------

    @Override
    public boolean onTileVerticalKey(int position, int keyCode) {
        int count = adapter.appCount();
        int target;
        // Horizontal: swallow the key at a row's ends so focus never wraps to the next row or
        // escapes up into the top bar. Mid-row moves fall through to the default focus search.
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            // In the dock, the last app is the row's end: the empty slots after it take no focus.
            int rowCount = position < columns ? Math.min(count, adapter.dockFilled()) : count;
            return GridNavigation.atHorizontalEdge(position, rowCount, columns,
                    keyCode == KeyEvent.KEYCODE_DPAD_LEFT);
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            if (position < columns) return false;          // dock row: let focus move to the top bar
            target = position - columns;
        } else {
            int lastRowStart = ((count - 1) / columns) * columns;
            if (position >= lastRowStart) return true;
            target = Math.min(position + columns, count - 1);
        }
        focusTile(target);
        // The default focus search clicks for Left/Right; Up/Down are handled here, so click for them too.
        grid.playSoundEffect(keyCode == KeyEvent.KEYCODE_DPAD_UP
                ? SoundEffectConstants.NAVIGATION_UP : SoundEffectConstants.NAVIGATION_DOWN);
        return true;
    }

    private void alignClockToLibrary(TextClock clock) {
        View header = (View) clockBlock.getParent();
        View buttons = (View) btnLibraryTop.getParent();
        Rect ink = new Rect();
        Runnable schedule = () -> {
            if (clockAlignment != null) return;
            clockAlignment = () -> {
                header.getViewTreeObserver().removeOnPreDrawListener(clockAlignment);
                clockAlignment = null;
                if (clock.getLayout() == null || clock.getBaseline() < 0 || btnLibraryTop.getWidth() == 0) return true;
                Drawable mark = ((TextView) btnLibraryTop).getCompoundDrawablesRelative()[0];
                // The visible dots occupy the middle 16 units of the icon's 24-unit viewport.
                float markLeft = buttons.getLeft() + btnLibraryTop.getLeft()
                        + btnLibraryTop.getWidth() / 2f - mark.getIntrinsicWidth() / 3f;
                float markRight = markLeft + 2f * mark.getIntrinsicWidth() / 3f;
                float markTop = buttons.getTop() + btnLibraryTop.getTop()
                        + btnLibraryTop.getHeight() / 2f - mark.getIntrinsicHeight() / 3f;
                float inset = header.getWidth() - markRight;
                String time = clock.getText().toString();
                clock.getPaint().getTextBounds(time, 0, time.length(), ink);
                float origin = clock.getCompoundPaddingLeft() + clock.getLayout().getLineLeft(0);
                float bearing = origin + ink.left;
                int side = Math.max(0, Math.round(inset - bearing + 6 * density));
                int greetingBottom = greeting.getVisibility() == View.GONE ? 0 : greeting.getBottom();
                int top = Math.max(0, Math.round(markTop - 4 * density - clockBlock.getTop() - greetingBottom
                        - clock.getBaseline() - ink.top));
                boolean changed = placeClockText(clock, side, top);
                return !placeClockText(greeting, Math.round(inset), 0) && !changed;
            };
            header.getViewTreeObserver().addOnPreDrawListener(clockAlignment);
            header.invalidate();
        };
        header.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> schedule.run());
        clock.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { schedule.run(); }
            @Override public void afterTextChanged(Editable s) { }
        });
        schedule.run();
    }

    private static boolean placeClockText(View view, int inset, int top) {
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) view.getLayoutParams();
        if (lp.getMarginStart() == inset && lp.topMargin == top) return false;
        lp.setMarginStart(inset);
        lp.topMargin = top;
        view.setLayoutParams(lp);
        return true;
    }

    private View firstTopButton() {
        return btnLibraryTop;
    }

    private void focusLibrary() {
        cancelPendingFocusScroll();
        btnLibraryTop.requestFocus();
    }

    private void cancelPendingFocusScroll() {
        if (pendingFocusLayout != null) {
            grid.removeOnLayoutChangeListener(pendingFocusLayout);
            pendingFocusLayout = null;
        }
        grid.stopScroll();
    }

    private void focusTile(int position) {
        cancelPendingFocusScroll();
        if (adapter.appCount() == 0) {
            focusLibrary();
            return;
        }
        final int pos = adapter.focusablePosition(Math.max(0, Math.min(position, adapter.appCount() - 1)));
        RecyclerView.ViewHolder vh = grid.findViewHolderForAdapterPosition(pos);
        if (vh != null) {
            View card = vh.itemView.findViewById(R.id.card);
            // Already focused (e.g. back from an app): no focus change fires, so restore the glass by hand.
            if (card.isFocused()) onTileFocused(pos, card);
            else card.requestFocus();
            return;
        }
        // An unattached card can't take focus until layout. Do not wait for a smooth scroll to settle.
        focusAfterLayout(pos, false);
        grid.scrollToPosition(pos);
    }

    // ---- top bar ---------------------------------------------------------------------------------

    /** Some TVs (Coocaa OS) set the network time without ACTION_TIME_CHANGED, so keep checking until it is valid. */
    private final Runnable clockCheck = this::updateClockVisibility;

    private void updateClockVisibility() {
        boolean valid = System.currentTimeMillis() >= TIME_VALID_AFTER_MS;
        clockBlock.setVisibility(valid ? View.VISIBLE : View.INVISIBLE);
        handler.removeCallbacks(clockCheck);
        if (valid) {
            updateGreeting();
        } else {
            handler.postDelayed(clockCheck, 1_000L);
        }
    }

    private void updateGreeting() {
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        int res;
        if (hour < 5) res = R.string.good_night;
        else if (hour < 12) res = R.string.good_morning;
        else if (hour < 17) res = R.string.good_afternoon;
        else if (hour < 22) res = R.string.good_evening;
        else res = R.string.good_night;
        greeting.setText(greetingName.isEmpty() ? getString(res)
                : getString(R.string.greeting_with_name, getString(res), greetingName));
    }

    // ---- race-weekend panel (a theme's race_calendar) -----------------------------------------------

    private static final int RACE_RED = 0xFFFF3B2F;

    /**
     * Shows or hides the race-weekend panel for this minute. Text only, set once a minute with the clock:
     * nothing animates, so the panel costs the GPU nothing between ticks.
     */
    /**
     * The race panel's place under the clock. With game_day off it is exactly the F1 panel (updateRace). With it on,
     * each team's next game takes a turn there, and the theme's F1 weekend is one more turn drawn as today.
     */
    private void updatePanel() {
        if (gameDay == null) {
            updateRace();
            return;
        }
        handler.removeCallbacks(turnTick);
        long now = System.currentTimeMillis();
        List<GameDay.Turn> games = gameDay.turns();
        for (GameDay.Turn g : games) {
            if (g.endMs <= now && now - lastEndedRead > MINUTE_MS) {
                // A game is over: the add-on already has that team's next one.
                lastEndedRead = now;
                gameDay.read();
                break;
            }
        }
        RaceWeekend.State f1 = raceCalendar.isEmpty() ? null : RaceWeekend.at(raceCalendar, java.time.Instant.ofEpochMilli(now));
        List<GameDay.Turn> turns = GameDay.merge(games, f1, now);
        if (turns.isEmpty()) {
            racePanel.setVisibility(View.GONE);
            return;
        }
        int seconds = gameDay.turnSeconds();
        long since = SystemClock.elapsedRealtime() - rotationStart;
        int on = GameDay.current(turns.size(), since, seconds);
        GameDay.Turn t = turns.get(on);
        if (t.f1) {
            raceBar.setBackgroundResource(R.drawable.race_bar);
            raceSessions.setVisibility(View.VISIBLE);
            updateRace();
        } else {
            GradientDrawable bar = new GradientDrawable();
            bar.setCornerRadius(1.5f * density);
            bar.setColor(t.colour);
            raceBar.setBackground(bar);
            raceKicker.setText(t.topLine);
            if (GameDay.live(t, now)) {
                SpannableString live = new SpannableString("\u25CF  " + getString(R.string.game_live));
                live.setSpan(new ForegroundColorSpan(RACE_RED), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                raceHeadline.setText(live);
            } else {
                String in = RaceWeekend.countdown(getResources(), GameDay.until(t, now));
                raceHeadline.setText(t.word.isEmpty() ? in : getString(R.string.race_next, t.word, in));
            }
            // No session times for a game: the line takes no room, so the dots sit under the countdown.
            raceSessions.setVisibility(View.GONE);
            racePanel.setVisibility(View.VISIBLE);
        }
        showPager(turns.size(), on);
        if (turns.size() > 1 && !stopped) handler.postDelayed(turnTick, GameDay.delayToNextTurn(since, seconds));
    }

    /** One dot per turn, the one on screen bright; none for a single turn. */
    private void showPager(int count, int on) {
        if (count < 2) {
            racePager.setVisibility(View.GONE);
            return;
        }
        if (racePager.getChildCount() != count) {
            racePager.removeAllViews();
            int size = Math.round(5 * density);
            for (int k = 0; k < count; k++) {
                View dot = new View(this);
                GradientDrawable d = new GradientDrawable();
                d.setShape(GradientDrawable.OVAL);
                d.setColor(0xFFFFFFFF);
                dot.setBackground(d);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
                lp.setMarginEnd(size);
                racePager.addView(dot, lp);
            }
        }
        for (int k = 0; k < count; k++) racePager.getChildAt(k).setAlpha(k == on ? 0.9f : 0.3f);
        racePager.setVisibility(View.VISIBLE);
    }

    private void updateRace() {        // an empty calendar (a theme without race_calendar, or a reset) hides a panel the last theme showed
        RaceWeekend.State s = raceCalendar.isEmpty() ? null : RaceWeekend.at(raceCalendar, java.time.Instant.now());
        if (s == null) {
            racePanel.setVisibility(View.GONE);
            return;
        }
        RaceWeekend.Race race = s.race;
        raceKicker.setText(race.place.isEmpty()
                ? getString(R.string.race_kicker_no_place, race.round, race.shortName())
                : getString(R.string.race_kicker, race.round, race.shortName(), race.place));

        if (s.live != null) {
            SpannableString live = new SpannableString("\u25CF  " + getString(R.string.race_live, s.live.title(getResources())));
            live.setSpan(new android.text.style.ForegroundColorSpan(RACE_RED), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            raceHeadline.setText(live);
        } else if (s.next != null) {
            String in = RaceWeekend.countdown(getResources(), s.untilNext);
            raceHeadline.setText(s.next.isRace() ? getString(R.string.race_lights_out, in)
                    : getString(R.string.race_next, s.next.title(getResources()), in));
        } else {
            raceHeadline.setText(R.string.race_finished);
        }

        // FP1 FRI 11:00 PM   FP2 SAT 2:30 AM ...: done sessions fade, the live one is red, the next one bright.
        java.time.format.DateTimeFormatter when = java.time.format.DateTimeFormatter.ofPattern(
                "EEE h:mm a", Locale.US)
                .withZone(java.time.ZoneId.systemDefault());
        android.text.SpannableStringBuilder row = new android.text.SpannableStringBuilder();
        for (int i = 0; i < race.sessions.size(); i++) {
            RaceWeekend.Session session = race.sessions.get(i);
            if (i > 0) row.append("     ");
            int start = row.length();
            row.append(session.shortName(getResources())).append("  ").append(when.format(session.start).toUpperCase(Locale.US));
            int color;
            switch (s.statuses.get(i)) {
                case DONE: color = 0x47FFFFFF; break;
                case LIVE: color = RACE_RED; break;
                case NEXT: color = 0xFFFFFFFF; break;
                default: color = 0x99FFFFFF;
            }
            row.setSpan(new android.text.style.ForegroundColorSpan(color), start, row.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        raceSessions.setText(row);
        racePanel.setVisibility(View.VISIBLE);
    }

    /** Every settings entry shares the standard intent and the vendor fallback (SystemSettings). */
    private Intent systemIntent(String standardAction) {
        return SystemSettings.intent(this, standardAction);
    }

    /** boot_to_live_tv, or the Open on start app: the first time Home comes up after the TV starts, open that app
     *  instead. Once per boot, keyed on Settings.Global.BOOT_COUNT and committed to disk before the app starts: on a
     *  low-memory TV the app can push the launcher out of memory, and an apply() still in flight was lost then, so
     *  every Home press opened the app again. */
    private boolean openLiveTvAfterBoot() {
        String app = openOnStartChoice ? getSharedPreferences(Config.SETTINGS_NAME, MODE_PRIVATE)
                .getString(OpenOnStart.KEY, "") : "";
        if (!bootToLiveTv && app.isEmpty()) return false;
        int boot = OpenOnStart.boot(this);
        SharedPreferences prefs = getSharedPreferences(OpenOnStart.BOOT_PREFS, MODE_PRIVATE);
        String target = bootToLiveTv ? liveTvPkg : app;
        if (!OpenOnStart.due(boot, prefs.getInt(OpenOnStart.BOOT_KEY, -1), target, getPackageName())) return false;
        if (!prefs.edit().putInt(OpenOnStart.BOOT_KEY, boot).commit()) return false;
        if (bootToLiveTv && bootInputId != null) {
            openInput(bootInputId);
            return true;
        }
        Intent i = bootToLiveTv ? liveTvIntent() : OpenOnStart.intent(getPackageManager(), app);
        if (i == null) return false;
        return openWhenReady(i);
    }

    /** open_on_start_on_wake: the remote's power button is a light sleep on some sets, with no boot for
     *  openLiveTvAfterBoot to catch. */
    private void openStartAppOnWake() {
        String app = getSharedPreferences(Config.SETTINGS_NAME, MODE_PRIVATE).getString(OpenOnStart.KEY, "");
        if (app.isEmpty() || app.equals(getPackageName())) return;
        Intent i = OpenOnStart.intent(getPackageManager(), app);
        if (i != null) openWhenReady(i);
    }

    private boolean openWhenReady(Intent i) {
        // open_on_start_network_wait: Home stays on screen until the network is back or the wait is over.
        if (openOnStartWaitMs > 0 && !OpenOnStart.online(this)) {
            startPending = i;
            startDeadline = SystemClock.elapsedRealtime() + openOnStartWaitMs;
            handler.postDelayed(openWhenOnline, openOnStartWaitMs);
            // Validated between the check above and startPending: networkCallback may have skipped it.
            if (OpenOnStart.online(this)) handler.post(openWhenOnline);
            return false;
        }
        open(i, true);
        return true;
    }

    /** The Live TV app's launch intent: its leanback entry point, or the configured action if it has none. */
    private Intent liveTvIntent() {
        if (liveTvPkg.isEmpty()) return null;
        Intent i = getPackageManager().getLeanbackLaunchIntentForPackage(liveTvPkg);
        if (i != null || liveTvAction.isEmpty()) return i;
        Intent byAction = new Intent(liveTvAction).setPackage(liveTvPkg);
        return getPackageManager().resolveActivity(byAction, 0) != null ? byAction : null;
    }

    /** The TV's own source-selection panel, for TVs that have no TvInputManager (TCL Android TV 9): a
     *  service, or an activity on sets whose panel is a dialog (BYINTEK U4's QuickSourceActivity). */
    private void openSourcePanel() {
        openSourcePanel(this, sourcePanelService, sourcePanelAction, sourcePanelExtra);
    }

    /** Open the configured vendor source panel from either Home or the remote key service. */
    static boolean openSourcePanel(Context context, String service, String action, String extra) {
        Intent i = new Intent(action);
        ComponentName c = ComponentName.unflattenFromString(service);
        if (c != null) i.setComponent(c);
        int eq = extra.indexOf('=');
        if (eq > 0) {
            try {
                i.putExtra(extra.substring(0, eq).trim(),
                        Integer.parseInt(extra.substring(eq + 1).trim()));
            } catch (NumberFormatException ignored) {
            }
        }
        try {
            if (context.getPackageManager().resolveActivity(i, 0) != null) {
                context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return true;
            }
            return context.startService(i) != null;
        } catch (Exception e) {
            Toast.makeText(context, R.string.not_available, Toast.LENGTH_SHORT).show();
            return false;
        }
    }

    private void open(Intent i) {
        open(i, false);
    }

    private void open(Intent i, boolean startup) {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            if (startup) startActivity(i);
            else Motion.launch(this, i, true);
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(this, R.string.not_available, Toast.LENGTH_SHORT).show();
        }
    }

    /** `input_sources` in config.xml or a theme: "HW5=23" maps the framework input whose id ends in /HW5 to a vendor
     *  source number; "HW8=-" leaves that input out of the Inputs menu (a port the board reports but the set
     *  does not have). Returns the number, -1 for a left-out input, or null when the input is not listed. */
    private Integer mappedSource(String inputId) {
        return InputSources.mapped(inputSources, inputId);
    }

    /** Switches to a passthrough input (HDMI, AV). An input mapped in `input_sources` is opened by sending
     *  `input_action` with its source number as the int extra "input" (Xiaomi China firmware, whose tvplayer
     *  answers com.xiaomi.mitv.tvplayer.EXTSRC_PLAY and nothing else). Otherwise the standard way is
     *  ACTION_VIEW on its channel URI, which the Live TV app handles; where nothing takes that, the
     *  configured `input_action` is sent with the same URI instead (XGIMI's HDMI player only answers
     *  com.xgimi.action.hdmiPlayer). An `input_action` written as "package/.Activity" starts that activity
     *  itself, ahead of the standard way, for firmware that answers the channel URI with "unsupported"
     *  (Redmi X65, MiTV-NSOP0: com.xiaomi.mitv.tvplayer/.ExternalSourceActivity). With `input_uri_scheme` set (YaOS: live-tv) the same URI goes out
     *  with that scheme and no MIME type. A player guarded by a permission this build does not declare
     *  throws SecurityException, which used to take Home down with it (YaOS before the manifest asked
     *  for ACCESS_TV_SOURCE). */
    private void openInput(String inputId) {
        // A CEC device is a child input of its HDMI port; the vendor source number belongs to the port
        // (MiTV-MFFU0). Only that lookup uses the parent: the generic path below still opens the child.
        String sourceId = inputId;
        TvInputManager tim = (TvInputManager) getSystemService(TV_INPUT_SERVICE);
        if (tim != null) {
            try {
                TvInputInfo info = tim.getTvInputInfo(inputId);
                if (info != null && info.getParentId() != null) sourceId = info.getParentId();
            } catch (RuntimeException ignored) {
            }
        }
        Integer source = mappedSource(sourceId);
        if (source != null && source >= 0 && !inputAction.isEmpty()) {
            try {
                startActivity(inputActionIntent().putExtra("input", source.intValue())
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return;
            } catch (ActivityNotFoundException | SecurityException e) {
                // fall through to the standard way
            }
        } else if (source == null && InputSources.isComponent(inputAction)) {
            // An activity named in input_action is the vendor's own source picker (Xiaomi: tvplayer's
            // ExternalSourceActivity). Its firmware answers the standard channel URI with "unsupported", so the
            // row goes straight there; the picker is the overlay the remote's Source button opens.
            try {
                startActivity(inputActionIntent().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return;
            } catch (ActivityNotFoundException | SecurityException e) {
                // fall through to the standard way
            }
        }
        Uri uri = TvContract.buildChannelUriForPassthroughInput(inputId);
        Intent view = (inputUriScheme.isEmpty()
                ? new Intent(Intent.ACTION_VIEW).setDataAndType(uri, "vnd.android.cursor.item/channel")
                : new Intent(Intent.ACTION_VIEW, uri.buildUpon().scheme(inputUriScheme).build()))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        // Aim it at the TV app first: apps installed later (a streaming app, a file manager) can claim the same
        // channel URI too, and with two or more handlers Android shows a chooser instead of the input (WhaleOS).
        if (!liveTvPkg.isEmpty()) {
            try {
                startActivity(new Intent(view).setPackage(liveTvPkg));
                return;
            } catch (ActivityNotFoundException | SecurityException ignored) {
            }
        }
        try {
            startActivity(view);
            return;
        } catch (ActivityNotFoundException | SecurityException e) {
            if (inputAction.isEmpty()) {
                Toast.makeText(this, R.string.not_available, Toast.LENGTH_SHORT).show();
                return;
            }
        }
        open(inputActionIntent().setDataAndType(uri, "vnd.android.cursor.item/channel"));
    }

    /** `input_action` as an intent: an explicit component when it reads "package/.Activity", else an action. */
    private Intent inputActionIntent() {
        ComponentName component = InputSources.isComponent(inputAction)
                ? ComponentName.unflattenFromString(inputAction) : null;
        return component != null ? new Intent().setComponent(component) : new Intent(inputAction);
    }

    /** Dropdown menu under the Inputs pill: HDMI ports (with connection state), AV and Live TV. */
    private void showInputs() {
        // A configured source panel and no Live TV row to offer next to it: the panel is the whole menu.
        // The BYINTEK U4 needs this, as its TvInputManager lists three HDMI ports and an AV input it doesn't have.
        List<CoocaaSources.Source> coocaa = coocaaSources ? CoocaaSources.list(this) : Collections.emptyList();
        if (coocaa.isEmpty() && !sourcePanelService.isEmpty() && liveTvIntent() == null) {
            openSourcePanel();
            return;
        }
        View anchor = inputsAnchor;
        View panel = getLayoutInflater().inflate(R.layout.popup_inputs, root, false);
        LinearLayout rows = panel.findViewById(R.id.rows);

        // Compact: as wide as the Inputs pill (a touch wider so "HDMI 1" fits), hanging right below it.
        int width = Math.max(anchor.getWidth(), (int) (150 * density));
        final PopupWindow popup = glassPopup(panel, width);

        TvInputManager tim = (TvInputManager) getSystemService(TV_INPUT_SERVICE);
        // inputs_connected_only: ports without a connected device and the AV jacks fold behind a "More inputs" row.
        boolean connectedOnly = inputsConnectedOnly;
        List<View> folded = new ArrayList<>();
        boolean sawNonHdmi = false;
        // An explicit root URI asks the Live TV app to leave any HDMI source selected by its own UI.
        boolean rootChannel = TvContract.Channels.CONTENT_URI.toString().equals(liveTvInputId);
        String tunerId = null;
        boolean tunerIsHw = false;
        boolean tunerIsAnalog = false;
        if (tim != null) {
            List<TvInputInfo> inputs = new ArrayList<>(tim.getTvInputList());
            // HDMI ports first in port order, then AV and the rest.
            Collections.sort(inputs, (a, b) -> {
                boolean ha = a.getType() == TvInputInfo.TYPE_HDMI, hb = b.getType() == TvInputInfo.TYPE_HDMI;
                if (ha != hb) return ha ? -1 : 1;
                return String.valueOf(a.loadLabel(this)).compareToIgnoreCase(String.valueOf(b.loadLabel(this)));
            });
            // An HDMI-CEC device (an Apple TV, a soundbar) gets an input of its own whose parent is the
            // port it sits on, so the port and the device would each get a row (Vestel MT7332: "HDMI 1"
            // and "HDMI Apple TV"). The device takes its port's row instead, and a bare port is listed
            // only when nothing on it speaks CEC.
            Set<String> inputIds = new HashSet<>();
            for (TvInputInfo info : inputs) inputIds.add(info.getId());
            Map<String, List<TvInputInfo>> cecDevices = new HashMap<>();
            for (TvInputInfo info : inputs) {
                String parent = info.getParentId();
                if (parent == null || !inputIds.contains(parent)) continue;
                if (!info.isPassthroughInput() || info.isHidden(this)) continue;
                List<TvInputInfo> onPort = cecDevices.get(parent);
                if (onPort == null) cecDevices.put(parent, onPort = new ArrayList<>());
                onPort.add(info);
            }
            // Some TVs (Sony) report every HDMI port as connected whether or not anything is plugged in,
            // so drop the HDMI status then. A TV with every port really in use loses it too.
            int hdmiPorts = 0, hdmiConnected = 0;
            for (TvInputInfo info : inputs) {
                if (!info.isPassthroughInput() || info.getType() != TvInputInfo.TYPE_HDMI) continue;
                if (info.getParentId() != null && inputIds.contains(info.getParentId())) continue;
                hdmiPorts++;
                if (tim.getInputState(info.getId()) == TvInputManager.INPUT_STATE_CONNECTED) hdmiConnected++;
            }
            // inputs_cec_state_only: the TV puts port states on the wrong port (TCL UnionTV, Android 9), so
            // ports show none, and a CEC device row shows its own state, which the CEC bus keeps right.
            boolean hdmiStateBogus = inputsCecStateOnly || (hdmiPorts > 1 && hdmiConnected == hdmiPorts);
            for (TvInputInfo info : inputs) {
                if (info.getType() == TvInputInfo.TYPE_TUNER
                        && (info.getServiceInfo().applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                        && (liveTvInputId.isEmpty() || rootChannel || liveTvInputId.equals(info.getId()))) {
                    // Prefer a hardware tuner: the framework names those ".../HW<n>". System apps such as
                    // AirPlay also register software inputs of type TUNER and may sort first (seen on TCL G05).
                    // Among tuners of the same kind, skip an analog input when another is present.
                    // MediaTek names them AnalogInputService and TunerInputService; alphabetical order
                    // would pick the analog one, and Live TV then opens a dead ATV source.
                    boolean hw = info.getId().matches(".*/HW\\d+$");
                    boolean analog = info.getId().toLowerCase(Locale.ROOT).contains("analog");
                    boolean better = tunerId == null
                            || (hw && !tunerIsHw)
                            || (hw == tunerIsHw && tunerIsAnalog && !analog)
                            || (hw == tunerIsHw && analog == tunerIsAnalog
                                    && info.getId().compareTo(tunerId) < 0);
                    if (better) {
                        tunerId = info.getId();
                        tunerIsHw = hw;
                        tunerIsAnalog = analog;
                    }
                }
                // Inputs hidden in the TV's Settings > Inputs stay out of the menu too.
                if (!info.isPassthroughInput() || info.isHidden(this)) continue;
                // input_sources can leave out ports the board reports but the set does not have ("HW8=-").
                if (Integer.valueOf(-1).equals(mappedSource(info.getId()))) continue;
                // A CEC device's row is added with its port, below.
                if (info.getParentId() != null && inputIds.contains(info.getParentId())) continue;
                CharSequence l = info.loadLabel(this);
                String label = l == null ? info.getId() : l.toString();
                boolean hdmi = info.getType() == TvInputInfo.TYPE_HDMI;
                if (hdmi && !label.toUpperCase(Locale.ROOT).contains("HDMI")) label = "HDMI " + label;
                CharSequence custom = InputNames.tidy(info.loadCustomLabel(this));
                boolean named = custom != null && custom.length() > 0 && !custom.toString().equals(label);
                if (!hdmi && rows.getChildCount() > 0 && !sawNonHdmi) {
                    View line = addSeparator(rows);
                    if (connectedOnly) fold(line, folded);
                }
                if (!hdmi) sawNonHdmi = true;
                List<TvInputInfo> devices = cecDevices.get(info.getId());
                if (devices != null) {
                    // "Apple TV · HDMI 1": the device's own name (or the one given to it or to its port in
                    // Settings > Inputs), then the port. Opening the device's input also makes it the CEC
                    // active source, which wakes it.
                    for (TvInputInfo device : devices) {
                        CharSequence name = InputNames.tidy(device.loadCustomLabel(this));
                        if (name == null || name.length() == 0) name = named ? custom : device.loadLabel(this);
                        String deviceLabel = name == null || name.length() == 0 ? label : name + " \u00B7 " + label;
                        final String deviceId = device.getId();
                        int state = hdmiStateBogus && !inputsCecStateOnly ? -1 : tim.getInputState(deviceId);
                        View row = addInputRow(rows, popup, R.drawable.ic_input, deviceLabel, state, () -> openInput(deviceId));
                        if (connectedOnly && InputFold.folds(true, state)) fold(row, folded);
                    }
                    continue;
                }
                // The name given in Settings > Inputs (e.g. "MacBook Pro") goes first, the port after it.
                if (named) label = custom + " \u00B7 " + label;
                final String id = info.getId();
                // Analog AV jacks have no hotplug detection, and some TVs report them as always connected
                // (TCL Smart TV Pro G03 says "Connected" with nothing plugged in), so AV rows show no state.
                int state = !hdmi || hdmiStateBogus ? -1 : tim.getInputState(id);
                View row = addInputRow(rows, popup, hdmi ? R.drawable.ic_input : R.drawable.ic_av, label, state,
                        () -> openInput(id));
                if (connectedOnly && InputFold.folds(hdmi, state)) fold(row, folded);
            }
        }
        if (!folded.isEmpty()) {
            View more = getLayoutInflater().inflate(R.layout.item_input, rows, false);
            ((ImageView) more.findViewById(R.id.icon)).setImageResource(R.drawable.ic_input);
            ((TextView) more.findViewById(R.id.title)).setText(R.string.more_inputs);
            more.findViewById(R.id.status).setVisibility(View.GONE);
            more.findViewById(R.id.dot).setVisibility(View.GONE);
            more.setOnClickListener(v -> {
                for (View f : folded) f.setVisibility(View.VISIBLE);
                rows.removeView(more);
                for (View f : folded) {
                    if (f.isFocusable()) { f.requestFocus(); break; }
                }
            });
            rows.addView(more);
        }
        // Coocaa OS registers nothing with TvInputManager; com.skyworth.tv lists its sources instead.
        if (rows.getChildCount() == 0) {
            for (CoocaaSources.Source s : coocaa) {
                int icon = "HDMI".equals(s.name) ? R.drawable.ic_input
                        : "VOD".equals(s.name) ? R.drawable.ic_livetv : R.drawable.ic_av;
                addInputRow(rows, popup, icon, s.label, -1, () -> {
                    if (!CoocaaSources.open(this, s)) {
                        Toast.makeText(this, R.string.not_available, Toast.LENGTH_SHORT).show();
                    }
                });
            }
        }
        // Nothing to list where there is no TvInputManager: the TV's own source panel switches inputs.
        if (rows.getChildCount() == 0 && !sourcePanelService.isEmpty()) {
            addInputRow(rows, popup, R.drawable.ic_input, getString(R.string.inputs), -1, this::openSourcePanel);
        }
        Intent liveTv = liveTvIntent();
        if (liveTv != null && tunerId != null) {
            // Tune that input only when the Live TV package itself handles the URI.
            // The unrestricted input player also resolves it (that is how HDMI opens), but on the
            // AIWA AI PONT SA that player stays black, and the Live TV package does not handle the
            // URI at all, which used to toast "Not available on this TV". Keep the leanback activity
            // then: it is the same path as the Live TV tile. Do not drop the package restriction.
            // An explicit tuner uses its channel collection (e.g. DVB-S rather than DVB-T/C).
            // Keep the legacy passthrough route for automatic selection: some OEM players need it.
            // If the configured input is absent, tunerId stays null and the app opens normally.
            boolean configured = !liveTvInputId.isEmpty() && !rootChannel;
            Intent tuned = new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(configured ? TvContract.buildChannelsUriForInput(tunerId)
                                    : TvContract.buildChannelUriForPassthroughInput(tunerId),
                            configured ? TvContract.Channels.CONTENT_TYPE : TvContract.Channels.CONTENT_ITEM_TYPE)
                    .setPackage(liveTvPkg);
            ComponentName handler = tuned.resolveActivity(getPackageManager());
            if (handler != null) {
                // On some MediaTek sets the tuner passthrough URI leaves the app's HDMI source selected.
                // The stock launcher addresses the same activity with the root channel URI instead (#1941).
                liveTv = rootChannel
                        ? new Intent(Intent.ACTION_VIEW).setData(TvContract.Channels.CONTENT_URI).setComponent(handler)
                        : tuned;
            }
        }
        if (liveTv != null) {
            if (rows.getChildCount() > 0) addSeparator(rows);
            final Intent liveTvIntent = liveTv;
            addInputRow(rows, popup, R.drawable.ic_livetv, getString(R.string.live_tv), -1, () -> open(liveTvIntent));
        }
        if (rows.getChildCount() == 0) {
            openPopup = null;
            Toast.makeText(this, R.string.no_inputs, Toast.LENGTH_SHORT).show();
            return;
        }

        // Fit the widest row: TVs that report a status on every port (Sony) would otherwise squeeze the names out.
        panel.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        popup.setWidth(Math.max(width, Math.min(panel.getMeasuredWidth(), (int) (360 * density))));

        dropIn(popup, panel, anchor, Gravity.END);
        for (int i = 0; i < rows.getChildCount(); i++) {
            View child = rows.getChildAt(i);
            if (child.getVisibility() == View.VISIBLE && child.isFocusable()) { child.requestFocus(); break; }
        }
    }

    private static void fold(View view, List<View> folded) {
        view.setVisibility(View.GONE);
        folded.add(view);
    }

    private PopupWindow glassPopup(View panel, int width) {
        final PopupWindow popup = new PopupWindow(panel, width, ViewGroup.LayoutParams.WRAP_CONTENT, true);
        popup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));   // needed for Back to dismiss
        popup.setOutsideTouchable(true);
        popup.setAnimationStyle(0);
        popup.setElevation(0f);
        popup.setOnDismissListener(() -> {
            panel.animate().cancel();
            if (openPopup == popup) openPopup = null;
        });
        openPopup = popup;
        if (reveal.pending()) root.invalidate();
        return popup;
    }

    /** Drop in: fade and unfold from the top edge, hanging under the anchor pill. */
    private void dropIn(PopupWindow popup, View panel, View anchor, int gravity) {
        popup.showAsDropDown(anchor, 0, (int) (10 * density), gravity);
        Motion.unfold(panel, 0f, -8 * density, true);
    }

    private View addSeparator(LinearLayout rows) {
        View line = new View(this);
        line.setBackgroundColor(0x1FFFFFFF);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (int) density);
        int m = (int) (6 * density), h = (int) (12 * density);
        lp.setMargins(h, m, h, m);
        rows.addView(line, lp);
        return line;
    }

    private View addInputRow(LinearLayout rows, PopupWindow popup, int iconRes, String title, int state, Runnable action) {
        View row = getLayoutInflater().inflate(R.layout.item_input, rows, false);
        ((ImageView) row.findViewById(R.id.icon)).setImageResource(iconRes);
        ((TextView) row.findViewById(R.id.title)).setText(title);
        TextView status = row.findViewById(R.id.status);
        View dot = row.findViewById(R.id.dot);
        // This TV reports "standby" for every port whether or not something is plugged in, so only
        // definite states are shown.
        if (state == TvInputManager.INPUT_STATE_CONNECTED) {
            status.setText(R.string.connected);
            dot.setVisibility(View.VISIBLE);
        } else if (state == TvInputManager.INPUT_STATE_DISCONNECTED) {
            status.setText(R.string.not_connected);
            dot.setVisibility(View.GONE);
        } else {
            status.setVisibility(View.GONE);
            dot.setVisibility(View.GONE);
        }
        row.setOnClickListener(v -> {
            popup.dismiss();
            action.run();
        });
        rows.addView(row);
        return row;
    }

    // ---- launcher settings and module cards -------------------------------------------------------

    private static final int GRID_FADE_STEP_MS = 90;
    private static final long GRID_ART_TIMEOUT_MS = 1000;

    private boolean toggleColumns() {
        if (openPopup != null || reordering || restoreGridButton || isFinishing()
                || gridTransition != GridTransition.IDLE) return false;
        gridHoldDownTime = gridPress.downTime;
        clearGridPress();
        if (LibraryApps.lockedColumns(adapter.homeAppCount(), columns) == 0) beginGridChange(true, false);
        return true;
    }

    private void syncAutomaticColumns() {
        boolean staged = gridTransition == GridTransition.FADING_OUT || gridTransition == GridTransition.LAYOUT;
        int locked = LibraryApps.lockedColumns(adapter.homeAppCount(), staged ? targetGridColumns : columns);
        btnLibraryTop.setContentDescription(getString(locked == 0 ? R.string.app_library_grid : R.string.app_library));
        if (staged) {
            if (locked != 0) targetGridColumns = locked;
            if (gridTransition == GridTransition.LAYOUT) applyTargetColumns();
        } else if (locked != 0 && locked != columns && resumed && openPopup == null && !reordering
                && gridTransition == GridTransition.IDLE) {
            beginGridChange(false, false);
        }
    }

    private void beginGridChange(boolean manual, boolean membershipChange) {
        if (gridTransition == GridTransition.FADING_OUT || gridTransition == GridTransition.LAYOUT) {
            if (membershipChange) reloadApps(false);
            return;
        }
        if (gridTransition == GridTransition.IDLE) gridItemAnimator = grid.getItemAnimator();
        if (appLibrary == null && grid.hasFocus()) restoreGridTile = true;
        grid.animate().cancel();
        gridTransition = GridTransition.FADING_OUT;
        targetGridColumns = manual ? (columns == 4 ? 5 : 4) : columns;
        cancelPendingFocusScroll();
        hideGlass();
        hero.animate().cancel();
        hero.setAlpha(0f);
        heroShown = false;
        boolean fade = Motion.enabled(true);
        // Publish the new app positions immediately, but leave the old child views on screen until hidden.
        if (fade) grid.suppressLayout(true);
        if (membershipChange) reloadApps(false);
        else if (!manual) syncAutomaticColumns();
        if (fade) {
            grid.animate().alpha(0f).setDuration(GRID_FADE_STEP_MS).setInterpolator(Motion.LINEAR)
                    .withEndAction(() -> applyGridChange(true)).start();
        } else applyGridChange(false);
    }

    private void setColumnLayout(int next) {
        columns = next;
        getSharedPreferences(Config.SETTINGS_NAME, MODE_PRIVATE).edit()
                .putInt(Config.COLUMNS_KEY, columns).apply();
        GridLayoutManager layout = (GridLayoutManager) grid.getLayoutManager();
        layout.setSpanCount(columns);
        adapter.setColumns(columns);
        dockDecoration.setColumns(columns);
        grid.invalidateItemDecorations();
    }

    private void applyTargetColumns() {
        if (columns == targetGridColumns) return;
        setColumnLayout(targetGridColumns);
        reloadApps(false);
    }

    private void applyGridChange(boolean fade) {
        gridTransition = GridTransition.LAYOUT;
        if (fade) grid.setAlpha(0f);
        if (grid.getItemAnimator() != null) grid.setItemAnimator(null);
        applyTargetColumns();
        grid.suppressLayout(false);
        if (lastFocused < columns) {
            ((GridLayoutManager) grid.getLayoutManager()).scrollToPositionWithOffset(0, 0);
        } else if (restoreGridTile && grid.findViewHolderForAdapterPosition(lastFocused) == null) {
            grid.scrollToPosition(lastFocused);
        }
        gridArtDeadline = SystemClock.uptimeMillis() + GRID_ART_TIMEOUT_MS;
        grid.getViewTreeObserver().addOnPreDrawListener(gridReady);
        grid.postDelayed(gridArtTimeout, GRID_ART_TIMEOUT_MS);
        grid.invalidate();
    }

    private boolean checkGridReady() {
        boolean complete = !grid.isLayoutRequested() && !grid.hasPendingAdapterUpdates() && adapter.isArtReady(grid);
        if (!complete && SystemClock.uptimeMillis() < gridArtDeadline) return grid.getAlpha() == 0f;
        grid.getViewTreeObserver().removeOnPreDrawListener(gridReady);
        grid.removeCallbacks(gridArtTimeout);
        if (grid.getAlpha() == 0f) {
            gridTransition = GridTransition.FADING_IN;
            grid.animate().alpha(1f).setDuration(GRID_FADE_STEP_MS).setInterpolator(Motion.LINEAR)
                    .withEndAction(() -> finishGridChange(true)).start();
        } else finishGridChange(true);
        return true;
    }

    private void finishGridChange(boolean refocus) {
        if (gridTransition == GridTransition.IDLE) return;
        grid.animate().cancel();
        if (gridTransition == GridTransition.FADING_OUT) {
            gridTransition = GridTransition.LAYOUT;
            applyTargetColumns();
        }
        grid.getViewTreeObserver().removeOnPreDrawListener(gridReady);
        grid.removeCallbacks(gridArtTimeout);
        grid.suppressLayout(false);
        grid.setAlpha(1f);
        grid.setItemAnimator(gridItemAnimator);
        gridItemAnimator = null;
        gridTransition = GridTransition.IDLE;
        boolean focusTile = restoreGridTile || focusAfterGridLayout;
        restoreGridTile = focusAfterGridLayout = false;
        if (refocus && focusTile && resumed && openPopup == null && hasWindowFocus()) focusTile(lastFocused);
    }

    /** A tile configured with launch_actions "input:<id>" (config.xml): switch to that TV input directly,
     *  the same path the Inputs menu's own rows use, instead of opening the input's owning app normally. */
    @Override
    public void onOpenInput(String inputId) {
        openInput(inputId);
    }

    /**
     * Hold OK on a tile: a glass menu next to it. Move starts reorder mode with this tile already picked up;
     * Remove from Home takes the shortcut off (the App Library can add it back);
     * App info opens the TV's page for the app, which is what holding OK used to do.
     */
    // ---- hold OK ---------------------------------------------------------------------------------
    // View's own long click misses on some remotes: an IR remote that sends its repeat frames as separate
    // presses, or a Bluetooth one whose repeats land after a tile rebind, never holds one DOWN long enough.
    // So the launcher times the hold itself: OK down on a tile, still down (or still repeating) after
    // HOLD_OK_MS opens the tile menu, and the UP that follows is eaten so it doesn't also open the app.

    private static final long HOLD_OK_MS = 550;
    private final OkPress tilePress = new OkPress();
    private int holdOkPosition = -1;
    private String holdOkKey;    // the app under OK when it went down; a tile rebuild can move another app to that slot
    private boolean holdOkFired;
    private final Runnable holdOkTimer = this::fireHoldOk;

    private static boolean isOkKey(int code) {
        return code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                || code == KeyEvent.KEYCODE_NUMPAD_ENTER || code == KeyEvent.KEYCODE_BUTTON_A;
    }

    /** True when the event belongs to a hold that opened the tile menu and must not reach the tile. */
    private boolean holdOk(KeyEvent event) {
        if (!isOkKey(event.getKeyCode())) return false;
        if (event.getAction() == KeyEvent.ACTION_DOWN && !event.isCanceled()) {
            if (event.getRepeatCount() == 0) {
                cancelHoldOk();
                tilePress.clear();
                if (reordering || openPopup != null || cardPrompt != null) return false;
                holdOkPosition = focusedTilePosition();
                holdOkKey = adapter.keyAt(holdOkPosition);
                if (holdOkKey == null) return false;
                holdOkFired = false;
                tilePress.start(event);
                handler.postDelayed(holdOkTimer, HOLD_OK_MS);
            }
            return holdOkFired && tilePress.matches(event);
        }
        if (!tilePress.active()) return false;
        boolean consume = holdOkFired || !released(event) || !tilePress.matches(event);
        if (consume && getCurrentFocus() != null) getCurrentFocus().setPressed(false);
        cancelHoldOk();
        tilePress.clear();
        return consume;
    }

    private void clearGridPress() {
        gridPress.clear();
        btnLibraryTop.removeCallbacks(fireGridHold);
        btnLibraryTop.cancelLongPress();
        btnLibraryTop.setPressed(false);
    }

    /** If focus goes away during a hold, eat the pending release without opening the tile. */
    private void cancelHoldOk() {
        handler.removeCallbacks(holdOkTimer);
        if (tilePress.active()) holdOkFired = true;
        holdOkPosition = -1;
        holdOkKey = null;
    }

    private void fireHoldOk() {
        if (holdOkKey == null || holdOkFired || !hasWindowFocus() || openPopup != null || reordering) return;
        int position = holdOkPosition;
        if (position != focusedTilePosition() || !holdOkKey.equals(adapter.keyAt(position))) return;
        holdOkFired = true;
        View card = getCurrentFocus();
        card.setPressed(false);
        onTileLongPress(position, card);
    }

    @Override
    public void onTileLongPress(int position, View card) {
        if (reordering || openPopup != null || gridTransition != GridTransition.IDLE) return;
        String key = adapter.keyAt(position);
        String pkg = adapter.packageAt(position);
        // Empty dock slots carry no app and have no menu.
        if (key == null || pkg == null || pkg.equals(getPackageName())) return;
        View panel = getLayoutInflater().inflate(R.layout.popup_inputs, root, false);
        LinearLayout rows = panel.findViewById(R.id.rows);
        PopupWindow popup = glassPopup(panel, (int) (200 * density));
        if (position < adapter.movableCount()) addSettingsMenuRow(rows, popup, tilePress, R.string.tile_move, () -> {
            if (!beginReorder()) return;
            int at = adapter.positionOf(key);   // beginReorder can rebuild the tiles
            if (at < 0) return;
            focusTile(at);
            pickUp(at);
        });
        if (!LibraryApps.excludedFromCatalog(libraryExcludedApps, pkg)) {
            addSettingsMenuRow(rows, popup, tilePress, R.string.library_remove_shortcut, () -> {
                if (LibraryApps.save(this, pkg, false)) beginGridChange(false, true);
                else Toast.makeText(this, R.string.library_save_failed, Toast.LENGTH_LONG).show();
            });
        }
        // Some firmware has no App info page at all; a row that only toasts "can't open" helps nobody.
        Intent info = SystemSettings.appInfo(this, pkg);
        if (info != null) addSettingsMenuRow(rows, popup, tilePress, R.string.library_app_info, () -> open(info));
        if (rows.getChildCount() == 0) return;
        panel.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        popup.setWidth(Math.max((int) (200 * density), panel.getMeasuredWidth()));
        // Dock tiles sit near the bottom of the screen: open the menu above the tile when it would not fit below.
        int[] at = new int[2];
        card.getLocationInWindow(at);
        int gap = (int) (10 * density), height = panel.getMeasuredHeight();
        if (at[1] + card.getHeight() + gap + height <= root.getHeight()) {
            dropIn(popup, panel, card, Gravity.START);
        } else {
            popup.showAtLocation(root, Gravity.NO_GRAVITY, at[0], Math.max(0, at[1] - gap - height));
            Motion.unfold(panel, height, 8 * density, true);
        }
        rows.getChildAt(0).requestFocus();
    }

    private void addSettingsMenuRow(LinearLayout rows, PopupWindow popup, OkPress opener, int title, Runnable action) {
        View row = getLayoutInflater().inflate(R.layout.item_input, rows, false);
        row.findViewById(R.id.icon).setVisibility(View.GONE);
        row.findViewById(R.id.dot).setVisibility(View.GONE);
        row.findViewById(R.id.status).setVisibility(View.GONE);
        ((TextView) row.findViewById(R.id.title)).setText(title);
        row.setOnClickListener(v -> {
            popup.dismiss();
            action.run();
        });
        row.setOnKeyListener(new PopupConfirm(row, opener));
        rows.addView(row);
    }

    private static final class OkPress {
        private int code, device;
        private long downTime = -1;

        void start(KeyEvent event) {
            code = event.getKeyCode();
            device = event.getDeviceId();
            downTime = event.getDownTime();
        }

        boolean active() { return downTime >= 0; }

        boolean matches(KeyEvent event) {
            return active() && event.getDownTime() == downTime && event.getKeyCode() == code
                    && event.getDeviceId() == device;
        }

        void clear() { downTime = -1; }
    }

    /** The opener's UP and presses interrupted by another row or window are not choices. */
    private static final class PopupConfirm implements View.OnKeyListener,
            View.OnAttachStateChangeListener, ViewTreeObserver.OnWindowFocusChangeListener {
        private final OkPress press = new OkPress();
        private final long openingTime;
        private final int openingCode, openingDevice;

        PopupConfirm(View row, OkPress opener) {
            openingTime = opener.downTime;
            openingCode = opener.code;
            openingDevice = opener.device;
            row.addOnAttachStateChangeListener(this);
            row.setOnFocusChangeListener((v, focused) -> {
                if (!focused) press.clear();
            });
        }

        @Override public void onViewAttachedToWindow(View row) {
            row.getViewTreeObserver().addOnWindowFocusChangeListener(this);
        }

        @Override public void onViewDetachedFromWindow(View row) {
            row.getViewTreeObserver().removeOnWindowFocusChangeListener(this);
            press.clear();
        }

        @Override public void onWindowFocusChanged(boolean focused) {
            if (!focused) press.clear();
        }

        @Override public boolean onKey(View row, int code, KeyEvent event) {
            if (!isOkKey(code)) return false;
            if (event.getDownTime() == openingTime && code == openingCode && event.getDeviceId() == openingDevice) {
                return true;
            }
            boolean focused = row.isFocused() && row.hasWindowFocus();
            if (focused && event.getAction() == KeyEvent.ACTION_DOWN && !event.isCanceled()) {
                if (event.getRepeatCount() == 0) press.start(event);
                else if (!press.matches(event)) press.clear();
                return true;
            }
            boolean activate = focused && released(event) && press.matches(event);
            press.clear();
            if (activate) row.performClick();
            return true;
        }
    }

    /**
     * Asks about the next card that has no decision for its current signing key. One prompt at a
     * time, only over a laid out grid with window focus (not under a popup or another app), and
     * the next one follows as soon as this one is answered. Nothing is shown until the owner says Show.
     */
    private void showCardPrompt() {
        if (!moduleCards || !tilesReady || promptsPaused || cardPrompt != null || !hasWindowFocus() || isFinishing()
                || reordering) return;
        if (cards.isEmpty() || !CardFeature.working()) return;
        CardFeature.run(() -> {
            showCardPromptNow();
            return null;
        }, null);
    }

    private void showCardPromptNow() {
        final Cards.Card card = Cards.firstPending(cards);
        if (card == null) return;

        View panel = getLayoutInflater().inflate(R.layout.dialog_card_prompt, root, false);
        ((TextView) panel.findViewById(R.id.title)).setText(getString(R.string.card_prompt_title, card.appLabel));
        ((TextView) panel.findViewById(R.id.body)).setText(card.state == Cards.State.RESIGNED
                ? getString(R.string.card_prompt_resigned, card.appLabel)
                : card.state == Cards.State.RELABELLED
                ? getString(R.string.card_prompt_relabelled, card.appLabel)
                : getString(R.string.card_prompt_body, card.appLabel));
        TextView names = panel.findViewById(R.id.names);
        if (Cards.fold(card.label).equals(Cards.fold(card.appLabel))) names.setVisibility(View.GONE);
        else names.setText(getString(R.string.card_prompt_names, card.label, card.appLabel));
        ((TextView) panel.findViewById(R.id.identity)).setText(
                getString(R.string.card_prompt_identity, card.pkg, Cards.shortDigest(card.digest)));
        TextView keep = panel.findViewById(R.id.btnKeep);
        TextView show = panel.findViewById(R.id.btnShow);

        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(panel);
        dialog.setCanceledOnTouchOutside(false);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout((int) (440 * density), ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setDimAmount(0.6f);
            w.setWindowAnimations(0);
        }
        // One decision per prompt: the buttons and Back (cancel) all end here.
        final boolean[] decided = {false};
        View.OnClickListener choose = v -> {
            if (decided[0]) return;
            decided[0] = true;
            cardPrompt = null;
            dialog.dismiss();
            decideCard(card, v.getId() == R.id.btnShow);   // guards its own card calls; the tile reload stays outside
            restoreFocus();   // the tiles changed under the prompt; this also chains the next prompt
        };
        keep.setOnClickListener(choose);
        show.setOnClickListener(choose);
        dialog.setOnCancelListener(d -> choose.onClick(keep));
        dialog.setOnDismissListener(d -> {
            panel.animate().cancel();
            if (cardPrompt == dialog) cardPrompt = null;
        });
        // Left and Right move between the two buttons; Up and Down stay put; the ends don't wrap.
        View.OnKeyListener keys = (v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) return true;
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT)
                return v.getId() == R.id.btnKeep;
            return keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                    && v.getId() == R.id.btnShow;
        };
        keep.setOnKeyListener(keys);
        show.setOnKeyListener(keys);
        cardPrompt = dialog;
        dialog.show();
        panel.setAlpha(0f);
        Motion.fade(panel, 1f, true);
        if (reveal.pending()) root.invalidate();
        keep.requestFocus();
    }

    /** Writes the owner's decision and rebuilds the tiles; focus is left where it is. */
    private void decideCard(Cards.Card card, boolean show) {
        boolean saved = CardFeature.run(() -> Cards.decide(Cards.storeFile(this), card, show), false);
        if (!saved) {
            Toast.makeText(this, R.string.card_not_saved, Toast.LENGTH_SHORT).show();
            promptsPaused = true;
        }
        reloadTiles();
    }

}
