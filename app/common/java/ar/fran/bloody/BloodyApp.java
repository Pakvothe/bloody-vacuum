package ar.fran.bloody;

import android.app.Application;
import android.content.res.Configuration;

/** Gives the app its language before anything else runs, whatever it was started for. */
public final class BloodyApp extends Application {
    @Override public void onCreate() {
        super.onCreate();
        Lang.apply(this);
    }

    @Override public void onConfigurationChanged(Configuration now) {
        super.onConfigurationChanged(now);
        Lang.apply(this);
    }
}
