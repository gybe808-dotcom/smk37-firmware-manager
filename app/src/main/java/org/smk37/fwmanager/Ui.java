// SPDX-License-Identifier: GPL-3.0-only
package org.smk37.fwmanager;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/** The app's look: colours, type and the few widgets it is built from (framework only, no libraries). */
final class Ui {
    private Ui() {}

    static final int BG = 0xFF111015, SURFACE = 0xFF1B1922, SURFACE2 = 0xFF25222E, LINE = 0xFF34303F;
    static final int TEXT = 0xFFF1EEF6, TEXT2 = 0xFFA9A3B6, TEXT3 = 0xFF77718A;
    static final int ACCENT = 0xFF4FD8F0, ACCENT_DIM = 0x264FD8F0, ON_ACCENT = 0xFF06171C;
    static final int GOOD = 0xFF5FD38D, WARN = 0xFFFFB547, BAD = 0xFFFF6B6B;

    static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics()));
    }

    static GradientDrawable round(Context c, int color, float radiusDp, int strokeColor, float strokeDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(c, radiusDp));
        if (strokeDp > 0) g.setStroke(dp(c, strokeDp), strokeColor);
        return g;
    }

    /** A rounded background that ripples when touched. */
    static Drawable touchable(Context c, int color, float radiusDp, int strokeColor, float strokeDp) {
        GradientDrawable content = round(c, color, radiusDp, strokeColor, strokeDp);
        GradientDrawable mask = round(c, 0xFFFFFFFF, radiusDp, 0, 0);
        return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), content, mask);
    }

    static TextView text(Context c, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    static TextView oneLine(TextView t) { t.setSingleLine(true); t.setEllipsize(TextUtils.TruncateAt.END); return t; }

    /** The one big action. */
    static TextView primaryButton(Context c, String s) {
        TextView b = text(c, s, 17, ON_ACCENT, true);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(c, 54));
        b.setBackground(touchable(c, ACCENT, 14, 0, 0));
        b.setClickable(true); b.setFocusable(true);
        return b;
    }

    /** A quieter button. */
    static TextView button(Context c, String s) {
        TextView b = text(c, s, 14, TEXT, true);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(c, 42));
        int p = dp(c, 14);
        b.setPadding(p, 0, p, 0);
        b.setBackground(touchable(c, SURFACE2, 12, LINE, 1));
        b.setClickable(true); b.setFocusable(true);
        oneLine(b);
        return b;
    }

    /** A text-only action, in the accent colour. */
    static TextView link(Context c, String s) {
        TextView b = text(c, s, 14, ACCENT, true);
        int p = dp(c, 8);
        b.setPadding(p, p, p, p);
        b.setBackground(touchable(c, 0x00000000, 10, 0, 0));
        b.setClickable(true); b.setFocusable(true);
        return b;
    }

    /** A small label with a tinted outline. */
    static TextView chip(Context c, String s, int color) {
        TextView t = text(c, s, 11.5f, color, true);
        int h = dp(c, 8), v = dp(c, 2);
        t.setPadding(h, v, h, v);
        t.setBackground(round(c, (color & 0x00FFFFFF) | 0x1F000000, 8, (color & 0x00FFFFFF) | 0x66000000, 1));
        oneLine(t);
        return t;
    }

    static LinearLayout row(Context c) {
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        return r;
    }

    static LinearLayout column(Context c) {
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.VERTICAL);
        return r;
    }

    static LinearLayout.LayoutParams wrap() { return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT); }
    static LinearLayout.LayoutParams fill() { return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT); }
    static LinearLayout.LayoutParams weight(float w) { return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, w); }

    static <T extends ViewGroup.MarginLayoutParams> T margins(Context c, T lp, int l, int t, int r, int b) {
        lp.setMargins(dp(c, l), dp(c, t), dp(c, r), dp(c, b));
        return lp;
    }

    static View space(Context c, int wDp, int hDp) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(c, wDp), dp(c, hDp)));
        return v;
    }

    static View grow(Context c) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        return v;
    }
}
