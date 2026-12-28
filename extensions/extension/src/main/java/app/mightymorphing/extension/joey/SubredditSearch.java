package app.mightymorphing.extension.joey;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Expands Joey's sidebar subreddit search (`r7.e.E`) from Reddit's small
 * `POST /api/search_subreddits` autocomplete cap (5–10 items) to paginated
 * `GET /subreddits/search?limit=100` (up to 3 pages / ~250 results), while
 * keeping a single-word prefix fallback so exact short matches still show first.
 */
public final class SubredditSearch {
    private static final int PAGE_LIMIT = 100;
    private static final int MAX_PAGES = 3;
    private static final int CONTINUE_THRESHOLD = 95;
    private static final int PREFIX_FALLBACK_THRESHOLD = 10;
    private static final String[] EMPTY_ARGS = new String[0];

    private static volatile Handles sHandles;

    private SubredditSearch() {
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

    /**
     * Hooked at the start of {@code r7.e.E(String query, boolean includeOver18)}.
     * Returns {@code null} when Joey's original implementation should run instead.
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
        List<Object> results = new ArrayList<>();
        Map<String, Integer> seenIndex = new HashMap<>();
        boolean anySuccess = false;
        String after = null;

        for (int page = 0; page < MAX_PAGES; page++) {
            if (Thread.currentThread().isInterrupted()) break;
            try {
                Map<String, String> params = new LinkedHashMap<>();
                params.put("q", q);
                params.put("limit", String.valueOf(PAGE_LIMIT));
                params.put("include_over_18", over18 ? "true" : "false");
                params.put("sort", "relevance");
                params.put("raw_json", "1");
                params.put("sr_detail", "true");
                if (after != null) {
                    params.put("after", after);
                }

                Object builder = h.mNewBuilder.invoke(redditClient);
                builder = h.mPath.invoke(builder, "/subreddits/search", EMPTY_ARGS);
                builder = h.mQuery.invoke(builder, params);
                Object req = h.mBuild.invoke(builder);
                Object resp = h.mExecute.invoke(redditClient, req);
                Object root = h.mJson.invoke(resp);

                Object data = getNode(h, root, "data");
                Object children = getNode(h, data, "children");
                anySuccess = true;

                int rawCount = 0;
                int added = 0;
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
                        rawCount++;
                        String key = name.toLowerCase(Locale.ROOT);
                        if (!seenIndex.containsKey(key)) {
                            seenIndex.put(key, results.size());
                            results.add(sub);
                            added++;
                        }
                    }
                }

                String nextAfter = textNode(h, data, "after");
                if (nextAfter == null || nextAfter.isEmpty() || "null".equals(nextAfter)
                        || nextAfter.equals(after) || rawCount < CONTINUE_THRESHOLD || added == 0) {
                    break;
                }
                after = nextAfter;
            } catch (Throwable error) {
                if (page == 0 && !anySuccess) return null;
                break;
            }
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
                        String key = name.toLowerCase(Locale.ROOT);
                        if (!seenIndex.containsKey(key)) {
                            seenIndex.put(key, -1);
                            prefixOnly.add(sub);
                        }
                    }
                    if (!prefixOnly.isEmpty()) {
                        results.addAll(0, prefixOnly);
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        return (!anySuccess && results.isEmpty()) ? null : results;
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
