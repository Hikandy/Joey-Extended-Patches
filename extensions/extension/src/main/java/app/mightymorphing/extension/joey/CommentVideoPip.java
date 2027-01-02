package app.mightymorphing.extension.joey;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.TextureView;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewParent;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.WeakHashMap;

/**
 * Auto-minimizing hovering PiP mini-player inside Joey's {@code CommentActivity}.
 * When a playing post header video scrolls off screen into the comments, the live
 * {@code SimpleExoPlayer} seamlessly transfers to a rounded, draggable floating
 * {@link TextureView} overlay with zero re-buffering. Scrolling back up (or tapping
 * expand) docks it back into the post header. Strictly torn down on close, swipe to
 * another post, fragment pause/destroy, or Activity pause/destroy.
 */
@SuppressWarnings("unused")
public final class CommentVideoPip {
    private static final String PREFS = "mighty_morphing";
    static final String KEY_ENABLED = "comment_video_pip_enabled";
    private static final String KEY_X_FRAC = "comment_pip_x_frac";
    private static final String KEY_Y_FRAC = "comment_pip_y_frac";
    private static final String KEY_SCALE = "comment_pip_scale";

    static final float MIN_USER_SCALE = 0.55f;
    static final float MAX_USER_SCALE = 2.6f;

    static final int CORNER_NONE = 0;
    static final int CORNER_TOP_LEFT = 1;
    static final int CORNER_TOP_RIGHT = 2;
    static final int CORNER_BOTTOM_LEFT = 3;
    static final int CORNER_BOTTOM_RIGHT = 4;

    static final int STASH_NONE = 0;
    static final int STASH_LEFT = 1;
    static final int STASH_RIGHT = 2;

    static final int FLING_ACTION_SNAP = 0;
    static final int FLING_ACTION_STASH_LEFT = 1;
    static final int FLING_ACTION_STASH_RIGHT = 2;
    static final int FLING_ACTION_DISMISS = 3;

    static final float FLING_FRICTION = 4.2f;
    static final float STASH_PEEK_DP = 36f;
    static final float SPRING_SNAP_STIFFNESS = 480f;
    static final float SPRING_SNAP_DAMPING = 0.78f;
    static final float SPRING_GLIDE_STIFFNESS = 420f;
    static final float SPRING_GLIDE_DAMPING = 1.0f;

    private static final int TAG_FLOATING_CARD = 0x4d4f0111;
    private static final long CONTROLS_HIDE_DELAY_MS = 2500L;

    static final float MIN_MINI_ASPECT = 0.55f;
    static final float MAX_MINI_ASPECT = 2.0f;
    static final float AUTO_MINIMIZE_RATIO = 0.35f;
    static final float DOCK_BACK_RATIO = 0.45f;

    private static volatile Boolean sEnabled;
    private static volatile Handler sMain;
    private static volatile WeakReference<Activity> sResumedActivity = new WeakReference<>(null);
    private static final WeakHashMap<Activity, Session> SESSIONS = new WeakHashMap<>();

    // Cached reflection handles
    private static volatile boolean sReflectDone;
    private static volatile Field sJaHYField;
    private static volatile Method sFragGetActivity;
    private static volatile Field sF0GField;
    private static volatile Field sF0VField;
    private static volatile Field sF0ItemViewField;
    private static volatile Method sF0SetRecyclable;
    private static volatile Field sF0BHolderField;
    private static volatile Field sPageListenerActField;
    private static volatile Field sExoViewField;
    private static volatile Method sPlayerSetTexMethod;
    private static volatile Method sPlayerClearTexMethod;
    private static volatile Method sViewSetPlayerMethod;
    private static volatile Method sViewGetSurfaceMethod;

    private CommentVideoPip() {
    }

    private static Handler mainHandler() {
        Handler h = sMain;
        if (h == null) {
            h = new Handler(Looper.getMainLooper());
            sMain = h;
        }
        return h;
    }

    static boolean hitsFloatingCard(Activity activity, float rawX, float rawY) {
        if (activity == null) return false;
        Session s;
        synchronized (SESSIONS) {
            s = SESSIONS.get(activity);
        }
        if (s == null || !s.floating) return false;
        FrameLayout card = s.card();
        if (card == null || !card.isShown() || card.getWidth() <= 0 || card.getHeight() <= 0) {
            return false;
        }
        int[] loc = new int[2];
        card.getLocationOnScreen(loc);
        return rawX >= loc[0] && rawX < loc[0] + card.getWidth()
                && rawY >= loc[1] && rawY < loc[1] + card.getHeight();
    }

    private static final class Session {
        WeakReference<Object> fragmentRef = new WeakReference<>(null);
        WeakReference<View> rvRef = new WeakReference<>(null);
        WeakReference<Object> holderRef = new WeakReference<>(null);
        WeakReference<Object> exoHelperRef = new WeakReference<>(null);
        WeakReference<View> headerExoViewRef = new WeakReference<>(null);

        int videoWidth;
        int videoHeight;
        boolean isPlaying;
        boolean muted;
        boolean floating;
        boolean recyclableLocked;
        boolean dismissedForHolder;
        boolean controlsVisible;
        boolean pendingSwap;
        boolean activityPaused;
        int stashedSide;

        WeakReference<PipCardLayout> cardRef = new WeakReference<>(null);
        WeakReference<GradientDrawable> cardBorderRef = new WeakReference<>(null);
        WeakReference<CornerGripView> cornerGripRef = new WeakReference<>(null);
        WeakReference<StashHandleView> stashHandleRef = new WeakReference<>(null);
        WeakReference<TextureView> miniTextureRef = new WeakReference<>(null);
        WeakReference<View> controlsOverlayRef = new WeakReference<>(null);
        WeakReference<ImageView> playBtnRef = new WeakReference<>(null);
        WeakReference<ImageView> muteBtnRef = new WeakReference<>(null);
        PipPhysicsAnimator physicsAnimator;
        Runnable hideControlsRunnable;

        PipCardLayout card() { return cardRef.get(); }
        GradientDrawable cardBorder() { return cardBorderRef.get(); }
        CornerGripView cornerGrip() { return cornerGripRef.get(); }
        StashHandleView stashHandle() { return stashHandleRef.get(); }
        TextureView miniTexture() { return miniTextureRef.get(); }
        View controlsOverlay() { return controlsOverlayRef.get(); }
        ImageView playBtn() { return playBtnRef.get(); }
        ImageView muteBtn() { return muteBtnRef.get(); }

        void cancelPhysics() {
            PipPhysicsAnimator a = physicsAnimator;
            physicsAnimator = null;
            if (a != null) a.cancel();
        }

        void clearUiRefs() {
            cancelPhysics();
            stashedSide = STASH_NONE;
            cardRef = new WeakReference<>(null);
            cardBorderRef = new WeakReference<>(null);
            cornerGripRef = new WeakReference<>(null);
            stashHandleRef = new WeakReference<>(null);
            miniTextureRef = new WeakReference<>(null);
            controlsOverlayRef = new WeakReference<>(null);
            playBtnRef = new WeakReference<>(null);
            muteBtnRef = new WeakReference<>(null);
            hideControlsRunnable = null;
        }

        void clearHolderIfDifferent(Object newHolder) {
            Object old = holderRef.get();
            if (old != newHolder) {
                dismissedForHolder = false;
                holderRef = new WeakReference<>(newHolder);
            }
        }
    }

    // ---- Pure Java helpers (JVM unit-tested) ----

    static int[] computeMiniWindowSize(int videoW, int videoH, float density, int maxWidthPx, int maxHeightPx) {
        return computeMiniWindowSize(videoW, videoH, density, maxWidthPx, maxHeightPx, 1.0f);
    }

    static int[] computeMiniWindowSize(int videoW, int videoH, float density,
                                       int maxWidthPx, int maxHeightPx, float userScale) {
        if (density <= 0f) density = 1f;
        float ratio = clampedMiniAspectRatio(videoW, videoH);
        float scale = clamp(Float.isFinite(userScale) ? userScale : 1.0f, MIN_USER_SCALE, MAX_USER_SCALE);

        float baseDp = (ratio >= 1f ? 184f : 132f) * scale;
        int w = Math.round(baseDp * density);
        int h = Math.round(w / ratio);

        int minW = Math.round(116f * density);
        int minH = Math.round(76f * density);
        if (maxWidthPx > 0 && minW > maxWidthPx) minW = maxWidthPx;
        if (maxHeightPx > 0 && minH > maxHeightPx) minH = maxHeightPx;

        float minHFromBoth = Math.max((float) minH, (float) minW / ratio);
        float maxHFromBoth = Float.MAX_VALUE;
        if (maxWidthPx > 0) maxHFromBoth = Math.min(maxHFromBoth, (float) maxWidthPx / ratio);
        if (maxHeightPx > 0) maxHFromBoth = Math.min(maxHFromBoth, (float) maxHeightPx);

        float fh = h;
        if (maxHFromBoth < minHFromBoth) {
            fh = maxHFromBoth;
        } else {
            fh = clamp(fh, minHFromBoth, maxHFromBoth);
        }
        int finalH = Math.max(1, Math.round(fh));
        int finalW = Math.max(1, Math.round(fh * ratio));
        if (maxWidthPx > 0 && finalW > maxWidthPx) finalW = maxWidthPx;
        if (maxHeightPx > 0 && finalH > maxHeightPx) finalH = maxHeightPx;
        return new int[]{finalW, finalH};
    }

    static float clampedMiniAspectRatio(int videoW, int videoH) {
        float ratio = (videoW > 0 && videoH > 0) ? ((float) videoW / (float) videoH) : (16f / 9f);
        if (!Float.isFinite(ratio) || ratio <= 0f) ratio = 16f / 9f;
        if (ratio < MIN_MINI_ASPECT) ratio = MIN_MINI_ASPECT;
        if (ratio > MAX_MINI_ASPECT) ratio = MAX_MINI_ASPECT;
        return ratio;
    }

    static int detectResizeCorner(float localX, float localY, int viewW, int viewH, float hitPx) {
        if (viewW <= 0 || viewH <= 0 || hitPx <= 0f) return CORNER_NONE;
        float hz = Math.min(hitPx, Math.min(viewW, viewH) * 0.36f);
        boolean left = localX <= hz;
        boolean right = localX >= viewW - hz;
        boolean top = localY <= hz;
        boolean bottom = localY >= viewH - hz;
        if (top && left) return CORNER_TOP_LEFT;
        if (top && right) return CORNER_TOP_RIGHT;
        if (bottom && left) return CORNER_BOTTOM_LEFT;
        if (bottom && right) return CORNER_BOTTOM_RIGHT;
        return CORNER_NONE;
    }

    static int computeInnerCorner(float cardX, float cardY, int cardW, int cardH,
                                  int boundsLeft, int boundsTop, int boundsRight, int boundsBottom) {
        float cardCx = cardX + cardW * 0.5f;
        float cardCy = cardY + cardH * 0.5f;
        float boundsCx = (boundsLeft + boundsRight) * 0.5f;
        float boundsCy = (boundsTop + boundsBottom) * 0.5f;
        boolean onRight = cardCx >= boundsCx;
        boolean onBottom = cardCy >= boundsCy;
        if (onBottom) {
            return onRight ? CORNER_TOP_LEFT : CORNER_TOP_RIGHT;
        }
        return onRight ? CORNER_BOTTOM_LEFT : CORNER_BOTTOM_RIGHT;
    }

    static int[] computeCornerResize(int corner, float startX, float startY, int startW, int startH,
                                     float dx, float dy, float aspectRatio,
                                     int minW, int minH, int maxW, int maxH,
                                     int boundsLeft, int boundsTop, int boundsRight, int boundsBottom) {
        float r = (!Float.isFinite(aspectRatio) || aspectRatio <= 0f) ? (16f / 9f) : aspectRatio;
        float anchorX, anchorY, availW, availH, targetW, targetH;
        switch (corner) {
            case CORNER_TOP_LEFT:
                anchorX = startX + startW;
                anchorY = startY + startH;
                availW = anchorX - boundsLeft;
                availH = anchorY - boundsTop;
                targetW = startW - dx;
                targetH = startH - dy;
                break;
            case CORNER_TOP_RIGHT:
                anchorX = startX;
                anchorY = startY + startH;
                availW = boundsRight - anchorX;
                availH = anchorY - boundsTop;
                targetW = startW + dx;
                targetH = startH - dy;
                break;
            case CORNER_BOTTOM_LEFT:
                anchorX = startX + startW;
                anchorY = startY;
                availW = anchorX - boundsLeft;
                availH = boundsBottom - anchorY;
                targetW = startW - dx;
                targetH = startH + dy;
                break;
            case CORNER_BOTTOM_RIGHT:
            default:
                anchorX = startX;
                anchorY = startY;
                availW = boundsRight - anchorX;
                availH = boundsBottom - anchorY;
                targetW = startW + dx;
                targetH = startH + dy;
                break;
        }

        float projH = (targetW * r + targetH) / (r * r + 1f);
        float minHFromBoth = Math.max((float) minH, (float) minW / r);
        float maxHFromBoth = Math.min((float) maxH, (float) maxW / r);
        float maxHByBounds = Math.min(Math.max(1f, availH), Math.max(1f, availW) / r);
        float maxHAllowed = Math.min(maxHFromBoth, maxHByBounds);

        float finalHf;
        if (maxHAllowed < minHFromBoth) {
            finalHf = Math.max(1f, maxHAllowed);
        } else {
            finalHf = clamp(projH, minHFromBoth, maxHAllowed);
        }

        int finalH = Math.max(1, Math.round(finalHf));
        int finalW = Math.max(1, Math.round(finalHf * r));

        float newX, newY;
        switch (corner) {
            case CORNER_TOP_LEFT:
                newX = anchorX - finalW;
                newY = anchorY - finalH;
                break;
            case CORNER_TOP_RIGHT:
                newX = anchorX;
                newY = anchorY - finalH;
                break;
            case CORNER_BOTTOM_LEFT:
                newX = anchorX - finalW;
                newY = anchorY;
                break;
            case CORNER_BOTTOM_RIGHT:
            default:
                newX = anchorX;
                newY = anchorY;
                break;
        }

        int clampedX = Math.round(clamp(newX, boundsLeft, Math.max(boundsLeft, boundsRight - finalW)));
        int clampedY = Math.round(clamp(newY, boundsTop, Math.max(boundsTop, boundsBottom - finalH)));
        return new int[]{clampedX, clampedY, finalW, finalH};
    }

    static int[] computePinchResize(float startX, float startY, int startW, int startH,
                                    float scaleFactor, float aspectRatio,
                                    int minW, int minH, int maxW, int maxH,
                                    int boundsLeft, int boundsTop, int boundsRight, int boundsBottom) {
        float r = (!Float.isFinite(aspectRatio) || aspectRatio <= 0f) ? (16f / 9f) : aspectRatio;
        float sf = (!Float.isFinite(scaleFactor) || scaleFactor <= 0f) ? 1f : scaleFactor;
        float cx = startX + startW * 0.5f;
        float cy = startY + startH * 0.5f;
        float boundsW = Math.max(1f, boundsRight - boundsLeft);
        float boundsH = Math.max(1f, boundsBottom - boundsTop);

        float targetH = startH * sf;
        float minHFromBoth = Math.max((float) minH, (float) minW / r);
        float maxHFromBoth = Math.min((float) maxH, (float) maxW / r);
        float maxHByBounds = Math.min(boundsH, boundsW / r);
        float maxHAllowed = Math.min(maxHFromBoth, maxHByBounds);

        float finalHf;
        if (maxHAllowed < minHFromBoth) {
            finalHf = Math.max(1f, maxHAllowed);
        } else {
            finalHf = clamp(targetH, minHFromBoth, maxHAllowed);
        }

        int finalH = Math.max(1, Math.round(finalHf));
        int finalW = Math.max(1, Math.round(finalHf * r));
        int newX = Math.round(clamp(cx - finalW * 0.5f, boundsLeft, Math.max(boundsLeft, boundsRight - finalW)));
        int newY = Math.round(clamp(cy - finalH * 0.5f, boundsTop, Math.max(boundsTop, boundsBottom - finalH)));
        return new int[]{newX, newY, finalW, finalH};
    }

    static int[][] computeGestureExclusionBounds(int w, int h, int maxEdgePx) {
        if (w <= 0 || h <= 0 || maxEdgePx <= 0) return new int[0][0];
        if (h <= maxEdgePx) {
            return new int[][]{{0, 0, w, h}};
        }
        int topH = maxEdgePx / 2;
        int botH = maxEdgePx - topH;
        return new int[][]{
                {0, 0, w, topH},
                {0, h - botH, w, h}
        };
    }

    static final class SpringAxis {
        final float startOffset;
        final float startVel;
        final float target;
        final float stiffness;
        final float dampingRatio;

        SpringAxis(float startPos, float targetPos, float startVelPxPerSec, float stiffness, float dampingRatio) {
            this.startOffset = startPos - targetPos;
            this.startVel = Float.isFinite(startVelPxPerSec) ? startVelPxPerSec : 0f;
            this.target = targetPos;
            this.stiffness = Math.max(1f, stiffness);
            this.dampingRatio = Math.max(0.05f, Math.min(1f, dampingRatio));
        }

        float positionAt(float dtSec) {
            float t = Math.max(0f, dtSec);
            double omega = Math.sqrt(stiffness);
            double displacement;
            if (dampingRatio >= 0.9999f) {
                double b = startVel + omega * startOffset;
                displacement = (startOffset + b * t) * Math.exp(-omega * t);
            } else {
                double decay = dampingRatio * omega;
                double omegaD = omega * Math.sqrt(1.0 - dampingRatio * dampingRatio);
                double b = (startVel + decay * startOffset) / omegaD;
                displacement = Math.exp(-decay * t) * (startOffset * Math.cos(omegaD * t) + b * Math.sin(omegaD * t));
            }
            return target + (float) displacement;
        }

        float velocityAt(float dtSec) {
            float t = Math.max(0f, dtSec);
            double omega = Math.sqrt(stiffness);
            double vel;
            if (dampingRatio >= 0.9999f) {
                double b = startVel + omega * startOffset;
                vel = (b - omega * (startOffset + b * t)) * Math.exp(-omega * t);
            } else {
                double decay = dampingRatio * omega;
                double omegaD = omega * Math.sqrt(1.0 - dampingRatio * dampingRatio);
                double a = startOffset;
                double b = (startVel + decay * a) / omegaD;
                double env = Math.exp(-decay * t);
                double cos = Math.cos(omegaD * t);
                double sin = Math.sin(omegaD * t);
                vel = env * ((b * omegaD - a * decay) * cos - (a * omegaD + b * decay) * sin);
            }
            return (float) vel;
        }

        boolean isSettledAt(float dtSec) {
            if (dtSec >= 1.2f) return true;
            return Math.abs(positionAt(dtSec) - target) < 0.5f && Math.abs(velocityAt(dtSec)) < 10f;
        }
    }

    static final class FlingOutcome {
        final int action;
        final float targetX;
        final float targetY;

        FlingOutcome(int action, float targetX, float targetY) {
            this.action = action;
            this.targetX = targetX;
            this.targetY = targetY;
        }
    }

    static FlingOutcome resolveFlingOutcome(float x, float y, int cardW, int cardH, float vx, float vy,
                                            int boundsLeft, int boundsTop, int boundsRight, int boundsBottom,
                                            int rootW, int rootH, float density, int wasStashed) {
        float d = density > 0f ? density : 1f;
        float peekPx = Math.min(cardW * 0.45f, STASH_PEEK_DP * d);
        float minX = boundsLeft;
        float maxX = Math.max(minX, boundsRight - cardW);
        float minY = boundsTop;
        float maxY = Math.max(minY, boundsBottom - cardH);

        float projX = x + vx / FLING_FRICTION;
        float projY = y + vy / FLING_FRICTION;
        float clampedY = clamp(projY, minY, maxY);

        float stashLeftX = -cardW + peekPx;
        float stashRightX = rootW - peekPx;

        // Case A: Started stashed — pull inward or flick inward to unstash, otherwise stay tucked.
        if (wasStashed == STASH_LEFT) {
            boolean unstash = x >= boundsLeft - cardW * 0.35f || vx > 600f * d;
            if (!unstash) {
                return new FlingOutcome(FLING_ACTION_STASH_LEFT, stashLeftX, clampedY);
            }
        } else if (wasStashed == STASH_RIGHT) {
            boolean unstash = (x + cardW) <= boundsRight + cardW * 0.35f || vx < -600f * d;
            if (!unstash) {
                return new FlingOutcome(FLING_ACTION_STASH_RIGHT, stashRightX, clampedY);
            }
        }

        // Case B: Fling-to-dismiss downward (fast downward flick or dragged past bottom edge).
        boolean fastDownFlick = vy > 1400f * d
                && vy > Math.abs(vx) * 1.15f
                && (projY + cardH > boundsBottom - cardH * 0.35f
                    || (y + cardH * 0.5f) > (boundsTop + boundsBottom) * 0.5f);
        boolean draggedPastBottom = (y + cardH) > (boundsBottom + cardH * 0.30f) && vy >= -300f * d;
        if (fastDownFlick || draggedPastBottom) {
            return new FlingOutcome(
                    FLING_ACTION_DISMISS,
                    clamp(x + vx * 0.12f, stashLeftX, stashRightX),
                    rootH + cardH * 0.25f);
        }

        // Case C: Edge stash / tuck left or right (only when not just unstashing inward).
        if (wasStashed == STASH_NONE) {
            boolean stashLeft = (x < boundsLeft - cardW * 0.28f && vx <= 400f * d)
                    || (vx < -1400f * d && Math.abs(vx) > Math.abs(vy) * 1.2f
                        && projX < boundsLeft - cardW * 0.45f);
            if (stashLeft) {
                return new FlingOutcome(FLING_ACTION_STASH_LEFT, stashLeftX, clampedY);
            }
            boolean stashRight = ((x + cardW) > boundsRight + cardW * 0.28f && vx >= -400f * d)
                    || (vx > 1400f * d && Math.abs(vx) > Math.abs(vy) * 1.2f
                        && (projX + cardW) > boundsRight + cardW * 0.45f);
            if (stashRight) {
                return new FlingOutcome(FLING_ACTION_STASH_RIGHT, stashRightX, clampedY);
            }
        }

        // Case D: Magnetic left/right edge snap using velocity-projected horizontal center.
        float targetX = (projX + cardW * 0.5f) < (boundsLeft + boundsRight) * 0.5f ? minX : maxX;
        return new FlingOutcome(FLING_ACTION_SNAP, targetX, clampedY);
    }

    static float computeDragAlpha(float y, int cardH, int boundsBottom) {
        if (cardH <= 0 || y + cardH <= boundsBottom) return 1.0f;
        float over = (y + cardH) - boundsBottom;
        float frac = clamp(over / (cardH * 0.5f), 0f, 1f);
        return clamp(1.0f - 0.45f * frac, 0.55f, 1.0f);
    }

    static boolean shouldAutoMinimize(boolean enabled, boolean isPlaying, boolean alreadyFloating,
                                      boolean dismissedForPost, float visibleRatio) {
        return enabled && isPlaying && !alreadyFloating && !dismissedForPost && visibleRatio < AUTO_MINIMIZE_RATIO;
    }

    static boolean shouldDockBack(boolean floating, boolean headerAttached, int firstVisiblePos, float visibleRatio) {
        return shouldDockBack(floating, headerAttached, firstVisiblePos, visibleRatio, false);
    }

    static boolean shouldDockBack(boolean floating, boolean headerAttached, int firstVisiblePos,
                                  float visibleRatio, boolean atTop) {
        if (!floating || !headerAttached) return false;
        if (atTop && firstVisiblePos <= 0) return true;
        return firstVisiblePos == 0 && visibleRatio >= DOCK_BACK_RATIO;
    }

    // ---- Settings ----

    public static boolean isEnabled(Context context) {
        Boolean cached = sEnabled;
        if (cached != null) return cached;
        if (context == null) return true;
        try {
            boolean val = prefs(context).getBoolean(KEY_ENABLED, true);
            sEnabled = val;
            return val;
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static void setEnabled(Context context, boolean enabled) {
        sEnabled = enabled;
        if (context == null) return;
        try {
            prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply();
        } catch (Throwable ignored) {
        }
    }

    private static SharedPreferences prefs(Context context) {
        Context app = context.getApplicationContext();
        if (app == null) app = context;
        return app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ---- Protection / coordination checks used by VideoPip ----

    static boolean isProtectingExoHelper(Object exoHelper) {
        if (exoHelper == null) return false;
        synchronized (SESSIONS) {
            for (Session s : SESSIONS.values()) {
                if (s != null && s.floating && s.exoHelperRef.get() == exoHelper) {
                    return true;
                }
            }
        }
        return false;
    }

    static boolean shouldBlockExoStart(Object exoHelper, Activity ownerAct) {
        Activity resumed = sResumedActivity.get();
        if (resumed == null || resumed.isFinishing()) return false;
        if (ownerAct != null && ownerAct != resumed && !VideoPip.isPhotoViewerActivity(ownerAct)) {
            return true;
        }
        if (ownerAct == resumed) {
            View exoView = VideoPip.readExoView(exoHelper);
            View rv = findOwningRecyclerView(exoView);
            if (rv != null && rv.getWidth() > 0 && !isRvOnScreen(resumed, rv)) {
                return true;
            }
        }
        return false;
    }

    static void onAnotherExoStarting(Object startingExoHelper) {
        java.util.ArrayList<java.util.Map.Entry<Activity, Session>> toDismiss = null;
        synchronized (SESSIONS) {
            for (java.util.Map.Entry<Activity, Session> e : SESSIONS.entrySet()) {
                Session s = e.getValue();
                if (s != null && s.floating && s.exoHelperRef.get() != startingExoHelper) {
                    if (toDismiss == null) toDismiss = new java.util.ArrayList<>();
                    toDismiss.add(e);
                }
            }
        }
        if (toDismiss != null) {
            for (int i = 0; i < toDismiss.size(); i++) {
                java.util.Map.Entry<Activity, Session> e = toDismiss.get(i);
                dismissFloating(e.getKey(), e.getValue(), true);
            }
        }
    }

    static boolean onHolderAutoplayAttempt(Object holder) {
        if (holder == null) return false;
        try {
            ensureReflection();
            View headerExoView = readFieldView(sF0VField, holder);
            View itemView = readFieldView(sF0ItemViewField, holder);
            Activity holderAct = unwrapActivity(headerExoView != null ? headerExoView.getContext()
                    : (itemView != null ? itemView.getContext() : null));
            Activity resumed = sResumedActivity.get();
            if (resumed != null && !resumed.isFinishing()) {
                if (holderAct != null && holderAct != resumed) {
                    return true;
                }
                if (holderAct == resumed) {
                    View rv = findOwningRecyclerView(headerExoView != null ? headerExoView : itemView);
                    if (rv != null && rv.getWidth() > 0 && !isRvOnScreen(resumed, rv)) {
                        return true;
                    }
                    Session session;
                    synchronized (SESSIONS) {
                        session = SESSIONS.get(resumed);
                    }
                    if (session != null && session.floating) {
                        if (session.holderRef.get() == holder) {
                            if (headerExoView != null && headerExoView.isAttachedToWindow()) {
                                dockBackToHeader(resumed, session);
                            }
                            return VideoPip.readExoPlayer(session.exoHelperRef.get()) != null;
                        } else {
                            dismissFloating(resumed, session, true);
                            return false;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    // ---- Bytecode hooks ----

    public static void onActivityResumed(Activity activity) {
        if (!isCommentActivity(activity) || activity.isFinishing()) return;
        try {
            sResumedActivity = new WeakReference<>(activity);
            Session session = getOrCreateSession(activity);
            session.activityPaused = false;
            VideoPip.releasePlayersNotOwnedBy(activity);
        } catch (Throwable ignored) {
        }
    }

    public static void onCommentRecyclerScrolled(View rv) {
        if (rv == null) return;
        CommentMedia.prefetchFromRecycler(rv);
        try {
            Activity activity = unwrapActivity(rv.getContext());
            if (!isCommentActivity(activity) || activity.isFinishing()) return;
            Session session;
            synchronized (SESSIONS) {
                session = SESSIONS.get(activity);
            }
            if (session == null || session.activityPaused) return;
            if (session.floating) {
                View trackedRv = session.rvRef.get();
                if (trackedRv != null && trackedRv != rv) return;
                if (trackedRv == null) {
                    if (!isRvOnScreen(activity, rv)) return;
                    Object trackedHolder = session.holderRef.get();
                    if (trackedHolder != null && findHeaderHolderForObj(rv, trackedHolder)) {
                        session.rvRef = new WeakReference<>(rv);
                    } else {
                        return;
                    }
                }
                onScrollTick(activity, session, rv);
            } else {
                Object exoHelper = session.exoHelperRef.get();
                if (exoHelper == null || !session.isPlaying) return;
                View trackedRv = session.rvRef.get();
                if (trackedRv == null) {
                    View headerExoView = session.headerExoViewRef.get();
                    if (findOwningRecyclerView(headerExoView) == rv
                            || findHeaderHolderForExo(rv, exoHelper) != null) {
                        session.rvRef = new WeakReference<>(rv);
                        trackedRv = rv;
                    }
                }
                if (trackedRv == rv) {
                    onScrollTick(activity, session, rv);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    public static void onExoStateChanged(Object exoHelper, boolean playWhenReady, int playbackState) {
        if (exoHelper == null) return;
        try {
            Activity activity = ownerCommentActivity(exoHelper);
            if (activity == null || activity.isFinishing()) return;
            Session session = getOrCreateSession(activity);
            if (session.activityPaused) return;
            boolean activePlaying = playWhenReady && (playbackState == 2 || playbackState == 3);
            if (session.floating && session.exoHelperRef.get() != exoHelper) {
                if (activePlaying) {
                    dismissFloating(activity, session, true);
                } else {
                    return;
                }
            }
            View exoView = VideoPip.readExoView(exoHelper);
            View rv = findOwningRecyclerView(exoView);
            if (rv != null && !session.floating) {
                session.rvRef = new WeakReference<>(rv);
            }
            if (rv != null) {
                Object holder = findHeaderHolderForExo(rv, exoHelper);
                if (holder != null) {
                    session.clearHolderIfDifferent(holder);
                    View hv = readFieldView(sF0VField, holder);
                    if (hv != null) session.headerExoViewRef = new WeakReference<>(hv);
                }
            }
            session.exoHelperRef = new WeakReference<>(exoHelper);
            session.isPlaying = activePlaying;
            Object player = VideoPip.readExoPlayer(exoHelper);
            if (player != null) {
                session.muted = VideoPip.readPlayerVolume(player) <= 0.01f;
            }
            if (session.floating) {
                mainHandler().post(() -> {
                    if (!activity.isFinishing() && session.floating) {
                        updateControlIcons(session);
                    }
                });
            }
        } catch (Throwable ignored) {
        }
    }

    public static void onExoVideoSize(Object exoHelper, int w, int h) {
        if (exoHelper == null || w <= 0 || h <= 0) return;
        try {
            Activity activity = ownerCommentActivity(exoHelper);
            if (activity == null || activity.isFinishing()) return;
            Session session = getOrCreateSession(activity);
            if (session.floating && session.exoHelperRef.get() != exoHelper) return;
            session.exoHelperRef = new WeakReference<>(exoHelper);
            session.videoWidth = w;
            session.videoHeight = h;
            if (session.floating && session.card() != null) {
                final WeakReference<Activity> actRef = new WeakReference<>(activity);
                final WeakReference<Session> sessRef = new WeakReference<>(session);
                mainHandler().post(() -> {
                    Activity a = actRef.get();
                    Session s = sessRef.get();
                    if (a != null && s != null && !a.isFinishing() && s.floating) {
                        resizeAndClampCard(a, s);
                    }
                });
            }
        } catch (Throwable ignored) {
        }
    }

    public static boolean shouldKeepPlayingOnHeaderDetach(Object attachListener) {
        if (attachListener == null) return false;
        try {
            ensureReflection();
            Object holder = readFieldObj(sF0BHolderField, attachListener);
            if (holder == null) return false;
            View headerExoView = readFieldView(sF0VField, holder);
            if (headerExoView == null) return false;
            Activity activity = unwrapActivity(headerExoView.getContext());
            if (!isCommentActivity(activity) || activity.isFinishing()) return false;
            if (!isEnabled(activity)) return false;

            Session session = getOrCreateSession(activity);
            if (session.activityPaused) return false;

            if (session.floating && session.holderRef.get() == holder) {
                return true;
            }

            Object exoHelper = readFieldObj(sF0GField, holder);
            if (exoHelper == null) return false;
            Object player = VideoPip.readExoPlayer(exoHelper);
            if (player == null) return false;

            // Only auto-minimize if this header's owning RecyclerView is actually on-screen.
            View rv = findOwningRecyclerView(headerExoView);
            if (rv == null) rv = session.rvRef.get();
            if (rv != null) {
                if (!isRvOnScreen(activity, rv)) return false;
                session.rvRef = new WeakReference<>(rv);
            }

            session.clearHolderIfDifferent(holder);
            session.exoHelperRef = new WeakReference<>(exoHelper);
            session.headerExoViewRef = new WeakReference<>(headerExoView);

            if (!session.dismissedForHolder && session.isPlaying && !session.floating) {
                minimizeToFloating(activity, session);
                return session.floating;
            }
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void onHeaderViewAttached(Object attachListener) {
        if (attachListener == null) return;
        try {
            ensureReflection();
            Object holder = readFieldObj(sF0BHolderField, attachListener);
            if (holder == null) return;
            Session target = null;
            Activity targetAct = null;
            synchronized (SESSIONS) {
                for (java.util.Map.Entry<Activity, Session> e : SESSIONS.entrySet()) {
                    Session s = e.getValue();
                    if (s != null && s.floating && s.holderRef.get() == holder) {
                        target = s;
                        targetAct = e.getKey();
                        break;
                    }
                }
            }
            if (target == null || targetAct == null || targetAct.isFinishing() || target.activityPaused) {
                return;
            }
            View itemView = readFieldView(sF0ItemViewField, holder);
            View rv = findOwningRecyclerView(itemView);
            if (rv == null) rv = target.rvRef.get();
            if (rv != null) target.rvRef = new WeakReference<>(rv);

            final Activity act = targetAct;
            final Session sess = target;
            final View checkRv = rv;
            Runnable check = () -> {
                if (act.isFinishing() || sess.activityPaused || !sess.floating) return;
                if (sess.holderRef.get() != holder) return;
                View useRv = checkRv != null ? checkRv : sess.rvRef.get();
                if (useRv != null) {
                    onScrollTick(act, sess, useRv);
                }
            };
            if (checkRv != null) {
                checkRv.post(check);
            } else {
                mainHandler().post(check);
            }
        } catch (Throwable ignored) {
        }
    }

    public static void onHolderPaused(Object holder) {
        if (holder == null) return;
        try {
            Session target = null;
            Activity targetAct = null;
            synchronized (SESSIONS) {
                for (java.util.Map.Entry<Activity, Session> e : SESSIONS.entrySet()) {
                    Session s = e.getValue();
                    if (s != null && s.floating && s.holderRef.get() == holder) {
                        target = s;
                        targetAct = e.getKey();
                        break;
                    }
                }
            }
            if (target != null && targetAct != null) {
                dismissFloating(targetAct, target, false);
            }
        } catch (Throwable ignored) {
        }
    }

    public static void onViewPagerPageSelected(Object pageListener) {
        if (pageListener == null) return;
        try {
            ensureReflection();
            Object actObj = readFieldObj(sPageListenerActField, pageListener);
            if (!(actObj instanceof Activity)) return;
            Activity activity = (Activity) actObj;
            if (!isCommentActivity(activity)) return;
            Session session;
            synchronized (SESSIONS) {
                session = SESSIONS.get(activity);
            }
            if (session != null && session.floating) {
                dismissFloating(activity, session, true);
            }
            VideoPip.releaseCommentPlayersOffScreen(activity);
        } catch (Throwable ignored) {
        }
    }

    public static void onHolderReset(Object holder) {
        if (holder == null) return;
        try {
            Session target = null;
            Activity targetAct = null;
            synchronized (SESSIONS) {
                for (java.util.Map.Entry<Activity, Session> e : SESSIONS.entrySet()) {
                    Session s = e.getValue();
                    if (s != null && s.holderRef.get() == holder) {
                        target = s;
                        targetAct = e.getKey();
                        break;
                    }
                }
            }
            if (target == null) return;
            dismissFloating(targetAct, target, false);
            target.holderRef = new WeakReference<>(null);
            target.exoHelperRef = new WeakReference<>(null);
            target.headerExoViewRef = new WeakReference<>(null);
            target.isPlaying = false;
            target.dismissedForHolder = false;
        } catch (Throwable ignored) {
        }
    }

    public static void onCommentFragmentPaused(Object jaHFragment) {
        if (jaHFragment == null) return;
        try {
            ensureReflection();
            Activity activity = getFragmentActivity(jaHFragment);
            if (!isCommentActivity(activity)) return;
            Session session;
            synchronized (SESSIONS) {
                session = SESSIONS.get(activity);
            }
            if (session == null || !session.floating) return;
            View rv = readFieldView(sJaHYField, jaHFragment);
            View trackedRv = session.rvRef.get();
            if (trackedRv == null || trackedRv == rv) {
                dismissFloating(activity, session, true);
            }
        } catch (Throwable ignored) {
        }
    }

    public static void onActivityStopped(Activity activity) {
        if (!isCommentActivity(activity)) return;
        try {
            if (sResumedActivity.get() == activity) {
                sResumedActivity = new WeakReference<>(null);
            }
            Session session;
            synchronized (SESSIONS) {
                session = SESSIONS.get(activity);
            }
            if (session != null) {
                session.activityPaused = true;
                dismissFloating(activity, session, true);
            }
            VideoPip.releasePlayersOwnedBy(activity);
        } catch (Throwable ignored) {
        }
    }

    public static void onActivityDestroyed(Activity activity) {
        if (activity == null) return;
        try {
            if (sResumedActivity.get() == activity) {
                sResumedActivity = new WeakReference<>(null);
            }
            Session session;
            synchronized (SESSIONS) {
                session = SESSIONS.remove(activity);
            }
            if (session != null) {
                session.activityPaused = true;
                try {
                    dismissFloating(activity, session, true);
                } catch (Throwable ignored) {
                }
                try {
                    PipCardLayout card = session.card();
                    if (card != null && card.getParent() instanceof ViewGroup) {
                        ((ViewGroup) card.getParent()).removeView(card);
                    }
                } catch (Throwable ignored) {
                } finally {
                    session.clearUiRefs();
                    session.fragmentRef = new WeakReference<>(null);
                    session.rvRef = new WeakReference<>(null);
                    session.holderRef = new WeakReference<>(null);
                    session.exoHelperRef = new WeakReference<>(null);
                    session.headerExoViewRef = new WeakReference<>(null);
                }
            }
            VideoPip.releasePlayersOwnedBy(activity);
        } catch (Throwable ignored) {
        }
    }

    // ---- Scroll logic ----

    private static void onScrollTick(Activity activity, Session session, View rv) {
        if (!isRvOnScreen(activity, rv)) {
            if (session.floating) {
                dismissFloating(activity, session, true);
            }
            return;
        }

        Object holder = session.holderRef.get();
        Object exoHelper = session.exoHelperRef.get();
        View headerExoView = session.headerExoViewRef.get();
        if (holder == null || exoHelper == null || headerExoView == null) return;

        Object player = VideoPip.readExoPlayer(exoHelper);
        if (player == null) {
            if (session.floating) {
                dismissFloating(activity, session, false);
            }
            return;
        }

        float visRatio = computeVerticalVisibleRatio(headerExoView, rv);
        if (visRatio <= 0f && headerExoView.isAttachedToWindow() && headerExoView.getHeight() <= 0) {
            View itemView = readFieldView(sF0ItemViewField, holder);
            if (itemView != null) {
                visRatio = computeVerticalVisibleRatio(itemView, rv);
            }
        }
        boolean attached = headerExoView.isAttachedToWindow();
        int firstPos = readFirstVisiblePos(rv);
        boolean atTop = !rv.canScrollVertically(-1);

        if (!session.floating) {
            if (shouldAutoMinimize(isEnabled(activity), session.isPlaying, false,
                    session.dismissedForHolder, visRatio)) {
                minimizeToFloating(activity, session);
            }
        } else {
            if (shouldDockBack(true, attached, firstPos, visRatio, atTop)) {
                dockBackToHeader(activity, session);
            }
        }
    }

    private static float computeVerticalVisibleRatio(View target, View rv) {
        if (target == null || !target.isAttachedToWindow() || target.getVisibility() != View.VISIBLE) {
            return 0f;
        }
        int fullH = target.getHeight();
        if (fullH <= 0) return 0f;
        Rect rvRect = new Rect();
        Rect targetRect = new Rect();
        if (!rv.getGlobalVisibleRect(rvRect) || !target.getGlobalVisibleRect(targetRect)) {
            return 0f;
        }
        int interTop = Math.max(rvRect.top, targetRect.top);
        int interBottom = Math.min(rvRect.bottom, targetRect.bottom);
        int interH = Math.max(0, interBottom - interTop);
        return (float) interH / (float) fullH;
    }

    static boolean isRvOnScreen(Activity activity, View rv) {
        if (rv == null || !rv.isShown() || !rv.isAttachedToWindow()) return false;
        int screenW = activity.getResources().getDisplayMetrics().widthPixels;
        Rect r = new Rect();
        if (!rv.getGlobalVisibleRect(r)) return false;
        int overlap = Math.min(screenW, r.right) - Math.max(0, r.left);
        return overlap >= screenW / 2;
    }

    static View findOwningRecyclerView(View startView) {
        if (startView == null) return null;
        ViewParent p = startView.getParent();
        while (p instanceof View) {
            Class<?> c = p.getClass();
            while (c != null) {
                if ("androidx.recyclerview.widget.RecyclerView".equals(c.getName())) {
                    return (View) p;
                }
                c = c.getSuperclass();
            }
            p = p.getParent();
        }
        return null;
    }

    // ---- Minimize / Dock / Dismiss ----

    private static void minimizeToFloating(Activity activity, Session session) {
        if (session.floating) return;
        Object holder = session.holderRef.get();
        Object exoHelper = session.exoHelperRef.get();
        View headerExoView = session.headerExoViewRef.get();
        Object player = VideoPip.readExoPlayer(exoHelper);
        if (holder == null || exoHelper == null || headerExoView == null || player == null) return;

        View content = activity.findViewById(android.R.id.content);
        if (!(content instanceof FrameLayout)) return;
        FrameLayout root = (FrameLayout) content;

        session.floating = true;
        session.cancelPhysics();
        session.stashedSide = STASH_NONE;
        lockRecyclable(holder, session, true);

        ensureCardUi(activity, root, session);
        resizeAndClampCard(activity, session);
        PipCardLayout card = session.card();
        if (card != null) {
            card.setAlpha(1f);
            card.setVisibility(View.VISIBLE);
            card.bringToFront();
        }
        updateStashUi(session);
        setControlsVisible(session, false);
        updateControlIcons(session);

        session.pendingSwap = true;
        TextureView miniTex = session.miniTexture();
        if (miniTex != null && miniTex.isAvailable()) {
            attachPlayerToMiniTexture(session, player, headerExoView);
        }
    }

    private static void attachPlayerToMiniTexture(Session session, Object player, View headerExoView) {
        TextureView miniTex = session.miniTexture();
        if (!session.floating || !session.pendingSwap || miniTex == null) return;
        session.pendingSwap = false;
        try {
            if (headerExoView != null) {
                View oldSurface = getVideoSurfaceView(headerExoView);
                if (oldSurface instanceof TextureView) {
                    clearPlayerTextureView(player, (TextureView) oldSurface);
                }
                setViewPlayer(headerExoView, null);
            }
            setPlayerTextureView(player, miniTex);
            if (session.isPlaying) {
                VideoPip.setPlayerPlayWhenReady(player, true);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void dockBackToHeader(Activity activity, Session session) {
        if (!session.floating) return;
        session.cancelPhysics();
        session.stashedSide = STASH_NONE;
        cancelHideControls(session);
        session.floating = false;
        session.pendingSwap = false;

        Object exoHelper = session.exoHelperRef.get();
        View headerExoView = session.headerExoViewRef.get();
        Object holder = session.holderRef.get();
        Object player = VideoPip.readExoPlayer(exoHelper);
        TextureView miniTex = session.miniTexture();

        try {
            if (player != null && miniTex != null) {
                clearPlayerTextureView(player, miniTex);
            }
        } catch (Throwable ignored) {
        }

        PipCardLayout card = session.card();
        if (card != null) {
            card.setAlpha(1f);
            card.setVisibility(View.GONE);
            updateStashUi(session);
        }

        try {
            if (headerExoView != null && player != null) {
                setViewPlayer(headerExoView, player);
                View headerSurface = getVideoSurfaceView(headerExoView);
                if (headerSurface instanceof TextureView && ((TextureView) headerSurface).isAvailable()) {
                    setPlayerTextureView(player, (TextureView) headerSurface);
                }
                headerExoView.setVisibility(View.VISIBLE);
                VideoPip.hideShutter(headerExoView);
                if (session.isPlaying) {
                    VideoPip.setPlayerPlayWhenReady(player, true);
                }
            }
        } catch (Throwable ignored) {
        }

        lockRecyclable(holder, session, false);
    }

    private static void dismissFloating(Activity activity, Session session, boolean releasePlayer) {
        session.cancelPhysics();
        session.stashedSide = STASH_NONE;
        cancelHideControls(session);
        boolean wasFloating = session.floating;
        session.floating = false;
        session.pendingSwap = false;

        Object exoHelper = session.exoHelperRef.get();
        Object holder = session.holderRef.get();
        Object player = VideoPip.readExoPlayer(exoHelper);

        TextureView miniTex = session.miniTexture();
        if (wasFloating && player != null && miniTex != null) {
            try {
                clearPlayerTextureView(player, miniTex);
            } catch (Throwable ignored) {
            }
        }

        PipCardLayout card = session.card();
        if (card != null) {
            card.setAlpha(1f);
            card.setVisibility(View.GONE);
            updateStashUi(session);
        }

        if (releasePlayer && wasFloating && exoHelper != null) {
            VideoPip.releaseExoHelperG1(exoHelper);
        }

        lockRecyclable(holder, session, false);
    }

    private static void lockRecyclable(Object holder, Session session, boolean lock) {
        if (holder == null) return;
        if (lock) {
            if (session.recyclableLocked) return;
            session.recyclableLocked = true;
            invokeSetRecyclable(holder, false);
        } else {
            if (!session.recyclableLocked) return;
            session.recyclableLocked = false;
            invokeSetRecyclable(holder, true);
        }
    }

    private static void invokeSetRecyclable(Object holder, boolean recyclable) {
        try {
            ensureReflection();
            if (sF0SetRecyclable != null && sF0SetRecyclable.getDeclaringClass().isInstance(holder)) {
                sF0SetRecyclable.invoke(holder, recyclable);
            }
        } catch (Throwable ignored) {
        }
    }

    // ---- Floating card UI ----

    private static void ensureCardUi(Activity activity, FrameLayout root, Session session) {
        PipCardLayout existingCard = session.card();
        if (existingCard != null && existingCard.getParent() == root) return;

        float density = activity.getResources().getDisplayMetrics().density;
        float cornerPx = 12f * density;

        final WeakReference<Activity> actRef = new WeakReference<>(activity);
        final WeakReference<FrameLayout> rootRef = new WeakReference<>(root);
        final WeakReference<Session> sessionRef = new WeakReference<>(session);

        PipCardLayout card = new PipCardLayout(activity, density);
        final WeakReference<PipCardLayout> cardRef = new WeakReference<>(card);
        card.setTag(TAG_FLOATING_CARD);
        card.setBackgroundColor(Color.BLACK);
        card.setClipToOutline(true);
        card.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), cornerPx);
            }
        });
        if (Build.VERSION.SDK_INT >= 21) {
            card.setElevation(10f * density);
        }
        GradientDrawable border = new GradientDrawable();
        border.setColor(Color.TRANSPARENT);
        border.setCornerRadius(cornerPx);
        border.setStroke(Math.max(1, Math.round(1f * density)), 0x44FFFFFF);
        card.setForeground(border);
        session.cardBorderRef = new WeakReference<>(border);

        TextureView tex = new TextureView(activity);
        final WeakReference<TextureView> texRef = new WeakReference<>(tex);
        tex.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
                Session s = sessionRef.get();
                if (s == null) return;
                Object exoHelper = s.exoHelperRef.get();
                Object player = VideoPip.readExoPlayer(exoHelper);
                if (player != null) {
                    attachPlayerToMiniTexture(s, player, s.headerExoViewRef.get());
                }
            }

            @Override
            public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) {
            }

            @Override
            public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
                Session s = sessionRef.get();
                TextureView tv = texRef.get();
                if (s == null || tv == null) return true;
                Object exoHelper = s.exoHelperRef.get();
                Object player = VideoPip.readExoPlayer(exoHelper);
                if (player != null) {
                    clearPlayerTextureView(player, tv);
                }
                return true;
            }

            @Override
            public void onSurfaceTextureUpdated(SurfaceTexture surface) {
            }
        });
        card.addView(tex, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Subtle visual corner resize grip on the free inner corner (sits below interactive controls)
        CornerGripView grip = new CornerGripView(activity, density);
        grip.setClickable(false);
        grip.setFocusable(false);
        int gripSize = Math.round(24f * density);
        card.addView(grip, new FrameLayout.LayoutParams(gripSize, gripSize, Gravity.BOTTOM | Gravity.START));
        session.cornerGripRef = new WeakReference<>(grip);

        // Interactive overlay (hidden initially, toggled by single tap)
        FrameLayout overlay = new FrameLayout(activity);
        overlay.setBackgroundColor(0x66000000);
        overlay.setVisibility(View.GONE);

        int btnSize = Math.round(32f * density);
        int pad = Math.round(7f * density);
        int edgeMargin = Math.round(6f * density);

        // Top-left Expand / return to post
        ImageView expandBtn = makeOverlayButton(activity, new ExpandIconDrawable(), "Back to post", pad);
        expandBtn.setOnClickListener(v -> {
            Activity act = actRef.get();
            Session s = sessionRef.get();
            if (act == null || s == null) return;
            View rv = s.rvRef.get();
            View hv = s.headerExoViewRef.get();
            boolean attached = hv != null && hv.isAttachedToWindow();
            if (rv != null) {
                try {
                    if (attached) {
                        rv.getClass().getMethod("smoothScrollToPosition", int.class).invoke(rv, 0);
                    } else {
                        rv.getClass().getMethod("scrollToPosition", int.class).invoke(rv, 0);
                        rv.post(() -> {
                            Activity a = actRef.get();
                            Session ss = sessionRef.get();
                            if (a != null && ss != null) dockBackToHeader(a, ss);
                        });
                        return;
                    }
                } catch (Throwable ignored) {
                }
            }
            dockBackToHeader(act, s);
        });
        FrameLayout.LayoutParams expandLp = new FrameLayout.LayoutParams(btnSize, btnSize, Gravity.TOP | Gravity.START);
        expandLp.setMargins(edgeMargin, edgeMargin, 0, 0);
        overlay.addView(expandBtn, expandLp);

        // Top-right Close
        ImageView closeBtn = makeOverlayButton(activity, new CloseIconDrawable(), "Close mini-player", pad);
        closeBtn.setOnClickListener(v -> {
            Activity act = actRef.get();
            Session s = sessionRef.get();
            if (act == null || s == null) return;
            s.dismissedForHolder = true;
            dismissFloating(act, s, true);
        });
        FrameLayout.LayoutParams closeLp = new FrameLayout.LayoutParams(btnSize, btnSize, Gravity.TOP | Gravity.END);
        closeLp.setMargins(0, edgeMargin, edgeMargin, 0);
        overlay.addView(closeBtn, closeLp);

        // Bottom center Play/Pause & Mute/Unmute
        LinearLayout bottomRow = new LinearLayout(activity);
        bottomRow.setOrientation(LinearLayout.HORIZONTAL);
        bottomRow.setGravity(Gravity.CENTER);

        ImageView playBtn = makeOverlayButton(activity, null, "Play or pause", Math.round(5f * density));
        playBtn.setOnClickListener(v -> {
            Session s = sessionRef.get();
            if (s == null) return;
            Object player = VideoPip.readExoPlayer(s.exoHelperRef.get());
            if (player == null) return;
            boolean next = !s.isPlaying;
            VideoPip.setPlayerPlayWhenReady(player, next);
            s.isPlaying = next;
            updateControlIcons(s);
            scheduleHideControls(s);
        });

        ImageView muteBtn = makeOverlayButton(activity, null, "Mute or unmute", Math.round(5f * density));
        muteBtn.setOnClickListener(v -> {
            Session s = sessionRef.get();
            if (s == null) return;
            Object player = VideoPip.readExoPlayer(s.exoHelperRef.get());
            if (player == null) return;
            boolean nextMute = !s.muted;
            VideoPip.setPlayerVolume(player, nextMute ? 0f : 1f);
            s.muted = nextMute;
            updateControlIcons(s);
            scheduleHideControls(s);
        });

        LinearLayout.LayoutParams playLp = new LinearLayout.LayoutParams(btnSize, btnSize);
        playLp.rightMargin = Math.round(10f * density);
        bottomRow.addView(playBtn, playLp);
        bottomRow.addView(muteBtn, new LinearLayout.LayoutParams(btnSize, btnSize));

        FrameLayout.LayoutParams bottomLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        bottomLp.bottomMargin = edgeMargin;
        overlay.addView(bottomRow, bottomLp);

        card.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Edge stash / tuck pull handle shown on the exposed strip when tucked off-screen
        StashHandleView stashHandle = new StashHandleView(activity, density);
        stashHandle.setClickable(false);
        stashHandle.setFocusable(false);
        stashHandle.setVisibility(View.GONE);
        int handleW = Math.round(STASH_PEEK_DP * density);
        card.addView(stashHandle, new FrameLayout.LayoutParams(
                handleW, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END));
        session.stashHandleRef = new WeakReference<>(stashHandle);

        // Unified touch handler: fling physics, edge snap, fling-to-dismiss, edge stash/tuck,
        // corner-drag resize, 2-finger pinch resize, tap toggle controls / unstash.
        final ViewConfiguration vc = ViewConfiguration.get(activity);
        final int touchSlop = vc.getScaledTouchSlop();
        final int maxFlingVelocity = vc.getScaledMaximumFlingVelocity();
        final float cornerHitPx = 28f * density;
        final int minResizeW = Math.round(116f * density);
        final int minResizeH = Math.round(76f * density);
        final int borderIdleStroke = Math.max(1, Math.round(1f * density));
        final int borderActiveStroke = Math.max(2, Math.round(1.5f * density));

        final boolean[] gesturePinching = new boolean[1];
        final boolean[] gestureResized = new boolean[1];
        final float[] pinchStartRect = new float[4]; // x, y, w, h
        final float[] pinchTotalScale = new float[]{1f};

        final ScaleGestureDetector scaleDetector = new ScaleGestureDetector(activity,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override
                    public boolean onScaleBegin(ScaleGestureDetector detector) {
                        PipCardLayout c = cardRef.get();
                        Session s = sessionRef.get();
                        if (c == null || s == null || s.stashedSide != STASH_NONE) return false;
                        s.cancelPhysics();
                        gesturePinching[0] = true;
                        gestureResized[0] = true;
                        pinchStartRect[0] = c.getX();
                        pinchStartRect[1] = c.getY();
                        pinchStartRect[2] = c.getWidth();
                        pinchStartRect[3] = c.getHeight();
                        pinchTotalScale[0] = 1f;
                        if (s.controlsVisible) setControlsVisible(s, false);
                        GradientDrawable cb = s.cardBorder();
                        if (cb != null) {
                            cb.setStroke(borderActiveStroke, 0xAAFFFFFF);
                        }
                        c.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                        return true;
                    }

                    @Override
                    public boolean onScale(ScaleGestureDetector detector) {
                        Activity act = actRef.get();
                        FrameLayout r = rootRef.get();
                        PipCardLayout c = cardRef.get();
                        Session s = sessionRef.get();
                        if (act == null || r == null || c == null || s == null) return false;
                        pinchTotalScale[0] *= detector.getScaleFactor();
                        int[] bounds = safeBounds(act, r);
                        int availW = Math.max(1, bounds[2] - bounds[0]);
                        int availH = Math.max(1, bounds[3] - bounds[1]);
                        int maxW = Math.round(availW * 0.94f);
                        int maxH = Math.round(availH * 0.62f);
                        float ar = clampedMiniAspectRatio(s.videoWidth, s.videoHeight);
                        int[] res = computePinchResize(
                                pinchStartRect[0], pinchStartRect[1],
                                Math.round(pinchStartRect[2]), Math.round(pinchStartRect[3]),
                                pinchTotalScale[0], ar, minResizeW, minResizeH, maxW, maxH,
                                bounds[0], bounds[1], bounds[2], bounds[3]);
                        applyCardGeometry(c, res[0], res[1], res[2], res[3]);
                        return true;
                    }

                    @Override
                    public void onScaleEnd(ScaleGestureDetector detector) {
                        Activity act = actRef.get();
                        FrameLayout r = rootRef.get();
                        PipCardLayout c = cardRef.get();
                        Session s = sessionRef.get();
                        if (s != null) {
                            GradientDrawable cb = s.cardBorder();
                            if (cb != null) {
                                cb.setStroke(borderIdleStroke, 0x44FFFFFF);
                            }
                        }
                        if (act != null && r != null && c != null && s != null) {
                            saveCardScale(act, s, c.getWidth());
                            saveCardPosition(act, r, c);
                            updateCornerGrip(act, r, s);
                            c.updateSystemGestureExclusion();
                        }
                    }
                });

        card.setOnTouchListener(new View.OnTouchListener() {
            float downRawX, downRawY;
            float startX, startY;
            int startW, startH;
            int activeCorner;
            int wasStashed;
            boolean dragging;
            boolean resizing;
            VelocityTracker velocityTracker;

            private void addRawVelocity(MotionEvent ev) {
                if (velocityTracker == null) velocityTracker = VelocityTracker.obtain();
                MotionEvent copy = MotionEvent.obtain(ev);
                copy.setLocation(ev.getRawX(), ev.getRawY());
                velocityTracker.addMovement(copy);
                copy.recycle();
            }

            private void recycleVelocity() {
                if (velocityTracker != null) {
                    velocityTracker.recycle();
                    velocityTracker = null;
                }
            }

            @Override
            public boolean onTouch(View v, MotionEvent ev) {
                Activity act = actRef.get();
                FrameLayout r = rootRef.get();
                PipCardLayout c = cardRef.get();
                Session s = sessionRef.get();
                if (act == null || r == null || c == null || s == null) {
                    recycleVelocity();
                    return false;
                }
                scaleDetector.onTouchEvent(ev);
                int action = ev.getActionMasked();
                if (action == MotionEvent.ACTION_POINTER_DOWN) {
                    recycleVelocity();
                    dragging = false;
                    resizing = false;
                    activeCorner = CORNER_NONE;
                    return true;
                }
                if (gesturePinching[0]) {
                    if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                        recycleVelocity();
                        gesturePinching[0] = false;
                        gestureResized[0] = false;
                        GradientDrawable cb = s.cardBorder();
                        if (cb != null) {
                            cb.setStroke(borderIdleStroke, 0x44FFFFFF);
                        }
                        saveCardScale(act, s, v.getWidth());
                        saveCardPosition(act, r, v);
                        updateCornerGrip(act, r, s);
                    }
                    return true;
                }
                switch (action) {
                    case MotionEvent.ACTION_DOWN:
                        s.cancelPhysics();
                        recycleVelocity();
                        addRawVelocity(ev);
                        downRawX = ev.getRawX();
                        downRawY = ev.getRawY();
                        startX = v.getX();
                        startY = v.getY();
                        startW = v.getWidth();
                        startH = v.getHeight();
                        wasStashed = s.stashedSide;
                        activeCorner = wasStashed != STASH_NONE
                                ? CORNER_NONE
                                : detectResizeCorner(ev.getX(), ev.getY(), startW, startH, cornerHitPx);
                        dragging = false;
                        resizing = false;
                        gestureResized[0] = false;
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        addRawVelocity(ev);
                        float dx = ev.getRawX() - downRawX;
                        float dy = ev.getRawY() - downRawY;
                        boolean pastSlop = (dx * dx + dy * dy) > touchSlop * touchSlop;
                        if (!dragging && !resizing && pastSlop) {
                            if (activeCorner != CORNER_NONE) {
                                resizing = true;
                                gestureResized[0] = true;
                                if (s.controlsVisible) setControlsVisible(s, false);
                                GradientDrawable cb = s.cardBorder();
                                if (cb != null) {
                                    cb.setStroke(borderActiveStroke, 0xAAFFFFFF);
                                }
                                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                            } else {
                                dragging = true;
                                if (s.controlsVisible) setControlsVisible(s, false);
                            }
                        }
                        if (resizing) {
                            int[] bounds = safeBounds(act, r);
                            int availW = Math.max(1, bounds[2] - bounds[0]);
                            int availH = Math.max(1, bounds[3] - bounds[1]);
                            int maxW = Math.round(availW * 0.94f);
                            int maxH = Math.round(availH * 0.62f);
                            float ar = clampedMiniAspectRatio(s.videoWidth, s.videoHeight);
                            int[] res = computeCornerResize(
                                    activeCorner, startX, startY, startW, startH, dx, dy, ar,
                                    minResizeW, minResizeH, maxW, maxH,
                                    bounds[0], bounds[1], bounds[2], bounds[3]);
                            applyCardGeometry(v, res[0], res[1], res[2], res[3]);
                        } else if (dragging) {
                            int[] bounds = safeBounds(act, r);
                            int rootW = r.getWidth() > 0 ? r.getWidth() : act.getResources().getDisplayMetrics().widthPixels;
                            int w = v.getWidth();
                            int h = v.getHeight();
                            float peekPx = Math.min(w * 0.45f, STASH_PEEK_DP * density);
                            float stashLeftX = -w + peekPx;
                            float stashRightX = rootW - peekPx;
                            float maxY = Math.max(bounds[1], bounds[3] - h);
                            float nx = clamp(startX + dx, stashLeftX, stashRightX);
                            float ny = clamp(startY + dy, bounds[1], maxY + h * 0.55f);
                            v.setX(nx);
                            v.setY(ny);
                            v.setAlpha(computeDragAlpha(ny, h, bounds[3]));
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (resizing) {
                            recycleVelocity();
                            GradientDrawable cb = s.cardBorder();
                            if (cb != null) {
                                cb.setStroke(borderIdleStroke, 0x44FFFFFF);
                            }
                            saveCardScale(act, s, v.getWidth());
                            saveCardPosition(act, r, v);
                            updateCornerGrip(act, r, s);
                            c.updateSystemGestureExclusion();
                        } else if (dragging) {
                            float vx = 0f;
                            float vy = 0f;
                            if (action == MotionEvent.ACTION_UP && velocityTracker != null) {
                                addRawVelocity(ev);
                                velocityTracker.computeCurrentVelocity(1000, maxFlingVelocity);
                                vx = velocityTracker.getXVelocity();
                                vy = velocityTracker.getYVelocity();
                            }
                            recycleVelocity();
                            int[] bounds = safeBounds(act, r);
                            int rootW = r.getWidth() > 0 ? r.getWidth() : act.getResources().getDisplayMetrics().widthPixels;
                            int rootH = r.getHeight() > 0 ? r.getHeight() : act.getResources().getDisplayMetrics().heightPixels;
                            FlingOutcome out = resolveFlingOutcome(
                                    v.getX(), v.getY(), v.getWidth(), v.getHeight(),
                                    vx, vy, bounds[0], bounds[1], bounds[2], bounds[3],
                                    rootW, rootH, density, wasStashed);
                            if (out.action == FLING_ACTION_DISMISS
                                    || out.action == FLING_ACTION_STASH_LEFT
                                    || out.action == FLING_ACTION_STASH_RIGHT) {
                                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                            }
                            startPhysics(act, r, c, s, out, vx, vy);
                        } else {
                            recycleVelocity();
                            if (action == MotionEvent.ACTION_UP && !gestureResized[0]) {
                                if (s.stashedSide != STASH_NONE) {
                                    unstashCard(act, r, s);
                                } else {
                                    setControlsVisible(s, !s.controlsVisible);
                                }
                            }
                        }
                        resizing = false;
                        dragging = false;
                        activeCorner = CORNER_NONE;
                        wasStashed = STASH_NONE;
                        return true;
                    default:
                        return false;
                }
            }
        });

        session.cardRef = new WeakReference<>(card);
        session.miniTextureRef = new WeakReference<>(tex);
        session.controlsOverlayRef = new WeakReference<>(overlay);
        session.playBtnRef = new WeakReference<>(playBtn);
        session.muteBtnRef = new WeakReference<>(muteBtn);

        FrameLayout.LayoutParams initLp = new FrameLayout.LayoutParams(
                Math.round(160f * density), Math.round(90f * density), Gravity.TOP | Gravity.START);
        root.addView(card, initLp);
    }

    private static void applyCardGeometry(View card, int x, int y, int w, int h) {
        ViewGroup.LayoutParams lp = card.getLayoutParams();
        if (lp != null && (lp.width != w || lp.height != h)) {
            lp.width = w;
            lp.height = h;
            card.setLayoutParams(lp);
            if (Build.VERSION.SDK_INT >= 21) {
                card.invalidateOutline();
            }
        }
        card.setX(x);
        card.setY(y);
    }

    private static void resizeAndClampCard(Activity activity, Session session) {
        PipCardLayout card = session.card();
        if (card == null || !(card.getParent() instanceof FrameLayout)) return;
        FrameLayout root = (FrameLayout) card.getParent();
        float density = activity.getResources().getDisplayMetrics().density;
        int[] bounds = safeBounds(activity, root);
        int availW = Math.max(1, bounds[2] - bounds[0]);
        int availH = Math.max(1, bounds[3] - bounds[1]);
        SharedPreferences sp = prefs(activity);
        float userScale = sp.getFloat(KEY_SCALE, 1.0f);
        int[] size = computeMiniWindowSize(
                session.videoWidth, session.videoHeight, density,
                Math.round(availW * 0.94f), Math.round(availH * 0.62f), userScale);

        ViewGroup.LayoutParams lp = card.getLayoutParams();
        if (lp.width != size[0] || lp.height != size[1]) {
            lp.width = size[0];
            lp.height = size[1];
            card.setLayoutParams(lp);
            if (Build.VERSION.SDK_INT >= 21) {
                card.invalidateOutline();
            }
        }

        float maxX = Math.max(bounds[0], bounds[2] - size[0]);
        float maxY = Math.max(bounds[1], bounds[3] - size[1]);
        float xFrac = sp.getFloat(KEY_X_FRAC, 1f);
        float yFrac = sp.getFloat(KEY_Y_FRAC, 0f);
        card.setX(clamp(bounds[0] + xFrac * (maxX - bounds[0]), bounds[0], maxX));
        card.setY(clamp(bounds[1] + yFrac * (maxY - bounds[1]), bounds[1], maxY));
        updateCornerGrip(activity, root, session);
        card.updateSystemGestureExclusion();
    }

    private static void updateCornerGrip(Activity activity, FrameLayout root, Session session) {
        CornerGripView cornerGrip = session.cornerGrip();
        PipCardLayout card = session.card();
        if (cornerGrip == null || card == null) return;
        int[] bounds = safeBounds(activity, root);
        ViewGroup.LayoutParams rawLp = card.getLayoutParams();
        int cardW = card.getWidth() > 0 ? card.getWidth() : (rawLp != null ? rawLp.width : 0);
        int cardH = card.getHeight() > 0 ? card.getHeight() : (rawLp != null ? rawLp.height : 0);
        int corner = computeInnerCorner(
                card.getX(), card.getY(), cardW, cardH,
                bounds[0], bounds[1], bounds[2], bounds[3]);
        int gravity;
        switch (corner) {
            case CORNER_TOP_LEFT:
                gravity = Gravity.TOP | Gravity.START;
                break;
            case CORNER_TOP_RIGHT:
                gravity = Gravity.TOP | Gravity.END;
                break;
            case CORNER_BOTTOM_RIGHT:
                gravity = Gravity.BOTTOM | Gravity.END;
                break;
            case CORNER_BOTTOM_LEFT:
            default:
                gravity = Gravity.BOTTOM | Gravity.START;
                break;
        }
        if (cornerGrip.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams glp = (FrameLayout.LayoutParams) cornerGrip.getLayoutParams();
            if (glp.gravity != gravity) {
                glp.gravity = gravity;
                cornerGrip.setLayoutParams(glp);
            }
        }
        cornerGrip.setCorner(corner);
    }

    private static void saveCardScale(Activity activity, Session session, int widthPx) {
        if (widthPx <= 0) return;
        float density = activity.getResources().getDisplayMetrics().density;
        if (density <= 0f) density = 1f;
        float ratio = clampedMiniAspectRatio(session.videoWidth, session.videoHeight);
        float baseDp = ratio >= 1f ? 184f : 132f;
        float scale = clamp(widthPx / (baseDp * density), MIN_USER_SCALE, MAX_USER_SCALE);
        prefs(activity).edit().putFloat(KEY_SCALE, scale).apply();
    }

    private static void saveCardPosition(Activity activity, FrameLayout root, View card) {
        int[] bounds = safeBounds(activity, root);
        float spanX = Math.max(1f, (bounds[2] - card.getWidth()) - bounds[0]);
        float spanY = Math.max(1f, (bounds[3] - card.getHeight()) - bounds[1]);
        float xFrac = clamp((card.getX() - bounds[0]) / spanX, 0f, 1f);
        float yFrac = clamp((card.getY() - bounds[1]) / spanY, 0f, 1f);
        prefs(activity).edit()
                .putFloat(KEY_X_FRAC, xFrac)
                .putFloat(KEY_Y_FRAC, yFrac)
                .apply();
    }

    private static int[] safeBounds(Activity activity, FrameLayout root) {
        float density = activity.getResources().getDisplayMetrics().density;
        int margin = Math.round(12f * density);
        int statusH = 0;
        int navH = 0;
        try {
            int sId = activity.getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (sId > 0) statusH = activity.getResources().getDimensionPixelSize(sId);
            int nId = activity.getResources().getIdentifier("navigation_bar_height", "dimen", "android");
            if (nId > 0) navH = activity.getResources().getDimensionPixelSize(nId);
        } catch (Throwable ignored) {
        }
        int toolbarClear = Math.round(56f * density);
        int rw = root.getWidth() > 0 ? root.getWidth() : activity.getResources().getDisplayMetrics().widthPixels;
        int rh = root.getHeight() > 0 ? root.getHeight() : activity.getResources().getDisplayMetrics().heightPixels;
        int left = margin;
        int top = statusH + toolbarClear + margin;
        int right = Math.max(left + 100, rw - margin);
        int bottom = Math.max(top + 100, rh - navH - margin);
        return new int[]{left, top, right, bottom};
    }

    private static void setControlsVisible(Session session, boolean visible) {
        cancelHideControls(session);
        session.controlsVisible = visible;
        View overlay = session.controlsOverlay();
        if (overlay != null) {
            overlay.setVisibility(visible ? View.VISIBLE : View.GONE);
        }
        if (visible) {
            updateControlIcons(session);
            scheduleHideControls(session);
        }
    }

    private static void scheduleHideControls(Session session) {
        cancelHideControls(session);
        final WeakReference<Session> sessionRef = new WeakReference<>(session);
        Runnable r = () -> {
            Session s = sessionRef.get();
            if (s == null) return;
            s.controlsVisible = false;
            View overlay = s.controlsOverlay();
            if (overlay != null) {
                overlay.setVisibility(View.GONE);
            }
        };
        session.hideControlsRunnable = r;
        mainHandler().postDelayed(r, CONTROLS_HIDE_DELAY_MS);
    }

    private static void cancelHideControls(Session session) {
        if (session.hideControlsRunnable != null) {
            mainHandler().removeCallbacks(session.hideControlsRunnable);
            session.hideControlsRunnable = null;
        }
    }

    private static void updateControlIcons(Session session) {
        ImageView playBtn = session.playBtn();
        if (playBtn != null) {
            playBtn.setImageBitmap(session.isPlaying ? VideoPip.iconPause() : VideoPip.iconPlay());
        }
        ImageView muteBtn = session.muteBtn();
        if (muteBtn != null) {
            muteBtn.setImageBitmap(session.muted ? VideoPip.iconMuted() : VideoPip.iconUnmuted());
        }
    }

    private static ImageView makeOverlayButton(Activity activity, Drawable icon, String desc, int pad) {
        ImageView btn = new ImageView(activity);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0x77000000);
        btn.setBackground(bg);
        if (icon != null) btn.setImageDrawable(icon);
        btn.setPadding(pad, pad, pad, pad);
        btn.setContentDescription(desc);
        btn.setScaleType(ImageView.ScaleType.FIT_CENTER);
        return btn;
    }

    // ---- Reflection helpers ----

    private static Session getOrCreateSession(Activity activity) {
        synchronized (SESSIONS) {
            Session s = SESSIONS.get(activity);
            if (s != null) return s;
            s = new Session();
            SESSIONS.put(activity, s);
            return s;
        }
    }

    private static boolean isCommentActivity(Activity a) {
        return a != null && a.getClass().getName().endsWith(".CommentActivity");
    }

    private static Activity ownerCommentActivity(Object exoHelper) {
        try {
            ensureReflection();
            View v = readFieldView(sExoViewField, exoHelper);
            if (v == null) return null;
            Activity a = unwrapActivity(v.getContext());
            return isCommentActivity(a) ? a : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object findHeaderHolderForExo(View rv, Object exoHelper) {
        if (rv == null || exoHelper == null) return null;
        try {
            Object vh = rv.getClass().getMethod("findViewHolderForAdapterPosition", int.class).invoke(rv, 0);
            if (vh != null && vh.getClass().getName().equals("x8.f0")) {
                if (readFieldObj(sF0GField, vh) == exoHelper) return vh;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean findHeaderHolderForObj(View rv, Object targetHolder) {
        if (rv == null || targetHolder == null) return false;
        try {
            Object vh = rv.getClass().getMethod("findViewHolderForAdapterPosition", int.class).invoke(rv, 0);
            return vh == targetHolder;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static int readFirstVisiblePos(View rv) {
        try {
            Object lm = rv.getClass().getMethod("getLayoutManager").invoke(rv);
            if (lm == null) return 0;
            try {
                Object res = lm.getClass().getMethod("findFirstVisibleItemPosition").invoke(lm);
                if (res instanceof Integer) return (Integer) res;
            } catch (NoSuchMethodException ignored) {
                Object res = lm.getClass().getMethod("B", int[].class).invoke(lm, (Object) null);
                if (res instanceof int[]) {
                    int min = Integer.MAX_VALUE;
                    for (int p : (int[]) res) {
                        if (p >= 0 && p < min) min = p;
                    }
                    if (min != Integer.MAX_VALUE) return min;
                }
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    private static Activity getFragmentActivity(Object frag) {
        try {
            if (sFragGetActivity != null && sFragGetActivity.getDeclaringClass().isInstance(frag)) {
                Object a = sFragGetActivity.invoke(frag);
                return a instanceof Activity ? (Activity) a : null;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void setPlayerTextureView(Object player, TextureView tex) {
        if (player == null || tex == null) return;
        try {
            ensureReflection();
            if (sPlayerSetTexMethod != null && sPlayerSetTexMethod.getDeclaringClass().isInstance(player)) {
                sPlayerSetTexMethod.invoke(player, tex);
                return;
            }
            Method m = player.getClass().getMethod("C", TextureView.class);
            m.invoke(player, tex);
        } catch (Throwable ignored) {
        }
    }

    private static void clearPlayerTextureView(Object player, TextureView tex) {
        if (player == null || tex == null) return;
        try {
            ensureReflection();
            if (sPlayerClearTexMethod != null && sPlayerClearTexMethod.getDeclaringClass().isInstance(player)) {
                sPlayerClearTexMethod.invoke(player, tex);
                return;
            }
            Method m = player.getClass().getMethod("K", TextureView.class);
            m.invoke(player, tex);
        } catch (Throwable ignored) {
        }
    }

    private static void setViewPlayer(View playerView, Object player) {
        if (playerView == null) return;
        try {
            ensureReflection();
            if (sViewSetPlayerMethod != null && sViewSetPlayerMethod.getDeclaringClass().isInstance(playerView)) {
                sViewSetPlayerMethod.invoke(playerView, player);
                return;
            }
            Class<?> playerIface = Class.forName("com.google.android.exoplayer2.Player");
            Method m = playerView.getClass().getMethod("setPlayer", playerIface);
            m.invoke(playerView, player);
        } catch (Throwable ignored) {
        }
    }

    private static View getVideoSurfaceView(View playerView) {
        if (playerView == null) return null;
        try {
            ensureReflection();
            if (sViewGetSurfaceMethod != null && sViewGetSurfaceMethod.getDeclaringClass().isInstance(playerView)) {
                Object r = sViewGetSurfaceMethod.invoke(playerView);
                return r instanceof View ? (View) r : null;
            }
            Object r = playerView.getClass().getMethod("getVideoSurfaceView").invoke(playerView);
            return r instanceof View ? (View) r : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object readFieldObj(Field f, Object target) {
        if (f == null || target == null || !f.getDeclaringClass().isInstance(target)) return null;
        try {
            return f.get(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static View readFieldView(Field f, Object target) {
        Object o = readFieldObj(f, target);
        return o instanceof View ? (View) o : null;
    }

    private static Activity unwrapActivity(Context ctx) {
        while (ctx instanceof ContextWrapper) {
            if (ctx instanceof Activity) return (Activity) ctx;
            ctx = ((ContextWrapper) ctx).getBaseContext();
        }
        return null;
    }

    private static float clamp(float val, float min, float max) {
        return Math.max(min, Math.min(max, val));
    }

    private static void ensureReflection() {
        if (sReflectDone) return;
        synchronized (CommentVideoPip.class) {
            if (sReflectDone) return;
            try {
                Class<?> jaH = Class.forName("ja.h");
                sJaHYField = declared(jaH, "y");
                sFragGetActivity = jaH.getMethod("getActivity");
            } catch (Throwable ignored) {
            }
            try {
                Class<?> f0 = Class.forName("x8.f0");
                sF0GField = declared(f0, "G");
                sF0VField = declared(f0, "v");
                sF0ItemViewField = f0.getField("itemView");
                sF0SetRecyclable = f0.getMethod("setIsRecyclable", boolean.class);
            } catch (Throwable ignored) {
            }
            try {
                Class<?> f0b = Class.forName("x8.f0$b");
                sF0BHolderField = declared(f0b, "b");
            } catch (Throwable ignored) {
            }
            try {
                Class<?> pageListener = Class.forName("o.o.joey.Activities.CommentActivity$a");
                sPageListenerActField = declared(pageListener, "e");
            } catch (Throwable ignored) {
            }
            try {
                Class<?> exo = Class.forName("ab.c");
                sExoViewField = declared(exo, "i");
            } catch (Throwable ignored) {
            }
            try {
                Class<?> playerIface = Class.forName("com.google.android.exoplayer2.Player");
                sPlayerSetTexMethod = playerIface.getMethod("C", TextureView.class);
                sPlayerClearTexMethod = playerIface.getMethod("K", TextureView.class);
                Class<?> zsev = Class.forName("o.o.joey.CustomViews.ZSimpleExoplayerView");
                sViewSetPlayerMethod = zsev.getMethod("setPlayer", playerIface);
                sViewGetSurfaceMethod = zsev.getMethod("getVideoSurfaceView");
            } catch (Throwable ignored) {
            }
            sReflectDone = true;
        }
    }

    private static Field declared(Class<?> cls, String name) throws NoSuchFieldException {
        Field f = cls.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    // ---- Vector icons ----

    private static final class CloseIconDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        CloseIconDrawable() {
            paint.setColor(Color.WHITE);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float w = b.width();
            float p = w * 0.22f;
            paint.setStrokeWidth(Math.max(2f, w * 0.12f));
            canvas.drawLine(b.left + p, b.top + p, b.right - p, b.bottom - p, paint);
            canvas.drawLine(b.right - p, b.top + p, b.left + p, b.bottom - p, paint);
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            paint.setColorFilter(colorFilter);
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    private static final class ExpandIconDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        ExpandIconDrawable() {
            paint.setColor(Color.WHITE);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float w = b.width();
            float p = w * 0.20f;
            float arm = w * 0.24f;
            paint.setStrokeWidth(Math.max(2f, w * 0.11f));
            // Diagonal arrow shaft
            canvas.drawLine(b.left + p, b.bottom - p, b.right - p, b.top + p, paint);
            // Top-right arrowhead
            canvas.drawLine(b.right - p - arm, b.top + p, b.right - p, b.top + p, paint);
            canvas.drawLine(b.right - p, b.top + p, b.right - p, b.top + p + arm, paint);
            // Bottom-left arrowhead
            canvas.drawLine(b.left + p + arm, b.bottom - p, b.left + p, b.bottom - p, paint);
            canvas.drawLine(b.left + p, b.bottom - p, b.left + p, b.bottom - p - arm, paint);
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            paint.setColorFilter(colorFilter);
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /**
     * Floating mini-player container that prevents Joey's full-screen {@code SlidingSwipeBack}
     * and Android 10+ edge-back gestures from intercepting drags or corner resizes.
     */
    private static final class PipCardLayout extends FrameLayout {
        private final float density;

        PipCardLayout(Context context, float density) {
            super(context);
            this.density = density > 0f ? density : 1f;
        }

        @Override
        public boolean dispatchTouchEvent(MotionEvent ev) {
            int action = ev.getActionMasked();
            ViewParent p = getParent();
            if (p != null && (action == MotionEvent.ACTION_DOWN
                    || action == MotionEvent.ACTION_POINTER_DOWN
                    || action == MotionEvent.ACTION_MOVE)) {
                p.requestDisallowInterceptTouchEvent(true);
            }
            boolean handled = super.dispatchTouchEvent(ev);
            if (p != null && (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)) {
                p.requestDisallowInterceptTouchEvent(false);
            }
            return handled;
        }

        @Override
        public boolean canScrollHorizontally(int direction) {
            return true;
        }

        @Override
        public boolean canScrollVertically(int direction) {
            return true;
        }

        @Override
        public void setVisibility(int visibility) {
            super.setVisibility(visibility);
            updateSystemGestureExclusion();
        }

        @Override
        protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            super.onLayout(changed, left, top, right, bottom);
            updateSystemGestureExclusion();
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            updateSystemGestureExclusion();
        }

        void updateSystemGestureExclusion() {
            if (Build.VERSION.SDK_INT < 29) return;
            try {
                if (getVisibility() != View.VISIBLE || getWidth() <= 0 || getHeight() <= 0) {
                    setSystemGestureExclusionRects(java.util.Collections.emptyList());
                    return;
                }
                int maxEdgePx = Math.round(200f * density);
                int[][] raw = computeGestureExclusionBounds(getWidth(), getHeight(), maxEdgePx);
                java.util.ArrayList<Rect> rects = new java.util.ArrayList<>(raw.length);
                for (int i = 0; i < raw.length; i++) {
                    rects.add(new Rect(raw[i][0], raw[i][1], raw[i][2], raw[i][3]));
                }
                setSystemGestureExclusionRects(rects);
            } catch (Throwable ignored) {
            }
        }
    }

    /** Subtle L-shaped corner resize grip drawn on the mini-player's free inner corner. */
    private static final class CornerGripView extends View {
        private final Paint halo = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final float inset;
        private final float arm;
        private int corner = CORNER_BOTTOM_LEFT;

        CornerGripView(Context context, float density) {
            super(context);
            inset = 5f * density;
            arm = 9f * density;
            halo.setColor(0x88000000);
            halo.setStyle(Paint.Style.STROKE);
            halo.setStrokeCap(Paint.Cap.ROUND);
            halo.setStrokeJoin(Paint.Join.ROUND);
            halo.setStrokeWidth(4.0f * density);

            stroke.setColor(0xDDFFFFFF);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setStrokeJoin(Paint.Join.ROUND);
            stroke.setStrokeWidth(2.2f * density);
        }

        void setCorner(int corner) {
            if (this.corner != corner) {
                this.corner = corner;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;
            path.reset();
            switch (corner) {
                case CORNER_TOP_LEFT:
                    path.moveTo(inset, inset + arm);
                    path.lineTo(inset, inset);
                    path.lineTo(inset + arm, inset);
                    break;
                case CORNER_TOP_RIGHT:
                    path.moveTo(w - inset - arm, inset);
                    path.lineTo(w - inset, inset);
                    path.lineTo(w - inset, inset + arm);
                    break;
                case CORNER_BOTTOM_RIGHT:
                    path.moveTo(w - inset - arm, h - inset);
                    path.lineTo(w - inset, h - inset);
                    path.lineTo(w - inset, h - inset - arm);
                    break;
                case CORNER_BOTTOM_LEFT:
                default:
                    path.moveTo(inset, h - inset - arm);
                    path.lineTo(inset, h - inset);
                    path.lineTo(inset + arm, h - inset);
                    break;
            }
            canvas.drawPath(path, halo);
            canvas.drawPath(path, stroke);
        }
    }

    // ---- 120 Hz spring physics & edge stash/tuck UI ----

    private static void startPhysics(Activity activity, FrameLayout root, PipCardLayout card,
                                     Session session, FlingOutcome out, float vx, float vy) {
        session.cancelPhysics();
        boolean snap = out.action == FLING_ACTION_SNAP;
        float stiffness = snap ? SPRING_SNAP_STIFFNESS : SPRING_GLIDE_STIFFNESS;
        float damping = snap ? SPRING_SNAP_DAMPING : SPRING_GLIDE_DAMPING;
        SpringAxis xAxis = new SpringAxis(card.getX(), out.targetX, vx, stiffness, damping);
        SpringAxis yAxis = new SpringAxis(card.getY(), out.targetY, vy, stiffness, damping);
        PipPhysicsAnimator anim = new PipPhysicsAnimator(
                activity, root, card, session, xAxis, yAxis, out.action, card.getAlpha());
        session.physicsAnimator = anim;
        anim.start();
    }

    private static void unstashCard(Activity activity, FrameLayout root, Session session) {
        PipCardLayout card = session.card();
        if (card == null) return;
        int[] bounds = safeBounds(activity, root);
        int w = card.getWidth();
        int h = card.getHeight();
        float maxX = Math.max(bounds[0], bounds[2] - w);
        float maxY = Math.max(bounds[1], bounds[3] - h);
        float targetX = session.stashedSide == STASH_RIGHT ? maxX : bounds[0];
        float targetY = clamp(card.getY(), bounds[1], maxY);
        card.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        startPhysics(activity, root, card, session,
                new FlingOutcome(FLING_ACTION_SNAP, targetX, targetY), 0f, 0f);
    }

    private static void updateStashUi(Session session) {
        StashHandleView handle = session.stashHandle();
        CornerGripView grip = session.cornerGrip();
        int side = session.stashedSide;
        if (side == STASH_NONE) {
            if (handle != null) handle.setVisibility(View.GONE);
            if (grip != null) grip.setVisibility(View.VISIBLE);
            return;
        }
        if (grip != null) grip.setVisibility(View.GONE);
        if (session.controlsVisible) setControlsVisible(session, false);
        if (handle != null) {
            if (handle.getLayoutParams() instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) handle.getLayoutParams();
                int gravity = side == STASH_LEFT ? Gravity.END : Gravity.START;
                if (lp.gravity != gravity) {
                    lp.gravity = gravity;
                    handle.setLayoutParams(lp);
                }
            }
            handle.setSide(side);
            handle.setVisibility(View.VISIBLE);
        }
    }

    private static final class PipPhysicsAnimator implements Choreographer.FrameCallback {
        private final WeakReference<Activity> actRef;
        private final WeakReference<FrameLayout> rootRef;
        private final WeakReference<PipCardLayout> cardRef;
        private final WeakReference<Session> sessionRef;
        private final SpringAxis xAxis;
        private final SpringAxis yAxis;
        private final int outcomeAction;
        private final float startAlpha;
        private long startNanos;
        private boolean running;
        private boolean cancelled;

        PipPhysicsAnimator(Activity activity, FrameLayout root, PipCardLayout card, Session session,
                           SpringAxis xAxis, SpringAxis yAxis, int outcomeAction, float startAlpha) {
            this.actRef = new WeakReference<>(activity);
            this.rootRef = new WeakReference<>(root);
            this.cardRef = new WeakReference<>(card);
            this.sessionRef = new WeakReference<>(session);
            this.xAxis = xAxis;
            this.yAxis = yAxis;
            this.outcomeAction = outcomeAction;
            this.startAlpha = startAlpha;
        }

        void start() {
            if (running || cancelled) return;
            running = true;
            startNanos = System.nanoTime();
            Choreographer.getInstance().postFrameCallback(this);
        }

        void cancel() {
            cancelled = true;
            if (running) {
                running = false;
                try {
                    Choreographer.getInstance().removeFrameCallback(this);
                } catch (Throwable ignored) {
                }
            }
        }

        @Override
        public void doFrame(long frameTimeNanos) {
            if (cancelled || !running) return;
            Activity act = actRef.get();
            FrameLayout root = rootRef.get();
            PipCardLayout card = cardRef.get();
            Session s = sessionRef.get();
            if (act == null || root == null || card == null || s == null || !s.floating || act.isFinishing()) {
                running = false;
                if (s != null && s.physicsAnimator == this) s.physicsAnimator = null;
                return;
            }
            float dtSec = Math.max(0f, (frameTimeNanos - startNanos) / 1_000_000_000f);
            float nx = xAxis.positionAt(dtSec);
            float ny = yAxis.positionAt(dtSec);
            card.setX(nx);
            card.setY(ny);

            boolean done;
            if (outcomeAction == FLING_ACTION_DISMISS) {
                float fade = clamp(startAlpha * (1f - Math.min(1f, dtSec / 0.22f)), 0f, 1f);
                card.setAlpha(fade);
                int rootH = root.getHeight() > 0 ? root.getHeight() : act.getResources().getDisplayMetrics().heightPixels;
                done = ny >= rootH || dtSec >= 0.26f || (xAxis.isSettledAt(dtSec) && yAxis.isSettledAt(dtSec));
            } else {
                if (card.getAlpha() < 1f) {
                    card.setAlpha(Math.min(1f, startAlpha + (1f - startAlpha) * Math.min(1f, dtSec / 0.14f)));
                }
                done = xAxis.isSettledAt(dtSec) && yAxis.isSettledAt(dtSec);
            }

            if (!done) {
                Choreographer.getInstance().postFrameCallback(this);
                return;
            }

            running = false;
            if (s.physicsAnimator == this) s.physicsAnimator = null;
            card.setX(xAxis.target);
            card.setY(yAxis.target);
            card.setAlpha(1f);

            if (outcomeAction == FLING_ACTION_DISMISS) {
                s.dismissedForHolder = true;
                s.stashedSide = STASH_NONE;
                updateStashUi(s);
                dismissFloating(act, s, true);
            } else if (outcomeAction == FLING_ACTION_STASH_LEFT) {
                s.stashedSide = STASH_LEFT;
                updateStashUi(s);
                card.updateSystemGestureExclusion();
            } else if (outcomeAction == FLING_ACTION_STASH_RIGHT) {
                s.stashedSide = STASH_RIGHT;
                updateStashUi(s);
                card.updateSystemGestureExclusion();
            } else {
                s.stashedSide = STASH_NONE;
                updateStashUi(s);
                saveCardPosition(act, root, card);
                updateCornerGrip(act, root, s);
                card.updateSystemGestureExclusion();
            }
        }
    }

    /** Translucent edge pill + inward chevron shown on the exposed strip of a stashed PiP card. */
    private static final class StashHandleView extends View {
        private final Paint pillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint haloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint chevronPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path chevron = new Path();
        private final float density;
        private int side = STASH_LEFT;

        StashHandleView(Context context, float density) {
            super(context);
            this.density = density > 0f ? density : 1f;
            pillPaint.setColor(0x99000000);
            pillPaint.setStyle(Paint.Style.FILL);

            haloPaint.setColor(0x66000000);
            haloPaint.setStyle(Paint.Style.STROKE);
            haloPaint.setStrokeCap(Paint.Cap.ROUND);
            haloPaint.setStrokeJoin(Paint.Join.ROUND);
            haloPaint.setStrokeWidth(4.0f * this.density);

            chevronPaint.setColor(0xEEFFFFFF);
            chevronPaint.setStyle(Paint.Style.STROKE);
            chevronPaint.setStrokeCap(Paint.Cap.ROUND);
            chevronPaint.setStrokeJoin(Paint.Join.ROUND);
            chevronPaint.setStrokeWidth(2.4f * this.density);
        }

        void setSide(int side) {
            if (this.side != side) {
                this.side = side;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;
            canvas.drawRect(0, 0, w, h, pillPaint);
            float cx = w * 0.5f;
            float cy = h * 0.5f;
            float dx = 4.5f * density;
            float dy = 8.0f * density;
            chevron.reset();
            if (side == STASH_LEFT) {
                // Point right ('>') to pull back onto screen
                chevron.moveTo(cx - dx, cy - dy);
                chevron.lineTo(cx + dx, cy);
                chevron.lineTo(cx - dx, cy + dy);
            } else {
                // Point left ('<') to pull back onto screen
                chevron.moveTo(cx + dx, cy - dy);
                chevron.lineTo(cx - dx, cy);
                chevron.lineTo(cx + dx, cy + dy);
            }
            canvas.drawPath(chevron, haloPaint);
            canvas.drawPath(chevron, chevronPaint);
        }
    }
}
