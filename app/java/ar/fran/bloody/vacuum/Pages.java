package ar.fran.bloody.vacuum;

import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import ar.fran.bloody.Look;
import ar.fran.bloody.Sheet;
import ar.fran.bloody.Ui;
import java.text.DateFormat;
import java.util.Calendar;

/** Cleaning options, saved plans, base station, schedules, supplies and settings. */
final class Pages {
    private final MainActivity a;

    Pages(MainActivity a) {
        this.a = a;
    }

    void fill(int page, LinearLayout body) {
        State s = a.session.state;
        if (page == MainActivity.SETTINGS) {
            settings(body, s);
            return;
        }
        if (s == null) {
            add(body, Ui.empty(a, R.drawable.ic_robot, a.getString(R.string.loading), null));
            return;
        }
        if (!a.live()) {
            add(body, Ui.detail(a, a.getString(a.session.fresh && !s.online ? R.string.offline_help
                    : a.session.problem == Session.FINE ? R.string.loading : R.string.err_unreachable)));
        }
        if (page == MainActivity.CLEANING) cleaning(body, s);
        else if (page == MainActivity.PLANS) plans(body, s);
        else if (page == MainActivity.BASE) base(body, s);
        else if (page == MainActivity.SCHEDULES) schedules(body, s);
        else supplies(body, s);
    }

    void add(LinearLayout into, View v) {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-1, -2);
        l.setMargins(Ui.dp(a, 16), 0, Ui.dp(a, 16), Ui.dp(a, 12));
        into.addView(v, l);
    }

    private boolean idle() {
        return a.live() && a.session.pending == null;
    }

    /** The value being set while its order is pending; null otherwise. */
    private String asked(String what) {
        Session.Pending p = a.session.pending;
        return p != null && p.what.startsWith(what + "=") ? p.what.substring(what.length() + 1) : null;
    }

    private void set(String name, String value) {
        State s = a.session.state;
        // Asking for what is already set would leave a button waiting for nothing.
        if (value.equals(current(s, name))) return;
        a.send("set", "set:" + name + "=" + value, "name=\"" + name + "\"", "value=" + value);
    }

    private static String current(State s, String name) {
        switch (name) {
            case "mode": return String.valueOf(s.mode);
            case "suction": return String.valueOf(s.suction);
            case "water": return String.valueOf(s.water);
            case "times": return String.valueOf(s.times);
            case "volume": return String.valueOf(s.volume);
            case "dnd": return String.valueOf(s.dnd != 0);
            default:
                for (State.Setting x : s.settings) {
                    if (x.key.equals(name)) return x.bool ? String.valueOf(x.value != 0) : String.valueOf(x.value);
                }
                return null;
        }
    }

    /** One of a few values; only words when the server does not let it change. */
    private void choice(LinearLayout body, State s, String name, int title, int value, int first, int[] names) {
        String target = asked("set:" + name);
        if (target != null) value = Integer.parseInt(target);
        int i = value - first;
        boolean known = i >= 0 && i < names.length;
        add(body, Ui.label(a, a.getString(title) + (target != null ? " · " + a.getString(R.string.waiting) : "")));
        if (!s.can("set", name)) {
            add(body, Ui.body(a, a.getString(known ? names[i] : R.string.unknown)));
            return;
        }
        CharSequence[] words = new CharSequence[names.length];
        for (int k = 0; k < names.length; k++) words[k] = a.getText(names[k]);
        add(body, grid(words, i, name.equals("mode"), idle(), idle() || target != null,
                k -> set(name, String.valueOf(first + k))));
    }

    /** Segments in as many lines as they need; {@code pairs}: two to a line, for long words. */
    LinearLayout grid(CharSequence[] words, int chosen, boolean pairs, boolean enabled, boolean bright, Ui.Pick pick) {
        // Four long words do not fit side by side on a small phone or with large text.
        boolean tight = a.getResources().getConfiguration().screenWidthDp < 400
                || a.getResources().getConfiguration().fontScale > 1.15f;
        int columns = pairs || tight && words.length > 3 ? 2 : words.length;
        LinearLayout grid = a.column();
        for (int from = 0; from < words.length; from += columns) {
            int start = from, n = Math.min(columns, words.length - from);
            CharSequence[] row = java.util.Arrays.copyOfRange(words, start, start + n);
            LinearLayout segments = Ui.segments(a, row, chosen >= start && chosen < start + n ? chosen - start : -1,
                    k -> pick.pick(start + k));
            for (int k = 0; k < segments.getChildCount(); k++) {
                segments.getChildAt(k).setEnabled(enabled);
                segments.getChildAt(k).setAlpha(bright ? 1 : 0.5f);
            }
            LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-1, -2);
            if (from > 0) l.topMargin = Ui.dp(a, 8);
            grid.addView(segments, l);
        }
        return grid;
    }

    private void cleaning(LinearLayout body, State s) {
        choice(body, s, "mode", R.string.mode, s.mode, 1,
                new int[]{R.string.mode_vacuum, R.string.mode_mop, R.string.mode_both, R.string.mode_then});
        choice(body, s, "suction", R.string.suction, s.suction, 1,
                new int[]{R.string.suction_1, R.string.suction_2, R.string.suction_3, R.string.suction_4});
        choice(body, s, "water", R.string.water, s.water, 0,
                new int[]{R.string.water_0, R.string.water_1, R.string.water_2, R.string.water_3});
        for (State.Setting x : s.settings) {
            if (x.key.equals("path")) choice(body, s, "path", R.string.route, (int) x.value, 1,
                    new int[]{R.string.route_1, R.string.route_2, R.string.route_3});
        }
        add(body, Ui.label(a, a.getString(R.string.passes)));
        String target = asked("set:times");
        int times = target != null ? Integer.parseInt(target) : s.times;
        if (!s.can("set", "times")) {
            add(body, Ui.body(a, times >= 1 ? "×" + times : a.getString(R.string.unknown)));
            return;
        }
        LinearLayout segments = Ui.segments(a, new CharSequence[]{"×1", "×2", "×3"}, times - 1, k -> set("times", String.valueOf(k + 1)));
        for (int k = 0; k < 3; k++) segments.getChildAt(k).setEnabled(idle());
        add(body, segments);
    }

    private void base(LinearLayout body, State s) {
        if (s.station == null) {
            add(body, Ui.empty(a, R.drawable.ic_base, a.getString(R.string.base_unknown), null));
        } else {
            int task = s.station[0], progress = s.station[1], left = s.station[2];
            LinearLayout card = Ui.card(a);
            String doing = a.getString(task == 0 ? R.string.base_idle : task == 1 ? R.string.base_drying
                    : task == 2 ? R.string.base_emptying : task == 3 ? R.string.base_washing : R.string.base_working);
            StringBuilder more = new StringBuilder();
            if (task != 0 && progress >= 0) more.append(a.getString(R.string.done_percent, progress));
            if (left > 0) {
                if (more.length() > 0) more.append(" · ");
                more.append(a.getString(R.string.dry_left, left / 60, left % 60));
            }
            card.addView(Ui.row(a, R.drawable.ic_base, doing, more, null));
            tank(card, R.string.tank_clean, s.station[3], R.string.tank_empty);
            tank(card, R.string.tank_dirty, s.station[4], R.string.tank_full);
            add(body, card);
        }
        int task = s.station == null ? -1 : s.station[0];
        boolean busy = s.busy(), any = false;
        if (task == 1 || task == 3 || s.station == null && s.activity.equals("station")) {
            any |= button(body, s, "stop_station", R.string.stop_station, true);
        }
        any |= button(body, s, "empty_dust", R.string.empty_dust, !busy);
        any |= button(body, s, "wash_mop", R.string.wash_mop, !busy);
        any |= button(body, s, "dry_mop", R.string.dry_mop, !busy);
        if (!any) add(body, Ui.detail(a, a.getString(R.string.not_allowed)));
        else if (busy) add(body, Ui.detail(a, a.getString(R.string.busy_wait)));
    }

    private void tank(LinearLayout card, int name, int state, int bad) {
        String text = a.getString(state < 0 ? R.string.unknown : state == 0 ? R.string.tank_ok : bad);
        LinearLayout r = Ui.row(a, 0, a.getString(name), text, null);
        if (state == 1) ((TextView) ((LinearLayout) r.getChildAt(0)).getChildAt(1)).setTextColor(a.getColor(R.color.danger));
        card.addView(r);
    }

    private boolean button(LinearLayout body, State s, String action, int name, boolean free) {
        if (!s.can(action)) return false;
        Session.Pending p = a.session.pending;
        boolean mine = p != null && p.what.equals(action);
        TextView t = Ui.secondary(a, a.getString(mine ? p.sent ? R.string.waiting : R.string.sending : name),
                v -> a.send(action, action));
        t.setEnabled(free && idle());
        t.setAlpha(free && idle() || mine ? 1 : 0.4f);
        add(body, t);
        return true;
    }

    Switch toggle(CharSequence name, boolean on, boolean enabled, Runnable run) {
        Switch w = new Switch(a);
        w.setText(name);
        w.setTextSize(17);
        w.setTextColor(a.getColor(R.color.text));
        w.setMinHeight(Ui.dp(a, 56));
        w.setMinWidth(Ui.dp(a, 48));
        w.setPadding(Ui.dp(a, 16), Ui.dp(a, 8), Ui.dp(a, 16), Ui.dp(a, 8));
        w.setChecked(on);
        w.setEnabled(enabled);
        w.setOnCheckedChangeListener((v, checked) -> run.run());
        return w;
    }

    private void schedules(LinearLayout body, State s) {
        if (s.schedules.isEmpty()) add(body, Ui.empty(a, R.drawable.ic_clock, a.getString(R.string.no_schedules), null));
        DateFormat clock = android.text.format.DateFormat.getTimeFormat(a);
        for (State.Schedule x : s.schedules) {
            String target = asked("schedule:" + x.id);
            boolean on = target != null ? target.equals("true") : x.on;
            String time = "--:--";
            if (x.hour >= 0 && x.hour < 24 && x.minute >= 0 && x.minute < 60) time = time(clock, x.hour, x.minute);
            StringBuilder what = new StringBuilder(Texts.days(a, x.days, x.repeat));
            for (State.Plan p : s.plans) {
                if (!p.id.equals(x.plan)) continue;
                what.append(" · ").append(p.name);
                break;
            }
            what.append(" · ").append(a.getString(target != null ? R.string.waiting : on ? R.string.schedule_on : R.string.schedule_off));
            LinearLayout card = Ui.card(a);
            LinearLayout row = new LinearLayout(a);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(a, 16), Ui.dp(a, 12), Ui.dp(a, 16), Ui.dp(a, 12));
            LinearLayout words = a.column();
            TextView t = Ui.figure(a, time, 28);
            words.addView(t);
            words.addView(Ui.detail(a, what));
            row.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
            if (s.can("schedule_on")) {
                Switch w = toggle("", on, idle(), () -> a.send("schedule_on", "schedule:" + x.id + "=" + !x.on,
                        "schedule=" + x.id, "on=" + !x.on));
                w.setContentDescription(time + " " + what);
                w.setPadding(0, 0, 0, 0);
                row.addView(w);
            }
            boolean editable = s.can("schedule_save") && !x.plan.isEmpty();
            if (editable || s.can("schedule_delete")) {
                row.setBackground(Ui.round(a, 0, 14));
                row.setFocusable(true);
                row.setOnClickListener(v -> {
                    if (editable) a.edit(Draft.of(x));
                    else remove(x);
                });
            }
            card.addView(row);
            add(body, card);
        }
        if (!s.can("schedule_on") && !s.schedules.isEmpty()) add(body, Ui.detail(a, a.getString(R.string.not_allowed)));
        if (s.can("schedule_save")) {
            String why = s.schedules.size() >= Draft.SCHEDULES ? a.getString(R.string.schedules_full, Draft.SCHEDULES)
                    : s.robotPlans().isEmpty() ? a.getString(R.string.schedules_need_plan) : null;
            create(body, R.string.new_schedule, why, () -> a.edit(Draft.newSchedule()));
        }
    }

    static String time(DateFormat clock, int hour, int minute) {
        Calendar c = Calendar.getInstance();
        c.set(Calendar.HOUR_OF_DAY, hour);
        c.set(Calendar.MINUTE, minute);
        return clock.format(c.getTime());
    }

    /** A schedule the app cannot edit: all there is to do is delete it. */
    private void remove(State.Schedule x) {
        State s = a.session.state;
        Sheet sheet = new Sheet(a, a.getString(R.string.schedule));
        if (x.plan.isEmpty()) sheet.text(a.getString(R.string.schedule_elsewhere));
        if (s.can("schedule_delete")) {
            sheet.danger(R.drawable.b_delete, a.getString(R.string.delete_schedule),
                    () -> a.send("schedule_delete", "schedule_delete:" + x.id, "schedule=" + x.id));
        }
        sheet.show();
    }

    /** The button at the end of a list; disabled with the reason under it when there is one. */
    private void create(LinearLayout body, int name, String why, Runnable run) {
        TextView t = Ui.secondary(a, a.getString(name), v -> run.run());
        t.setEnabled(why == null && a.live());
        t.setAlpha(why == null && a.live() ? 1 : 0.4f);
        add(body, t);
        if (why != null) add(body, Ui.detail(a, why));
    }

    private void plans(LinearLayout body, State s) {
        if (s.plans.isEmpty()) add(body, Ui.empty(a, R.drawable.ic_robot, a.getString(R.string.no_plans), null));
        boolean busy = s.busy();
        if (busy && !s.plans.isEmpty() && s.can("run_plan")) add(body, Ui.detail(a, a.getString(R.string.busy_wait)));
        for (State.Plan p : s.plans) add(body, plan(s, p, busy));
        if (!s.plans.isEmpty() && !s.can("run_plan")) add(body, Ui.detail(a, a.getString(R.string.not_allowed)));
        if (s.can("plan_save")) {
            String why = s.robotPlans().size() >= Draft.PLANS ? a.getString(R.string.plans_full, Draft.PLANS) : null;
            create(body, R.string.new_plan, why, () -> a.edit(Draft.newPlan(s)));
        }
    }

    private View plan(State s, State.Plan p, boolean busy) {
        LinearLayout card = Ui.card(a);
        card.setPadding(Ui.dp(a, 16), Ui.dp(a, 12), Ui.dp(a, 16), Ui.dp(a, 12));
        card.addView(Ui.body(a, p.name));
        StringBuilder names = new StringBuilder();
        for (String id : p.rooms) Home.join(names, s.roomName(id));
        card.addView(Ui.detail(a, names.length() > 0 ? names : a.getString(R.string.whole_home)));

        LinearLayout buttons = new LinearLayout(a);
        buttons.setBaselineAligned(false);
        boolean stacked = a.getResources().getConfiguration().fontScale > 1.3f;
        buttons.setOrientation(stacked ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        if (s.can("run_plan")) {
            Session.Pending now = a.session.pending;
            boolean mine = now != null && now.what.equals("run_plan:" + p.id);
            TextView run = Ui.secondary(a, a.getString(mine ? now.sent ? R.string.waiting : R.string.sending : R.string.run),
                    v -> a.send("run_plan", "run_plan:" + p.id, "plan=" + p.id));
            run.setBackground(Ui.chosen(a, 14));
            run.setTextColor(a.getColor(R.color.accent));
            run.setContentDescription(a.getString(R.string.run_named, p.name));
            run.setEnabled(idle() && !busy);
            run.setAlpha(idle() && !busy || mine ? 1 : 0.4f);
            beside(buttons, run, stacked);
        }
        if (s.can("plan_save") && p.editable()) {
            TextView edit = Ui.secondary(a, a.getString(R.string.edit), v -> a.edit(Draft.of(p)));
            edit.setContentDescription(a.getString(R.string.edit_named, p.name));
            beside(buttons, edit, stacked);
        } else if (s.can("plan_delete") && !p.own) {
            TextView delete = Ui.secondary(a, a.getString(R.string.delete), v -> deletePlan(p.id, p.name, null));
            delete.setContentDescription(a.getString(R.string.delete_named, p.name));
            delete.setEnabled(idle());
            delete.setAlpha(idle() ? 1 : 0.4f);
            beside(buttons, delete, stacked);
        }
        if (s.can("plan_save") && !p.own && p.steps.isEmpty()) card.addView(Ui.detail(a, a.getString(R.string.plan_elsewhere)));
        if (buttons.getChildCount() > 0) {
            LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-1, -2);
            l.topMargin = Ui.dp(a, 12);
            card.addView(buttons, l);
        }
        return card;
    }

    private void beside(LinearLayout row, View v, boolean stacked) {
        LinearLayout.LayoutParams l = stacked ? new LinearLayout.LayoutParams(-1, -2) : new LinearLayout.LayoutParams(0, -2, 1);
        if (row.getChildCount() > 0) {
            if (stacked) l.topMargin = Ui.dp(a, 8);
            else l.setMarginStart(Ui.dp(a, 8));
        }
        row.addView(v, l);
    }

    /** Asks first; {@code sent} hears about the order when it is for the editor. */
    void deletePlan(String id, String name, java.util.function.Consumer<Session.Pending> sent) {
        new Sheet(a, a.getString(R.string.delete_ask, name))
                .danger(R.drawable.b_delete, a.getString(R.string.delete), () -> {
                    Session.Pending p = a.send("plan_delete", "plan_delete:" + id, "plan=" + id);
                    if (sent != null && p != null) sent.accept(p);
                }).show();
    }

    private void supplies(LinearLayout body, State s) {
        if (s.supplies.isEmpty()) {
            add(body, Ui.empty(a, R.drawable.ic_supplies, a.getString(R.string.no_supplies), null));
            return;
        }
        for (State.Supply x : s.supplies) {
            LinearLayout card = Ui.card(a);
            card.setPadding(Ui.dp(a, 16), Ui.dp(a, 12), Ui.dp(a, 16), Ui.dp(a, 12));
            LinearLayout head = new LinearLayout(a);
            head.setGravity(Gravity.CENTER_VERTICAL);
            head.addView(Ui.body(a, Texts.supply(a, x.id)), new LinearLayout.LayoutParams(0, -2, 1));
            if (x.percent >= 0) head.addView(Ui.figure(a, x.percent + "%", 20));
            card.addView(head);
            if (x.percent >= 0) {
                ProgressBar bar = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
                bar.setProgress(Math.min(100, x.percent));
                bar.setProgressTintList(android.content.res.ColorStateList.valueOf(a.getColor(x.percent <= 10 ? R.color.danger : R.color.accent)));
                card.addView(bar, new LinearLayout.LayoutParams(-1, -2));
            }
            if (x.hours >= 0) card.addView(Ui.detail(a, a.getString(R.string.hours_left, x.hours)));
            add(body, card);
        }
    }

    private void settings(LinearLayout body, State s) {
        if (s != null) {
            add(body, Ui.label(a, a.getString(R.string.robot)));
            if (s.volume >= 0) {
                LinearLayout sound = Ui.card(a);
                sound.setPadding(Ui.dp(a, 16), Ui.dp(a, 12), Ui.dp(a, 16), Ui.dp(a, 12));
                volume(sound, s);
                sound.addView(Ui.detail(a, a.getString(R.string.volume_note)));
                add(body, sound);
            }
            LinearLayout card = Ui.card(a);
            if (s.dnd >= 0) setting(card, s, "dnd", a.getString(R.string.dnd), s.dnd != 0, true);
            for (State.Setting x : s.settings) {
                if (x.key.equals("path")) continue;
                if (x.bool) setting(card, s, x.key, Texts.setting(a, x.key), x.value != 0, false);
                else card.addView(Ui.row(a, 0, Texts.setting(a, x.key), String.valueOf(x.value), null));
            }
            if (card.getChildCount() > 0) add(body, card);
        }
        add(body, Ui.label(a, a.getString(R.string.b_theme)));
        add(body, Look.options(a));
        add(body, Ui.label(a, a.getString(R.string.b_language)));
        add(body, ar.fran.bloody.Lang.options(a));
        add(body, Ui.label(a, a.getString(R.string.this_phone)));
        LinearLayout card = Ui.card(a);
        boolean notices = Notices.on(a);
        card.addView(toggle(a.getString(R.string.notices), notices, true, () -> {
            Notices.set(a, !notices);
            a.render();
        }));
        if (notices) card.addView(Ui.row(a, 0, a.getString(R.string.notices_choose), a.getString(R.string.notices_note), v -> Notices.choose(a)));
        card.addView(Ui.row(a, R.drawable.b_delete, a.getString(R.string.unpair), null, v ->
                new Sheet(a, a.getString(R.string.unpair)).text(a.getString(R.string.unpair_text))
                        .danger(R.drawable.b_delete, a.getString(R.string.unpair_yes), a::unpair).show()));
        card.addView(Ui.row(a, R.drawable.b_info, a.getString(R.string.about), null, v -> a.about()));
        add(body, card);
    }

    private void setting(LinearLayout card, State s, String key, String name, boolean on, boolean known) {
        // Keys go back inside a JSON string: only plain ones are offered.
        boolean may = s.can("set", key) && key.matches("[A-Za-z0-9_.-]{1,40}");
        String target = asked("set:" + key);
        boolean shown = target != null ? target.equals("true") : on;
        if (may) {
            card.addView(toggle(target != null ? name + " · " + a.getString(R.string.waiting) : name, shown, idle(),
                    () -> set(key, String.valueOf(!on))));
        } else {
            card.addView(Ui.row(a, 0, name, a.getString(shown ? R.string.schedule_on : R.string.schedule_off), null));
        }
    }

    private void volume(LinearLayout body, State s) {
        String target = asked("set:volume");
        int value = target != null ? Integer.parseInt(target) : Math.min(100, s.volume);
        TextView title = Ui.body(a, a.getString(R.string.volume) + " · " + value);
        body.addView(title);
        if (!s.can("set", "volume")) return;
        SeekBar bar = new SeekBar(a);
        bar.setMax(100);
        // Some makers paint it in a color of their own.
        android.content.res.ColorStateList red = android.content.res.ColorStateList.valueOf(a.getColor(R.color.accent));
        bar.setProgressTintList(red);
        bar.setThumbTintList(red);
        bar.setProgress(value);
        bar.setEnabled(idle());
        bar.setMinimumHeight(Ui.dp(a, 48));
        bar.setContentDescription(a.getString(R.string.volume));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            private boolean touching;

            @Override public void onProgressChanged(SeekBar b, int v, boolean user) {
                title.setText(a.getString(R.string.volume) + " · " + v);
                // Keys and TalkBack move it without a touch.
                if (user && !touching) set("volume", String.valueOf(v));
            }

            @Override public void onStartTrackingTouch(SeekBar b) {
                touching = true;
            }

            @Override public void onStopTrackingTouch(SeekBar b) {
                touching = false;
                set("volume", String.valueOf(b.getProgress()));
                a.render();
            }
        });
        // The line starts and ends with the text above it.
        bar.setPadding(Ui.dp(a, 16), 0, Ui.dp(a, 16), 0);
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-1, -2);
        l.setMargins(-Ui.dp(a, 16), 0, -Ui.dp(a, 16), 0);
        // At both ends the round handle goes past the text: the card must not cut it.
        body.setClipToPadding(false);
        body.setClipChildren(false);
        body.addView(bar, l);
    }
}
