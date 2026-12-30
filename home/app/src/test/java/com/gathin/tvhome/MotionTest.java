package com.gathin.tvhome;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class MotionTest {
    @Test public void reversingDuringScrollContinuesFromTheDisplayedPosition() {
        Motion.Axis axis = new Motion.Axis();
        axis.retarget(20f, 420f);
        assertEquals(120f, axis.at(Motion.LINEAR.getInterpolation(.25f)), 0f);
        axis.scroll(40);
        assertEquals(80f, axis.at(.25f), 0f);
        assertEquals(180f, axis.at(.5f), 0f);
        axis.retarget(axis.at(.5f), -20f);
        for (int i = 0; i <= 4; i++) {
            assertEquals(180f - i * 50f, axis.at(Motion.LINEAR.getInterpolation(i / 4f)), 0f);
        }
        axis.scroll(-40);
        assertEquals(20f, axis.at(1f), 0f);
    }

    @Test public void reducedAnimationsLastAtMost100ms() {
        assertTrue(Motion.REDUCED_MS < Motion.FOCUS_MS && Motion.REDUCED_MS <= 100);
    }
}
