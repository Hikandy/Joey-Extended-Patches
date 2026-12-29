package app.mightymorphing.extension.joey;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.animation.LinearInterpolator;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.Locale;
import java.util.WeakHashMap;

/**
 * Media viewer motion enhancements:
 * 1) Photo/album zoom-from-thumbnail shared-element transition (photos only — skipped whenever
 *    videoView is visible or the URL looks like video so TextureView never flickers).
 * 2) Pure-Java damped harmonic spring engine + progressive shrink & rounded-corner visuals for
 *    velocity-preserving swipe-to-dismiss.
 *
 * Pure GPU/RenderThread property animations only. Zero polling loops. Respects
 * ANIMATOR_DURATION_SCALE and PowerManager.isPowerSaveMode().
 */
public final class MediaMotion {
    public static final String PREFS_NAME = "mighty_morphing";
    public static final String KEY_MEDIA_ZOOM = "anim_media_zoom";
    public static final String KEY_SPRING_DISMISS = "anim_spring_dismiss";

    public static final float MIN_DRAG_SCALE = 0.88f;
    public static final float MAX_CORNER_DP = 24f;
    public static final float MIN_ZOOM_SCALE = 0.08f;

    public static final double SNAP_BACK_STIFFNESS = 380.0;
    public static final double SNAP_BACK_DAMPING = 0.78;
    public static final double DISMISS_STIFFNESS = 260.0;
    public static final double DISMISS_DAMPING = 1.0;
    public static final double ZOOM_STIFFNESS = 420.0;
    public static final double ZOOM_DAMPING = 0.96;

    private static final long SOURCE_TTL_MS = 2000L;
    private static final double MAX_DT_SEC = 0.05;
    private static final long SPRING_MAX_DURATION_MS = 900L;
    private static final long ZOOM_EXIT_MAX_DURATION_MS = 320L;
    private static final float OUTLINE_UPDATE_EPSILON_PX = 0.25f;

    private static final int OUTLINE_TAG = 0x4d4f0201;
    private static final int ANIM_TOKEN_TAG = 0x4d4f0202;

    private static final Object PREF_LOCK = new Object();
    private static volatile SharedPreferences sPrefs;
    private static SharedPreferences.OnSharedPreferenceChangeListener sPrefListener;
    private static volatile boolean sMediaZoomEnabled = true;
    private static volatile boolean sSpringDismissEnabled = true;

    private static final Object SRC_LOCK = new Object();
    private static boolean sHasSource;
    private static int sSrcLeft;
    private static int sSrcTop;
    private static int sSrcRight;
    private static int sSrcBottom;
    private static long sSrcTimeMs;

    private static final WeakHashMap<Activity, Rect> ACTIVE_SOURCES = new WeakHashMap<>();
    private static final WeakHashMap<Activity, Boolean> FINISHING = new WeakHashMap<>();
    private static final WeakHashMap<View, ValueAnimator> RUNNING_ANIMATORS = new WeakHashMap<>();
    private static final WeakHashMap<View, Boolean> DETACH_HOOKED = new WeakHashMap<>();

    private static int sVideoViewId = -1;
    private static int sViewPagerId = -1;
    private static int sAnimTokenSeq;

    private static volatile boolean sTranslucentMethodResolved;
    private static Method sJoeyMakeTranslucent;

    private static volatile boolean sGetCurrentItemResolved;
    private static Method sGetCurrentItem;

    private MediaMotion() {
    }

    // =========================================================================
    // Preferences & Motion Safety
    // =========================================================================

    private static SharedPreferences ensurePrefs(Context context) {
        SharedPreferences prefs = sPrefs;
        if (prefs != null || context == null) return prefs;
        synchronized (PREF_LOCK) {
            if (sPrefs != null) return sPrefs;
            Context app = context.getApplicationContext();
            if (app == null) app = context;
            prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            if (prefs == null) return null;
            sMediaZoomEnabled = prefs.getBoolean(KEY_MEDIA_ZOOM, true);
            sSpringDismissEnabled = prefs.getBoolean(KEY_SPRING_DISMISS, true);
            SharedPreferences.OnSharedPreferenceChangeListener listener =
                    new SharedPreferences.OnSharedPreferenceChangeListener() {
                        @Override
                        public void onSharedPreferenceChanged(SharedPreferences sp, String key) {
                            if (key == null || KEY_MEDIA_ZOOM.equals(key)) {
                                sMediaZoomEnabled = sp.getBoolean(KEY_MEDIA_ZOOM, true);
                            }
                            if (key == null || KEY_SPRING_DISMISS.equals(key)) {
                                sSpringDismissEnabled = sp.getBoolean(KEY_SPRING_DISMISS, true);
                            }
                        }
                    };
            sPrefListener = listener;
            prefs.registerOnSharedPreferenceChangeListener(listener);
            sPrefs = prefs;
            return prefs;
        }
    }

    public static boolean isMediaZoomEnabled(Context context) {
        try {
            ensurePrefs(context);
            return sMediaZoomEnabled;
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static void setMediaZoomEnabled(Context context, boolean enabled) {
        sMediaZoomEnabled = enabled;
        try {
            SharedPreferences prefs = ensurePrefs(context);
            if (prefs != null) {
                prefs.edit().putBoolean(KEY_MEDIA_ZOOM, enabled).apply();
            }
        } catch (Throwable ignored) {
        }
    }

    public static boolean isSpringDismissEnabled(Context context) {
        try {
            ensurePrefs(context);
            return sSpringDismissEnabled;
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static void setSpringDismissEnabled(Context context, boolean enabled) {
        sSpringDismissEnabled = enabled;
        try {
            SharedPreferences prefs = ensurePrefs(context);
            if (prefs != null) {
                prefs.edit().putBoolean(KEY_SPRING_DISMISS, enabled).apply();
            }
        } catch (Throwable ignored) {
        }
    }

    /** Returns true only when system animations are enabled and Power Save Mode is off. */
    public static boolean shouldAnimate(Context context) {
        if (context == null) return false;
        try {
            if (Build.VERSION.SDK_INT >= 21) {
                Object pmObj = context.getSystemService(Context.POWER_SERVICE);
                if (pmObj instanceof PowerManager && ((PowerManager) pmObj).isPowerSaveMode()) {
                    return false;
                }
            }
            if (Build.VERSION.SDK_INT >= 17) {
                ContentResolver cr = context.getContentResolver();
                if (cr != null) {
                    float scale = Settings.Global.getFloat(
                            cr, Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
                    if (scale <= 0f) return false;
                }
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    // =========================================================================
    // Pure-Java Damped Harmonic Spring Engine
    // =========================================================================

    /**
     * Analytically solved damped harmonic oscillator (underdamped, critically damped, and
     * overdamped). Unconditionally stable with zero external dependencies.
     */
    public static final class SpringState {
        public double position;
        public double velocity;
        public double target;
        public double stiffness;
        public double dampingRatio;

        public SpringState(double position, double velocity, double target,
                           double stiffness, double dampingRatio) {
            this.position = finiteOrZero(position);
            this.velocity = finiteOrZero(velocity);
            this.target = finiteOrZero(target);
            this.stiffness = (isFinite(stiffness) && stiffness > 1e-6) ? stiffness : SNAP_BACK_STIFFNESS;
            this.dampingRatio = (isFinite(dampingRatio) && dampingRatio >= 0.0) ? dampingRatio : 1.0;
        }

        public void step(double dtSec) {
            if (!isFinite(dtSec) || dtSec <= 0.0) return;
            double dt = Math.min(dtSec, MAX_DT_SEC);

            double x0 = position - target;
            double v0 = velocity;
            double omega0 = Math.sqrt(stiffness);
            double zeta = dampingRatio;

            double x;
            double v;

            if (Math.abs(zeta - 1.0) < 1e-4) {
                // Critically damped
                double decay = Math.exp(-omega0 * dt);
                double c2 = v0 + omega0 * x0;
                double inner = x0 + c2 * dt;
                x = inner * decay;
                v = (c2 - omega0 * inner) * decay;
            } else if (zeta < 1.0) {
                // Underdamped
                double omegaD = omega0 * Math.sqrt(1.0 - zeta * zeta);
                double decay = Math.exp(-zeta * omega0 * dt);
                double c1 = x0;
                double c2 = (v0 + zeta * omega0 * x0) / omegaD;
                double cos = Math.cos(omegaD * dt);
                double sin = Math.sin(omegaD * dt);
                x = decay * (c1 * cos + c2 * sin);
                v = decay * ((c2 * omegaD - zeta * omega0 * c1) * cos
                        - (c1 * omegaD + zeta * omega0 * c2) * sin);
            } else {
                // Overdamped
                double s = Math.sqrt(zeta * zeta - 1.0);
                double r1 = -omega0 * (zeta - s);
                double r2 = -omega0 * (zeta + s);
                double denom = r2 - r1;
                double c2 = Math.abs(denom) > 1e-12 ? (v0 - r1 * x0) / denom : 0.0;
                double c1 = x0 - c2;
                double e1 = Math.exp(r1 * dt);
                double e2 = Math.exp(r2 * dt);
                x = c1 * e1 + c2 * e2;
                v = c1 * r1 * e1 + c2 * r2 * e2;
            }

            if (!isFinite(x) || !isFinite(v)) {
                position = target;
                velocity = 0.0;
            } else {
                position = target + x;
                velocity = v;
            }
        }

        public boolean isSettled(double positionThreshold, double velocityThreshold) {
            return Math.abs(position - target) <= positionThreshold
                    && Math.abs(velocity) <= velocityThreshold;
        }

        public boolean isAtRest() {
            return isSettled(0.5, 8.0);
        }

        private static boolean isFinite(double val) {
            return !Double.isNaN(val) && !Double.isInfinite(val);
        }

        private static double finiteOrZero(double val) {
            return isFinite(val) ? val : 0.0;
        }
    }

    // =========================================================================
    // Pure Math Helpers (unit-testable on host JVM)
    // =========================================================================

    public static final class ZoomTransform {
        public final float translationX;
        public final float translationY;
        public final float scaleX;
        public final float scaleY;
        public final boolean valid;

        public ZoomTransform(float translationX, float translationY,
                             float scaleX, float scaleY, boolean valid) {
            this.translationX = translationX;
            this.translationY = translationY;
            this.scaleX = scaleX;
            this.scaleY = scaleY;
            this.valid = valid;
        }
    }

    public static float clamp(float value, float min, float max) {
        if (Float.isNaN(value)) return min;
        if (value < min) return min;
        if (value > max) return max;
        return value;
    }

    public static float computeDragProgress(float dy, int height) {
        if (height <= 0 || Float.isNaN(dy) || Float.isInfinite(dy)) return 0f;
        return clamp(Math.abs(dy) / (float) height, 0f, 1f);
    }

    /** Progressive shrink: 1.0 at rest (dy = 0) down to 0.88 at |dy| >= height. */
    public static float computeDragScale(float dy, int height) {
        float progress = computeDragProgress(dy, height);
        return 1.0f - (1.0f - MIN_DRAG_SCALE) * progress;
    }

    /** Progressive corner radius in dp: 0dp at rest up to 24dp at |dy| >= height. */
    public static float computeCornerRadiusDp(float dy, int height) {
        float progress = computeDragProgress(dy, height);
        return MAX_CORNER_DP * progress;
    }

    /** Backdrop wash alpha fraction: 1.0 at rest fading toward 0.15 at full height drag. */
    public static float computeBackdropAlpha(float dy, int height) {
        float progress = computeDragProgress(dy, height);
        return clamp(1.0f - 0.85f * progress, 0.15f, 1.0f);
    }

    /**
     * Computes center-pivot translation & uniform scale to map a fullscreen destination view
     * onto a source thumbnail screen rect.
     */
    public static ZoomTransform computeZoomTransform(int srcLeft, int srcTop, int srcRight, int srcBottom,
                                                     int dstLeft, int dstTop, int dstRight, int dstBottom) {
        float srcW = srcRight - srcLeft;
        float srcH = srcBottom - srcTop;
        float dstW = dstRight - dstLeft;
        float dstH = dstBottom - dstTop;
        if (srcW <= 0f || srcH <= 0f || dstW <= 0f || dstH <= 0f) {
            return new ZoomTransform(0f, 0f, 1f, 1f, false);
        }
        float srcCx = srcLeft + srcW * 0.5f;
        float srcCy = srcTop + srcH * 0.5f;
        float dstCx = dstLeft + dstW * 0.5f;
        float dstCy = dstTop + dstH * 0.5f;
        float rawScale = Math.max(srcW / dstW, srcH / dstH);
        float scale = clamp(rawScale, MIN_ZOOM_SCALE, 1.0f);
        return new ZoomTransform(srcCx - dstCx, srcCy - dstCy, scale, scale, true);
    }

    /** Lightweight heuristic to avoid running zoom transitions on video URLs. */
    public static boolean isLikelyVideoUrl(String url) {
        if (url == null || url.isEmpty()) return false;
        String lower = url.toLowerCase(Locale.ROOT);
        int q = lower.indexOf('?');
        String path = q >= 0 ? lower.substring(0, q) : lower;
        if (path.endsWith(".mp4") || path.endsWith(".m3u8") || path.endsWith(".webm")
                || path.endsWith(".mov") || path.endsWith(".mkv") || path.endsWith(".gifv")) {
            return true;
        }
        return lower.contains("v.redd.it/")
                || lower.contains("redgifs.com/")
                || lower.contains("gfycat.com/")
                || lower.contains("streamable.com/");
    }

    // =========================================================================
    // #3 Progressive Drag Visuals & Velocity-Preserving Spring Dismiss API
    // =========================================================================

    public static void applyDragVisuals(View sheet, float dy, int height) {
        if (sheet == null) return;
        try {
            int h = height > 0 ? height : Math.max(1, sheet.getHeight());
            float scale = computeDragScale(dy, h);
            sheet.setScaleX(scale);
            sheet.setScaleY(scale);

            if (Build.VERSION.SDK_INT >= 21) {
                float density = sheet.getResources() != null
                        ? sheet.getResources().getDisplayMetrics().density : 1f;
                float radiusPx = computeCornerRadiusDp(dy, h) * density;
                applyCornerRadiusPx(sheet, radiusPx);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void applyCornerRadiusPx(View view, float radiusPx) {
        if (Build.VERSION.SDK_INT < 21 || view == null) return;
        RoundedOutlineProvider provider = view.getTag(OUTLINE_TAG) instanceof RoundedOutlineProvider
                ? (RoundedOutlineProvider) view.getTag(OUTLINE_TAG)
                : null;
        if (radiusPx <= 0.05f) {
            if (provider != null && provider.radiusPx > 0f) {
                provider.radiusPx = 0f;
                view.setClipToOutline(false);
                view.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
                view.invalidateOutline();
            } else if (view.getClipToOutline()) {
                view.setClipToOutline(false);
            }
            return;
        }
        if (provider == null) {
            provider = new RoundedOutlineProvider();
            view.setTag(OUTLINE_TAG, provider);
        }
        if (view.getOutlineProvider() != provider) {
            provider.radiusPx = radiusPx;
            view.setOutlineProvider(provider);
            view.setClipToOutline(true);
            view.invalidateOutline();
        } else if (Math.abs(provider.radiusPx - radiusPx) >= OUTLINE_UPDATE_EPSILON_PX) {
            provider.radiusPx = radiusPx;
            if (!view.getClipToOutline()) view.setClipToOutline(true);
            view.invalidateOutline();
        }
    }

    private static final class RoundedOutlineProvider extends ViewOutlineProvider {
        float radiusPx;

        @Override
        public void getOutline(View view, Outline outline) {
            if (view == null || outline == null) return;
            int w = view.getWidth();
            int h = view.getHeight();
            if (w <= 0 || h <= 0) {
                outline.setEmpty();
                return;
            }
            outline.setRoundRect(0, 0, w, h, Math.max(0f, radiusPx));
        }
    }

    public static void springSnapBack(View sheet, ColorDrawable wash,
                                      float startY, float velocityY, Runnable onEnd) {
        if (sheet == null) {
            runSafe(onEnd);
            return;
        }
        try {
            cancelRunning(sheet);
            final int height = Math.max(1, sheet.getHeight());
            if (!isSpringDismissEnabled(sheet.getContext()) || !shouldAnimate(sheet.getContext())) {
                sheet.setTranslationY(0f);
                applyDragVisuals(sheet, 0f, height);
                if (wash != null) wash.setAlpha(255);
                runSafe(onEnd);
                return;
            }
            ensureDetachCleanup(sheet);
            final int token = nextToken(sheet);
            final SpringState spring = new SpringState(
                    startY, velocityY, 0.0, SNAP_BACK_STIFFNESS, SNAP_BACK_DAMPING);
            final WeakReference<View> sheetRef = new WeakReference<>(sheet);
            final WeakReference<ColorDrawable> washRef = wash != null ? new WeakReference<>(wash) : null;
            final int startWashAlpha = wash != null ? wash.getAlpha() : 255;
            final float absStart = Math.max(1f, Math.abs(startY));

            final ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
            animator.setDuration(SPRING_MAX_DURATION_MS);
            animator.setInterpolator(new LinearInterpolator());
            final long[] lastPlayMs = {0L};
            final boolean[] finished = {false};

            animator.addUpdateListener(anim -> {
                if (finished[0]) return;
                View v = sheetRef.get();
                if (v == null || !hasToken(v, token)) {
                    finished[0] = true;
                    anim.cancel();
                    return;
                }
                long nowMs = anim.getCurrentPlayTime();
                double dtSec = (nowMs - lastPlayMs[0]) / 1000.0;
                lastPlayMs[0] = nowMs;
                if (dtSec > 0.0) {
                    spring.step(dtSec);
                }
                float y = (float) spring.position;
                v.setTranslationY(y);
                applyDragVisuals(v, y, height);
                if (washRef != null) {
                    ColorDrawable w = washRef.get();
                    if (w != null) {
                        float progress = clamp(1f - Math.abs(y) / absStart, 0f, 1f);
                        w.setAlpha(Math.round(startWashAlpha + (255 - startWashAlpha) * progress));
                    }
                }
                if (spring.isAtRest()) {
                    finished[0] = true;
                    anim.cancel();
                }
            });
            animator.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    View v = sheetRef.get();
                    if (v == null) return;
                    if (RUNNING_ANIMATORS.get(v) == animation) RUNNING_ANIMATORS.remove(v);
                    if (!hasToken(v, token)) return;
                    v.setTranslationY(0f);
                    applyDragVisuals(v, 0f, height);
                    if (washRef != null) {
                        ColorDrawable w = washRef.get();
                        if (w != null) w.setAlpha(255);
                    }
                    runSafe(onEnd);
                }
            });
            RUNNING_ANIMATORS.put(sheet, animator);
            animator.start();
        } catch (Throwable ignored) {
            runSafe(onEnd);
        }
    }

    public static void springDismiss(View sheet, ColorDrawable wash,
                                     float startY, float velocityY, int height, Runnable onEnd) {
        if (sheet == null) {
            runSafe(onEnd);
            return;
        }
        try {
            cancelRunning(sheet);
            final int h = height > 0 ? height : Math.max(1, sheet.getHeight());
            if (!isSpringDismissEnabled(sheet.getContext()) || !shouldAnimate(sheet.getContext())) {
                if (wash != null) wash.setAlpha(0);
                runSafe(onEnd);
                return;
            }
            ensureDetachCleanup(sheet);
            final int token = nextToken(sheet);
            final float sign = Math.abs(startY) > 1f
                    ? Math.signum(startY)
                    : (velocityY < 0f ? -1f : 1f);
            final float targetY = sign * (h * 1.15f);
            double initVel = velocityY;
            if (Math.signum(velocityY) != sign || Math.abs(velocityY) < h * 1.2f) {
                initVel = sign * Math.max(Math.abs(velocityY), h * 2.0);
            }
            final SpringState spring = new SpringState(
                    startY, initVel, targetY, DISMISS_STIFFNESS, DISMISS_DAMPING);
            final WeakReference<View> sheetRef = new WeakReference<>(sheet);
            final WeakReference<ColorDrawable> washRef = wash != null ? new WeakReference<>(wash) : null;
            final int startWashAlpha = wash != null ? wash.getAlpha() : 255;
            final float remain = Math.max(1f, Math.abs(targetY - startY));

            final ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
            animator.setDuration(SPRING_MAX_DURATION_MS);
            animator.setInterpolator(new LinearInterpolator());
            final long[] lastPlayMs = {0L};
            final boolean[] finished = {false};

            animator.addUpdateListener(anim -> {
                if (finished[0]) return;
                View v = sheetRef.get();
                if (v == null || !hasToken(v, token)) {
                    finished[0] = true;
                    anim.cancel();
                    return;
                }
                long nowMs = anim.getCurrentPlayTime();
                double dtSec = (nowMs - lastPlayMs[0]) / 1000.0;
                lastPlayMs[0] = nowMs;
                if (dtSec > 0.0) {
                    spring.step(dtSec);
                }
                float y = (float) spring.position;
                v.setTranslationY(y);
                applyDragVisuals(v, y, h);
                if (washRef != null) {
                    ColorDrawable w = washRef.get();
                    if (w != null) {
                        float t = clamp(Math.abs(y - startY) / remain, 0f, 1f);
                        w.setAlpha(Math.round(startWashAlpha * (1f - t)));
                    }
                }
                if (Math.abs(y) >= h * 1.02f || spring.isSettled(2.0, 20.0)) {
                    finished[0] = true;
                    anim.cancel();
                }
            });
            animator.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    View v = sheetRef.get();
                    if (v == null) return;
                    if (RUNNING_ANIMATORS.get(v) == animation) RUNNING_ANIMATORS.remove(v);
                    if (!hasToken(v, token)) return;
                    if (washRef != null) {
                        ColorDrawable w = washRef.get();
                        if (w != null) w.setAlpha(0);
                    }
                    runSafe(onEnd);
                }
            });
            RUNNING_ANIMATORS.put(sheet, animator);
            animator.start();
        } catch (Throwable ignored) {
            runSafe(onEnd);
        }
    }

    // =========================================================================
    // #2 Photo/Album Zoom-from-Thumbnail Shared-Element Transition
    // =========================================================================

    /** Records the tapped thumbnail's screen bounds in a short-TTL (2s) slot. */
    public static void recordSourceView(View view) {
        if (view == null) return;
        try {
            if (!isMediaZoomEnabled(view.getContext())) {
                clearSource();
                return;
            }
            if (!view.isShown() || view.getWidth() <= 0 || view.getHeight() <= 0) {
                return;
            }
            int[] loc = new int[2];
            view.getLocationOnScreen(loc);
            int l = loc[0];
            int t = loc[1];
            int r = l + view.getWidth();
            int b = t + view.getHeight();
            if (r <= l || b <= t) return;
            synchronized (SRC_LOCK) {
                sSrcLeft = l;
                sSrcTop = t;
                sSrcRight = r;
                sSrcBottom = b;
                sSrcTimeMs = SystemClock.uptimeMillis();
                sHasSource = true;
            }
        } catch (Throwable ignored) {
        }
    }

    private static void clearSource() {
        synchronized (SRC_LOCK) {
            sHasSource = false;
        }
    }

    private static Rect consumeSourceRect() {
        synchronized (SRC_LOCK) {
            if (!sHasSource) return null;
            sHasSource = false;
            if (SystemClock.uptimeMillis() - sSrcTimeMs > SOURCE_TTL_MS) {
                return null;
            }
            return new Rect(sSrcLeft, sSrcTop, sSrcRight, sSrcBottom);
        }
    }

    /** Called from PhotoViewer.A3() and end of BaseAlbumActivity.onCreate(). */
    public static void onViewerCreate(Activity activity) {
        if (activity == null) return;
        try {
            if (!isMediaZoomEnabled(activity) || !shouldAnimate(activity)) {
                clearSource();
                return;
            }
            Rect src = consumeSourceRect();
            if (src == null) return;
            if (!isAlbumActivity(activity) && isVideoIntent(activity)) {
                return;
            }

            final Window window = activity.getWindow();
            if (window == null) return;
            final View decor = window.getDecorView();
            if (decor == null) return;

            ACTIVE_SOURCES.put(activity, new Rect(src));
            activity.overridePendingTransition(0, 0);

            final WeakReference<Activity> actRef = new WeakReference<>(activity);
            final WeakReference<View> decorRef = new WeakReference<>(decor);
            final Rect sourceCopy = new Rect(src);

            final ViewTreeObserver vto = decor.getViewTreeObserver();
            if (vto == null || !vto.isAlive()) return;
            vto.addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
                private boolean handled;

                @Override
                public boolean onPreDraw() {
                    if (handled) return true;
                    handled = true;
                    try {
                        View d = decorRef.get();
                        if (d != null && d.getViewTreeObserver().isAlive()) {
                            d.getViewTreeObserver().removeOnPreDrawListener(this);
                        }
                        Activity a = actRef.get();
                        if (a == null || a.isFinishing() || d == null) return true;
                        // Strictly photos only: NEVER animate when videoView is visible.
                        if (isVideoViewVisible(a, d)) {
                            ACTIVE_SOURCES.remove(a);
                            return true;
                        }
                        View sheet = viewerSheet(a);
                        if (sheet == null || sheet.getWidth() <= 0 || sheet.getHeight() <= 0) {
                            ACTIVE_SOURCES.remove(a);
                            return true;
                        }
                        playZoomEnter(a, d, sheet, sourceCopy);
                    } catch (Throwable ignored) {
                    }
                    return true;
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private static void playZoomEnter(Activity activity, View decor, View sheet, Rect src) {
        int[] loc = new int[2];
        sheet.getLocationOnScreen(loc);
        ZoomTransform t = computeZoomTransform(
                src.left, src.top, src.right, src.bottom,
                loc[0], loc[1], loc[0] + sheet.getWidth(), loc[1] + sheet.getHeight());
        if (!t.valid) {
            ACTIVE_SOURCES.remove(activity);
            return;
        }

        makeWindowTranslucent(activity);
        final Window window = activity.getWindow();
        final ColorDrawable backdrop = new ColorDrawable(Color.BLACK);
        backdrop.setAlpha(0);
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        }
        decor.setBackground(backdrop);

        cancelRunning(sheet);
        ensureDetachCleanup(sheet);
        final int token = nextToken(sheet);

        sheet.setPivotX(sheet.getWidth() * 0.5f);
        sheet.setPivotY(sheet.getHeight() * 0.5f);
        sheet.setTranslationX(t.translationX);
        sheet.setTranslationY(t.translationY);
        sheet.setScaleX(t.scaleX);
        sheet.setScaleY(t.scaleY);

        final SpringState spring = new SpringState(0.0, 0.0, 1.0, ZOOM_STIFFNESS, ZOOM_DAMPING);
        final WeakReference<Activity> actRef = new WeakReference<>(activity);
        final WeakReference<View> sheetRef = new WeakReference<>(sheet);
        final WeakReference<View> decorRef = new WeakReference<>(decor);
        final WeakReference<ColorDrawable> bgRef = new WeakReference<>(backdrop);

        final ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(500L);
        animator.setInterpolator(new LinearInterpolator());
        final long[] lastPlayMs = {0L};
        final boolean[] finished = {false};

        animator.addUpdateListener(anim -> {
            if (finished[0]) return;
            View v = sheetRef.get();
            if (v == null || !hasToken(v, token)) {
                finished[0] = true;
                anim.cancel();
                return;
            }
            Activity a = actRef.get();
            View d = decorRef.get();
            if (a != null && d != null && isVideoViewVisible(a, d)) {
                // Video appeared mid-transition: snap straight to fullscreen and restore black.
                finished[0] = true;
                ACTIVE_SOURCES.remove(a);
                anim.cancel();
                return;
            }
            long nowMs = anim.getCurrentPlayTime();
            double dtSec = (nowMs - lastPlayMs[0]) / 1000.0;
            lastPlayMs[0] = nowMs;
            if (dtSec > 0.0) spring.step(dtSec);
            float p = (float) spring.position;
            float inv = 1f - p;
            v.setTranslationX(t.translationX * inv);
            v.setTranslationY(t.translationY * inv);
            v.setScaleX(t.scaleX + (1f - t.scaleX) * p);
            v.setScaleY(t.scaleY + (1f - t.scaleY) * p);
            ColorDrawable bg = bgRef.get();
            if (bg != null) {
                bg.setAlpha(Math.round(255f * clamp(p, 0f, 1f)));
            }
            if (spring.isSettled(0.002, 0.02)) {
                finished[0] = true;
                anim.cancel();
            }
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                View v = sheetRef.get();
                if (v == null) return;
                if (RUNNING_ANIMATORS.get(v) == animation) RUNNING_ANIMATORS.remove(v);
                if (!hasToken(v, token)) return;
                v.setTranslationX(0f);
                v.setTranslationY(0f);
                v.setScaleX(1f);
                v.setScaleY(1f);
                ColorDrawable bg = bgRef.get();
                if (bg != null) bg.setAlpha(255);
                Activity a = actRef.get();
                View d = decorRef.get();
                if (a != null && d != null) {
                    restoreOpaqueBackdrop(a, d);
                }
            }
        });
        RUNNING_ANIMATORS.put(sheet, animator);
        animator.start();
    }

    /**
     * Intercepts PhotoViewer.finish() / BaseAlbumActivity.finish() to zoom/fade smoothly back
     * into the thumbnail for photos only. Returns true when exit animation was started.
     */
    public static boolean interceptFinish(Activity activity) {
        if (activity == null) return false;
        try {
            if (Boolean.TRUE.equals(FINISHING.get(activity))) return false;
            Rect src = ACTIVE_SOURCES.remove(activity);
            if (src == null) return false;
            if (!isMediaZoomEnabled(activity) || !shouldAnimate(activity)) return false;
            if (activity.isFinishing()) return false;
            final Window window = activity.getWindow();
            if (window == null) return false;
            final View decor = window.getDecorView();
            if (decor == null || isVideoViewVisible(activity, decor)) return false;
            final View sheet = viewerSheet(activity);
            if (sheet == null || sheet.getWidth() <= 0 || sheet.getHeight() <= 0) return false;
            // Already dragged away by swipe-to-dismiss: let normal finish proceed immediately.
            if (Math.abs(sheet.getTranslationY()) > 4f || Math.abs(sheet.getTranslationX()) > 4f) {
                return false;
            }

            final boolean zoomToRect = !isAlbumActivity(activity) || getAlbumPageIndex(activity) == 0;
            int[] loc = new int[2];
            sheet.getLocationOnScreen(loc);
            final ZoomTransform target = zoomToRect
                    ? computeZoomTransform(
                    src.left, src.top, src.right, src.bottom,
                    loc[0], loc[1], loc[0] + sheet.getWidth(), loc[1] + sheet.getHeight())
                    : new ZoomTransform(0f, 0f, 0.88f, 0.88f, true);
            if (!target.valid) return false;

            FINISHING.put(activity, Boolean.TRUE);
            makeWindowTranslucent(activity);
            final ColorDrawable backdrop = new ColorDrawable(Color.BLACK);
            backdrop.setAlpha(255);
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            decor.setBackground(backdrop);

            cancelRunning(sheet);
            ensureDetachCleanup(sheet);
            final int token = nextToken(sheet);

            sheet.setPivotX(sheet.getWidth() * 0.5f);
            sheet.setPivotY(sheet.getHeight() * 0.5f);

            final WeakReference<Activity> actRef = new WeakReference<>(activity);
            final WeakReference<View> sheetRef = new WeakReference<>(sheet);
            final WeakReference<ColorDrawable> bgRef = new WeakReference<>(backdrop);

            final ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
            animator.setDuration(ZOOM_EXIT_MAX_DURATION_MS);
            animator.setInterpolator(new android.view.animation.DecelerateInterpolator(1.6f));
            animator.addUpdateListener(anim -> {
                View v = sheetRef.get();
                if (v == null || !hasToken(v, token)) {
                    anim.cancel();
                    return;
                }
                float p = (Float) anim.getAnimatedValue();
                v.setTranslationX(target.translationX * p);
                v.setTranslationY(target.translationY * p);
                v.setScaleX(1f + (target.scaleX - 1f) * p);
                v.setScaleY(1f + (target.scaleY - 1f) * p);
                v.setAlpha(1f - p);
                ColorDrawable bg = bgRef.get();
                if (bg != null) {
                    bg.setAlpha(Math.round(255f * (1f - p)));
                }
            });
            animator.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    View v = sheetRef.get();
                    if (v != null && RUNNING_ANIMATORS.get(v) == animation) {
                        RUNNING_ANIMATORS.remove(v);
                    }
                    Activity a = actRef.get();
                    if (a != null && !a.isFinishing()) {
                        a.finish();
                        a.overridePendingTransition(0, 0);
                    }
                }
            });
            RUNNING_ANIMATORS.put(sheet, animator);
            animator.start();
            return true;
        } catch (Throwable ignored) {
            FINISHING.put(activity, Boolean.TRUE);
            return false;
        }
    }

    // =========================================================================
    // Internals
    // =========================================================================

    private static View viewerSheet(Activity activity) {
        View content = activity.findViewById(android.R.id.content);
        if (content instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) content;
            if (group.getChildCount() > 0) return group.getChildAt(0);
        }
        return content;
    }

    private static boolean isVideoIntent(Activity activity) {
        try {
            if (activity.getIntent() == null) return false;
            String url = activity.getIntent().getStringExtra("url");
            String efu = activity.getIntent().getStringExtra("efu");
            return isLikelyVideoUrl(url) || isLikelyVideoUrl(efu);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isVideoViewVisible(Activity activity, View root) {
        try {
            if (sVideoViewId < 0) {
                sVideoViewId = activity.getResources().getIdentifier(
                        "videoView", "id", activity.getPackageName());
            }
            if (sVideoViewId == 0) return false;
            View video = root.findViewById(sVideoViewId);
            return video != null && video.getVisibility() == View.VISIBLE;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static int getAlbumPageIndex(Activity activity) {
        try {
            if (sViewPagerId < 0) {
                sViewPagerId = activity.getResources().getIdentifier(
                        "viewPager", "id", activity.getPackageName());
            }
            if (sViewPagerId == 0) return 0;
            View pager = activity.findViewById(sViewPagerId);
            if (pager == null) return 0;
            if (!sGetCurrentItemResolved) {
                sGetCurrentItemResolved = true;
                try {
                    sGetCurrentItem = pager.getClass().getMethod("getCurrentItem");
                } catch (Throwable ignored) {
                }
            }
            if (sGetCurrentItem != null) {
                Object val = sGetCurrentItem.invoke(pager);
                if (val instanceof Integer) return (Integer) val;
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    private static boolean isAlbumActivity(Activity activity) {
        for (Class<?> c = activity.getClass(); c != null; c = c.getSuperclass()) {
            if (c.getName().endsWith("BaseAlbumActivity")) return true;
        }
        return false;
    }

    private static void makeWindowTranslucent(Activity activity) {
        try {
            if (!sTranslucentMethodResolved) {
                sTranslucentMethodResolved = true;
                try {
                    sJoeyMakeTranslucent = Class.forName("zd.p1")
                            .getMethod("b", Activity.class);
                } catch (Throwable ignored) {
                }
            }
            if (sJoeyMakeTranslucent != null) {
                sJoeyMakeTranslucent.invoke(null, activity);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void restoreOpaqueBackdrop(Activity activity, View decor) {
        try {
            if (decor != null) {
                Drawable bg = decor.getBackground();
                if (bg instanceof ColorDrawable) {
                    ((ColorDrawable) bg).setAlpha(255);
                } else {
                    decor.setBackgroundColor(Color.BLACK);
                }
            }
            PredictiveBack.onSwipeDragCancel(activity);
        } catch (Throwable ignored) {
        }
    }

    /** Cancels any active spring or zoom animator on the given view and suppresses its onEnd callback. */
    public static void cancel(View view) {
        if (view == null) return;
        try {
            nextToken(view);
            cancelRunning(view);
        } catch (Throwable ignored) {
        }
    }

    private static void cancelRunning(View view) {
        ValueAnimator running = RUNNING_ANIMATORS.remove(view);
        if (running != null) {
            running.cancel();
        }
    }

    private static int nextToken(View view) {
        int token = ++sAnimTokenSeq;
        view.setTag(ANIM_TOKEN_TAG, token);
        return token;
    }

    private static boolean hasToken(View view, int token) {
        Object tag = view.getTag(ANIM_TOKEN_TAG);
        return tag instanceof Integer && ((Integer) tag) == token;
    }

    private static void ensureDetachCleanup(View view) {
        if (DETACH_HOOKED.containsKey(view)) return;
        DETACH_HOOKED.put(view, Boolean.TRUE);
        view.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                try {
                    cancelRunning(v);
                } catch (Throwable ignored) {
                }
            }
        });
    }

    private static void runSafe(Runnable runnable) {
        if (runnable == null) return;
        try {
            runnable.run();
        } catch (Throwable ignored) {
        }
    }
}
