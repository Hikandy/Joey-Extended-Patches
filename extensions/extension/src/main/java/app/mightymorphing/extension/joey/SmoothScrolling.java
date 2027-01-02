package app.mightymorphing.extension.joey;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.ComponentCallbacks2;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.MessageQueue;
import android.os.Process;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.Window;
import android.view.WindowManager;
import android.widget.ImageView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Smooth-scrolling optimizations for Joey's feed and comment lists:
 * <ul>
 *   <li>Enables UIL in-memory bitmap caching with a sized LRU cache (32–128 MB) and
 *       raises decode thread priority / pool size while skipping redundant cache fade-ins.</li>
 *   <li>Skips synchronous {@code TextureView.getBitmap()} GPU readbacks on video pause.</li>
 *   <li>Defers mid-drag feed video autoplay, pauses active muted/flinging feed video on scroll,
 *       and debounces idle start by 260 ms.</li>
 *   <li>Reuses a shared ExoPlayer playback thread and disables legacy SwipeBack hardware layers.</li>
 *   <li>Guards offscreen ViewPager tabs from fighting over feed video autoplay.</li>
 *   <li>Queues mid-scroll mark-as-read {@code notifyItemChanged} rebinds until idle.</li>
 *   <li>Preloads upcoming post images into UIL RAM cache ahead of scroll with native downscaling.</li>
 *   <li>Tunes feed/comment {@code RecyclerView} cache sizes, pools, prefetch, gap strategy,
 *       change animations, and idle {@code ViewHolder} pre-warming.</li>
 *   <li>Requests the display's highest native refresh rate mode (e.g., 120 Hz) for activities.</li>
 * </ul>
 */
@SuppressWarnings("unused")
public final class SmoothScrolling {
    private static final String PREFS = "mighty_morphing";
    static final String KEY_ENABLED = "smooth_scrolling";

    static final int MIN_CACHE_BYTES = 32 * 1024 * 1024;
    static final int MAX_CACHE_BYTES = 128 * 1024 * 1024;
    static final int DEFAULT_HEAP_MB = 256;
    static final int DECODE_THREAD_PRIORITY = 4;
    static final int MAX_DECODE_THREADS = 8;
    static final int MAX_FADE_MS = 120;
    static final long AUTOPLAY_IDLE_DELAY_MS = 260L;
    static final int PRELOAD_DOWN_COUNT = 4;
    static final int PRELOAD_UP_COUNT = 3;
    static final int MAX_PRELOAD_CACHE = 96;
    static final int MAX_PRELOAD_HEIGHT_PX = 1600;
    static final int MAX_PRELOAD_VELOCITY_DY = 140;
    static final long FEED_SETTINGS_CACHE_MS = 2000L;
    static final float PAUSE_DRAG_DP = 72f;
    static final int MAX_PREPARE_PIXELS = 16_000_000;
    static final int MAX_PREPARE_DIM = 4096;
    static final float IN_SCALED_MIN_RATIO = 0.1f;
    static final float IN_SCALED_MAX_RATIO = 0.95f;
    static final int MAX_URL_KEY_INDEX = 512;
    static final int MAX_PENDING_READ_POSITIONS = 64;
    static final int FEED_ITEM_CACHE_SIZE = 12;
    static final int FEED_POOL_MAX = 20;
    static final int COMMENT_ITEM_CACHE_SIZE = 14;
    static final int COMMENT_POOL_MAX = 24;
    static final int PREWARM_SUBMISSION_COUNT = 4;
    static final int VIEW_TYPE_SUBMISSION = 2;

    private static final int[] FEED_VIEW_TYPES = {0, 1, 2, 3, 5, 6, 7, 8};
    private static final int[] COMMENT_VIEW_TYPES = {0, 1, 2, 3, 4, 5, 6};

    private static volatile Boolean sEnabled;
    private static volatile boolean sPrefsWatched;
    private static volatile Context sAppContext;
    private static volatile HandlerThread sExoPlaybackThread;
    private static volatile long sCachedSettingsAtMs;
    private static volatile int sCachedColumnWidth;
    private static volatile boolean sCachedIs16x9;
    private static volatile boolean sCachedShowNsfw;
    private static final AtomicBoolean sTrimRegistered = new AtomicBoolean(false);
    private static final SharedPreferences.OnSharedPreferenceChangeListener PREFS_WATCH = (sp, key) -> {
        if (key == null || KEY_ENABLED.equals(key)) {
            sEnabled = null;
        }
    };

    private static final WeakHashMap<Object, FeedScrollState> FEED_STATES = new WeakHashMap<>();
    private static final ThreadLocal<int[]> SCRATCH_SPAN_BUF = new ThreadLocal<>();
    private static final ConcurrentHashMap<String, String> URL_TO_CACHE_KEY = new ConcurrentHashMap<>();
    private static final Map<String, Boolean> PRELOADED_URLS = new LinkedHashMap<String, Boolean>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
            return size() > MAX_PRELOAD_CACHE;
        }
    };

    // Cached reflection handles (resolved lazily, null-safe for JVM unit tests).
    private static volatile Method sMyAppGet;
    private static volatile boolean sMyAppLookupFailed;
    private static volatile Method sPaCReinit;
    private static volatile Method sPaCGetLoader;
    private static volatile Method sPaCGetOptions;
    private static volatile Method sLoaderClearMem;
    private static volatile Method sLoaderLoadImage;
    private static volatile Field sLoaderConfigField;
    private static volatile Field sConfigMemCacheField;
    private static volatile Field sFuzzyInnerCacheField;
    private static volatile Method sMemCacheGet;
    private static volatile Constructor<?> sImageSizeCtor;
    private static volatile Method sSubmissionPreviewUrl;
    private static volatile Method sSubmissionThumbnails;
    private static volatile Method sThumbnailsSource;
    private static volatile Method sThumbSrcHeight;
    private static volatile Method sThumbSrcWidth;
    private static volatile Method sSubmissionIsNsfw;
    private static volatile Method sShowNsfwPreviews;
    private static volatile Method sFeedColumnWidth;
    private static volatile Object sHomeFeedType;
    private static volatile Method sFeedImageStyle;
    private static volatile Method sUrlCacheGet;
    private static volatile Method sUrlCacheTransform;
    private static volatile Field sListenerHostField;
    private static volatile Field sListenerDataField;
    private static volatile Field sHostHandlerField;
    private static volatile Field sGapStrategyField;
    private static volatile Field sChangeAnimField;
    private static volatile Method sSglmSpanCount;
    private static volatile Method sSglmFirstVisible;
    private static volatile Method sSglmLastVisible;
    private static volatile Method sRvGetLayoutManager;
    private static volatile Method sRvGetAdapter;
    private static volatile Method sRvGetPool;
    private static volatile Method sRvGetItemAnimator;
    private static volatile Method sRvSetItemCacheSize;
    private static volatile Method sRvGetScrollState;
    private static volatile Method sPoolSetMax;
    private static volatile Method sPoolPut;
    private static volatile Method sLmSetPrefetch;
    private static volatile Method sAdapterGetItemCount;
    private static volatile Method sAdapterNotifyItemChanged;
    private static volatile Method sAdapterCreateViewHolder;
    private static volatile Method sDataGetItem;
    private static volatile Method sDataGetCount;
    private static volatile Class<?> sSubmissionClass;
    private static volatile Class<?> sSglmClass;
    private static volatile Class<?> sSimpleAnimatorClass;
    private static volatile boolean sReflectInitFailed;

    // v2.2.22 cached reflection handles
    private static volatile Method sHolderGetFragment;
    private static volatile Method sFragIsResumed;
    private static volatile Method sFragGetUserVisibleHint;
    private static volatile Field sHolderItemView;
    private static volatile Field sSimpleBuilderInnerField;
    private static volatile Field sExoBuilderPlaybackLooperField;
    private static volatile Method sAutoPlayGet;
    private static volatile Field sAutoPlayActiveField;
    private static volatile Field sHolderExoHelperField;
    private static volatile Field sExoHelperPlayerField;
    private static volatile Method sPlayerSetPlayWhenReady;
    private static volatile Method sPlayerGetPlayWhenReady;
    private static volatile Field sImageFileInfoSizeField;
    private static volatile Field sImageFileInfoExifField;
    private static volatile Field sExifRotationField;
    private static volatile Method sImageSizeWidth;
    private static volatile Method sImageSizeHeight;
    private static volatile Method sDecodeInfoScaleType;
    private static volatile Method sDecodeInfoTargetSize;
    private static volatile Method sDecodeInfoViewScaleType;

    static final class FeedScrollState {
        int lastAnchorPos = -1;
        int[] scratchSpanBuf;
        final LinkedHashSet<Integer> pendingReadPositions = new LinkedHashSet<>();
        boolean prewarmed;
        int dragDistancePx;
        boolean pausedForScroll;
        boolean preloadPending;
        int pendingPreloadDir;
        WeakReference<Object> pendingDataSourceRef;
    }

    private SmoothScrolling() {
    }

    // ------------------------------------------------------------------
    // Settings & lifecycle
    // ------------------------------------------------------------------

    public static boolean isEnabled(Context context) {
        if (context != null) {
            Context app = context.getApplicationContext();
            if (app != null) sAppContext = app;
            else sAppContext = context;
        }
        Boolean cached = sEnabled;
        if (cached != null) return cached;
        Context ctx = resolveContext(context);
        if (ctx == null) return true;
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            watchPrefs(sp);
            boolean val = sp.getBoolean(KEY_ENABLED, true);
            sEnabled = val;
            return val;
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static boolean isEnabled() {
        return isEnabled(null);
    }

    public static void setEnabled(Context context, boolean enabled) {
        sEnabled = enabled;
        if (context != null) {
            try {
                Context app = context.getApplicationContext();
                if (app != null) sAppContext = app;
                SharedPreferences sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
                watchPrefs(sp);
                sp.edit().putBoolean(KEY_ENABLED, enabled).apply();
            } catch (Throwable ignored) {
            }
        }
        reinitImageLoader();
    }

    static void resetForTest(boolean enabled) {
        sEnabled = enabled;
        sAppContext = null;
        sMyAppLookupFailed = false;
        sPrefsWatched = false;
        sTrimRegistered.set(false);
        sCachedSettingsAtMs = 0L;
        sCachedColumnWidth = 0;
        sCachedIs16x9 = false;
        sCachedShowNsfw = false;
        synchronized (PRELOADED_URLS) {
            PRELOADED_URLS.clear();
        }
        synchronized (FEED_STATES) {
            FEED_STATES.clear();
        }
        URL_TO_CACHE_KEY.clear();
        SCRATCH_SPAN_BUF.remove();
    }

    private static void watchPrefs(SharedPreferences sp) {
        if (sPrefsWatched || sp == null) return;
        sPrefsWatched = true;
        try {
            sp.registerOnSharedPreferenceChangeListener(PREFS_WATCH);
        } catch (Throwable ignored) {
        }
    }

    private static Context resolveContext(Context hint) {
        if (hint != null) return hint;
        Context ctx = sAppContext;
        if (ctx != null) return ctx;
        try {
            ctx = ModernUi.getContext();
            if (ctx != null) {
                sAppContext = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
                return sAppContext;
            }
        } catch (Throwable ignored) {
        }
        if (!sMyAppLookupFailed) {
            try {
                Method m = sMyAppGet;
                if (m == null) {
                    Class<?> cls = Class.forName("o.o.joey.MyApplication");
                    m = cls.getMethod("p");
                    sMyAppGet = m;
                }
                Object app = m.invoke(null);
                if (app instanceof Context) {
                    sAppContext = (Context) app;
                    return sAppContext;
                }
            } catch (ClassNotFoundException | NoSuchMethodException ignored) {
                sMyAppLookupFailed = true;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static void reinitImageLoader() {
        try {
            Method m = sPaCReinit;
            if (m == null) {
                Class<?> cls = Class.forName("pa.c");
                m = cls.getMethod("a");
                sPaCReinit = m;
            }
            m.invoke(null);
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------
    // UIL memory cache, decode threads & fade-in hooks
    // ------------------------------------------------------------------

    public static boolean cacheInMemory(boolean original) {
        return isEnabled() || original;
    }

    public static boolean resetViewBeforeLoading(boolean original) {
        return !isEnabled() && original;
    }

    public static int decodeThreadPriority(int original) {
        return isEnabled() ? DECODE_THREAD_PRIORITY : original;
    }

    public static int decodeThreadPoolSize(int original) {
        if (!isEnabled()) return original;
        return clampDecodePoolSize(original, Runtime.getRuntime().availableProcessors());
    }

    static int clampDecodePoolSize(int original, int cores) {
        return Math.min(MAX_DECODE_THREADS, Math.max(original, Math.max(1, cores)));
    }

    public static int computeMemoryCacheSize(Context context, int requested) {
        if (requested > 0 || !isEnabled(context)) return requested;
        int heapMb = DEFAULT_HEAP_MB;
        Context app = resolveContext(context);
        if (app != null) {
            try {
                ActivityManager am = (ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE);
                if (am != null) {
                    int large = am.getLargeMemoryClass();
                    heapMb = large > 0 ? large : am.getMemoryClass();
                }
            } catch (Throwable ignored) {
            }
            registerTrimCallback(app);
        }
        return computeCacheBytesForHeapMb(heapMb);
    }

    static int computeCacheBytesForHeapMb(int heapMb) {
        int safeHeap = heapMb > 0 ? heapMb : DEFAULT_HEAP_MB;
        long quarter = ((long) safeHeap * 1024L * 1024L) / 4L;
        if (quarter < MIN_CACHE_BYTES) return MIN_CACHE_BYTES;
        if (quarter > MAX_CACHE_BYTES) return MAX_CACHE_BYTES;
        return (int) quarter;
    }

    static boolean shouldTrimMemoryCache(int level) {
        return level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
                || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
                || level == ComponentCallbacks2.TRIM_MEMORY_MODERATE
                || level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE;
    }

    private static void registerTrimCallback(Context context) {
        if (context == null || !sTrimRegistered.compareAndSet(false, true)) return;
        try {
            Context app = context.getApplicationContext();
            if (app == null) app = context;
            app.registerComponentCallbacks(new ComponentCallbacks2() {
                @Override
                public void onTrimMemory(int level) {
                    if (shouldTrimMemoryCache(level)) {
                        clearImageMemoryCache();
                    }
                }

                @Override
                public void onConfigurationChanged(Configuration newConfig) {
                }

                @Override
                public void onLowMemory() {
                    clearImageMemoryCache();
                }
            });
        } catch (Throwable ignored) {
            sTrimRegistered.set(false);
        }
    }

    private static void clearImageMemoryCache() {
        try {
            Method getLoader = sPaCGetLoader;
            if (getLoader == null) {
                Class<?> paC = Class.forName("pa.c");
                getLoader = paC.getMethod("f");
                sPaCGetLoader = getLoader;
            }
            Object loader = getLoader.invoke(null);
            if (loader == null) return;
            Method clear = sLoaderClearMem;
            if (clear == null) {
                clear = loader.getClass().getMethod("b");
                sLoaderClearMem = clear;
            }
            clear.invoke(loader);
        } catch (Throwable ignored) {
        }
        try {
            CommentMedia.clearMemoryCache();
        } catch (Throwable ignored) {
        }
    }

    public static int fadeDuration(int original) {
        if (!isEnabled()) return original;
        return Math.min(Math.max(0, original), MAX_FADE_MS);
    }

    public static boolean fadeFromCache(boolean original) {
        return !isEnabled() && original;
    }

    // ------------------------------------------------------------------
    // Skip synchronous TextureView.getBitmap() GPU readback
    // ------------------------------------------------------------------

    public static boolean shouldSkipVideoSnapshot(Object holder) {
        return isEnabled();
    }

    // ------------------------------------------------------------------
    // SwipeBack legacy hardware-layer bypass
    // ------------------------------------------------------------------

    public static boolean shouldUseSwipeBackLayer(boolean original) {
        return !isEnabled() && original;
    }

    public static boolean shouldSkipSwipeBackBuildLayer() {
        return isEnabled();
    }

    // ------------------------------------------------------------------
    // UIL ImageViewAware maxWidth / maxHeight without NoSuchFieldException (Lh5/b;.h)
    // ------------------------------------------------------------------

    public static int resolveImageViewMaxDimension(Object target, String fieldName) {
        if (!(target instanceof ImageView) || fieldName == null) return 0;
        try {
            ImageView iv = (ImageView) target;
            int value;
            if ("mMaxWidth".equals(fieldName)) {
                value = iv.getMaxWidth();
            } else if ("mMaxHeight".equals(fieldName)) {
                value = iv.getMaxHeight();
            } else {
                return 0;
            }
            return normalizeMaxDimension(value);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    static int normalizeMaxDimension(int value) {
        return (value > 0 && value < Integer.MAX_VALUE) ? value : 0;
    }

    // ------------------------------------------------------------------
    // Offscreen ViewPager tab AutoPlay guard (Lx8/f0;.m()V)
    // ------------------------------------------------------------------

    public static boolean shouldAllowAutoplay(Object holder) {
        if (!isEnabled() || holder == null) return true;
        try {
            Method getFrag = sHolderGetFragment;
            if (getFrag == null || getFrag.getDeclaringClass() != holder.getClass()) {
                getFrag = holder.getClass().getMethod("y");
                sHolderGetFragment = getFrag;
            }
            Object fragment = getFrag.invoke(holder);
            if (fragment != null) {
                Method isResumed = sFragIsResumed;
                if (isResumed == null || !isResumed.getDeclaringClass().isInstance(fragment)) {
                    isResumed = fragment.getClass().getMethod("isResumed");
                    sFragIsResumed = isResumed;
                }
                if (Boolean.FALSE.equals(isResumed.invoke(fragment))) {
                    return false;
                }
                Method userVisible = sFragGetUserVisibleHint;
                if (userVisible == null || !userVisible.getDeclaringClass().isInstance(fragment)) {
                    userVisible = fragment.getClass().getMethod("getUserVisibleHint");
                    sFragGetUserVisibleHint = userVisible;
                }
                if (Boolean.FALSE.equals(userVisible.invoke(fragment))) {
                    return false;
                }
            }
            Field itemViewField = findFieldCached(holder.getClass(), "itemView", true);
            if (itemViewField != null) {
                Object itemView = itemViewField.get(holder);
                if (itemView instanceof View) {
                    View v = (View) itemView;
                    return v.isAttachedToWindow() && v.isShown();
                }
            }
        } catch (Throwable ignored) {
        }
        return true;
    }

    private static Field findFieldCached(Class<?> cls, String name, boolean isItemView) {
        Field cached = isItemView ? sHolderItemView : null;
        if (cached != null && cached.getDeclaringClass().isAssignableFrom(cls)) {
            return cached;
        }
        Class<?> cur = cls;
        while (cur != null && cur != Object.class) {
            try {
                Field f = cur.getDeclaredField(name);
                f.setAccessible(true);
                if (isItemView) sHolderItemView = f;
                return f;
            } catch (NoSuchFieldException ignored) {
                cur = cur.getSuperclass();
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------
    // Shared ExoPlayer playback HandlerThread (Lab/c;.Y0()V)
    // ------------------------------------------------------------------

    static Looper sharedExoPlaybackLooper() {
        HandlerThread thread = sExoPlaybackThread;
        if (thread != null && thread.isAlive()) {
            Looper l = thread.getLooper();
            if (l != null) return l;
        }
        synchronized (SmoothScrolling.class) {
            thread = sExoPlaybackThread;
            if (thread == null || !thread.isAlive()) {
                thread = new HandlerThread("morphe-exo-playback", Process.THREAD_PRIORITY_AUDIO);
                thread.setDaemon(true);
                thread.start();
                sExoPlaybackThread = thread;
            }
            return thread.getLooper();
        }
    }

    public static void configureExoPlayerBuilder(Object simpleBuilder) {
        if (!isEnabled() || simpleBuilder == null) return;
        try {
            Field innerField = sSimpleBuilderInnerField;
            if (innerField == null || innerField.getDeclaringClass() != simpleBuilder.getClass()) {
                innerField = simpleBuilder.getClass().getDeclaredField("a");
                innerField.setAccessible(true);
                sSimpleBuilderInnerField = innerField;
            }
            Object exoBuilder = innerField.get(simpleBuilder);
            if (exoBuilder == null) return;
            Field looperField = sExoBuilderPlaybackLooperField;
            if (looperField == null || looperField.getDeclaringClass() != exoBuilder.getClass()) {
                looperField = exoBuilder.getClass().getDeclaredField("B");
                looperField.setAccessible(true);
                sExoBuilderPlaybackLooperField = looperField;
            }
            if (looperField.get(exoBuilder) == null) {
                Looper shared = sharedExoPlaybackLooper();
                if (shared != null) {
                    looperField.set(exoBuilder, shared);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------
    // Video autoplay deferral, idle debounce & deferred mark-as-read
    // ------------------------------------------------------------------

    public static boolean shouldDeferDragAutoplay() {
        return isEnabled();
    }

    public static void postFeedAutoplay(Handler handler, Runnable runnable) {
        if (handler == null || runnable == null) return;
        if (isEnabled()) {
            handler.postDelayed(runnable, AUTOPLAY_IDLE_DELAY_MS);
        } else {
            handler.post(runnable);
        }
    }

    public static void onFeedScrollStateChanged(Object scrollListener, Object recyclerView, int newState) {
        if (!isEnabled() || recyclerView == null) return;
        FeedScrollState state = stateFor(recyclerView);
        if (newState == 1) {
            cancelPendingAutoplay(scrollListener);
            state.dragDistancePx = 0;
            state.pausedForScroll = false;
            return;
        }
        if (newState == 2) {
            cancelPendingAutoplay(scrollListener);
            if (!state.pausedForScroll) {
                state.pausedForScroll = true;
                pauseActiveFeedVideoForRecycler(recyclerView);
            }
            return;
        }
        if (newState != 0) {
            cancelPendingAutoplay(scrollListener);
            return;
        }
        state.dragDistancePx = 0;
        state.pausedForScroll = false;
        flushPendingReadNotifications(recyclerView);
        Object dataSource = readField(scrollListener, "c", true);
        if (dataSource != null) {
            preloadAhead(recyclerView, dataSource, 1);
        }
    }

    private static void pauseActiveFeedVideoForRecycler(Object recyclerView) {
        if (!(recyclerView instanceof View)) return;
        try {
            Method getGuy = sAutoPlayGet;
            if (getGuy == null) {
                Class<?> nca = Class.forName("nc.a");
                getGuy = nca.getMethod("a");
                sAutoPlayGet = getGuy;
            }
            Object guy = getGuy.invoke(null);
            if (guy == null) return;
            Field activeField = sAutoPlayActiveField;
            if (activeField == null) {
                activeField = guy.getClass().getDeclaredField("a");
                activeField.setAccessible(true);
                sAutoPlayActiveField = activeField;
            }
            Object activeHolder = activeField.get(guy);
            if (activeHolder == null) return;

            Field itemViewField = findFieldCached(activeHolder.getClass(), "itemView", true);
            if (itemViewField == null) return;
            Object iv = itemViewField.get(activeHolder);
            if (!(iv instanceof View)) return;
            ViewParent p = ((View) iv).getParent();
            boolean belongs = false;
            for (int i = 0; i < 3 && p != null; i++) {
                if (p == recyclerView) {
                    belongs = true;
                    break;
                }
                p = p.getParent();
            }
            if (!belongs) return;

            Field exoHelperField = sHolderExoHelperField;
            if (exoHelperField == null || exoHelperField.getDeclaringClass() != activeHolder.getClass()) {
                exoHelperField = activeHolder.getClass().getDeclaredField("G");
                exoHelperField.setAccessible(true);
                sHolderExoHelperField = exoHelperField;
            }
            Object exoHelper = exoHelperField.get(activeHolder);
            if (exoHelper == null) return;

            Field playerField = sExoHelperPlayerField;
            if (playerField == null || playerField.getDeclaringClass() != exoHelper.getClass()) {
                playerField = exoHelper.getClass().getDeclaredField("j");
                playerField.setAccessible(true);
                sExoHelperPlayerField = playerField;
            }
            Object player = playerField.get(exoHelper);
            if (player == null) return;

            Method getReady = sPlayerGetPlayWhenReady;
            if (getReady == null || !getReady.getDeclaringClass().isInstance(player)) {
                getReady = player.getClass().getMethod("getPlayWhenReady");
                sPlayerGetPlayWhenReady = getReady;
            }
            if (Boolean.TRUE.equals(getReady.invoke(player))) {
                Method setReady = sPlayerSetPlayWhenReady;
                if (setReady == null || !setReady.getDeclaringClass().isInstance(player)) {
                    setReady = player.getClass().getMethod("setPlayWhenReady", boolean.class);
                    sPlayerSetPlayWhenReady = setReady;
                }
                setReady.invoke(player, false);
            }
        } catch (Throwable ignored) {
        }
    }

    private static int computePauseDragThresholdPx(Object recyclerView) {
        float density = 2.75f;
        if (recyclerView instanceof View) {
            DisplayMetrics dm = ((View) recyclerView).getResources().getDisplayMetrics();
            if (dm != null && dm.density > 0f) {
                density = dm.density;
            }
        }
        return Math.round(PAUSE_DRAG_DP * density);
    }

    private static void cancelPendingAutoplay(Object scrollListener) {
        if (scrollListener == null) return;
        try {
            Object host = readField(scrollListener, "d", false);
            if (host == null) return;
            Object handler = readHostHandler(host);
            if (handler instanceof Handler) {
                ((Handler) handler).removeCallbacksAndMessages(null);
            }
        } catch (Throwable ignored) {
        }
    }

    public static void onFeedScrolled(Object recyclerView, Object dataSource, int dy) {
        if (!isEnabled() || dy == 0 || recyclerView == null || dataSource == null) return;
        FeedScrollState state = stateFor(recyclerView);
        state.dragDistancePx += Math.abs(dy);
        if (!state.pausedForScroll && state.dragDistancePx > computePauseDragThresholdPx(recyclerView)) {
            state.pausedForScroll = true;
            pauseActiveFeedVideoForRecycler(recyclerView);
        }
        if (Math.abs(dy) > MAX_PRELOAD_VELOCITY_DY) return;

        state.pendingPreloadDir = dy > 0 ? 1 : -1;
        state.pendingDataSourceRef = new WeakReference<>(dataSource);
        if (state.preloadPending) return;
        if (recyclerView instanceof View) {
            state.preloadPending = true;
            final WeakReference<Object> rvRef = new WeakReference<>(recyclerView);
            ((View) recyclerView).postOnAnimation(() -> {
                Object rv = rvRef.get();
                if (rv == null) return;
                FeedScrollState st = stateFor(rv);
                st.preloadPending = false;
                Object ds = st.pendingDataSourceRef != null ? st.pendingDataSourceRef.get() : null;
                int dir = st.pendingPreloadDir;
                if (ds != null && dir != 0 && isEnabled()) {
                    preloadAhead(rv, ds, dir);
                }
            });
        } else {
            preloadAhead(recyclerView, dataSource, state.pendingPreloadDir);
        }
    }

    public static boolean onMarkReadNotify(Object recyclerView, int rawPos) {
        if (!isEnabled() || recyclerView == null) return false;
        int pos = rawPos - 1;
        if (pos < 0) return true;
        int scrollState = getScrollState(recyclerView);
        if (scrollState == 0) return false;
        FeedScrollState state = stateFor(recyclerView);
        if (state.pendingReadPositions.size() < MAX_PENDING_READ_POSITIONS) {
            state.pendingReadPositions.add(pos);
        }
        return true;
    }

    static List<Integer> drainPendingReadPositions(Object recyclerView) {
        FeedScrollState state;
        synchronized (FEED_STATES) {
            state = FEED_STATES.get(recyclerView);
        }
        if (state == null || state.pendingReadPositions.isEmpty()) {
            return null;
        }
        List<Integer> copy = new ArrayList<>(state.pendingReadPositions);
        state.pendingReadPositions.clear();
        return copy;
    }

    private static void flushPendingReadNotifications(Object recyclerView) {
        List<Integer> pending = drainPendingReadPositions(recyclerView);
        if (pending == null || pending.isEmpty()) return;
        try {
            Object adapter = getAdapter(recyclerView);
            if (adapter == null) return;
            int count = getAdapterItemCount(adapter);
            if (count <= 0) return;
            Method notify = sAdapterNotifyItemChanged;
            if (notify == null) {
                notify = adapter.getClass().getMethod("notifyItemChanged", int.class);
                sAdapterNotifyItemChanged = notify;
            }
            for (int pos : pending) {
                if (pos >= 0 && pos < count) {
                    notify.invoke(adapter, pos);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------
    // Zero-allocation scratch span buffer for Lja/s;.m()
    // ------------------------------------------------------------------

    public static int[] scratchSpanBuffer(Object staggeredLm) {
        if (staggeredLm == null) return null;
        int spans = readSpanCount(staggeredLm);
        if (spans <= 0) return null;
        int[] buf = SCRATCH_SPAN_BUF.get();
        if (buf == null || buf.length < spans) {
            buf = new int[spans];
            SCRATCH_SPAN_BUF.set(buf);
        }
        return buf;
    }

    // ------------------------------------------------------------------
    // Ahead-of-scroll image preloading
    // ------------------------------------------------------------------

    private static void preloadAhead(Object recyclerView, Object dataSource, int direction) {
        try {
            Object lm = getLayoutManager(recyclerView);
            if (lm == null) return;
            Class<?> sglmCls = getSglmClass();
            if (sglmCls == null || !sglmCls.isInstance(lm)) return;

            FeedScrollState state = stateFor(recyclerView);
            int spans = readSpanCount(lm);
            if (spans <= 0) return;
            if (state.scratchSpanBuf == null || state.scratchSpanBuf.length < spans) {
                state.scratchSpanBuf = new int[spans];
            }

            int anchor = findAnchor(lm, state.scratchSpanBuf, direction > 0);
            if (anchor < 0 || anchor == state.lastAnchorPos) return;
            state.lastAnchorPos = anchor;

            int total = getDataCount(dataSource);
            int[] range = computePreloadRange(anchor, total, direction);
            if (range[0] < 0) return;

            int[] maxBounds = computePreloadMaxBounds(recyclerView);
            long now = SystemClock.uptimeMillis();
            if (sCachedSettingsAtMs == 0L || (now - sCachedSettingsAtMs) > FEED_SETTINGS_CACHE_MS) {
                sCachedColumnWidth = resolveFeedColumnWidth(maxBounds[0]);
                sCachedIs16x9 = isFeedImageStyle16x9();
                sCachedShowNsfw = shouldPreloadNsfw();
                sCachedSettingsAtMs = now == 0L ? 1L : now;
            }
            int columnWidth = sCachedColumnWidth > 0 ? sCachedColumnWidth : maxBounds[0];
            boolean is16x9 = sCachedIs16x9;
            boolean showNsfw = sCachedShowNsfw;
            if (direction > 0) {
                for (int i = range[0]; i <= range[1]; i++) {
                    preloadItem(dataSource, i, columnWidth, maxBounds[1], is16x9, showNsfw);
                }
            } else {
                for (int i = range[1]; i >= range[0]; i--) {
                    preloadItem(dataSource, i, columnWidth, maxBounds[1], is16x9, showNsfw);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** Returns inclusive {@code [start, end]} indices to preload, or {@code [-1, -1]} if empty. */
    static int[] computePreloadRange(int anchor, int totalCount, int direction) {
        if (anchor < 0 || totalCount <= 0) return new int[]{-1, -1};
        if (direction > 0) {
            int start = anchor + 1;
            if (start >= totalCount) return new int[]{-1, -1};
            int end = Math.min(totalCount - 1, anchor + PRELOAD_DOWN_COUNT);
            return new int[]{start, end};
        } else {
            int end = anchor - 1;
            if (end < 0) return new int[]{-1, -1};
            int start = Math.max(0, anchor - PRELOAD_UP_COUNT);
            return new int[]{start, end};
        }
    }

    static boolean markUrlPreloaded(String url) {
        if (url == null || url.isEmpty()) return false;
        synchronized (PRELOADED_URLS) {
            if (PRELOADED_URLS.containsKey(url)) return false;
            PRELOADED_URLS.put(url, Boolean.TRUE);
            return true;
        }
    }

    private static int findAnchor(Object lm, int[] buf, boolean lastVisible) {
        try {
            Method m = lastVisible ? sSglmLastVisible : sSglmFirstVisible;
            if (m == null) {
                Class<?> sglmCls = getSglmClass();
                m = sglmCls.getMethod(lastVisible ? "B" : "w", int[].class);
                if (lastVisible) sSglmLastVisible = m;
                else sSglmFirstVisible = m;
            }
            int[] out = (int[]) m.invoke(lm, (Object) buf);
            if (out == null || out.length == 0) return -1;
            int best = lastVisible ? -1 : Integer.MAX_VALUE;
            for (int pos : out) {
                if (pos < 0) continue;
                if (lastVisible) {
                    if (pos > best) best = pos;
                } else {
                    if (pos < best) best = pos;
                }
            }
            return best == Integer.MAX_VALUE ? -1 : best;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static int[] computePreloadMaxBounds(Object recyclerView) {
        int width = 1080;
        int height = 1920;
        if (recyclerView instanceof View) {
            DisplayMetrics dm = ((View) recyclerView).getResources().getDisplayMetrics();
            if (dm != null && dm.widthPixels > 0) {
                width = dm.widthPixels;
                height = dm.heightPixels > 0 ? dm.heightPixels : width * 2;
            }
        }
        int cap = Math.max(480, Math.min(MAX_PRELOAD_HEIGHT_PX, height));
        return new int[]{width, cap};
    }

    static boolean shouldPrepareBitmap(int width, int height) {
        return width > 0 && height > 0
                && width <= MAX_PREPARE_DIM && height <= MAX_PREPARE_DIM
                && ((long) width * (long) height) <= MAX_PREPARE_PIXELS;
    }

    public static void prepareDecodedBitmap(Bitmap bitmap) {
        if (!isEnabled() || bitmap == null || bitmap.isRecycled()) return;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return;
        if (!shouldPrepareBitmap(bitmap.getWidth(), bitmap.getHeight())) return;
        try {
            bitmap.prepareToDraw();
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------
    // Native BitmapFactory inScaled downscaling (Le5/a;.a)
    // ------------------------------------------------------------------

    static boolean applyInScaledDownscale(BitmapFactory.Options opts, int srcW, int srcH, int rotation,
                                          int targetW, int targetH, boolean cropScaleType) {
        if (opts == null || srcW <= 0 || srcH <= 0 || targetW <= 0 || targetH <= 0) {
            return false;
        }
        int effW = srcW;
        int effH = srcH;
        if (rotation % 180 != 0) {
            effW = srcH;
            effH = srcW;
        }
        int sample = Math.max(1, opts.inSampleSize);
        int subW = Math.max(1, effW / sample);
        int subH = Math.max(1, effH / sample);
        float scaleW = (float) targetW / (float) subW;
        float scaleH = (float) targetH / (float) subH;
        float scale = cropScaleType ? Math.max(scaleW, scaleH) : Math.min(scaleW, scaleH);
        if (scale < IN_SCALED_MIN_RATIO || scale >= IN_SCALED_MAX_RATIO) {
            return false;
        }
        if (Math.abs(targetW - subW * scale) <= 0.5f && targetW < subW) {
            opts.inScaled = true;
            opts.inDensity = subW;
            opts.inTargetDensity = targetW;
        } else if (Math.abs(targetH - subH * scale) <= 0.5f && targetH < subH) {
            opts.inScaled = true;
            opts.inDensity = subH;
            opts.inTargetDensity = targetH;
        } else {
            int targetD = Math.max(1, Math.round(scale * 1000f));
            if (targetD >= 1000) return false;
            opts.inScaled = true;
            opts.inDensity = 1000;
            opts.inTargetDensity = targetD;
        }
        return true;
    }

    public static void configureDecodeOptions(BitmapFactory.Options opts, Object imageFileInfo, Object decodingInfo) {
        if (!isEnabled() || opts == null || imageFileInfo == null || decodingInfo == null) return;
        try {
            Method scaleTypeM = sDecodeInfoScaleType;
            if (scaleTypeM == null || scaleTypeM.getDeclaringClass() != decodingInfo.getClass()) {
                scaleTypeM = decodingInfo.getClass().getMethod("h");
                sDecodeInfoScaleType = scaleTypeM;
            }
            Object scaleType = scaleTypeM.invoke(decodingInfo);
            if (scaleType instanceof Enum) {
                int ord = ((Enum<?>) scaleType).ordinal();
                String name = ((Enum<?>) scaleType).name();
                if (ord == 0 || ord == 1 || "NONE".equals(name) || "NONE_SAFE".equals(name)) {
                    return;
                }
            }

            Field sizeField = sImageFileInfoSizeField;
            if (sizeField == null || sizeField.getDeclaringClass() != imageFileInfo.getClass()) {
                sizeField = imageFileInfo.getClass().getDeclaredField("a");
                sizeField.setAccessible(true);
                sImageFileInfoSizeField = sizeField;
            }
            Object srcSize = sizeField.get(imageFileInfo);
            if (srcSize == null) return;

            Method widthM = sImageSizeWidth;
            Method heightM = sImageSizeHeight;
            if (widthM == null || heightM == null || widthM.getDeclaringClass() != srcSize.getClass()) {
                widthM = srcSize.getClass().getMethod("b");
                heightM = srcSize.getClass().getMethod("a");
                sImageSizeWidth = widthM;
                sImageSizeHeight = heightM;
            }
            int srcW = (Integer) widthM.invoke(srcSize);
            int srcH = (Integer) heightM.invoke(srcSize);

            int rotation = 0;
            Field exifField = sImageFileInfoExifField;
            if (exifField == null || exifField.getDeclaringClass() != imageFileInfo.getClass()) {
                exifField = imageFileInfo.getClass().getDeclaredField("b");
                exifField.setAccessible(true);
                sImageFileInfoExifField = exifField;
            }
            Object exif = exifField.get(imageFileInfo);
            if (exif != null) {
                Field rotField = sExifRotationField;
                if (rotField == null || rotField.getDeclaringClass() != exif.getClass()) {
                    rotField = exif.getClass().getDeclaredField("a");
                    rotField.setAccessible(true);
                    sExifRotationField = rotField;
                }
                rotation = rotField.getInt(exif);
            }

            Method targetSizeM = sDecodeInfoTargetSize;
            if (targetSizeM == null || targetSizeM.getDeclaringClass() != decodingInfo.getClass()) {
                targetSizeM = decodingInfo.getClass().getMethod("j");
                sDecodeInfoTargetSize = targetSizeM;
            }
            Object targetSize = targetSizeM.invoke(decodingInfo);
            if (targetSize == null) return;
            int targetW = (Integer) widthM.invoke(targetSize);
            int targetH = (Integer) heightM.invoke(targetSize);

            boolean crop = false;
            Method viewScaleM = sDecodeInfoViewScaleType;
            if (viewScaleM == null || viewScaleM.getDeclaringClass() != decodingInfo.getClass()) {
                viewScaleM = decodingInfo.getClass().getMethod("k");
                sDecodeInfoViewScaleType = viewScaleM;
            }
            Object viewScale = viewScaleM.invoke(decodingInfo);
            if (viewScale instanceof Enum) {
                crop = "CROP".equals(((Enum<?>) viewScale).name());
            }

            applyInScaledDownscale(opts, srcW, srcH, rotation, targetW, targetH, crop);
        } catch (Throwable ignored) {
        }
    }

    static boolean isTallPreloadSkipped(int columnWidth, int srcWidth, int srcHeight, int maxPreloadHeight) {
        if (columnWidth <= 0 || srcWidth <= 0 || srcHeight <= 0 || maxPreloadHeight <= 0) {
            return false;
        }
        long rawHeight = (long) (((double) srcHeight / (double) srcWidth) * (double) columnWidth);
        return rawHeight > maxPreloadHeight;
    }

    /** Computes feed card {@code [width, height]} matching {@code Ljc/d;.M()}. */
    static int[] computeCardDimensions(int columnWidth, int srcWidth, int srcHeight, boolean is16x9, int maxHeight) {
        int w = columnWidth > 0 ? columnWidth : 1080;
        int h;
        if (srcWidth > 0 && srcHeight > 0) {
            h = (int) (((double) srcHeight / (double) srcWidth) * (double) w);
        } else if (is16x9) {
            h = (int) ((w * 9f) / 16f);
        } else {
            h = w;
        }
        int cap = maxHeight > 0 ? maxHeight : MAX_PRELOAD_HEIGHT_PX;
        if (h < 1) h = 1;
        if (h > cap) h = cap;
        return new int[]{w, h};
    }

    private static void preloadItem(Object dataSource, int index, int columnWidth, int maxHeight,
                                    boolean is16x9, boolean showNsfw) {
        try {
            Object item = getDataItem(dataSource, index);
            if (item == null) return;
            Class<?> subCls = getSubmissionClass();
            if (subCls == null || !subCls.isInstance(item)) return;

            if (!showNsfw && isSubmissionNsfw(item)) return;

            String url = resolvePreviewUrl(item);
            if (url == null || url.isEmpty()) return;

            int[] dims = computePreloadSizeForSubmission(item, columnWidth, maxHeight, is16x9);
            if (dims == null) return;
            if (!markUrlPreloaded(url)) return;

            dispatchUilPreload(url, dims[0], dims[1]);
        } catch (Throwable ignored) {
        }
    }

    private static int[] computePreloadSizeForSubmission(Object submission, int columnWidth,
                                                         int maxHeight, boolean is16x9) {
        int srcW = 0;
        int srcH = 0;
        try {
            Method c0 = sSubmissionThumbnails;
            if (c0 == null) {
                c0 = getSubmissionClass().getMethod("c0");
                sSubmissionThumbnails = c0;
            }
            Object thumbs = c0.invoke(submission);
            if (thumbs != null) {
                Method r = sThumbnailsSource;
                if (r == null) {
                    r = thumbs.getClass().getMethod("r");
                    sThumbnailsSource = r;
                }
                Object src = r.invoke(thumbs);
                if (src != null) {
                    Method a = sThumbSrcHeight;
                    Method c = sThumbSrcWidth;
                    if (a == null || c == null) {
                        a = src.getClass().getMethod("a");
                        c = src.getClass().getMethod("c");
                        sThumbSrcHeight = a;
                        sThumbSrcWidth = c;
                    }
                    Object hv = a.invoke(src);
                    Object wv = c.invoke(src);
                    if (hv instanceof Integer) srcH = (Integer) hv;
                    if (wv instanceof Integer) srcW = (Integer) wv;
                }
            }
        } catch (Throwable ignored) {
        }
        if (isTallPreloadSkipped(columnWidth, srcW, srcH, maxHeight)) {
            return null;
        }
        return computeCardDimensions(columnWidth, srcW, srcH, is16x9, maxHeight);
    }

    private static Object getHomeFeedType() {
        Object cached = sHomeFeedType;
        if (cached != null) return cached;
        try {
            Class<?> jcl = Class.forName("jc.l");
            Field f = jcl.getField("e");
            cached = f.get(null);
            sHomeFeedType = cached;
            return cached;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int resolveFeedColumnWidth(int fallbackWidth) {
        try {
            Object feedType = getHomeFeedType();
            if (feedType == null) return fallbackWidth;
            Method m = sFeedColumnWidth;
            if (m == null) {
                Class<?> n0 = Class.forName("zd.n0");
                m = n0.getMethod("j", Class.forName("jc.l"));
                sFeedColumnWidth = m;
            }
            Object val = m.invoke(null, feedType);
            if (val instanceof Integer && (Integer) val > 0) {
                return (Integer) val;
            }
        } catch (Throwable ignored) {
        }
        return fallbackWidth;
    }

    private static boolean isFeedImageStyle16x9() {
        try {
            Object feedType = getHomeFeedType();
            if (feedType == null) return false;
            Method m = sFeedImageStyle;
            if (m == null) {
                Class<?> udb = Class.forName("ud.b");
                m = udb.getMethod("a", Class.forName("jc.l"));
                sFeedImageStyle = m;
            }
            Object style = m.invoke(null, feedType);
            return style instanceof Enum && "_16_IS_TO_9".equals(((Enum<?>) style).name());
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean shouldPreloadNsfw() {
        try {
            Method m = sShowNsfwPreviews;
            if (m == null) {
                Class<?> udb = Class.forName("ud.b");
                m = udb.getMethod("p");
                sShowNsfwPreviews = m;
            }
            Object val = m.invoke(null);
            return val instanceof Boolean && (Boolean) val;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isSubmissionNsfw(Object submission) {
        try {
            Method m = sSubmissionIsNsfw;
            if (m == null) {
                m = getSubmissionClass().getMethod("i0");
                sSubmissionIsNsfw = m;
            }
            Object val = m.invoke(submission);
            return Boolean.TRUE.equals(val);
        } catch (Throwable ignored) {
            return false;
        }
    }

    // ------------------------------------------------------------------
    // O(1) fuzzy same-URL RAM cache lookup (La5/a;) & sync display (Lz9/h;.d)
    // ------------------------------------------------------------------

    static String extractUrlPrefix(String cacheKey) {
        if (cacheKey == null) return null;
        int idx = cacheKey.lastIndexOf('_');
        if (idx <= 0 || idx >= cacheKey.length() - 1) return null;
        if (parseKeyDimensions(cacheKey) == null) return null;
        return cacheKey.substring(0, idx + 1);
    }

    static int[] parseKeyDimensions(String cacheKey) {
        if (cacheKey == null) return null;
        int idx = cacheKey.lastIndexOf('_');
        if (idx <= 0 || idx >= cacheKey.length() - 1) return null;
        int xIdx = cacheKey.indexOf('x', idx + 1);
        if (xIdx <= idx + 1 || xIdx >= cacheKey.length() - 1) return null;
        try {
            int w = Integer.parseInt(cacheKey.substring(idx + 1, xIdx));
            int h = Integer.parseInt(cacheKey.substring(xIdx + 1));
            if (w < 0 || h < 0) return null;
            return new int[]{w, h};
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    static boolean isAdequateBitmapSize(int bmpW, int bmpH, int reqW, int reqH) {
        if (bmpW <= 0 || bmpH <= 0) return false;
        if (reqW <= 0 && reqH <= 0) return true;
        if (reqW > 0 && bmpW < (reqW * 3) / 4) return false;
        if (reqH > 0 && bmpH < (reqH * 3) / 4) return false;
        return true;
    }

    public static void onMemoryCachePut(String key) {
        if (!isEnabled() || key == null) return;
        String prefix = extractUrlPrefix(key);
        if (prefix == null) return;
        if (URL_TO_CACHE_KEY.size() >= MAX_URL_KEY_INDEX) {
            URL_TO_CACHE_KEY.clear();
        }
        URL_TO_CACHE_KEY.put(prefix, key);
    }

    public static void onMemoryCacheClear() {
        URL_TO_CACHE_KEY.clear();
    }

    static String lookupFuzzyCandidateKey(String requestedKey) {
        String prefix = extractUrlPrefix(requestedKey);
        if (prefix == null) return null;
        String candidate = URL_TO_CACHE_KEY.get(prefix);
        if (candidate == null || candidate.equals(requestedKey)) return null;
        return candidate;
    }

    public static Bitmap resolveCachedBitmap(Object fuzzyCache, String requestedKey, Bitmap exactHit) {
        if ((exactHit != null && !exactHit.isRecycled()) || !isEnabled()
                || fuzzyCache == null || requestedKey == null) {
            return exactHit;
        }
        String prefix = extractUrlPrefix(requestedKey);
        if (prefix == null) return null;
        String candidateKey = URL_TO_CACHE_KEY.get(prefix);
        if (candidateKey == null || candidateKey.equals(requestedKey)) return null;
        try {
            Object inner = readFuzzyInnerCache(fuzzyCache);
            if (inner == null) return null;
            Bitmap cand = invokeMemCacheGet(inner, candidateKey);
            if (cand == null || cand.isRecycled()) {
                URL_TO_CACHE_KEY.remove(prefix, candidateKey);
                return null;
            }
            int[] req = parseKeyDimensions(requestedKey);
            if (req != null && !isAdequateBitmapSize(cand.getWidth(), cand.getHeight(), req[0], req[1])) {
                return null;
            }
            return cand;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static boolean tryDisplayFromMemoryCache(ImageView iv, String url, Object listener, boolean flag) {
        if (!isEnabled() || iv == null || url == null || url.isEmpty()) return false;
        if (listener != null && !"z9.c$a".equals(listener.getClass().getName())) return false;
        int w = iv.getWidth();
        int h = iv.getHeight();
        if (w <= 0 || h <= 0) {
            ViewGroup.LayoutParams lp = iv.getLayoutParams();
            if (lp != null) {
                if (w <= 0 && lp.width > 0) w = lp.width;
                if (h <= 0 && lp.height > 0) h = lp.height;
            }
        }
        if (w <= 0 && h <= 0) return false;
        try {
            Object memCache = getUilMemoryCache();
            if (memCache == null) return false;
            Bitmap bmp = invokeMemCacheGet(memCache, url + "_" + w + "x" + h);
            if (bmp == null || bmp.isRecycled()) return false;
            if (!isAdequateBitmapSize(bmp.getWidth(), bmp.getHeight(), w, h)) return false;
            iv.setImageBitmap(bmp);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Object getUilMemoryCache() {
        try {
            Method getLoader = sPaCGetLoader;
            if (getLoader == null) {
                Class<?> paC = Class.forName("pa.c");
                getLoader = paC.getMethod("f");
                sPaCGetLoader = getLoader;
            }
            Object loader = getLoader.invoke(null);
            if (loader == null) return null;
            Field cfgField = sLoaderConfigField;
            if (cfgField == null) {
                cfgField = loader.getClass().getDeclaredField("a");
                cfgField.setAccessible(true);
                sLoaderConfigField = cfgField;
            }
            Object cfg = cfgField.get(loader);
            if (cfg == null) return null;
            Field memField = sConfigMemCacheField;
            if (memField == null) {
                memField = cfg.getClass().getDeclaredField("m");
                memField.setAccessible(true);
                sConfigMemCacheField = memField;
            }
            return memField.get(cfg);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object readFuzzyInnerCache(Object fuzzyCache) throws Exception {
        Field f = sFuzzyInnerCacheField;
        if (f == null) {
            f = fuzzyCache.getClass().getDeclaredField("a");
            f.setAccessible(true);
            sFuzzyInnerCacheField = f;
        }
        return f.get(fuzzyCache);
    }

    private static Bitmap invokeMemCacheGet(Object cache, String key) throws Exception {
        Method m = sMemCacheGet;
        if (m == null) {
            m = cache.getClass().getMethod("a", String.class);
            sMemCacheGet = m;
        }
        Object val = m.invoke(cache, key);
        return val instanceof Bitmap ? (Bitmap) val : null;
    }

    private static String resolvePreviewUrl(Object submission) {
        try {
            Method m = sSubmissionPreviewUrl;
            if (m == null) {
                Class<?> jcd = Class.forName("jc.d");
                m = jcd.getMethod("n0", getSubmissionClass());
                sSubmissionPreviewUrl = m;
            }
            Object raw = m.invoke(null, submission);
            if (!(raw instanceof String) || ((String) raw).isEmpty()) return null;
            String url = (String) raw;
            try {
                Method getCache = sUrlCacheGet;
                if (getCache == null) {
                    Class<?> zdj = Class.forName("zd.j");
                    getCache = zdj.getMethod("c");
                    sUrlCacheGet = getCache;
                }
                Object cache = getCache.invoke(null);
                if (cache != null) {
                    Method tx = sUrlCacheTransform;
                    if (tx == null) {
                        tx = cache.getClass().getMethod("e", String.class);
                        sUrlCacheTransform = tx;
                    }
                    Object transformed = tx.invoke(cache, url);
                    if (transformed instanceof String && !((String) transformed).isEmpty()) {
                        return (String) transformed;
                    }
                }
            } catch (Throwable ignored) {
            }
            return url;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void dispatchUilPreload(String url, int width, int height) {
        try {
            Method getLoader = sPaCGetLoader;
            Method getOpts = sPaCGetOptions;
            if (getLoader == null || getOpts == null) {
                Class<?> paC = Class.forName("pa.c");
                getLoader = paC.getMethod("f");
                getOpts = paC.getMethod("e");
                sPaCGetLoader = getLoader;
                sPaCGetOptions = getOpts;
            }
            Object loader = getLoader.invoke(null);
            Object opts = getOpts.invoke(null);
            if (loader == null) return;

            Constructor<?> sizeCtor = sImageSizeCtor;
            if (sizeCtor == null) {
                Class<?> c5e = Class.forName("c5.e");
                sizeCtor = c5e.getConstructor(int.class, int.class);
                sImageSizeCtor = sizeCtor;
            }
            Object size = sizeCtor.newInstance(width, height);

            Method load = sLoaderLoadImage;
            if (load == null) {
                Class<?> c5e = Class.forName("c5.e");
                Class<?> b5c = Class.forName("b5.c");
                Class<?> i5a = Class.forName("i5.a");
                Class<?> i5b = Class.forName("i5.b");
                load = loader.getClass().getMethod("m", String.class, c5e, b5c, i5a, i5b);
                sLoaderLoadImage = load;
            }
            load.invoke(loader, url, size, opts, null, null);
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------
    // RecyclerView caching, pooling, prefetch, gap strategy & pre-warming
    // ------------------------------------------------------------------

    public static void tuneFeedRecyclerView(Object recyclerView) {
        if (!isEnabled() || recyclerView == null) return;
        tuneRecyclerView(recyclerView, FEED_ITEM_CACHE_SIZE, FEED_VIEW_TYPES, FEED_POOL_MAX, true);
        schedulePrewarmIfNeeded(recyclerView);
    }

    public static void tuneCommentRecyclerView(Object recyclerView) {
        if (!isEnabled() || recyclerView == null) return;
        tuneRecyclerView(recyclerView, COMMENT_ITEM_CACHE_SIZE, COMMENT_VIEW_TYPES, COMMENT_POOL_MAX, false);
    }

    private static void tuneRecyclerView(Object rv, int cacheSize, int[] viewTypes, int maxPerType, boolean disableSingleSpanGap) {
        try {
            setItemViewCacheSize(rv, cacheSize);
            Object pool = getRecycledViewPool(rv);
            if (pool != null) {
                Method setMax = sPoolSetMax;
                if (setMax == null) {
                    setMax = pool.getClass().getMethod("m", int.class, int.class);
                    sPoolSetMax = setMax;
                }
                for (int type : viewTypes) {
                    setMax.invoke(pool, type, maxPerType);
                }
            }
            Object lm = getLayoutManager(rv);
            if (lm != null) {
                enableItemPrefetch(lm);
                if (disableSingleSpanGap) {
                    disableGapHandlingForSingleSpan(lm);
                }
            }
            Object animator = getItemAnimator(rv);
            if (animator != null) {
                disableChangeAnimations(animator);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void schedulePrewarmIfNeeded(Object rv) {
        try {
            Object adapter = getAdapter(rv);
            if (adapter == null) return;
            if (!"x8.i".equals(adapter.getClass().getName())) return;
            FeedScrollState state = stateFor(rv);
            if (state.prewarmed) return;
            state.prewarmed = true;

            final WeakReference<Object> rvRef = new WeakReference<>(rv);
            final WeakReference<Object> adapterRef = new WeakReference<>(adapter);
            final int[] remaining = {PREWARM_SUBMISSION_COUNT};
            Looper.myQueue().addIdleHandler(() -> {
                if (!isEnabled() || remaining[0] <= 0) return false;
                Object r = rvRef.get();
                Object a = adapterRef.get();
                if (r == null || a == null) return false;
                if (r instanceof View && !((View) r).isAttachedToWindow()) return false;
                try {
                    if (getAdapter(r) != a) return false;
                    Object pool = getRecycledViewPool(r);
                    if (pool == null) return false;
                    Method create = sAdapterCreateViewHolder;
                    if (create == null) {
                        create = a.getClass().getMethod("createViewHolder", android.view.ViewGroup.class, int.class);
                        sAdapterCreateViewHolder = create;
                    }
                    Method put = sPoolPut;
                    if (put == null) {
                        Class<?> vhCls = Class.forName("androidx.recyclerview.widget.RecyclerView$c0");
                        put = pool.getClass().getMethod("k", vhCls);
                        sPoolPut = put;
                    }
                    Object vh = create.invoke(a, r, VIEW_TYPE_SUBMISSION);
                    if (vh != null) {
                        put.invoke(pool, vh);
                    }
                    remaining[0]--;
                    return remaining[0] > 0;
                } catch (Throwable ignored) {
                    return false;
                }
            });
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------
    // 120 Hz high refresh rate window hint
    // ------------------------------------------------------------------

    public static void applyHighRefreshRate(Activity activity) {
        if (activity == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return;
        try {
            Window window = activity.getWindow();
            if (window == null) return;
            WindowManager.LayoutParams lp = window.getAttributes();
            if (lp == null) return;

            if (!isEnabled(activity)) {
                if (lp.preferredDisplayModeId != 0 || lp.preferredRefreshRate != 0f) {
                    lp.preferredDisplayModeId = 0;
                    lp.preferredRefreshRate = 0f;
                    window.setAttributes(lp);
                }
                return;
            }

            Display display = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                    ? activity.getDisplay()
                    : activity.getWindowManager() != null ? activity.getWindowManager().getDefaultDisplay() : null;
            if (display == null) return;
            Display.Mode current = display.getMode();
            Display.Mode[] modes = display.getSupportedModes();
            if (current == null || modes == null || modes.length == 0) return;

            Display.Mode best = current;
            int w = current.getPhysicalWidth();
            int h = current.getPhysicalHeight();
            float bestRate = current.getRefreshRate();
            for (Display.Mode mode : modes) {
                if (mode != null && mode.getPhysicalWidth() == w && mode.getPhysicalHeight() == h) {
                    float rate = mode.getRefreshRate();
                    if (rate > bestRate + 0.1f) {
                        bestRate = rate;
                        best = mode;
                    }
                }
            }

            if (bestRate > 60.5f && (lp.preferredDisplayModeId != best.getModeId()
                    || Math.abs(lp.preferredRefreshRate - bestRate) > 0.1f)) {
                lp.preferredDisplayModeId = best.getModeId();
                lp.preferredRefreshRate = bestRate;
                window.setAttributes(lp);
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private static FeedScrollState stateFor(Object recyclerView) {
        synchronized (FEED_STATES) {
            FeedScrollState state = FEED_STATES.get(recyclerView);
            if (state == null) {
                state = new FeedScrollState();
                FEED_STATES.put(recyclerView, state);
            }
            return state;
        }
    }

    private static Object readField(Object target, String name, boolean isData) {
        if (target == null) return null;
        try {
            Field f = isData ? sListenerDataField : sListenerHostField;
            if (f == null) {
                f = target.getClass().getDeclaredField(name);
                f.setAccessible(true);
                if (isData) sListenerDataField = f;
                else sListenerHostField = f;
            }
            return f.get(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object readHostHandler(Object host) {
        try {
            Field f = sHostHandlerField;
            if (f == null) {
                f = host.getClass().getDeclaredField("b");
                f.setAccessible(true);
                sHostHandlerField = f;
            }
            return f.get(host);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Class<?> getSglmClass() {
        if (sSglmClass != null) return sSglmClass;
        if (sReflectInitFailed) return null;
        try {
            sSglmClass = Class.forName("androidx.recyclerview.widget.StaggeredGridLayoutManager");
            return sSglmClass;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Class<?> getSubmissionClass() {
        if (sSubmissionClass != null) return sSubmissionClass;
        try {
            sSubmissionClass = Class.forName("net.dean.jraw.models.Submission");
            return sSubmissionClass;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int readSpanCount(Object lm) {
        try {
            Class<?> sglmCls = getSglmClass();
            if (sglmCls != null) {
                if (!sglmCls.isInstance(lm)) return 0;
                Method m = sSglmSpanCount;
                if (m == null) {
                    m = sglmCls.getMethod("O");
                    sSglmSpanCount = m;
                }
                Object val = m.invoke(lm);
                return val instanceof Integer ? (Integer) val : 0;
            }
            Method m = lm.getClass().getMethod("O");
            Object val = m.invoke(lm);
            return val instanceof Integer ? (Integer) val : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static void disableGapHandlingForSingleSpan(Object lm) {
        try {
            Class<?> sglmCls = getSglmClass();
            if (sglmCls == null || !sglmCls.isInstance(lm)) return;
            if (readSpanCount(lm) != 1) return;
            Field f = sGapStrategyField;
            if (f == null) {
                f = sglmCls.getDeclaredField("o");
                f.setAccessible(true);
                sGapStrategyField = f;
            }
            f.setInt(lm, 0);
        } catch (Throwable ignored) {
        }
    }

    private static void disableChangeAnimations(Object animator) {
        try {
            Class<?> cls = sSimpleAnimatorClass;
            if (cls == null) {
                cls = Class.forName("androidx.recyclerview.widget.u");
                sSimpleAnimatorClass = cls;
            }
            if (!cls.isInstance(animator)) return;
            Field f = sChangeAnimField;
            if (f == null) {
                f = cls.getDeclaredField("g");
                f.setAccessible(true);
                sChangeAnimField = f;
            }
            f.setBoolean(animator, false);
        } catch (Throwable ignored) {
        }
    }

    private static void setItemViewCacheSize(Object rv, int size) {
        try {
            Method m = sRvSetItemCacheSize;
            if (m == null) {
                m = rv.getClass().getMethod("setItemViewCacheSize", int.class);
                sRvSetItemCacheSize = m;
            }
            m.invoke(rv, size);
        } catch (Throwable ignored) {
        }
    }

    private static Object getLayoutManager(Object rv) {
        try {
            Method m = sRvGetLayoutManager;
            if (m == null) {
                m = rv.getClass().getMethod("getLayoutManager");
                sRvGetLayoutManager = m;
            }
            return m.invoke(rv);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object getAdapter(Object rv) {
        try {
            Method m = sRvGetAdapter;
            if (m == null) {
                m = rv.getClass().getMethod("getAdapter");
                sRvGetAdapter = m;
            }
            return m.invoke(rv);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object getRecycledViewPool(Object rv) {
        try {
            Method m = sRvGetPool;
            if (m == null) {
                m = rv.getClass().getMethod("getRecycledViewPool");
                sRvGetPool = m;
            }
            return m.invoke(rv);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object getItemAnimator(Object rv) {
        try {
            Method m = sRvGetItemAnimator;
            if (m == null) {
                m = rv.getClass().getMethod("getItemAnimator");
                sRvGetItemAnimator = m;
            }
            return m.invoke(rv);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int getScrollState(Object rv) {
        try {
            Method m = sRvGetScrollState;
            if (m == null) {
                m = rv.getClass().getMethod("getScrollState");
                sRvGetScrollState = m;
            }
            Object val = m.invoke(rv);
            return val instanceof Integer ? (Integer) val : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static void enableItemPrefetch(Object lm) {
        try {
            Method m = sLmSetPrefetch;
            if (m == null) {
                m = lm.getClass().getMethod("setItemPrefetchEnabled", boolean.class);
                sLmSetPrefetch = m;
            }
            m.invoke(lm, true);
        } catch (Throwable ignored) {
        }
    }

    private static int getAdapterItemCount(Object adapter) {
        try {
            Method m = sAdapterGetItemCount;
            if (m == null) {
                m = adapter.getClass().getMethod("getItemCount");
                sAdapterGetItemCount = m;
            }
            Object val = m.invoke(adapter);
            return val instanceof Integer ? (Integer) val : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static int getDataCount(Object dataSource) {
        try {
            Method m = sDataGetCount;
            if (m == null) {
                m = dataSource.getClass().getMethod("K");
                sDataGetCount = m;
            }
            Object val = m.invoke(dataSource);
            return val instanceof Integer ? (Integer) val : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static Object getDataItem(Object dataSource, int index) {
        try {
            Method m = sDataGetItem;
            if (m == null) {
                m = dataSource.getClass().getMethod("h", int.class);
                sDataGetItem = m;
            }
            return m.invoke(dataSource, index);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
