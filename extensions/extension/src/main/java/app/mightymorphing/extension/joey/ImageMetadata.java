package app.mightymorphing.extension.joey;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.View;
import android.view.ViewParent;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.text.NumberFormat;
import java.util.Locale;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Displays a compact metadata pill over single photos, album pages, videos, and GIFs
 * (resolution · duration · file size · format/codec), and opens a full details sheet when tapped.
 * Reads only from Joey's local disk cache, ExoPlayer state, and in-memory telemetry (zero extra
 * network requests).
 */
@SuppressWarnings("unused")
public final class ImageMetadata {
    private static final int TAG_META = 0x4d4f004b;
    private static final int TAG_BADGE = 0x4d4f004c;
    private static final int TAG_EXO_URI = 0x4d4f004d;

    private static volatile ThreadPoolExecutor sWorker;
    private static volatile Class<?> sSsivClass;
    private static Method sGetSWidth;
    private static Method sGetSHeight;
    private static Method sGetAppliedOrientation;

    private static volatile Class<?> sExoCtrlClass;
    private static Field fExoView;
    private static Field fExoPlayer;
    private static Field fExoUri;
    private static Field fExoListeners;
    private static volatile Class<?> sPhotoFragClass;
    private static Field fPhotoFragOrigUrl;
    private static Field fPhotoFragCleanUrl;
    private static volatile Class<?> sExoPlayerClass;
    private static Method mExoDuration;
    private static Method mExoVideoSize;
    private static Method mExoFormatA;
    private static Method mExoFormatD;
    private static volatile Class<?> sVideoSizeClass;
    private static Field fVsWidth;
    private static Field fVsHeight;
    private static Field fVsRotation;
    private static volatile Class<?> sFormatClass;
    private static Field fFmtContainer;
    private static Field fFmtSample;
    private static Field fFmtCodecs;
    private static Field fFmtBitrate;
    private static Field fFmtWidth;
    private static Field fFmtHeight;
    private static Field fFmtFrameRate;
    private static Field fFmtRotation;
    private static Field fFmtChannels;
    private static Field fFmtSampleRate;

    private static volatile int sToolbarId = -1;
    private static volatile int sActionsId = -1;

    private static final Object[][] COMMON_RATIOS = {
            {1.0 / 1.0, "1:1"},
            {4.0 / 3.0, "4:3"},
            {3.0 / 2.0, "3:2"},
            {16.0 / 10.0, "16:10"},
            {16.0 / 9.0, "16:9"},
            {21.0 / 9.0, "21:9"},
            {5.0 / 4.0, "5:4"},
            {4.0 / 5.0, "4:5"},
            {3.0 / 4.0, "3:4"},
            {2.0 / 3.0, "2:3"},
            {10.0 / 16.0, "10:16"},
            {9.0 / 16.0, "9:16"},
            {9.0 / 21.0, "9:21"},
    };

    private ImageMetadata() {
    }

    static final class FormatInfo {
        final String shortName;
        final String detail;

        FormatInfo(String shortName, String detail) {
            this.shortName = shortName;
            this.detail = detail;
        }
    }

    private static final class MetaEntry {
        static final int KIND_IMAGE = 0;
        static final int KIND_GIF = 1;
        static final int KIND_VIDEO = 2;

        final int kind;
        final String url;
        final File cachedFile;
        final FastImageLoader.LoadInfo loadInfo;
        int width;
        int height;
        long fileBytes = -1L;
        boolean fileBytesEstimated;
        FormatInfo format;

        // Video / GIF fields
        long durationMs = -1L;
        float frameRate;
        String videoCodec;
        int videoBitrate = -1;
        String audioCodec;
        int audioBitrate = -1;
        int audioChannels = -1;
        int audioSampleRate = -1;
        String streamType;
        String containerMime;
        String rawVideoMime;
        String rawVideoCodecs;
        String rawAudioMime;
        String rawAudioCodecs;

        MetaEntry(String url, File cachedFile, FastImageLoader.LoadInfo loadInfo) {
            this(KIND_IMAGE, url, cachedFile, loadInfo);
        }

        MetaEntry(int kind, String url, File cachedFile, FastImageLoader.LoadInfo loadInfo) {
            this.kind = kind;
            this.url = url;
            this.cachedFile = cachedFile;
            this.loadInfo = loadInfo;
        }
    }

    /** Hooked in Lja/v$a;.run() right before Uri.fromFile(cachedFile). */
    public static void attach(View ssiv, String url, File cachedFile) {
        if (ssiv == null) return;
        WhatsAppStickers.onViewerStaticOrGifLoaded(ssiv, url, cachedFile);
        Context context = ssiv.getContext();
        if (!MorpheSettings.imageMetadataBadge(context)) return;

        MetaEntry entry = new MetaEntry(url, cachedFile, FastImageLoader.recentLoadInfo(url));
        ssiv.setTag(TAG_META, entry);

        WeakReference<View> ssivRef = new WeakReference<>(ssiv);
        getWorker().execute(() -> {
            long size = -1L;
            FormatInfo fmt = null;
            int w = 0;
            int h = 0;
            if (cachedFile != null && cachedFile.isFile()) {
                try {
                    size = cachedFile.length();
                } catch (Throwable ignored) {
                }
                byte[] head = new byte[64];
                int n = 0;
                try (FileInputStream fis = new FileInputStream(cachedFile)) {
                    while (n < head.length) {
                        int r = fis.read(head, n, head.length - n);
                        if (r <= 0) break;
                        n += r;
                    }
                } catch (Throwable ignored) {
                }
                fmt = detectFormat(head, n, url);
                try {
                    BitmapFactory.Options opts = new BitmapFactory.Options();
                    opts.inJustDecodeBounds = true;
                    BitmapFactory.decodeFile(cachedFile.getAbsolutePath(), opts);
                    if (opts.outWidth > 0 && opts.outHeight > 0) {
                        w = opts.outWidth;
                        h = opts.outHeight;
                    }
                } catch (Throwable ignored) {
                }
            } else {
                fmt = detectFormat(null, 0, url);
            }

            final long finalSize = size;
            final FormatInfo finalFmt = fmt;
            final int finalW = w;
            final int finalH = h;
            View target = ssivRef.get();
            if (target == null) return;
            target.post(() -> {
                View live = ssivRef.get();
                if (live == null || live.getTag(TAG_META) != entry) return;
                entry.fileBytes = finalSize;
                entry.format = finalFmt;
                if (entry.width <= 0 && entry.height <= 0 && finalW > 0 && finalH > 0) {
                    entry.width = finalW;
                    entry.height = finalH;
                }
                renderBadge(live, entry);
            });
        });
    }

    /** Hooked at the start of SubsamplingScaleImageView.onReady(). */
    public static void onImageReady(View ssiv) {
        if (ssiv == null) return;
        if (!MorpheSettings.imageMetadataBadge(ssiv.getContext())) return;
        Object tag = ssiv.getTag(TAG_META);
        if (!(tag instanceof MetaEntry)) return;
        MetaEntry entry = (MetaEntry) tag;
        try {
            ensureSsivMethods(ssiv.getClass());
            int w = (Integer) sGetSWidth.invoke(ssiv);
            int h = (Integer) sGetSHeight.invoke(ssiv);
            int orientation = (Integer) sGetAppliedOrientation.invoke(ssiv);
            if (orientation == 90 || orientation == 270) {
                int tmp = w;
                w = h;
                h = tmp;
            }
            if (w > 0 && h > 0) {
                entry.width = w;
                entry.height = h;
                renderBadge(ssiv, entry);
            }
        } catch (Throwable ignored) {
        }
    }

    /** Hooked in Lzd/c0;.d(ImageView, File) right after ImageView.setImageDrawable(GifDrawable). */
    public static void attachGif(ImageView imageView, File cachedFile) {
        if (imageView == null) return;
        WhatsAppStickers.onViewerStaticOrGifLoaded(imageView, null, cachedFile);
        Context context = imageView.getContext();
        if (!MorpheSettings.imageMetadataBadge(context)) return;
        Activity activity = unwrapActivity(context);
        if (!isViewerActivity(activity)) return;

        int w = 0;
        int h = 0;
        long durationMs = -1L;
        Drawable drawable = imageView.getDrawable();
        if (drawable != null) {
            try {
                int dw = drawable.getIntrinsicWidth();
                int dh = drawable.getIntrinsicHeight();
                if (dw > 0 && dh > 0) {
                    w = dw;
                    h = dh;
                }
            } catch (Throwable ignored) {
            }
            try {
                Method getDur = drawable.getClass().getMethod("getDuration");
                Object durObj = getDur.invoke(drawable);
                if (durObj instanceof Number) {
                    long d = ((Number) durObj).longValue();
                    if (d > 0L) durationMs = d;
                }
            } catch (Throwable ignored) {
            }
        }

        String url = null;
        try {
            if (activity.getIntent() != null) {
                url = activity.getIntent().getStringExtra("url");
            }
        } catch (Throwable ignored) {
        }

        MetaEntry entry = new MetaEntry(MetaEntry.KIND_GIF, url, cachedFile,
                url != null ? FastImageLoader.recentLoadInfo(url) : null);
        entry.width = w;
        entry.height = h;
        entry.durationMs = durationMs;
        entry.format = new FormatInfo("GIF", "GIF");
        imageView.setTag(TAG_META, entry);

        WeakReference<View> ref = new WeakReference<>(imageView);
        getWorker().execute(() -> {
            long size = -1L;
            FormatInfo fmt = new FormatInfo("GIF", "GIF");
            if (cachedFile != null && cachedFile.isFile()) {
                try {
                    size = cachedFile.length();
                } catch (Throwable ignored) {
                }
                byte[] head = new byte[64];
                int n = 0;
                try (FileInputStream fis = new FileInputStream(cachedFile)) {
                    while (n < head.length) {
                        int r = fis.read(head, n, head.length - n);
                        if (r <= 0) break;
                        n += r;
                    }
                } catch (Throwable ignored) {
                }
                FormatInfo detected = detectFormat(head, n, null);
                if (detected != null) fmt = detected;
            }
            final long finalSize = size;
            final FormatInfo finalFmt = fmt;
            View target = ref.get();
            if (target == null) return;
            target.post(() -> {
                View live = ref.get();
                if (live == null || live.getTag(TAG_META) != entry) return;
                entry.fileBytes = finalSize;
                entry.format = finalFmt;
                renderBadge(live, entry);
            });
        });
    }

    /** Hooked at index 0 of Lab/c;.e1(ZLandroid/net/Uri;Z)V. */
    public static void onExoPrepare(Object exoController, Uri uri) {
        if (exoController == null) return;
        try {
            ensureExoFields(exoController.getClass());
            Object viewObj = fExoView.get(exoController);
            if (!(viewObj instanceof View)) return;
            View exoView = (View) viewObj;
            Activity activity = unwrapActivity(exoView.getContext());
            if (!isViewerActivity(activity)) return;
            exoView.setTag(TAG_EXO_URI, uri);
        } catch (Throwable ignored) {
        }
    }

    static final class ExoTrackSnapshot {
        final View exoView;
        final boolean hasAudio;
        final String url;
        final File localFile;

        ExoTrackSnapshot(View exoView, boolean hasAudio, String url, File localFile) {
            this.exoView = exoView;
            this.hasAudio = hasAudio;
            this.url = url;
            this.localFile = localFile;
        }
    }

    /** Inspects an ExoPlayer controller (Lab/c;) independently of the metadata badge toggle. */
    static ExoTrackSnapshot inspectExoController(Object exoController) {
        if (exoController == null) return null;
        try {
            ensureExoFields(exoController.getClass());
            Object viewObj = fExoView.get(exoController);
            if (!(viewObj instanceof View)) return null;
            View exoView = (View) viewObj;
            Activity activity = unwrapActivity(exoView.getContext());
            if (!isViewerActivity(activity)) return null;

            Object player = fExoPlayer.get(exoController);
            if (player == null) return null;
            ensureExoPlayerMethods(player.getClass());

            boolean hasAudio = false;
            for (Method m : new Method[]{mExoFormatA, mExoFormatD}) {
                if (m == null) continue;
                try {
                    Object f = m.invoke(player);
                    if (f == null) continue;
                    ensureFormatFields(f.getClass());
                    String sample = (String) fFmtSample.get(f);
                    if (sample != null && sample.startsWith("audio/")) {
                        hasAudio = true;
                        break;
                    }
                } catch (Throwable ignored) {
                }
            }

            Uri uri = null;
            Object uriObj = fExoUri.get(exoController);
            if (uriObj instanceof Uri) {
                uri = (Uri) uriObj;
            } else {
                Object tagged = exoView.getTag(TAG_EXO_URI);
                if (tagged instanceof Uri) uri = (Uri) tagged;
            }
            String streamUrl = uri != null ? uri.toString() : null;
            String originalUrl = resolveViewerOriginalUrl(exoController, activity);
            File localFile = null;
            if (uri != null && ("file".equalsIgnoreCase(uri.getScheme()) || uri.getScheme() == null)) {
                localFile = resolveLocalMediaFile(uri.getPath());
            }
            String bestUrl = isHttpUrl(originalUrl) ? originalUrl : streamUrl;
            return new ExoTrackSnapshot(exoView, hasAudio, bestUrl, localFile);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Hooked at index 0 of Lab/c;.h0(ZI)V (onPlayerStateChanged). */
    public static void onExoStateChanged(Object exoController, int playbackState) {
        if (exoController == null || playbackState != 3) return; // 3 == Player.STATE_READY
        updateExoMetadata(exoController, null);
    }

    /** Hooked at index 0 of Lab/c;.m(VideoSize)V (onVideoSizeChanged). */
    public static void onExoVideoSize(Object exoController, Object videoSize) {
        if (exoController == null || videoSize == null) return;
        updateExoMetadata(exoController, videoSize);
    }

    private static void updateExoMetadata(Object exoController, Object liveVideoSize) {
        try {
            ensureExoFields(exoController.getClass());
            Object viewObj = fExoView.get(exoController);
            if (!(viewObj instanceof View)) return;
            View exoView = (View) viewObj;
            Context context = exoView.getContext();
            if (!MorpheSettings.imageMetadataBadge(context)) return;
            Activity activity = unwrapActivity(context);
            if (!isViewerActivity(activity)) return;

            Object player = fExoPlayer.get(exoController);
            if (player == null) return;
            ensureExoPlayerMethods(player.getClass());

            Uri uri = null;
            Object uriObj = fExoUri.get(exoController);
            if (uriObj instanceof Uri) {
                uri = (Uri) uriObj;
            } else {
                Object tagged = exoView.getTag(TAG_EXO_URI);
                if (tagged instanceof Uri) uri = (Uri) tagged;
            }
            String streamUrl = uri != null ? uri.toString() : null;
            String originalUrl = resolveViewerOriginalUrl(exoController, activity);

            long durationMs = -1L;
            try {
                Object dObj = mExoDuration.invoke(player);
                if (dObj instanceof Number) {
                    long d = ((Number) dObj).longValue();
                    // Player.TIME_UNSET == Long.MIN_VALUE + 1
                    if (d > 0L && d < 86_400_000L * 30L) durationMs = d;
                }
            } catch (Throwable ignored) {
            }

            int width = 0;
            int height = 0;
            Object vs = liveVideoSize;
            if (vs == null) {
                try {
                    vs = mExoVideoSize.invoke(player);
                } catch (Throwable ignored) {
                }
            }
            if (vs != null) {
                try {
                    ensureVideoSizeFields(vs.getClass());
                    int vw = fVsWidth.getInt(vs);
                    int vh = fVsHeight.getInt(vs);
                    int rot = fVsRotation.getInt(vs);
                    if (rot == 90 || rot == 270) {
                        int tmp = vw;
                        vw = vh;
                        vh = tmp;
                    }
                    if (vw > 0 && vh > 0) {
                        width = vw;
                        height = vh;
                    }
                } catch (Throwable ignored) {
                }
            }

            Object fmt1 = null;
            Object fmt2 = null;
            try {
                fmt1 = mExoFormatA.invoke(player);
            } catch (Throwable ignored) {
            }
            try {
                fmt2 = mExoFormatD.invoke(player);
            } catch (Throwable ignored) {
            }

            Object videoFmt = null;
            Object audioFmt = null;
            for (Object f : new Object[]{fmt1, fmt2}) {
                if (f == null) continue;
                ensureFormatFields(f.getClass());
                String sample = (String) fFmtSample.get(f);
                if (sample != null && sample.startsWith("video/")) {
                    if (videoFmt == null) videoFmt = f;
                } else if (sample != null && sample.startsWith("audio/")) {
                    if (audioFmt == null) audioFmt = f;
                }
            }

            float fps = 0f;
            int vBitrate = -1;
            String vSample = null;
            String vCodecs = null;
            String containerMime = null;
            if (videoFmt != null) {
                vSample = (String) fFmtSample.get(videoFmt);
                vCodecs = (String) fFmtCodecs.get(videoFmt);
                containerMime = (String) fFmtContainer.get(videoFmt);
                vBitrate = fFmtBitrate.getInt(videoFmt);
                fps = fFmtFrameRate.getFloat(videoFmt);
                if (width <= 0 || height <= 0) {
                    int fw = fFmtWidth.getInt(videoFmt);
                    int fh = fFmtHeight.getInt(videoFmt);
                    int frot = fFmtRotation.getInt(videoFmt);
                    if (frot == 90 || frot == 270) {
                        int tmp = fw;
                        fw = fh;
                        fh = tmp;
                    }
                    if (fw > 0 && fh > 0) {
                        width = fw;
                        height = fh;
                    }
                }
            }

            int aBitrate = -1;
            int aChannels = -1;
            int aSampleRate = -1;
            String aSample = null;
            String aCodecs = null;
            if (audioFmt != null) {
                aSample = (String) fFmtSample.get(audioFmt);
                aCodecs = (String) fFmtCodecs.get(audioFmt);
                aBitrate = fFmtBitrate.getInt(audioFmt);
                aChannels = fFmtChannels.getInt(audioFmt);
                aSampleRate = fFmtSampleRate.getInt(audioFmt);
                if (containerMime == null) {
                    containerMime = (String) fFmtContainer.get(audioFmt);
                }
            }

            boolean hasAudioTrack = audioFmt != null;
            boolean isGif = isExoGif(hasAudioTrack, originalUrl, streamUrl);

            File localFile = null;
            long fileBytes = -1L;
            boolean estimated = false;
            if (uri != null && ("file".equalsIgnoreCase(uri.getScheme()) || uri.getScheme() == null)) {
                localFile = resolveLocalMediaFile(uri.getPath());
                if (localFile != null) {
                    long len = localFile.length();
                    if (len > 0L) fileBytes = len;
                }
            }
            if (fileBytes < 0L && durationMs > 0L) {
                long totalBitrate = (vBitrate > 0 ? (long) vBitrate : 0L)
                        + (aBitrate > 0 ? (long) aBitrate : 0L);
                if (totalBitrate > 0L) {
                    fileBytes = (totalBitrate * durationMs) / 8000L;
                    estimated = true;
                }
            }

            String url;
            if (isHttpUrl(originalUrl)
                    && (!isHttpUrl(streamUrl) || (isGif && isGifLikeUrl(originalUrl) && !isGifLikeUrl(streamUrl)))) {
                url = originalUrl;
            } else {
                url = isHttpUrl(streamUrl) ? streamUrl : (originalUrl != null ? originalUrl : streamUrl);
            }

            String vCodecLabel = formatVideoCodec(vSample, vCodecs);
            String aCodecLabel = formatAudioCodec(aSample, aCodecs);
            String streamType = detectStreamType(isHttpUrl(streamUrl) ? streamUrl : url, containerMime, isGif);
            String shortTag = isGif ? "GIF" : (vCodecLabel != null && !vCodecLabel.isEmpty() ? vCodecLabel : streamType);

            MetaEntry entry = new MetaEntry(isGif ? MetaEntry.KIND_GIF : MetaEntry.KIND_VIDEO,
                    url, localFile, null);
            entry.width = width;
            entry.height = height;
            entry.durationMs = durationMs;
            entry.frameRate = fps > 0f && !Float.isNaN(fps) && !Float.isInfinite(fps) ? fps : 0f;
            entry.fileBytes = fileBytes;
            entry.fileBytesEstimated = estimated;
            entry.format = new FormatInfo(shortTag, streamType);
            entry.videoCodec = vCodecLabel;
            entry.videoBitrate = vBitrate > 0 ? vBitrate : -1;
            entry.audioCodec = aCodecLabel;
            entry.audioBitrate = aBitrate > 0 ? aBitrate : -1;
            entry.audioChannels = aChannels > 0 ? aChannels : -1;
            entry.audioSampleRate = aSampleRate > 0 ? aSampleRate : -1;
            entry.streamType = streamType;
            entry.containerMime = containerMime;
            entry.rawVideoMime = vSample;
            entry.rawVideoCodecs = vCodecs;
            entry.rawAudioMime = aSample;
            entry.rawAudioCodecs = aCodecs;

            exoView.setTag(TAG_META, entry);
            renderBadge(exoView, entry);
        } catch (Throwable ignored) {
        }
    }

    static View badgeOf(View page) {
        if (page == null) return null;
        Object tag = page.getTag(TAG_BADGE);
        return tag instanceof View ? (View) tag : null;
    }

    static void positionBadge(Activity activity, View page, View badge, boolean isAlbum) {
        positionBadge(activity, page, badge, isAlbum, null);
    }

    static void positionBadge(Activity activity, View page, View badge, boolean isAlbum, View backButton) {
        if (activity == null || page == null || badge == null) return;
        if (!(badge.getLayoutParams() instanceof FrameLayout.LayoutParams)) return;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) badge.getLayoutParams();

        int topInset = topSafeInset(activity, page);
        boolean besideBack = !isAlbum && backButton != null && backButton.getVisibility() == View.VISIBLE;
        int leftMargin = dp(activity, besideBack ? 66 : (isAlbum ? 16 : 14));

        int topMargin;
        if (besideBack) {
            topMargin = topInset + dp(activity, 17);
        } else {
            int toolbarBottomInPage = -1;
            int tId = toolbarId(activity);
            if (tId != 0) {
                View toolbar = activity.findViewById(tId);
                if (toolbar != null && toolbar.isAttachedToWindow()
                        && toolbar.getVisibility() == View.VISIBLE && toolbar.getHeight() > 0) {
                    int[] tLoc = new int[2];
                    int[] pLoc = new int[2];
                    toolbar.getLocationInWindow(tLoc);
                    page.getLocationInWindow(pLoc);
                    int bottom = (tLoc[1] + toolbar.getHeight()) - pLoc[1];
                    if (bottom > 0) toolbarBottomInPage = bottom;
                }
            }
            if (isAlbum) {
                topMargin = Math.max(topInset + dp(activity, 8),
                        toolbarBottomInPage > 0 ? toolbarBottomInPage + dp(activity, 4) : 0);
            } else {
                topMargin = toolbarBottomInPage > 0
                        ? toolbarBottomInPage + dp(activity, 8)
                        : topInset + dp(activity, 10);
            }
        }

        if (lp.gravity != (Gravity.TOP | Gravity.START)
                || lp.leftMargin != leftMargin
                || lp.topMargin != topMargin) {
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.leftMargin = leftMargin;
            lp.topMargin = topMargin;
            badge.setLayoutParams(lp);
        }
    }

    private static FrameLayout findViewerPage(View mediaView, Activity activity) {
        int aId = actionsId(activity);
        if (aId != 0) {
            ViewParent cur = mediaView.getParent();
            for (int i = 0; i < 8 && cur instanceof View; i++) {
                View v = (View) cur;
                if (v instanceof FrameLayout && v.findViewById(aId) != null) {
                    return (FrameLayout) v;
                }
                cur = cur.getParent();
            }
        }
        return mediaView.getParent() instanceof FrameLayout ? (FrameLayout) mediaView.getParent() : null;
    }

    private static void renderBadge(View mediaView, MetaEntry entry) {
        Activity activity = unwrapActivity(mediaView.getContext());
        if (activity == null || activity.isFinishing()) return;
        FrameLayout page = findViewerPage(mediaView, activity);
        if (page == null) return;

        String formatShort = entry.format != null ? entry.format.shortName : null;
        String text = (entry.kind == MetaEntry.KIND_VIDEO || entry.kind == MetaEntry.KIND_GIF)
                ? formatVideoBadgeText(entry.width, entry.height, entry.durationMs,
                        entry.fileBytes, entry.fileBytesEstimated, formatShort)
                : formatBadgeText(entry.width, entry.height, entry.fileBytes, formatShort);
        TextView badge = badgeOf(page) instanceof TextView ? (TextView) badgeOf(page) : null;
        if (text.isEmpty()) {
            if (badge != null) badge.setVisibility(View.GONE);
            return;
        }

        boolean isAlbum = isAlbumActivity(activity);
        if (badge == null) {
            badge = new TextView(activity);
            badge.setSingleLine(true);
            badge.setEllipsize(TextUtils.TruncateAt.END);
            badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            badge.setTextColor(0xF0FFFFFF);
            badge.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0x8C000000);
            bg.setStroke(Math.max(1, dp(activity, 1)), 0x2EFFFFFF);
            bg.setCornerRadius(dp(activity, 13));
            badge.setBackground(bg);
            int padH = dp(activity, 10);
            int padV = dp(activity, 4);
            badge.setPadding(padH, padV, padH, padV);
            badge.setClickable(true);
            badge.setFocusable(true);

            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.START);
            lp.rightMargin = dp(activity, 16);
            page.addView(badge, lp);
            page.setTag(TAG_BADGE, badge);

            // Match ViewerDock's current state immediately (respects Hide controls on open).
            int aId = actionsId(activity);
            if (aId != 0) {
                View actions = page.findViewById(aId);
                if (actions != null && actions.getAlpha() == 0f) {
                    badge.setAlpha(0f);
                    badge.setEnabled(false);
                    badge.setClickable(false);
                }
            }
        }

        badge.setContentDescription(entry.kind == MetaEntry.KIND_VIDEO ? "Video details"
                : (entry.kind == MetaEntry.KIND_GIF ? "GIF details" : "Image details"));
        badge.setText(text);
        if (badge.getVisibility() != View.VISIBLE) badge.setVisibility(View.VISIBLE);
        badge.setOnClickListener(v -> showDetailsDialog(activity, entry));
        positionBadge(activity, page, badge, isAlbum, ViewerDock.backButton(activity));
    }

    private static void showDetailsDialog(Activity activity, MetaEntry entry) {
        if (activity == null || activity.isFinishing()) return;
        if (Build.VERSION.SDK_INT >= 17 && activity.isDestroyed()) return;
        try {
            String title = entry.kind == MetaEntry.KIND_VIDEO ? "Video details"
                    : (entry.kind == MetaEntry.KIND_GIF ? "GIF details" : "Image details");
            LinearLayout page = MorpheDialog.page(activity, title, null);
            LinearLayout list = new LinearLayout(activity);
            list.setOrientation(LinearLayout.VERTICAL);
            int padTop = dp(activity, 6);
            list.setPadding(0, padTop, 0, dp(activity, 4));

            if (entry.kind == MetaEntry.KIND_IMAGE) {
                String res = formatResolutionDetail(entry.width, entry.height);
                if (!res.isEmpty()) addDetailRow(list, activity, "Resolution", res, false);

                String size = formatSizeDetail(entry.fileBytes);
                if (!size.isEmpty()) addDetailRow(list, activity, "File size", size, false);

                if (entry.format != null && entry.format.detail != null && !entry.format.detail.isEmpty()) {
                    addDetailRow(list, activity, "Format", entry.format.detail, false);
                }

                addDetailRow(list, activity, "Transfer", formatTransfer(entry.loadInfo), false);
            } else {
                String res = formatVideoResolutionDetail(entry.width, entry.height);
                if (!res.isEmpty()) addDetailRow(list, activity, "Resolution", res, false);

                String dur = formatDuration(entry.durationMs);
                if (!dur.isEmpty()) addDetailRow(list, activity, "Duration", dur, false);

                if (entry.kind == MetaEntry.KIND_VIDEO) {
                    String fps = formatFps(entry.frameRate);
                    if (!fps.isEmpty()) addDetailRow(list, activity, "Frame rate", fps, false);

                    String videoStream = formatVideoStreamDetail(entry);
                    if (!videoStream.isEmpty()) addDetailRow(list, activity, "Video stream", videoStream, false);

                    String audioStream = formatAudioStreamDetail(entry);
                    addDetailRow(list, activity, "Audio stream",
                            audioStream.isEmpty() ? "None (muted)" : audioStream, false);
                }

                if (entry.fileBytes > 0L) {
                    String size = formatSizeDetail(entry.fileBytes);
                    if (entry.fileBytesEstimated) size = "~" + size + " (estimated)";
                    addDetailRow(list, activity, "File size", size, false);
                }

                if (entry.kind == MetaEntry.KIND_GIF && entry.cachedFile != null) {
                    if (entry.format != null && entry.format.detail != null && !entry.format.detail.isEmpty()) {
                        addDetailRow(list, activity, "Format", entry.format.detail, false);
                    }
                    addDetailRow(list, activity, "Transfer", formatTransfer(entry.loadInfo), false);
                } else if (entry.streamType != null && !entry.streamType.isEmpty()) {
                    addDetailRow(list, activity, "Stream / Container", entry.streamType, false);
                }
            }

            String source = formatSource(entry.url);
            if (!source.isEmpty()) addDetailRow(list, activity, "Source", source, false);

            if (entry.url != null && !entry.url.trim().isEmpty()) {
                TextView urlVal = addDetailRow(list, activity, "URL", entry.url.trim(), true);
                if (urlVal != null) {
                    urlVal.setMaxLines(3);
                    urlVal.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                }
            }

            if (entry.kind == MetaEntry.KIND_IMAGE) {
                appendExifSection(list, activity, entry.cachedFile);
            }

            page.addView(MorpheDialog.scroller(activity, list));

            AlertDialog[] holder = new AlertDialog[1];
            boolean canExportSticker = WhatsAppStickers.isEnabled(activity)
                    && (entry.kind == MetaEntry.KIND_IMAGE
                    || entry.kind == MetaEntry.KIND_GIF
                    || (entry.kind == MetaEntry.KIND_VIDEO
                    && (entry.audioCodec == null || entry.audioCodec.isEmpty())));
            if (canExportSticker) {
                float density = activity.getResources().getDisplayMetrics().density;
                TextView stickerBtn = MorpheDialog.action(activity, "Add as WhatsApp sticker", MorpheDialog.GOLD);
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                slp.topMargin = Math.round(10 * density);
                stickerBtn.setLayoutParams(slp);
                stickerBtn.setOnClickListener(v -> {
                    if (holder[0] != null) holder[0].dismiss();
                    WhatsAppStickers.exportMedia(activity, entry.url, entry.cachedFile, null);
                });
                page.addView(stickerBtn);
            }

            TextView close = MorpheDialog.action(activity, "Close", canExportSticker ? MorpheDialog.SUB : MorpheDialog.GOLD);
            close.setOnClickListener(v -> {
                if (holder[0] != null) holder[0].dismiss();
            });

            if (entry.url != null && !entry.url.trim().isEmpty()) {
                TextView copy = MorpheDialog.action(activity, "Copy URL", MorpheDialog.SUB);
                copy.setOnClickListener(v -> {
                    try {
                        ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null) {
                            cm.setPrimaryClip(ClipData.newPlainText("Media URL", entry.url.trim()));
                            Toast.makeText(activity, "URL copied", Toast.LENGTH_SHORT).show();
                        }
                    } catch (Throwable ignored) {
                    }
                    if (holder[0] != null) holder[0].dismiss();
                });
                page.addView(MorpheDialog.actions(activity, copy, close));
            } else {
                page.addView(MorpheDialog.actions(activity, close));
            }

            holder[0] = MorpheDialog.show(activity, page);
        } catch (Throwable ignored) {
        }
    }

    private static String formatVideoStreamDetail(MetaEntry entry) {
        StringBuilder sb = new StringBuilder();
        if (entry.videoCodec != null && !entry.videoCodec.isEmpty()) sb.append(entry.videoCodec);
        if (entry.rawVideoCodecs != null && !entry.rawVideoCodecs.trim().isEmpty()
                && !entry.rawVideoCodecs.trim().equalsIgnoreCase(entry.videoCodec)) {
            if (sb.length() > 0) sb.append(" (").append(entry.rawVideoCodecs.trim()).append(')');
            else sb.append(entry.rawVideoCodecs.trim());
        }
        String br = formatBitrate(entry.videoBitrate);
        if (!br.isEmpty()) {
            if (sb.length() > 0) sb.append(" \u00B7 ");
            sb.append(br);
        }
        return sb.toString();
    }

    private static String formatAudioStreamDetail(MetaEntry entry) {
        if ((entry.audioCodec == null || entry.audioCodec.isEmpty())
                && entry.audioBitrate <= 0 && entry.audioChannels <= 0 && entry.audioSampleRate <= 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        if (entry.audioCodec != null && !entry.audioCodec.isEmpty()) sb.append(entry.audioCodec);
        String ch = formatChannelCount(entry.audioChannels);
        if (!ch.isEmpty()) {
            if (sb.length() > 0) sb.append(" \u00B7 ");
            sb.append(ch);
        }
        String sr = formatSampleRate(entry.audioSampleRate);
        if (!sr.isEmpty()) {
            if (sb.length() > 0) sb.append(" \u00B7 ");
            sb.append(sr);
        }
        String br = formatBitrate(entry.audioBitrate);
        if (!br.isEmpty()) {
            if (sb.length() > 0) sb.append(" \u00B7 ");
            sb.append(br);
        }
        return sb.toString();
    }

    private static TextView addDetailRow(LinearLayout parent, Activity activity,
                                         String label, String value, boolean selectable) {
        if (value == null || value.trim().isEmpty()) return null;
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(0, dp(activity, 6), 0, dp(activity, 6));

        TextView labelView = new TextView(activity);
        labelView.setText(label);
        labelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        labelView.setTextColor(MorpheDialog.sub(activity));
        row.addView(labelView);

        TextView valueView = new TextView(activity);
        valueView.setText(value);
        valueView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        valueView.setTextColor(MorpheDialog.text(activity));
        valueView.setPadding(0, dp(activity, 1), 0, 0);
        if (selectable) valueView.setTextIsSelectable(true);
        row.addView(valueView);

        parent.addView(row);
        return valueView;
    }

    private static void appendExifSection(LinearLayout parent, Activity activity, File file) {
        if (file == null || !file.isFile()) return;
        try {
            ExifInterface exif = new ExifInterface(file.getAbsolutePath());
            String make = cleanExif(exif.getAttribute(ExifInterface.TAG_MAKE));
            String model = cleanExif(exif.getAttribute(ExifInterface.TAG_MODEL));
            String camera = dedupeCameraName(make, model);
            String iso = cleanExif(exif.getAttribute(ExifInterface.TAG_ISO_SPEED_RATINGS));
            if (iso == null) iso = cleanExif(exif.getAttribute("PhotographicSensitivity"));
            String exposure = formatExposureSummary(
                    cleanExif(exif.getAttribute(ExifInterface.TAG_FOCAL_LENGTH)),
                    cleanExif(exif.getAttribute(ExifInterface.TAG_F_NUMBER)),
                    cleanExif(exif.getAttribute(ExifInterface.TAG_EXPOSURE_TIME)),
                    iso);
            String date = cleanExif(exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL));
            if (date == null) date = cleanExif(exif.getAttribute(ExifInterface.TAG_DATETIME));
            String software = cleanExif(exif.getAttribute(ExifInterface.TAG_SOFTWARE));

            if (camera == null && exposure == null && date == null && software == null) return;

            parent.addView(MorpheDialog.section(activity, "EXIF", MorpheDialog.accent(activity)));
            if (camera != null) addDetailRow(parent, activity, "Camera", camera, false);
            if (exposure != null) addDetailRow(parent, activity, "Exposure", exposure, false);
            if (date != null) addDetailRow(parent, activity, "Date taken", date, false);
            if (software != null) addDetailRow(parent, activity, "Software", software, false);
        } catch (Throwable ignored) {
        }
    }

    private static String cleanExif(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static ThreadPoolExecutor getWorker() {
        ThreadPoolExecutor exec = sWorker;
        if (exec != null) return exec;
        synchronized (ImageMetadata.class) {
            exec = sWorker;
            if (exec != null) return exec;
            ThreadFactory factory = r -> {
                Thread t = new Thread(r, "morphe-img-meta");
                t.setDaemon(true);
                t.setPriority(4);
                return t;
            };
            exec = new ThreadPoolExecutor(
                    1, 1, 10L, TimeUnit.SECONDS,
                    new LinkedBlockingQueue<>(), factory);
            exec.allowCoreThreadTimeOut(true);
            sWorker = exec;
            return exec;
        }
    }

    private static void ensureSsivMethods(Class<?> type) throws NoSuchMethodException {
        if (sSsivClass == type) return;
        synchronized (ImageMetadata.class) {
            if (sSsivClass == type) return;
            Method getW = type.getMethod("getSWidth");
            Method getH = type.getMethod("getSHeight");
            Method getOri = type.getMethod("getAppliedOrientation");
            sGetSWidth = getW;
            sGetSHeight = getH;
            sGetAppliedOrientation = getOri;
            sSsivClass = type;
        }
    }

    private static Field declaredField(Class<?> type, String name) throws NoSuchFieldException {
        Field f = type.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private static void ensureExoFields(Class<?> type) throws NoSuchFieldException {
        if (sExoCtrlClass == type) return;
        synchronized (ImageMetadata.class) {
            if (sExoCtrlClass == type) return;
            fExoView = declaredField(type, "i");
            fExoPlayer = declaredField(type, "j");
            fExoUri = declaredField(type, "E");
            fExoListeners = declaredField(type, "B");
            sExoCtrlClass = type;
        }
    }

    private static void ensurePhotoFragFields(Class<?> type) throws NoSuchFieldException {
        if (sPhotoFragClass == type) return;
        synchronized (ImageMetadata.class) {
            if (sPhotoFragClass == type) return;
            fPhotoFragOrigUrl = declaredField(type, "C");
            fPhotoFragCleanUrl = declaredField(type, "A");
            sPhotoFragClass = type;
        }
    }

    private static String resolveViewerOriginalUrl(Object exoController, Activity activity) {
        try {
            Object listeners = fExoListeners.get(exoController);
            if (listeners instanceof Iterable<?>) {
                for (Object item : (Iterable<?>) listeners) {
                    if (item == null) continue;
                    if ("ja.v".equals(item.getClass().getName())) {
                        ensurePhotoFragFields(item.getClass());
                        Object origObj = fPhotoFragOrigUrl.get(item);
                        if (origObj instanceof String && isHttpUrl((String) origObj)) {
                            return (String) origObj;
                        }
                        Object cleanObj = fPhotoFragCleanUrl.get(item);
                        if (cleanObj instanceof String && isHttpUrl((String) cleanObj)) {
                            return (String) cleanObj;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            if (activity != null && !isAlbumActivity(activity) && activity.getIntent() != null) {
                String intentUrl = activity.getIntent().getStringExtra("url");
                if (isHttpUrl(intentUrl)) return intentUrl;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void ensureExoPlayerMethods(Class<?> type) throws NoSuchMethodException {
        if (sExoPlayerClass == type) return;
        synchronized (ImageMetadata.class) {
            if (sExoPlayerClass == type) return;
            mExoDuration = type.getMethod("getDuration");
            mExoVideoSize = type.getMethod("L");
            mExoFormatA = type.getMethod("a");
            mExoFormatD = type.getMethod("d");
            sExoPlayerClass = type;
        }
    }

    private static void ensureVideoSizeFields(Class<?> type) throws NoSuchFieldException {
        if (sVideoSizeClass == type) return;
        synchronized (ImageMetadata.class) {
            if (sVideoSizeClass == type) return;
            fVsWidth = declaredField(type, "b");
            fVsHeight = declaredField(type, "c");
            fVsRotation = declaredField(type, "d");
            sVideoSizeClass = type;
        }
    }

    private static void ensureFormatFields(Class<?> type) throws NoSuchFieldException {
        if (sFormatClass == type) return;
        synchronized (ImageMetadata.class) {
            if (sFormatClass == type) return;
            fFmtContainer = declaredField(type, "l");
            fFmtSample = declaredField(type, "m");
            fFmtCodecs = declaredField(type, "j");
            fFmtBitrate = declaredField(type, "i");
            fFmtWidth = declaredField(type, "r");
            fFmtHeight = declaredField(type, "s");
            fFmtFrameRate = declaredField(type, "t");
            fFmtRotation = declaredField(type, "u");
            fFmtChannels = declaredField(type, "z");
            fFmtSampleRate = declaredField(type, "A");
            sFormatClass = type;
        }
    }

    private static int toolbarId(Context context) {
        int id = sToolbarId;
        if (id >= 0) return id;
        id = context.getResources().getIdentifier("toolbar", "id", context.getPackageName());
        sToolbarId = id;
        return id;
    }

    private static int actionsId(Context context) {
        int id = sActionsId;
        if (id >= 0) return id;
        id = context.getResources().getIdentifier("media_viewer_controls_container", "id", context.getPackageName());
        sActionsId = id;
        return id;
    }

    private static int topSafeInset(Activity activity, View page) {
        int inset = 0;
        int bar = activity.getResources().getIdentifier("status_bar_height", "dimen", "android");
        if (bar > 0) inset = activity.getResources().getDimensionPixelSize(bar);
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                WindowInsets wi = page.getRootWindowInsets();
                if (wi != null) {
                    DisplayCutout cutout = wi.getDisplayCutout();
                    if (cutout != null && cutout.getSafeInsetTop() > inset) {
                        inset = cutout.getSafeInsetTop();
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return inset;
    }

    static boolean isViewerActivity(Activity activity) {
        if (activity == null) return false;
        for (Class<?> type = activity.getClass(); type != null; type = type.getSuperclass()) {
            String name = type.getName();
            if (name.endsWith(".PhotoViewer") || name.endsWith(".BaseAlbumActivity")) return true;
        }
        return false;
    }

    private static boolean isAlbumActivity(Activity activity) {
        for (Class<?> type = activity.getClass(); type != null; type = type.getSuperclass()) {
            if (type.getName().endsWith(".BaseAlbumActivity")) return true;
        }
        return false;
    }

    static final class ViewerMediaInfo {
        final int kind;
        final boolean hasAudio;
        final String url;
        final File localFile;

        ViewerMediaInfo(int kind, boolean hasAudio, String url, File localFile) {
            this.kind = kind;
            this.hasAudio = hasAudio;
            this.url = url;
            this.localFile = localFile;
        }
    }

    /** Fast bounded in-memory decor scan returning metadata already attached by ImageMetadata. */
    static ViewerMediaInfo inspectViewerMedia(Activity activity) {
        if (activity == null || activity.getWindow() == null) return null;
        try {
            View root = activity.getWindow().getDecorView();
            if (root == null) return null;
            java.util.ArrayDeque<View> stack = new java.util.ArrayDeque<>();
            stack.push(root);
            int visited = 0;
            ViewerMediaInfo fallback = null;
            while (!stack.isEmpty() && visited < 64) {
                View v = stack.pop();
                visited++;
                Object metaTag = v.getTag(TAG_META);
                if (metaTag instanceof MetaEntry) {
                    MetaEntry e = (MetaEntry) metaTag;
                    boolean hasAudio = e.audioCodec != null && !e.audioCodec.isEmpty();
                    return new ViewerMediaInfo(e.kind, hasAudio, e.url, e.cachedFile);
                }
                if (fallback == null) {
                    Object uriTag = v.getTag(TAG_EXO_URI);
                    if (uriTag instanceof Uri) {
                        Uri u = (Uri) uriTag;
                        File local = ("file".equalsIgnoreCase(u.getScheme()) || u.getScheme() == null)
                                ? resolveLocalMediaFile(u.getPath()) : null;
                        fallback = new ViewerMediaInfo(MetaEntry.KIND_VIDEO, false, u.toString(), local);
                    }
                }
                if (v instanceof android.view.ViewGroup) {
                    android.view.ViewGroup vg = (android.view.ViewGroup) v;
                    int count = vg.getChildCount();
                    for (int i = 0; i < count && stack.size() < 64; i++) {
                        View child = vg.getChildAt(i);
                        if (child != null) stack.push(child);
                    }
                }
            }
            return fallback;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static Activity unwrapActivity(Context context) {
        Context cur = context;
        for (int i = 0; i < 8 && cur != null; i++) {
            if (cur instanceof Activity) return (Activity) cur;
            if (cur instanceof ContextWrapper) cur = ((ContextWrapper) cur).getBaseContext();
            else break;
        }
        return null;
    }

    private static int dp(Context context, float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    // =========================================================================
    // Pure-Java Format Detection & Formatters (unit-testable on host JVM)
    // =========================================================================

    static FormatInfo detectFormat(byte[] head, int len, String url) {
        if (head != null && len >= 2) {
            // JPEG: FF D8
            if ((head[0] & 0xFF) == 0xFF && (head[1] & 0xFF) == 0xD8) {
                return new FormatInfo("JPEG", "JPEG");
            }
            // PNG: 89 50 4E 47 0D 0A 1A 0A + IHDR
            if (len >= 8
                    && (head[0] & 0xFF) == 0x89 && head[1] == 'P' && head[2] == 'N' && head[3] == 'G'
                    && (head[4] & 0xFF) == 0x0D && (head[5] & 0xFF) == 0x0A
                    && (head[6] & 0xFF) == 0x1A && (head[7] & 0xFF) == 0x0A) {
                String detail = "PNG";
                if (len >= 26 && head[12] == 'I' && head[13] == 'H' && head[14] == 'D' && head[15] == 'R') {
                    int bitDepth = head[24] & 0xFF;
                    int colorType = head[25] & 0xFF;
                    String colorDesc = pngColorType(colorType);
                    if (colorDesc != null && bitDepth > 0) {
                        detail = "PNG (" + bitDepth + "-bit " + colorDesc + ")";
                    }
                }
                return new FormatInfo("PNG", detail);
            }
            // GIF: GIF87a / GIF89a
            if (len >= 6 && head[0] == 'G' && head[1] == 'I' && head[2] == 'F'
                    && head[3] == '8' && (head[4] == '7' || head[4] == '9') && head[5] == 'a') {
                String ver = (head[4] == '9') ? "GIF89a" : "GIF87a";
                return new FormatInfo("GIF", "GIF (" + ver + ")");
            }
            // WebP: RIFF....WEBP + chunk type
            if (len >= 12
                    && head[0] == 'R' && head[1] == 'I' && head[2] == 'F' && head[3] == 'F'
                    && head[8] == 'W' && head[9] == 'E' && head[10] == 'B' && head[11] == 'P') {
                String detail = "WebP";
                if (len >= 16 && head[12] == 'V' && head[13] == 'P' && head[14] == '8') {
                    if (head[15] == 'L') detail = "WebP (Lossless)";
                    else if (head[15] == ' ') detail = "WebP (Lossy)";
                    else if (head[15] == 'X') detail = "WebP (Extended)";
                }
                return new FormatInfo("WebP", detail);
            }
            // ISO BMFF (AVIF / HEIC / HEIF): ....ftyp<brand>
            if (len >= 12 && head[4] == 'f' && head[5] == 't' && head[6] == 'y' && head[7] == 'p') {
                String brand = new String(head, 8, 4, StandardCharsets.US_ASCII).toLowerCase(Locale.US);
                if ("avif".equals(brand) || "avis".equals(brand)) {
                    return new FormatInfo("AVIF", "AVIF");
                }
                if ("heic".equals(brand) || "heix".equals(brand) || "hevc".equals(brand) || "hevx".equals(brand)) {
                    return new FormatInfo("HEIC", "HEIC");
                }
                if ("mif1".equals(brand) || "msf1".equals(brand) || "heif".equals(brand)) {
                    return new FormatInfo("HEIF", "HEIF");
                }
            }
            // BMP: BM
            if (head[0] == 'B' && head[1] == 'M') {
                return new FormatInfo("BMP", "BMP");
            }
            // TIFF: II*\0 or MM\0*
            if (len >= 4
                    && ((head[0] == 'I' && head[1] == 'I' && (head[2] & 0xFF) == 42 && head[3] == 0)
                    || (head[0] == 'M' && head[1] == 'M' && head[2] == 0 && (head[3] & 0xFF) == 42))) {
                return new FormatInfo("TIFF", "TIFF");
            }
        }
        return detectFormatFromUrl(url);
    }

    private static String pngColorType(int colorType) {
        switch (colorType) {
            case 0: return "Gray";
            case 2: return "RGB";
            case 3: return "Indexed";
            case 4: return "Gray+Alpha";
            case 6: return "RGBA";
            default: return null;
        }
    }

    private static FormatInfo detectFormatFromUrl(String url) {
        if (url == null || url.isEmpty()) return null;
        try {
            String path = url;
            int q = path.indexOf('?');
            if (q >= 0) path = path.substring(0, q);
            int hash = path.indexOf('#');
            if (hash >= 0) path = path.substring(0, hash);
            int dot = path.lastIndexOf('.');
            if (dot < 0 || dot == path.length() - 1) return null;
            String ext = path.substring(dot + 1).toLowerCase(Locale.US);
            switch (ext) {
                case "jpg":
                case "jpeg":
                    return new FormatInfo("JPEG", "JPEG");
                case "png":
                    return new FormatInfo("PNG", "PNG");
                case "webp":
                    return new FormatInfo("WebP", "WebP");
                case "gif":
                    return new FormatInfo("GIF", "GIF");
                case "avif":
                    return new FormatInfo("AVIF", "AVIF");
                case "heic":
                    return new FormatInfo("HEIC", "HEIC");
                case "heif":
                    return new FormatInfo("HEIF", "HEIF");
                case "bmp":
                    return new FormatInfo("BMP", "BMP");
                case "tif":
                case "tiff":
                    return new FormatInfo("TIFF", "TIFF");
                default:
                    return null;
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    static String formatBytes(long bytes) {
        if (bytes < 0L) return "";
        if (bytes < 1024L) return bytes + " B";
        if (bytes < 1024L * 1024L) {
            double kb = bytes / 1024.0;
            return kb >= 100.0
                    ? String.format(Locale.US, "%.0f KB", kb)
                    : String.format(Locale.US, "%.1f KB", kb);
        }
        double mb = bytes / (1024.0 * 1024.0);
        return String.format(Locale.US, "%.2f MB", mb);
    }

    static String formatSizeDetail(long bytes) {
        if (bytes < 0L) return "";
        String shortSize = formatBytes(bytes);
        if (bytes < 1024L) return shortSize;
        String exact = NumberFormat.getIntegerInstance(Locale.US).format(bytes);
        return shortSize + " (" + exact + " bytes)";
    }

    static String formatMegapixels(int w, int h) {
        if (w <= 0 || h <= 0) return "";
        double mp = (w * (double) h) / 1_000_000.0;
        if (mp >= 100.0) return String.format(Locale.US, "%.0f MP", mp);
        if (mp >= 1.0) return String.format(Locale.US, "%.1f MP", mp);
        return String.format(Locale.US, "%.2f MP", mp);
    }

    static String formatAspectRatio(int w, int h) {
        if (w <= 0 || h <= 0) return "";
        double ratio = w / (double) h;
        double bestDiff = Double.MAX_VALUE;
        String bestLabel = null;
        for (Object[] entry : COMMON_RATIOS) {
            double target = (Double) entry[0];
            double relDiff = Math.abs(ratio - target) / target;
            if (relDiff <= 0.015 && relDiff < bestDiff) {
                bestDiff = relDiff;
                bestLabel = (String) entry[1];
            }
        }
        if (bestLabel != null) return bestLabel;
        int g = gcd(w, h);
        int rw = w / g;
        int rh = h / g;
        if (rw <= 32 && rh <= 32) return rw + ":" + rh;
        return String.format(Locale.US, "%.2f:1", ratio);
    }

    private static int gcd(int a, int b) {
        int x = Math.abs(a);
        int y = Math.abs(b);
        while (y != 0) {
            int t = x % y;
            x = y;
            y = t;
        }
        return x == 0 ? 1 : x;
    }

    static String formatResolutionDetail(int w, int h) {
        if (w <= 0 || h <= 0) return "";
        String mp = formatMegapixels(w, h);
        String ar = formatAspectRatio(w, h);
        return w + " \u00D7 " + h + " (" + mp + " \u00B7 " + ar + ")";
    }

    static String formatBadgeText(int w, int h, long bytes, String formatShort) {
        StringBuilder sb = new StringBuilder();
        if (w > 0 && h > 0) {
            sb.append(w).append('\u00D7').append(h);
        }
        String size = formatBytes(bytes);
        if (!size.isEmpty()) {
            if (sb.length() > 0) sb.append(" \u00B7 ");
            sb.append(size);
        }
        if (formatShort != null && !formatShort.isEmpty()) {
            if (sb.length() > 0) sb.append(" \u00B7 ");
            sb.append(formatShort);
        }
        if (sb.length() == 0) return "";
        sb.append(" \u24D8");
        return sb.toString();
    }

    static String formatTransfer(FastImageLoader.LoadInfo info) {
        if (info == null) return "Disk cache";
        StringBuilder sb = new StringBuilder();
        if (info.chunks > 1) {
            sb.append(info.chunks).append(" chunks");
        } else if (info.protocol != null && !info.protocol.isEmpty()) {
            sb.append(info.protocol);
        } else {
            sb.append("Network");
        }
        if (info.elapsedMs > 0L) {
            sb.append(" \u00B7 ").append(info.elapsedMs).append(" ms");
            if (info.bytes > 0L) {
                double mbPerSec = (info.bytes / (1024.0 * 1024.0)) / (info.elapsedMs / 1000.0);
                if (mbPerSec >= 1.0) {
                    sb.append(String.format(Locale.US, " (%.1f MB/s)", mbPerSec));
                } else {
                    double kbPerSec = (info.bytes / 1024.0) / (info.elapsedMs / 1000.0);
                    sb.append(String.format(Locale.US, " (%.0f KB/s)", kbPerSec));
                }
            }
        }
        return sb.toString();
    }

    static String formatSource(String url) {
        if (url == null || url.trim().isEmpty()) return "";
        try {
            URI uri = URI.create(url.trim());
            String host = uri.getHost();
            String path = uri.getPath();
            String file = null;
            if (path != null && !path.isEmpty()) {
                int slash = path.lastIndexOf('/');
                if (slash >= 0 && slash < path.length() - 1) file = path.substring(slash + 1);
            }
            if (host != null && file != null) return host + " \u00B7 " + file;
            if (host != null) return host;
            if (file != null) return file;
        } catch (Throwable ignored) {
        }
        return "";
    }

    static String dedupeCameraName(String make, String model) {
        String mk = cleanExif(make);
        String md = cleanExif(model);
        if (mk == null) return md;
        if (md == null) return mk;
        if (md.toLowerCase(Locale.US).startsWith(mk.toLowerCase(Locale.US))) return md;
        return mk + " " + md;
    }

    static String formatExposureTime(String raw) {
        String s = cleanExif(raw);
        if (s == null) return null;
        try {
            double sec = parseRational(s);
            if (sec <= 0.0 || Double.isNaN(sec) || Double.isInfinite(sec)) return null;
            if (sec >= 1.0) {
                return (Math.abs(sec - Math.rint(sec)) < 0.05)
                        ? String.format(Locale.US, "%.0f s", Math.rint(sec))
                        : String.format(Locale.US, "%.1f s", sec);
            }
            long denom = Math.round(1.0 / sec);
            return denom > 0 ? "1/" + denom + " s" : null;
        } catch (Throwable ignored) {
            return s;
        }
    }

    static String formatFocalLength(String raw) {
        String s = cleanExif(raw);
        if (s == null) return null;
        try {
            double mm = parseRational(s);
            if (mm <= 0.0 || Double.isNaN(mm) || Double.isInfinite(mm)) return null;
            return (Math.abs(mm - Math.rint(mm)) < 0.05)
                    ? String.format(Locale.US, "%.0f mm", Math.rint(mm))
                    : String.format(Locale.US, "%.1f mm", mm);
        } catch (Throwable ignored) {
            return s;
        }
    }

    static String formatExposureSummary(String focalLength, String fNumber, String exposureTime, String iso) {
        StringBuilder sb = new StringBuilder();
        String fl = formatFocalLength(focalLength);
        if (fl != null) sb.append(fl);

        String fn = cleanExif(fNumber);
        if (fn != null) {
            try {
                double f = parseRational(fn);
                if (f > 0.0) {
                    if (sb.length() > 0) sb.append(" \u00B7 ");
                    sb.append(Math.abs(f - Math.rint(f)) < 0.05
                            ? String.format(Locale.US, "f/%.0f", Math.rint(f))
                            : String.format(Locale.US, "f/%.1f", f));
                }
            } catch (Throwable ignored) {
            }
        }

        String exp = formatExposureTime(exposureTime);
        if (exp != null) {
            if (sb.length() > 0) sb.append(" \u00B7 ");
            sb.append(exp);
        }

        String isoClean = cleanExif(iso);
        if (isoClean != null) {
            if (sb.length() > 0) sb.append(" \u00B7 ");
            sb.append("ISO ").append(isoClean);
        }

        return sb.length() > 0 ? sb.toString() : null;
    }

    private static double parseRational(String raw) {
        int slash = raw.indexOf('/');
        if (slash > 0) {
            double num = Double.parseDouble(raw.substring(0, slash).trim());
            double den = Double.parseDouble(raw.substring(slash + 1).trim());
            return den == 0.0 ? 0.0 : num / den;
        }
        return Double.parseDouble(raw.trim());
    }

    // =========================================================================
    // Pure-Java Video & GIF Formatters (unit-testable on host JVM)
    // =========================================================================

    static String formatDuration(long ms) {
        if (ms <= 0L) return "";
        long totalSec = (ms + 500L) / 1000L;
        if (totalSec <= 0L && ms > 0L) totalSec = 0L;
        long hours = totalSec / 3600L;
        long mins = (totalSec % 3600L) / 60L;
        long secs = totalSec % 60L;
        if (hours > 0L) {
            return String.format(Locale.US, "%d:%02d:%02d", hours, mins, secs);
        }
        return String.format(Locale.US, "%d:%02d", mins, secs);
    }

    static String formatFps(float fps) {
        if (fps <= 0f || Float.isNaN(fps) || Float.isInfinite(fps)) return "";
        if (Math.abs(fps - Math.round(fps)) < 0.05f) {
            return Math.round(fps) + " fps";
        }
        return String.format(Locale.US, "%.2f fps", fps);
    }

    static String formatBitrate(int bps) {
        if (bps <= 0) return "";
        if (bps >= 1_000_000) {
            return String.format(Locale.US, "%.1f Mbps", bps / 1_000_000.0);
        }
        return Math.max(1, Math.round(bps / 1000f)) + " kbps";
    }

    static String formatVideoCodec(String sampleMime, String codecs) {
        String s = sampleMime != null ? sampleMime.toLowerCase(Locale.US) : "";
        String c = codecs != null ? codecs.toLowerCase(Locale.US) : "";
        if (s.contains("avc") || c.startsWith("avc")) return "H.264";
        if (s.contains("hevc") || c.startsWith("hev") || c.startsWith("hvc")) return "HEVC";
        if (s.contains("av01") || c.startsWith("av01")) return "AV1";
        if (s.contains("vp9") || c.startsWith("vp9") || c.startsWith("vp09")) return "VP9";
        if (s.contains("vp8") || c.startsWith("vp8") || c.startsWith("vp08")) return "VP8";
        if (s.contains("mp4v")) return "MPEG-4";
        if (s.startsWith("video/")) {
            String sub = s.substring("video/".length()).trim();
            if (!sub.isEmpty()) return sub.toUpperCase(Locale.US);
        }
        return "";
    }

    static String formatAudioCodec(String sampleMime, String codecs) {
        String s = sampleMime != null ? sampleMime.toLowerCase(Locale.US) : "";
        String c = codecs != null ? codecs.toLowerCase(Locale.US) : "";
        if (s.contains("mp4a") || c.startsWith("mp4a")) return "AAC";
        if (s.contains("opus") || c.startsWith("opus")) return "Opus";
        if (s.contains("vorbis") || c.startsWith("vorbis")) return "Vorbis";
        if (s.contains("flac") || c.startsWith("flac")) return "FLAC";
        if (s.contains("mpeg") || s.contains("mp3")) return "MP3";
        if (s.contains("eac3") || s.contains("ec-3")) return "E-AC-3";
        if (s.contains("ac-3") || s.contains("ac3")) return "AC-3";
        if (s.startsWith("audio/")) {
            String sub = s.substring("audio/".length()).trim();
            if (!sub.isEmpty()) return sub.toUpperCase(Locale.US);
        }
        return "";
    }

    static String formatChannelCount(int channels) {
        if (channels <= 0) return "";
        if (channels == 1) return "Mono";
        if (channels == 2) return "Stereo";
        if (channels == 6) return "5.1";
        if (channels == 8) return "7.1";
        return channels + " ch";
    }

    static String formatSampleRate(int hz) {
        if (hz <= 0) return "";
        double khz = hz / 1000.0;
        return Math.abs(khz - Math.rint(khz)) < 0.05
                ? String.format(Locale.US, "%.0f kHz", Math.rint(khz))
                : String.format(Locale.US, "%.1f kHz", khz);
    }

    static String formatVideoResolutionDetail(int w, int h) {
        if (w <= 0 || h <= 0) return "";
        String ar = formatAspectRatio(w, h);
        return w + " \u00D7 " + h + (ar.isEmpty() ? "" : " (" + ar + ")");
    }

    static boolean isHttpUrl(String url) {
        if (url == null) return false;
        String s = url.trim().toLowerCase(Locale.US);
        return s.startsWith("http://") || s.startsWith("https://");
    }

    static File resolveLocalMediaFile(String pathOrFileUri) {
        if (pathOrFileUri == null) return null;
        String path = pathOrFileUri.trim();
        if (path.isEmpty()) return null;
        if (path.regionMatches(true, 0, "file://", 0, 7)) {
            path = path.substring(7);
        }
        if (!path.startsWith("/")) return null;
        File f = new File(path);
        return f.isFile() ? f : null;
    }

    static boolean isExoGif(boolean hasAudioTrack, String originalUrl, String streamUrl) {
        if (hasAudioTrack) return false;
        return isGifLikeUrl(originalUrl) || isGifLikeUrl(streamUrl);
    }

    static boolean isGifLikeUrl(String url) {
        if (url == null) return false;
        String trimmed = url.trim();
        if (trimmed.isEmpty()) return false;
        int hash = trimmed.indexOf('#');
        if (hash >= 0) trimmed = trimmed.substring(0, hash);
        String base;
        String query;
        int q = trimmed.indexOf('?');
        if (q >= 0) {
            base = trimmed.substring(0, q).toLowerCase(Locale.US);
            query = trimmed.substring(q + 1).toLowerCase(Locale.US);
        } else {
            base = trimmed.toLowerCase(Locale.US);
            query = "";
        }

        String host = extractHost(base);
        if (hostMatches(host, "v.redd.it")
                || hostMatches(host, "watch.redd.it")
                || hostMatches(host, "redgifs.com")
                || hostMatches(host, "streamable.com")
                || hostMatches(host, "youtube.com")
                || hostMatches(host, "youtu.be")) {
            return false;
        }
        if (base.endsWith(".gif") || base.endsWith(".gifv")) {
            return true;
        }
        if ((query.contains("format=mp4") || query.contains("fm=mp4"))
                && (hostMatches(host, "redd.it") || hostMatches(host, "redditmedia.com"))) {
            return true;
        }
        if (hostMatches(host, "giphy.com") || hostMatches(host, "tenor.com")) {
            return true;
        }
        return false;
    }

    private static String extractHost(String lowerUrlWithoutQuery) {
        try {
            URI uri = URI.create(lowerUrlWithoutQuery);
            String host = uri.getHost();
            if (host != null && !host.isEmpty()) return host.toLowerCase(Locale.US);
        } catch (Throwable ignored) {
        }
        int schemeEnd = lowerUrlWithoutQuery.indexOf("://");
        if (schemeEnd < 0) return null;
        int start = schemeEnd + 3;
        int slash = lowerUrlWithoutQuery.indexOf('/', start);
        String authority = slash >= 0 ? lowerUrlWithoutQuery.substring(start, slash) : lowerUrlWithoutQuery.substring(start);
        int at = authority.lastIndexOf('@');
        if (at >= 0) authority = authority.substring(at + 1);
        int colon = authority.indexOf(':');
        if (colon >= 0) authority = authority.substring(0, colon);
        return authority.isEmpty() ? null : authority.toLowerCase(Locale.US);
    }

    private static boolean hostMatches(String host, String domain) {
        if (host == null || domain == null) return false;
        return host.equals(domain) || host.endsWith("." + domain);
    }

    static String detectStreamType(String url, String containerMime, boolean isGif) {
        if (isGif) return "GIF (looping MP4)";
        String u = url != null ? url.toLowerCase(Locale.US) : "";
        String m = containerMime != null ? containerMime.toLowerCase(Locale.US) : "";
        int q = u.indexOf('?');
        if (q >= 0) u = u.substring(0, q);
        if (m.contains("mpegurl") || u.endsWith(".m3u8")) return "HLS";
        if (m.contains("dash") || u.endsWith(".mpd")) return "DASH";
        if (m.contains("webm") || u.endsWith(".webm")) return "WebM";
        if (m.contains("mp4") || u.endsWith(".mp4")) return "MP4";
        if (m.contains("gif") || u.endsWith(".gif")) return "GIF";
        if (m.contains("matroska") || u.endsWith(".mkv")) return "MKV";
        return "Video";
    }

    static String formatVideoBadgeText(int w, int h, long durationMs, long bytes,
                                       boolean estimated, String shortTag) {
        StringBuilder sb = new StringBuilder();
        if (w > 0 && h > 0) {
            sb.append(w).append('\u00D7').append(h);
        }
        String dur = formatDuration(durationMs);
        if (!dur.isEmpty()) {
            if (sb.length() > 0) sb.append(" \u00B7 ");
            sb.append(dur);
        }
        String size = formatBytes(bytes);
        if (!size.isEmpty()) {
            if (sb.length() > 0) sb.append(" \u00B7 ");
            if (estimated) sb.append('~');
            sb.append(size);
        }
        if (shortTag != null && !shortTag.isEmpty()) {
            if (sb.length() > 0) sb.append(" \u00B7 ");
            sb.append(shortTag);
        }
        if (sb.length() == 0) return "";
        sb.append(" \u24D8");
        return sb.toString();
    }
}
