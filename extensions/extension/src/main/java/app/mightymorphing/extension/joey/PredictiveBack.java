package app.mightymorphing.extension.joey;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.ContextWrapper;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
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
            if (app == null || !sBridge.isApi33() || sInstalled) return;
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

    static void onActivityCreated(Activity activity) {
        try {
            if (activity == null || !sBridge.isApi33()) return;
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
                s.registrationToken = sBridge.register(activity, () -> handleBack(activity, s));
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
