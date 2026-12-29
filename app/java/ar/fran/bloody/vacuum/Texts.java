package ar.fran.bloody.vacuum;

import android.content.Context;
import java.time.DayOfWeek;
import java.time.format.TextStyle;

/** Words for what the relay reports. */
final class Texts {
    private Texts() {}

    static String status(Context c, State s) {
        if (!s.online) return c.getString(R.string.st_offline);
        int id;
        // Drying takes hours: say what the base is at.
        if (s.activity.equals("station") && s.station != null && s.station[0] >= 1 && s.station[0] <= 3) {
            return c.getString(s.station[0] == 1 ? R.string.base_drying : s.station[0] == 2 ? R.string.base_emptying : R.string.base_washing);
        }
        switch (s.statusKey) {
            case "sweeping": id = R.string.st_sweeping; break;
            case "mopping": id = R.string.st_mopping; break;
            case "sweepingandmopping": id = R.string.st_both; break;
            case "charged": id = R.string.st_charged; break;
            case "breakcharging":
            case "multitaskrecharge":
            case "goingtochargebreak": id = R.string.st_recharge; break;
            case "goingtowash":
            case "washbreak": id = R.string.st_wash; break;
            case "remote": id = R.string.st_remote; break;
            case "mapping":
            case "mappingpaused":
            case "goingtochargemapping": id = R.string.st_mapping; break;
            case "updating": id = R.string.st_updating; break;
            default: id = activity(s.activity);
        }
        return c.getString(id);
    }

    private static int activity(String a) {
        switch (a) {
            case "idle": return R.string.st_idle;
            case "cleaning": return R.string.st_cleaning;
            case "paused": return R.string.st_paused;
            case "returning": return R.string.st_returning;
            case "charging": return R.string.st_charging;
            case "station": return R.string.st_station;
            case "error": return R.string.st_error;
            default: return R.string.st_unknown;
        }
    }

    static String fault(Context c, String code) {
        switch (code) {
            case "210002": return c.getString(R.string.fault_wheels_air);
            case "210005": return c.getString(R.string.fault_blocked);
            case "210009": return c.getString(R.string.fault_dock);
            case "210013": return c.getString(R.string.fault_dustbox);
            case "210031": return c.getString(R.string.fault_clean_water);
            case "210032": return c.getString(R.string.fault_dirty_water);
            case "320004": return c.getString(R.string.fault_wheel);
            default: return c.getString(R.string.fault_other, code);
        }
    }

    /** Why the relay refused, in words; a code it does not know is shown as it came. */
    static String reason(Context c, String code) {
        switch (code) {
            case "robot_busy": return c.getString(R.string.why_robot_busy);
            case "too_many": return c.getString(R.string.why_too_many);
            case "same_time": return c.getString(R.string.why_same_time);
            case "plan_in_use": return c.getString(R.string.why_plan_in_use);
            case "not_enabled": return c.getString(R.string.not_allowed);
            case "robot_unknown": return c.getString(R.string.why_robot);
            case "nothing_running": return c.getString(R.string.why_nothing);
            case "busy": return c.getString(R.string.why_busy);
            case "cannot_record": return c.getString(R.string.why_record);
            default:
                return code.startsWith("robot_code_") ? c.getString(R.string.why_code, code.substring(11)) : code;
        }
    }

    static String supply(Context c, String id) {
        switch (id.toLowerCase(java.util.Locale.ROOT).replace("_", "").replace("-", "").replace(" ", "")) {
            case "mainbrush": return c.getString(R.string.supply_main);
            case "sidebrush": return c.getString(R.string.supply_side);
            case "filter": return c.getString(R.string.supply_filter);
            case "mop": return c.getString(R.string.supply_mop);
            case "detergent": return c.getString(R.string.supply_detergent);
            case "dustbag": return c.getString(R.string.supply_bag);
            default: return id;
        }
    }

    static String setting(Context c, String key) {
        switch (key) {
            case "child_lock": return c.getString(R.string.set_child_lock);
            case "carpet_boost": return c.getString(R.string.set_carpet_boost);
            case "resume_after_charge": return c.getString(R.string.set_resume);
            case "auto_dust": return c.getString(R.string.set_auto_empty);
            case "mop_wash": return c.getString(R.string.set_auto_wash);
            case "auto_dry": return c.getString(R.string.set_auto_dry);
            default:
                String s = key.replace('_', ' ').trim();
                return s.isEmpty() ? key : Character.toUpperCase(s.charAt(0)) + s.substring(1);
        }
    }

    /** {@code mask}: bit 0 Monday to bit 6 Sunday. */
    static String days(Context c, int mask, boolean repeat) {
        if (mask == 0) return c.getString(repeat ? R.string.every_day : R.string.once);
        String names;
        if (mask == 127) names = c.getString(R.string.every_day);
        else if (mask == 31) names = c.getString(R.string.weekdays);
        else if (mask == 96) names = c.getString(R.string.weekends);
        else {
            StringBuilder b = new StringBuilder();
            for (int d = 0; d < 7; d++) {
                if ((mask & 1 << d) == 0) continue;
                if (b.length() > 0) b.append(", ");
                b.append(DayOfWeek.of(d + 1).getDisplayName(TextStyle.SHORT, c.getResources().getConfiguration().getLocales().get(0)));
            }
            names = b.toString();
        }
        return repeat ? names : names + " · " + c.getString(R.string.once);
    }
}
