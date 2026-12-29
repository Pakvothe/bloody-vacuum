package ar.fran.bloody.vacuum;

import android.app.TimePickerDialog;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import ar.fran.bloody.Sheet;
import ar.fran.bloody.Ui;
import java.time.DayOfWeek;
import java.time.format.TextStyle;
import java.util.Locale;

/** The pages that edit a saved plan and a schedule, and what was typed in them. */
final class Editor {
    private final MainActivity a;
    private final Pages pages;
    private Draft draft;
    /** The draft as it was opened, to tell whether there is something to lose. */
    private String base;
    /** The order to save or delete it, while the outcome is not known. */
    private Session.Pending mine;
    private LinearLayout nameBox;
    private EditText field;
    private TextView hint, save;
    private TimePickerDialog picker;
    private boolean typing, keyboard;
    private int cursor = -1;

    Editor(MainActivity a, Pages pages) {
        this.a = a;
        this.pages = pages;
    }

    void open(Draft d) {
        clear();
        draft = d;
        base = d.encode();
    }

    /** Forgets everything; the field is made again for the next one. */
    void clear() {
        release();
        draft = null;
        base = null;
        mine = null;
        nameBox = null;
        field = null;
        save = null;
        cursor = -1;
        typing = false;
    }

    void release() {
        if (picker != null) picker.dismiss();
        picker = null;
    }

    boolean isNew() {
        return draft != null && draft.isNew();
    }

    private boolean dirty() {
        return draft != null && !draft.encode().equals(base);
    }

    void save(Bundle out) {
        if (draft == null) return;
        remember();
        out.putString("draft", draft.encode());
        out.putString("draftBase", base);
        out.putBoolean("typing", typing);
        out.putBoolean("keyboard", keyboard);
        out.putInt("cursor", cursor);
    }

    void restore(Bundle saved) {
        draft = Draft.decode(saved.getString("draft"));
        base = saved.getString("draftBase");
        typing = saved.getBoolean("typing");
        keyboard = saved.getBoolean("keyboard");
        cursor = saved.getInt("cursor", -1);
    }

    /** Where the person was in the name, before the screen is made again. */
    void remember() {
        if (field == null) return;
        typing = field.hasFocus();
        cursor = field.getSelectionStart();
        WindowInsets in = a.getWindow().getDecorView().getRootWindowInsets();
        keyboard = typing && in != null && (android.os.Build.VERSION.SDK_INT >= 30 ? in.isVisible(WindowInsets.Type.ime())
                : in.getSystemWindowInsetBottom() > Ui.dp(a, 120));
    }

    void refocus() {
        if (field == null || !typing) return;
        EditText f = field;
        boolean show = keyboard;
        int at = cursor;
        f.post(() -> {
            f.requestFocus();
            // Taking the focus moves the cursor to where the last tap was.
            if (at >= 0 && at <= f.length()) f.setSelection(at);
            if (show) a.getSystemService(InputMethodManager.class).showSoftInput(f, 0);
            f.post(() -> f.requestRectangleOnScreen(new android.graphics.Rect(0, 0, f.getWidth(), f.getHeight()), true));
        });
    }

    boolean shown(LinearLayout body) {
        return nameBox != null && nameBox.getParent() == body;
    }

    /** Back, from the bar or the system. */
    void leave() {
        if (!dirty()) {
            a.go(list());
            return;
        }
        new Sheet(a, a.getString(R.string.discard_ask))
                .danger(R.drawable.b_delete, a.getString(R.string.discard), () -> a.go(list())).show();
    }

    private int list() {
        return draft != null && draft.schedule ? MainActivity.SCHEDULES : MainActivity.PLANS;
    }

    private void close() {
        boolean schedule = draft != null && draft.schedule;
        clear();
        a.closed(schedule);
    }

    /** Looks at what happened since the page was drawn: the order's outcome, and changes made elsewhere. */
    void settle() {
        if (draft == null) {
            a.closed(a.page == MainActivity.SCHEDULE_EDIT);
            return;
        }
        Session session = a.session;
        if (mine != null && session.pending != mine) {
            boolean taken = mine.sent;
            mine = null;
            // A refusal keeps the page and all that was typed.
            if (taken) {
                close();
                return;
            }
        }
        if (mine != null || !session.fresh || session.state == null || draft.isNew()) return;
        if (!draft.exists(session.state)) {
            boolean schedule = draft.schedule;
            close();
            new Sheet(a, a.getString(R.string.app_name)).text(a.getString(schedule ? R.string.schedule_gone : R.string.plan_gone))
                    .primary(a.getString(R.string.ok), () -> {}).show();
            return;
        }
        // Nothing typed yet: show what there is now.
        Draft now = draft.current(session.state);
        if (!dirty() && now != null && !now.encode().equals(base)) {
            draft = now;
            base = now.encode();
            if (field != null) field.setText(draft.name);
        }
    }

    void fill(LinearLayout body, LinearLayout bottom) {
        State s = a.session.state;
        if (draft == null) return;
        // So that opening the page does not put the cursor in the name by itself.
        body.setFocusableInTouchMode(true);
        if (s == null) {
            body.removeAllViews();
            pages.add(body, Ui.empty(a, R.drawable.ic_robot, a.getString(R.string.loading), null));
            return;
        }
        boolean free = mine == null;
        if (!draft.schedule) name(body);
        if (!a.live()) {
            pages.add(body, Ui.detail(a, a.getString(a.session.fresh && !s.online ? R.string.offline_help
                    : a.session.problem == Session.FINE ? R.string.loading : R.string.err_unreachable)));
        }
        if (draft.schedule) schedule(body, s, free);
        else plan(body, s, free);
        // On a short screen Save scrolls with the page: held below it would hide what is being typed.
        boolean cramped = a.getResources().getConfiguration().screenHeightDp < 480;
        if (cramped) buttons(body, s);
        remove(body, s);
        if (!cramped) buttons(bottom, s);
    }

    private void name(LinearLayout body) {
        if (nameBox == null) {
            nameBox = a.column();
            nameBox.addView(Ui.label(a, a.getString(R.string.plan_name)));
            field = Ui.field(new EditText(a));
            field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
            field.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
            field.setContentDescription(a.getString(R.string.plan_name));
            field.setText(draft.name);
            field.setSelection(cursor >= 0 && cursor <= field.length() ? cursor : field.length());
            field.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence t, int start, int count, int after) {}

                @Override public void onTextChanged(CharSequence t, int start, int before, int count) {}

                @Override public void afterTextChanged(Editable t) {
                    if (draft == null) return;
                    draft.name = t.toString();
                    check();
                }
            });
            field.setOnEditorActionListener((v, action, event) -> {
                a.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(v.getWindowToken(), 0);
                v.clearFocus();
                return true;
            });
            LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-1, -2);
            l.topMargin = Ui.dp(a, 8);
            nameBox.addView(field, l);
            hint = Ui.detail(a, "");
            hint.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            nameBox.addView(hint);
        }
        if (nameBox.getParent() == body) {
            body.removeViews(1, body.getChildCount() - 1);
        } else {
            if (nameBox.getParent() != null) ((ViewGroup) nameBox.getParent()).removeView(nameBox);
            body.removeAllViews();
            pages.add(body, nameBox);
        }
        field.setEnabled(mine == null);
    }

    private void plan(LinearLayout body, State s, boolean free) {
        for (int i = 0; i < draft.steps.size(); i++) pages.add(body, step(s, i, free));
        TextView add = Ui.secondary(a, a.getString(R.string.add_step), v -> {
            if (draft.steps.size() >= Draft.STEPS) return;
            draft.steps.add(Draft.newStep(a.session.state));
            a.render();
        });
        boolean may = free && draft.steps.size() < Draft.STEPS;
        add.setEnabled(may);
        add.setAlpha(may ? 1 : 0.4f);
        pages.add(body, add);
        if (draft.steps.size() >= Draft.STEPS) pages.add(body, Ui.detail(a, a.getString(R.string.steps_full, Draft.STEPS)));
    }

    private View step(State s, int at, boolean free) {
        State.Step x = draft.steps.get(at);
        LinearLayout card = Ui.card(a);
        card.setPadding(Ui.dp(a, 16), Ui.dp(a, 8), Ui.dp(a, 16), Ui.dp(a, 16));
        LinearLayout head = new LinearLayout(a);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setMinimumHeight(Ui.dp(a, 48));
        head.addView(Ui.title(a, a.getString(R.string.step_number, at + 1)), new LinearLayout.LayoutParams(0, -2, 1));
        if (draft.steps.size() > 1) {
            ImageView remove = Ui.iconButton(a, R.drawable.b_delete, a.getString(R.string.remove_step, at + 1), false, v -> {
                draft.steps.remove(x);
                a.render();
            });
            remove.setEnabled(free);
            remove.setAlpha(free ? 1 : 0.4f);
            head.addView(remove);
        }
        card.addView(head);

        card.addView(Ui.label(a, a.getString(R.string.rooms)));
        Flow rooms = new Flow(a);
        rooms.addView(Flow.chip(a, a.getString(R.string.whole_home), x.rooms.isEmpty(), free, () -> {
            x.rooms.clear();
            a.render();
        }));
        for (State.Room r : s.rooms) rooms.addView(room(x, r.id, r.name, free));
        for (String id : x.rooms) {
            if (!s.hasRoom(id)) rooms.addView(room(x, id, a.getString(R.string.room_missing, id), free));
        }
        below(card, rooms);
        if (x.rooms.size() > 1) below(card, Ui.detail(a, a.getString(R.string.room_order)));

        choice(card, R.string.mode, x.mode - 1, true, free, k -> x.mode = k + 1,
                R.string.mode_vacuum, R.string.mode_mop, R.string.mode_both, R.string.mode_then);
        choice(card, R.string.suction, x.suction - 1, false, free, k -> x.suction = k + 1,
                R.string.suction_1, R.string.suction_2, R.string.suction_3, R.string.suction_4);
        // Vacuuming only uses no water and leaves no mop to wash; mopping only picks up no dust.
        if (x.mode != 1) {
            choice(card, R.string.water, x.water, false, free, k -> x.water = k,
                    R.string.water_0, R.string.water_1, R.string.water_2, R.string.water_3);
        }
        card.addView(Ui.label(a, a.getString(R.string.passes)));
        below(card, pages.grid(new CharSequence[]{"×1", "×2", "×3"}, x.times - 1, false, free, free, k -> {
            x.times = k + 1;
            a.render();
        }));
        choice(card, R.string.route, x.path - 1, false, free, k -> x.path = k + 1,
                R.string.route_1, R.string.route_2, R.string.route_3);
        if (x.mode != 2) toggle(card, R.string.after_dust, x.dust, free, () -> x.dust = !x.dust);
        if (x.mode != 1) toggle(card, R.string.after_wash, x.wash, free, () -> x.wash = !x.wash);
        return card;
    }

    private View room(State.Step x, String id, String name, boolean free) {
        int place = x.rooms.indexOf(id);
        // The number is the cleaning order.
        String text = place >= 0 && x.rooms.size() > 1 ? (place + 1) + " · " + name : name;
        return Flow.chip(a, text, place >= 0, free, () -> {
            if (!x.rooms.remove(id)) x.rooms.add(id);
            a.render();
        });
    }

    private void below(LinearLayout card, View v) {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-1, -2);
        l.topMargin = Ui.dp(a, 8);
        l.bottomMargin = Ui.dp(a, 8);
        card.addView(v, l);
    }

    private void choice(LinearLayout card, int title, int chosen, boolean pairs, boolean free, Ui.Pick set, int... names) {
        card.addView(Ui.label(a, a.getString(title)));
        CharSequence[] words = new CharSequence[names.length];
        for (int k = 0; k < names.length; k++) words[k] = a.getText(names[k]);
        below(card, pages.grid(words, chosen, pairs, free, free, k -> {
            set.pick(k);
            a.render();
        }));
    }

    private void toggle(LinearLayout card, int name, boolean on, boolean free, Runnable flip) {
        View w = pages.toggle(a.getString(name), on, free, () -> {
            flip.run();
            a.render();
        });
        // In line with the other contents of the card.
        w.setPadding(0, Ui.dp(a, 8), 0, Ui.dp(a, 8));
        card.addView(w, new LinearLayout.LayoutParams(-1, -2));
    }

    private void schedule(LinearLayout body, State s, boolean free) {
        String shown = Pages.time(android.text.format.DateFormat.getTimeFormat(a), draft.hour, draft.minute);
        LinearLayout card = Ui.card(a);
        card.setPadding(Ui.dp(a, 16), Ui.dp(a, 12), Ui.dp(a, 16), Ui.dp(a, 12));
        card.addView(Ui.label(a, a.getString(R.string.time)));
        TextView time = Ui.figure(a, shown, 40);
        time.setGravity(Gravity.CENTER_VERTICAL);
        time.setMinHeight(Ui.dp(a, 56));
        card.addView(time);
        card.setForeground(Ui.round(a, 0, 14));
        card.setFocusable(true);
        card.setContentDescription(a.getString(R.string.time_named, shown));
        card.setEnabled(free);
        card.setOnClickListener(v -> pickTime());
        card.setClickable(free);
        pages.add(body, card);

        pages.add(body, Ui.label(a, a.getString(R.string.days)));
        Flow days = new Flow(a);
        Locale locale = a.getResources().getConfiguration().getLocales().get(0);
        for (int d = 0; d < 7; d++) {
            int bit = 1 << d;
            DayOfWeek day = DayOfWeek.of(d + 1);
            boolean on = (draft.days & bit) != 0;
            TextView chip = Flow.chip(a, day.getDisplayName(TextStyle.SHORT, locale), on, free, () -> {
                draft.days ^= bit;
                a.render();
            });
            String full = day.getDisplayName(TextStyle.FULL, locale);
            chip.setContentDescription(on ? a.getString(R.string.room_chosen, full) : full);
            days.addView(chip);
        }
        pages.add(body, days);

        pages.add(body, Ui.label(a, a.getString(R.string.plan)));
        Flow plans = new Flow(a);
        for (State.Plan p : s.robotPlans()) {
            plans.addView(Flow.chip(a, p.name, p.id.equals(draft.plan), free, () -> {
                draft.plan = p.id;
                a.render();
            }));
        }
        pages.add(body, plans);
    }

    private void pickTime() {
        release();
        picker = new TimePickerDialog(a, (view, hour, minute) -> {
            if (draft == null) return;
            draft.hour = hour;
            draft.minute = minute;
            a.render();
        }, draft.hour, draft.minute, android.text.format.DateFormat.is24HourFormat(a));
        picker.show();
    }

    private void remove(LinearLayout body, State s) {
        boolean schedule = draft.schedule;
        if (draft.isNew() || !s.can(schedule ? "schedule_delete" : "plan_delete")) return;
        boolean deleting = mine != null && mine.action.endsWith("_delete");
        TextView t = Ui.secondary(a, a.getString(deleting ? mine.sent ? R.string.waiting : R.string.sending
                : schedule ? R.string.delete_schedule : R.string.delete_plan), v -> {
            String id = draft.id;
            if (!schedule) {
                pages.deletePlan(id, draft.cleanName(), this::waitFor);
                return;
            }
            new Sheet(a, a.getString(R.string.delete_schedule_ask))
                    .danger(R.drawable.b_delete, a.getString(R.string.delete), () -> {
                        Session.Pending p = a.send("schedule_delete", "schedule_delete:" + id, "schedule=" + id);
                        if (p != null) waitFor(p);
                    }).show();
        });
        t.setTextColor(a.getColor(R.color.danger));
        boolean may = a.live() && a.session.pending == null;
        t.setEnabled(may);
        t.setAlpha(may || deleting ? 1 : 0.4f);
        pages.add(body, t);
    }

    private void waitFor(Session.Pending p) {
        mine = p;
        a.render();
    }

    private void buttons(LinearLayout into, State s) {
        save = null;
        if (!s.can(draft.schedule ? "schedule_save" : "plan_save")) return;
        LinearLayout box = a.column();
        box.setPadding(Ui.dp(a, 16), Ui.dp(a, 8), Ui.dp(a, 16), Ui.dp(a, 8));
        if (draft.schedule) {
            hint = Ui.detail(a, "");
            hint.setGravity(Gravity.CENTER);
            box.addView(hint);
        }
        save = Ui.primary(a, a.getString(R.string.save), v -> submit());
        box.addView(save, new LinearLayout.LayoutParams(-1, -2));
        into.addView(box, new LinearLayout.LayoutParams(Math.min(a.getResources().getDisplayMetrics().widthPixels, Ui.dp(a, 640)), -2));
        check();
    }

    /** Why it cannot be saved as it is; empty when it can. */
    private String problem(State s) {
        if (draft.schedule) {
            if (draft.days == 0) return a.getString(R.string.need_day);
            State.Plan p = s.plan(draft.plan);
            return p == null || p.own ? a.getString(R.string.need_plan) : "";
        }
        if (draft.cleanName().isEmpty()) return a.getString(R.string.need_name);
        if (draft.nameBytes() > Draft.NAME_BYTES) return a.getString(R.string.name_long, draft.nameBytes(), Draft.NAME_BYTES);
        return draft.missingRooms(s) ? a.getString(R.string.need_rooms) : "";
    }

    /** The reason under the name (or over Save), and whether Save can be tapped. Cheap enough for every key. */
    private void check() {
        State s = a.session.state;
        if (s == null) return;
        String why = problem(s);
        if (hint != null) {
            hint.setText(why);
            hint.setVisibility(why.isEmpty() ? View.GONE : View.VISIBLE);
            hint.setTextColor(a.getColor(R.color.danger));
        }
        if (save == null) return;
        boolean saving = mine != null && mine.action.endsWith("_save");
        save.setText(saving ? mine.sent ? R.string.waiting : R.string.sending : R.string.save);
        boolean may = why.isEmpty() && a.live() && a.session.pending == null;
        save.setEnabled(may);
        save.setAlpha(may || saving ? 1 : 0.4f);
    }

    private void submit() {
        State s = a.session.state;
        if (draft == null || s == null || !problem(s).isEmpty()) return;
        // Nothing to change: no order, which would wait for news that never comes.
        Draft now = draft.isNew() ? null : draft.current(s);
        if (now != null && java.util.Arrays.equals(now.args(), draft.args())) {
            a.go(list());
            return;
        }
        String action = draft.schedule ? "schedule_save" : "plan_save";
        if (field != null) {
            a.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(field.getWindowToken(), 0);
            field.clearFocus();
        }
        Session.Pending p = a.send(action, action + ":" + draft.id, draft.args());
        if (p != null) waitFor(p);
    }
}
