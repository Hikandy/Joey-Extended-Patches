package app.mightymorphing.extension.joey;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.net.Uri;
import android.text.Layout;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ReplacementSpan;
import android.text.style.URLSpan;
import android.view.MotionEvent;
import android.view.View;
import android.widget.TextView;

import java.lang.reflect.Method;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Open removed or deleted comments and posts on Reveddit. A removed or deleted comment, or the
 * removed post at the top of the comments screen, gets a Reveddit button that opens the item in
 * Joey's configured browser. Works with or without Modern UI: it only touches Joey's own comment
 * and post text, with zero background work or network calls until tapped.
 */
public final class Undelete {
    private static final String SCHEME = "morphe-undelete:";
    private static final String REVEDDIT_ORIGIN = "https://www.reveddit.com";
    private static final String CHIP_LABEL = "Reveddit";
    private static final String HTML_DISPLAY = "o.o.joey.CustomViews.HtmlDispaly";
    private static final Pattern ID = Pattern.compile("[a-z0-9]{1,16}");
    private static final Pattern SUBREDDIT = Pattern.compile("[A-Za-z0-9_]{1,64}");
    private static final Pattern REDDIT_PREFIX = Pattern.compile(
            "^https?://(?:(?:www|old|new|np)\\.)?reddit\\.com",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern BAD_PATH_CHARS = Pattern.compile("[\\s\"'<>\\\\]");

    private static Boolean enabled;
    private static volatile Method sOpenBrowser;

    private Undelete() {
    }

    // ---- Settings ----

    static void setEnabled(boolean on) {
        enabled = on;
    }

    private static boolean enabled() {
        if (enabled == null) {
            Context context = appContext();
            enabled = context != null && MorpheSettings.undelete(context);
        }
        return enabled;
    }

    private static Context appContext() {
        return ModernUi.getContext();
    }

    // ---- Joey hooks ----

    /**
     * n9.k.D: the comment's HTML, either from W() or Joey's own "[deleted]" label (used when the
     * author and the text are both [deleted], which is how a comment its author deleted arrives).
     */
    public static String comment(Object comment, String html) {
        try {
            if (comment == null || !enabled()) return html;
            Object node = json(comment);
            String word = word(text(node, "body"));
            if (word == null) return html;
            String url = buildRevedditUrl(
                    false,
                    text(node, "id"),
                    text(node, "permalink"),
                    text(node, "subreddit"),
                    text(node, "link_id"));
            if (url == null) return html;
            return render(false, word, url);
        } catch (Throwable ignored) {
            return html;
        }
    }

    /**
     * jc.d.D, the post text, only on the comments screen. Returns true when the removed post's
     * text was shown here, so Joey skips its own.
     */
    public static boolean post(Object submission, View display) {
        try {
            if (submission == null || display == null || !enabled()) return false;
            Object node = json(submission);
            String word = word(text(node, "selftext"));
            if (word == null) {
                String category = text(node, "removed_by_category");
                if (category == null || category.isEmpty()) return false;
                word = "deleted".equals(category) ? "deleted" : "removed";
            }
            String url = buildRevedditUrl(
                    true,
                    text(node, "id"),
                    text(node, "permalink"),
                    text(node, "subreddit"),
                    null);
            if (url == null) return false;
            display.setVisibility(View.VISIBLE);
            return show(display, render(true, word, url));
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** HtmlDispaly.s: the Reveddit chip link never gets a link preview card. */
    public static String previewHref(String href) {
        return href != null && href.startsWith(SCHEME) ? "" : href;
    }

    /** HTMLTextView.setSpannable: the Reveddit link becomes a small button in the theme's link colour. */
    public static void chips(TextView view, SpannableStringBuilder text) {
        try {
            if (view == null || text == null || text.length() == 0) return;
            for (URLSpan span : text.getSpans(0, text.length(), URLSpan.class)) {
                String url = span.getURL();
                if (url == null || !url.startsWith(SCHEME)) continue;
                int start = text.getSpanStart(span);
                int end = text.getSpanEnd(span);
                if (start < 0 || end <= start) continue;
                for (ChipSpan old : text.getSpans(start, end, ChipSpan.class)) text.removeSpan(old);
                text.setSpan(new ChipSpan(view), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        } catch (Throwable ignored) {
        }
    }

    /** xa.n.onTouchEvent, Joey's link touch handler. Takes taps on the Reveddit button only. */
    public static boolean touch(TextView view, Spannable text, MotionEvent event) {
        try {
            int action = event.getActionMasked();
            if (action != MotionEvent.ACTION_DOWN && action != MotionEvent.ACTION_UP) return false;
            URLSpan span = spanAt(view, text, event);
            if (span == null || span.getURL() == null || !span.getURL().startsWith(SCHEME)) return false;
            // Joey passes a tap on comment text to the whole comment, which collapses it. Android
            // queues that click before this runs, so it is cancelled here: the tap is the button's.
            view.cancelLongPress();
            view.cancelPendingInputEvents();
            view.setPressed(false);
            if (action == MotionEvent.ACTION_UP) {
                String target = span.getURL().substring(SCHEME.length());
                if (target.startsWith(REVEDDIT_ORIGIN + "/")) {
                    openUrl(view.getContext(), target);
                }
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    // ---- URL building & browser launch ----

    static String buildRevedditUrl(boolean post, String id, String permalink, String subreddit, String linkId) {
        if (id == null || !ID.matcher(id).matches()) return null;

        if (permalink != null) {
            String path = permalink.trim();
            path = REDDIT_PREFIX.matcher(path).replaceFirst("");
            int query = path.indexOf('?');
            if (query >= 0) path = path.substring(0, query);
            int fragment = path.indexOf('#');
            if (fragment >= 0) path = path.substring(0, fragment);
            if (!BAD_PATH_CHARS.matcher(path).find()) {
                if (path.startsWith("/r/") || path.startsWith("/R/")) {
                    path = "/v/" + path.substring(3);
                } else if (path.startsWith("/V/")) {
                    path = "/v/" + path.substring(3);
                }
                String lower = path.toLowerCase(Locale.ROOT);
                if ((lower.startsWith("/v/") || lower.startsWith("/comments/")) && lower.contains("/comments/")) {
                    if (!path.endsWith("/")) path += "/";
                    return REVEDDIT_ORIGIN + path;
                }
            }
        }

        String postId = post ? id : (linkId != null && linkId.startsWith("t3_") ? linkId.substring(3) : linkId);
        if (postId == null || !ID.matcher(postId).matches()) return null;

        boolean hasSub = subreddit != null && SUBREDDIT.matcher(subreddit).matches();
        if (post) {
            return hasSub
                    ? REVEDDIT_ORIGIN + "/v/" + subreddit + "/comments/" + postId + "/"
                    : REVEDDIT_ORIGIN + "/comments/" + postId + "/";
        }
        return hasSub
                ? REVEDDIT_ORIGIN + "/v/" + subreddit + "/comments/" + postId + "/_/" + id + "/"
                : REVEDDIT_ORIGIN + "/comments/" + postId + "/_/" + id + "/";
    }

    private static void openUrl(Context context, String url) {
        Context ctx = findActivity(context);
        if (ctx == null) ctx = context != null ? context : appContext();
        if (ctx == null) return;

        try {
            Method open = sOpenBrowser;
            if (open == null) {
                Class<?> router = Class.forName("fb.a", true, ctx.getClassLoader());
                open = router.getMethod("t", Context.class, String.class, boolean.class, Boolean.class);
                sOpenBrowser = open;
            }
            open.invoke(null, ctx, url, false, Boolean.FALSE);
            return;
        } catch (Throwable ignored) {
        }

        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            if (!(ctx instanceof Activity)) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(intent);
        } catch (Throwable ignored) {
        }
    }

    private static Activity findActivity(Context context) {
        Context current = context;
        for (int depth = 0; current instanceof ContextWrapper && depth < 8; depth++) {
            if (current instanceof Activity) return (Activity) current;
            current = ((ContextWrapper) current).getBaseContext();
        }
        return current instanceof Activity ? (Activity) current : null;
    }

    // ---- Rendering ----

    private static String render(boolean post, String word, String url) {
        String what = (post ? "Post " : "Comment ") + word;
        return "<p><em>" + what + "</em> <a href=\"" + SCHEME + escape(url) + "\">" + CHIP_LABEL + "</a></p>";
    }

    private static boolean show(View display, String html) {
        try {
            ClassLoader loader = display.getContext().getClassLoader();
            Class<?> type = Class.forName(HTML_DISPLAY, true, loader);
            Class<?> mode = Class.forName(HTML_DISPLAY + "$g", true, loader);
            Object normal = mode.getField("b").get(null);
            Method set = type.getMethod("setTextHtml", String.class, mode);
            set.invoke(display, html, normal);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** The Reveddit button: a rounded outline in the link colour, a small open-in-new mark, the label. */
    private static final class ChipSpan extends ReplacementSpan {
        private final int color;
        private final float density;

        ChipSpan(TextView view) {
            this.color = view.getLinkTextColors().getDefaultColor();
            this.density = view.getResources().getDisplayMetrics().density;
        }

        private float labelSize(Paint paint) {
            return paint.getTextSize() * 0.9f;
        }

        /** The button itself: padding, mark, gap, label. */
        private float chipWidth(Paint paint) {
            Paint measure = new Paint(paint);
            measure.setTextSize(labelSize(paint));
            float width = measure.measureText(CHIP_LABEL);
            return 11 * density + 10 * density + 7 * density + width + 13 * density;
        }

        @Override
        public int getSize(Paint paint, CharSequence text, int start, int end, Paint.FontMetricsInt fm) {
            if (fm != null) {
                Paint.FontMetricsInt real = paint.getFontMetricsInt();
                int extra = Math.round(3 * density);
                fm.ascent = real.ascent - extra;
                fm.descent = real.descent + extra;
                fm.top = real.top - extra;
                fm.bottom = real.bottom + extra;
            }
            return Math.round(8 * density + chipWidth(paint) + 4 * density);
        }

        @Override
        public void draw(Canvas canvas, CharSequence text, int start, int end, float x, int top, int y, int bottom, Paint paint) {
            Paint.Style style = paint.getStyle();
            int oldColor = paint.getColor();
            float oldSize = paint.getTextSize();
            float oldStroke = paint.getStrokeWidth();
            boolean oldUnderline = paint.isUnderlineText();
            Paint.Cap oldCap = paint.getStrokeCap();
            Paint.FontMetrics metrics = paint.getFontMetrics();
            float left = x + 8 * density;
            float rise = 3 * density;
            RectF box = new RectF(left, y + metrics.ascent - rise, left + chipWidth(paint), y + metrics.descent + rise);
            float radius = box.height() / 2f;

            paint.setUnderlineText(false);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(1f, density));
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setColor(color);
            canvas.drawRoundRect(box, radius, radius, paint);

            // A small open-in-new icon: open-corner square with a diagonal arrow.
            float size = 9f * density;
            float il = box.left + 11 * density;
            float ir = il + size;
            float it = box.centerY() - size / 2f;
            float ib = it + size;
            float gap = size * 0.45f;
            // Left, bottom, partial top, and partial right edges.
            canvas.drawLine(il, it, il, ib, paint);
            canvas.drawLine(il, ib, ir, ib, paint);
            canvas.drawLine(il, it, ir - gap, it, paint);
            canvas.drawLine(ir, ib, ir, it + gap, paint);
            // Arrow shaft and head pointing top-right.
            float head = size * 0.36f;
            canvas.drawLine(il + size * 0.38f, ib - size * 0.38f, ir, it, paint);
            canvas.drawLine(ir - head, it, ir, it, paint);
            canvas.drawLine(ir, it, ir, it + head, paint);

            paint.setStyle(Paint.Style.FILL);
            paint.setTextSize(labelSize(paint));
            float textX = ir + 7 * density;
            Paint.FontMetrics small = paint.getFontMetrics();
            float baseline = box.centerY() - (small.ascent + small.descent) / 2f;
            canvas.drawText(CHIP_LABEL, textX, baseline, paint);

            paint.setStyle(style);
            paint.setColor(oldColor);
            paint.setTextSize(oldSize);
            paint.setStrokeWidth(oldStroke);
            paint.setUnderlineText(oldUnderline);
            paint.setStrokeCap(oldCap);
        }
    }

    // ---- Helpers ----

    /** "removed" or "deleted" when Reddit replaced the text, otherwise null. */
    private static String word(String text) {
        if (text == null) return null;
        String trimmed = text.trim();
        if ("[removed]".equals(trimmed)) return "removed";
        if ("[deleted]".equals(trimmed)) return "deleted";
        return null;
    }

    private static Object json(Object model) throws Exception {
        return model.getClass().getMethod("n").invoke(model);
    }

    private static String text(Object node, String field) {
        try {
            if (node == null) return null;
            Object value = node.getClass().getMethod("get", String.class).invoke(node, field);
            if (value == null) return null;
            Object isNull = value.getClass().getMethod("isNull").invoke(value);
            if (Boolean.TRUE.equals(isNull)) return null;
            return (String) value.getClass().getMethod("asText").invoke(value);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static URLSpan spanAt(TextView view, Spannable text, MotionEvent event) {
        Layout layout = view.getLayout();
        if (layout == null) return null;
        int x = (int) event.getX() - view.getTotalPaddingLeft() + view.getScrollX();
        int y = (int) event.getY() - view.getTotalPaddingTop() + view.getScrollY();
        int line = layout.getLineForVertical(y);
        if (x < layout.getLineLeft(line) || x > layout.getLineRight(line)) return null;
        int offset = layout.getOffsetForHorizontal(line, x);
        URLSpan[] spans = text.getSpans(offset, offset, URLSpan.class);
        return spans.length == 0 ? null : spans[0];
    }
}
