package ar.fran.bloody.vacuum;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** A saved plan or a schedule while it is being edited: plain data, kept as lines across screen changes. */
final class Draft {
    /** The limits of the contract. */
    static final int STEPS = 5, NAME_BYTES = 21, PLANS = 5, SCHEDULES = 10;

    boolean schedule;
    /** "0" for a new one. */
    String id = "0";

    String name = "";
    final List<State.Step> steps = new ArrayList<>();

    /** A schedule's saved plan, empty when none is chosen; {@code days}: bit 0 Monday to bit 6 Sunday. */
    String plan = "";
    int days, hour = 9, minute;
    boolean repeat = true, on = true;

    boolean isNew() {
        return id.equals("0");
    }

    /** A new plan with one step that starts from how the robot is set now. */
    static Draft newPlan(State s) {
        Draft d = new Draft();
        d.steps.add(newStep(s));
        return d;
    }

    static State.Step newStep(State s) {
        State.Step x = new State.Step();
        x.rooms = new ArrayList<>();
        x.mode = s.mode >= 1 && s.mode <= 4 ? s.mode : 3;
        x.suction = s.suction >= 1 && s.suction <= 4 ? s.suction : 2;
        x.water = s.water >= 0 && s.water <= 3 ? s.water : 2;
        x.times = s.times >= 1 && s.times <= 3 ? s.times : 1;
        x.path = 2;
        for (State.Setting v : s.settings) if (v.key.equals("path") && v.value >= 1 && v.value <= 3) x.path = (int) v.value;
        x.dust = true;
        x.wash = true;
        return x;
    }

    static Draft of(State.Plan p) {
        Draft d = new Draft();
        d.id = p.id;
        d.name = p.name;
        for (State.Step x : p.steps) d.steps.add(x.copy());
        return d;
    }

    static Draft newSchedule() {
        Draft d = new Draft();
        d.schedule = true;
        return d;
    }

    static Draft of(State.Schedule x) {
        Draft d = newSchedule();
        d.id = x.id;
        d.plan = x.plan;
        d.days = x.days & 127;
        if (x.hour >= 0 && x.hour < 24 && x.minute >= 0 && x.minute < 60) {
            d.hour = x.hour;
            d.minute = x.minute;
        }
        d.repeat = x.repeat;
        d.on = x.on;
        return d;
    }

    /** What is in the state now under this id, as a draft; null when it is gone or cannot be edited. */
    Draft current(State s) {
        if (schedule) {
            State.Schedule x = s.schedule(id);
            return x == null ? null : of(x);
        }
        State.Plan p = s.plan(id);
        return p == null || !p.editable() ? null : of(p);
    }

    boolean exists(State s) {
        return schedule ? s.schedule(id) != null : s.plan(id) != null;
    }

    int nameBytes() {
        return cleanName().getBytes(StandardCharsets.UTF_8).length;
    }

    /** As it is sent: no control characters, no spaces around. */
    String cleanName() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            b.append(Character.isISOControl(c) ? ' ' : c);
        }
        return b.toString().trim();
    }

    /** Whether a step names a room the robot no longer has. */
    boolean missingRooms(State s) {
        if (s.rooms.isEmpty()) return false;
        for (State.Step x : steps) {
            for (String room : x.rooms) if (!s.hasRoom(room)) return true;
        }
        return false;
    }

    /** The {@code key=json} lines of the order that saves it. */
    String[] args() {
        if (schedule) {
            StringBuilder list = new StringBuilder("[");
            for (int d = 0; d < 7; d++) {
                if ((days & 1 << d) == 0) continue;
                if (list.length() > 1) list.append(',');
                list.append(d + 1);
            }
            return new String[]{"schedule=" + id, "plan=" + plan, "days=" + list.append(']'), "hour=" + hour, "minute=" + minute,
                    "repeat=" + repeat, "on=" + on};
        }
        StringBuilder list = new StringBuilder("[");
        for (State.Step x : steps) {
            if (list.length() > 1) list.append(',');
            list.append("{\"rooms\":[").append(String.join(",", x.rooms)).append("],\"mode\":").append(x.mode)
                    .append(",\"suction\":").append(x.suction).append(",\"water\":").append(x.water)
                    .append(",\"times\":").append(x.times).append(",\"path\":").append(x.path)
                    .append(",\"dust\":").append(x.dust).append(",\"wash\":").append(x.wash).append('}');
        }
        return new String[]{"plan=" + id, "name=" + quote(cleanName()), "steps=" + list.append(']')};
    }

    private static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    /** All of it as lines, to keep it and to tell whether it changed. */
    String encode() {
        StringBuilder b = new StringBuilder();
        if (schedule) {
            b.append("schedule\n").append(id).append('\n').append(plan).append('\n').append(days).append('\n').append(hour)
                    .append('\n').append(minute).append('\n').append(repeat).append('\n').append(on);
            return b.toString();
        }
        b.append("plan\n").append(id).append('\n').append(name.replace('\n', ' '));
        for (State.Step x : steps) b.append('\n').append(x.line());
        return b.toString();
    }

    /** Null when the text is not one. */
    static Draft decode(String text) {
        if (text == null) return null;
        try {
            String[] f = text.split("\n", -1);
            Draft d = new Draft();
            d.schedule = f[0].equals("schedule");
            d.id = f[1];
            if (d.schedule) {
                d.plan = f[2];
                d.days = Integer.parseInt(f[3]);
                d.hour = Integer.parseInt(f[4]);
                d.minute = Integer.parseInt(f[5]);
                d.repeat = Boolean.parseBoolean(f[6]);
                d.on = Boolean.parseBoolean(f[7]);
            } else {
                d.name = f[2];
                for (int i = 3; i < f.length; i++) d.steps.add(State.Step.read(f[i].split("\t", -1), 0));
            }
            return d;
        } catch (RuntimeException e) {
            return null;
        }
    }
}
