package ar.fran.bloody.vacuum;

import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import ar.fran.bloody.Ui;

/** State at a glance, the map with its rooms, and only the orders that make sense now. */
final class Home {
    private final MainActivity a;
    private TextView age;

    Home(MainActivity a) {
        this.a = a;
    }

    void fill(LinearLayout body, LinearLayout bottom) {
        Session session = a.session;
        State s = session.state;
        LinearLayout side = a.column(), main = side;
        age = null;
        if (a.wide() && s != null) {
            LinearLayout both = new LinearLayout(a);
            main = a.column();
            both.addView(main, new LinearLayout.LayoutParams(0, -2, 1));
            both.addView(side, new LinearLayout.LayoutParams(0, -2, 1));
            body.addView(both);
        } else {
            body.addView(side);
        }
        String trouble = trouble(session);
        if (s == null) {
            if (trouble == null) add(side, Ui.empty(a, R.drawable.ic_robot, a.getString(R.string.loading), null));
            else add(side, banner(trouble));
            repair(side, session);
            return;
        }

        LinearLayout status = Ui.card(a);
        status.setPadding(Ui.dp(a, 16), Ui.dp(a, 12), Ui.dp(a, 16), Ui.dp(a, 12));
        LinearLayout head = new LinearLayout(a);
        head.setGravity(Gravity.CENTER_VERTICAL);
        // With large text the battery goes under the state, so that no word breaks.
        if (large()) {
            head.setOrientation(LinearLayout.VERTICAL);
            head.setGravity(Gravity.START);
        }
        TextView title = Ui.title(a, Texts.status(a, s));
        cap(title);
        // A long state keeps away from the battery.
        if (title.length() > 16) title.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, title.getTextSize() * 0.85f);
        LinearLayout.LayoutParams lead = large() ? new LinearLayout.LayoutParams(-1, -2) : new LinearLayout.LayoutParams(0, -2, 1);
        if (!large()) lead.setMarginEnd(Ui.dp(a, 12));
        head.addView(title, lead);
        if (s.battery >= 0) {
            TextView battery = Ui.figure(a, s.battery + "%", 26);
            cap(battery);
            battery.setContentDescription(a.getString(R.string.battery, s.battery));
            head.addView(battery);
        }
        status.addView(head);
        StringBuilder more = new StringBuilder();
        if (s.activity.equals("cleaning") || s.activity.equals("paused") || s.activity.equals("returning")) {
            if (s.progress > 0) join(more, a.getString(R.string.done_percent, s.progress));
            if (s.area >= 0) join(more, a.getString(R.string.area, String.format("%.1f", s.area / 10f)));
            if (s.minutes >= 0) join(more, a.getString(R.string.minutes, s.minutes));
        }
        if (s.activity.equals("station") && s.station != null && s.station[0] == 1 && s.station[2] > 0) {
            join(more, a.getString(R.string.dry_left, s.station[2] / 60, s.station[2] % 60));
        }
        if (more.length() > 0) status.addView(Ui.detail(a, more));
        age = Ui.detail(a, "");
        status.addView(age);
        refreshAge();
        add(main, status);

        if (trouble != null) add(main, banner(trouble));
        repair(main, session);
        if (!s.online) add(main, banner(a.getString(R.string.offline_help)));
        if (!s.fault.isEmpty()) add(main, banner(Texts.fault(a, s.fault)));
        else if (s.activity.equals("error")) add(main, banner(a.getString(R.string.fault_state)));

        a.selected.removeIf(id -> {
            for (State.Room r : s.rooms) if (r.id.equals(id)) return false;
            return true;
        });
        if (!a.canChooseRooms()) a.selected.clear();
        LinearLayout card = Ui.card(a);
        if (session.map != null) {
            if (a.map.getParent() != null) ((android.view.ViewGroup) a.map.getParent()).removeView(a.map);
            a.map.show(session.map, a.selected);
            card.addView(a.map);
        } else {
            card.addView(Ui.row(a, R.drawable.ic_robot, a.getString(R.string.no_map), null, null));
        }
        add(main, card);

        if (!s.rooms.isEmpty()) add(side, rooms(s));

        LinearLayout choices = Ui.card(a);
        choices.addView(next(Ui.row(a, 0, a.getString(R.string.cleaning_options), summary(s), v -> a.go(MainActivity.CLEANING))));
        choices.addView(next(Ui.row(a, 0, a.getString(R.string.plans), null, v -> a.go(MainActivity.PLANS))));
        add(side, choices);

        actions(bottom, main, side, session, s);
    }

    private String trouble(Session session) {
        switch (session.problem) {
            case Session.UNREACHABLE: return a.getString(R.string.err_unreachable);
            case Session.WRONG_CERTIFICATE: return a.getString(R.string.err_certificate);
            case Session.UNPAIRED: return a.getString(R.string.err_unpaired);
            case Session.TOO_MANY: return a.getString(R.string.err_too_many);
            case Session.BAD_ANSWER: return a.getString(R.string.err_answer);
            default: return null;
        }
    }

    private void repair(LinearLayout into, Session session) {
        if (session.problem == Session.UNPAIRED || session.problem == Session.WRONG_CERTIFICATE) {
            add(into, Ui.secondary(a, a.getString(R.string.pair_title), v -> a.go(MainActivity.PAIR)));
        }
    }

    private View banner(String text) {
        TextView t = Ui.body(a, text);
        t.setPadding(Ui.dp(a, 16), Ui.dp(a, 12), Ui.dp(a, 16), Ui.dp(a, 12));
        android.graphics.drawable.GradientDrawable d = Ui.shape(a, a.getColor(R.color.tint), 14);
        d.setStroke(Ui.dp(a, 1), a.getColor(R.color.accent));
        t.setBackground(d);
        t.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        return t;
    }

    void add(LinearLayout into, View v) {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-1, -2);
        l.setMargins(Ui.dp(a, 16), 0, Ui.dp(a, 16), Ui.dp(a, 12));
        into.addView(v, l);
    }

    /** An arrow at the end: this line opens something. */
    private LinearLayout next(LinearLayout row) {
        android.widget.ImageView i = new android.widget.ImageView(a);
        i.setImageDrawable(Ui.icon(a, R.drawable.ic_next, R.color.text_dim, 20));
        i.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-2, -2);
        l.gravity = Gravity.CENTER_VERTICAL;
        l.setMarginStart(Ui.dp(a, 12));
        row.addView(i, l);
        return row;
    }

    static void join(StringBuilder b, String s) {
        if (b.length() > 0) b.append(" · ");
        b.append(s);
    }

    /** How old the shown state is; nothing while it is current. */
    void refreshAge() {
        Session session = a.session;
        if (age == null || session == null || session.state == null) return;
        State s = session.state;
        if (session.fresh && !s.stale && session.problem == Session.FINE) {
            age.setVisibility(View.GONE);
            return;
        }
        long then = s.stale && s.at > 0 ? s.at : session.received;
        String r = Core.run(Core.AGE, System.currentTimeMillis() + "\t" + Math.max(0, then));
        String[] f = r == null ? new String[]{"-1", "0"} : r.split(" ");
        int n = Integer.parseInt(f[1]);
        age.setText(f[0].equals("0") ? a.getString(R.string.as_of_now) : f[0].equals("1") ? a.getString(R.string.as_of_minutes, n)
                : f[0].equals("2") ? a.getString(R.string.as_of_hours, n) : f[0].equals("3") ? a.getString(R.string.as_of_days, n)
                : a.getString(R.string.as_of_unknown));
        age.setVisibility(View.VISIBLE);
    }

    /** The rooms as words too: easy to tap and to hear. */
    private View rooms(State s) {
        Flow row = new Flow(a);
        boolean choose = a.canChooseRooms();
        for (State.Room room : s.rooms) {
            row.addView(Flow.chip(a, room.name, a.selected.contains(room.id), choose, () -> a.toggleRoom(room.id)));
        }
        return row;
    }

    private String summary(State s) {
        StringBuilder b = new StringBuilder();
        String[] modes = {a.getString(R.string.mode_vacuum), a.getString(R.string.mode_mop), a.getString(R.string.mode_both),
                a.getString(R.string.mode_then)};
        String[] suction = {a.getString(R.string.suction_1), a.getString(R.string.suction_2), a.getString(R.string.suction_3),
                a.getString(R.string.suction_4)};
        String[] water = {a.getString(R.string.water_0), a.getString(R.string.water_1), a.getString(R.string.water_2),
                a.getString(R.string.water_3)};
        if (s.mode >= 1 && s.mode <= 4) join(b, modes[s.mode - 1]);
        if (s.suction >= 1 && s.suction <= 4) join(b, suction[s.suction - 1]);
        if (s.water >= 0 && s.water <= 3) join(b, a.getString(R.string.water) + ": " + water[s.water]);
        if (s.times >= 1 && s.times <= 3) join(b, "×" + s.times);
        return b.toString();
    }

    /** The lead of the screen is big already: large text grows it only so far. */
    private void cap(TextView t) {
        float sp = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 26,
                a.getResources().getDisplayMetrics());
        t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Math.min(sp, Ui.dp(a, 38)));
    }

    private boolean large() {
        return a.getResources().getConfiguration().fontScale > 1.3f;
    }

    /** The orders, at the bottom; on a short screen or with large text only the first one stays there. */
    private void actions(LinearLayout bottom, LinearLayout main, LinearLayout side, Session session, State s) {
        if (session.problem != Session.FINE || !s.online) return;
        String[] buttons = s.buttons(a.selected.size());
        boolean locate = s.can("locate");
        LinearLayout box = a.column();
        box.setPadding(Ui.dp(a, 16), Ui.dp(a, 8), Ui.dp(a, 16), Ui.dp(a, 8));
        // With large text the buttons stack so that no word is cut.
        boolean stacked = large();
        boolean cramped = stacked || a.getResources().getConfiguration().screenHeightDp < 480;
        boolean narrow = a.getResources().getConfiguration().screenWidthDp < 360;
        // While something runs, the way to start stays in sight, off.
        String start = a.selected.isEmpty() ? "start" : "clean_rooms";
        if (s.busy() && s.can(start)) {
            TextView off = order(start, false);
            off.setEnabled(false);
            off.setAlpha(0.4f);
            if (cramped) {
                add(side, off);
            } else {
                LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-1, -2);
                l.bottomMargin = Ui.dp(a, 8);
                box.addView(off, l);
            }
        }
        if (buttons.length == 0) {
            if (session.fresh && !s.busy()) {
                TextView t = Ui.detail(a, a.getString(R.string.nothing_allowed));
                t.setGravity(Gravity.CENTER);
                box.addView(t);
            }
            // Finding the robot may be all the server allows: then it is the action, in words.
            if (locate) {
                Session.Pending p = session.pending;
                TextView find = Ui.primary(a, a.getString(p == null ? R.string.locate : R.string.sending), v -> a.send("locate", "locate"));
                boolean may = a.live() && p == null;
                find.setEnabled(may);
                find.setAlpha(may || p != null ? 1 : 0.4f);
                LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-1, -2);
                l.topMargin = Ui.dp(a, 8);
                box.addView(find, l);
            }
        } else {
            LinearLayout row = new LinearLayout(a);
            row.setBaselineAligned(false);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setOrientation(stacked ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
            // A single order has the find button beside it, not alone on a line.
            boolean beside = !stacked && buttons.length == 1;
            for (int i = beside ? 0 : 1; i < buttons.length; i++) {
                LinearLayout.LayoutParams l = stacked ? new LinearLayout.LayoutParams(-1, -2) : new LinearLayout.LayoutParams(0, -2, 1);
                if (!stacked && row.getChildCount() > 0) l.setMarginStart(Ui.dp(a, 8));
                if (stacked && row.getChildCount() > 0) l.topMargin = Ui.dp(a, 8);
                TextView t = order(buttons[i], i == 0);
                // Words that wrap in one button make them all as tall.
                if (narrow && !stacked && buttons.length > 2) t.setMinLines(2);
                row.addView(t, l);
            }
            if (!beside) box.addView(order(buttons[0], true), new LinearLayout.LayoutParams(-1, -2));
            if (locate) {
                // Stacked there is room for words.
                View find = stacked ? Ui.secondary(a, a.getString(R.string.locate), v -> a.send("locate", "locate"))
                        : Ui.iconButton(a, R.drawable.ic_find, a.getString(R.string.locate), true, v -> a.send("locate", "locate"));
                boolean may = a.live() && a.session.pending == null;
                find.setEnabled(may);
                find.setAlpha(may ? 1 : 0.4f);
                LinearLayout.LayoutParams l = stacked ? new LinearLayout.LayoutParams(-1, -2)
                        : new LinearLayout.LayoutParams(Ui.dp(a, 56), Ui.dp(a, 56));
                if (!stacked && row.getChildCount() > 0) l.setMarginStart(Ui.dp(a, 8));
                if (stacked && row.getChildCount() > 0) l.topMargin = Ui.dp(a, 8);
                row.addView(find, l);
            }
            if (row.getChildCount() > 0) {
                LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-1, -2);
                if (!beside) l.topMargin = Ui.dp(a, 8);
                // Right under the state, where they are seen; on a wide screen at the top of the other column.
                if (cramped && !beside) {
                    add(side, row);
                    side.removeView(row);
                    side.addView(row, main == side ? 1 : 0);
                }
                else box.addView(row, l);
            }
        }
        bottom.addView(box, new LinearLayout.LayoutParams(Math.min(a.getResources().getDisplayMetrics().widthPixels, Ui.dp(a, 640)), -2));
    }

    private TextView order(String action, boolean first) {
        int name;
        switch (action) {
            case "clean_rooms": name = R.string.clean_selected; break;
            case "pause": name = R.string.pause; break;
            case "resume": name = R.string.resume; break;
            case "stop": name = R.string.stop; break;
            case "dock": name = R.string.to_base; break;
            case "stop_station": name = R.string.stop_station; break;
            default: name = R.string.clean_all;
        }
        String text = action.equals("clean_rooms") ? a.getString(name, a.selected.size()) : a.getString(name);
        Session.Pending p = a.session.pending;
        if (p != null && p.what.equals(action)) text = a.getString(p.sent ? R.string.waiting : R.string.sending);
        View.OnClickListener click = v -> {
            if (action.equals("clean_rooms")) a.send(action, action, "rooms=[" + String.join(",", a.selected) + "]");
            else a.send(action, action);
        };
        TextView t = first ? Ui.primary(a, text, click) : Ui.secondary(a, text, click);
        boolean may = a.live() && p == null;
        t.setEnabled(may);
        t.setAlpha(may || p != null && p.what.equals(action) ? 1 : 0.4f);
        return t;
    }
}
