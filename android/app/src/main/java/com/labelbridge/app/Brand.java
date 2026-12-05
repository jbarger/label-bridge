package com.labelbridge.app;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Label Bridge's look, for the screens built in code: colours (the same as res/values/colors.xml),
 * buttons, cards, status pills and the logo header.
 */
final class Brand {
    static final int ORANGE = 0xFFFF7028;        // the logo
    static final int ORANGE_STRONG = 0xFFE2561A; // main buttons (white text on it)
    static final int ORANGE_TEXT = 0xFFB84A14;   // orange text on white
    static final int INK = 0xFF2B2522;
    static final int INK_SOFT = 0xFF6B625C;
    static final int PAGE = 0xFFFBF7F3;
    static final int CARD_STROKE = 0xFFEFE6DE;
    static final int READY_BG = 0xFFE3F4E1, READY_TEXT = 0xFF24622A;
    static final int IDLE_BG = 0xFFF3EEE9;
    static final int DIALOG = R.style.LabelBridge_Dialog;

    private Brand() { }

    static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    static TextView text(Context c, CharSequence s, int sp, int color) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setLineSpacing(0, 1.1f);
        return t;
    }

    static TextView bold(TextView t) {
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    private static GradientDrawable rounded(Context c, int fill, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    private static Button base(Context c, String s, int textColor, Drawable bg, int rippleColor) {
        Button b = new Button(c);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        b.setTextColor(textColor);
        b.setStateListAnimator(null);  // flat: no shadow
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(rippleColor), bg, rounded(c, 0xFFFFFFFF, 10)));
        b.setMinHeight(dp(c, 48));
        b.setPadding(dp(c, 16), dp(c, 10), dp(c, 16), dp(c, 10));
        bold(b);
        return b;
    }

    /** The one main action on a card: solid orange. */
    static Button primary(Context c, String s) {
        return base(c, s, 0xFFFFFFFF, rounded(c, ORANGE_STRONG, 10), 0x40FFFFFF);
    }

    /** A second action: orange outline. */
    static Button secondary(Context c, String s) {
        GradientDrawable g = rounded(c, 0x00FFFFFF, 10);
        g.setStroke(dp(c, 1.5f), ORANGE_STRONG);
        return base(c, s, ORANGE_TEXT, g, 0x22E2561A);
    }

    /** Small extras (Test, Printer check, Remove…): orange text, no box. */
    static Button link(Context c, String s) {
        Button b = base(c, s, ORANGE_TEXT, null, 0x22E2561A);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        b.setMinHeight(dp(c, 40));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(dp(c, 8), dp(c, 6), dp(c, 8), dp(c, 6));
        return b;
    }

    /** Full-width layout params with a little space above, for buttons in a card. */
    static LinearLayout.LayoutParams wide(Context c, int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(c, topDp);
        return lp;
    }

    /** A white rounded card added to {@code parent}; returns its content column. */
    static LinearLayout card(Context c, LinearLayout parent) {
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        int p = dp(c, 16);
        col.setPadding(p, p, p, dp(c, 12));
        GradientDrawable bg = rounded(c, 0xFFFFFFFF, 16);
        bg.setStroke(dp(c, 1), CARD_STROKE);
        col.setBackground(bg);
        parent.addView(col, wide(c, 14));
        return col;
    }

    /** A card's title row: icon, title, and a status pill on the right. Returns the pill (null if none). */
    static TextView titleRow(Context c, LinearLayout card, int icon, String title, boolean withPill) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        ImageView iv = new ImageView(c);
        iv.setImageResource(icon);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(c, 24), dp(c, 24));
        ilp.rightMargin = dp(c, 8);
        row.addView(iv, ilp);
        TextView t = bold(text(c, title, 18, INK));
        row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView pill = null;
        if (withPill) {
            pill = bold(text(c, "", 13, INK_SOFT));
            pill.setPadding(dp(c, 10), dp(c, 3), dp(c, 10), dp(c, 3));
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            plp.leftMargin = dp(c, 8);
            row.addView(pill, plp);
        }
        card.addView(row);
        return pill;
    }

    static void setPill(TextView pill, boolean ready, String readyText, String idleText) {
        Context c = pill.getContext();
        pill.setText(ready ? readyText : idleText);
        pill.setTextColor(ready ? READY_TEXT : INK_SOFT);
        pill.setBackground(rounded(c, ready ? READY_BG : IDLE_BG, 999));
    }

    /** Logo, name and promise, on the light page background. */
    static View header(Context c, String tagline) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        ImageView logo = new ImageView(c);
        logo.setImageResource(R.drawable.ic_logo);
        logo.setContentDescription("Label Bridge");
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(dp(c, 48), dp(c, 48));
        llp.rightMargin = dp(c, 14);
        row.addView(logo, llp);
        LinearLayout words = new LinearLayout(c);
        words.setOrientation(LinearLayout.VERTICAL);
        words.addView(bold(text(c, "Label Bridge", 24, INK)));
        words.addView(text(c, tagline, 15, INK_SOFT));
        row.addView(words, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    /** Lays its children out in rows, wrapping when a row is full (for a card's small link buttons). */
    static final class Flow extends ViewGroup {
        Flow(Context c) { super(c); }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            int max = MeasureSpec.getSize(wSpec) - getPaddingLeft() - getPaddingRight();
            int x = 0, y = 0, rowH = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View v = getChildAt(i);
                if (v.getVisibility() == GONE) continue;
                measureChild(v, MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST), hSpec);
                if (x > 0 && x + v.getMeasuredWidth() > max) { x = 0; y += rowH; rowH = 0; }
                x += v.getMeasuredWidth();
                rowH = Math.max(rowH, v.getMeasuredHeight());
            }
            setMeasuredDimension(MeasureSpec.getSize(wSpec), y + rowH + getPaddingTop() + getPaddingBottom());
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int max = r - l - getPaddingLeft() - getPaddingRight();
            int x = 0, y = 0, rowH = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View v = getChildAt(i);
                if (v.getVisibility() == GONE) continue;
                if (x > 0 && x + v.getMeasuredWidth() > max) { x = 0; y += rowH; rowH = 0; }
                v.layout(getPaddingLeft() + x, getPaddingTop() + y,
                        getPaddingLeft() + x + v.getMeasuredWidth(), getPaddingTop() + y + v.getMeasuredHeight());
                x += v.getMeasuredWidth();
                rowH = Math.max(rowH, v.getMeasuredHeight());
            }
        }
    }

    /** A row of link buttons, nudged left so their text lines up with the card's text. */
    static Flow links(Context c, LinearLayout card) {
        Flow f = new Flow(c);
        LinearLayout.LayoutParams lp = wide(c, 4);
        lp.leftMargin = -dp(c, 8);
        card.addView(f, lp);
        return f;
    }
}
