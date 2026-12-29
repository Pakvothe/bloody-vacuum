package ar.fran.bloody.vacuum;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.Executor;
import javax.net.ssl.HttpsURLConnection;

/**
 * The talk with the relay while a screen is up: a long poll for the state, the map when it may have changed, and
 * orders. Fields are read and written on the {@code main} executor only; threads post back to it.
 */
final class Session {
    static final int FINE = 0, UNREACHABLE = 1, WRONG_CERTIFICATE = 2, UNPAIRED = 3, TOO_MANY = 4, BAD_ANSWER = 5;
    /** What happened to an order, for the screen to say. */
    static final int SENT_NOTHING_CHANGED = 10, UNSURE = 11, REFUSED = 12, NOT_SENT = 13, LOCATED = 14;

    interface Listener {
        void changed();
        void mapChanged();
        void told(int what, String reason);
    }

    private static final java.util.List<String> STARTS =
            java.util.Arrays.asList("start", "clean_rooms", "run_plan", "empty_dust", "wash_mop", "dry_mop");

    static final class Pending {
        String action, what, before;
        /** The relay took it; {@code confirmed}: and saw it happen. */
        boolean sent, confirmed;
        /** Sent to an idle robot to start something: only a state that shows it running ends the wait. */
        boolean starts;
        long since;
    }

    State state;
    MapData map;
    /** When {@link #state} arrived, and whether that was since the screen opened. */
    long received;
    boolean fresh;
    int problem = FINE;
    Pending pending;

    private final Relay relay;
    private final File cache;
    private final Executor main;
    private Listener listener;
    private Thread poll;
    private int untold;
    private String untoldWhy;
    private volatile HttpsURLConnection polling;
    private volatile int generation;
    // Used by the poll thread alone.
    private volatile String mapTag;
    private long mapAsked;

    Session(Relay relay, File cache, Executor main) {
        this.relay = relay;
        this.cache = cache;
        this.main = main;
        restore();
    }

    private void restore() {
        String json = load("state");
        if (json != null) {
            state = State.read(json);
            if (state != null) received = new File(cache, "state").lastModified();
        }
        json = load("map");
        if (json != null) map = MapData.read(json);
    }

    void start(Listener l) {
        stop();
        listener = l;
        fresh = false;
        int mine = ++generation;
        if (untold != 0) main.execute(() -> {
            if (listener == null || untold == 0) return;
            listener.told(untold, untoldWhy);
            untold = 0;
        });
        poll = new Thread(() -> loop(mine), "poll");
        poll.start();
    }

    /** Nothing keeps running for a screen that is not there. */
    void stop() {
        generation++;
        listener = null;
        if (poll != null) poll.interrupt();
        poll = null;
        HttpsURLConnection c = polling;
        // Closing writes to the network, which the screen's thread may not do.
        if (c != null) new Thread(c::disconnect).start();
    }

    private void loop(int mine) {
        long after = 0;
        int wait = 0, pause = 2000;
        boolean first = true;
        String roomsSeen = "", last = "";
        while (mine == generation) {
            try {
                long began = System.nanoTime();
                Relay.Reply r = relay.call("/v1/state?after=" + after + "&wait=" + wait, null, null,
                        (wait + 10) * 1000, 256 * 1024, c -> track(mine, c));
                if (mine != generation) return;
                if (r.status == 401) {
                    report(mine, UNPAIRED);
                    return;
                }
                String json = new String(r.body, StandardCharsets.UTF_8);
                State s = r.status == 200 ? State.read(json) : null;
                if (s == null) {
                    report(mine, r.status == 429 ? TOO_MANY : BAD_ANSWER);
                    Thread.sleep(r.status == 429 ? 30000 : pause);
                    pause = Math.min(pause * 2, 15000);
                    continue;
                }
                pause = 2000;
                boolean same = !first && s.version == after;
                after = s.version;
                wait = 25;
                first = false;
                boolean news = !json.equals(last);
                last = json;
                if (news) save(mine, "state", json);
                main.execute(() -> arrived(mine, s, news));
                StringBuilder rooms = new StringBuilder();
                for (State.Room x : s.rooms) rooms.append(x.id).append(x.name).append(',');
                boolean moving = s.activity.equals("cleaning") || s.activity.equals("returning");
                long now = System.nanoTime() / 1_000_000;
                if (mapAsked == 0 || !rooms.toString().equals(roomsSeen) || moving && now - mapAsked > 5000
                        || !same && now - mapAsked > 30000) {
                    roomsSeen = rooms.toString();
                    mapAsked = now;
                    fetchMap(mine);
                }
                // A relay that answers at once with nothing new must not become a busy loop.
                long took = (System.nanoTime() - began) / 1_000_000;
                if (took < (same ? 1000 : 500)) Thread.sleep(same ? 2000 : 500 - took);
            } catch (IOException e) {
                if (mine != generation) return;
                report(mine, Relay.wrongPin(e) ? WRONG_CERTIFICATE : UNREACHABLE);
                first = true;
                wait = 0;
                try {
                    Thread.sleep(pause);
                } catch (InterruptedException stopped) {
                    return;
                }
                pause = Math.min(pause * 2, 15000);
            } catch (InterruptedException stopped) {
                return;
            }
        }
    }

    /** A screen that left while this was being prepared does not find a connection opened after it. */
    private void track(int mine, HttpsURLConnection c) {
        polling = c;
        if (mine != generation) throw new IllegalStateException();
    }

    private void fetchMap(int mine) {
        try {
            Relay.Reply r = relay.call("/v1/map", null, map == null ? null : mapTag, 15000, 3 * 1024 * 1024, c -> track(mine, c));
            if (r.status != 200) return;
            String json = new String(r.body, StandardCharsets.UTF_8);
            MapData m = MapData.read(json);
            if (m == null) return;
            String tag = r.etag;
            save(mine, "map", json);
            main.execute(() -> {
                if (mine != generation) return;
                map = m;
                mapTag = tag;
                if (listener != null) listener.mapChanged();
            });
        } catch (IOException e) {
            // The state poll reports the trouble.
        }
    }

    private void arrived(int mine, State s, boolean news) {
        if (mine != generation) return;
        // A long poll that ends with the same thing leaves the screen alone.
        if (!news && fresh && problem == FINE) {
            received = System.currentTimeMillis();
            return;
        }
        state = s;
        fresh = true;
        problem = FINE;
        received = System.currentTimeMillis();
        if (pending != null && pending.sent && shows(s, pending)) pending = null;
        if (listener != null) listener.changed();
    }

    private void report(int mine, int what) {
        main.execute(() -> {
            if (mine != generation) return;
            problem = what;
            if (listener != null) listener.changed();
        });
    }

    /**
     * One tap, one order, one id. {@code what} names the control for its pending look; {@code args} are
     * {@code key=json} lines. Ignored while another order is pending, and then null comes back. Once it is no longer
     * pending, {@code sent} says whether the relay took it.
     */
    Pending send(String action, String what, String... args) {
        if (pending != null || state == null) return null;
        StringBuilder request = new StringBuilder(action).append('\n').append(UUID.randomUUID());
        for (String a : args) request.append('\n').append(a);
        String body = Core.run(Core.ORDER, request.toString());
        if (body == null) return null;
        Pending p = new Pending();
        p.action = action;
        p.what = what;
        p.before = state.signature();
        p.starts = STARTS.contains(action) && !state.busy();
        p.since = clock();
        pending = p;
        if (listener != null) listener.changed();
        new Thread(() -> deliver(p, body), "order").start();
        return p;
    }

    private void deliver(Pending p, String body) {
        String result = null, reason = "";
        boolean left = false;
        int status = 0;
        // A second try carries the same id, so the relay runs it once at most.
        for (int attempt = 0; attempt < 2 && result == null; attempt++) {
            try {
                Relay.Reply r = relay.call("/v1/do", body, null, 65000, 16 * 1024, null);
                status = r.status;
                left = true;
                if (status == 200) {
                    String[] f = String.valueOf(Core.run(Core.RESULT, new String(r.body, StandardCharsets.UTF_8))).split("\t", -1);
                    result = f[0];
                    reason = f.length > 1 ? f[1] : "";
                } else {
                    result = status >= 400 && status < 500 ? "refused" : "unsure";
                }
            } catch (Relay.NotSent e) {
                if (Relay.wrongPin(e)) break;
            } catch (IOException e) {
                left = true;
                break;
            }
        }
        String outcome = result != null ? result : left ? "unsure" : "unsent";
        String why = reason;
        int code = status;
        main.execute(() -> answered(p, outcome, why, code));
    }

    /** Whether the state shows what the order did: no gap in which a second thing could be started. */
    private static boolean shows(State s, Pending p) {
        return !s.signature().equals(p.before) && (!p.starts || s.busy());
    }

    private void answered(Pending p, String result, String reason, int status) {
        if (pending != p) return;
        int tell = 0;
        if (result.equals("done") || result.equals("accepted")) {
            if (p.action.equals("locate")) {
                pending = null;
                tell = LOCATED;
            } else {
                p.sent = true;
                p.confirmed = result.equals("done");
                p.since = clock();
                if (state != null && shows(state, p)) pending = null;
            }
        } else {
            pending = null;
            tell = result.equals("refused") ? REFUSED : result.equals("unsure") ? UNSURE : NOT_SENT;
            if (status == 401) problem = UNPAIRED;
        }
        if (listener == null) {
            untold = tell;
            untoldWhy = reason;
            return;
        }
        if (tell != 0) listener.told(tell, reason);
        listener.changed();
    }

    /** Milliseconds that only go forward, whatever is done to the phone's clock. */
    static long clock() { return System.nanoTime() / 1_000_000; }

    /** Gives up waiting for the state to show what an accepted order did. */
    void expire(long now) {
        if (pending == null || !pending.sent || now - pending.since < 20000) return;
        boolean confirmed = pending.confirmed;
        pending = null;
        if (listener == null) return;
        if (!confirmed) listener.told(SENT_NOTHING_CHANGED, "");
        listener.changed();
    }

    private String load(String name) {
        File f = new File(cache, name);
        long size = f.length();
        if (size <= 0 || size > 3 * 1024 * 1024) return null;
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] all = new byte[(int) size];
            new java.io.DataInputStream(in).readFully(all);
            return new String(all, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
    }

    /** Nothing is written once the screen left, so that what was forgotten stays forgotten. */
    private synchronized void save(int mine, String name, String text) {
        if (mine != generation) return;
        File f = new File(cache, name), tmp = new File(cache, name + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            return;
        }
        if (!tmp.renameTo(f)) tmp.delete();
    }

    synchronized void forget() {
        stop();
        new File(cache, "state").delete();
        new File(cache, "map").delete();
    }
}
