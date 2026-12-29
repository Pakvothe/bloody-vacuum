package ar.fran.bloody.vacuum;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/**
 * The app against test/hostile_relay.py and hostile links. Args: the server's line, a folder. What holds is checked;
 * what is known to be wrong is printed as "KNOWN" and only fails the run with STRICT set.
 * The main thread of this test is the screen's thread: what the session posts runs only inside {@link #pump}.
 */
public final class HostileTest {
    private static final LinkedBlockingQueue<Runnable> queue = new LinkedBlockingQueue<>();
    private static final List<Integer> told = new ArrayList<>();
    private static final Session.Listener listener = new Session.Listener() {
        public void changed() {}
        public void mapChanged() {}
        public void told(int what, String reason) { told.add(what); }
    };
    private static String pin;
    private static int port, known;
    private static File folder;
    private static Relay control;

    public static void main(String[] args) throws Exception {
        String[] f = args[0].split(" ");
        port = Integer.parseInt(f[0]);
        pin = f[1];
        folder = new File(args[1]);
        control = new Relay("127.0.0.1", port, pin, "s".repeat(32));
        links();
        parsers();
        tls(f);
        answers();
        session();
        orders();
        System.out.println("hostile: ok, " + known + " known problems reproduced");
        if (known > 0 && System.getenv("STRICT") != null) System.exit(1);
        System.exit(0);
    }

    // The pairing link.

    private static void links() {
        String p = "a".repeat(64), c = "c".repeat(32);
        String ok = "bloodyvacuum://pair?host=192.168.1.2&port=8788&pin=" + p + "&code=" + c;
        check(Core.run(Core.PAIR_LINK, ok) != null, "good link");
        for (String host : new String[]{"a%20b", "user%40evil", "evil%2Fpath", "a%3Fq", "a%23f", "a%0Ab", "a%00", "%E2%80%AEx",
                "a%5Cb", "fe80%3A%3A1%25wlan0", "", "a".repeat(254), "%ff", "%", "%4"}) {
            check(Core.run(Core.PAIR_LINK, ok.replace("192.168.1.2", host)) == null, "host " + host);
        }
        for (String bad : new String[]{"0", "65536", "-1", "8788x", "1e3", "99999999999999999999999", ""}) {
            check(Core.run(Core.PAIR_LINK, ok.replace("port=8788", "port=" + bad)) == null, "port " + bad);
        }
        check(Core.run(Core.PAIR_LINK, ok.replace(p, p.substring(1))) == null, "short pin");
        check(Core.run(Core.PAIR_LINK, ok.replace(c, "c".repeat(129))) == null, "long code");
        check(Core.run(Core.PAIR_LINK, ok + "&x=" + "y".repeat(1000)) == null, "long link");
        check(Core.run(Core.PAIR_LINK, ok.replace("bloodyvacuum:", "https:")) == null, "other scheme");
        // Public names are accepted: the confirmation screen is what protects.
        check(Core.run(Core.PAIR_LINK, ok.replace("192.168.1.2", "evil.example.com")) != null, "public host");
        if (Core.run(Core.PAIR_LINK, ok.replace("192.168.1.2", "192.168.1.2%3A443")) != null) {
            known("a host with a port in it is accepted and shown as host:443:8788");
        }
        check(Core.run(Core.PAIR_SECRET, "{\"secret\":\"abc\\r\\nX: y" + "z".repeat(20) + "\"}") == null, "header injection");
    }

    // Broken or enormous documents.

    private static void parsers() {
        for (String open : new String[]{"[", "{\"a\":"}) {
            check(State.read("{\"version\":1,\"x\":" + open.repeat(200000 / open.length())) == null, "deep state");
            check(MapData.read(open.repeat(3_000_000 / open.length())) == null, "deep map");
        }
        for (String v : new String[]{"null", "[]", "{}", "1e999", "-1e999", "1e300", "\"\"", "[[[]]]", "-9223372036854775808",
                "18446744073709551616", "\"\\ud800\"", "true"}) {
            StringBuilder b = new StringBuilder("{\"version\":1");
            for (String k : new String[]{"online", "activity", "battery", "area_m2", "station", "settings", "supplies", "rooms",
                    "plans", "schedules", "can", "dnd", "fault", "at", "statusText"}) b.append(",\"").append(k).append("\":").append(v);
            State.read(b + "}");
            State.read("{\"version\":1,\"rooms\":[" + v + ",{\"id\":" + v + ",\"name\":" + v + "}]}");
            MapData.read("{\"width\":" + v + ",\"height\":4,\"resolution\":" + v + ",\"cells\":" + v + ",\"rooms\":" + v + "}");
        }
        StringBuilder many = new StringBuilder("{\"version\":1");
        for (String k : new String[]{"rooms", "plans", "schedules"}) {
            many.append(",\"").append(k).append("\":[");
            for (int i = 0; i < 3000; i++) many.append(i > 0 ? "," : "").append("{\"id\":").append(i).append('}');
            many.append(']');
        }
        State s = State.read(many + "}");
        check(s != null && s.rooms.size() == 256 && s.plans.size() == 256 && s.schedules.size() == 256, "lists are capped");
        // A file name as in the contract, turned around by direction characters.
        s = State.read("{\"version\":1,\"rooms\":[{\"id\":1,\"name\":\"a\\u202e\\n\\tb\"},{\"id\":2,\"name\":\"\\u2067x\\u200f\\u0085\"}]}");
        check(s.rooms.get(0).name.indexOf('\u202e') < 0 && s.rooms.get(0).name.indexOf('\n') < 0, "overrides are removed");
        if (s.rooms.get(1).name.indexOf('\u2067') >= 0) known("isolates, marks and C1 controls stay in names");
        check(MapData.read("{\"width\":4096,\"height\":4096,\"resolution\":50,\"cells\":\"AAAA\"}") == null, "too many cells");
        long began = System.nanoTime();
        StringBuilder path = new StringBuilder("{\"width\":4,\"height\":4,\"resolution\":50,\"cells\":\"eJxjZEQDAACYABE=\",\"path\":[[1,1]");
        while (path.length() < 3_000_000) path.append(",[1,1]");
        MapData.read(path + "]}");
        check((System.nanoTime() - began) / 1_000_000 < 3000, "a 3 MB map is read in time");
    }

    // TLS.

    private static void tls(String[] f) throws Exception {
        String other = (pin.charAt(0) == '0' ? "1" : "0") + pin.substring(1);
        set("\"reset\":1");
        try {
            new Relay("127.0.0.1", port, other, "s".repeat(32)).call("/v1/state", null, null, 3000, 1000, null);
            check(false, "wrong pin");
        } catch (Relay.NotSent e) {
            check(Relay.wrongPin(e), "wrong pin is told apart");
        }
        check(stat("state") == 0, "nothing reaches a wrong pin");
        check(new Relay("127.0.0.1", Integer.parseInt(f[2]), f[3], null).call("/v1/state", null, null, 3000, 100000, null).status == 200,
                "the pin alone is the identity (expired, other name)");
        try {
            new Relay("127.0.0.1", Integer.parseInt(f[4]), f[5], null).call("/v1/state", null, null, 3000, 100000, null);
            check(false, "the pinned certificate behind a stranger's one");
        } catch (Relay.NotSent e) {
            check(Relay.wrongPin(e), "chain");
        }
    }

    // Odd answers to one call.

    private static void answers() throws Exception {
        for (String mode : new String[]{"endless", "gzip", "bigheaders", "junk", "badlength", "badchunk", "status401", "status407",
                "status101", "status204", "status500"}) {
            set("\"reset\":1,\"state\":\"" + mode + "\"");
            long began = System.nanoTime();
            try {
                Relay.Reply r = control.call("/v1/state?after=0&wait=0", null, null, 3000, 256 * 1024, null);
                check(r.body.length <= 256 * 1024, mode + " bounded");
            } catch (IOException e) {
                // Refused, which is fine.
            }
            check((System.nanoTime() - began) / 1_000_000 < 8000, mode + " ends");
        }
        set("\"reset\":1,\"state\":\"redirect\"");
        check(control.call("/v1/state", null, null, 3000, 1000, null).status == 302 && stat("elsewhere") == 0, "no redirects");
        for (String mode : new String[]{"trickle", "trickle_headers"}) {
            set("\"state\":\"" + mode + "\"");
            long began = System.nanoTime();
            try {
                control.call("/v1/state", null, null, 1000, 256 * 1024, null);
            } catch (IOException e) {
                // Ends either way.
            }
            long took = (System.nanoTime() - began) / 1_000_000;
            if (took > 2500) known(mode + ": a call with a 1 s timeout lasted " + took + " ms (no overall deadline)");
        }
    }

    // The session.

    private static Session fresh(String name) {
        File cache = new File(folder, name);
        cache.mkdirs();
        return new Session(new Relay("127.0.0.1", port, pin, "s".repeat(32)), cache, queue::add);
    }

    private static void session() throws Exception {
        set("\"reset\":1,\"state\":\"flap\",\"map\":\"a\"");
        Session s = fresh("flap");
        s.start(listener);
        pump(1500, () -> false);
        s.stop();
        int asked = stat("state");
        if (asked > 6) known("a version that goes 1, 2, 1, 2 makes " + asked * 2 / 3 + " requests a second");

        set("\"reset\":1,\"state\":\"ok\"");
        s = fresh("same");
        s.start(listener);
        pump(3000, () -> false);
        s.stop();
        check(stat("state") <= 8, "an unchanged state is not asked in a busy loop");
        pump(1500, () -> false);
        int after = stat("state");
        pump(1000, () -> false);
        check(stat("state") == after, "nothing is asked once stopped");
        check(threads("poll") == 0, "no poll thread left");

        // Twenty quick starts and stops.
        for (int i = 0; i < 20; i++) {
            s.start(listener);
            Thread.sleep(i % 4 * 5);
            s.stop();
        }
        pump(2000, () -> false);
        check(threads("poll") == 0, "no poll thread left after restarts");

        // A long poll in the air when the screen leaves.
        set("\"reset\":1,\"state\":\"silent\"");
        s = fresh("silent");
        s.start(listener);
        pump(1500, () -> false);
        s.stop();
        long left = System.nanoTime();
        pump(5000, () -> threads("poll") == 0);
        if (threads("poll") != 0) known("on the PC, stop does not end a waiting long poll within 5 s");
        else check((System.nanoTime() - left) / 1_000_000 < 2000, "stop ends a waiting long poll");

        // The screen leaves after the map arrived and before it was taken.
        set("\"reset\":1,\"state\":\"ok\",\"map\":\"a\"");
        s = fresh("stale");
        s.start(listener);
        Session first = s;
        pump(5000, () -> first.map != null);
        s.stop();
        queue.clear();
        set("\"state\":\"rooms\",\"map\":\"b\"");
        s.start(listener);
        // The state is run so the poll goes on; the map's runnable waits until the screen has left.
        int maps = stat("map");
        while (stat("map") == maps) Thread.sleep(20);
        Thread.sleep(300);
        s.stop();
        pump(300, () -> false);
        s.start(listener);
        pump(1500, () -> false);
        s.stop();
        if (s.map.roomAt(1, 1, 0) != 2) known("a map that arrives as the screen leaves is never shown again (ETag kept, map dropped)");

        set("\"reset\":1,\"state\":\"ok\",\"map\":\"a\"");
        s = fresh("forget");
        s.start(listener);
        Session forgotten = s;
        pump(5000, () -> forgotten.map != null && forgotten.state != null);
        s.forget();
        pump(500, () -> false);
        check(!new File(folder, "forget/state").exists() && !new File(folder, "forget/map").exists(), "forget removes the cache");
    }

    // Orders.

    private static void orders() throws Exception {
        for (String mode : new String[]{"done", "accepted", "unsure", "refused", "nonsense", "drop", "status500", "status302", "status401",
                "status407", "drop_then429", "drop_then401"}) {
            set("\"reset\":1,\"state\":\"ok\",\"do\":\"" + mode + "\",\"map\":\"a\"");
            Session s = fresh("order-" + mode);
            s.start(listener);
            pump(5000, () -> s.fresh);
            told.clear();
            s.send("pause", "pause");
            s.send("pause", "pause");
            pump(8000, () -> s.pending == null || s.pending.sent);
            boolean sent = s.pending != null;
            int posts = stat("do");
            s.stop();
            queue.clear();
            check(sent == (mode.equals("done") || mode.equals("accepted")), mode + ": shown as taken only when the relay says so");
            if (mode.startsWith("drop")) {
                if (posts > 1) known(mode + ": an order with no answer was sent " + posts + " times");
            } else {
                check(posts == 1, mode + ": sent once, got " + posts);
            }
            if (mode.startsWith("drop_then") && told.contains(Session.REFUSED)) {
                known(mode + ": told \"refused\" although the first try may have run");
            }
            if (mode.equals("nonsense") || mode.equals("drop")) check(told.contains(Session.UNSURE), mode + " is unsure");
        }
        // The answer comes when the screen is not there.
        set("\"reset\":1,\"state\":\"ok\",\"do\":\"unsure\"");
        Session s = fresh("away");
        s.start(listener);
        pump(5000, () -> s.fresh);
        told.clear();
        s.send("pause", "pause");
        s.stop();
        pump(3000, () -> s.pending == null);
        s.start(listener);
        pump(1000, () -> false);
        s.stop();
        if (!told.contains(Session.UNSURE)) known("\"unsure\" that arrives with the screen off is never told");

    }

    // Helpers.

    private static int threads(String name) {
        int n = 0;
        for (Thread t : Thread.getAllStackTraces().keySet()) if (t.getName().equals(name) && t.isAlive()) n++;
        return n;
    }

    /** Runs what was posted to the screen's thread until {@code done} or the time is up. */
    private static void pump(int ms, BooleanSupplier done) throws InterruptedException {
        long end = System.nanoTime() + ms * 1_000_000L;
        while (!done.getAsBoolean() && System.nanoTime() < end) {
            Runnable r = queue.poll(10, TimeUnit.MILLISECONDS);
            if (r != null) r.run();
        }
    }

    private static void set(String fields) throws IOException {
        // The connection kept from a trouble mode may be dead: a second one is new.
        try {
            control.call("/__mode", "{" + fields + "}", null, 3000, 1000, null);
        } catch (IOException e) {
            control.call("/__mode", "{" + fields + "}", null, 3000, 1000, null);
        }
    }

    private static int stat(String name) {
        try {
            String s = new String(control.call("/__stats", null, null, 3000, 1000, null).body, StandardCharsets.UTF_8);
            return Integer.parseInt(s.split("\"" + name + "\": ")[1].split("[,}]")[0]);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void known(String what) {
        known++;
        System.out.println("KNOWN " + what);
    }

    private static void check(boolean ok, String what) {
        if (ok) return;
        System.out.println("FAIL " + what);
        System.exit(1);
    }
}
