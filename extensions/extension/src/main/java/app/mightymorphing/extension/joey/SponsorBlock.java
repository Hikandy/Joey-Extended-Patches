package app.mightymorphing.extension.joey;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import javax.net.ssl.HttpsURLConnection;

/**
 * Privacy-preserving SponsorBlock integration for Joey's native YouTube ExoPlayer viewer.
 *
 * Uses 4-char SHA-256 hash prefix lookups against sponsor.ajay.app (never sends full video IDs),
 * caches results (including 404 negative entries) in a bounded 64-entry LRU cache, and drives
 * segment skipping from Joey's existing ExoPlayer progress callback (Lab/c;.O1) with zero
 * custom polling timers.
 */
@SuppressWarnings("unused")
public final class SponsorBlock {
    private static final String PREFS = "mighty_morphing";
    private static final String KEY_ENABLED = "sponsorblock_enabled";
    private static final String KEY_CAT_PREFIX = "sponsorblock_cat_";

    private static final String API_BASE = "https://sponsor.ajay.app/api/skipSegments/";
    private static final String SYNTHETIC_PREFIX = "https://morphe-yt.invalid/";
    private static final String USER_AGENT = "MightyMorphing-Joey/2.1";
    private static final int CONNECT_TIMEOUT_MS = 5000;
    private static final int READ_TIMEOUT_MS = 5000;
    private static final int MAX_RESPONSE_BYTES = 512 * 1024;
    private static final int MAX_CACHE_ENTRIES = 64;
    static final long MIN_SEGMENT_MS = 1000L;
    static final long SKIP_COOLDOWN_MS = 600L;
    static final long MIN_REMAINING_SKIP_MS = 250L;
    private static final int STATE_READY = 3;

    private static final Pattern VIDEO_ID_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{11}$");

    // Canonical category order, default state, display name, and toast label.
    static final String[] CATEGORIES = {
            "sponsor",
            "selfpromo",
            "intro",
            "outro",
            "interaction",
    };
    private static final boolean[] CATEGORY_DEFAULTS = {
            true,   // sponsor
            true,   // selfpromo
            false,  // intro
            false,  // outro
            true,   // interaction
    };
    private static final String[] CATEGORY_LABELS = {
            "Sponsor",
            "Self-promotion",
            "Intro",
            "Outro",
            "Interaction reminder",
    };
    private static final String[] CATEGORY_TOASTS = {
            "Skipped sponsor",
            "Skipped self-promo",
            "Skipped intro",
            "Skipped outro",
            "Skipped interaction reminder",
    };

    private static final Object PREFS_LOCK = new Object();
    private static volatile boolean sPrefsWatched;
    private static volatile Boolean sEnabled;
    private static volatile int sCategoryMask = -1;
    private static final SharedPreferences.OnSharedPreferenceChangeListener PREFS_WATCH =
            (sp, key) -> {
                if (key == null || KEY_ENABLED.equals(key) || key.startsWith(KEY_CAT_PREFIX)) {
                    sEnabled = null;
                    sCategoryMask = -1;
                }
            };

    private static final Object CACHE_LOCK = new Object();
    private static final Map<String, List<Segment>> CACHE =
            new LinkedHashMap<String, List<Segment>>(MAX_CACHE_ENTRIES, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, List<Segment>> eldest) {
                    return size() > MAX_CACHE_ENTRIES;
                }
            };
    private static final Set<String> IN_FLIGHT = new HashSet<>();

    private static final Map<Object, Session> CONTROLLERS = new WeakHashMap<>();

    private static volatile ThreadPoolExecutor sExecutor;
    private static volatile Handler sMainHandler;

    // Cached reflection handles for Joey's ExoPlayer controller (Lab/c;) and SimpleExoPlayer.
    private static volatile boolean sExoResolved;
    private static Field fExoUri;
    private static Field fExoPlayer;
    private static Field fExoView;

    private static volatile boolean sPlayerResolved;
    private static Method mGetCurrentPosition;
    private static Method mGetDuration;
    private static Method mGetPlaybackState;
    private static Method mSeekTo;

    private static volatile Context sAppContext;

    private SponsorBlock() {
    }

    static final class Segment {
        final long startMs;
        final long endMs;
        final String category;
        final String uuid;

        Segment(long startMs, long endMs, String category, String uuid) {
            this.startMs = startMs;
            this.endMs = endMs;
            this.category = category;
            this.uuid = uuid != null ? uuid : "";
        }

        String key() {
            return startMs + "-" + endMs;
        }

        @Override
        public String toString() {
            return category + "[" + startMs + "," + endMs + ")";
        }
    }

    static final class SkipState {
        final Set<String> skippedKeys = new HashSet<>();
        long lastSkipWallMs;
        long lastSkipEndMs = -1L;

        void reset() {
            skippedKeys.clear();
            lastSkipWallMs = 0L;
            lastSkipEndMs = -1L;
        }
    }

    private static final class Session {
        String videoId;
        String cacheKey;
        int categoryMask;
        boolean playWhenReady;
        int playbackState;
        volatile boolean fetchDispatched;
        volatile List<Segment> segments;
        final SkipState skipState = new SkipState();

        void bind(String newVideoId, String newCacheKey, int newMask) {
            this.videoId = newVideoId;
            this.cacheKey = newCacheKey;
            this.categoryMask = newMask;
            this.fetchDispatched = false;
            this.segments = null;
            this.skipState.reset();
        }
    }

    // -------------------------------------------------------------------------
    // Public settings API (used by MorpheSettingsActivity)
    // -------------------------------------------------------------------------

    public static boolean enabled(Context context) {
        Boolean cached = sEnabled;
        if (cached != null) return cached;
        if (context == null) return true;
        try {
            SharedPreferences sp = prefs(context);
            boolean val = sp.getBoolean(KEY_ENABLED, true);
            sEnabled = val;
            return val;
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static void saveEnabled(Context context, boolean value) {
        sEnabled = value;
        if (context == null) return;
        try {
            prefs(context).edit().putBoolean(KEY_ENABLED, value).apply();
        } catch (Throwable ignored) {
        }
    }

    public static boolean isCategoryEnabled(Context context, String category) {
        int idx = categoryIndex(category);
        if (idx < 0) return false;
        int mask = categoryMask(context);
        return (mask & (1 << idx)) != 0;
    }

    public static void saveCategoryEnabled(Context context, String category, boolean value) {
        int idx = categoryIndex(category);
        if (idx < 0) return;
        int mask = categoryMask(context);
        int bit = 1 << idx;
        sCategoryMask = value ? (mask | bit) : (mask & ~bit);
        if (context == null) return;
        try {
            prefs(context).edit().putBoolean(KEY_CAT_PREFIX + CATEGORIES[idx], value).apply();
        } catch (Throwable ignored) {
        }
    }

    public static String[] categoryKeys() {
        return CATEGORIES.clone();
    }

    public static String enabledCategoriesSummary(Context context) {
        int mask = categoryMask(context);
        List<String> on = new ArrayList<>();
        for (int i = 0; i < CATEGORIES.length; i++) {
            if ((mask & (1 << i)) != 0) {
                on.add(CATEGORY_LABELS[i]);
            }
        }
        if (on.isEmpty()) return "None enabled";
        if (on.size() == CATEGORIES.length) return "All " + CATEGORIES.length + " categories";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < on.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(on.get(i));
        }
        return sb.toString();
    }

    public static void showCategoryDialog(Activity activity) {
        if (activity == null) return;
        try {
            float density = activity.getResources().getDisplayMetrics().density;
            LinearLayout page = MorpheDialog.page(
                    activity,
                    "SponsorBlock categories",
                    "Choose which YouTube segments to auto-skip. Lookup uses only a 4-character SHA-256 hash prefix.");

            LinearLayout list = new LinearLayout(activity);
            list.setOrientation(LinearLayout.VERTICAL);
            CheckBox[] boxes = new CheckBox[CATEGORIES.length];
            int currentMask = categoryMask(activity);
            for (int i = 0; i < CATEGORIES.length; i++) {
                boolean checked = (currentMask & (1 << i)) != 0;
                CheckBox box = MorpheDialog.check(activity, CATEGORY_LABELS[i], checked, null);
                box.setPadding(box.getPaddingLeft(), Math.round(6 * density),
                        box.getPaddingRight(), Math.round(6 * density));
                boxes[i] = box;
                list.addView(box);
            }
            page.addView(MorpheDialog.scroller(activity, list));

            AlertDialog[] holder = new AlertDialog[1];
            TextView cancel = MorpheDialog.action(activity, "Cancel", MorpheDialog.SUB);
            cancel.setOnClickListener(v -> {
                if (holder[0] != null) holder[0].dismiss();
            });
            TextView save = MorpheDialog.action(activity, "Save", MorpheDialog.GOLD);
            save.setOnClickListener(v -> {
                try {
                    SharedPreferences.Editor editor = prefs(activity).edit();
                    int newMask = 0;
                    for (int i = 0; i < CATEGORIES.length; i++) {
                        boolean on = boxes[i].isChecked();
                        if (on) newMask |= (1 << i);
                        editor.putBoolean(KEY_CAT_PREFIX + CATEGORIES[i], on);
                    }
                    sCategoryMask = newMask;
                    editor.apply();
                } catch (Throwable ignored) {
                }
                if (holder[0] != null) holder[0].dismiss();
            });
            page.addView(MorpheDialog.actions(activity, cancel, save));
            holder[0] = MorpheDialog.show(activity, page);
        } catch (Throwable ignored) {
        }
    }

    private static SharedPreferences prefs(Context context) {
        Context app = context.getApplicationContext();
        if (app == null) app = context;
        sAppContext = app;
        SharedPreferences sp = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (!sPrefsWatched) {
            synchronized (PREFS_LOCK) {
                if (!sPrefsWatched) {
                    sp.registerOnSharedPreferenceChangeListener(PREFS_WATCH);
                    sPrefsWatched = true;
                }
            }
        }
        return sp;
    }

    private static int categoryMask(Context context) {
        int cached = sCategoryMask;
        if (cached >= 0) return cached;
        int mask = defaultCategoryMask();
        if (context == null) return mask;
        try {
            SharedPreferences sp = prefs(context);
            mask = 0;
            for (int i = 0; i < CATEGORIES.length; i++) {
                if (sp.getBoolean(KEY_CAT_PREFIX + CATEGORIES[i], CATEGORY_DEFAULTS[i])) {
                    mask |= (1 << i);
                }
            }
            sCategoryMask = mask;
        } catch (Throwable ignored) {
        }
        return mask;
    }

    private static int defaultCategoryMask() {
        int mask = 0;
        for (int i = 0; i < CATEGORY_DEFAULTS.length; i++) {
            if (CATEGORY_DEFAULTS[i]) mask |= (1 << i);
        }
        return mask;
    }

    private static int categoryIndex(String category) {
        if (category == null) return -1;
        for (int i = 0; i < CATEGORIES.length; i++) {
            if (CATEGORIES[i].equals(category)) return i;
        }
        return -1;
    }

    static List<String> categoriesFromMask(int mask) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < CATEGORIES.length; i++) {
            if ((mask & (1 << i)) != 0) {
                out.add(CATEGORIES[i]);
            }
        }
        return out;
    }

    static String toastLabel(String category) {
        int idx = categoryIndex(category);
        return idx >= 0 ? CATEGORY_TOASTS[idx] : "Skipped segment";
    }

    // -------------------------------------------------------------------------
    // DEX hook entrypoints (called from Lab/c;)
    // -------------------------------------------------------------------------

    /** Hooked at index 0 of Lab/c;.h0(ZI)V (onPlayerStateChanged). */
    public static void onStateChanged(Object exoController, boolean playWhenReady, int playbackState) {
        if (exoController == null) return;
        try {
            ensureExoFields(exoController.getClass());
            Context ctx = getControllerContext(exoController);
            if (ctx != null && sAppContext == null) {
                sAppContext = ctx.getApplicationContext();
            }
            if (!enabled(ctx)) {
                removeSession(exoController);
                return;
            }
            String videoId = readVideoId(exoController);
            if (videoId == null) {
                removeSession(exoController);
                return;
            }
            int mask = categoryMask(ctx);
            if (mask == 0) {
                removeSession(exoController);
                return;
            }
            Session session = ensureSession(exoController, videoId, mask);
            session.playWhenReady = playWhenReady;
            session.playbackState = playbackState;

            if (playbackState == STATE_READY) {
                List<Segment> cached = getCached(session.cacheKey);
                if (cached != null) {
                    session.segments = cached;
                    if (playWhenReady && !cached.isEmpty()) {
                        checkAndSkip(exoController, session);
                    }
                } else if (!session.fetchDispatched) {
                    session.fetchDispatched = true;
                    fetchSegmentsAsync(exoController, videoId, mask, session.cacheKey);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** Hooked at index 0 of Lab/c;.O1()V (Joey's existing timebar progress updater). */
    public static void onProgress(Object exoController) {
        if (exoController == null) return;
        Boolean en = sEnabled;
        if (en != null && !en) return;
        try {
            ensureExoFields(exoController.getClass());
            Session session;
            synchronized (CONTROLLERS) {
                session = CONTROLLERS.get(exoController);
            }
            if (session == null) {
                // Fast exit for non-YouTube videos when no session exists yet.
                if (en == null) return;
                String vid = readVideoId(exoController);
                if (vid == null) return;
                Context ctx = getControllerContext(exoController);
                int mask = categoryMask(ctx);
                if (mask == 0) return;
                session = ensureSession(exoController, vid, mask);
                List<Segment> cached = getCached(session.cacheKey);
                if (cached != null) {
                    session.segments = cached;
                } else if (!session.fetchDispatched) {
                    session.fetchDispatched = true;
                    fetchSegmentsAsync(exoController, vid, mask, session.cacheKey);
                }
                return;
            }

            // Detect recycled controller switching to a different video.
            String currentVideoId = readVideoId(exoController);
            if (currentVideoId == null) {
                removeSession(exoController);
                return;
            }
            int currentMask = sCategoryMask;
            if (currentMask < 0) {
                currentMask = categoryMask(getControllerContext(exoController));
            }
            if (currentMask == 0) {
                removeSession(exoController);
                return;
            }
            if (!currentVideoId.equals(session.videoId) || currentMask != session.categoryMask) {
                session = ensureSession(exoController, currentVideoId, currentMask);
                List<Segment> cached = getCached(session.cacheKey);
                if (cached != null) {
                    session.segments = cached;
                } else if (!session.fetchDispatched) {
                    session.fetchDispatched = true;
                    fetchSegmentsAsync(exoController, currentVideoId, currentMask, session.cacheKey);
                }
                return;
            }

            if (!session.playWhenReady || session.playbackState != STATE_READY) return;
            List<Segment> segs = session.segments;
            if (segs == null || segs.isEmpty()) return;
            checkAndSkip(exoController, session);
        } catch (Throwable ignored) {
        }
    }

    /** Hooked at index 0 of Lab/c;.i1()V (ExoPlayer release). */
    public static void onRelease(Object exoController) {
        if (exoController == null) return;
        try {
            removeSession(exoController);
        } catch (Throwable ignored) {
        }
    }

    // -------------------------------------------------------------------------
    // Controller & ExoPlayer reflection helpers (cached once)
    // -------------------------------------------------------------------------

    private static void ensureExoFields(Class<?> ctrlClass) throws NoSuchFieldException {
        if (sExoResolved) return;
        synchronized (SponsorBlock.class) {
            if (sExoResolved) return;
            Field uri = findField(ctrlClass, "E");
            Field player = findField(ctrlClass, "j");
            Field view = findField(ctrlClass, "i");
            uri.setAccessible(true);
            player.setAccessible(true);
            view.setAccessible(true);
            fExoUri = uri;
            fExoPlayer = player;
            fExoView = view;
            sExoResolved = true;
        }
    }

    private static Field findField(Class<?> cls, String name) throws NoSuchFieldException {
        Class<?> cur = cls;
        while (cur != null && cur != Object.class) {
            try {
                return cur.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                cur = cur.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name + " on " + cls.getName());
    }

    private static void ensurePlayerMethods(Class<?> playerClass) throws NoSuchMethodException {
        if (sPlayerResolved) return;
        synchronized (SponsorBlock.class) {
            if (sPlayerResolved) return;
            Method pos = playerClass.getMethod("getCurrentPosition");
            Method dur = playerClass.getMethod("getDuration");
            Method state;
            try {
                state = playerClass.getMethod("U");
            } catch (NoSuchMethodException ignored) {
                state = playerClass.getMethod("getPlaybackState");
            }
            Method seek;
            try {
                // Obfuscated BasePlayer.seekTo(long) in Joey's ExoPlayer 2.
                seek = playerClass.getMethod("O", long.class);
            } catch (NoSuchMethodException ignored) {
                seek = playerClass.getMethod("seekTo", long.class);
            }
            mGetCurrentPosition = pos;
            mGetDuration = dur;
            mGetPlaybackState = state;
            mSeekTo = seek;
            sPlayerResolved = true;
        }
    }

    private static Context getControllerContext(Object exoController) {
        try {
            Object viewObj = fExoView.get(exoController);
            if (viewObj instanceof View) {
                return ((View) viewObj).getContext();
            }
        } catch (Throwable ignored) {
        }
        return sAppContext;
    }

    private static String readVideoId(Object exoController) {
        try {
            Object uriObj = fExoUri.get(exoController);
            if (uriObj instanceof Uri) {
                return extractVideoId(uriObj.toString());
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Session ensureSession(Object exoController, String videoId, int mask) {
        String key = buildCacheKey(videoId, mask);
        synchronized (CONTROLLERS) {
            Session session = CONTROLLERS.get(exoController);
            if (session == null) {
                session = new Session();
                session.bind(videoId, key, mask);
                CONTROLLERS.put(exoController, session);
            } else if (!videoId.equals(session.videoId) || mask != session.categoryMask) {
                session.bind(videoId, key, mask);
            }
            return session;
        }
    }

    private static void removeSession(Object exoController) {
        synchronized (CONTROLLERS) {
            CONTROLLERS.remove(exoController);
        }
    }

    private static void checkAndSkip(Object exoController, Session session) {
        try {
            Object player = fExoPlayer.get(exoController);
            if (player == null) return;
            ensurePlayerMethods(player.getClass());

            Object stateObj = mGetPlaybackState.invoke(player);
            if (!(stateObj instanceof Integer) || ((Integer) stateObj) != STATE_READY) return;

            Object posObj = mGetCurrentPosition.invoke(player);
            if (!(posObj instanceof Number)) return;
            long posMs = ((Number) posObj).longValue();

            long durationMs = -1L;
            Object durObj = mGetDuration.invoke(player);
            if (durObj instanceof Number) {
                long d = ((Number) durObj).longValue();
                if (d > 0L && d < 86_400_000L * 30L) durationMs = d;
            }

            long nowWall = System.currentTimeMillis();
            Segment hit = findSkipTarget(session.segments, posMs, durationMs, null, session.skipState, nowWall);
            if (hit == null) return;

            long targetMs = computeSeekTarget(hit, durationMs);
            session.skipState.skippedKeys.add(hit.key());
            session.skipState.lastSkipWallMs = nowWall;
            session.skipState.lastSkipEndMs = targetMs;

            mSeekTo.invoke(player, targetMs);
            showToast(getControllerContext(exoController), toastLabel(hit.category));
        } catch (Throwable ignored) {
        }
    }

    private static void showToast(Context context, String message) {
        if (message == null || message.isEmpty()) return;
        Context app = context != null ? context.getApplicationContext() : sAppContext;
        if (app == null) app = context;
        if (app == null) return;
        final Context toastCtx = app;
        Runnable show = () -> {
            try {
                Toast.makeText(toastCtx, message, Toast.LENGTH_SHORT).show();
            } catch (Throwable ignored) {
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            show.run();
        } else {
            mainHandler().post(show);
        }
    }

    private static Handler mainHandler() {
        Handler h = sMainHandler;
        if (h == null) {
            synchronized (SponsorBlock.class) {
                if (sMainHandler == null) {
                    sMainHandler = new Handler(Looper.getMainLooper());
                }
                h = sMainHandler;
            }
        }
        return h;
    }

    private static ThreadPoolExecutor executor() {
        ThreadPoolExecutor exec = sExecutor;
        if (exec == null) {
            synchronized (SponsorBlock.class) {
                if (sExecutor == null) {
                    ThreadFactory factory = r -> {
                        Thread t = new Thread(r, "morphe-sponsorblock");
                        t.setDaemon(true);
                        t.setPriority(Thread.NORM_PRIORITY - 1);
                        return t;
                    };
                    ThreadPoolExecutor created = new ThreadPoolExecutor(
                            1,
                            2,
                            30L,
                            TimeUnit.SECONDS,
                            new LinkedBlockingQueue<>(),
                            factory);
                    created.allowCoreThreadTimeOut(true);
                    sExecutor = created;
                }
                exec = sExecutor;
            }
        }
        return exec;
    }

    // -------------------------------------------------------------------------
    // Network lookup & 64-entry LRU cache (including 404 negative cache)
    // -------------------------------------------------------------------------

    private static void fetchSegmentsAsync(
            Object exoController,
            String videoId,
            int categoryMask,
            String cacheKey) {
        synchronized (CACHE_LOCK) {
            if (CACHE.containsKey(cacheKey) || IN_FLIGHT.contains(cacheKey)) {
                return;
            }
            IN_FLIGHT.add(cacheKey);
        }

        WeakReference<Object> ctrlRef = new WeakReference<>(exoController);
        executor().execute(() -> {
            List<Segment> result = null;
            boolean shouldCache = false;
            try {
                List<String> cats = categoriesFromMask(categoryMask);
                if (cats.isEmpty()) {
                    result = Collections.emptyList();
                    shouldCache = true;
                } else {
                    FetchResult fetch = fetchFromApi(videoId, cats);
                    if (fetch.status == 404) {
                        result = Collections.emptyList();
                        shouldCache = true;
                    } else if (fetch.status == 200 && fetch.body != null) {
                        Set<String> allowed = new HashSet<>(cats);
                        result = parseAndMerge(fetch.body, videoId, allowed);
                        shouldCache = true;
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                synchronized (CACHE_LOCK) {
                    IN_FLIGHT.remove(cacheKey);
                    if (shouldCache && result != null) {
                        putCacheLocked(cacheKey, result);
                    }
                }
            }

            if (!shouldCache || result == null) return;
            final List<Segment> loaded = result;
            mainHandler().post(() -> {
                try {
                    Object ctrl = ctrlRef.get();
                    if (ctrl == null) return;
                    Session session;
                    synchronized (CONTROLLERS) {
                        session = CONTROLLERS.get(ctrl);
                    }
                    if (session == null || !cacheKey.equals(session.cacheKey)) return;
                    session.segments = loaded;
                    if (!loaded.isEmpty() && session.playWhenReady && session.playbackState == STATE_READY) {
                        checkAndSkip(ctrl, session);
                    }
                } catch (Throwable ignored) {
                }
            });
        });
    }

    private static final class FetchResult {
        final int status;
        final String body;

        FetchResult(int status, String body) {
            this.status = status;
            this.body = body;
        }
    }

    private static FetchResult fetchFromApi(String videoId, List<String> categories) {
        HttpURLConnection conn = null;
        try {
            String urlStr = buildApiUrl(videoId, categories);
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setInstanceFollowRedirects(true);
            conn.setUseCaches(false);
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("User-Agent", USER_AGENT);
            if (conn instanceof HttpsURLConnection) {
                conn.connect();
            }
            int code = conn.getResponseCode();
            if (code == 404) {
                return new FetchResult(404, null);
            }
            if (code != 200) {
                return new FetchResult(code, null);
            }
            try (InputStream is = conn.getInputStream()) {
                byte[] buf = new byte[4096];
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                int total = 0;
                int n;
                while ((n = is.read(buf)) != -1) {
                    total += n;
                    if (total > MAX_RESPONSE_BYTES) {
                        return new FetchResult(0, null);
                    }
                    out.write(buf, 0, n);
                }
                return new FetchResult(200, out.toString("UTF-8"));
            }
        } catch (Throwable ignored) {
            return new FetchResult(0, null);
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    static List<Segment> getCached(String cacheKey) {
        synchronized (CACHE_LOCK) {
            return CACHE.get(cacheKey);
        }
    }

    static void putCache(String cacheKey, List<Segment> segments) {
        synchronized (CACHE_LOCK) {
            putCacheLocked(cacheKey, segments);
        }
    }

    private static void putCacheLocked(String cacheKey, List<Segment> segments) {
        CACHE.put(cacheKey, segments == null ? Collections.emptyList() : segments);
    }

    static void clearCacheForTests() {
        synchronized (CACHE_LOCK) {
            CACHE.clear();
            IN_FLIGHT.clear();
        }
    }

    static int cacheSizeForTests() {
        synchronized (CACHE_LOCK) {
            return CACHE.size();
        }
    }

    static String buildCacheKey(String videoId, int categoryMask) {
        return videoId + "|" + categoryMask;
    }

    // -------------------------------------------------------------------------
    // Pure-Java helpers (unit-tested in SponsorBlockTest.java)
    // -------------------------------------------------------------------------

    static String extractVideoId(String uriString) {
        if (uriString == null || !uriString.startsWith(SYNTHETIC_PREFIX)) return null;
        String rest = uriString.substring(SYNTHETIC_PREFIX.length());
        int q = rest.indexOf('?');
        if (q >= 0) rest = rest.substring(0, q);
        int hash = rest.indexOf('#');
        if (hash >= 0) rest = rest.substring(0, hash);
        if (rest.endsWith(".mp4")) {
            rest = rest.substring(0, rest.length() - 4);
        }
        return VIDEO_ID_PATTERN.matcher(rest).matches() ? rest : null;
    }

    static String sha256Prefix4(String videoId) {
        if (videoId == null || videoId.isEmpty()) return null;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(videoId.getBytes(StandardCharsets.UTF_8));
            int b0 = hash[0] & 0xFF;
            int b1 = hash[1] & 0xFF;
            return String.format(Locale.US, "%02x%02x", b0, b1);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static String buildApiUrl(String videoId, List<String> categories) {
        String prefix = sha256Prefix4(videoId);
        if (prefix == null) {
            throw new IllegalArgumentException("Invalid videoId");
        }
        StringBuilder cats = new StringBuilder("[");
        for (int i = 0; i < categories.size(); i++) {
            if (i > 0) cats.append(',');
            cats.append('"').append(categories.get(i)).append('"');
        }
        cats.append(']');
        String encoded;
        try {
            encoded = URLEncoder.encode(cats.toString(), "UTF-8");
        } catch (Throwable ignored) {
            encoded = cats.toString();
        }
        return API_BASE + prefix + "?categories=" + encoded;
    }

    static List<Segment> parseAndMerge(String json, String targetVideoId, Set<String> enabledCategories) {
        List<Segment> parsed = parseSegmentsJson(json, targetVideoId, enabledCategories);
        return mergeSegments(parsed);
    }

    static List<Segment> parseSegmentsJson(String json, String targetVideoId, Set<String> enabledCategories) {
        if (json == null || json.isEmpty() || targetVideoId == null || targetVideoId.isEmpty()) {
            return Collections.emptyList();
        }
        try {
            Object root = new JsonReader(json).parse();
            if (!(root instanceof List<?>)) return Collections.emptyList();
            List<?> entries = (List<?>) root;
            List<Segment> out = new ArrayList<>();
            for (Object entryObj : entries) {
                if (!(entryObj instanceof Map<?, ?>)) continue;
                Map<?, ?> entry = (Map<?, ?>) entryObj;
                Object vidObj = entry.get("videoID");
                if (!(vidObj instanceof String) || !targetVideoId.equals(vidObj)) continue;
                Object segsObj = entry.get("segments");
                if (!(segsObj instanceof List<?>)) continue;
                for (Object segObj : (List<?>) segsObj) {
                    if (!(segObj instanceof Map<?, ?>)) continue;
                    Map<?, ?> seg = (Map<?, ?>) segObj;
                    Object actionObj = seg.get("actionType");
                    if (actionObj instanceof String && !"skip".equals(actionObj)) continue;
                    Object catObj = seg.get("category");
                    if (!(catObj instanceof String)) continue;
                    String category = (String) catObj;
                    if (enabledCategories != null && !enabledCategories.contains(category)) continue;
                    Object rangeObj = seg.get("segment");
                    if (!(rangeObj instanceof List<?>)) continue;
                    List<?> range = (List<?>) rangeObj;
                    if (range.size() < 2) continue;
                    Double startSec = toFiniteDouble(range.get(0));
                    Double endSec = toFiniteDouble(range.get(1));
                    if (startSec == null || endSec == null || startSec < 0.0 || endSec <= startSec) {
                        continue;
                    }
                    long startMs = Math.round(startSec * 1000.0);
                    long endMs = Math.round(endSec * 1000.0);
                    if (endMs - startMs < MIN_SEGMENT_MS) continue;
                    Object uuidObj = seg.get("UUID");
                    String uuid = uuidObj instanceof String ? (String) uuidObj : "";
                    out.add(new Segment(startMs, endMs, category, uuid));
                }
            }
            return out.isEmpty() ? Collections.emptyList() : out;
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    private static Double toFiniteDouble(Object value) {
        if (!(value instanceof Number)) return null;
        double d = ((Number) value).doubleValue();
        return (Double.isNaN(d) || Double.isInfinite(d)) ? null : d;
    }

    static List<Segment> mergeSegments(List<Segment> segments) {
        if (segments == null || segments.isEmpty()) return Collections.emptyList();
        List<Segment> sorted = new ArrayList<>(segments);
        Collections.sort(sorted, new Comparator<Segment>() {
            @Override
            public int compare(Segment a, Segment b) {
                int c = Long.compare(a.startMs, b.startMs);
                if (c != 0) return c;
                return Long.compare(b.endMs, a.endMs);
            }
        });
        List<Segment> merged = new ArrayList<>(sorted.size());
        Segment current = sorted.get(0);
        for (int i = 1; i < sorted.size(); i++) {
            Segment next = sorted.get(i);
            if (next.startMs <= current.endMs) {
                long newEnd = Math.max(current.endMs, next.endMs);
                current = new Segment(current.startMs, newEnd, current.category, current.uuid);
            } else {
                merged.add(current);
                current = next;
            }
        }
        merged.add(current);
        return Collections.unmodifiableList(merged);
    }

    static long computeSeekTarget(Segment segment, long durationMs) {
        long target = segment.endMs;
        if (durationMs > 0L && target > durationMs) {
            target = durationMs;
        }
        return target;
    }

    static Segment findSkipTarget(
            List<Segment> segments,
            long posMs,
            long durationMs,
            Set<String> enabledCategories,
            SkipState state,
            long nowWallMs) {
        if (segments == null || segments.isEmpty() || posMs < 0L || state == null) {
            return null;
        }
        if (state.lastSkipWallMs > 0L && (nowWallMs - state.lastSkipWallMs) < SKIP_COOLDOWN_MS) {
            return null;
        }
        for (Segment seg : segments) {
            if (seg == null) continue;
            if (seg.endMs - seg.startMs < MIN_SEGMENT_MS) continue;
            if (enabledCategories != null && !enabledCategories.contains(seg.category)) continue;
            if (posMs < seg.startMs || posMs >= seg.endMs) continue;
            if (state.skippedKeys.contains(seg.key())) continue;
            long target = computeSeekTarget(seg, durationMs);
            if (target <= posMs + MIN_REMAINING_SKIP_MS) continue;
            return seg;
        }
        return null;
    }

    // Minimal strict JSON parser with no Android org.json dependency.
    private static final class JsonReader {
        private final String src;
        private int pos;

        JsonReader(String src) {
            this.src = src;
        }

        Object parse() {
            skipWs();
            Object v = parseValue();
            skipWs();
            return v;
        }

        private Object parseValue() {
            skipWs();
            if (pos >= src.length()) throw new IllegalArgumentException("Unexpected EOF");
            char c = src.charAt(pos);
            switch (c) {
                case '{':
                    return parseObject();
                case '[':
                    return parseArray();
                case '"':
                    return parseString();
                case 't':
                    expect("true");
                    return Boolean.TRUE;
                case 'f':
                    expect("false");
                    return Boolean.FALSE;
                case 'n':
                    expect("null");
                    return null;
                default:
                    if (c == '-' || (c >= '0' && c <= '9')) return parseNumber();
                    throw new IllegalArgumentException("Unexpected char: " + c);
            }
        }

        private Map<String, Object> parseObject() {
            pos++; // '{'
            Map<String, Object> map = new LinkedHashMap<>();
            skipWs();
            if (pos < src.length() && src.charAt(pos) == '}') {
                pos++;
                return map;
            }
            while (true) {
                skipWs();
                String key = parseString();
                skipWs();
                expect(":");
                Object val = parseValue();
                map.put(key, val);
                skipWs();
                if (pos >= src.length()) throw new IllegalArgumentException("Unterminated object");
                char next = src.charAt(pos++);
                if (next == '}') return map;
                if (next != ',') throw new IllegalArgumentException("Expected ',' or '}'");
            }
        }

        private List<Object> parseArray() {
            pos++; // '['
            List<Object> list = new ArrayList<>();
            skipWs();
            if (pos < src.length() && src.charAt(pos) == ']') {
                pos++;
                return list;
            }
            while (true) {
                list.add(parseValue());
                skipWs();
                if (pos >= src.length()) throw new IllegalArgumentException("Unterminated array");
                char next = src.charAt(pos++);
                if (next == ']') return list;
                if (next != ',') throw new IllegalArgumentException("Expected ',' or ']'");
            }
        }

        private String parseString() {
            expect("\"");
            StringBuilder sb = new StringBuilder();
            while (pos < src.length()) {
                char c = src.charAt(pos++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    if (pos >= src.length()) throw new IllegalArgumentException("Bad escape");
                    char e = src.charAt(pos++);
                    switch (e) {
                        case '"':
                        case '\\':
                        case '/':
                            sb.append(e);
                            break;
                        case 'b':
                            sb.append('\b');
                            break;
                        case 'f':
                            sb.append('\f');
                            break;
                        case 'n':
                            sb.append('\n');
                            break;
                        case 'r':
                            sb.append('\r');
                            break;
                        case 't':
                            sb.append('\t');
                            break;
                        case 'u':
                            if (pos + 4 > src.length()) throw new IllegalArgumentException("Bad unicode");
                            int code = Integer.parseInt(src.substring(pos, pos + 4), 16);
                            sb.append((char) code);
                            pos += 4;
                            break;
                        default:
                            throw new IllegalArgumentException("Bad escape: " + e);
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("Unterminated string");
        }

        private Double parseNumber() {
            int start = pos;
            if (pos < src.length() && src.charAt(pos) == '-') pos++;
            while (pos < src.length()) {
                char c = src.charAt(pos);
                if ((c >= '0' && c <= '9') || c == '.' || c == 'e' || c == 'E' || c == '+' || c == '-') {
                    pos++;
                } else {
                    break;
                }
            }
            return Double.valueOf(src.substring(start, pos));
        }

        private void expect(String literal) {
            if (!src.startsWith(literal, pos)) {
                throw new IllegalArgumentException("Expected " + literal + " at " + pos);
            }
            pos += literal.length();
        }

        private void skipWs() {
            while (pos < src.length()) {
                char c = src.charAt(pos);
                if (c == ' ' || c == '\n' || c == '\r' || c == '\t') pos++;
                else break;
            }
        }
    }
}
