package com.gathin.tvhome;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Rect;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * App tiles. The first row is the pinned dock (favourites, fixed order,
 * then empty slots up to a full row, see {@link DockSlots}), then the module cards the owner chose to show
 * (by label), the rest is alphabetical.
 */
public class AppAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

    private static final String AMAZON_STORE = "com.amazon.venezia";
    private static final String AMAZON_STORE_ACTION = "com.amazon.venezia.ade.FIND_LAUNCH";

    interface TileListener {
        boolean tilesReady();
        void onTileFocused(int position, View card);
        void onTileLaunch(Intent intent, String label);

        /** Called for a D-pad direction key on a tile. Return true when handled (focus stays put). */
        boolean onTileVerticalKey(int position, int keyCode);

        /** Hold OK on a tile: the activity shows the tile menu (move, remove from Home, app info). */
        void onTileLongPress(int position, View card);
        /** A tile whose launch_actions entry is "input:<id>": switch to that TV input instead of opening an app. */
        void onOpenInput(String inputId);
    }

    static final class Entry {
        static final int APP = 0, CARD = 1, EMPTY = 2;

        final int kind;
        final String label;
        final ComponentName component;
        final String pkg;
        final ResolveInfo info;
        /** Text under the tile when it is focused in the grid: the label, plus the caption for a card. */
        final String name;
        Entry(int kind, String label, ComponentName component, ResolveInfo info, String caption) {
            this.kind = kind;
            this.label = label;
            this.component = component;
            this.pkg = component.getPackageName();
            this.info = info;
            this.name = caption == null ? label : label + " \u00B7 " + caption;
        }
    }

    static final float FOCUS_SCALE = 1.10f;
    /** Design size of a tile (dp); tiles shrink from here when the columns don't fit, see tileWidthPx. */
    static final float DESIGN_W_DP = 180f, DESIGN_H_DP = 101f;

    /**
     * Tile width for a grid of this inner width: the cell minus room for the focus zoom and the glass
     * highlight, capped at the design size so 4 columns on a 1080p TV look exactly as before.
     */
    static int tileWidthPx(int innerWidthPx, int columns, float density) {
        int design = Math.round(DESIGN_W_DP * density);
        if (innerWidthPx <= 0 || columns <= 0) return design;
        int cell = innerWidthPx / columns;
        int fit = (int) ((cell - 12 * density) / FOCUS_SCALE);
        return Math.max(Math.round(80 * density), Math.min(design, fit));
    }

    static int tileHeightPx(int tileWidthPx) {
        return Math.round(tileWidthPx * DESIGN_H_DP / DESIGN_W_DP);
    }

    static int itemHeightPx(int tileHeightPx, float density) {
        return tileHeightPx + Math.round(45 * density);
    }

    static int focusPixels(int restPixels) {
        return (11 * restPixels + 9) / 10;
    }

    static final float DOCK_EXTRA_DP = 18;
    static final float BOTTOM_ROOM_DP = 30;
    static final float TITLE_ROOM_DP = 104;
    static final float TOP_ROOM_DP = 12;

    static final ThreadPoolExecutor ART_LOADER = new ThreadPoolExecutor(
            1, 1, 0, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>());
    private final Handler artworkMain = new Handler(Looper.getMainLooper());

    static FutureTask<Void> queueArt(Runnable work) {
        FutureTask<Void> job = new FutureTask<>(work, null);
        ART_LOADER.execute(job);
        return job;
    }

    static void cancelArt(FutureTask<Void> job) {
        if (job == null) return;
        job.cancel(false);
        ART_LOADER.remove(job);
    }

    private final Set<Holder> bound = new HashSet<>();
    private RecyclerView grid;
    private int tileWidth;
    private Runnable artReadyListener;
    private final View.OnLayoutChangeListener resizeTiles = (v, l, t, r, b, ol, ot, or, ob) -> {
        int width = measuredTileWidth(v);
        if (width == tileWidth) return;
        tileWidth = width;
        boolean stale = false;
        for (Holder holder : bound) {
            if (holder.width != width) {
                holder.clearArt();
                stale = true;
            }
        }
        if (stale) v.post(() -> { if (grid == v) notifyDataSetChanged(); });
    };
    private final Context ctx;
    /** The owner's saved order (reorder button, Order): key -> rank. Empty when there is none or it no longer applies. */
    private Map<String, Integer> savedRanks = Collections.emptyMap();
    /** Dock size recorded with the saved order (Order.docked), or -1: then dock_apps says which tiles are docked. */
    private int savedDocked = -1;
    /** Reorder mode: no empty dock slots, so every position holds a tile that can move. */
    private boolean reordering;
    private final TileListener listener;
    private int dockSize;
    /** config always_show_names: the alpha of an unfocused tile's name (0 hides it). */
    private final float restNameAlpha;
    /** Dock order (config.xml dock_apps, or a theme's config.json). */
    private final List<String> favourites;
    /** Grid apps fill the dock slots dock_apps leaves free (config.xml, fill_dock). */
    private final boolean fillDock;
    /** Dock apps found at the last reload, and the empty slots after them. */
    private int docked, emptySlots;
    /** Never shown as tiles (res/values/config.xml, hidden_apps). */
    private final Set<String> hidden;
    /** Apps pre-seeded into the App library's "added" set (config.xml library_apps); empty by default. */
    private final Set<String> libraryPreload;
    /** Packages with a leanback entry at the last reload(): their tiles launch with the leanback category. */
    private Set<String> leanbackPackages = new HashSet<>();
    /** Package to the action its tile sends instead of the start screen (config.xml, launch_actions). */
    private final Map<String, String> launchActions;
    /** Tile names and bundled banners that replace the app's own (config.xml, app_labels and app_banners). */
    private final Map<String, String> appLabels, appBanners;
    /** Packages drawn from their icon and name even when they have a banner (config.xml icon_tiles). */
    private final Set<String> iconTiles;
    private final List<Entry> items = new ArrayList<>();

    AppAdapter(Context ctx, TileListener listener, int dockSize, Config cfg) {
        this.ctx = ctx;
        this.listener = listener;
        this.dockSize = dockSize;
        this.favourites = cfg.dockApps;
        this.fillDock = cfg.fillDock;
        this.hidden = new HashSet<>(cfg.hiddenApps);
        this.libraryPreload = new HashSet<>(cfg.libraryApps);
        this.restNameAlpha = cfg.alwaysShowNames ? 0.75f : 0f;
        this.launchActions = cfg.launchActions;
        this.iconTiles = new HashSet<>(Arrays.asList(ctx.getResources().getStringArray(R.array.icon_tiles)));
        this.appLabels = cfg.appLabels;
        this.appBanners = cfg.appBanners;
        // Tiles keep their identity across reload(), so a focused tile stays on its app instead of
        // its view being rebound to whatever app now sits in that slot.
        setHasStableIds(true);
    }

    void setColumns(int columns) {
        dockSize = columns;
        if (grid != null) tileWidth = measuredTileWidth(grid);
    }

    /**
     * Rebuilds the tiles. A shown module card stands in for every tile of its package (same component,
     * so focus follows it); hidden_apps wins over a card, and a card's package in dock_apps takes that slot.
     */
    void reload(List<Cards.Card> cards, List<ResolveInfo> leanback) {
        PackageManager pm = ctx.getPackageManager();
        List<ResolveInfo> found = new ArrayList<>();
        Set<String> tvPackages = new HashSet<>();
        for (ResolveInfo ri : leanback) {
            if (ri.activityInfo != null && !LibraryApps.hiddenUtility(ri.activityInfo.packageName)
                    && LibraryApps.launchable(ctx, ri)) {
                found.add(ri);
                tvPackages.add(ri.activityInfo.packageName);
            }
        }
        // The Amazon store has an explicit legacy launch action; it is not a Library catalogue entry.
        ResolveInfo store = pm.resolveActivity(new Intent(AMAZON_STORE_ACTION).setPackage(AMAZON_STORE), 0);
        if (store != null && !tvPackages.contains(AMAZON_STORE) && LibraryApps.launchable(ctx, store)) {
            found.add(store);
            tvPackages.add(AMAZON_STORE);
        }
        leanbackPackages = tvPackages;
        // Copy before merging: LibraryApps.load() may return an immutable empty set (#419).
        Set<String> added = new HashSet<>(LibraryApps.load(ctx));
        added.addAll(libraryPreload);
        Set<String> removed = LibraryApps.loadRemoved(ctx);
        if (!added.isEmpty()) {
            for (ResolveInfo ri : pm.queryIntentActivities(
                    new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)) {
                if (ri.activityInfo != null && added.contains(ri.activityInfo.packageName)
                        && !LibraryApps.hiddenUtility(ri.activityInfo.packageName)
                        && !tvPackages.contains(ri.activityInfo.packageName) && LibraryApps.launchable(ctx, ri)) {
                    found.add(ri);
                }
            }
        }
        Map<String, Cards.Card> cardByPkg = new HashMap<>();
        for (Cards.Card c : cards) cardByPkg.put(c.pkg, c);
        // Prefer the first usable launcher alias unless a valid configured module component supersedes it.
        Map<String, ResolveInfo> chosen = new LinkedHashMap<>();
        for (ResolveInfo ri : found) {
            String pkg = ri.activityInfo.packageName;
            if (pkg.equals(ctx.getPackageName())
                    || !LibraryApps.visible(tvPackages.contains(pkg), hidden.contains(pkg), added.contains(pkg), removed.contains(pkg))) continue;
            Cards.Card card = cardByPkg.get(pkg);
            if (card != null && card.component.getClassName().equals(ri.activityInfo.name)) chosen.put(pkg, ri);
            else chosen.putIfAbsent(pkg, ri);
        }
        List<Entry> fresh = new ArrayList<>(chosen.size());
        for (Map.Entry<String, ResolveInfo> candidate : chosen.entrySet()) {
            String pkg = candidate.getKey();
            ResolveInfo ri = candidate.getValue();
            ComponentName component = new ComponentName(pkg, ri.activityInfo.name);
            Cards.Card card = cardByPkg.get(pkg);
            if (card != null && !card.component.equals(component)) card = null;
            // Same cleaner as the card prompt: an app label with a bidi override or line separator must not
            // redraw the tile name as something else (#117).
            String label = LibraryApps.displayLabel(card != null ? card.label : Cards.cleanLabel(
                    appLabels.containsKey(pkg) ? appLabels.get(pkg) : String.valueOf(ri.loadLabel(pm)), pkg), pkg);
            fresh.add(new Entry(card == null ? Entry.APP : Entry.CARD, label, component, ri,
                    card == null ? null : card.caption));
        }
        Collections.sort(fresh, (a, b) -> {
            // The owner's own order first; tiles it does not know (new installs) follow by the rule below.
            int saved = Order.compare(savedRanks, a.component.flattenToShortString(), b.component.flattenToShortString());
            if (saved != 0) return saved;
            int fa = favourites.indexOf(a.pkg), fb = favourites.indexOf(b.pkg);
            if (fa >= 0 || fb >= 0) {
                if (fa < 0) return 1;
                if (fb < 0) return -1;
                return Integer.compare(fa, fb);
            }
            // Cards come right after the configured dock apps, before the alphabetical grid.
            boolean ca = a.kind == Entry.CARD, cb = b.kind == Entry.CARD;
            if (ca != cb) return ca ? -1 : 1;
            return a.label.compareToIgnoreCase(b.label);
        });
        docked = 0;
        while (docked < fresh.size() && isDocked(fresh.get(docked))) docked++;
        emptySlots = !reordering ? DockSlots.empty(docked, dockSize, fresh.size(), fillDock) : 0;
        for (int i = 0; i < emptySlots; i++) {
            fresh.add(docked + i, new Entry(Entry.EMPTY, "", new ComponentName(ctx, "empty-dock-slot-" + i),
                    null, null));
        }
        // A suppressed layout still draws the old holders while Home fades them out.
        items.clear();
        items.addAll(fresh);
        notifyDataSetChanged();
    }

    /** Select Android's best source for the requested density, but never expand file art at decode time. */
    private static Drawable resourceArt(Resources res, int id, int dpi, int width, int height, boolean banner) {
        if (id == 0) return null;
        try {
            TypedValue value = new TypedValue();
            res.getValueForDensity(id, dpi, value, true);
            if (value.string == null || value.string.toString().endsWith(".xml")) {
                Drawable drawable = res.getDrawableForDensity(id, dpi, null);
                return !banner || isBannerShaped(drawable.getIntrinsicWidth(), drawable.getIntrinsicHeight())
                        ? drawable : null;
            }
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            options.inScaled = false;
            try (InputStream source = res.openRawResource(id)) {
                BitmapFactory.decodeStream(source, null, options);
            }
            int sw = options.outWidth, sh = options.outHeight;
            if (sw <= 0 || sh <= 0 || banner && !isBannerShaped(sw, sh)) return null;
            options.inSampleSize = artSample(sw, sh, width, height, banner);
            options.inJustDecodeBounds = false;
            Bitmap bitmap;
            try (InputStream source = res.openRawResource(id)) {
                bitmap = BitmapFactory.decodeStream(source, null, options);
            }
            if (bitmap == null) return null;
            bitmap.setDensity(Bitmap.DENSITY_NONE);
            return new BitmapDrawable(res, bitmap);
        } catch (IOException | Resources.NotFoundException unavailable) {
            return null;
        }
    }

    static int artSample(int sw, int sh, int width, int height, boolean crop) {
        int ratio = crop ? Math.min(sw / width, sh / height) : Math.max(sw / width, sh / height);
        return Math.max(1, Integer.highestOneBit(ratio));
    }

    /** At most one filtered crop/fit. A smaller source stays an original, not an upscaled bitmap. */
    private static Drawable sizedArt(Resources res, Drawable drawable, int width, int height, boolean crop) {
        int sw = drawable.getIntrinsicWidth(), sh = drawable.getIntrinsicHeight();
        if (sw <= 0 || sh <= 0) { sw = width; sh = height; }
        Rect bounds = fitBounds(sw, sh, width, height, crop);
        if (drawable instanceof BitmapDrawable) {
            if (bounds.width() >= sw && bounds.height() >= sh) return drawable;
            if (sw == width && sh == height) return drawable;
        }
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        bitmap.setDensity(Bitmap.DENSITY_NONE);
        drawable.setFilterBitmap(true);
        drawable.setBounds(bounds);
        drawable.draw(new Canvas(bitmap));
        return new BitmapDrawable(res, bitmap);
    }

    static Rect fitBounds(int sw, int sh, int width, int height, boolean crop) {
        float x = (float) width / sw, y = (float) height / sh;
        float scale = crop ? Math.max(x, y) : Math.min(x, y);
        int w = Math.max(1, Math.round(sw * scale)), h = Math.max(1, Math.round(sh * scale));
        int left = (width - w) / 2, top = (height - h) / 2;
        return new Rect(left, top, left + w, top + h);
    }

    private static Context artDensity(Context context, int dpi) {
        if (context.getResources().getDisplayMetrics().densityDpi == dpi) return context;
        Configuration override = new Configuration();
        override.densityDpi = dpi;
        return context.createConfigurationContext(override);
    }

    private static Resources appResources(Context context, ResolveInfo app, int dpi) {
        try {
            return artDensity(context.createPackageContext(app.activityInfo.packageName, 0), dpi).getResources();
        } catch (PackageManager.NameNotFoundException unavailable) {
            return null;
        }
    }

    private static Drawable icon(Context context, ResolveInfo app, Resources resources, int dpi, int side) {
        if (resources != null) {
            Drawable icon = resourceArt(resources, app.activityInfo.getIconResource(), dpi, side, side, false);
            if (icon == null) icon = resourceArt(resources, app.activityInfo.applicationInfo.icon, dpi, side, side, false);
            if (icon != null) return icon;
        }
        return context.getDrawable(R.drawable.ic_apps);
    }

    private static final int ART_PLATE = 0xFF303034;

    private static void drawMark(Canvas canvas, Drawable mark, int width, int height) {
        Rect bounds = fitBounds(Math.max(1, mark.getIntrinsicWidth()), Math.max(1, mark.getIntrinsicHeight()),
                width, height, false);
        bounds.offset((canvas.getWidth() - width) / 2, (canvas.getHeight() - height) / 2);
        mark.setFilterBitmap(true);
        mark.setBounds(bounds);
        mark.draw(canvas);
    }

    private static int sourceDensity(int dpi) {
        return Math.max(dpi, android.util.DisplayMetrics.DENSITY_XXXHIGH);
    }

    static Bitmap libraryIcon(Context context, ResolveInfo app, int side) {
        Bitmap bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888);
        bitmap.setDensity(Bitmap.DENSITY_NONE);
        Canvas canvas = new Canvas(bitmap);
        int mark = LibraryArt.markForPackage(app.activityInfo.packageName);
        if (mark != 0) {
            LibraryArt.draw(context.getResources(), canvas, mark);
            return bitmap;
        }
        int dpi = sourceDensity(context.getResources().getDisplayMetrics().densityDpi);
        int markSide = side - 2 * Math.round(side / 8f);
        Drawable icon = icon(context, app, appResources(context, app, dpi), dpi, markSide);
        canvas.drawColor(ART_PLATE);
        if (icon instanceof AdaptiveIconDrawable) {
            int inset = (side - markSide) / 2;
            canvas.translate(inset, inset);
            canvas.clipRect(0, 0, markSide, markSide);
            drawLibraryAdaptive(canvas, (AdaptiveIconDrawable) icon, markSide);
        } else {
            drawMark(canvas, icon, markSide, markSide);
        }
        return bitmap;
    }

    static void drawLibraryAdaptive(Canvas canvas, AdaptiveIconDrawable icon, int side) {
        // Both layers share the adaptive viewport; the ImageView supplies the only outer mask.
        int extra = (int) (side * AdaptiveIconDrawable.getExtraInsetFraction());
        for (int i = 0; i < 2; i++) {
            Drawable layer = i == 0 ? icon.getBackground() : icon.getForeground();
            if (layer != null) {
                layer.setBounds(-extra, -extra, side + extra, side + extra);
                layer.draw(canvas);
            }
        }
    }

    private static final class Art {
        final Drawable drawable;
        final boolean banner, iconPlate;

        Art(Drawable drawable, boolean banner, boolean iconPlate) {
            this.drawable = drawable;
            this.banner = banner;
            this.iconPlate = iconPlate;
        }
    }

    private static Art loadArt(Context context, Entry entry, String bundled, boolean iconOnly,
                               int width, int height, int iconSide, int dpi) {
        Resources host = artDensity(context, dpi).getResources();
        Drawable source = bundled == null || !bundled.startsWith("banner_") ? null
                : resourceArt(host, host.getIdentifier(bundled, "drawable", context.getPackageName()), dpi, width, height, true);
        ResolveInfo app = entry.info;
        if (source != null) return new Art(sizedArt(host, source, width, height, true), true, false);
        int mark = LibraryArt.markForPackage(entry.pkg);
        if (mark != 0) {
            Bitmap plate = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            plate.setDensity(Bitmap.DENSITY_NONE);
            LibraryArt.draw(host, new Canvas(plate), mark);
            return new Art(new BitmapDrawable(host, plate), true, false);
        }
        // Keep the installed app's glyph, not its full-bleed vendor banner, on the neutral tile.
        dpi = sourceDensity(dpi);
        Drawable glyph = sizedArt(host, icon(context, app, appResources(context, app, dpi), dpi, iconSide),
                iconSide, iconSide, false);
        return new Art(glyph, false, iconOnly);
    }

    /**
     * Some apps declare a small square image as their banner (Rockchip's Media Center ships a 64 px one). Cropped
     * over a 16:9 tile it is a blur. A drawable with no intrinsic size (a colour, a shape) still fills the tile.
     */
    static boolean isBannerShaped(int width, int height) {
        return width <= 0 || height <= 0 || width >= height * 1.4f;
    }

    void setArtReadyListener(Runnable listener) {
        artReadyListener = listener;
    }

    boolean isArtReady(RecyclerView grid) {
        for (int i = 0; i < grid.getChildCount(); i++) {
            View view = grid.getChildAt(i);
            if (view.getBottom() <= 0 || view.getTop() >= grid.getHeight()) continue;
            Holder holder = (Holder) grid.getChildViewHolder(view);
            int position = holder.getBindingAdapterPosition();
            if (position == RecyclerView.NO_POSITION || position >= items.size() || holder.entry != items.get(position)
                    || holder.width != tileWidth) return false;
            if (holder.entry.kind != Entry.EMPTY && !holder.artReady) return false;
        }
        return true;
    }

    /** Lets go of every tile and its artwork (Home is in the background and memory is short). */
    void clear() {
        clearArt();
        items.clear();
        notifyDataSetChanged();
    }

    void clearArt() {
        for (Holder holder : bound) holder.clearArt();
    }

    @Override public void onAttachedToRecyclerView(@NonNull RecyclerView recyclerView) {
        grid = recyclerView;
        tileWidth = measuredTileWidth(grid);
        grid.addOnLayoutChangeListener(resizeTiles);
    }

    @Override public void onDetachedFromRecyclerView(@NonNull RecyclerView recyclerView) {
        recyclerView.removeOnLayoutChangeListener(resizeTiles);
        clearArt();
        grid = null;
    }

    private int measuredTileWidth(View view) {
        int width = view.getWidth() > 0 ? view.getWidth() : view.getMeasuredWidth();
        int inner = width - view.getPaddingLeft() - view.getPaddingRight();
        return tileWidthPx(inner, dockSize, view.getResources().getDisplayMetrics().density);
    }

    @NonNull @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_app, parent, false);
        Holder holder = new Holder(v, listener, restNameAlpha);
        sizeTile(holder, measuredTileWidth(parent));
        return holder;
    }

    private void sizeTile(Holder holder, int w) {
        if (holder.width == w) return;
        holder.clearArt();
        float density = holder.card.getResources().getDisplayMetrics().density;
        int h = tileHeightPx(w);
        holder.width = w;
        holder.height = h;
        ViewGroup.LayoutParams cardLp = holder.card.getLayoutParams();
        cardLp.width = w;
        cardLp.height = h;
        holder.card.setLayoutParams(cardLp);
        ViewGroup.MarginLayoutParams nameLp = (ViewGroup.MarginLayoutParams) holder.name.getLayoutParams();
        nameLp.width = w;
        nameLp.topMargin = h + Math.round(7 * density);
        holder.name.setLayoutParams(nameLp);
        FrameLayout.LayoutParams iconLp = (FrameLayout.LayoutParams) holder.icon.getLayoutParams();
        float scale = h / DESIGN_H_DP;
        holder.iconSide = Math.max(1, Math.round(48f * scale));
        iconLp.width = iconLp.height = holder.iconSide;
        iconLp.bottomMargin = Math.round(14f * scale);
        holder.icon.setLayoutParams(iconLp);
        holder.label.setPadding(holder.label.getPaddingLeft(), holder.label.getPaddingTop(),
                holder.label.getPaddingRight(), Math.round(8f * scale));
    }

    @Override public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
        Holder h = (Holder) holder;
        bound.add(h);
        if (grid != null) sizeTile(h, measuredTileWidth(grid));
        h.cancelMotion();
        Entry e = items.get(position);
        if (h.entry != e) {
            h.clearArt();
            h.entry = e;
        }
        boolean empty = e.kind == Entry.EMPTY;
        h.card.setVisibility(empty ? View.INVISIBLE : View.VISIBLE);
        h.card.setFocusable(!empty);
        boolean showName = e.kind == Entry.CARD || !empty && position < dockSize && restNameAlpha != 0f;
        h.name.setVisibility(showName ? View.VISIBLE : View.INVISIBLE);
        if (empty) {
            h.card.setOnClickListener(null);
            h.card.setOnLongClickListener(null);
            return;
        }
        h.name.setText(showName ? e.name : null);
        h.label.setText(e.label);
        h.card.setContentDescription(e.label);
        boolean focused = h.card.isFocused();
        h.showFocus(focused, false);
        requestArt(h);
        h.card.setOnClickListener(v -> launch(e));
        h.card.setOnLongClickListener(v -> {
            // MainActivity owns physical OK holds; the native long click is only for touch.
            int pos = h.getBindingAdapterPosition();
            if (!v.isInTouchMode() || pos == RecyclerView.NO_POSITION) return false;
            listener.onTileLongPress(pos, v);
            return true;
        });
    }

    @Override public void onViewAttachedToWindow(@NonNull RecyclerView.ViewHolder holder) {
        Holder h = (Holder) holder;
        if (grid != null) sizeTile(h, measuredTileWidth(grid));
        requestArt(h);
    }

    @Override public void onViewDetachedFromWindow(@NonNull RecyclerView.ViewHolder holder) {
        ((Holder) holder).cancelLoad();
    }

    @Override public void onViewRecycled(@NonNull RecyclerView.ViewHolder holder) {
        Holder h = (Holder) holder;
        h.clearArt();
        h.entry = null;
        bound.remove(h);
    }

    private void requestArt(Holder holder) {
        Entry e = holder.entry;
        if (e == null || e.kind == Entry.EMPTY || holder.artReady || holder.job != null) return;
        int generation = holder.generation;
        int width = focusPixels(holder.width), height = focusPixels(holder.height);
        boolean iconOnly = iconTiles.contains(e.pkg);
        int iconSide = focusPixels(iconOnly ? iconPlateSide(holder.height) : holder.iconSide);
        int dpi = Math.max(320, holder.card.getResources().getDisplayMetrics().densityDpi);
        Context context = ctx.getApplicationContext();
        String banner = appBanners.get(e.pkg);
        WeakReference<Holder> target = new WeakReference<>(holder);
        WeakReference<AppAdapter> adapter = new WeakReference<>(this);
        Handler main = artworkMain;
        holder.job = queueArt(() -> {
            Art art;
            try {
                art = loadArt(context, e, banner, iconOnly, width, height, iconSide, dpi);
            } catch (Resources.NotFoundException | IllegalArgumentException | SecurityException unavailable) {
                art = new Art(context.getDrawable(R.drawable.ic_apps), false, false);
            }
            Art result = art;
            main.post(() -> {
                Holder current = target.get();
                AppAdapter owner = adapter.get();
                if (current == null || owner == null || current.entry != e || current.generation != generation
                        || width != focusPixels(current.width) || height != focusPixels(current.height)) return;
                current.job = null;
                current.showArt(result);
                if (owner.artReadyListener != null) owner.artReadyListener.run();
            });
        });
    }

    private static int iconPlateSide(int height) {
        return Math.max(1, Math.round(height * 104f / 180));
    }

    /** Opens the tile's activity by explicit component, with no extras: a card can name nothing else. */
    private void launch(Entry e) {
        Intent i = new Intent(Intent.ACTION_MAIN)
                .setComponent(e.component)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        // TV apps launch with the same leanback intent as from the stock launcher or the remote, so an app
        // already running resumes instead of restarting; only phone apps added from the library use plain MAIN.
        if (leanbackPackages.contains(e.pkg)) i.addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
        String action = launchActions.get(e.pkg);
        if (action == null && AMAZON_STORE.equals(e.pkg)) action = AMAZON_STORE_ACTION;
        String inputId = LaunchActions.inputId(action);
        if (inputId != null) {
            listener.onOpenInput(inputId);
            return;
        }
        if (action != null) {
            // NEW_TASK only: with RESET_TASK_IF_NEEDED, Android just brings a running task of the app to the front
            // ("Activity not started"), so the screen never opens while the app is up, e.g. MagentaTV's boot-time task.
            Intent byAction = LaunchActions.intent(e.pkg, action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (ctx.getPackageManager().resolveActivity(byAction, 0) != null) i = byAction;
        }
        listener.onTileLaunch(i, e.label);
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    int appCount() { return items.size(); }

    int homeAppCount() { return items.size() - emptySlots; }

    int homePosition(String pkg) {
        for (int i = 0; i < items.size(); i++) {
            Entry entry = items.get(i);
            if (entry.kind != Entry.EMPTY && entry.pkg.equals(pkg)) return i;
        }
        return -1;
    }

    @Override
    public long getItemId(int position) {
        return items.get(position).component.flattenToShortString().hashCode();
    }

    /** Uses this saved order and dock size from the next reload() (Order.ranks, Order.docked). */
    void setSavedOrder(Map<String, Integer> ranks, int docked) {
        savedRanks = ranks;
        savedDocked = docked;
    }

    /**
     * A tile in the dock: one of the first savedDocked tiles of the saved order when one was recorded, so an app
     * the owner moved into the dock stays there (#499); else a dock_apps entry.
     */
    private boolean isDocked(Entry e) {
        if (savedDocked < 0) return favourites.contains(e.pkg);
        Integer rank = savedRanks.get(e.component.flattenToShortString());
        return rank != null && rank < savedDocked;
    }

    /** Reorder mode on or off; takes effect at the next reload() (empty dock slots are left out while on). */
    void setReordering(boolean on) {
        reordering = on;
    }

    boolean hasEmptySlots() {
        return emptySlots > 0;
    }

    int movableCount() {
        return items.size();
    }

    /** Keys of the movable tiles in their current order, for Order (empty dock slots are not tiles). */
    List<String> movableKeys() {
        List<String> keys = new ArrayList<>();
        for (int i = 0; i < movableCount(); i++) {
            Entry e = items.get(i);
            if (e.kind != Entry.EMPTY) keys.add(e.component.flattenToShortString());
        }
        return keys;
    }

    /** Moves one tile; the others shift by one. Stable ids keep the moved tile's view (and its focus). */
    void move(int from, int to) {
        if (from == to || from < 0 || to < 0 || from >= movableCount() || to >= movableCount()) return;
        items.add(to, items.remove(from));
        notifyItemMoved(from, to);
        // The dock row hides names by position: rebind the tiles whose side of the dock edge changed.
        if (from < dockSize || to < dockSize) {
            int lo = Math.min(from, to), hi = Math.max(from, to);
            notifyItemRangeChanged(lo, hi - lo + 1);
        }
    }

    /** Stable key for the app at a position (its component), or null. */
    String keyAt(int position) {
        return position >= 0 && position < items.size() ? items.get(position).component.flattenToShortString() : null;
    }

    /** Position of the app with this key, or -1 when it is gone. */
    int positionOf(String key) {
        if (key == null) return -1;
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).component.flattenToShortString().equals(key)) return i;
        }
        return -1;
    }

    /** Dock slots that hold an app: the whole dock unless some slots are empty. */
    int dockFilled() {
        return emptySlots > 0 ? docked : dockSize;
    }

    /** A position focus can land on: an empty dock slot gives the last dock app. */
    int focusablePosition(int position) {
        return DockSlots.focusable(position, docked, emptySlots);
    }

    String packageAt(int position) {
        return position >= 0 && position < items.size() ? items.get(position).pkg : null;
    }

    float focusScale() {
        return FOCUS_SCALE;
    }

    /** At most 8dp; smaller tiles keep the same corner proportions. */
    static float cornerRadius(int tileWidthPx, float density) {
        return 8f * density * Math.min(1f, tileWidthPx / (DESIGN_W_DP * density));
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final View card;
        /** item_app.xml's tile_bg: the dark card behind an icon tile, or behind a banner that has transparent parts. */
        final Drawable cardBackground;
        final ImageView banner;
        final ImageView icon;
        final TextView label;
        final TextView name;
        final float restNameAlpha, density;
        Entry entry;
        FutureTask<Void> job;
        int generation, width, height, iconSide;
        boolean artReady;

        void cancelLoad() {
            AppAdapter.cancelArt(job);
            job = null;
            generation++;
        }

        void clearArt() {
            cancelLoad();
            artReady = false;
            banner.setImageDrawable(null);
            icon.setImageDrawable(null);
            banner.setVisibility(View.INVISIBLE);
            icon.setVisibility(View.INVISIBLE);
            label.setVisibility(View.INVISIBLE);
            card.setBackground(cardBackground);
        }

        void showArt(Art art) {
            card.setBackground(art.iconPlate ? new android.graphics.drawable.ColorDrawable(0xFF15202B) : cardBackground);
            banner.setImageDrawable(art.banner ? art.drawable : null);
            banner.setVisibility(art.banner ? View.VISIBLE : View.INVISIBLE);
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) icon.getLayoutParams();
            int side = art.iconPlate ? iconPlateSide(height) : iconSide;
            int margin = art.iconPlate ? 0 : Math.round(height * 14f / DESIGN_H_DP);
            if (lp.width != side || lp.bottomMargin != margin) {
                lp.width = lp.height = side;
                lp.bottomMargin = margin;
                icon.setLayoutParams(lp);
            }
            icon.setImageDrawable(art.banner ? null : art.drawable);
            icon.setVisibility(art.banner ? View.INVISIBLE : View.VISIBLE);
            label.setVisibility(art.banner || art.iconPlate ? View.INVISIBLE : View.VISIBLE);
            artReady = true;
        }

        void cancelMotion() {
            card.animate().cancel();
            name.animate().cancel();
        }

        void showFocus(boolean focused, boolean animate) {
            float scale = focused ? FOCUS_SCALE : 1f;
            float alpha = focused ? 1f : restNameAlpha;
            float y = (focused ? 4f : -6f) * density;
            if (animate) {
                card.animate().scaleX(scale).scaleY(scale).setInterpolator(Motion.LINEAR)
                        .setDuration(Motion.FOCUS_MS).start();
                if (name.getVisibility() == View.VISIBLE) {
                    name.animate().alpha(alpha).translationY(y).setInterpolator(Motion.LINEAR)
                            .setDuration(Motion.FOCUS_MS).start();
                }
            } else {
                card.setScaleX(scale);
                card.setScaleY(scale);
                name.setAlpha(alpha);
                name.setTranslationY(y);
            }
        }

        Holder(View v, TileListener listener, float restNameAlpha) {
            super(v);
            card = v.findViewById(R.id.card);
            cardBackground = card.getBackground();
            banner = v.findViewById(R.id.banner);
            icon = v.findViewById(R.id.icon);
            label = v.findViewById(R.id.label);
            name = v.findViewById(R.id.name);
            this.restNameAlpha = restNameAlpha;
            density = v.getResources().getDisplayMetrics().density;
            card.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), cornerRadius(view.getWidth(), density));
                }
            });
            card.setClipToOutline(true);

            card.setOnKeyListener((view, keyCode, event) -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (keyCode != KeyEvent.KEYCODE_DPAD_UP && keyCode != KeyEvent.KEYCODE_DPAD_DOWN
                        && keyCode != KeyEvent.KEYCODE_DPAD_LEFT && keyCode != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
                int pos = getBindingAdapterPosition();
                return listener != null && pos != RecyclerView.NO_POSITION && listener.onTileVerticalKey(pos, keyCode);
            });

            card.setOnFocusChangeListener((view, focused) -> {
                cancelMotion();
                showFocus(focused, Motion.enabled(true) && (listener == null || listener.tilesReady()));
                int pos = getBindingAdapterPosition();
                if (focused && listener != null && pos != RecyclerView.NO_POSITION) {
                    listener.onTileFocused(pos, view);
                }
            });
        }
    }
}
