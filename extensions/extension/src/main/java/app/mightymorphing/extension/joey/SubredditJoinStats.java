package app.mightymorphing.extension.joey;

import android.content.Context;
import android.content.res.Resources;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Displays a subreddit's subscriber count (and active/online user count if non-zero)
 * directly inside the Join / Joined chip on subreddit pages, in both Modern UI and
 * Classic Joey, and hides dead "0 online" labels in Community Info and subreddit listings.
 * Uses only Joey's already-fetched Subreddit model and in-memory cache — zero extra API calls.
 */
public final class SubredditJoinStats {
    private static final int MAX_CACHE = 128;
    private static final int APPLIED_TAG = 0x4d4f0081;
    private static final String SEP = " \u00b7 ";
    private static final String DEFAULT_INFO_SEP = "  \u2022  ";

    static final class Counts {
        final long subscribers;
        final int active;
        final String suffix;

        Counts(long subscribers, int active) {
            this.subscribers = subscribers;
            this.active = active;
            this.suffix = formatSuffix(subscribers, active);
        }
    }

    private static final class Applied {
        final CharSequence text;
        final Counts counts;

        Applied(CharSequence text, Counts counts) {
            this.text = text;
            this.counts = counts;
        }
    }

    private static final LinkedHashMap<String, Counts> CACHE =
            new LinkedHashMap<String, Counts>(32, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Counts> eldest) {
                    return size() > MAX_CACHE;
                }
            };

    // Tracks active ChipGroup -> normalized subreddit key so record() can update UI even when
    // Transformations.distinctUntilChanged skips re-running HomeActivity$a0$c.run().
    private static final WeakHashMap<ViewGroup, String> GROUP_SUB = new WeakHashMap<>();
    private static volatile boolean sHasGroups;

    // Cached reflection handles (resolved at most once).
    private static boolean sSubredditReady;
    private static Method sSubDisplayName;
    private static Method sSubSubscribers;
    private static Method sSubActive;

    private static boolean sTopCardReady;
    private static Field sTopCardName;

    private static boolean sRepoReady;
    private static Method sRepoGetCached;

    private static boolean sSubInfoReady;
    private static Field sSubInfoSubField;
    private static Field sSubInfoRootField;
    private static Field sSubInfoCtxField;
    private static volatile int sOnlineTextId;
    private static volatile int sVanillaStatsId;
    private static volatile boolean sResIdsReady;
    private static volatile String sInfoSeparator;

    private SubredditJoinStats() {
    }

    /** Returns {@code value} only when strictly positive, otherwise {@code null}. */
    public static Integer nonZeroOrNull(Integer value) {
        return value != null && value > 0 ? value : null;
    }

    /** Called from Lbc/h;.n(Subreddit, List) and Lbc/d;.j(Subreddit). */
    public static void record(Object subreddit) {
        if (subreddit == null) return;
        try {
            ensureSubredditHandles(subreddit.getClass());
            if (sSubDisplayName == null || sSubSubscribers == null || sSubActive == null) return;
            Object nameObj = sSubDisplayName.invoke(subreddit);
            if (!(nameObj instanceof String)) return;
            String key = normalizeSub((String) nameObj);
            if (key == null) return;

            long subs = 0L;
            Object subsObj = sSubSubscribers.invoke(subreddit);
            if (subsObj instanceof Number) subs = Math.max(0L, ((Number) subsObj).longValue());

            int active = 0;
            Object activeObj = sSubActive.invoke(subreddit);
            if (activeObj instanceof Number) active = Math.max(0, ((Number) activeObj).intValue());

            if (subs <= 0 && active <= 0) return;

            Counts counts;
            synchronized (CACHE) {
                Counts prev = CACHE.get(key);
                if (prev != null && prev.subscribers == subs && prev.active == active) {
                    return;
                }
                counts = new Counts(subs, active);
                CACHE.put(key, counts);
            }

            if (!sHasGroups) return;
            ArrayList<ViewGroup> targets = null;
            synchronized (GROUP_SUB) {
                for (Map.Entry<ViewGroup, String> entry : GROUP_SUB.entrySet()) {
                    if (key.equals(entry.getValue())) {
                        ViewGroup g = entry.getKey();
                        if (g != null && g.isAttachedToWindow()) {
                            if (targets == null) targets = new ArrayList<>(2);
                            targets.add(g);
                        }
                    }
                }
            }
            if (targets != null) {
                for (ViewGroup g : targets) {
                    g.post(() -> applyToGroup(g, key));
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** Called at the end of Lo/o/joey/Activities/HomeActivity$a0$c;.run(). */
    public static void onChipsBound(Object chipGroupObj, Object topCardModelObj) {
        if (!(chipGroupObj instanceof ViewGroup) || topCardModelObj == null) return;
        ViewGroup group = (ViewGroup) chipGroupObj;
        try {
            ensureTopCardHandle(topCardModelObj.getClass());
            if (sTopCardName == null) return;
            Object nameObj = sTopCardName.get(topCardModelObj);
            String rawName = nameObj instanceof String ? (String) nameObj : null;
            String key = normalizeSub(rawName);
            if (key == null) {
                synchronized (GROUP_SUB) {
                    GROUP_SUB.remove(group);
                    sHasGroups = !GROUP_SUB.isEmpty();
                }
                return;
            }
            synchronized (GROUP_SUB) {
                GROUP_SUB.put(group, key);
                sHasGroups = true;
            }
            Counts counts;
            synchronized (CACHE) {
                counts = CACHE.get(key);
            }
            if (counts == null && rawName != null) {
                Object cachedSub = lookupJoeyCachedSubreddit(rawName);
                if (cachedSub != null) {
                    record(cachedSub);
                }
            }
            applyToGroup(group, key);
        } catch (Throwable ignored) {
        }
    }

    /**
     * Called at the end of Lqd/h;.s()V (Community Info sidebar stats).
     * Records fresh subreddit metadata and hides dead "0 Online" labels when active == 0.
     */
    public static void onCommunityInfoBound(Object subInfoGuy) {
        if (subInfoGuy == null) return;
        try {
            ensureSubInfoHandles(subInfoGuy.getClass());
            if (sSubInfoSubField == null || sSubInfoRootField == null) return;
            Object sub = sSubInfoSubField.get(subInfoGuy);
            if (sub != null) {
                record(sub);
            }
            int active = readActive(sub);
            if (active > 0) return;

            Object rootObj = sSubInfoRootField.get(subInfoGuy);
            if (!(rootObj instanceof View)) return;
            View root = (View) rootObj;
            Context ctx = sSubInfoCtxField != null && sSubInfoCtxField.get(subInfoGuy) instanceof Context
                    ? (Context) sSubInfoCtxField.get(subInfoGuy)
                    : root.getContext();
            ensureInfoResIds(ctx);

            if (sOnlineTextId != 0) {
                View onlineView = root.findViewById(sOnlineTextId);
                if (onlineView != null && onlineView.getVisibility() != View.GONE) {
                    onlineView.setVisibility(View.GONE);
                }
            }
            if (sVanillaStatsId != 0) {
                View statsView = root.findViewById(sVanillaStatsId);
                if (statsView instanceof TextView && statsView.getVisibility() == View.VISIBLE) {
                    TextView tv = (TextView) statsView;
                    CharSequence current = tv.getText();
                    String cleaned = stripOnlineTail(current, sInfoSeparator);
                    if (cleaned != null && current != null && !cleaned.contentEquals(current)) {
                        tv.setText(cleaned);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** Updates the Join / Joined chip label in the given ChipGroup if counts are cached. */
    public static void applyToGroup(ViewGroup group, String subKey) {
        if (group == null) return;
        String key = subKey;
        if (key == null) {
            if (!sHasGroups) return;
            synchronized (GROUP_SUB) {
                key = GROUP_SUB.get(group);
            }
        }
        if (key == null) return;
        Counts counts;
        synchronized (CACHE) {
            counts = CACHE.get(key);
        }
        if (counts == null || counts.suffix.isEmpty()) return;

        boolean changed = false;
        int count = group.getChildCount();
        for (int i = 0; i < count; i++) {
            View child = group.getChildAt(i);
            if (!(child instanceof TextView)) continue;
            TextView tv = (TextView) child;
            CharSequence current = tv.getText();
            if (current == null || current.length() == 0) continue;
            Object tag = tv.getTag(APPLIED_TAG);
            if (tag instanceof Applied) {
                Applied applied = (Applied) tag;
                if (applied.counts == counts && applied.text == current) {
                    continue;
                }
            }
            String base = baseJoinWord(current);
            if (base == null) continue;
            String formatted = base + counts.suffix;
            if (!formatted.contentEquals(current)) {
                tv.setText(formatted);
                tv.setTag(APPLIED_TAG, new Applied(tv.getText(), counts));
                tv.requestLayout();
                changed = true;
            } else {
                tv.setTag(APPLIED_TAG, new Applied(current, counts));
            }
        }
        if (changed) {
            group.requestLayout();
        }
    }

    private static int readActive(Object subreddit) {
        if (subreddit == null) return 0;
        try {
            ensureSubredditHandles(subreddit.getClass());
            if (sSubActive == null) return 0;
            Object activeObj = sSubActive.invoke(subreddit);
            if (activeObj instanceof Number) return Math.max(0, ((Number) activeObj).intValue());
        } catch (Throwable ignored) {
        }
        return 0;
    }

    private static Object lookupJoeyCachedSubreddit(String subName) {
        try {
            if (!sRepoReady) {
                sRepoReady = true;
                Class<?> repo = Class.forName("bc.e");
                sRepoGetCached = repo.getMethod("h", String.class);
            }
            return sRepoGetCached != null ? sRepoGetCached.invoke(null, subName) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void ensureSubredditHandles(Class<?> cls) {
        if (sSubredditReady) return;
        sSubredditReady = true;
        try {
            sSubDisplayName = cls.getMethod("C");
        } catch (Throwable ignored) {
        }
        try {
            sSubSubscribers = cls.getMethod("I");
        } catch (Throwable ignored) {
        }
        try {
            sSubActive = cls.getMethod("z");
        } catch (Throwable ignored) {
        }
    }

    private static void ensureTopCardHandle(Class<?> cls) {
        if (sTopCardReady) return;
        sTopCardReady = true;
        try {
            Field f = cls.getDeclaredField("c");
            f.setAccessible(true);
            sTopCardName = f;
        } catch (Throwable ignored) {
        }
    }

    private static void ensureSubInfoHandles(Class<?> cls) {
        if (sSubInfoReady) return;
        sSubInfoReady = true;
        try {
            Field d = cls.getDeclaredField("d");
            d.setAccessible(true);
            sSubInfoSubField = d;
        } catch (Throwable ignored) {
        }
        try {
            Field f = cls.getDeclaredField("f");
            f.setAccessible(true);
            sSubInfoRootField = f;
        } catch (Throwable ignored) {
        }
        try {
            Field h = cls.getDeclaredField("h");
            h.setAccessible(true);
            sSubInfoCtxField = h;
        } catch (Throwable ignored) {
        }
    }

    private static void ensureInfoResIds(Context context) {
        if (sResIdsReady || context == null) return;
        sResIdsReady = true;
        try {
            Resources res = context.getResources();
            String pkg = context.getPackageName();
            sOnlineTextId = res.getIdentifier("banner_image_online", "id", pkg);
            // Match Joey's exact resource name typo ("subsribers" / "seperator").
            sVanillaStatsId = res.getIdentifier("vanilla_subsribers_online", "id", pkg);
            int sepId = res.getIdentifier("submission_info_seperator", "string", pkg);
            sInfoSeparator = sepId != 0 ? res.getString(sepId) : DEFAULT_INFO_SEP;
        } catch (Throwable ignored) {
            sInfoSeparator = DEFAULT_INFO_SEP;
        }
    }

    static void resetForTest() {
        synchronized (CACHE) {
            CACHE.clear();
        }
        synchronized (GROUP_SUB) {
            GROUP_SUB.clear();
            sHasGroups = false;
        }
        sSubredditReady = false;
        sSubDisplayName = null;
        sSubSubscribers = null;
        sSubActive = null;
    }

    // -------------------------------------------------------------------------
    // Pure helpers (shared with ModernUi and unit-tested directly)
    // -------------------------------------------------------------------------

    static String stripOnlineTail(CharSequence text, String separator) {
        if (text == null) return null;
        String s = text.toString();
        if (separator != null && !separator.isEmpty()) {
            int idx = s.indexOf(separator);
            if (idx > 0) return s.substring(0, idx).trim();
        }
        int dot = s.indexOf('\u2022');
        if (dot > 0) return s.substring(0, dot).trim();
        return s;
    }

    static String normalizeSub(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return null;
        if (s.startsWith("/")) s = s.substring(1);
        if (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        String lower = s.toLowerCase(Locale.US);
        if (lower.startsWith("m/")) return null;
        if (lower.startsWith("r/")) {
            lower = lower.substring(2);
            if (lower.endsWith("/")) lower = lower.substring(0, lower.length() - 1);
        }
        if (lower.isEmpty()) return null;
        if ("frontpage".equals(lower)
                || "popular".equals(lower)
                || "all".equals(lower)
                || "friends".equals(lower)
                || "mod".equals(lower)) {
            return null;
        }
        return lower;
    }

    static boolean isJoinLabel(String lower) {
        if (lower == null || lower.isEmpty()) return false;
        return lower.equals("join")
                || lower.equals("joined")
                || lower.startsWith("join ")
                || lower.startsWith("join\u00b7")
                || lower.startsWith("join\u00a0")
                || lower.startsWith("joined ")
                || lower.startsWith("joined\u00b7")
                || lower.startsWith("joined\u00a0")
                || lower.startsWith("unjoin");
    }

    static boolean isJoinedLabel(String lower) {
        if (lower == null || lower.isEmpty()) return false;
        return lower.equals("joined")
                || lower.startsWith("joined ")
                || lower.startsWith("joined\u00b7")
                || lower.startsWith("joined\u00a0")
                || lower.startsWith("unjoin");
    }

    static String baseJoinWord(CharSequence text) {
        if (text == null) return null;
        String trimmed = text.toString().trim();
        String lower = trimmed.toLowerCase(Locale.US);
        if (!isJoinLabel(lower)) return null;
        int end = trimmed.length();
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c == ' ' || c == '\u00b7' || c == '\u00a0') {
                end = i;
                break;
            }
        }
        return trimmed.substring(0, end);
    }

    static String formatSuffix(long subscribers, int active) {
        if (subscribers <= 0 && active <= 0) return "";
        StringBuilder sb = new StringBuilder(24);
        if (subscribers > 0) {
            sb.append(SEP).append(formatCompact(subscribers));
        }
        if (active > 0) {
            sb.append(SEP).append(formatCompact(active)).append(" online");
        }
        return sb.toString();
    }

    static String formatJoinText(String baseWord, long subscribers, int active) {
        String suffix = formatSuffix(subscribers, active);
        return suffix.isEmpty() ? baseWord : baseWord + suffix;
    }

    static String formatCompact(long value) {
        if (value < 0) return "0";
        if (value < 1_000L) return Long.toString(value);
        if (value < 100_000L) {
            long tenths = (value + 50L) / 100L;
            if (tenths >= 1_000L) return "100K";
            return formatTenths(tenths, 'K');
        }
        if (value < 1_000_000L) {
            long thousands = (value + 500L) / 1_000L;
            if (thousands >= 1_000L) return "1M";
            return thousands + "K";
        }
        if (value < 100_000_000L) {
            long tenths = (value + 50_000L) / 100_000L;
            if (tenths >= 1_000L) return "100M";
            return formatTenths(tenths, 'M');
        }
        if (value < 1_000_000_000L) {
            long millions = (value + 500_000L) / 1_000_000L;
            if (millions >= 1_000L) return "1B";
            return millions + "M";
        }
        long tenths = (value + 50_000_000L) / 100_000_000L;
        return formatTenths(tenths, 'B');
    }

    private static String formatTenths(long tenths, char suffix) {
        long whole = tenths / 10L;
        long frac = tenths % 10L;
        if (frac == 0L) return whole + String.valueOf(suffix);
        return whole + "." + frac + suffix;
    }
}
