package com.gathin.tvhome;

import android.os.Handler;
import android.os.Looper;
import android.view.View;

import java.util.Random;

/** Moves the clock periodically on black to avoid burn-in. */
final class ClockScene {

    private static final long MOVE_MS = 60_000L;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Random random = new Random();
    private final View content;
    private final ClockRefresh clockRefresh;
    private final Runnable enter = () -> showClock();

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            moveClock();
            handler.postDelayed(this, MOVE_MS);
        }
    };

    /** root is the inflated dream_clock layout. */
    ClockScene(View root) {
        content = root.findViewById(R.id.dreamContent);
        clockRefresh = new ClockRefresh(content);
    }

    void start() {
        content.setAlpha(Motion.enabled(true) ? 0f : 1f);
        content.post(enter);
        handler.removeCallbacks(tick);
        handler.postDelayed(tick, MOVE_MS);
        clockRefresh.start();
    }

    void stop() {
        content.removeCallbacks(enter);
        handler.removeCallbacks(tick);
        clockRefresh.stop();
        content.animate().cancel();
    }

    private void showClock() {
        placeClock();
        if (Motion.enabled(true)) content.animate().alpha(1f).setDuration(1200).start();
        else content.setAlpha(1f);
    }

    private void moveClock() {
        if (Motion.enabled(true)) {
            content.animate().alpha(0f).setDuration(900).withLayer().withEndAction(this::showClock).start();
        } else {
            showClock();
        }
    }

    /** A random spot that keeps the whole clock on screen, on a black screen. */
    private void placeClock() {
        View parent = (View) content.getParent();
        int maxX = Math.max(0, parent.getWidth() - content.getWidth());
        int maxY = Math.max(0, parent.getHeight() - content.getHeight());
        float x = maxX * (0.1f + 0.8f * random.nextFloat());
        float y = maxY * (0.1f + 0.8f * random.nextFloat());
        content.setX(x);
        content.setY(y);
    }
}
