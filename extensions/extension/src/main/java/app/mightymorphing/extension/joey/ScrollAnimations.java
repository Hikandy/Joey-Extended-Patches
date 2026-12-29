package app.mightymorphing.extension.joey;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.LinearInterpolator;
import android.widget.EdgeEffect;
import android.widget.ImageView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Scroll & loading motion enhancements for Joey:
 * 1. Modern rubber-band stretch overscroll (EdgeEffect subclass suppressing glow).
 * 2. Smooth, crisp comment thread collapse & expand (140-150 ms, no change flicker).
 * 3. Subtle GPU-composited shimmer loading placeholders for uncached feed/comment images.
 *
 * All animations are pure RenderThread/property or single-shader matrix translations,
 * respect Animator Duration Scale and Battery Saver, cancel immediately on detach/recycle,
 * and never run idle timers or background polling loops.
 */
@SuppressWarnings("unused")
public final class ScrollAnimations {
    static final String PREFS_NAME = "mighty_morphing";
    static final String KEY_STRETCH_OVERSCROLL = "anim_stretch_overscroll";
    static final String KEY_COMMENT_COLLAPSE = "anim_comment_collapse";
    static final String KEY_SHIMMER_LOADING = "anim_shimmer_loading";

    static final boolean DEFAULT_STRETCH_OVERSCROLL = true;
    static final boolean DEFAULT_COMMENT_COLLAPSE = true;
    static final boolean DEFAULT_SHIMMER_LOADING = true;

    static final float MAX_STRETCH_SCALE = 1.08f;
    static final float STRETCH_RESISTANCE = 0.55f;
    static final float SPRING_STIFFNESS = 260f;
    static final float SPRING_DAMPING_RATIO = 0.88f;
    static final float MAX_ABSORB_PULL = 0.36f;
    static final float SHIMMER_BAND_FRACTION = 0.65f;
    static final long SHIMMER_DURATION_MS = 1200L;
    static final int SHIMMER_MAX_REPEATS = 6;

    static final long COMMENT_ADD_DURATION_MS = 150L;
    static final long COMMENT_REMOVE_DURATION_MS = 140L;
    static final long COMMENT_MOVE_DURATION_MS = 150L;
    static final long COMMENT_CHANGE_DURATION_MS = 0L;
    static final int MAX_COMMENT_ANIM_DURATION_MS = 160;

    private static final int DIRECTION_TOP = 1;
    private static final int DIRECTION_BOTTOM = 3;
    private static final int MIN_SHIMMER_SIZE_DP = 48;

    private static final int DARK_BASE_COLOR = 0xFF1E1F24;
    private static final int DARK_HIGHLIGHT_COLOR = 0xFF2F3139;
    private static final int LIGHT_BASE_COLOR = 0xFFE6E8EC;
    private static final int LIGHT_HIGHLIGHT_COLOR = 0xFFF4F5F7;

    private static volatile boolean sPrefsLoaded;
    private static volatile boolean sStretchEnabled = DEFAULT_STRETCH_OVERSCROLL;
    private static volatile boolean sCommentCollapseEnabled = DEFAULT_COMMENT_COLLAPSE;
    private static volatile boolean sShimmerEnabled = DEFAULT_SHIMMER_LOADING;

    // Strong reference prevents SharedPreferences WeakHashMap from GC'ing the listener.
    private static SharedPreferences.OnSharedPreferenceChangeListener sPrefListener;

    private static volatile AnimatorReflection sAnimatorRefl;
    private static volatile boolean sAnimatorReflTried;
    private static volatile Field sCommentAnimRvField;
    private static volatile boolean sCommentAnimRvFieldTried;

    private static final Set<View> sTrackedStretchViews =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    private static final WeakHashMap<View, WeakReference<ShimmerDrawable>> sActiveShimmers =
            new WeakHashMap<>();

    private static final int TAG_STRETCH_TOP = 0x4D4D5301;
    private static final int TAG_STRETCH_BOTTOM = 0x4D4D5302;

    private ScrollAnimations() {
    }

    // -------------------------------------------------------------------------
    // Preferences & Motion Safety
    // -------------------------------------------------------------------------

    private static void ensurePrefsLoaded(Context context) {
        if (sPrefsLoaded || context == null) return;
        synchronized (ScrollAnimations.class) {
            if (sPrefsLoaded) return;
            try {
                Context app = context.getApplicationContext();
                if (app == null) app = context;
                SharedPreferences prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                sStretchEnabled = prefs.getBoolean(KEY_STRETCH_OVERSCROLL, DEFAULT_STRETCH_OVERSCROLL);
                sCommentCollapseEnabled = prefs.getBoolean(KEY_COMMENT_COLLAPSE, DEFAULT_COMMENT_COLLAPSE);
                sShimmerEnabled = prefs.getBoolean(KEY_SHIMMER_LOADING, DEFAULT_SHIMMER_LOADING);
                if (sPrefListener == null) {
                    sPrefListener = (sp, key) -> {
                        if (KEY_STRETCH_OVERSCROLL.equals(key)) {
                            sStretchEnabled = sp.getBoolean(KEY_STRETCH_OVERSCROLL, DEFAULT_STRETCH_OVERSCROLL);
                        } else if (KEY_COMMENT_COLLAPSE.equals(key)) {
                            sCommentCollapseEnabled = sp.getBoolean(KEY_COMMENT_COLLAPSE, DEFAULT_COMMENT_COLLAPSE);
                        } else if (KEY_SHIMMER_LOADING.equals(key)) {
                            sShimmerEnabled = sp.getBoolean(KEY_SHIMMER_LOADING, DEFAULT_SHIMMER_LOADING);
                        }
                    };
                    prefs.registerOnSharedPreferenceChangeListener(sPrefListener);
                }
                sPrefsLoaded = true;
            } catch (Throwable ignored) {
            }
        }
    }

    public static boolean isStretchOverscrollEnabled(Context context) {
        ensurePrefsLoaded(context);
        return sStretchEnabled;
    }

    public static void setStretchOverscrollEnabled(Context context, boolean enabled) {
        sStretchEnabled = enabled;
        savePref(context, KEY_STRETCH_OVERSCROLL, enabled);
    }

    public static boolean isCommentCollapseEnabled(Context context) {
        ensurePrefsLoaded(context);
        return sCommentCollapseEnabled;
    }

    public static void setCommentCollapseEnabled(Context context, boolean enabled) {
        sCommentCollapseEnabled = enabled;
        savePref(context, KEY_COMMENT_COLLAPSE, enabled);
    }

    public static boolean isShimmerLoadingEnabled(Context context) {
        ensurePrefsLoaded(context);
        return sShimmerEnabled;
    }

    public static void setShimmerLoadingEnabled(Context context, boolean enabled) {
        sShimmerEnabled = enabled;
        savePref(context, KEY_SHIMMER_LOADING, enabled);
    }

    private static void savePref(Context context, String key, boolean value) {
        if (context == null) return;
        try {
            ensurePrefsLoaded(context);
            Context app = context.getApplicationContext();
            if (app == null) app = context;
            app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(key, value)
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    public static boolean shouldAnimate(Context context) {
        if (context == null) return false;
        try {
            float scale = Settings.Global.getFloat(
                    context.getContentResolver(),
                    Settings.Global.ANIMATOR_DURATION_SCALE,
                    1f
            );
            boolean powerSave = false;
            if (Build.VERSION.SDK_INT >= 21) {
                Context app = context.getApplicationContext();
                Object svc = (app != null ? app : context).getSystemService(Context.POWER_SERVICE);
                if (svc instanceof PowerManager) {
                    powerSave = ((PowerManager) svc).isPowerSaveMode();
                }
            }
            return shouldAnimateValues(scale, powerSave);
        } catch (Throwable t) {
            return false;
        }
    }

    static boolean shouldAnimateValues(float animatorDurationScale, boolean powerSaveMode) {
        return !powerSaveMode
                && !Float.isNaN(animatorDurationScale)
                && animatorDurationScale > 0f;
    }

    // -------------------------------------------------------------------------
    // Pure-Java Animation Math Helpers (unit-tested on host JVM)
    // -------------------------------------------------------------------------

    /**
     * Damped hyperbolic rubber-band stretch curve mapping normalized pull [0..1]
     * to scaleY [1.0 .. MAX_STRETCH_SCALE]. Concave, monotonic, finite for all inputs.
     */
    public static float computeStretchScale(float pullDistance) {
        if (Float.isNaN(pullDistance) || pullDistance <= 0f) return 1f;
        float clamped = Math.min(pullDistance, 1f);
        float norm = (1f + STRETCH_RESISTANCE) * clamped / (clamped + STRETCH_RESISTANCE);
        return 1f + (MAX_STRETCH_SCALE - 1f) * norm;
    }

    /**
     * Converts a fling absorb velocity (px/s) into an initial normalized pull impulse.
     */
    public static float computeStretchDistanceForAbsorb(int velocityPx) {
        float absVel = Math.abs((float) velocityPx);
        if (absVel <= 0f || Float.isNaN(absVel)) return 0f;
        float norm = absVel / (absVel + 4500f);
        return Math.min(MAX_ABSORB_PULL, norm * MAX_ABSORB_PULL * 1.25f);
    }

    /**
     * Advances a damped harmonic spring targeting 0 by dtSec (clamped <= 0.05s,
     * sub-stepped at <= 1/120s for numerical stability).
     *
     * @param state two-element array [position, velocity]
     * @param dtSec frame delta in seconds
     * @return true if the spring is still in motion, false once settled at 0
     */
    public static boolean stepSpringRelease(float[] state, float dtSec) {
        if (state == null || state.length < 2) return false;
        float x = state[0];
        float v = state[1];
        if (Float.isNaN(x) || Float.isInfinite(x) || Float.isNaN(v) || Float.isInfinite(v)) {
            state[0] = 0f;
            state[1] = 0f;
            return false;
        }
        float dt = Float.isNaN(dtSec) ? 0f : Math.max(0f, Math.min(dtSec, 0.05f));
        if (dt == 0f) {
            return Math.abs(x) >= 0.001f || Math.abs(v) >= 0.005f;
        }
        int steps = Math.max(1, (int) Math.ceil(dt / (1f / 120f)));
        float h = dt / steps;
        float dampingCoeff = 2f * SPRING_DAMPING_RATIO * (float) Math.sqrt(SPRING_STIFFNESS);
        for (int i = 0; i < steps; i++) {
            float accel = -SPRING_STIFFNESS * x - dampingCoeff * v;
            v += accel * h;
            x += v * h;
            // Clamp negative overshoot so scaleY never shrinks below 1.0 during bounce-back.
            if (x < 0f) {
                x = 0f;
                v = 0f;
                break;
            }
        }
        if (Math.abs(x) < 0.001f && Math.abs(v) < 0.005f) {
            state[0] = 0f;
            state[1] = 0f;
            return false;
        }
        state[0] = x;
        state[1] = v;
        return true;
    }

    /**
     * Maps normalized shimmer phase [0..1] to the gradient's leading translation fraction
     * so the highlight band sweeps fully across the drawable without popping.
     */
    public static float computeShimmerTranslateFraction(float phase, float bandWidthFraction) {
        float p = Float.isNaN(phase) ? 0f : Math.max(0f, Math.min(1f, phase));
        float band = Float.isNaN(bandWidthFraction) ? 0.5f : Math.max(0.1f, Math.min(2f, bandWidthFraction));
        return -band + p * (1f + 2f * band);
    }

    /**
     * Clamps comment item animation duration to keep thread collapse/expand crisp.
     */
    public static int capDurationMs(int rawMs) {
        if (rawMs <= 0) return 0;
        return Math.min(rawMs, MAX_COMMENT_ANIM_DURATION_MS);
    }

    // -------------------------------------------------------------------------
    // #1 Modern Rubber-Band Stretch Overscroll
    // -------------------------------------------------------------------------

    /**
     * Hooked at the start of Landroidx/recyclerview/widget/RecyclerView$z;->a(RecyclerView, I).
     * Returns a StretchEdgeEffect for top/bottom edges, or null to fall back to default EdgeEffect.
     */
    public static EdgeEffect createEdgeEffect(View recyclerView, int direction) {
        if (recyclerView == null) return null;
        if (direction != DIRECTION_TOP && direction != DIRECTION_BOTTOM) {
            return null;
        }
        try {
            Context ctx = recyclerView.getContext();
            if (ctx == null) return null;
            ensurePrefsLoaded(ctx);
            boolean isTop = direction == DIRECTION_TOP;
            StretchEdgeEffect effect = new StretchEdgeEffect(ctx, recyclerView, isTop);
            synchronized (sTrackedStretchViews) {
                if (sTrackedStretchViews.add(recyclerView)) {
                    recyclerView.addOnAttachStateChangeListener(new DetachResetListener(recyclerView));
                }
            }
            return effect;
        } catch (Throwable t) {
            return null;
        }
    }

    private static final class DetachResetListener implements View.OnAttachStateChangeListener {
        private final WeakReference<View> viewRef;

        DetachResetListener(View view) {
            this.viewRef = new WeakReference<>(view);
        }

        @Override
        public void onViewAttachedToWindow(View v) {
        }

        @Override
        public void onViewDetachedFromWindow(View v) {
            try {
                View target = viewRef.get();
                if (target != null) {
                    cancelTagAnimator(target, TAG_STRETCH_TOP);
                    cancelTagAnimator(target, TAG_STRETCH_BOTTOM);
                    target.setScaleY(1f);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static void cancelTagAnimator(View target, int tagKey) {
        Object tag = target.getTag(tagKey);
        if (tag instanceof ValueAnimator) {
            ((ValueAnimator) tag).cancel();
            target.setTag(tagKey, null);
        }
    }

    private static final class StretchEdgeEffect extends EdgeEffect {
        private final WeakReference<View> targetRef;
        private final boolean isTop;
        private final int tagKey;
        private final float[] springState = new float[2];
        private float pullDistance;
        private ValueAnimator releaseAnimator;
        private long lastFrameNanos;
        private boolean fallbackActive;

        StretchEdgeEffect(Context context, View target, boolean isTop) {
            super(context);
            this.targetRef = new WeakReference<>(target);
            this.isTop = isTop;
            this.tagKey = isTop ? TAG_STRETCH_TOP : TAG_STRETCH_BOTTOM;
        }

        private boolean canStretch() {
            View target = targetRef.get();
            if (target == null) return false;
            return sStretchEnabled && shouldAnimate(target.getContext());
        }

        private void applyScale(View target, float distance) {
            if (distance <= 0f) {
                target.setScaleY(1f);
                return;
            }
            float pivotY = isTop ? 0f : target.getHeight();
            target.setPivotY(pivotY);
            target.setScaleY(computeStretchScale(distance));
        }

        private void cancelRelease() {
            if (releaseAnimator != null) {
                releaseAnimator.cancel();
                releaseAnimator = null;
            }
            View target = targetRef.get();
            if (target != null) {
                target.setTag(tagKey, null);
            }
        }

        private void resetToRest() {
            cancelRelease();
            pullDistance = 0f;
            springState[0] = 0f;
            springState[1] = 0f;
            View target = targetRef.get();
            if (target != null) {
                target.setScaleY(1f);
            }
        }

        @Override
        public void onPull(float deltaDistance) {
            onPull(deltaDistance, 0.5f);
        }

        @Override
        public void onPull(float deltaDistance, float displacement) {
            if (!canStretch()) {
                resetToRest();
                fallbackActive = true;
                super.onPull(deltaDistance, displacement);
                return;
            }
            fallbackActive = false;
            cancelRelease();
            View target = targetRef.get();
            if (target == null) return;
            pullDistance = Math.max(0f, Math.min(1f, pullDistance + deltaDistance));
            springState[0] = pullDistance;
            springState[1] = 0f;
            applyScale(target, pullDistance);
        }

        @Override
        public float onPullDistance(float deltaDistance, float displacement) {
            if (!canStretch()) {
                resetToRest();
                fallbackActive = true;
                if (Build.VERSION.SDK_INT >= 31) {
                    return super.onPullDistance(deltaDistance, displacement);
                }
                super.onPull(deltaDistance, displacement);
                return deltaDistance;
            }
            fallbackActive = false;
            cancelRelease();
            View target = targetRef.get();
            if (target == null) return 0f;
            float prev = pullDistance;
            float next = Math.max(0f, Math.min(1f, prev + deltaDistance));
            pullDistance = next;
            springState[0] = next;
            springState[1] = 0f;
            applyScale(target, next);
            return next - prev;
        }

        @Override
        public float getDistance() {
            if (fallbackActive) {
                if (Build.VERSION.SDK_INT >= 31) {
                    return super.getDistance();
                }
                return 0f;
            }
            return pullDistance;
        }

        @Override
        public void onAbsorb(int velocity) {
            if (!canStretch()) {
                resetToRest();
                fallbackActive = true;
                super.onAbsorb(velocity);
                return;
            }
            fallbackActive = false;
            float impulse = computeStretchDistanceForAbsorb(velocity);
            if (impulse <= 0f) return;
            pullDistance = Math.max(pullDistance, impulse);
            springState[0] = pullDistance;
            springState[1] = Math.min(1.8f, Math.abs(velocity) / 9000f);
            View target = targetRef.get();
            if (target != null) {
                applyScale(target, pullDistance);
                startSpringRelease();
            }
        }

        @Override
        public void onRelease() {
            if (fallbackActive) {
                super.onRelease();
                return;
            }
            if (pullDistance <= 0f) {
                resetToRest();
                return;
            }
            springState[0] = pullDistance;
            springState[1] = 0f;
            startSpringRelease();
        }

        private void startSpringRelease() {
            cancelRelease();
            View target = targetRef.get();
            if (target == null || !target.isAttachedToWindow()) {
                resetToRest();
                return;
            }
            if (!canStretch()) {
                resetToRest();
                return;
            }
            final ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
            // Driver ticks on vsync; we terminate as soon as stepSpringRelease reports settled.
            anim.setDuration(1000L);
            anim.setInterpolator(new LinearInterpolator());
            lastFrameNanos = System.nanoTime();
            anim.addUpdateListener(a -> {
                View v = targetRef.get();
                if (v == null || !v.isAttachedToWindow() || !canStretch()) {
                    resetToRest();
                    return;
                }
                long now = System.nanoTime();
                float dt = (now - lastFrameNanos) / 1_000_000_000f;
                lastFrameNanos = now;
                boolean running = stepSpringRelease(springState, dt);
                pullDistance = springState[0];
                applyScale(v, pullDistance);
                if (!running) {
                    a.cancel();
                }
            });
            anim.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    if (releaseAnimator == animation) {
                        releaseAnimator = null;
                        View v = targetRef.get();
                        if (v != null) {
                            v.setTag(tagKey, null);
                            if (pullDistance < 0.001f) {
                                pullDistance = 0f;
                                v.setScaleY(1f);
                            }
                        }
                    }
                }
            });
            releaseAnimator = anim;
            target.setTag(tagKey, anim);
            anim.start();
        }

        @Override
        public boolean draw(Canvas canvas) {
            if (fallbackActive) {
                return super.draw(canvas);
            }
            // Suppress semicircular glow; stretch is applied via GPU scaleY on the RecyclerView.
            return false;
        }

        @Override
        public boolean isFinished() {
            if (fallbackActive) {
                return super.isFinished();
            }
            return pullDistance <= 0f && releaseAnimator == null;
        }

        @Override
        public void finish() {
            resetToRest();
            super.finish();
        }
    }

    // -------------------------------------------------------------------------
    // #5 Smooth Comment Thread Collapse & Expand
    // -------------------------------------------------------------------------

    private static final class AnimatorReflection {
        final Method getItemAnimator;
        final Method setItemAnimator;
        final Constructor<?> defaultAnimatorCtor;
        final Field addDurationField;
        final Field removeDurationField;
        final Field moveDurationField;
        final Field changeDurationField;
        final Field supportsChangeField;

        AnimatorReflection(
                Method getItemAnimator,
                Method setItemAnimator,
                Constructor<?> defaultAnimatorCtor,
                Field addDurationField,
                Field removeDurationField,
                Field moveDurationField,
                Field changeDurationField,
                Field supportsChangeField
        ) {
            this.getItemAnimator = getItemAnimator;
            this.setItemAnimator = setItemAnimator;
            this.defaultAnimatorCtor = defaultAnimatorCtor;
            this.addDurationField = addDurationField;
            this.removeDurationField = removeDurationField;
            this.moveDurationField = moveDurationField;
            this.changeDurationField = changeDurationField;
            this.supportsChangeField = supportsChangeField;
        }
    }

    private static AnimatorReflection getAnimatorReflection(Class<?> rvClass) {
        if (sAnimatorReflTried) return sAnimatorRefl;
        synchronized (ScrollAnimations.class) {
            if (sAnimatorReflTried) return sAnimatorRefl;
            sAnimatorReflTried = true;
            try {
                Method getMethod = rvClass.getMethod("getItemAnimator");
                Class<?> baseAnimatorClass = getMethod.getReturnType();
                Method setMethod = rvClass.getMethod("setItemAnimator", baseAnimatorClass);
                Field addF = findLongField(baseAnimatorClass, "c");
                Field remF = findLongField(baseAnimatorClass, "d");
                Field movF = findLongField(baseAnimatorClass, "e");
                Field chgF = findLongField(baseAnimatorClass, "f");
                Field supF = null;
                Constructor<?> ctor = null;
                try {
                    Class<?> simpleClass = Class.forName(
                            "androidx.recyclerview.widget.u", false, rvClass.getClassLoader());
                    if (baseAnimatorClass.isAssignableFrom(simpleClass)) {
                        supF = findBooleanField(simpleClass, "g");
                    }
                } catch (Throwable ignored) {
                }
                try {
                    Class<?> defClass = Class.forName(
                            "androidx.recyclerview.widget.e", false, rvClass.getClassLoader());
                    if (baseAnimatorClass.isAssignableFrom(defClass)) {
                        ctor = defClass.getConstructor();
                    }
                } catch (Throwable ignored) {
                }
                sAnimatorRefl = new AnimatorReflection(
                        getMethod, setMethod, ctor, addF, remF, movF, chgF, supF);
            } catch (Throwable ignored) {
            }
            return sAnimatorRefl;
        }
    }

    private static Field findLongField(Class<?> cls, String name) {
        try {
            Field f = cls.getDeclaredField(name);
            if (f.getType() == long.class) {
                f.setAccessible(true);
                return f;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Field findBooleanField(Class<?> cls, String name) {
        try {
            Field f = cls.getDeclaredField(name);
            if (f.getType() == boolean.class) {
                f.setAccessible(true);
                return f;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * Hooked in Lja/h;->onActivityCreated(Bundle) and Lja/h;->I1(Z).
     * Configures a crisp GPU-composited ItemAnimator (150ms add/move, 140ms remove,
     * change animations disabled to avoid vote flicker).
     */
    public static void configureCommentAnimator(View recyclerView) {
        if (recyclerView == null) return;
        try {
            Context ctx = recyclerView.getContext();
            if (ctx == null || !isCommentCollapseEnabled(ctx)) return;
            AnimatorReflection r = getAnimatorReflection(recyclerView.getClass());
            if (r == null) return;
            Object animator = r.getItemAnimator.invoke(recyclerView);
            if (!shouldAnimate(ctx)) {
                if (animator != null) {
                    setAnimatorDurations(r, animator, 0L, 0L, 0L, 0L);
                }
                return;
            }
            if (animator == null && r.defaultAnimatorCtor != null) {
                animator = r.defaultAnimatorCtor.newInstance();
                r.setItemAnimator.invoke(recyclerView, animator);
            }
            if (animator != null) {
                setAnimatorDurations(
                        r,
                        animator,
                        COMMENT_ADD_DURATION_MS,
                        COMMENT_REMOVE_DURATION_MS,
                        COMMENT_MOVE_DURATION_MS,
                        COMMENT_CHANGE_DURATION_MS
                );
            }
        } catch (Throwable ignored) {
        }
    }

    private static void setAnimatorDurations(
            AnimatorReflection r,
            Object animator,
            long addMs,
            long removeMs,
            long moveMs,
            long changeMs
    ) {
        try {
            if (r.addDurationField != null) r.addDurationField.setLong(animator, addMs);
            if (r.removeDurationField != null) r.removeDurationField.setLong(animator, removeMs);
            if (r.moveDurationField != null) r.moveDurationField.setLong(animator, moveMs);
            if (r.changeDurationField != null) r.changeDurationField.setLong(animator, changeMs);
            if (r.supportsChangeField != null && r.supportsChangeField.getDeclaringClass().isInstance(animator)) {
                r.supportsChangeField.setBoolean(animator, false);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Hooked at the return of Llc/e;->C0(I)I (Joey's CommentAnimator duration calculator).
     * Caps overly slow 200-500ms comment fold/unfold durations to <= 160ms.
     */
    public static int capCommentAnimDuration(Object commentAnimator, int rawMs) {
        try {
            if (!sCommentCollapseEnabled) return rawMs;
            if (commentAnimator != null) {
                Context ctx = extractCommentAnimatorContext(commentAnimator);
                if (ctx != null && !shouldAnimate(ctx)) {
                    return 0;
                }
            }
            return capDurationMs(rawMs);
        } catch (Throwable t) {
            return rawMs;
        }
    }

    private static Context extractCommentAnimatorContext(Object commentAnimator) {
        if (!sCommentAnimRvFieldTried) {
            synchronized (ScrollAnimations.class) {
                if (!sCommentAnimRvFieldTried) {
                    sCommentAnimRvFieldTried = true;
                    try {
                        Field f = commentAnimator.getClass().getDeclaredField("v");
                        if (View.class.isAssignableFrom(f.getType())) {
                            f.setAccessible(true);
                            sCommentAnimRvField = f;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        if (sCommentAnimRvField == null) return null;
        try {
            Object rv = sCommentAnimRvField.get(commentAnimator);
            if (rv instanceof View) return ((View) rv).getContext();
        } catch (Throwable ignored) {
        }
        return null;
    }

    // -------------------------------------------------------------------------
    // #6b Subtle Shimmer Loading Placeholders
    // -------------------------------------------------------------------------

    /**
     * Hooked in Lb5/d;->f(...) (UIL displayImage) on memory cache miss, right before
     * launching the async disk/network image load.
     */
    public static void attachImageShimmer(View view) {
        if (!(view instanceof ImageView)) return;
        try {
            if (Looper.myLooper() != Looper.getMainLooper()) return;
            Context ctx = view.getContext();
            if (ctx == null || !isShimmerLoadingEnabled(ctx) || !shouldAnimate(ctx)) return;
            if (isFullscreenViewer(ctx)) return;
            if (isTooSmallForShimmer(view)) return;

            ImageView iv = (ImageView) view;
            Drawable existing = iv.getDrawable();
            if (existing != null
                    && !(existing instanceof ShimmerDrawable)
                    && !(existing instanceof ColorDrawable)
                    && existing.getIntrinsicWidth() > 0) {
                return;
            }
            stopExistingShimmer(iv);

            boolean dark = isDarkTheme(ctx);
            int baseColor = dark ? DARK_BASE_COLOR : LIGHT_BASE_COLOR;
            int highlightColor = dark ? DARK_HIGHLIGHT_COLOR : LIGHT_HIGHLIGHT_COLOR;
            ShimmerDrawable shimmer = new ShimmerDrawable(iv, baseColor, highlightColor);
            synchronized (sActiveShimmers) {
                sActiveShimmers.put(iv, new WeakReference<>(shimmer));
            }
            iv.setImageDrawable(shimmer);
        } catch (Throwable ignored) {
        }
    }

    private static void stopExistingShimmer(View view) {
        ShimmerDrawable old;
        synchronized (sActiveShimmers) {
            WeakReference<ShimmerDrawable> ref = sActiveShimmers.remove(view);
            old = ref == null ? null : ref.get();
        }
        if (old != null) {
            old.stop();
        }
    }

    private static boolean isFullscreenViewer(Context context) {
        Context c = context;
        int depth = 0;
        while (c instanceof ContextWrapper && depth++ < 8) {
            if (c instanceof Activity) {
                String name = c.getClass().getName();
                return name.endsWith("PhotoViewer") || name.endsWith("BaseAlbumActivity");
            }
            c = ((ContextWrapper) c).getBaseContext();
        }
        return false;
    }

    private static boolean isTooSmallForShimmer(View view) {
        float density = view.getResources().getDisplayMetrics().density;
        int minPx = (int) (MIN_SHIMMER_SIZE_DP * density);
        int w = view.getWidth();
        int h = view.getHeight();
        if (w > 0 && w < minPx) return true;
        if (h > 0 && h < minPx) return true;
        ViewGroup.LayoutParams lp = view.getLayoutParams();
        if (lp != null) {
            if (lp.width > 0 && lp.width < minPx) return true;
            if (lp.height > 0 && lp.height < minPx) return true;
        }
        return false;
    }

    private static boolean isDarkTheme(Context context) {
        try {
            TypedValue tv = new TypedValue();
            if (context.getTheme() != null
                    && context.getTheme().resolveAttribute(android.R.attr.colorBackground, tv, true)) {
                int color = tv.data;
                int r = (color >> 16) & 0xFF;
                int g = (color >> 8) & 0xFF;
                int b = color & 0xFF;
                float luma = 0.299f * r + 0.587f * g + 0.114f * b;
                return luma < 128f;
            }
            int uiMode = context.getResources().getConfiguration().uiMode
                    & Configuration.UI_MODE_NIGHT_MASK;
            return uiMode == Configuration.UI_MODE_NIGHT_YES;
        } catch (Throwable ignored) {
            return true;
        }
    }

    /**
     * Lightweight single-LinearGradient shimmer drawable. Starts its ValueAnimator
     * only while visible and attached to a window, and cancels immediately on detach,
     * hide, callback clear (content bind), or after SHIMMER_MAX_REPEATS sweeps.
     */
    public static final class ShimmerDrawable extends Drawable implements View.OnAttachStateChangeListener {
        private final WeakReference<View> hostRef;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Matrix shaderMatrix = new Matrix();
        private final int baseColor;
        private final int highlightColor;
        private ValueAnimator animator;
        private LinearGradient gradient;
        private int lastWidth = -1;
        private float phase;
        private boolean listenerAttached;
        private boolean stopped;

        ShimmerDrawable(View host, int baseColor, int highlightColor) {
            this.hostRef = new WeakReference<>(host);
            this.baseColor = baseColor;
            this.highlightColor = highlightColor;
            this.paint.setColor(baseColor);
            if (host != null) {
                host.addOnAttachStateChangeListener(this);
                listenerAttached = true;
                if (host.isAttachedToWindow()) {
                    maybeStart();
                }
            }
        }

        private void detachListener() {
            if (!listenerAttached) return;
            listenerAttached = false;
            View host = hostRef.get();
            if (host != null) {
                host.removeOnAttachStateChangeListener(this);
            }
        }

        private void ensureShader(int width) {
            if (width <= 0 || width == lastWidth) return;
            lastWidth = width;
            float bandWidth = Math.max(1f, width * SHIMMER_BAND_FRACTION);
            gradient = new LinearGradient(
                    0f, 0f, bandWidth, 0f,
                    new int[]{baseColor, highlightColor, baseColor},
                    new float[]{0f, 0.5f, 1f},
                    Shader.TileMode.CLAMP
            );
            paint.setShader(gradient);
        }

        @Override
        protected void onBoundsChange(Rect bounds) {
            super.onBoundsChange(bounds);
            ensureShader(bounds.width());
        }

        @Override
        public void draw(Canvas canvas) {
            Rect bounds = getBounds();
            if (bounds.isEmpty()) return;
            int width = bounds.width();
            ensureShader(width);
            if (gradient != null && !stopped) {
                float dx = computeShimmerTranslateFraction(phase, SHIMMER_BAND_FRACTION) * width;
                shaderMatrix.setTranslate(bounds.left + dx, 0f);
                gradient.setLocalMatrix(shaderMatrix);
                paint.setShader(gradient);
            } else {
                paint.setShader(null);
                paint.setColor(baseColor);
            }
            canvas.drawRect(bounds, paint);
            if (!stopped && animator == null) {
                maybeStart();
            }
        }

        private void maybeStart() {
            if (stopped || animator != null) return;
            View host = hostRef.get();
            if (host == null || !host.isAttachedToWindow() || !isVisible()) return;
            if (!sShimmerEnabled || !shouldAnimate(host.getContext())) return;
            if (getCallback() == null) return;

            final ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(SHIMMER_DURATION_MS);
            anim.setInterpolator(new LinearInterpolator());
            anim.setRepeatCount(SHIMMER_MAX_REPEATS);
            anim.setRepeatMode(ValueAnimator.RESTART);
            anim.addUpdateListener(a -> {
                View h = hostRef.get();
                if (stopped || h == null || !h.isAttachedToWindow() || getCallback() == null || !sShimmerEnabled) {
                    stop();
                    return;
                }
                phase = (float) a.getAnimatedValue();
                invalidateSelf();
            });
            anim.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    if (animator == animation) {
                        animator = null;
                        phase = 0f;
                        invalidateSelf();
                    }
                }
            });
            animator = anim;
            anim.start();
        }

        void cancelAnimator() {
            if (animator != null) {
                ValueAnimator a = animator;
                animator = null;
                a.cancel();
            }
        }

        public void stop() {
            stopped = true;
            cancelAnimator();
            detachListener();
        }

        @Override
        public boolean setVisible(boolean visible, boolean restart) {
            boolean changed = super.setVisible(visible, restart);
            if (!visible) {
                cancelAnimator();
            } else if (!stopped) {
                if (restart) phase = 0f;
                maybeStart();
            }
            return changed;
        }

        @Override
        public void onViewAttachedToWindow(View v) {
            if (!stopped && isVisible()) {
                maybeStart();
            }
        }

        @Override
        public void onViewDetachedFromWindow(View v) {
            cancelAnimator();
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            paint.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override
        public int getOpacity() {
            return PixelFormat.OPAQUE;
        }

        @Override
        public int getIntrinsicWidth() {
            return -1;
        }

        @Override
        public int getIntrinsicHeight() {
            return -1;
        }
    }
}
