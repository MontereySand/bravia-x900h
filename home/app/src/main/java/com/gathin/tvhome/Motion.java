package com.gathin.tvhome;

import android.animation.ValueAnimator;
import android.app.ActivityOptions;
import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.view.animation.Interpolator;

import androidx.recyclerview.widget.RecyclerView;

final class Motion {
    static final int REDUCED_MS = 65;
    static final int FOCUS_MS = 100;
    static final int FADE_MS = 120;
    static final Interpolator LINEAR = fraction -> fraction;

    private Motion() {
    }

    static boolean enabled(boolean animations) {
        return animations && ValueAnimator.areAnimatorsEnabled();
    }

    static void fade(View view, float alpha, boolean animate) {
        view.animate().cancel();
        if (enabled(animate) && view.getAlpha() != alpha) {
            view.animate().alpha(alpha).setInterpolator(LINEAR).setDuration(FADE_MS).start();
        } else view.setAlpha(alpha);
    }

    static void unfold(View panel, float pivot, float offset, boolean animate) {
        if (!enabled(animate)) return;
        panel.setAlpha(0f);
        panel.setPivotY(pivot);
        panel.setScaleY(0.92f);
        panel.setTranslationY(offset);
        panel.animate().alpha(1f).scaleY(1f).translationY(0f)
                .setInterpolator(LINEAR).setDuration(FADE_MS).start();
    }

    static void scroll(RecyclerView list, int dx, int dy, boolean animate) {
        list.stopScroll();
        if (enabled(animate)) list.smoothScrollBy(dx, dy, LINEAR, FOCUS_MS);
        else list.scrollBy(dx, dy);
    }

    static void launch(Context context, Intent intent, boolean animate) {
        if (enabled(animate)) {
            context.startActivity(intent, ActivityOptions.makeCustomAnimation(context,
                    R.anim.app_open_enter, R.anim.app_open_exit).toBundle());
        } else context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION));
    }

    // Scrolling moves both endpoints equally without restarting the focus animation.
    static final class Axis {
        private float start, end;

        void retarget(float current, float target) {
            start = current;
            end = target;
        }

        void scroll(int distance) {
            start -= distance;
            end -= distance;
        }

        float at(float fraction) {
            return fraction == 1f ? end : start + (end - start) * fraction;
        }
    }

    static final class Highlight {
        private final View view;
        private final Axis x = new Axis(), y = new Axis();
        private final ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);

        Highlight(View view, boolean reduced) {
            this.view = view;
            animator.setInterpolator(LINEAR);
            animator.setDuration(reduced ? REDUCED_MS : FOCUS_MS);
            animator.addUpdateListener(frame -> {
                view.setTranslationX(x.at(frame.getAnimatedFraction()));
                view.setTranslationY(y.at(frame.getAnimatedFraction()));
            });
        }

        void move(float left, float top, boolean animate) {
            animator.cancel();
            x.retarget(view.getTranslationX(), left);
            y.retarget(view.getTranslationY(), top);
            if (enabled(animate) && (view.getTranslationX() != left || view.getTranslationY() != top)) {
                // A reversal before the next frame can inherit the cancelled animator's seek.
                animator.setCurrentFraction(0f);
                animator.start();
            } else {
                view.setTranslationX(left);
                view.setTranslationY(top);
            }
        }

        void scroll(int dx, int dy) {
            x.scroll(dx);
            y.scroll(dy);
            view.setTranslationX(view.getTranslationX() - dx);
            view.setTranslationY(view.getTranslationY() - dy);
        }

        void hide() {
            animator.cancel();
            view.animate().cancel();
            view.setAlpha(0f);
        }
    }
}
