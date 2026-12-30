package com.gathin.tvhome;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class TileFitTest {
    private static void assertTile(int window, int density, int columns,
                                   int restW, int restH, int focusW, int focusH) {
        int inner = window - 2 * (56 + 10) * density;
        int w = AppAdapter.tileWidthPx(inner, columns, density);
        int h = AppAdapter.tileHeightPx(w);
        assertEquals(restW, w);
        assertEquals(restH, h);
        assertEquals(focusW, AppAdapter.focusPixels(w));
        assertEquals(focusH, AppAdapter.focusPixels(h));
    }

    @Test public void widthsAndFocusCapsFollowTheActualWindowAndColumns() {
        assertTile(1920, 2, 4, 354, 199, 390, 219);
        assertTile(1920, 2, 5, 279, 157, 307, 173);
        assertTile(3840, 4, 4, 709, 398, 780, 438);
        assertTile(3840, 4, 5, 558, 313, 614, 345);
    }

    @Test public void oddRemainderDoesNotWidenArtworkBeyondTheNarrowestCell() {
        assertTile(1923, 2, 4, 354, 199, 390, 219);
    }

    @Test public void cropSamplingKeepsEnoughPixelsInTheShortAxis() {
        assertEquals(2, AppAdapter.artSample(2200, 470, 390, 219, true));
        assertEquals(1, AppAdapter.artSample(640, 360, 780, 438, true));
        assertEquals(4, AppAdapter.artSample(420, 240, 100, 100, false));
    }
}
