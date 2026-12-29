package ar.fran.bloody;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * Comes up from the bottom for a question, a menu or a short form, instead of system dialogs. Closes with the cross,
 * Back, a tap outside or by dragging it down, so it needs no Cancel button.
 */
public final class Sheet {
    private final Activity a;
    private final Dialog dialog;
    private final LinearLayout panel, content, actions;
    private boolean fullKeyboard;

    public Sheet(Activity a, CharSequence title) {
        this.a = a;
        dialog = new Dialog(a, R.style.Bloody_Sheet) {
            // A keyboard opened for a field of the sheet would stay up over the screen below.
            @Override public void dismiss() {
                View v = getWindow() == null ? null : getWindow().peekDecorView();
                if (v != null && v.getWindowToken() != null) a.getSystemService(android.view.inputmethod.InputMethodManager.class)
                        .hideSoftInputFromWindow(v.getWindowToken(), 0);
                super.dismiss();
            }
        };
        panel = new LinearLayout(a);
        panel.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable d = Ui.shape(a, a.getColor(R.color.surface), 24);
        float r = Ui.dp(a, 24);
        d.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        panel.setBackground(d);
        panel.setClickable(true);

        LinearLayout top = new LinearLayout(a);
        top.setOrientation(LinearLayout.VERTICAL);
        View handle = new View(a);
        handle.setBackground(Ui.shape(a, a.getColor(R.color.hairline), 999));
        LinearLayout.LayoutParams h = new LinearLayout.LayoutParams(Ui.dp(a, 40), Ui.dp(a, 4));
        h.gravity = Gravity.CENTER_HORIZONTAL;
        h.topMargin = Ui.dp(a, 10);
        top.addView(handle, h);
        LinearLayout head = new LinearLayout(a);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(Ui.dp(a, 20), Ui.dp(a, 8), Ui.dp(a, 12), Ui.dp(a, 8));
        TextView t = Ui.title(a, title);
        t.setMaxLines(3);
        head.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        head.addView(Ui.iconButton(a, R.drawable.b_close, a.getString(R.string.b_close), true, v -> dialog.dismiss()),
                new LinearLayout.LayoutParams(Ui.dp(a, 48), Ui.dp(a, 48)));
        top.addView(head);
        dragToClose(top);
        panel.addView(top);

        content = new LinearLayout(a);
        content.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(a);
        scroll.setVerticalFadingEdgeEnabled(true);
        scroll.addView(content);
        panel.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        actions = new LinearLayout(a);
        actions.setOrientation(LinearLayout.VERTICAL);
        actions.setPadding(Ui.dp(a, 16), Ui.dp(a, 8), Ui.dp(a, 16), Ui.dp(a, 16));
        panel.addView(actions);
    }

    public Sheet text(CharSequence s) {
        TextView t = Ui.text(a, s, 17, R.color.text_dim);
        t.setLineSpacing(0, 1.15f);
        return view(t);
    }

    /** Any view, with the margins of the sheet. */
    public Sheet view(View v) {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-1, -2);
        l.setMargins(Ui.dp(a, 20), Ui.dp(a, 4), Ui.dp(a, 20), Ui.dp(a, 12));
        content.addView(v, l);
        return this;
    }

    /** One option of a menu; closes the sheet. {@code icon} may be 0. */
    public Sheet row(int icon, CharSequence line, CharSequence second, Runnable run) {
        return item(Ui.row(a, icon, line, second, v -> close(run)));
    }

    /** One of several, with the current one marked. */
    public Sheet option(CharSequence line, boolean chosen, Runnable run) {
        LinearLayout r = Ui.row(a, 0, line, null, v -> close(run));
        r.setSelected(chosen);
        if (chosen) {
            ImageView i = new ImageView(a);
            i.setImageDrawable(Ui.icon(a, R.drawable.b_check, R.color.accent, 24));
            r.addView(i);
        }
        return item(r);
    }

    /** Deletes or ends something: its own color, always with an icon and a word. */
    public Sheet danger(int icon, CharSequence line, Runnable run) {
        LinearLayout r = Ui.row(a, icon, line, null, v -> close(run));
        ((ImageView) r.getChildAt(0)).setImageDrawable(Ui.icon(a, icon, R.color.danger, 24));
        ((TextView) ((ViewGroup) r.getChildAt(1)).getChildAt(0)).setTextColor(a.getColor(R.color.danger));
        return item(r);
    }

    /** A row built by the caller, aligned like the others; unlike {@link #row}, tapping it does not close the sheet. */
    public Sheet item(View row) {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-1, -2);
        l.setMargins(Ui.dp(a, 4), 0, Ui.dp(a, 4), 0);
        content.addView(row, l);
        return this;
    }

    public Sheet primary(CharSequence s, Runnable run) {
        actions.addView(Ui.primary(a, s, v -> close(run)), action());
        return this;
    }

    public Sheet secondary(CharSequence s, Runnable run) {
        actions.addView(Ui.secondary(a, s, v -> close(run)), action());
        return this;
    }

    private LinearLayout.LayoutParams action() {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-1, -2);
        if (actions.getChildCount() > 0) l.topMargin = Ui.dp(a, 8);
        return l;
    }

    /** Opens the keyboard with the sheet, for one with a text field that has the focus. */
    public Sheet keyboard() {
        fullKeyboard = true;
        return this;
    }

    public Sheet onClose(Runnable r) {
        dialog.setOnDismissListener(d -> r.run());
        return this;
    }

    private void close(Runnable run) {
        dialog.dismiss();
        run.run();
    }

    public void dismiss() { dialog.dismiss(); }

    public Dialog show() {
        if (a.isFinishing() || a.isDestroyed()) return dialog;
        FrameLayout root = new FrameLayout(a);
        root.setOnClickListener(v -> dialog.dismiss());
        root.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        // As tall as its content up to the screen, and never wider than a phone.
        FrameLayout box = new FrameLayout(a) {
            @Override protected void onMeasure(int w, int h) {
                int width = Math.min(MeasureSpec.getSize(w), Ui.dp(a, 560)), max = MeasureSpec.getSize(h);
                int exact = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY);
                int free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
                View middle = panel.getChildAt(1);
                int need = panel.getPaddingTop() + panel.getPaddingBottom();
                for (View v : new View[]{panel.getChildAt(0), middle, actions}) {
                    v.measure(exact, free);
                    need += v.getMeasuredHeight();
                }
                panel.measure(exact, MeasureSpec.makeMeasureSpec(Math.min(need, max), MeasureSpec.EXACTLY));
                setMeasuredDimension(width, panel.getMeasuredHeight());
            }
        };
        box.addView(panel);
        root.addView(box, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
        root.setOnApplyWindowInsetsListener((v, in) -> {
            int top, bottom, left, right;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets i = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                        | WindowInsets.Type.ime());
                top = i.top; bottom = i.bottom; left = i.left; right = i.right;
            } else {
                top = in.getSystemWindowInsetTop(); bottom = in.getSystemWindowInsetBottom();
                left = in.getSystemWindowInsetLeft(); right = in.getSystemWindowInsetRight();
            }
            v.setPadding(left, top + Ui.dp(a, 16), right, 0);
            panel.setPadding(0, 0, 0, bottom);
            return in;
        });
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(root);
        Window w = dialog.getWindow();
        w.setLayout(-1, -1);
        if (Build.VERSION.SDK_INT >= 30) w.setDecorFitsSystemWindows(false);
        else root.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | (a.getResources().getBoolean(R.bool.light_bars) ? View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : 0));
        w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE | (fullKeyboard
                ? WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE : WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN));
        dialog.show();
        return dialog;
    }

    private void dragToClose(View handle) {
        handle.setOnTouchListener(new View.OnTouchListener() {
            private float from;

            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        from = e.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        panel.setTranslationY(Math.max(0, e.getRawY() - from));
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (e.getActionMasked() == MotionEvent.ACTION_UP && e.getRawY() - from > Ui.dp(a, 80)) dialog.dismiss();
                        else panel.animate().translationY(0).setDuration(150);
                        return true;
                    default:
                        return false;
                }
            }
        });
    }
}
