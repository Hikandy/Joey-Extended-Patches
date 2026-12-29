package app.mightymorphing.extension.joey;

import android.app.KeyguardManager;
import android.content.Context;
import android.os.Build;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.View;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Replaces Joey's removed `/api/trending_searches_v1` and retired `r/trendingsubreddits`
 * endpoints in the right sidebar's Trending tab (All / Frontpage / Popular) with Reddit's
 * working OAuth `/r/popular/rising` feed (falling back once to `/r/popular/top?t=hour` only
 * if rising is empty).
 *
 * <p>Battery safeguards:
 * <ul>
 *   <li>Dead endpoint is completely replaced — zero wasted failed requests.</li>
 *   <li>15-minute in-memory cache scoped by (account, nsfwAllowed) — zero extra radio wakeups.</li>
 *   <li>Explicit pull-to-refresh uses a 15-second cooldown to prevent double-pull spam.</li>
 *   <li>Screen-off/locked guard returns cached/empty data without waking the network.</li>
 *   <li>In-flight deduplication and cached reflection handles; zero background timers.</li>
 *   <li>`fetchTrendingSubreddits` reuses the exact same cached response (zero extra API calls).</li>
 * </ul>
 */
public final class TrendingFeed {
    static final long CACHE_TTL_MS = 15L * 60L * 1000L;
    static final long REFRESH_COOLDOWN_MS = 15_000L;
    private static final int FETCH_LIMIT = 15;
    private static final int MAX_FLAIR_LEN = 24;
    private static final String SEP = " \u00b7 ";
    private static final String[] EMPTY_ARGS = new String[0];

    private static final Object FETCH_LOCK = new Object();
    private static volatile Object sCachedList;
    private static volatile List<String> sCachedSubreddits = Collections.emptyList();
    private static volatile long sCachedAtElapsedMs = -1L;
    private static volatile String sCachedKey;
    private static volatile boolean sForceRefreshRequested;

    private static volatile Handles sHandles;
    private static volatile ClickHandles sClickHandles;

    private TrendingFeed() {
    }

    private static final class Handles {
        final ClassLoader loader;
        final Method mNewBuilder;
        final Method mExecute;
        final Method mPath;
        final Method mQuery;
        final Method mBuild;
        final Method mJson;

        final Object mapper;
        final Method mCreateObjectNode;
        final Method mCreateArrayNode;
        final Method mNodeGet;
        final Method mNodeIterator;
        final Method mNodeAsText;
        final Method mNodeAsLong;
        final Method mNodeAsBoolean;
        final Method mNodeIsNull;
        final Method mObjPutString;
        final Method mObjPutBool;
        final Method mObjSet;
        final Method mArrAdd;

        final Constructor<?> cTrendingList;
        final Method mNsfwAllowed;
        final Method mAccountMgrGet;
        final Method mAccountMgrName;

        Handles(ClassLoader cl, Class<?> clientClass) throws Exception {
            this.loader = cl;
            Class<?> reqClass = Class.forName("net.dean.jraw.http.f", true, cl);
            Class<?> builderClass = Class.forName("net.dean.jraw.http.f$b", true, cl);
            Class<?> respClass = Class.forName("net.dean.jraw.http.m", true, cl);
            Class<?> jsonClass = Class.forName("com.fasterxml.jackson.databind.JsonNode", true, cl);
            Class<?> objNodeClass = Class.forName("com.fasterxml.jackson.databind.node.ObjectNode", true, cl);
            Class<?> arrNodeClass = Class.forName("com.fasterxml.jackson.databind.node.ArrayNode", true, cl);
            Class<?> mapperClass = Class.forName("com.fasterxml.jackson.databind.ObjectMapper", true, cl);
            Class<?> listClass = Class.forName("net.dean.jraw.models.TrendingSearch.TrendingList", true, cl);

            this.mNewBuilder = clientClass.getMethod("b");
            this.mExecute = clientClass.getMethod("a", reqClass);
            this.mPath = builderClass.getMethod("w", String.class, String[].class);
            this.mQuery = builderClass.getMethod("B", Map.class);
            this.mBuild = builderClass.getMethod("i");
            this.mJson = respClass.getMethod("e");

            this.mapper = mapperClass.getConstructor().newInstance();
            this.mCreateObjectNode = mapperClass.getMethod("createObjectNode");
            this.mCreateArrayNode = mapperClass.getMethod("createArrayNode");
            this.mNodeGet = jsonClass.getMethod("get", String.class);
            this.mNodeIterator = jsonClass.getMethod("iterator");
            this.mNodeAsText = jsonClass.getMethod("asText");
            this.mNodeAsLong = jsonClass.getMethod("asLong");
            this.mNodeAsBoolean = jsonClass.getMethod("asBoolean");
            this.mNodeIsNull = jsonClass.getMethod("isNull");
            this.mObjPutString = objNodeClass.getMethod("put", String.class, String.class);
            this.mObjPutBool = objNodeClass.getMethod("put", String.class, boolean.class);
            this.mObjSet = objNodeClass.getMethod("set", String.class, jsonClass);
            this.mArrAdd = arrNodeClass.getMethod("add", jsonClass);

            this.cTrendingList = listClass.getConstructor(jsonClass);

            Method nsfw = null;
            try {
                nsfw = Class.forName("za.a", true, cl).getMethod("u");
            } catch (Throwable ignored) {
            }
            this.mNsfwAllowed = nsfw;

            Method mgrGet = null;
            Method mgrName = null;
            try {
                Class<?> mgr = Class.forName("e9.c", true, cl);
                mgrGet = mgr.getMethod("q");
                mgrName = mgr.getMethod("o");
            } catch (Throwable ignored) {
            }
            this.mAccountMgrGet = mgrGet;
            this.mAccountMgrName = mgrName;
        }
    }

    private static final class ClickHandles {
        final ClassLoader loader;
        final Field fClickAdapter;
        final Field fClickHolder;
        final Field fAdapterItems;
        final Method mAdapterPos;
        final Method mItemQuery;
        final Method mOpenLink;

        ClickHandles(ClassLoader cl, Class<?> clickClass) throws Exception {
            this.loader = cl;
            this.fClickAdapter = clickClass.getDeclaredField("f");
            this.fClickAdapter.setAccessible(true);
            this.fClickHolder = clickClass.getDeclaredField("e");
            this.fClickHolder.setAccessible(true);

            Class<?> adapterClass = Class.forName("qd.p", true, cl);
            this.fAdapterItems = adapterClass.getDeclaredField("j");
            this.fAdapterItems.setAccessible(true);

            Class<?> vhClass = Class.forName("androidx.recyclerview.widget.RecyclerView$c0", true, cl);
            this.mAdapterPos = vhClass.getMethod("getAbsoluteAdapterPosition");

            Class<?> itemClass = Class.forName("net.dean.jraw.models.TrendingSearch.TrendingItem", true, cl);
            this.mItemQuery = itemClass.getMethod("r");

            Class<?> linkClass = Class.forName("fb.a", true, cl);
            this.mOpenLink = linkClass.getMethod(
                    "F",
                    Context.class,
                    String.class,
                    String.class,
                    String.class,
                    boolean.class,
                    Boolean.class);
        }
    }

    private static Handles handles(Object redditClient) throws Exception {
        ClassLoader cl = redditClient.getClass().getClassLoader();
        Handles h = sHandles;
        if (h != null && h.loader == cl) return h;
        synchronized (TrendingFeed.class) {
            h = sHandles;
            if (h != null && h.loader == cl) return h;
            h = new Handles(cl, redditClient.getClass());
            sHandles = h;
            return h;
        }
    }

    private static ClickHandles clickHandles(Object clickListener) throws Exception {
        ClassLoader cl = clickListener.getClass().getClassLoader();
        ClickHandles ch = sClickHandles;
        if (ch != null && ch.loader == cl) return ch;
        synchronized (TrendingFeed.class) {
            ch = sClickHandles;
            if (ch != null && ch.loader == cl) return ch;
            ch = new ClickHandles(cl, clickListener.getClass());
            sClickHandles = ch;
            return ch;
        }
    }

    /** Hooked at entry of Lja/i0$a;.a()V (pull-to-refresh listener on Trending tab). */
    public static void requestRefresh() {
        sForceRefreshRequested = true;
    }

    /** Replaces Lr7/e;.v() — returns TrendingList built from OAuth /r/popular/rising. */
    public static Object fetchTrendingList(Object redditClient) {
        if (redditClient == null) return null;
        final Handles h;
        try {
            h = handles(redditClient);
        } catch (Throwable ignored) {
            return null;
        }

        boolean over18 = isNsfwAllowed(h);
        String cacheKey = currentAccount(h) + ":" + over18;
        long now = SystemClock.elapsedRealtime();
        boolean force = sForceRefreshRequested;

        if (sCachedList != null && cacheKey.equals(sCachedKey) && isCacheFresh(now, sCachedAtElapsedMs, force)) {
            if (force) sForceRefreshRequested = false;
            return sCachedList;
        }

        if (isScreenOffOrLocked()) {
            return sCachedList != null && cacheKey.equals(sCachedKey) ? sCachedList : buildEmptyList(h);
        }

        synchronized (FETCH_LOCK) {
            now = SystemClock.elapsedRealtime();
            force = sForceRefreshRequested;
            if (sCachedList != null && cacheKey.equals(sCachedKey) && isCacheFresh(now, sCachedAtElapsedMs, force)) {
                if (force) sForceRefreshRequested = false;
                return sCachedList;
            }
            sForceRefreshRequested = false;

            try {
                Object[] built = fetchAndBuild(redditClient, h, "/r/popular/rising", null, over18);
                int count = (Integer) built[2];
                if (count == 0) {
                    built = fetchAndBuild(redditClient, h, "/r/popular/top", "hour", over18);
                }
                Object trendingList = built[0];
                @SuppressWarnings("unchecked")
                List<String> subreddits = (List<String>) built[1];

                sCachedList = trendingList;
                sCachedSubreddits = Collections.unmodifiableList(subreddits);
                sCachedKey = cacheKey;
                sCachedAtElapsedMs = SystemClock.elapsedRealtime();
                return trendingList;
            } catch (Throwable ignored) {
                if (sCachedList != null && cacheKey.equals(sCachedKey)) {
                    return sCachedList;
                }
                return buildEmptyList(h);
            }
        }
    }

    /** Replaces Lr7/e;.w() — reuses the exact same cached Trending response (0 extra calls). */
    public static List<String> fetchTrendingSubreddits(Object redditClient) {
        if (redditClient == null) return Collections.emptyList();
        fetchTrendingList(redditClient);
        List<String> subs = sCachedSubreddits;
        return subs == null || subs.isEmpty() ? Collections.emptyList() : new ArrayList<>(subs);
    }

    /** Hooked at entry of Lqd/p$a;.a(View) — opens Reddit posts directly instead of broken search. */
    public static boolean onTrendingClick(Object clickListener, View view) {
        if (clickListener == null || view == null) return false;
        try {
            ClickHandles ch = clickHandles(clickListener);
            Object adapter = ch.fClickAdapter.get(clickListener);
            Object holder = ch.fClickHolder.get(clickListener);
            if (adapter == null || holder == null) return false;
            int pos = ((Integer) ch.mAdapterPos.invoke(holder)).intValue();
            if (pos < 0) return false;
            Object itemsObj = ch.fAdapterItems.get(adapter);
            if (!(itemsObj instanceof List)) return false;
            List<?> items = (List<?>) itemsObj;
            if (pos >= items.size()) return false;
            Object item = items.get(pos);
            if (item == null) return false;
            Object queryObj = ch.mItemQuery.invoke(item);
            if (!(queryObj instanceof String)) return false;
            String query = (String) queryObj;
            if (!isPermalink(query)) return false;
            String url = "https://www.reddit.com" + query;
            ch.mOpenLink.invoke(null, view.getContext(), url, null, null, Boolean.FALSE, null);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Object[] fetchAndBuild(
            Object redditClient,
            Handles h,
            String path,
            String timeParam,
            boolean over18) throws Exception {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("limit", String.valueOf(FETCH_LIMIT));
        params.put("sr_detail", "true");
        params.put("raw_json", "1");
        if (timeParam != null) {
            params.put("t", timeParam);
        }

        Object builder = h.mNewBuilder.invoke(redditClient);
        builder = h.mPath.invoke(builder, path, EMPTY_ARGS);
        builder = h.mQuery.invoke(builder, params);
        Object req = h.mBuild.invoke(builder);
        Object resp = h.mExecute.invoke(redditClient, req);
        Object root = h.mJson.invoke(resp);

        Object rootObj = h.mCreateObjectNode.invoke(h.mapper);
        Object itemsArr = h.mCreateArrayNode.invoke(h.mapper);
        LinkedHashSet<String> seenSubs = new LinkedHashSet<>();
        int added = 0;

        Object data = getNode(h, root, "data");
        Object children = getNode(h, data, "children");
        if (children != null) {
            Iterator<?> it = (Iterator<?>) h.mNodeIterator.invoke(children);
            while (it != null && it.hasNext()) {
                Object child = it.next();
                if (child == null) continue;
                String kind = getText(h, child, "kind");
                if (kind != null && !kind.isEmpty() && !"t3".equals(kind)) continue;
                Object childData = getNode(h, child, "data");
                if (childData == null) continue;
                if (getBool(h, childData, "stickied")) continue;
                boolean isNsfw = getBool(h, childData, "over_18");
                if (isNsfw && !over18) continue;

                String title = getText(h, childData, "title");
                String permalink = getText(h, childData, "permalink");
                if (title == null || title.isEmpty() || !isPermalink(permalink)) continue;

                String subreddit = getText(h, childData, "subreddit");
                long score = getLong(h, childData, "score");
                long comments = getLong(h, childData, "num_comments");
                String flair = getText(h, childData, "link_flair_text");
                String subtitle = formatSubtitle(flair, score, comments);

                // Replace child.data.title with formatted stats so Joey's qd.p.G renders
                // the headline on line 1 (display_string) and stats/flair on line 2 (title).
                h.mObjPutString.invoke(childData, "title", subtitle);

                Object wrapChildren = h.mCreateArrayNode.invoke(h.mapper);
                h.mArrAdd.invoke(wrapChildren, child);
                Object resultsData = h.mCreateObjectNode.invoke(h.mapper);
                h.mObjSet.invoke(resultsData, "children", wrapChildren);
                Object results = h.mCreateObjectNode.invoke(h.mapper);
                h.mObjSet.invoke(results, "data", resultsData);

                Object itemNode = h.mCreateObjectNode.invoke(h.mapper);
                h.mObjPutString.invoke(itemNode, "display_string", title);
                h.mObjPutString.invoke(itemNode, "query_string", permalink);
                h.mObjPutBool.invoke(itemNode, "brand_safe", !isNsfw);
                h.mObjSet.invoke(itemNode, "results", results);
                h.mArrAdd.invoke(itemsArr, itemNode);

                if (subreddit != null && !subreddit.isEmpty()) {
                    seenSubs.add(subreddit);
                }
                added++;
            }
        }

        h.mObjSet.invoke(rootObj, "trending_searches", itemsArr);
        Object trendingList = h.cTrendingList.newInstance(rootObj);
        return new Object[]{trendingList, new ArrayList<>(seenSubs), Integer.valueOf(added)};
    }

    private static Object buildEmptyList(Handles h) {
        try {
            Object rootObj = h.mCreateObjectNode.invoke(h.mapper);
            Object itemsArr = h.mCreateArrayNode.invoke(h.mapper);
            h.mObjSet.invoke(rootObj, "trending_searches", itemsArr);
            return h.cTrendingList.newInstance(rootObj);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object getNode(Handles h, Object node, String key) {
        if (node == null) return null;
        try {
            Object child = h.mNodeGet.invoke(node, key);
            if (child == null) return null;
            if (Boolean.TRUE.equals(h.mNodeIsNull.invoke(child))) return null;
            return child;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String getText(Handles h, Object node, String key) {
        Object child = getNode(h, node, key);
        if (child == null) return null;
        try {
            Object val = h.mNodeAsText.invoke(child);
            return val instanceof String ? (String) val : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static long getLong(Handles h, Object node, String key) {
        Object child = getNode(h, node, key);
        if (child == null) return 0L;
        try {
            Object val = h.mNodeAsLong.invoke(child);
            return val instanceof Number ? ((Number) val).longValue() : 0L;
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    private static boolean getBool(Handles h, Object node, String key) {
        Object child = getNode(h, node, key);
        if (child == null) return false;
        try {
            return Boolean.TRUE.equals(h.mNodeAsBoolean.invoke(child));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isNsfwAllowed(Handles h) {
        if (h.mNsfwAllowed == null) return false;
        try {
            return Boolean.TRUE.equals(h.mNsfwAllowed.invoke(null));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String currentAccount(Handles h) {
        if (h.mAccountMgrGet == null || h.mAccountMgrName == null) return "";
        try {
            Object mgr = h.mAccountMgrGet.invoke(null);
            if (mgr == null) return "";
            Object name = h.mAccountMgrName.invoke(mgr);
            return name instanceof String ? ((String) name).toLowerCase(Locale.US) : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static boolean isScreenOffOrLocked() {
        try {
            Context ctx = ModernUi.getContext();
            if (ctx == null) return false;
            if (Build.VERSION.SDK_INT >= 20) {
                PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
                if (pm != null && !pm.isInteractive()) return true;
            }
            KeyguardManager km = (KeyguardManager) ctx.getSystemService(Context.KEYGUARD_SERVICE);
            return km != null && km.isKeyguardLocked();
        } catch (Throwable ignored) {
            return false;
        }
    }

    static void resetForTest() {
        synchronized (FETCH_LOCK) {
            sCachedList = null;
            sCachedSubreddits = Collections.emptyList();
            sCachedAtElapsedMs = -1L;
            sCachedKey = null;
            sForceRefreshRequested = false;
        }
    }

    // -------------------------------------------------------------------------
    // Pure helpers (unit-tested directly)
    // -------------------------------------------------------------------------

    static boolean isCacheFresh(long nowElapsedMs, long cachedAtElapsedMs, boolean forceRefresh) {
        if (cachedAtElapsedMs < 0L) return false;
        long age = nowElapsedMs - cachedAtElapsedMs;
        if (age < 0L) return false;
        if (forceRefresh) return age < REFRESH_COOLDOWN_MS;
        return age < CACHE_TTL_MS;
    }

    static boolean isPermalink(String query) {
        return query != null && query.startsWith("/r/") && query.contains("/comments/");
    }

    static String formatSubtitle(String flair, long score, long comments) {
        StringBuilder sb = new StringBuilder(48);
        if (flair != null) {
            String f = flair.trim();
            if (!f.isEmpty()) {
                if (f.length() > MAX_FLAIR_LEN) {
                    f = f.substring(0, MAX_FLAIR_LEN - 1).trim() + "\u2026";
                }
                sb.append(f).append(SEP);
            }
        }
        sb.append(SubredditJoinStats.formatCompact(Math.max(0L, score))).append(" pts");
        sb.append(SEP);
        long c = Math.max(0L, comments);
        sb.append(SubredditJoinStats.formatCompact(c)).append(c == 1L ? " comment" : " comments");
        return sb.toString();
    }
}
