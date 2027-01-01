package app.mightymorphing.extension.joey;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Turbo post & comment loading engine for Joey for Reddit.
 *
 * <p>Prioritizes minimum post/comment loading latency over battery and RAM efficiency:
 * <ul>
 *   <li>Upgrades Joey's serialized loader executor ({@code x8.j.o}) to an 8-core parallel pool
 *       (leaving {@code e9.c.p} single-threaded for safe OAuth token refreshes).</li>
 *   <li>Upgrades JRAW, shared media, and preload OkHttp3 clients to HTTP/2 + HTTP/1.1 with larger
 *       connection pools (24/20 idle, 10 min), higher dispatcher concurrency (128/32), and a
 *       10-minute IPv4-first DNS cache with startup pre-resolution and TLS pre-warming.</li>
 *   <li>Removes artificial Guava RateLimiter pacing sleeps when Reddit quota is healthy.</li>
 *   <li>Removes Joey's 250 ms comment startup delay and triggers feed pagination 18 posts ahead.</li>
 *   <li>Caches comments and next-page feed listings in a bounded RAM LRU with in-flight request
 *       coalescing, mutation/pull-refresh invalidation, and rate-limit-budgeted prefetching.</li>
 * </ul>
 */
@SuppressWarnings("unused")
public final class TurboLoader {
    private static final String PREFS = "mighty_morphing";
    static final String KEY_TURBO_ENABLED = "turbo_loading_enabled";
    static final String KEY_TURBO_PREFETCH = "turbo_loading_prefetch";
    static final String KEY_TURBO_FAST_OPEN = "turbo_loading_fast_open_v2";

    static final int MAX_CACHE_ENTRIES = 64;
    static final int MAX_TOTAL_CHARS = 12_000_000;
    static final long COMMENT_TTL_MS = 120_000L;
    static final long FEED_FIRST_TTL_MS = 60_000L;
    static final long FEED_NEXT_TTL_MS = 90_000L;
    static final long DNS_TTL_MS = 10L * 60L * 1000L;
    static final int MAX_DNS_HOSTS = 128;
    static final int MAX_PREFETCHES_PER_WINDOW = 18;
    static final long PREFETCH_WINDOW_MS = 30_000L;
    static final long PREFETCH_DEDUP_TTL_MS = 120_000L;
    static final int MAX_DEDUP_KEYS = 160;
    static final int PREFETCH_MIN_REMAINING = 41; // skip when <= 40
    static final int PACE_LOW_REMAINING_THRESHOLD = 15;
    static final int PACE_LOW_PER_MINUTE = 60;
    static final int PACE_TURBO_PER_MINUTE = 6000;
    static final int FEED_PAGINATION_EXTRA = 12;
    static final int PRELOAD_THREAD_PRIORITY = 6;
    static final int EXO_MIN_BUFFER_MS = 15_000;
    static final int EXO_MAX_BUFFER_MS = 50_000;
    static final int EXO_PLAYBACK_BUFFER_MS = 250;
    static final int EXO_REBUFFER_MS = 500;
    static final long IN_FLIGHT_WAIT_MS = 6_000L;
    static final long SCROLL_DEBOUNCE_MS = 180L;
    static final int MAX_FEED_POST_PREFETCH = 6;

    private static final String[] WARMUP_DNS_HOSTS = {
            "oauth.reddit.com",
            "www.reddit.com",
            "i.redd.it",
            "preview.redd.it",
            "v.redd.it",
            "external-preview.redd.it",
            "media.giphy.com",
    };

    private static final String[] MUTATION_PATHS = {
            "/api/comment",
            "/api/editusertext",
            "/api/del",
            "/api/vote",
            "/api/save",
            "/api/hide",
            "/api/unsave",
            "/api/unhide",
    };

    static final int KIND_NONE = 0;
    static final int KIND_COMMENT_THREAD = 1;
    static final int KIND_FEED_NEXT_PAGE = 2;
    static final int KIND_FEED_FIRST_PAGE = 3;

    // Only process-lifetime application context (allowlisted in MemoryLeakGuardTest).
    private static volatile Context sAppContext;
    private static volatile Boolean sEnabled;
    private static volatile Boolean sPrefetchEnabled;
    private static volatile Boolean sFastOpenEnabled;
    private static volatile boolean sPrefsWatched;
    private static final SharedPreferences.OnSharedPreferenceChangeListener PREFS_WATCH =
            (sp, key) -> {
                if (key == null || KEY_TURBO_ENABLED.equals(key)) {
                    sEnabled = null;
                }
                if (key == null || KEY_TURBO_PREFETCH.equals(key)) {
                    sPrefetchEnabled = null;
                }
                if (key == null || KEY_TURBO_FAST_OPEN.equals(key)) {
                    sFastOpenEnabled = null;
                }
            };

    private static volatile int sLastRemaining = -1;
    private static volatile long sCooldownUntilMs = 0L;
    private static volatile String sAccountKey = "anon";
    private static volatile Map<String, String> sLastAuthHeaders = Collections.emptyMap();
    private static volatile Map<String, String> sLearnedCommentParams = Collections.emptyMap();
    private static volatile WeakReference<Object> sJrawClientRef;
    private static volatile boolean sTlsWarmed;

    private static volatile ThreadPoolExecutor sLoaderPool;
    private static volatile ThreadPoolExecutor sPrefetchPool;
    private static volatile Handler sMainHandler;

    // Bounded RAM LRU response cache (keyed by canonical account + URL).
    private static final Object CACHE_LOCK = new Object();
    private static final LinkedHashMap<String, CachedReply> RESPONSE_CACHE =
            new LinkedHashMap<String, CachedReply>(32, 0.75f, true);
    private static int sTotalCacheChars;

    // In-flight prefetch coalescing map (key -> slot).
    private static final ConcurrentHashMap<String, InFlightSlot> IN_FLIGHT =
            new ConcurrentHashMap<>();

    // Speculative prefetch rate-limit budget & dedup tracking.
    private static final Object BUDGET_LOCK = new Object();
    private static final ArrayDeque<Long> PREFETCH_TIMESTAMPS = new ArrayDeque<>();
    private static final LinkedHashMap<String, Long> RECENT_PREFETCHED =
            new LinkedHashMap<String, Long>(64, 0.75f, true);

    // 10-minute IPv4-first DNS cache.
    private static final ConcurrentHashMap<String, DnsEntry> DNS_CACHE =
            new ConcurrentHashMap<>();

    // Scroll debounce state keyed weakly on listener object (no strong UI/View references).
    static final WeakHashMap<Object, ScrollState> SCROLL_STATES = new WeakHashMap<>();
    // Tracks RecyclerViews with touch-down instant prefetch listener attached (Boolean value = leak-safe).
    static final WeakHashMap<Object, Boolean> TOUCH_PREFETCH_ATTACHED = new WeakHashMap<>();

    // Pre-parsed Jackson JsonNode handoff slot for RestResponse.<init> on the calling thread.
    static final class PreParsedSlot {
        final String body;
        final Object node;

        PreParsedSlot(String body, Object node) {
            this.body = body;
            this.node = node;
        }
    }

    private static final ThreadLocal<PreParsedSlot> PRE_PARSED_SLOT = new ThreadLocal<>();

    // Cached reflection handles.
    private static volatile Class<?> sHeadersBuilderClass;
    private static volatile Method sHeadersBuilderAdd;
    private static volatile Method sHeadersBuilderBuild;
    private static volatile Constructor<?> sJrawResponseCtor;
    private static volatile Method sJacksonParseMethod;
    private static volatile Field sResponseJsonField;
    private static volatile Method sRequestUrl;
    private static volatile Method sRequestMethod;
    private static volatile Method sRequestHeaders;
    private static volatile Method sRequestBody;
    private static volatile Method sResponseCode;
    private static volatile Method sResponseHeaders;
    private static volatile Method sResponseBody;
    private static volatile Field sResponseMessageField;
    private static volatile Method sResponseProtocol;
    private static volatile Class<?> sSglmClass;
    private static volatile Class<?> sLlmClass;
    private static volatile Class<?> sSubmissionClass;

    private TurboLoader() {
    }

    // ------------------------------------------------------------------
    // Monotonic clock (safe in pure JVM unit tests)
    // ------------------------------------------------------------------

    static long nowMs() {
        return System.nanoTime() / 1_000_000L;
    }

    // ------------------------------------------------------------------
    // Settings (in "mighty_morphing" SharedPreferences)
    // ------------------------------------------------------------------

    public static boolean isEnabled() {
        Boolean cached = sEnabled;
        if (cached != null) return cached;
        Context ctx = sAppContext;
        if (ctx == null) ctx = ModernUi.getContext();
        return ctx == null || isEnabled(ctx);
    }

    public static boolean isEnabled(Context context) {
        Boolean cached = sEnabled;
        if (cached != null) return cached;
        if (context == null) return true;
        boolean value = watchedPrefs(context).getBoolean(KEY_TURBO_ENABLED, true);
        sEnabled = value;
        return value;
    }

    public static void setEnabled(Context context, boolean enabled) {
        sEnabled = enabled;
        if (context != null) {
            watchedPrefs(context).edit().putBoolean(KEY_TURBO_ENABLED, enabled).apply();
        }
        if (!enabled) {
            clearCaches();
        }
    }

    public static boolean isPrefetchEnabled() {
        Boolean cached = sPrefetchEnabled;
        if (cached != null) return cached;
        Context ctx = sAppContext;
        if (ctx == null) ctx = ModernUi.getContext();
        return ctx == null || isPrefetchEnabled(ctx);
    }

    public static boolean isPrefetchEnabled(Context context) {
        Boolean cached = sPrefetchEnabled;
        if (cached != null) return cached;
        if (context == null) return true;
        boolean value = watchedPrefs(context).getBoolean(KEY_TURBO_PREFETCH, true);
        sPrefetchEnabled = value;
        return value;
    }

    public static void setPrefetchEnabled(Context context, boolean enabled) {
        sPrefetchEnabled = enabled;
        if (context != null) {
            watchedPrefs(context).edit().putBoolean(KEY_TURBO_PREFETCH, enabled).apply();
        }
    }

    public static boolean isFastOpenEnabled() {
        Boolean cached = sFastOpenEnabled;
        if (cached != null) return cached;
        Context ctx = appContext();
        return ctx != null && isFastOpenEnabled(ctx);
    }

    public static boolean isFastOpenEnabled(Context context) {
        Boolean cached = sFastOpenEnabled;
        if (cached != null) return cached;
        if (context == null) return false;
        boolean value = watchedPrefs(context).getBoolean(KEY_TURBO_FAST_OPEN, false);
        sFastOpenEnabled = value;
        return value;
    }

    public static void setFastOpenEnabled(Context context, boolean enabled) {
        sFastOpenEnabled = enabled;
        if (context != null) {
            watchedPrefs(context).edit().putBoolean(KEY_TURBO_FAST_OPEN, enabled).apply();
        }
    }

    static Context appContext() {
        Context ctx = sAppContext;
        return ctx != null ? ctx : ModernUi.getContext();
    }

    private static SharedPreferences watchedPrefs(Context context) {
        Context app = context.getApplicationContext();
        SharedPreferences sp = (app != null ? app : context)
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (!sPrefsWatched) {
            synchronized (TurboLoader.class) {
                if (!sPrefsWatched) {
                    sPrefsWatched = true;
                    sp.registerOnSharedPreferenceChangeListener(PREFS_WATCH);
                }
            }
        }
        return sp;
    }

    // ------------------------------------------------------------------
    // Lifecycle hooks
    // ------------------------------------------------------------------

    /** Hooked at end of MyApplication.onCreate(). */
    public static void install(Context context) {
        if (context == null) return;
        try {
            Context app = context.getApplicationContext();
            sAppContext = app != null ? app : context;
            boolean enabled = isEnabled(sAppContext);
            isPrefetchEnabled(sAppContext);
            isFastOpenEnabled(sAppContext);
            if (enabled) {
                prefetchPool().execute(() -> {
                    for (String host : WARMUP_DNS_HOSTS) {
                        try {
                            resolveDns(host);
                        } catch (Throwable ignored) {
                        }
                    }
                });
            }
        } catch (Throwable ignored) {
        }
    }

    /** Hooked on MyApplication.onTrimMemory(int). */
    public static void onTrimMemory(int level) {
        if (shouldClearCacheForTrim(level)) {
            clearResponseCache();
        }
    }

    static boolean shouldClearCacheForTrim(int level) {
        // TRIM_MEMORY_RUNNING_CRITICAL = 15, TRIM_MEMORY_MODERATE = 60, COMPLETE = 80.
        // Keep cache hot on UI_HIDDEN (20) and BACKGROUND (40).
        return level == 15 || level >= 60;
    }

    /** Hooked at start of e9.c.y(...) when account/auth client is rebuilt. */
    public static void onAccountInit() {
        sLastAuthHeaders = Collections.emptyMap();
        sLearnedCommentParams = Collections.emptyMap();
        sAccountKey = "acct_" + Long.toHexString(System.nanoTime());
        sTlsWarmed = false;
        sLastRemaining = -1;
        sCooldownUntilMs = 0L;
        clearCaches();
    }

    private static void clearCaches() {
        clearResponseCache();
        IN_FLIGHT.clear();
        synchronized (BUDGET_LOCK) {
            RECENT_PREFETCHED.clear();
            PREFETCH_TIMESTAMPS.clear();
        }
    }

    static void clearResponseCache() {
        synchronized (CACHE_LOCK) {
            RESPONSE_CACHE.clear();
            sTotalCacheChars = 0;
        }
    }

    // ------------------------------------------------------------------
    // Parallel loader executor (x8.j.o)
    // ------------------------------------------------------------------

    /** Hooked at end of x8.j.<clinit>(). Keeps e9.c.p single-threaded for auth safety. */
    public static Executor upgradeLoaderExecutor(final Executor original) {
        return command -> {
            if (command == null) return;
            if (isEnabled()) {
                try {
                    loaderPool().execute(command);
                    return;
                } catch (Throwable ignored) {
                }
            }
            if (original != null) {
                original.execute(command);
            } else {
                loaderPool().execute(command);
            }
        };
    }

    static ThreadPoolExecutor moreChildrenPool() {
        return loaderPool();
    }

    static Object createDnsProxyFor(ClassLoader cl) {
        if (!isEnabled()) return null;
        try {
            Class<?> dnsCls = Class.forName("okhttp3.Dns", true, cl);
            return createCachedDnsProxy(dnsCls);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Hooked at end of HomeActivity.f4(Bundle) to keep more subreddit tabs warm in RAM. */
    public static void configureHomeActivity(android.app.Activity homeActivity) {
        if (!isEnabled() || homeActivity == null) return;
        try {
            Field pagerField = findField(homeActivity.getClass(), "T0");
            if (pagerField == null) return;
            Object pager = pagerField.get(homeActivity);
            if (pager == null) return;
            pager.getClass().getMethod("setOffscreenPageLimit", int.class).invoke(pager, 2);
        } catch (Throwable ignored) {
        }
    }

    /** Runs legacy AsyncTask.execute() calls (e.g. deep-link submission loader ja.h$m0) on the parallel pool. */
    public static <P> android.os.AsyncTask<P, ?, ?> executeAsyncTaskOnPool(
            android.os.AsyncTask<P, ?, ?> task, P[] params) {
        if (task == null) return null;
        if (isEnabled()) {
            try {
                return task.executeOnExecutor(loaderPool(), params);
            } catch (Throwable ignored) {
            }
        }
        return task.execute(params);
    }

    private static ThreadPoolExecutor loaderPool() {
        ThreadPoolExecutor pool = sLoaderPool;
        if (pool != null) return pool;
        synchronized (TurboLoader.class) {
            pool = sLoaderPool;
            if (pool == null) {
                final AtomicInteger seq = new AtomicInteger(1);
                pool = new ThreadPoolExecutor(
                        8,
                        12,
                        60L,
                        TimeUnit.SECONDS,
                        new LinkedBlockingQueue<>(),
                        newDaemonFactory("morphe-turbo-load-", seq, Thread.NORM_PRIORITY + 2, -1)
                );
                pool.allowCoreThreadTimeOut(true);
                sLoaderPool = pool;
            }
        }
        return pool;
    }

    private static ThreadPoolExecutor prefetchPool() {
        ThreadPoolExecutor pool = sPrefetchPool;
        if (pool != null) return pool;
        synchronized (TurboLoader.class) {
            pool = sPrefetchPool;
            if (pool == null) {
                final AtomicInteger seq = new AtomicInteger(1);
                pool = new ThreadPoolExecutor(
                        2,
                        4,
                        60L,
                        TimeUnit.SECONDS,
                        new LinkedBlockingQueue<>(64),
                        newDaemonFactory("morphe-turbo-pre-", seq, Thread.NORM_PRIORITY, 0),
                        new ThreadPoolExecutor.DiscardOldestPolicy()
                );
                pool.allowCoreThreadTimeOut(true);
                sPrefetchPool = pool;
            }
        }
        return pool;
    }

    private static ThreadFactory newDaemonFactory(
            final String prefix,
            final AtomicInteger seq,
            final int javaPriority,
            final int androidNice
    ) {
        return r -> {
            Thread t = new Thread(() -> {
                try {
                    Class<?> procCls = Class.forName("android.os.Process");
                    procCls.getMethod("setThreadPriority", int.class).invoke(null, androidNice);
                } catch (Throwable ignored) {
                }
                r.run();
            }, prefix + seq.getAndIncrement());
            t.setDaemon(true);
            try {
                t.setPriority(Math.min(Thread.MAX_PRIORITY, Math.max(Thread.MIN_PRIORITY, javaPriority)));
            } catch (Throwable ignored) {
            }
            return t;
        };
    }

    // ------------------------------------------------------------------
    // OkHttp3 transport upgrades (HTTP/2, pools, dispatcher, DNS cache)
    // ------------------------------------------------------------------

    /** Hooked at end of net.dean.jraw.http.j.<init>(OkHttpClient, Protocol). */
    public static void upgradeJrawAdapter(Object adapter) {
        if (adapter == null) return;
        try {
            // Always make j.c (default headers map) thread-safe for our 8-thread loader pool.
            Field headersField = findField(adapter.getClass(), "c");
            if (headersField != null) {
                Object existing = headersField.get(adapter);
                if (existing instanceof Map && !(existing instanceof ConcurrentHashMap)) {
                    @SuppressWarnings("unchecked")
                    Map<Object, Object> oldMap = (Map<Object, Object>) existing;
                    headersField.set(adapter, new ConcurrentHashMap<>(oldMap));
                }
            }
            if (!isEnabled()) return;

            Field clientField = findField(adapter.getClass(), "a");
            if (clientField == null) return;
            Object client = clientField.get(adapter);
            if (client == null) return;
            Object upgraded = rebuildOkHttpClient(client, 24, 10L);
            if (upgraded != null) {
                clientField.set(adapter, upgraded);
                sJrawClientRef = new WeakReference<>(upgraded);
                warmTlsConnection(upgraded);
            } else {
                sJrawClientRef = new WeakReference<>(client);
            }
        } catch (Throwable ignored) {
        }
    }

    /** Hooked at end of zd.r1.l(). */
    public static void upgradeSharedOkHttp() {
        if (!isEnabled()) return;
        try {
            Class<?> r1 = Class.forName("zd.r1");
            Field clientField = r1.getDeclaredField("a");
            clientField.setAccessible(true);
            Object client = clientField.get(null);
            if (client == null) return;
            Object upgraded = rebuildOkHttpClient(client, 20, 10L);
            if (upgraded != null) {
                clientField.set(null, upgraded);
            }
        } catch (Throwable ignored) {
        }
    }

    /** Hooked before OkHttpClient.Builder.protocols(List) in MyApplication.v(). */
    public static List<?> upgradeProtocols(List<?> protocols) {
        if (!isEnabled()) return protocols;
        try {
            List<Object> h2 = buildHttp2ProtocolList();
            return h2 != null ? h2 : protocols;
        } catch (Throwable ignored) {
            return protocols;
        }
    }

    private static Object rebuildOkHttpClient(Object client, int maxIdleConnections, long keepAliveMinutes) {
        try {
            Method newBuilder = client.getClass().getMethod("newBuilder");
            Object builder = newBuilder.invoke(client);
            Class<?> builderCls = builder.getClass();

            List<Object> protocols = buildHttp2ProtocolList();
            if (protocols != null) {
                builderCls.getMethod("protocols", List.class).invoke(builder, protocols);
            }

            Class<?> poolCls = Class.forName("okhttp3.ConnectionPool");
            Constructor<?> poolCtor = poolCls.getConstructor(int.class, long.class, TimeUnit.class);
            Object pool = poolCtor.newInstance(maxIdleConnections, keepAliveMinutes, TimeUnit.MINUTES);
            builderCls.getMethod("connectionPool", poolCls).invoke(builder, pool);

            Class<?> dispCls = Class.forName("okhttp3.Dispatcher");
            Object disp = dispCls.getConstructor().newInstance();
            dispCls.getMethod("setMaxRequests", int.class).invoke(disp, 128);
            dispCls.getMethod("setMaxRequestsPerHost", int.class).invoke(disp, 32);
            builderCls.getMethod("dispatcher", dispCls).invoke(builder, disp);

            Class<?> dnsCls = Class.forName("okhttp3.Dns");
            Object dnsProxy = createCachedDnsProxy(dnsCls);
            if (dnsProxy != null) {
                builderCls.getMethod("dns", dnsCls).invoke(builder, dnsProxy);
            }

            builderCls.getMethod("retryOnConnectionFailure", boolean.class).invoke(builder, true);
            return builderCls.getMethod("build").invoke(builder);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static List<Object> buildHttp2ProtocolList() {
        try {
            Class<?> protoCls = Class.forName("okhttp3.Protocol");
            Object h2 = protoCls.getField("HTTP_2").get(null);
            Object h1 = protoCls.getField("HTTP_1_1").get(null);
            return Arrays.asList(h2, h1);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object createCachedDnsProxy(Class<?> dnsCls) {
        try {
            return Proxy.newProxyInstance(
                    dnsCls.getClassLoader(),
                    new Class<?>[]{dnsCls},
                    (proxy, method, args) -> {
                        if ("lookup".equals(method.getName()) && args != null && args.length == 1
                                && args[0] instanceof String) {
                            return resolveDns((String) args[0]);
                        }
                        if ("toString".equals(method.getName())) return "TurboDnsCache";
                        if ("hashCode".equals(method.getName())) return System.identityHashCode(proxy);
                        if ("equals".equals(method.getName())) return args != null && args.length == 1 && proxy == args[0];
                        return null;
                    }
            );
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void warmTlsConnection(final Object okHttpClient) {
        if (sTlsWarmed) return;
        sTlsWarmed = true;
        final WeakReference<Object> ref = new WeakReference<>(okHttpClient);
        try {
            prefetchPool().execute(() -> {
                Object client = ref.get();
                if (client == null || !isEnabled()) return;
                try {
                    Class<?> reqBuilderCls = Class.forName("okhttp3.Request$Builder");
                    Object rb = reqBuilderCls.getConstructor().newInstance();
                    reqBuilderCls.getMethod("url", String.class).invoke(rb, "https://oauth.reddit.com/robots.txt");
                    reqBuilderCls.getMethod("head").invoke(rb);
                    Object req = reqBuilderCls.getMethod("build").invoke(rb);
                    Class<?> reqCls = Class.forName("okhttp3.Request");
                    Object call = client.getClass().getMethod("newCall", reqCls).invoke(client, req);
                    Object resp = call.getClass().getMethod("execute").invoke(call);
                    if (resp != null) {
                        resp.getClass().getMethod("close").invoke(resp);
                    }
                } catch (Throwable ignored) {
                }
            });
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------
    // IPv4-first 10-minute DNS cache
    // ------------------------------------------------------------------

    interface DnsResolver {
        InetAddress[] getAllByName(String host) throws UnknownHostException;
    }

    static final class DnsEntry {
        final List<InetAddress> addresses;
        final long expiresAtMs;

        DnsEntry(List<InetAddress> addresses, long expiresAtMs) {
            this.addresses = addresses;
            this.expiresAtMs = expiresAtMs;
        }
    }

    static List<InetAddress> resolveDns(String host) throws UnknownHostException {
        return resolveDns(host, InetAddress::getAllByName, nowMs());
    }

    static List<InetAddress> resolveDns(String host, DnsResolver resolver, long now)
            throws UnknownHostException {
        if (host == null || host.isEmpty()) {
            throw new UnknownHostException("empty host");
        }
        String key = host.toLowerCase(Locale.ROOT);
        DnsEntry cached = DNS_CACHE.get(key);
        if (cached != null && now < cached.expiresAtMs) {
            return cached.addresses;
        }
        InetAddress[] raw = resolver.getAllByName(host);
        if (raw == null || raw.length == 0) {
            throw new UnknownHostException("no addresses for " + host);
        }
        List<InetAddress> sorted = new ArrayList<>(raw.length);
        for (InetAddress addr : raw) {
            if (addr instanceof Inet4Address) sorted.add(addr);
        }
        for (InetAddress addr : raw) {
            if (!(addr instanceof Inet4Address)) sorted.add(addr);
        }
        List<InetAddress> immutable = Collections.unmodifiableList(sorted);
        if (DNS_CACHE.size() >= MAX_DNS_HOSTS) {
            DNS_CACHE.clear();
        }
        DNS_CACHE.put(key, new DnsEntry(immutable, now + DNS_TTL_MS));
        return immutable;
    }

    static void clearDnsCacheForTest() {
        DNS_CACHE.clear();
    }

    // ------------------------------------------------------------------
    // Pacing, startup delay, pagination, thread priority, ExoPlayer
    // ------------------------------------------------------------------

    /** Hooked at index 0 of net.dean.jraw.http.l.e(int). */
    public static int pace(int perMinute) {
        return pace(perMinute, isEnabled(), sLastRemaining, nowMs(), sCooldownUntilMs);
    }

    static int pace(int perMinute, boolean enabled, int lastRemaining, long now, long cooldownUntil) {
        if (!enabled) return perMinute;
        if (now < cooldownUntil) return perMinute;
        if (lastRemaining >= 0 && lastRemaining <= PACE_LOW_REMAINING_THRESHOLD) {
            return Math.max(perMinute, PACE_LOW_PER_MINUTE);
        }
        return PACE_TURBO_PER_MINUTE;
    }

    /** Hooked before View.postDelayed in ja.h.onActivityCreated. */
    public static long commentStartDelayMs(long originalMs) {
        return isEnabled() ? 0L : originalMs;
    }

    /** Hooked after add-int/lit8 v0, v0, 6 in ja.s.k. */
    public static int feedPaginationAhead(int currentThreshold) {
        return isEnabled() ? currentThreshold + FEED_PAGINATION_EXTRA : currentThreshold;
    }

    /** Hooked at index 0 of sa.b.<init>(String, int). */
    public static int adjustPreloadPriority(String name, int priority) {
        if (isEnabled() && "pcg".equals(name)) {
            return Math.max(priority, PRELOAD_THREAD_PRIORITY);
        }
        return priority;
    }

    /** Hooked at index 1 of DefaultLoadControl.<init>(DefaultAllocator, IIIIIZIZ). */
    public static int exoMinBufferMs(int ms) {
        return isEnabled() ? Math.max(ms, EXO_MIN_BUFFER_MS) : ms;
    }

    public static int exoMaxBufferMs(int ms) {
        return isEnabled() ? Math.max(ms, EXO_MAX_BUFFER_MS) : ms;
    }

    public static int exoPlaybackBufferMs(int ms) {
        return isEnabled() ? Math.min(ms, EXO_PLAYBACK_BUFFER_MS) : ms;
    }

    public static int exoRebufferMs(int ms) {
        return isEnabled() ? Math.min(ms, EXO_REBUFFER_MS) : ms;
    }

    // ------------------------------------------------------------------
    // HTTP cache + in-flight coalescing hooks (net.dean.jraw.http.j.b)
    // ------------------------------------------------------------------

    /** Hooked at index 0 of net.dean.jraw.http.j.b(f). */
    public static Object intercept(Object adapter, Object request) {
        if (!isEnabled() || request == null) return null;
        try {
            URL url = (URL) getRequestUrl(request);
            if (url == null) return null;
            String method = String.valueOf(getRequestMethod(request));
            if (!"GET".equalsIgnoreCase(method)) {
                onMutationRequest(request, url);
                return null;
            }

            captureAuthHeaders(adapter, request);

            int kind = classifyUrl(url);
            if (kind == KIND_NONE) return null;

            String key = canonicalKey(sAccountKey, url);
            CachedReply cached = getCached(key, nowMs());
            if (cached != null) {
                if (kind == KIND_COMMENT_THREAD) {
                    MoreComments.rememberUrl(url);
                }
                return buildJrawResponse(request, cached);
            }

            InFlightSlot slot = IN_FLIGHT.get(key);
            if (slot != null) {
                try {
                    slot.latch.await(IN_FLIGHT_WAIT_MS, TimeUnit.MILLISECONDS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
                CachedReply coalesced = slot.reply;
                if (coalesced == null) {
                    coalesced = getCached(key, nowMs());
                }
                if (coalesced != null) {
                    if (kind == KIND_COMMENT_THREAD) {
                        MoreComments.rememberUrl(url);
                    }
                    return buildJrawResponse(request, coalesced);
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** Hooked before return-object of net.dean.jraw.http.j.b(f). */
    public static void onResponse(Object adapter, Object request, Object response) {
        if (response == null || request == null) return;
        try {
            int code = getResponseCode(response);
            Object headers = getResponseHeaders(response);
            updateQuotaFromHeaders(code, headers, nowMs());

            if (!isEnabled() || code != 200) return;
            String method = String.valueOf(getRequestMethod(request));
            if (!"GET".equalsIgnoreCase(method)) return;
            URL url = (URL) getRequestUrl(request);
            if (url == null) return;

            captureAuthHeaders(adapter, request);

            int kind = classifyUrl(url);
            boolean isFeed = isFeedListingUrl(url);
            if (kind == KIND_NONE && !isFeed) return;

            String body = getResponseBody(response);
            if (body == null || body.isEmpty()) return;
            String message = String.valueOf(getResponseMessage(response));
            String proto = normalizeProtocol(String.valueOf(getResponseProtocol(response)));
            Object sanitized = sanitizeHeaders(headers);
            Object parsedNode = getResponseJsonNode(response);
            String key = canonicalKey(sAccountKey, url);

            if (kind == KIND_COMMENT_THREAD) {
                learnCommentParams(url);
                putCached(key, new CachedReply(body, sanitized, code, message, proto, nowMs() + COMMENT_TTL_MS, parsedNode));
                if (isPrefetchEnabled()) {
                    final String threadBody = body;
                    try {
                        prefetchPool().execute(() -> CommentMedia.prewarmFromCommentJson(appContext(), threadBody));
                    } catch (Throwable ignored) {
                    }
                }
            } else if (kind == KIND_FEED_FIRST_PAGE) {
                putCached(key, new CachedReply(body, sanitized, code, message, proto, nowMs() + FEED_FIRST_TTL_MS, parsedNode));
            } else if (kind == KIND_FEED_NEXT_PAGE) {
                putCached(key, new CachedReply(body, sanitized, code, message, proto, nowMs() + FEED_NEXT_TTL_MS, parsedNode));
            }

            if (isFeed && isPrefetchEnabled()) {
                final URL feedUrl = url;
                final String feedBody = body;
                final String acct = sAccountKey;
                try {
                    prefetchPool().execute(() -> prefetchFromFeedListing(acct, feedUrl, feedBody));
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** Hooked at index 0 of ja.h$g.a() (comment pull-to-refresh). */
    public static void onCommentPullRefresh(Object commentFragment) {
        if (commentFragment == null) return;
        try {
            String postId = extractPostIdFromFragment(commentFragment);
            if (postId != null && !postId.isEmpty()) {
                invalidatePostComments(postId);
            }
        } catch (Throwable ignored) {
        }
    }

    /** Hooked at index 0 of x8.b.F() (feed pull-to-refresh / sort reset). */
    public static void onFeedRefresh() {
        try {
            invalidateAllFeeds();
        } catch (Throwable ignored) {
        }
    }

    /** Hooked at end of ja.s.f(RecyclerView, x8.b) for ACTION_DOWN instant comment prefetch. */
    public static void attachFeedTouchPrefetch(Object recyclerView, Object dataSource) {
        if (recyclerView == null || dataSource == null) return;
        try {
            synchronized (TOUCH_PREFETCH_ATTACHED) {
                if (TOUCH_PREFETCH_ATTACHED.put(recyclerView, Boolean.TRUE) != null) return;
            }
            Class<?> rvCls = recyclerView.getClass();
            Class<?> listenerCls = Class.forName(
                    "androidx.recyclerview.widget.RecyclerView$r", true, rvCls.getClassLoader());
            final WeakReference<Object> dataRef = new WeakReference<>(dataSource);
            Object listenerProxy = Proxy.newProxyInstance(
                    rvCls.getClassLoader(),
                    new Class<?>[]{listenerCls},
                    (proxy, method, args) -> {
                        String mName = method.getName();
                        if ("toString".equals(mName)) return "TurboFeedTouchPrefetch";
                        if ("hashCode".equals(mName)) return System.identityHashCode(proxy);
                        if ("equals".equals(mName)) return args != null && args.length == 1 && proxy == args[0];
                        if (method.getReturnType() == boolean.class
                                && args != null && args.length == 2
                                && args[1] instanceof android.view.MotionEvent) {
                            android.view.MotionEvent ev = (android.view.MotionEvent) args[1];
                            if (isEnabled() && ev.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
                                onFeedTouchDown(args[0], dataRef.get(), ev.getX(), ev.getY());
                            }
                            return Boolean.FALSE;
                        }
                        return null;
                    });
            rvCls.getMethod("addOnItemTouchListener", listenerCls).invoke(recyclerView, listenerProxy);
        } catch (Throwable ignored) {
        }
    }

    private static void onFeedTouchDown(Object rv, Object dataSource, float x, float y) {
        if (rv == null || dataSource == null || !isEnabled()) return;
        try {
            Object child = rv.getClass().getMethod("findChildViewUnder", float.class, float.class)
                    .invoke(rv, x, y);
            if (child == null) return;
            int pos = (Integer) rv.getClass().getMethod("getChildAdapterPosition", android.view.View.class)
                    .invoke(rv, child);
            if (pos < 0) return;
            Object item = dataSource.getClass().getMethod("h", int.class).invoke(dataSource, pos);
            Class<?> subCls = getSubmissionClass();
            if (item != null && (subCls == null || subCls.isInstance(item))) {
                onSubmissionOpening(item);
            }
        } catch (Throwable ignored) {
        }
    }

    /** Hooked at index 0 of fb.b.k(...) and called on ACTION_DOWN to start comment fetch immediately. */
    public static void onSubmissionOpening(Object submission) {
        if (!isEnabled() || submission == null) return;
        try {
            String postId = readSubmissionId(submission);
            if (postId == null || postId.isEmpty()) return;
            String sort = resolveCommentSort(submission);
            String url = buildCommentUrl(postId, sort, sLearnedCommentParams);
            final String acct = sAccountKey;
            loaderPool().execute(() -> prefetchUrlUrgent(acct, url, KIND_COMMENT_THREAD));
        } catch (Throwable ignored) {
        }
    }

    private static String extractPostIdFromFragment(Object fragment) {
        try {
            for (String fn : new String[]{"v", "w"}) {
                Field f = findField(fragment.getClass(), fn);
                if (f == null) continue;
                Object sub = f.get(fragment);
                if (sub != null) {
                    String id = readSubmissionId(sub);
                    if (id != null && !id.isEmpty()) return id;
                }
            }
            Field sField = findField(fragment.getClass(), "s");
            if (sField != null) {
                Object val = sField.get(fragment);
                if (val instanceof String) {
                    return stripT3((String) val);
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String readSubmissionId(Object submission) {
        try {
            Object raw = submission.getClass().getMethod("w").invoke(submission);
            if (raw instanceof String) return stripT3((String) raw);
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String stripT3(String id) {
        if (id == null) return null;
        String s = id.trim();
        if (s.startsWith("t3_") && s.length() > 3) return s.substring(3);
        return s;
    }

    // ------------------------------------------------------------------
    // Viewport scroll comment prefetcher (ja.s$b.onScrolled)
    // ------------------------------------------------------------------

    static final class ScrollState {
        WeakReference<Object> rvRef;
        WeakReference<Object> dataSourceRef;
        int lastFirstVisible = -1;
        int lastLastVisible = -1;
        boolean pending;
        final Runnable task;

        ScrollState(final Object listener) {
            final WeakReference<Object> listenerRef = new WeakReference<>(listener);
            this.task = () -> {
                Object l = listenerRef.get();
                if (l == null) return;
                runScrollPrefetch(l);
            };
        }
    }

    /** Hooked at end of ja.s$b.onScrolled(RecyclerView, int, int). */
    public static void onFeedScrolled(Object listener, Object recyclerView, int dy) {
        if (!isEnabled() || !isPrefetchEnabled() || listener == null || recyclerView == null) {
            return;
        }
        try {
            Field dataField = findField(listener.getClass(), "c");
            if (dataField == null) return;
            Object dataSource = dataField.get(listener);
            if (dataSource == null) return;

            ScrollState state;
            synchronized (SCROLL_STATES) {
                state = SCROLL_STATES.get(listener);
                // Allow initial layout pass (dy == 0) once before ignoring stationary callbacks.
                if (dy == 0 && state != null && state.lastFirstVisible >= 0) {
                    return;
                }
                if (state == null) {
                    state = new ScrollState(listener);
                    SCROLL_STATES.put(listener, state);
                }
                state.rvRef = new WeakReference<>(recyclerView);
                state.dataSourceRef = new WeakReference<>(dataSource);
                if (state.pending) return;
                state.pending = true;
            }
            mainHandler().postDelayed(state.task, SCROLL_DEBOUNCE_MS);
        } catch (Throwable ignored) {
        }
    }

    private static void runScrollPrefetch(Object listener) {
        Object rv;
        Object dataSource;
        int prevFirst;
        int prevLast;
        ScrollState state;
        synchronized (SCROLL_STATES) {
            state = SCROLL_STATES.get(listener);
            if (state == null) return;
            state.pending = false;
            rv = state.rvRef != null ? state.rvRef.get() : null;
            dataSource = state.dataSourceRef != null ? state.dataSourceRef.get() : null;
            prevFirst = state.lastFirstVisible;
            prevLast = state.lastLastVisible;
        }
        if (rv == null || dataSource == null || !isEnabled() || !isPrefetchEnabled()) return;

        try {
            int[] range = readVisibleRange(rv);
            if (range == null) return;
            int first = range[0];
            int last = range[1];
            if (first < 0 || (first == prevFirst && last == prevLast)) return;

            synchronized (SCROLL_STATES) {
                state.lastFirstVisible = first;
                state.lastLastVisible = last;
            }

            int count = ((Number) dataSource.getClass().getMethod("K").invoke(dataSource)).intValue();
            if (count <= 0) return;

            Class<?> subCls = getSubmissionClass();
            int start = Math.max(0, first);
            int end = Math.min(count, Math.max(last + 2, start + MAX_FEED_POST_PREFETCH + 2));
            List<String> urls = new ArrayList<>(MAX_FEED_POST_PREFETCH);
            Method getItem = dataSource.getClass().getMethod("h", int.class);
            for (int i = start; i < end && urls.size() < MAX_FEED_POST_PREFETCH; i++) {
                Object item = getItem.invoke(dataSource, i);
                if (item == null || (subCls != null && !subCls.isInstance(item))) continue;
                String postId = readSubmissionId(item);
                if (postId == null || postId.isEmpty()) continue;
                String sort = resolveCommentSort(item);
                String url = buildCommentUrl(postId, sort, sLearnedCommentParams);
                urls.add(url);
            }
            if (!urls.isEmpty()) {
                final String acct = sAccountKey;
                prefetchPool().execute(() -> {
                    for (String u : urls) {
                        prefetchUrl(acct, u, KIND_COMMENT_THREAD);
                    }
                });
            }
        } catch (Throwable ignored) {
        }
    }

    private static int[] readVisibleRange(Object rv) {
        try {
            Object lm = rv.getClass().getMethod("getLayoutManager").invoke(rv);
            if (lm == null) return null;
            Class<?> sglm = getSglmClass();
            if (sglm != null && sglm.isInstance(lm)) {
                int[] firstArr = (int[]) sglm.getMethod("z", int[].class).invoke(lm, (Object) null);
                int[] lastArr = (int[]) sglm.getMethod("B", int[].class).invoke(lm, (Object) null);
                if (firstArr == null || firstArr.length == 0) return null;
                int min = Integer.MAX_VALUE;
                int max = -1;
                for (int v : firstArr) if (v >= 0 && v < min) min = v;
                if (lastArr != null) {
                    for (int v : lastArr) if (v > max) max = v;
                }
                if (min == Integer.MAX_VALUE) return null;
                return new int[]{min, Math.max(min, max)};
            }
            Class<?> llm = getLlmClass();
            if (llm != null && llm.isInstance(lm)) {
                int first = (Integer) llm.getMethod("findFirstVisibleItemPosition").invoke(lm);
                int last = (Integer) llm.getMethod("findLastVisibleItemPosition").invoke(lm);
                return first >= 0 ? new int[]{first, Math.max(first, last)} : null;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String resolveCommentSort(Object submission) {
        try {
            Class<?> n9j = Class.forName("n9.j");
            Object sortEnum = n9j.getMethod("h", getSubmissionClass()).invoke(null, submission);
            if (sortEnum instanceof Enum) {
                return ((Enum<?>) sortEnum).name().toLowerCase(Locale.ROOT);
            }
        } catch (Throwable ignored) {
        }
        return "confidence";
    }

    // ------------------------------------------------------------------
    // Feed listing predictive prefetch (next page + top 3 comments)
    // ------------------------------------------------------------------

    private static void prefetchFromFeedListing(String acct, URL feedUrl, String body) {
        if (!isEnabled() || !isPrefetchEnabled() || !acct.equals(sAccountKey)) return;
        String after = extractAfterToken(body);
        if (after != null && !after.isEmpty()) {
            String nextUrl = buildNextPageUrl(feedUrl, after);
            if (nextUrl != null) {
                prefetchUrl(acct, nextUrl, KIND_FEED_NEXT_PAGE);
            }
        }
        List<PostRef> posts = extractFeedPosts(body, MAX_FEED_POST_PREFETCH);
        String defaultSortEnum = rawDefaultCommentSortName();
        for (PostRef post : posts) {
            if (!acct.equals(sAccountKey)) return;
            String sort = resolvePrefetchSort(defaultSortEnum, post.suggestedSort);
            String commentUrl = buildCommentUrl(post.id, sort, sLearnedCommentParams);
            prefetchUrl(acct, commentUrl, KIND_COMMENT_THREAD);
        }
    }

    private static void prefetchUrl(String acct, String urlStr, int kind) {
        prefetchUrlInternal(acct, urlStr, kind, false);
    }

    private static void prefetchUrlUrgent(String acct, String urlStr, int kind) {
        prefetchUrlInternal(acct, urlStr, kind, true);
    }

    private static void prefetchUrlInternal(String acct, String urlStr, int kind, boolean urgent) {
        if (!isEnabled() || (!urgent && !isPrefetchEnabled()) || !acct.equals(sAccountKey)) return;
        WeakReference<Object> clientRef = sJrawClientRef;
        Object client = clientRef != null ? clientRef.get() : null;
        if (client == null) return;
        Map<String, String> authHeaders = sLastAuthHeaders;
        if (authHeaders == null || !hasHeaderIgnoreCase(authHeaders, "Authorization")) return;

        URL url;
        try {
            url = new URL(urlStr);
        } catch (Throwable ignored) {
            return;
        }
        String key = canonicalKey(acct, url);
        long now = nowMs();
        if (getCached(key, now) != null) return;
        if (urgent) {
            if (isExternalRateLimitBlocked() || now < sCooldownUntilMs
                    || (sLastRemaining >= 0 && sLastRemaining <= PACE_LOW_REMAINING_THRESHOLD)) {
                return;
            }
        } else {
            if (!tryAcquirePrefetchBudget(key, now)) return;
        }

        InFlightSlot slot = new InFlightSlot();
        if (IN_FLIGHT.putIfAbsent(key, slot) != null) {
            return;
        }
        try {
            Class<?> reqBuilderCls = Class.forName("okhttp3.Request$Builder");
            Object rb = reqBuilderCls.getConstructor().newInstance();
            reqBuilderCls.getMethod("url", String.class).invoke(rb, urlStr);
            reqBuilderCls.getMethod("get").invoke(rb);
            Method addHeader = reqBuilderCls.getMethod("addHeader", String.class, String.class);
            for (Map.Entry<String, String> entry : authHeaders.entrySet()) {
                addHeader.invoke(rb, entry.getKey(), entry.getValue());
            }
            Object req = reqBuilderCls.getMethod("build").invoke(rb);
            Class<?> reqCls = Class.forName("okhttp3.Request");
            Object call = client.getClass().getMethod("newCall", reqCls).invoke(client, req);
            Object resp = call.getClass().getMethod("execute").invoke(call);
            if (resp == null) return;
            try {
                int code = (Integer) resp.getClass().getMethod("code").invoke(resp);
                Object respHeaders = resp.getClass().getMethod("headers").invoke(resp);
                updateQuotaFromHeaders(code, respHeaders, nowMs());
                try {
                    RateLimit.reply(code, respHeaders);
                    ApiUsage.record(code, respHeaders);
                } catch (Throwable ignored) {
                }
                if (code == 200) {
                    Object respBody = resp.getClass().getMethod("body").invoke(resp);
                    String text = respBody != null
                            ? String.valueOf(respBody.getClass().getMethod("string").invoke(respBody))
                            : "";
                    if (!text.isEmpty() && acct.equals(sAccountKey)) {
                        String msg = String.valueOf(resp.getClass().getMethod("message").invoke(resp));
                        String proto = normalizeProtocol(
                                String.valueOf(resp.getClass().getMethod("protocol").invoke(resp)));
                        long ttl = kind == KIND_COMMENT_THREAD
                                ? COMMENT_TTL_MS
                                : (kind == KIND_FEED_FIRST_PAGE ? FEED_FIRST_TTL_MS : FEED_NEXT_TTL_MS);
                        Object parsedNode = tryPreParseJsonNode(text);
                        CachedReply reply = new CachedReply(
                                text, sanitizeHeaders(respHeaders), code, msg, proto, nowMs() + ttl, parsedNode);
                        slot.reply = reply;
                        putCached(key, reply);
                        if (kind == KIND_COMMENT_THREAD && isPrefetchEnabled()) {
                            final String threadText = text;
                            try {
                                prefetchPool().execute(() ->
                                        CommentMedia.prewarmFromCommentJson(appContext(), threadText));
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
            } finally {
                try {
                    resp.getClass().getMethod("close").invoke(resp);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        } finally {
            slot.latch.countDown();
            IN_FLIGHT.remove(key, slot);
        }
    }

    // ------------------------------------------------------------------
    // Prefetch budget guard (12 / 30s, remaining > 40, dedup 120s)
    // ------------------------------------------------------------------

    static boolean tryAcquirePrefetchBudget(String dedupKey, long now) {
        return tryAcquirePrefetchBudget(
                dedupKey, now, isEnabled() && isPrefetchEnabled(),
                isExternalRateLimitBlocked(), sCooldownUntilMs, sLastRemaining);
    }

    static boolean tryAcquirePrefetchBudget(
            String dedupKey,
            long now,
            boolean enabled,
            boolean externalBlocked,
            long cooldownUntil,
            int lastRemaining
    ) {
        if (!enabled || externalBlocked || now < cooldownUntil) return false;
        if (lastRemaining >= 0 && lastRemaining < PREFETCH_MIN_REMAINING) return false;
        synchronized (BUDGET_LOCK) {
            if (dedupKey != null) {
                Long prev = RECENT_PREFETCHED.get(dedupKey);
                if (prev != null && now - prev < PREFETCH_DEDUP_TTL_MS) {
                    return false;
                }
            }
            while (!PREFETCH_TIMESTAMPS.isEmpty() && now - PREFETCH_TIMESTAMPS.peekFirst() >= PREFETCH_WINDOW_MS) {
                PREFETCH_TIMESTAMPS.pollFirst();
            }
            if (PREFETCH_TIMESTAMPS.size() >= MAX_PREFETCHES_PER_WINDOW) {
                return false;
            }
            PREFETCH_TIMESTAMPS.addLast(now);
            if (dedupKey != null) {
                while (RECENT_PREFETCHED.size() >= MAX_DEDUP_KEYS) {
                    Iterator<String> it = RECENT_PREFETCHED.keySet().iterator();
                    if (it.hasNext()) {
                        it.next();
                        it.remove();
                    } else {
                        break;
                    }
                }
                RECENT_PREFETCHED.put(dedupKey, now);
            }
            return true;
        }
    }

    private static boolean isExternalRateLimitBlocked() {
        try {
            return RateLimit.blocked();
        } catch (Throwable ignored) {
            return false;
        }
    }

    static void resetBudgetForTest() {
        synchronized (BUDGET_LOCK) {
            PREFETCH_TIMESTAMPS.clear();
            RECENT_PREFETCHED.clear();
        }
        sLastRemaining = -1;
        sCooldownUntilMs = 0L;
    }

    // ------------------------------------------------------------------
    // Pure URL classification, canonicalization & JSON scanning
    // ------------------------------------------------------------------

    static int classifyUrl(URL url) {
        if (url == null) return KIND_NONE;
        String host = url.getHost();
        if (host == null || !"oauth.reddit.com".equalsIgnoreCase(host)) return KIND_NONE;
        String path = url.getPath();
        if (path == null) return KIND_NONE;
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.contains("/api/") || lower.contains("/by_id/") || lower.contains("access_token")) {
            return KIND_NONE;
        }
        if (lower.contains("/comments/")) {
            // Skip focused single-comment context requests to keep cache focused on full threads.
            String query = url.getQuery();
            if (query != null && query.contains("comment=")) {
                return KIND_NONE;
            }
            return KIND_COMMENT_THREAD;
        }
        if (isFeedListingPath(lower)) {
            return hasQueryParam(url.getQuery(), "after") ? KIND_FEED_NEXT_PAGE : KIND_FEED_FIRST_PAGE;
        }
        return KIND_NONE;
    }

    static boolean isFeedListingUrl(URL url) {
        if (url == null) return false;
        String host = url.getHost();
        if (host == null || !"oauth.reddit.com".equalsIgnoreCase(host)) return false;
        String path = url.getPath();
        return path != null && isFeedListingPath(path.toLowerCase(Locale.ROOT));
    }

    private static boolean isFeedListingPath(String lowerPath) {
        String p = lowerPath.endsWith(".json")
                ? lowerPath.substring(0, lowerPath.length() - 5)
                : lowerPath;
        if (p.isEmpty() || "/".equals(p)) return true;
        if (p.contains("/api/") || p.contains("/comments/") || p.contains("/by_id/")
                || p.contains("/message/") || p.contains("/prefs") || p.contains("/wiki/")
                || p.contains("/about") || p.contains("/subreddits/")) {
            return false;
        }
        return p.startsWith("/r/")
                || p.startsWith("/m/")
                || p.startsWith("/me/m/")
                || p.contains("/m/")
                || p.startsWith("/user/")
                || p.startsWith("/u/")
                || p.equals("/hot")
                || p.equals("/best")
                || p.equals("/new")
                || p.equals("/top")
                || p.equals("/rising")
                || p.equals("/controversial")
                || p.equals("/search")
                || p.endsWith("/hot")
                || p.endsWith("/best")
                || p.endsWith("/new")
                || p.endsWith("/top")
                || p.endsWith("/rising")
                || p.endsWith("/controversial");
    }

    static String canonicalKey(String accountKey, URL url) {
        String acct = (accountKey == null || accountKey.isEmpty()) ? "anon" : accountKey;
        String path = url.getPath() == null ? "/" : url.getPath();
        if (path.endsWith(".json")) {
            path = path.substring(0, path.length() - 5);
        }
        TreeMap<String, String> sorted = new TreeMap<>();
        String query = url.getQuery();
        if (query != null && !query.isEmpty()) {
            for (String pair : query.split("&")) {
                if (pair.isEmpty()) continue;
                int eq = pair.indexOf('=');
                String k = eq >= 0 ? urlDecode(pair.substring(0, eq)) : urlDecode(pair);
                String v = eq >= 0 ? urlDecode(pair.substring(eq + 1)) : "";
                sorted.put(k, v);
            }
        }
        StringBuilder sb = new StringBuilder(128);
        sb.append(acct).append('|').append(url.getHost().toLowerCase(Locale.ROOT)).append(path);
        if (!sorted.isEmpty()) {
            sb.append('?');
            boolean first = true;
            for (Map.Entry<String, String> e : sorted.entrySet()) {
                if (!first) sb.append('&');
                first = false;
                sb.append(e.getKey()).append('=').append(e.getValue());
            }
        }
        return sb.toString();
    }

    private static boolean hasQueryParam(String query, String name) {
        if (query == null || query.isEmpty()) return false;
        String prefix = name + "=";
        for (String pair : query.split("&")) {
            if (pair.startsWith(prefix) && pair.length() > prefix.length()) {
                return true;
            }
        }
        return false;
    }

    private static String urlDecode(String s) {
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (Throwable ignored) {
            return s;
        }
    }

    private static String urlEncode(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (Throwable ignored) {
            return s;
        }
    }

    private static void learnCommentParams(URL url) {
        String query = url.getQuery();
        if (query == null || query.isEmpty()) return;
        Map<String, String> learned = new LinkedHashMap<>();
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            String k = urlDecode(pair.substring(0, eq));
            String v = urlDecode(pair.substring(eq + 1));
            if ("sort".equals(k) || "comment".equals(k) || "context".equals(k)) continue;
            learned.put(k, v);
        }
        if (!learned.isEmpty()) {
            sLearnedCommentParams = Collections.unmodifiableMap(learned);
        }
    }

    static String buildCommentUrl(String postId, String sort, Map<String, String> learnedParams) {
        TreeMap<String, String> params = new TreeMap<>();
        if (learnedParams != null && !learnedParams.isEmpty()) {
            params.putAll(learnedParams);
        } else {
            params.put("always_show_media", "true");
            params.put("limit", String.valueOf(defaultCommentLimit()));
            if (defaultProfileImg()) {
                params.put("profile_img", "true");
            }
        }
        params.put("sort", (sort != null && !sort.isEmpty()) ? sort : "confidence");
        StringBuilder sb = new StringBuilder(128);
        sb.append("https://oauth.reddit.com/comments/").append(postId).append('?');
        boolean first = true;
        for (Map.Entry<String, String> e : params.entrySet()) {
            if (!first) sb.append('&');
            first = false;
            sb.append(urlEncode(e.getKey())).append('=').append(urlEncode(e.getValue()));
        }
        return sb.toString();
    }

    /** Matches Joey's Ln9/j;.h(Submission) exactly so cold-start prefetches hit the cache. */
    static String resolvePrefetchSort(String defaultSortEnumName, String postSuggestedSort) {
        if (defaultSortEnumName == null || defaultSortEnumName.isEmpty()
                || "suggested".equalsIgnoreCase(defaultSortEnumName)) {
            if (postSuggestedSort != null && !postSuggestedSort.isEmpty()) {
                return postSuggestedSort.toLowerCase(Locale.ROOT);
            }
            return "confidence";
        }
        if ("blank".equalsIgnoreCase(defaultSortEnumName)) {
            return "confidence";
        }
        return defaultSortEnumName.toLowerCase(Locale.ROOT);
    }

    private static String rawDefaultCommentSortName() {
        try {
            Class<?> mbb = Class.forName("mb.b");
            Object inst = mbb.getMethod("j").invoke(null);
            Object sortEnum = mbb.getMethod("h").invoke(inst);
            if (sortEnum instanceof Enum) {
                return ((Enum<?>) sortEnum).name();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String defaultCommentSort() {
        return resolvePrefetchSort(rawDefaultCommentSortName(), null);
    }

    private static int defaultCommentLimit() {
        try {
            Class<?> mbd = Class.forName("mb.d");
            Object inst = mbd.getMethod("c").invoke(null);
            boolean custom = (Boolean) mbd.getMethod("z").invoke(inst);
            if (custom) {
                int raw = (Integer) mbd.getMethod("d").invoke(inst);
                Class<?> n9j = Class.forName("n9.j");
                return (Integer) n9j.getMethod("m", int.class).invoke(null, raw);
            }
        } catch (Throwable ignored) {
        }
        return 500;
    }

    private static boolean defaultProfileImg() {
        try {
            Class<?> mbb = Class.forName("mb.b");
            Object inst = mbb.getMethod("j").invoke(null);
            return (Boolean) mbb.getMethod("J").invoke(inst);
        } catch (Throwable ignored) {
            return false;
        }
    }

    static String buildNextPageUrl(URL currentFeedUrl, String afterToken) {
        if (currentFeedUrl == null || afterToken == null || afterToken.isEmpty()) return null;
        TreeMap<String, String> params = new TreeMap<>();
        String query = currentFeedUrl.getQuery();
        if (query != null && !query.isEmpty()) {
            for (String pair : query.split("&")) {
                if (pair.isEmpty()) continue;
                int eq = pair.indexOf('=');
                String k = eq >= 0 ? urlDecode(pair.substring(0, eq)) : urlDecode(pair);
                String v = eq >= 0 ? urlDecode(pair.substring(eq + 1)) : "";
                if ("before".equals(k)) continue;
                params.put(k, v);
            }
        }
        params.put("after", afterToken);
        StringBuilder sb = new StringBuilder(160);
        sb.append(currentFeedUrl.getProtocol()).append("://").append(currentFeedUrl.getHost());
        if (currentFeedUrl.getPort() > 0) sb.append(':').append(currentFeedUrl.getPort());
        sb.append(currentFeedUrl.getPath());
        sb.append('?');
        boolean first = true;
        for (Map.Entry<String, String> e : params.entrySet()) {
            if (!first) sb.append('&');
            first = false;
            sb.append(urlEncode(e.getKey())).append('=').append(urlEncode(e.getValue()));
        }
        return sb.toString();
    }

    /** Pure-Java scanner for Reddit listing JSON "after": "t3_..." (no org.json dependency). */
    static String extractAfterToken(String json) {
        if (json == null || json.isEmpty()) return null;
        // Reddit puts "after" near the start or end of listing "data" object.
        String token = findJsonStringField(json, "after", 0);
        if (token != null && (token.startsWith("t3_") || token.startsWith("t1_"))) {
            return token;
        }
        return null;
    }

    static final class PostRef {
        final String id;
        final String suggestedSort;

        PostRef(String id, String suggestedSort) {
            this.id = id;
            this.suggestedSort = suggestedSort;
        }
    }

    /** Pure-Java scanner extracting up to maxCount post IDs from a Reddit listing JSON. */
    static List<PostRef> extractFeedPosts(String json, int maxCount) {
        if (json == null || json.isEmpty() || maxCount <= 0) {
            return Collections.emptyList();
        }
        List<PostRef> out = new ArrayList<>(Math.min(maxCount, 8));
        String marker = "\"kind\": \"t3\"";
        String markerCompact = "\"kind\":\"t3\"";
        int idx = 0;
        while (out.size() < maxCount) {
            int p1 = json.indexOf(marker, idx);
            int p2 = json.indexOf(markerCompact, idx);
            int found;
            if (p1 < 0 && p2 < 0) break;
            if (p1 < 0) found = p2;
            else if (p2 < 0) found = p1;
            else found = Math.min(p1, p2);

            int nextBoundary = json.indexOf(marker, found + 10);
            int nextCompact = json.indexOf(markerCompact, found + 10);
            int end = json.length();
            if (nextBoundary > found && nextBoundary < end) end = nextBoundary;
            if (nextCompact > found && nextCompact < end) end = nextCompact;
            String slice = json.substring(found, Math.min(end, found + 16_384));

            String id = findJsonStringField(slice, "id", 0);
            if (id != null && id.length() >= 4 && id.length() <= 12 && isBase36(id)) {
                String suggested = findJsonStringField(slice, "suggested_sort", 0);
                out.add(new PostRef(id, suggested));
            }
            idx = found + 10;
        }
        return out;
    }

    private static String findJsonStringField(String text, String fieldName, int fromIndex) {
        String key = "\"" + fieldName + "\"";
        int search = fromIndex;
        while (search < text.length()) {
            int pos = text.indexOf(key, search);
            if (pos < 0) return null;
            int i = pos + key.length();
            while (i < text.length() && isJsonWhitespace(text.charAt(i))) i++;
            if (i >= text.length() || text.charAt(i) != ':') {
                search = pos + key.length();
                continue;
            }
            i++;
            while (i < text.length() && isJsonWhitespace(text.charAt(i))) i++;
            if (i >= text.length()) return null;
            if (text.charAt(i) == 'n') return null; // null
            if (text.charAt(i) != '"') {
                search = i + 1;
                continue;
            }
            int start = i + 1;
            int end = start;
            while (end < text.length()) {
                char c = text.charAt(end);
                if (c == '\\') {
                    end += 2;
                    continue;
                }
                if (c == '"') {
                    return text.substring(start, end);
                }
                end++;
            }
            return null;
        }
        return null;
    }

    private static boolean isJsonWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r';
    }

    private static boolean isBase36(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9'))) return false;
        }
        return true;
    }

    // ------------------------------------------------------------------
    // Bounded RAM LRU response cache & invalidation
    // ------------------------------------------------------------------

    static final class CachedReply {
        final String body;
        final Object sanitizedHeaders;
        final int code;
        final String message;
        final String protocol;
        final long expiresAtMs;
        final Object parsedJsonNode;

        CachedReply(String body, Object sanitizedHeaders, int code, String message, String protocol, long expiresAtMs) {
            this(body, sanitizedHeaders, code, message, protocol, expiresAtMs, null);
        }

        CachedReply(String body, Object sanitizedHeaders, int code, String message, String protocol,
                    long expiresAtMs, Object parsedJsonNode) {
            this.body = body;
            this.sanitizedHeaders = sanitizedHeaders;
            this.code = code;
            this.message = message;
            this.protocol = protocol;
            this.expiresAtMs = expiresAtMs;
            this.parsedJsonNode = parsedJsonNode;
        }
    }

    static final class InFlightSlot {
        final CountDownLatch latch = new CountDownLatch(1);
        volatile CachedReply reply;
    }

    static CachedReply getCached(String key, long now) {
        synchronized (CACHE_LOCK) {
            CachedReply entry = RESPONSE_CACHE.get(key);
            if (entry == null) return null;
            if (now >= entry.expiresAtMs) {
                RESPONSE_CACHE.remove(key);
                sTotalCacheChars -= entry.body.length();
                if (sTotalCacheChars < 0) sTotalCacheChars = 0;
                return null;
            }
            return entry;
        }
    }

    static void putCached(String key, CachedReply entry) {
        if (entry == null || entry.body == null) return;
        if (entry.body.length() > MAX_TOTAL_CHARS / 2) return;
        synchronized (CACHE_LOCK) {
            CachedReply prev = RESPONSE_CACHE.put(key, entry);
            if (prev != null) {
                sTotalCacheChars -= prev.body.length();
            }
            sTotalCacheChars += entry.body.length();
            while ((RESPONSE_CACHE.size() > MAX_CACHE_ENTRIES || sTotalCacheChars > MAX_TOTAL_CHARS)
                    && !RESPONSE_CACHE.isEmpty()) {
                Iterator<Map.Entry<String, CachedReply>> it = RESPONSE_CACHE.entrySet().iterator();
                Map.Entry<String, CachedReply> eldest = it.next();
                sTotalCacheChars -= eldest.getValue().body.length();
                it.remove();
            }
            if (sTotalCacheChars < 0) sTotalCacheChars = 0;
        }
    }

    static int cacheSizeForTest() {
        synchronized (CACHE_LOCK) {
            return RESPONSE_CACHE.size();
        }
    }

    static int cacheCharsForTest() {
        synchronized (CACHE_LOCK) {
            return sTotalCacheChars;
        }
    }

    static void onMutationRequest(URL url) {
        onMutationRequest(null, url);
    }

    static void onMutationRequest(Object request, URL url) {
        if (url == null || url.getPath() == null) return;
        String body = request != null ? readRequestBodyText(request) : null;
        onMutationInternal(url.getPath(), url.getQuery(), body);
    }

    static void onMutationRequestForTest(String path, String formBody) {
        onMutationInternal(path, null, formBody);
    }

    private static void onMutationInternal(String path, String query, String formBody) {
        if (path == null) return;
        String lower = path.toLowerCase(Locale.ROOT);
        boolean isMutation = false;
        for (String m : MUTATION_PATHS) {
            if (lower.contains(m)) {
                isMutation = true;
                break;
            }
        }
        if (!isMutation) return;

        if (lower.contains("/api/hide") || lower.contains("/api/unhide")) {
            invalidateAllFeeds();
            return;
        }

        String target = extractMutationTargetFullname(query, formBody);
        if (lower.contains("/api/vote") || lower.contains("/api/save") || lower.contains("/api/unsave")) {
            if (target != null && target.startsWith("t3_") && target.length() > 3) {
                invalidatePostComments(target.substring(3));
                invalidateAllFeeds();
                return;
            }
            if (target != null && target.startsWith("t1_")) {
                String recent = MoreComments.recentPostId();
                if (recent != null && !recent.isEmpty()) {
                    invalidatePostComments(recent);
                } else {
                    invalidateAllComments();
                }
                return;
            }
            invalidateAllFeeds();
            return;
        }

        // Comment/edit/delete mutations.
        if (target != null && target.startsWith("t3_") && target.length() > 3) {
            invalidatePostComments(target.substring(3));
            return;
        }
        String recent = MoreComments.recentPostId();
        if (recent != null && !recent.isEmpty()) {
            invalidatePostComments(recent);
        } else {
            invalidateAllComments();
        }
    }

    private static String extractMutationTargetFullname(String query, String formBody) {
        String[] sources = {formBody, query};
        String[] keys = {"id", "thing_id", "parent"};
        for (String src : sources) {
            if (src == null || src.isEmpty()) continue;
            for (String pair : src.split("&")) {
                int eq = pair.indexOf('=');
                if (eq <= 0) continue;
                String k = urlDecode(pair.substring(0, eq));
                for (String targetKey : keys) {
                    if (targetKey.equals(k)) {
                        String v = urlDecode(pair.substring(eq + 1)).trim();
                        if (!v.isEmpty()) return v;
                    }
                }
            }
        }
        return null;
    }

    private static String readRequestBodyText(Object request) {
        try {
            Method bodyM = sRequestBody;
            if (bodyM == null) {
                bodyM = request.getClass().getMethod("b");
                sRequestBody = bodyM;
            }
            Object body = bodyM.invoke(request);
            if (body == null) return null;
            for (Field f : body.getClass().getDeclaredFields()) {
                if (f.getType() != byte[].class) continue;
                f.setAccessible(true);
                byte[] bytes = (byte[]) f.get(body);
                if (bytes != null && bytes.length > 0) {
                    return new String(bytes, StandardCharsets.UTF_8);
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    static void invalidateAllFeeds() {
        synchronized (CACHE_LOCK) {
            Iterator<Map.Entry<String, CachedReply>> it = RESPONSE_CACHE.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, CachedReply> e = it.next();
                if (!e.getKey().contains("/comments/")) {
                    sTotalCacheChars -= e.getValue().body.length();
                    it.remove();
                }
            }
            if (sTotalCacheChars < 0) sTotalCacheChars = 0;
        }
        synchronized (BUDGET_LOCK) {
            Iterator<String> it = RECENT_PREFETCHED.keySet().iterator();
            while (it.hasNext()) {
                if (!it.next().contains("/comments/")) {
                    it.remove();
                }
            }
        }
    }

    static void invalidatePostComments(String postId) {
        if (postId == null || postId.isEmpty()) return;
        String needle = "/comments/" + postId;
        synchronized (CACHE_LOCK) {
            Iterator<Map.Entry<String, CachedReply>> it = RESPONSE_CACHE.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, CachedReply> e = it.next();
                String k = e.getKey();
                if (k.contains(needle + "?") || k.endsWith(needle)) {
                    sTotalCacheChars -= e.getValue().body.length();
                    it.remove();
                }
            }
            if (sTotalCacheChars < 0) sTotalCacheChars = 0;
        }
        synchronized (BUDGET_LOCK) {
            Iterator<String> it = RECENT_PREFETCHED.keySet().iterator();
            while (it.hasNext()) {
                String k = it.next();
                if (k.contains(needle + "?") || k.endsWith(needle)) {
                    it.remove();
                }
            }
        }
    }

    static void invalidateAllComments() {
        synchronized (CACHE_LOCK) {
            Iterator<Map.Entry<String, CachedReply>> it = RESPONSE_CACHE.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, CachedReply> e = it.next();
                if (e.getKey().contains("/comments/")) {
                    sTotalCacheChars -= e.getValue().body.length();
                    it.remove();
                }
            }
            if (sTotalCacheChars < 0) sTotalCacheChars = 0;
        }
        synchronized (BUDGET_LOCK) {
            Iterator<String> it = RECENT_PREFETCHED.keySet().iterator();
            while (it.hasNext()) {
                if (it.next().contains("/comments/")) {
                    it.remove();
                }
            }
        }
    }

    /** Test helper simulating in-flight coalescing across two threads. */
    static InFlightSlot registerInFlightForTest(String key) {
        InFlightSlot slot = new InFlightSlot();
        IN_FLIGHT.put(key, slot);
        return slot;
    }

    static CachedReply awaitInFlightForTest(String key, long timeoutMs) {
        InFlightSlot slot = IN_FLIGHT.get(key);
        if (slot == null) return getCached(key, nowMs());
        try {
            slot.latch.await(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
        return slot.reply != null ? slot.reply : getCached(key, nowMs());
    }

    static void completeInFlightForTest(String key, CachedReply reply) {
        InFlightSlot slot = IN_FLIGHT.get(key);
        if (slot != null) {
            slot.reply = reply;
            if (reply != null) putCached(key, reply);
            slot.latch.countDown();
            IN_FLIGHT.remove(key, slot);
        }
    }

    // ------------------------------------------------------------------
    // Headers, quota & reflection helpers
    // ------------------------------------------------------------------

    private static void updateQuotaFromHeaders(int code, Object headers, long now) {
        if (headers == null) return;
        try {
            String rem = getHeader(headers, "x-ratelimit-remaining");
            if (rem != null) {
                sLastRemaining = (int) Math.floor(Double.parseDouble(rem.trim()));
            }
            if (code == 429) {
                String reset = getHeader(headers, "x-ratelimit-reset");
                if (reset == null) reset = getHeader(headers, "retry-after");
                long waitSec = 30L;
                if (reset != null) {
                    try {
                        waitSec = Math.max(1L, Math.min(600L, (long) Math.ceil(Double.parseDouble(reset.trim()))));
                    } catch (Throwable ignored) {
                    }
                }
                sCooldownUntilMs = Math.max(sCooldownUntilMs, now + waitSec * 1000L + 1000L);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void captureAuthHeaders(Object adapter, Object request) {
        try {
            Map<String, String> captured = new HashMap<>();
            if (adapter != null) {
                Field mapField = findField(adapter.getClass(), "c");
                if (mapField != null) {
                    Object m = mapField.get(adapter);
                    if (m instanceof Map) {
                        for (Map.Entry<?, ?> e : ((Map<?, ?>) m).entrySet()) {
                            if (e.getKey() instanceof String && e.getValue() instanceof String) {
                                String k = (String) e.getKey();
                                if (isAuthOrUaHeader(k)) captured.put(k, (String) e.getValue());
                            }
                        }
                    }
                }
            }
            Object reqHeaders = getRequestHeaders(request);
            if (reqHeaders != null) {
                int size = (Integer) reqHeaders.getClass().getMethod("size").invoke(reqHeaders);
                Method nameM = reqHeaders.getClass().getMethod("name", int.class);
                Method valM = reqHeaders.getClass().getMethod("value", int.class);
                for (int i = 0; i < size; i++) {
                    String k = String.valueOf(nameM.invoke(reqHeaders, i));
                    if (isAuthOrUaHeader(k)) {
                        captured.put(k, String.valueOf(valM.invoke(reqHeaders, i)));
                    }
                }
            }
            if (hasHeaderIgnoreCase(captured, "Authorization")) {
                sLastAuthHeaders = Collections.unmodifiableMap(captured);
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean isAuthOrUaHeader(String name) {
        return "Authorization".equalsIgnoreCase(name) || "User-Agent".equalsIgnoreCase(name);
    }

    private static boolean hasHeaderIgnoreCase(Map<String, String> map, String target) {
        for (String k : map.keySet()) {
            if (target.equalsIgnoreCase(k)) return true;
        }
        return false;
    }

    /** Strips x-ratelimit-* headers so cached hits never double-count ApiUsage or overwrite fresh quota. */
    private static Object sanitizeHeaders(Object headers) {
        if (headers == null) return null;
        try {
            Class<?> hbCls = sHeadersBuilderClass;
            if (hbCls == null) {
                hbCls = Class.forName("okhttp3.Headers$Builder");
                sHeadersBuilderAdd = hbCls.getMethod("add", String.class, String.class);
                sHeadersBuilderBuild = hbCls.getMethod("build");
                sHeadersBuilderClass = hbCls;
            }
            Object hb = hbCls.getConstructor().newInstance();
            int size = (Integer) headers.getClass().getMethod("size").invoke(headers);
            Method nameM = headers.getClass().getMethod("name", int.class);
            Method valM = headers.getClass().getMethod("value", int.class);
            for (int i = 0; i < size; i++) {
                String n = String.valueOf(nameM.invoke(headers, i));
                String lower = n.toLowerCase(Locale.ROOT);
                if ("x-ratelimit-used".equals(lower)
                        || "x-ratelimit-remaining".equals(lower)
                        || "x-ratelimit-reset".equals(lower)) {
                    continue;
                }
                String v = String.valueOf(valM.invoke(headers, i));
                sHeadersBuilderAdd.invoke(hb, n, v);
            }
            return sHeadersBuilderBuild.invoke(hb);
        } catch (Throwable ignored) {
            return headers;
        }
    }

    private static Object buildJrawResponse(Object request, CachedReply reply) throws Exception {
        Constructor<?> ctor = sJrawResponseCtor;
        if (ctor == null) {
            Class<?> mCls = Class.forName("net.dean.jraw.http.m");
            ctor = mCls.getDeclaredConstructor(
                    Class.forName("net.dean.jraw.http.f"),
                    String.class,
                    Class.forName("okhttp3.Headers"),
                    int.class,
                    String.class,
                    String.class);
            ctor.setAccessible(true);
            sJrawResponseCtor = ctor;
        }
        if (reply.parsedJsonNode != null) {
            PRE_PARSED_SLOT.set(new PreParsedSlot(reply.body, reply.parsedJsonNode));
        }
        try {
            return ctor.newInstance(
                    request,
                    reply.body,
                    reply.sanitizedHeaders,
                    reply.code,
                    reply.message,
                    reply.protocol
            );
        } finally {
            PRE_PARSED_SLOT.remove();
        }
    }

    static void setPreParsedSlotForTest(String body, Object node) {
        if (node == null) PRE_PARSED_SLOT.remove();
        else PRE_PARSED_SLOT.set(new PreParsedSlot(body, node));
    }

    /**
     * Hooked into net.dean.jraw.http.m.<init> in place of Lx7/a;->a(String).
     * Returns a background-pre-parsed Jackson JsonNode on cache hits, bypassing CPU parsing on tap.
     */
    public static Object parseJsonOrCached(String body) throws Exception {
        PreParsedSlot slot = PRE_PARSED_SLOT.get();
        if (slot != null) {
            PRE_PARSED_SLOT.remove();
            if (slot.node != null && (slot.body == body || (body != null && body.equals(slot.body)))) {
                return slot.node;
            }
        }
        Method parseM = getJacksonParseMethod();
        try {
            return parseM.invoke(null, body);
        } catch (java.lang.reflect.InvocationTargetException ite) {
            Throwable cause = ite.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            if (cause instanceof Error) throw (Error) cause;
            throw ite;
        }
    }

    static Object tryPreParseJsonNode(String body) {
        if (body == null || body.isEmpty()) return null;
        try {
            Method parseM = getJacksonParseMethod();
            return parseM.invoke(null, body);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Method getJacksonParseMethod() throws Exception {
        Method m = sJacksonParseMethod;
        if (m == null) {
            Class<?> cls = Class.forName("x7.a");
            m = cls.getMethod("a", String.class);
            sJacksonParseMethod = m;
        }
        return m;
    }

    private static Object getResponseJsonNode(Object resp) {
        try {
            Field f = sResponseJsonField;
            if (f == null) {
                f = findField(resp.getClass(), "c");
                sResponseJsonField = f;
            }
            return f != null ? f.get(resp) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String normalizeProtocol(String raw) {
        if (raw == null || raw.isEmpty()) return "HTTP/1.1";
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        if ("H2".equals(upper) || "HTTP_2".equals(upper) || "HTTP/2".equals(upper)) {
            return "HTTP/2";
        }
        return upper;
    }

    private static String getHeader(Object headers, String name) {
        try {
            Object val = headers.getClass().getMethod("get", String.class).invoke(headers, name);
            return val != null ? String.valueOf(val) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object getRequestUrl(Object req) throws Exception {
        Method m = sRequestUrl;
        if (m == null) {
            m = req.getClass().getMethod("g");
            sRequestUrl = m;
        }
        return m.invoke(req);
    }

    private static Object getRequestMethod(Object req) throws Exception {
        Method m = sRequestMethod;
        if (m == null) {
            m = req.getClass().getMethod("e");
            sRequestMethod = m;
        }
        return m.invoke(req);
    }

    private static Object getRequestHeaders(Object req) throws Exception {
        Method m = sRequestHeaders;
        if (m == null) {
            m = req.getClass().getMethod("d");
            sRequestHeaders = m;
        }
        return m.invoke(req);
    }

    private static int getResponseCode(Object resp) throws Exception {
        Method m = sResponseCode;
        if (m == null) {
            m = resp.getClass().getMethod("i");
            sResponseCode = m;
        }
        return (Integer) m.invoke(resp);
    }

    private static Object getResponseHeaders(Object resp) throws Exception {
        Method m = sResponseHeaders;
        if (m == null) {
            m = resp.getClass().getMethod("d");
            sResponseHeaders = m;
        }
        return m.invoke(resp);
    }

    private static String getResponseBody(Object resp) throws Exception {
        Method m = sResponseBody;
        if (m == null) {
            m = resp.getClass().getMethod("h");
            sResponseBody = m;
        }
        Object val = m.invoke(resp);
        return val instanceof String ? (String) val : null;
    }

    private static Object getResponseMessage(Object resp) {
        try {
            Field f = sResponseMessageField;
            if (f == null) {
                f = findField(resp.getClass(), "g");
                sResponseMessageField = f;
            }
            Object val = f != null ? f.get(resp) : null;
            return val != null ? val : "OK";
        } catch (Throwable ignored) {
            return "OK";
        }
    }

    private static Object getResponseProtocol(Object resp) {
        try {
            Method m = sResponseProtocol;
            if (m == null) {
                m = resp.getClass().getMethod("g");
                sResponseProtocol = m;
            }
            Object val = m.invoke(resp);
            return val != null ? val : "HTTP/1.1";
        } catch (Throwable ignored) {
            return "HTTP/1.1";
        }
    }

    private static Handler mainHandler() {
        Handler h = sMainHandler;
        if (h == null) {
            h = new Handler(Looper.getMainLooper());
            sMainHandler = h;
        }
        return h;
    }

    private static Field findField(Class<?> cls, String name) {
        for (Class<?> cur = cls; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            try {
                Field f = cur.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
            }
        }
        return null;
    }

    private static Class<?> getSglmClass() {
        if (sSglmClass != null) return sSglmClass;
        try {
            sSglmClass = Class.forName("androidx.recyclerview.widget.StaggeredGridLayoutManager");
        } catch (Throwable ignored) {
        }
        return sSglmClass;
    }

    private static Class<?> getLlmClass() {
        if (sLlmClass != null) return sLlmClass;
        try {
            sLlmClass = Class.forName("androidx.recyclerview.widget.LinearLayoutManager");
        } catch (Throwable ignored) {
        }
        return sLlmClass;
    }

    private static Class<?> getSubmissionClass() {
        if (sSubmissionClass != null) return sSubmissionClass;
        try {
            sSubmissionClass = Class.forName("net.dean.jraw.models.Submission");
        } catch (Throwable ignored) {
        }
        return sSubmissionClass;
    }
}
