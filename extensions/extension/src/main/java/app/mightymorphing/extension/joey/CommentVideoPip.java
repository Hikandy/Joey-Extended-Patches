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
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.TextureView;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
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

    private static final int TAG_RV_WATCHER = 0x4d4f0110;
    private static final int TAG_FLOATING_CARD = 0x4d4f0111;
    private static final long CONTROLS_HIDE_DELAY_MS = 2500L;

    static final float MIN_MINI_ASPECT = 0.55f;
    static final float MAX_MINI_ASPECT = 2.0f;
    static final float AUTO_MINIMIZE_RATIO = 0.35f;
    static final float DOCK_BACK_RATIO = 0.60f;

    private static volatile Boolean sEnabled;
    private static volatile Handler sMain;
    private static final WeakHashMap<Activity, Session> SESSIONS = new WeakHashMap<>();

    // Cached reflection handles
    private static volatile boolean sReflectDone;
    private static volatile Field sJaHYField;
    private static volatile Method sFragGetActivity;
    private static volatile Field sF0GField;
    private static volatile Field sF0VField;
    private static volatile Field sF0ItemViewField;
    private static volatile Method sF0SetRecyclable;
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

        FrameLayout card;
        TextureView miniTexture;
        View controlsOverlay;
        ImageView playBtn;
        ImageView muteBtn;
        Runnable hideControlsRunnable;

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
        if (density <= 0f) density = 1f;
        float ratio = (videoW > 0 && videoH > 0) ? ((float) videoW / (float) videoH) : (16f / 9f);
        if (!Float.isFinite(ratio) || ratio <= 0f) ratio = 16f / 9f;
        if (ratio < MIN_MINI_ASPECT) ratio = MIN_MINI_ASPECT;
        if (ratio > MAX_MINI_ASPECT) ratio = MAX_MINI_ASPECT;

        float baseDp = ratio >= 1f ? 184f : 132f;
        int w = Math.round(baseDp * density);
        int h = Math.round(w / ratio);

        if (maxWidthPx > 0 && w > maxWidthPx) {
            w = maxWidthPx;
            h = Math.round(w / ratio);
        }
        if (maxHeightPx > 0 && h > maxHeightPx) {
            h = maxHeightPx;
            w = Math.round(h * ratio);
        }
        int minPx = Math.max(1, Math.round(84f * density));
        if (w < minPx && maxWidthPx >= minPx) w = minPx;
        if (h < minPx && maxHeightPx >= minPx) h = minPx;
        return new int[]{Math.max(1, w), Math.max(1, h)};
    }

    static boolean shouldAutoMinimize(boolean enabled, boolean isPlaying, boolean alreadyFloating,
                                      boolean dismissedForPost, float visibleRatio) {
        return enabled && isPlaying && !alreadyFloating && !dismissedForPost && visibleRatio < AUTO_MINIMIZE_RATIO;
    }

    static boolean shouldDockBack(boolean floating, boolean headerAttached, int firstVisiblePos, float visibleRatio) {
        return floating && headerAttached && firstVisiblePos == 0 && visibleRatio >= DOCK_BACK_RATIO;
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

    // ---- Protection check used by VideoPip.releaseOtherPlayers / Lab/c;.onEvent ----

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

    // ---- Bytecode hooks ----

    public static void attachCommentFragment(Object jaHFragment) {
        if (jaHFragment == null) return;
        try {
            ensureReflection();
            Activity activity = getFragmentActivity(jaHFragment);
            if (!isCommentActivity(activity) || activity.isFinishing()) return;
            View rv = readFieldView(sJaHYField, jaHFragment);
            if (rv == null) return;

            Session session = getOrCreateSession(activity);
            session.fragmentRef = new WeakReference<>(jaHFragment);
            session.rvRef = new WeakReference<>(rv);
            session.activityPaused = false;

            if (Boolean.TRUE.equals(rv.getTag(TAG_RV_WATCHER))) return;
            rv.setTag(TAG_RV_WATCHER, Boolean.TRUE);
            rv.getViewTreeObserver().addOnScrollChangedListener(() -> {
                if (activity.isFinishing() || session.activityPaused) return;
                onScrollTick(activity, session, rv);
            });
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
            Object holder = findHeaderHolderForExo(session, exoHelper);
            if (holder != null) {
                session.clearHolderIfDifferent(holder);
                View hv = readFieldView(sF0VField, holder);
                if (hv != null) session.headerExoViewRef = new WeakReference<>(hv);
            }
            session.exoHelperRef = new WeakReference<>(exoHelper);
            boolean activePlaying = playWhenReady && (playbackState == 2 || playbackState == 3);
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
            session.exoHelperRef = new WeakReference<>(exoHelper);
            session.videoWidth = w;
            session.videoHeight = h;
            if (session.floating && session.card != null) {
                mainHandler().post(() -> {
                    if (!activity.isFinishing() && session.floating) {
                        resizeAndClampCard(activity, session);
                    }
                });
            }
        } catch (Throwable ignored) {
        }
    }

    public static boolean shouldKeepPlayingOnDetach(Object holder) {
        if (holder == null) return false;
        try {
            ensureReflection();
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

            // Only auto-minimize if this fragment's RecyclerView is actually on-screen.
            View rv = session.rvRef.get();
            if (rv != null && !isRvOnScreen(activity, rv)) return false;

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
            Activity activity = getFragmentActivity(jaHFragment);
            if (!isCommentActivity(activity)) return;
            Session session;
            synchronized (SESSIONS) {
                session = SESSIONS.get(activity);
            }
            if (session == null) return;
            if (session.fragmentRef.get() == jaHFragment || session.floating) {
                session.activityPaused = true;
                dismissFloating(activity, session, true);
            }
        } catch (Throwable ignored) {
        }
    }

    public static void onActivityStopped(Activity activity) {
        if (!isCommentActivity(activity)) return;
        try {
            Session session;
            synchronized (SESSIONS) {
                session = SESSIONS.get(activity);
            }
            if (session == null) return;
            session.activityPaused = true;
            dismissFloating(activity, session, true);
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
        boolean attached = headerExoView.isAttachedToWindow();
        int firstPos = readFirstVisiblePos(rv);

        if (!session.floating) {
            if (shouldAutoMinimize(isEnabled(activity), session.isPlaying, false,
                    session.dismissedForHolder, visRatio)) {
                minimizeToFloating(activity, session);
            }
        } else {
            if (shouldDockBack(true, attached, firstPos, visRatio)) {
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

    private static boolean isRvOnScreen(Activity activity, View rv) {
        if (rv == null || !rv.isShown() || !rv.isAttachedToWindow()) return false;
        int screenW = activity.getResources().getDisplayMetrics().widthPixels;
        Rect r = new Rect();
        if (!rv.getGlobalVisibleRect(r)) return false;
        int overlap = Math.min(screenW, r.right) - Math.max(0, r.left);
        return overlap >= screenW / 2;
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
        lockRecyclable(holder, session, true);

        ensureCardUi(activity, root, session);
        resizeAndClampCard(activity, session);
        session.card.setVisibility(View.VISIBLE);
        session.card.bringToFront();
        setControlsVisible(session, false);
        updateControlIcons(session);

        session.pendingSwap = true;
        if (session.miniTexture.isAvailable()) {
            attachPlayerToMiniTexture(session, player, headerExoView);
        }
    }

    private static void attachPlayerToMiniTexture(Session session, Object player, View headerExoView) {
        if (!session.floating || !session.pendingSwap || session.miniTexture == null) return;
        session.pendingSwap = false;
        try {
            if (headerExoView != null) {
                View oldSurface = getVideoSurfaceView(headerExoView);
                if (oldSurface instanceof TextureView) {
                    clearPlayerTextureView(player, (TextureView) oldSurface);
                }
                setViewPlayer(headerExoView, null);
            }
            setPlayerTextureView(player, session.miniTexture);
            if (session.isPlaying) {
                VideoPip.setPlayerPlayWhenReady(player, true);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void dockBackToHeader(Activity activity, Session session) {
        if (!session.floating) return;
        cancelHideControls(session);
        session.floating = false;
        session.pendingSwap = false;

        Object exoHelper = session.exoHelperRef.get();
        View headerExoView = session.headerExoViewRef.get();
        Object holder = session.holderRef.get();
        Object player = VideoPip.readExoPlayer(exoHelper);

        try {
            if (player != null && session.miniTexture != null) {
                clearPlayerTextureView(player, session.miniTexture);
            }
        } catch (Throwable ignored) {
        }

        if (session.card != null) {
            session.card.setVisibility(View.GONE);
        }

        try {
            if (headerExoView != null && player != null) {
                setViewPlayer(headerExoView, player);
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
        cancelHideControls(session);
        boolean wasFloating = session.floating;
        session.floating = false;
        session.pendingSwap = false;

        Object exoHelper = session.exoHelperRef.get();
        Object holder = session.holderRef.get();
        Object player = VideoPip.readExoPlayer(exoHelper);

        if (wasFloating && player != null && session.miniTexture != null) {
            try {
                clearPlayerTextureView(player, session.miniTexture);
            } catch (Throwable ignored) {
            }
        }

        if (session.card != null) {
            session.card.setVisibility(View.GONE);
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
        if (session.card != null && session.card.getParent() == root) return;

        float density = activity.getResources().getDisplayMetrics().density;
        float cornerPx = 12f * density;

        FrameLayout card = new FrameLayout(activity);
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

        TextureView tex = new TextureView(activity);
        tex.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
                Object exoHelper = session.exoHelperRef.get();
                Object player = VideoPip.readExoPlayer(exoHelper);
                if (player != null) {
                    attachPlayerToMiniTexture(session, player, session.headerExoViewRef.get());
                }
            }

            @Override
            public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) {
            }

            @Override
            public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
                Object exoHelper = session.exoHelperRef.get();
                Object player = VideoPip.readExoPlayer(exoHelper);
                if (player != null) {
                    clearPlayerTextureView(player, tex);
                }
                return true;
            }

            @Override
            public void onSurfaceTextureUpdated(SurfaceTexture surface) {
            }
        });
        card.addView(tex, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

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
            View rv = session.rvRef.get();
            if (rv != null) {
                try {
                    rv.getClass().getMethod("smoothScrollToPosition", int.class).invoke(rv, 0);
                } catch (Throwable ignored) {
                }
            }
            dockBackToHeader(activity, session);
        });
        FrameLayout.LayoutParams expandLp = new FrameLayout.LayoutParams(btnSize, btnSize, Gravity.TOP | Gravity.START);
        expandLp.setMargins(edgeMargin, edgeMargin, 0, 0);
        overlay.addView(expandBtn, expandLp);

        // Top-right Close
        ImageView closeBtn = makeOverlayButton(activity, new CloseIconDrawable(), "Close mini-player", pad);
        closeBtn.setOnClickListener(v -> {
            session.dismissedForHolder = true;
            dismissFloating(activity, session, true);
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
            Object player = VideoPip.readExoPlayer(session.exoHelperRef.get());
            if (player == null) return;
            boolean next = !session.isPlaying;
            VideoPip.setPlayerPlayWhenReady(player, next);
            session.isPlaying = next;
            updateControlIcons(session);
            scheduleHideControls(session);
        });

        ImageView muteBtn = makeOverlayButton(activity, null, "Mute or unmute", Math.round(5f * density));
        muteBtn.setOnClickListener(v -> {
            Object player = VideoPip.readExoPlayer(session.exoHelperRef.get());
            if (player == null) return;
            boolean nextMute = !session.muted;
            VideoPip.setPlayerVolume(player, nextMute ? 0f : 1f);
            session.muted = nextMute;
            updateControlIcons(session);
            scheduleHideControls(session);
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

        // Drag-to-move + tap-to-toggle-controls on card
        final int touchSlop = ViewConfiguration.get(activity).getScaledTouchSlop();
        card.setOnTouchListener(new View.OnTouchListener() {
            float downRawX, downRawY;
            float startX, startY;
            boolean dragging;

            @Override
            public boolean onTouch(View v, MotionEvent ev) {
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downRawX = ev.getRawX();
                        downRawY = ev.getRawY();
                        startX = v.getX();
                        startY = v.getY();
                        dragging = false;
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        float dx = ev.getRawX() - downRawX;
                        float dy = ev.getRawY() - downRawY;
                        if (!dragging && (dx * dx + dy * dy) > touchSlop * touchSlop) {
                            dragging = true;
                        }
                        if (dragging) {
                            int[] bounds = safeBounds(activity, root);
                            float maxX = Math.max(bounds[0], bounds[2] - v.getWidth());
                            float maxY = Math.max(bounds[1], bounds[3] - v.getHeight());
                            v.setX(clamp(startX + dx, bounds[0], maxX));
                            v.setY(clamp(startY + dy, bounds[1], maxY));
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (dragging) {
                            saveCardPosition(activity, root, v);
                        } else if (ev.getActionMasked() == MotionEvent.ACTION_UP) {
                            setControlsVisible(session, !session.controlsVisible);
                        }
                        return true;
                    default:
                        return false;
                }
            }
        });

        session.card = card;
        session.miniTexture = tex;
        session.controlsOverlay = overlay;
        session.playBtn = playBtn;
        session.muteBtn = muteBtn;

        FrameLayout.LayoutParams initLp = new FrameLayout.LayoutParams(
                Math.round(160f * density), Math.round(90f * density), Gravity.TOP | Gravity.START);
        root.addView(card, initLp);
    }

    private static void resizeAndClampCard(Activity activity, Session session) {
        if (session.card == null || !(session.card.getParent() instanceof FrameLayout)) return;
        FrameLayout root = (FrameLayout) session.card.getParent();
        float density = activity.getResources().getDisplayMetrics().density;
        int[] bounds = safeBounds(activity, root);
        int availW = Math.max(1, bounds[2] - bounds[0]);
        int availH = Math.max(1, bounds[3] - bounds[1]);
        int[] size = computeMiniWindowSize(
                session.videoWidth, session.videoHeight, density,
                Math.round(availW * 0.58f), Math.round(availH * 0.45f));

        ViewGroup.LayoutParams lp = session.card.getLayoutParams();
        if (lp.width != size[0] || lp.height != size[1]) {
            lp.width = size[0];
            lp.height = size[1];
            session.card.setLayoutParams(lp);
        }

        SharedPreferences sp = prefs(activity);
        float maxX = Math.max(bounds[0], bounds[2] - size[0]);
        float maxY = Math.max(bounds[1], bounds[3] - size[1]);
        float xFrac = sp.getFloat(KEY_X_FRAC, 1f);
        float yFrac = sp.getFloat(KEY_Y_FRAC, 0f);
        session.card.setX(clamp(bounds[0] + xFrac * (maxX - bounds[0]), bounds[0], maxX));
        session.card.setY(clamp(bounds[1] + yFrac * (maxY - bounds[1]), bounds[1], maxY));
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
        if (session.controlsOverlay != null) {
            session.controlsOverlay.setVisibility(visible ? View.VISIBLE : View.GONE);
        }
        if (visible) {
            updateControlIcons(session);
            scheduleHideControls(session);
        }
    }

    private static void scheduleHideControls(Session session) {
        cancelHideControls(session);
        Runnable r = () -> {
            session.controlsVisible = false;
            if (session.controlsOverlay != null) {
                session.controlsOverlay.setVisibility(View.GONE);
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
        if (session.playBtn != null) {
            session.playBtn.setImageBitmap(session.isPlaying ? VideoPip.iconPause() : VideoPip.iconPlay());
        }
        if (session.muteBtn != null) {
            session.muteBtn.setImageBitmap(session.muted ? VideoPip.iconMuted() : VideoPip.iconUnmuted());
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

    private static Object findHeaderHolderForExo(Session session, Object exoHelper) {
        View rv = session.rvRef.get();
        if (rv == null) return null;
        try {
            Object vh = rv.getClass().getMethod("findViewHolderForAdapterPosition", int.class).invoke(rv, 0);
            if (vh != null && vh.getClass().getName().equals("x8.f0")) {
                if (readFieldObj(sF0GField, vh) == exoHelper) return vh;
            }
        } catch (Throwable ignored) {
        }
        return null;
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
}
