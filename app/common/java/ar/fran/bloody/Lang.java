package ar.fran.bloody;

import android.app.Activity;
import android.app.LocaleManager;
import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.os.Build;
import android.os.LocaleList;
import android.view.View;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Automatic (like the phone) or one language for the app, kept between starts. A phone in a language the app does not
 * have gets English, also in its dates and numbers.
 * From Android 13 the system keeps the choice, applies it everywhere and shows it in its own settings too.
 */
public final class Lang {
    private Lang() {}

    /** The languages the app is written in, as codes. */
    private static List<String> all(Context c) {
        return Arrays.asList(c.getString(R.string.b_languages).split(" "));
    }

    /** The chosen code; empty when automatic. */
    private static String get(Context c) {
        if (Build.VERSION.SDK_INT >= 33) {
            LocaleList chosen = c.getSystemService(LocaleManager.class).getApplicationLocales();
            return chosen.isEmpty() ? "" : chosen.get(0).getLanguage();
        }
        try {
            return c.getSharedPreferences("look", 0).getString("language", "");
        } catch (IllegalStateException locked) {
            // Before the first unlock after a reboot there are no preferences yet.
            return "";
        }
    }

    /** A language as it is used where the phone is: the region decides the first day of the week and the prefixes. */
    private static Locale here(String language) {
        String region = Resources.getSystem().getConfiguration().getLocales().get(0).getCountry();
        try {
            return new Locale.Builder().setLanguage(language).setRegion(region).build();
        } catch (java.util.IllformedLocaleException e) {
            return new Locale(language);
        }
    }

    /** What the system would not do by itself; null when there is nothing to change. */
    static Locale forced(Context c) {
        if (Build.VERSION.SDK_INT < 33) {
            String chosen = get(c);
            if (!chosen.isEmpty()) return here(chosen);
        }
        String now = c.getResources().getConfiguration().getLocales().get(0).getLanguage();
        return all(c).contains(now) ? null : here("en");
    }

    /** For what is not a screen: notifications, widgets and services. {@link BloodyApp} calls it. */
    @SuppressWarnings("deprecation")
    static void apply(Context app) {
        Locale l = forced(app);
        if (l == null) return;
        Resources r = app.getResources();
        Configuration all = new Configuration(r.getConfiguration());
        all.setLocale(l);
        Locale.setDefault(l);
        r.updateConfiguration(all, r.getDisplayMetrics());
    }

    private static void set(Activity a, String language) {
        if (language.equals(get(a))) return;
        if (Build.VERSION.SDK_INT >= 33) {
            a.getSystemService(LocaleManager.class).setApplicationLocales(
                    language.isEmpty() ? LocaleList.getEmptyLocaleList() : new LocaleList(here(language)));
            return;
        }
        a.getSharedPreferences("look", 0).edit().putString("language", language).commit();
        Context app = a.getApplicationContext();
        if (language.isEmpty()) back(app);
        apply(app);
        a.recreate();
    }

    /** Automatic again: what {@link #apply} changed goes back to the phone's own. */
    @SuppressWarnings("deprecation")
    private static void back(Context app) {
        LocaleList phone = Resources.getSystem().getConfiguration().getLocales();
        Resources r = app.getResources();
        Configuration all = new Configuration(r.getConfiguration());
        all.setLocales(phone);
        LocaleList.setDefault(phone);
        r.updateConfiguration(all, r.getDisplayMetrics());
    }

    /** The options, for a settings screen. The About sheet already shows them. */
    public static View options(Activity a) {
        List<String> codes = all(a);
        CharSequence[] names = new CharSequence[codes.size() + 1];
        names[0] = a.getText(R.string.b_auto);
        for (int i = 0; i < codes.size(); i++) {
            // Each in its own words, so that it is found from any other.
            Locale l = new Locale(codes.get(i));
            String name = l.getDisplayLanguage(l);
            names[i + 1] = name.substring(0, 1).toUpperCase(l) + name.substring(1);
        }
        return Ui.segments(a, names, codes.indexOf(get(a)) + 1, i -> set(a, i == 0 ? "" : codes.get(i - 1)));
    }
}
