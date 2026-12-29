package ar.fran.bloody.vacuum;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** What the relay last said, as the core read it. Ids are kept as the JSON tokens they came as. */
final class State {
    static final class Room { String id, name; }
    static final class Plan {
        String id, name;
        String[] rooms;
        /** From the relay's own file: it can only be run. */
        boolean own;
        /** Empty when the app cannot show them. */
        final List<Step> steps = new ArrayList<>();

        boolean editable() { return !own && !steps.isEmpty(); }
    }

    /** One cleaning of a saved plan; no rooms is the whole home. */
    static final class Step {
        List<String> rooms;
        int mode, suction, water, times, path;
        boolean dust, wash;

        static Step read(String[] f, int from) {
            Step x = new Step();
            x.rooms = new ArrayList<>();
            if (!f[from].isEmpty()) java.util.Collections.addAll(x.rooms, f[from].split(","));
            x.mode = Integer.parseInt(f[from + 1]);
            x.suction = Integer.parseInt(f[from + 2]);
            x.water = Integer.parseInt(f[from + 3]);
            x.times = Integer.parseInt(f[from + 4]);
            x.path = Integer.parseInt(f[from + 5]);
            x.dust = f[from + 6].equals("1");
            x.wash = f[from + 7].equals("1");
            return x;
        }

        /** As the core writes a step, without the key. */
        String line() {
            return String.join(",", rooms) + "\t" + mode + "\t" + suction + "\t" + water + "\t" + times + "\t" + path + "\t"
                    + (dust ? 1 : 0) + "\t" + (wash ? 1 : 0);
        }

        Step copy() {
            return read(line().split("\t", -1), 0);
        }
    }

    static final class Schedule { String id, plan; boolean on, repeat; int days, hour, minute; }
    static final class Supply { String id; int percent, hours; }
    static final class Setting { String key; long value; boolean bool; }

    long version, at;
    boolean online, stale, charging;
    String activity = "unknown", statusKey = "", fault = "";
    int battery = -1, area = -1, minutes = -1, progress = -1, mode = -1, suction = -1, water = -1, times = -1, volume = -1, dnd = -1;
    /** Null when the base station was not reported. */
    int[] station;
    final List<Setting> settings = new ArrayList<>();
    final List<Supply> supplies = new ArrayList<>();
    final List<Room> rooms = new ArrayList<>();
    final List<Plan> plans = new ArrayList<>();
    final List<Schedule> schedules = new ArrayList<>();
    final List<String> can = new ArrayList<>();

    /** Null when the text is not a state. */
    static State read(String json) {
        try {
            return parse(json);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static State parse(String json) {
        String lines = Core.run(Core.STATE, json);
        if (lines == null) return null;
        State s = new State();
        Map<String, String> one = new LinkedHashMap<>();
        for (String line : lines.split("\n")) {
            String[] f = line.split("\t", -1);
            switch (f[0]) {
                case "setting": {
                    Setting x = new Setting();
                    x.key = f[1];
                    x.value = Long.parseLong(f[2]);
                    x.bool = f[3].equals("b");
                    s.settings.add(x);
                    break;
                }
                case "supply": {
                    Supply x = new Supply();
                    x.id = f[1];
                    x.percent = number(f[2]);
                    x.hours = number(f[3]);
                    s.supplies.add(x);
                    break;
                }
                case "room": {
                    Room x = new Room();
                    x.id = f[1];
                    x.name = f[2];
                    s.rooms.add(x);
                    break;
                }
                case "plan": {
                    Plan x = new Plan();
                    x.id = f[1];
                    x.name = f[2];
                    x.rooms = f[3].isEmpty() ? new String[0] : f[3].split(",");
                    x.own = !f[4].equals("0");
                    s.plans.add(x);
                    break;
                }
                case "step":
                    s.plans.get(s.plans.size() - 1).steps.add(Step.read(f, 1));
                    break;
                case "schedule": {
                    Schedule x = new Schedule();
                    x.id = f[1];
                    x.on = !f[2].equals("0");
                    x.days = number(f[3]);
                    x.repeat = !f[4].equals("0");
                    x.hour = number(f[5]);
                    x.minute = number(f[6]);
                    x.plan = f[7];
                    s.schedules.add(x);
                    break;
                }
                case "station":
                    s.station = new int[]{number(f[1]), number(f[2]), number(f[3]), number(f[4]), number(f[5])};
                    break;
                case "can":
                    s.can.add(f[1]);
                    break;
                default:
                    one.put(f[0], f.length > 1 ? f[1] : "");
            }
        }
        s.version = Long.parseLong(one.get("v"));
        s.at = Long.parseLong(one.get("at"));
        s.online = !one.get("online").equals("0");
        s.stale = !one.get("stale").equals("0");
        s.charging = !one.get("charging").equals("0");
        s.activity = one.get("activity");
        s.statusKey = one.get("statusKey");
        s.fault = one.get("fault");
        s.battery = number(one.get("battery"));
        s.area = number(one.get("area"));
        s.minutes = number(one.get("minutes"));
        s.progress = number(one.get("progress"));
        s.mode = number(one.get("mode"));
        s.suction = number(one.get("suction"));
        s.water = number(one.get("water"));
        s.times = number(one.get("times"));
        s.volume = number(one.get("volume"));
        s.dnd = number(one.get("dnd"));
        return s;
    }

    private static int number(String s) {
        return (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, Long.parseLong(s)));
    }

    /** Whether an order can be offered; {@code name} is for {@code set}, empty otherwise. */
    boolean can(String action, String name) {
        return "1".equals(Core.run(Core.ALLOWED, action + "\t" + name + "\t" + String.join(",", can)));
    }

    boolean can(String action) { return can(action, ""); }

    /** The order buttons of the main screen, the highlighted one first. */
    String[] buttons(int selected) {
        String r = Core.run(Core.BUTTONS, activity + "\t" + (online ? 1 : 0) + "\t" + selected + "\t" + task() + "\t" + statusKey + "\t" + String.join(",", can));
        return r == null || r.isEmpty() ? new String[0] : r.split(",");
    }

    /** The base station's task; -1 when not reported. */
    private int task() {
        return station == null ? -1 : station[0];
    }

    /** Whether something is running, so that nothing else may be started. */
    boolean busy() {
        return "1".equals(Core.run(Core.BUSY, activity + "\t" + task() + "\t" + statusKey));
    }

    String roomName(String id) {
        for (Room r : rooms) if (r.id.equals(id)) return r.name;
        return id;
    }

    Plan plan(String id) {
        for (Plan p : plans) if (p.id.equals(id)) return p;
        return null;
    }

    Schedule schedule(String id) {
        for (Schedule x : schedules) if (x.id.equals(id)) return x;
        return null;
    }

    boolean hasRoom(String id) {
        for (Room r : rooms) if (r.id.equals(id)) return true;
        return false;
    }

    /** The plans the robot keeps: the ones that count for its limit and that a schedule can run. */
    List<Plan> robotPlans() {
        List<Plan> out = new ArrayList<>();
        for (Plan p : plans) if (!p.own) out.add(p);
        return out;
    }

    /** Everything an order can change: a pending button waits until this differs. */
    String signature() {
        StringBuilder b = new StringBuilder(activity).append(' ').append(station == null ? 0 : station[0])
                .append(' ').append(mode).append(' ').append(suction).append(' ').append(water).append(' ').append(times)
                .append(' ').append(volume).append(' ').append(dnd);
        for (Setting x : settings) b.append(' ').append(x.key).append(x.value);
        // Names have no tabs or line breaks, so these keep the parts apart.
        for (Plan p : plans) {
            b.append('\n').append(p.id).append('\t').append(p.name).append('\t').append(String.join(",", p.rooms)).append('\t').append(p.own);
            for (Step x : p.steps) b.append('\t').append(x.line());
        }
        for (Schedule x : schedules) {
            b.append('\n').append(x.id).append('\t').append(x.on).append('\t').append(x.days).append('\t').append(x.repeat).append('\t')
                    .append(x.hour).append(':').append(x.minute).append('\t').append(x.plan);
        }
        return b.toString();
    }
}
