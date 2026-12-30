package com.gathin.tvhome;

import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;

/** Unbranded utility glyphs shared by Home and the App Library. */
final class LibraryArt {
    private LibraryArt() {}

    static boolean isSonyUtility(String pkg) {
        return pkg.startsWith("com.sony.dtv.") || "dev.tvworkbench.remote".equals(pkg);
    }

    static int markForPackage(String pkg) {
        return switch (pkg) {
            case "dev.tvworkbench.remote" -> R.drawable.library_remote_black;
            case "dev.tvworkbench.game" -> R.drawable.library_games;
            case "com.sony.dtv.notificationcenter" -> R.drawable.library_bell;
            case "com.sony.dtv.smartmediaapp" -> R.drawable.library_play_circle;
            case "com.sony.dtv.customersupport", "com.sony.dtv.smarthelp" -> R.drawable.library_question;
            case "com.sony.dtv.osat.music" -> R.drawable.library_music;
            case "com.sony.dtv.tvx" -> R.drawable.library_tv;
            case "com.sony.dtv.timers" -> R.drawable.library_timer;
            case "com.sony.dtv.clock", "com.android.deskclock", "com.google.android.deskclock" -> R.drawable.library_clock;
            case "com.sony.dtv.ecodashboard" -> R.drawable.library_eco;
            default -> 0;
        };
    }

    static void draw(Resources resources, Canvas canvas, int mark) {
        Drawable glyph = resources.getDrawable(mark, null);
        canvas.drawColor(resources.getColor(R.color.utility_plate, null));
        int width = glyph.getIntrinsicWidth(), height = glyph.getIntrinsicHeight();
        float scale = .76f * Math.min((float) canvas.getWidth() / width, (float) canvas.getHeight() / height);
        int w = Math.round(width * scale), h = Math.round(height * scale);
        int left = (canvas.getWidth() - w) / 2, top = (canvas.getHeight() - h) / 2;
        glyph.setBounds(left, top, left + w, top + h);
        glyph.draw(canvas);
    }
}
