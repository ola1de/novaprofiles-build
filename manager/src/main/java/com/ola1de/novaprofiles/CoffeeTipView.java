package com.ola1de.novaprofiles;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.provider.Settings;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.LinearInterpolator;

/**
 * Animated coffee cup + BTC/ETH/BNB coins, all drawn — no image assets.
 * Cup gently bobs with three looping steam wisps; coins flip/shine in
 * turn. Tap a coin (or the cup, for BTC) to copy that address; a small
 * sparkle burst plays as feedback. Respects reduced-motion (animator
 * duration scale 0 = static drawing).
 */
public class CoffeeTipView extends View {

    interface OnCoinTap {
        void onCoin(String coin);
    }

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final boolean compact;
    private OnCoinTap listener;
    private ValueAnimator animator;
    private float phase;          // 0..1 loop
    private long burstStart = -1; // sparkle burst timing
    private float burstX, burstY;
    private final RectF[] coinRects = new RectF[3];
    private RectF cupRect = new RectF();
    private final boolean reducedMotion;

    public CoffeeTipView(Context ctx, boolean compact) {
        super(ctx);
        this.compact = compact;
        float scale = 1f;
        try {
            scale = Settings.Global.getFloat(ctx.getContentResolver(),
                    Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
        } catch (Exception ignored) {
        }
        reducedMotion = scale == 0f;
        setContentDescription("Coffee tip coins: Bitcoin, Ethereum, BNB. "
                + "Tap a coin to copy its address.");
    }

    void setOnCoinTap(OnCoinTap l) {
        listener = l;
    }

    void burstAtCoin(int index) {
        if (index >= 0 && index < 3 && coinRects[index] != null) {
            burstX = coinRects[index].centerX();
            burstY = coinRects[index].centerY();
            burstStart = System.currentTimeMillis();
            invalidate();
        }
    }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec);
        int h = (int) (dp(compact ? 64 : 118));
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (!reducedMotion && animator == null) {
            animator = ValueAnimator.ofFloat(0f, 1f);
            animator.setDuration(3600);
            animator.setRepeatCount(ValueAnimator.INFINITE);
            animator.setInterpolator(new LinearInterpolator());
            animator.addUpdateListener(a -> {
                phase = (Float) a.getAnimatedValue();
                invalidate();
            });
            animator.start();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
        super.onDetachedFromWindow();
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    private boolean dark() {
        int night = getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
        return night == android.content.res.Configuration.UI_MODE_NIGHT_YES;
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        float w = getWidth(), h = getHeight();
        float unit = compact ? dp(40) : dp(72);      // cup width
        float cupCx = w * (compact ? 0.16f : 0.20f);
        float bob = reducedMotion ? 0
                : (float) Math.sin(phase * Math.PI * 2) * dp(2.5f);
        float cupCy = h * 0.58f + bob;
        drawCup(c, cupCx, cupCy, unit);
        cupRect.set(cupCx - unit * 0.62f, cupCy - unit * 0.75f,
                cupCx + unit * 0.72f, cupCy + unit * 0.55f);

        float coinR = compact ? dp(17) : dp(30);
        float startX = w * (compact ? 0.40f : 0.46f);
        float gap = (w - startX - coinR) / 2.35f;
        for (int i = 0; i < 3; i++) {
            float cx = startX + i * gap;
            float cy = h * 0.52f + (reducedMotion ? 0
                    : (float) Math.sin((phase + i * 0.18f) * Math.PI * 2)
                            * dp(3f));
            // Gentle flip: horizontal squash in turn.
            float flip = reducedMotion ? 1f
                    : 0.72f + 0.28f * (float) Math.abs(Math.cos(
                            (phase + i * 0.18f) * Math.PI * 2));
            coinRects[i] = new RectF(cx - coinR, cy - coinR,
                    cx + coinR, cy + coinR);
            c.save();
            c.translate(cx, cy);
            c.scale(flip, 1f);
            c.translate(-cx, -cy);
            if (i == 0) drawBtc(c, cx, cy, coinR);
            else if (i == 1) drawEth(c, cx, cy, coinR);
            else drawBnb(c, cx, cy, coinR);
            c.restore();
            // Label under coin.
            p.setStyle(Paint.Style.FILL);
            p.setColor(dark() ? 0xFFB9B0D8 : 0xFF5B5470);
            p.setTextSize(dp(compact ? 10 : 12));
            p.setFakeBoldText(true);
            p.setTextAlign(Paint.Align.CENTER);
            c.drawText(i == 0 ? "BTC" : i == 1 ? "ETH" : "BNB",
                    cx, cy + coinR + dp(compact ? 12 : 16), p);
        }
        drawBurst(c);
    }

    private void drawCup(Canvas c, float cx, float cy, float u) {
        boolean dark = dark();
        // Steam wisps: three sine strokes rising + fading in loop.
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        for (int i = 0; i < 3; i++) {
            float t = (phase + i / 3f) % 1f;
            float sx = cx + (i - 1) * u * 0.22f;
            float rise = t * u * 0.42f;
            int alpha = reducedMotion ? 120
                    : (int) (170 * Math.sin(t * Math.PI));
            p.setColor(Color.argb(alpha,
                    dark ? 0xC9 : 0x8A, dark ? 0xBE : 0x7F,
                    dark ? 0xE8 : 0xB8));
            p.setStrokeWidth(dp(compact ? 2.4f : 3.4f));
            Path steam = new Path();
            float baseY = cy - u * 0.42f - rise * 0.35f;
            steam.moveTo(sx, baseY);
            steam.cubicTo(sx - u * 0.10f, baseY - u * 0.14f,
                    sx + u * 0.10f, baseY - u * 0.26f,
                    sx, baseY - u * 0.40f - rise * 0.4f);
            c.drawPath(steam, p);
        }
        // Saucer.
        p.setStyle(Paint.Style.FILL);
        p.setColor(dark ? 0xFF3A2F5E : 0xFFE3DDF7);
        c.drawOval(new RectF(cx - u * 0.58f, cy + u * 0.34f,
                cx + u * 0.58f, cy + u * 0.52f), p);
        // Cup body (violet, flat solid — NovaProfiles identity).
        p.setColor(0xFF5B2EE5);
        Path cup = new Path();
        cup.moveTo(cx - u * 0.46f, cy - u * 0.34f);
        cup.lineTo(cx + u * 0.46f, cy - u * 0.34f);
        cup.lineTo(cx + u * 0.34f, cy + u * 0.30f);
        cup.quadTo(cx, cy + u * 0.42f, cx - u * 0.34f, cy + u * 0.30f);
        cup.close();
        c.drawPath(cup, p);
        // Coffee surface.
        p.setColor(0xFF6F4E37);
        c.drawOval(new RectF(cx - u * 0.46f, cy - u * 0.44f,
                cx + u * 0.46f, cy - u * 0.24f), p);
        p.setColor(0xFF8A6547);
        c.drawOval(new RectF(cx - u * 0.30f, cy - u * 0.40f,
                cx + u * 0.12f, cy - u * 0.28f), p);
        // Handle.
        p.setStyle(Paint.Style.STROKE);
        p.setColor(0xFF5B2EE5);
        p.setStrokeWidth(u * 0.11f);
        c.drawArc(new RectF(cx + u * 0.34f, cy - u * 0.26f,
                cx + u * 0.72f, cy + u * 0.24f), -70, 150, false, p);
        // Heart on cup.
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFFFFFFF);
        float hs = u * 0.13f, hx = cx, hy = cy + u * 0.02f;
        Path heart = new Path();
        heart.moveTo(hx, hy + hs * 1.15f);
        heart.cubicTo(hx - hs * 1.7f, hy - hs * 0.25f,
                hx - hs * 0.8f, hy - hs * 1.35f, hx, hy - hs * 0.45f);
        heart.cubicTo(hx + hs * 0.8f, hy - hs * 1.35f,
                hx + hs * 1.7f, hy - hs * 0.25f, hx, hy + hs * 1.15f);
        c.drawPath(heart, p);
    }

    private void drawBtc(Canvas c, float cx, float cy, float r) {
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFF7931A);
        c.drawCircle(cx, cy, r, p);
        p.setColor(0xFFE07F0E);
        c.drawCircle(cx, cy, r * 0.86f, p);
        p.setColor(0xFFF7931A);
        c.drawCircle(cx, cy, r * 0.80f, p);
        // White ₿, tilted like the logo.
        c.save();
        c.rotate(14, cx, cy);
        p.setColor(0xFFFFFFFF);
        p.setTextAlign(Paint.Align.CENTER);
        p.setFakeBoldText(true);
        p.setTextSize(r * 1.25f);
        Paint.FontMetrics fm = p.getFontMetrics();
        c.drawText("₿", cx, cy - (fm.ascent + fm.descent) / 2f, p);
        c.restore();
        shine(c, cx, cy, r);
    }

    private void drawEth(Canvas c, float cx, float cy, float r) {
        // Diamond facets, grey / blue-purple.
        float top = cy - r * 1.02f, mid = cy - r * 0.08f;
        float bot = cy + r * 1.02f;
        float left = cx - r * 0.62f, right = cx + r * 0.62f;
        p.setStyle(Paint.Style.FILL);
        // Upper left / right.
        p.setColor(0xFF8A92B2);
        tri(c, cx, top, left, mid, cx, mid + r * 0.18f);
        p.setColor(0xFF62688F);
        tri(c, cx, top, right, mid, cx, mid + r * 0.18f);
        // Lower left / right.
        p.setColor(0xFF454A75);
        tri(c, left, mid + r * 0.22f, cx, bot, cx, mid + r * 0.42f);
        p.setColor(0xFF34395E);
        tri(c, right, mid + r * 0.22f, cx, bot, cx, mid + r * 0.42f);
        // Centre spine highlight.
        p.setColor(0xFFC1C6E8);
        tri(c, cx, top, cx - r * 0.16f, mid + r * 0.10f,
                cx, mid + r * 0.18f);
    }

    private void drawBnb(Canvas c, float cx, float cy, float r) {
        // Yellow diamond-square logo: centre diamond + four corner diamonds.
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFF0B90B);
        diamond(c, cx, cy, r * 0.52f);
        float o = r * 0.72f, s = r * 0.34f;
        diamond(c, cx, cy - o, s);
        diamond(c, cx, cy + o, s);
        diamond(c, cx - o, cy, s);
        diamond(c, cx + o, cy, s);
        // Inner cut-outs suggest the woven square.
        p.setColor(dark() ? 0xFF1B1530 : 0xFFFFFFFF);
        diamond(c, cx, cy, r * 0.20f);
    }

    private void diamond(Canvas c, float cx, float cy, float r) {
        Path d = new Path();
        d.moveTo(cx, cy - r);
        d.lineTo(cx + r, cy);
        d.lineTo(cx, cy + r);
        d.lineTo(cx - r, cy);
        d.close();
        c.drawPath(d, p);
    }

    private void tri(Canvas c, float x1, float y1, float x2, float y2,
                     float x3, float y3) {
        Path t = new Path();
        t.moveTo(x1, y1);
        t.lineTo(x2, y2);
        t.lineTo(x3, y3);
        t.close();
        c.drawPath(t, p);
    }

    private void shine(Canvas c, float cx, float cy, float r) {
        if (reducedMotion) return;
        float t = (phase * 2f) % 1f;
        float x = cx - r + t * r * 2f;
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(r * 0.16f);
        p.setColor(Color.argb(70, 255, 255, 255));
        c.save();
        Path clip = new Path();
        clip.addCircle(cx, cy, r * 0.92f, Path.Direction.CW);
        c.clipPath(clip);
        c.drawLine(x, cy - r, x - r * 0.5f, cy + r, p);
        c.restore();
    }

    private void drawBurst(Canvas c) {
        if (burstStart < 0) return;
        long age = System.currentTimeMillis() - burstStart;
        if (age > 650) {
            burstStart = -1;
            return;
        }
        float t = age / 650f;
        p.setStyle(Paint.Style.FILL);
        for (int i = 0; i < 10; i++) {
            double ang = i * Math.PI * 2 / 10 + 0.3;
            float dist = dp(14) + t * dp(30);
            float x = burstX + (float) Math.cos(ang) * dist;
            float y = burstY + (float) Math.sin(ang) * dist
                    - t * dp(10);
            int alpha = (int) (255 * (1f - t));
            p.setColor(Color.argb(alpha,
                    i % 2 == 0 ? 0xF7 : 0x5B,
                    i % 2 == 0 ? 0x93 : 0x2E,
                    i % 2 == 0 ? 0x1A : 0xE5));
            c.drawCircle(x, y, dp(3.2f) * (1f - t * 0.5f), p);
        }
        postInvalidateOnAnimation();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (e.getAction() == MotionEvent.ACTION_UP && listener != null) {
            float x = e.getX(), y = e.getY();
            String[] coins = {"BTC", "ETH", "BNB"};
            for (int i = 0; i < 3; i++) {
                RectF r = coinRects[i];
                if (r != null && x >= r.left - dp(8) && x <= r.right + dp(8)
                        && y >= r.top - dp(8)
                        && y <= r.bottom + dp(20)) {
                    burstAtCoin(i);
                    listener.onCoin(coins[i]);
                    performClick();
                    return true;
                }
            }
            if (cupRect.contains(x, y)) {
                burstAtCoin(0);
                listener.onCoin("BTC");
                performClick();
                return true;
            }
        }
        return super.onTouchEvent(e);
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }
}
