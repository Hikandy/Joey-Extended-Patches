package app.mightymorphing.extension.joey;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Locale;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Opt-in memory optimization for Universal Image Loader (Le5/a; / BaseImageDecoder) feed thumbnails.
 *
 * <p>When enabled (default OFF), selects {@link Bitmap.Config#RGB_565} strictly for opaque JPEG
 * non-fullscreen images (target size &lt;= 1600px max side, or source bounds &lt;= 1600px when no
 * target size is specified). PNG, WebP, GIF, BMP, HEIF/AVIF, unknown/null MIME types, alpha-prone
 * extensions, and fullscreen viewer images (PhotoViewer / BaseAlbumActivity) always decode as
 * {@link Bitmap.Config#ARGB_8888}.
 *
 * <p>Reads {@link BitmapFactory.Options#outMimeType} populated by UIL's already-executed
 * {@code inJustDecodeBounds=true} pass, so there is zero extra I/O.
 */
@SuppressWarnings("unused")
public final class FeedBitmapOptimizer {
    public static final String PREFS_NAME = "mighty_morphing";
    public static final String PREF_KEY = "rgb565_feed_thumbnails";
    public static final boolean DEFAULT_ENABLED = false;
    public static final int MAX_THUMBNAIL_SIDE_PX = 1600;

    private static final String MIME_JPEG = "image/jpeg";
    private static final String[] ALPHA_OR_ANIMATED_EXTENSIONS = {
        ".png", ".webp", ".gif", ".bmp", ".apng", ".avif",
        ".svg", ".ico", ".tiff", ".tif", ".heic", ".heif",
    };

    private static final Object INIT_LOCK = new Object();
    private static final Object VIEWER_LOCK = new Object();

    // Strong reference so SharedPreferences does not garbage-collect the listener.
    private static SharedPreferences.OnSharedPreferenceChangeListener sPrefListener;
    private static volatile SharedPreferences sPrefs;
    private static volatile Boolean sEnabled;
    private static volatile boolean sLifecycleRegistered;

    // Identity-backed WeakHashMap avoids counter drift on repeated lifecycle events and leaks.
    private static final Set<Activity> sActiveViewers =
            Collections.newSetFromMap(new WeakHashMap<Activity, Boolean>());

    private static volatile DecoderHandles sDecoderHandles;
    private static volatile boolean sDecoderLookupFailed;

    private static final class DecoderHandles {
        final Method getDecodingOptions;
        final Method getImageUri;
        final Method getTargetSize;
        final Method getTargetWidth;
        final Method getTargetHeight;

        DecoderHandles(
                Method getDecodingOptions,
                Method getImageUri,
                Method getTargetSize,
                Method getTargetWidth,
                Method getTargetHeight
        ) {
            this.getDecodingOptions = getDecodingOptions;
            this.getImageUri = getImageUri;
            this.getTargetSize = getTargetSize;
            this.getTargetWidth = getTargetWidth;
            this.getTargetHeight = getTargetHeight;
        }
    }

    private FeedBitmapOptimizer() {
    }

    /**
     * Initializes preference cache, change listener, and ActivityLifecycleCallbacks once.
     * Hooked at the start of {@code Lpa/c;.i(Landroid/content/Context;)V}.
     */
    public static void init(Context context) {
        if (context == null) return;
        try {
            ensurePrefs(context);
            ensureLifecycleCallbacks(context);
        } catch (Throwable ignored) {
        }
    }

    /** Returns the cached toggle state (default {@code false}). */
    public static boolean isEnabled() {
        Boolean cached = sEnabled;
        return cached != null && cached;
    }

    /** Returns the toggle state, initializing the cache from SharedPreferences if needed. */
    public static boolean isEnabled(Context context) {
        try {
            if (context != null) {
                SharedPreferences prefs = ensurePrefs(context);
                Boolean cached = sEnabled;
                if (cached != null) return cached;
                if (prefs != null) {
                    boolean val = prefs.getBoolean(PREF_KEY, DEFAULT_ENABLED);
                    sEnabled = val;
                    return val;
                }
            }
            return isEnabled();
        } catch (Throwable ignored) {
            return DEFAULT_ENABLED;
        }
    }

    /** Persists the toggle state and updates the in-memory cache immediately. */
    public static void setEnabled(Context context, boolean enabled) {
        sEnabled = enabled;
        if (context == null) return;
        try {
            SharedPreferences prefs = ensurePrefs(context);
            if (prefs != null) {
                prefs.edit().putBoolean(PREF_KEY, enabled).apply();
            }
        } catch (Throwable ignored) {
        }
    }

    /** Hooked at the start of PhotoViewer.onResume() and BaseAlbumActivity.onResume(). */
    public static void onViewerResumed(Activity activity) {
        if (activity == null) return;
        try {
            synchronized (VIEWER_LOCK) {
                sActiveViewers.add(activity);
            }
        } catch (Throwable ignored) {
        }
    }

    /** Hooked at the start of PhotoViewer.onPause() and BaseAlbumActivity.onPause(). */
    public static void onViewerPaused(Activity activity) {
        if (activity == null) return;
        try {
            synchronized (VIEWER_LOCK) {
                sActiveViewers.remove(activity);
            }
        } catch (Throwable ignored) {
        }
    }

    /** Returns true while any fullscreen image/album viewer Activity is resumed. */
    public static boolean isFullscreenViewerActive() {
        try {
            synchronized (VIEWER_LOCK) {
                return !sActiveViewers.isEmpty();
            }
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Hooked immediately after UIL's {@code inJustDecodeBounds=true} pass in
     * {@code Le5/a;.e(Ljava/io/InputStream;Le5/c;)Le5/a$b;}.
     *
     * <p>When the toggle is OFF (default), returns immediately without mutating Joey's options.
     * When ON, sets {@code decodingOptions.inPreferredConfig} strictly to
     * {@link Bitmap.Config#RGB_565} for opaque JPEG feed thumbnails and
     * {@link Bitmap.Config#ARGB_8888} for everything else.
     */
    public static void applyConfig(BitmapFactory.Options boundsOptions, Object decodingInfo) {
        if (!isEnabled()) return;
        if (boundsOptions == null || decodingInfo == null) return;
        try {
            DecoderHandles handles = resolveHandles(decodingInfo.getClass());
            if (handles == null) return;

            BitmapFactory.Options decodingOptions =
                    (BitmapFactory.Options) handles.getDecodingOptions.invoke(decodingInfo);
            if (decodingOptions == null) return;

            String imageUri = (String) handles.getImageUri.invoke(decodingInfo);
            int targetW = 0;
            int targetH = 0;
            Object targetSize = handles.getTargetSize.invoke(decodingInfo);
            if (targetSize != null) {
                targetW = ((Integer) handles.getTargetWidth.invoke(targetSize)).intValue();
                targetH = ((Integer) handles.getTargetHeight.invoke(targetSize)).intValue();
            }

            Bitmap.Config chosen = chooseConfig(
                    true,
                    isFullscreenViewerActive(),
                    boundsOptions.outMimeType,
                    imageUri,
                    targetW,
                    targetH,
                    boundsOptions.outWidth,
                    boundsOptions.outHeight
            );
            if (chosen == null) return;

            // Preserve caller config when decoding into a reusable inBitmap.
            if (chosen == Bitmap.Config.RGB_565 && decodingOptions.inBitmap != null) {
                return;
            }
            decodingOptions.inPreferredConfig = chosen;
        } catch (Throwable ignored) {
        }
    }

    /**
     * Pure decision function for choosing bitmap config from UIL's bounds pass.
     *
     * @return {@code null} when disabled (leave caller config unchanged),
     *         {@link Bitmap.Config#RGB_565} only for opaque JPEG feed thumbnails,
     *         or {@link Bitmap.Config#ARGB_8888} in all other cases.
     */
    public static Bitmap.Config chooseConfig(
            boolean enabled,
            boolean isFullscreenViewer,
            String outMimeType,
            String imageUri,
            int targetWidth,
            int targetHeight,
            int outWidth,
            int outHeight
    ) {
        if (!enabled) return null;
        if (isFullscreenViewer) return Bitmap.Config.ARGB_8888;
        if (!isThumbnailSized(targetWidth, targetHeight, outWidth, outHeight)) {
            return Bitmap.Config.ARGB_8888;
        }
        if (!isJpegMime(outMimeType)) return Bitmap.Config.ARGB_8888;
        if (hasAlphaOrAnimatedExtension(imageUri)) return Bitmap.Config.ARGB_8888;
        return Bitmap.Config.RGB_565;
    }

    /**
     * Conservative URL/extension fallback helper for contexts where MIME is not yet known.
     * Only allows {@link Bitmap.Config#RGB_565} for explicit {@code .jpg}/{@code .jpeg} URLs;
     * unknown, missing, PNG, WebP, GIF, BMP, or fullscreen cases always return {@code ARGB_8888}.
     */
    public static Bitmap.Config chooseConfigFromUrlFallback(
            boolean enabled,
            boolean isFullscreenViewer,
            String imageUri,
            int targetWidth,
            int targetHeight
    ) {
        if (!enabled) return null;
        if (isFullscreenViewer) return Bitmap.Config.ARGB_8888;
        if (targetWidth <= 0 && targetHeight <= 0) return Bitmap.Config.ARGB_8888;
        if (Math.max(targetWidth, targetHeight) > MAX_THUMBNAIL_SIDE_PX) {
            return Bitmap.Config.ARGB_8888;
        }
        if (!isJpegExtension(imageUri)) return Bitmap.Config.ARGB_8888;
        return Bitmap.Config.RGB_565;
    }

    /** Returns true only when {@code mimeType} is strictly {@code image/jpeg}. */
    public static boolean isJpegMime(String mimeType) {
        if (mimeType == null) return false;
        return MIME_JPEG.equalsIgnoreCase(mimeType.trim());
    }

    /** Returns true when dimensions fit within the feed thumbnail cap ({@value #MAX_THUMBNAIL_SIDE_PX}px). */
    public static boolean isThumbnailSized(int targetWidth, int targetHeight, int outWidth, int outHeight) {
        int maxTarget = Math.max(targetWidth, targetHeight);
        if (maxTarget > 0) {
            return maxTarget <= MAX_THUMBNAIL_SIDE_PX;
        }
        int maxSource = Math.max(outWidth, outHeight);
        return maxSource > 0 && maxSource <= MAX_THUMBNAIL_SIDE_PX;
    }

    /** Returns true when the URI explicitly indicates an alpha-capable or animated image format. */
    public static boolean hasAlphaOrAnimatedExtension(String uri) {
        if (uri == null || uri.isEmpty()) return false;
        String lower = uri.trim().toLowerCase(Locale.US);
        if (lower.startsWith("data:")) {
            return !lower.startsWith("data:image/jpeg;") && !lower.startsWith("data:image/jpeg,");
        }
        String path = stripQueryAndFragment(lower);
        for (int i = 0; i < ALPHA_OR_ANIMATED_EXTENSIONS.length; i++) {
            if (path.endsWith(ALPHA_OR_ANIMATED_EXTENSIONS[i])) return true;
        }
        return false;
    }

    /** Returns true when the URI path ends with {@code .jpg} or {@code .jpeg}. */
    public static boolean isJpegExtension(String uri) {
        if (uri == null || uri.isEmpty()) return false;
        String lower = uri.trim().toLowerCase(Locale.US);
        if (lower.startsWith("data:")) {
            return lower.startsWith("data:image/jpeg;") || lower.startsWith("data:image/jpeg,");
        }
        String path = stripQueryAndFragment(lower);
        return path.endsWith(".jpg") || path.endsWith(".jpeg");
    }

    static boolean isFullscreenViewerClass(Class<?> cls) {
        while (cls != null && cls != Object.class) {
            String name = cls.getName();
            if ("o.o.joey.Activities.PhotoViewer".equals(name)
                    || "o.o.joey.Activities.BaseAlbumActivity".equals(name)
                    || "o.o.joey.Activities.VgyAlbumActivity".equals(name)
                    || "o.o.joey.Activities.AlbumLoadingActivity".equals(name)) {
                return true;
            }
            cls = cls.getSuperclass();
        }
        return false;
    }

    private static String stripQueryAndFragment(String url) {
        int end = url.length();
        int q = url.indexOf('?');
        if (q >= 0 && q < end) end = q;
        int f = url.indexOf('#');
        if (f >= 0 && f < end) end = f;
        return url.substring(0, end);
    }

    private static SharedPreferences ensurePrefs(Context context) {
        SharedPreferences prefs = sPrefs;
        if (prefs != null) return prefs;
        synchronized (INIT_LOCK) {
            if (sPrefs != null) return sPrefs;
            Context app = context.getApplicationContext();
            if (app == null) app = context;
            prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            if (prefs == null) return null;
            sEnabled = prefs.getBoolean(PREF_KEY, DEFAULT_ENABLED);
            SharedPreferences.OnSharedPreferenceChangeListener listener =
                    new SharedPreferences.OnSharedPreferenceChangeListener() {
                        @Override
                        public void onSharedPreferenceChanged(SharedPreferences sp, String key) {
                            if (key == null || PREF_KEY.equals(key)) {
                                sEnabled = sp.getBoolean(PREF_KEY, DEFAULT_ENABLED);
                            }
                        }
                    };
            sPrefListener = listener;
            prefs.registerOnSharedPreferenceChangeListener(listener);
            sPrefs = prefs;
            return prefs;
        }
    }

    private static void ensureLifecycleCallbacks(Context context) {
        if (sLifecycleRegistered) return;
        synchronized (INIT_LOCK) {
            if (sLifecycleRegistered) return;
            Context app = context.getApplicationContext();
            if (!(app instanceof Application)) return;
            ((Application) app).registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
                @Override
                public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
                }

                @Override
                public void onActivityStarted(Activity activity) {
                }

                @Override
                public void onActivityResumed(Activity activity) {
                    if (activity != null && isFullscreenViewerClass(activity.getClass())) {
                        onViewerResumed(activity);
                    }
                }

                @Override
                public void onActivityPaused(Activity activity) {
                    if (activity != null && isFullscreenViewerClass(activity.getClass())) {
                        onViewerPaused(activity);
                    }
                }

                @Override
                public void onActivityStopped(Activity activity) {
                }

                @Override
                public void onActivitySaveInstanceState(Activity activity, Bundle outState) {
                }

                @Override
                public void onActivityDestroyed(Activity activity) {
                    if (activity != null) {
                        onViewerPaused(activity);
                    }
                }
            });
            sLifecycleRegistered = true;
        }
    }

    private static DecoderHandles resolveHandles(Class<?> infoClass) {
        DecoderHandles cached = sDecoderHandles;
        if (cached != null) return cached;
        if (sDecoderLookupFailed) return null;
        synchronized (INIT_LOCK) {
            if (sDecoderHandles != null) return sDecoderHandles;
            if (sDecoderLookupFailed) return null;
            try {
                // Le5/c;: d() -> BitmapFactory.Options, i() -> String (URI), j() -> Lc5/e; (ImageSize).
                Method getOpts = infoClass.getMethod("d");
                Method getUri = infoClass.getMethod("i");
                Method getTargetSize = infoClass.getMethod("j");
                Class<?> sizeClass = getTargetSize.getReturnType();
                // Lc5/e;: b() -> width (field a), a() -> height (field b).
                Method getWidth = sizeClass.getMethod("b");
                Method getHeight = sizeClass.getMethod("a");
                DecoderHandles handles = new DecoderHandles(
                        getOpts, getUri, getTargetSize, getWidth, getHeight
                );
                sDecoderHandles = handles;
                return handles;
            } catch (Throwable ignored) {
                sDecoderLookupFailed = true;
                return null;
            }
        }
    }

    /** Clears cached state (for host JVM unit tests). */
    static void resetForTest() {
        synchronized (INIT_LOCK) {
            SharedPreferences prefs = sPrefs;
            if (prefs != null && sPrefListener != null) {
                try {
                    prefs.unregisterOnSharedPreferenceChangeListener(sPrefListener);
                } catch (Throwable ignored) {
                }
            }
            sPrefs = null;
            sPrefListener = null;
            sEnabled = null;
            sLifecycleRegistered = false;
            sDecoderHandles = null;
            sDecoderLookupFailed = false;
        }
        synchronized (VIEWER_LOCK) {
            sActiveViewers.clear();
        }
    }
}
