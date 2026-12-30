package com.gathin.tvhome;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class ThemeFilesTest {
    @Test public void themeFilesAreAllowed() {
        assertEquals("config.json", ThemeFiles.path(Collections.singletonList("config.json")));
        assertEquals("theme_revision", ThemeFiles.path(Collections.singletonList("theme_revision")));
    }

    @Test public void validSavedLayoutWinsOverThemeChanges() {
        assertEquals(4, Config.columns(4, 5));
        assertEquals(5, Config.columns(5, 4));
        assertEquals(5, Config.columns(7, 5));
        assertEquals(4, Config.columns(6, 4));
        assertEquals(4, Config.columns(0, null));
        assertEquals(4, Config.columns(0, 6));
        assertEquals(4, Config.columns(0, 7));
        assertEquals(4, Config.columns(0, "5"));
        assertEquals(4, Config.columns(0, 5.5));
    }

    @Test public void oldWallpaperPathsAreRefused() {
        assertNull(ThemeFiles.path(Collections.singletonList("wallpaper.jpg")));
        assertNull(ThemeFiles.path(Collections.singletonList("wallpapers")));
        assertNull(ThemeFiles.path(Arrays.asList("wallpapers", "dusk.jpg")));
        assertNull(ThemeFiles.path(Arrays.asList("wallpapers", "Night_2.WEBP")));
        assertNull(ThemeFiles.path(Arrays.asList("wallpapers", "captions.txt")));
    }

    @Test public void anythingElseIsRefused() {
        assertNull(ThemeFiles.path(null));
        assertNull(ThemeFiles.path(Collections.emptyList()));
        assertNull(ThemeFiles.path(Collections.singletonList("cards.json")));
        assertNull(ThemeFiles.path(Collections.singletonList("..")));
        assertNull(ThemeFiles.path(Arrays.asList("..", "config.json")));
        assertNull(ThemeFiles.path(Arrays.asList("wallpapers", "..")));
        assertNull(ThemeFiles.path(Arrays.asList("wallpapers", "run.sh")));
        assertNull(ThemeFiles.path(Arrays.asList("wallpapers", "a b.jpg")));
        assertNull(ThemeFiles.path(Arrays.asList("wallpapers", "../config.jpg")));
        assertNull(ThemeFiles.path(Arrays.asList("wallpapers", ".jpg")));
        assertNull(ThemeFiles.path(Arrays.asList("other", "dusk.jpg")));
        assertNull(ThemeFiles.path(Arrays.asList("wallpapers", "sub", "dusk.jpg")));
    }

}
