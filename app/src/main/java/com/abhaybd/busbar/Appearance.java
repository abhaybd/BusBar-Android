package com.abhaybd.busbar;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;

enum Appearance {
    SYSTEM(R.string.appearance_system, R.layout.arrival_widget, Configuration.UI_MODE_NIGHT_UNDEFINED),
    LIGHT(R.string.appearance_light, R.layout.arrival_widget_light, Configuration.UI_MODE_NIGHT_NO),
    DARK(R.string.appearance_dark, R.layout.arrival_widget_dark, Configuration.UI_MODE_NIGHT_YES);

    final int label;
    final int widgetLayout;
    private final int nightMode;

    Appearance(int label, int widgetLayout, int nightMode) {
        this.label = label;
        this.widgetLayout = widgetLayout;
        this.nightMode = nightMode;
    }

    static Appearance selected(Context context) {
        return switch (preferences(context).getString("mode", SYSTEM.name())) {
            case "LIGHT" -> LIGHT;
            case "DARK" -> DARK;
            default -> SYSTEM;
        };
    }

    void save(Context context) {
        preferences(context).edit().putString("mode", name()).apply();
    }

    Context apply(Context context) {
        if (this == SYSTEM) return context;

        Configuration override = new Configuration();
        int uiMode = context.getResources().getConfiguration().uiMode;
        override.uiMode = (uiMode & ~Configuration.UI_MODE_NIGHT_MASK) | nightMode;
        return context.createConfigurationContext(override);
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("appearance", Context.MODE_PRIVATE);
    }
}
