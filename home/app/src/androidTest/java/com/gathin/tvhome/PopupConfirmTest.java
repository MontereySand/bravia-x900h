package com.gathin.tvhome;

import android.animation.ValueAnimator;
import android.app.Instrumentation;
import android.app.ActivityOptions;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.PixelCopy;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.PopupWindow;
import android.widget.TextView;

import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry;
import androidx.test.runner.lifecycle.Stage;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.rules.TestName;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.FutureTask;

import static android.view.KeyEvent.*;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class PopupConfirmTest {
    @Rule public final TestName testName = new TestName();
    private static final String REMOTE = "dev.tvworkbench.remote";
    private static final List<String> GRID_FIXTURES = List.of("fixture.demo.aurora",
            "fixture.demo.cloud", "fixture.demo.daylight", "fixture.demo.evening",
            "fixture.demo.field", "fixture.demo.moon", "fixture.demo.orbit", "fixture.demo.trail");
    private static final int CHART_SIZE = 256;
    private static final int MARK_LAYOUT = 0xFFFCB600;
    private static final int MARK_FIXED = 0xFF1DDC82;
    private static final int MARK_RECOVERED = 0xFFFB64D0;
    private static final int MARK_UHD = 0xFF4FA4FF;
    private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
    private MainActivity home;
    private RecyclerView grid;
    private AppAdapter adapter;
    private File order;
    private SharedPreferences choices;
    private Object savedColumns;
    private boolean gridFixture;

    private <T> T ui(Callable<T> action) throws Exception {
        FutureTask<T> task = new FutureTask<>(action);
        instrumentation.runOnMainSync(task);
        return task.get();
    }

    private void await(String state, Callable<Boolean> condition) throws Exception {
        long end = SystemClock.uptimeMillis() + 5000;
        do {
            instrumentation.waitForIdleSync();
            if (ui(condition)) return;
        } while (SystemClock.uptimeMillis() < end);
        fail("Timed out waiting for " + state);
    }

    private Object field(String name) throws ReflectiveOperationException {
        Field f = MainActivity.class.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(home);
    }

    @Before public void openHome() throws Exception {
        assertEquals("Tests must never edit a production Home profile", "dev.tvworkbench.home.preview",
                instrumentation.getTargetContext().getPackageName());
        Context context = instrumentation.getTargetContext();
        File file = Order.file(context);
        assertFalse("Requires a fresh test profile", file.exists());
        order = file;
        choices = instrumentation.getTargetContext().getSharedPreferences(Config.SETTINGS_NAME, Context.MODE_PRIVATE);
        savedColumns = choices.getAll().get(Config.COLUMNS_KEY);
        assertTrue("Requires a fresh test profile", savedColumns == null || savedColumns instanceof Integer);
        assertTrue(choices.edit().putInt(Config.COLUMNS_KEY, 4).commit());
        instrumentation.setInTouchMode(false);
        Intent intent = new Intent(instrumentation.getTargetContext(), MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        ActivityOptions options = ActivityOptions.makeBasic();
        if ("homeUhdWindow".equals(testName.getMethodName())
                || InstrumentationRegistry.getArguments().getString("artDisplay") != null) {
            String display = InstrumentationRegistry.getArguments().getString("artDisplay");
            assertNotNull("Supply the isolated UHD display with -e artDisplay", display);
            int id = Integer.parseInt(display);
            assertTrue("Expected a nondefault test display", id > 0);
            options.setLaunchDisplayId(id);
        }
        home = (MainActivity) instrumentation.startActivitySync(intent, options.toBundle());
        await("Home", () -> home.hasWindowFocus() && home.tilesReady());
        ui(() -> {
            grid = home.findViewById(R.id.grid);
            adapter = (AppAdapter) grid.getAdapter();
            seedTiles();
            return null;
        });
        await("test tiles", () -> !grid.hasPendingAdapterUpdates() && card(0) != null
                && card(0).requestFocus());
    }

    private void seedTiles() throws Exception {
        seedTiles(null);
    }

    /** Seed tile identities directly; fake packages must not pass the catalogue's PackageManager filter. */
    @SuppressWarnings("unchecked")
    private void seedTiles(String firstPackage) throws Exception {
        Field items = AppAdapter.class.getDeclaredField("items");
        items.setAccessible(true);
        List<AppAdapter.Entry> entries = (List<AppAdapter.Entry>) items.get(adapter);
        adapter.clearArt();
        entries.clear();
        for (int i = 0; i < 6; i++) {
            ResolveInfo app = new ResolveInfo();
            app.activityInfo = new ActivityInfo();
            app.activityInfo.applicationInfo = home.getApplicationInfo();
            String pkg = i == 0 && firstPackage != null ? firstPackage : "fixture.demo" + i;
            app.activityInfo.packageName = pkg;
            app.activityInfo.name = pkg + ".Main";
            entries.add(new AppAdapter.Entry(AppAdapter.Entry.APP, "Demo " + i,
                    new ComponentName(pkg, app.activityInfo.name), app, null));
        }
        for (String name : new String[]{"docked", "emptySlots"}) {
            Field count = AppAdapter.class.getDeclaredField(name);
            count.setAccessible(true);
            count.setInt(adapter, name.equals("docked") ? columns() : 0);
        }
        adapter.notifyDataSetChanged();
    }

    private int columns() {
        return ((GridLayoutManager) grid.getLayoutManager()).getSpanCount();
    }

    @After public void closeHome() throws Exception {
        if (home != null) {
            instrumentation.runOnMainSync(home::finish);
            instrumentation.waitForIdleSync();
        }
        if (order != null) Files.deleteIfExists(order.toPath());
        if (gridFixture) {
            File files = instrumentation.getTargetContext().getFilesDir();
            Files.deleteIfExists(new File(files, "library_apps.txt").toPath());
            Files.deleteIfExists(new File(files, "library_home_removed.txt").toPath());
        }
        if (choices != null) {
            SharedPreferences.Editor restore = choices.edit();
            if (savedColumns instanceof Integer) restore.putInt(Config.COLUMNS_KEY, (int) savedColumns);
            else if (savedColumns == null) restore.remove(Config.COLUMNS_KEY);
            assertTrue(restore.commit());
        }
    }

    private View card(int position) {
        RecyclerView.ViewHolder holder = grid.findViewHolderForAdapterPosition(position);
        return holder == null ? null : holder.itemView.findViewById(R.id.card);
    }

    private View row(int title) throws Exception {
        PopupWindow popup = (PopupWindow) field("openPopup");
        assertTrue(popup.isShowing());
        ViewGroup rows = popup.getContentView().findViewById(R.id.rows);
        for (int i = 0; i < rows.getChildCount(); i++) {
            View row = rows.getChildAt(i);
            TextView label = row.findViewById(R.id.title);
            if (home.getString(title).contentEquals(label.getText())) return row;
        }
        throw new AssertionError("Missing menu action " + home.getString(title));
    }

    private View openHeld(int position, int title) throws Exception {
        ui(() -> {
            if (card(position) == null) grid.scrollToPosition(position);
            return null;
        });
        await("app is laid out", () -> card(position) != null && card(position).requestFocus());
        KeyEvent opener = ui(() -> {
            KeyEvent down = key(SystemClock.uptimeMillis(), ACTION_DOWN, KEYCODE_DPAD_CENTER, 1);
            assertTrue(home.dispatchKeyEvent(down));
            return down;
        });
        await("held control menu", () -> {
            PopupWindow popup = (PopupWindow) field("openPopup");
            return popup != null && popup.isShowing() && popup.getContentView().hasWindowFocus()
                    && popup.getContentView().getAlpha() == 1f;
        });
        return ui(() -> {
            View choice = row(title);
            assertTrue(choice.requestFocus());
            send(choice, opener, changeTimeRepeat(opener, SystemClock.uptimeMillis(), 1),
                    changeAction(opener, ACTION_UP));
            assertSame(choice, row(title));
            assertNull(field("appLibrary"));
            return choice;
        });
    }

    private static KeyEvent key(long time, int action, int code, int device) {
        return new KeyEvent(time, SystemClock.uptimeMillis(), action, code, 0, 0, device,
                0, 0, InputDevice.SOURCE_DPAD);
    }

    private static void send(View target, KeyEvent... events) {
        for (KeyEvent event : events) assertTrue(target.dispatchKeyEvent(event));
    }

    private void press(int code, boolean cancel) {
        KeyEvent down = key(SystemClock.uptimeMillis(), ACTION_DOWN, code, 1);
        assertTrue(home.dispatchKeyEvent(down));
        assertTrue(home.dispatchKeyEvent(changeFlags(changeAction(down, ACTION_UP),
                cancel ? FLAG_CANCELED : 0)));
    }

    private void chooseAppAction(int position, int title) throws Exception {
        View choice = openHeld(position, title);
        ui(() -> {
            KeyEvent down = key(SystemClock.uptimeMillis(), ACTION_DOWN, KEYCODE_DPAD_CENTER, 1);
            send(choice, down, changeAction(down, ACTION_UP));
            assertNull(field("openPopup"));
            assertEquals(true, field("reordering"));
            return null;
        });
        await("grid focus", () -> home.hasWindowFocus() && grid.hasFocus() && !grid.hasPendingAdapterUpdates());
    }

    @Test public void dockReversesFromCurrentFrameAndClearsOnExit() throws Exception {
        int forward = KEYCODE_DPAD_RIGHT;
        instrumentation.sendKeyDownUpSync(forward);
        await("next dock card", () -> card(1).isFocused()
                && home.findViewById(R.id.glass).getTranslationX() == (float) field("glassTargetX"));
        ui(() -> {
            View glass = home.findViewById(R.id.glass);
            float origin = glass.getTranslationX();
            Object tracking = field("glassMotion");
            Field animator = tracking.getClass().getDeclaredField("animator");
            animator.setAccessible(true);
            ValueAnimator motion = (ValueAnimator) animator.get(tracking);
            assertTrue(card(2).requestFocus());
            assertTrue(card(2).isFocused());
            float target = (float) field("glassTargetX");
            assertNotEquals(origin, target, 1f);
            if (Motion.enabled(true)) {
                motion.setCurrentFraction(.5f);
                float halfway = (origin + target) / 2f;
                assertEquals(halfway, glass.getTranslationX(), .01f);
                assertTrue(card(1).requestFocus());
                assertEquals(halfway, glass.getTranslationX(), .01f);
                motion.setCurrentFraction(.5f);
                assertEquals((origin + halfway) / 2f, glass.getTranslationX(), .01f);
            } else {
                assertEquals(target, glass.getTranslationX(), .01f);
                assertTrue(card(1).requestFocus());
                assertEquals(origin, glass.getTranslationX(), .01f);
            }
            assertTrue(home.findViewById(R.id.topButtons).requestFocus(View.FOCUS_DOWN));
            assertTrue(motion == null || !motion.isStarted());
            assertEquals(0f, glass.getAlpha(), 0f);
            return null;
        });
        await("settled dock without outline", () -> home.findViewById(R.id.topButtons).hasFocus()
                && card(1).getScaleX() == 1f && card(2).getScaleX() == 1f
                && home.findViewById(R.id.glass).getAlpha() == 0f);
    }

    @Test public void lastReorderDirectionWinsBeforeLayout() throws Exception {
        chooseAppAction(0, R.string.tile_move);
        ui(() -> {
            int forward = KEYCODE_DPAD_RIGHT;
            List<String> orderBefore = adapter.movableKeys();
            press(forward, false);
            assertEquals(orderBefore.get(0), adapter.keyAt(1));
            press(forward == KEYCODE_DPAD_LEFT ? KEYCODE_DPAD_RIGHT : KEYCODE_DPAD_LEFT, false);
            assertEquals(orderBefore, adapter.movableKeys());
            return null;
        });
        await("reversed reorder", () -> !grid.hasPendingAdapterUpdates() && !grid.isAnimating()
                && card(0).isFocused() && (float) field("glassTargetX")
                == home.findViewById(R.id.glass).getTranslationX());
        ui(() -> {
            press(KEYCODE_BACK, false);
            assertFalse(order.exists());
            return null;
        });
    }

    @Test public void onlyAnUninterruptedMatchingPressChoosesReorder() throws Exception {
        View choice = openHeld(0, R.string.tile_move);
        long time = SystemClock.uptimeMillis();
        KeyEvent down = key(time, ACTION_DOWN, KEYCODE_DPAD_CENTER, 1);
        KeyEvent up = changeAction(down, ACTION_UP);
        PopupWindow overlay = ui(() -> {
            send(choice, up, down, changeFlags(up, FLAG_CANCELED), up);
            send(choice, changeTimeRepeat(down, time, 1), up);
            send(choice, changeFlags(down, FLAG_CANCELED), up);
            send(choice, down, changeAction(down, ACTION_MULTIPLE), up);
            send(choice, down, key(time, ACTION_UP, KEYCODE_ENTER, 1), up);
            send(choice, down, key(time, ACTION_UP, KEYCODE_DPAD_CENTER, 2), up);
            send(choice, down, key(time - 1, ACTION_UP, KEYCODE_DPAD_CENTER, 1), up);
            send(choice, down);
            assertTrue(row(R.string.library_remove_shortcut).requestFocus());
            assertTrue(choice.requestFocus());
            send(choice, up);
            assertSame(choice, row(R.string.tile_move));
            assertEquals(false, field("reordering"));

            send(choice, down);
            View cover = new View(home);
            cover.setFocusable(true);
            PopupWindow other = new PopupWindow(cover, 80, 80, true);
            other.showAtLocation(grid, Gravity.CENTER, 0, 0);
            return other;
        });
        try {
            await("another window taking focus", () -> overlay.getContentView().hasWindowFocus()
                    && !choice.hasWindowFocus() && choice.isFocused());
        } finally {
            instrumentation.runOnMainSync(overlay::dismiss);
        }
        await("return to same row", () -> choice.hasWindowFocus() && choice.isFocused());
        ui(() -> {
            send(choice, up);
            assertSame(choice, row(R.string.tile_move));
            assertEquals(false, field("reordering"));
            return null;
        });
        Bitmap screenshot = instrumentation.getUiAutomation().takeScreenshot();
        assertNotNull(screenshot);
        try (FileOutputStream out = new FileOutputStream(
                new File(instrumentation.getTargetContext().getCacheDir(), "launcher-popup.png"))) {
            assertTrue(screenshot.compress(Bitmap.CompressFormat.PNG, 100, out));
        } finally {
            screenshot.recycle();
        }
        ui(() -> {
            KeyEvent enter = key(SystemClock.uptimeMillis(), ACTION_DOWN, KEYCODE_NUMPAD_ENTER, 1);
            send(choice, enter, changeTimeRepeat(enter, SystemClock.uptimeMillis(), 1),
                    changeAction(enter, ACTION_UP));
            assertNull(field("openPopup"));
            assertEquals(true, field("reordering"));
            return null;
        });
    }

    @Test public void cancelledKeysDoNotPickUpOrSaveAndBothValidDropsPersist() throws Exception {
        for (int finish : new int[]{KEYCODE_DPAD_CENTER, KEYCODE_BACK}) {
            chooseAppAction(0, R.string.tile_move);
            ui(() -> {
                List<String> before = adapter.movableKeys();
                Order saved = Order.load(order);
                press(KEYCODE_BACK, true);
                assertEquals(true, field("reordering"));
                press(KEYCODE_DPAD_CENTER, true);
                assertTrue(home.dispatchKeyEvent(key(SystemClock.uptimeMillis(), ACTION_MULTIPLE,
                        KEYCODE_DPAD_CENTER, 1)));
                assertEquals(before.get(0), field("movingKey"));
                assertEquals(before, adapter.movableKeys());
                press(KEYCODE_DPAD_RIGHT, false);
                Collections.swap(before, 0, 1);
                press(KEYCODE_DPAD_CENTER, true);
                press(KEYCODE_BACK, true);
                assertEquals(before.get(1), field("movingKey"));
                assertEquals(before, adapter.movableKeys());
                if (saved == null) assertFalse(order.exists());
                else assertEquals(saved.keys, Order.load(order).keys);
                press(finish, false);
                assertNull(field("movingKey"));
                assertEquals(false, field("reordering"));
                assertEquals(before, Order.load(order).keys);
                return null;
            });
            await("completed move", () -> !grid.hasPendingAdapterUpdates());
        }
    }

    @Test public void lowerGridRowsOfferMoveAndRemoveButNoDockAction() throws Exception {
        openHeld(ui(this::columns), R.string.tile_move);
        ui(() -> {
            PopupWindow popup = (PopupWindow) field("openPopup");
            ViewGroup rows = popup.getContentView().findViewById(R.id.rows);
            List<String> expected = new ArrayList<>(List.of(home.getString(R.string.tile_move),
                    home.getString(R.string.library_remove_shortcut)));
            if (SystemSettings.appInfo(home, adapter.packageAt(columns())) != null) {
                expected.add(home.getString(R.string.library_app_info));
            }
            List<String> shown = new ArrayList<>();
            for (int i = 0; i < rows.getChildCount(); i++) {
                TextView title = rows.getChildAt(i).findViewById(R.id.title);
                shown.add(title.getText().toString());
            }
            assertEquals(expected, shown);
            return null;
        });
    }

    private void awaitHome(MainActivity old, int columns) throws Exception {
        await("recreated Home with " + columns + " columns", () -> {
            for (android.app.Activity activity : ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)) {
                if (!(activity instanceof MainActivity) || activity == old) continue;
                home = (MainActivity) activity;
                grid = home.findViewById(R.id.grid);
                adapter = (AppAdapter) grid.getAdapter();
                return home.hasWindowFocus() && home.tilesReady() && columns() == columns;
            }
            return false;
        });
    }

    private void focusLibraryButton() throws Exception {
        assertTrue(ui(() -> home.findViewById(R.id.btnLibraryTop).requestFocus()));
    }

    private KeyEvent startGridPress(int code) throws Exception {
        return ui(() -> {
            KeyEvent down = key(SystemClock.uptimeMillis(), ACTION_DOWN, code, 1);
            assertTrue(home.dispatchKeyEvent(down));
            return down;
        });
    }

    private void holdGrid(int code, int next) throws Exception {
        View clock = ui(() -> home.findViewById(R.id.clock));
        KeyEvent down = startGridPress(code);
        ui(() -> {
            assertTrue(home.dispatchKeyEvent(changeTimeRepeat(down, SystemClock.uptimeMillis(), 1)));
            return null;
        });
        await("Grid settles without recreation", () -> home.hasWindowFocus() && home.tilesReady()
                && columns() == next && !grid.hasPendingAdapterUpdates() && grid.getAlpha() >= .999f);
        ui(() -> {
            assertSame(clock, home.findViewById(R.id.clock));
            assertEquals(1f, decor().getAlpha(), .001f);
            assertTrue(home.findViewById(R.id.btnLibraryTop).isFocused());
            assertTrue(home.dispatchKeyEvent(changeTimeRepeat(down, SystemClock.uptimeMillis(), 2)));
            assertTrue(home.dispatchKeyEvent(changeAction(down, ACTION_UP)));
            assertNull(field("appLibrary"));
            assertNull(field("openPopup"));
            return null;
        });
        assertEquals(next, choices.getInt(Config.COLUMNS_KEY, 0));
    }

    private void startWithGrid(int count, int width) throws Exception {
        Context context = instrumentation.getTargetContext();
        File files = context.getFilesDir();
        assertFalse(new File(files, "library_apps.txt").exists() || new File(files, "library_home_removed.txt").exists());
        gridFixture = true;
        List<String> keep = GRID_FIXTURES.subList(0, count);
        for (ResolveInfo entry : context.getPackageManager().queryIntentActivities(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER), 0)) {
            String pkg = entry.activityInfo.packageName;
            if (!keep.contains(pkg)) assertTrue(LibraryApps.save(context, pkg, false));
        }
        for (String pkg : keep) assertTrue("Pin fixture " + pkg, LibraryApps.save(context, pkg, true));
        assertTrue(choices.edit().putInt(Config.COLUMNS_KEY, width).commit());
        MainActivity old = home;
        ui(() -> { home.recreate(); return null; });
        awaitHome(old, width);
        assertEquals("Real fixture count at " + width + " across", count, ui(adapter::homeAppCount).intValue());
    }

    private void onlyFixtureCatalogue() throws Exception {
        ui(() -> {
            @SuppressWarnings("unchecked")
            java.util.Set<String> excluded = (java.util.Set<String>) field("libraryExcludedApps");
            PackageManager pm = home.getPackageManager();
            for (String category : new String[]{Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER}) {
                for (ResolveInfo item : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(category), 0)) {
                    String pkg = item.activityInfo.packageName;
                    if (!GRID_FIXTURES.contains(pkg)) excluded.add(pkg);
                }
            }
            return null;
        });
    }

    @Test public void switchingColumnsFadesOnlyTilesWithoutAnimatingTheirPositions() throws Exception {
        startWithGrid(6, 4);
        View clock = ui(() -> home.findViewById(R.id.clock));
        for (int next : new int[]{5, 4}) {
            focusLibraryButton();
            int[] frames = new int[3];
            android.view.ViewTreeObserver.OnPreDrawListener sample = () -> {
                assertEquals(1f, clock.getAlpha(), .001f);
                assertEquals(1f, home.findViewById(R.id.btnLibraryTop).getAlpha(), .001f);
                float alpha = grid.getAlpha();
                if (columns() != next) {
                    if (alpha > 0f && alpha < 1f) frames[0]++;
                } else if (!grid.hasPendingAdapterUpdates()) {
                    if (alpha == 0f) frames[1]++;
                    if (alpha > 0f && alpha < 1f) frames[2]++;
                    for (int i = 0; i < grid.getChildCount(); i++) {
                        View tile = grid.getChildAt(i);
                        assertEquals("No horizontal tile travel", 0f, tile.getTranslationX(), .001f);
                        assertEquals("No vertical tile travel", 0f, tile.getTranslationY(), .001f);
                    }
                }
                return true;
            };
            ui(() -> { grid.getViewTreeObserver().addOnPreDrawListener(sample); return null; });
            try {
                holdGrid(KEYCODE_DPAD_CENTER, next);
            } finally {
                ui(() -> { grid.getViewTreeObserver().removeOnPreDrawListener(sample); return null; });
            }
            assertTrue("Old tiles fade out", frames[0] > 0);
            assertTrue("Layout changes while tiles are invisible", frames[1] > 0);
            assertTrue("New tiles fade into place", frames[2] > 0);
        }
    }

    @Test public void homeRemovalFadesOnceAndNeverDrawsUnreadyOrTravelingTiles() throws Exception {
        verifyRemovalFade(4);
    }

    @Test public void sameWidthHomeRemovalUsesTheSameFade() throws Exception {
        verifyRemovalFade(5);
    }

    private void verifyRemovalFade(int width) throws Exception {
        startWithGrid(6, width);
        int slot = 2;
        String removed = ui(() -> adapter.packageAt(slot));
        View action = openHeld(slot, R.string.library_remove_shortcut);
        await("Old grid art is attached", () -> adapter.isArtReady(grid));
        int[] frames = new int[3];
        View glass = home.findViewById(R.id.glass);
        View clock = home.findViewById(R.id.clock);
        var oldPositions = new java.util.IdentityHashMap<View, Rect>();
        android.view.ViewTreeObserver.OnPreDrawListener sample = () -> {
            float alpha = grid.getAlpha();
            if (alpha == 0f) frames[1]++;
            else if (alpha < 1f) {
                assertEquals(0f, glass.getAlpha(), .001f);
                if (frames[1] == 0) {
                    assertEquals(width, columns());
                    frames[0]++;
                    for (int i = 0; i < grid.getChildCount(); i++) {
                        View child = grid.getChildAt(i);
                        assertEquals(oldPositions.get(child), new Rect(child.getLeft(), child.getTop(),
                                child.getRight(), child.getBottom()));
                    }
                } else {
                    frames[2]++;
                    assertEquals(5, columns());
                    assertTrue("No blank artwork on fade-in", adapter.isArtReady(grid));
                }
                for (int i = 0; i < grid.getChildCount(); i++) {
                    View child = grid.getChildAt(i);
                    assertEquals(0f, child.getTranslationX(), .001f);
                    assertEquals(0f, child.getTranslationY(), .001f);
                }
            }
            assertEquals(1f, clock.getAlpha(), .001f);
            assertEquals(1f, home.findViewById(R.id.btnLibraryTop).getAlpha(), .001f);
            return true;
        };
        ui(() -> {
            for (int i = 0; i < grid.getChildCount(); i++) {
                View child = grid.getChildAt(i);
                oldPositions.put(child, new Rect(child.getLeft(), child.getTop(), child.getRight(), child.getBottom()));
            }
            grid.getViewTreeObserver().addOnPreDrawListener(sample);
            assertTrue(action.performClick());
            return null;
        });
        try {
            await("Removal settles on its surviving slot", () -> adapter.homePosition(removed) < 0
                    && columns() == 5 && grid.getAlpha() == 1f && adapter.isArtReady(grid)
                    && card(slot) != null && card(slot).isFocused());
            assertTrue("Fade out, hidden layout, and fade in were observed",
                    frames[0] > 0 && frames[1] > 0 && frames[2] > 0);
        } finally {
            ui(() -> { grid.getViewTreeObserver().removeOnPreDrawListener(sample); return null; });
        }
    }

    @Test public void homeRemovalCommitsWithoutAnimationWhenDisabled() throws Exception {
        assertFalse(Motion.enabled(true));
        startWithGrid(6, 4);
        String removed = ui(() -> adapter.packageAt(2));
        View action = openHeld(2, R.string.library_remove_shortcut);
        ui(() -> { assertTrue(action.performClick()); return null; });
        await("Removed without opacity or layout suppression", () -> adapter.homePosition(removed) < 0
                && columns() == 5 && grid.getAlpha() == 1f && !grid.isLayoutSuppressed()
                && adapter.isArtReady(grid) && card(2) != null && card(2).isFocused());
    }

    @Test public void homeRemovalFinishesCleanlyWhenPausedDuringFadeOut() throws Exception {
        startWithGrid(6, 4);
        String removed = ui(() -> adapter.packageAt(2));
        View action = openHeld(2, R.string.library_remove_shortcut);
        MainActivity old = home;
        ui(() -> {
            assertTrue(action.performClick());
            assertTrue(grid.isLayoutSuppressed());
            home.recreate();
            return null;
        });
        awaitHome(old, 5);
        await("Resumed with saved removal and no suppressed layout", () -> adapter.homePosition(removed) < 0
                && !grid.isLayoutSuppressed() && grid.getAlpha() == 1f && grid.findFocus() != null);
    }

    @Test public void downDuringTheFadeFocusesTheNewDock() throws Exception {
        startWithGrid(6, 4);
        focusLibraryButton();
        ui(() -> {
            assertTrue(home.findViewById(R.id.btnLibraryTop).performLongClick());
            KeyEvent down = key(SystemClock.uptimeMillis(), ACTION_DOWN, KEYCODE_DPAD_DOWN, 1);
            assertTrue(home.dispatchKeyEvent(down));
            home.dispatchKeyEvent(changeAction(down, ACTION_UP));
            return null;
        });
        await("Down lands on the newly laid-out dock", () -> columns() == 5 && !grid.hasPendingAdapterUpdates()
                && grid.getAlpha() >= .999f && grid.findFocus() != null);
        assertEquals(ui(grid::getPaddingTop).intValue(), ui(this::dockTop).intValue());
    }

    @Test public void completeRowsChooseAndLockColumnsButAnIncompleteRowStillToggles() throws Exception {
        Context context = instrumentation.getTargetContext();
        List<String> packages = GRID_FIXTURES.subList(0, 6);
        for (String pkg : packages) {
            assertTrue(pkg, context.getPackageManager().getLeanbackLaunchIntentForPackage(pkg) != null
                    || context.getPackageManager().getLaunchIntentForPackage(pkg) != null);
        }
        try {
            for (ResolveInfo entry : context.getPackageManager().queryIntentActivities(
                    new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER), 0)) {
                String pkg = entry.activityInfo.packageName;
                if (!packages.subList(0, 4).contains(pkg)) {
                    assertTrue(LibraryApps.save(context, pkg, false));
                }
            }
            assertTrue(choices.edit().putInt(Config.COLUMNS_KEY, 5).commit());
            MainActivity old = home;
            ui(() -> { home.recreate(); return null; });
            awaitHome(old, 4);
            assertLockedColumns(4);
            for (int count : new int[]{5, 6, 5, 4}) {
                int before = ui(adapter::homeAppCount);
                String pkg = packages.get(Math.max(before, count) - 1);
                AppLibraryDialog library = openLibrary();
                focusLibraryPackage(library, pkg);
                if (pkg.equals(GRID_FIXTURES.get(5))) {
                    ui(() -> {
                        TextView name = library.popup.getContentView().findFocus().findViewById(R.id.title);
                        assertEquals("Moon Calendar", name.getText().toString());
                        for (int line = 0; line < name.getLineCount(); line++) {
                            assertEquals(0, name.getLayout().getEllipsisCount(line));
                        }
                        return null;
                    });
                }
                ui(() -> {
                    assertTrue(library.popup.getContentView().findFocus().performClick());
                    assertEquals(count, adapter.homeAppCount());
                    return null;
                });
                int expected = count == 4 ? 4 : 5;
                await("Home draws the new width behind the open Library", () -> library.popup.isShowing()
                        && columns() == expected && grid.getAlpha() == 1f && adapter.isArtReady(grid));
                if (count == 5) ui(() -> {
                    int firstRowTop = card(0).getTop();
                    for (int position = 1; position < 5; position++) {
                        assertEquals("All five Home cards already share the first row", firstRowTop, card(position).getTop());
                    }
                    return null;
                });
                closeLibrary();
                if (count == 6) {
                    focusLibraryButton();
                    holdGrid(KEYCODE_DPAD_CENTER, 4);
                } else {
                    assertLockedColumns(expected);
                }
            }
        } finally {
            Files.deleteIfExists(new File(context.getFilesDir(), "library_apps.txt").toPath());
            Files.deleteIfExists(new File(context.getFilesDir(), "library_home_removed.txt").toPath());
        }
    }

    @Test public void appNamesMatchAcrossHomeAndLibrary() throws Exception {
        startWithGrid(4, 4);
        String moon = GRID_FIXTURES.get(5);
        Map<String, String> labels = Map.of(GRID_FIXTURES.get(0), "Aurora Radio",
                moon, "Moon Calendar", GRID_FIXTURES.get(2), "Daylight Photos");
        AppLibraryDialog library = openLibrary();
        try {
            for (Map.Entry<String, String> entry : labels.entrySet()) {
                focusLibraryPackage(library, entry.getKey());
                assertEquals(entry.getValue(), ui(() -> ((TextView) library.popup.getContentView()
                        .findFocus().findViewById(R.id.title)).getText().toString()));
            }
            focusLibraryPackage(library, moon);
            assertTrue(ui(() -> library.popup.getContentView().findFocus().performClick()));
        } finally {
            closeLibrary();
        }
        for (Map.Entry<String, String> entry : labels.entrySet()) {
            await("Home displays " + entry.getValue(), () -> {
                int position = adapter.homePosition(entry.getKey());
                View tile = card(position);
                TextView title = home.findViewById(R.id.heroName);
                return home.tilesReady() && tile != null && tile.requestFocus()
                        && entry.getValue().contentEquals(tile.getContentDescription())
                        && (position >= columns() || entry.getValue().contentEquals(title.getText()));
            });
        }
    }

    @Test public void rapidLibraryTapsKeepTheNewWidthWhenTheCountPassesFive() throws Exception {
        startWithGrid(4, 4);
        onlyFixtureCatalogue();
        AppLibraryDialog library = openLibrary();
        try {
            List<String> unchecked = catalogPackages(library);
            ui(() -> { unchecked.removeIf(pkg -> adapter.homePosition(pkg) >= 0); return null; });
            assertTrue(unchecked.size() >= 2);
            focusLibraryPackage(library, unchecked.get(0));
            View panel = library.popup.getContentView();
            ui(() -> {
                for (int i = 0; i < 2; i++) {
                    KeyEvent down = key(SystemClock.uptimeMillis(), ACTION_DOWN, KEYCODE_DPAD_CENTER, 1);
                    send(panel, down, changeAction(down, ACTION_UP));
                    assertTrue(adapter.homePosition(unchecked.get(i)) >= 0);
                }
                assertEquals(6, adapter.homeAppCount());
                return null;
            });
            await("Five columns behind the open Library at six apps", () -> library.popup.isShowing()
                    && columns() == 5 && grid.getAlpha() == 1f && adapter.isArtReady(grid));
        } finally {
            closeLibrary();
        }
    }

    private void assertLockedColumns(int expected) throws Exception {
        focusLibraryButton();
        KeyEvent down = startGridPress(KEYCODE_DPAD_CENTER);
        await("Grid consumes the completed hold", () -> (long) field("gridHoldDownTime") == down.getDownTime());
        ui(() -> {
            assertTrue(home.dispatchKeyEvent(changeTimeRepeat(down, SystemClock.uptimeMillis(), 1)));
            assertTrue(home.dispatchKeyEvent(changeAction(down, ACTION_UP)));
            assertNull(field("appLibrary"));
            assertEquals("IDLE", field("gridTransition").toString());
            assertEquals(expected, columns());
            assertEquals(home.getString(R.string.app_library),
                    home.findViewById(R.id.btnLibraryTop).getContentDescription());
            return null;
        });
    }

    @Test public void changingColumnsSettlesDockBeforeFocusReturnsFromHeader() throws Exception {
        for (int next : new int[]{5, 4}) {
            focusLibraryButton();
            ui(() -> {
                grid.scrollBy(0, 32);
                assertTrue(dockTop() < grid.getPaddingTop());
                return null;
            });
            holdGrid(KEYCODE_DPAD_CENTER, next);
            int parked = ui(this::dockTop);
            assertEquals("Dock should already be parked before the next key", ui(grid::getPaddingTop).intValue(), parked);
            instrumentation.sendKeyDownUpSync(KEYCODE_DPAD_DOWN);
            await("a dock app takes focus", () -> {
                View focused = grid.findFocus();
                if (focused == null || focused == grid) return false;
                int slot = grid.getChildAdapterPosition((View) focused.getParent());
                return slot >= 0 && slot < next && grid.getScrollState() == RecyclerView.SCROLL_STATE_IDLE;
            });
            assertEquals("Returning from the header must not shift the row", parked, ui(this::dockTop).intValue());
        }
    }

    private int dockTop() {
        RecyclerView.ViewHolder first = grid.findViewHolderForAdapterPosition(0);
        assertNotNull(first);
        return grid.getLayoutManager().getDecoratedTop(first.itemView);
    }

    @Test public void gridHoldsToggleOnlyColumnsAndReturnToLibraryButton() throws Exception {
        Context context = instrumentation.getTargetContext();
        File added = new File(context.getFilesDir(), "library_apps.txt");
        File removed = new File(context.getFilesDir(), "library_home_removed.txt");
        assertFalse(added.exists() || removed.exists());
        focusLibraryButton();
        holdGrid(KEYCODE_DPAD_CENTER, 5);
        assertFalse(order.exists());
        assertFalse(added.exists() || removed.exists());

        try {
            String extra = GRID_FIXTURES.get(6), hidden = GRID_FIXTURES.get(2);
            assertTrue(LibraryApps.save(context, extra, true));
            assertTrue(LibraryApps.save(context, hidden, false));
            MainActivity old = home;
            ui(() -> { home.recreate(); return null; });
            awaitHome(old, 5);
            List<String> keys = ui(adapter::movableKeys);
            assertTrue("Pinned fixture remains selectable", keys.stream().anyMatch(k -> k.startsWith(extra + "/")));
            assertFalse(keys.stream().anyMatch(k -> k.startsWith(hidden + "/")));
            assertTrue(Order.save(order, new Order(Order.dockKey(Config.load(context).dockApps), keys, ui(adapter::dockFilled))));
            byte[] orderBefore = Files.readAllBytes(order.toPath());
            byte[] addedBefore = Files.readAllBytes(added.toPath());
            byte[] removedBefore = Files.readAllBytes(removed.toPath());
            Map<String, ?> prefs = choices.getAll();
            focusLibraryButton();
            holdGrid(KEYCODE_BUTTON_A, 4);
            holdGrid(KEYCODE_ENTER, 5);
            holdGrid(KEYCODE_NUMPAD_ENTER, 4);
            old = home;
            ui(() -> { home.recreate(); return null; });
            awaitHome(old, 4);
            assertEquals(keys, ui(adapter::movableKeys));
            assertArrayEquals(orderBefore, Files.readAllBytes(order.toPath()));
            assertArrayEquals(addedBefore, Files.readAllBytes(added.toPath()));
            assertArrayEquals(removedBefore, Files.readAllBytes(removed.toPath()));
            Map<String, ?> after = choices.getAll();
            for (Map.Entry<String, ?> entry : prefs.entrySet()) {
                if (!entry.getKey().equals(Config.COLUMNS_KEY)) assertEquals(entry.getValue(), after.get(entry.getKey()));
            }
            assertEquals(prefs.keySet(), after.keySet());
        } finally {
            Files.deleteIfExists(added.toPath());
            Files.deleteIfExists(removed.toPath());
        }
    }

    @Test public void interruptedGridPressNeverTogglesOrOpensLibraryButTapStillWorks() throws Exception {
        focusLibraryButton();
        for (int kind = 0; kind < 5; kind++) {
            KeyEvent down = startGridPress(KEYCODE_DPAD_CENTER);
            final int interruption = kind;
            ui(() -> {
                switch (interruption) {
                    case 0: home.dispatchKeyEvent(changeFlags(changeAction(down, ACTION_UP), FLAG_CANCELED)); break;
                    case 1: home.dispatchKeyEvent(key(down.getDownTime(), ACTION_UP, KEYCODE_DPAD_CENTER, 2)); break;
                    case 2: home.dispatchKeyEvent(key(down.getDownTime() + 1, ACTION_UP, KEYCODE_ENTER, 1)); break;
                    case 3: assertTrue(card(0).requestFocus()); break;
                    case 4: home.dispatchKeyEvent(key(SystemClock.uptimeMillis(), ACTION_DOWN, KEYCODE_BACK, 1)); break;
                    default: throw new AssertionError();
                }
                assertTrue(home.findViewById(R.id.btnLibraryTop).requestFocus());
                assertTrue(home.dispatchKeyEvent(changeAction(down, ACTION_UP)));
                return null;
            });
        }
        SystemClock.sleep(ViewConfiguration.getLongPressTimeout() + 80);
        ui(() -> {
            assertNull(field("openPopup"));
            assertNull(field("appLibrary"));
            assertEquals(4, columns());
            assertFalse(home.isDestroyed());
            return null;
        });
        for (int i = 0; i < 2; i++) {
            KeyEvent tap = key(SystemClock.uptimeMillis(), ACTION_DOWN, KEYCODE_DPAD_CENTER, -1);
            instrumentation.sendKeySync(tap);
            instrumentation.sendKeySync(changeAction(tap, ACTION_UP));
            await("tap opens Library", () -> field("appLibrary") != null);
            closeLibrary();
        }
    }

    @Test public void homeClockShowsOnlyTimeWithRaisedColonAndLeavesTheIdleClockAlone() throws Exception {
        startWithGrid(6, 4);
        android.widget.TextClock clock = home.findViewById(R.id.clock);
        View gridButton = home.findViewById(R.id.btnLibraryTop);
        assertEquals(java.util.Locale.US, clock.getResources().getConfiguration().getLocales().get(0));
        ui(() -> {
            ViewGroup header = (ViewGroup) clock.getParent();
            assertEquals("Home has only the optional greeting and the time", 2, header.getChildCount());
            assertEquals("h:mm", clock.getFormat12Hour().toString());
            assertEquals("h:mm", clock.getFormat24Hour().toString());
            assertEquals(66f, clock.getTextSize() / clock.getResources().getDisplayMetrics().scaledDensity, .01f);
            java.util.Calendar noon = java.util.Calendar.getInstance();
            noon.set(java.util.Calendar.HOUR_OF_DAY, 12);
            noon.set(java.util.Calendar.MINUTE, 34);
            android.text.Spanned sample = (android.text.Spanned)
                    android.text.format.DateFormat.format(clock.getFormat12Hour(), noon);
            assertEquals("12:34", sample.toString());
            android.text.style.CharacterStyle[] styles = sample.getSpans(0, sample.length(),
                    android.text.style.CharacterStyle.class);
            assertEquals(1, styles.length);
            assertEquals(2, sample.getSpanStart(styles[0]));
            assertEquals(3, sample.getSpanEnd(styles[0]));
            android.text.TextPaint colon = new android.text.TextPaint(clock.getPaint());
            styles[0].updateDrawState(colon);
            assertTrue("Colon sits slightly above its normal baseline", colon.baselineShift < 0
                    && colon.baselineShift > -clock.getTextSize() / 10);
            clock.setText(sample);

            View idle = home.getLayoutInflater().inflate(R.layout.dream_clock, null);
            ViewGroup content = idle.findViewById(R.id.dreamContent);
            ViewGroup time = (ViewGroup) content.getChildAt(0);
            assertEquals("a", ((android.widget.TextClock) time.getChildAt(1)).getFormat12Hour().toString());
            assertEquals(home.getString(R.string.date_format),
                    ((android.widget.TextClock) content.getChildAt(1)).getFormat12Hour().toString());
            return null;
        });
        for (String time : List.of("12:34", "3:34")) {
            ui(() -> {
                java.util.Calendar sampleTime = java.util.Calendar.getInstance();
                sampleTime.set(java.util.Calendar.HOUR_OF_DAY, time.length() == 5 ? 12 : 3);
                sampleTime.set(java.util.Calendar.MINUTE, 34);
                clock.setText(android.text.format.DateFormat.format(clock.getFormat12Hour(), sampleTime));
                return null;
            });
            await("Home header and tiles are settled", () -> time.contentEquals(clock.getText())
                    && (boolean) field("revealed") && field("clockAlignment") == null && clock.isShown()
                    && !clock.isLayoutRequested() && !decor().isLayoutRequested() && adapter.isArtReady(grid)
                    && card(0) != null && card(0).requestFocus() && !gridButton.isFocused());
            CountDownLatch committed = new CountDownLatch(1);
            ui(() -> {
                decor().getViewTreeObserver().registerFrameCommitCallback(committed::countDown);
                decor().invalidate();
                return null;
            });
            assertTrue("Settled Home frame was committed", committed.await(5, TimeUnit.SECONDS));
            Rect[] areas = ui(() -> new Rect[]{screenBounds(clock), screenBounds(gridButton),
                    new Rect(0, 0, decor().getWidth(), decor().getHeight())});
            Bitmap preview = windowCopy(areas[2]);
            try {
                Rect digits = whiteInk(preview, areas[0]);
                Rect dots = whiteInk(preview, areas[1]);
                assertFalse("Clock digits are visible", digits.isEmpty());
                assertFalse("Unfocused 3×3 mark is visible", dots.isEmpty());
                float density = clock.getResources().getDisplayMetrics().density;
                assertEquals("Digits sit just above the 3×3 dots",
                        dots.top - Math.round(4 * density), digits.top, 2);
                assertEquals("Digits sit just inside the mirrored side inset",
                        preview.getWidth() - dots.right + Math.round(6 * density), digits.left, 2);
                if (time.equals("12:34")) {
                    evidence("home-canvas-preview.png", preview);
                    Bitmap crop = Bitmap.createBitmap(preview, 0, 0, areas[0].right + 36, areas[0].bottom + 22);
                    try { evidence("home-clock-preview.png", crop); }
                    finally { crop.recycle(); }
                }
            } finally { preview.recycle(); }
        }
    }

    private static Rect whiteInk(Bitmap frame, Rect area) {
        Rect result = new Rect();
        for (int y = area.top; y < area.bottom; y++) {
            for (int x = area.left; x < area.right; x++) {
                if (frame.getPixel(x, y) == Color.WHITE) result.union(x, y, x + 1, y + 1);
            }
        }
        return result;
    }

    @Test public void libraryKeepsTheIdleClockAwayUntilItCloses() throws Exception {
        AppLibraryDialog library = openLibrary();
        android.app.Activity[] clock = {null};
        try {
            ui(() -> {
                Field idleDelay = MainActivity.class.getDeclaredField("idleClockMs");
                idleDelay.setAccessible(true);
                idleDelay.setLong(home, 900);
                home.onUserInteraction();
                return null;
            });
            SystemClock.sleep(1900);
            assertTrue(ui(() -> library.popup.isShowing()
                    && ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .stream().noneMatch(activity -> activity instanceof ClockActivity)));
            closeLibrary();
            await("Idle clock opens after the Library closes", () -> {
                for (android.app.Activity activity :
                        ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)) {
                    if (activity instanceof ClockActivity) clock[0] = activity;
                }
                return clock[0] != null;
            });
        } finally {
            ui(() -> {
                if (clock[0] != null) clock[0].finish();
                return null;
            });
        }
    }

    @Test public void hiddenCatalogAppCannotBeRemovedFromHome() throws Exception {
        startWithGrid(6, 4);
        ui(() -> {
            @SuppressWarnings("unchecked")
            java.util.Set<String> excluded = (java.util.Set<String>) field("libraryExcludedApps");
            excluded.add(adapter.packageAt(2));
            return null;
        });
        openHeld(2, R.string.tile_move);
        ui(() -> {
            PopupWindow popup = (PopupWindow) field("openPopup");
            ViewGroup rows = popup.getContentView().findViewById(R.id.rows);
            for (int i = 0; i < rows.getChildCount(); i++) {
                TextView title = rows.getChildAt(i).findViewById(R.id.title);
                assertFalse(home.getString(R.string.library_remove_shortcut).contentEquals(title.getText()));
            }
            popup.dismiss();
            return null;
        });
    }

    @Test public void usEnglishDoesNotFollowTheAndroidLocale() throws Exception {
        Context original = instrumentation.getTargetContext();
        Configuration config = new Configuration(original.getResources().getConfiguration());
        config.setLocale(java.util.Locale.forLanguageTag("ar-EG"));
        Context arabic = original.createConfigurationContext(config);
        Context english = LauncherLocale.wrap(arabic);
        assertEquals("ar", arabic.getResources().getConfiguration().getLocales().get(0).getLanguage());
        assertEquals(java.util.Locale.US, english.getResources().getConfiguration().getLocales().get(0));
        assertEquals(View.LAYOUT_DIRECTION_LTR, english.getResources().getConfiguration().getLayoutDirection());
        assertEquals("App library", english.getString(R.string.app_library));
    }

    @Test public void libraryDimsAtOpenWithoutMovingAndRestoresOnBack() throws Exception {
        focusLibraryButton();
        Rect clock = ui(() -> screenBounds(home.findViewById(R.id.clock)));
        int bright = brightestPixel(clock);
        assertTrue("The clock gives a visible undimmed reference", bright > 200);
        Field backdrop = MainActivity.class.getDeclaredField("libraryBackdrop");
        backdrop.setAccessible(true);
        AtomicInteger intermediateFrames = new AtomicInteger();
        android.view.ViewTreeObserver.OnPreDrawListener sample = () -> {
            try {
                View dim = (View) backdrop.get(home);
                if (dim != null && dim.getAlpha() > 0f && dim.getAlpha() < 1f) intermediateFrames.incrementAndGet();
                return true;
            } catch (IllegalAccessException e) {
                throw new AssertionError(e);
            }
        };
        ui(() -> { decor().getViewTreeObserver().addOnPreDrawListener(sample); return null; });
        try {
            openLibrary();
            await("Library dims before any D-pad move",
                    () -> Math.abs(brightestPixel(clock) - Math.round(bright * .45f)) <= 8);
            int openingFrames = intermediateFrames.get();
            assertTrue("Opening has a partially dimmed frame", openingFrames > 0);
            closeLibrary();
            await("Back restores undimmed Home", () -> Math.abs(brightestPixel(clock) - bright) <= 8);
            assertTrue("Closing has a partially dimmed frame", intermediateFrames.get() > openingFrames);
        } finally {
            ui(() -> { decor().getViewTreeObserver().removeOnPreDrawListener(sample); return null; });
            if (ui(() -> field("appLibrary") != null)) closeLibrary();
        }
    }

    private int brightestPixel(Rect area) {
        Bitmap frame = instrumentation.getUiAutomation().takeScreenshot();
        assertNotNull(frame);
        try {
            int value = 0;
            for (int y = area.top; y < area.bottom; y++) {
                for (int x = area.left; x < area.right; x++) {
                    value = Math.max(value, Color.red(frame.getPixel(x, y)));
                }
            }
            return value;
        } finally {
            frame.recycle();
        }
    }

    @Test public void sonyUtilitiesUseVisibleDistinctMarksOnBothSurfaces() throws Exception {
        List<Integer> silhouettes = new ArrayList<>();
        for (String pkg : new String[]{"com.sony.dtv.smarthelp", "com.sony.dtv.osat.music",
                "com.sony.dtv.tvx", "com.sony.dtv.timers", "com.sony.dtv.smartmediaapp",
                "com.sony.dtv.notificationcenter", "com.sony.dtv.ecodashboard", "com.sony.dtv.clock"}) {
            ui(() -> { seedTiles(pkg); return null; });
            await("Home utility banner for " + pkg, () -> {
                AppAdapter.Holder h = (AppAdapter.Holder) grid.findViewHolderForAdapterPosition(0);
                return h != null && pkg.equals(h.entry.pkg) && h.artReady;
            });
            int homePixels = ui(() -> {
                AppAdapter.Holder h = (AppAdapter.Holder) grid.findViewHolderForAdapterPosition(0);
                assertEquals(View.VISIBLE, h.banner.getVisibility());
                Bitmap b = ((android.graphics.drawable.BitmapDrawable) h.banner.getDrawable()).getBitmap();
                assertEquals(0xFF2A36AA, b.getPixel(0, 0));
                assertEquals("Both edges are unbranded", 0xFF2A36AA, b.getPixel(0, b.getHeight() - 1));
                return colorExtent(b, Color.WHITE).width();
            });
            assertTrue("The Home mark is visible", homePixels >= 24);
            Bitmap icon = AppAdapter.libraryIcon(home, artworkApp(pkg), 160);
            try {
                assertEquals(0xFF2A36AA, icon.getPixel(1, 1));
                assertEquals(0xFF2A36AA, icon.getPixel(1, 158));
                int shape = 1;
                for (int y = 0; y < 132; y++) {
                    for (int x = 0; x < 160; x++) {
                        shape = 31 * shape + (icon.getPixel(x, y) == Color.WHITE ? 1 : 0);
                    }
                }
                assertFalse("Another Sony app is using the same glyph", silhouettes.contains(shape));
                silhouettes.add(shape);
            } finally {
                icon.recycle();
            }
        }
    }

    @Test public void neutralRemoteHasShortUpperSpeakerSlits() {
        Drawable remote = home.getDrawable(R.drawable.library_remote_black);
        Bitmap raw = Bitmap.createBitmap(96, 144, Bitmap.Config.ARGB_8888);
        try {
            remote.setBounds(0, 0, raw.getWidth(), raw.getHeight());
            remote.draw(new Canvas(raw));
            assertEquals(0xFFA1A4B2, raw.getPixel(33, 19));
            assertEquals(0xFFA1A4B2, raw.getPixel(33, 27));
            assertEquals(0xFF17171A, raw.getPixel(23, 19));
            assertEquals(0xFF17171A, raw.getPixel(43, 27));
            assertEquals(0xFF17171A, raw.getPixel(33, 35));
        } finally {
            raw.recycle();
        }
        checkLibraryPlate(REMOTE, 160, 0xFF2A36AA);
        checkLibraryPlate("dev.tvworkbench.game", 160, 0xFF2A36AA);
    }

    @Test public void unmappedAppKeepsItsGlyphAndGetsFlatSurrounds() throws Exception {
        ui(() -> {
            String pkg = home.getPackageName(); // Own the source icon and vendor banner fixture.
            seedTiles(pkg);
            return null;
        });
        await("Unmapped app uses its icon on Home instead of its declared banner", () -> {
            AppAdapter.Holder holder = (AppAdapter.Holder) grid.findViewHolderForAdapterPosition(0);
            return holder != null && holder.artReady && holder.icon.getVisibility() == View.VISIBLE
                    && holder.icon.getDrawable() != null && holder.label.getVisibility() == View.VISIBLE
                    && holder.banner.getVisibility() == View.INVISIBLE;
        });
        checkLibraryPlate(home.getPackageName(), 161, 0xFF303034);
    }

    @Test public void libraryAdaptiveLayersSharePlatformRegistration() throws Exception {
        for (int side : new int[]{160, 161, 320}) {
            Bitmap actual = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888);
            Bitmap platform = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888);
            try {
                AdaptiveIconDrawable icon = new AdaptiveIconDrawable(fiducials(false), fiducials(true));
                AppAdapter.drawLibraryAdaptive(new Canvas(actual), icon, side);
                icon = new AdaptiveIconDrawable(fiducials(false), fiducials(true));
                icon.setBounds(0, 0, side, side);
                icon.draw(new Canvas(platform));
                for (int color : new int[]{Color.RED, Color.BLUE}) {
                    Rect expected = colorExtent(platform, color);
                    Rect observed = colorExtent(actual, color);
                    assertFalse(expected.isEmpty());
                    assertFalse(observed.isEmpty());
                    assertEquals(expected.left, observed.left, 1);
                    assertEquals(expected.right, observed.right, 1);
                    assertEquals(expected.top, observed.top, 1);
                    assertEquals(expected.bottom, observed.bottom, 1);
                }
                Rect emblem = colorExtent(actual, Color.RED);
                Rect registration = colorExtent(actual, Color.BLUE);
                assertEquals(registration.left, emblem.left);
                assertEquals(registration.right, emblem.right);
                assertEquals(registration.top, emblem.bottom, 1);
                actual.eraseColor(0xFF303034);
                AppAdapter.drawLibraryAdaptive(new Canvas(actual),
                        new AdaptiveIconDrawable(null, fiducials(true)), side);
                assertEquals(emblem, colorExtent(actual, Color.RED));
                assertEquals(0xFF303034, actual.getPixel(0, 0));
                actual.eraseColor(0xFF303034);
                AppAdapter.drawLibraryAdaptive(new Canvas(actual),
                        new AdaptiveIconDrawable(fiducials(false), null), side);
                assertEquals(registration, colorExtent(actual, Color.BLUE));
                assertEquals(Color.BLACK, actual.getPixel(0, 0));
            } finally {
                actual.recycle();
                platform.recycle();
            }
            checkLibraryPlate("fixture.legacy", side, 0xFF303034);
        }
    }

    @Test public void capturePublicHomeAndLibrary() throws Exception {
        startWithGrid(4, 4);
        onlyFixtureCatalogue();
        await("first fictional tile is focused and ready", () -> {
            int first = adapter.homePosition(GRID_FIXTURES.get(0));
            View tile = first < 0 ? null : card(first);
            View glass = home.findViewById(R.id.glass);
            return tile != null && (tile.isFocused() || tile.requestFocus())
                    && tile.getScaleX() == AppAdapter.FOCUS_SCALE && adapter.isArtReady(grid)
                    && glass.getAlpha() == 1f && Math.abs(glass.getY() - (float) field("glassTargetY")) < 1f;
        });
        Rect clock = ui(() -> screenBounds(home.findViewById(R.id.clock)));
        await("clock has reached the compositor", () -> brightestPixel(clock) > 160);
        Bitmap frame = instrumentation.getUiAutomation().takeScreenshot();
        assertNotNull(frame);
        try { evidence("public-home.png", frame); }
        finally { frame.recycle(); }

        AppLibraryDialog library = openLibrary();
        try {
            assertEquals(GRID_FIXTURES.size(), catalogPackages(library).size());
            focusLibraryPackage(library, GRID_FIXTURES.get(0));
            Rect footer = ui(() -> screenBounds(library.popup.getContentView().findFocus().findViewById(R.id.status)));
            Bitmap screenshot = libraryFrame(footer);
            try { evidence("public-library.png", screenshot); }
            finally { screenshot.recycle(); }
        } finally {
            closeLibrary();
        }
    }

    private void checkLibraryPlate(String pkg, int side, int plate) {
        Bitmap bitmap = AppAdapter.libraryIcon(home, artworkApp(pkg), side);
        try {
            int inset = Math.round(side / 8f);
            for (int y = 0; y < side; y++) {
                assertEquals(plate, bitmap.getPixel(inset - 1, y));
                assertEquals(plate, bitmap.getPixel(side - inset, y));
            }
            boolean hasMark = false;
            for (int y = inset; y < side - inset && !hasMark; y++) {
                for (int x = inset; x < side - inset; x++) {
                    if (bitmap.getPixel(x, y) != plate) {
                        hasMark = true;
                        break;
                    }
                }
            }
            assertTrue(pkg + " must draw a mark", hasMark);
        } finally {
            bitmap.recycle();
        }
    }

    private ResolveInfo artworkApp(String pkg) {
        ResolveInfo app = new ResolveInfo();
        app.activityInfo = new ActivityInfo();
        app.activityInfo.applicationInfo = home.getApplicationInfo();
        app.activityInfo.packageName = pkg;
        app.activityInfo.name = pkg + ".Main";
        return app;
    }

    private static Drawable fiducials(boolean foreground) {
        return new Drawable() {
            private final Paint paint = new Paint();

            @Override public void draw(Canvas canvas) {
                Rect b = getBounds();
                if (!foreground) canvas.drawColor(Color.BLACK);
                paint.setColor(foreground ? Color.RED : Color.BLUE);
                canvas.drawRect(b.left + b.width() * .36f,
                        b.top + b.height() * (foreground ? .42f : .50f),
                        b.left + b.width() * .64f,
                        b.top + b.height() * (foreground ? .50f : .58f), paint);
            }

            @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
            @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
            @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
        };
    }

    private static Rect colorExtent(Bitmap bitmap, int color) {
        Rect result = new Rect(bitmap.getWidth(), bitmap.getHeight(), 0, 0);
        for (int y = 0; y < bitmap.getHeight(); y++) {
            for (int x = 0; x < bitmap.getWidth(); x++) {
                if (bitmap.getPixel(x, y) != color) continue;
                result.left = Math.min(result.left, x);
                result.top = Math.min(result.top, y);
                result.right = Math.max(result.right, x + 1);
                result.bottom = Math.max(result.bottom, y + 1);
            }
        }
        return result.isEmpty() ? new Rect() : result;
    }

    @Test public void homeMarkOnSeparateSurface() throws Exception {
        focusedHomeArtwork("hd", 1920, 1080);
        FrameLayout root = ui(() -> home.findViewById(android.R.id.content));
        Bitmap mark = AppAdapter.libraryIcon(home, artworkApp(REMOTE), CHART_SIZE);
        HomeSurface probe = ui(() -> new HomeSurface(root, mark));
        try {
            probe.capture("layout", 1920, 1080, MARK_LAYOUT);
            try {
                ui(() -> { probe.view.getHolder().setFixedSize(3840, 2160); return null; });
                probe.capture("fixed", 3840, 2160, MARK_FIXED);
            } finally {
                ui(() -> { probe.view.setVisibility(View.INVISIBLE); return null; });
                await("old Home SurfaceView destroyed", () -> probe.destroyed);
                ui(() -> {
                    probe.view.getHolder().setSizeFromLayout();
                    probe.view.setVisibility(View.VISIBLE);
                    return null;
                });
                probe.capture("recovered", 1920, 1080, MARK_RECOVERED);
            }
        } finally {
            ui(() -> {
                probe.view.getHolder().removeCallback(probe);
                root.removeView(probe.view);
                return null;
            });
            mark.recycle();
        }
        assertTrue(ui(() -> card(0).requestFocus()));
        int next = KEYCODE_DPAD_RIGHT;
        instrumentation.sendKeyDownUpSync(next);
        await("D-pad moves to the next Home tile", () -> card(1) != null && card(1).isFocused());
        captureLibrary();
    }

    @Test public void homeUhdWindow() throws Exception {
        int display = Integer.parseInt(InstrumentationRegistry.getArguments().getString("artDisplay"));
        assertEquals(display, (int) ui(() -> home.getDisplay().getDisplayId()));
        focusedHomeArtwork("uhd", 3840, 2160);
        FrameLayout root = ui(() -> home.findViewById(android.R.id.content));
        View chart = ui(() -> {
            View view = new View(home) {
                @Override protected void onDraw(Canvas canvas) {
                    canvas.drawColor(Color.BLACK);
                    canvas.translate((getWidth() - CHART_SIZE) / 2, (getHeight() - CHART_SIZE) / 2);
                    drawChart(canvas, MARK_UHD);
                }
            };
            view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            root.addView(view, new FrameLayout.LayoutParams(-1, -1));
            return view;
        });
        try {
            await("UHD chart layout", () -> chart.getWidth() == 3840 && chart.getHeight() == 2160);
            Rect area = ui(() -> {
                int[] position = new int[2];
                chart.getLocationInWindow(position);
                return centeredChart(position[0], position[1], chart.getWidth(), chart.getHeight());
            });
            Bitmap sample = windowCopy(area);
            try {
                evidence("home-uhd-window-chart.png", sample);
                checkChart(sample, MARK_UHD, 1, "uhd-window");
                homeLayers("uhd-window", false);
            } finally {
                sample.recycle();
            }
        } finally {
            ui(() -> { root.removeView(chart); return null; });
        }
    }

    private void focusedHomeArtwork(String mode, int width, int height) throws Exception {
        for (int count : new int[]{4, 5}) {
            if (count == 5) {
                MainActivity previous = home;
                assertTrue(choices.edit().putInt(Config.COLUMNS_KEY, count).commit());
                instrumentation.runOnMainSync(previous::recreate);
                await("five-column Home recreation", () -> {
                    for (android.app.Activity activity : ActivityLifecycleMonitorRegistry.getInstance()
                            .getActivitiesInStage(Stage.RESUMED)) {
                        if (!(activity instanceof MainActivity) || activity == previous) continue;
                        home = (MainActivity) activity;
                        grid = home.findViewById(R.id.grid);
                        adapter = (AppAdapter) grid.getAdapter();
                        return home.hasWindowFocus() && home.tilesReady() && columns() == count;
                    }
                    return false;
                });
            }
            ui(() -> { seedTiles(REMOTE); return null; });
            await("focused remote glyph at " + count + " columns", () -> {
                AppAdapter.Holder holder = (AppAdapter.Holder) grid.findViewHolderForAdapterPosition(0);
                if (grid.hasPendingAdapterUpdates() || holder == null || !holder.artReady
                        || holder.banner.getDrawable() == null || !REMOTE.equals(holder.entry.info.activityInfo.packageName)) {
                    return false;
                }
                if (!holder.card.isFocused()) holder.card.requestFocus();
                return holder.card.isFocused() && holder.card.getScaleX() == AppAdapter.FOCUS_SCALE;
            });
            String name = "home-" + mode + "-focused-" + count;
            RectF projected = ui(() -> {
                assertEquals(width, decor().getWidth());
                assertEquals(height, decor().getHeight());
                AppAdapter.Holder holder = (AppAdapter.Holder) grid.findViewHolderForAdapterPosition(0);
                ImageView image = holder.banner;
                RectF mapped = new RectF(image.getDrawable().getBounds());
                image.getImageMatrix().mapRect(mapped);
                mapped.offset(image.getPaddingLeft(), image.getPaddingTop());
                Matrix toGlobal = new Matrix();
                image.transformMatrixToGlobal(toGlobal);
                toGlobal.mapRect(mapped);
                Matrix windowGlobal = new Matrix(), fromGlobal = new Matrix();
                decor().transformMatrixToGlobal(windowGlobal);
                assertTrue(windowGlobal.invert(fromGlobal));
                fromGlobal.mapRect(mapped);
                int capWidth = width == 1920 ? (count == 4 ? 390 : 307) : (count == 4 ? 780 : 614);
                int capHeight = height == 1080 ? (count == 4 ? 219 : 173) : (count == 4 ? 438 : 345);
                assertEquals(capWidth, image.getDrawable().getBounds().width());
                assertEquals(capHeight, image.getDrawable().getBounds().height());
                assertEquals(capWidth, mapped.width(), 1f);
                assertEquals(capHeight, mapped.height(), 1f);
                status(name + " card=" + holder.card.getWidth() + "x" + holder.card.getHeight()
                        + " scale=" + holder.card.getScaleX() + " drawable=" + image.getDrawable().getBounds()
                        + " imageMatrix=" + image.getImageMatrix().toShortString() + " projected=" + mapped
                        + " density=" + home.getResources().getDisplayMetrics().densityDpi
                        + " referenceCap=" + capWidth + "x" + capHeight);
                return mapped;
            });
            Rect area = new Rect();
            projected.roundOut(area);
            assertTrue(new Rect(0, 0, width, height).contains(area));
            Bitmap shown = windowCopy(area);
            try {
                evidence(name + "-window.png", shown);
                Bitmap reference = Bitmap.createBitmap(area.width(), area.height(), Bitmap.Config.ARGB_8888);
                try {
                    ui(() -> {
                        AppAdapter.Holder holder = (AppAdapter.Holder) grid.findViewHolderForAdapterPosition(0);
                        Drawable drawable = holder.banner.getDrawable();
                        Rect bounds = drawable.copyBounds();
                        Canvas canvas = new Canvas(reference);
                        canvas.translate(projected.left - area.left, projected.top - area.top);
                        canvas.scale(projected.width() / bounds.width(), projected.height() / bounds.height());
                        canvas.translate(-bounds.left, -bounds.top);
                        drawable.draw(canvas);
                        return null;
                    });
                    evidence(name + "-single-pass.png", reference);
                    // Keep the focus outline outside the logo comparison.
                    int border = shown.getHeight() / 6;
                    int changed = 0, white = 0, beyondOnePixel = 0, beyondTwoPixels = 0;
                    for (int y = border; y < shown.getHeight() - border; y++) {
                        for (int x = border; x < shown.getWidth() - border; x++) {
                            boolean wanted = Color.green(reference.getPixel(x, y)) >= 224;
                            boolean drawn = Color.green(shown.getPixel(x, y)) >= 224;
                            if (wanted) white++;
                            if (wanted == drawn) continue;
                            changed++;
                            Bitmap other = wanted ? shown : reference;
                            if (!whiteNear(other, x, y, 1)) {
                                beyondOnePixel++;
                                if (!whiteNear(other, x, y, 2)) beyondTwoPixels++;
                            }
                        }
                    }
                    assertTrue("Reference did not draw the white logo", white > 0);
                    status(name + " whiteLogoAgreement=" + (1d - (double) changed / white)
                            + " beyond1px=" + beyondOnePixel + " beyond2px=" + beyondTwoPixels);
                    assertEquals("Logo extends more than two pixels away from the reference", 0, beyondTwoPixels);
                } finally {
                    reference.recycle();
                }
            } finally {
                shown.recycle();
            }
        }
    }

    private static double meanRgbDifference(Bitmap first, Bitmap second, int inset) {
        int width = first.getWidth(), height = first.getHeight();
        int[] a = new int[width], b = new int[width];
        long difference = 0;
        for (int y = inset; y < height - inset; y++) {
            first.getPixels(a, 0, width, 0, y, width, 1);
            second.getPixels(b, 0, width, 0, y, width, 1);
            for (int x = inset; x < width - inset; x++) {
                difference += Math.abs(Color.red(a[x]) - Color.red(b[x]))
                        + Math.abs(Color.green(a[x]) - Color.green(b[x]))
                        + Math.abs(Color.blue(a[x]) - Color.blue(b[x]));
            }
        }
        return difference / (3.0 * (width - 2 * inset) * (height - 2 * inset));
    }

    private AppLibraryDialog openLibrary() throws Exception {
        assertTrue(ui(() -> {
            View control = home.findViewById(R.id.btnLibraryTop);
            assertTrue(control.requestFocus());
            return control.performClick();
        }));
        AppLibraryDialog library = ui(() -> (AppLibraryDialog) field("appLibrary"));
        assertNotNull(library);
        await("Library popup is visible", library.popup::isShowing);
        View panel = library.popup.getContentView();
        await("Library row has focus", () -> {
            View focused = panel.findFocus();
            return focused != null && focused.findViewById(R.id.icon) != null;
        });
        await("Library art and panel are drawn", () -> {
            View focused = panel.findFocus();
            ImageView icon = focused == null ? null : focused.findViewById(R.id.icon);
            return panel.getAlpha() >= .999f && icon != null && icon.getDrawable() != null;
        });
        return library;
    }

    @Test public void separateOkTapsPinToTheRightThenLeftWithoutUnpinningTheLastCard() throws Exception {
        startWithGrid(4, 4);
        onlyFixtureCatalogue();
        Context context = instrumentation.getTargetContext();
        AppLibraryDialog library = openLibrary();
        View panel = library.popup.getContentView();
        try {
            List<String> unchecked = catalogPackages(library);
            ui(() -> { unchecked.removeIf(pkg -> adapter.homePosition(pkg) >= 0); return null; });
            assertTrue("Need unchecked cards on both sides", unchecked.size() >= 3);
            int start = unchecked.size() - 2;
            focusLibraryPackage(library, unchecked.get(start));
            ui(() -> {
                KeyEvent held = key(SystemClock.uptimeMillis(), ACTION_DOWN, KEYCODE_DPAD_CENTER, 1);
                send(panel, held, changeTimeRepeat(held, SystemClock.uptimeMillis(), 1), changeAction(held, ACTION_UP));
                assertEquals(-1, adapter.homePosition(unchecked.get(start)));
                for (int i = start; i <= start + 1; i++) {
                    // No layout, wait, or arrow key between these two taps.
                    KeyEvent down = key(SystemClock.uptimeMillis(), ACTION_DOWN, KEYCODE_DPAD_CENTER, 1);
                    send(panel, down, changeAction(down, ACTION_UP));
                    assertTrue("Pinned " + unchecked.get(i), adapter.homePosition(unchecked.get(i)) >= 0);
                }
                return null;
            });
            Field focus = AppLibraryDialog.class.getDeclaredField("selectedPackage");
            focus.setAccessible(true);
            for (int i = start - 1; i >= 0; i--) {
                String pkg = unchecked.get(i);
                await("Focus goes left to " + pkg, () -> pkg.equals(focus.get(library)));
                KeyEvent down = key(SystemClock.uptimeMillis(), ACTION_DOWN, KEYCODE_DPAD_CENTER, -1);
                instrumentation.sendKeySync(down);
                instrumentation.sendKeySync(changeAction(down, ACTION_UP));
                await("Pinned " + pkg, () -> adapter.homePosition(pkg) >= 0);
            }
            await("Done receives focus after the last app", () -> {
                View focused = panel.findFocus();
                return focused instanceof TextView && home.getString(R.string.library_done)
                        .contentEquals(((TextView) focused).getText());
            });
            instrumentation.sendKeyDownUpSync(KEYCODE_DPAD_CENTER);
            await("Done returns to Home with all apps still pinned", () -> field("appLibrary") == null
                    && unchecked.stream().allMatch(pkg -> adapter.homePosition(pkg) >= 0));
        } finally {
            if (ui(library.popup::isShowing)) closeLibrary();
            Files.deleteIfExists(new File(context.getFilesDir(), "library_apps.txt").toPath());
            Files.deleteIfExists(new File(context.getFilesDir(), "library_home_removed.txt").toPath());
        }
    }

    @Test public void catalogueReflectsHomeOrderAndKeepsFocusOnScreenAfterToggling() throws Exception {
        startWithGrid(6, 4);
        onlyFixtureCatalogue();
        String first = GRID_FIXTURES.get(0), second = GRID_FIXTURES.get(1);
        String added = GRID_FIXTURES.get(6);
        Context context = instrumentation.getTargetContext();
        File addedFile = new File(context.getFilesDir(), "library_apps.txt");
        File removedFile = new File(context.getFilesDir(), "library_home_removed.txt");

        ui(() -> {
            int from = adapter.homePosition(second), to = adapter.homePosition(first);
            assertTrue(from > to && to >= 0);
            adapter.move(from, to);
            Order saved = new Order(Order.dockKey(Config.load(context).dockApps), adapter.movableKeys(),
                    adapter.dockFilled());
            assertTrue(Order.save(order, saved));
            adapter.setSavedOrder(Order.ranks(saved, Config.load(context).dockApps), saved.docked);
            View secondRow = card(4);
            assertNotNull("Fixture makes a second Home row", secondRow);
            assertTrue(secondRow.requestFocus());
            assertEquals(View.INVISIBLE, grid.findViewHolderForAdapterPosition(4).itemView.findViewById(R.id.name).getVisibility());
            assertNotNull(secondRow.getContentDescription());
            return null;
        });

        try {
            AppLibraryDialog library = openLibrary();
            Field catalogField = AppLibraryDialog.class.getDeclaredField("catalog");
            catalogField.setAccessible(true);
            RecyclerView tiles = ui(() -> (RecyclerView) catalogField.get(library));
            List<String> packages = catalogPackages(library);
            assertTrue(packages.indexOf(second) < packages.indexOf(first));
            assertTrue(packages.indexOf(first) < packages.indexOf(added));
            ui(() -> {
                boolean seenUnchecked = false;
                for (String pkg : packages) {
                    if (adapter.homePosition(pkg) < 0) seenUnchecked = true;
                    else assertFalse("Checked cards must precede every unchecked card", seenUnchecked);
                }
                RecyclerView.ViewHolder firstCard = tiles.findViewHolderForAdapterPosition(0);
                RecyclerView.ViewHolder secondCard = tiles.findViewHolderForAdapterPosition(1);
                assertNotNull(firstCard);
                assertNotNull(secondCard);
                assertTrue(firstCard.itemView.getLeft() < secondCard.itemView.getLeft());
                return null;
            });
            focusLibraryPackage(library, added);
            ui(() -> {
                assertTrue(library.popup.getContentView().findFocus().performClick());
                assertTrue("The checked shortcut was persisted", LibraryApps.load(context).contains(added));
                return null;
            });
            await("checked shortcut added", () -> adapter.homePosition(added) >= 0);
            await("focus held in place", () -> !tiles.hasPendingAdapterUpdates()
                    && focusedLibraryCardFits(tiles, library.popup.getContentView(), null));
            assertSame(tiles, ui(() -> catalogField.get(library)));
            focusLibraryPackage(library, added);
            ui(() -> {
                assertTrue(library.popup.getContentView().findFocus().performClick());
                assertTrue("The unchecked shortcut was persisted", LibraryApps.loadRemoved(context).contains(added));
                return null;
            });
            await("unchecked shortcut removed and focus remains inside the Library", () -> adapter.homePosition(added) < 0
                    && !tiles.hasPendingAdapterUpdates() && focusedLibraryCardFits(tiles, library.popup.getContentView(), null));
            assertEquals(packages, catalogPackages(library));
        } finally {
            closeLibrary();
            Files.deleteIfExists(addedFile.toPath());
            Files.deleteIfExists(removedFile.toPath());
        }
    }

    private boolean focusedLibraryCardFits(RecyclerView tiles, View panel, String label) {
        View focused = panel.findFocus();
        if (focused == null || focused.getParent() != tiles
                || label != null && !label.contentEquals(focused.getContentDescription())) return false;
        return focused.getLeft() >= tiles.getPaddingLeft()
                && focused.getRight() <= tiles.getWidth() - tiles.getPaddingRight();
    }

    private List<String> catalogPackages(AppLibraryDialog library) throws Exception {
        Field field = AppLibraryDialog.class.getDeclaredField("apps");
        field.setAccessible(true);
        return ui(() -> {
            List<String> packages = new ArrayList<>();
            for (Object app : (List<?>) field.get(library)) {
                packages.add(((ResolveInfo) app).activityInfo.packageName);
            }
            return packages;
        });
    }

    @Test public void aTileLaunchSubmitsBlackBeforeDispatchingTheApp() throws Exception {
        startWithGrid(4, 4);
        int position = ui(() -> adapter.homePosition(GRID_FIXTURES.get(0)));
        assertTrue(position >= 0);
        await("Fictional tile is ready", () -> card(position) != null && home.tilesReady());
        android.app.Instrumentation.ActivityMonitor monitor = instrumentation.addMonitor(
                "android.app.Activity", new android.app.Instrumentation.ActivityResult(0, null), true);
        try {
            ui(() -> {
                assertTrue(card(position).requestFocus());
                assertTrue(card(position).performClick());
                assertEquals(0, monitor.getHits());
                return null;
            });
            await("launch dispatched exactly once after black", () -> monitor.getHits() == 1);
            ui(() -> {
                View shade = (View) field("launchShade");
                assertNotNull(shade);
                assertEquals(1f, shade.getAlpha(), .001f);
                assertTrue(card(position).performClick());
                assertEquals(1, monitor.getHits());
                return null;
            });
            Bitmap frame = windowCopy(ui(() -> new Rect(0, 0, decor().getWidth(), decor().getHeight())));
            try {
                for (int y = 30; y < frame.getHeight() - 30; y += 80) {
                    for (int x = 30; x < frame.getWidth() - 30; x += 80) {
                        assertEquals(Color.BLACK, frame.getPixel(x, y));
                    }
                }
            } finally {
                frame.recycle();
            }
        } finally {
            instrumentation.removeMonitor(monitor);
        }
    }

    @Test public void gridButtonShowsFocusWithoutAnUnfocusedPlate() throws Exception {
        ui(() -> {
            android.widget.TextView button = home.findViewById(R.id.btnLibraryTop);
            assertTrue(card(0).requestFocus());
            Bitmap plate = Bitmap.createBitmap(button.getWidth(), button.getHeight(), Bitmap.Config.ARGB_8888);
            try {
                button.getBackground().draw(new Canvas(plate));
                assertEquals(Color.TRANSPARENT, plate.getPixel(plate.getWidth() / 2, plate.getHeight() / 2));
                assertEquals(Color.WHITE, button.getCompoundDrawableTintList().getColorForState(button.getDrawableState(), 0));
                assertTrue(button.requestFocus());
                button.getBackground().draw(new Canvas(plate));
                assertEquals(Color.WHITE, plate.getPixel(plate.getWidth() / 2, plate.getHeight() / 2));
                assertEquals(Color.BLACK, button.getCompoundDrawableTintList().getColorForState(button.getDrawableState(), 0));
            } finally {
                plate.recycle();
            }
            return null;
        });
    }

    private void focusLibraryPackage(AppLibraryDialog library, String pkg) throws Exception {
        Field apps = AppLibraryDialog.class.getDeclaredField("apps");
        apps.setAccessible(true);
        Field catalog = AppLibraryDialog.class.getDeclaredField("catalog");
        catalog.setAccessible(true);
        int position = ui(() -> {
            List<?> entries = (List<?>) apps.get(library);
            for (int i = 0; i < entries.size(); i++) {
                if (((ResolveInfo) entries.get(i)).activityInfo.packageName.equals(pkg)) return i;
            }
            return -1;
        });
        assertTrue("Package is in Library: " + pkg, position >= 0);
        RecyclerView cards = ui(() -> (RecyclerView) catalog.get(library));
        ui(() -> {
            ((androidx.recyclerview.widget.LinearLayoutManager) cards.getLayoutManager())
                    .scrollToPositionWithOffset(position, 0);
            return null;
        });
        await("expected library card has focus and art", () -> {
            RecyclerView.ViewHolder row = cards.findViewHolderForAdapterPosition(position);
            if (row == null || !row.itemView.requestFocus()) return false;
            ImageView icon = row.itemView.findViewById(R.id.icon);
            return row.itemView.hasFocus() && icon.getDrawable() != null && !cards.hasPendingAdapterUpdates();
        });
    }

    private void closeLibrary() throws Exception {
        instrumentation.sendKeyDownUpSync(KEYCODE_BACK);
        await("Library exits to focused Home control", () -> home.hasWindowFocus()
                && field("appLibrary") == null && home.findViewById(R.id.btnLibraryTop).isFocused());
    }

    private void captureLibrary() throws Exception {
        AppLibraryDialog library = openLibrary();
        String selected;
        try {
            selected = ui(() -> {
                Field selectedPackage = AppLibraryDialog.class.getDeclaredField("selectedPackage");
                selectedPackage.setAccessible(true);
                String pkg = (String) selectedPackage.get(library);
                assertNotNull(pkg);
                return pkg;
            });
        } finally {
            closeLibrary();
        }
        ui(() -> { seedTiles(selected); return null; });
        await("Home membership for one real catalog entry", () -> adapter.homePosition(selected) >= 0
                && !grid.hasPendingAdapterUpdates());
        AppLibraryDialog checked = openLibrary();
        try {
            focusLibraryPackage(checked, selected);
            Rect[] bounds = ui(() -> {
                View row = checked.popup.getContentView().findFocus();
                ImageView icon = row.findViewById(R.id.icon);
                TextView title = row.findViewById(R.id.title), footer = row.findViewById(R.id.status);
                assertTrue(row.isFocused());
                assertTrue(row.getClipToOutline());
                assertTrue(icon.getClipToOutline());
                assertTrue(title.length() > 0);
                assertEquals(1, title.getLineCount());
                assertEquals(Math.round(80 * icon.getResources().getDisplayMetrics().density), icon.getWidth());
                assertEquals(icon.getWidth(), icon.getHeight());
                assertEquals(row.getHeight(), footer.getBottom());
                assertEquals(View.VISIBLE, footer.getVisibility());
                assertEquals(home.getString(R.string.library_on_home), footer.getText().toString());
                assertEquals(0xFF146C43, ((android.graphics.drawable.ColorDrawable) footer.getBackground()).getColor());
                RecyclerView catalog = (RecyclerView) row.getParent();
                int visibleFooters = 0;
                for (int i = 0; i < catalog.getChildCount(); i++) {
                    View status = catalog.getChildAt(i).findViewById(R.id.status);
                    if (status.getVisibility() == View.VISIBLE) visibleFooters++;
                }
                assertEquals(1, visibleFooters);
                return new Rect[]{screenBounds(icon), screenBounds(footer)};
            });
            Rect icon = bounds[0], footer = bounds[1];
            Bitmap screenshot = libraryFrame(footer);
            try {
                evidence("home-hd-library.png", screenshot);
                int green = screenshot.getPixel(footer.left + footer.width() / 4,
                        footer.top + footer.height() / 4);
                assertTrue("The captured footer must be green",
                        Color.green(green) > Color.red(green) + 35 && Color.green(green) > Color.blue(green) + 20);
                float textLight = 0f;
                Rect textInk = new Rect();
                for (int y = footer.top + 3; y < footer.bottom - 3; y++) {
                    for (int x = footer.left + footer.width() / 4; x < footer.right - footer.width() / 4; x++) {
                        int pixel = screenshot.getPixel(x, y);
                        textLight = Math.max(textLight, Color.luminance(pixel));
                        if (Color.red(pixel) >= 220) textInk.union(x, y, x + 1, y + 1);
                    }
                }
                assertFalse(textInk.isEmpty());
                assertEquals("Footer text horizontal center", footer.exactCenterX(), textInk.exactCenterX(), 3f);
                assertEquals("Footer text vertical center", footer.exactCenterY(), textInk.exactCenterY(), 4f);
                double contrast = (textLight + .05) / (Color.luminance(green) + .05);
                status("Library composed footer contrast=" + contrast + " RGB=" + Integer.toHexString(green));
                assertTrue("Footer text contrast", contrast >= 4.5);
                int surrounding = screenshot.getPixel(icon.left - 1, icon.top);
                assertTrue("Rounded icon must leave the card visible at its outer corner",
                        colorDistance(screenshot.getPixel(icon.left, icon.top), surrounding) <= 3);
            } finally {
                screenshot.recycle();
            }
        } finally {
            closeLibrary();
        }
    }

    private Bitmap libraryFrame(Rect footer) throws Exception {
        int x = footer.left + footer.width() / 4, y = footer.top + footer.height() / 4;
        long deadline = SystemClock.uptimeMillis() + 5000;
        do {
            Bitmap frame = instrumentation.getUiAutomation().takeScreenshot();
            assertNotNull(frame);
            // Wait for the completed fade at the compositor, not just the View's animated property.
            if (colorDistance(frame.getPixel(x, y), 0xFF146C43) <= 3) return frame;
            frame.recycle();
            SystemClock.sleep(32);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError("Compositor never showed the settled Library footer");
    }

    private static Rect screenBounds(View view) {
        int[] point = new int[2];
        view.getLocationOnScreen(point);
        return new Rect(point[0], point[1], point[0] + view.getWidth(), point[1] + view.getHeight());
    }

    private static int colorDistance(int a, int b) {
        return Math.abs(Color.red(a) - Color.red(b)) + Math.abs(Color.green(a) - Color.green(b))
                + Math.abs(Color.blue(a) - Color.blue(b));
    }

    private final class HomeSurface implements SurfaceHolder.Callback {
        final SurfaceView view;
        final Bitmap mark;
        int width, height;
        boolean destroyed;

        HomeSurface(FrameLayout root, Bitmap mark) {
            this.mark = mark;
            view = new SurfaceView(home);
            view.setZOrderOnTop(true);
            view.setFocusable(false);
            view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            view.getHolder().setFormat(PixelFormat.OPAQUE);
            view.getHolder().addCallback(this);
            view.getHolder().setSizeFromLayout();
            root.addView(view, new FrameLayout.LayoutParams(-1, -1));
        }

        @Override public void surfaceCreated(SurfaceHolder holder) { destroyed = false; }
        @Override public void surfaceDestroyed(SurfaceHolder holder) { destroyed = true; }
        @Override public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) {
            width = w;
            height = h;
        }

        void capture(String phase, int w, int h, int marker) throws Exception {
            String name = "home-hd-surface-" + phase;
            try {
                await(name + " callback", () -> !destroyed && width == w && height == h);
            } finally {
                ui(() -> {
                    status(name + " requested=" + w + "x" + h + " callback=" + width + "x" + height
                            + " holder=" + view.getHolder().getSurfaceFrame() + " view=" + view.getWidth()
                            + "x" + view.getHeight() + " window=" + decor().getWidth() + "x" + decor().getHeight()
                            + " mode=" + home.getDisplay().getMode());
                    return null;
                });
            }
            Rect chart = centeredChart(0, 0, w, h);
            Rect icon = new Rect(chart);
            icon.offset(CHART_SIZE + 64, 0);
            Bitmap rawChart;
            long end = SystemClock.uptimeMillis() + 5000;
            do {
                ui(() -> {
                    SurfaceHolder holder = view.getHolder();
                    assertEquals(w, holder.getSurfaceFrame().width());
                    assertEquals(h, holder.getSurfaceFrame().height());
                    Canvas canvas = holder.lockHardwareCanvas();
                    assertNotNull(canvas);
                    try {
                        assertEquals(w, canvas.getWidth());
                        assertEquals(h, canvas.getHeight());
                        canvas.drawColor(Color.BLACK);
                        canvas.drawBitmap(mark, null, icon, null);
                        canvas.translate(chart.left, chart.top);
                        drawChart(canvas, marker);
                    } finally {
                        holder.unlockCanvasAndPost(canvas);
                    }
                    return null;
                });
                rawChart = surfaceCopy(view, chart);
                if (rawChart.getPixel(200, 32) == marker || SystemClock.uptimeMillis() >= end) break;
                rawChart.recycle();
                Thread.sleep(40);
            } while (true);
            status(name + " locked=" + w + "x" + h);
            try {
                evidence(name + "-raw-chart.png", rawChart);
                checkChart(rawChart, marker, 1, phase + "-raw");
            } finally {
                rawChart.recycle();
            }
            Bitmap rawMark = surfaceCopy(view, icon);
            try {
                evidence(name + "-raw-youtube.png", rawMark);
                assertTrue("Raw YouTube mark must equal its 256px source", mark.sameAs(rawMark));
            } finally {
                rawMark.recycle();
            }
            Rect[] projected = ui(() -> {
                assertEquals(1920, view.getWidth());
                assertEquals(1080, view.getHeight());
                int[] xy = new int[2];
                view.getLocationOnScreen(xy);
                return new Rect[]{project(chart, xy, view, w, h), project(icon, xy, view, w, h)};
            });
            int reduction = w / 1920;
            assertEquals(CHART_SIZE / reduction, projected[1].width());
            assertEquals(CHART_SIZE / reduction, projected[1].height());
            status(name + " chartDestination=" + projected[0] + " markDestination=" + projected[1]);
            Bitmap composite = screenshotWithMarker(projected[0], marker, reduction);
            try {
                homeLayers(name, true);
                evidence(name + "-composite.png", composite);
                Bitmap crop = Bitmap.createBitmap(composite, projected[0].left, projected[0].top,
                        projected[0].width(), projected[0].height());
                try {
                    evidence(name + "-composite-chart.png", crop);
                    checkChart(crop, marker, reduction, phase + "-composite");
                } finally {
                    crop.recycle();
                }
                Rect m = projected[1];
                Bitmap projectedMark = Bitmap.createBitmap(composite, m.left, m.top, m.width(), m.height());
                Bitmap reference = Bitmap.createScaledBitmap(mark, m.width(), m.height(), true);
                try {
                    evidence(name + "-composite-youtube.png", projectedMark);
                    assertEquals(0xFFFF0000, projectedMark.getPixel(1, 1));
                    assertEquals(Color.BLACK, composite.getPixel(m.left - 1, m.top + 2));
                    assertEquals(Color.BLACK, composite.getPixel(m.right, m.top + 2));
                    assertEquals(Color.BLACK, composite.getPixel(m.left + 2, m.top - 1));
                    assertEquals(Color.BLACK, composite.getPixel(m.left + 2, m.bottom));
                    assertTrue("Projected YouTube mark differs from its same-size reference",
                            meanRgbDifference(projectedMark, reference, 0) < 4);
                } finally {
                    projectedMark.recycle();
                    if (reference != mark) reference.recycle();
                }
            } finally {
                composite.recycle();
            }
        }
    }

    private static Rect centeredChart(int x, int y, int w, int h) {
        int left = x + (w - CHART_SIZE) / 2, top = y + (h - CHART_SIZE) / 2;
        return new Rect(left, top, left + CHART_SIZE, top + CHART_SIZE);
    }

    private static Rect project(Rect src, int[] xy, View view, int w, int h) {
        float sx = (float) view.getWidth() / w, sy = (float) view.getHeight() / h;
        return new Rect(xy[0] + Math.round(src.left * sx), xy[1] + Math.round(src.top * sy),
                xy[0] + Math.round(src.right * sx), xy[1] + Math.round(src.bottom * sy));
    }

    private static void drawChart(Canvas canvas, int marker) {
        Paint p = new Paint();
        p.setColor(Color.WHITE);
        for (int band = 0; band < 3; band++) {
            int size = 1 << band, y = 16 + 64 * band;
            for (int offset = 0; offset < 48; offset += size * 2) {
                canvas.drawRect(16 + offset, y, 16 + offset + size, y + 48, p);
                canvas.drawRect(96, y + offset, 144, y + offset + size, p);
            }
        }
        canvas.drawLine(172, 72, 238, 150, p);
        p.setStyle(Paint.Style.STROKE);
        canvas.drawCircle(204, 190, 28, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(marker);
        canvas.drawRect(176, 16, 240, 48, p);
    }

    private void checkChart(Bitmap sample, int marker, int reduction, String phase) {
        assertEquals(CHART_SIZE / reduction, sample.getWidth());
        assertEquals(CHART_SIZE / reduction, sample.getHeight());
        assertEquals("Stale chart " + phase, marker, sample.getPixel(200 / reduction, 32 / reduction));
        for (int band = 0; band < 3; band++) {
            for (boolean vertical : new boolean[]{true, false}) {
                int y = 16 + 64 * band, count = 48 / reduction, stripe = (1 << band) / reduction;
                int[] sum = new int[2];
                int dark = 255, bright = 0;
                for (int n = 0; n < count; n++) {
                    int x = vertical ? 16 / reduction + n : 120 / reduction;
                    int row = vertical ? (y + 24) / reduction : y / reduction + n;
                    int level = Color.red(sample.getPixel(x, row));
                    dark = Math.min(dark, level);
                    bright = Math.max(bright, level);
                    int phaseIndex = n / Math.max(1, stripe) % 2;
                    sum[phaseIndex] += level;
                    if (stripe > 0) assertTrue("Incorrect chart position/phase " + phase + " band=" + band
                            + " vertical=" + vertical + " sample=" + n, phaseIndex == 0 ? level >= 175 : level <= 80);
                }
                int contrast = (sum[0] - sum[1]) * 2 / count;
                status(phase + " sourceStripe=" + (1 << band) + " vertical=" + vertical
                        + " samples=" + count + " contrast=" + contrast + " min=" + dark + " max=" + bright
                        + (stripe == 0 ? (bright - dark < 40 ? " collapsed" : " aliased; not native") : ""));
                if (stripe > 0) {
                    assertTrue("Chart contrast " + phase, contrast >= (reduction == 1 ? 200 : 150));
                }
            }
        }
    }

    private Bitmap screenshotWithMarker(Rect area, int marker, int reduction) {
        long end = SystemClock.uptimeMillis() + 5000;
        do {
            Bitmap screenshot = instrumentation.getUiAutomation().takeScreenshot();
            assertNotNull(screenshot);
            if (screenshot.getPixel(area.left + 200 / reduction, area.top + 32 / reduction) == marker) {
                return screenshot;
            }
            screenshot.recycle();
        } while (SystemClock.uptimeMillis() < end);
        throw new AssertionError("Composite never presented chart marker " + Integer.toHexString(marker));
    }

    private interface CopyRequest {
        void copy(Bitmap dest, PixelCopy.OnPixelCopyFinishedListener done, Handler handler);
    }

    private static Bitmap pixelCopy(int width, int height, CopyRequest request) throws InterruptedException {
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        CountDownLatch finished = new CountDownLatch(1);
        AtomicInteger result = new AtomicInteger(-1);
        boolean completed = false;
        try {
            request.copy(bitmap, code -> { result.set(code); finished.countDown(); },
                    new Handler(Looper.getMainLooper()));
            assertTrue("PixelCopy timed out", finished.await(5, TimeUnit.SECONDS));
            assertEquals("PixelCopy result", PixelCopy.SUCCESS, result.get());
            completed = true;
            return bitmap;
        } finally {
            if (!completed && finished.getCount() == 0) bitmap.recycle();
        }
    }

    private Bitmap surfaceCopy(SurfaceView source, Rect area) throws InterruptedException {
        return pixelCopy(area.width(), area.height(),
                (dest, done, handler) -> PixelCopy.request(source, area, dest, done, handler));
    }

    private static boolean whiteNear(Bitmap image, int x, int y, int radius) {
        for (int j = y - radius; j <= y + radius; j++) {
            for (int i = x - radius; i <= x + radius; i++) {
                if (Color.green(image.getPixel(i, j)) >= 224) return true;
            }
        }
        return false;
    }

    private Bitmap windowCopy(Rect area) throws InterruptedException {
        return pixelCopy(area.width(), area.height(),
                (dest, done, handler) -> PixelCopy.request(home.getWindow(), area, dest, done, handler));
    }

    private View decor() { return home.getWindow().getDecorView(); }

    private void evidence(String filename, Bitmap bitmap) throws Exception {
        try (FileOutputStream out = new FileOutputStream(
                new File(instrumentation.getTargetContext().getCacheDir(), filename))) {
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out));
        }
    }

    private void homeLayers(String phase, boolean surfaceOnly) throws java.io.IOException {
        try (var input = new android.os.ParcelFileDescriptor.AutoCloseInputStream(
                     instrumentation.getUiAutomation().executeShellCommand("dumpsys SurfaceFlinger"));
             var source = new java.io.BufferedReader(new java.io.InputStreamReader(input))) {
            int remaining = 0;
            int reported = 0;
            String line;
            while (reported < 24 && (line = source.readLine()) != null) {
                if (line.contains("MainActivity") && (!surfaceOnly || line.contains("SurfaceView"))) remaining = 7;
                if (remaining > 0) {
                    if (line.contains("MainActivity") || line.contains("activeBuffer=") || line.contains("|")) {
                        status(phase + " compositor: " + line.trim());
                        reported++;
                    }
                    remaining--;
                }
            }
        }
    }

    private void status(String detail) {
        Bundle data = new Bundle();
        data.putString("stream", "\n" + detail + "\n");
        instrumentation.sendStatus(0, data);
    }

    private void confirm(View row, int code) throws Exception {
        ui(() -> {
            KeyEvent down = key(SystemClock.uptimeMillis(), ACTION_DOWN, code, 1);
            send(row, down, changeAction(down, ACTION_UP));
            return null;
        });
    }

    @Test public void ordinaryClickOnTileMenuStillPicksUpThatTile() throws Exception {
        View move = openHeld(0, R.string.tile_move);
        ui(() -> {
            assertTrue(move.performClick());
            assertNull(field("openPopup"));
            assertEquals(adapter.keyAt(0), field("movingKey"));
            assertEquals(true, field("reordering"));
            press(KEYCODE_BACK, false);
            return null;
        });
    }
}
