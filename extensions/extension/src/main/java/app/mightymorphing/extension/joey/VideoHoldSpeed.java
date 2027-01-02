package app.mightymorphing.extension.joey;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.Window;
import android.view.WindowInsets;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * YouTube-style press-and-hold for 2x pitch-corrected video playback speed across:
 * <ul>
 *   <li>Inline autoplaying feed videos (Reddit, YouTube, RedGIFs, Streamable, looping MP4 GIFs)</li>
 *   <li>Comment-screen header videos</li>
 *   <li>Album video slides ({@code BaseAlbumActivity})</li>
 *   <li>Fullscreen videos &amp; native YouTube ({@code PhotoViewer})</li>
 * </ul>
 *
 * <p>Activates only on actively playing ExoPlayer instances after a stationary {@value #HOLD_DELAY_MS} ms
 * hold (ahead of Joey's 250-275 ms PeekAndPop timer) and restores the exact previous speed/pitch on
 * release, pointer cancel, swipe, pause, focus loss, or destroy. Zero added tap/scroll latency.
 */
@SuppressWarnings("unused")
public final class VideoHoldSpeed {
    public static final String PREFS_NAME = "mighty_morphing";
    public static final String PREF_ENABLED = "video_hold_2x_enabled";

    public static final float DEFAULT_HOLD_SPEED = 2.0f;
    public static final float EDGE_GUARD_DP = 28f;
    public static final long HOLD_DELAY_MS = 220L;

    private static final long PILL_FADE_IN_MS = 110L;
    private static final long PILL_FADE_OUT_MS = 170L;
    private static final int TAG_INLINE_PILL = 0x4d4f0228;

    private static final int VIEWER_INLINE = 0;
    private static final int VIEWER_PHOTO = 1;
    private static final int VIEWER_ALBUM = 2;

    private static final String[] VIEWER_CHROME_IDS = {
            "exo_controls_container",
            "media_viewer_controls_container",
            "exo_progress",
            "toolbar",
    };

    private static volatile Boolean sEnabled;

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final WeakHashMap<Activity, Session> SESSIONS = new WeakHashMap<>();
    private static final ConcurrentHashMap<Class<?>, Integer> VIEWER_KIND_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Class<?>, Method> GET_PLAYER_METHODS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Class<?>, StateMethods> STATE_METHODS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Class<?>, SpeedMethods> SPEED_METHODS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Integer> RES_IDS = new ConcurrentHashMap<>();

    private static final Method MISSING_METHOD;
    private static final int[] SCRATCH_LOC = new int[2];

    static {
        Method missing = null;
        try {
            missing = Object.class.getMethod("toString");
        } catch (NoSuchMethodException ignored) {
        }
        MISSING_METHOD = missing;
    }

    private VideoHoldSpeed() {
    }

    // ---- Settings ----

    public static boolean isEnabled(Context context) {
        Boolean cached = sEnabled;
        if (cached != null) return cached;
        if (context == null) return true;
        try {
            Context app = context.getApplicationContext();
            if (app == null) app = context;
            SharedPreferences prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            boolean value = prefs.getBoolean(PREF_ENABLED, true);
            sEnabled = value;
            return value;
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static void setEnabled(Context context, boolean enabled) {
        sEnabled = enabled;
        if (context == null) return;
        try {
            Context app = context.getApplicationContext();
            if (app == null) app = context;
            app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(PREF_ENABLED, enabled)
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    // ---- Pure math & formatting helpers (unit-tested) ----

    public static boolean isInEdgeGuard(float xPx, int screenWidthPx, float edgeGuardPx) {
        if (screenWidthPx <= 0 || edgeGuardPx <= 0f) return false;
        return xPx < edgeGuardPx || xPx > (screenWidthPx - edgeGuardPx);
    }

    public static boolean isWithinHoldSlop(float dxPx, float dyPx, float touchSlopPx) {
        float slop = Math.max(1f, touchSlopPx);
        return (dxPx * dxPx + dyPx * dyPx) <= (slop * slop);
    }

    public static float clampHoldSpeed(float speed) {
        if (Float.isNaN(speed) || Float.isInfinite(speed) || speed < 1.25f) {
            return DEFAULT_HOLD_SPEED;
        }
        return Math.min(4.0f, speed);
    }

    public static String formatSpeedPillText(float speed) {
        float s = clampHoldSpeed(speed);
        int hundredths = Math.round(s * 100f);
        if (hundredths % 100 == 0) {
            return (hundredths / 100) + "\u00D7 \u25B6\u25B6";
        }
        if (hundredths % 10 == 0) {
            return String.format(Locale.US, "%.1f\u00D7 \u25B6\u25B6", hundredths / 100f);
        }
        return String.format(Locale.US, "%.2f\u00D7 \u25B6\u25B6", hundredths / 100f);
    }

    // ---- Public hooks / coordination ----

    public static boolean isHolding(Activity activity) {
        if (activity == null) return false;
        try {
            Session s = getExistingSession(activity);
            return s != null && s.holding;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void cancelHold(Activity activity) {
        if (activity == null) return;
        try {
            Session s = getExistingSession(activity);
            if (s != null) {
                s.finishHold(activity, false);
            }
        } catch (Throwable ignored) {
        }
    }

    /** Called from Lxd/a;.b(View, int) so active/pending 2x hold suppresses PeekAndPop on playing videos. */
    public static boolean shouldSuppressPeek(View peekTargetView) {
        if (peekTargetView == null) return false;
        try {
            if (!isEnabled(peekTargetView.getContext())) return false;
            Activity activity = unwrapActivity(peekTargetView.getContext());
            if (activity == null) return false;
            Session s = getExistingSession(activity);
            return s != null && (s.holding || s.pending);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Hooked at index 0 of ZSimpleExoplayerView.setPlayer(Player). */
    public static void onExoViewSetPlayer(View exoView, Object player) {
        if (exoView == null) return;
        try {
            Activity activity = unwrapActivity(exoView.getContext());
            if (activity == null) return;
            if (player != null) {
                Session s = getOrCreateSession(activity);
                s.trackExoView(exoView);
                if (s.holding && s.targetViewRef != null && s.targetViewRef.get() == exoView) {
                    Object cur = s.activePlayerRef != null ? s.activePlayerRef.get() : null;
                    if (cur != null && cur != player) {
                        s.finishHold(activity, true);
                    }
                }
            } else {
                Session s = getExistingSession(activity);
                if (s != null && (s.holding || s.pending)
                        && s.targetViewRef != null && s.targetViewRef.get() == exoView) {
                    s.finishHold(activity, true);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** Hooked at the end of ZSimpleExoplayerView.setVisibility(int). */
    public static void onExoViewSetVisibility(View exoView, int visibility) {
        if (exoView == null || visibility == View.VISIBLE) return;
        try {
            Activity activity = unwrapActivity(exoView.getContext());
            if (activity == null) return;
            Session s = getExistingSession(activity);
            if (s != null && (s.holding || s.pending)
                    && s.targetViewRef != null && s.targetViewRef.get() == exoView) {
                s.finishHold(activity, true);
            }
        } catch (Throwable ignored) {
        }
    }

    /** Hooked from BaseActivity.dispatchTouchEvent(MotionEvent). */
    public static boolean onDispatchTouchEvent(Activity activity, MotionEvent event) {
        if (activity == null || event == null) return false;
        try {
            if (!isEnabled(activity)) return false;
            if (VideoPip.isInPip(activity) || activity.isFinishing()) return false;

            Session existing = getExistingSession(activity);
            if (existing != null && existing.canceling) return false;

            int viewerKind = viewerKindOf(activity.getClass());
            if (viewerKind == VIEWER_INLINE && (existing == null || existing.trackedExoViews.isEmpty())) {
                return false;
            }

            Session session = existing != null ? existing : getOrCreateSession(activity);
            return session.handleTouch(activity, event, viewerKind);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Hooked from BaseActivity.onPause() and BaseActivity.onStop(). */
    public static void onActivityPaused(Activity activity) {
        if (activity == null) return;
        try {
            Session s = getExistingSession(activity);
            if (s != null) {
                s.finishHold(activity, true);
            }
        } catch (Throwable ignored) {
        }
    }

    /** Hooked from BaseActivity.onWindowFocusChanged(boolean). */
    public static void onWindowFocusChanged(Activity activity, boolean hasFocus) {
        if (hasFocus || activity == null) return;
        onActivityPaused(activity);
    }

    /** Hooked from BaseActivity.onDestroy(). */
    public static void onActivityDestroyed(Activity activity) {
        if (activity == null) return;
        try {
            Session s;
            synchronized (SESSIONS) {
                s = SESSIONS.remove(activity);
            }
            if (s != null) {
                s.destroy(activity);
            }
        } catch (Throwable ignored) {
        }
    }

    // ---- Session management ----

    private static Session getExistingSession(Activity activity) {
        synchronized (SESSIONS) {
            return SESSIONS.get(activity);
        }
    }

    private static Session getOrCreateSession(Activity activity) {
        synchronized (SESSIONS) {
            Session existing = SESSIONS.get(activity);
            if (existing != null) return existing;
            Session created = new Session(activity);
            SESSIONS.put(activity, created);
            return created;
        }
    }

    private static int viewerKindOf(Class<?> cls) {
        Integer cached = VIEWER_KIND_CACHE.get(cls);
        if (cached != null) return cached;
        int kind = VIEWER_INLINE;
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            String name = c.getName();
            if (name.endsWith("PhotoViewer")) {
                kind = VIEWER_PHOTO;
                break;
            }
            if (name.endsWith("BaseAlbumActivity")) {
                kind = VIEWER_ALBUM;
                break;
            }
        }
        VIEWER_KIND_CACHE.put(cls, kind);
        return kind;
    }

    private static Activity unwrapActivity(Context context) {
        Context cur = context;
        for (int i = 0; i < 8 && cur != null; i++) {
            if (cur instanceof Activity) return (Activity) cur;
            if (cur instanceof ContextWrapper) {
                Context next = ((ContextWrapper) cur).getBaseContext();
                if (next == cur) break;
                cur = next;
            } else {
                break;
            }
        }
        return null;
    }

    private static final class Session {
        final WeakReference<Activity> activityRef;
        final float density;
        final float edgeGuardPx;
        final float touchSlop;
        final List<WeakReference<View>> trackedExoViews = new ArrayList<>(4);

        WeakReference<View> targetViewRef;
        WeakReference<Object> activePlayerRef;
        WeakReference<TextView> viewerPillRef;
        boolean fullscreenTarget;
        boolean pending;
        boolean holding;
        boolean canceling;
        float downX;
        float downY;
        float savedSpeed = 1.0f;
        float savedPitch = 1.0f;

        final Runnable holdRunnable = this::activateHoldIfStillValid;

        Session(Activity activity) {
            this.activityRef = new WeakReference<>(activity);
            this.density = activity.getResources().getDisplayMetrics().density;
            this.edgeGuardPx = EDGE_GUARD_DP * density;
            this.touchSlop = ViewConfiguration.get(activity).getScaledTouchSlop();
        }

        void trackExoView(View exoView) {
            boolean present = false;
            for (int i = trackedExoViews.size() - 1; i >= 0; i--) {
                View v = trackedExoViews.get(i).get();
                if (v == null) {
                    trackedExoViews.remove(i);
                } else if (v == exoView) {
                    present = true;
                }
            }
            if (!present) {
                trackedExoViews.add(new WeakReference<>(exoView));
                if (trackedExoViews.size() > 8) {
                    trackedExoViews.remove(0);
                }
            }
        }

        boolean handleTouch(Activity activity, MotionEvent event, int viewerKind) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                if (holding || pending) {
                    finishHold(activity, true);
                }
                if (event.getPointerCount() > 1) return false;

                float rawX = event.getRawX();
                float rawY = event.getRawY();
                int screenW = resolveScreenWidth(activity);
                int screenH = resolveScreenHeight(activity);

                if (isInEdgeGuard(rawX, screenW, edgeGuardPx)) return false;
                if (CommentVideoPip.hitsFloatingCard(activity, rawX, rawY)) return false;
                if (viewerKind != VIEWER_INLINE && isOnViewerChrome(activity, rawX, rawY)) return false;

                View exoView = resolveTargetExoView(activity, viewerKind, rawX, rawY, screenW, screenH);
                if (exoView == null) return false;
                if (isOnExoInteractiveChild(exoView, rawX, rawY)) return false;

                Object player = invokeGetPlayer(exoView);
                if (player == null || !isPlayerActivelyPlaying(player)) return false;

                downX = rawX;
                downY = rawY;
                targetViewRef = new WeakReference<>(exoView);
                fullscreenTarget = (viewerKind != VIEWER_INLINE);
                pending = true;
                MAIN_HANDLER.removeCallbacks(holdRunnable);
                MAIN_HANDLER.postDelayed(holdRunnable, HOLD_DELAY_MS);
                return false;
            }

            if (action == MotionEvent.ACTION_POINTER_DOWN) {
                if (holding) {
                    finishHold(activity, false);
                    return true;
                }
                if (pending) {
                    cancelPending();
                }
                return false;
            }

            if (action == MotionEvent.ACTION_MOVE) {
                if (holding) {
                    return true;
                }
                if (pending) {
                    if (event.getPointerCount() > 1
                            || VideoScrubber.isScrubbing(activity)
                            || !isWithinHoldSlop(event.getRawX() - downX, event.getRawY() - downY, touchSlop)) {
                        cancelPending();
                    }
                }
                return false;
            }

            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                if (pending) {
                    cancelPending();
                    return false;
                }
                if (holding) {
                    finishHold(activity, false);
                    return true;
                }
                return false;
            }

            return false;
        }

        private View resolveTargetExoView(Activity activity, int viewerKind,
                                          float rawX, float rawY, int screenW, int screenH) {
            if (viewerKind == VIEWER_PHOTO) {
                View found = findVisibleTrackedExo(VIEWER_PHOTO, rawX, rawY, screenW, screenH);
                if (found != null) return found;
                View content = activity.findViewById(android.R.id.content);
                View scanned = scanForVisibleExo(content, VIEWER_PHOTO, screenW, screenH);
                if (scanned != null) trackExoView(scanned);
                return scanned;
            }
            if (viewerKind == VIEWER_ALBUM) {
                View found = findVisibleTrackedExo(VIEWER_ALBUM, rawX, rawY, screenW, screenH);
                if (found != null) return found;
                View content = activity.findViewById(android.R.id.content);
                View scanned = scanForVisibleExo(content, VIEWER_ALBUM, screenW, screenH);
                if (scanned != null) trackExoView(scanned);
                return scanned;
            }
            return findVisibleTrackedExo(VIEWER_INLINE, rawX, rawY, screenW, screenH);
        }

        private View findVisibleTrackedExo(int viewerKind, float rawX, float rawY, int screenW, int screenH) {
            for (int i = trackedExoViews.size() - 1; i >= 0; i--) {
                View v = trackedExoViews.get(i).get();
                if (v == null) {
                    trackedExoViews.remove(i);
                    continue;
                }
                if (!v.isAttachedToWindow() || !v.isShown()) continue;
                int w = v.getWidth();
                int h = v.getHeight();
                if (w <= 0 || h <= 0) continue;

                v.getLocationOnScreen(SCRATCH_LOC);
                int left = SCRATCH_LOC[0];
                int top = SCRATCH_LOC[1];
                if (viewerKind == VIEWER_INLINE) {
                    if (rawX >= left && rawX < left + w && rawY >= top && rawY < top + h) {
                        return v;
                    }
                } else if (viewerKind == VIEWER_ALBUM) {
                    int cx = left + w / 2;
                    int cy = top + h / 2;
                    if (cx >= 0 && cx <= screenW && cy >= 0 && cy <= screenH) {
                        return v;
                    }
                } else {
                    return v;
                }
            }
            return null;
        }

        private void activateHoldIfStillValid() {
            if (!pending || holding) return;
            Activity activity = activityRef.get();
            if (activity == null || activity.isFinishing() || !isEnabled(activity)
                    || VideoPip.isInPip(activity) || VideoScrubber.isScrubbing(activity)) {
                cancelPending();
                return;
            }
            View exoView = targetViewRef != null ? targetViewRef.get() : null;
            if (exoView == null || !exoView.isAttachedToWindow() || !exoView.isShown()) {
                cancelPending();
                return;
            }
            Object player = invokeGetPlayer(exoView);
            if (player == null || !isPlayerActivelyPlaying(player)) {
                cancelPending();
                return;
            }

            float[] prev = new float[]{1.0f, 1.0f};
            if (!applyPlayerSpeedForTestOrLive(player, DEFAULT_HOLD_SPEED, 0f, prev)) {
                cancelPending();
                return;
            }

            savedSpeed = prev[0];
            savedPitch = prev[1];
            activePlayerRef = new WeakReference<>(player);
            pending = false;
            holding = true;

            requestDisallowInterceptOnParents(exoView, true);
            dispatchSyntheticCancel(activity);
            try {
                if (!exoView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)) {
                    exoView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                }
            } catch (Throwable ignored) {
            }
            showPill(activity, exoView, fullscreenTarget, formatSpeedPillText(DEFAULT_HOLD_SPEED));
        }

        private void cancelPending() {
            MAIN_HANDLER.removeCallbacks(holdRunnable);
            pending = false;
            targetViewRef = null;
        }

        private void finishHold(Activity activity, boolean immediateHide) {
            MAIN_HANDLER.removeCallbacks(holdRunnable);
            pending = false;
            View exoView = targetViewRef != null ? targetViewRef.get() : null;
            targetViewRef = null;

            if (!holding) {
                if (immediateHide) {
                    hidePill(viewerPillRef != null ? viewerPillRef.get() : null, true);
                    if (exoView != null) {
                        Object tag = exoView.getTag(TAG_INLINE_PILL);
                        if (tag instanceof TextView) hidePill((TextView) tag, true);
                    }
                }
                return;
            }

            holding = false;
            Object player = activePlayerRef != null ? activePlayerRef.get() : null;
            activePlayerRef = null;
            if (player != null) {
                applyPlayerSpeedForTestOrLive(player, savedSpeed, savedPitch, null);
            }
            savedSpeed = 1.0f;
            savedPitch = 1.0f;

            if (exoView != null) {
                requestDisallowInterceptOnParents(exoView, false);
                Object tag = exoView.getTag(TAG_INLINE_PILL);
                if (tag instanceof TextView) {
                    hidePill((TextView) tag, immediateHide);
                }
            }
            hidePill(viewerPillRef != null ? viewerPillRef.get() : null, immediateHide);
        }

        private void destroy(Activity activity) {
            finishHold(activity, true);
            trackedExoViews.clear();
            TextView pill = viewerPillRef != null ? viewerPillRef.get() : null;
            viewerPillRef = null;
            if (pill != null) {
                try {
                    pill.animate().cancel();
                    if (pill.getParent() instanceof ViewGroup) {
                        ((ViewGroup) pill.getParent()).removeView(pill);
                    }
                } catch (Throwable ignored) {
                }
            }
        }

        private void dispatchSyntheticCancel(Activity activity) {
            canceling = true;
            MotionEvent cancel = null;
            try {
                long now = android.os.SystemClock.uptimeMillis();
                cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, downX, downY, 0);
                Window window = activity.getWindow();
                if (window != null) {
                    window.superDispatchTouchEvent(cancel);
                }
            } catch (Throwable ignored) {
            } finally {
                if (cancel != null) {
                    try {
                        cancel.recycle();
                    } catch (Throwable ignored) {
                    }
                }
                canceling = false;
            }
        }

        private void showPill(Activity activity, View exoView, boolean fullscreen, String text) {
            TextView pill;
            if (fullscreen) {
                pill = ensureViewerPill(activity);
            } else {
                pill = ensureInlinePill(activity, exoView);
            }
            if (pill == null) return;
            pill.animate().cancel();
            pill.setText(text);
            if (fullscreen && pill.getLayoutParams() instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) pill.getLayoutParams();
                int wantTop = topSafeInset(activity) + Math.round(16f * density);
                if (lp.topMargin != wantTop) {
                    lp.topMargin = wantTop;
                    pill.setLayoutParams(lp);
                }
            }
            pill.setVisibility(View.VISIBLE);
            pill.bringToFront();
            if (pill.getAlpha() < 1f) {
                pill.animate()
                        .alpha(1f)
                        .setDuration(PILL_FADE_IN_MS)
                        .setInterpolator(new DecelerateInterpolator())
                        .start();
            }
        }

        private TextView ensureViewerPill(Activity activity) {
            TextView existing = viewerPillRef != null ? viewerPillRef.get() : null;
            if (existing != null && existing.isAttachedToWindow()) return existing;
            View content = activity.findViewById(android.R.id.content);
            FrameLayout host = content instanceof FrameLayout ? (FrameLayout) content : null;
            if (host == null) return null;
            TextView pill = buildPillView(activity, density);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            lp.topMargin = topSafeInset(activity) + Math.round(16f * density);
            host.addView(pill, lp);
            viewerPillRef = new WeakReference<>(pill);
            return pill;
        }

        private TextView ensureInlinePill(Activity activity, View exoView) {
            if (!(exoView instanceof FrameLayout)) return ensureViewerPill(activity);
            Object tag = exoView.getTag(TAG_INLINE_PILL);
            if (tag instanceof TextView && ((TextView) tag).getParent() == exoView) {
                return (TextView) tag;
            }
            TextView pill = buildPillView(activity, density);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            lp.topMargin = Math.round(10f * density);
            ((FrameLayout) exoView).addView(pill, lp);
            exoView.setTag(TAG_INLINE_PILL, pill);
            return pill;
        }

        private void hidePill(TextView pill, boolean immediate) {
            if (pill == null) return;
            pill.animate().cancel();
            if (immediate || pill.getVisibility() != View.VISIBLE) {
                pill.setAlpha(0f);
                pill.setVisibility(View.GONE);
                return;
            }
            final WeakReference<TextView> ref = new WeakReference<>(pill);
            pill.animate()
                    .alpha(0f)
                    .setDuration(PILL_FADE_OUT_MS)
                    .setInterpolator(new DecelerateInterpolator())
                    .withEndAction(() -> {
                        TextView p = ref.get();
                        if (p != null) {
                            p.setAlpha(0f);
                            p.setVisibility(View.GONE);
                        }
                    })
                    .start();
        }
    }

    private static TextView buildPillView(Context context, float density) {
        TextView pill = new TextView(context);
        pill.setTextColor(Color.WHITE);
        pill.setTextSize(13.5f);
        pill.setTypeface(Typeface.DEFAULT_BOLD);
        pill.setSingleLine(true);
        pill.setGravity(Gravity.CENTER);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            pill.setFontFeatureSettings("tnum");
            pill.setElevation(6f * density);
        }
        int padH = Math.round(14f * density);
        int padV = Math.round(6f * density);
        pill.setPadding(padH, padV, padH, padV);

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(20f * density);
        bg.setColor(0xCC000000);
        bg.setStroke(Math.max(1, Math.round(density)), 0x30FFFFFF);
        pill.setBackground(bg);

        pill.setClickable(false);
        pill.setFocusable(false);
        pill.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        pill.setAlpha(0f);
        pill.setVisibility(View.GONE);
        return pill;
    }

    // ---- View / hit-test helpers ----

    private static void requestDisallowInterceptOnParents(View view, boolean disallow) {
        try {
            ViewParent parent = view.getParent();
            while (parent != null) {
                parent.requestDisallowInterceptTouchEvent(disallow);
                parent = parent.getParent();
            }
        } catch (Throwable ignored) {
        }
    }

    private static int resolveScreenWidth(Activity activity) {
        try {
            View decor = activity.getWindow() != null ? activity.getWindow().getDecorView() : null;
            if (decor != null && decor.getWidth() > 0) return decor.getWidth();
        } catch (Throwable ignored) {
        }
        return activity.getResources().getDisplayMetrics().widthPixels;
    }

    private static int resolveScreenHeight(Activity activity) {
        try {
            View decor = activity.getWindow() != null ? activity.getWindow().getDecorView() : null;
            if (decor != null && decor.getHeight() > 0) return decor.getHeight();
        } catch (Throwable ignored) {
        }
        return activity.getResources().getDisplayMetrics().heightPixels;
    }

    private static int topSafeInset(Activity activity) {
        try {
            View decor = activity.getWindow() != null ? activity.getWindow().getDecorView() : null;
            if (decor != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                WindowInsets insets = decor.getRootWindowInsets();
                if (insets != null) {
                    int top = insets.getSystemWindowInsetTop();
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        DisplayCutout cutout = insets.getDisplayCutout();
                        if (cutout != null && cutout.getSafeInsetTop() > top) {
                            top = cutout.getSafeInsetTop();
                        }
                    }
                    return Math.max(0, top);
                }
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    private static int resId(Context context, String name) {
        Integer cached = RES_IDS.get(name);
        if (cached != null) return cached;
        int id = context.getResources().getIdentifier(name, "id", context.getPackageName());
        RES_IDS.put(name, id);
        return id;
    }

    private static boolean isOnViewerChrome(Activity activity, float rawX, float rawY) {
        for (String name : VIEWER_CHROME_IDS) {
            int id = resId(activity, name);
            if (id == 0) continue;
            View v = activity.findViewById(id);
            if (hitsVisibleView(v, rawX, rawY)) return true;
        }
        try {
            if (hitsVisibleView(ViewerDock.backButton(activity), rawX, rawY)) return true;
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean hitsVisibleView(View view, float rawX, float rawY) {
        if (view == null || !view.isShown() || view.getAlpha() < 0.5f) return false;
        int w = view.getWidth();
        int h = view.getHeight();
        if (w <= 0 || h <= 0) return false;
        view.getLocationOnScreen(SCRATCH_LOC);
        return rawX >= SCRATCH_LOC[0] && rawX < SCRATCH_LOC[0] + w
                && rawY >= SCRATCH_LOC[1] && rawY < SCRATCH_LOC[1] + h;
    }

    private static boolean isOnExoInteractiveChild(View exoView, float rawX, float rawY) {
        int exoW = exoView.getWidth();
        int exoH = exoView.getHeight();
        if (!(exoView instanceof ViewGroup) || exoW <= 0 || exoH <= 0) return false;
        return hitsInteractiveDescendant((ViewGroup) exoView, exoW, exoH, rawX, rawY);
    }

    private static boolean hitsInteractiveDescendant(ViewGroup group, int exoW, int exoH,
                                                     float rawX, float rawY) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child == null || !child.isShown() || child.getAlpha() < 0.1f) continue;
            if (child.getParent() instanceof FrameLayout && child == ((View) child.getParent()).getTag(TAG_INLINE_PILL)) {
                continue;
            }
            if (!hitsVisibleView(child, rawX, rawY)) continue;

            if (child instanceof SeekBar || child.getClass().getName().endsWith("TimeBar")) {
                return true;
            }
            boolean isSmallControl = child.getWidth() < exoW * 0.45f || child.getHeight() < exoH * 0.45f;
            if (child.isClickable() && isSmallControl) {
                return true;
            }
            if (child instanceof ViewGroup) {
                if (hitsInteractiveDescendant((ViewGroup) child, exoW, exoH, rawX, rawY)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static View scanForVisibleExo(View view, int viewerKind, int screenW, int screenH) {
        if (view == null || view.getVisibility() != View.VISIBLE) return null;
        if (view.getClass().getName().endsWith("ZSimpleExoplayerView") && view.isShown()) {
            int w = view.getWidth();
            int h = view.getHeight();
            if (w > 0 && h > 0) {
                if (viewerKind == VIEWER_PHOTO) return view;
                view.getLocationOnScreen(SCRATCH_LOC);
                int cx = SCRATCH_LOC[0] + w / 2;
                int cy = SCRATCH_LOC[1] + h / 2;
                if (cx >= 0 && cx <= screenW && cy >= 0 && cy <= screenH) {
                    return view;
                }
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) view;
            for (int i = 0; i < g.getChildCount(); i++) {
                View found = scanForVisibleExo(g.getChildAt(i), viewerKind, screenW, screenH);
                if (found != null) return found;
            }
        }
        return null;
    }

    // ---- Reflection helpers (cached per class) ----

    private static Object invokeGetPlayer(View view) {
        Class<?> cls = view.getClass();
        Method cached = GET_PLAYER_METHODS.get(cls);
        if (cached == null) {
            try {
                cached = cls.getMethod("getPlayer");
            } catch (NoSuchMethodException e) {
                cached = MISSING_METHOD;
            }
            GET_PLAYER_METHODS.put(cls, cached);
        }
        if (cached == MISSING_METHOD) return null;
        try {
            return cached.invoke(view);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isPlayerActivelyPlaying(Object player) {
        StateMethods m = getStateMethods(player.getClass());
        try {
            if (m.isPlaying != null) {
                Object playing = m.isPlaying.invoke(player);
                if (Boolean.TRUE.equals(playing)) return true;
                if (Boolean.FALSE.equals(playing)) return false;
            }
            if (m.getPlaybackState != null && m.getPlayWhenReady != null) {
                Object st = m.getPlaybackState.invoke(player);
                Object pwr = m.getPlayWhenReady.invoke(player);
                return Integer.valueOf(3).equals(st) && Boolean.TRUE.equals(pwr);
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * Reads current {@code PlaybackParameters} (speed/pitch) if available and applies
     * {@code (targetSpeed, pitch)} to an ExoPlayer instance (or matching JVM test stub).
     * When {@code overridePitch <= 0f}, the player's current pitch is preserved.
     */
    static boolean applyPlayerSpeedForTestOrLive(Object player, float targetSpeed, float overridePitch,
                                                 float[] outPreviousSpeedPitch) {
        if (player == null) return false;
        SpeedMethods m = getSpeedMethods(player.getClass());
        if (!m.isValid()) return false;
        try {
            float curSpeed = 1.0f;
            float curPitch = 1.0f;
            if (m.getParams != null) {
                Object curParams = m.getParams.invoke(player);
                if (curParams != null) {
                    if (m.speedField != null) {
                        float v = m.speedField.getFloat(curParams);
                        if (Float.isFinite(v) && v > 0f) curSpeed = v;
                    }
                    if (m.pitchField != null) {
                        float v = m.pitchField.getFloat(curParams);
                        if (Float.isFinite(v) && v > 0f) curPitch = v;
                    }
                }
            }
            if (outPreviousSpeedPitch != null && outPreviousSpeedPitch.length >= 2) {
                outPreviousSpeedPitch[0] = curSpeed;
                outPreviousSpeedPitch[1] = curPitch;
            }
            float newPitch = (overridePitch > 0f && Float.isFinite(overridePitch)) ? overridePitch : curPitch;
            Object newParams = m.ctorTwoFloats != null
                    ? m.ctorTwoFloats.newInstance(targetSpeed, newPitch)
                    : m.ctorOneFloat.newInstance(targetSpeed);
            m.setParams.invoke(player, newParams);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Method findFirstMethod(Class<?> cls, String[] names, Class<?>... params) {
        for (String name : names) {
            try {
                return cls.getMethod(name, params);
            } catch (NoSuchMethodException ignored) {
            }
        }
        return null;
    }

    private static Field findFirstFloatField(Class<?> cls, String[] names) {
        for (String name : names) {
            try {
                Field f = cls.getField(name);
                if (f.getType() == float.class) {
                    f.setAccessible(true);
                    return f;
                }
            } catch (NoSuchFieldException ignored) {
            }
            try {
                Field f = cls.getDeclaredField(name);
                if (f.getType() == float.class) {
                    f.setAccessible(true);
                    return f;
                }
            } catch (NoSuchFieldException ignored) {
            }
        }
        return null;
    }

    private static StateMethods getStateMethods(Class<?> cls) {
        StateMethods cached = STATE_METHODS.get(cls);
        if (cached != null) return cached;
        // In Joey's R8-shrunk ExoPlayer2:
        //   U() == getPlaybackState()
        //   F() == getPlayWhenReady()
        StateMethods made = new StateMethods(
                findFirstMethod(cls, new String[]{"isPlaying"}),
                findFirstMethod(cls, new String[]{"U", "getPlaybackState"}),
                findFirstMethod(cls, new String[]{"F", "getPlayWhenReady"}));
        STATE_METHODS.put(cls, made);
        return made;
    }

    private static SpeedMethods getSpeedMethods(Class<?> cls) {
        SpeedMethods cached = SPEED_METHODS.get(cls);
        if (cached != null) return cached;

        Method getParams = null;
        Class<?> paramsCls = null;
        for (String name : new String[]{"c", "getPlaybackParameters"}) {
            try {
                Method m = cls.getMethod(name);
                if (m.getReturnType().getSimpleName().equals("PlaybackParameters")) {
                    getParams = m;
                    paramsCls = m.getReturnType();
                    break;
                }
            } catch (NoSuchMethodException ignored) {
            }
        }
        if (getParams == null) {
            for (Method m : cls.getMethods()) {
                if (m.getParameterCount() == 0
                        && m.getReturnType().getName().endsWith("PlaybackParameters")) {
                    getParams = m;
                    paramsCls = m.getReturnType();
                    break;
                }
            }
        }

        Method setParams = null;
        if (paramsCls != null) {
            for (String name : new String[]{"f", "setPlaybackParameters"}) {
                try {
                    Method m = cls.getMethod(name, paramsCls);
                    if (m.getReturnType() == void.class) {
                        setParams = m;
                        break;
                    }
                } catch (NoSuchMethodException ignored) {
                }
            }
        }
        if (setParams == null) {
            for (Method m : cls.getMethods()) {
                if (m.getParameterCount() == 1
                        && m.getReturnType() == void.class
                        && m.getParameterTypes()[0].getName().endsWith("PlaybackParameters")) {
                    setParams = m;
                    if (paramsCls == null) paramsCls = m.getParameterTypes()[0];
                    break;
                }
            }
        }

        Constructor<?> ctorTwo = null;
        Constructor<?> ctorOne = null;
        Field speedField = null;
        Field pitchField = null;
        if (paramsCls != null) {
            try {
                ctorTwo = paramsCls.getConstructor(float.class, float.class);
                ctorTwo.setAccessible(true);
            } catch (NoSuchMethodException ignored) {
            }
            if (ctorTwo == null) {
                try {
                    ctorOne = paramsCls.getConstructor(float.class);
                    ctorOne.setAccessible(true);
                } catch (NoSuchMethodException ignored) {
                }
            }
            speedField = findFirstFloatField(paramsCls, new String[]{"b", "speed"});
            pitchField = findFirstFloatField(paramsCls, new String[]{"c", "pitch"});
        }

        SpeedMethods made = new SpeedMethods(getParams, setParams, ctorTwo, ctorOne, speedField, pitchField);
        SPEED_METHODS.put(cls, made);
        return made;
    }

    private static final class StateMethods {
        final Method isPlaying;
        final Method getPlaybackState;
        final Method getPlayWhenReady;

        StateMethods(Method isPlaying, Method getPlaybackState, Method getPlayWhenReady) {
            this.isPlaying = isPlaying;
            this.getPlaybackState = getPlaybackState;
            this.getPlayWhenReady = getPlayWhenReady;
        }
    }

    private static final class SpeedMethods {
        final Method getParams;
        final Method setParams;
        final Constructor<?> ctorTwoFloats;
        final Constructor<?> ctorOneFloat;
        final Field speedField;
        final Field pitchField;

        SpeedMethods(Method getParams, Method setParams,
                     Constructor<?> ctorTwoFloats, Constructor<?> ctorOneFloat,
                     Field speedField, Field pitchField) {
            this.getParams = getParams;
            this.setParams = setParams;
            this.ctorTwoFloats = ctorTwoFloats;
            this.ctorOneFloat = ctorOneFloat;
            this.speedField = speedField;
            this.pitchField = pitchField;
        }

        boolean isValid() {
            return setParams != null && (ctorTwoFloats != null || ctorOneFloat != null);
        }
    }
}
