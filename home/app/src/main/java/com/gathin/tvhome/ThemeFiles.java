package com.gathin.tvhome;

import java.util.List;

/** The files ThemeProvider may write or delete under Config.dir. */
final class ThemeFiles {
    private ThemeFiles() {}

    static String path(List<String> segments) {
        if (segments == null || segments.size() != 1) return null;
        String name = segments.get(0);
        return Config.FILE_NAME.equals(name) || "theme_revision".equals(name) ? name : null;
    }
}
