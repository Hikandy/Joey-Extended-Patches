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
import android.graphics.drawable.GradientDrawable;
import android.media.ExifInterface;
import android.os.Build;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.lang.ref.WeakReference;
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
 * Displays a compact metadata pill (resolution · file size · format) over single photos and
 * album pages, and opens a full details sheet (MP, aspect ratio, load telemetry, source URL,
 * and lazy EXIF data) when tapped. Reads only from Joey's local disk cache and memory.
 */
@SuppressWarnings("unused")
public final class ImageMetadata {
    private static final int TAG_META = 0x4d4f004b;
    private static final int TAG_BADGE = 0x4d4f004c;

    private static volatile ThreadPoolExecutor sWorker;
    private static volatile Class<?> sSsivClass;
    private static Method sGetSWidth;
    private static Method sGetSHeight;
    private static Method sGetAppliedOrientation;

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
        final String url;
        final File cachedFile;
        final FastImageLoader.LoadInfo loadInfo;
        int width;
        int height;
        long fileBytes = -1L;
        FormatInfo format;

        MetaEntry(String url, File cachedFile, FastImageLoader.LoadInfo loadInfo) {
            this.url = url;
            this.cachedFile = cachedFile;
            this.loadInfo = loadInfo;
        }
    }

    /** Hooked in Lja/v$a;.run() right before Uri.fromFile(cachedFile). */
    public static void attach(View ssiv, String url, File cachedFile) {
        if (ssiv == null) return;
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

    static View badgeOf(View page) {
        if (page == null) return null;
        Object tag = page.getTag(TAG_BADGE);
        return tag instanceof View ? (View) tag : null;
    }

    static void positionBadge(Activity activity, View page, View badge, boolean isAlbum) {
        if (activity == null || page == null || badge == null) return;
        if (!(badge.getLayoutParams() instanceof FrameLayout.LayoutParams)) return;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) badge.getLayoutParams();

        int leftMargin = dp(activity, isAlbum ? 16 : 14);
        int topInset = topSafeInset(activity, page);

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

        int topMargin;
        if (isAlbum) {
            topMargin = Math.max(topInset + dp(activity, 8),
                    toolbarBottomInPage > 0 ? toolbarBottomInPage + dp(activity, 4) : 0);
        } else {
            topMargin = toolbarBottomInPage > 0
                    ? toolbarBottomInPage + dp(activity, 8)
                    : topInset + dp(activity, 10);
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

    private static void renderBadge(View ssiv, MetaEntry entry) {
        if (!(ssiv.getParent() instanceof FrameLayout)) return;
        FrameLayout page = (FrameLayout) ssiv.getParent();
        Activity activity = unwrapActivity(ssiv.getContext());
        if (activity == null || activity.isFinishing()) return;

        String formatShort = entry.format != null ? entry.format.shortName : null;
        String text = formatBadgeText(entry.width, entry.height, entry.fileBytes, formatShort);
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
            badge.setContentDescription("Image details");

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

        badge.setText(text);
        if (badge.getVisibility() != View.VISIBLE) badge.setVisibility(View.VISIBLE);
        badge.setOnClickListener(v -> showDetailsDialog(activity, entry));
        positionBadge(activity, page, badge, isAlbum);
    }

    private static void showDetailsDialog(Activity activity, MetaEntry entry) {
        if (activity == null || activity.isFinishing()) return;
        if (Build.VERSION.SDK_INT >= 17 && activity.isDestroyed()) return;
        try {
            LinearLayout page = MorpheDialog.page(activity, "Image details", null);
            LinearLayout list = new LinearLayout(activity);
            list.setOrientation(LinearLayout.VERTICAL);
            int padTop = dp(activity, 6);
            list.setPadding(0, padTop, 0, dp(activity, 4));

            String res = formatResolutionDetail(entry.width, entry.height);
            if (!res.isEmpty()) addDetailRow(list, activity, "Resolution", res, false);

            String size = formatSizeDetail(entry.fileBytes);
            if (!size.isEmpty()) addDetailRow(list, activity, "File size", size, false);

            if (entry.format != null && entry.format.detail != null && !entry.format.detail.isEmpty()) {
                addDetailRow(list, activity, "Format", entry.format.detail, false);
            }

            addDetailRow(list, activity, "Transfer", formatTransfer(entry.loadInfo), false);

            String source = formatSource(entry.url);
            if (!source.isEmpty()) addDetailRow(list, activity, "Source", source, false);

            if (entry.url != null && !entry.url.trim().isEmpty()) {
                TextView urlVal = addDetailRow(list, activity, "URL", entry.url.trim(), true);
                if (urlVal != null) {
                    urlVal.setMaxLines(3);
                    urlVal.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                }
            }

            appendExifSection(list, activity, entry.cachedFile);

            page.addView(MorpheDialog.scroller(activity, list));

            AlertDialog[] holder = new AlertDialog[1];
            TextView close = MorpheDialog.action(activity, "Close", MorpheDialog.GOLD);
            close.setOnClickListener(v -> {
                if (holder[0] != null) holder[0].dismiss();
            });

            if (entry.url != null && !entry.url.trim().isEmpty()) {
                TextView copy = MorpheDialog.action(activity, "Copy URL", MorpheDialog.SUB);
                copy.setOnClickListener(v -> {
                    try {
                        ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null) {
                            cm.setPrimaryClip(ClipData.newPlainText("Image URL", entry.url.trim()));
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

    private static boolean isAlbumActivity(Activity activity) {
        for (Class<?> type = activity.getClass(); type != null; type = type.getSuperclass()) {
            if (type.getName().endsWith(".BaseAlbumActivity")) return true;
        }
        return false;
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
}
