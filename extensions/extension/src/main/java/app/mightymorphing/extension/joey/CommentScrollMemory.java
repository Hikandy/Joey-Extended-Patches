package app.mightymorphing.extension.joey;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Multi-post comment memory for Joey:
 * <ul>
 *   <li>Expands {@code Ln9/f;.a} from 1 post to an 8-post access-order LRU cache (instant,
 *       zero-API-call reopen), trimmed under OS memory pressure via {@link #onTrimMemory(int)}.</li>
 *   <li>Keeps a tiny 50-post in-memory map of {@code (position, offset, sort)} keyed by Reddit
 *       post ID (~3 KB total) so older evicted posts still restore their scroll position once
 *       comments finish loading.</li>
 * </ul>
 * Strictly event-driven: zero timers, threads, polling, or disk I/O.
 */
public final class CommentScrollMemory {
    static final int TREE_CACHE_LIMIT = 8;
    static final int TREE_TRIM_TARGET = 2;
    static final int POSITION_CACHE_LIMIT = 50;

    private static final class SavedPos {
        final int position;
        final int offset;
        final Object sort;

        SavedPos(int position, int offset, Object sort) {
            this.position = position;
            this.offset = offset;
            this.sort = sort;
        }
    }

    private static final LinkedHashMap<String, SavedPos> POSITIONS =
            new LinkedHashMap<String, SavedPos>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, SavedPos> eldest) {
                    return size() > POSITION_CACHE_LIMIT;
                }
            };

    private static final WeakHashMap<Object, Boolean> RESTORED_FRAGMENTS = new WeakHashMap<>();

    private static volatile Map<Object, Object> sTreeCache;
    private static volatile String sRestoringPostId;
    private static volatile int sRestoringPos;
    private static volatile int sRestoringOffset;

    // Cached reflection handles (resolved once per class, zero per-call scanning).
    private static volatile Class<?> sThingClass;
    private static volatile Method sThingGetId;

    private static volatile Class<?> sEntryClass;
    private static volatile Field sEntryOffset;
    private static volatile Field sEntryPos;
    private static volatile Field sEntrySort;

    private static volatile Class<?> sFragClass;
    private static volatile Field sFragRestored;
    private static volatile Field sFragPermalink;
    private static volatile Field sFragSubmission;
    private static volatile Field sFragSort;
    private static volatile Field sFragLayoutMgr;
    private static volatile Field sFragAdapter;

    private static volatile Class<?> sLlmClass;
    private static volatile Method sLlmFirstVisible;
    private static volatile Method sLlmScrollWithOffset;

    private static volatile Class<?> sAdapterClass;
    private static volatile Method sAdapterItemCount;

    private static volatile Method sFragGetUserVisibleHint;
    private static volatile Method sFragGetParentFragment;

    private static volatile Method sTxCommitNowAllowingStateLoss;
    private static volatile Method sTxCommitAllowingStateLoss;
    private static volatile Method sTxCommit;

    private static volatile Class<?> sAgentClass;
    private static volatile Field sAgentIsGalleryField;
    private static volatile Field sAgentFeedField;
    private static volatile Field sAgentItemsField;
    private static volatile Class<?> sFeedClass;
    private static volatile Method sFeedCountMethod;
    private static volatile Method sFeedGetMethod;
    private static volatile Class<?> sSubmissionClass;
    private static volatile Constructor<?> sCardItemCtor;

    private CommentScrollMemory() {
    }

    /** Replaces Joey's {@code new Lzd/k0;(1)} in {@code Ln9/f;.<clinit>()V}. */
    public static Map<Object, Object> createTreeCache() {
        LinkedHashMap<Object, Object> lru = new LinkedHashMap<Object, Object>(12, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Object, Object> eldest) {
                return size() > TREE_CACHE_LIMIT;
            }
        };
        Map<Object, Object> synced = Collections.synchronizedMap(lru);
        sTreeCache = synced;
        return synced;
    }

    /** Hooked at start of {@code Ln9/f;.c(Submission, Ln9/f$a;)V}. */
    public static void onSave(Object submission, Object entry) {
        try {
            if (submission == null || entry == null) return;
            String postId = submissionId(submission);
            if (postId == null || postId.isEmpty()) return;

            resolveEntryFields(entry);
            Field posField = sEntryPos;
            Field offsetField = sEntryOffset;
            Field sortField = sEntrySort;
            if (posField == null || offsetField == null) return;

            String restoring = sRestoringPostId;
            if (postId.equals(restoring)) {
                sRestoringPostId = null;
                posField.setInt(entry, sRestoringPos);
                offsetField.setInt(entry, sRestoringOffset);
                return;
            }

            int pos = posField.getInt(entry);
            int offset = offsetField.getInt(entry);
            Object sort = sortField != null ? sortField.get(entry) : null;
            synchronized (POSITIONS) {
                if (pos > 0 || offset != 0) {
                    POSITIONS.put(postId, new SavedPos(pos, offset, sort));
                } else {
                    POSITIONS.remove(postId);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** Hooked right before {@code Lja/h;.q0(Lja/h;)V} in {@code Lja/h$j0;.run()V}. */
    public static void onCommentsLoaded(Object fragment) {
        try {
            if (fragment == null) return;
            synchronized (RESTORED_FRAGMENTS) {
                if (RESTORED_FRAGMENTS.containsKey(fragment)) return;
                RESTORED_FRAGMENTS.put(fragment, Boolean.TRUE);
            }

            resolveFragFields(fragment);
            Field fRestored = sFragRestored;
            Field fPermalink = sFragPermalink;
            Field fSubmission = sFragSubmission;
            Field fSort = sFragSort;
            Field fLayoutMgr = sFragLayoutMgr;
            Field fAdapter = sFragAdapter;
            if (fSubmission == null || fLayoutMgr == null || fAdapter == null) return;

            if (fRestored != null && fRestored.getBoolean(fragment)) return;
            if (fPermalink != null) {
                Object link = fPermalink.get(fragment);
                if (link instanceof String && !((String) link).trim().isEmpty()) return;
            }

            Object submission = fSubmission.get(fragment);
            Object lm = fLayoutMgr.get(fragment);
            Object adapter = fAdapter.get(fragment);
            if (submission == null || lm == null || adapter == null) return;

            String postId = submissionId(submission);
            if (postId == null || postId.isEmpty()) return;

            SavedPos saved;
            synchronized (POSITIONS) {
                saved = POSITIONS.get(postId);
            }
            if (saved == null) return;

            Object currentSort = fSort != null ? fSort.get(fragment) : null;
            if (saved.sort != null && currentSort != null && !saved.sort.equals(currentSort)) {
                return;
            }

            resolveLlmMethods(lm);
            resolveAdapterMethods(adapter);
            Method firstVis = sLlmFirstVisible;
            Method scrollWithOffset = sLlmScrollWithOffset;
            Method getItemCount = sAdapterItemCount;
            if (firstVis == null || scrollWithOffset == null || getItemCount == null) return;

            int currentFirst = (Integer) firstVis.invoke(lm);
            if (currentFirst > 0) return;

            int itemCount = (Integer) getItemCount.invoke(adapter);
            if (itemCount <= 0) return;

            int targetPos = Math.min(saved.position, itemCount - 1);
            int targetOffset = targetPos == saved.position ? saved.offset : 0;
            if (targetPos <= 0 && targetOffset == 0) return;

            sRestoringPostId = postId;
            sRestoringPos = targetPos;
            sRestoringOffset = targetOffset;
            scrollWithOffset.invoke(lm, targetPos, targetOffset);
        } catch (Throwable ignored) {
            sRestoringPostId = null;
        }
    }

    /** Hooked immediately after {@code Lja/h;.q0(Lja/h;)V} in {@code Lja/h$j0;.run()V}. */
    public static void clearPendingRestore() {
        sRestoringPostId = null;
    }

    /** Hooked at start of {@code Ln9/f;.a()V}. */
    public static void clearPositions() {
        synchronized (POSITIONS) {
            POSITIONS.clear();
        }
        sRestoringPostId = null;
    }

    /** Hooked at start of {@code Lo/o/joey/MyApplication;.onTrimMemory(I)V}. */
    public static void onTrimMemory(int level) {
        try {
            // Never drop cached trees on TRIM_MEMORY_UI_HIDDEN (20) so routine app switching stays instant.
            if (level == 20) return;
            Map<Object, Object> cache = sTreeCache;
            if (cache == null) return;
            if (level >= 80 || level == 15) {
                cache.clear();
            } else if (level >= 60 || level == 10) {
                synchronized (cache) {
                    Iterator<Map.Entry<Object, Object>> it = cache.entrySet().iterator();
                    while (cache.size() > TREE_TRIM_TARGET && it.hasNext()) {
                        it.next();
                        it.remove();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Synchronously commits a {@code FragmentTransaction} via {@code commitNowAllowingStateLoss()}
     * ({@code r.k()}), safely falling back to {@code commitAllowingStateLoss()} ({@code r.i()})
     * or {@code commit()} ({@code r.h()}) if synchronous execution is disallowed.
     */
    public static void commitNowOrFallback(Object tx) {
        if (tx == null) return;
        resolveTxMethods(tx);
        Method commitNow = sTxCommitNowAllowingStateLoss;
        if (commitNow != null) {
            try {
                commitNow.invoke(tx);
                return;
            } catch (Throwable ignored) {
            }
        }
        invokeAsyncCommitFallback(tx);
    }

    /**
     * For {@code Loa/g;.d0()V}: synchronously commits {@code Lja/k;} only for the visible/active
     * post card so Frame 1 renders comments/post immediately, leaving offscreen neighbor cards on
     * async {@code commit()} ({@code r.h()}) so they do not delay Frame 1.
     */
    public static void commitForCard(Object cardFragment, Object tx) {
        if (tx == null) return;
        if (cardFragment != null && isUserVisible(cardFragment)) {
            commitNowOrFallback(tx);
            return;
        }
        resolveTxMethods(tx);
        Method commit = sTxCommit;
        if (commit != null) {
            try {
                commit.invoke(tx);
                return;
            } catch (Throwable ignored) {
            }
        }
        Method commitAllowing = sTxCommitAllowingStateLoss;
        if (commitAllowing != null) {
            try {
                commitAllowing.invoke(tx);
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Returns {@code true} when a {@code Lja/h;} comment fragment is the primary visible post
     * (either the active card in the feed pager or a direct post open from a link/notification).
     */
    public static boolean shouldLoadImmediately(Object commentFragment) {
        try {
            if (commentFragment == null) return false;
            if (!isUserVisible(commentFragment)) return false;
            Object parent = parentFragment(commentFragment);
            Object grandParent = parent != null ? parentFragment(parent) : null;
            if (grandParent != null) {
                return isUserVisible(grandParent);
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Synchronously populates {@code Loa/a;.b} for {@code CommentActivity}'s post pager
     * ({@code Loa/e;.R()} where {@code !this.l}) when {@code this.j} already has items in memory.
     * Prevents {@code ViewPager.setCurrentItem(w1)} in {@code CommentActivity.onCreate()} from
     * seeing an empty adapter and briefly rendering Post #0 before jumping to {@code w1}.
     *
     * @return {@code true} if at least one submission card item was populated; {@code false} to
     *         fall back to Joey's original async {@code Lsa/b;} initialization.
     */
    public static boolean populateFeedSync(Object agent) {
        try {
            if (agent == null) return false;
            resolveAgentFields(agent);
            Field isGalleryField = sAgentIsGalleryField;
            Field feedField = sAgentFeedField;
            Field itemsField = sAgentItemsField;
            if (isGalleryField == null || feedField == null || itemsField == null) return false;
            if (isGalleryField.getBoolean(agent)) return false;

            Object feed = feedField.get(agent);
            if (feed == null) return false;

            resolveFeedMethods(feed);
            Method countMethod = sFeedCountMethod;
            Method getMethod = sFeedGetMethod;
            if (countMethod == null || getMethod == null) return false;

            resolveFeedItemTypes();
            Class<?> submissionClass = sSubmissionClass;
            Constructor<?> cardItemCtor = sCardItemCtor;
            if (submissionClass == null || cardItemCtor == null) return false;

            Object countObj = countMethod.invoke(feed);
            if (!(countObj instanceof Integer)) return false;
            int count = (Integer) countObj;
            if (count <= 0) return false;

            ArrayList<Object> list = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                Object item = getMethod.invoke(feed, i);
                if (submissionClass.isInstance(item)) {
                    list.add(cardItemCtor.newInstance(item));
                }
            }
            if (list.isEmpty()) return false;

            itemsField.set(agent, list);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static void setFeedTypesForTest(Class<?> submissionClass, Constructor<?> cardItemCtor) {
        sSubmissionClass = submissionClass;
        if (cardItemCtor != null) {
            cardItemCtor.setAccessible(true);
        }
        sCardItemCtor = cardItemCtor;
    }

    static int positionCountForTest() {
        synchronized (POSITIONS) {
            return POSITIONS.size();
        }
    }

    static void resetForTest() {
        synchronized (POSITIONS) {
            POSITIONS.clear();
        }
        synchronized (RESTORED_FRAGMENTS) {
            RESTORED_FRAGMENTS.clear();
        }
        sTreeCache = null;
        sRestoringPostId = null;
        sRestoringPos = 0;
        sRestoringOffset = 0;
        sThingClass = null;
        sThingGetId = null;
        sEntryClass = null;
        sEntryOffset = null;
        sEntryPos = null;
        sEntrySort = null;
        sFragClass = null;
        sFragRestored = null;
        sFragPermalink = null;
        sFragSubmission = null;
        sFragSort = null;
        sFragLayoutMgr = null;
        sFragAdapter = null;
        sLlmClass = null;
        sLlmFirstVisible = null;
        sLlmScrollWithOffset = null;
        sAdapterClass = null;
        sAdapterItemCount = null;
        sFragGetUserVisibleHint = null;
        sFragGetParentFragment = null;
        sTxCommitNowAllowingStateLoss = null;
        sTxCommitAllowingStateLoss = null;
        sTxCommit = null;
        sAgentClass = null;
        sAgentIsGalleryField = null;
        sAgentFeedField = null;
        sAgentItemsField = null;
        sFeedClass = null;
        sFeedCountMethod = null;
        sFeedGetMethod = null;
        sSubmissionClass = null;
        sCardItemCtor = null;
    }

    private static String submissionId(Object submission) {
        try {
            Class<?> type = submission.getClass();
            if (sThingClass != type || sThingGetId == null) {
                Method m = findMethod(type, "w");
                if (m != null) {
                    m.setAccessible(true);
                    sThingGetId = m;
                    sThingClass = type;
                }
            }
            Method getter = sThingGetId;
            if (getter == null) return null;
            Object id = getter.invoke(submission);
            return id instanceof String ? (String) id : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void resolveEntryFields(Object entry) {
        Class<?> type = entry.getClass();
        if (sEntryClass == type) return;
        sEntryOffset = findField(type, "b");
        sEntryPos = findField(type, "c");
        sEntrySort = findField(type, "d");
        sEntryClass = type;
    }

    private static void resolveFragFields(Object fragment) {
        Class<?> type = fragment.getClass();
        if (sFragClass == type) return;
        sFragRestored = findField(type, "G0");
        sFragPermalink = findField(type, "q");
        sFragSubmission = findField(type, "v");
        sFragSort = findField(type, "H");
        sFragLayoutMgr = findField(type, "Q");
        sFragAdapter = findField(type, "z");
        sFragClass = type;
    }

    private static void resolveLlmMethods(Object lm) {
        Class<?> type = lm.getClass();
        if (sLlmClass == type) return;
        sLlmFirstVisible = findMethod(type, "findFirstVisibleItemPosition");
        sLlmScrollWithOffset = findMethod(type, "scrollToPositionWithOffset", int.class, int.class);
        sLlmClass = type;
    }

    private static void resolveAdapterMethods(Object adapter) {
        Class<?> type = adapter.getClass();
        if (sAdapterClass == type) return;
        sAdapterItemCount = findMethod(type, "getItemCount");
        sAdapterClass = type;
    }

    private static boolean isUserVisible(Object fragment) {
        try {
            Class<?> type = fragment.getClass();
            Method m = sFragGetUserVisibleHint;
            if (m == null || !m.getDeclaringClass().isAssignableFrom(type)) {
                m = findMethod(type, "getUserVisibleHint");
                if (m == null) return false;
                sFragGetUserVisibleHint = m;
            }
            Object result = m.invoke(fragment);
            return Boolean.TRUE.equals(result);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Object parentFragment(Object fragment) {
        try {
            Class<?> type = fragment.getClass();
            Method m = sFragGetParentFragment;
            if (m == null || !m.getDeclaringClass().isAssignableFrom(type)) {
                m = findMethod(type, "getParentFragment");
                if (m == null) return null;
                sFragGetParentFragment = m;
            }
            return m.invoke(fragment);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void resolveTxMethods(Object tx) {
        Class<?> type = tx.getClass();
        Method k = sTxCommitNowAllowingStateLoss;
        Method i = sTxCommitAllowingStateLoss;
        Method h = sTxCommit;
        if ((k != null && k.getDeclaringClass().isAssignableFrom(type))
                || (i != null && i.getDeclaringClass().isAssignableFrom(type))
                || (h != null && h.getDeclaringClass().isAssignableFrom(type))) {
            return;
        }
        sTxCommitNowAllowingStateLoss = findMethod(type, "k");
        sTxCommitAllowingStateLoss = findMethod(type, "i");
        sTxCommit = findMethod(type, "h");
    }

    private static void invokeAsyncCommitFallback(Object tx) {
        Method commitAllowing = sTxCommitAllowingStateLoss;
        if (commitAllowing != null) {
            try {
                commitAllowing.invoke(tx);
                return;
            } catch (Throwable ignored) {
            }
        }
        Method commit = sTxCommit;
        if (commit != null) {
            try {
                commit.invoke(tx);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void resolveAgentFields(Object agent) {
        Class<?> type = agent.getClass();
        if (sAgentClass == type) return;
        sAgentIsGalleryField = findField(type, "l");
        sAgentFeedField = findField(type, "j");
        sAgentItemsField = findField(type, "b");
        sAgentClass = type;
    }

    private static void resolveFeedMethods(Object feed) {
        Class<?> type = feed.getClass();
        Method count = sFeedCountMethod;
        Method get = sFeedGetMethod;
        if (sFeedClass == type
                || (count != null && count.getDeclaringClass().isAssignableFrom(type)
                && get != null && get.getDeclaringClass().isAssignableFrom(type))) {
            return;
        }
        sFeedCountMethod = findMethod(type, "K");
        sFeedGetMethod = findMethod(type, "h", int.class);
        sFeedClass = type;
    }

    private static void resolveFeedItemTypes() {
        if (sSubmissionClass != null && sCardItemCtor != null) return;
        try {
            Class<?> subCls = Class.forName("net.dean.jraw.models.Submission");
            Class<?> cardCls = Class.forName("jb.a");
            Constructor<?> ctor = cardCls.getDeclaredConstructor(subCls);
            ctor.setAccessible(true);
            sSubmissionClass = subCls;
            sCardItemCtor = ctor;
        } catch (Throwable ignored) {
        }
    }

    private static Field findField(Class<?> type, String name) {
        for (Class<?> cur = type; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            try {
                Field f = cur.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
            }
        }
        return null;
    }

    private static Method findMethod(Class<?> type, String name, Class<?>... params) {
        for (Class<?> cur = type; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            try {
                Method m = cur.getDeclaredMethod(name, params);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
            }
        }
        return null;
    }
}
