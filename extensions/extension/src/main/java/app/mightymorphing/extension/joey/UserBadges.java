package app.mightymorphing.extension.joey;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.text.Editable;
import android.text.InputFilter;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.style.ReplacementSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * RES-style local user tags and Apollo-style new-account warning badges for Joey.
 *
 * <p>Storage: {@code SharedPreferences("mighty_morphing", Context.MODE_PRIVATE)} under:
 * <ul>
 *   <li>{@code "morphe_user_tags"} — JSON map of lowercase username -&gt; {@code {u, l, c, n}}</li>
 *   <li>{@code "morphe_user_ages"} — bounded LRU JSON cache of lowercase username -&gt; {@code [createdMs, cachedMs]}</li>
 *   <li>{@code "morphe_user_age_cutoff"} — monotonic top-2 confirmed &gt;60d {@code t2_} base36 ID cutoff</li>
 *   <li>{@code "new_account_badge"} — boolean toggle (default {@code true})</li>
 * </ul>
 */
public final class UserBadges {
    static final String PREFS_NAME = "mighty_morphing";
    static final String KEY_USER_TAGS = "morphe_user_tags";
    static final String KEY_USER_AGES = "morphe_user_ages";
    static final String KEY_OLD_ID_CUTOFF = "morphe_user_age_cutoff";
    static final String KEY_NEW_ACCOUNT_BADGE = "new_account_badge";

    static final long DAY_MS = 24L * 60L * 60L * 1000L;
    static final int NEW_ACCOUNT_DAYS = 30;
    static final long NEW_ACCOUNT_WINDOW_MS = NEW_ACCOUNT_DAYS * DAY_MS;
    static final int CUTOFF_AGE_MARGIN_DAYS = 60;
    static final long CUTOFF_AGE_MARGIN_MS = CUTOFF_AGE_MARGIN_DAYS * DAY_MS;
    static final long MIN_VALID_CREATED_UTC_MS = 1_100_000_000_000L;

    static final int MAX_AGE_CACHE_MEM = 2048;
    static final int MAX_AGE_CACHE_DISK = 512;
    static final int MAX_AGE_CACHE_ENTRIES = MAX_AGE_CACHE_MEM;
    static final long AGE_CACHE_TTL_MS = 7L * DAY_MS;
    static final long OLD_ACCOUNT_CACHE_TTL_MS = 30L * DAY_MS;
    static final int MAX_BATCH_IDS = 100;
    static final int MAX_COMMENTS_WALKED = 500;
    static final int MAX_FAILED_IDS = 512;

    static final String NEW_ACCOUNT_EMOJI = "\uD83D\uDC76"; // 👶

    private static final int MENU_ID_TAG_USER = 0x70517A01;
    private static final int MAX_ABOUT_JSON_BYTES = 64 * 1024;
    private static final long FALLBACK_FETCH_DELAY_MS = 1500L;

    /** 10 curated pill colors (high-legibility on both light and dark themes). */
    public static final int[] PALETTE = new int[]{
            0xFFE53935, // Coral Red
            0xFFFB8C00, // Sunset Orange
            0xFFFFB300, // Amber Gold
            0xFF43A047, // Emerald Green
            0xFF00897B, // Teal
            0xFF1E88E5, // Sky Blue
            0xFF5E35B1, // Indigo
            0xFFD81B60, // Berry Pink
            0xFF546E7A, // Slate
            0xFF6D4C41, // Espresso
    };

    private static final Object LOCK = new Object();
    private static final Object VIEW_LOCK = new Object();
    private static final LinkedHashMap<String, UserTag> TAGS = new LinkedHashMap<>();
    private static final AgeCache AGE_CACHE = new AgeCache(MAX_AGE_CACHE_MEM);
    private static final OldIdCutoff OLD_ID_CUTOFF = new OldIdCutoff();
    private static final Set<String> IN_FLIGHT_IDS = new HashSet<>();
    private static final LinkedHashMap<String, Boolean> FAILED_IDS = new LinkedHashMap<String, Boolean>(32, 0.75f, true) {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
            return size() > MAX_FAILED_IDS;
        }
    };
    private static final WeakHashMap<TextView, String> TRACKED_COMMENT_VIEWS = new WeakHashMap<>();

    private static volatile boolean sLoaded = false;
    private static volatile boolean sNewAccountBadgeEnabled = true;
    private static volatile boolean sHasTags = false;
    private static volatile boolean sHasNewUsers = false;
    private static volatile Context sAppContext = null;

    private static volatile Handler sMain = null;
    private static final AtomicBoolean FETCH_IN_FLIGHT = new AtomicBoolean(false);
    private static final ExecutorService NET = createIdleDaemonPool();

    private static volatile WeakReference<Activity> sActiveProfileRef = new WeakReference<>(null);
    private static volatile String sActiveProfileUserKey = null;
    private static volatile Runnable sPendingFallbackFetch = null;

    // Cached reflection handles (resolved at most once).
    private static volatile boolean sCurrentAppChecked = false;
    private static volatile Method sCurrentAppMethod = null;
    private static volatile Field sProfileUsernameField = null;
    private static volatile Field sLoaderUsernameField = null;
    private static volatile Field sLoaderActivityField = null;
    private static volatile Method sAccountCreatedMethod = null;
    private static volatile Method sContributionAuthorMethodSub = null;
    private static volatile Method sContributionAuthorMethodCom = null;
    private static volatile boolean sReflectionProfileUserDone = false;
    private static volatile boolean sReflectionLoaderDone = false;
    private static volatile boolean sReflectionAccountDone = false;
    private static volatile Method sGetSupportActionBarMethod = null;
    private static volatile Method sSetSubtitleMethod = null;
    private static volatile boolean sReflectionActionBarDone = false;

    // Cached reflection handles for batched OAuth /api/user_data_by_account_ids comment lookups.
    private static volatile boolean sBatchReflDone = false;
    private static volatile Method sCommentNodeWalkMethod = null;
    private static volatile Method sCommentNodeGetMethod = null;
    private static volatile Method sFullnameMethod = null;
    private static volatile Method sMgrSingletonMethod = null;
    private static volatile Method sMgrClientMethod = null;
    private static volatile Method sClientBatchMethod = null;
    private static volatile Method sRespOkMethod = null;
    private static volatile Method sRespBodyMethod = null;
    private static volatile Method sJsonFieldsMethod = null;
    private static volatile Method sJsonGetMethod = null;
    private static volatile Method sJsonAsDoubleMethod = null;

    private UserBadges() {
    }

    /** Immutable user tag entry. */
    public static final class UserTag {
        public final String username;
        public final String label;
        public final int colorArgb;
        public final String note;

        public UserTag(String username, String label, int colorArgb, String note) {
            this.username = username == null ? "" : username;
            this.label = label == null ? "" : label;
            this.colorArgb = colorArgb;
            this.note = note == null ? "" : note;
        }
    }

    /** Cached account creation timestamp paired with cache write time. */
    static final class AgeEntry {
        final long createdUtcMs;
        final long cachedAtMs;

        AgeEntry(long createdUtcMs, long cachedAtMs) {
            this.createdUtcMs = createdUtcMs;
            this.cachedAtMs = cachedAtMs;
        }

        boolean isFresh(long nowMs, long ttlMs) {
            return cachedAtMs > 0L && nowMs >= cachedAtMs && (nowMs - cachedAtMs) < ttlMs;
        }

        /** Uses a 30-day TTL for established (&gt;=30d) accounts and 7 days for newer ones. */
        boolean isFreshForAge(long nowMs) {
            long ttl = (createdUtcMs > 0L && nowMs - createdUtcMs >= NEW_ACCOUNT_WINDOW_MS)
                    ? OLD_ACCOUNT_CACHE_TTL_MS
                    : AGE_CACHE_TTL_MS;
            return isFresh(nowMs, ttl);
        }
    }

    /**
     * Tracks the top-2 distinct confirmed &gt;60-day-old numeric {@code t2_} account IDs.
     * {@link #cutoff()} returns {@code top2} so a single anomalous ID cannot poison the filter.
     */
    static final class OldIdCutoff {
        long top1;
        long top2;

        long cutoff() {
            return top2;
        }

        boolean recordOldId(long idNum, long createdUtcMs, long nowMs) {
            if (idNum <= 0L || createdUtcMs <= MIN_VALID_CREATED_UTC_MS || nowMs <= 0L) return false;
            if (nowMs - createdUtcMs < CUTOFF_AGE_MARGIN_MS) return false;
            if (idNum == top1 || idNum == top2) return false;
            if (idNum > top1) {
                top2 = top1;
                top1 = idNum;
                return true;
            }
            if (idNum > top2) {
                top2 = idNum;
                return true;
            }
            return false;
        }

        boolean shouldSkip(long idNum) {
            return idNum > 0L && top2 > 0L && idNum <= top2;
        }

        String serialize() {
            return top1 + "," + top2;
        }

        void loadFrom(String raw) {
            long[] pair = deserialize(raw);
            top1 = pair[0];
            top2 = pair[1];
        }

        static long[] deserialize(String raw) {
            if (raw == null || raw.isEmpty()) return new long[]{0L, 0L};
            int comma = raw.indexOf(',');
            if (comma <= 0 || comma >= raw.length() - 1) return new long[]{0L, 0L};
            try {
                long a = Long.parseLong(raw.substring(0, comma).trim());
                long b = Long.parseLong(raw.substring(comma + 1).trim());
                if (a < 0L || b < 0L) return new long[]{0L, 0L};
                if (b > a) {
                    long tmp = a;
                    a = b;
                    b = tmp;
                }
                if (a == b) b = 0L;
                return new long[]{a, b};
            } catch (NumberFormatException ignored) {
                return new long[]{0L, 0L};
            }
        }
    }

    /** Bounded access-order LRU cache for account creation timestamps. */
    static final class AgeCache extends LinkedHashMap<String, AgeEntry> {
        private static final long serialVersionUID = 1L;
        private final int maxEntries;

        AgeCache(int maxEntries) {
            super(Math.min(maxEntries, 32), 0.75f, true);
            this.maxEntries = maxEntries;
        }

        @Override
        protected boolean removeEldestEntry(Map.Entry<String, AgeEntry> eldest) {
            return size() > maxEntries;
        }
    }

    /** Span placement bounds returned by {@link #computeBadgeBounds(int, int, int)}. */
    static final class SpanBounds {
        final int usernameStart;
        final int usernameEnd;
        final int badgeStart;
        final int badgeEnd;

        SpanBounds(int usernameStart, int usernameEnd, int badgeStart, int badgeEnd) {
            this.usernameStart = usernameStart;
            this.usernameEnd = usernameEnd;
            this.badgeStart = badgeStart;
            this.badgeEnd = badgeEnd;
        }
    }

    private static Handler mainHandler() {
        Handler h = sMain;
        if (h == null) {
            synchronized (LOCK) {
                h = sMain;
                if (h == null) {
                    h = new Handler(Looper.getMainLooper());
                    sMain = h;
                }
            }
        }
        return h;
    }

    private static ExecutorService createIdleDaemonPool() {
        ThreadFactory factory = r -> {
            Thread t = new Thread(r, "morphe-user-badges");
            t.setDaemon(true);
            t.setPriority(Thread.NORM_PRIORITY - 1);
            return t;
        };
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                1, 1, 30L, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), factory);
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    // ------------------------------------------------------------------
    // Settings & initialization
    // ------------------------------------------------------------------

    public static void init(Context context) {
        try {
            ensureLoaded(context);
        } catch (Throwable ignored) {
        }
    }

    public static boolean isNewAccountBadgeEnabled() {
        try {
            ensureLoaded(null);
            return sNewAccountBadgeEnabled;
        } catch (Throwable ignored) {
            return sNewAccountBadgeEnabled;
        }
    }

    public static boolean isNewAccountBadgeEnabled(Context context) {
        try {
            ensureLoaded(context);
            return sNewAccountBadgeEnabled;
        } catch (Throwable ignored) {
            return sNewAccountBadgeEnabled;
        }
    }

    public static void setNewAccountBadgeEnabled(Context context, boolean enabled) {
        try {
            ensureLoaded(context);
            sNewAccountBadgeEnabled = enabled;
            SharedPreferences prefs = prefs(context);
            if (prefs != null) {
                prefs.edit().putBoolean(KEY_NEW_ACCOUNT_BADGE, enabled).apply();
            }
        } catch (Throwable ignored) {
        }
    }

    public static int getTagCount() {
        try {
            ensureLoaded(null);
            synchronized (LOCK) {
                return TAGS.size();
            }
        } catch (Throwable ignored) {
            return 0;
        }
    }

    public static int getTagCount(Context context) {
        try {
            ensureLoaded(context);
            synchronized (LOCK) {
                return TAGS.size();
            }
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static SharedPreferences prefs(Context context) {
        Context ctx = context != null ? context : sAppContext;
        if (ctx == null) return null;
        Context app = ctx.getApplicationContext();
        if (app != null) {
            sAppContext = app;
            return app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        }
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private static void ensureLoaded(Context context) {
        if (context != null && sAppContext == null) {
            Context app = context.getApplicationContext();
            if (app != null) sAppContext = app;
        }
        if (sLoaded) return;
        synchronized (LOCK) {
            if (sLoaded) return;
            Context ctx = context != null ? context : sAppContext;
            if (ctx == null) {
                ctx = currentApplication();
                if (ctx != null) sAppContext = ctx;
            }
            if (ctx == null) return;
            SharedPreferences p = prefs(ctx);
            if (p == null) return;

            sNewAccountBadgeEnabled = p.getBoolean(KEY_NEW_ACCOUNT_BADGE, true);

            TAGS.clear();
            String rawTags = p.getString(KEY_USER_TAGS, null);
            if (rawTags != null && !rawTags.isEmpty()) {
                TAGS.putAll(deserializeTags(rawTags));
            }
            sHasTags = !TAGS.isEmpty();

            AGE_CACHE.clear();
            String rawAges = p.getString(KEY_USER_AGES, null);
            long now = System.currentTimeMillis();
            if (rawAges != null && !rawAges.isEmpty()) {
                Map<String, AgeEntry> parsed = deserializeAgeCacheByAge(rawAges, now);
                for (Map.Entry<String, AgeEntry> e : parsed.entrySet()) {
                    AGE_CACHE.put(e.getKey(), e.getValue());
                }
            }
            OLD_ID_CUTOFF.loadFrom(p.getString(KEY_OLD_ID_CUTOFF, null));
            recomputeHasNewUsersLocked(now);
            sLoaded = true;
        }
    }

    private static Context currentApplication() {
        try {
            if (!sCurrentAppChecked) {
                sCurrentAppChecked = true;
                Class<?> at = Class.forName("android.app.ActivityThread");
                sCurrentAppMethod = at.getMethod("currentApplication");
            }
            if (sCurrentAppMethod != null) {
                Object app = sCurrentAppMethod.invoke(null);
                if (app instanceof Context) return (Context) app;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void saveTagsLocked(Context context) {
        sHasTags = !TAGS.isEmpty();
        SharedPreferences p = prefs(context);
        if (p != null) {
            p.edit().putString(KEY_USER_TAGS, serializeTags(TAGS)).apply();
        }
    }

    private static void saveAgesLocked(Context context) {
        recomputeHasNewUsersLocked(System.currentTimeMillis());
        SharedPreferences p = prefs(context);
        if (p != null) {
            p.edit().putString(KEY_USER_AGES, serializeAgeCacheBounded(AGE_CACHE, MAX_AGE_CACHE_DISK)).apply();
        }
    }

    private static void saveAgesAndCutoffLocked(Context context, boolean cutoffChanged) {
        recomputeHasNewUsersLocked(System.currentTimeMillis());
        SharedPreferences p = prefs(context);
        if (p != null) {
            SharedPreferences.Editor ed = p.edit()
                    .putString(KEY_USER_AGES, serializeAgeCacheBounded(AGE_CACHE, MAX_AGE_CACHE_DISK));
            if (cutoffChanged) {
                ed.putString(KEY_OLD_ID_CUTOFF, OLD_ID_CUTOFF.serialize());
            }
            ed.apply();
        }
    }

    private static void recomputeHasNewUsersLocked(long nowMs) {
        boolean any = false;
        for (AgeEntry entry : AGE_CACHE.values()) {
            if (entry != null && formatNewAccountBadge(entry.createdUtcMs, nowMs) != null) {
                any = true;
                break;
            }
        }
        sHasNewUsers = any;
    }

    // ------------------------------------------------------------------
    // Username normalization & tag CRUD (pure helpers for unit tests)
    // ------------------------------------------------------------------

    public static String normalizeUsername(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return null;
        if (s.startsWith("/u/") || s.startsWith("/U/")) {
            s = s.substring(3).trim();
        } else if (s.startsWith("u/") || s.startsWith("U/")) {
            s = s.substring(2).trim();
        }
        if (s.isEmpty()) return null;
        String lower = s.toLowerCase(Locale.ROOT);
        if ("[deleted]".equals(lower) || "[removed]".equals(lower)) {
            return null;
        }
        return lower;
    }

    static String cleanDisplayUsername(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.startsWith("/u/") || s.startsWith("/U/")) {
            s = s.substring(3).trim();
        } else if (s.startsWith("u/") || s.startsWith("U/")) {
            s = s.substring(2).trim();
        }
        return s;
    }

    static boolean putTagInMap(Map<String, UserTag> map, String username, String label, int colorArgb, String note) {
        String key = normalizeUsername(username);
        if (key == null) return false;
        String cleanLabel = label == null ? "" : label.trim();
        if (cleanLabel.isEmpty()) {
            map.remove(key);
            return false;
        }
        if (cleanLabel.length() > 24) cleanLabel = cleanLabel.substring(0, 24).trim();
        String cleanNote = note == null ? "" : note.trim();
        if (cleanNote.length() > 240) cleanNote = cleanNote.substring(0, 240).trim();
        String display = cleanDisplayUsername(username);
        if (display.isEmpty()) display = key;
        map.put(key, new UserTag(display, cleanLabel, colorArgb | 0xFF000000, cleanNote));
        return true;
    }

    static UserTag getTagFromMap(Map<String, UserTag> map, String username) {
        String key = normalizeUsername(username);
        if (key == null) return null;
        return map.get(key);
    }

    static boolean removeTagFromMap(Map<String, UserTag> map, String username) {
        String key = normalizeUsername(username);
        if (key == null) return false;
        return map.remove(key) != null;
    }

    public static UserTag getTag(String username) {
        try {
            if (!sLoaded) ensureLoaded(null);
            if (!sHasTags) return null;
            synchronized (LOCK) {
                return getTagFromMap(TAGS, username);
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void setTag(Context context, String username, String label, int colorArgb, String note) {
        try {
            ensureLoaded(context);
            synchronized (LOCK) {
                putTagInMap(TAGS, username, label, colorArgb, note);
                saveTagsLocked(context);
            }
        } catch (Throwable ignored) {
        }
    }

    public static void removeTag(Context context, String username) {
        try {
            ensureLoaded(context);
            synchronized (LOCK) {
                if (removeTagFromMap(TAGS, username)) {
                    saveTagsLocked(context);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------
    // Account age formatting & JSON parsing (pure helpers for tests)
    // ------------------------------------------------------------------

    /**
     * Returns an inline baby face emoji ({@code "👶"}) for accounts younger than
     * {@link #NEW_ACCOUNT_DAYS} days, or {@code null} if 30+ days old or invalid.
     */
    public static String formatNewAccountBadge(long createdUtcMs, long nowMs) {
        if (createdUtcMs <= 0L || nowMs <= 0L) return null;
        long ageMs = nowMs - createdUtcMs;
        if (ageMs < 0L) {
            // Slight future clock skew (<1h) counts as <1d; larger skew is treated as invalid.
            if (ageMs > -3600_000L) return NEW_ACCOUNT_EMOJI;
            return null;
        }
        if (ageMs >= NEW_ACCOUNT_WINDOW_MS) return null;
        return NEW_ACCOUNT_EMOJI;
    }

    /**
     * Returns an exact human-readable age string for accounts younger than
     * {@link #NEW_ACCOUNT_DAYS} days (e.g., {@code "< 1 day old"}, {@code "1 day old"},
     * {@code "4 days old"}), or {@code null} if 30+ days old or invalid.
     */
    public static String formatAccountAgeDetail(long createdUtcSec, long nowSec) {
        if (createdUtcSec <= 0L || nowSec <= 0L) return null;
        long ageSec = nowSec - createdUtcSec;
        if (ageSec < 0L) {
            if (ageSec > -3600L) return "< 1 day old";
            return null;
        }
        long daySec = 24L * 60L * 60L;
        if (ageSec >= NEW_ACCOUNT_DAYS * daySec) return null;
        long days = ageSec / daySec;
        if (days <= 0L) return "< 1 day old";
        if (days == 1L) return "1 day old";
        return days + " days old";
    }

    /**
     * Parses a Reddit {@code t2_<base36>} account fullname into a positive signed long
     * (API-23 safe, manual overflow check). Returns {@code -1L} on invalid input.
     */
    static long parseAccountIdBase36(String authorFullname) {
        if (authorFullname == null) return -1L;
        String s = authorFullname.trim();
        if (s.length() < 4 || s.length() > 15) return -1L;
        if (s.charAt(0) != 't' && s.charAt(0) != 'T') return -1L;
        if (s.charAt(1) != '2' || s.charAt(2) != '_') return -1L;
        int len = s.length() - 3;
        if (len < 1 || len > 12) return -1L;
        long value = 0L;
        long maxBeforeMul = Long.MAX_VALUE / 36L;
        for (int i = 3; i < s.length(); i++) {
            char c = s.charAt(i);
            int digit;
            if (c >= '0' && c <= '9') digit = c - '0';
            else if (c >= 'a' && c <= 'z') digit = 10 + (c - 'a');
            else if (c >= 'A' && c <= 'Z') digit = 10 + (c - 'A');
            else return -1L;
            if (value > maxBeforeMul) return -1L;
            long next = value * 36L + digit;
            if (next < 0L) return -1L;
            value = next;
        }
        return value > 0L ? value : -1L;
    }

    /**
     * Selects up to {@code maxBatch} deduplicated {@code t2_id -> normalizedUsername} candidates
     * skipping deleted/removed users, invalid IDs, fresh cache entries, in-flight/failed IDs,
     * and IDs at or below the monotonic &gt;60-day cutoff.
     */
    static LinkedHashMap<String, String> selectCandidateIds(
            List<String[]> userAndFullnamePairs,
            Map<String, AgeEntry> ageCache,
            Set<String> skipIds,
            OldIdCutoff cutoff,
            long nowMs,
            int maxBatch) {
        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        if (userAndFullnamePairs == null || userAndFullnamePairs.isEmpty() || maxBatch <= 0) {
            return out;
        }
        for (int i = 0; i < userAndFullnamePairs.size() && out.size() < maxBatch; i++) {
            String[] pair = userAndFullnamePairs.get(i);
            if (pair == null || pair.length < 2) continue;
            String userKey = normalizeUsername(pair[0]);
            if (userKey == null) continue;
            String fullname = pair[1];
            if (fullname == null) continue;
            String trimmedId = fullname.trim();
            long idNum = parseAccountIdBase36(trimmedId);
            if (idNum <= 0L) continue;
            String canonicalId = trimmedId.toLowerCase(Locale.ROOT);
            if (out.containsKey(canonicalId)) continue;
            if (skipIds != null && skipIds.contains(canonicalId)) continue;
            if (cutoff != null && cutoff.shouldSkip(idNum)) continue;
            if (ageCache != null) {
                AgeEntry entry = ageCache.get(userKey);
                if (entry != null && entry.isFreshForAge(nowMs)) continue;
            }
            out.put(canonicalId, userKey);
        }
        return out;
    }

    /** Extracts the normalized leading username from a comment author header CharSequence. */
    static String extractLeadingUsername(CharSequence text) {
        if (text == null || text.length() == 0) return null;
        int end = text.length();
        if (text instanceof Spanned) {
            Spanned sp = (Spanned) text;
            StyleSpan[] styles = sp.getSpans(0, sp.length(), StyleSpan.class);
            if (styles != null) {
                int best = -1;
                for (StyleSpan st : styles) {
                    if (sp.getSpanStart(st) == 0) {
                        int se = sp.getSpanEnd(st);
                        if (se > best) best = se;
                    }
                }
                if (best > 0) end = best;
            }
        }
        if (end == text.length()) {
            int i = 0;
            while (i < end && Character.isWhitespace(text.charAt(i))) i++;
            int start = i;
            while (i < end && !Character.isWhitespace(text.charAt(i))) i++;
            if (i <= start) return null;
            return normalizeUsername(text.subSequence(start, i).toString());
        }
        return normalizeUsername(text.subSequence(0, end).toString());
    }

    /** Computes the insertion index for the inline baby emoji (after username and optional tag pill). */
    static int computeEmojiInsertIndex(CharSequence text, int usernameEnd, int pillEnd) {
        if (text == null) return 0;
        int len = text.length();
        int uEnd = Math.max(0, Math.min(usernameEnd, len));
        if (pillEnd > uEnd && pillEnd <= len) return pillEnd;
        return uEnd;
    }

    static SpanBounds computeBadgeBounds(int usernameLen, int separatorLen, int badgeTextLen) {
        if (usernameLen < 0) usernameLen = 0;
        if (separatorLen < 0) separatorLen = 0;
        if (badgeTextLen < 0) badgeTextLen = 0;
        int start = usernameLen + separatorLen;
        return new SpanBounds(0, usernameLen, start, start + badgeTextLen);
    }

    /** Parses {@code created_utc} (epoch seconds, int or float) from Reddit {@code /about.json}. */
    static long parseAboutJsonCreatedUtcMs(String json) {
        if (json == null || json.isEmpty()) return -1L;
        int keyIdx = json.indexOf("\"created_utc\"");
        if (keyIdx < 0) return -1L;
        int colon = json.indexOf(':', keyIdx + 13);
        if (colon < 0) return -1L;
        int i = colon + 1;
        int len = json.length();
        while (i < len && Character.isWhitespace(json.charAt(i))) i++;
        if (i >= len) return -1L;
        int start = i;
        while (i < len) {
            char c = json.charAt(i);
            if ((c >= '0' && c <= '9') || c == '.' || c == '-' || c == '+' || c == 'e' || c == 'E') {
                i++;
            } else {
                break;
            }
        }
        if (i == start) return -1L;
        try {
            double seconds = Double.parseDouble(json.substring(start, i));
            if (!(seconds > 0.0) || Double.isNaN(seconds) || Double.isInfinite(seconds)) return -1L;
            return Math.round(seconds * 1000.0);
        } catch (NumberFormatException ignored) {
            return -1L;
        }
    }

    // ------------------------------------------------------------------
    // Pure-Java JSON serialization (works in JVM tests without org.json)
    // ------------------------------------------------------------------

    static String serializeTags(Map<String, UserTag> tags) {
        StringBuilder sb = new StringBuilder();
        sb.append('{');
        boolean first = true;
        for (Map.Entry<String, UserTag> e : tags.entrySet()) {
            UserTag t = e.getValue();
            if (t == null || t.label.isEmpty()) continue;
            if (!first) sb.append(',');
            first = false;
            appendJsonString(sb, e.getKey());
            sb.append(":{\"u\":");
            appendJsonString(sb, t.username);
            sb.append(",\"l\":");
            appendJsonString(sb, t.label);
            sb.append(",\"c\":");
            sb.append(t.colorArgb);
            if (!t.note.isEmpty()) {
                sb.append(",\"n\":");
                appendJsonString(sb, t.note);
            }
            sb.append('}');
        }
        sb.append('}');
        return sb.toString();
    }

    static LinkedHashMap<String, UserTag> deserializeTags(String json) {
        LinkedHashMap<String, UserTag> out = new LinkedHashMap<>();
        if (json == null || json.isEmpty()) return out;
        try {
            JsonParser p = new JsonParser(json);
            p.skipWs();
            if (!p.consume('{')) return out;
            p.skipWs();
            if (p.consume('}')) return out;
            while (true) {
                p.skipWs();
                String key = p.readString();
                if (key == null) break;
                p.skipWs();
                if (!p.consume(':')) break;
                p.skipWs();
                if (!p.consume('{')) {
                    p.skipValue();
                } else {
                    String u = key;
                    String l = "";
                    int c = PALETTE[0];
                    String n = "";
                    p.skipWs();
                    if (!p.consume('}')) {
                        while (true) {
                            p.skipWs();
                            String field = p.readString();
                            if (field == null) break;
                            p.skipWs();
                            if (!p.consume(':')) break;
                            p.skipWs();
                            if ("u".equals(field)) {
                                String v = p.readString();
                                if (v != null) u = v;
                            } else if ("l".equals(field)) {
                                String v = p.readString();
                                if (v != null) l = v;
                            } else if ("n".equals(field)) {
                                String v = p.readString();
                                if (v != null) n = v;
                            } else if ("c".equals(field)) {
                                Long v = p.readLong();
                                if (v != null) c = v.intValue();
                            } else {
                                p.skipValue();
                            }
                            p.skipWs();
                            if (p.consume(',')) continue;
                            p.consume('}');
                            break;
                        }
                    }
                    putTagInMap(out, u.isEmpty() ? key : u, l, c, n);
                }
                p.skipWs();
                if (p.consume(',')) continue;
                break;
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    static String serializeAgeCache(Map<String, AgeEntry> cache) {
        StringBuilder sb = new StringBuilder();
        sb.append('{');
        boolean first = true;
        for (Map.Entry<String, AgeEntry> e : cache.entrySet()) {
            AgeEntry entry = e.getValue();
            if (entry == null || entry.createdUtcMs <= 0L) continue;
            if (!first) sb.append(',');
            first = false;
            appendJsonString(sb, e.getKey());
            sb.append(":[");
            sb.append(entry.createdUtcMs);
            sb.append(',');
            sb.append(entry.cachedAtMs);
            sb.append(']');
        }
        sb.append('}');
        return sb.toString();
    }

    static String serializeAgeCacheBounded(Map<String, AgeEntry> cache, int maxEntries) {
        if (cache == null || cache.isEmpty() || maxEntries <= 0) return "{}";
        int total = cache.size();
        int skip = total > maxEntries ? (total - maxEntries) : 0;
        StringBuilder sb = new StringBuilder();
        sb.append('{');
        boolean first = true;
        int idx = 0;
        for (Map.Entry<String, AgeEntry> e : cache.entrySet()) {
            if (idx++ < skip) continue;
            AgeEntry entry = e.getValue();
            if (entry == null || entry.createdUtcMs <= 0L) continue;
            if (!first) sb.append(',');
            first = false;
            appendJsonString(sb, e.getKey());
            sb.append(":[");
            sb.append(entry.createdUtcMs);
            sb.append(',');
            sb.append(entry.cachedAtMs);
            sb.append(']');
        }
        sb.append('}');
        return sb.toString();
    }

    static LinkedHashMap<String, AgeEntry> deserializeAgeCache(String json, long nowMs, long ttlMs) {
        return deserializeAgeCacheInternal(json, nowMs, ttlMs, false);
    }

    static LinkedHashMap<String, AgeEntry> deserializeAgeCacheByAge(String json, long nowMs) {
        return deserializeAgeCacheInternal(json, nowMs, 0L, true);
    }

    private static LinkedHashMap<String, AgeEntry> deserializeAgeCacheInternal(
            String json, long nowMs, long ttlMs, boolean byAge) {
        LinkedHashMap<String, AgeEntry> out = new LinkedHashMap<>();
        if (json == null || json.isEmpty()) return out;
        try {
            JsonParser p = new JsonParser(json);
            p.skipWs();
            if (!p.consume('{')) return out;
            p.skipWs();
            if (p.consume('}')) return out;
            while (true) {
                p.skipWs();
                String key = p.readString();
                if (key == null) break;
                p.skipWs();
                if (!p.consume(':')) break;
                p.skipWs();
                if (p.consume('[')) {
                    p.skipWs();
                    Long created = p.readLong();
                    p.skipWs();
                    p.consume(',');
                    p.skipWs();
                    Long cached = p.readLong();
                    p.skipWs();
                    p.consume(']');
                    if (created != null && cached != null && created > 0L) {
                        AgeEntry entry = new AgeEntry(created, cached);
                        boolean fresh = byAge ? entry.isFreshForAge(nowMs) : entry.isFresh(nowMs, ttlMs);
                        if (fresh) {
                            out.put(key, entry);
                        }
                    }
                } else {
                    p.skipValue();
                }
                p.skipWs();
                if (p.consume(',')) continue;
                break;
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static void appendJsonString(StringBuilder sb, String value) {
        sb.append('"');
        if (value != null) {
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                switch (c) {
                    case '"': sb.append("\\\""); break;
                    case '\\': sb.append("\\\\"); break;
                    case '\b': sb.append("\\b"); break;
                    case '\f': sb.append("\\f"); break;
                    case '\n': sb.append("\\n"); break;
                    case '\r': sb.append("\\r"); break;
                    case '\t': sb.append("\\t"); break;
                    default:
                        if (c < 0x20) {
                            sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                        } else {
                            sb.append(c);
                        }
                }
            }
        }
        sb.append('"');
    }

    private static final class JsonParser {
        private final String s;
        private int pos;

        JsonParser(String s) {
            this.s = s;
        }

        void skipWs() {
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') pos++;
                else break;
            }
        }

        boolean consume(char ch) {
            if (pos < s.length() && s.charAt(pos) == ch) {
                pos++;
                return true;
            }
            return false;
        }

        String readString() {
            if (pos >= s.length() || s.charAt(pos) != '"') return null;
            pos++;
            StringBuilder sb = new StringBuilder();
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '"') return sb.toString();
                if (c == '\\' && pos < s.length()) {
                    char e = s.charAt(pos++);
                    switch (e) {
                        case '"': sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        case '/': sb.append('/'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'u':
                            if (pos + 4 <= s.length()) {
                                String hex = s.substring(pos, pos + 4);
                                sb.append((char) Integer.parseInt(hex, 16));
                                pos += 4;
                            }
                            break;
                        default: sb.append(e);
                    }
                } else {
                    sb.append(c);
                }
            }
            return null;
        }

        Long readLong() {
            int start = pos;
            if (pos < s.length() && s.charAt(pos) == '-') pos++;
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c >= '0' && c <= '9') pos++;
                else break;
            }
            if (pos == start || (pos == start + 1 && s.charAt(start) == '-')) return null;
            return Long.parseLong(s.substring(start, pos));
        }

        void skipValue() {
            skipWs();
            if (pos >= s.length()) return;
            char c = s.charAt(pos);
            if (c == '"') {
                readString();
            } else if (c == '{') {
                pos++;
                skipWs();
                if (consume('}')) return;
                while (pos < s.length()) {
                    skipWs();
                    readString();
                    skipWs();
                    consume(':');
                    skipValue();
                    skipWs();
                    if (consume(',')) continue;
                    consume('}');
                    return;
                }
            } else if (c == '[') {
                pos++;
                skipWs();
                if (consume(']')) return;
                while (pos < s.length()) {
                    skipValue();
                    skipWs();
                    if (consume(',')) continue;
                    consume(']');
                    return;
                }
            } else {
                while (pos < s.length()) {
                    char ch = s.charAt(pos);
                    if (ch == ',' || ch == '}' || ch == ']' || Character.isWhitespace(ch)) break;
                    pos++;
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Inline author badge hooks (Lzd/n;->t and Lzd/n;->u)
    // ------------------------------------------------------------------

    /** Called right after Joey attaches the username span in {@code zd.n.t} (posts). */
    public static void appendForContribution(SpannableStringBuilder ssb, Object contribution) {
        try {
            if (ssb == null || ssb.length() == 0) return;
            if (!sLoaded) ensureLoaded(null);
            boolean checkAge = sNewAccountBadgeEnabled && sHasNewUsers;
            if (!sHasTags && !checkAge) return;

            String username = ssb.toString();
            if (normalizeUsername(username) == null && contribution != null) {
                username = readContributionAuthor(contribution);
            }
            appendBadges(ssb, username, checkAge);
        } catch (Throwable ignored) {
        }
    }

    /** Called right after Joey attaches the username &amp; bold spans in {@code zd.n.u} (comments). */
    public static void appendForUsername(SpannableStringBuilder ssb) {
        try {
            if (ssb == null || ssb.length() == 0) return;
            if (!sLoaded) ensureLoaded(null);
            boolean checkAge = sNewAccountBadgeEnabled && sHasNewUsers;
            if (!sHasTags && !checkAge) return;

            appendBadges(ssb, ssb.toString(), checkAge);
        } catch (Throwable ignored) {
        }
    }

    private static void appendBadges(SpannableStringBuilder ssb, String username, boolean checkAge) {
        String key = normalizeUsername(username);
        if (key == null) return;

        UserTag tag = null;
        String ageBadge = null;
        long now = checkAge ? System.currentTimeMillis() : 0L;

        synchronized (LOCK) {
            if (sHasTags) {
                tag = TAGS.get(key);
            }
            if (checkAge) {
                AgeEntry entry = AGE_CACHE.get(key);
                if (entry != null && entry.isFreshForAge(now)) {
                    ageBadge = formatNewAccountBadge(entry.createdUtcMs, now);
                }
            }
        }

        if (tag != null && !tag.label.isEmpty()) {
            appendPill(ssb, tag.label, tag.colorArgb, contrastTextColor(tag.colorArgb));
        }
        if (ageBadge != null) {
            ssb.append(' ');
            ssb.append(ageBadge);
        }
    }

    private static void appendPill(SpannableStringBuilder ssb, String text, int bgColor, int fgColor) {
        int baseLen = ssb.length();
        SpanBounds bounds = computeBadgeBounds(baseLen, 1, text.length());
        ssb.append(' ');
        ssb.append(text);
        ssb.setSpan(new PillSpan(bgColor, fgColor),
                bounds.badgeStart, bounds.badgeEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private static String readContributionAuthor(Object contribution) {
        try {
            String cls = contribution.getClass().getName();
            if ("net.dean.jraw.models.Submission".equals(cls)) {
                Method m = sContributionAuthorMethodSub;
                if (m == null) {
                    m = contribution.getClass().getMethod("N");
                    sContributionAuthorMethodSub = m;
                }
                Object r = m.invoke(contribution);
                return r instanceof String ? (String) r : null;
            }
            if ("net.dean.jraw.models.Comment".equals(cls)) {
                Method m = sContributionAuthorMethodCom;
                if (m == null) {
                    m = contribution.getClass().getMethod("N");
                    sContributionAuthorMethodCom = m;
                }
                Object r = m.invoke(contribution);
                return r instanceof String ? (String) r : null;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    // ------------------------------------------------------------------
    // Battery-efficient batched OAuth lookup for comments (Ln9/b;.L & Ln9/k$e0;.b)
    // ------------------------------------------------------------------

    /** Hooked at entry of {@code n9.b.L(Submission, CommentNode[])} (background thread). */
    public static void onCommentsLoaded(Object submission, Object[] commentNodes) {
        try {
            ensureLoaded(null);
            if (!sNewAccountBadgeEnabled) return;
            if (isScreenOff()) return;
            if (submission == null && (commentNodes == null || commentNodes.length == 0)) return;
            if (!ensureBatchReflection()) return;

            List<String[]> pairs = new java.util.ArrayList<>(64);
            if (submission != null) {
                collectAuthorPair(submission, pairs);
            }
            if (commentNodes != null) {
                for (int i = 0; i < commentNodes.length && pairs.size() < MAX_COMMENTS_WALKED; i++) {
                    Object root = commentNodes[i];
                    if (root == null) continue;
                    Object iterable = sCommentNodeWalkMethod.invoke(root);
                    if (!(iterable instanceof Iterable<?>)) continue;
                    for (Object node : (Iterable<?>) iterable) {
                        if (pairs.size() >= MAX_COMMENTS_WALKED) break;
                        if (node == null) continue;
                        Object comment = sCommentNodeGetMethod.invoke(node);
                        if (comment != null) {
                            collectAuthorPair(comment, pairs);
                        }
                    }
                }
            }
            if (pairs.isEmpty()) return;

            final LinkedHashMap<String, String> batch;
            final long now = System.currentTimeMillis();
            synchronized (LOCK) {
                Set<String> skip = new HashSet<>(IN_FLIGHT_IDS);
                skip.addAll(FAILED_IDS.keySet());
                batch = selectCandidateIds(pairs, AGE_CACHE, skip, OLD_ID_CUTOFF, now, MAX_BATCH_IDS);
                if (batch.isEmpty()) return;
                IN_FLIGHT_IDS.addAll(batch.keySet());
            }

            final Context appCtx = sAppContext;
            NET.execute(() -> fetchBatchByAccountIds(appCtx, batch));
        } catch (Throwable ignored) {
        }
    }

    private static boolean isScreenOff() {
        try {
            Context ctx = sAppContext;
            if (ctx == null) return false;
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            if (pm == null) return false;
            if (Build.VERSION.SDK_INT >= 20) {
                return !pm.isInteractive();
            }
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean ensureBatchReflection() {
        if (sBatchReflDone) {
            return sCommentNodeWalkMethod != null
                    && sCommentNodeGetMethod != null
                    && sFullnameMethod != null
                    && sMgrSingletonMethod != null
                    && sMgrClientMethod != null
                    && sClientBatchMethod != null
                    && sRespOkMethod != null
                    && sRespBodyMethod != null
                    && sJsonFieldsMethod != null
                    && sJsonGetMethod != null
                    && sJsonAsDoubleMethod != null;
        }
        synchronized (LOCK) {
            if (sBatchReflDone) {
                return sCommentNodeWalkMethod != null
                        && sMgrSingletonMethod != null
                        && sClientBatchMethod != null;
            }
            sBatchReflDone = true;
            try {
                Class<?> commentNodeCls = Class.forName("net.dean.jraw.models.CommentNode");
                sCommentNodeWalkMethod = commentNodeCls.getMethod("G");
                sCommentNodeGetMethod = commentNodeCls.getMethod("p");

                Class<?> jsonWrapperCls = Class.forName("u7.d");
                sFullnameMethod = jsonWrapperCls.getMethod("m", String.class);

                Class<?> mgrCls = Class.forName("e9.c");
                sMgrSingletonMethod = mgrCls.getMethod("q");
                sMgrClientMethod = mgrCls.getMethod("v");

                Class<?> clientCls = Class.forName("r7.e");
                sClientBatchMethod = clientCls.getMethod("z", String[].class);

                Class<?> respCls = Class.forName("net.dean.jraw.http.m");
                sRespOkMethod = respCls.getMethod("m");
                sRespBodyMethod = respCls.getMethod("e");

                Class<?> jsonNodeCls = Class.forName("com.fasterxml.jackson.databind.JsonNode");
                sJsonFieldsMethod = jsonNodeCls.getMethod("fields");
                sJsonGetMethod = jsonNodeCls.getMethod("get", String.class);
                sJsonAsDoubleMethod = jsonNodeCls.getMethod("asDouble", double.class);
                return true;
            } catch (Throwable ignored) {
                return false;
            }
        }
    }

    private static void collectAuthorPair(Object contribution, List<String[]> out) {
        try {
            String username = readContributionAuthor(contribution);
            if (normalizeUsername(username) == null) return;
            Object fn = sFullnameMethod.invoke(contribution, "author_fullname");
            if (!(fn instanceof String)) return;
            String fullname = (String) fn;
            if (fullname.isEmpty()) return;
            out.add(new String[]{username, fullname});
        } catch (Throwable ignored) {
        }
    }

    private static void fetchBatchByAccountIds(Context appCtx, LinkedHashMap<String, String> batch) {
        try {
            Object mgr = sMgrSingletonMethod.invoke(null);
            if (mgr == null) return;
            Object client = sMgrClientMethod.invoke(mgr);
            if (client == null) return;
            String[] ids = batch.keySet().toArray(new String[0]);
            Object resp = sClientBatchMethod.invoke(client, (Object) ids);
            if (resp == null) return;
            Object ok = sRespOkMethod.invoke(resp);
            if (!(ok instanceof Boolean) || !((Boolean) ok).booleanValue()) return;
            Object root = sRespBodyMethod.invoke(resp);
            if (root == null) return;
            Object fieldsObj = sJsonFieldsMethod.invoke(root);
            if (!(fieldsObj instanceof Iterator<?>)) return;

            long now = System.currentTimeMillis();
            Set<String> returnedIds = new HashSet<>();
            Set<String> newlyFoundNewUsers = new HashSet<>();
            boolean cutoffChanged = false;
            boolean cacheChanged = false;

            Iterator<?> it = (Iterator<?>) fieldsObj;
            synchronized (LOCK) {
                while (it.hasNext()) {
                    Object rawEntry = it.next();
                    if (!(rawEntry instanceof Map.Entry<?, ?>)) continue;
                    Map.Entry<?, ?> entry = (Map.Entry<?, ?>) rawEntry;
                    if (!(entry.getKey() instanceof String)) continue;
                    String t2Id = ((String) entry.getKey()).trim().toLowerCase(Locale.ROOT);
                    returnedIds.add(t2Id);
                    String userKey = batch.get(t2Id);
                    if (userKey == null) continue;
                    Object node = entry.getValue();
                    if (node == null) continue;
                    Object createdNode = sJsonGetMethod.invoke(node, "created_utc");
                    if (createdNode == null) continue;
                    Object secObj = sJsonAsDoubleMethod.invoke(createdNode, -1.0);
                    if (!(secObj instanceof Double)) continue;
                    double sec = ((Double) secObj).doubleValue();
                    if (!(sec > 0.0) || Double.isNaN(sec) || Double.isInfinite(sec)) continue;
                    long createdMs = Math.round(sec * 1000.0);
                    AGE_CACHE.put(userKey, new AgeEntry(createdMs, now));
                    cacheChanged = true;
                    if (OLD_ID_CUTOFF.recordOldId(parseAccountIdBase36(t2Id), createdMs, now)) {
                        cutoffChanged = true;
                    }
                    if (formatNewAccountBadge(createdMs, now) != null) {
                        newlyFoundNewUsers.add(userKey);
                    }
                }
                for (String reqId : batch.keySet()) {
                    if (!returnedIds.contains(reqId)) {
                        FAILED_IDS.put(reqId, Boolean.TRUE);
                    }
                }
                if (cacheChanged || cutoffChanged) {
                    saveAgesAndCutoffLocked(appCtx, cutoffChanged);
                }
            }

            if (!newlyFoundNewUsers.isEmpty()) {
                mainHandler().post(() -> refreshTrackedCommentViews(newlyFoundNewUsers));
            }
        } catch (Throwable ignored) {
        } finally {
            synchronized (LOCK) {
                IN_FLIGHT_IDS.removeAll(batch.keySet());
            }
        }
    }

    /** Hooked right after {@code n9.h.f.setText(...)} in {@code n9.k$e0.b(Void)} (main thread). */
    public static void trackCommentAuthorView(TextView tv) {
        try {
            if (tv == null) return;
            if (!sNewAccountBadgeEnabled) return;
            CharSequence text = tv.getText();
            String key = extractLeadingUsername(text);
            if (AnonymousUsername.REPLACEMENT.equals(key) && AnonymousUsername.isEnabled(tv.getContext())) {
                synchronized (VIEW_LOCK) {
                    TRACKED_COMMENT_VIEWS.remove(tv);
                }
                return;
            }
            if (key == null) {
                synchronized (VIEW_LOCK) {
                    TRACKED_COMMENT_VIEWS.remove(tv);
                }
                return;
            }
            if (!sLoaded) ensureLoaded(tv.getContext());
            long now = System.currentTimeMillis();
            boolean knownNew = false;
            boolean knownOld = false;
            synchronized (LOCK) {
                AgeEntry entry = AGE_CACHE.get(key);
                if (entry != null && entry.isFreshForAge(now)) {
                    if (formatNewAccountBadge(entry.createdUtcMs, now) != null) {
                        knownNew = true;
                    } else {
                        knownOld = true;
                    }
                }
            }
            if (knownNew) {
                insertBabyEmojiIfMissing(tv, key);
                synchronized (VIEW_LOCK) {
                    TRACKED_COMMENT_VIEWS.remove(tv);
                }
            } else if (knownOld) {
                synchronized (VIEW_LOCK) {
                    TRACKED_COMMENT_VIEWS.remove(tv);
                }
            } else {
                synchronized (VIEW_LOCK) {
                    TRACKED_COMMENT_VIEWS.put(tv, key);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void refreshTrackedCommentViews(Set<String> newUserKeys) {
        if (newUserKeys == null || newUserKeys.isEmpty() || !sNewAccountBadgeEnabled) return;
        try {
            List<Map.Entry<TextView, String>> matches = new java.util.ArrayList<>();
            synchronized (VIEW_LOCK) {
                Iterator<Map.Entry<TextView, String>> it = TRACKED_COMMENT_VIEWS.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<TextView, String> e = it.next();
                    TextView tv = e.getKey();
                    String key = e.getValue();
                    if (tv == null || key == null) {
                        it.remove();
                        continue;
                    }
                    if (newUserKeys.contains(key)) {
                        matches.add(new java.util.AbstractMap.SimpleEntry<>(tv, key));
                        it.remove();
                    }
                }
            }
            for (Map.Entry<TextView, String> m : matches) {
                TextView tv = m.getKey();
                String key = m.getValue();
                if (!tv.isAttachedToWindow()) continue;
                String currentKey = extractLeadingUsername(tv.getText());
                if (!key.equals(currentKey)) continue;
                insertBabyEmojiIfMissing(tv, key);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void insertBabyEmojiIfMissing(TextView tv, String expectedKey) {
        try {
            CharSequence text = tv.getText();
            if (text == null || text.length() == 0) return;
            int usernameEnd = text.length();
            int pillEnd = -1;
            if (text instanceof Spanned) {
                Spanned sp = (Spanned) text;
                StyleSpan[] styles = sp.getSpans(0, sp.length(), StyleSpan.class);
                if (styles != null) {
                    int best = -1;
                    for (StyleSpan st : styles) {
                        if (sp.getSpanStart(st) == 0) {
                            int se = sp.getSpanEnd(st);
                            if (se > best) best = se;
                        }
                    }
                    if (best > 0) usernameEnd = best;
                }
                PillSpan[] pills = sp.getSpans(0, sp.length(), PillSpan.class);
                if (pills != null) {
                    for (PillSpan p : pills) {
                        int ps = sp.getSpanStart(p);
                        if (ps == usernameEnd + 1) {
                            pillEnd = Math.max(pillEnd, sp.getSpanEnd(p));
                        }
                    }
                }
            }
            if (usernameEnd == text.length()) {
                int i = 0;
                while (i < usernameEnd && Character.isWhitespace(text.charAt(i))) i++;
                while (i < usernameEnd && !Character.isWhitespace(text.charAt(i))) i++;
                usernameEnd = i;
            }
            int insertPos = computeEmojiInsertIndex(text, usernameEnd, pillEnd);
            int lookEnd = Math.min(text.length(), insertPos + 4);
            if (text.subSequence(insertPos, lookEnd).toString().contains(NEW_ACCOUNT_EMOJI)) {
                return;
            }
            SpannableStringBuilder updated = new SpannableStringBuilder(text);
            updated.insert(insertPos, " " + NEW_ACCOUNT_EMOJI);
            tv.setText(updated);
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------
    // UserProfileActivity hooks & on-demand account-age lookup
    // ------------------------------------------------------------------

    /** Hooked at the end of {@code UserProfileActivity.onCreate(Bundle)}. */
    public static void onProfileOpened(Activity activity, String username) {
        try {
            if (activity == null) return;
            ensureLoaded(activity);
            String key = normalizeUsername(username);
            sActiveProfileRef = new WeakReference<>(activity);
            sActiveProfileUserKey = key;
            if (key == null) return;

            String display = cleanDisplayUsername(username);
            refreshProfileSubtitle(activity, display);

            if (!sNewAccountBadgeEnabled) return;
            long now = System.currentTimeMillis();
            boolean fresh;
            synchronized (LOCK) {
                AgeEntry entry = AGE_CACHE.get(key);
                fresh = entry != null && entry.isFreshForAge(now);
            }
            if (fresh) return;

            // Cancel any prior pending fallback runnable.
            cancelPendingFallback();
            final String targetKey = key;
            final String targetDisplay = display;
            final WeakReference<Activity> ref = new WeakReference<>(activity);
            Runnable fallback = () -> {
                sPendingFallbackFetch = null;
                Activity act = ref.get();
                if (act == null || act.isFinishing() || act.isDestroyed()) return;
                if (!targetKey.equals(sActiveProfileUserKey)) return;
                if (!sNewAccountBadgeEnabled) return;
                synchronized (LOCK) {
                    AgeEntry e = AGE_CACHE.get(targetKey);
                    if (e != null && e.isFreshForAge(System.currentTimeMillis())) {
                        return;
                    }
                }
                fetchUserAboutOnDemand(act.getApplicationContext(), targetKey, targetDisplay, ref);
            };
            sPendingFallbackFetch = fallback;
            // Give Joey's own JRAW Account fetch a chance to populate the cache first.
            mainHandler().postDelayed(fallback, FALLBACK_FETCH_DELAY_MS);
        } catch (Throwable ignored) {
        }
    }

    private static void cancelPendingFallback() {
        Runnable prev = sPendingFallbackFetch;
        if (prev != null) {
            if (sMain != null) sMain.removeCallbacks(prev);
            sPendingFallbackFetch = null;
        }
    }

    /** Hooked at the end of {@code gc.f.a(gc.f, Account)} — captures JRAW's already-loaded created_utc. */
    public static void recordProfileAccount(Object profileLoader, Object account) {
        try {
            if (profileLoader == null || account == null) return;
            if (!sReflectionLoaderDone) {
                sReflectionLoaderDone = true;
                Class<?> c = profileLoader.getClass();
                Field userField = c.getDeclaredField("d");
                userField.setAccessible(true);
                sLoaderUsernameField = userField;
                Field actField = c.getDeclaredField("i");
                actField.setAccessible(true);
                sLoaderActivityField = actField;
            }
            if (sLoaderUsernameField == null) return;
            Object rawUser = sLoaderUsernameField.get(profileLoader);
            if (!(rawUser instanceof String)) return;
            String username = (String) rawUser;
            String key = normalizeUsername(username);
            if (key == null) return;

            Object rawAct = sLoaderActivityField != null ? sLoaderActivityField.get(profileLoader) : null;
            Context ctx = rawAct instanceof Context ? (Context) rawAct : sAppContext;
            ensureLoaded(ctx);

            if (!sReflectionAccountDone) {
                sReflectionAccountDone = true;
                sAccountCreatedMethod = account.getClass().getMethod("z");
            }
            if (sAccountCreatedMethod == null) return;
            Object dateObj = sAccountCreatedMethod.invoke(account);
            if (!(dateObj instanceof Date)) return;
            long createdMs = ((Date) dateObj).getTime();
            if (createdMs <= 0L) return;

            long now = System.currentTimeMillis();
            synchronized (LOCK) {
                AGE_CACHE.put(key, new AgeEntry(createdMs, now));
                saveAgesLocked(ctx);
            }
            if (key.equals(sActiveProfileUserKey)) {
                cancelPendingFallback();
            }
            if (rawAct instanceof Activity) {
                final WeakReference<Activity> actRef = new WeakReference<>((Activity) rawAct);
                final String display = cleanDisplayUsername(username);
                mainHandler().post(() -> {
                    Activity a = actRef.get();
                    if (a != null && !a.isFinishing() && !a.isDestroyed()) {
                        refreshProfileSubtitle(a, display);
                    }
                });
            }
        } catch (Throwable ignored) {
        }
    }

    private static void fetchUserAboutOnDemand(Context appCtx, String userKey, String displayName,
                                               WeakReference<Activity> actRef) {
        if (!FETCH_IN_FLIGHT.compareAndSet(false, true)) return;
        NET.execute(() -> {
            HttpURLConnection conn = null;
            try {
                String encoded = URLEncoder.encode(displayName, "UTF-8");
                URL url = URI.create("https://www.reddit.com/user/" + encoded + "/about.json").toURL();
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(5000);
                conn.setReadTimeout(6000);
                conn.setInstanceFollowRedirects(true);
                conn.setRequestProperty("Accept", "application/json");
                conn.setRequestProperty("User-Agent", "android:app.mightymorphing.joey:2.1.0 (on-demand profile age)");
                int code = conn.getResponseCode();
                if (code != 200) return;

                String body = readBoundedUtf8(conn.getInputStream(), MAX_ABOUT_JSON_BYTES);
                long createdMs = parseAboutJsonCreatedUtcMs(body);
                if (createdMs <= 0L) return;

                long now = System.currentTimeMillis();
                synchronized (LOCK) {
                    AGE_CACHE.put(userKey, new AgeEntry(createdMs, now));
                    saveAgesLocked(appCtx);
                }
                mainHandler().post(() -> {
                    Activity a = actRef.get();
                    if (a != null && !a.isFinishing() && !a.isDestroyed()) {
                        refreshProfileSubtitle(a, displayName);
                    }
                });
            } catch (Throwable ignored) {
            } finally {
                if (conn != null) {
                    try {
                        conn.disconnect();
                    } catch (Throwable ignored) {
                    }
                }
                FETCH_IN_FLIGHT.set(false);
            }
        });
    }

    private static String readBoundedUtf8(InputStream in, int maxBytes) throws Exception {
        if (in == null) return "";
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(4096, maxBytes));
            byte[] buf = new byte[2048];
            int total = 0;
            int n;
            while (total < maxBytes && (n = in.read(buf, 0, Math.min(buf.length, maxBytes - total))) != -1) {
                out.write(buf, 0, n);
                total += n;
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
    }

    /** Hooked in {@code UserProfileActivity.onCreateOptionsMenu(Menu)}. */
    public static void onCreateProfileMenu(Activity activity, Menu menu, String username) {
        try {
            if (activity == null || menu == null) return;
            ensureLoaded(activity);
            if (normalizeUsername(username) == null) return;
            UserTag existing = getTag(username);
            String title = existing != null ? "Edit tag (" + existing.label + ")" : "Tag user";
            MenuItem item = menu.findItem(MENU_ID_TAG_USER);
            if (item == null) {
                item = menu.add(Menu.NONE, MENU_ID_TAG_USER, Menu.CATEGORY_SECONDARY, title);
                item.setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER);
            } else {
                item.setTitle(title);
            }
        } catch (Throwable ignored) {
        }
    }

    /** Hooked at the top of {@code UserProfileActivity.onOptionsItemSelected(MenuItem)}. */
    public static boolean onProfileMenuSelected(Activity activity, MenuItem item) {
        try {
            if (activity == null || item == null || item.getItemId() != MENU_ID_TAG_USER) {
                return false;
            }
            String username = readProfileUsername(activity);
            if (normalizeUsername(username) == null) return true;
            showTagEditor(activity, username, () -> {
                refreshProfileSubtitle(activity, cleanDisplayUsername(username));
                try {
                    activity.invalidateOptionsMenu();
                } catch (Throwable ignored) {
                }
            });
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String readProfileUsername(Activity activity) {
        try {
            if (!sReflectionProfileUserDone) {
                sReflectionProfileUserDone = true;
                Field f = activity.getClass().getDeclaredField("R0");
                f.setAccessible(true);
                sProfileUsernameField = f;
            }
            if (sProfileUsernameField != null) {
                Object v = sProfileUsernameField.get(activity);
                if (v instanceof String) return (String) v;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void refreshProfileSubtitle(Activity activity, String displayName) {
        try {
            if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
            String key = normalizeUsername(displayName);
            if (key == null) return;
            UserTag tag = null;
            String ageBadge = null;
            long ageCreatedUtcMs = 0L;
            long now = System.currentTimeMillis();
            synchronized (LOCK) {
                tag = TAGS.get(key);
                if (sNewAccountBadgeEnabled) {
                    AgeEntry e = AGE_CACHE.get(key);
                    if (e != null && e.isFreshForAge(now)) {
                        ageBadge = formatNewAccountBadge(e.createdUtcMs, now);
                        ageCreatedUtcMs = e.createdUtcMs;
                    }
                }
            }
            SpannableStringBuilder sub = new SpannableStringBuilder();
            if (tag != null && !tag.label.isEmpty()) {
                int start = sub.length();
                sub.append(tag.label);
                sub.setSpan(new PillSpan(tag.colorArgb, contrastTextColor(tag.colorArgb)),
                        start, sub.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            if (ageBadge != null) {
                if (sub.length() > 0) sub.append(' ');
                sub.append(ageBadge);
                String detail = formatAccountAgeDetail(ageCreatedUtcMs / 1000L, now / 1000L);
                if (detail != null) {
                    sub.append(' ').append(detail);
                }
            }
            setSupportSubtitle(activity, sub.length() > 0 ? sub : null);
        } catch (Throwable ignored) {
        }
    }

    private static void setSupportSubtitle(Activity activity, CharSequence subtitle) {
        try {
            if (!sReflectionActionBarDone) {
                sReflectionActionBarDone = true;
                sGetSupportActionBarMethod = activity.getClass().getMethod("getSupportActionBar");
            }
            if (sGetSupportActionBarMethod == null) return;
            Object bar = sGetSupportActionBarMethod.invoke(activity);
            if (bar == null) return;
            if (sSetSubtitleMethod == null) {
                // Support ActionBar exposes setSubtitle(CharSequence) (or obfuscated? Guard via name search).
                try {
                    sSetSubtitleMethod = bar.getClass().getMethod("setSubtitle", CharSequence.class);
                } catch (Throwable ignored) {
                    return;
                }
            }
            sSetSubtitleMethod.invoke(bar, subtitle);
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------
    // Tag Editor & Tag Manager Dialogs (MorpheDialog)
    // ------------------------------------------------------------------

    public static void showTagEditor(Activity activity, String username) {
        showTagEditor(activity, username, null);
    }

    public static void showTagEditor(Activity activity, String username, Runnable onChanged) {
        try {
            if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
            ensureLoaded(activity);
            String key = normalizeUsername(username);
            if (key == null) return;
            String display = cleanDisplayUsername(username);
            UserTag existing = getTag(username);

            float density = activity.getResources().getDisplayMetrics().density;
            String info = "u/" + AnonymousUsername.maskOwnUsername(activity, display);
            synchronized (LOCK) {
                AgeEntry age = AGE_CACHE.get(key);
                if (age != null && age.createdUtcMs > 0L) {
                    long days = Math.max(0L, (System.currentTimeMillis() - age.createdUtcMs) / DAY_MS);
                    String date = new SimpleDateFormat("MMM d, yyyy", Locale.US).format(new Date(age.createdUtcMs));
                    info += "  \u00B7  " + (days == 0 ? "<1d old" : days + "d old") + " (" + date + ")";
                }
            }

            LinearLayout page = MorpheDialog.page(activity, existing != null ? "Edit user tag" : "Tag user", info);

            // Live pill preview.
            TextView preview = new TextView(activity);
            preview.setTextSize(14);
            preview.setTextColor(MorpheDialog.text(activity));
            preview.setPadding(0, 0, 0, Math.round(10 * density));
            page.addView(preview);

            // Label input.
            page.addView(MorpheDialog.section(activity, "Tag label", MorpheDialog.sub(activity)));
            EditText labelInput = styledInput(activity, "e.g. Friend, Dev, Troll", 24, true);
            if (existing != null) labelInput.setText(existing.label);
            page.addView(labelInput);

            // Color swatch grid (2 rows x 5).
            page.addView(MorpheDialog.section(activity, "Color", MorpheDialog.sub(activity)));
            final int[] chosenColor = {existing != null ? existing.colorArgb : PALETTE[5]};
            final View[] swatches = new View[PALETTE.length];
            LinearLayout grid = new LinearLayout(activity);
            grid.setOrientation(LinearLayout.VERTICAL);
            grid.setPadding(0, Math.round(4 * density), 0, Math.round(6 * density));

            Runnable updatePreview = () -> {
                String txt = labelInput.getText() == null ? "" : labelInput.getText().toString().trim();
                SpannableStringBuilder sb = new SpannableStringBuilder("Preview: ");
                String pillTxt = txt.isEmpty() ? "Tag" : txt;
                int st = sb.length();
                sb.append(pillTxt);
                sb.setSpan(new PillSpan(chosenColor[0], contrastTextColor(chosenColor[0])),
                        st, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                preview.setText(sb);
            };

            Runnable refreshSwatches = () -> {
                for (int i = 0; i < PALETTE.length; i++) {
                    GradientDrawable d = new GradientDrawable();
                    d.setShape(GradientDrawable.OVAL);
                    d.setColor(PALETTE[i]);
                    if ((PALETTE[i] | 0xFF000000) == (chosenColor[0] | 0xFF000000)) {
                        d.setStroke(Math.round(3 * density), 0xFFFFFFFF);
                    } else {
                        d.setStroke(Math.max(1, Math.round(density)), 0x33FFFFFF);
                    }
                    swatches[i].setBackground(d);
                }
            };

            int swatchSize = Math.round(34 * density);
            int swatchMargin = Math.round(5 * density);
            for (int r = 0; r < 2; r++) {
                LinearLayout row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_HORIZONTAL);
                for (int c = 0; c < 5; c++) {
                    int idx = r * 5 + c;
                    View dot = new View(activity);
                    dot.setClickable(true);
                    dot.setFocusable(true);
                    dot.setContentDescription("Tag color " + (idx + 1));
                    dot.setOnClickListener(v -> {
                        chosenColor[0] = PALETTE[idx];
                        refreshSwatches.run();
                        updatePreview.run();
                    });
                    swatches[idx] = dot;
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(swatchSize, swatchSize);
                    lp.setMargins(swatchMargin, swatchMargin, swatchMargin, swatchMargin);
                    row.addView(dot, lp);
                }
                grid.addView(row);
            }
            page.addView(grid);
            refreshSwatches.run();
            updatePreview.run();

            labelInput.addTextChangedListener(new TextWatcher() {
                @Override
                public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                }

                @Override
                public void onTextChanged(CharSequence s, int start, int before, int count) {
                    updatePreview.run();
                }

                @Override
                public void afterTextChanged(Editable s) {
                }
            });

            // Optional note input.
            page.addView(MorpheDialog.section(activity, "Note (optional)", MorpheDialog.sub(activity)));
            EditText noteInput = styledInput(activity, "Private note about u/" + display, 240, false);
            if (existing != null && !existing.note.isEmpty()) noteInput.setText(existing.note);
            page.addView(noteInput);

            AlertDialog[] holder = new AlertDialog[1];
            TextView cancel = MorpheDialog.action(activity, "Cancel", MorpheDialog.SUB);
            cancel.setOnClickListener(v -> {
                if (holder[0] != null) holder[0].dismiss();
            });
            TextView save = MorpheDialog.action(activity, "Save", MorpheDialog.GOLD);
            save.setOnClickListener(v -> {
                String lbl = labelInput.getText() == null ? "" : labelInput.getText().toString().trim();
                String note = noteInput.getText() == null ? "" : noteInput.getText().toString().trim();
                if (lbl.isEmpty()) {
                    removeTag(activity, display);
                } else {
                    setTag(activity, display, lbl, chosenColor[0], note);
                }
                if (holder[0] != null) holder[0].dismiss();
                if (onChanged != null) onChanged.run();
            });

            LinearLayout bar;
            if (existing != null) {
                TextView remove = MorpheDialog.action(activity, "Remove", MorpheDialog.SUB);
                remove.setOnClickListener(v -> {
                    removeTag(activity, display);
                    if (holder[0] != null) holder[0].dismiss();
                    if (onChanged != null) onChanged.run();
                });
                bar = MorpheDialog.actions(activity, remove, cancel, save);
            } else {
                bar = MorpheDialog.actions(activity, cancel, save);
            }
            page.addView(bar);
            holder[0] = MorpheDialog.show(activity, page);
        } catch (Throwable ignored) {
        }
    }

    /** Shows the "Manage user tags" dialog (exposed for {@code MorpheSettingsActivity}). */
    public static void showTagManager(Activity activity) {
        try {
            if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
            ensureLoaded(activity);
            float density = activity.getResources().getDisplayMetrics().density;

            List<UserTag> list = new ArrayList<>();
            synchronized (LOCK) {
                list.addAll(TAGS.values());
            }
            Collections.sort(list, Comparator.comparing(t -> t.username.toLowerCase(Locale.ROOT)));

            LinearLayout page = MorpheDialog.page(activity, "User tags",
                    list.isEmpty() ? null : list.size() + (list.size() == 1 ? " tagged user" : " tagged users"));

            AlertDialog[] holder = new AlertDialog[1];
            if (list.isEmpty()) {
                TextView empty = new TextView(activity);
                empty.setText("No user tags yet. Open any user profile and tap \u201CTag user\u201D, or tap Add below.");
                empty.setTextColor(MorpheDialog.sub(activity));
                empty.setTextSize(14);
                empty.setPadding(0, Math.round(12 * density), 0, Math.round(12 * density));
                page.addView(empty);
            } else {
                LinearLayout rows = new LinearLayout(activity);
                rows.setOrientation(LinearLayout.VERTICAL);
                for (int i = 0; i < list.size(); i++) {
                    UserTag tag = list.get(i);
                    LinearLayout row = new LinearLayout(activity);
                    row.setOrientation(LinearLayout.VERTICAL);
                    row.setPadding(0, Math.round(10 * density), 0, Math.round(10 * density));
                    row.setClickable(true);
                    row.setFocusable(true);

                    TextView line = new TextView(activity);
                    SpannableStringBuilder sb = new SpannableStringBuilder("u/" + tag.username);
                    appendPill(sb, tag.label, tag.colorArgb, contrastTextColor(tag.colorArgb));
                    line.setText(sb);
                    line.setTextColor(MorpheDialog.text(activity));
                    line.setTextSize(15);
                    row.addView(line);

                    if (!tag.note.isEmpty()) {
                        TextView note = new TextView(activity);
                        note.setText(tag.note);
                        note.setTextColor(MorpheDialog.sub(activity));
                        note.setTextSize(12);
                        note.setSingleLine(true);
                        note.setEllipsize(TextUtils.TruncateAt.END);
                        note.setPadding(0, Math.round(2 * density), 0, 0);
                        row.addView(note);
                    }

                    row.setOnClickListener(v -> {
                        if (holder[0] != null) holder[0].dismiss();
                        showTagEditor(activity, tag.username, () -> showTagManager(activity));
                    });
                    rows.addView(row);

                    if (i < list.size() - 1) {
                        View div = new View(activity);
                        div.setBackgroundColor((MorpheDialog.sub(activity) & 0x00FFFFFF) | 0x33000000);
                        rows.addView(div, new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Math.round(density))));
                    }
                }
                ScrollView scroller = MorpheDialog.scroller(activity, rows);
                page.addView(scroller);
            }

            TextView add = MorpheDialog.action(activity, "Add", MorpheDialog.SUB);
            add.setOnClickListener(v -> {
                if (holder[0] != null) holder[0].dismiss();
                promptAddUsername(activity);
            });
            TextView done = MorpheDialog.action(activity, "Done", MorpheDialog.GOLD);
            done.setOnClickListener(v -> {
                if (holder[0] != null) holder[0].dismiss();
            });
            page.addView(MorpheDialog.actions(activity, add, done));
            holder[0] = MorpheDialog.show(activity, page);
        } catch (Throwable ignored) {
        }
    }

    private static void promptAddUsername(Activity activity) {
        try {
            LinearLayout page = MorpheDialog.page(activity, "Add user tag", "Enter a Reddit username to tag.");
            EditText input = styledInput(activity, "e.g. spez", 40, true);
            page.addView(input);

            AlertDialog[] holder = new AlertDialog[1];
            TextView cancel = MorpheDialog.action(activity, "Cancel", MorpheDialog.SUB);
            cancel.setOnClickListener(v -> {
                if (holder[0] != null) holder[0].dismiss();
                showTagManager(activity);
            });
            TextView next = MorpheDialog.action(activity, "Next", MorpheDialog.GOLD);
            next.setOnClickListener(v -> {
                String raw = input.getText() == null ? "" : input.getText().toString();
                if (normalizeUsername(raw) == null) {
                    Toast.makeText(activity, "Enter a valid username", Toast.LENGTH_SHORT).show();
                    return;
                }
                if (holder[0] != null) holder[0].dismiss();
                showTagEditor(activity, cleanDisplayUsername(raw), () -> showTagManager(activity));
            });
            page.addView(MorpheDialog.actions(activity, cancel, next));
            holder[0] = MorpheDialog.show(activity, page);
        } catch (Throwable ignored) {
        }
    }

    private static EditText styledInput(Activity activity, String hint, int maxLen, boolean singleLine) {
        float density = activity.getResources().getDisplayMetrics().density;
        EditText et = new EditText(activity);
        et.setHint(hint);
        et.setTextColor(MorpheDialog.text(activity));
        et.setHintTextColor(MorpheDialog.sub(activity));
        et.setTextSize(15);
        et.setSingleLine(singleLine);
        if (!singleLine) {
            et.setMaxLines(3);
            et.setMinLines(2);
            et.setGravity(Gravity.TOP | Gravity.START);
        } else {
            et.setImeOptions(EditorInfo.IME_ACTION_DONE);
        }
        et.setFilters(new InputFilter[]{new InputFilter.LengthFilter(maxLen)});
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(10 * density);
        bg.setColor((MorpheDialog.sub(activity) & 0x00FFFFFF) | 0x1A000000);
        bg.setStroke(Math.max(1, Math.round(density)), (MorpheDialog.sub(activity) & 0x00FFFFFF) | 0x44000000);
        et.setBackground(bg);
        int padH = Math.round(12 * density);
        int padV = Math.round(9 * density);
        et.setPadding(padH, padV, padH, padV);
        return et;
    }

    // ------------------------------------------------------------------
    // Rounded pill ReplacementSpan (zero allocations in draw/getSize)
    // ------------------------------------------------------------------

    static int contrastTextColor(int bgArgb) {
        int r = (bgArgb >> 16) & 0xFF;
        int g = (bgArgb >> 8) & 0xFF;
        int b = bgArgb & 0xFF;
        double luma = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0;
        return luma > 0.62 ? 0xFF1A1A1A : 0xFFFFFFFF;
    }

    static final class PillSpan extends ReplacementSpan {
        private static final float TEXT_SCALE = 0.78f;
        private static final float PAD_H_SCALE = 0.44f;
        private static final float PAD_V_SCALE = 0.14f;

        private final int bgColor;
        private final int fgColor;
        private final RectF rect = new RectF();
        private final Paint.FontMetrics metrics = new Paint.FontMetrics();

        PillSpan(int bgColor, int fgColor) {
            this.bgColor = bgColor;
            this.fgColor = fgColor;
        }

        @Override
        public int getSize(Paint paint, CharSequence text, int start, int end, Paint.FontMetricsInt fm) {
            float origSize = paint.getTextSize();
            boolean origBold = paint.isFakeBoldText();
            paint.setTextSize(origSize * TEXT_SCALE);
            paint.setFakeBoldText(true);
            float tw = paint.measureText(text, start, end);
            float padH = Math.max(4f, origSize * PAD_H_SCALE);
            paint.setTextSize(origSize);
            paint.setFakeBoldText(origBold);
            return Math.round(tw + padH * 2f);
        }

        @Override
        public void draw(Canvas canvas, CharSequence text, int start, int end,
                         float x, int top, int y, int bottom, Paint paint) {
            float origSize = paint.getTextSize();
            int origColor = paint.getColor();
            Paint.Style origStyle = paint.getStyle();
            boolean origBold = paint.isFakeBoldText();
            boolean origAa = paint.isAntiAlias();

            paint.getFontMetrics(metrics);
            float midY = y + (metrics.ascent + metrics.descent) * 0.5f;

            paint.setAntiAlias(true);
            paint.setTextSize(origSize * TEXT_SCALE);
            paint.setFakeBoldText(true);
            paint.getFontMetrics(metrics);

            float tw = paint.measureText(text, start, end);
            float padH = Math.max(4f, origSize * PAD_H_SCALE);
            float padV = Math.max(1.5f, origSize * PAD_V_SCALE);
            float pillH = (metrics.descent - metrics.ascent) + padV * 2f;

            rect.set(x, midY - pillH * 0.5f, x + tw + padH * 2f, midY + pillH * 0.5f);
            float radius = pillH * 0.5f;

            paint.setStyle(Paint.Style.FILL);
            paint.setColor(bgColor);
            canvas.drawRoundRect(rect, radius, radius, paint);

            float baseline = midY - (metrics.ascent + metrics.descent) * 0.5f;
            paint.setColor(fgColor);
            canvas.drawText(text, start, end, x + padH, baseline, paint);

            paint.setTextSize(origSize);
            paint.setColor(origColor);
            paint.setStyle(origStyle);
            paint.setFakeBoldText(origBold);
            paint.setAntiAlias(origAa);
        }
    }
}
