package app.mightymorphing.extension.joey;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.SpannableStringBuilder;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Display-only masking that visually replaces the logged-in user's Reddit username with
 * {@code "anonymous"} throughout Joey while keeping authentication, OAuth tokens, API requests,
 * SharedPreferences keys, click spans, and backup account matching untouched.
 *
 * <p>Hot scroll paths ({@link #maskAuthorSpan(SpannableStringBuilder)}) perform only volatile
 * reads with zero reflection or disk I/O after initialization.
 */
public final class AnonymousUsername {
    public static final String REPLACEMENT = "anonymous";
    static final String PREFS_MORPHE = "mighty_morphing";
    static final String KEY_HIDE_USERNAME = "hide_username_anonymous";
    private static final String PREFS_AUTH = "Authentication";
    private static final String KEY_LOGGED_IN = "logged_in_status";
    private static final String KEY_USERNAME = "username";
    private static final String MARK_TAG = "morphe_user_mark";

    private static volatile Context sAppContext;
    private static volatile Boolean sEnabled;
    private static volatile String sLoggedInUser;
    private static volatile boolean sAuthLoaded;
    private static volatile boolean sAuthWatched;
    private static volatile boolean sMorpheWatched;
    private static volatile boolean sCurrentAppChecked;
    private static volatile Method sCurrentAppMethod;

    private static volatile WeakReference<TextView> sDrawerNameView;
    private static volatile String sLastDrawerRawName;

    // Strong static references required: Android stores SharedPreferences listeners in a WeakHashMap.
    private static final SharedPreferences.OnSharedPreferenceChangeListener AUTH_WATCH =
            (sp, key) -> {
                if (key == null || KEY_USERNAME.equals(key) || KEY_LOGGED_IN.equals(key)) {
                    reloadAuthUsername(sp);
                }
            };

    private static final SharedPreferences.OnSharedPreferenceChangeListener MORPHE_WATCH =
            (sp, key) -> {
                if (key == null || KEY_HIDE_USERNAME.equals(key)) {
                    sEnabled = sp.getBoolean(KEY_HIDE_USERNAME, true);
                }
            };

    private AnonymousUsername() {
    }

    // ---- Settings & preference watchers ----

    public static boolean isEnabled(Context context) {
        Boolean cached = sEnabled;
        if (cached != null) return cached;
        Context ctx = resolveContext(context);
        if (ctx == null) return true;
        try {
            boolean value = watchedMorphePrefs(ctx).getBoolean(KEY_HIDE_USERNAME, true);
            sEnabled = value;
            return value;
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static boolean isEnabled() {
        return isEnabled(null);
    }

    public static void setEnabled(Context context, boolean enabled) {
        sEnabled = enabled;
        Context ctx = resolveContext(context);
        if (ctx != null) {
            try {
                watchedMorphePrefs(ctx).edit().putBoolean(KEY_HIDE_USERNAME, enabled).apply();
            } catch (Throwable ignored) {
            }
        }
        refreshDrawerHeader(ctx);
    }

    private static void refreshDrawerHeader(Context ctx) {
        try {
            WeakReference<TextView> ref = sDrawerNameView;
            TextView tv = ref == null ? null : ref.get();
            String raw = sLastDrawerRawName;
            if (tv == null || raw == null || !tv.isAttachedToWindow()) return;
            String masked = maskOwnUsername(ctx != null ? ctx : tv.getContext(), raw);
            tv.post(() -> {
                try {
                    tv.setText(masked);
                    if (tv.getParent() instanceof ViewGroup) {
                        ViewGroup row = (ViewGroup) tv.getParent();
                        View mark = row.findViewWithTag(MARK_TAG);
                        if (mark instanceof TextView && masked != null) {
                            String trimmed = masked.trim();
                            if (!trimmed.isEmpty()) {
                                ((TextView) mark).setText(
                                        trimmed.substring(0, 1).toUpperCase(Locale.ROOT));
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private static String currentUsername(Context context) {
        if (sAuthLoaded && sAuthWatched) return sLoggedInUser;
        Context ctx = resolveContext(context);
        if (ctx == null) return sLoggedInUser;
        try {
            SharedPreferences auth = watchedAuthPrefs(ctx);
            if (!sAuthLoaded) {
                reloadAuthUsername(auth);
            }
        } catch (Throwable ignored) {
        }
        return sLoggedInUser;
    }

    private static void reloadAuthUsername(SharedPreferences auth) {
        if (auth == null) return;
        boolean loggedIn = auth.getBoolean(KEY_LOGGED_IN, false);
        String name = auth.getString(KEY_USERNAME, "");
        if (name != null) name = name.trim();
        if (!loggedIn || name == null || name.isEmpty() || name.equalsIgnoreCase("Guest")) {
            sLoggedInUser = null;
        } else {
            sLoggedInUser = name;
        }
        sAuthLoaded = true;
    }

    private static SharedPreferences watchedAuthPrefs(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS_AUTH, Context.MODE_PRIVATE);
        if (!sAuthWatched) {
            synchronized (AnonymousUsername.class) {
                if (!sAuthWatched) {
                    sAuthWatched = true;
                    sp.registerOnSharedPreferenceChangeListener(AUTH_WATCH);
                    reloadAuthUsername(sp);
                }
            }
        }
        return sp;
    }

    private static SharedPreferences watchedMorphePrefs(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS_MORPHE, Context.MODE_PRIVATE);
        if (!sMorpheWatched) {
            synchronized (AnonymousUsername.class) {
                if (!sMorpheWatched) {
                    sMorpheWatched = true;
                    sp.registerOnSharedPreferenceChangeListener(MORPHE_WATCH);
                }
            }
        }
        return sp;
    }

    private static Context resolveContext(Context candidate) {
        if (candidate != null) {
            Context app = candidate.getApplicationContext();
            Context resolved = app != null ? app : candidate;
            if (sAppContext == null) sAppContext = resolved;
            return resolved;
        }
        Context cached = sAppContext;
        if (cached != null) return cached;
        try {
            Context app = ProblemReport.app();
            if (app != null) {
                sAppContext = app;
                return app;
            }
        } catch (Throwable ignored) {
        }
        try {
            Context app = ModernUi.getContext();
            if (app != null) {
                Context resolved = app.getApplicationContext();
                sAppContext = resolved != null ? resolved : app;
                return sAppContext;
            }
        } catch (Throwable ignored) {
        }
        if (!sCurrentAppChecked) {
            sCurrentAppChecked = true;
            try {
                Class<?> at = Class.forName("android.app.ActivityThread");
                sCurrentAppMethod = at.getMethod("currentApplication");
            } catch (Throwable ignored) {
            }
        }
        Method m = sCurrentAppMethod;
        if (m != null) {
            try {
                Object app = m.invoke(null);
                if (app instanceof Context) {
                    sAppContext = (Context) app;
                    return sAppContext;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    // ---- Pure testable helpers (no Android SharedPreferences required) ----

    /**
     * Masks {@code text} with {@link #REPLACEMENT} when it equals {@code loggedInUser}
     * (case-insensitive), optionally preserving {@code /u/}, {@code u/}, {@code /user/},
     * {@code user/}, or {@code u_} prefixes and surrounding whitespace.
     */
    static String maskStringForUser(String text, String loggedInUser, boolean enabled) {
        if (!enabled || text == null || text.isEmpty() || loggedInUser == null) return text;
        String target = loggedInUser.trim();
        if (target.isEmpty() || target.equalsIgnoreCase("Guest")) return text;

        int start = 0;
        int end = text.length();
        while (start < end && Character.isWhitespace(text.charAt(start))) start++;
        while (end > start && Character.isWhitespace(text.charAt(end - 1))) end--;
        if (start >= end) return text;

        String core = text.substring(start, end);
        String prefix = "";
        String candidate = core;

        String[] prefixes = {"/user/", "user/", "/u/", "u/", "u_"};
        for (String p : prefixes) {
            if (core.length() > p.length() && regionMatchesIgnoreCase(core, 0, p)) {
                prefix = core.substring(0, p.length());
                candidate = core.substring(p.length());
                break;
            }
        }

        if (candidate.equalsIgnoreCase(target)) {
            if (start == 0 && end == text.length()) {
                return prefix + REPLACEMENT;
            }
            return text.substring(0, start) + prefix + REPLACEMENT + text.substring(end);
        }
        return text;
    }

    static int matchLeadingPrefixLength(CharSequence text) {
        if (text == null) return 0;
        if (text.length() >= 3 && regionMatchesIgnoreCase(text, 0, "/u/")) return 3;
        if (text.length() >= 2 && regionMatchesIgnoreCase(text, 0, "u/")) return 2;
        return 0;
    }

    /**
     * Returns the end index (exclusive) of the leading author username if {@code text} begins
     * with optional {@code u/} or {@code /u/} followed by {@code loggedInUser} (case-insensitive)
     * on a non-username boundary; otherwise returns {@code -1}.
     */
    static int matchLeadingAuthorLength(CharSequence text, String loggedInUser) {
        if (text == null || loggedInUser == null) return -1;
        String target = loggedInUser.trim();
        if (target.isEmpty() || target.equalsIgnoreCase("Guest")) return -1;
        int prefixLen = matchLeadingPrefixLength(text);
        int userLen = target.length();
        int matchEnd = prefixLen + userLen;
        if (text.length() < matchEnd) return -1;
        if (!regionMatchesIgnoreCase(text, prefixLen, target)) return -1;
        if (matchEnd < text.length() && isUsernameChar(text.charAt(matchEnd))) return -1;
        return matchEnd;
    }

    private static boolean regionMatchesIgnoreCase(CharSequence haystack, int offset, String needle) {
        int len = needle.length();
        if (offset < 0 || haystack.length() - offset < len) return false;
        for (int i = 0; i < len; i++) {
            char a = haystack.charAt(offset + i);
            char b = needle.charAt(i);
            if (a != b && Character.toLowerCase(a) != Character.toLowerCase(b)) return false;
        }
        return true;
    }

    private static boolean isUsernameChar(char c) {
        return (c >= 'a' && c <= 'z')
                || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9')
                || c == '_'
                || c == '-';
    }

    // ---- Public bytecode hook entrypoints ----

    public static String maskOwnUsername(String text) {
        try {
            return maskStringForUser(text, currentUsername(null), isEnabled());
        } catch (Throwable ignored) {
            return text;
        }
    }

    public static String maskOwnUsername(Context context, String text) {
        try {
            return maskStringForUser(text, currentUsername(context), isEnabled(context));
        } catch (Throwable ignored) {
            return text;
        }
    }

    /** Hooked on {@code va.c.B} right before {@code currentusername.setText(...)}. */
    public static String maskDrawerUsername(TextView view, String rawName) {
        try {
            if (view != null) {
                sDrawerNameView = new WeakReference<>(view);
                sLastDrawerRawName = rawName;
                return maskOwnUsername(view.getContext(), rawName);
            }
            return maskOwnUsername(rawName);
        } catch (Throwable ignored) {
            return rawName;
        }
    }

    private static final class SpanRecord {
        final Object span;
        final int start;
        final int end;
        final int flags;

        SpanRecord(Object span, int start, int end, int flags) {
            this.span = span;
            this.start = start;
            this.end = end;
            this.flags = flags;
        }
    }

    /**
     * Hooked at the end of {@code zd.n.t} and {@code zd.n.u}. Replaces only the leading own
     * username substring with {@link #REPLACEMENT} while preserving click spans (e.g. {@code v9.z}
     * still pointing at the real username), bold {@code StyleSpan}, badges, and flairs.
     */
    public static void maskAuthorSpan(SpannableStringBuilder sb) {
        try {
            if (sb == null || sb.length() == 0 || !isEnabled()) return;
            String me = currentUsername(null);
            if (me == null) return;
            int matchEnd = matchLeadingAuthorLength(sb, me);
            if (matchEnd <= 0) return;
            int prefixLen = matchLeadingPrefixLength(sb);

            Object[] spans = sb.getSpans(0, matchEnd, Object.class);
            List<SpanRecord> saved = null;
            if (spans != null && spans.length > 0) {
                saved = new ArrayList<>(spans.length);
                for (Object s : spans) {
                    int st = sb.getSpanStart(s);
                    int en = sb.getSpanEnd(s);
                    if ((st == 0 && en == matchEnd) || (st == prefixLen && en == matchEnd)) {
                        saved.add(new SpanRecord(s, st, en, sb.getSpanFlags(s)));
                    }
                }
            }

            sb.replace(prefixLen, matchEnd, REPLACEMENT);
            int newEnd = prefixLen + REPLACEMENT.length();

            if (saved != null) {
                for (SpanRecord r : saved) {
                    sb.setSpan(r.span, r.start == 0 ? 0 : prefixLen, newEnd, r.flags);
                }
            }
        } catch (Throwable ignored) {
        }
    }
}
