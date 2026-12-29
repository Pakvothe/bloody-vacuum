package ar.fran.bloody.vacuum;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.TextView;
import android.view.ViewGroup;
import ar.fran.bloody.Ui;

/** Puts its children side by side and goes on in a new line when they do not fit. */
final class Flow extends ViewGroup {
    private final int gap;

    Flow(Context c) {
        super(c);
        gap = Ui.dp(c, 8);
    }

    /** One choice among several: a pill that shows whether it is chosen. */
    static TextView chip(Context c, CharSequence text, boolean on, boolean enabled, Runnable tap) {
        TextView t = Ui.text(c, text, 15, on ? R.color.accent : R.color.text);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(Ui.dp(c, 48));
        t.setMinWidth(Ui.dp(c, 48));
        t.setPadding(Ui.dp(c, 16), 0, Ui.dp(c, 16), 0);
        t.setBackground(on ? Ui.chosen(c, 999) : Ui.control(c, 999));
        if (on) t.setContentDescription(c.getString(R.string.room_chosen, text));
        t.setSelected(on);
        t.setEnabled(enabled);
        t.setAlpha(enabled ? 1 : 0.5f);
        t.setFocusable(true);
        t.setOnClickListener(v -> tap.run());
        t.setMaxLines(1);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        return t;
    }

    @Override protected void onMeasure(int w, int h) {
        int width = MeasureSpec.getSize(w);
        for (int i = 0; i < getChildCount(); i++) {
            getChildAt(i).measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST),
                    MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        }
        setMeasuredDimension(width, place(width, false));
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        place(r - l, true);
    }

    /** The height it takes. */
    private int place(int width, boolean put) {
        boolean right = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
        int x = 0, y = 0, line = 0;
        for (int i = 0; i < getChildCount(); i++) {
            View v = getChildAt(i);
            int w = v.getMeasuredWidth(), h = v.getMeasuredHeight();
            if (x > 0 && x + w > width) {
                x = 0;
                y += line + gap;
                line = 0;
            }
            if (put) v.layout(right ? width - x - w : x, y, right ? width - x : x + w, y + h);
            x += w + gap;
            line = Math.max(line, h);
        }
        return y + line;
    }
}
