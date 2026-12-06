package com.gathin.tvhome;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.text.Layout;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.HorizontalScrollView;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Looks over whatever screen is showing for the faults a person would otherwise have to spot on the TV:
 * words cut off or broken in the middle, a selected button whose rim would be cut by the box it sits in,
 * labels lying on top of each other, and text too small to read from a sofa. It only reads the screen and
 * writes what it finds to the log (tag UiAudit); it changes nothing.
 *
 * From a computer: adb shell am broadcast -a com.gathin.tvhome.AUDIT, then adb logcat -d -s UiAudit.
 */
final class UiAudit {

    static final String ACTION = "com.gathin.tvhome.AUDIT";
    private static final String TAG = "UiAudit";
    /** How far a selected thing grows past its own box on each side, as a part of its size. */
    private static final float GROW = 0.04f;

    private UiAudit() {
    }

    /** A receiver for an activity to register while it is in front: on the broadcast, its screen is looked over. */
    private static final java.util.Map<Activity, BroadcastReceiver> watching = new java.util.WeakHashMap<>();

    /** Call from an activity's onCreate: from then on a broadcast looks its screen over, while it is the one in front. */
    static void attach(final Activity a) {
        BroadcastReceiver r = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                if (!a.hasWindowFocus()) return;
                String note = i.getStringExtra("at");
                run(a.getWindow().getDecorView(), a.getClass().getSimpleName() + (note == null ? "" : " " + note));
            }
        };
        try {
            a.registerReceiver(r, new android.content.IntentFilter(ACTION));
            watching.put(a, r);
        } catch (Throwable ignored) {
        }
    }

    /** Call from the activity's onDestroy. */
    static void detach(Activity a) {
        BroadcastReceiver r = watching.remove(a);
        try {
            if (r != null) a.unregisterReceiver(r);
        } catch (Throwable ignored) {
        }
    }

    static int run(View root, String where) {
        Set<String> found = new LinkedHashSet<>();
        List<TextView> texts = new ArrayList<>();
        float sp = root.getResources().getDisplayMetrics().scaledDensity;
        selectable = 0;
        pictures.clear();
        buttons.clear();
        try {
            walk(root, root, 1f, found, texts, sp);
            overPictures(root, found);
            overlaps(texts, found);
        } finally {
            pictures.clear();
            buttons.clear();
        }
        // A screen with things to select and the selector on none of them: the remote would seem dead.
        if (selectable > 0 && root.hasWindowFocus() && root.findFocus() == null) found.add("NOTHING IS SELECTED  (" + selectable + " things could be)");
        Log.i(TAG, "== " + where + ": " + found.size() + " finding" + (found.size() == 1 ? "" : "s"));
        int n = 0;
        for (String f : found) {
            if (n++ >= 60) break;
            Log.i(TAG, "   " + f);
        }
        return found.size();
    }

    private static int selectable;
    private static final List<View> pictures = new ArrayList<>(), buttons = new ArrayList<>();

    private static boolean inside(View v, View of) {
        for (ViewParent p = v.getParent(); p instanceof View; p = p.getParent()) if (p == of) return true;
        return false;
    }

    /** A selectable thing lying over a picture it is no part of (a row that slid under a poster, say). */
    private static void overPictures(View root, Set<String> found) {
        long screen = (long) root.getWidth() * root.getHeight();
        Rect a = new Rect(), b = new Rect();
        for (View f : buttons) {
            if (!f.getGlobalVisibleRect(a)) continue;
            String fp = pane(f);
            for (View p : pictures) {
                if (!fp.isEmpty() && !fp.equals(pane(p))) continue;      // a pane over the home screen: the picture is behind it
                if (p == f || inside(p, f) || inside(f, p) || !p.getGlobalVisibleRect(b) || covered(f, p)) continue;
                if ((long) b.width() * b.height() > screen * 0.4) continue;            // a wallpaper lies under everything
                if (f.getParent() == p.getParent() && f.getParent() instanceof android.widget.FrameLayout) continue;   // stacked on purpose
                int w = Math.min(a.right, b.right) - Math.max(a.left, b.left), h = Math.min(a.bottom, b.bottom) - Math.max(a.top, b.top);
                if (w > 6 && h > 6 && (long) w * h > (long) a.width() * a.height() * 0.15) {
                    found.add("BUTTON OVER A PICTURE  " + name(f));
                    break;
                }
            }
        }
    }

    private static boolean scroller(Object v) {
        return v instanceof ScrollView || v instanceof HorizontalScrollView || (v != null && v.getClass().getName().contains("RecyclerView"));
    }

    private static String name(View v) {
        if (v instanceof TextView) return "“" + clip(((TextView) v).getText()) + "”";
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                String inner = name(g.getChildAt(i));
                if (inner.startsWith("“") && inner.length() > 2) return inner;
            }
        }
        return v.getClass().getSimpleName();
    }

    private static String clip(CharSequence s) {
        String t = s.toString().replace('\n', ' ').trim();
        return t.length() > 34 ? t.substring(0, 34) + "…" : t;
    }

    private static void walk(View root, View v, float alpha, Set<String> found, List<TextView> texts, float sp) {
        if (v.getVisibility() != View.VISIBLE) return;
        alpha *= v.getAlpha();
        if (alpha < 0.1f || v.getWidth() == 0 || v.getHeight() == 0) return;
        Rect seen = new Rect();
        boolean onScreen = v.getGlobalVisibleRect(seen) && seen.width() > 2 && seen.height() > 2;
        if (v instanceof TextView && onScreen) text((TextView) v, found, texts, sp);
        if (v.isFocusable() && onScreen && !scroller(v)) {
            selectable++;
            buttons.add(v);
        }
        if (v instanceof android.widget.ImageView && onScreen && ((android.widget.ImageView) v).getDrawable() != null && !v.isFocusable()) pictures.add(v);
        if (v.isFocusable() && onScreen && !(v instanceof android.widget.EditText) && !scroller(v)) rim(v, found);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) walk(root, g.getChildAt(i), alpha, found, texts, sp);
        }
    }

    /** Words cut off, broken in the middle, or too small. */
    private static void text(TextView t, Set<String> found, List<TextView> texts, float sp) {
        CharSequence s = t.getText();
        Layout l = t.getLayout();
        if (s == null || s.toString().trim().isEmpty() || l == null) return;
        texts.add(t);
        int roomW = t.getWidth() - t.getTotalPaddingLeft() - t.getTotalPaddingRight();
        int roomH = t.getHeight() - t.getTotalPaddingTop() - t.getTotalPaddingBottom();
        boolean dots = false;
        for (int i = 0; i < l.getLineCount(); i++) if (l.getEllipsisCount(i) > 0) dots = true;
        if (dots && s.length() <= 18) found.add("SHORT TEXT SHORTENED  " + name(t) + "  (a label this short should fit whole)");
        if (t.getEllipsize() == null && l.getLineCount() == 1 && Layout.getDesiredWidth(s, t.getPaint()) > roomW + 2)
            found.add("CUT AT THE SIDE  " + name(t));
        if (l.getHeight() > roomH + 3) found.add("CUT AT THE BOTTOM  " + name(t) + "  (" + l.getLineCount() + " lines in room for less)");
        for (int i = 0; i + 1 < l.getLineCount(); i++) {
            int end = l.getLineEnd(i);
            if (end > 0 && end < s.length() && Character.isLetter(s.charAt(end - 1)) && Character.isLetter(s.charAt(end))) {
                found.add("WORD BROKEN ACROSS LINES  " + name(t));
                break;
            }
        }
        int back = behind(t);
        if (back != 0) {
            boolean pale = !Ui.readsOnWhite(t.getCurrentTextColor());
            String what = pale ? "" : null;
            if (s instanceof android.text.Spanned) {
                android.text.Spanned sp2 = (android.text.Spanned) s;
                for (Ui.Tint x : sp2.getSpans(0, s.length(), Ui.Tint.class)) if (!x.onWhite) what = " (a coloured part)";
                for (android.text.style.ForegroundColorSpan x : sp2.getSpans(0, s.length(), android.text.style.ForegroundColorSpan.class))
                    if (!Ui.readsOnWhite(x.getForegroundColor())) what = " (a coloured part)";
            }
            if (what != null) found.add("LIGHT WORDS ON A LIGHT BACKGROUND  " + name(t) + what);
        }
        if (t.getTextSize() / sp < 9.9f) found.add("VERY SMALL TEXT  " + Math.round(t.getTextSize() / sp) + "sp  " + name(t));
    }

    /**
     * The light, solid colour these words sit on, or 0 when what is behind them is dark, see-through or a
     * picture. Looks at the view and up through its parents for the nearest solid background.
     */
    private static int behind(View t) {
        for (View v = t; v != null; v = v.getParent() instanceof View ? (View) v.getParent() : null) {
            android.graphics.drawable.Drawable d = v.getBackground();
            int c = 0;
            if (d instanceof Ui.Lit) c = 0xFFFFFFFF;
            else if (d instanceof android.graphics.drawable.ColorDrawable) c = ((android.graphics.drawable.ColorDrawable) d).getColor();
            else if (d instanceof android.graphics.drawable.GradientDrawable) {
                android.graphics.drawable.GradientDrawable g = (android.graphics.drawable.GradientDrawable) d;
                int[] cs = g.getColors();
                if (cs != null && cs.length > 0) c = cs[0];
                else if (g.getColor() != null) c = g.getColor().getDefaultColor();
            }
            if ((c >>> 24) >= 0xB0) return Ui.light(c) > 0.6f ? c : 0;
        }
        return 0;
    }

    /**
     * Would this thing's rim be cut when it is selected and grows? A view's drawing is cut by the padding box of
     * a parent that clips to padding, and by the bounds of any ancestor whose own parent clips its children.
     * Only a cut that happens at rest counts: something already scrolled part way out is left alone.
     */
    /** Tags (R.id.label) a page sets so its known false alarms are not reported. */
    static final String PANE = "audit:pane", PANE_NO_GROW = "audit:pane-no-grow";

    /** The nearest such tag on the view or above it, or "". */
    private static String pane(View v) {
        for (View p = v; p != null; p = p.getParent() instanceof View ? (View) p.getParent() : null) {
            Object t = p.getTag(R.id.label);
            if (PANE.equals(t) || PANE_NO_GROW.equals(t)) return (String) t;
        }
        return "";
    }

    private static void rim(View f, Set<String> found) {
        if (PANE_NO_GROW.equals(pane(f))) return;     // its pieces light up without growing: no rim can be cut
        int gx = Math.max(2, Math.round(f.getWidth() * GROW)), gy = Math.max(2, Math.round(f.getHeight() * GROW));
        Rect plain = new Rect(0, 0, f.getWidth(), f.getHeight()), grown = new Rect(-gx, -gy, f.getWidth() + gx, f.getHeight() + gy);
        View child = f;
        ViewParent up = f.getParent();
        int depth = 0;
        while (up instanceof ViewGroup && depth++ < 30) {
            ViewGroup a = (ViewGroup) up;
            int dx = child.getLeft() - a.getScrollX(), dy = child.getTop() - a.getScrollY();
            plain.offset(dx, dy);
            grown.offset(dx, dy);
            boolean padded = a.getPaddingLeft() + a.getPaddingTop() + a.getPaddingRight() + a.getPaddingBottom() > 0;
            if (a.getClipToPadding() && padded) {
                Rect box = new Rect(a.getPaddingLeft(), a.getPaddingTop(), a.getWidth() - a.getPaddingRight(), a.getHeight() - a.getPaddingBottom());
                if (box.contains(plain) && !box.contains(grown)) {
                    found.add("RIM CUT BY PADDING  " + name(f) + "  inside a " + a.getClass().getSimpleName() + " that clips to its padding");
                    return;
                }
            }
            if (a.getParent() instanceof ViewGroup && ((ViewGroup) a.getParent()).getClipChildren()) {
                Rect box = new Rect(0, 0, a.getWidth(), a.getHeight());
                if (box.contains(plain) && !box.contains(grown)) {
                    found.add("RIM CUT AT AN EDGE  " + name(f) + "  by the edge of its " + a.getClass().getSimpleName()
                            + (scroller(a) ? " (a scrolling list with no room kept at that side)" : ""));
                    return;
                }
            }
            child = a;
            up = a.getParent();
        }
    }

    /**
     * True when one of the two lies under a whole layer that holds the other: a page opened over the home screen
     * hides the home screen's words, so they are not "on" the page's words. The two branches part at some common
     * parent; if that parent stacks its children and the later branch spans it, the earlier one is hidden.
     */
    private static boolean covered(View a, View b) {
        List<View> up = new ArrayList<>();
        for (View v = a; v != null; v = v.getParent() instanceof View ? (View) v.getParent() : null) up.add(v);
        View lower = b;
        for (View v = b; v != null; v = v.getParent() instanceof View ? (View) v.getParent() : null) {
            int at = up.indexOf(v);
            if (at > 0) {
                View branchA = up.get(at - 1), branchB = lower;
                if (!(v instanceof android.widget.FrameLayout) || branchA == branchB) return false;
                ViewGroup g = (ViewGroup) v;
                View top = g.indexOfChild(branchA) > g.indexOfChild(branchB) ? branchA : branchB;
                return top.getWidth() >= g.getWidth() * 0.9f && top.getHeight() >= g.getHeight() * 0.9f;
            }
            lower = v;
        }
        return false;
    }

    /** Two pieces of text lying on each other. Text stacked on purpose inside one frame is left alone. */
    private static void overlaps(List<TextView> texts, Set<String> found) {
        List<Rect> where = new ArrayList<>();
        for (TextView t : texts) {
            Rect r = new Rect();
            t.getGlobalVisibleRect(r);
            r.left += t.getTotalPaddingLeft();
            r.right -= t.getTotalPaddingRight();
            r.top += t.getTotalPaddingTop();
            r.bottom -= t.getTotalPaddingBottom();
            // The words may be narrower than their box: only the part they cover counts.
            Layout l = t.getLayout();
            float widest = 0;
            for (int i = 0; i < l.getLineCount(); i++) widest = Math.max(widest, l.getLineWidth(i));
            if (widest < r.width()) {
                int g = t.getGravity() & android.view.Gravity.HORIZONTAL_GRAVITY_MASK;
                if (g == android.view.Gravity.CENTER_HORIZONTAL) {
                    int mid = r.centerX();
                    r.left = mid - (int) (widest / 2);
                    r.right = mid + (int) (widest / 2);
                } else if (g == android.view.Gravity.RIGHT || (t.getGravity() & android.view.Gravity.END) == android.view.Gravity.END) {
                    r.left = r.right - (int) widest;
                } else {
                    r.right = r.left + (int) widest;
                }
            }
            where.add(r);
        }
        int n = 0;
        for (int i = 0; i < texts.size() && n < 12; i++) {
            for (int k = i + 1; k < texts.size() && n < 12; k++) {
                if (texts.get(i).getParent() == texts.get(k).getParent() && texts.get(i).getParent() instanceof android.widget.FrameLayout) continue;
                if (covered(texts.get(i), texts.get(k))) continue;
                Rect a = where.get(i), b = where.get(k);
                int w = Math.min(a.right, b.right) - Math.max(a.left, b.left), h = Math.min(a.bottom, b.bottom) - Math.max(a.top, b.top);
                if (w > 8 && h > 8) {
                    found.add("TEXT OVER TEXT  " + name(texts.get(i)) + "  and  " + name(texts.get(k)));
                    n++;
                } else if (w <= 0 && w > -5 && h > 0.6f * Math.min(a.height(), b.height())) {
                    // On one line with no air between them: they read as one word.
                    found.add("TEXT TOUCHING TEXT  " + name(texts.get(i)) + "  and  " + name(texts.get(k)));
                    n++;
                }
            }
        }
    }
}
