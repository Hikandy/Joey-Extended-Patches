package app.mightymorphing.extension.joey;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.graphics.Rect;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.WeakHashMap;

/**
 * Apollo-style Tap-to-Top & Tap-Again-to-Return for Joey feeds, comments, profiles, search,
 * and inbox screens. Triggered by tapping empty/title area of the Toolbar or Joey's "Go to top"
 * FAB. Zero background work or timers.
 */
@SuppressWarnings("unused")
public final class TapToTopReturn {
    private static final String PREFS = "mighty_morphing";
    static final String KEY_ENABLED = "tap_to_top_return_enabled";

    private static final int TAG_TOOLBAR_ATTACHED = 0x4d4f0101;
    private static final int TAG_RV_LISTENER_ATTACHED = 0x4d4f0102;
    private static final int SMOOTH_SCROLL_MAX_POS = 12;

    private static volatile Boolean sEnabled;

    private static final WeakHashMap<View, AnchorState> ANCHORS = new WeakHashMap<>();

    private static volatile boolean sBaseToolbarFieldDone;
    private static volatile Field sBaseToolbarField;
    private static volatile boolean sFabMenuFieldDone;
    private static volatile Field sFabMenuField;
    private static volatile Method sFabMenuCloseMethod;

    private TapToTopReturn() {
    }

    enum Action {
        NONE,
        SCROLL_TO_TOP,
        RESTORE_SAVED
    }

    /**
     * Pure Java state machine for two-way scroll-to-top / restore anchoring.
     * Package-private for direct JVM unit testing.
     */
    static final class AnchorState {
        boolean hasAnchor;
        int savedPosition;
        int savedOffset;
        long ignoreScrollUntilMs;

        Action onTrigger(int currentFirstPos, int currentFirstTop, boolean canScrollUp) {
            boolean isAtTop = (currentFirstPos <= 0 && currentFirstTop >= -4 && !canScrollUp);
            if (!isAtTop) {
                savedPosition = Math.max(0, currentFirstPos);
                savedOffset = currentFirstTop;
                hasAnchor = true;
                return Action.SCROLL_TO_TOP;
            }
            if (hasAnchor) {
                return Action.RESTORE_SAVED;
            }
            return Action.NONE;
        }

        void consumeAnchor() {
            hasAnchor = false;
        }

        void onManualScroll(int currentFirstPos, int dy) {
            if (dy != 0 && currentFirstPos > 0) {
                hasAnchor = false;
            }
        }

        static int clampRestorePosition(int savedPos, int itemCount) {
            if (itemCount <= 0) return -1;
            return Math.max(0, Math.min(savedPos, itemCount - 1));
        }
    }

    // ---- Settings ----

    public static boolean isEnabled(Context context) {
        Boolean cached = sEnabled;
        if (cached != null) return cached;
        if (context == null) return true;
        try {
            Context app = context.getApplicationContext();
            if (app == null) app = context;
            SharedPreferences sp = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            boolean val = sp.getBoolean(KEY_ENABLED, true);
            sEnabled = val;
            return val;
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static void setEnabled(Context context, boolean enabled) {
        sEnabled = enabled;
        if (context == null) return;
        try {
            Context app = context.getApplicationContext();
            if (app == null) app = context;
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(KEY_ENABLED, enabled)
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    // ---- Bytecode hooks ----

    public static void attachToolbar(Activity activity) {
        if (activity == null || activity.isFinishing()) return;
        try {
            if (isExcludedActivity(activity)) return;
            View toolbar = findToolbar(activity);
            if (toolbar == null) return;
            if (Boolean.TRUE.equals(toolbar.getTag(TAG_TOOLBAR_ATTACHED))) return;
            toolbar.setTag(TAG_TOOLBAR_ATTACHED, Boolean.TRUE);
            toolbar.setOnClickListener(v -> {
                if (isEnabled(activity)) {
                    handleTap(activity, v);
                }
            });
        } catch (Throwable ignored) {
        }
    }

    public static boolean onJumpToTopFabClick(Object fabHelper, View fabView) {
        if (fabView == null) return false;
        try {
            Context ctx = fabView.getContext();
            if (!isEnabled(ctx)) return false;
            Activity activity = unwrapActivity(ctx);
            if (activity == null || activity.isFinishing()) return false;
            closeFabMenu(fabHelper);
            return handleTap(activity, fabView);
        } catch (Throwable ignored) {
            return false;
        }
    }

    // ---- Core scroll handling ----

    private static boolean handleTap(Activity activity, View triggerView) {
        View rv = findActiveRecyclerView(activity);
        if (rv == null) return false;

        int itemCount = getAdapterItemCount(rv);
        if (itemCount <= 0) return false;

        AnchorState state = getOrCreateState(rv);
        ensureScrollListener(rv, state);

        int[] posAndTop = readFirstVisiblePosAndTop(rv);
        int firstPos = posAndTop[0];
        int firstTop = posAndTop[1];
        boolean canScrollUp = rv.canScrollVertically(-1);

        Action action = state.onTrigger(firstPos, firstTop, canScrollUp);
        if (action == Action.SCROLL_TO_TOP) {
            state.ignoreScrollUntilMs = android.os.SystemClock.uptimeMillis() + 900L;
            expandAppBars(activity);
            stopScroll(rv);
            if (firstPos >= 0 && firstPos <= SMOOTH_SCROLL_MAX_POS) {
                smoothScrollToTop(rv);
            } else {
                scrollToPositionWithOffset(rv, 0, 0);
            }
            if (triggerView != null) {
                triggerView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            }
            return true;
        } else if (action == Action.RESTORE_SAVED) {
            int savedPos = AnchorState.clampRestorePosition(state.savedPosition, itemCount);
            int savedOffset = state.savedOffset;
            state.consumeAnchor();
            if (savedPos < 0) return false;
            state.ignoreScrollUntilMs = android.os.SystemClock.uptimeMillis() + 300L;
            stopScroll(rv);
            scrollToPositionWithOffset(rv, savedPos, savedOffset);
            if (triggerView != null) {
                triggerView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            }
            return true;
        }
        return true;
    }

    private static AnchorState getOrCreateState(View rv) {
        synchronized (ANCHORS) {
            AnchorState existing = ANCHORS.get(rv);
            if (existing != null) return existing;
            AnchorState created = new AnchorState();
            ANCHORS.put(rv, created);
            return created;
        }
    }

    private static void ensureScrollListener(View rv, AnchorState state) {
        if (Boolean.TRUE.equals(rv.getTag(TAG_RV_LISTENER_ATTACHED))) return;
        rv.setTag(TAG_RV_LISTENER_ATTACHED, Boolean.TRUE);
        try {
            rv.getViewTreeObserver().addOnScrollChangedListener(() -> {
                if (!state.hasAnchor || !rv.isShown()) return;
                if (android.os.SystemClock.uptimeMillis() < state.ignoreScrollUntilMs) return;
                int scrollState = getScrollState(rv);
                if (scrollState != 1 && scrollState != 2) return;
                int[] posAndTop = readFirstVisiblePosAndTop(rv);
                if (posAndTop[0] > 0) {
                    state.onManualScroll(posAndTop[0], 1);
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private static int getScrollState(View rv) {
        try {
            Method m = rv.getClass().getMethod("getScrollState");
            Object res = m.invoke(rv);
            return res instanceof Integer ? (Integer) res : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    // ---- View lookup helpers ----

    private static boolean isExcludedActivity(Activity activity) {
        String name = activity.getClass().getSimpleName();
        if (name.contains("Settings") || name.contains("License") || name.contains("FontChooser")) {
            return true;
        }
        switch (name) {
            case "PhotoViewer":
            case "VActivity":
            case "YtActivity":
            case "InternalBrowserActivity":
            case "ReplyActivity":
            case "SubmitActivity":
            case "LoginActivity":
            case "ExitActivity":
            case "OpenInApp":
            case "SentinalActivity":
            case "AlbumLoadingActivity":
            case "IAActivity":
            case "VgyAlbumActivity":
            case "RedditGalleryActivity":
            case "SupportDevelopement":
            case "EditSubs":
            case "EditMultiActivity":
                return true;
            default:
                break;
        }
        for (Class<?> c = activity.getClass(); c != null; c = c.getSuperclass()) {
            if (c.getName().endsWith(".BaseAlbumActivity")) return true;
        }
        return false;
    }

    private static View findToolbar(Activity activity) {
        try {
            if (!sBaseToolbarFieldDone) {
                sBaseToolbarFieldDone = true;
                try {
                    Class<?> base = Class.forName("o.o.joey.Activities.BaseActivity");
                    Field f = base.getDeclaredField("M");
                    f.setAccessible(true);
                    sBaseToolbarField = f;
                } catch (Throwable ignored) {
                }
            }
            Field f = sBaseToolbarField;
            if (f != null && f.getDeclaringClass().isInstance(activity)) {
                Object val = f.get(activity);
                if (val instanceof View) return (View) val;
            }
        } catch (Throwable ignored) {
        }
        try {
            int id = activity.getResources().getIdentifier("toolbar", "id", activity.getPackageName());
            if (id != 0) return activity.findViewById(id);
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void closeFabMenu(Object fabHelper) {
        if (fabHelper == null) return;
        try {
            if (!sFabMenuFieldDone) {
                sFabMenuFieldDone = true;
                try {
                    Class<?> fabCls = Class.forName("fa.b");
                    Field f = fabCls.getDeclaredField("e");
                    f.setAccessible(true);
                    sFabMenuField = f;
                } catch (Throwable ignored) {
                }
            }
            Field f = sFabMenuField;
            if (f == null) return;
            Object menu = f.get(fabHelper);
            if (menu == null) return;
            Method close = sFabMenuCloseMethod;
            if (close == null || !close.getDeclaringClass().isInstance(menu)) {
                close = menu.getClass().getMethod("j", boolean.class);
                sFabMenuCloseMethod = close;
            }
            close.invoke(menu, Boolean.FALSE);
        } catch (Throwable ignored) {
        }
    }

    private static View findActiveRecyclerView(Activity activity) {
        View content = activity.findViewById(android.R.id.content);
        if (content == null) return null;
        float density = activity.getResources().getDisplayMetrics().density;
        int minHeight = Math.round(100f * density);
        View[] best = new View[1];
        int[] bestArea = new int[1];
        Rect rect = new Rect();
        collectBestRecyclerView(content, rect, minHeight, best, bestArea);
        return best[0];
    }

    private static void collectBestRecyclerView(View v, Rect rect, int minHeight, View[] best, int[] bestArea) {
        if (v == null || !v.isShown() || v.getVisibility() != View.VISIBLE) return;
        if (isRecyclerView(v)) {
            if (canLayoutManagerScrollVertically(v) && getAdapterItemCount(v) > 0) {
                if (v.getGlobalVisibleRect(rect) && rect.height() >= minHeight) {
                    int area = rect.width() * rect.height();
                    if (area > bestArea[0]) {
                        bestArea[0] = area;
                        best[0] = v;
                    }
                }
            }
            return;
        }
        if (!(v instanceof ViewGroup)) return;
        ViewGroup vg = (ViewGroup) v;
        boolean isDrawer = isDrawerLayout(vg);
        for (int i = 0; i < vg.getChildCount(); i++) {
            View child = vg.getChildAt(i);
            if (isDrawer && isDrawerPanel(child)) continue;
            collectBestRecyclerView(child, rect, minHeight, best, bestArea);
        }
    }

    private static boolean isRecyclerView(View v) {
        for (Class<?> c = v.getClass(); c != null; c = c.getSuperclass()) {
            if (c.getName().endsWith("RecyclerView")) return true;
        }
        return false;
    }

    private static boolean isDrawerLayout(View v) {
        for (Class<?> c = v.getClass(); c != null; c = c.getSuperclass()) {
            if (c.getName().endsWith("DrawerLayout")) return true;
        }
        return false;
    }

    private static boolean isDrawerPanel(View child) {
        if (child == null) return false;
        ViewGroup.LayoutParams lp = child.getLayoutParams();
        if (lp == null) return false;
        try {
            Field g = lp.getClass().getField("gravity");
            int grav = g.getInt(lp) & Gravity.HORIZONTAL_GRAVITY_MASK;
            return grav == Gravity.START || grav == Gravity.END
                    || grav == Gravity.LEFT || grav == Gravity.RIGHT;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Object getLayoutManager(View rv) {
        try {
            return rv.getClass().getMethod("getLayoutManager").invoke(rv);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean canLayoutManagerScrollVertically(View rv) {
        Object lm = getLayoutManager(rv);
        if (lm == null) return false;
        try {
            Object res = lm.getClass().getMethod("canScrollVertically").invoke(lm);
            return Boolean.TRUE.equals(res);
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static int getAdapterItemCount(View rv) {
        try {
            Object adapter = rv.getClass().getMethod("getAdapter").invoke(rv);
            if (adapter == null) return 0;
            Object count = adapter.getClass().getMethod("getItemCount").invoke(adapter);
            return count instanceof Integer ? (Integer) count : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static int[] readFirstVisiblePosAndTop(View rv) {
        Object lm = getLayoutManager(rv);
        if (lm == null) return new int[]{0, 0};
        try {
            int firstPos = -1;
            try {
                Method m = lm.getClass().getMethod("findFirstVisibleItemPosition");
                Object res = m.invoke(lm);
                if (res instanceof Integer) firstPos = (Integer) res;
            } catch (NoSuchMethodException ignored) {
                Method m = lm.getClass().getMethod("findFirstVisibleItemPositions", int[].class);
                Object res = m.invoke(lm, (Object) null);
                if (res instanceof int[]) {
                    int[] positions = (int[]) res;
                    int min = Integer.MAX_VALUE;
                    for (int p : positions) {
                        if (p >= 0 && p < min) min = p;
                    }
                    if (min != Integer.MAX_VALUE) firstPos = min;
                }
            }
            if (firstPos < 0) return new int[]{0, 0};
            View firstView = null;
            try {
                Method findView = lm.getClass().getMethod("findViewByPosition", int.class);
                Object res = findView.invoke(lm, firstPos);
                if (res instanceof View) firstView = (View) res;
            } catch (Throwable ignored) {
            }
            int top = 0;
            if (firstView != null) {
                top = firstView.getTop() - rv.getPaddingTop();
            }
            return new int[]{firstPos, top};
        } catch (Throwable ignored) {
            return new int[]{0, 0};
        }
    }

    private static void stopScroll(View rv) {
        try {
            rv.getClass().getMethod("stopScroll").invoke(rv);
        } catch (Throwable ignored) {
        }
    }

    private static void smoothScrollToTop(View rv) {
        try {
            rv.getClass().getMethod("smoothScrollToPosition", int.class).invoke(rv, 0);
        } catch (Throwable ignored) {
            scrollToPositionWithOffset(rv, 0, 0);
        }
    }

    private static void scrollToPositionWithOffset(View rv, int position, int offset) {
        Object lm = getLayoutManager(rv);
        if (lm != null) {
            try {
                lm.getClass().getMethod("scrollToPositionWithOffset", int.class, int.class)
                        .invoke(lm, position, offset);
                return;
            } catch (Throwable ignored) {
            }
        }
        try {
            rv.getClass().getMethod("scrollToPosition", int.class).invoke(rv, position);
        } catch (Throwable ignored) {
        }
    }

    private static void expandAppBars(Activity activity) {
        try {
            View content = activity.findViewById(android.R.id.content);
            if (content instanceof ViewGroup) {
                expandAppBarsRec((ViewGroup) content);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void expandAppBarsRec(ViewGroup group) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child == null || !child.isShown()) continue;
            if (child.getClass().getName().endsWith("AppBarLayout")) {
                try {
                    child.getClass().getMethod("setExpanded", boolean.class, boolean.class)
                            .invoke(child, Boolean.TRUE, Boolean.TRUE);
                } catch (Throwable ignored) {
                }
            } else if (child instanceof ViewGroup) {
                expandAppBarsRec((ViewGroup) child);
            }
        }
    }

    private static Activity unwrapActivity(Context ctx) {
        while (ctx instanceof ContextWrapper) {
            if (ctx instanceof Activity) return (Activity) ctx;
            ctx = ((ContextWrapper) ctx).getBaseContext();
        }
        return null;
    }
}
