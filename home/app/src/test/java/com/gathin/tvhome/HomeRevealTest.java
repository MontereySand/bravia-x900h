package com.gathin.tvhome;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class HomeRevealTest {

    @Test
    public void twoMatchingCompleteFramesRevealOnlyOnce() {
        HomeReveal reveal = new HomeReveal();
        assertFalse(reveal.ready(true, true));
        assertFalse(reveal.ready(true, true));
        reveal.begin();
        assertFalse(reveal.ready(false, false));
        assertFalse(reveal.ready(true, true));
        assertTrue(reveal.ready(true, true));
        assertFalse(reveal.ready(true, true));
        assertFalse(reveal.ready(true, true));
    }

    @Test
    public void layoutInProgressBreaksThePairAndChangedGeometryStartsANewPair() {
        HomeReveal reveal = new HomeReveal();
        reveal.begin();
        assertFalse(reveal.ready(true, false));
        assertFalse(reveal.ready(false, true));
        assertFalse(reveal.ready(true, true));
        assertFalse(reveal.ready(true, false));
        assertTrue(reveal.ready(true, true));
    }

    @Test
    public void hiddenHomeIgnoresLateFramesAndNeedsTwoFreshOnesOnReturn() {
        HomeReveal reveal = new HomeReveal();
        reveal.begin();
        assertFalse(reveal.ready(true, false));
        reveal.cancel();
        assertFalse(reveal.ready(true, true));
        assertFalse(reveal.ready(true, true));
        reveal.begin();
        assertFalse(reveal.ready(true, true));
        assertTrue(reveal.ready(true, true));
    }
}
