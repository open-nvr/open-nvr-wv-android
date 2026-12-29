package org.opennvr.android.tv;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.opennvr.android.R;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;

/** View building blocks, sized for a screen read from across a room. */
final class Ui {
    private Ui() {
    }

    static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    static GradientDrawable box(Context c, int fill, int stroke, float strokeDp, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(c, radiusDp));
        if (strokeDp > 0) d.setStroke(dp(c, strokeDp), stroke);
        return d;
    }

    /** Quiet at rest, a bright frame when the remote is on it. */
    static Drawable focusBackground(Context c, int restFill) {
        StateListDrawable s = new StateListDrawable();
        int accent = c.getColor(R.color.brand_accent);
        s.addState(new int[]{android.R.attr.state_focused}, box(c, c.getColor(R.color.brand_primary), accent, 3, 8));
        s.addState(new int[]{android.R.attr.state_selected}, box(c, c.getColor(R.color.brand_primary), accent, 3, 8));
        s.addState(new int[]{}, box(c, restFill, 0, 0, 8));
        return s;
    }

    /** A list or grid selector that shows only while the list itself has focus. */
    static Drawable selector(Context c, int fill) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_focused}, box(c, fill, c.getColor(R.color.brand_accent), 3, 8));
        s.addState(new int[]{}, box(c, 0, 0, 0, 8));
        return s;
    }

    static TextView text(Context c, CharSequence value, float sp, int colorRes) {
        TextView t = new TextView(c);
        t.setText(value);
        t.setTextSize(sp);
        t.setTextColor(c.getColor(colorRes));
        return t;
    }

    static TextView oneLine(TextView t) {
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    static Button button(Context c, CharSequence label, View.OnClickListener onClick) {
        Button b = new Button(c);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(16);
        b.setTextColor(c.getColor(R.color.text_on_bg));
        b.setBackground(focusBackground(c, c.getColor(R.color.field_bg)));
        b.setStateListAnimator(null);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(dp(c, 18), dp(c, 10), dp(c, 18), dp(c, 10));
        b.setOnClickListener(onClick);
        return b;
    }

    static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    static LinearLayout column(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    static LinearLayout.LayoutParams margins(LinearLayout.LayoutParams p, int l, int t, int r, int b) {
        p.setMargins(l, t, r, b);
        return p;
    }

    /**
     * Sizes a video surface to the largest box of the picture's shape that
     * fits its parent, which must be a FrameLayout.
     */
    static void fit(final android.view.SurfaceView surface, final float aspect) {
        final View parent = (View) surface.getParent();
        if (parent == null || aspect <= 0) return;
        parent.post(() -> {
            int w = parent.getWidth() - parent.getPaddingLeft() - parent.getPaddingRight();
            int h = parent.getHeight() - parent.getPaddingTop() - parent.getPaddingBottom();
            if (w <= 0 || h <= 0) return;
            int fw = w;
            int fh = Math.round(w / aspect);
            if (fh > h) {
                fh = h;
                fw = Math.round(h * aspect);
            }
            surface.setLayoutParams(new android.widget.FrameLayout.LayoutParams(fw, fh, Gravity.CENTER));
        });
    }

    private static final DateTimeFormatter DATE_TIME =
            DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.MEDIUM);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofLocalizedTime(FormatStyle.MEDIUM);

    /** Date and time on this TV's clock. */
    static String dateTime(Instant t) {
        return t == null ? "" : DATE_TIME.format(t.atZone(ZoneId.systemDefault()));
    }

    static String time(Instant t) {
        return t == null ? "" : TIME.format(t.atZone(ZoneId.systemDefault()));
    }
}
