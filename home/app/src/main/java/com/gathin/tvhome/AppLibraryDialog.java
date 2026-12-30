package com.gathin.tvhome;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.lang.ref.WeakReference;
import java.text.Collator;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.FutureTask;
import java.util.function.ToIntFunction;

/** On-demand picker for which GUI apps appear on Home. */
final class AppLibraryDialog {
    static final int ICON_DP = 80;
    static final int ICON_RADIUS_DP = 5;
    private static final int CARD_RADIUS_DP = 8;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LruCache<ComponentName, Bitmap> icons = new LruCache<>(12);
    private final Map<ComponentName, IconLoad> iconJobs = new HashMap<>();
    private FutureTask<Void> catalogJob;
    private final LibraryLoads loads = new LibraryLoads();
    private final Activity activity;
    private final ToIntFunction<String> homePosition;
    private final Runnable changed, dismissed;
    private final Set<String> excludedApps;
    private final LinearLayout panel;
    private final View backdrop;
    private final boolean reducedMotion, animations;
    private final float density;
    final PopupWindow popup;
    private boolean closed;
    private List<ResolveInfo> apps = new ArrayList<>();
    private Map<String, String> labels = new HashMap<>();
    private String selectedPackage;
    private int selectedPosition, selectedOffset;
    private int pendingFocus = RecyclerView.NO_POSITION;
    private RecyclerView catalog;
    private TextView done;
    private FrameLayout shelf;
    private GlassView highlight;
    private Motion.Highlight tracking;
    private boolean highlightShown;
    private ResolveInfo pressedApp;
    private View pressedCard;
    private long pressTime;
    private int pressDevice, pressCode;

    AppLibraryDialog(Activity activity, View backdrop, boolean animations, boolean reducedMotion,
                     ToIntFunction<String> homePosition, Runnable changed, Runnable dismissed, Set<String> excludedApps) {
        this.activity = activity;
        this.backdrop = backdrop;
        this.animations = animations;
        this.reducedMotion = reducedMotion;
        this.homePosition = homePosition;
        this.changed = changed;
        this.dismissed = dismissed;
        this.excludedApps = excludedApps;
        density = activity.getResources().getDisplayMetrics().density;
        panel = new LinearLayout(activity) {
            @Override public boolean dispatchKeyEvent(KeyEvent event) {
                int key = event.getKeyCode();
                if (catalog != null && (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER
                        || key == KeyEvent.KEYCODE_NUMPAD_ENTER || key == KeyEvent.KEYCODE_BUTTON_A)
                        && (catalog.hasFocus() || pendingFocus != RecyclerView.NO_POSITION || pressedApp != null)) {
                    return confirmCard(event);
                }
                if (event.getAction() == KeyEvent.ACTION_DOWN) cancelConfirm();
                return super.dispatchKeyEvent(event);
            }

            @Override public void onWindowFocusChanged(boolean focused) {
                super.onWindowFocusChanged(focused);
                if (!focused) cancelConfirm();
            }
        };
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(0, dp(8), 0, dp(12));
        panel.setBackgroundResource(R.drawable.glass_panel);
        View decor = activity.getWindow().getDecorView();
        int width = Math.min(dp(800), Math.max(dp(200), decor.getWidth() - dp(64)));
        popup = new PopupWindow(panel, width, dp(254), true);
        popup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        popup.setOutsideTouchable(true);
        popup.setAnimationStyle(0);
        popup.setOnDismissListener(this::finish);
    }

    void close() {
        if (popup.isShowing()) popup.dismiss();
        else finish();
    }

    private void finish() {
        if (closed) return;
        closed = true;
        panel.animate().cancel();
        AppAdapter.cancelArt(catalogJob);
        catalogJob = null;
        clearIcons();
        stopHighlight();
        Motion.fade(backdrop, 0f, animations && !reducedMotion);
        dismissed.run();
    }

    void show() { load(true); }

    void refresh() {
        clearIcons();
        load(false);
    }

    private void clearIcons() {
        for (IconLoad load : iconJobs.values()) AppAdapter.cancelArt(load.job);
        iconJobs.clear();
        icons.evictAll();
    }

    private void reveal() {
        panel.setAlpha(0f);
        popup.showAtLocation(activity.getWindow().getDecorView(), Gravity.CENTER, 0, 0);
        // Fade in Home's window; Sony's window dimming can lag the popup.
        Motion.fade(backdrop, 1f, animations && !reducedMotion);
        Motion.fade(panel, 1f, animations && !reducedMotion);
    }

    private static ComponentName component(ResolveInfo app) {
        return new ComponentName(app.activityInfo.packageName, app.activityInfo.name);
    }

    private static Set<ComponentName> settingsHandlers(PackageManager pm) {
        Set<ComponentName> handlers = new HashSet<>();
        for (String action : new String[]{Settings.ACTION_SETTINGS, Settings.ACTION_HOME_SETTINGS}) {
            for (ResolveInfo handler : pm.queryIntentActivities(new Intent(action),
                    PackageManager.MATCH_DEFAULT_ONLY | PackageManager.MATCH_SYSTEM_ONLY)) {
                if (handler.activityInfo != null) handlers.add(component(handler));
            }
        }
        ResolveInfo home = pm.resolveActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
                PackageManager.MATCH_DEFAULT_ONLY);
        if (home != null && home.activityInfo != null) handlers.add(component(home));
        return handlers;
    }

    private void load(boolean reveal) {
        if (closed) return;
        AppAdapter.cancelArt(catalogJob);
        int generation = loads.start(reveal);
        Context context = activity.getApplicationContext();
        PackageManager pm = context.getPackageManager();
        String self = context.getPackageName();
        Set<String> exclusions = excludedApps;
        Handler handler = main;
        WeakReference<AppLibraryDialog> target = new WeakReference<>(this);
        catalogJob = AppAdapter.queueArt(() -> {
            Set<ComponentName> systemHandlers = settingsHandlers(pm);
            Map<String, ResolveInfo> unique = new LinkedHashMap<>();
            for (String category : new String[]{Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER}) {
                for (ResolveInfo info : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(category), 0)) {
                    if (info.activityInfo == null) continue;
                    String pkg = info.activityInfo.packageName;
                    if (!pkg.equals(self) && !unique.containsKey(pkg) && !LibraryApps.excludedFromCatalog(exclusions, pkg)
                            && !systemHandlers.contains(component(info)) && LibraryApps.launchable(context, info)) {
                        unique.put(pkg, info);
                    }
                }
            }
            Map<String, String> names = new HashMap<>();
            for (Map.Entry<String, ResolveInfo> item : unique.entrySet()) {
                String pkg = item.getKey();
                try { names.put(pkg, LibraryApps.catalogLabel(String.valueOf(item.getValue().loadLabel(pm)), pkg)); }
                catch (RuntimeException unavailable) { names.put(pkg, LibraryApps.displayLabel(pkg, pkg)); }
            }
            handler.post(() -> {
                AppLibraryDialog dialog = target.get();
                if (dialog == null || dialog.closed || !dialog.loads.isLatest(generation)) return;
                dialog.catalogJob = null;
                dialog.labels = names;
                dialog.fill(new ArrayList<>(unique.values()));
                if (dialog.loads.takeReveal()) dialog.reveal();
            });
        });
    }

    private void fill(List<ResolveInfo> catalogue) {
        apps = catalogue;
        sortCatalog();
        showCatalog();
    }

    private void sortCatalog() {
        Map<String, Integer> home = new HashMap<>();
        for (ResolveInfo app : apps) {
            String pkg = app.activityInfo.packageName;
            home.put(pkg, homePosition.applyAsInt(pkg));
        }
        Collator collator = Collator.getInstance();
        apps.sort((a, b) -> {
            String pa = a.activityInfo.packageName, pb = b.activityInfo.packageName;
            return LibraryApps.compareCatalog(home.get(pa), labels.get(pa), pa, home.get(pb), labels.get(pb), pb, collator);
        });
    }

    private static final class IconLoad {
        FutureTask<Void> job;
    }

    private void cancelIcon(ComponentName key) {
        IconLoad load = iconJobs.remove(key);
        if (load != null) AppAdapter.cancelArt(load.job);
    }

    private void bindIcon(Row row, ResolveInfo app) {
        ComponentName key = row.key;
        Bitmap cached = icons.get(key);
        row.showIcon(cached);
        if (cached != null || catalogJob != null || iconJobs.containsKey(key)) return;
        int side = row.icon.getLayoutParams().width;
        Context context = activity.getApplicationContext();
        Handler handler = main;
        WeakReference<AppLibraryDialog> target = new WeakReference<>(this);
        IconLoad load = new IconLoad();
        iconJobs.put(key, load);
        load.job = AppAdapter.queueArt(() -> {
            Bitmap bitmap;
            try {
                bitmap = AppAdapter.libraryIcon(context, app, side);
            } catch (Resources.NotFoundException | IllegalArgumentException | SecurityException unavailable) {
                bitmap = null;
            }
            Bitmap loaded = bitmap;
            handler.post(() -> {
                AppLibraryDialog dialog = target.get();
                if (dialog != null) dialog.showIcon(key, load, loaded);
            });
        });
    }

    private void showIcon(ComponentName key, IconLoad load, Bitmap bitmap) {
        if (closed || !iconJobs.remove(key, load)) return;
        if (bitmap != null) icons.put(key, bitmap);
        if (catalog == null) return;
        for (int i = 0; i < catalog.getChildCount(); i++) {
            Row row = (Row) catalog.getChildViewHolder(catalog.getChildAt(i));
            if (!key.equals(row.key)) continue;
            if (bitmap != null) row.showIcon(bitmap);
            else row.icon.setImageResource(R.drawable.ic_apps);
        }
    }

    private void stopHighlight() {
        cancelConfirm();
        if (tracking != null) tracking.hide();
        if (catalog != null) {
            catalog.stopScroll();
            catalog.setAdapter(null);
        }
        catalog = null;
        highlightShown = false;
    }

    private void highlight(View card, boolean animate) {
        if (catalog == null || card.getParent() != catalog) return;
        Rect rect = new Rect(0, 0, card.getWidth(), card.getHeight());
        shelf.offsetDescendantRectToMyCoords(card, rect);
        tracking.move(rect.left - dp(6), rect.top - dp(6), highlightShown && animate && animations);
        highlightShown = true;
        highlight.setAlpha(1f);
    }

    private void showCatalog() {
        stopHighlight();
        panel.removeAllViews();
        LinearLayout header = new LinearLayout(activity);
        header.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        header.setGravity(Gravity.CENTER_VERTICAL);
        int inset = dp(10) + dp(6);
        header.setPadding(inset, dp(4), inset, dp(4));
        TextView title = text(activity.getString(R.string.app_library), 22, Color.WHITE);
        header.addView(title, new LinearLayout.LayoutParams(0, dp(36), 1));
        title.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        TextView count = text(activity.getResources().getQuantityString(
                R.plurals.library_app_count, apps.size(), apps.size()), 13, 0xA6FFFFFF);
        count.setSingleLine(true);
        header.addView(count, new LinearLayout.LayoutParams(-2, -2));
        // The launcher has no global supportsRtl: explicitly mirror this horizontal row.
        done = text(activity.getString(R.string.library_done), 13, Color.BLACK);
        done.setGravity(Gravity.CENTER);
        done.setPadding(dp(12), 0, dp(12), 0);
        done.setBackground(surface(Color.WHITE, dp(6)));
        done.setFocusableInTouchMode(true);
        done.setVisibility(View.GONE);
        done.setOnClickListener(v -> close());
        done.setOnKeyListener((v, key, event) -> {
            if (key != KeyEvent.KEYCODE_DPAD_DOWN) return false;
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                LinearLayoutManager layout = (LinearLayoutManager) catalog.getLayoutManager();
                pendingFocus = selectedPosition;
                layout.scrollToPositionWithOffset(selectedPosition, Math.max(0, selectedOffset));
            }
            return true;
        });
        LinearLayout.LayoutParams doneParams = new LinearLayout.LayoutParams(-2, dp(28));
        doneParams.setMarginStart(dp(12));
        header.addView(done, doneParams);
        panel.addView(header, new LinearLayout.LayoutParams(-1, dp(44)));
        panel.setFocusableInTouchMode(apps.isEmpty());
        if (apps.isEmpty()) {
            TextView empty = text(activity.getString(R.string.library_empty), 18, Color.WHITE);
            empty.setPadding(inset, dp(10), inset, dp(8));
            panel.addView(empty, new LinearLayout.LayoutParams(-1, -2));
            panel.requestFocus();
            return;
        }
        shelf = new FrameLayout(activity);
        shelf.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        RecyclerView list = new RecyclerView(activity);
        list.setLayoutDirection(View.LAYOUT_DIRECTION_LTR); // Keep On home physically left; labels still follow locale.
        catalog = list;
        int position = Math.min(selectedPosition, apps.size() - 1);
        for (int i = 0; i < apps.size(); i++) {
            if (apps.get(i).activityInfo.packageName.equals(selectedPackage)) { position = i; break; }
        }
        pendingFocus = position;
        LinearLayoutManager layout = new LinearLayoutManager(activity, RecyclerView.HORIZONTAL, false) {
            @Override public void onLayoutCompleted(RecyclerView.State state) {
                super.onLayoutCompleted(state);
                if (pendingFocus == RecyclerView.NO_POSITION || catalog != list) return;
                View card = findViewByPosition(pendingFocus);
                if (card != null && card.requestFocus()) {
                    pendingFocus = RecyclerView.NO_POSITION;
                    highlight(card, false);
                }
            }

            @Override public boolean requestChildRectangleOnScreen(@NonNull RecyclerView parent,
                    @NonNull View child, @NonNull Rect rect, boolean immediate, boolean focusedChildVisible) {
                RecyclerView.LayoutParams lp = (RecyclerView.LayoutParams) child.getLayoutParams();
                int left = getDecoratedLeft(child) - lp.leftMargin - getPaddingLeft();
                int right = getDecoratedRight(child) + lp.rightMargin - (getWidth() - getPaddingRight());
                int dx = left < 0 ? left : Math.max(0, right);
                if (dx == 0) {
                    parent.stopScroll();
                    return false;
                }
                Motion.scroll(parent, dx, 0, animations && !immediate && !reducedMotion
                        && pendingFocus == RecyclerView.NO_POSITION);
                return true;
            }
        };
        list.setLayoutManager(layout);
        list.setItemAnimator(null);
        list.setOverScrollMode(View.OVER_SCROLL_NEVER);
        list.setClipToPadding(false);
        list.setPadding(dp(10), dp(8), dp(10), dp(8));
        list.setAdapter(new Catalog());
        shelf.addView(list, new FrameLayout.LayoutParams(-1, -1));
        highlight = new GlassView(activity, null);
        highlight.setRadius(dp(CARD_RADIUS_DP));
        highlight.setAlpha(0f);
        highlight.setFocusable(false);
        highlight.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        shelf.addView(highlight, new FrameLayout.LayoutParams(dp(132) + 2 * dp(6), dp(170) + 2 * dp(6)));
        tracking = new Motion.Highlight(highlight, reducedMotion);
        list.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                if (catalog == rv && highlightShown) tracking.scroll(dx, dy);
            }
        });
        panel.addView(shelf, new LinearLayout.LayoutParams(-1, 0, 1));
        layout.scrollToPositionWithOffset(position, selectedOffset);
    }

    private int confirmPosition() {
        if (pendingFocus != RecyclerView.NO_POSITION) return pendingFocus;
        View card = catalog.findFocus();
        return card == null ? RecyclerView.NO_POSITION : catalog.getChildAdapterPosition(card);
    }

    private void cancelConfirm() {
        pressedApp = null;
        if (pressedCard != null) {
            pressedCard.setPressed(false);
            pressedCard = null;
        }
    }

    // Keep a tap armed across RecyclerView relayouts, but never treat a held key as another tap.
    private boolean confirmCard(KeyEvent event) {
        int at = confirmPosition();
        ResolveInfo target = at >= 0 && at < apps.size() ? apps.get(at) : null;
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            if (event.getRepeatCount() == 0 && !event.isCanceled()) {
                cancelConfirm();
                pressedApp = target;
                pressTime = event.getDownTime();
                pressDevice = event.getDeviceId();
                pressCode = event.getKeyCode();
                if (pressedApp != null && pendingFocus == RecyclerView.NO_POSITION) {
                    pressedCard = catalog.findFocus();
                    pressedCard.setPressed(true);
                }
            } else if (event.getDeviceId() == pressDevice && event.getKeyCode() == pressCode) {
                cancelConfirm();
            }
        } else if (event.getAction() == KeyEvent.ACTION_UP) {
            boolean click = pressedApp != null && pressedApp == target
                    && event.getDownTime() == pressTime && event.getDeviceId() == pressDevice
                    && event.getKeyCode() == pressCode && !event.isCanceled() && panel.hasWindowFocus()
                    && event.getEventTime() >= pressTime
                    && event.getEventTime() - pressTime < ViewConfiguration.getLongPressTimeout();
            cancelConfirm();
            if (click) {
                panel.playSoundEffect(android.view.SoundEffectConstants.CLICK);
                changeHome(target, homePosition.applyAsInt(target.activityInfo.packageName) < 0);
            }
        }
        return true;
    }

    private void changeHome(ResolveInfo app, boolean add) {
        if (!LibraryApps.save(activity, app.activityInfo.packageName, add)) {
            Toast.makeText(activity, R.string.library_save_failed, Toast.LENGTH_LONG).show();
            return;
        }
        int from = apps.indexOf(app);
        // Checked cards are a prefix, so every card to the right of an unchecked one is unchecked too.
        int next = from;
        if (add) {
            if (from + 1 < apps.size()) next = from + 1;
            else if (from > 0 && homePosition.applyAsInt(apps.get(from - 1).activityInfo.packageName) < 0) {
                next = from - 1;
            }
        }
        changed.run();
        sortCatalog();
        int to = apps.indexOf(app);
        RecyclerView.Adapter<?> cards = catalog.getAdapter();
        if (add && next == from) {
            // Extra OK taps must not immediately remove the last app just pinned.
            catalog.stopScroll();
            pendingFocus = RecyclerView.NO_POSITION;
            selectedPackage = app.activityInfo.packageName;
            selectedPosition = to;
            selectedOffset = 0;
            done.setVisibility(View.VISIBLE);
            done.requestFocus();
            tracking.hide();
            highlightShown = false;
            if (from != to) cards.notifyItemMoved(from, to);
        } else if (add || from != to) {
            LinearLayoutManager layout = (LinearLayoutManager) catalog.getLayoutManager();
            if (!add) {
                // Removal keeps a visible neighbour instead of following the app into its new group.
                int first = layout.findFirstCompletelyVisibleItemPosition();
                int last = layout.findLastCompletelyVisibleItemPosition();
                if (first != RecyclerView.NO_POSITION) {
                    if (from < last) next = Math.max(first, from + 1);
                    else if (from > first) next = Math.min(last, from - 1);
                }
            }
            View card = layout.findViewByPosition(next);
            int offset = card == null ? selectedOffset : cardOffset(layout, card);
            int lastOffset = catalog.getWidth() - catalog.getPaddingLeft() - catalog.getPaddingRight() - dp(132) - 2 * dp(6);
            // The other cards retain their relative order on a one-card membership change.
            int restored = next == from ? to
                    : next + (from < next && next <= to ? -1 : to <= next && next < from ? 1 : 0);
            View focused = catalog.findFocus();
            if (pendingFocus == RecyclerView.NO_POSITION && focused != null) highlight(focused, false);
            pendingFocus = restored;
            catalog.stopScroll();
            if (next != from && card != null) card.requestFocus();
            if (from != to) cards.notifyItemMoved(from, to);
            layout.scrollToPositionWithOffset(restored, Math.max(0, Math.min(offset, lastOffset)));
        }
        cards.notifyItemChanged(to);
    }

    private int cardOffset(LinearLayoutManager layout, View card) {
        RecyclerView.LayoutParams params = (RecyclerView.LayoutParams) card.getLayoutParams();
        return layout.getDecoratedLeft(card) - params.leftMargin - catalog.getPaddingLeft();
    }

    private TextView text(String value, int size, int color) {
        TextView view = new TextView(activity);
        view.setText(value);
        view.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
        view.setGravity(Gravity.START);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setTypeface(UiFont.get(activity, R.string.font_medium));
        view.setLetterSpacing(0.01f);
        view.setIncludeFontPadding(false);
        return view;
    }

    private int dp(int value) { return Math.round(value * density); }

    private GradientDrawable surface(int color, int radius) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(radius));
        return bg;
    }

    private final class Catalog extends RecyclerView.Adapter<Row> {
        private final List<ResolveInfo> entries = apps;
        @NonNull @Override public Row onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            FrameLayout card = new FrameLayout(activity);
            RecyclerView.LayoutParams params = new RecyclerView.LayoutParams(dp(132), dp(170));
            params.setMargins(dp(6), dp(2), dp(6), dp(2));
            card.setLayoutParams(params);
            card.setBackground(surface(0xFF28282B, CARD_RADIUS_DP));
            card.setClipToOutline(true);
            card.setDefaultFocusHighlightEnabled(false);
            card.setFocusableInTouchMode(true);
            card.setClickable(true);
            card.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);

            ImageView icon = new ImageView(activity);
            icon.setId(R.id.icon);
            icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            icon.setBackground(surface(0xFF303034, ICON_RADIUS_DP));
            icon.setClipToOutline(true);
            FrameLayout.LayoutParams iconParams = new FrameLayout.LayoutParams(dp(ICON_DP), dp(ICON_DP), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            iconParams.topMargin = dp(16);
            card.addView(icon, iconParams);

            TextView name = text("", 13, Color.WHITE);
            name.setId(R.id.title);
            name.setGravity(Gravity.CENTER);
            name.setMaxLines(1);
            name.setEllipsize(TextUtils.TruncateAt.END);
            name.setAutoSizeTextTypeUniformWithConfiguration(11, 13, 1, TypedValue.COMPLEX_UNIT_SP);
            name.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            FrameLayout.LayoutParams nameParams = new FrameLayout.LayoutParams(dp(112), dp(30), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            nameParams.topMargin = dp(105);
            card.addView(name, nameParams);

            TextView strip = text(activity.getString(R.string.library_on_home), 12, Color.WHITE);
            strip.setId(R.id.status);
            strip.setBackgroundColor(0xFF146C43);
            strip.setGravity(Gravity.CENTER);
            strip.setMaxLines(1);
            strip.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            card.addView(strip, new FrameLayout.LayoutParams(-1, dp(26), Gravity.BOTTOM));
            Row holder = new Row(card, icon, name, strip);
            card.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                @Override public void onInitializeAccessibilityNodeInfo(@NonNull View view, @NonNull AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(view, info);
                    info.setClassName("android.widget.CheckBox");
                    info.setCheckable(true);
                    info.setChecked(holder.checked);
                }
            });
            return holder;
        }

        @Override public void onBindViewHolder(@NonNull Row holder, int position) {
            ResolveInfo app = entries.get(position);
            String pkg = app.activityInfo.packageName;
            ComponentName key = component(app);
            if (!key.equals(holder.key)) {
                cancelIcon(holder.key);
                holder.icon.setImageDrawable(null);
                holder.bitmap = null;
            }
            holder.key = key;
            holder.itemView.setPressed(false);
            bindIcon(holder, app);
            String name = labels.get(pkg);
            holder.name.setText(name);
            holder.itemView.setContentDescription(name);
            holder.checked = homePosition.applyAsInt(pkg) >= 0;
            holder.strip.setVisibility(holder.checked ? View.VISIBLE : View.INVISIBLE);
            holder.itemView.setOnClickListener(v -> {
                int at = holder.getBindingAdapterPosition();
                if (key.equals(holder.key) && at != RecyclerView.NO_POSITION
                        && (pendingFocus == RecyclerView.NO_POSITION || at == pendingFocus)) {
                    changeHome(app, homePosition.applyAsInt(pkg) < 0);
                }
            });
            holder.itemView.setOnFocusChangeListener((v, focused) -> {
                if (focused) {
                    done.setVisibility(View.GONE);
                    selectedPackage = pkg;
                    selectedOffset = Math.max(0, cardOffset((LinearLayoutManager) catalog.getLayoutManager(), v));
                    if (pendingFocus == RecyclerView.NO_POSITION) {
                        if (v.getWidth() > 0) highlight(v, true);
                        else v.post(() -> {
                            if (v.hasFocus() && pendingFocus == RecyclerView.NO_POSITION) highlight(v, false);
                        });
                    }
                    int index = holder.getBindingAdapterPosition();
                    if (index != RecyclerView.NO_POSITION) selectedPosition = index;
                }
            });
            holder.itemView.setOnKeyListener((v, keyCode, event) -> {
                int index = holder.getBindingAdapterPosition();
                return event.getAction() == KeyEvent.ACTION_DOWN && (keyCode == KeyEvent.KEYCODE_DPAD_UP
                        || keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                        || keyCode == KeyEvent.KEYCODE_DPAD_LEFT && index == 0
                        || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && index == entries.size() - 1);
            });
        }

        @Override public void onViewAttachedToWindow(@NonNull Row holder) {
            int index = holder.getBindingAdapterPosition();
            if (index != RecyclerView.NO_POSITION) bindIcon(holder, entries.get(index));
        }

        @Override public void onViewDetachedFromWindow(@NonNull Row holder) {
            holder.itemView.setPressed(false);
            cancelIcon(holder.key);
        }

        @Override public void onViewRecycled(@NonNull Row holder) {
            cancelIcon(holder.key);
            holder.key = null;
            holder.bitmap = null;
            holder.icon.setImageDrawable(null);
            holder.name.setText(null);
            holder.strip.setVisibility(View.INVISIBLE);
            holder.checked = false;
            holder.itemView.setContentDescription(null);
            holder.itemView.setOnClickListener(null);
            holder.itemView.setOnFocusChangeListener(null);
            holder.itemView.setOnKeyListener(null);
            holder.itemView.setPressed(false);
        }

        @Override public int getItemCount() { return entries.size(); }
    }

    private static final class Row extends RecyclerView.ViewHolder {
        final ImageView icon;
        final TextView name, strip;
        ComponentName key;
        Bitmap bitmap;
        boolean checked;

        Row(View view, ImageView icon, TextView name, TextView strip) {
            super(view);
            this.icon = icon;
            this.name = name;
            this.strip = strip;
        }

        void showIcon(Bitmap next) {
            if (bitmap == next) return;
            bitmap = next;
            icon.setImageBitmap(next);
        }

    }
}
