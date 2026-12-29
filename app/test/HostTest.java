package ar.fran.bloody.vacuum;

import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.imageio.ImageIO;

/** The app's logic on the PC, against tests/fake_relay.py. Args: the pairing link, a folder, a picture to write. */
public final class HostTest {
    private static final ExecutorService main = Executors.newSingleThreadExecutor();
    private static final List<Integer> told = new ArrayList<>();
    private static final List<String> reasons = new ArrayList<>();
    private static Session session;
    private static Relay control;

    public static void main(String[] args) throws Exception {
        String r = Core.run(Core.PAIR_LINK, args[0]);
        check(r != null, "link");
        String[] f = r.split("\n");
        String host = f[0], pin = f[2], code = f[3];
        int port = Integer.parseInt(f[1]);

        // Another certificate: nothing is sent.
        String other = (pin.charAt(0) == '0' ? "1" : "0") + pin.substring(1);
        try {
            new Relay(host, port, other, null).call("/v1/pair", "{}", null, 5000, 1000, null);
            check(false, "a wrong pin must fail");
        } catch (Relay.NotSent e) {
            check(Relay.wrongPin(e), "pin error");
        }

        Relay anonymous = new Relay(host, port, pin, null);
        Relay.Reply paired = anonymous.call("/v1/pair", Core.run(Core.PAIR_BODY, code + "\nPC"), null, 5000, 1000, null);
        check(paired.status == 200, "pair");
        String secret = Core.run(Core.PAIR_SECRET, text(paired));
        check(secret != null, "secret");
        check(anonymous.call("/v1/pair", Core.run(Core.PAIR_BODY, code + "\nPC"), null, 5000, 1000, null).status == 403, "code once");
        check(anonymous.call("/v1/state", null, null, 5000, 100000, null).status == 401, "no secret");
        control = new Relay(host, port, pin, secret);

        File cache = new File(args[1]);
        session = new Session(new Relay(host, port, pin, secret), cache, main);
        Session.Listener listener = new Session.Listener() {
            public void changed() {}
            public void mapChanged() {}
            public void told(int what, String reason) {
                told.add(what);
                if (what == Session.REFUSED) reasons.add(reason);
            }
        };
        on(() -> { session.start(listener); return null; });
        until("first state and map", () -> session.fresh && session.map != null);
        on(() -> {
            State s = session.state;
            check(s.activity.equals("charging") && s.battery == 100 && s.rooms.size() == 4 && s.plans.size() == 3, "state");
            check(s.plans.get(0).editable() && s.plans.get(0).steps.size() == 2 && !s.plans.get(2).editable()
                    && s.robotPlans().size() == 2, "steps");
            check(s.schedules.get(0).days == 0b10101 && s.schedules.get(0).plan.equals("1"), "schedule");
            check(String.join(",", s.buttons(0)).equals("start") && String.join(",", s.buttons(2)).equals("clean_rooms"), "buttons");
            check(s.can("set", "volume") && s.can("schedule_on"), "can");
            check(session.map.rooms.size() == 4 && session.map.dock != null && session.map.path.size() == 1, "map");
            return null;
        });
        preview(args[2]);

        order("clean_rooms", "rooms=[1,2]");
        until("cleaning", () -> session.pending == null && session.state.activity.equals("cleaning"));
        order("pause");
        until("paused", () -> session.pending == null && session.state.activity.equals("paused"));
        order("dock");
        until("returning", () -> session.pending == null && session.state.activity.equals("returning"));
        order("set", "name=\"volume\"", "value=30");
        until("volume", () -> session.pending == null && session.state.volume == 30);
        order("set", "name=\"child_lock\"", "value=true");
        until("child lock", () -> session.pending == null);
        order("schedule_on", "schedule=11", "on=false");
        until("schedule", () -> session.pending == null && !session.state.schedules.get(0).on);
        order("stop");
        until("stopped", () -> session.pending == null && session.state.activity.equals("idle"));
        // A change that is not the start of the plan does not free the buttons.
        trouble("slow");
        Session.Pending start = on(() -> session.send("run_plan", "run_plan", "plan=2"));
        until("taken", () -> start.sent);
        check(control.call("/__test", "{\"fail\":\"slow\",\"state\":{\"volume\":11}}", null, 5000, 1000, null).status == 200, "noise");
        until("noise", () -> session.state.volume == 11);
        check(on(() -> session.pending == start && !session.state.busy()), "still waiting for the robot");
        check(control.call("/__test", "{\"state\":{\"activity\":\"cleaning\",\"statusText\":\"sweeping\"}}", null, 5000, 1000, null).status == 200, "starts");
        until("running", () -> session.pending == null && session.state.busy());
        // One process at a time, also when two phones ask.
        for (String[] o : new String[][]{{"start"}, {"run_plan", "plan=2"}, {"clean_rooms", "rooms=[1]"}, {"empty_dust"}, {"wash_mop"}, {"dry_mop"}}) {
            refused("robot_busy", o[0], java.util.Arrays.copyOfRange(o, 1, o.length));
        }
        order("locate");
        until("located", () -> session.pending == null && told.contains(Session.LOCATED));
        editing();
        // One tap at a time: the second is ignored while the first is pending.
        on(() -> { session.send("pause", "pause"); session.send("pause", "pause"); return null; });
        until("one pause", () -> session.pending == null);
        String log = text(control.call("/__test", null, null, 5000, 100000, null));
        check(log.split("\"action\": \"pause\"").length == 3, "one order per tap: " + log);

        trouble("unsure");
        order("dock");
        until("unsure", () -> told.contains(Session.UNSURE) && session.pending == null);
        trouble("refused");
        order("dock");
        until("refused", () -> told.contains(Session.REFUSED) && session.pending == null);
        trouble("offline");
        until("offline", () -> !session.state.online && session.state.stale && session.state.buttons(0).length == 0);
        trouble("fault");
        until("fault", () -> session.state.fault.equals("210005"));
        trouble("garbage");
        until("garbage", () -> session.problem == Session.BAD_ANSWER);
        trouble("none");
        until("fine again", () -> session.problem == Session.FINE);
        trouble("huge");
        until("too big", () -> session.problem == Session.UNREACHABLE && session.state != null);
        trouble("none");
        until("back", () -> session.problem == Session.FINE);
        trouble("forget");
        until("forgotten", () -> session.problem == Session.UNPAIRED);
        on(() -> { session.stop(); return null; });

        // Opening again shows the last state at once, marked as not fresh.
        Session again = new Session(new Relay(host, 1, pin, secret), cache, main);
        check(again.state != null && again.map != null && !again.fresh && again.received > 0, "cache");
        on(() -> { again.start(listener); return null; });
        until("unreachable", () -> again.problem == Session.UNREACHABLE);
        on(() -> { again.stop(); return null; });
        try {
            new Relay(host, 1, pin, secret).call("/v1/do", "{}", null, 2000, 100, null);
            check(false, "nothing listens");
        } catch (Relay.NotSent expected) {
            // Told as not sent.
        }

        check(MapData.read("{\"width\":4,\"height\":4,\"resolution\":50,\"cells\":\"eJwDAAAAAAE=\"}") == null, "short cells");
        check(MapData.read("{\"width\":4,\"height\":4,\"resolution\":50,\"cells\":\"AAAA\"}") == null, "not zlib");
        check(State.read("<html>") == null, "not a state");
        System.out.println("host: ok");
        System.exit(0);
    }

    /** Saved plans and schedules, made, changed, refused and deleted the way the editor does it. */
    private static void editing() throws Exception {
        // A draft survives the screen being made again.
        Draft plan = on(() -> Draft.newPlan(session.state));
        plan.name = " Caf\u00e9 \"noche\"\t ";
        plan.steps.get(0).rooms.add("2");
        plan.steps.get(0).rooms.add("1");
        plan.steps.add(on(() -> Draft.newStep(session.state)));
        plan.steps.get(1).mode = 1;
        check(Draft.decode(plan.encode()).encode().equals(plan.encode()), "plan kept");
        check(Draft.decode("plan") == null && Draft.decode(null) == null, "broken draft");
        check(plan.cleanName().equals("Caf\u00e9 \"noche\"") && plan.nameBytes() == 13, "name: " + plan.cleanName());
        check(!on(() -> plan.missingRooms(session.state)), "rooms known");

        // Saved: the pending order ends as taken, and the plan reads back the same.
        saved("plan_save", plan.args());
        check(on(() -> session.state.plans.size() == 4), "one more plan");
        Draft back = on(() -> Draft.of(session.state.plans.get(3)));
        check(back.name.equals(plan.cleanName()) && back.steps.size() == 2
                && back.steps.get(0).line().equals(plan.steps.get(0).line())
                && back.steps.get(1).line().equals(plan.steps.get(1).line()), "read back " + back.encode());
        // What the editor compares to send nothing.
        check(java.util.Arrays.equals(on(() -> back.current(session.state)).args(), back.args()), "unchanged");
        back.steps.get(0).rooms.add("9");
        check(on(() -> back.missingRooms(session.state)), "room gone");
        back.steps.get(0).rooms.remove("9");

        // A change of the steps alone is news.
        back.steps.get(1).suction = 4;
        saved("plan_save", back.args());
        check(on(() -> session.state.plans.get(3).steps.get(1).suction == 4), "changed step");

        Draft schedule = Draft.newSchedule();
        schedule.plan = back.id;
        schedule.days = 0b1000001;
        schedule.hour = 23;
        schedule.minute = 5;
        check(Draft.decode(schedule.encode()).encode().equals(schedule.encode()), "schedule kept");
        check(schedule.args()[2].equals("days=[1,7]"), "days");
        saved("schedule_save", schedule.args());
        Draft made = on(() -> Draft.of(session.state.schedules.get(2)));
        check(made.days == schedule.days && made.plan.equals(back.id) && made.hour == 23 && made.on && made.repeat, "schedule read");

        refused("plan_in_use", "plan_delete", "plan=" + back.id);
        refused("same_time", "schedule_save", schedule.args());
        made.minute = 6;
        saved("schedule_save", made.args());
        check(on(() -> session.state.schedules.get(2).minute == 6 && session.state.schedules.size() == 3), "time changed");
        saved("schedule_delete", "schedule=" + made.id);
        check(on(() -> session.state.schedule(made.id) == null), "schedule gone");
        saved("plan_delete", "plan=" + back.id);
        check(on(() -> session.state.plan(back.id) == null), "plan gone");

        for (int i = 0; i < 3; i++) saved("plan_save", plan.args());
        refused("too_many", "plan_save", plan.args());
    }

    private static void saved(String action, String... args) throws Exception {
        Session.Pending p = on(() -> session.send(action, action, args));
        check(p != null, "taken " + action);
        until(action, () -> session.pending == null);
        check(p.sent, "accepted " + action);
    }

    private static void refused(String reason, String action, String... args) throws Exception {
        int before = on(() -> reasons.size());
        Session.Pending p = on(() -> session.send(action, action, args));
        check(p != null, "taken " + action);
        until(reason, () -> session.pending == null && reasons.size() > before);
        check(!p.sent && reasons.get(before).equals(reason), reason + ": " + reasons);
    }

    private static void preview(String path) throws Exception {
        MapData m = on(() -> session.map);
        int[] colors = new int[256];
        int[] rooms = {0xFFA9C7E8, 0xFFB5D9B0, 0xFFEFD29B, 0xFFD4BCE6};
        for (int i = 1; i < 254; i++) colors[i] = rooms[i % 4];
        colors[254] = 0xFFDAD8D4;
        colors[255] = 0xFF54514D;
        long began = System.nanoTime();
        MapData.Picture p = m.picture(colors);
        long took = (System.nanoTime() - began) / 1_000_000;
        check(p != null && p.scale == 4, "picture");
        System.out.println("map picture " + p.width * p.scale + "x" + p.height * p.scale + " in " + took + " ms (64-bit core)");
        check(m.roomAt(m.rooms.get(0).x, m.rooms.get(0).y, 0) == 1, "tap on a label");
        check(m.roomAt(-1, 0, 3) == 0 && m.roomAt(0, 0, 0) == 0, "tap outside");
        BufferedImage image = new BufferedImage(p.width * p.scale, p.height * p.scale, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, image.getWidth(), image.getHeight(), p.pixels, 0, image.getWidth());
        ImageIO.write(image, "png", new File(path));
    }

    private static void order(String action, String... args) throws Exception {
        on(() -> { session.send(action, action, args); return null; });
    }

    private static void trouble(String kind) throws Exception {
        check(control.call("/__test", "{\"fail\":\"" + kind + "\"}", null, 5000, 1000, null).status == 200, kind);
    }

    private static String text(Relay.Reply r) {
        return new String(r.body, StandardCharsets.UTF_8);
    }

    private static <T> T on(Callable<T> c) throws Exception {
        return main.submit(c).get();
    }

    private static void until(String what, Callable<Boolean> done) throws Exception {
        for (int i = 0; i < 600; i++) {
            if (on(done)) return;
            Thread.sleep(50);
        }
        check(false, "timed out: " + what);
    }

    private static void check(boolean ok, String what) {
        if (ok) return;
        System.err.println("FAIL " + what);
        System.exit(1);
    }
}
