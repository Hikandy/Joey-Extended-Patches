package app.mightymorphing.extension.joey;

import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.content.res.Resources;
import android.content.res.XmlResourceParser;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.xmlpull.v1.XmlPullParser;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Unified instant settings search across both Morphe Settings and all Joey native
 * {@code SettingActivities/*} screens.
 *
 * <p>Joey's XML layouts are indexed once on a single low-priority background daemon thread via
 * {@link Resources#getLayout(int)} so there is zero hardcoded string drift and zero main-thread I/O.
 */
@SuppressWarnings("unused")
public final class SettingsSearch {
    private static final String TAG_SEARCH_BAR = "morphe_joey_settings_search";
    private static final String TAG_RESULTS_CARD = "morphe_joey_settings_results";
    private static final String SETTINGS_PKG = "o.o.joey.SettingActivities.";
    private static final String XML_NS_ANDROID = "http://schemas.android.com/apk/res/android";
    private static final int MAX_RESULTS = 40;
    static final int TAG_ROW_BASE_VISIBLE = 0x4d4f5745;
    static final int TAG_ROW_IS_HEADER = 0x4d4f5746;

    private static final String[][] JOEY_SCREENS = {
            {"GeneralSettings", "general_settings_activity", "settings_general_title", "General"},
            {"PostSettings", "post_settings_activity", "settings_post_title", "Posts"},
            {"PostStyleSettings", "post_style_settings_activity", "settings_post_style_title", "Post style"},
            {"CommentSettings", "comment_settings_activity", "settings_comments_title", "Comments"},
            {"MediaSettings", "media_settings_activity", "setting_item_media", "Media"},
            {"GestureSettings", "gesture_settings_activity", "settings_gesture_title", "Gestures"},
            {"AnimationSettings", "animation_settings_activity", "setting_animations_title", "Animations"},
            {"ThemeSettingsNew", "theme_settings_new_activity", "settings_theme_title", "Theme"},
            {"FontSettings", "font_settings_activity", "settings_font_title", "Fonts"},
            {"LeftDrawerSettings", "leftdrawer_settings_activity", "setting_item_sidebar", "Left drawer"},
            {"OtherAppearanceSettings", "other_appearance_settings_activity", "setting_item_multi_column", "Multi column"},
            {"LinkSettings", "link_settings_activity", "settings_link_title", "Link handling"},
            {"DataSettings", "data_settings_activity", "setting_data_title", "Data usage"},
            {"FilterSettings", "filter_settings_activity", "settings_filters_title", "Filters"},
            {"HistorySettings", "history_settings_activity", "settings_history_title", "History"},
            {"PrivacySettings", "privacy_settings_activity", "setting_privacy_title", "Privacy"},
            {"MessageSettings", "mail_settings_activity", "settings_mail_title", "Mail"},
            {"AwardSettings", "award_settings_activity", "setting_item_award", "Awards"},
            {"BBCSettings", "bbc_settings_activity", "settings_bbc_title", "Read by category"},
            {"AMASettings", "ama_settings_activity", "settings_AMA_title", "QA view"},
            {"RedditWebSettings", "reddit_web_pref_settings_activity", "setting_item_reddit_web_pref", "Reddit web"},
            {"ScreenLockSettings", "screen_lock_activity", "screen_lock_settings_title", "Screen Lock"},
            {"TTSSettings", "tts_settings_activity", "settings_tts_title", "Text to speech"},
            {"TrackSettings", "track_settings_activity", "settings_track_title", "Tracked Posts"},
            {"UserLabelSettings", "userlabel_settings_activity", "setting_item_user_label", "Account stats"},
            {"ZeitgeistSettings", "zeitgeist_settings_activity", "setting_non_normie_setttings", "Not for normies"},
            {"AboutSettings", "about_settings_activity", "setting_about_title", "About"},
    };

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ThreadPoolExecutor SEARCH_INDEXER = createIndexer();
    private static volatile List<SettingEntry> sCachedJoeyEntries;
    private static volatile boolean sIndexing;

    private SettingsSearch() {
    }

    private static ThreadPoolExecutor createIndexer() {
        ThreadFactory factory = runnable -> {
            Thread t = new Thread(() -> {
                try {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                } catch (Throwable ignored) {
                }
                runnable.run();
            }, "morphe-settings-search");
            t.setDaemon(true);
            t.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 1));
            return t;
        };
        ThreadPoolExecutor exec = new ThreadPoolExecutor(
                1, 1, 30L, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), factory);
        exec.allowCoreThreadTimeOut(true);
        return exec;
    }

    static ThreadPoolExecutor indexerForTest() {
        return SEARCH_INDEXER;
    }

    // region Pure Search Engine (Unit-Testable on JVM)

    static final class SettingEntry {
        final boolean isMorphe;
        final String category;
        final String title;
        final String subtitle;
        final String activityClassName;
        final String titleLower;
        final String categoryLower;
        final String searchLower;

        SettingEntry(boolean isMorphe, String category, String title, String subtitle,
                     String keywords, String activityClassName) {
            this.isMorphe = isMorphe;
            this.category = category == null ? "" : category;
            this.title = title == null ? "" : title;
            this.subtitle = subtitle == null ? "" : subtitle;
            this.activityClassName = activityClassName;
            this.titleLower = this.title.toLowerCase(Locale.US);
            this.categoryLower = this.category.toLowerCase(Locale.US);
            String kw = keywords == null ? "" : keywords.toLowerCase(Locale.US);
            this.searchLower = this.titleLower + " " + this.categoryLower + " "
                    + this.subtitle.toLowerCase(Locale.US) + " " + kw;
        }
    }

    static String[] tokenizeQuery(String query) {
        if (query == null) return new String[0];
        String trimmed = query.trim().toLowerCase(Locale.US);
        if (trimmed.isEmpty()) return new String[0];
        String[] raw = trimmed.split("\\s+");
        int count = 0;
        for (String s : raw) {
            if (!s.isEmpty()) count++;
        }
        if (count == raw.length) return raw;
        String[] out = new String[count];
        int i = 0;
        for (String s : raw) {
            if (!s.isEmpty()) out[i++] = s;
        }
        return out;
    }

    static int scoreEntry(SettingEntry entry, String fullLowerQuery, String[] tokens) {
        if (entry == null || tokens == null || tokens.length == 0) return -1;
        for (String tok : tokens) {
            if (!entry.searchLower.contains(tok)) return -1;
        }
        int score;
        if (entry.titleLower.equals(fullLowerQuery)) {
            score = 120;
        } else if (entry.titleLower.startsWith(fullLowerQuery)) {
            score = 100;
        } else if (entry.titleLower.contains(fullLowerQuery)) {
            score = 80;
        } else if (allTokensIn(entry.titleLower, tokens)) {
            score = 65;
        } else if (entry.categoryLower.contains(fullLowerQuery)) {
            score = 45;
        } else {
            score = 25;
        }
        if (entry.isMorphe) score += 5;
        return score;
    }

    private static boolean allTokensIn(String haystack, String[] tokens) {
        for (String tok : tokens) {
            if (!haystack.contains(tok)) return false;
        }
        return true;
    }

    static List<SettingEntry> filterEntries(List<SettingEntry> entries, String query) {
        if (entries == null || entries.isEmpty()) return Collections.emptyList();
        String[] tokens = tokenizeQuery(query);
        if (tokens.length == 0) return Collections.emptyList();
        String fullLower = query.trim().toLowerCase(Locale.US);
        List<ScoredEntry> scored = new ArrayList<>();
        for (int i = 0; i < entries.size(); i++) {
            SettingEntry e = entries.get(i);
            int s = scoreEntry(e, fullLower, tokens);
            if (s >= 0) scored.add(new ScoredEntry(e, s));
        }
        scored.sort(SCORED_ORDER);
        int limit = Math.min(scored.size(), MAX_RESULTS);
        List<SettingEntry> out = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            out.add(scored.get(i).entry);
        }
        return out;
    }

    private static final class ScoredEntry {
        final SettingEntry entry;
        final int score;

        ScoredEntry(SettingEntry entry, int score) {
            this.entry = entry;
            this.score = score;
        }
    }

    private static final Comparator<ScoredEntry> SCORED_ORDER = (a, b) -> {
        int cmp = Integer.compare(b.score, a.score);
        if (cmp != 0) return cmp;
        return a.entry.titleLower.compareTo(b.entry.titleLower);
    };

    // endregion

    // region Background Indexer

    static void warmIndexAsync(Context context) {
        if (context == null || sCachedJoeyEntries != null || sIndexing) return;
        Context appCtx = context.getApplicationContext();
        sIndexing = true;
        SEARCH_INDEXER.execute(() -> {
            try {
                List<SettingEntry> indexed = indexJoeyLayoutsBlocking(appCtx);
                sCachedJoeyEntries = indexed;
            } catch (Throwable ignored) {
                if (sCachedJoeyEntries == null) sCachedJoeyEntries = Collections.emptyList();
            } finally {
                sIndexing = false;
            }
        });
    }

    private static List<SettingEntry> indexJoeyLayoutsBlocking(Context appCtx) {
        List<SettingEntry> out = new ArrayList<>(180);
        Resources res = appCtx.getResources();
        String pkg = appCtx.getPackageName();
        Set<String> seen = new HashSet<>();

        for (String[] screen : JOEY_SCREENS) {
            String actSimple = screen[0];
            String layoutName = screen[1];
            String titleResName = screen[2];
            String fallbackTitle = screen[3];
            String fullClass = SETTINGS_PKG + actSimple;

            int titleId = res.getIdentifier(titleResName, "string", pkg);
            String category = titleId != 0 ? safeString(res, titleId, fallbackTitle) : fallbackTitle;
            if (seen.add(fullClass + "#" + category.toLowerCase(Locale.US))) {
                out.add(new SettingEntry(false, "Joey", category, "Open " + category + " settings",
                        actSimple, fullClass));
            }

            int layoutId = res.getIdentifier(layoutName, "layout", pkg);
            if (layoutId == 0) continue;
            XmlResourceParser parser = null;
            try {
                parser = res.getLayout(layoutId);
                String pendingTitle = null;
                int event = parser.getEventType();
                while (event != XmlPullParser.END_DOCUMENT) {
                    if (event == XmlPullParser.START_TAG) {
                        String text = readAndroidTextAttr(parser, res);
                        if (text != null && !text.isEmpty() && text.length() <= 140) {
                            String trimmed = text.trim();
                            boolean looksLikeSub = trimmed.length() > 42 || trimmed.endsWith(".");
                            if (!looksLikeSub) {
                                if (pendingTitle != null && seen.add(fullClass + "#" + pendingTitle.toLowerCase(Locale.US))) {
                                    out.add(new SettingEntry(false, category, pendingTitle, "", "", fullClass));
                                }
                                pendingTitle = trimmed;
                            } else if (pendingTitle != null) {
                                if (seen.add(fullClass + "#" + pendingTitle.toLowerCase(Locale.US))) {
                                    out.add(new SettingEntry(false, category, pendingTitle, trimmed, "", fullClass));
                                }
                                pendingTitle = null;
                            }
                        }
                    }
                    event = parser.next();
                }
                if (pendingTitle != null && seen.add(fullClass + "#" + pendingTitle.toLowerCase(Locale.US))) {
                    out.add(new SettingEntry(false, category, pendingTitle, "", "", fullClass));
                }
            } catch (Throwable ignored) {
            } finally {
                if (parser != null) {
                    try {
                        parser.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return out;
    }

    private static String readAndroidTextAttr(XmlResourceParser parser, Resources res) {
        int resId = parser.getAttributeResourceValue(XML_NS_ANDROID, "text", 0);
        if (resId != 0) {
            return safeString(res, resId, null);
        }
        return parser.getAttributeValue(XML_NS_ANDROID, "text");
    }

    private static String safeString(Resources res, int id, String fallback) {
        try {
            String s = res.getString(id);
            return s != null && !s.isEmpty() ? s : fallback;
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    static List<SettingEntry> buildActiveMorpheEntries() {
        List<SettingEntry> list = new ArrayList<>(64);
        if (MorpheSettings.pictureControls()) {
            addMorphe(list, "Comments", "Inline previews", "Pictures, GIFs and Reddit videos in comments", "gif video emoji inline comment");
            addMorphe(list, "Comments", "Profile comment previews", "Previews on profile comments", "profile comment inline");
            addMorphe(list, "Comments", "YouTube inline preview", "Play YouTube links in the comment", "youtube inline");
            addMorphe(list, "Comments", "Autoplay GIFs", "Play GIFs automatically, or start them paused", "gif autoplay loop");
            addMorphe(list, "Comments", "Download GIFs as .gif", "Save inline comment GIFs as .gif instead of .mp4", "gif download mp4");
            addMorphe(list, "Comments", "GIF size limit", "GIFs over this size stay paused", "gif size limit mb");
            addMorphe(list, "Comments", "Default size", "Starting size for pictures in comments", "image size small medium large");
            addMorphe(list, "Comments", "Drag to resize", "Drag a comment image to change its size", "resize drag comment");
            addMorphe(list, "Comments", "Invisible handle", "Hide the corner handle. Dragging still resizes", "resize handle corner");
        }
        if (MorpheSettings.rateLimitControls()) {
            addMorphe(list, "Comment loading", "Wait out rate limit", "Show wait time and stop retrying on 429", "429 rate limit retry");
            addMorphe(list, "Comment loading", "Load comments for current post only", "Defer neighbour posts until swiped", "defer lazy rate limit");
        }
        if (MorpheSettings.linkPreviewControls()) {
            addMorphe(list, "Link previews", "Maximum link previews", "Maximum preview cards per post or comment", "link preview limit");
        }
        if (MorpheSettings.youtubePlayerControls()) {
            addMorphe(list, "YouTube player", "Play YouTube in ExoPlayer", "Native video player with timestamp auto-seek", "youtube exoplayer player");
            addMorphe(list, "YouTube player", "Autoplay YouTube in feed", "Plays YouTube posts inline while scrolling", "youtube autoplay feed");
            addMorphe(list, "YouTube player", "Preferred quality", "Maximum video resolution for YouTube playback", "youtube quality 720p 1080p 1440p");
            addMorphe(list, "YouTube player", "SponsorBlock auto-skip", "Skip sponsored segments, intros, and outros", "sponsorblock skip sponsor");
            addMorphe(list, "YouTube player", "SponsorBlock categories", "Choose which segments to skip", "sponsorblock categories");
            if (!MorpheSettings.mediaEnhancementControls()) {
                addMorphe(list, "YouTube player", "Hold for 2\u00D7 video speed", "Press and hold playing videos for 2x playback", "2x hold speed fast forward youtube video feed");
            }
        }
        if (MorpheSettings.apiUsageControls()) {
            addMorphe(list, "API usage", "API usage badge", "Show live Reddit API hits in sidebar", "api quota badge");
        }
        if (MorpheSettings.undeleteControls()) {
            addMorphe(list, "Removed content", "Restore via Arctic Shift", "Adds Restore button to removed posts and comments", "undelete removed deleted arctic shift");
        }
        if (MorpheSettings.mediaEnhancementControls()) {
            addMorphe(list, "Media", "Downloads", "File name and folder for saved media", "download filename folder");
            addMorphe(list, "Media", "Full screen media", "Media fills the screen, camera area included", "fullscreen immersive cutout");
            addMorphe(list, "Media", "Hide controls on open", "Open media without icons or the seekbar", "hide controls clean viewer");
            addMorphe(list, "Media", "Album viewer", "Counter, captions and a thumbnail strip", "album gallery viewer");
            addMorphe(list, "Media", "Horizontal albums", "Swipe sideways between items", "album horizontal swipe");
            addMorphe(list, "Media", "Swipe albums closed", "Swipe up/down to close", "album dismiss swipe");
            addMorphe(list, "Media", "Super zoom", "Deep tiled zoom (20x+) on photos", "zoom photo sharp");
            addMorphe(list, "Media", "Swipe to scrub video", "Drag horizontally across videos and GIFs to seek", "scrub seek video");
            addMorphe(list, "Media", "Hold for 2\u00D7 video speed", "Press and hold playing videos for 2x playback", "2x hold speed fast forward youtube video feed");
            addMorphe(list, "Media", "Video Picture-in-Picture (PiP)", "Pop playing videos into a floating PiP window", "pip floating video");
            addMorphe(list, "Media", "Auto-enter PiP on Home", "Shrink playing videos into PiP when leaving app", "pip home auto");
            addMorphe(list, "Media", "Comment scroll mini-player (PiP)", "Minimize post videos when scrolling comments", "miniplayer pip scroll comment");
            addMorphe(list, "Media", "Imgur albums in viewer", "Open Imgur albums inside Joey", "imgur gallery album");
            addMorphe(list, "Media", "Multi-thread image download", "Parallel chunk downloads (HTTP/2 always on)", "threads download speed");
            addMorphe(list, "Media", "Fast multi-thread video downloads", "Parallel range downloads for videos", "video download speed threads");
            addMorphe(list, "Media", "Album \"Download all\"", "Batch-download Reddit, Imgur, and Vgy albums", "batch album download");
            addMorphe(list, "Media", "Media info badge", "Show resolution, size, codec and details", "badge resolution codec metadata info");
            addMorphe(list, "Media", "Remove share-as-image branding", "Omit Joey footer on shared screenshots", "watermark footer branding share");
            addMorphe(list, "Privacy & Users", "Hide username as \"anonymous\"", "Replace your username everywhere", "anonymous privacy hide username");
            addMorphe(list, "Privacy & Users", "Sanitize share links", "Strip utm_*, si, fbclid tracking params", "tracking link clean share");
            addMorphe(list, "Privacy & Users", "New-account warning badge", "Show baby emoji next to accounts < 30 days old", "baby new account badge");
            addMorphe(list, "Privacy & Users", "Manage user tags", "RES-style custom user tags", "tag flair user");
            addMorphe(list, "Navigation", "Collapse to root", "Collapse comment thread to root", "collapse root comment");
            addMorphe(list, "Navigation", "Floating comment jump button", "Draggable button for next/previous comment", "jump button scroll comment");
            addMorphe(list, "Performance", "Smooth scrolling", "120 Hz refresh hint, RAM cache, preloading", "smooth 120hz fps jank scroll lag");
        }
        if (MorpheSettings.pictureControls() || MorpheSettings.mediaEnhancementControls()) {
            addMorphe(list, "Media", "WhatsApp sticker export", "1-tap sticker button in viewer and GIF long-press", "whatsapp sticker gif animated webp export");
            addMorphe(list, "Media", "Link Joey Stickers to WhatsApp", "One-time setup so new stickers sync automatically", "whatsapp sticker link sync");
            addMorphe(list, "Media", "Export immediately on GIF long-press", "Skip dialog and convert on long-press", "whatsapp sticker long press direct");
            addMorphe(list, "Media", "Rolling 30-sticker live pack", "Keep newest 30 stickers in one linked pack", "whatsapp sticker rolling pack");
            addMorphe(list, "Media", "Manage WhatsApp stickers", "View, link, undo, or clear exported stickers", "whatsapp sticker manage clear");
        }
        if (MorpheSettings.turboLoadingControls()) {
            addMorphe(list, "Performance", "Turbo post & comment loading", "8-thread pool, HTTP/2, pre-parsed JSON, cache", "turbo fast load speed");
            addMorphe(list, "Performance", "Predictive post & comment prefetch", "Prefetches next feed page, comments & GIFs", "prefetch preload speed");
            addMorphe(list, "Performance", "Snappy screen open animation", "180 ms glide keeping feed visible underneath", "animation open fast transition");
        }
        if (MorpheSettings.modernUiControls()) {
            addMorphe(list, "Appearance", "Classic Joey", "Joey's own theme, fonts and post style", "classic modern ui");
            addMorphe(list, "Appearance", "Theme Manager", "Colour for feed, bars, and buttons", "theme amoled black color accent");
            addMorphe(list, "Appearance", "Fonts", "Font and size for titles, comments, and post info", "font size typography");
            addMorphe(list, "Posts", "Post layout", "Flat list, or a card for each post", "card flat layout");
            addMorphe(list, "Posts", "Image style", "Picture, or a thumbnail beside the title", "thumbnail image style");
            addMorphe(list, "Posts", "Post info line", "Subreddit, points, author, time and order", "info line metadata");
            addMorphe(list, "Posts", "Subreddit buttons", "Sort, Join and Community info order", "chips buttons subreddit");
            addMorphe(list, "Posts", "Reset layout settings", "Reset Joey layout settings in Modern UI", "reset layout");
        }
        if (MorpheSettings.showHideControls()) {
            addMorphe(list, "Show and hide", "Text formatting bar", "Buttons when writing a post or comment", "editor formatting bar");
            addMorphe(list, "Show and hide", "Sidebar", "Entries shown in the left menu", "sidebar drawer hide");
            addMorphe(list, "Show and hide", "Subreddit bar", "Icons on the top bar and their order", "toolbar subreddit icons");
            addMorphe(list, "Show and hide", "Post buttons & menu", "Buttons under each post and its menu", "post buttons menu");
        }
        if (MorpheSettings.backupControls()) {
            addMorphe(list, "Backup", "Backup settings", "Save settings to a file", "backup export save");
            addMorphe(list, "Backup", "Restore settings", "Load settings from a backup file", "restore import load");
        }
        addMorphe(list, "Help", "Report a problem", "Build a report you can read, then send", "bug log crash report");
        return list;
    }

    private static void addMorphe(List<SettingEntry> list, String category, String title,
                                  String subtitle, String keywords) {
        list.add(new SettingEntry(true, category, title, subtitle, keywords, null));
    }

    // endregion

    // region Search Bar UI & Joey Settings Injection

    interface QueryListener {
        void onQueryChanged(String query);
    }

    static LinearLayout createSearchBar(Activity activity, String hint, int surfaceColor,
                                        int strokeColor, int textColor, int subColor,
                                        QueryListener listener) {
        float density = activity.getResources().getDisplayMetrics().density;
        LinearLayout bar = new LinearLayout(activity);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(14f * density);
        bg.setColor(surfaceColor);
        bg.setStroke(Math.max(1, Math.round(density)), strokeColor);
        bar.setBackground(bg);
        int hPad = Math.round(12 * density);
        int vPad = Math.round(2 * density);
        bar.setPadding(hPad, vPad, hPad, vPad);

        TextView icon = new TextView(activity);
        icon.setText("\uD83D\uDD0D");
        icon.setTextSize(14);
        icon.setPadding(0, 0, Math.round(8 * density), 0);
        bar.addView(icon);

        EditText input = new EditText(activity);
        input.setHint(hint);
        input.setHintTextColor(subColor);
        input.setTextColor(textColor);
        input.setTextSize(14);
        input.setSingleLine(true);
        input.setBackground(null);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setMinHeight(Math.round(38 * density));
        bar.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView clear = new TextView(activity);
        clear.setText("\u2715");
        clear.setTextColor(subColor);
        clear.setTextSize(15);
        clear.setGravity(Gravity.CENTER);
        clear.setPadding(Math.round(8 * density), Math.round(6 * density), Math.round(4 * density), Math.round(6 * density));
        clear.setVisibility(View.GONE);
        clear.setOnClickListener(v -> input.setText(""));
        bar.addView(clear);

        input.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                String q = s == null ? "" : s.toString();
                clear.setVisibility(q.isEmpty() ? View.GONE : View.VISIBLE);
                if (listener != null) listener.onQueryChanged(q);
            }
        });
        return bar;
    }

    /** Called from {@link MorpheSettings#attach(Activity)} to add global search to Joey Settings. */
    public static void attachToJoeySettings(Activity activity) {
        if (activity == null) return;
        try {
            warmIndexAsync(activity.getApplicationContext());
            int anchorId = activity.getResources().getIdentifier(
                    "setting_item_comments_clickable", "id", activity.getPackageName());
            if (anchorId == 0) return;
            View anchor = activity.findViewById(anchorId);
            if (anchor == null) return;

            // Walk up to the vertical LinearLayout inside CNestedScrollView containing Joey's cards.
            ViewGroup container = findSettingsCardsContainer(anchor);
            if (container == null || container.findViewWithTag(TAG_SEARCH_BAR) != null) return;

            float density = activity.getResources().getDisplayMetrics().density;
            boolean modern = MorpheSettings.modernUiControls() && ModernUi.isModernUiEnabled(activity);
            int surfaceColor;
            int strokeColor;
            int textColor;
            int subColor;
            int accentColor;
            if (modern) {
                ModernUi.Palette p = ModernUi.getPalette(activity);
                surfaceColor = p.container;
                strokeColor = p.outline;
                textColor = p.onSurface;
                subColor = p.onSurfaceVariant;
                accentColor = p.accent;
            } else {
                surfaceColor = 0xFF1A1A1A;
                strokeColor = 0x44888888;
                textColor = 0xFFEAEAEA;
                subColor = 0xFF9A9A9A;
                accentColor = 0xFFF0A202;
            }

            LinearLayout resultsCard = new LinearLayout(activity);
            resultsCard.setTag(TAG_RESULTS_CARD);
            resultsCard.setOrientation(LinearLayout.VERTICAL);
            resultsCard.setVisibility(View.GONE);
            GradientDrawable rbg = new GradientDrawable();
            rbg.setCornerRadius(14f * density);
            rbg.setColor(surfaceColor);
            rbg.setStroke(Math.max(1, Math.round(density)), strokeColor);
            resultsCard.setBackground(rbg);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            int mh = Math.round(12 * density);
            rlp.setMargins(mh, Math.round(4 * density), mh, Math.round(16 * density));
            resultsCard.setLayoutParams(rlp);

            WeakReference<Activity> actRef = new WeakReference<>(activity);
            LinearLayout searchBar = createSearchBar(activity, "Search all settings (Joey + Morphe)\u2026",
                    surfaceColor, strokeColor, textColor, subColor, query -> {
                        Activity live = actRef.get();
                        if (live == null || live.isFinishing()) return;
                        String trimmed = query == null ? "" : query.trim();
                        boolean searching = !trimmed.isEmpty();
                        for (int i = 0; i < container.getChildCount(); i++) {
                            View child = container.getChildAt(i);
                            if (TAG_SEARCH_BAR.equals(child.getTag())
                                    || TAG_RESULTS_CARD.equals(child.getTag())) {
                                continue;
                            }
                            child.setVisibility(searching ? View.GONE : View.VISIBLE);
                        }
                        resultsCard.setVisibility(searching ? View.VISIBLE : View.GONE);
                        if (!searching) {
                            resultsCard.removeAllViews();
                            return;
                        }
                        List<SettingEntry> all = new ArrayList<>(buildActiveMorpheEntries());
                        List<SettingEntry> joey = sCachedJoeyEntries;
                        if (joey != null) all.addAll(joey);
                        List<SettingEntry> hits = filterEntries(all, trimmed);
                        renderJoeySearchResults(live, resultsCard, hits, trimmed,
                                textColor, subColor, accentColor);
                    });
            searchBar.setTag(TAG_SEARCH_BAR);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            slp.setMargins(mh, Math.round(10 * density), mh, Math.round(6 * density));
            searchBar.setLayoutParams(slp);

            container.addView(searchBar, 0);
            container.addView(resultsCard, 1);
        } catch (Throwable ignored) {
        }
    }

    private static ViewGroup findSettingsCardsContainer(View anchor) {
        View cur = anchor;
        ViewGroup candidate = null;
        for (int i = 0; i < 8 && cur != null; i++) {
            Object p = cur.getParent();
            if (!(p instanceof ViewGroup)) break;
            ViewGroup vg = (ViewGroup) p;
            String name = vg.getClass().getName();
            if (name.contains("ScrollView")) {
                return candidate;
            }
            if (vg instanceof LinearLayout && vg.getChildCount() >= 2) {
                candidate = vg;
            }
            cur = vg;
        }
        return candidate;
    }

    private static void renderJoeySearchResults(Activity activity, LinearLayout card,
                                                List<SettingEntry> hits, String query,
                                                int textColor, int subColor, int accentColor) {
        card.removeAllViews();
        float density = activity.getResources().getDisplayMetrics().density;
        if (hits.isEmpty()) {
            TextView empty = new TextView(activity);
            empty.setText(sIndexing
                    ? "Indexing Joey settings\u2026 try again in a moment"
                    : "No settings matching \"" + query + "\"");
            empty.setTextColor(subColor);
            empty.setTextSize(13.5f);
            int pad = Math.round(16 * density);
            empty.setPadding(pad, pad, pad, pad);
            card.addView(empty);
            return;
        }

        for (int i = 0; i < hits.size(); i++) {
            SettingEntry entry = hits.get(i);
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.VERTICAL);
            int hPad = Math.round(16 * density);
            int vPad = Math.round(10 * density);
            row.setPadding(hPad, vPad, hPad, vPad);
            TypedValue bg = new TypedValue();
            if (activity.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, bg, true)) {
                row.setBackgroundResource(bg.resourceId);
            }

            LinearLayout top = new LinearLayout(activity);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            TextView badge = new TextView(activity);
            badge.setText(entry.isMorphe ? "Morphe \u00B7 " + entry.category : entry.category);
            badge.setTextColor(entry.isMorphe ? accentColor : subColor);
            badge.setTextSize(10.5f);
            top.addView(badge);
            row.addView(top);

            TextView title = new TextView(activity);
            title.setText(entry.title);
            title.setTextColor(textColor);
            title.setTextSize(14);
            title.setPadding(0, Math.round(1 * density), 0, 0);
            row.addView(title);

            if (!entry.subtitle.isEmpty()) {
                TextView sub = new TextView(activity);
                sub.setText(entry.subtitle);
                sub.setTextColor(subColor);
                sub.setTextSize(11.5f);
                sub.setMaxLines(2);
                row.addView(sub);
            }

            row.setOnClickListener(v -> {
                hideKeyboard(activity, v);
                if (entry.isMorphe) {
                    MorpheSettings.openAndHighlight(activity, entry.title);
                } else {
                    launchJoeySettingAndHighlight(activity, entry.activityClassName, entry.title);
                }
            });
            card.addView(row);

            if (i < hits.size() - 1) {
                View divider = new View(activity);
                divider.setBackgroundColor((subColor & 0x00FFFFFF) | 0x28000000);
                card.addView(divider, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Math.round(density))));
            }
        }
    }

    private static void launchJoeySettingAndHighlight(Activity activity, String className, String title) {
        if (activity == null || className == null || className.isEmpty()) return;
        try {
            Class<?> target = Class.forName(className);
            Application app = activity.getApplication();
            if (app != null && title != null && !title.isEmpty()) {
                app.registerActivityLifecycleCallbacks(
                        new OneShotHighlightCallbacks(app, className, title));
            }
            activity.startActivity(new Intent(activity, target));
        } catch (Throwable ignored) {
        }
    }

    private static final class OneShotHighlightCallbacks implements Application.ActivityLifecycleCallbacks {
        private final WeakReference<Application> appRef;
        private final String targetClassName;
        private final String targetTitle;
        private final long expiresAtMs;
        private boolean done;

        OneShotHighlightCallbacks(Application app, String targetClassName, String targetTitle) {
            this.appRef = new WeakReference<>(app);
            this.targetClassName = targetClassName;
            this.targetTitle = targetTitle;
            this.expiresAtMs = SystemClock.uptimeMillis() + 10_000L;
        }

        private void unregister() {
            if (done) return;
            done = true;
            Application app = appRef.get();
            if (app != null) {
                try {
                    app.unregisterActivityLifecycleCallbacks(this);
                } catch (Throwable ignored) {
                }
            }
        }

        @Override
        public void onActivityResumed(Activity activity) {
            if (done || SystemClock.uptimeMillis() > expiresAtMs) {
                unregister();
                return;
            }
            if (activity == null || !targetClassName.equals(activity.getClass().getName())) return;
            unregister();
            View decor = activity.getWindow() != null ? activity.getWindow().getDecorView() : null;
            if (decor == null) return;
            decor.postDelayed(() -> scrollAndHighlightByText(activity, decor, targetTitle, 0xFFF0A202), 180L);
        }

        @Override
        public void onActivityCreated(Activity a, Bundle b) {
        }

        @Override
        public void onActivityStarted(Activity a) {
        }

        @Override
        public void onActivityPaused(Activity a) {
        }

        @Override
        public void onActivityStopped(Activity a) {
        }

        @Override
        public void onActivitySaveInstanceState(Activity a, Bundle b) {
        }

        @Override
        public void onActivityDestroyed(Activity a) {
        }
    }

    static void scrollAndHighlightByText(Activity activity, View root, String needle, int accentColor) {
        if (root == null || needle == null || needle.trim().isEmpty()) return;
        String lowerNeedle = needle.trim().toLowerCase(Locale.US);
        TextView match = findMatchingTextView(root, lowerNeedle);
        if (match == null) return;
        View row = match;
        for (int i = 0; i < 3; i++) {
            Object p = row.getParent();
            if (p instanceof ViewGroup && ((ViewGroup) p).getChildCount() <= 4
                    && !(p.getClass().getName().contains("ScrollView"))) {
                row = (View) p;
            } else {
                break;
            }
        }
        scrollAncestorToView(row);
        pulseHighlightRow(row, accentColor);
    }

    private static TextView findMatchingTextView(View view, String lowerNeedle) {
        if (view instanceof TextView) {
            CharSequence cs = ((TextView) view).getText();
            if (cs != null && cs.toString().trim().toLowerCase(Locale.US).equals(lowerNeedle)) {
                return (TextView) view;
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                TextView found = findMatchingTextView(vg.getChildAt(i), lowerNeedle);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void scrollAncestorToView(View target) {
        if (target == null) return;
        View cur = target;
        for (int i = 0; i < 10 && cur != null; i++) {
            Object p = cur.getParent();
            if (!(p instanceof View)) break;
            View pv = (View) p;
            if (pv instanceof ScrollView || pv.getClass().getName().contains("NestedScrollView")) {
                int y = 0;
                View walk = target;
                while (walk != null && walk != pv) {
                    y += walk.getTop();
                    Object wp = walk.getParent();
                    walk = wp instanceof View ? (View) wp : null;
                }
                int scrollY = Math.max(0, y - Math.max(0, pv.getHeight() / 3));
                pv.scrollTo(0, scrollY);
                return;
            }
            cur = pv;
        }
    }

    static void pulseHighlightRow(View row, int accentColor) {
        if (row == null) return;
        try {
            Drawable origBg = row.getBackground();
            int startColor = (accentColor & 0x00FFFFFF) | 0x55000000;
            int endColor = Color.TRANSPARENT;
            ColorDrawable flash = new ColorDrawable(startColor);
            row.setBackground(flash);
            ValueAnimator anim = ValueAnimator.ofObject(new ArgbEvaluator(), startColor, endColor);
            anim.setStartDelay(250L);
            anim.setDuration(900L);
            anim.addUpdateListener(a -> flash.setColor((Integer) a.getAnimatedValue()));
            anim.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(android.animation.Animator animation) {
                    row.setBackground(origBg);
                }
            });
            anim.start();
        } catch (Throwable ignored) {
        }
    }

    private static void hideKeyboard(Activity activity, View v) {
        try {
            InputMethodManager imm = (InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null && v != null) imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
        } catch (Throwable ignored) {
        }
    }

    // endregion
}
