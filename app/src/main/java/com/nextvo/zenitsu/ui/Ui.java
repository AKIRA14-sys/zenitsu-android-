package com.nextvo.zenitsu.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

import com.google.android.material.button.MaterialButton;
import com.nextvo.zenitsu.R;

/**
 * Small view builders used by every screen.
 *
 * The screens are built in code rather than XML layouts: the whole app is a handful of
 * simple, text-first views, and building them here keeps the styling in one place and
 * avoids a pile of layout files whose ids would have to be kept in sync with the Java.
 */
public final class Ui {
    private Ui() {}

    public static int dp(Context context, float value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, context.getResources().getDisplayMetrics()));
    }

    public static int color(Context context, int colorRes) {
        return ContextCompat.getColor(context, colorRes);
    }

    public static GradientDrawable rounded(Context context, int fillColor, int strokeColor, float radiusDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fillColor);
        drawable.setCornerRadius(dp(context, radiusDp));
        if (strokeColor != Color.TRANSPARENT) {
            drawable.setStroke(dp(context, 1), strokeColor);
        }
        return drawable;
    }

    public static LinearLayout column(Context context, int paddingDp) {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(context, paddingDp);
        layout.setPadding(pad, pad, pad, pad);
        return layout;
    }

    public static LinearLayout row(Context context) {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.HORIZONTAL);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    public static ScrollView scroll(Context context, View child) {
        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        scroll.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        scroll.addView(child, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return scroll;
    }

    public static TextView title(Context context, String text) {
        TextView view = new TextView(context);
        view.setText(text);
        view.setTextColor(color(context, R.color.zenitsu_text));
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        view.setTypeface(Typeface.DEFAULT_BOLD);
        return view;
    }

    public static TextView heading(Context context, String text) {
        TextView view = new TextView(context);
        view.setText(text);
        view.setTextColor(color(context, R.color.zenitsu_text));
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        view.setTypeface(Typeface.DEFAULT_BOLD);
        return view;
    }

    public static TextView body(Context context, String text) {
        TextView view = new TextView(context);
        view.setText(text);
        view.setTextColor(color(context, R.color.zenitsu_text));
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        view.setLineSpacing(dp(context, 3), 1f);
        return view;
    }

    public static TextView muted(Context context, String text) {
        TextView view = new TextView(context);
        view.setText(text);
        view.setTextColor(color(context, R.color.zenitsu_muted));
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        view.setLineSpacing(dp(context, 2), 1f);
        return view;
    }

    public static TextView error(Context context, String text) {
        TextView view = new TextView(context);
        view.setText(text);
        view.setTextColor(color(context, R.color.zenitsu_bad));
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        return view;
    }

    public static TextView good(Context context, String text) {
        TextView view = new TextView(context);
        view.setText(text);
        view.setTextColor(color(context, R.color.zenitsu_good));
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        return view;
    }

    public static TextView pill(Context context, String text, int fillColor, int textColor) {
        TextView view = new TextView(context);
        view.setText(text);
        view.setTextColor(textColor);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        view.setPadding(dp(context, 10), dp(context, 4), dp(context, 10), dp(context, 4));
        view.setBackground(rounded(context, fillColor, Color.TRANSPARENT, 999));
        return view;
    }

    public static LinearLayout card(Context context, int paddingDp) {
        LinearLayout card = column(context, paddingDp);
        card.setBackground(rounded(context, color(context, R.color.zenitsu_surface), color(context, R.color.zenitsu_stroke), 16));
        return card;
    }

    public static MaterialButton button(Context context, String text, boolean primary) {
        MaterialButton button = new MaterialButton(context);
        button.setText(text);
        button.setAllCaps(false);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        button.setCornerRadius(dp(context, 14));
        button.setInsetTop(0);
        button.setInsetBottom(0);
        if (primary) {
            button.setBackgroundTintList(ColorStateList.valueOf(color(context, R.color.zenitsu_accent)));
            button.setTextColor(color(context, R.color.zenitsu_on_accent));
        } else {
            button.setBackgroundTintList(ColorStateList.valueOf(color(context, R.color.zenitsu_surface_alt)));
            button.setTextColor(color(context, R.color.zenitsu_text));
        }
        return button;
    }

    public static MaterialButton dangerButton(Context context, String text) {
        MaterialButton button = button(context, text, false);
        button.setBackgroundTintList(ColorStateList.valueOf(color(context, R.color.zenitsu_bad)));
        button.setTextColor(Color.WHITE);
        return button;
    }

    public static EditText editText(Context context, String hint, int inputType) {
        EditText edit = new EditText(context);
        edit.setHint(hint);
        edit.setTextColor(color(context, R.color.zenitsu_text));
        edit.setHintTextColor(color(context, R.color.zenitsu_muted));
        edit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        edit.setInputType(inputType);
        edit.setBackground(rounded(context, color(context, R.color.zenitsu_surface_alt), color(context, R.color.zenitsu_stroke), 14));
        int pad = dp(context, 14);
        edit.setPadding(pad, pad, pad, pad);
        return edit;
    }

    public static EditText emailField(Context context) {
        return editText(context, "Administrator email", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
    }

    public static EditText passwordField(Context context) {
        return editText(context, "Password", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
    }

    public static EditText plainField(Context context, String hint) {
        return editText(context, hint, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
    }

    public static LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    public static LinearLayout.LayoutParams matchWrapTop(int topDp) {
        LinearLayout.LayoutParams params = matchWrap();
        params.topMargin = topDp;
        return params;
    }

    public static LinearLayout.LayoutParams weighted(float weight) {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight);
    }

    public static void gap(View view, int dp) {
        view.setLayoutParams(matchWrapTop(dp));
    }

    public static void setVisible(View view, boolean visible) {
        view.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    public static int statusColor(Context context, String status) {
        if (status == null) return color(context, R.color.zenitsu_muted);
        switch (status) {
            case "ended":
            case "approved":
            case "active":
            case "sent":
                return color(context, R.color.zenitsu_good);
            case "ringing":
            case "pending":
            case "connecting":
                return color(context, R.color.zenitsu_accent);
            case "missed":
            case "declined":
            case "rejected":
            case "failed":
            case "expired":
            case "skipped":
                return color(context, R.color.zenitsu_bad);
            default:
                return color(context, R.color.zenitsu_muted);
        }
    }

    public static String prettyStatus(String status) {
        if (status == null || status.isEmpty()) return "unknown";
        switch (status) {
            case "ended":
                return "ended";
            case "ringing":
                return "ringing";
            default:
                return status.replace('_', ' ');
        }
    }
}
