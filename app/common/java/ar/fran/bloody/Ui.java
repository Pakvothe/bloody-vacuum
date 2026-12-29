package ar.fran.bloody;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/** Small pieces shared by the screens, built in code: no layout files to inflate. */
public final class Ui {
    private Ui() {}

    // Type: see DESIGN.md. Loaded once for the whole app.

    private static Typeface regular, strong, mono;

    public static Typeface regular(Context c) {
        return regular != null ? regular : (regular = c.getResources().getFont(R.font.b_inter));
    }

    public static Typeface strong(Context c) {
        return strong != null ? strong : (strong = c.getResources().getFont(R.font.b_inter_strong));
    }

    /** For numbers that lead: times, results, sizes. Never for words. */
    public static Typeface mono(Context c) {
        return mono != null ? mono : (mono = c.getResources().getFont(R.font.b_mono));
    }

    public static TextView title(Context c, CharSequence s) {
        TextView t = text(c, s, 22, R.color.text);
        t.setTypeface(strong(c));
        t.setLetterSpacing(-0.015f);
        t.setAccessibilityHeading(true);
        return t;
    }

    public static TextView body(Context c, CharSequence s) { return text(c, s, 17, R.color.text); }

    public static TextView detail(Context c, CharSequence s) { return text(c, s, 14, R.color.text_dim); }

    /** Heading of a section. */
    public static TextView label(Context c, CharSequence s) {
        TextView t = text(c, s, 12, R.color.dim);
        t.setTypeface(strong(c));
        t.setAllCaps(true);
        t.setLetterSpacing(0.08f);
        t.setAccessibilityHeading(true);
        return t;
    }

    public static TextView figure(Context c, CharSequence s, float sp) {
        TextView t = text(c, s, sp, R.color.text);
        t.setTypeface(mono(c));
        t.setLetterSpacing(-0.04f);
        t.setMaxLines(1);
        return t;
    }

    // Shapes

    public static GradientDrawable shape(Context c, int color, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(c, radiusDp));
        return d;
    }

    private static RippleDrawable touch(Context c, GradientDrawable shape, float radiusDp) {
        return new RippleDrawable(ColorStateList.valueOf(c.getColor(R.color.ripple)), shape, shape(c, 0xFFFFFFFF, radiusDp));
    }

    /** What can be touched: a lighter surface when dark, a thin border when light. */
    public static RippleDrawable control(Context c, float radiusDp) {
        GradientDrawable d = shape(c, c.getColor(R.color.surface_high), radiusDp);
        d.setStroke(Math.max(1, dp(c, 1)), c.getColor(R.color.stroke));
        return touch(c, d, radiusDp);
    }

    /** Chosen among several. */
    public static RippleDrawable chosen(Context c, float radiusDp) {
        GradientDrawable d = shape(c, c.getColor(R.color.tint), radiusDp);
        d.setStroke(Math.max(1, dp(c, 1.5f)), c.getColor(R.color.accent));
        return touch(c, d, radiusDp);
    }

    // Pieces

    private static void asButton(View v) {
        v.setClickable(true);
        v.setFocusable(true);
        v.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View x, android.view.accessibility.AccessibilityNodeInfo i) {
                super.onInitializeAccessibilityNodeInfo(x, i);
                i.setClassName("android.widget.Button");
            }
        });
    }

    private static TextView big(Context c, CharSequence s, int color, View.OnClickListener click) {
        TextView t = text(c, s, 17, color);
        t.setTypeface(strong(c));
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(dp(c, 56));
        t.setPadding(dp(c, 16), dp(c, 10), dp(c, 16), dp(c, 10));
        asButton(t);
        t.setOnClickListener(click);
        return t;
    }

    /** The one highlighted action of a screen or sheet. */
    public static TextView primary(Context c, CharSequence s, View.OnClickListener click) {
        TextView t = big(c, s, R.color.on_accent, click);
        t.setBackground(touch(c, shape(c, c.getColor(R.color.action), 14), 14));
        return t;
    }

    public static TextView secondary(Context c, CharSequence s, View.OnClickListener click) {
        TextView t = big(c, s, R.color.text, click);
        t.setBackground(control(c, 14));
        return t;
    }

    public static Drawable icon(Context c, int icon, int colorRes, float sizeDp) {
        Drawable d = c.getDrawable(icon).mutate();
        d.setTint(c.getColor(colorRes));
        d.setBounds(0, 0, dp(c, sizeDp), dp(c, sizeDp));
        return d;
    }

    /** Round, 48dp, with its description for TalkBack. {@code filled}: with a surface behind. */
    public static ImageView iconButton(Context c, int icon, CharSequence description, boolean filled, View.OnClickListener click) {
        ImageView v = new ImageView(c);
        v.setImageDrawable(icon(c, icon, R.color.text, 24));
        v.setScaleType(ImageView.ScaleType.CENTER);
        v.setMinimumWidth(dp(c, 48));
        v.setMinimumHeight(dp(c, 48));
        v.setBackground(filled ? control(c, 999) : touch(c, null, 999));
        v.setContentDescription(description);
        asButton(v);
        v.setOnClickListener(click);
        return v;
    }

    /** Top of a screen: an optional Back, the title, and up to three icon buttons. */
    public static LinearLayout bar(Context c, CharSequence title, View.OnClickListener back, View... buttons) {
        LinearLayout b = new LinearLayout(c);
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setMinimumHeight(dp(c, 64));
        b.setPadding(dp(c, back == null ? 16 : 4), dp(c, 8), dp(c, 8), dp(c, 8));
        if (back != null) b.addView(iconButton(c, R.drawable.b_back, c.getString(R.string.b_back), false, back));
        TextView t = title(c, title);
        t.setMaxLines(1);
        t.setEllipsize(TextUtils.TruncateAt.END);
        // Large system text: a title that still fits beside the buttons.
        if (c.getResources().getConfiguration().fontScale > 1.3f) t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 28);
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(0, -2, 1);
        if (back != null) l.setMarginStart(dp(c, 8));
        b.addView(t, l);
        // A bare View would take the whole screen.
        for (View v : buttons) if (v.getClass() != View.class) b.addView(v);
        return b;
    }

    /** What a card is drawn on: a thin line shows it on a light screen, its own shade on a dark one. */
    public static GradientDrawable cardShape(Context c) {
        GradientDrawable d = shape(c, c.getColor(R.color.card), 14);
        d.setStroke(Math.max(1, dp(c, 1)), c.getColor(R.color.card_line));
        return d;
    }

    /** A card that is touched as a whole: an item of a list, a folder. */
    public static RippleDrawable tile(Context c) {
        GradientDrawable d = shape(c, c.getColor(R.color.surface_high), 14);
        d.setStroke(Math.max(1, dp(c, 1)), c.getColor(R.color.card_line));
        return touch(c, d, 14);
    }

    /** A group of rows, or one thing that belongs together. */
    public static LinearLayout card(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(cardShape(c));
        l.setClipToOutline(true);
        return l;
    }

    /** Icon (0 for none), a line, and an optional second line in gray. At least 56dp. */
    public static LinearLayout row(Context c, int icon, CharSequence line, CharSequence second, View.OnClickListener click) {
        LinearLayout r = new LinearLayout(c);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setMinimumHeight(dp(c, 56));
        r.setPadding(dp(c, 16), dp(c, 10), dp(c, 16), dp(c, 10));
        if (icon != 0) {
            ImageView i = new ImageView(c);
            i.setImageDrawable(icon(c, icon, R.color.text_dim, 24));
            LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(dp(c, 24), dp(c, 24));
            l.setMarginEnd(dp(c, 16));
            r.addView(i, l);
        }
        LinearLayout texts = new LinearLayout(c);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(body(c, line));
        if (second != null && second.length() > 0) texts.addView(detail(c, second));
        r.addView(texts, new LinearLayout.LayoutParams(0, -2, 1));
        if (click != null) {
            r.setBackground(touch(c, null, 14));
            asButton(r);
            r.setOnClickListener(click);
        }
        return r;
    }

    public interface Pick { void pick(int i); }

    /** Two to four options in sight; the chosen one is outlined in red. */
    public static LinearLayout segments(Context c, CharSequence[] names, int chosen, Pick pick) {
        LinearLayout l = new LinearLayout(c);
        // Options whose text shrinks to fit have different baselines: aligning them would move their boxes.
        l.setBaselineAligned(false);
        for (int i = 0; i < names.length; i++) {
            int k = i;
            TextView t = text(c, names[i], 15, R.color.text);
            t.setTypeface(strong(c));
            t.setGravity(Gravity.CENTER);
            t.setMinHeight(dp(c, 48));
            t.setPadding(dp(c, 6), 0, dp(c, 6), 0);
            fit(t, 15);
            asButton(t);
            t.setOnClickListener(v -> {
                choose(l, k);
                pick.pick(k);
            });
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(c, 48), 1);
            if (i > 0) p.setMarginStart(dp(c, 8));
            l.addView(t, p);
        }
        choose(l, chosen);
        return l;
    }

    /** Marks option {@code k} of {@link #segments}. */
    public static void choose(LinearLayout segments, int k) {
        Context c = segments.getContext();
        for (int i = 0; i < segments.getChildCount(); i++) {
            TextView t = (TextView) segments.getChildAt(i);
            t.setSelected(i == k);
            t.setBackground(i == k ? chosen(c, 14) : control(c, 14));
            t.setTextColor(c.getColor(i == k ? R.color.accent : R.color.text));
        }
    }

    /** Bottom navigation: an icon over a word. Mark the current one with {@link #tab}. */
    public static LinearLayout tabs(Context c, int[] icons, CharSequence[] names, int chosen, Pick pick) {
        LinearLayout l = new LinearLayout(c);
        l.setBackgroundColor(c.getColor(R.color.surface));
        // Side by side, words grow with the phone's text size only while the longest one fits, and up to 17dp.
        float size = Math.min(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12, c.getResources().getDisplayMetrics()), dp(c, 17));
        float room = c.getResources().getDisplayMetrics().widthPixels / (float) names.length - dp(c, 8);
        android.graphics.Paint p = new android.graphics.Paint();
        p.setTypeface(strong(c));
        p.setTextSize(size);
        float longest = 1;
        for (CharSequence n : names) longest = Math.max(longest, p.measureText(n.toString()));
        size *= Math.min(1, room / longest);
        for (int i = 0; i < names.length; i++) {
            int k = i;
            TextView t = text(c, names[i], 12, R.color.text_dim);
            t.setTextSize(TypedValue.COMPLEX_UNIT_PX, size);
            t.setGravity(Gravity.CENTER);
            t.setMaxLines(1);
            t.setCompoundDrawablePadding(dp(c, 4));
            t.setPadding(0, dp(c, 10), 0, dp(c, 8));
            t.setTag(icons[i]);
            t.setBackground(touch(c, null, 14));
            asButton(t);
            t.setOnClickListener(v -> {
                tab(l, k);
                pick.pick(k);
            });
            l.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        }
        tab(l, chosen);
        return l;
    }

    public static void tab(LinearLayout tabs, int k) {
        Context c = tabs.getContext();
        for (int i = 0; i < tabs.getChildCount(); i++) {
            TextView t = (TextView) tabs.getChildAt(i);
            int color = i == k ? R.color.accent : R.color.text_dim;
            t.setSelected(i == k);
            t.setTextColor(c.getColor(color));
            t.setTypeface(i == k ? strong(c) : regular(c));
            t.setCompoundDrawablesRelative(null, icon(c, (Integer) t.getTag(), color, 24), null, null);
        }
    }

    /** Text fields are a box, not the system underline. */
    public static <T extends EditText> T field(T e) {
        Context c = e.getContext();
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        e.setTypeface(regular(c));
        e.setTextColor(c.getColor(R.color.text));
        e.setHintTextColor(c.getColor(R.color.dim));
        e.setMinHeight(dp(c, 56));
        e.setBackground(control(c, 14));
        e.setPadding(dp(c, 16), dp(c, 8), dp(c, 16), dp(c, 8));
        return e;
    }

    /** An empty list: a quiet icon, one sentence and, at most, one action. */
    public static LinearLayout empty(Context c, int icon, CharSequence sentence, View action) {
        ImageView i = new ImageView(c);
        // On a short screen the drawing gives way: the sentence and its button always come first.
        LinearLayout l = new LinearLayout(c) {
            @Override protected void onMeasure(int w, int h) {
                i.setVisibility(VISIBLE);
                if (MeasureSpec.getMode(h) != MeasureSpec.UNSPECIFIED) {
                    super.onMeasure(w, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                    if (getMeasuredHeight() > MeasureSpec.getSize(h)) i.setVisibility(GONE);
                }
                super.onMeasure(w, h);
            }
        };
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER);
        l.setPadding(dp(c, 32), dp(c, 24), dp(c, 32), dp(c, 24));
        i.setImageDrawable(icon(c, icon, R.color.accent, 40));
        i.setScaleType(ImageView.ScaleType.CENTER);
        // Two discs, the outer one fainter: a small drawing out of nothing but shapes.
        GradientDrawable halo = shape(c, c.getColor(R.color.tint), 999);
        halo.setAlpha(110);
        i.setBackground(new LayerDrawable(new Drawable[] {halo,
                new InsetDrawable(shape(c, c.getColor(R.color.tint), 999), dp(c, 20))}));
        l.addView(i, new LinearLayout.LayoutParams(dp(c, 128), dp(c, 128)));
        TextView t = text(c, sentence, 17, R.color.text_dim);
        t.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
        p.topMargin = dp(c, 16);
        l.addView(t, p);
        if (action != null) {
            p = new LinearLayout.LayoutParams(-2, -2);
            p.topMargin = dp(c, 24);
            l.addView(action, p);
        }
        return l;
    }

    public static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    public static RippleDrawable round(Context c, int color, float radiusDp) {
        return touch(c, shape(c, color, radiusDp), radiusDp);
    }

    public static TextView text(Context c, CharSequence s, float sp, int colorRes) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(c.getColor(colorRes));
        t.setTypeface(regular(c));
        return t;
    }

    /** Shrinks the text to fit a view of fixed size, for small screens and large fonts. */
    public static void fit(TextView t, int maxSp) {
        t.setMaxLines(1);
        t.setAutoSizeTextTypeUniformWithConfiguration(9, Math.max(10, maxSp), 1, TypedValue.COMPLEX_UNIT_SP);
    }

    /** A text button; at least 48dp tall, readable by TalkBack through {@code description}. */
    public static TextView button(Context c, CharSequence s, float sp, int textColor, int background,
                                  CharSequence description, View.OnClickListener click) {
        TextView t = text(c, s, sp, textColor);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(dp(c, 48));
        t.setMinWidth(dp(c, 48));
        t.setBackground(round(c, background == 0 ? 0 : c.getColor(background), 14));
        if (description != null) t.setContentDescription(description);
        asButton(t);
        t.setOnClickListener(click);
        return t;
    }

    public static void copy(Context c, CharSequence s) {
        c.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("", s));
        // Android 13 shows its own notice.
        if (android.os.Build.VERSION.SDK_INT < 33) Toast.makeText(c, R.string.copied, Toast.LENGTH_SHORT).show();
    }
}
