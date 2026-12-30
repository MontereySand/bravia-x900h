package com.gathin.tvhome;

import org.junit.Test;
import java.text.Collator;
import java.util.Locale;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import static org.junit.Assert.*;

public class LibraryAppsTest {
    @Test public void checkedAppsComeFirstInHomeOrderThenUncheckedThirdPartyGoogleAndSony() {
        Collator alphabet = Collator.getInstance(Locale.ENGLISH);
        assertTrue(LibraryApps.compareCatalog(-1, "Play Store", "com.android.vending",
                -1, "Eco Dashboard", "com.sony.dtv.ecodashboard", alphabet) < 0);
        assertTrue(LibraryApps.compareCatalog(-1, "Zeta", "pkg.zeta",
                -1, "Alpha", "dev.tvworkbench.remote", alphabet) < 0);
        assertTrue(LibraryApps.compareCatalog(0, "Alpha", "pkg.alpha",
                -1, "Play Store", "com.android.vending", alphabet) < 0);
        assertTrue(LibraryApps.compareCatalog(0, "Zeta", "pkg.zeta",
                5, "Alpha", "pkg.alpha", alphabet) < 0);
        assertTrue(LibraryApps.compareCatalog(-1, "Alpha", "pkg.alpha",
                -1, "Zeta", "pkg.zeta", alphabet) < 0);
    }

    @Test public void curatedNamesOverrideOnlyTheMatchingApps() {
        assertEquals("Notifications", LibraryApps.catalogLabel("BRAVIA Notifications", "com.sony.dtv.notificationcenter"));
        assertEquals("Peacock", LibraryApps.catalogLabel("Peacock TV", "com.peacocktv.peacockandroid"));
        assertEquals("STBemu", LibraryApps.catalogLabel("StbEmu (Free)", "com.mvas.stb.emu.free"));
        assertEquals("STBemu", LibraryApps.catalogLabel("StbEmu (Pro)", "com.mvas.stb.emu.pro"));
        assertEquals("BRAVIA Notifications", LibraryApps.displayLabel("BRAVIA Notifications", "pkg.notifications"));
        assertEquals("Peacock TV", LibraryApps.displayLabel("Peacock TV", "pkg.peacock"));
        assertEquals("StbEmu", LibraryApps.displayLabel("StbEmu", "pkg.stb"));
    }

    @Test public void ahaUsesTheSameLowercaseNameInHomeAndLibrary() {
        assertEquals("aha", LibraryApps.displayLabel("AHA Movies", "ahaflix.tv"));
        assertEquals("aha", LibraryApps.catalogLabel("aha – Local Entertainment", "ahaflix.tv"));
        assertEquals("AHA Movies", LibraryApps.displayLabel("AHA Movies", "other.app"));
    }

    @Test public void onlyPositiveCompleteRowsLockTheColumnChoice() {
        for (int count : new int[]{4, 8, 12, 16, 24}) {
            assertEquals(4, LibraryApps.lockedColumns(count, 5));
        }
        for (int count : new int[]{5, 10, 15, 25, 30}) {
            assertEquals(5, LibraryApps.lockedColumns(count, 4));
        }
        for (int count : new int[]{0, 1, 2, 3, 6, 7, 9, 11, 13, 19, 21}) {
            assertEquals(0, LibraryApps.lockedColumns(count, 4));
            assertEquals(0, LibraryApps.lockedColumns(count, 5));
        }
        for (int count : new int[]{20, 40}) {
            assertEquals(4, LibraryApps.lockedColumns(count, 4));
            assertEquals(5, LibraryApps.lockedColumns(count, 5));
        }
    }

    @Test public void libraryLabelDistinguishesAndroidServiceFromTvRemote() {
        assertEquals("Android Remote", LibraryApps.catalogLabel("Android TV Remote Service",
                "com.google.android.tv.remote.service"));
        assertEquals("TV Remote", LibraryApps.catalogLabel("TV Remote", "dev.tvworkbench.remote"));
    }

    @Test public void themeAndTvDefaultsStayInPlaceUntilTheOwnerChoosesAnApp() {
        assertTrue(LibraryApps.visible(true, false, false));
        assertFalse(LibraryApps.visible(true, true, false));
        assertFalse(LibraryApps.visible(false, false, false));
        assertTrue(LibraryApps.visible(false, false, true));
        assertTrue(LibraryApps.visible(true, true, true));
    }

    @Test public void undoingAnAdditionRestoresDefaultVisibilityAndKeepsOtherChoices() {
        Set<String> original = new HashSet<>();
        original.add("com.example.phone");
        original.add("com.example.hidden");
        Set<String> next = LibraryApps.change(original, "com.example.phone", false);
        assertFalse(next.contains("com.example.phone"));
        assertTrue(next.contains("com.example.hidden"));
        assertTrue(original.contains("com.example.phone"));
        assertFalse(LibraryApps.visible(false, false, next.contains("com.example.phone")));
    }

    @Test public void removingAnyHomeAppOverridesThemeDefaultsAndPreviousAdditions() {
        assertFalse(LibraryApps.visible(true, false, false, true));
        assertFalse(LibraryApps.visible(true, false, true, true));
        assertFalse(LibraryApps.visible(false, false, true, true));
        assertTrue(LibraryApps.visible(false, false, true, false));
        assertTrue(LibraryApps.visible(true, false, false, false));
    }

    @Test public void choicesRoundTripInStableOrderIncludingAnEmptyList() {
        Set<String> apps = new HashSet<>();
        apps.add("org.z.example"); apps.add("com.a.example");
        assertEquals("com.a.example\norg.z.example\n", LibraryApps.encode(apps));
        assertEquals(apps, LibraryApps.decode(LibraryApps.encode(apps)));
        assertEquals(Collections.emptySet(), LibraryApps.decode(""));
    }

    @Test public void duplicateAndMalformedRecordsAreRejected() {
        for (String raw : new String[]{"com.example\ncom.example\n", "com..example\n",
                "com.example\n\n", "../file\n", "9bad.app\n", "com.example\ninvalid/name\n"}) {
            try { LibraryApps.decode(raw); fail(raw); }
            catch (IllegalArgumentException expected) { }
        }
    }

    @Test public void hidingUtilityShortcutsDoesNotHideOtherSonyServices() {
        for (String pkg : new String[]{"com.sony.dtv.osat.music", "com.sony.dtv.timers",
                "com.sony.dtv.clock", "com.sony.dtv.tvx", "com.sony.dtv.ecodashboard"}) {
            assertTrue(LibraryApps.hiddenUtility(pkg));
            assertTrue(LibraryApps.excludedFromCatalog(Collections.emptySet(), pkg));
        }
        assertFalse(LibraryApps.excludedFromCatalog(Collections.emptySet(), "com.sony.dtv.notificationcenter"));
        assertFalse(LibraryApps.excludedFromCatalog(Collections.emptySet(), "com.sony.dtv.tvx.extra"));
        Set<String> excluded = new HashSet<>();
        excluded.add("com.example.factory");
        assertTrue(LibraryApps.excludedFromCatalog(excluded, "com.example.factory"));
        assertFalse(LibraryApps.excludedFromCatalog(excluded, "com.example.other"));
        assertFalse(LibraryApps.excludedFromCatalog(Collections.emptySet(), "com.example.factory"));
    }

    @Test public void aFullListAllowsRemovalAndAnExistingChoiceButNotAnotherApp() {
        Set<String> apps = new HashSet<>();
        for (int i = 0; i < LibraryApps.MAX_ADDED; i++) apps.add("com.example.app" + i);
        assertEquals(apps, LibraryApps.change(apps, "com.example.app0", true));
        assertEquals(LibraryApps.MAX_ADDED - 1, LibraryApps.change(apps, "com.example.app0", false).size());
        try { LibraryApps.change(apps, "com.example.extra", true); fail(); }
        catch (IllegalArgumentException expected) { }
        assertEquals(LibraryApps.MAX_ADDED, apps.size());
    }
}
