package ar.fran.bloody.vacuum;

import android.content.Intent;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Toast;
import ar.fran.bloody.BloodyActivity;
import ar.fran.bloody.Sheet;
import ar.fran.bloody.Ui;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Set;

/** The one screen: its pages, and the session with the relay while it is in front. */
public final class MainActivity extends BloodyActivity implements Session.Listener {
    static final int HOME = 0, BASE = 1, SCHEDULES = 2, SUPPLIES = 3, CLEANING = 4, SETTINGS = 5, PAIR = 6,
            PLANS = 7, PLAN_EDIT = 8, SCHEDULE_EDIT = 9;
    static final int SCAN = 1;

    final Handler handler = new Handler(Looper.getMainLooper());
    final Set<String> selected = new LinkedHashSet<>();
    Session session;
    MapView map;
    int page = HOME;
    /** While a finger is down the page stays as it is, or news would take the button from under it. */
    private boolean touched, outdated;
    private boolean started;
    private String vaultHost;
    private Pages pages;
    private Home home;
    private PairPage pair;
    private Editor editor;
    private LinearLayout top, body, bottom;
    private ScrollView scroll;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (session == null) return;
            session.expire(Session.clock());
            home.refreshAge();
            handler.postDelayed(this, 5000);
        }
    };

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        map = new MapView(this);
        map.tap = this::toggleRoom;
        pages = new Pages(this);
        home = new Home(this);
        pair = new PairPage(this);
        editor = new Editor(this, pages);
        if (saved != null) {
            page = saved.getInt("page", HOME);
            ArrayList<String> rooms = saved.getStringArrayList("rooms");
            if (rooms != null) selected.addAll(rooms);
            pair.restore(saved);
            editor.restore(saved);
        }
        open(Vault.get(this));
        build();
        editor.refocus();
        // Android gives the first link again when the screen is made anew or opened from the recent ones.
        if (saved == null && (getIntent().getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0) link(getIntent());
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("page", page);
        out.putStringArrayList("rooms", new ArrayList<>(selected));
        pair.save(out);
        editor.save(out);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        link(intent);
    }

    /** A scanned code goes through the same checks and the same question as a link from outside. */
    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != SCAN || result != RESULT_OK || data == null) return;
        String scanned = data.getStringExtra(ScanActivity.LINK);
        if (scanned != null && pair.link(scanned)) go(PAIR);
    }

    private void link(Intent intent) {
        Uri data = intent == null ? null : intent.getData();
        if (data == null || !"bloodyvacuum".equals(data.getScheme())) return;
        setIntent(new Intent(this, MainActivity.class));
        if (pair.link(data.toString())) go(PAIR);
        else Toast.makeText(this, R.string.pair_bad, Toast.LENGTH_LONG).show();
    }

    private void open(Vault.Pairing p) {
        if (p == null) {
            session = null;
            vaultHost = null;
            page = PAIR;
            return;
        }
        vaultHost = p.host;
        session = new Session(new Relay(p.host, p.port, p.pin, p.secret), getNoBackupFilesDir(), handler::post);
    }

    String server() {
        return vaultHost;
    }

    boolean paired() {
        return vaultHost != null;
    }

    void pairedNow(Vault.Pairing p) {
        open(p);
        selected.clear();
        if (started) resumeTalk();
        go(HOME);
    }

    void unpair() {
        handler.removeCallbacks(tick);
        if (session != null) session.forget();
        Vault.forget(this);
        Notices.forget(this);
        session = null;
        vaultHost = null;
        selected.clear();
        go(PAIR);
    }

    /** A new pairing replaces the old one and its saved data. */
    void dropSession() {
        handler.removeCallbacks(tick);
        if (session != null) session.forget();
        session = null;
    }

    private void resumeTalk() {
        handler.removeCallbacks(tick);
        if (session == null) return;
        session.start(this);
        handler.postDelayed(tick, 5000);
        Notices.begin(this);
    }

    @Override protected void onStart() {
        super.onStart();
        started = true;
        resumeTalk();
        render();
    }

    @Override public void onRequestPermissionsResult(int request, String[] names, int[] results) {
        super.onRequestPermissionsResult(request, names, results);
        Notices.follow(this);
        render();
    }

    @Override protected void onStop() {
        started = false;
        handler.removeCallbacks(tick);
        if (session != null) {
            if (session.state != null && session.state.busy()) Notices.soon(this);
            session.stop();
        }
        super.onStop();
    }

    @Override protected void onDestroy() {
        map.release();
        editor.release();
        super.onDestroy();
    }

    @Override public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        editor.remember();
        build();
        editor.refocus();
    }

    void go(int to) {
        boolean moved = to != page;
        page = to;
        if (to != PLAN_EDIT && to != SCHEDULE_EDIT) editor.clear();
        View focus = getCurrentFocus();
        if (focus != null) getSystemService(InputMethodManager.class).hideSoftInputFromWindow(focus.getWindowToken(), 0);
        build();
        if (moved) scroll.scrollTo(0, 0);
    }

    @Override protected void onBack() {
        if (page == PLAN_EDIT || page == SCHEDULE_EDIT) editor.leave();
        else go(HOME);
    }

    private boolean sub() {
        return page == CLEANING || page == SETTINGS || page == PAIR || page == PLANS || page == PLAN_EDIT || page == SCHEDULE_EDIT;
    }

    @Override public boolean dispatchTouchEvent(MotionEvent e) {
        int what = e.getActionMasked();
        if (what == MotionEvent.ACTION_DOWN) touched = true;
        boolean taken = super.dispatchTouchEvent(e);
        if (what == MotionEvent.ACTION_UP || what == MotionEvent.ACTION_CANCEL) {
            touched = false;
            // After the click this touch may have queued.
            if (outdated) handler.post(this::render);
        }
        return taken;
    }

    private void build() {
        // A new screen has no finger on it.
        touched = false;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        top = column();
        root.addView(top);
        body = column();
        LinearLayout centered = column();
        centered.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
        int width = Math.min(getResources().getDisplayMetrics().widthPixels, Ui.dp(this, wide() && page == HOME ? 960 : 640));
        centered.addView(body, new LinearLayout.LayoutParams(width, -2));
        scroll = new ScrollView(this);
        scroll.addView(centered);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        bottom = column();
        bottom.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
        root.addView(bottom);
        setScreen(root);
        render();
    }

    LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    boolean wide() {
        Configuration c = getResources().getConfiguration();
        return c.screenWidthDp >= 600 && c.screenWidthDp > c.screenHeightDp;
    }

    void render() {
        if (body == null) return;
        outdated = touched;
        if (touched) return;
        if (session != null && (page == PLAN_EDIT || page == SCHEDULE_EDIT)) editor.settle();
        catchBack(sub() && paired());
        if (session == null && page != PAIR) page = PAIR;
        // The pairing form is not rebuilt under the keyboard.
        if (page == PAIR && pair.shown(body)) return;
        // The page is rebuilt on news: TalkBack stays on the same place.
        View root = (View) scroll.getParent();
        ArrayList<Integer> focus = getSystemService(AccessibilityManager.class).isTouchExplorationEnabled() ? focused(root) : null;
        if (focus != null) handler.post(() -> focus(root, focus));
        top.removeAllViews();
        // The name field stays attached on news, or it would lose the keyboard and the cursor.
        if (page != PLAN_EDIT || !editor.shown(body)) body.removeAllViews();
        bottom.removeAllViews();
        CharSequence title = getString(page == PAIR ? R.string.pair_title : page == SETTINGS ? R.string.settings
                : page == CLEANING ? R.string.cleaning_options : page == PLANS ? R.string.plans
                : page == PLAN_EDIT ? editor.isNew() ? R.string.new_plan : R.string.edit_plan
                : page == SCHEDULE_EDIT ? editor.isNew() ? R.string.new_schedule : R.string.edit_schedule : page == BASE ? R.string.tab_base
                : page == SCHEDULES ? R.string.tab_schedules : page == SUPPLIES ? R.string.tab_supplies : R.string.app_name);
        top.addView(Ui.bar(this, title, sub() && paired() ? v -> onBack() : null,
                paired() && !sub() ? Ui.iconButton(this, R.drawable.b_settings, getString(R.string.settings), false, v -> go(SETTINGS))
                        : page == PAIR && !paired() ? Ui.iconButton(this, R.drawable.b_info, getString(R.string.about), false, v -> about())
                        : new View(this)));
        if (page == PAIR) {
            pair.fill(body);
            return;
        }
        if (page == HOME) home.fill(body, bottom);
        else if (page == PLAN_EDIT || page == SCHEDULE_EDIT) editor.fill(body, bottom);
        else pages.fill(page, body);
        if (!sub()) {
            bottom.addView(Ui.tabs(this, new int[]{R.drawable.ic_robot, R.drawable.ic_base, R.drawable.ic_clock, R.drawable.ic_supplies},
                    new CharSequence[]{getString(R.string.tab_home), getString(R.string.tab_base),
                            getString(R.string.tab_schedules), getString(R.string.tab_supplies)}, page, this::go),
                    new LinearLayout.LayoutParams(-1, -2));
        }
    }

    /** Where TalkBack is, as child numbers from the leaf up; null when nowhere here. */
    private static ArrayList<Integer> focused(View v) {
        if (v.isAccessibilityFocused()) return new ArrayList<>();
        if (!(v instanceof ViewGroup)) return null;
        ViewGroup g = (ViewGroup) v;
        for (int i = 0; i < g.getChildCount(); i++) {
            ArrayList<Integer> path = focused(g.getChildAt(i));
            if (path != null) {
                path.add(i);
                return path;
            }
        }
        return null;
    }

    private static void focus(View v, ArrayList<Integer> path) {
        for (int i = path.size() - 1; i >= 0; i--) {
            if (!(v instanceof ViewGroup) || path.get(i) >= ((ViewGroup) v).getChildCount()) return;
            v = ((ViewGroup) v).getChildAt(path.get(i));
        }
        v.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null);
    }

    void toTop() {
        scroll.scrollTo(0, 0);
    }

    void about() {
        String version = "";
        try {
            version = " " + getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (android.content.pm.PackageManager.NameNotFoundException ignored) { /* our own package */ }
        String repo = "https://github.com/Pakvothe/bloody-vacuum";
        new Sheet(this, getString(R.string.app_name) + version)
                .view(Ui.label(this, getString(R.string.b_theme)))
                .view(ar.fran.bloody.Look.options(this))
                .view(Ui.label(this, getString(R.string.b_language)))
                .view(ar.fran.bloody.Lang.options(this))
                .view(Ui.label(this, getString(R.string.about)))
                .text(getString(R.string.about_by) + "\n\n" + getString(R.string.about_project))
                .secondary(getString(R.string.about_github), () -> {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(repo)));
                    } catch (android.content.ActivityNotFoundException e) {
                        Ui.copy(this, repo);
                    }
                }).show();
    }

    void toggleRoom(String id) {
        if (session == null || session.state == null || !canChooseRooms()) return;
        if (!selected.remove(id)) selected.add(id);
        render();
    }

    boolean canChooseRooms() {
        State s = session.state;
        return s.online && (s.activity.equals("idle") || s.activity.equals("charging") || s.activity.equals("unknown"))
                && s.can("clean_rooms");
    }

    /** Orders are only taken from what was seen since the screen opened. */
    boolean live() {
        return session != null && session.fresh && session.problem == Session.FINE && session.state.online;
    }

    /** Null when the order was not taken. */
    Session.Pending send(String action, String what, String... args) {
        return live() ? session.send(action, what, args) : null;
    }

    /** Opens the editor of a saved plan or a schedule. */
    void edit(Draft draft) {
        editor.open(draft);
        go(draft.schedule ? SCHEDULE_EDIT : PLAN_EDIT);
    }

    /** The editor is done with what it had: back to its list. */
    void closed(boolean schedule) {
        page = schedule ? SCHEDULES : PLANS;
        View focus = getCurrentFocus();
        if (focus != null) getSystemService(InputMethodManager.class).hideSoftInputFromWindow(focus.getWindowToken(), 0);
        toTop();
    }

    @Override public void changed() {
        render();
    }

    @Override public void mapChanged() {
        if (page == HOME) render();
    }

    @Override public void told(int what, String reason) {
        int text = what == Session.UNSURE ? R.string.told_unsure : what == Session.NOT_SENT ? R.string.told_unsent
                : what == Session.LOCATED ? R.string.told_located : what == Session.SENT_NOTHING_CHANGED ? R.string.told_nothing
                : R.string.told_refused;
        String s = what == Session.REFUSED && !reason.isEmpty() ? getString(R.string.told_refused_why, Texts.reason(this, reason)) : getString(text);
        if (what == Session.LOCATED) Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
        else new Sheet(this, getString(R.string.app_name)).text(s).primary(getString(R.string.ok), () -> {}).show();
    }
}
