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
 * Obsidian Smoked Mica design system (v3.4).
 * Cohesive neutral monochrome palette, clear 3-level button hierarchy,
 * subtle specular borders, generous spacing, zero visual clutter.
 */
public class GlassUi {
    public static final int C_BG_TOP      = 0xFF090B0F;
    public static final int C_BG_BOT      = 0xFF0E1117;

    public static final int C_GLASS_BAR   = 0xF50B0E14;
    public static final int C_GLASS_CARD  = 0xFF141820;
    public static final int C_GLASS_SUB   = 0xFF0C0F15;
    public static final int C_SURFACE_BTN = 0xFF1E2430;
    public static final int C_BORDER      = 0x1EFFFFFF;
    public static final int C_BORDER_SUB  = 0x14FFFFFF;
    public static final int C_DIVIDER     = 0x12FFFFFF;

    public static final int C_TEXT        = 0xFFF2F4F8;
    public static final int C_MUTED       = 0xFF8F98A8;
    public static final int C_SUBTLE      = 0xFF5D6676;
    public static final int C_ACC         = 0xFFECEFF4; // Frosted silver primary accent
    public static final int C_OK          = 0xFF6EE7B7; // Connection indicator only
    public static final int C_DANGER      = 0xFFF29B9B; // Destructive outline/text only
    public static final int C_DARK_TXT    = 0xFF0B0D12;

    public interface OnToggle {
        void onToggle(boolean checked);
    }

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
        GradientDrawable sheen = new GradientDrawable();
        sheen.setColor(0x16FFFFFF);
        sheen.setCornerRadius(dp(ctx, 16));

        GradientDrawable body = new GradientDrawable();
        body.setColor(C_GLASS_CARD);
        body.setCornerRadius(dp(ctx, 16));
        body.setStroke(dp(ctx, 1), C_BORDER);

        LayerDrawable ld = new LayerDrawable(new Drawable[]{sheen, body});
        ld.setLayerInset(1, 0, dp(ctx, 1), 0, 0);
        return ld;
    }

    public static Drawable barBg(Context ctx, boolean borderBottom) {
        GradientDrawable line = new GradientDrawable();
        line.setColor(C_BORDER_SUB);

        GradientDrawable fill = new GradientDrawable();
        fill.setColor(C_GLASS_BAR);

        LayerDrawable ld = new LayerDrawable(new Drawable[]{line, fill});
        if (borderBottom) {
            ld.setLayerInset(1, 0, 0, 0, dp(ctx, 1));
        } else {
            ld.setLayerInset(1, 0, dp(ctx, 1), 0, 0);
        }
        return ld;
    }

    public static Drawable navPillBg(Context ctx, boolean active) {
        GradientDrawable gd = new GradientDrawable();
        gd.setCornerRadius(dp(ctx, 12));
        if (active) {
            gd.setColor(0x1AFFFFFF);
            gd.setStroke(dp(ctx, 1), 0x26FFFFFF);
        } else {
            gd.setColor(Color.TRANSPARENT);
        }
        return gd;
    }

    public static Drawable tabBg(Context ctx, boolean active) {
        return navPillBg(ctx, active);
    }

    public static Drawable statusDot(Context ctx, int color) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.OVAL);
        gd.setColor(color);
        int sz = dp(ctx, 8);
        gd.setSize(sz, sz);
        return gd;
    }

    public static Drawable btnBg(Context ctx, int fill, int stroke, int radiusDp) {
        GradientDrawable normal = new GradientDrawable();
        normal.setColor(fill);
        normal.setCornerRadius(dp(ctx, radiusDp));
        if (stroke != 0) normal.setStroke(dp(ctx, 1), stroke);

        int pressedColor = darken(fill, 0.80f);
        if (Color.alpha(fill) < 40) {
            pressedColor = 0x24FFFFFF;
        }
        GradientDrawable pressed = new GradientDrawable();
        pressed.setColor(pressedColor);
        pressed.setCornerRadius(dp(ctx, radiusDp));
        if (stroke != 0) pressed.setStroke(dp(ctx, 1), 0x3CFFFFFF);

        GradientDrawable disabled = new GradientDrawable();
        disabled.setColor(0x1A1E2430);
        disabled.setCornerRadius(dp(ctx, radiusDp));
        disabled.setStroke(dp(ctx, 1), 0x10FFFFFF);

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

    public static TextView sectionLabel(Context ctx, String title) {
        TextView tv = text(ctx, title.toUpperCase(java.util.Locale.ROOT), 10.5f, C_MUTED, true);
        tv.setLetterSpacing(0.08f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(ctx, 14);
        lp.bottomMargin = dp(ctx, 6);
        lp.leftMargin = dp(ctx, 4);
        tv.setLayoutParams(lp);
        return tv;
    }

    public static View divider(Context ctx) {
        View v = new View(ctx);
        v.setBackgroundColor(C_DIVIDER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(ctx, 1)));
        lp.topMargin = dp(ctx, 8);
        lp.bottomMargin = dp(ctx, 8);
        v.setLayoutParams(lp);
        return v;
    }

    public static LinearLayout card(Context ctx, String title) {
        LinearLayout ll = new LinearLayout(ctx);
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setBackground(glassCardBg(ctx));
        ll.setPadding(dp(ctx, 16), dp(ctx, 14), dp(ctx, 16), dp(ctx, 14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(ctx, 12);
        ll.setLayoutParams(lp);
        if (title != null && !title.isEmpty()) {
            TextView tv = text(ctx, title, 14f, C_TEXT, true);
            tv.setPadding(0, 0, 0, dp(ctx, 10));
            ll.addView(tv);
        }
        return ll;
    }

    public static LinearLayout settingRow(Context ctx, String label, View control) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(ctx, 4), 0, dp(ctx, 4));
        TextView tv = text(ctx, label, 13f, C_TEXT, false);
        row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.leftMargin = dp(ctx, 12);
        row.addView(control, clp);
        return row;
    }

    public static EditText edit(Context ctx, String hint, boolean multi) {
        EditText et = new EditText(ctx);
        et.setHint(hint);
        et.setHintTextColor(C_SUBTLE);
        et.setTextColor(C_TEXT);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.2f);
        et.setBackground(glassRect(ctx, C_GLASS_SUB, 12, C_BORDER_SUB, 1));
        et.setPadding(dp(ctx, 13), dp(ctx, 11), dp(ctx, 13), dp(ctx, 11));
        if (multi) {
            et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
            et.setGravity(Gravity.TOP | Gravity.START);
            et.setVerticalScrollBarEnabled(true);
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
        b.setSingleLine(true);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, compact ? 11.5f : 12.8f);
        b.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        b.setTextColor(fg);
        b.setBackground(btnBg(ctx, bg, stroke, compact ? 10 : 12));
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setGravity(Gravity.CENTER);
        b.setStateListAnimator(null);
        int ph = dp(ctx, compact ? 10 : 13);
        int pv = dp(ctx, compact ? 6 : 9);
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
        return button(ctx, label, C_SURFACE_BTN, C_TEXT, 0x24FFFFFF, icon, false, onClick);
    }

    public static Button ghostBtn(Context ctx, String label, GlassIcons.Kind icon, boolean compact, Runnable onClick) {
        return button(ctx, label, 0x0FFFFFFF, C_TEXT, C_BORDER_SUB, icon, compact, onClick);
    }

    public static Button successBtn(Context ctx, String label, GlassIcons.Kind icon, Runnable onClick) {
        return secondaryBtn(ctx, label, icon, onClick);
    }

    public static Button warnBtn(Context ctx, String label, GlassIcons.Kind icon, Runnable onClick) {
        return secondaryBtn(ctx, label, icon, onClick);
    }

    public static Button dangerBtn(Context ctx, String label, GlassIcons.Kind icon, Runnable onClick) {
        return button(ctx, label, 0x16E57373, C_DANGER, 0x38E57373, icon, false, onClick);
    }

    public static Button compactDangerBtn(Context ctx, String label, GlassIcons.Kind icon, Runnable onClick) {
        return button(ctx, label, 0x16E57373, C_DANGER, 0x38E57373, icon, true, onClick);
    }

    public static TextView pillToggle(Context ctx, String label, boolean initial, OnToggle cb) {
        final boolean[] state = new boolean[]{initial};
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setSingleLine(true);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f);
        tv.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        tv.setPadding(dp(ctx, 11), dp(ctx, 6), dp(ctx, 11), dp(ctx, 6));
        applyPillState(ctx, tv, state[0]);
        tv.setOnClickListener(v -> {
            state[0] = !state[0];
            applyPillState(ctx, tv, state[0]);
            if (cb != null) cb.onToggle(state[0]);
        });
        return tv;
    }

    private static void applyPillState(Context ctx, TextView tv, boolean on) {
        if (on) {
            tv.setBackground(glassRect(ctx, 0x28FFFFFF, 99, 0x48FFFFFF, 1));
            tv.setTextColor(C_TEXT);
        } else {
            tv.setBackground(glassRect(ctx, C_GLASS_SUB, 99, C_BORDER_SUB, 1));
            tv.setTextColor(C_MUTED);
        }
    }

    public static Switch glassSwitch(Context ctx, String label, boolean checked) {
        Switch sw = new Switch(ctx);
        sw.setText(label);
        sw.setTextColor(C_TEXT);
        sw.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        sw.setChecked(checked);
        sw.setPadding(0, dp(ctx, 6), 0, dp(ctx, 6));
        int[][] states = new int[][]{
            new int[]{android.R.attr.state_checked},
            new int[]{}
        };
        sw.setThumbTintList(new ColorStateList(states, new int[]{0xFFF2F4F8, 0xFF8F98A8}));
        sw.setTrackTintList(new ColorStateList(states, new int[]{0x48FFFFFF, 0x1AFFFFFF}));
        return sw;
    }

    public static class GlassBar {
        public final FrameLayout root;
        private final View fill;

        public GlassBar(Context ctx) {
            root = new FrameLayout(ctx);
            root.setBackground(glassRect(ctx, 0x18FFFFFF, 99, C_BORDER_SUB, 1));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 5));
            lp.topMargin = dp(ctx, 6);
            lp.bottomMargin = dp(ctx, 10);
            root.setLayoutParams(lp);

            fill = new View(ctx);
            fill.setBackground(glassRect(ctx, 0xFFDCE2EC, 99, 0, 0));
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
