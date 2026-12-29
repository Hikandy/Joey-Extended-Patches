package app.mightymorphing.extension.joey;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.PowerManager;
import android.os.SystemClock;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Bundled fixes for Joey:
 * <ol>
 *   <li>Escaped URLs &amp; broken Markdown/HTML links (while preserving code blocks and inline code).</li>
 *   <li>Share &amp; clipboard link tracking-parameter sanitizer (toggleable, default ON).</li>
 *   <li>Working replacement for Reddit's retired {@code r/random} and {@code r/randnsfw} endpoints
 *       via cached 30-minute OAuth pools.</li>
 * </ol>
 */
public final class LinkAndRandomFixes {
    private static final String PREFS = "mighty_morphing";
    private static final String KEY_SANITIZE_SHARE_LINKS = "sanitize_share_links";

    static final long POOL_TTL_MS = 30L * 60L * 1000L;
    private static final int POOL_LIMIT = 100;
    private static final String[] EMPTY_ARGS = new String[0];
    private static final String[] NSFW_SEEDS = new String[]{
            "nsfw", "gonewild", "a", "e", "i", "o", "u", "pic", "gif", "real"
    };

    private static final Set<String> TRACKING_PARAMS = new HashSet<>(Arrays.asList(
            "si",
            "fbclid",
            "gclid",
            "gclsrc",
            "dclid",
            "msclkid",
            "twclid",
            "yclid",
            "igshid",
            "igsh",
            "share_id",
            "share_from",
            "share_medium",
            "share_token",
            "share_name",
            "ref_source",
            "ref",
            "ref_url",
            "rdt",
            "rdt_cid",
            "feature",
            "spm",
            "mkt_tok",
            "mc_eid",
            "mc_cid",
            "oly_enc_id",
            "oly_anon_id",
            "vero_id",
            "vero_conv",
            "_hsenc",
            "_hsmi",
            "rb_clickid",
            "wickedid",
            "epik",
            "scid",
            "s_kwcid",
            "guccounter",
            "guce_referrer",
            "guce_referrer_sig",
            "nr_email_referer",
            "smid",
            "smtyp",
            "tt_from",
            "tt_medium",
            "icid",
            "cmpid",
            "ncid",
            "ocid",
            "context_type",
            "correlation_id",
            "web_redirect"
    ));

    private static final Set<String> PRESERVED_PARAMS = new HashSet<>(Arrays.asList(
            "v", "t", "start", "context", "sort", "q", "list", "index", "comment", "parent", "depth"
    ));

    private static final Set<String> RESERVED_SUBS = new HashSet<>(Arrays.asList(
            "random", "randnsfw", "myrandom", "all", "popular", "friends", "home", "mod", "frontpage"
    ));

    private static volatile Boolean sSanitizeShareLinks;

    private static final Object POOL_LOCK = new Object();
    private static final Random RNG = new Random();
    private static final PoolState SFW_POOL = new PoolState();
    private static final PoolState NSFW_POOL = new PoolState();
    private static int sNsfwSeedCursor;

    private static volatile RandomHandles sHandles;

    private static final class PoolState {
        List<String> all = Collections.emptyList();
        List<String> remaining = new ArrayList<>();
        String lastPicked;
        long fetchedAtElapsedMs = -1L;
    }

    private static final class RandomHandles {
        final ClassLoader loader;
        final Field fAsyncH;
        final Field fAsyncOwner;
        final Field fAsyncClient;
        final Field fOwnerSub;
        final Field fOwnerPaginator;

        final Method mNewBuilder;
        final Method mPath;
        final Method mQuery;
        final Method mBuild;
        final Method mExecute;
        final Method mJson;
        final Method mNodeGet;
        final Method mNodeIterator;
        final Method mNodeAsText;
        final Method mNodeAsBoolean;
        final Method mNodeIsNull;

        final Method mBusGet;
        final Method mBusPost;
        final Constructor<?> cSubChangedEvent;

        RandomHandles(ClassLoader cl, Class<?> taskClass) throws Exception {
            this.loader = cl;
            this.fAsyncH = taskClass.getDeclaredField("h");
            this.fAsyncH.setAccessible(true);
            this.fAsyncOwner = taskClass.getDeclaredField("i");
            this.fAsyncOwner.setAccessible(true);

            Class<?> superClass = Class.forName("zd.v0", true, cl);
            this.fAsyncClient = superClass.getDeclaredField("d");
            this.fAsyncClient.setAccessible(true);

            Class<?> ownerClass = Class.forName("cc.b", true, cl);
            this.fOwnerSub = ownerClass.getDeclaredField("r");
            this.fOwnerSub.setAccessible(true);
            this.fOwnerPaginator = ownerClass.getDeclaredField("v");
            this.fOwnerPaginator.setAccessible(true);

            Class<?> clientClass = Class.forName("r7.e", true, cl);
            Class<?> reqClass = Class.forName("net.dean.jraw.http.f", true, cl);
            Class<?> builderClass = Class.forName("net.dean.jraw.http.f$b", true, cl);
            Class<?> respClass = Class.forName("net.dean.jraw.http.m", true, cl);
            Class<?> jsonClass = Class.forName("com.fasterxml.jackson.databind.JsonNode", true, cl);

            this.mNewBuilder = clientClass.getMethod("b");
            this.mExecute = clientClass.getMethod("a", reqClass);
            this.mPath = builderClass.getMethod("w", String.class, String[].class);
            this.mQuery = builderClass.getMethod("B", Map.class);
            this.mBuild = builderClass.getMethod("i");
            this.mJson = respClass.getMethod("e");

            this.mNodeGet = jsonClass.getMethod("get", String.class);
            this.mNodeIterator = jsonClass.getMethod("iterator");
            this.mNodeAsText = jsonClass.getMethod("asText");
            this.mNodeAsBoolean = jsonClass.getMethod("asBoolean");
            this.mNodeIsNull = jsonClass.getMethod("isNull");

            Method busGet = null;
            Method busPost = null;
            Constructor<?> eventCtor = null;
            try {
                Class<?> busClass = Class.forName("xf.c", true, cl);
                busGet = busClass.getMethod("c");
                busPost = busClass.getMethod("o", Object.class);
                Class<?> eventClass = Class.forName("ea.b1", true, cl);
                eventCtor = eventClass.getConstructor(ownerClass, String.class);
            } catch (Throwable ignored) {
            }
            this.mBusGet = busGet;
            this.mBusPost = busPost;
            this.cSubChangedEvent = eventCtor;
        }
    }

    private LinkAndRandomFixes() {
    }

    // -------------------------------------------------------------------------
    // Settings
    // -------------------------------------------------------------------------

    /** Whether tracking query params are stripped from shared and copied links. Default ON. */
    public static boolean sanitizeShareLinks(Context context) {
        Boolean cached = sSanitizeShareLinks;
        if (cached != null) return cached;
        if (context == null) return true;
        try {
            Context app = context.getApplicationContext();
            if (app == null) app = context;
            boolean value = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getBoolean(KEY_SANITIZE_SHARE_LINKS, true);
            sSanitizeShareLinks = value;
            return value;
        } catch (Throwable ignored) {
            return true;
        }
    }

    /** Saves the share/copy link sanitizer toggle. */
    public static void saveSanitizeShareLinks(Context context, boolean enabled) {
        sSanitizeShareLinks = enabled;
        if (context == null) return;
        try {
            Context app = context.getApplicationContext();
            if (app == null) app = context;
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(KEY_SANITIZE_SHARE_LINKS, enabled)
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    /** Hot-path check for hooks that do not receive a Context parameter. */
    public static boolean sanitizeShareLinks() {
        Boolean cached = sSanitizeShareLinks;
        if (cached != null) return cached;
        try {
            Context ctx = getAppContext();
            return sanitizeShareLinks(ctx);
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static Context getAppContext() {
        try {
            return ModernUi.getContext();
        } catch (Throwable ignored) {
            return null;
        }
    }

    // -------------------------------------------------------------------------
    // Hook entrypoints: Share & Clipboard sanitizing
    // -------------------------------------------------------------------------

    /** Hooked in Lzd/c;.l(String, String, Context) right after Lff/a;.a decodes HTML entities. */
    public static String sanitizeShareText(Context context, String text) {
        if (text == null || text.isEmpty()) return text;
        try {
            if (!sanitizeShareLinks(context)) return text;
            return cleanUrlsInText(text);
        } catch (Throwable ignored) {
            return text;
        }
    }

    /** Hooked at entry of Lzd/k;.a(CharSequence, CharSequence) (ClipUtil.newPlainText). */
    public static CharSequence sanitizeClipText(CharSequence text) {
        if (text == null || text.length() == 0) return text;
        try {
            if (!sanitizeShareLinks()) return text;
            String raw = text.toString();
            String cleaned = cleanUrlsInText(raw);
            return cleaned.equals(raw) ? text : cleaned;
        } catch (Throwable ignored) {
            return text;
        }
    }

    // -------------------------------------------------------------------------
    // Hook entrypoint: HTML / Markdown sanitizer
    // -------------------------------------------------------------------------

    /** Hooked in HtmlDispaly.k(String, boolean) right after StringEscapeUtils.unescapeHtml4. */
    public static String sanitizeHtml(String html) {
        if (html == null || html.isEmpty()) return html;
        try {
            return sanitizeHtmlInternal(html);
        } catch (Throwable ignored) {
            return html;
        }
    }

    // -------------------------------------------------------------------------
    // Pure-Java URL tracking-parameter cleaner
    // -------------------------------------------------------------------------

    /** Strips tracking query params from a single HTTP(S) URL. Non-HTTP strings are returned unchanged. */
    public static String cleanUrl(String url) {
        if (url == null || url.isEmpty()) return url;
        int qIdx = url.indexOf('?');
        if (qIdx < 0) return url;
        int schemeEnd = url.indexOf("://");
        if (schemeEnd <= 0 || schemeEnd > qIdx) return url;
        String scheme = url.substring(0, schemeEnd).toLowerCase(Locale.US);
        if (!"http".equals(scheme) && !"https".equals(scheme)) return url;

        int hashIdx = url.indexOf('#', qIdx);
        String beforeQuery = url.substring(0, qIdx);
        String query = hashIdx >= 0 ? url.substring(qIdx + 1, hashIdx) : url.substring(qIdx + 1);
        String fragment = hashIdx >= 0 ? url.substring(hashIdx) : "";
        if (query.isEmpty()) return beforeQuery + fragment;

        String[] pairs = query.split("&", -1);
        StringBuilder kept = null;
        boolean changed = false;
        for (String pair : pairs) {
            if (pair.isEmpty()) {
                changed = true;
                continue;
            }
            int eq = pair.indexOf('=');
            String rawKey = eq >= 0 ? pair.substring(0, eq) : pair;
            String key = rawKey.toLowerCase(Locale.US);
            if (isTrackingParam(key)) {
                changed = true;
                continue;
            }
            if (kept == null) {
                kept = new StringBuilder(query.length());
            } else {
                kept.append('&');
            }
            kept.append(pair);
        }
        if (!changed) return url;
        if (kept == null || kept.length() == 0) {
            return beforeQuery + fragment;
        }
        return beforeQuery + '?' + kept + fragment;
    }

    private static boolean isTrackingParam(String lowerKey) {
        if (lowerKey.isEmpty() || PRESERVED_PARAMS.contains(lowerKey)) return false;
        if (lowerKey.startsWith("utm_")) return true;
        return TRACKING_PARAMS.contains(lowerKey);
    }

    /** Cleans tracking query params on every HTTP(S) URL inside arbitrary text, leaving prose intact. */
    public static String cleanUrlsInText(String text) {
        if (text == null || text.isEmpty()) return text;
        if (text.indexOf('?') < 0) return text;
        if (text.indexOf("http://") < 0 && text.indexOf("https://") < 0
                && text.indexOf("HTTP://") < 0 && text.indexOf("HTTPS://") < 0) {
            return text;
        }
        int n = text.length();
        StringBuilder out = null;
        int copied = 0;
        int i = 0;
        while (i < n) {
            int start = findNextHttpUrl(text, i);
            if (start < 0) break;
            int end = scanUrlEnd(text, start);
            int trimmedEnd = trimTrailingPunctuation(text, start, end);
            String rawUrl = text.substring(start, trimmedEnd);
            String cleaned = cleanUrl(rawUrl);
            if (!cleaned.equals(rawUrl)) {
                if (out == null) out = new StringBuilder(n);
                out.append(text, copied, start);
                out.append(cleaned);
                copied = trimmedEnd;
            }
            i = Math.max(end, start + 1);
        }
        if (out == null) return text;
        out.append(text, copied, n);
        return out.toString();
    }

    private static int findNextHttpUrl(String s, int from) {
        int n = s.length();
        int i = from;
        while (i < n - 7) {
            char c = s.charAt(i);
            if (c == 'h' || c == 'H') {
                if (s.regionMatches(true, i, "https://", 0, 8)
                        || s.regionMatches(true, i, "http://", 0, 7)) {
                    // Ensure we didn't match inside another word like "nothttp://"
                    if (i == 0 || !isWordChar(s.charAt(i - 1))) {
                        return i;
                    }
                }
            }
            i++;
        }
        return -1;
    }

    private static int scanUrlEnd(String s, int start) {
        int n = s.length();
        int i = start;
        while (i < n) {
            char c = s.charAt(i);
            if (c <= ' ' || c == '"' || c == '\'' || c == '<' || c == '>' || c == '`') {
                break;
            }
            i++;
        }
        return i;
    }

    private static int trimTrailingPunctuation(String s, int start, int end) {
        int e = end;
        while (e > start) {
            char c = s.charAt(e - 1);
            if (c == '.' || c == ',' || c == ';' || c == ':' || c == '!' || c == '?' || c == ']') {
                e--;
            } else if (c == ')') {
                // Keep balanced ')' (e.g. Wikipedia URLs), strip stray closing paren from prose.
                if (countChar(s, start, e, ')') > countChar(s, start, e, '(')) {
                    e--;
                } else {
                    break;
                }
            } else {
                break;
            }
        }
        return e;
    }

    private static int countChar(String s, int start, int end, char target) {
        int count = 0;
        for (int i = start; i < end; i++) {
            if (s.charAt(i) == target) count++;
        }
        return count;
    }

    private static boolean isWordChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
    }

    // -------------------------------------------------------------------------
    // Pure-Java escaped URL & broken Markdown / HTML sanitizer
    // -------------------------------------------------------------------------

    /**
     * Pure-Java sanitizer for raw Markdown text:
     * strips bogus backslash escapes ({@code \_}, {@code \-}, {@code \.}, {@code \[}, {@code \] })
     * inside {@code http(s)://...} URLs and Markdown link targets, and repairs malformed
     * {@code r/sub} / {@code u/user} Markdown links while preserving fenced code blocks and inline code.
     */
    public static String sanitizeMarkdown(String input) {
        if (input == null || input.isEmpty()) return input;
        if (!needsSanitize(input)) return input;
        int n = input.length();
        StringBuilder out = new StringBuilder(n);
        int i = 0;
        boolean atLineStart = true;

        while (i < n) {
            // 1. Preserve fenced code blocks (``` or ~~~) at start of line (up to 3 leading spaces).
            if (atLineStart) {
                int fenceStart = i;
                int spaces = 0;
                while (fenceStart + spaces < n && spaces < 3 && input.charAt(fenceStart + spaces) == ' ') {
                    spaces++;
                }
                int pos = fenceStart + spaces;
                if (pos + 2 < n) {
                    char fc = input.charAt(pos);
                    if (fc == '`' || fc == '~') {
                        int run = 0;
                        while (pos + run < n && input.charAt(pos + run) == fc) run++;
                        if (run >= 3) {
                            int end = findClosingFence(input, pos + run, fc, run);
                            out.append(input, i, end);
                            i = end;
                            atLineStart = (i > 0 && input.charAt(i - 1) == '\n');
                            continue;
                        }
                    }
                }
            }

            char c = input.charAt(i);

            // 2. Preserve inline code spans (`...`, ``...``, etc.).
            if (c == '`') {
                int run = 0;
                while (i + run < n && input.charAt(i + run) == '`') run++;
                int close = findClosingBackticks(input, i + run, run);
                if (close >= 0) {
                    out.append(input, i, close + run);
                    i = close + run;
                    atLineStart = false;
                    continue;
                }
                out.append(input, i, i + run);
                i += run;
                atLineStart = false;
                continue;
            }

            // 3. Repair escaped or malformed Markdown links: \[r/sub\](/r/sub), [label](target), etc.
            if (c == '\\' && i + 1 < n && input.charAt(i + 1) == '[') {
                int consumed = tryRepairMarkdownLink(input, i, true, out);
                if (consumed > 0) {
                    i += consumed;
                    atLineStart = false;
                    continue;
                }
            } else if (c == '[') {
                int consumed = tryRepairMarkdownLink(input, i, false, out);
                if (consumed > 0) {
                    i += consumed;
                    atLineStart = false;
                    continue;
                }
            }

            // 4. Strip bogus backslash escapes inside bare http(s)://... URLs.
            if ((c == 'h' || c == 'H')
                    && (i == 0 || !isWordChar(input.charAt(i - 1)))
                    && (input.regionMatches(true, i, "https://", 0, 8)
                    || input.regionMatches(true, i, "http://", 0, 7))) {
                int end = scanUrlEnd(input, i);
                String rawUrl = input.substring(i, end);
                out.append(unescapeUrl(rawUrl));
                i = end;
                atLineStart = false;
                continue;
            }

            // 5. Repair escaped r\/sub, u\/user, and escaped _ / - / . inside /r/sub, r/sub, /u/user, u/user.
            if (c == 'r' || c == 'R' || c == 'u' || c == 'U' || c == '/') {
                int consumed = tryRepairRedditMention(input, i, out);
                if (consumed > 0) {
                    i += consumed;
                    atLineStart = false;
                    continue;
                }
            }

            out.append(c);
            atLineStart = (c == '\n');
            i++;
        }
        return out.toString();
    }

    private static String sanitizeHtmlInternal(String html) {
        if (!needsSanitize(html)) return html;
        int n = html.length();
        StringBuilder out = new StringBuilder(n);
        int codeDepth = 0;
        int i = 0;
        while (i < n) {
            int lt = html.indexOf('<', i);
            if (lt < 0) {
                String tail = html.substring(i);
                out.append(codeDepth > 0 ? tail : sanitizeMarkdown(tail));
                break;
            }
            if (lt > i) {
                String text = html.substring(i, lt);
                out.append(codeDepth > 0 ? text : sanitizeMarkdown(text));
            }
            int gt = findTagEnd(html, lt);
            if (gt < 0) {
                String rest = html.substring(lt);
                out.append(codeDepth > 0 ? rest : sanitizeMarkdown(rest));
                break;
            }
            String tag = html.substring(lt, gt + 1);
            int delta = codeTagDelta(tag);
            if (delta != 0) {
                codeDepth = Math.max(0, codeDepth + delta);
                out.append(tag);
            } else if (codeDepth == 0 && isAnchorOpenTag(tag)) {
                out.append(sanitizeAnchorHref(tag));
            } else {
                out.append(tag);
            }
            i = gt + 1;
        }
        return out.toString();
    }

    private static boolean needsSanitize(String s) {
        return s.indexOf('\\') >= 0
                || s.indexOf("href=") >= 0
                || s.indexOf("HREF=") >= 0
                || s.indexOf("](") >= 0
                || s.indexOf("]\\(") >= 0
                || s.indexOf("] (") >= 0;
    }

    private static int findTagEnd(String s, int lt) {
        int n = s.length();
        char quote = 0;
        for (int i = lt + 1; i < n; i++) {
            char c = s.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0;
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '>') {
                return i;
            }
        }
        return -1;
    }

    private static int codeTagDelta(String tag) {
        int n = tag.length();
        if (n < 6) return 0;
        boolean closing = tag.charAt(1) == '/';
        int start = closing ? 2 : 1;
        if (start + 3 <= n && tag.regionMatches(true, start, "pre", 0, 3)) {
            char next = start + 3 < n ? tag.charAt(start + 3) : '>';
            if (isTagBoundary(next)) {
                if (!closing && isSelfClosing(tag)) return 0;
                return closing ? -1 : 1;
            }
        }
        if (start + 4 <= n && tag.regionMatches(true, start, "code", 0, 4)) {
            char next = start + 4 < n ? tag.charAt(start + 4) : '>';
            if (isTagBoundary(next)) {
                if (!closing && isSelfClosing(tag)) return 0;
                return closing ? -1 : 1;
            }
        }
        return 0;
    }

    private static boolean isTagBoundary(char c) {
        return c == '>' || c == '/' || c <= ' ';
    }

    private static boolean isSelfClosing(String tag) {
        int i = tag.length() - 2;
        while (i > 0 && tag.charAt(i) <= ' ') i--;
        return i > 0 && tag.charAt(i) == '/';
    }

    private static boolean isAnchorOpenTag(String tag) {
        return tag.length() >= 4
                && (tag.charAt(1) == 'a' || tag.charAt(1) == 'A')
                && tag.charAt(2) <= ' ';
    }

    private static String sanitizeAnchorHref(String tag) {
        int n = tag.length();
        int idx = 2;
        while (idx < n - 5) {
            if (tag.regionMatches(true, idx, "href", 0, 4) && tag.charAt(idx - 1) <= ' ') {
                int p = idx + 4;
                while (p < n && tag.charAt(p) <= ' ') p++;
                if (p < n && tag.charAt(p) == '=') {
                    p++;
                    while (p < n && tag.charAt(p) <= ' ') p++;
                    if (p >= n) return tag;
                    char quote = tag.charAt(p);
                    int valStart;
                    int valEnd;
                    if (quote == '"' || quote == '\'') {
                        valStart = p + 1;
                        valEnd = tag.indexOf(quote, valStart);
                        if (valEnd < 0) return tag;
                    } else {
                        valStart = p;
                        valEnd = valStart;
                        while (valEnd < n && tag.charAt(valEnd) > ' ' && tag.charAt(valEnd) != '>') {
                            valEnd++;
                        }
                    }
                    String rawHref = tag.substring(valStart, valEnd);
                    String fixed = repairLinkTarget(rawHref);
                    if (fixed.equals(rawHref)) return tag;
                    return tag.substring(0, valStart) + fixed + tag.substring(valEnd);
                }
            }
            idx++;
        }
        return tag;
    }

    private static int findClosingFence(String s, int afterOpenFence, char fenceChar, int minLen) {
        int n = s.length();
        int nl = s.indexOf('\n', afterOpenFence);
        if (nl < 0) return n;
        int pos = nl + 1;
        while (pos < n) {
            int p = pos;
            int spaces = 0;
            while (p + spaces < n && spaces < 3 && s.charAt(p + spaces) == ' ') spaces++;
            p += spaces;
            int run = 0;
            while (p + run < n && s.charAt(p + run) == fenceChar) run++;
            if (run >= minLen) {
                int tail = p + run;
                while (tail < n && (s.charAt(tail) == ' ' || s.charAt(tail) == '\t' || s.charAt(tail) == '\r')) {
                    tail++;
                }
                if (tail >= n || s.charAt(tail) == '\n') {
                    return tail < n ? tail + 1 : n;
                }
            }
            int nextNl = s.indexOf('\n', pos);
            if (nextNl < 0) return n;
            pos = nextNl + 1;
        }
        return n;
    }

    private static int findClosingBackticks(String s, int start, int count) {
        int n = s.length();
        int i = start;
        while (i < n) {
            if (s.charAt(i) == '`') {
                int run = 0;
                while (i + run < n && s.charAt(i + run) == '`') run++;
                if (run == count) return i;
                i += run;
            } else {
                i++;
            }
        }
        return -1;
    }

    private static int tryRepairMarkdownLink(String s, int start, boolean escapedOpen, StringBuilder out) {
        int n = s.length();
        int labelStart = escapedOpen ? start + 2 : start + 1;
        int i = labelStart;
        boolean escapedClose = false;
        int closeBracket = -1;
        while (i < n) {
            char c = s.charAt(i);
            if (c == '\n') return 0;
            if (c == '\\' && i + 1 < n && s.charAt(i + 1) == ']') {
                closeBracket = i;
                escapedClose = true;
                break;
            }
            if (c == ']') {
                closeBracket = i;
                break;
            }
            i++;
        }
        if (closeBracket < 0) return 0;

        int afterBracket = escapedClose ? closeBracket + 2 : closeBracket + 1;
        int openParen = afterBracket;
        // Tolerate optional single space or escaped paren: [label] (url) or [label]\(url)
        while (openParen < n && s.charAt(openParen) == ' ') openParen++;
        boolean escapedParen = false;
        if (openParen + 1 < n && s.charAt(openParen) == '\\' && s.charAt(openParen + 1) == '(') {
            escapedParen = true;
        } else if (openParen >= n || s.charAt(openParen) != '(') {
            return 0;
        }
        int targetStart = escapedParen ? openParen + 2 : openParen + 1;
        int depth = 1;
        int closeParen = -1;
        for (int j = targetStart; j < n; j++) {
            char c = s.charAt(j);
            if (c == '\n') return 0;
            if (c == '\\' && j + 1 < n && (s.charAt(j + 1) == '(' || s.charAt(j + 1) == ')')) {
                j++;
                continue;
            }
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) {
                    closeParen = j;
                    break;
                }
            }
        }
        if (closeParen < 0) return 0;

        String rawLabel = s.substring(labelStart, closeBracket);
        String rawTarget = s.substring(targetStart, closeParen);
        String fixedTarget = repairLinkTarget(rawTarget);
        String fixedLabel = repairRedditLabel(rawLabel);

        // Only emit repaired form if something was actually broken/escaped.
        if (!escapedOpen && !escapedClose && !escapedParen
                && afterBracket == openParen
                && fixedTarget.equals(rawTarget)
                && fixedLabel.equals(rawLabel)) {
            return 0;
        }

        out.append('[').append(fixedLabel).append("](").append(fixedTarget).append(')');
        return (closeParen + 1) - start;
    }

    private static String repairRedditLabel(String label) {
        if (label.indexOf('\\') < 0) return label;
        String lower = label.toLowerCase(Locale.US);
        if (lower.startsWith("r/") || lower.startsWith("/r/")
                || lower.startsWith("u/") || lower.startsWith("/u/")
                || lower.startsWith("r\\/") || lower.startsWith("u\\/")) {
            return unescapeUrl(label.replace("\\/", "/"));
        }
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            return unescapeUrl(label);
        }
        return label;
    }

    private static String repairLinkTarget(String rawTarget) {
        String trimmed = rawTarget.trim();
        if (trimmed.isEmpty()) return rawTarget;
        String fixed = trimmed.replace("\\/", "/");
        // Strip bogus backslash escapes inside URLs and link targets.
        fixed = unescapeUrl(fixed);
        String lower = fixed.toLowerCase(Locale.US);
        // Ensure bare r/sub or u/user targets have a leading slash.
        if ((lower.startsWith("r/") || lower.startsWith("u/"))
                && fixed.length() > 2 && isSubOrUserChar(fixed.charAt(2))) {
            fixed = "/" + fixed;
        }
        return fixed;
    }

    private static String unescapeUrl(String s) {
        int bs = s.indexOf('\\');
        if (bs < 0) return s;
        int n = s.length();
        StringBuilder sb = new StringBuilder(n);
        sb.append(s, 0, bs);
        for (int i = bs; i < n; i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < n && isBogusUrlEscape(s.charAt(i + 1))) {
                sb.append(s.charAt(i + 1));
                i++;
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static boolean isBogusUrlEscape(char next) {
        return next == '_' || next == '-' || next == '.' || next == '[' || next == ']';
    }

    private static int tryRepairRedditMention(String s, int start, StringBuilder out) {
        int n = s.length();
        // Ensure we're at a word boundary (or after whitespace/punctuation, not inside "foo/r/bar" or "bar/u/x").
        if (start > 0) {
            char prev = s.charAt(start - 1);
            if (isWordChar(prev) || prev == '_' || prev == ':') {
                return 0;
            }
        }
        int p = start;
        boolean leadingSlash = false;
        if (s.charAt(p) == '/') {
            leadingSlash = true;
            p++;
            if (p >= n) return 0;
        }
        char prefix = s.charAt(p);
        if (prefix != 'r' && prefix != 'R' && prefix != 'u' && prefix != 'U') return 0;
        p++;
        boolean escapedSlash = false;
        if (p + 1 < n && s.charAt(p) == '\\' && s.charAt(p + 1) == '/') {
            escapedSlash = true;
            p += 2;
        } else if (p < n && s.charAt(p) == '/') {
            p++;
        } else {
            return 0;
        }
        if (p >= n) return 0;
        // Scan subreddit/username including bogus backslash escapes (\_, \-, \.).
        int nameStart = p;
        boolean sawEscape = escapedSlash;
        while (p < n) {
            char c = s.charAt(p);
            if (c == '\\' && p + 1 < n && isBogusUrlEscape(s.charAt(p + 1))) {
                sawEscape = true;
                p += 2;
            } else if (isSubOrUserChar(c)) {
                p++;
            } else {
                break;
            }
        }
        if (!sawEscape || p == nameStart) return 0;
        if (leadingSlash) out.append('/');
        out.append(prefix).append('/');
        out.append(unescapeUrl(s.substring(nameStart, p)));
        return p - start;
    }

    private static boolean isSubOrUserChar(char c) {
        return isWordChar(c) || c == '_' || c == '-' || c == '.';
    }

    // -------------------------------------------------------------------------
    // Hook entrypoint: r/random & r/randnsfw resolver
    // -------------------------------------------------------------------------

    /**
     * Hooked at the start of {@code Lcc/b$a;.i([Ljava/lang/Void;)Ljava/util/ArrayList;}
     * (runs on AsyncTask's background thread). Replaces {@code "random"} and {@code "randnsfw"}
     * with a real subreddit drawn from a 30-minute cached OAuth pool before Joey builds its paginator.
     */
    public static void resolveRandomIfNeeded(Object asyncTask) {
        if (asyncTask == null) return;
        try {
            RandomHandles h = handles(asyncTask);
            boolean forceReload = h.fAsyncH.getBoolean(asyncTask);
            Object owner = h.fAsyncOwner.get(asyncTask);
            if (owner == null) return;
            Object paginator = h.fOwnerPaginator.get(owner);
            // Do not re-randomize during pagination ("load more").
            if (!forceReload && paginator != null) return;

            Object subObj = h.fOwnerSub.get(owner);
            if (!(subObj instanceof String)) return;
            String rawSub = ((String) subObj).trim();
            boolean isRandom = "random".equalsIgnoreCase(rawSub);
            boolean isRandNsfw = "randnsfw".equalsIgnoreCase(rawSub);
            if (!isRandom && !isRandNsfw) return;

            Object redditClient = h.fAsyncClient.get(asyncTask);
            if (redditClient == null) return;

            String resolved = pickRandomSubreddit(redditClient, h, isRandNsfw);
            if (resolved == null || resolved.isEmpty()) return;

            h.fOwnerSub.set(owner, resolved);
            postSubredditChanged(h, owner, resolved);
        } catch (Throwable ignored) {
        }
    }

    private static RandomHandles handles(Object asyncTask) throws Exception {
        ClassLoader cl = asyncTask.getClass().getClassLoader();
        RandomHandles h = sHandles;
        if (h != null && h.loader == cl) return h;
        synchronized (LinkAndRandomFixes.class) {
            h = sHandles;
            if (h != null && h.loader == cl) return h;
            h = new RandomHandles(cl, asyncTask.getClass());
            sHandles = h;
            return h;
        }
    }

    private static void postSubredditChanged(RandomHandles h, Object owner, String subreddit) {
        if (h.mBusGet == null || h.mBusPost == null || h.cSubChangedEvent == null) return;
        try {
            Object bus = h.mBusGet.invoke(null);
            if (bus == null) return;
            Object event = h.cSubChangedEvent.newInstance(owner, subreddit);
            h.mBusPost.invoke(bus, event);
        } catch (Throwable ignored) {
        }
    }

    private static String pickRandomSubreddit(Object redditClient, RandomHandles h, boolean nsfw) {
        PoolState state = nsfw ? NSFW_POOL : SFW_POOL;
        long now = SystemClock.elapsedRealtime();

        synchronized (POOL_LOCK) {
            boolean expired = state.all.isEmpty() || state.fetchedAtElapsedMs < 0L
                    || (now - state.fetchedAtElapsedMs) >= POOL_TTL_MS;
            if (expired && !isScreenOffOrLocked()) {
                List<String> fetched = fetchPool(redditClient, h, nsfw);
                if (!fetched.isEmpty()) {
                    state.all = fetched;
                    state.remaining = new ArrayList<>(fetched);
                    Collections.shuffle(state.remaining, RNG);
                    state.fetchedAtElapsedMs = SystemClock.elapsedRealtime();
                }
            }
            return popNextUnseen(state, RNG);
        }
    }

    static String popNextUnseen(PoolState state, Random rng) {
        if (state.all.isEmpty()) return null;
        if (state.remaining.isEmpty()) {
            state.remaining = new ArrayList<>(state.all);
            Collections.shuffle(state.remaining, rng);
            // Avoid immediate back-to-back repeat when reshuffling a pool of size > 1.
            if (state.remaining.size() > 1 && state.lastPicked != null
                    && state.lastPicked.equalsIgnoreCase(state.remaining.get(state.remaining.size() - 1))) {
                Collections.swap(state.remaining, 0, state.remaining.size() - 1);
            }
        }
        String picked = state.remaining.remove(state.remaining.size() - 1);
        state.lastPicked = picked;
        return picked;
    }

    private static List<String> fetchPool(Object redditClient, RandomHandles h, boolean nsfw) {
        try {
            if (!nsfw) {
                Map<String, String> params = new LinkedHashMap<>();
                params.put("limit", String.valueOf(POOL_LIMIT));
                params.put("raw_json", "1");
                return parseSubredditPool(executeGet(redditClient, h, "/subreddits/popular", params), h, false);
            }
            String seed = NSFW_SEEDS[Math.abs(sNsfwSeedCursor++) % NSFW_SEEDS.length];
            Map<String, String> params = new LinkedHashMap<>();
            params.put("q", seed);
            params.put("include_over_18", "true");
            params.put("sort", "relevance");
            params.put("limit", String.valueOf(POOL_LIMIT));
            params.put("raw_json", "1");
            List<String> pool = parseSubredditPool(executeGet(redditClient, h, "/subreddits/search", params), h, true);
            if (pool.size() < 10 && !"nsfw".equals(seed)) {
                Map<String, String> fallback = new LinkedHashMap<>();
                fallback.put("q", "nsfw");
                fallback.put("include_over_18", "true");
                fallback.put("sort", "hot");
                fallback.put("limit", String.valueOf(POOL_LIMIT));
                fallback.put("raw_json", "1");
                List<String> more = parseSubredditPool(executeGet(redditClient, h, "/subreddits/search", fallback), h, true);
                LinkedHashSet<String> merged = new LinkedHashSet<>(pool);
                merged.addAll(more);
                pool = new ArrayList<>(merged);
            }
            return pool;
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    private static Object executeGet(Object redditClient, RandomHandles h, String path, Map<String, String> params)
            throws Exception {
        Object builder = h.mNewBuilder.invoke(redditClient);
        builder = h.mPath.invoke(builder, path, EMPTY_ARGS);
        builder = h.mQuery.invoke(builder, params);
        Object req = h.mBuild.invoke(builder);
        Object resp = h.mExecute.invoke(redditClient, req);
        return h.mJson.invoke(resp);
    }

    private static List<String> parseSubredditPool(Object root, RandomHandles h, boolean requireNsfw) {
        if (root == null) return Collections.emptyList();
        Object data = getNode(h, root, "data");
        Object children = getNode(h, data, "children");
        if (children == null) return Collections.emptyList();

        LinkedHashSet<String> subs = new LinkedHashSet<>();
        try {
            Iterator<?> it = (Iterator<?>) h.mNodeIterator.invoke(children);
            while (it != null && it.hasNext()) {
                Object child = it.next();
                if (child == null) continue;
                Object childData = getNode(h, child, "data");
                if (childData == null) continue;
                boolean over18 = getBool(h, childData, "over18");
                if (requireNsfw != over18) continue;
                String name = getText(h, childData, "display_name");
                if (isEligibleSubreddit(name)) {
                    subs.add(name);
                }
            }
        } catch (Throwable ignored) {
        }
        return new ArrayList<>(subs);
    }

    static boolean isEligibleSubreddit(String name) {
        if (name == null || name.isEmpty() || name.length() > 24) return false;
        String lower = name.toLowerCase(Locale.US);
        if (lower.startsWith("u_") || RESERVED_SUBS.contains(lower)) return false;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (!isWordChar(c) && c != '_') return false;
        }
        return true;
    }

    private static Object getNode(RandomHandles h, Object node, String key) {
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

    private static String getText(RandomHandles h, Object node, String key) {
        Object child = getNode(h, node, key);
        if (child == null) return null;
        try {
            Object val = h.mNodeAsText.invoke(child);
            return val instanceof String ? (String) val : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean getBool(RandomHandles h, Object node, String key) {
        Object child = getNode(h, node, key);
        if (child == null) return false;
        try {
            return Boolean.TRUE.equals(h.mNodeAsBoolean.invoke(child));
        } catch (Throwable ignored) {
            return false;
        }
    }

    @SuppressWarnings("deprecation")
    private static boolean isScreenOffOrLocked() {
        try {
            Context ctx = getAppContext();
            if (ctx == null) return false;
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                boolean interactive = Build.VERSION.SDK_INT >= 20 ? pm.isInteractive() : pm.isScreenOn();
                if (!interactive) return true;
            }
            KeyguardManager km = (KeyguardManager) ctx.getSystemService(Context.KEYGUARD_SERVICE);
            if (km != null && km.isKeyguardLocked()) return true;
        } catch (Throwable ignored) {
        }
        return false;
    }
}
