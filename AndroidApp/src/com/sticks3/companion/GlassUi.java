package com.sticks3.companion;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

/**
 * Mica / Liquid Glass design system for StickS3 Android Companion v3.0.
 * Zero emojis, crisp specular hairlines, frosted dark surfaces, and tactile pressed states.
 */
public class GlassUi {
    public static final int C_BG_TOP    = 0xFF060A13;
    public static final int C_BG_MID    = 0xFF0D1628;
    public static final int C_BG_BOT    = 0xFF09101E;

    public static final int C_GLASS_BAR  = 0xD40A1220;
    public static final int C_GLASS_CARD = 0xC4131E31;
    public static final int C_GLASS_SUB  = 0xA80B1322;
    public static final int C_BORDER     = 0x2BFFFFFF;
    public static final int C_SHEEN      = 0x24FFFFFF;

    public static final int C_TEXT       = 0xFFF2F6FC;
    public static final int C_MUTED      = 0xFF8FA3BE;
    public static final int C_ACC        = 0xFF5CC8FF;
    public static final int C_OK         = 0xFF22C55E;
    public static final int C_WARN       = 0xFFF59E0B;
    public static final int C_DANGER     = 0xFFEF4444;
    public static final int C_DARK_TXT   = 0xFF041C2C;

    public static int dp(Context ctx, float v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }

    public static Drawable micaBackground() {
        GradientDrawable base = new GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            new int[]{C_BG_TOP, C_BG_MID, C_BG_BOT}
        );
        GradientDrawable glowA = new GradientDrawable();
        glowA.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        glowA.setGradientCenter(0.15f, 0.08f);
        glowA.setGradientRadius(680f);
        glowA.setColors(new int[]{0x2238BDF8, 0x00000000});

        GradientDrawable glowB = new GradientDrawable();
        glowB.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        glowB.setGradientCenter(0.88f, 0.90f);
        glowB.setGradientRadius(620f);
        glowB.setColors(new int[]{0x1A6366F1, 0x00000000});

        return new LayerDrawable(new Drawable[]{base, glowA, glowB});
    }

    public static Drawable glassRect(Context ctx, int fill, int radiusDp, int strokeColor, int strokeDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fill);
        gd.setCornerRadius(dp(ctx, radiusDp));
        if (strokeDp > 0 && strokeColor != 0) {
            gd.setStroke(dp(ctx, strokeDp), strokeColor);
        }
        return gd;
    }

    public static Drawable glassCardBg(Context ctx) {
        GradientDrawable card = new GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            new int[]{0xD0162238, C_GLASS_CARD}
        );
        card.setCornerRadius(dp(ctx, 16));
        card.setStroke(dp(ctx, 1), C_BORDER);
        return card;
    }

    public static Drawable tabBg(Context ctx, boolean active) {
        if (active) {
            GradientDrawable gd = new GradientDrawable();
            gd.setColor(0x3338BDF8);
            gd.setCornerRadius(dp(ctx, 10));
            gd.setStroke(dp(ctx, 1), 0x8838BDF8);
            return gd;
        }
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(Color.TRANSPARENT);
        gd.setCornerRadius(dp(ctx, 10));
        return gd;
    }

    public static Drawable btnBg(Context ctx, int fill, int stroke, int radiusDp) {
        GradientDrawable normal = new GradientDrawable();
        normal.setColor(fill);
        normal.setCornerRadius(dp(ctx, radiusDp));
        if (stroke != 0) normal.setStroke(dp(ctx, 1), stroke);

        int pressedColor = darken(fill, 0.82f);
        GradientDrawable pressed = new GradientDrawable();
        pressed.setColor(pressedColor);
        pressed.setCornerRadius(dp(ctx, radiusDp));
        if (stroke != 0) pressed.setStroke(dp(ctx, 1), 0x55FFFFFF);

        GradientDrawable disabled = new GradientDrawable();
        disabled.setColor(0x441E293B);
        disabled.setCornerRadius(dp(ctx, radiusDp));
        disabled.setStroke(dp(ctx, 1), 0x18FFFFFF);

        StateListDrawable st = new StateListDrawable();
        st.addState(new int[]{-android.R.attr.state_enabled}, disabled);
        st.addState(new int[]{android.R.attr.state_pressed}, pressed);
        st.addState(new int[]{}, normal);
        return st;
    }

    private static int darken(int color, float factor) {
        int a = Color.alpha(color);
        int r = Math.min(255, Math.round(Color.red(color) * factor));
        int g = Math.min(255, Math.round(Color.green(color) * factor));
        int b = Math.min(255, Math.round(Color.blue(color) * factor));
        return Color.argb(a, r, g, b);
    }

    public static TextView text(Context ctx, String txt, float sp, int color, boolean bold) {
        TextView tv = new TextView(ctx);
        tv.setText(txt);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        if (bold) tv.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return tv;
    }

    public static LinearLayout card(Context ctx, String title) {
        LinearLayout ll = new LinearLayout(ctx);
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setBackground(glassCardBg(ctx));
        ll.setPadding(dp(ctx, 14), dp(ctx, 12), dp(ctx, 14), dp(ctx, 13));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(ctx, 10);
        ll.setLayoutParams(lp);
        if (title != null && !title.isEmpty()) {
            TextView tv = text(ctx, title, 13.5f, C_ACC, true);
            tv.setPadding(0, 0, 0, dp(ctx, 6));
            ll.addView(tv);
        }
        return ll;
    }

    public static EditText edit(Context ctx, String hint, boolean multi) {
        EditText et = new EditText(ctx);
        et.setHint(hint);
        et.setHintTextColor(0xFF6B809D);
        et.setTextColor(C_TEXT);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        et.setBackground(glassRect(ctx, C_GLASS_SUB, 10, C_BORDER, 1));
        et.setPadding(dp(ctx, 11), dp(ctx, 9), dp(ctx, 11), dp(ctx, 9));
        if (multi) {
            et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
            et.setGravity(Gravity.TOP | Gravity.START);
        } else {
            et.setSingleLine(true);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(ctx, 6);
        et.setLayoutParams(lp);
        return et;
    }

    public static Button button(Context ctx, String label, int bg, int fg, int stroke,
                                GlassIcons.Kind icon, boolean compact, Runnable onClick) {
        Button b = new Button(ctx);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, compact ? 11.5f : 12.5f);
        b.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        b.setTextColor(fg);
        b.setBackground(btnBg(ctx, bg, stroke, compact ? 10 : 12));
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        int ph = dp(ctx, compact ? 8 : 11);
        int pv = dp(ctx, compact ? 6 : 8);
        b.setPadding(ph, pv, ph, pv);
        if (icon != null) {
            Drawable d = GlassIcons.get(ctx, icon, fg, compact ? 14 : 16);
            b.setCompoundDrawables(d, null, null, null);
            b.setCompoundDrawablePadding(dp(ctx, compact ? 4 : 6));
        }
        b.setOnClickListener(v -> {
            if (onClick != null) onClick.run();
        });
        return b;
    }

    public static Button primaryBtn(Context ctx, String label, GlassIcons.Kind icon, Runnable onClick) {
        return button(ctx, label, C_ACC, C_DARK_TXT, 0x44FFFFFF, icon, false, onClick);
    }

    public static Button successBtn(Context ctx, String label, GlassIcons.Kind icon, Runnable onClick) {
        return button(ctx, label, C_OK, 0xFF042410, 0x33FFFFFF, icon, false, onClick);
    }

    public static Button secondaryBtn(Context ctx, String label, GlassIcons.Kind icon, Runnable onClick) {
        return button(ctx, label, 0x22FFFFFF, C_TEXT, C_BORDER, icon, false, onClick);
    }

    public static Button warnBtn(Context ctx, String label, GlassIcons.Kind icon, Runnable onClick) {
        return button(ctx, label, C_WARN, 0xFF2B1800, 0x33FFFFFF, icon, false, onClick);
    }

    public static Button dangerBtn(Context ctx, String label, GlassIcons.Kind icon, Runnable onClick) {
        return button(ctx, label, 0xCCEF4444, 0xFFFFFFFF, 0x33FFFFFF, icon, false, onClick);
    }

    public static Switch glassSwitch(Context ctx, String label, boolean checked) {
        Switch sw = new Switch(ctx);
        sw.setText(label);
        sw.setTextColor(C_TEXT);
        sw.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        sw.setChecked(checked);
        sw.setPadding(0, dp(ctx, 5), 0, dp(ctx, 5));
        int[][] states = new int[][]{
            new int[]{android.R.attr.state_checked},
            new int[]{}
        };
        sw.setThumbTintList(new ColorStateList(states, new int[]{C_ACC, 0xFFCBD5E1}));
        sw.setTrackTintList(new ColorStateList(states, new int[]{0x5538BDF8, 0x33FFFFFF}));
        return sw;
    }

    public static class GlassBar {
        public final FrameLayout root;
        private final View fill;

        public GlassBar(Context ctx) {
            root = new FrameLayout(ctx);
            root.setBackground(glassRect(ctx, 0x33FFFFFF, 99, C_BORDER, 1));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 7));
            lp.topMargin = dp(ctx, 4);
            lp.bottomMargin = dp(ctx, 8);
            root.setLayoutParams(lp);

            fill = new View(ctx);
            fill.setBackground(glassRect(ctx, C_ACC, 99, 0, 0));
            root.addView(fill, new FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        public void setProgress(int pct) {
            int clamped = Math.max(0, Math.min(100, pct));
            root.post(() -> {
                int w = root.getWidth();
                if (w <= 0) return;
                ViewGroup.LayoutParams lp = fill.getLayoutParams();
                lp.width = Math.max(clamped > 0 ? dp(root.getContext(), 6) : 0, (w * clamped) / 100);
                fill.setLayoutParams(lp);
                fill.setBackground(glassRect(root.getContext(),
                    clamped > 85 ? C_WARN : (clamped > 60 ? C_OK : C_ACC), 99, 0, 0));
            });
        }
    }
}
