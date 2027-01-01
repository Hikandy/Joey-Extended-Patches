package app.mightymorphing.extension.joey;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.Configuration;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.Window;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Dynamic Android 13+ (API 33+) OnBackInvokedCallback bridge for Joey.
 *
 * <p>Keeps zero callbacks registered on ordinary screens so the platform plays native predictive
 * back animations, and registers a callback only while a drawer, profile MaterialSearchView,
 * draft editor (SubmitActivity/ReplyActivity), or HomeActivity preference requires interception.
 * Strictly event-driven with zero timers, threads, or polling.
 */
public final class PredictiveBack {
    private static final int GRAVITY_START = 0x00800003;
    private static final int GRAVITY_END = 0x00800005;

    private static final String HOME_ACTIVITY = "o.o.joey.Activities.HomeActivity";
    private static final String SUBMIT_ACTIVITY = "o.o.joey.Activities.SubmitActivity";
    private static final String REPLY_ACTIVITY = "o.o.joey.Activities.ReplyActivity";

    private static final int FALLBACK_DARK_CANVAS = 0xFF121417;
    private static final int FALLBACK_LIGHT_CANVAS = 0xFFF5F5F5;
    private static final int MEDIA_CANVAS = 0xFF000000;

    static final Set<String> TRANSLUCENT_ACTIVITIES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "o.o.joey.Activities.OpenInApp",
            "o.o.joey.Activities.SentinalActivity",
            "o.o.joey.Activities.ExitActivity",
            "o.o.joey.Activities.AlbumLoadingActivity"
    )));

    static final Set<String> MEDIA_ACTIVITIES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "o.o.joey.Activities.PhotoViewer",
            "o.o.joey.Activities.VActivity",
            "o.o.joey.Activities.IAActivity",
            "o.o.joey.Activities.VgyAlbumActivity",
            "o.o.joey.Activities.RedditGalleryActivity",
            "o.o.joey.Activities.SubGallaryActivity",
            "o.o.joey.Activities.SearchGallaryActivity",
            "o.o.joey.Activities.MultiGallaryActivity",
            "o.o.joey.Activities.YtActivity"
    )));

    interface Bridge {
        boolean isApi33();

        Object register(Activity activity, Runnable onBack);

        void unregister(Activity activity, Object token);

        boolean isAnyDrawerOpen(View drawerLayout);

        void closeDrawers(View drawerLayout);

        void closeSearch(View searchView);

        boolean homeWantsBackIntercept();

        void invokeOnBackPressed(Activity activity);

        boolean isFinishingOrDestroyed(Activity activity);

        void runOnUiThread(Activity activity, Runnable action);

        void setWindowBackgroundColor(Activity activity, int color);

        void clearWindowBackground(Activity activity);

        void setTranslucent(Activity activity, boolean translucent);

        int resolveCanvasColor(Activity activity);
    }

    private static final class State {
        final boolean isHome;
        final boolean alwaysIntercept;
        boolean drawerOpen;
        boolean closingDrawer;
        WeakReference<View> openDrawer;
        boolean searchOpen;
        WeakReference<View> openSearch;
        boolean homeIntercept;
        Object registrationToken;

        State(String className) {
            this.isHome = HOME_ACTIVITY.equals(className);
            this.alwaysIntercept = SUBMIT_ACTIVITY.equals(className)
                    || REPLY_ACTIVITY.equals(className);
        }
    }

    private static final WeakHashMap<Activity, State> STATES = new WeakHashMap<>();
    private static final Bridge DEFAULT_BRIDGE = new AndroidBridge();

    private static volatile Bridge sBridge = DEFAULT_BRIDGE;
    private static volatile boolean sInstalled;
    private static volatile WeakReference<Activity> sHomeActivity;

    private PredictiveBack() {
    }

    static void resetForTest(Bridge bridge) {
        synchronized (STATES) {
            STATES.clear();
        }
        sBridge = bridge != null ? bridge : DEFAULT_BRIDGE;
        sInstalled = false;
        sHomeActivity = null;
    }

    public static void install(Application app) {
        try {
            if (app == null || sInstalled) return;
            sInstalled = true;
            app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
                @Override
                public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
                    PredictiveBack.onActivityCreated(activity);
                }

                @Override
                public void onActivityStarted(Activity activity) {
                }

                @Override
                public void onActivityResumed(Activity activity) {
                    PredictiveBack.onActivityResumed(activity);
                }

                @Override
                public void onActivityPaused(Activity activity) {
                }

                @Override
                public void onActivityStopped(Activity activity) {
                }

                @Override
                public void onActivitySaveInstanceState(Activity activity, Bundle outState) {
                }

                @Override
                public void onActivityDestroyed(Activity activity) {
                    PredictiveBack.onActivityDestroyed(activity);
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private static volatile int sTurboOpenAnimId = -1;
    private static volatile int sTurboHoldAnimId = -1;

    /**
     * Replaces Joey's legacy {@code overridePendingTransition(enter, 0)} / {@code (0, exit)}
     * calls on opaque standard screens so Android's native cross-activity open/close and
     * Predictive Back Shell transitions run cleanly without cuts or post-commit clobbering.
     * When Turbo fast-open is enabled, uses the snappy 180 ms {@code morphe_turbo_open} glide
     * paired with {@code morphe_turbo_hold} so the outgoing feed stays visible underneath.
     */
    public static void applyActivityTransition(Activity activity, int enterAnim, int exitAnim) {
        if (enterAnim != 0 && exitAnim == 0 && activity != null) {
            try {
                if (TurboLoader.isEnabled(activity) && TurboLoader.isFastOpenEnabled(activity)) {
                    int openId = sTurboOpenAnimId;
                    if (openId < 0) {
                        openId = activity.getResources().getIdentifier(
                                "morphe_turbo_open", "anim", activity.getPackageName());
                        sTurboOpenAnimId = openId;
                    }
                    int holdId = sTurboHoldAnimId;
                    if (holdId < 0) {
                        holdId = activity.getResources().getIdentifier(
                                "morphe_turbo_hold", "anim", activity.getPackageName());
                        sTurboHoldAnimId = holdId;
                    }
                    if (openId != 0) {
                        activity.overridePendingTransition(openId, Math.max(0, holdId));
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    static void applyOpaqueWindowBackground(Activity activity) {
        try {
            if (activity == null || sBridge.isFinishingOrDestroyed(activity)) return;
            String name = activity.getClass().getName();
            if (!name.startsWith("o.o.joey.")
                    || HOME_ACTIVITY.equals(name)
                    || TRANSLUCENT_ACTIVITIES.contains(name)) {
                return;
            }
            sBridge.setWindowBackgroundColor(activity, sBridge.resolveCanvasColor(activity));
        } catch (Throwable ignored) {
        }
    }

    public static void onSwipeDragStart(Activity activity) {
        try {
            if (activity == null || sBridge.isFinishingOrDestroyed(activity)) return;
            sBridge.clearWindowBackground(activity);
        } catch (Throwable ignored) {
        }
    }

    public static void onSwipeDragCancel(Activity activity) {
        try {
            if (activity == null || sBridge.isFinishingOrDestroyed(activity)) return;
            sBridge.setTranslucent(activity, false);
            applyOpaqueWindowBackground(activity);
        } catch (Throwable ignored) {
        }
    }

    static void onActivityCreated(Activity activity) {
        try {
            if (activity == null) return;
            applyOpaqueWindowBackground(activity);
            if (!sBridge.isApi33()) return;
            String name = activity.getClass().getName();
            if (HOME_ACTIVITY.equals(name)) {
                sHomeActivity = new WeakReference<>(activity);
                State s = getOrCreate(activity);
                s.homeIntercept = sBridge.homeWantsBackIntercept();
                sync(activity, s);
            } else if (SUBMIT_ACTIVITY.equals(name) || REPLY_ACTIVITY.equals(name)) {
                State s = getOrCreate(activity);
                sync(activity, s);
            }
        } catch (Throwable ignored) {
        }
    }

    static void onActivityResumed(Activity activity) {
        try {
            if (activity == null || !sBridge.isApi33()) return;
            if (HOME_ACTIVITY.equals(activity.getClass().getName())) {
                sHomeActivity = new WeakReference<>(activity);
                State s = getOrCreate(activity);
                s.homeIntercept = sBridge.homeWantsBackIntercept();
                sync(activity, s);
            }
        } catch (Throwable ignored) {
        }
    }

    static void onActivityDestroyed(Activity activity) {
        try {
            if (activity == null) return;
            State s;
            synchronized (STATES) {
                s = STATES.remove(activity);
            }
            WeakReference<Activity> homeRef = sHomeActivity;
            if (homeRef != null && homeRef.get() == activity) {
                sHomeActivity = null;
            }
            if (s != null && s.registrationToken != null) {
                Object token = s.registrationToken;
                s.registrationToken = null;
                sBridge.unregister(activity, token);
            }
        } catch (Throwable ignored) {
        }
    }

    public static void onDrawerOpened(View drawerLayout, View drawerView) {
        try {
            if (drawerLayout == null || !sBridge.isApi33()) return;
            Activity activity = unwrapActivity(drawerLayout.getContext());
            if (activity == null) return;
            State s = getOrCreate(activity);
            s.closingDrawer = false;
            s.drawerOpen = true;
            s.openDrawer = new WeakReference<>(drawerLayout);
            sync(activity, s);
        } catch (Throwable ignored) {
        }
    }

    public static void onDrawerSlide(View drawerLayout, View drawerView, float slideOffset) {
        try {
            if (drawerLayout == null || !sBridge.isApi33()) return;
            Activity activity = unwrapActivity(drawerLayout.getContext());
            if (activity == null) return;
            State existing;
            synchronized (STATES) {
                existing = STATES.get(activity);
            }
            if (slideOffset <= 0f) {
                if (existing == null) return;
                existing.closingDrawer = false;
                if (existing.drawerOpen && !sBridge.isAnyDrawerOpen(drawerLayout)) {
                    existing.drawerOpen = false;
                    existing.openDrawer = null;
                    sync(activity, existing);
                }
                return;
            }
            if (existing != null && (existing.closingDrawer || existing.drawerOpen)) {
                return;
            }
            State s = existing != null ? existing : getOrCreate(activity);
            if (!s.closingDrawer && !s.drawerOpen) {
                s.drawerOpen = true;
                s.openDrawer = new WeakReference<>(drawerLayout);
                sync(activity, s);
            }
        } catch (Throwable ignored) {
        }
    }

    public static void onDrawerClosed(View drawerLayout, View drawerView) {
        try {
            if (drawerLayout == null || !sBridge.isApi33()) return;
            Activity activity = unwrapActivity(drawerLayout.getContext());
            if (activity == null) return;
            State existing;
            synchronized (STATES) {
                existing = STATES.get(activity);
            }
            if (existing == null) return;
            existing.closingDrawer = false;
            if (existing.drawerOpen && !sBridge.isAnyDrawerOpen(drawerLayout)) {
                existing.drawerOpen = false;
                existing.openDrawer = null;
                sync(activity, existing);
            }
        } catch (Throwable ignored) {
        }
    }

    public static void onSearchOpened(View searchView) {
        try {
            if (searchView == null || !sBridge.isApi33()) return;
            Activity activity = unwrapActivity(searchView.getContext());
            if (activity == null) return;
            State s = getOrCreate(activity);
            s.searchOpen = true;
            s.openSearch = new WeakReference<>(searchView);
            sync(activity, s);
        } catch (Throwable ignored) {
        }
    }

    public static void onSearchClosed(View searchView) {
        try {
            if (searchView == null || !sBridge.isApi33()) return;
            Activity activity = unwrapActivity(searchView.getContext());
            if (activity == null) return;
            State existing;
            synchronized (STATES) {
                existing = STATES.get(activity);
            }
            if (existing == null || !existing.searchOpen) return;
            existing.searchOpen = false;
            existing.openSearch = null;
            sync(activity, existing);
        } catch (Throwable ignored) {
        }
    }

    public static void onPrefsChanged() {
        try {
            if (!sBridge.isApi33()) return;
            WeakReference<Activity> homeRef = sHomeActivity;
            if (homeRef == null) return;
            Activity home = homeRef.get();
            if (home == null || sBridge.isFinishingOrDestroyed(home)) return;
            sBridge.runOnUiThread(home, () -> {
                try {
                    if (sBridge.isFinishingOrDestroyed(home)) return;
                    State s = getOrCreate(home);
                    s.homeIntercept = sBridge.homeWantsBackIntercept();
                    sync(home, s);
                } catch (Throwable ignored) {
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private static void handleBack(Activity activity, State s) {
        try {
            if (sBridge.isFinishingOrDestroyed(activity)) {
                if (s.registrationToken != null) {
                    Object token = s.registrationToken;
                    s.registrationToken = null;
                    sBridge.unregister(activity, token);
                }
                return;
            }
            if (s.searchOpen) {
                View sv = s.openSearch != null ? s.openSearch.get() : null;
                s.searchOpen = false;
                s.openSearch = null;
                sync(activity, s);
                if (sv != null) {
                    sBridge.closeSearch(sv);
                } else {
                    sBridge.invokeOnBackPressed(activity);
                }
                return;
            }
            if (s.drawerOpen) {
                View drawer = s.openDrawer != null ? s.openDrawer.get() : null;
                s.closingDrawer = true;
                s.drawerOpen = false;
                s.openDrawer = null;
                if (s.isHome) {
                    s.homeIntercept = sBridge.homeWantsBackIntercept();
                }
                sync(activity, s);
                if (drawer != null) {
                    sBridge.closeDrawers(drawer);
                } else {
                    sBridge.invokeOnBackPressed(activity);
                }
                return;
            }
            if (s.alwaysIntercept) {
                sBridge.invokeOnBackPressed(activity);
                return;
            }
            if (s.isHome) {
                s.homeIntercept = sBridge.homeWantsBackIntercept();
                if (!s.homeIntercept) {
                    sync(activity, s);
                }
                sBridge.invokeOnBackPressed(activity);
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean shouldIntercept(State s) {
        return s.alwaysIntercept || s.drawerOpen || s.searchOpen || (s.isHome && s.homeIntercept);
    }

    private static void sync(Activity activity, State s) {
        boolean want = shouldIntercept(s);
        if (want) {
            if (s.registrationToken == null && !sBridge.isFinishingOrDestroyed(activity)) {
                final WeakReference<Activity> actRef = new WeakReference<>(activity);
                s.registrationToken = sBridge.register(activity, () -> {
                    Activity a = actRef.get();
                    if (a != null) handleBack(a, s);
                });
            }
        } else if (s.registrationToken != null) {
            Object token = s.registrationToken;
            s.registrationToken = null;
            sBridge.unregister(activity, token);
        }
    }

    private static State getOrCreate(Activity activity) {
        synchronized (STATES) {
            State existing = STATES.get(activity);
            if (existing != null) return existing;
            State created = new State(activity.getClass().getName());
            STATES.put(activity, created);
            return created;
        }
    }

    private static Activity unwrapActivity(Context context) {
        Context cur = context;
        for (int i = 0; i < 8 && cur != null; i++) {
            if (cur instanceof Activity) return (Activity) cur;
            if (cur instanceof ContextWrapper) {
                Context next = ((ContextWrapper) cur).getBaseContext();
                if (next == cur) return null;
                cur = next;
            } else {
                return null;
            }
        }
        return null;
    }

    private static final class AndroidBridge implements Bridge {
        private static volatile Class<?> sDrawerClass;
        private static volatile Method sDrawerIsOpen;
        private static volatile Method sDrawerClose;

        private static volatile Class<?> sSearchClass;
        private static volatile Method sSearchClose;

        private static volatile Field sExitConfirmField;
        private static volatile boolean sExitConfirmResolved;

        private static volatile Method sPrefGet;
        private static volatile Method sOpenDrawerWithBack;
        private static volatile boolean sPrefResolved;

        private static volatile Method sThemeMgrGet;
        private static volatile Method sThemeCurrent;
        private static volatile Method sThemeCanvas;
        private static volatile boolean sThemeResolved;

        @Override
        public boolean isApi33() {
            return Build.VERSION.SDK_INT >= 33;
        }

        @Override
        public Object register(Activity activity, Runnable onBack) {
            try {
                OnBackInvokedCallback callback = onBack::run;
                activity.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                        OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback);
                return callback;
            } catch (Throwable ignored) {
                return null;
            }
        }

        @Override
        public void unregister(Activity activity, Object token) {
            try {
                if (token instanceof OnBackInvokedCallback) {
                    activity.getOnBackInvokedDispatcher()
                            .unregisterOnBackInvokedCallback((OnBackInvokedCallback) token);
                }
            } catch (Throwable ignored) {
            }
        }

        @Override
        public boolean isAnyDrawerOpen(View drawerLayout) {
            try {
                Method isOpen = resolveDrawerIsOpen(drawerLayout);
                if (isOpen == null) return false;
                return Boolean.TRUE.equals(isOpen.invoke(drawerLayout, GRAVITY_START))
                        || Boolean.TRUE.equals(isOpen.invoke(drawerLayout, GRAVITY_END));
            } catch (Throwable ignored) {
                return false;
            }
        }

        @Override
        public void closeDrawers(View drawerLayout) {
            try {
                Method close = resolveDrawerClose(drawerLayout);
                if (close != null) close.invoke(drawerLayout);
            } catch (Throwable ignored) {
            }
        }

        @Override
        public void closeSearch(View searchView) {
            try {
                Method close = resolveSearchClose(searchView);
                if (close != null) close.invoke(searchView);
            } catch (Throwable ignored) {
            }
        }

        @Override
        public boolean homeWantsBackIntercept() {
            boolean exitConfirm = false;
            boolean openDrawerWithBack = false;
            try {
                Field f = resolveExitConfirmField();
                if (f != null) exitConfirm = f.getBoolean(null);
            } catch (Throwable ignored) {
            }
            if (exitConfirm) return true;
            try {
                Method get = resolvePrefGet();
                Method open = sOpenDrawerWithBack;
                if (get != null && open != null) {
                    Object mgr = get.invoke(null);
                    if (mgr != null) {
                        openDrawerWithBack = Boolean.TRUE.equals(open.invoke(mgr));
                    }
                }
            } catch (Throwable ignored) {
            }
            return openDrawerWithBack;
        }

        @Override
        public void invokeOnBackPressed(Activity activity) {
            activity.onBackPressed();
        }

        @Override
        public boolean isFinishingOrDestroyed(Activity activity) {
            return activity == null || activity.isFinishing() || activity.isDestroyed();
        }

        @Override
        public void runOnUiThread(Activity activity, Runnable action) {
            activity.runOnUiThread(action);
        }

        @Override
        public void setWindowBackgroundColor(Activity activity, int color) {
            try {
                if (activity == null) return;
                Window window = activity.getWindow();
                if (window != null) {
                    window.setBackgroundDrawable(new ColorDrawable(color));
                }
            } catch (Throwable ignored) {
            }
        }

        @Override
        public void clearWindowBackground(Activity activity) {
            try {
                if (activity == null) return;
                Window window = activity.getWindow();
                if (window != null) {
                    window.setBackgroundDrawable(new ColorDrawable(0));
                    View decor = window.getDecorView();
                    if (decor != null) decor.setBackground(null);
                }
            } catch (Throwable ignored) {
            }
        }

        @Override
        public void setTranslucent(Activity activity, boolean translucent) {
            try {
                if (Build.VERSION.SDK_INT >= 30 && activity != null && !isFinishingOrDestroyed(activity)) {
                    activity.setTranslucent(translucent);
                }
            } catch (Throwable ignored) {
            }
        }

        @Override
        public int resolveCanvasColor(Activity activity) {
            try {
                if (MEDIA_ACTIVITIES.contains(activity.getClass().getName())) {
                    return MEDIA_CANVAS;
                }
                if (ModernUi.isModernUiEnabled(activity)) {
                    return ModernUi.getPalette(activity).canvas;
                }
                Method get = resolveThemeMgrGet();
                Method current = sThemeCurrent;
                Method canvas = sThemeCanvas;
                if (get != null && current != null && canvas != null) {
                    Object mgr = get.invoke(null);
                    Object theme = mgr != null ? current.invoke(mgr) : null;
                    Object val = theme != null ? canvas.invoke(theme) : null;
                    if (val instanceof Integer) {
                        return (Integer) val;
                    }
                }
            } catch (Throwable ignored) {
            }
            try {
                int night = activity.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
                return night == Configuration.UI_MODE_NIGHT_YES ? FALLBACK_DARK_CANVAS : FALLBACK_LIGHT_CANVAS;
            } catch (Throwable ignored) {
                return FALLBACK_DARK_CANVAS;
            }
        }

        private static Method resolveThemeMgrGet() {
            if (sThemeResolved) return sThemeMgrGet;
            synchronized (AndroidBridge.class) {
                if (sThemeResolved) return sThemeMgrGet;
                try {
                    Class<?> mgrCls = Class.forName("ec.e");
                    Class<?> themeCls = Class.forName("ec.j");
                    Method get = mgrCls.getDeclaredMethod("q");
                    Method current = mgrCls.getDeclaredMethod("m");
                    Method canvas = themeCls.getDeclaredMethod("b");
                    get.setAccessible(true);
                    current.setAccessible(true);
                    canvas.setAccessible(true);
                    sThemeMgrGet = get;
                    sThemeCurrent = current;
                    sThemeCanvas = canvas;
                } catch (Throwable ignored) {
                }
                sThemeResolved = true;
                return sThemeMgrGet;
            }
        }

        private static Method resolveDrawerIsOpen(View drawerLayout) {
            Class<?> type = drawerLayout.getClass();
            if (sDrawerClass == type && sDrawerIsOpen != null) return sDrawerIsOpen;
            try {
                Method m = findMethod(type, "C", int.class);
                if (m != null) {
                    m.setAccessible(true);
                    sDrawerIsOpen = m;
                    sDrawerClass = type;
                }
                return m;
            } catch (Throwable ignored) {
                return null;
            }
        }

        private static Method resolveDrawerClose(View drawerLayout) {
            Class<?> type = drawerLayout.getClass();
            if (sDrawerClass == type && sDrawerClose != null) return sDrawerClose;
            try {
                Method m = findMethod(type, "h");
                if (m != null) {
                    m.setAccessible(true);
                    sDrawerClose = m;
                    sDrawerClass = type;
                }
                return m;
            } catch (Throwable ignored) {
                return null;
            }
        }

        private static Method resolveSearchClose(View searchView) {
            Class<?> type = searchView.getClass();
            if (sSearchClass == type && sSearchClose != null) return sSearchClose;
            try {
                Method m = findMethod(type, "m");
                if (m != null) {
                    m.setAccessible(true);
                    sSearchClose = m;
                    sSearchClass = type;
                }
                return m;
            } catch (Throwable ignored) {
                return null;
            }
        }

        private static Field resolveExitConfirmField() {
            if (sExitConfirmResolved) return sExitConfirmField;
            synchronized (AndroidBridge.class) {
                if (sExitConfirmResolved) return sExitConfirmField;
                try {
                    Class<?> cls = Class.forName("za.a");
                    Field f = cls.getDeclaredField("I");
                    f.setAccessible(true);
                    sExitConfirmField = f;
                } catch (Throwable ignored) {
                }
                sExitConfirmResolved = true;
                return sExitConfirmField;
            }
        }

        private static Method resolvePrefGet() {
            if (sPrefResolved) return sPrefGet;
            synchronized (AndroidBridge.class) {
                if (sPrefResolved) return sPrefGet;
                try {
                    Class<?> cls = Class.forName("mb.f");
                    Method get = cls.getDeclaredMethod("e");
                    Method open = cls.getDeclaredMethod("n");
                    get.setAccessible(true);
                    open.setAccessible(true);
                    sPrefGet = get;
                    sOpenDrawerWithBack = open;
                } catch (Throwable ignored) {
                }
                sPrefResolved = true;
                return sPrefGet;
            }
        }

        private static Method findMethod(Class<?> type, String name, Class<?>... params) {
            for (Class<?> cur = type; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
                try {
                    return cur.getDeclaredMethod(name, params);
                } catch (NoSuchMethodException ignored) {
                }
            }
            return null;
        }
    }
}
