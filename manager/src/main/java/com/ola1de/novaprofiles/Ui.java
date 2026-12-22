package com.ola1de.novaprofiles;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** One UI-style palette + small view helpers. Flat solid colour, one identity violet, generous rounding. Dark palette follows the system night mode. */
final class Ui {
    final boolean dark;
    final int bg, card, ink, muted, line, blue, blueSoft, onBlue;
    final int green, greenSoft, amber, amberSoft, red, redSoft, chip;

    Ui(Context c) {
        dark = (c.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        if (dark) {
            bg = 0xFF120E20; card = 0xFF1D1733; ink = 0xFFF4F1FC; muted = 0xFFAEA3CC;
            line = 0xFF322A52; blue = 0xFF8B6CFF; blueSoft = 0xFF2A1F52; onBlue = 0xFFFFFFFF;
            green = 0xFF4CC38A; greenSoft = 0xFF14301F;
            amber = 0xFFF5B04C; amberSoft = 0xFF3A2A10;
            red = 0xFFFF8A7A; redSoft = 0xFF3D1A14; chip = 0xFF281F47;
        } else {
            bg = 0xFFF4F2FA; card = 0xFFFFFFFF; ink = 0xFF17112B; muted = 0xFF6B6484;
            line = 0xFFE4DEF5; blue = 0xFF5B2EE5; blueSoft = 0xFFEBE4FF; onBlue = 0xFFFFFFFF;
            green = 0xFF12805C; greenSoft = 0xFFE0F2E9;
            amber = 0xFFB54708; amberSoft = 0xFFFEF0C7;
            red = 0xFFB42318; redSoft = 0xFFFDECEA; chip = 0xFFF0EBFB;
        }
    }

    static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    GradientDrawable round(int color, float radiusDp, Context c) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    Drawable ripple(int color, float radiusDp, Context c) {
        int rippleColor = dark ? 0x33FFFFFF : 0x1A5B2EE5;
        return new RippleDrawable(ColorStateList.valueOf(rippleColor),
                round(color, radiusDp, c), round(Color.WHITE, radiusDp, c));
    }

    TextView text(Context c, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setTypeface(Typeface.create("sans", bold ? Typeface.BOLD : Typeface.NORMAL));
        t.setLineSpacing(dp(c, 2), 1f);
        return t;
    }

    /** Pill button. primary=true → solid identity violet. */
    TextView pill(Context c, String label, boolean primary) {
        TextView t = text(c, label, 14, primary ? onBlue : blue, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(c, 18), dp(c, 10), dp(c, 18), dp(c, 10));
        t.setBackground(ripple(primary ? blue : blueSoft, 999, c));
        t.setClickable(true);
        t.setFocusable(true);
        pressScale(t);
        return t;
    }

    LinearLayout card(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(round(card, 26, c));
        l.setPadding(dp(c, 20), dp(c, 18), dp(c, 20), dp(c, 18));
        l.setElevation(dp(c, 1));
        return l;
    }

    ImageView icon(Context c, int res, int tint, float sizeDp) {
        ImageView iv = new ImageView(c);
        iv.setImageResource(res);
        iv.setColorFilter(tint);
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(c, sizeDp), dp(c, sizeDp)));
        return iv;
    }

    /** Small status pill, e.g. "Cloned ✓" / "Native clone ready". */
    TextView badge(Context c, String label, int fg, int bgColor) {
        TextView t = text(c, label, 11, fg, true);
        t.setPadding(dp(c, 9), dp(c, 4), dp(c, 9), dp(c, 4));
        t.setBackground(round(bgColor, 999, c));
        t.setSingleLine(true);
        return t;
    }

    static void pressScale(final View v) {
        v.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View view, MotionEvent e) {
                if (e.getAction() == MotionEvent.ACTION_DOWN) {
                    view.animate().scaleX(0.97f).scaleY(0.97f).setDuration(90).start();
                } else if (e.getAction() == MotionEvent.ACTION_UP
                        || e.getAction() == MotionEvent.ACTION_CANCEL) {
                    view.animate().scaleX(1f).scaleY(1f).setDuration(140).start();
                }
                return false;
            }
        });
    }

    static void enter(View v, int index) {
        v.setAlpha(0f);
        v.setTranslationY(28f);
        v.animate().alpha(1f).translationY(0f)
                .setStartDelay(Math.min(index, 8) * 45L).setDuration(320).start();
    }

    static LinearLayout.LayoutParams lp(int w, int h, int topMarginDp, Context c) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.topMargin = dp(c, topMarginDp);
        return p;
    }

    static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }
}
