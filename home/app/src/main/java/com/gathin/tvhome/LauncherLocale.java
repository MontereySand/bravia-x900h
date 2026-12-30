package com.gathin.tvhome;

import android.content.Context;
import android.content.res.Configuration;

import java.util.Locale;

final class LauncherLocale {
    private LauncherLocale() { }

    static Context wrap(Context base) {
        Configuration current = base.getResources().getConfiguration();
        if (current.getLocales().size() == 1 && Locale.US.equals(current.getLocales().get(0))) return base;
        Configuration english = new Configuration(current);
        english.setLocale(Locale.US);
        return base.createConfigurationContext(english);
    }
}
