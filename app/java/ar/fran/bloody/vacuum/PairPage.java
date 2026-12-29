package ar.fran.bloody.vacuum;

import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import ar.fran.bloody.Ui;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Pairing: from the QR code, scanned here or opened as a link, or typed. Nothing is sent until Pair is pressed. */
final class PairPage {
    private static final String[] KEYS = {"host", "port", "pin", "code", "name"};
    private static final int[] HINTS = {R.string.host, R.string.port, R.string.pin, R.string.code, R.string.phone_name};

    private final MainActivity a;
    private final String[] values = {"", "8788", "", "", Build.MODEL};
    private final EditText[] fields = new EditText[5];
    private LinearLayout page;
    /** The values came from a link: show them as a question instead of a form. */
    private boolean linked, busy;
    /** The person chose to type the values: show the form instead of the scan button. */
    private boolean typing;
    private int problem;

    PairPage(MainActivity a) {
        this.a = a;
    }

    void save(Bundle b) {
        read();
        for (int i = 0; i < KEYS.length; i++) b.putString(KEYS[i], values[i]);
        b.putBoolean("linked", linked);
        b.putBoolean("typing", typing);
    }

    void restore(Bundle b) {
        for (int i = 0; i < KEYS.length; i++) values[i] = b.getString(KEYS[i], values[i]);
        linked = b.getBoolean("linked");
        typing = b.getBoolean("typing");
    }

    private void read() {
        for (int i = 0; i < fields.length; i++) if (fields[i] != null) values[i] = fields[i].getText().toString();
    }

    /** False when the link is not a good pairing link. */
    boolean link(String uri) {
        String r = Core.run(Core.PAIR_LINK, uri);
        if (r == null) return false;
        String[] f = r.split("\n");
        System.arraycopy(f, 0, values, 0, 4);
        linked = true;
        typing = false;
        problem = 0;
        page = null;
        for (int i = 0; i < fields.length; i++) fields[i] = null;
        return true;
    }

    /** Whether the form on screen can stay. */
    boolean shown(LinearLayout body) {
        return page != null && page.getParent() == body;
    }

    private void redraw() {
        read();
        page = null;
        if (a.page == MainActivity.PAIR) a.render();
        // What went wrong is said at the top.
        if (problem != 0) a.toTop();
    }

    private void add(android.view.View v) {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-1, -2);
        l.setMargins(Ui.dp(a, 16), 0, Ui.dp(a, 16), Ui.dp(a, 12));
        page.addView(v, l);
    }

    void fill(LinearLayout body) {
        read();
        page = a.column();
        body.addView(page);
        if (problem != 0) {
            TextView t = Ui.body(a, a.getString(problem));
            t.setTextColor(a.getColor(R.color.danger));
            add(t);
        }
        if (linked) {
            add(Ui.body(a, a.getString(R.string.pair_confirm,
                    (values[0].contains(":") ? "[" + values[0] + "]" : values[0]) + ":" + values[1])));
        } else {
            add(typing ? Ui.detail(a, a.getString(R.string.pair_how_typed)) : Ui.body(a, a.getString(R.string.pair_how)));
        }
        if (a.paired()) add(Ui.detail(a, a.getString(R.string.pair_replaces, a.server())));
        boolean choosing = !linked && !typing;
        if (choosing) {
            add(Ui.primary(a, a.getString(R.string.scan_qr), v -> scan()));
            add(Ui.secondary(a, a.getString(R.string.type_values), v -> {
                typing = true;
                redraw();
            }));
        }
        for (int i = 0; i < fields.length; i++) {
            fields[i] = null;
            if (choosing || linked && i < 4) continue;
            add(Ui.label(a, a.getString(HINTS[i])));
            EditText e = Ui.field(new EditText(a));
            e.setText(values[i]);
            e.setSingleLine(true);
            e.setContentDescription(a.getString(HINTS[i]));
            e.setInputType(i == 1 ? InputType.TYPE_CLASS_NUMBER : i == 4 ? InputType.TYPE_CLASS_TEXT
                    : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
            fields[i] = e;
            add(e);
        }
        if (choosing) return;
        TextView button = Ui.primary(a, a.getString(busy ? R.string.pairing : R.string.pair), v -> pair());
        button.setEnabled(!busy);
        // Not while another app draws over it.
        button.setFilterTouchesWhenObscured(true);
        add(button);
        if (!linked) add(Ui.secondary(a, a.getString(R.string.scan_qr), v -> scan()));
        if (linked) add(Ui.secondary(a, a.getString(R.string.b_back), v -> {
            linked = false;
            values[2] = "";
            values[3] = "";
            page = null;
            a.go(a.paired() ? MainActivity.HOME : MainActivity.PAIR);
        }));
    }

    private void scan() {
        if (busy) return;
        read();
        a.startActivityForResult(new Intent(a, ScanActivity.class), MainActivity.SCAN);
    }

    private void pair() {
        if (busy) return;
        read();
        String checked = Core.run(Core.PAIR_TYPED, Core.plain(values[0]) + "\t" + Core.plain(values[1]) + "\t"
                + Core.plain(values[2]) + "\t" + Core.plain(values[3]));
        if (checked == null) {
            problem = R.string.pair_bad;
            redraw();
            return;
        }
        String[] f = checked.split("\n");
        String body = Core.run(Core.PAIR_BODY, f[3] + "\n" + Core.plain(values[4]));
        busy = true;
        problem = 0;
        redraw();
        new Thread(() -> {
            Vault.Pairing p = new Vault.Pairing();
            p.host = f[0];
            p.port = Integer.parseInt(f[1]);
            p.pin = f[2];
            int failed = 0;
            try {
                Relay.Reply r = new Relay(p.host, p.port, p.pin, null).call("/v1/pair", body, null, 15000, 16 * 1024, null);
                p.secret = r.status == 200 ? Core.run(Core.PAIR_SECRET, new String(r.body, StandardCharsets.UTF_8)) : null;
                if (p.secret == null) failed = r.status == 429 ? R.string.err_too_many
                        : r.status >= 400 && r.status < 500 ? R.string.pair_refused : R.string.err_answer;
            } catch (IOException e) {
                failed = Relay.wrongPin(e) ? R.string.err_certificate : R.string.err_unreachable;
            }
            int why = failed;
            a.handler.post(() -> done(p, why));
        }, "pair").start();
    }

    private void done(Vault.Pairing p, int why) {
        busy = false;
        // The code works once: keep the secret even if the screen is being recreated.
        if (why == 0) {
            try {
                Vault.put(a, p);
                a.dropSession();
            } catch (IOException e) {
                why = R.string.pair_save;
            }
        }
        if (why != 0 || a.isDestroyed()) {
            problem = why;
            if (!a.isDestroyed()) redraw();
            return;
        }
        linked = false;
        values[2] = "";
        values[3] = "";
        page = null;
        for (int i = 0; i < fields.length; i++) fields[i] = null;
        a.pairedNow(p);
    }
}
