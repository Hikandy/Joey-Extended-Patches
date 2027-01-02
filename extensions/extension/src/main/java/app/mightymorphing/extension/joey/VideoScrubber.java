package app.mightymorphing.extension.joey;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.Locale;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Apollo-style horizontal drag-to-scrub for videos and animated GIFs inside Joey's PhotoViewer.
 *
 * <p>Scoped strictly to {@code PhotoViewer} (never {@code BaseAlbumActivity}), with a 28dp
 * left/right edge guard for Predictive Back gestures and a 1.4x horizontal direction lock so
 * vertical swipe-to-dismiss remains untouched.
 */
public final class VideoScrubber {
    public static final String PREFS_NAME = "mighty_morphing";
    public static final String PREF_ENABLED = "video_scrub_enabled";

    public static final float EDGE_GUARD_DP = 28f;
    public static final float HORIZONTAL_RATIO = 1.4f;
    public static final long MIN_SCRUB_SPAN_MS = 15_000L;
    public static final long MAX_SCRUB_SPAN_MS = 90_000L;
    public static final long SEEK_THROTTLE_MS = 40L;
    private static final long MAX_VALID_DURATION_MS = 24L * 60L * 60L * 1000L;
    private static final long PILL_FADE_IN_MS = 120L;
    private static final long PILL_FADE_OUT_MS = 190L;

    public static final int GESTURE_UNDECIDED = 0;
    public static final int GESTURE_HORIZONTAL = 1;
    public static final int GESTURE_BLOCKED = 2;

    private static volatile Boolean sEnabled;

    private static final WeakHashMap<Activity, Session> SESSIONS = new WeakHashMap<>();
    private static final ConcurrentHashMap<Class<?>, Boolean> IS_ALBUM_CLASS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Class<?>, Method> GET_PLAYER_METHODS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Class<?>, PlayerMethods> PLAYER_METHODS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Class<?>, GifMethods> GIF_METHODS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Integer> RES_IDS = new ConcurrentHashMap<>();

    private static final String[] CHROME_IDS = {
            "exo_controls_container",
            "media_viewer_controls_container",
            "exo_progress",
            "toolbar",
    };

    private static final Method MISSING_METHOD;

    static {
        Method missing = null;
        try {
            missing = Object.class.getMethod("toString");
        } catch (NoSuchMethodException ignored) {
        }
        MISSING_METHOD = missing;
    }

    private VideoScrubber() {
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

    // ---- Public hooks / coordination ----

    public static boolean isScrubbing(Activity activity) {
        if (activity == null) return false;
        try {
            synchronized (SESSIONS) {
                Session s = SESSIONS.get(activity);
                return s != null && s.scrubbing;
            }
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Hooked from {@code PhotoViewer.dispatchTouchEvent(MotionEvent)}.
     * Returns {@code true} when the event is consumed by horizontal scrubbing.
     */
    public static boolean onDispatchTouchEvent(Activity activity, MotionEvent event) {
        if (activity == null || event == null) return false;
        try {
            if (VideoHoldSpeed.isHolding(activity)) return false;
            if (!isEnabled(activity)) return false;
            if (VideoPip.isInPip(activity)) return false;
            if (activity.isFinishing() || isAlbumActivity(activity.getClass())) return false;
            Session session = getOrCreateSession(activity);
            if (session.canceling) return false;
            return session.handleTouch(activity, event);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Hooked from {@code PhotoViewer.onPause()}. Cancels an active scrub and restores playback. */
    public static void onPause(Activity activity) {
        if (activity == null) return;
        try {
            Session session;
            synchronized (SESSIONS) {
                session = SESSIONS.get(activity);
            }
            if (session != null) {
                session.finishScrub(activity, true);
            }
        } catch (Throwable ignored) {
        }
    }

    /** Hooked from {@code PhotoViewer.onDestroy()}. Releases session state and removes pill view. */
    public static void onDestroy(Activity activity) {
        if (activity == null) return;
        try {
            Session session;
            synchronized (SESSIONS) {
                session = SESSIONS.remove(activity);
            }
            if (session != null) {
                session.destroy(activity);
            }
        } catch (Throwable ignored) {
        }
    }

    // ---- Pure math & formatting helpers (unit-tested) ----

    public static boolean isInEdgeGuard(float xPx, int screenWidthPx, float edgeGuardPx) {
        if (screenWidthPx <= 0 || edgeGuardPx <= 0f) return false;
        return xPx < edgeGuardPx || xPx > (screenWidthPx - edgeGuardPx);
    }

    public static int classifyGesture(float dxPx, float dyPx, float touchSlopPx) {
        float slop = Math.max(1f, touchSlopPx);
        float ax = Math.abs(dxPx);
        float ay = Math.abs(dyPx);
        if (ax > slop && ax > ay * HORIZONTAL_RATIO) {
            return GESTURE_HORIZONTAL;
        }
        if (ay > slop) {
            return GESTURE_BLOCKED;
        }
        return GESTURE_UNDECIDED;
    }

    public static long computeFullWidthSpanMs(long durationMs) {
        if (durationMs <= 0L) return 0L;
        if (durationMs < MIN_SCRUB_SPAN_MS) return MIN_SCRUB_SPAN_MS;
        if (durationMs > MAX_SCRUB_SPAN_MS) return MAX_SCRUB_SPAN_MS;
        return durationMs;
    }

    public static long clampPositionMs(long positionMs, long durationMs) {
        if (durationMs <= 0L) return 0L;
        if (positionMs <= 0L) return 0L;
        if (positionMs >= durationMs) return durationMs;
        return positionMs;
    }

    public static long computeTargetPositionMs(long startPosMs, float dxPx, int screenWidthPx, long durationMs) {
        if (durationMs <= 0L) return 0L;
        long clampedStart = clampPositionMs(startPosMs, durationMs);
        if (screenWidthPx <= 0) return clampedStart;
        long spanMs = computeFullWidthSpanMs(durationMs);
        long deltaMs = Math.round(((double) dxPx / (double) screenWidthPx) * (double) spanMs);
        return clampPositionMs(clampedStart + deltaMs, durationMs);
    }

    public static String formatTime(long ms) {
        long clamped = Math.max(0L, ms);
        long totalSeconds = clamped / 1000L;
        long hours = totalSeconds / 3600L;
        long minutes = (totalSeconds % 3600L) / 60L;
        long seconds = totalSeconds % 60L;
        if (hours > 0L) {
            return String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds);
        }
        return String.format(Locale.US, "%d:%02d", minutes, seconds);
    }

    public static String formatDelta(long deltaMs) {
        String sign = deltaMs < 0L ? "-" : "+";
        return sign + formatTime(Math.abs(deltaMs));
    }

    public static String formatScrubLabel(long targetMs, long durationMs, long deltaMs) {
        return formatTime(targetMs) + " / " + formatTime(durationMs) + " (" + formatDelta(deltaMs) + ")";
    }

    // ---- Session management ----

    private static Session getOrCreateSession(Activity activity) {
        synchronized (SESSIONS) {
            Session existing = SESSIONS.get(activity);
            if (existing != null) return existing;
            Session created = new Session(activity);
            SESSIONS.put(activity, created);
            return created;
        }
    }

    private static boolean isAlbumActivity(Class<?> cls) {
        Boolean cached = IS_ALBUM_CLASS.get(cls);
        if (cached != null) return cached;
        boolean found = false;
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            if (c.getName().endsWith("BaseAlbumActivity")) {
                found = true;
                break;
            }
        }
        IS_ALBUM_CLASS.put(cls, found);
        return found;
    }

    private static final class Session {
        final WeakReference<Activity> activityRef;
        final float density;
        final float edgeGuardPx;
        final float touchSlop;

        float downX;
        float downY;
        float seekOriginX;
        int screenWidth;
        boolean tracking;
        boolean blocked;
        boolean scrubbing;
        boolean canceling;

        MediaTarget target;
        long startPosMs;
        long durationMs;
        long lastTargetMs;
        long lastAppliedSeekMs = -1L;
        long lastSeekUptimeMs;
        long pendingSeekMs = -1L;
        boolean hasPendingSeek;
        String lastLabel;

        WeakReference<TextView> pillRef;
        final Runnable pendingSeekRunnable = this::flushPendingSeek;
        final Runnable hidePillRunnable = this::hidePillNow;

        Session(Activity activity) {
            this.activityRef = new WeakReference<>(activity);
            this.density = activity.getResources().getDisplayMetrics().density;
            this.edgeGuardPx = EDGE_GUARD_DP * density;
            this.touchSlop = ViewConfiguration.get(activity).getScaledTouchSlop();
        }

        boolean handleTouch(Activity activity, MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                if (scrubbing) {
                    finishScrub(activity, false);
                }
                downX = event.getRawX();
                downY = event.getRawY();
                screenWidth = resolveScreenWidth(activity);
                tracking = true;
                blocked = isInEdgeGuard(downX, screenWidth, edgeGuardPx)
                        || isOnInteractiveChrome(activity, event);
                return false;
            }

            if (action == MotionEvent.ACTION_POINTER_DOWN || event.getPointerCount() > 1) {
                if (scrubbing) {
                    finishScrub(activity, false);
                }
                blocked = true;
                return false;
            }

            if (!tracking || blocked) {
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    tracking = false;
                    blocked = false;
                }
                return false;
            }

            if (action == MotionEvent.ACTION_MOVE) {
                if (!scrubbing) {
                    int gesture = classifyGesture(event.getRawX() - downX, event.getRawY() - downY, touchSlop);
                    if (gesture == GESTURE_UNDECIDED) return false;
                    if (gesture == GESTURE_BLOCKED) {
                        blocked = true;
                        return false;
                    }
                    MediaTarget found = findActiveTarget(activity);
                    if (found == null) {
                        blocked = true;
                        return false;
                    }
                    long dur = found.getDurationMs();
                    if (dur <= 0L || dur > MAX_VALID_DURATION_MS) {
                        blocked = true;
                        return false;
                    }
                    beginScrub(activity, event, found, dur);
                }
                updateScrub(activity, event);
                return true;
            }

            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                boolean wasScrubbing = scrubbing;
                tracking = false;
                blocked = false;
                if (wasScrubbing) {
                    finishScrub(activity, false);
                    return true;
                }
                return false;
            }

            return false;
        }

        private void beginScrub(Activity activity, MotionEvent event, MediaTarget found, long dur) {
            target = found;
            durationMs = dur;
            startPosMs = clampPositionMs(found.getCurrentPositionMs(), dur);
            lastTargetMs = startPosMs;
            lastAppliedSeekMs = startPosMs;
            lastSeekUptimeMs = 0L;
            pendingSeekMs = -1L;
            hasPendingSeek = false;
            seekOriginX = event.getRawX();
            scrubbing = true;
            lastLabel = null;

            found.pauseForScrub();
            VideoHoldSpeed.cancelHold(activity);
            dispatchCancel(activity, event);
            try {
                View decor = activity.getWindow().getDecorView();
                decor.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            } catch (Throwable ignored) {
            }
            showPill(activity, formatScrubLabel(startPosMs, durationMs, 0L));
        }

        private void updateScrub(Activity activity, MotionEvent event) {
            float dx = event.getRawX() - seekOriginX;
            long targetMs = computeTargetPositionMs(startPosMs, dx, screenWidth, durationMs);
            lastTargetMs = targetMs;
            updatePillText(formatScrubLabel(targetMs, durationMs, targetMs - startPosMs));

            long now = SystemClock.uptimeMillis();
            long elapsed = now - lastSeekUptimeMs;
            if (targetMs == lastAppliedSeekMs) return;
            if (elapsed >= SEEK_THROTTLE_MS) {
                applySeek(activity, targetMs, now);
            } else {
                pendingSeekMs = targetMs;
                hasPendingSeek = true;
                View decor = safeDecor(activity);
                if (decor != null) {
                    decor.removeCallbacks(pendingSeekRunnable);
                    decor.postDelayed(pendingSeekRunnable, SEEK_THROTTLE_MS - elapsed);
                }
            }
        }

        private void applySeek(Activity activity, long positionMs, long nowUptimeMs) {
            hasPendingSeek = false;
            View decor = safeDecor(activity);
            if (decor != null) decor.removeCallbacks(pendingSeekRunnable);
            MediaTarget current = target;
            if (current == null) return;
            long clamped = clampPositionMs(positionMs, durationMs);
            if (current.seekTo(clamped)) {
                lastAppliedSeekMs = clamped;
                lastSeekUptimeMs = nowUptimeMs;
            }
        }

        private void flushPendingSeek() {
            if (!scrubbing || !hasPendingSeek) return;
            Activity activity = activityRef.get();
            if (activity == null || activity.isFinishing()) return;
            applySeek(activity, pendingSeekMs, SystemClock.uptimeMillis());
        }

        private void finishScrub(Activity activity, boolean immediateHide) {
            View decor = safeDecor(activity);
            if (decor != null) decor.removeCallbacks(pendingSeekRunnable);
            hasPendingSeek = false;

            if (!scrubbing) {
                if (immediateHide) hidePillNow();
                return;
            }
            scrubbing = false;
            MediaTarget current = target;
            long finalTarget = lastTargetMs;
            long applied = lastAppliedSeekMs;
            target = null;

            if (current != null) {
                if (finalTarget != applied) {
                    current.seekTo(clampPositionMs(finalTarget, durationMs));
                }
                current.restoreAfterScrub();
            }
            if (immediateHide) {
                hidePillNow();
            } else {
                fadeOutPill(activity);
            }
        }

        private void destroy(Activity activity) {
            finishScrub(activity, true);
            TextView pill = pillRef != null ? pillRef.get() : null;
            pillRef = null;
            if (pill != null) {
                try {
                    pill.animate().cancel();
                    pill.removeCallbacks(hidePillRunnable);
                    if (pill.getParent() instanceof ViewGroup) {
                        ((ViewGroup) pill.getParent()).removeView(pill);
                    }
                } catch (Throwable ignored) {
                }
            }
        }

        private void dispatchCancel(Activity activity, MotionEvent source) {
            canceling = true;
            MotionEvent cancel = null;
            try {
                cancel = MotionEvent.obtain(source);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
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

        private void showPill(Activity activity, String text) {
            TextView pill = ensurePill(activity);
            if (pill == null) return;
            pill.removeCallbacks(hidePillRunnable);
            pill.animate().cancel();
            if (!text.equals(lastLabel)) {
                pill.setText(text);
                lastLabel = text;
            }
            pill.setVisibility(View.VISIBLE);
            if (pill.getAlpha() < 1f) {
                pill.animate()
                        .alpha(1f)
                        .setDuration(PILL_FADE_IN_MS)
                        .setInterpolator(new DecelerateInterpolator())
                        .start();
            }
        }

        private void updatePillText(String text) {
            if (text.equals(lastLabel)) return;
            TextView pill = pillRef != null ? pillRef.get() : null;
            if (pill == null) return;
            pill.setText(text);
            lastLabel = text;
        }

        private void fadeOutPill(Activity activity) {
            TextView pill = pillRef != null ? pillRef.get() : null;
            if (pill == null) return;
            pill.animate().cancel();
            pill.removeCallbacks(hidePillRunnable);
            if (pill.getVisibility() != View.VISIBLE) return;
            pill.animate()
                    .alpha(0f)
                    .setDuration(PILL_FADE_OUT_MS)
                    .setInterpolator(new DecelerateInterpolator())
                    .withEndAction(hidePillRunnable)
                    .start();
        }

        private void hidePillNow() {
            TextView pill = pillRef != null ? pillRef.get() : null;
            if (pill == null) return;
            pill.animate().cancel();
            pill.setAlpha(0f);
            pill.setVisibility(View.GONE);
            lastLabel = null;
        }

        private TextView ensurePill(Activity activity) {
            TextView existing = pillRef != null ? pillRef.get() : null;
            if (existing != null && existing.isAttachedToWindow()) return existing;
            View content = activity.findViewById(android.R.id.content);
            FrameLayout host = content instanceof FrameLayout ? (FrameLayout) content : null;
            if (host == null) {
                View decor = safeDecor(activity);
                if (decor instanceof FrameLayout) host = (FrameLayout) decor;
            }
            if (host == null) return null;

            TextView pill = new TextView(activity);
            pill.setTextColor(Color.WHITE);
            pill.setTextSize(15f);
            pill.setTypeface(Typeface.DEFAULT_BOLD);
            pill.setSingleLine(true);
            pill.setGravity(Gravity.CENTER);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                pill.setFontFeatureSettings("tnum");
                pill.setElevation(8f * density);
            }
            int padH = Math.round(18f * density);
            int padV = Math.round(10f * density);
            pill.setPadding(padH, padV, padH, padV);

            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.RECTANGLE);
            bg.setCornerRadius(24f * density);
            bg.setColor(0xC2000000);
            bg.setStroke(Math.max(1, Math.round(density)), 0x2EFFFFFF);
            pill.setBackground(bg);

            pill.setClickable(false);
            pill.setFocusable(false);
            pill.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            pill.setAlpha(0f);
            pill.setVisibility(View.GONE);

            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER);
            host.addView(pill, lp);
            pillRef = new WeakReference<>(pill);
            return pill;
        }
    }

    // ---- View / target discovery ----

    private static View safeDecor(Activity activity) {
        try {
            Window window = activity.getWindow();
            return window != null ? window.getDecorView() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int resolveScreenWidth(Activity activity) {
        View decor = safeDecor(activity);
        if (decor != null && decor.getWidth() > 0) return decor.getWidth();
        return activity.getResources().getDisplayMetrics().widthPixels;
    }

    private static int resId(Context context, String name) {
        Integer cached = RES_IDS.get(name);
        if (cached != null) return cached;
        int id = context.getResources().getIdentifier(name, "id", context.getPackageName());
        RES_IDS.put(name, id);
        return id;
    }

    private static boolean isOnInteractiveChrome(Activity activity, MotionEvent event) {
        float x = event.getRawX();
        float y = event.getRawY();
        for (String name : CHROME_IDS) {
            int id = resId(activity, name);
            if (id == 0) continue;
            View v = activity.findViewById(id);
            if (hitsVisibleView(v, x, y)) return true;
        }
        try {
            View back = ViewerDock.backButton(activity);
            if (hitsVisibleView(back, x, y)) return true;
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean hitsVisibleView(View view, float rawX, float rawY) {
        if (view == null || !view.isShown() || view.getAlpha() < 0.5f) return false;
        int w = view.getWidth();
        int h = view.getHeight();
        if (w <= 0 || h <= 0) return false;
        int[] loc = new int[2];
        view.getLocationOnScreen(loc);
        return rawX >= loc[0] && rawX < loc[0] + w && rawY >= loc[1] && rawY < loc[1] + h;
    }

    private static MediaTarget findActiveTarget(Activity activity) {
        View root = activity.findViewById(android.R.id.content);
        if (root == null) root = safeDecor(activity);
        if (root == null) return null;

        // 1. Prefer visible ExoPlayer (videos and looping mp4/webm GIFs).
        MediaTarget exo = findExoTarget(root);
        if (exo != null) return exo;

        // 2. Fallback to visible raw animated GifDrawable (pl.droidsonroids.gif.c).
        return findGifTarget(root);
    }

    private static MediaTarget findExoTarget(View view) {
        if (view == null || view.getVisibility() != View.VISIBLE) return null;
        String className = view.getClass().getName();
        if (className.endsWith("ZSimpleExoplayerView") && view.isShown()) {
            Object player = invokeGetPlayer(view);
            if (player != null) {
                PlayerMethods methods = getPlayerMethods(player.getClass());
                if (methods != null && methods.isValid()) {
                    ExoTarget target = new ExoTarget(player, methods);
                    if (target.isReadyForScrub()) return target;
                }
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                MediaTarget found = findExoTarget(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private static MediaTarget findGifTarget(View view) {
        if (view == null || view.getVisibility() != View.VISIBLE) return null;
        if (view instanceof ImageView && view.isShown()) {
            Object drawable = ((ImageView) view).getDrawable();
            if (drawable != null && "pl.droidsonroids.gif.c".equals(drawable.getClass().getName())) {
                GifMethods methods = getGifMethods(drawable.getClass());
                if (methods != null && methods.isValid()) {
                    GifTarget target = new GifTarget(drawable, methods);
                    if (target.getDurationMs() > 0L) return target;
                }
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                MediaTarget found = findGifTarget(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    // ---- Media target adapters ----

    private interface MediaTarget {
        long getCurrentPositionMs();
        long getDurationMs();
        void pauseForScrub();
        boolean seekTo(long positionMs);
        void restoreAfterScrub();
    }

    private static final class ExoTarget implements MediaTarget {
        final WeakReference<Object> playerRef;
        final PlayerMethods m;
        boolean wasPlayWhenReady;
        boolean pausedByScrub;

        ExoTarget(Object player, PlayerMethods methods) {
            this.playerRef = new WeakReference<>(player);
            this.m = methods;
        }

        boolean isReadyForScrub() {
            Object player = playerRef.get();
            if (player == null) return false;
            try {
                if (m.getPlaybackState != null) {
                    Object state = m.getPlaybackState.invoke(player);
                    if (Integer.valueOf(1).equals(state)) return false; // STATE_IDLE
                }
                long dur = getDurationMs();
                return dur > 0L && dur <= MAX_VALID_DURATION_MS;
            } catch (Throwable ignored) {
                return false;
            }
        }

        @Override
        public long getCurrentPositionMs() {
            Object player = playerRef.get();
            if (player == null) return 0L;
            try {
                Object val = m.getCurrentPosition.invoke(player);
                return val instanceof Number ? ((Number) val).longValue() : 0L;
            } catch (Throwable ignored) {
                return 0L;
            }
        }

        @Override
        public long getDurationMs() {
            Object player = playerRef.get();
            if (player == null) return 0L;
            try {
                Object val = m.getDuration.invoke(player);
                long dur = val instanceof Number ? ((Number) val).longValue() : 0L;
                return dur > 0L && dur <= MAX_VALID_DURATION_MS ? dur : 0L;
            } catch (Throwable ignored) {
                return 0L;
            }
        }

        @Override
        public void pauseForScrub() {
            Object player = playerRef.get();
            if (player == null) return;
            try {
                boolean pwr = false;
                if (m.getPlayWhenReady != null) {
                    Object r = m.getPlayWhenReady.invoke(player);
                    pwr = Boolean.TRUE.equals(r);
                } else if (m.isPlaying != null) {
                    Object r = m.isPlaying.invoke(player);
                    pwr = Boolean.TRUE.equals(r);
                }
                wasPlayWhenReady = pwr;
                if (pwr && m.setPlayWhenReady != null) {
                    m.setPlayWhenReady.invoke(player, Boolean.FALSE);
                    pausedByScrub = true;
                } else if (pwr && m.pause != null) {
                    m.pause.invoke(player);
                    pausedByScrub = true;
                }
            } catch (Throwable ignored) {
            }
        }

        @Override
        public boolean seekTo(long positionMs) {
            Object player = playerRef.get();
            if (player == null) return false;
            try {
                m.seekTo.invoke(player, positionMs);
                return true;
            } catch (Throwable ignored) {
                return false;
            }
        }

        @Override
        public void restoreAfterScrub() {
            if (!pausedByScrub || !wasPlayWhenReady) return;
            pausedByScrub = false;
            Object player = playerRef.get();
            if (player == null) return;
            try {
                if (m.setPlayWhenReady != null) {
                    m.setPlayWhenReady.invoke(player, Boolean.TRUE);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static final class GifTarget implements MediaTarget {
        final WeakReference<Object> gifRef;
        final GifMethods m;
        boolean wasPlaying;
        boolean pausedByScrub;

        GifTarget(Object gif, GifMethods methods) {
            this.gifRef = new WeakReference<>(gif);
            this.m = methods;
        }

        @Override
        public long getCurrentPositionMs() {
            Object gif = gifRef.get();
            if (gif == null) return 0L;
            try {
                Object val = m.getCurrentPosition.invoke(gif);
                return val instanceof Number ? Math.max(0L, ((Number) val).longValue()) : 0L;
            } catch (Throwable ignored) {
                return 0L;
            }
        }

        @Override
        public long getDurationMs() {
            Object gif = gifRef.get();
            if (gif == null) return 0L;
            try {
                Object val = m.getDuration.invoke(gif);
                long dur = val instanceof Number ? ((Number) val).longValue() : 0L;
                return dur > 0L && dur <= MAX_VALID_DURATION_MS ? dur : 0L;
            } catch (Throwable ignored) {
                return 0L;
            }
        }

        @Override
        public void pauseForScrub() {
            Object gif = gifRef.get();
            if (gif == null) return;
            try {
                boolean playing = m.isPlaying != null && Boolean.TRUE.equals(m.isPlaying.invoke(gif));
                wasPlaying = playing;
                if (playing && m.pause != null) {
                    m.pause.invoke(gif);
                    pausedByScrub = true;
                }
            } catch (Throwable ignored) {
            }
        }

        @Override
        public boolean seekTo(long positionMs) {
            Object gif = gifRef.get();
            if (gif == null) return false;
            try {
                int ms = (int) Math.max(0L, Math.min(Integer.MAX_VALUE, positionMs));
                m.seekTo.invoke(gif, ms);
                return true;
            } catch (Throwable ignored) {
                return false;
            }
        }

        @Override
        public void restoreAfterScrub() {
            if (!pausedByScrub || !wasPlaying) return;
            pausedByScrub = false;
            Object gif = gifRef.get();
            if (gif == null) return;
            try {
                if (m.start != null) {
                    m.start.invoke(gif);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    // ---- Cached reflection handles ----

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

    private static Method findFirstMethod(Class<?> cls, String[] names, Class<?>... params) {
        for (String name : names) {
            try {
                return cls.getMethod(name, params);
            } catch (NoSuchMethodException ignored) {
            }
        }
        return null;
    }

    private static PlayerMethods getPlayerMethods(Class<?> cls) {
        PlayerMethods cached = PLAYER_METHODS.get(cls);
        if (cached != null) return cached;
        // In Joey's R8-shrunk ExoPlayer2:
        //   O(long) == seekTo(long)
        //   q(boolean) == setPlayWhenReady(boolean)
        //   F() == getPlayWhenReady()
        //   U() == getPlaybackState()
        // Unobfuscated fallback names kept for non-obfuscated players.
        PlayerMethods made = new PlayerMethods(
                findFirstMethod(cls, new String[]{"getCurrentPosition"}),
                findFirstMethod(cls, new String[]{"getDuration"}),
                findFirstMethod(cls, new String[]{"O", "seekTo"}, long.class),
                findFirstMethod(cls, new String[]{"F", "getPlayWhenReady"}),
                findFirstMethod(cls, new String[]{"q", "setPlayWhenReady"}, boolean.class),
                findFirstMethod(cls, new String[]{"isPlaying"}),
                findFirstMethod(cls, new String[]{"pause"}),
                findFirstMethod(cls, new String[]{"U", "getPlaybackState"}));
        PLAYER_METHODS.put(cls, made);
        return made;
    }

    private static GifMethods getGifMethods(Class<?> cls) {
        GifMethods cached = GIF_METHODS.get(cls);
        if (cached != null) return cached;
        GifMethods made = new GifMethods(
                findFirstMethod(cls, new String[]{"getCurrentPosition"}),
                findFirstMethod(cls, new String[]{"getDuration"}),
                findFirstMethod(cls, new String[]{"seekTo"}, int.class),
                findFirstMethod(cls, new String[]{"isPlaying"}),
                findFirstMethod(cls, new String[]{"pause"}),
                findFirstMethod(cls, new String[]{"start"}));
        GIF_METHODS.put(cls, made);
        return made;
    }

    private static final class PlayerMethods {
        final Method getCurrentPosition;
        final Method getDuration;
        final Method seekTo;
        final Method getPlayWhenReady;
        final Method setPlayWhenReady;
        final Method isPlaying;
        final Method pause;
        final Method getPlaybackState;

        PlayerMethods(
                Method getCurrentPosition,
                Method getDuration,
                Method seekTo,
                Method getPlayWhenReady,
                Method setPlayWhenReady,
                Method isPlaying,
                Method pause,
                Method getPlaybackState) {
            this.getCurrentPosition = getCurrentPosition;
            this.getDuration = getDuration;
            this.seekTo = seekTo;
            this.getPlayWhenReady = getPlayWhenReady;
            this.setPlayWhenReady = setPlayWhenReady;
            this.isPlaying = isPlaying;
            this.pause = pause;
            this.getPlaybackState = getPlaybackState;
        }

        boolean isValid() {
            return getCurrentPosition != null && getDuration != null && seekTo != null;
        }
    }

    private static final class GifMethods {
        final Method getCurrentPosition;
        final Method getDuration;
        final Method seekTo;
        final Method isPlaying;
        final Method pause;
        final Method start;

        GifMethods(
                Method getCurrentPosition,
                Method getDuration,
                Method seekTo,
                Method isPlaying,
                Method pause,
                Method start) {
            this.getCurrentPosition = getCurrentPosition;
            this.getDuration = getDuration;
            this.seekTo = seekTo;
            this.isPlaying = isPlaying;
            this.pause = pause;
            this.start = start;
        }

        boolean isValid() {
            return getCurrentPosition != null && getDuration != null && seekTo != null;
        }
    }
}
