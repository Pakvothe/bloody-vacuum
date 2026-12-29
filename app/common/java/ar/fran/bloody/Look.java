package ar.fran.bloody;

import android.app.Activity;
import android.app.UiModeManager;
import android.content.Context;
import android.content.res.Configuration;
import android.os.Build;
import android.view.View;

/** Automatic (like the phone), light or dark: one choice for the app, kept between starts. */
public final class Look {
    public static final int AUTO = 0, LIGHT = 1, DARK = 2;

    private Look() {}

    public static int get(Context c) {
        try {
            return c.getSharedPreferences("look", 0).getInt("theme", AUTO);
        } catch (IllegalStateException locked) {
            // Before the first unlock after a reboot (an alarm ringing) there are no preferences yet.
            return AUTO;
        }
    }

    /**
     * In attachBaseContext, before anything reads a color. {@link BloodyActivity} already does it.
     * From Android 12 the system keeps the choice and applies it, also to the window shown while the app opens.
     * Only one of the two may act: together they leave half a screen in each theme.
     */
    public static void apply(Activity a, Context base) {
        int theme = get(base);
        java.util.Locale language = Lang.forced(base);
        boolean night = Build.VERSION.SDK_INT < 31 && theme != AUTO;
        if (!night && language == null) return;
        // An activity takes one of these only.
        Configuration own = new Configuration();
        if (night) own.uiMode = theme == DARK ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO;
        if (language != null) own.setLocale(language);
        a.applyOverrideConfiguration(own);
    }

    static void set(Activity a, int theme) {
        if (theme == get(a)) return;
        a.getSharedPreferences("look", 0).edit().putInt("theme", theme).commit();
        if (Build.VERSION.SDK_INT < 31) a.recreate();
        else a.getSystemService(UiModeManager.class).setApplicationNightMode(
                theme == AUTO ? UiModeManager.MODE_NIGHT_AUTO : theme == DARK ? UiModeManager.MODE_NIGHT_YES : UiModeManager.MODE_NIGHT_NO);
    }

    /** The three options, for a settings screen. The About sheet already shows them. */
    public static View options(Activity a) {
        CharSequence[] names = {a.getText(R.string.b_auto), a.getText(R.string.b_light), a.getText(R.string.b_dark)};
        return Ui.segments(a, names, get(a), i -> set(a, i));
    }
}
