package app.mightymorphing.extension.joey;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Build;
import android.os.PowerManager;
import android.view.View;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Runtime helpers for battery efficiency:
 * - Enforces WorkManager battery-not-low constraints and skips Track polling with 0 tracked posts.
 * - Immediately pauses/releases active feed ExoPlayer instances on HomeActivity pause/stop or screen-off.
 * - Unbinds FileDownloader's background `:filedownloader` process once all downloads finish.
 */
@SuppressWarnings("unused")
public final class BatteryCleanup {
    private static final Object LOCK = new Object();
    private static final Object HOME_LOCK = new Object();
    private static final WeakHashMap<Activity, Boolean> PAUSED_HOMES = new WeakHashMap<>();

    private static volatile Field constraintsBatteryNotLowField;
    private static volatile Class<?> sExoFieldsClass;
    private static volatile Field sExoViewI;
    private static volatile Field sExoViewN;
    private static volatile Field sExoPlayerJ;

    private static volatile boolean sClientFieldsResolved;
    private static volatile Field sR1ClientField;
    private static volatile Field sYtClientField;
    private static volatile Field sJrawSingletonField;
    private static volatile Field sJrawAdapterField;
    private static volatile Field sJrawClientField;

    private static volatile Class<?> sOkHttpClientClass;
    private static volatile Method sOkHttpPoolMethod;
    private static volatile Class<?> sOkHttpPoolClass;
    private static volatile Method sPoolEvictAllMethod;

    private static volatile boolean sMailPrefsResolved;
    private static volatile Class<?> sMailPrefsClass;
    private static volatile Method sMailPrefsGetInstance;
    private static volatile Method sMailPrefsGetInterval;
    private static volatile Field sSessionSingletonField;
    private static volatile Method sSessionIsLoggedIn;

    private BatteryCleanup() {
    }

    /** Sets requiresBatteryNotLow = true on androidx.work.Constraints$Builder (g1.b$a). */
    public static void requireBatteryNotLow(Object constraintsBuilder) {
        if (constraintsBuilder == null) return;
        try {
            Field f = constraintsBatteryNotLowField;
            if (f == null) {
                f = constraintsBuilder.getClass().getDeclaredField("d");
                f.setAccessible(true);
                constraintsBatteryNotLowField = f;
            }
            f.setBoolean(constraintsBuilder, true);
        } catch (Throwable ignored) {
        }
    }

    /** Returns true when Joey has at least one tracked post in AlertGuy (k9.a). */
    public static boolean hasTrackedPosts() {
        try {
            Class<?> alertGuyCls = Class.forName("k9.a");
            Object instance = invokeZeroArg(alertGuyCls, null, "e");
            if (instance == null) return false;
            Object tracked = invokeZeroArg(alertGuyCls, instance, "c");
            return tracked instanceof Collection && !((Collection<?>) tracked).isEmpty();
        } catch (Throwable ignored) {
            // Fail open if class lookup unexpectedly fails so tracked posts are not silently dropped.
            return true;
        }
    }

    /** Cancels TrackSchedulerWorker immediately once the last tracked post is removed. */
    public static void cancelTrackWorkerIfEmpty() {
        if (hasTrackedPosts()) return;
        try {
            Class<?> schedulerCls = Class.forName("db.c");
            Object scheduler = invokeZeroArg(schedulerCls, null, "b");
            if (scheduler != null) {
                invokeZeroArg(schedulerCls, scheduler, "a");
            }
        } catch (Throwable ignored) {
        }
    }

    /** Called at the start of BaseActivity.onPause(). */
    public static void onHomePaused(Activity activity) {
        if (!isHomeActivity(activity)) return;
        synchronized (HOME_LOCK) {
            PAUSED_HOMES.put(activity, Boolean.TRUE);
        }
        pauseFeedVideos(activity);
    }

    /** Returns true when Joey has mail notification checking enabled (fails open on reflection error). */
    public static boolean isMailCheckEnabled() {
        try {
            ensureMailPrefsHandles();
            if (sMailPrefsGetInstance == null || sMailPrefsGetInterval == null) {
                return true;
            }
            Object prefs = sMailPrefsGetInstance.invoke(null);
            if (prefs == null) return true;
            Object intervalObj = sMailPrefsGetInterval.invoke(prefs);
            if (!(intervalObj instanceof Integer)) return true;
            if ((Integer) intervalObj < 0) return false;

            // If Session (e9.c) is already constructed and logged out, mail polling cannot run.
            // Never call e9.c.q() here so boot receivers do not lazily create JRAW/OkHttp.
            if (sSessionSingletonField != null && sSessionIsLoggedIn != null) {
                Object session = sSessionSingletonField.get(null);
                if (session != null) {
                    Object loggedIn = sSessionIsLoggedIn.invoke(session);
                    if (loggedIn instanceof Boolean && !((Boolean) loggedIn)) {
                        return false;
                    }
                }
            }
            return true;
        } catch (Throwable ignored) {
            // Fail open so mail notifications are never silently dropped.
            return true;
        }
    }

    /** Pure decision helper: schedule boot/resume WorkManager jobs if mail or tracked posts are active. */
    static boolean shouldScheduleBootWork(boolean mailEnabled, boolean hasTrackedPosts) {
        return mailEnabled || hasTrackedPosts;
    }

    /** Guards BootBroadCastReceiver.c() from spinning up WorkManager when mail and tracked posts are both off. */
    public static boolean shouldScheduleBootWork() {
        return shouldScheduleBootWork(isMailCheckEnabled(), hasTrackedPosts());
    }

    /** Called at the start of BaseActivity.onStop(). */
    public static void onHomeStopped(Activity activity) {
        if (!isHomeActivity(activity)) return;
        synchronized (HOME_LOCK) {
            PAUSED_HOMES.put(activity, Boolean.TRUE);
        }
        pauseFeedVideos(activity);
        FastImageLoader.evictIdleConnections();
        evictAllOkHttpPools();
    }

    /** Evicts idle sockets across all active OkHttpClient pools without lazily constructing any client. */
    static int evictAllOkHttpPools() {
        ensureClientFieldHandles();
        Set<Object> seenPools = Collections.newSetFromMap(new IdentityHashMap<>());
        int evicted = 0;

        Object r1Client = readStaticFieldQuiet(sR1ClientField);
        if (evictOkHttpPool(r1Client, seenPools)) evicted++;

        Object ytClient = readStaticFieldQuiet(sYtClientField);
        if (ytClient != null && ytClient != r1Client && evictOkHttpPool(ytClient, seenPools)) evicted++;

        Object jrawClient = readJrawOkHttpClient();
        if (jrawClient != null && jrawClient != r1Client && jrawClient != ytClient
                && evictOkHttpPool(jrawClient, seenPools)) {
            evicted++;
        }

        return evicted;
    }

    /** Calls client.connectionPool().evictAll() reflectively; returns true if evicted. */
    static boolean evictOkHttpPool(Object client) {
        return evictOkHttpPool(client, null);
    }

    /** Calls client.connectionPool().evictAll() reflectively once per distinct pool object. */
    static boolean evictOkHttpPool(Object client, Set<Object> seenPools) {
        if (client == null) return false;
        try {
            Class<?> clientCls = client.getClass();
            Method poolMethod = sOkHttpPoolMethod;
            if (poolMethod == null || sOkHttpClientClass != clientCls) {
                synchronized (BatteryCleanup.class) {
                    if (sOkHttpPoolMethod == null || sOkHttpClientClass != clientCls) {
                        Method m = clientCls.getDeclaredMethod("connectionPool");
                        m.setAccessible(true);
                        sOkHttpPoolMethod = m;
                        sOkHttpClientClass = clientCls;
                    }
                    poolMethod = sOkHttpPoolMethod;
                }
            }
            Object pool = poolMethod.invoke(client);
            if (pool == null) return false;
            if (seenPools != null && !seenPools.add(pool)) return false;

            Class<?> poolCls = pool.getClass();
            Method evictMethod = sPoolEvictAllMethod;
            if (evictMethod == null || sOkHttpPoolClass != poolCls) {
                synchronized (BatteryCleanup.class) {
                    if (sPoolEvictAllMethod == null || sOkHttpPoolClass != poolCls) {
                        Method m = poolCls.getDeclaredMethod("evictAll");
                        m.setAccessible(true);
                        sPoolEvictAllMethod = m;
                        sOkHttpPoolClass = poolCls;
                    }
                    evictMethod = sPoolEvictAllMethod;
                }
            }
            evictMethod.invoke(pool);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void ensureClientFieldHandles() {
        if (sClientFieldsResolved) return;
        synchronized (BatteryCleanup.class) {
            if (sClientFieldsResolved) return;
            try {
                Class<?> r1Cls = Class.forName("zd.r1");
                Field f = r1Cls.getDeclaredField("a");
                f.setAccessible(true);
                sR1ClientField = f;
            } catch (Throwable ignored) {
            }
            try {
                Class<?> ytCls = Class.forName("app.mightymorphing.extension.joey.YouTubePlayer");
                Field f = ytCls.getDeclaredField("sYtOkHttpClient");
                f.setAccessible(true);
                sYtClientField = f;
            } catch (Throwable ignored) {
            }
            try {
                Class<?> sessionCls = Class.forName("e9.c");
                Field singleton = sessionCls.getDeclaredField("o");
                singleton.setAccessible(true);
                Field adapter = sessionCls.getDeclaredField("k");
                adapter.setAccessible(true);
                Class<?> adapterCls = Class.forName("net.dean.jraw.http.j");
                Field client = adapterCls.getDeclaredField("a");
                client.setAccessible(true);
                sJrawSingletonField = singleton;
                sJrawAdapterField = adapter;
                sJrawClientField = client;
            } catch (Throwable ignored) {
            }
            sClientFieldsResolved = true;
        }
    }

    private static void ensureMailPrefsHandles() {
        if (sMailPrefsResolved) return;
        synchronized (BatteryCleanup.class) {
            if (sMailPrefsResolved) return;
            try {
                Class<?> prefsCls = Class.forName("mb.f");
                Method getInst = prefsCls.getDeclaredMethod("e");
                getInst.setAccessible(true);
                Method getInterval = prefsCls.getDeclaredMethod("f");
                getInterval.setAccessible(true);
                sMailPrefsClass = prefsCls;
                sMailPrefsGetInstance = getInst;
                sMailPrefsGetInterval = getInterval;
            } catch (Throwable ignored) {
            }
            try {
                Class<?> sessionCls = Class.forName("e9.c");
                Field singleton = sessionCls.getDeclaredField("o");
                singleton.setAccessible(true);
                Method isLoggedIn = sessionCls.getDeclaredMethod("z");
                isLoggedIn.setAccessible(true);
                sSessionSingletonField = singleton;
                sSessionIsLoggedIn = isLoggedIn;
            } catch (Throwable ignored) {
            }
            sMailPrefsResolved = true;
        }
    }

    private static Object readStaticFieldQuiet(Field f) {
        if (f == null) return null;
        try {
            return f.get(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object readJrawOkHttpClient() {
        if (sJrawSingletonField == null || sJrawAdapterField == null || sJrawClientField == null) {
            return null;
        }
        try {
            Object session = sJrawSingletonField.get(null);
            if (session == null) return null;
            Object adapter = sJrawAdapterField.get(session);
            if (adapter == null) return null;
            return sJrawClientField.get(adapter);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Called at the start of BaseActivity.onResume(). */
    public static void onHomeResumed(Activity activity) {
        if (!isHomeActivity(activity)) return;
        synchronized (HOME_LOCK) {
            PAUSED_HOMES.remove(activity);
        }
    }

    /** Called at the start of BaseActivity.onWindowFocusChanged(boolean). */
    public static void onWindowFocusChanged(Activity activity, boolean hasFocus) {
        if (hasFocus || !isHomeActivity(activity)) return;
        if (isScreenOffOrLocked(activity)) {
            pauseFeedVideos(activity);
        }
    }

    /**
     * Guards Lab/c;.e1(Z, Uri, Z) so late async feed video resolutions do not spin up
     * SimpleExoPlayer while HomeActivity is paused/stopped or the screen is off/locked.
     */
    public static boolean shouldStartFeedPlayer(Object exoHelper, boolean startNow) {
        if (!startNow) return false;
        Activity owner = ownerActivityOfExoHelper(exoHelper);
        if (!isHomeActivity(owner)) return true;
        return !isHomePaused(owner) && !isScreenOffOrLocked(owner);
    }

    /** Guards Lab/c;.h1() from resuming feed ExoPlayer while HomeActivity is backgrounded or screen-off. */
    public static boolean shouldResumeFeedPlayer(Object exoHelper) {
        return shouldStartFeedPlayer(exoHelper, true);
    }

    private static void pauseFeedVideos(Activity homeActivity) {
        if (homeActivity == null) return;

        // 1. Pause active AutoPlayGuy (nc.a) feed holder so its state, shutter frame, and Lab/l resolver stay consistent.
        try {
            Class<?> autoPlayCls = Class.forName("nc.a");
            Object autoPlay = invokeZeroArg(autoPlayCls, null, "a");
            if (autoPlay != null) {
                Object active = readFieldOptional(autoPlayCls, autoPlay, "a");
                if (active != null && isHolderOwnedBy(active, homeActivity)) {
                    try {
                        invokeZeroArg(active.getClass(), active, "o");
                    } catch (Throwable ignored) {
                    }
                    // If x8/f0.o() returned early (e.g., manual play while H == true), still release its Lab/c;.
                    Object helper = readFieldOptional(active.getClass(), active, "G");
                    if (helper != null && hasLivePlayer(helper)) {
                        releaseExoHelper(helper);
                        setBooleanFieldOptional(active.getClass(), active, "H", true);
                    }
                    try {
                        Class<?> itemIface = Class.forName("nc.a$a");
                        Method unregister = autoPlayCls.getDeclaredMethod("f", itemIface);
                        unregister.setAccessible(true);
                        unregister.invoke(autoPlay, active);
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        // 2. Sweep all live Lab/c; instances owned by this HomeActivity (catches non-AutoPlayGuy or manual playback).
        try {
            Class<?> exoCls = Class.forName("ab.c");
            Object listObj = readFieldOptional(exoCls, null, "v0");
            if (listObj instanceof Collection) {
                List<Object> snapshot = new ArrayList<>((Collection<?>) listObj);
                for (int i = 0; i < snapshot.size(); i++) {
                    Object helper = snapshot.get(i);
                    if (helper == null || !hasLivePlayer(helper)) continue;
                    Activity owner = ownerActivityOfExoHelper(helper);
                    if (owner == homeActivity) {
                        releaseExoHelper(helper);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void releaseExoHelper(Object helper) {
        if (helper == null) return;
        try {
            Class<?> cls = helper.getClass();
            Object playerView = readFieldOptional(cls, helper, "i");
            if (playerView != null) {
                invokeZeroArg(cls, helper, "g1");
            } else {
                invokeZeroArg(cls, helper, "i1");
            }
        } catch (Throwable ignored) {
            try {
                invokeZeroArg(helper.getClass(), helper, "i1");
            } catch (Throwable ignoredAgain) {
            }
        }
    }

    private static void ensureExoFields(Class<?> cls) {
        if (sExoFieldsClass == cls) return;
        synchronized (BatteryCleanup.class) {
            if (sExoFieldsClass == cls) return;
            sExoViewI = findDeclaredField(cls, "i");
            sExoViewN = findDeclaredField(cls, "N");
            sExoPlayerJ = findDeclaredField(cls, "j");
            sExoFieldsClass = cls;
        }
    }

    private static Field findDeclaredField(Class<?> cls, String name) {
        try {
            Field f = cls.getDeclaredField(name);
            f.setAccessible(true);
            return f;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean hasLivePlayer(Object exoHelper) {
        if (exoHelper == null) return false;
        try {
            ensureExoFields(exoHelper.getClass());
            Field f = sExoPlayerJ;
            return f != null && f.get(exoHelper) != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isHolderOwnedBy(Object holder, Activity target) {
        if (holder == null || target == null) return false;
        Class<?> cls = holder.getClass();

        Object videoView = readFieldOptional(cls, holder, "v");
        if (videoView instanceof View) {
            Activity owner = unwrapActivity(((View) videoView).getContext());
            if (owner != null) return owner == target;
        }

        Object itemView = readFieldDeepOptional(cls, holder, "itemView");
        if (itemView instanceof View) {
            Activity owner = unwrapActivity(((View) itemView).getContext());
            if (owner != null) return owner == target;
        }

        Object fragment = readFieldOptional(cls, holder, "C");
        if (fragment != null) {
            try {
                Object fragActivity = invokeZeroArg(fragment.getClass(), fragment, "getActivity");
                if (fragActivity instanceof Activity) {
                    return fragActivity == target;
                }
            } catch (Throwable ignored) {
            }
        }

        Object helper = readFieldOptional(cls, holder, "G");
        if (helper != null) {
            Activity owner = ownerActivityOfExoHelper(helper);
            if (owner != null) return owner == target;
        }

        return false;
    }

    private static Activity ownerActivityOfExoHelper(Object helper) {
        if (helper == null) return null;
        try {
            ensureExoFields(helper.getClass());
            Object view = sExoViewI != null ? sExoViewI.get(helper) : null;
            if (!(view instanceof View)) {
                view = sExoViewN != null ? sExoViewN.get(helper) : null;
            }
            if (view instanceof View) {
                return unwrapActivity(((View) view).getContext());
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Activity unwrapActivity(Context context) {
        while (context instanceof ContextWrapper) {
            if (context instanceof Activity) return (Activity) context;
            context = ((ContextWrapper) context).getBaseContext();
        }
        return null;
    }

    static boolean isFeedActivityName(String className) {
        if (className == null) return false;
        return "o.o.joey.Activities.HomeActivity".equals(className)
                || "o.o.joey.Activities.SubredditActivity".equals(className)
                || "o.o.joey.Activities.SearchActivity".equals(className)
                || "o.o.joey.Activities.UserProfileActivity".equals(className)
                || "o.o.joey.Activities.MultiredditActivity".equals(className);
    }

    private static boolean isHomeActivity(Activity activity) {
        return activity != null && isFeedActivityName(activity.getClass().getName());
    }

    private static boolean isHomePaused(Activity activity) {
        if (activity == null) return false;
        synchronized (HOME_LOCK) {
            return Boolean.TRUE.equals(PAUSED_HOMES.get(activity));
        }
    }

    private static boolean isScreenOffOrLocked(Context context) {
        if (context == null) return false;
        try {
            if (Build.VERSION.SDK_INT >= 20) {
                PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
                if (pm != null && !pm.isInteractive()) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            KeyguardManager km = (KeyguardManager) context.getSystemService(Context.KEYGUARD_SERVICE);
            if (km != null && km.isKeyguardLocked()) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** Called right before Joey's DownloadService stops itself while idle. */
    public static void releaseFileDownloader() {
        synchronized (LOCK) {
            try {
                Class<?> listCls = Class.forName("y3.h");
                Object list = invokeZeroArg(listCls, null, "g");
                int activeCount = 0;
                if (list != null) {
                    Object count = invokeZeroArg(listCls, list, "k");
                    if (count instanceof Integer) activeCount = (Integer) count;
                }
                if (activeCount > 0) return;

                Class<?> proxyCls = Class.forName("y3.o");
                Object proxy = invokeZeroArg(proxyCls, null, "d");
                if (proxy == null) return;
                Object guard = readField(proxyCls, proxy, "a");
                releaseFileDownloader(activeCount, guard);
            } catch (Throwable ignored) {
            }
        }
    }

    static void releaseFileDownloader(int activeCount, Object guard) {
        synchronized (LOCK) {
            try {
                if (activeCount > 0 || !(guard instanceof ServiceConnection)) return;
                Class<?> guardBase = findClass(guard.getClass(), "h4.a");
                if (guardBase == null) return;

                Object pending = readField(guardBase, guard, "f");
                if (pending instanceof Collection && !((Collection<?>) pending).isEmpty()) return;

                Object contextsObj = readField(guardBase, guard, "e");
                if (!(contextsObj instanceof List)) return;
                List<?> contexts = (List<?>) contextsObj;
                if (contexts.isEmpty()) return;

                List<Context> bound = new ArrayList<>(contexts.size());
                for (int i = 0; i < contexts.size(); i++) {
                    Object item = contexts.get(i);
                    if (item instanceof Context) bound.add((Context) item);
                }
                contexts.clear();
                if (bound.isEmpty()) return;

                Object sc = readField(guardBase, guard, "c");
                Class<?> serviceClass = sc instanceof Class ? (Class<?>) sc : null;

                Method release = guardBase.getDeclaredMethod("g", boolean.class);
                release.setAccessible(true);
                release.invoke(guard, Boolean.FALSE);

                ServiceConnection conn = (ServiceConnection) guard;
                for (int i = 0; i < bound.size(); i++) {
                    Context ctx = bound.get(i);
                    try {
                        ctx.unbindService(conn);
                    } catch (Throwable ignored) {
                    }
                    if (serviceClass != null) {
                        try {
                            ctx.stopService(new Intent(ctx, serviceClass));
                        } catch (Throwable ignored) {
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static Class<?> findClass(Class<?> type, String name) {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            if (name.equals(c.getName())) return c;
        }
        return null;
    }

    private static Object invokeZeroArg(Class<?> cls, Object target, String name) throws Exception {
        Method m = findZeroArgMethod(cls, name);
        if (m == null) throw new NoSuchMethodException(cls.getName() + "." + name + "()");
        m.setAccessible(true);
        return m.invoke(target);
    }

    private static Method findZeroArgMethod(Class<?> cls, String name) {
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            try {
                return c.getDeclaredMethod(name);
            } catch (NoSuchMethodException ignored) {
            }
        }
        return null;
    }

    private static Object readField(Class<?> cls, Object target, String name) throws Exception {
        Field f = cls.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    private static Object readFieldOptional(Class<?> cls, Object target, String name) {
        try {
            Field f = cls.getDeclaredField(name);
            f.setAccessible(true);
            return f.get(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object readFieldDeepOptional(Class<?> cls, Object target, String name) {
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(target);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static void setBooleanFieldOptional(Class<?> cls, Object target, String name, boolean value) {
        try {
            Field f = cls.getDeclaredField(name);
            f.setAccessible(true);
            f.setBoolean(target, value);
        } catch (Throwable ignored) {
        }
    }
}
