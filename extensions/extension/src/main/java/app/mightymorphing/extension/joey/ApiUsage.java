package app.mightymorphing.extension.joey;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Tracks Reddit's OAuth rate-limit headers (x-ratelimit-used, x-ratelimit-remaining,
 * x-ratelimit-reset) from responses Joey already receives, and shows a compact live
 * {@code used/limit} pill right next to the username in the left sidebar header.
 * Zero extra network requests and zero background timers.
 */
public final class ApiUsage {
    private static final String BADGE_TAG = "morphe_api_usage";
    private static final int DEFAULT_LIMIT = 1000;

    static final int LEVEL_NORMAL = 0;
    static final int LEVEL_WARN = 1;
    static final int LEVEL_CRIT = 2;

    private static final int COLOR_WARN_TEXT = 0xFFFFB300;
    private static final int COLOR_WARN_BG = 0x33FFB300;
    private static final int COLOR_CRIT_TEXT = 0xFFEF5350;
    private static final int COLOR_CRIT_BG = 0x38EF5350;

    private static final AtomicInteger sSessionHits = new AtomicInteger(0);
    private static volatile int sWindowUsed = -1;
    private static volatile int sWindowRemaining = -1;
    private static volatile int sWindowLimit = -1;
    private static volatile long sResetAtElapsedMs = 0L;
    private static volatile long sLastUpdatedElapsedMs = 0L;
    private static volatile int sLastCode = 0;

    private static volatile Handler sMain;
    private static volatile WeakReference<TextView> sBadgeRef;
    private static volatile boolean sRefreshQueued;
    private static volatile boolean sDrawerVisible;
    private static volatile int sNameViewId;
    private static final Rect VIS_RECT = new Rect();
    private static String sLastBadgeText;
    private static int sLastBgColor;
    private static int sLastFgColor;
    private static boolean sHasBadgeStyle;
    private static volatile Boolean sEnabled;
    private static volatile Class<?> sHeadersClass;
    private static volatile Method sHeadersGetMethod;
    private static volatile Class<?> sHolderClass;
    private static volatile Field sHolderItemViewField;

    private ApiUsage() {
    }

    private static Handler mainHandler() {
        Handler h = sMain;
        if (h == null) {
            h = new Handler(Looper.getMainLooper());
            sMain = h;
        }
        return h;
    }

    // ---- Tracking hook ----

    /** Hooked on net.dean.jraw.http.m.<init>(..., headers, code) and MoreComments replies. */
    public static void record(int code, Object headers) {
        try {
            String usedStr = header(headers, "x-ratelimit-used");
            String remStr = header(headers, "x-ratelimit-remaining");
            String resetStr = header(headers, "x-ratelimit-reset");
            if (usedStr == null && remStr == null && code != 429) return;
            recordHeaders(code, usedStr, remStr, resetStr, SystemClock.elapsedRealtime());
        } catch (Throwable ignored) {
        }
    }

    static void recordHeaders(int code, String usedStr, String remStr, String resetStr, long nowElapsedMs) {
        int used = parseCount(usedStr);
        int rem = parseCount(remStr);
        long resetSec = parseSeconds(resetStr);
        if (used < 0 && rem < 0 && code != 429) return;

        sSessionHits.incrementAndGet();
        sLastCode = code;
        sLastUpdatedElapsedMs = nowElapsedMs;

        if (used >= 0 && rem >= 0) {
            sWindowUsed = used;
            sWindowRemaining = rem;
            sWindowLimit = Math.max(1, used + rem);
            if (resetSec > 0) {
                sResetAtElapsedMs = nowElapsedMs + resetSec * 1000L;
            }
        } else if (code == 429) {
            int limit = sWindowLimit > 0 ? sWindowLimit : DEFAULT_LIMIT;
            sWindowLimit = limit;
            sWindowUsed = limit;
            sWindowRemaining = 0;
            if (resetSec > 0) {
                sResetAtElapsedMs = nowElapsedMs + resetSec * 1000L;
            }
        }

        queueRefresh();
    }

    private static void queueRefresh() {
        if (!sDrawerVisible || Boolean.FALSE.equals(sEnabled)) return;
        WeakReference<TextView> ref = sBadgeRef;
        if (ref == null || ref.get() == null || sRefreshQueued) return;
        sRefreshQueued = true;
        try {
            mainHandler().post(ApiUsage::refreshAttached);
        } catch (Throwable ignored) {
            sRefreshQueued = false;
        }
    }

    static boolean shouldQueueRefreshForTest() {
        return sDrawerVisible && !Boolean.FALSE.equals(sEnabled);
    }

    /** Hooked on MyDrawerLayout.l(View, float): refresh when left drawer starts opening. */
    public static void onDrawerSlide(View drawerView, float offset) {
        if (offset > 0f) {
            if (!sDrawerVisible && containsBadge(drawerView)) {
                sDrawerVisible = true;
                refreshAttached();
            }
        } else if (sDrawerVisible && containsBadge(drawerView)) {
            sDrawerVisible = false;
        }
    }

    /** Hooked on MyDrawerLayout.k(View): left drawer finished opening. */
    public static void onDrawerOpened(View drawerView) {
        if (containsBadge(drawerView)) {
            sDrawerVisible = true;
            refreshAttached();
        }
    }

    /** Hooked on MyDrawerLayout.j(View): left drawer finished closing. */
    public static void onDrawerClosed(View drawerView) {
        if (containsBadge(drawerView)) {
            sDrawerVisible = false;
        }
    }

    private static boolean containsBadge(View drawerView) {
        if (drawerView == null) return false;
        WeakReference<TextView> ref = sBadgeRef;
        TextView badge = ref == null ? null : ref.get();
        if (badge == null) return false;
        ViewParent parent = badge.getParent();
        while (parent != null) {
            if (parent == drawerView) return true;
            parent = parent.getParent();
        }
        return false;
    }

    // ---- Pure formatting & level helpers ----

    static boolean isWindowExpired(long nowElapsedMs) {
        return sWindowLimit > 0 && sResetAtElapsedMs > 0 && nowElapsedMs >= sResetAtElapsedMs;
    }

    static String formatPill(long nowElapsedMs) {
        if (sWindowLimit <= 0) {
            int hits = sSessionHits.get();
            return (hits > 0 ? hits : 0) + "/" + DEFAULT_LIMIT;
        }
        if (isWindowExpired(nowElapsedMs)) {
            return "0/" + sWindowLimit;
        }
        return sWindowUsed + "/" + sWindowLimit;
    }

    static int severityLevel(long nowElapsedMs) {
        if (sWindowLimit <= 0 || isWindowExpired(nowElapsedMs)) return LEVEL_NORMAL;
        if (sLastCode == 429 && sWindowRemaining <= 0) return LEVEL_CRIT;
        float ratio = sWindowUsed / (float) sWindowLimit;
        if (ratio >= 0.90f) return LEVEL_CRIT;
        if (ratio >= 0.70f) return LEVEL_WARN;
        return LEVEL_NORMAL;
    }

    static String formatBreakdown(long nowElapsedMs) {
        StringBuilder out = new StringBuilder();
        int hits = sSessionHits.get();
        if (sWindowLimit <= 0) {
            out.append("Window used: 0 / ").append(DEFAULT_LIMIT).append(" (no calls yet)");
            out.append("\nRemaining: ").append(DEFAULT_LIMIT);
            out.append("\nResets in: \u2014");
        } else if (isWindowExpired(nowElapsedMs)) {
            out.append("Window used: 0 / ").append(sWindowLimit).append(" (reset)");
            out.append("\nRemaining: ").append(sWindowLimit);
            out.append("\nResets in: Reset");
        } else {
            out.append("Window used: ").append(sWindowUsed).append(" / ").append(sWindowLimit);
            out.append("\nRemaining: ").append(sWindowRemaining);
            out.append("\nResets in: ");
            if (sResetAtElapsedMs > nowElapsedMs) {
                long secs = (sResetAtElapsedMs - nowElapsedMs + 999L) / 1000L;
                if (secs >= 60) {
                    out.append(secs / 60).append("m ").append(secs % 60).append("s");
                } else {
                    out.append(secs).append("s");
                }
            } else {
                out.append("\u2014");
            }
        }
        out.append("\nThis session: ").append(hits).append(hits == 1 ? " API hit" : " API hits");
        if (sLastCode > 0) {
            out.append("\nLast response: HTTP ").append(sLastCode);
        }
        return out.toString();
    }

    static void resetForTest() {
        sSessionHits.set(0);
        sWindowUsed = -1;
        sWindowRemaining = -1;
        sWindowLimit = -1;
        sResetAtElapsedMs = 0L;
        sLastUpdatedElapsedMs = 0L;
        sLastCode = 0;
        sBadgeRef = null;
        sRefreshQueued = false;
        sDrawerVisible = false;
        sNameViewId = 0;
        sLastBadgeText = null;
        sLastBgColor = 0;
        sLastFgColor = 0;
        sHasBadgeStyle = false;
        sEnabled = null;
    }

    // ---- Settings ----

    static void setEnabled(boolean on) {
        sEnabled = on;
        try {
            mainHandler().post(ApiUsage::refreshAttached);
        } catch (Throwable ignored) {
        }
    }

    private static boolean isEnabled(Context context) {
        Boolean cached = sEnabled;
        if (cached == null) {
            cached = MorpheSettings.apiUsageBadge(context);
            sEnabled = cached;
        }
        return cached;
    }

    // ---- UI hooks ----

    /** Hooked at the end of Lva/c;.p (drawer account header bind) for both Modern and Classic. */
    public static void attach(Object holder) {
        try {
            if (holder == null) return;
            View itemView;
            if (holder instanceof View) {
                itemView = (View) holder;
            } else {
                Class<?> cls = holder.getClass();
                if (sHolderClass != cls) {
                    sHolderItemViewField = cls.getField("itemView");
                    sHolderClass = cls;
                }
                Object field = sHolderItemViewField.get(holder);
                if (!(field instanceof View)) return;
                itemView = (View) field;
            }
            attachToHeader(itemView, null);
        } catch (Throwable ignored) {
        }
    }

    /** Called by Sidebar.paintAccount after styling the Modern UI account row. */
    static void styleForAccount(View header, ModernUi.Palette palette) {
        try {
            attachToHeader(header, palette);
        } catch (Throwable ignored) {
        }
    }

    private static int nameViewId(View root, Context context) {
        int id = sNameViewId;
        if (id == 0) {
            id = root.getResources().getIdentifier("currentusername", "id", context.getPackageName());
            if (id != 0) sNameViewId = id;
        }
        return id;
    }

    private static void attachToHeader(View root, ModernUi.Palette palette) {
        if (root == null) return;
        Context context = root.getContext();
        if (context == null) return;
        int nameId = nameViewId(root, context);
        if (nameId == 0) return;
        View nameView = root.findViewById(nameId);
        if (!(nameView instanceof TextView) || !(nameView.getParent() instanceof ViewGroup)) return;

        TextView name = (TextView) nameView;
        ViewGroup row = (ViewGroup) name.getParent();
        TextView badge = (TextView) row.findViewWithTag(BADGE_TAG);

        if (!isEnabled(context)) {
            if (badge != null) badge.setVisibility(View.GONE);
            name.setMaxWidth(Integer.MAX_VALUE);
            return;
        }

        float density = root.getResources().getDisplayMetrics().density;
        if (badge == null) {
            badge = new TextView(context);
            badge.setTag(BADGE_TAG);
            badge.setTextSize(11f);
            badge.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            badge.setSingleLine(true);
            badge.setGravity(Gravity.CENTER);
            int padH = Math.round(7 * density);
            int padV = Math.round(2 * density);
            badge.setPadding(padH, padV, padH, padV);
            badge.setClickable(true);
            badge.setFocusable(true);
            badge.setContentDescription("Reddit API usage");
            badge.setOnClickListener(v -> showBreakdown(v.getContext()));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.gravity = Gravity.CENTER_VERTICAL;
            lp.leftMargin = Math.round(6 * density);
            lp.rightMargin = Math.round(6 * density);
            int idx = row.indexOfChild(name) + 1;
            row.addView(badge, idx, lp);
        }

        if (badge.getVisibility() != View.VISIBLE) badge.setVisibility(View.VISIBLE);

        // Keep long usernames from squeezing the pill or dropdown arrow off-screen.
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        View mark = row.findViewWithTag("morphe_user_mark");
        boolean hasAvatar = mark != null && mark.getVisibility() == View.VISIBLE;
        name.setMaxWidth(Math.round((hasAvatar ? 132 : 172) * density));

        sBadgeRef = new WeakReference<>(badge);
        sDrawerVisible = badge.isAttachedToWindow() && badge.isShown();
        ModernUi.Palette active = palette != null ? palette
                : (ModernUi.isModernUiEnabled(context) ? ModernUi.getPalette(context) : null);
        applyBadgeAppearance(badge, name, active);
    }

    private static void applyBadgeAppearance(TextView badge, TextView name, ModernUi.Palette palette) {
        long now = SystemClock.elapsedRealtime();
        String text = formatPill(now);
        if (!text.equals(sLastBadgeText) || !text.contentEquals(badge.getText())) {
            sLastBadgeText = text;
            badge.setText(text);
        }
        int level = severityLevel(now);
        int bgColor;
        int fgColor;
        if (level == LEVEL_CRIT) {
            bgColor = COLOR_CRIT_BG;
            fgColor = COLOR_CRIT_TEXT;
        } else if (level == LEVEL_WARN) {
            bgColor = COLOR_WARN_BG;
            fgColor = COLOR_WARN_TEXT;
        } else if (palette != null) {
            bgColor = palette.containerHigh;
            fgColor = palette.onSurfaceVariant;
        } else {
            int textColor = name != null ? name.getCurrentTextColor() : 0xFFFFFFFF;
            int brightness = (Color.red(textColor) * 299 + Color.green(textColor) * 587
                    + Color.blue(textColor) * 114) / 1000;
            bgColor = brightness > 128 ? 0x33000000 : 0x22000000;
            fgColor = (textColor & 0x00FFFFFF) | 0xD9000000;
        }

        GradientDrawable pill;
        if (badge.getBackground() instanceof GradientDrawable) {
            pill = (GradientDrawable) badge.getBackground();
        } else {
            float density = badge.getResources().getDisplayMetrics().density;
            pill = new GradientDrawable();
            pill.setCornerRadius(999f * density);
            badge.setBackground(pill);
            sHasBadgeStyle = false;
        }
        if (!sHasBadgeStyle || sLastBgColor != bgColor) {
            sLastBgColor = bgColor;
            pill.setColor(bgColor);
        }
        if (!sHasBadgeStyle || sLastFgColor != fgColor) {
            sLastFgColor = fgColor;
            badge.setTextColor(fgColor);
        }
        sHasBadgeStyle = true;
    }

    private static void refreshAttached() {
        sRefreshQueued = false;
        WeakReference<TextView> ref = sBadgeRef;
        TextView badge = ref == null ? null : ref.get();
        if (badge == null || !badge.isAttachedToWindow() || !badge.isShown()
                || !badge.getGlobalVisibleRect(VIS_RECT)) {
            sDrawerVisible = false;
            return;
        }
        Context context = badge.getContext();
        if (context == null) return;
        ViewGroup row = badge.getParent() instanceof ViewGroup ? (ViewGroup) badge.getParent() : null;
        int nameId = row == null ? 0 : nameViewId(row, context);
        View nameView = nameId == 0 || row == null ? null : row.findViewById(nameId);
        TextView name = nameView instanceof TextView ? (TextView) nameView : null;

        if (!isEnabled(context)) {
            badge.setVisibility(View.GONE);
            if (name != null) name.setMaxWidth(Integer.MAX_VALUE);
            return;
        }

        if (badge.getVisibility() != View.VISIBLE) badge.setVisibility(View.VISIBLE);
        ModernUi.Palette palette = ModernUi.isModernUiEnabled(context) ? ModernUi.getPalette(context) : null;
        applyBadgeAppearance(badge, name, palette);
    }

    private static void showBreakdown(Context context) {
        try {
            Activity activity = findActivity(context);
            if (activity == null || activity.isFinishing()) return;
            LinearLayout page = MorpheDialog.page(activity, "Reddit API usage",
                    formatBreakdown(SystemClock.elapsedRealtime()));
            AlertDialog[] shown = new AlertDialog[1];
            TextView close = MorpheDialog.action(activity, "Close", MorpheDialog.GOLD);
            close.setOnClickListener(v -> {
                if (shown[0] != null) shown[0].dismiss();
            });
            page.addView(MorpheDialog.actions(activity, close));
            shown[0] = MorpheDialog.show(activity, page);
        } catch (Throwable ignored) {
        }
    }

    // ---- Helpers ----

    private static Activity findActivity(Context context) {
        Context current = context;
        for (int depth = 0; current instanceof ContextWrapper && depth < 8; depth++) {
            if (current instanceof Activity) return (Activity) current;
            current = ((ContextWrapper) current).getBaseContext();
        }
        return current instanceof Activity ? (Activity) current : null;
    }

    private static String header(Object headers, String name) {
        try {
            if (headers == null) return null;
            Class<?> cls = headers.getClass();
            Method get = sHeadersGetMethod;
            if (sHeadersClass != cls || get == null) {
                get = cls.getMethod("get", String.class);
                sHeadersGetMethod = get;
                sHeadersClass = cls;
            }
            Object value = get.invoke(headers, name);
            return value == null ? null : String.valueOf(value);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int parseCount(String value) {
        if (value == null) return -1;
        try {
            double d = Double.parseDouble(value.trim());
            return d >= 0 ? (int) Math.round(d) : -1;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static long parseSeconds(String value) {
        if (value == null) return -1;
        try {
            double d = Double.parseDouble(value.trim());
            return d > 0 ? (long) Math.ceil(d) : -1;
        } catch (Throwable ignored) {
            return -1;
        }
    }
}
