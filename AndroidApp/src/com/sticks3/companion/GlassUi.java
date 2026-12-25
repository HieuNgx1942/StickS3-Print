package com.sticks3.companion;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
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
 * Calm Monochrome Smoked Mica / Liquid Glass design system (v3.1).
 * No rainbow gradients, no neon colors, crisp subtle glass borders and clean hierarchy.
 */
public class GlassUi {
    public static final int C_BG_TOP     = 0xFF0B0D12;
    public static final int C_BG_BOT     = 0xFF11141B;

    public static final int C_GLASS_BAR  = 0xE00D1017;
    public static final int C_GLASS_CARD = 0xFF161A22;
    public static final int C_GLASS_SUB  = 0xFF0F1218;
    public static final int C_BORDER     = 0x1EFFFFFF;
    public static final int C_BORDER_SUB = 0x16FFFFFF;

    public static final int C_TEXT       = 0xFFEEF1F6;
    public static final int C_MUTED      = 0xFF8D96A5;
    public static final int C_SUBTLE     = 0xFF636C7C;
    public static final int C_ACC        = 0xFFE5EAF2; // Frosted silver primary accent
    public static final int C_OK         = 0xFF6EE7B7; // Understated muted sage (connection status only)
    public static final int C_WARN       = 0xFFD6DAE2; // Muted neutral slate
    public static final int C_DANGER     = 0xFFE59A9A; // Muted dusty rose (destructive outline only)
    public static final int C_DARK_TXT   = 0xFF0E1117;

    public static int dp(Context ctx, float v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }

    public static Drawable micaBackground() {
        return new GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            new int[]{C_BG_TOP, C_BG_BOT}
        );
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
        GradientDrawable card = new GradientDrawable();
        card.setColor(C_GLASS_CARD);
        card.setCornerRadius(dp(ctx, 14));
        card.setStroke(dp(ctx, 1), C_BORDER);
        return card;
    }

    public static Drawable tabBg(Context ctx, boolean active) {
        GradientDrawable gd = new GradientDrawable();
        gd.setCornerRadius(dp(ctx, 9));
        if (active) {
            gd.setColor(0x1EFFFFFF);
            gd.setStroke(dp(ctx, 1), 0x36FFFFFF);
        } else {
            gd.setColor(Color.TRANSPARENT);
        }
        return gd;
    }

    public static Drawable btnBg(Context ctx, int fill, int stroke, int radiusDp) {
        GradientDrawable normal = new GradientDrawable();
        normal.setColor(fill);
        normal.setCornerRadius(dp(ctx, radiusDp));
        if (stroke != 0) normal.setStroke(dp(ctx, 1), stroke);

        int pressedColor = darken(fill, 0.78f);
        GradientDrawable pressed = new GradientDrawable();
        pressed.setColor(pressedColor);
        pressed.setCornerRadius(dp(ctx, radiusDp));
        if (stroke != 0) pressed.setStroke(dp(ctx, 1), 0x44FFFFFF);

        GradientDrawable disabled = new GradientDrawable();
        disabled.setColor(0x281E232D);
        disabled.setCornerRadius(dp(ctx, radiusDp));
        disabled.setStroke(dp(ctx, 1), 0x12FFFFFF);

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
            TextView tv = text(ctx, title, 13.5f, C_TEXT, true);
            tv.setPadding(0, 0, 0, dp(ctx, 7));
            ll.addView(tv);
        }
        return ll;
    }

    public static EditText edit(Context ctx, String hint, boolean multi) {
        EditText et = new EditText(ctx);
        et.setHint(hint);
        et.setHintTextColor(C_SUBTLE);
        et.setTextColor(C_TEXT);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        et.setBackground(glassRect(ctx, C_GLASS_SUB, 10, C_BORDER_SUB, 1));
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
        b.setBackground(btnBg(ctx, bg, stroke, compact ? 9 : 11));
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        int ph = dp(ctx, compact ? 8 : 11);
        int pv = dp(ctx, compact ? 6 : 8);
        b.setPadding(ph, pv, ph, pv);
        if (icon != null) {
            Drawable d = GlassIcons.get(ctx, icon, fg, compact ? 13 : 15);
            b.setCompoundDrawables(d, null, null, null);
            b.setCompoundDrawablePadding(dp(ctx, compact ? 4 : 6));
        }
        b.setOnClickListener(v -> {
            if (onClick != null) onClick.run();
        });
        return b;
    }

    public static Button primaryBtn(Context ctx, String label, GlassIcons.Kind icon, Runnable onClick) {
        return button(ctx, label, C_ACC, C_DARK_TXT, 0x33FFFFFF, icon, false, onClick);
    }

    public static Button secondaryBtn(Context ctx, String label, GlassIcons.Kind icon, Runnable onClick) {
        return button(ctx, label, 0x14FFFFFF, 0xFFE2E7F0, 0x22FFFFFF, icon, false, onClick);
    }

    public static Button successBtn(Context ctx, String label, GlassIcons.Kind icon, Runnable onClick) {
        return button(ctx, label, 0xFF1F2633, 0xFFF2F4F8, 0x2EFFFFFF, icon, false, onClick);
    }

    public static Button warnBtn(Context ctx, String label, GlassIcons.Kind icon, Runnable onClick) {
        return button(ctx, label, 0xFF1F2633, 0xFFF2F4F8, 0x2EFFFFFF, icon, false, onClick);
    }

    public static Button dangerBtn(Context ctx, String label, GlassIcons.Kind icon, Runnable onClick) {
        return button(ctx, label, 0x16FFFFFF, C_DANGER, 0x38D97777, icon, false, onClick);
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
        sw.setThumbTintList(new ColorStateList(states, new int[]{0xFFEEF1F6, 0xFF8D96A5}));
        sw.setTrackTintList(new ColorStateList(states, new int[]{0x40FFFFFF, 0x18FFFFFF}));
        return sw;
    }

    public static class GlassBar {
        public final FrameLayout root;
        private final View fill;

        public GlassBar(Context ctx) {
            root = new FrameLayout(ctx);
            root.setBackground(glassRect(ctx, 0x18FFFFFF, 99, C_BORDER_SUB, 1));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 6));
            lp.topMargin = dp(ctx, 5);
            lp.bottomMargin = dp(ctx, 8);
            root.setLayoutParams(lp);

            fill = new View(ctx);
            fill.setBackground(glassRect(ctx, 0xFFCBD5E1, 99, 0, 0));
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
            });
        }
    }
}
