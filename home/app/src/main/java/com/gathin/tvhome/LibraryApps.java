package com.gathin.tvhome;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Resources;
import android.content.res.TypedArray;
import android.util.AtomicFile;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.Collator;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;

/** Home shortcut choices made from the library, separate from theme defaults and tile ordering. */
final class LibraryApps {
    static final int MAX_ADDED = 128;
    private static final int MAX_BYTES = MAX_ADDED * 256;

    private LibraryApps() { }

    private static AtomicFile store(Context context, boolean removed) {
        return new AtomicFile(new File(context.getFilesDir(), removed ? "library_home_removed.txt" : "library_apps.txt"));
    }

    static Set<String> load(Context context) {
        return read(store(context, false));
    }

    static Set<String> loadRemoved(Context context) { return read(store(context, true)); }

    private static Set<String> read(AtomicFile file) {
        try { return readStrict(file); }
        catch (IOException | RuntimeException e) {
            Log.w("TvHome.Library", "Could not read shortcuts", e);
            return Collections.emptySet();
        }
    }

    private static Set<String> readStrict(AtomicFile file) throws IOException {
        if (!file.getBaseFile().exists() && !new File(file.getBaseFile() + ".bak").exists())
            return Collections.emptySet();
        try (FileInputStream input = file.openRead()) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[1024];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (bytes.size() + count > MAX_BYTES) throw new IOException("Shortcut file too large");
                bytes.write(buffer, 0, count);
            }
            return decode(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
        }
    }

    static boolean save(Context context, String pkg, boolean onHome) {
        Set<String> additions, removed;
        try {
            additions = readStrict(store(context, false));
            removed = readStrict(store(context, true));
        } catch (IOException | RuntimeException e) {
            // Never replace unreadable owner choices with an empty list on the next edit.
            Log.w("TvHome.Library", "Keeping unreadable shortcut choices unchanged", e);
            return false;
        }
        if (onHome) {
            if (!write(store(context, false), additions, pkg, true)) return false;
            return !removed.contains(pkg) || write(store(context, true), removed, pkg, false);
        }
        // The removal takes precedence over theme defaults and any previous explicit addition.
        if (!write(store(context, true), removed, pkg, true)) return false;
        if (additions.contains(pkg)) write(store(context, false), additions, pkg, false);
        return true;
    }

    private static boolean write(AtomicFile file, Set<String> saved, String pkg, boolean added) {
        FileOutputStream output = null;
        try {
            Set<String> next = change(saved, pkg, added);
            byte[] bytes = encode(next).getBytes(StandardCharsets.UTF_8);
            output = file.startWrite();
            output.write(bytes);
            file.finishWrite(output);
            return true;
        } catch (IOException | RuntimeException e) {
            if (output != null) file.failWrite(output);
            Log.w("TvHome.Library", "Could not save shortcut choice", e);
            return false;
        }
    }

    static boolean visible(boolean tvApp, boolean themeHidden, boolean explicitlyAdded) {
        return visible(tvApp, themeHidden, explicitlyAdded, false);
    }

    static boolean visible(boolean tvApp, boolean themeHidden, boolean explicitlyAdded, boolean removedFromHome) {
        return !removedFromHome && (explicitlyAdded || (tvApp && !themeHidden));
    }

    /** Check the actual activity (including alias permission/theme), not just the package's launcher metadata. */
    static boolean launchable(Context context, ResolveInfo candidate) {
        if (candidate.activityInfo == null) return false;
        PackageManager pm = context.getPackageManager();
        ComponentName component = new ComponentName(candidate.activityInfo.packageName, candidate.activityInfo.name);
        try {
            ActivityInfo info = pm.getActivityInfo(component, 0);
            ApplicationInfo app = info.applicationInfo;
            if (!info.exported || (app.flags & ApplicationInfo.FLAG_SUSPENDED) != 0
                    || !enabled(info.enabled, pm.getComponentEnabledSetting(component))
                    || !enabled(app.enabled, pm.getApplicationEnabledSetting(app.packageName))
                    || info.permission != null && context.checkSelfPermission(info.permission)
                            != PackageManager.PERMISSION_GRANTED) return false;
            int style = info.getThemeResource();
            if (style == 0) return true;
            Resources.Theme theme = pm.getResourcesForApplication(app).newTheme();
            theme.applyStyle(style, true);
            TypedArray attributes = theme.obtainStyledAttributes(new int[]{android.R.attr.windowNoDisplay});
            try {
                return !attributes.getBoolean(0, false);
            } finally {
                attributes.recycle();
            }
        } catch (PackageManager.NameNotFoundException | Resources.NotFoundException | IllegalArgumentException
                | SecurityException unavailable) {
            return false;
        }
    }

    private static boolean enabled(boolean manifest, int setting) {
        return setting == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                || setting == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT && manifest;
    }

    /** Hide shortcuts without touching the owning app or any native key or intent handler. */
    static boolean hiddenUtility(String pkg) {
        switch (pkg) {
            case "com.sony.dtv.osat.music":
            case "com.sony.dtv.timers":
            case "com.sony.dtv.clock":
            case "com.android.deskclock":
            case "com.google.android.deskclock":
            case "com.sony.dtv.tvx":
            case "com.sony.dtv.ecodashboard":
                return true;
            default:
                return false;
        }
    }

    static boolean excludedFromCatalog(Set<String> excludedApps, String pkg) {
        return hiddenUtility(pkg) || excludedApps.contains(pkg);
    }

    private static int catalogGroup(int homePosition, String pkg) {
        if (homePosition >= 0) return 0;
        return LibraryArt.isSonyUtility(pkg) ? 2 : 1;
    }

    static String displayLabel(String label, String pkg) {
        return switch (pkg) {
            case "com.sony.dtv.notificationcenter" -> "Notifications";
            case "com.peacocktv.peacockandroid" -> "Peacock";
            case "com.mvas.stb.emu.free", "com.mvas.stb.emu.pro" -> "STBemu";
            case "ahaflix.tv" -> "aha";
            default -> label;
        };
    }

    static String catalogLabel(String raw, String pkg) {
        if ("com.google.android.tv.remote.service".equals(pkg)) return "Android Remote";
        return displayLabel(Cards.cleanLabel(raw, pkg), pkg);
    }

    /** Zero leaves the manual choice available; a shared multiple locks the current layout. */
    static int lockedColumns(int count, int current) {
        if (count == 0) return 0;
        if (count % 4 == 0) return count % 5 == 0 ? current : 4;
        return count % 5 == 0 ? 5 : 0;
    }

    static int compareCatalog(int homeA, String labelA, String packageA,
                              int homeB, String labelB, String packageB, Collator collator) {
        int group = Integer.compare(catalogGroup(homeA, packageA), catalogGroup(homeB, packageB));
        if (group != 0) return group;
        if (homeA >= 0) return Integer.compare(homeA, homeB);
        int label = collator.compare(labelA, labelB);
        return label != 0 ? label : packageA.compareTo(packageB);
    }

    static Set<String> change(Set<String> saved, String pkg, boolean added) {
        if (!validPackage(pkg)) throw new IllegalArgumentException("Invalid package");
        Set<String> next = new HashSet<>(saved);
        if (added) next.add(pkg); else next.remove(pkg);
        if (next.size() > MAX_ADDED) throw new IllegalArgumentException("Too many shortcuts");
        return next;
    }

    static String encode(Set<String> added) {
        if (added.size() > MAX_ADDED) throw new IllegalArgumentException("Too many shortcuts");
        StringBuilder text = new StringBuilder();
        for (String pkg : new TreeSet<>(added)) {
            if (!validPackage(pkg)) throw new IllegalArgumentException("Invalid package");
            text.append(pkg).append('\n');
        }
        return text.toString();
    }

    static Set<String> decode(String text) {
        if (text.length() > MAX_BYTES) throw new IllegalArgumentException("Shortcut file too large");
        Set<String> result = new HashSet<>();
        int start = 0;
        for (int i = 0; i <= text.length(); i++) {
            if (i < text.length() && text.charAt(i) != '\n') continue;
            if (i == start && i == text.length()) break;
            String pkg = text.substring(start, i);
            if (!validPackage(pkg) || !result.add(pkg) || result.size() > MAX_ADDED)
                throw new IllegalArgumentException("Invalid shortcut file");
            start = i + 1;
        }
        return result;
    }

    static boolean validPackage(String pkg) {
        if (pkg == null || pkg.isEmpty() || pkg.length() > 255) return false;
        boolean first = true;
        for (int i = 0; i < pkg.length(); i++) {
            char c = pkg.charAt(i);
            if (c == '.') {
                if (first) return false;
                first = true;
            } else {
                boolean letter = c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c == '_';
                if (!letter && (first || c < '0' || c > '9')) return false;
                first = false;
            }
        }
        return !first;
    }
}
