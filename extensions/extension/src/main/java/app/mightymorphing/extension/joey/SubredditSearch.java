package app.mightymorphing.extension.joey;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Typeface;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Expands Joey's sidebar subreddit search ({@code r7.e.E}) from Reddit's small
 * {@code POST /api/search_subreddits} autocomplete cap (5–10 items) to paginated
 * {@code GET /subreddits/search?limit=25} with an on-demand "Load 25 more" row
 * in the sidebar (zero speculative background prefetching). Keeps a single-word
 * prefix fallback so exact short matches still show first.
 */
@SuppressWarnings("unused")
public final class SubredditSearch {
    static final int PAGE_LIMIT = 25;
    private static final int PREFIX_FALLBACK_THRESHOLD = 10;
    private static final int MAX_CACHED_STATES = 8;
    private static final String MORE_KEY = "__morphe_load_more__";
    private static final int TAG_MORE_BOUND = 0x4d4f0051;
    private static final String[] EMPTY_ARGS = new String[0];

    private static volatile Handles sHandles;
    private static volatile SidebarHandles sSidebar;
    private static volatile ThreadPoolExecutor sWorker;

    private static final Map<String, SearchState> sStates =
            new LinkedHashMap<String, SearchState>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, SearchState> eldest) {
                    return size() > MAX_CACHED_STATES;
                }
            };

    private SubredditSearch() {
    }

    static final class SearchState {
        final String rawQuery;
        final String queryKey;
        final boolean over18;
        final WeakReference<Object> clientRef;
        final Set<String> seenLower;
        final Object lock = new Object();
        volatile String nextAfter;

        SearchState(String rawQuery, String queryKey, boolean over18,
                    Object client, Set<String> seenLower, String nextAfter) {
            this.rawQuery = rawQuery;
            this.queryKey = queryKey;
            this.over18 = over18;
            this.clientRef = new WeakReference<>(client);
            this.seenLower = seenLower;
            this.nextAfter = nextAfter;
        }
    }

    static final class PageResult {
        final List<Object> items;
        final boolean hasMore;
        final boolean ok;

        PageResult(List<Object> items, boolean hasMore, boolean ok) {
            this.items = items;
            this.hasMore = hasMore;
            this.ok = ok;
        }
    }

    static final class LoadMoreToken {
        final Object entryItem;
        final SearchState state;
        final String query;
        volatile boolean loading;
        volatile boolean failed;

        LoadMoreToken(Object entryItem, SearchState state, String query) {
            this.entryItem = entryItem;
            this.state = state;
            this.query = query;
        }
    }

    private static final class Handles {
        final ClassLoader loader;
        final Method mNewBuilder;
        final Method mExecute;
        final Method mPath;
        final Method mQuery;
        final Method mEndpoint;
        final Method mPost;
        final Method mBuild;
        final Object fSearchSubreddits;
        final Method mJson;
        final Method mGet;
        final Method mIterator;
        final Method mAsText;
        final Method mIsNull;
        final Constructor<?> cSubreddit;
        final Method mDisplayName;
        final Method mNsfwAllowed;

        Handles(ClassLoader cl, Class<?> clientClass) throws Exception {
            this.loader = cl;
            Class<?> reqClass = Class.forName("net.dean.jraw.http.f", true, cl);
            Class<?> builderClass = Class.forName("net.dean.jraw.http.f$b", true, cl);
            Class<?> endpointClass = Class.forName("r7.d", true, cl);
            Class<?> respClass = Class.forName("net.dean.jraw.http.m", true, cl);
            Class<?> jsonClass = Class.forName("com.fasterxml.jackson.databind.JsonNode", true, cl);
            Class<?> subClass = Class.forName("net.dean.jraw.models.Subreddit", true, cl);

            this.mNewBuilder = clientClass.getMethod("b");
            this.mExecute = clientClass.getMethod("a", reqClass);
            this.mPath = builderClass.getMethod("w", String.class, String[].class);
            this.mQuery = builderClass.getMethod("B", Map.class);
            this.mEndpoint = builderClass.getMethod("m", endpointClass, String[].class);
            this.mPost = builderClass.getMethod("y", Map.class);
            this.mBuild = builderClass.getMethod("i");
            this.fSearchSubreddits = endpointClass.getField("Z1").get(null);
            this.mJson = respClass.getMethod("e");
            this.mGet = jsonClass.getMethod("get", String.class);
            this.mIterator = jsonClass.getMethod("iterator");
            this.mAsText = jsonClass.getMethod("asText");
            this.mIsNull = jsonClass.getMethod("isNull");
            this.cSubreddit = subClass.getConstructor(jsonClass);
            this.mDisplayName = subClass.getMethod("C");

            Method nsfw = null;
            try {
                nsfw = Class.forName("za.a", true, cl).getMethod("u");
            } catch (Throwable ignored) {
            }
            this.mNsfwAllowed = nsfw;
        }
    }

    private static final class SidebarHandles {
        final ClassLoader loader;
        final Field fActiveQuery;
        final Method mGetRecyclerView;
        final Method mUpdateCount;
        final Method mGetSubItems;
        final Method mAddSubItems;
        final Method mRemoveSubItems;
        final Method mGlobalPos;
        final Method mRemoveItem;
        final Method mAddItems;
        final Constructor<?> cSubItem;
        final Object eSubredditType;
        final Field fSubTitle;
        final Field fSubPayload;
        final Field fHolderText;
        final Field fHolderIcon;
        final Field fHolderItemView;

        SidebarHandles(ClassLoader cl) throws Exception {
            this.loader = cl;
            Class<?> entryClass = Class.forName("va.g", true, cl);
            Class<?> superEntry = Class.forName("t5.b", true, cl);
            Class<?> adapterClass = Class.forName("q5.c", true, cl);
            Class<?> superAdapter = Class.forName("q5.f", true, cl);
            Class<?> flexItem = Class.forName("t5.h", true, cl);
            Class<?> headerItem = Class.forName("t5.a", true, cl);
            Class<?> subItemClass = Class.forName("va.l", true, cl);
            Class<?> typeEnum = Class.forName("va.l$d", true, cl);
            Class<?> vhClass = Class.forName("va.l$e", true, cl);
            Class<?> rvVhClass = Class.forName("androidx.recyclerview.widget.RecyclerView$c0", true, cl);

            this.fActiveQuery = entryClass.getDeclaredField("n");
            this.fActiveQuery.setAccessible(true);
            this.mUpdateCount = entryClass.getDeclaredMethod("K", adapterClass);
            this.mUpdateCount.setAccessible(true);

            this.mGetRecyclerView = superAdapter.getMethod("M");
            this.mGetSubItems = superEntry.getMethod("l");
            this.mAddSubItems = superEntry.getMethod("x", int.class, List.class);
            this.mRemoveSubItems = superEntry.getMethod("z", List.class);
            this.mGlobalPos = adapterClass.getMethod("e1", flexItem);
            this.mRemoveItem = adapterClass.getMethod("V1", int.class);
            this.mAddItems = adapterClass.getMethod("t0", int.class, List.class);

            this.cSubItem = subItemClass.getConstructor(headerItem, typeEnum, String.class, Object.class);
            this.eSubredditType = typeEnum.getField("d").get(null);
            this.fSubTitle = subItemClass.getDeclaredField("i");
            this.fSubTitle.setAccessible(true);
            this.fSubPayload = subItemClass.getDeclaredField("j");
            this.fSubPayload.setAccessible(true);

            this.fHolderText = vhClass.getField("h");
            this.fHolderIcon = vhClass.getField("i");
            this.fHolderItemView = rvVhClass.getField("itemView");
        }
    }

    private static Handles handles(Object redditClient) throws Exception {
        ClassLoader cl = redditClient.getClass().getClassLoader();
        Handles h = sHandles;
        if (h != null && h.loader == cl) return h;
        synchronized (SubredditSearch.class) {
            h = sHandles;
            if (h != null && h.loader == cl) return h;
            h = new Handles(cl, redditClient.getClass());
            sHandles = h;
            return h;
        }
    }

    private static SidebarHandles sidebarHandles(Object anchor) throws Exception {
        ClassLoader cl = anchor.getClass().getClassLoader();
        SidebarHandles s = sSidebar;
        if (s != null && s.loader == cl) return s;
        synchronized (SubredditSearch.class) {
            s = sSidebar;
            if (s != null && s.loader == cl) return s;
            s = new SidebarHandles(cl);
            sSidebar = s;
            return s;
        }
    }

    private static ThreadPoolExecutor getWorker() {
        ThreadPoolExecutor exec = sWorker;
        if (exec != null) return exec;
        synchronized (SubredditSearch.class) {
            exec = sWorker;
            if (exec != null) return exec;
            ThreadFactory factory = r -> {
                Thread t = new Thread(r, "morphe-sr-search");
                t.setDaemon(true);
                t.setPriority(4);
                return t;
            };
            exec = new ThreadPoolExecutor(
                    1, 1, 15L, TimeUnit.SECONDS,
                    new LinkedBlockingQueue<>(), factory);
            exec.allowCoreThreadTimeOut(true);
            sWorker = exec;
            return exec;
        }
    }

    /** Pure-Java pagination guard (unit-testable on host JVM). */
    static boolean computeHasMore(String nextAfter, String prevAfter,
                                  int rawCount, int addedCount, int pageLimit) {
        if (nextAfter == null || nextAfter.isEmpty() || "null".equals(nextAfter)) return false;
        if (nextAfter.equals(prevAfter)) return false;
        return rawCount >= pageLimit && addedCount > 0;
    }

    /** Pure-Java page deduplication & cursor progression (unit-testable on host JVM). */
    static PageResult parsePage(String prevAfter, List<String> names, List<Object> items,
                                String nextAfter, Set<String> seenLower, int pageLimit) {
        List<Object> addedItems = new ArrayList<>();
        int rawCount = 0;
        int n = Math.min(names.size(), items.size());
        for (int i = 0; i < n; i++) {
            String name = names.get(i);
            Object item = items.get(i);
            if (name == null || name.isEmpty() || item == null) continue;
            rawCount++;
            String key = name.toLowerCase(Locale.ROOT);
            if (seenLower.add(key)) {
                addedItems.add(item);
            }
        }
        boolean more = computeHasMore(nextAfter, prevAfter, rawCount, addedItems.size(), pageLimit);
        return new PageResult(addedItems, more, true);
    }

    static boolean hasMore(String query) {
        SearchState st = stateFor(query);
        return st != null && st.nextAfter != null && !st.nextAfter.isEmpty()
                && st.clientRef.get() != null;
    }

    private static SearchState stateFor(String query) {
        if (query == null) return null;
        String key = query.trim().toLowerCase(Locale.ROOT);
        if (key.isEmpty()) return null;
        synchronized (sStates) {
            return sStates.get(key);
        }
    }

    private static void putState(SearchState state) {
        synchronized (sStates) {
            sStates.put(state.queryKey, state);
        }
    }

    /**
     * Hooked at the start of {@code r7.e.E(String query, boolean includeOver18)}.
     * Fetches the first page (up to 25 items) and stores pagination state for the
     * sidebar "Load 25 more" button. Returns {@code null} to fall back to Joey.
     */
    public static List<Object> search(Object redditClient, String query, boolean includeOver18) {
        if (redditClient == null || query == null) return null;
        String q = query.trim();
        if (q.isEmpty()) return null;

        final Handles h;
        try {
            h = handles(redditClient);
        } catch (Throwable ignored) {
            return null;
        }

        boolean over18 = includeOver18 || isNsfwAllowed(h);
        String queryKey = q.toLowerCase(Locale.ROOT);
        List<Object> results = new ArrayList<>();
        Set<String> seenLower = new HashSet<>();
        String nextAfter = null;

        try {
            RawPage page = fetchRawPage(h, redditClient, q, over18, null);
            PageResult parsed = parsePage(null, page.names, page.items, page.after, seenLower, PAGE_LIMIT);
            results.addAll(parsed.items);
            if (parsed.hasMore) nextAfter = page.after;
        } catch (Throwable error) {
            return null;
        }

        if (results.size() < PREFIX_FALLBACK_THRESHOLD && q.indexOf(' ') < 0
                && !Thread.currentThread().isInterrupted()) {
            try {
                Map<String, String> form = new LinkedHashMap<>();
                form.put("query", q);
                form.put("include_over_18", over18 ? "true" : "false");

                Object builder = h.mNewBuilder.invoke(redditClient);
                builder = h.mEndpoint.invoke(builder, h.fSearchSubreddits, EMPTY_ARGS);
                builder = h.mPost.invoke(builder, form);
                Object req = h.mBuild.invoke(builder);
                Object resp = h.mExecute.invoke(redditClient, req);
                Object root = h.mJson.invoke(resp);

                Object subreddits = getNode(h, root, "subreddits");
                if (subreddits != null) {
                    List<Object> prefixOnly = new ArrayList<>();
                    Iterator<?> it = (Iterator<?>) h.mIterator.invoke(subreddits);
                    while (it != null && it.hasNext()) {
                        Object subNode = it.next();
                        if (subNode == null) continue;
                        Object sub = h.cSubreddit.newInstance(subNode);
                        String name = (String) h.mDisplayName.invoke(sub);
                        if (name == null || name.isEmpty()) continue;
                        if (seenLower.add(name.toLowerCase(Locale.ROOT))) {
                            prefixOnly.add(sub);
                        }
                    }
                    if (!prefixOnly.isEmpty()) {
                        results.addAll(0, prefixOnly);
                        if (results.size() > PAGE_LIMIT) {
                            results = new ArrayList<>(results.subList(0, PAGE_LIMIT));
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        putState(new SearchState(q, queryKey, over18, redditClient, seenLower, nextAfter));
        return results;
    }

    static PageResult fetchNextPage(SearchState state) {
        if (state == null) return new PageResult(Collections.emptyList(), false, false);
        synchronized (state.lock) {
            Object client = state.clientRef.get();
            String prevAfter = state.nextAfter;
            if (client == null || prevAfter == null || prevAfter.isEmpty()) {
                return new PageResult(Collections.emptyList(), false, false);
            }
            try {
                Handles h = handles(client);
                RawPage page = fetchRawPage(h, client, state.rawQuery, state.over18, prevAfter);
                PageResult parsed = parsePage(prevAfter, page.names, page.items,
                        page.after, state.seenLower, PAGE_LIMIT);
                state.nextAfter = parsed.hasMore ? page.after : null;
                return parsed;
            } catch (Throwable ignored) {
                return new PageResult(Collections.emptyList(), true, false);
            }
        }
    }

    private static final class RawPage {
        final List<String> names;
        final List<Object> items;
        final String after;

        RawPage(List<String> names, List<Object> items, String after) {
            this.names = names;
            this.items = items;
            this.after = after;
        }
    }

    private static RawPage fetchRawPage(Handles h, Object client, String q,
                                        boolean over18, String after) throws Exception {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("q", q);
        params.put("limit", String.valueOf(PAGE_LIMIT));
        params.put("include_over_18", over18 ? "true" : "false");
        params.put("sort", "relevance");
        params.put("raw_json", "1");
        params.put("sr_detail", "true");
        if (after != null && !after.isEmpty()) {
            params.put("after", after);
        }

        Object builder = h.mNewBuilder.invoke(client);
        builder = h.mPath.invoke(builder, "/subreddits/search", EMPTY_ARGS);
        builder = h.mQuery.invoke(builder, params);
        Object req = h.mBuild.invoke(builder);
        Object resp = h.mExecute.invoke(client, req);
        Object root = h.mJson.invoke(resp);

        Object data = getNode(h, root, "data");
        Object children = getNode(h, data, "children");
        List<String> names = new ArrayList<>();
        List<Object> items = new ArrayList<>();
        if (children != null) {
            Iterator<?> it = (Iterator<?>) h.mIterator.invoke(children);
            while (it != null && it.hasNext()) {
                Object child = it.next();
                if (child == null) continue;
                Object subNode = getNode(h, child, "data");
                if (subNode == null) subNode = child;
                Object sub = h.cSubreddit.newInstance(subNode);
                String name = (String) h.mDisplayName.invoke(sub);
                if (name == null || name.isEmpty()) continue;
                names.add(name);
                items.add(sub);
            }
        }
        String nextAfter = textNode(h, data, "after");
        return new RawPage(names, items, nextAfter);
    }

    /**
     * Hooked in {@code Lva/g;.g(String, List, List)} right before {@code Lva/g;.K(Lq5/c;)V}.
     * Posts a runnable so it runs strictly after {@code Lva/g$h} appends the initial 25 rows.
     */
    public static void onSidebarResults(Object entryItem, Object adapter) {
        if (entryItem == null || adapter == null) return;
        try {
            SidebarHandles s = sidebarHandles(entryItem);
            String query = (String) s.fActiveQuery.get(entryItem);
            if (query == null || query.trim().isEmpty()) return;
            Object rvObj = s.mGetRecyclerView.invoke(adapter);
            if (!(rvObj instanceof View)) return;
            View rv = (View) rvObj;
            String trimmed = query.trim();
            rv.post(() -> syncMoreRow(s, entryItem, adapter, trimmed));
        } catch (Throwable ignored) {
        }
    }

    private static void syncMoreRow(SidebarHandles s, Object entryItem, Object adapter, String expectedQuery) {
        try {
            String active = (String) s.fActiveQuery.get(entryItem);
            if (active == null || !active.trim().equalsIgnoreCase(expectedQuery)) return;
            removeExistingMoreRows(s, entryItem, adapter);
            SearchState st = stateFor(expectedQuery);
            if (st != null && st.nextAfter != null && !st.nextAfter.isEmpty()
                    && st.clientRef.get() != null) {
                appendMoreRow(s, entryItem, adapter, st, expectedQuery);
            }
        } catch (Throwable ignored) {
        }
    }

    @SuppressWarnings("unchecked")
    private static void removeExistingMoreRows(SidebarHandles s, Object entryItem, Object adapter) throws Exception {
        List<Object> subs = (List<Object>) s.mGetSubItems.invoke(entryItem);
        if (subs == null || subs.isEmpty()) return;
        List<Object> toRemove = null;
        for (int i = 0; i < subs.size(); i++) {
            Object item = subs.get(i);
            if (item == null) continue;
            if (MORE_KEY.equals(s.fSubTitle.get(item))) {
                if (toRemove == null) toRemove = new ArrayList<>();
                toRemove.add(item);
            }
        }
        if (toRemove == null) return;
        for (int i = 0; i < toRemove.size(); i++) {
            Object old = toRemove.get(i);
            int pos = (Integer) s.mGlobalPos.invoke(adapter, old);
            s.mRemoveSubItems.invoke(entryItem, Collections.singletonList(old));
            if (pos >= 0) {
                s.mRemoveItem.invoke(adapter, pos);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void appendMoreRow(SidebarHandles s, Object entryItem, Object adapter,
                                      SearchState state, String query) throws Exception {
        LoadMoreToken token = new LoadMoreToken(entryItem, state, query);
        Object moreItem = s.cSubItem.newInstance(entryItem, s.eSubredditType, MORE_KEY, token);
        List<Object> single = Collections.singletonList(moreItem);
        List<Object> subs = (List<Object>) s.mGetSubItems.invoke(entryItem);
        int insertAt = subs != null ? subs.size() : 0;
        s.mAddSubItems.invoke(entryItem, insertAt, single);
        s.mAddItems.invoke(adapter, -1, new ArrayList<>(single));
    }

    /**
     * Hooked at index 0 of {@code Lva/l;.x(Lq5/c;Lva/l$e;ILjava/util/List;)V}.
     * Returns {@code true} when this row is the "Load 25 more" action and was fully bound.
     */
    public static boolean bindMoreRow(Object subItem, Object adapter, Object viewHolder) {
        if (subItem == null || adapter == null || viewHolder == null) return false;
        try {
            SidebarHandles s = sidebarHandles(subItem);
            Object titleObj = s.fSubTitle.get(subItem);
            View itemView = (View) s.fHolderItemView.get(viewHolder);
            if (!MORE_KEY.equals(titleObj)) {
                // Restore FlexibleViewHolder's own click & long-click listeners if recycled from a More row.
                if (itemView != null && Boolean.TRUE.equals(itemView.getTag(TAG_MORE_BOUND))) {
                    itemView.setTag(TAG_MORE_BOUND, null);
                    if (viewHolder instanceof View.OnClickListener) {
                        itemView.setOnClickListener((View.OnClickListener) viewHolder);
                    }
                    if (viewHolder instanceof View.OnLongClickListener) {
                        itemView.setOnLongClickListener((View.OnLongClickListener) viewHolder);
                    }
                }
                return false;
            }

            Object payload = s.fSubPayload.get(subItem);
            if (!(payload instanceof LoadMoreToken)) return false;
            LoadMoreToken token = (LoadMoreToken) payload;

            TextView textView = (TextView) s.fHolderText.get(viewHolder);
            ImageView iconView = (ImageView) s.fHolderIcon.get(viewHolder);
            if (iconView != null) iconView.setVisibility(View.GONE);

            if (textView != null) {
                Context ctx = textView.getContext();
                Activity act = unwrapActivity(ctx);
                int accent = act != null ? MorpheDialog.accent(act) : MorpheDialog.GOLD;
                int subColor = act != null ? MorpheDialog.sub(act) : MorpheDialog.SUB;
                String label;
                int color;
                if (token.loading) {
                    label = "Loading more\u2026";
                    color = subColor;
                } else if (token.failed) {
                    label = "Couldn't load more \u2014 tap to retry";
                    color = accent;
                } else {
                    label = "Load 25 more";
                    color = accent;
                }
                SpannableString styled = new SpannableString(label);
                styled.setSpan(new ForegroundColorSpan(color), 0, label.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                styled.setSpan(new StyleSpan(Typeface.BOLD), 0, label.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                // Style only via SpannableString so recycled TextViews never leak style changes.
                textView.setText(styled);
            }

            if (itemView != null) {
                itemView.setTag(TAG_MORE_BOUND, Boolean.TRUE);
                itemView.setOnClickListener(v -> onMoreClicked(s, subItem, adapter, token, textView));
                itemView.setOnLongClickListener(v -> true);
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    private static void onMoreClicked(SidebarHandles s, Object moreItem, Object adapter,
                                      LoadMoreToken token, TextView textView) {
        if (token.loading) return;
        try {
            String active = (String) s.fActiveQuery.get(token.entryItem);
            if (active == null || !active.trim().equalsIgnoreCase(token.query)) {
                removeExistingMoreRows(s, token.entryItem, adapter);
                return;
            }
        } catch (Throwable ignored) {
            return;
        }

        token.loading = true;
        token.failed = false;
        if (textView != null) {
            Activity act = unwrapActivity(textView.getContext());
            int subColor = act != null ? MorpheDialog.sub(act) : MorpheDialog.SUB;
            String loading = "Loading more\u2026";
            SpannableString styled = new SpannableString(loading);
            styled.setSpan(new ForegroundColorSpan(subColor),
                    0, loading.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            styled.setSpan(new StyleSpan(Typeface.BOLD),
                    0, loading.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            textView.setText(styled);
        }

        WeakReference<Object> entryRef = new WeakReference<>(token.entryItem);
        WeakReference<Object> adapterRef = new WeakReference<>(adapter);
        WeakReference<View> viewRef = textView != null ? new WeakReference<>(textView) : null;

        getWorker().execute(() -> {
            PageResult page = fetchNextPage(token.state);
            token.loading = false;

            Object entry = entryRef.get();
            Object adap = adapterRef.get();
            if (entry == null || adap == null) return;
            try {
                Object rvObj = s.mGetRecyclerView.invoke(adap);
                if (!(rvObj instanceof View)) return;
                View rv = (View) rvObj;
                rv.post(() -> {
                    try {
                        Object liveEntry = entryRef.get();
                        Object liveAdap = adapterRef.get();
                        if (liveEntry == null || liveAdap == null) return;
                        String active = (String) s.fActiveQuery.get(liveEntry);
                        if (active == null || !active.trim().equalsIgnoreCase(token.query)) return;

                        if (!page.ok) {
                            token.failed = true;
                            View liveTv = viewRef != null ? viewRef.get() : null;
                            if (liveTv instanceof TextView) {
                                Activity act = unwrapActivity(liveTv.getContext());
                                int accent = act != null ? MorpheDialog.accent(act) : MorpheDialog.GOLD;
                                String retry = "Couldn't load more \u2014 tap to retry";
                                SpannableString styled = new SpannableString(retry);
                                styled.setSpan(new ForegroundColorSpan(accent),
                                        0, retry.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                                styled.setSpan(new StyleSpan(Typeface.BOLD),
                                        0, retry.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                                ((TextView) liveTv).setText(styled);
                            }
                            return;
                        }

                        removeExistingMoreRows(s, liveEntry, liveAdap);

                        if (!page.items.isEmpty()) {
                            List<Object> existingSubs = (List<Object>) s.mGetSubItems.invoke(liveEntry);
                            Set<String> existingLower = new HashSet<>();
                            if (existingSubs != null) {
                                for (int i = 0; i < existingSubs.size(); i++) {
                                    Object existing = existingSubs.get(i);
                                    if (existing == null) continue;
                                    Object t = s.fSubTitle.get(existing);
                                    if (t instanceof String && !((String) t).isEmpty()) {
                                        existingLower.add(((String) t).toLowerCase(Locale.ROOT));
                                    }
                                }
                            }
                            List<Object> newRows = new ArrayList<>(page.items.size());
                            Method displayName = sHandles != null ? sHandles.mDisplayName : null;
                            for (int i = 0; i < page.items.size(); i++) {
                                Object sub = page.items.get(i);
                                if (sub == null) continue;
                                String name = displayName != null
                                        ? (String) displayName.invoke(sub)
                                        : (String) sub.getClass().getMethod("C").invoke(sub);
                                if (name == null || name.isEmpty()) continue;
                                if (!existingLower.add(name.toLowerCase(Locale.ROOT))) continue;
                                newRows.add(s.cSubItem.newInstance(liveEntry, s.eSubredditType, name, sub));
                            }
                            if (!newRows.isEmpty()) {
                                List<Object> subs = (List<Object>) s.mGetSubItems.invoke(liveEntry);
                                int insertAt = subs != null ? subs.size() : 0;
                                s.mAddSubItems.invoke(liveEntry, insertAt, newRows);
                                s.mAddItems.invoke(liveAdap, -1, new ArrayList<>(newRows));
                            }
                        }

                        if (page.hasMore) {
                            appendMoreRow(s, liveEntry, liveAdap, token.state, token.query);
                        }
                        s.mUpdateCount.invoke(liveEntry, liveAdap);
                    } catch (Throwable ignored) {
                    }
                });
            } catch (Throwable ignored) {
            }
        });
    }

    private static Activity unwrapActivity(Context context) {
        Context cur = context;
        for (int i = 0; i < 8 && cur != null; i++) {
            if (cur instanceof Activity) return (Activity) cur;
            if (cur instanceof ContextWrapper) cur = ((ContextWrapper) cur).getBaseContext();
            else break;
        }
        return null;
    }

    private static boolean isNsfwAllowed(Handles h) {
        if (h.mNsfwAllowed == null) return false;
        try {
            Object v = h.mNsfwAllowed.invoke(null);
            return Boolean.TRUE.equals(v);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Object getNode(Handles h, Object parent, String field) {
        if (parent == null) return null;
        try {
            return h.mGet.invoke(parent, field);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String textNode(Handles h, Object parent, String field) {
        Object node = getNode(h, parent, field);
        if (node == null) return null;
        try {
            Object isNull = h.mIsNull.invoke(node);
            if (Boolean.TRUE.equals(isNull)) return null;
            return (String) h.mAsText.invoke(node);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
