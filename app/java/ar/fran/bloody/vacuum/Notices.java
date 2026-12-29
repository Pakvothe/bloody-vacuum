package ar.fran.bloody.vacuum;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.provider.Settings;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Asks the server now and then what happened, and tells it. Nothing stays running in between: the system wakes this
 * together with its other work, more often only while the robot is cleaning.
 */
public final class Notices extends JobService {
    private static final int NOW_AND_THEN = 1, SOON = 2;
    private static final long EVERY = 15 * 60_000L, WHILE_CLEANING = 3 * 60_000L;
    /** Older than this it is no news any more. */
    private static final long OLD = 12 * 3600L;
    private static final String TROUBLE = "trouble", BASE = "base", FINISHED = "finished", STARTED = "started";

    private volatile javax.net.ssl.HttpsURLConnection open;

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("notices", 0);
    }

    static boolean on(Context c) {
        return prefs(c).getBoolean("on", true) && allowed(c);
    }

    private static boolean allowed(Context c) {
        return c.getSystemService(NotificationManager.class).areNotificationsEnabled();
    }

    /** From the switch in the settings. Turning it on may need the system's leave first. */
    static void set(Activity a, boolean on) {
        prefs(a).edit().putBoolean("on", on).apply();
        if (on && !allowed(a)) {
            if (Build.VERSION.SDK_INT >= 33 && a.checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED
                    && (!prefs(a).getBoolean("asked", false) || a.shouldShowRequestPermissionRationale("android.permission.POST_NOTIFICATIONS"))) ask(a);
            else choose(a);
        }
        follow(a);
    }

    private static void ask(Activity a) {
        prefs(a).edit().putBoolean("asked", true).apply();
        a.requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 7);
    }

    /** The system's page, where each kind has its own switch and sound. */
    static void choose(Activity a) {
        channels(a);
        a.startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, a.getPackageName()));
    }

    /** With a paired server on screen: the first time asks the system's leave, always makes sure that the work is planned. */
    static void begin(Activity a) {
        if (Build.VERSION.SDK_INT >= 33 && prefs(a).getBoolean("on", true) && !prefs(a).getBoolean("asked", false) && !allowed(a)) ask(a);
        follow(a);
    }

    /** Plans the work, or drops it when notices are off. */
    static void follow(Context c) {
        JobScheduler jobs = c.getSystemService(JobScheduler.class);
        if (!on(c)) {
            jobs.cancelAll();
            // On again, it starts from there and not from what happened meanwhile.
            prefs(c).edit().remove("last").apply();
            return;
        }
        channels(c);
        // Planning it again would start the wait over.
        if (jobs.getPendingJob(NOW_AND_THEN) == null) {
            jobs.schedule(job(c, NOW_AND_THEN).setPeriodic(EVERY).setPersisted(true).build());
        }
    }

    static void soon(Context c) {
        if (on(c)) c.getSystemService(JobScheduler.class).schedule(job(c, SOON).setMinimumLatency(WHILE_CLEANING).build());
    }

    static void forget(Context c) {
        c.getSystemService(JobScheduler.class).cancelAll();
        c.getSystemService(NotificationManager.class).cancelAll();
        prefs(c).edit().remove("last").apply();
    }

    private static JobInfo.Builder job(Context c, int id) {
        return new JobInfo.Builder(id, new ComponentName(c, Notices.class)).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY);
    }

    @Override public boolean onStartJob(JobParameters job) {
        new Thread(() -> {
            try {
                look(job.getJobId());
            } catch (IOException away) {
                // Out of the house, or the server is off: the next time will do.
            } catch (RuntimeException e) {
                android.util.Log.w("vacuum", e);
            }
            jobFinished(job, false);
        }, "notices").start();
        return true;
    }

    @Override public boolean onStopJob(JobParameters job) {
        javax.net.ssl.HttpsURLConnection c = open;
        if (c != null) new Thread(c::disconnect).start();
        return false;
    }

    /** Both jobs can run at once: the second one finds nothing new. */
    private void look(int id) throws IOException {
        synchronized (Notices.class) {
            Vault.Pairing p = Vault.get(this);
            if (p == null || !on(this)) return;
            long last = prefs(this).getLong("last", -1);
            Relay.Reply r = new Relay(p.host, p.port, p.pin, p.secret).call("/v1/news?after=" + Math.max(last, 0), null, null, 10000, 64 * 1024, c -> open = c);
            if (r.status != 200) return;
            String lines = Core.run(Core.NEWS, new String(r.body, StandardCharsets.UTF_8));
            if (lines == null) return;
            long newest = 0;
            boolean busy = false;
            for (String line : lines.split("\n")) {
                String[] f = line.split("\t", -1);
                if (f[0].equals("last")) newest = Long.parseLong(f[1]);
                else if (f[0].equals("busy")) busy = f[1].equals("1");
                // The first answer only says where things stand.
                else if (f[0].equals("news") && last >= 0 && System.currentTimeMillis() / 1000 - Long.parseLong(f[3]) < OLD) tell(f);
            }
            if (newest > last) prefs(this).edit().putLong("last", newest).apply();
            if (busy) soon(this);
        }
    }

    private void tell(String[] f) {
        String kind = f[2], text = null;
        int title, value = (int) Long.parseLong(f[4]);
        String channel = BASE;
        switch (kind) {
            case "error":
                channel = TROUBLE;
                title = R.string.notice_error;
                text = value == 0 ? getString(R.string.fault_state) : Texts.fault(this, f[4]);
                break;
            case "water_empty": title = R.string.notice_water_empty; break;
            case "water_full": title = R.string.notice_water_full; break;
            case "dust_bag": title = R.string.notice_dust_bag; break;
            case "finished":
                channel = FINISHED;
                title = R.string.notice_finished;
                text = getString(R.string.notice_finished_text, value, (int) Long.parseLong(f[5]));
                break;
            default:
                channel = STARTED;
                title = R.string.notice_scheduled;
                if (!f[6].isEmpty()) text = f[6];
        }
        channels(this);
        Notification.Builder b = new Notification.Builder(this, channel).setSmallIcon(R.drawable.ic_robot)
                .setColor(getColor(R.color.accent)).setContentTitle(getString(title)).setAutoCancel(true)
                .setWhen(Long.parseLong(f[3]) * 1000).setShowWhen(true)
                .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE));
        if (text != null) b.setContentText(text).setStyle(new Notification.BigTextStyle().bigText(text));
        // One of each kind: a new one takes the place of the last.
        getSystemService(NotificationManager.class).notify(kind, 1, b.build());
    }

    private static void channels(Context c) {
        NotificationManager m = c.getSystemService(NotificationManager.class);
        NotificationChannel trouble = new NotificationChannel(TROUBLE, c.getString(R.string.channel_trouble), NotificationManager.IMPORTANCE_HIGH);
        trouble.enableVibration(true);
        m.createNotificationChannel(trouble);
        m.createNotificationChannel(new NotificationChannel(BASE, c.getString(R.string.channel_base), NotificationManager.IMPORTANCE_DEFAULT));
        m.createNotificationChannel(new NotificationChannel(FINISHED, c.getString(R.string.channel_finished), NotificationManager.IMPORTANCE_DEFAULT));
        m.createNotificationChannel(new NotificationChannel(STARTED, c.getString(R.string.channel_started), NotificationManager.IMPORTANCE_LOW));
    }
}
