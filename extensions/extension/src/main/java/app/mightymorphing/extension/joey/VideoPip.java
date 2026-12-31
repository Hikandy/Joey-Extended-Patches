package app.mightymorphing.extension.joey;

import android.app.Activity;
import android.app.PendingIntent;
import android.app.PictureInPictureParams;
import android.app.RemoteAction;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Rational;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.WeakHashMap;

/**
 * Apollo-style Picture-in-Picture (PiP) mode for video posts inside Joey's {@code PhotoViewer}.
 * Includes a crisp PiP button (Modern UI via {@link ViewerDock}, Classic overlay directly),
 * optional auto-enter on Home, RemoteActions (Play/Pause & Mute/Unmute) rendered via bitmaps,
 * and strict ExoPlayer teardown on {@code onStop()} so dismissed PiP never leaks audio or battery.
 */
@SuppressWarnings("unused")
public final class VideoPip {
    private static final String PREFS = "mighty_morphing";
    static final String KEY_PIP_ENABLED = "video_pip_enabled";
    static final String KEY_PIP_AUTO_ENTER = "video_pip_auto_enter";

    private static final String ACTION_TOGGLE_PLAY_PREFIX = "app.mightymorphing.joey.PIP_PLAY_";
    private static final String ACTION_TOGGLE_MUTE_PREFIX = "app.mightymorphing.joey.PIP_MUTE_";
    private static final int CLASSIC_PIP_TAG = 0x4d4f0108;

    static final float MIN_ASPECT = 0.42f;
    static final float MAX_ASPECT = 2.38f;
    private static final int MAX_RATIONAL_DENOM = 1000;

    private static volatile Boolean sEnabled;
    private static volatile Boolean sAutoEnterEnabled;
    private static volatile WeakReference<Activity> sActivePipRef = new WeakReference<>(null);

    private static volatile Handler sMain;
    private static final WeakHashMap<Activity, PipSession> SESSIONS = new WeakHashMap<>();

    private static Handler mainHandler() {
        Handler h = sMain;
        if (h == null) {
            h = new Handler(Looper.getMainLooper());
            sMain = h;
        }
        return h;
    }

    // Cached reflection handles
    private static volatile boolean sExoFieldsDone;
    private static volatile Field sExoViewField;
    private static volatile Field sExoPlayerField;
    private static volatile Field sExoListField;
    private static volatile Method sExoReleaseI1Method;
    private static volatile Field sZsevShutterField;
    private static volatile Field sPvFragField;
    private static volatile Field sPvAppBarField;
    private static volatile Field sJaVExoField;
    private static volatile Method sFragGetActivityMethod;
    private static volatile Method sSetAutoEnterMethod;
    private static volatile Method sSetSeamlessResizeMethod;
    private static volatile boolean sApi31Checked;

    private static volatile Bitmap sIconPlay;
    private static volatile Bitmap sIconPause;
    private static volatile Bitmap sIconMuted;
    private static volatile Bitmap sIconUnmuted;

    private VideoPip() {
    }

    private static final class PipSession {
        final String actionTogglePlay;
        final String actionToggleMute;
        boolean inPip;
        boolean wasInPip;
        boolean enteringPip;
        boolean receiverRegistered;
        PipReceiver receiver;
        int videoWidth;
        int videoHeight;
        boolean isPlaying;
        boolean muted;
        WeakReference<Object> exoHelperRef = new WeakReference<>(null);
        WeakReference<View> classicPipBtnRef = new WeakReference<>(null);

        PipSession(Activity activity) {
            int hash = System.identityHashCode(activity);
            this.actionTogglePlay = ACTION_TOGGLE_PLAY_PREFIX + hash;
            this.actionToggleMute = ACTION_TOGGLE_MUTE_PREFIX + hash;
        }
    }

    // ---- Pure Java helpers (JVM unit-tested) ----

    static int[] computeClampedAspectRatio(int width, int height) {
        if (width <= 0 || height <= 0) return new int[]{16, 9};
        float ratio = (float) width / (float) height;
        if (!Float.isFinite(ratio) || ratio <= 0f) return new int[]{16, 9};
        if (ratio < MIN_ASPECT) return new int[]{42, 100};
        if (ratio > MAX_ASPECT) return new int[]{238, 100};
        int g = gcd(width, height);
        int rw = width / g;
        int rh = height / g;
        if (rh > MAX_RATIONAL_DENOM || rw > MAX_RATIONAL_DENOM) {
            double scale = (double) MAX_RATIONAL_DENOM / (double) Math.max(rw, rh);
            rw = Math.max(1, (int) Math.round(rw * scale));
            rh = Math.max(1, (int) Math.round(rh * scale));
        }
        // Final safety clamp after integer rounding
        float check = (float) rw / (float) rh;
        if (check < MIN_ASPECT) return new int[]{42, 100};
        if (check > MAX_ASPECT) return new int[]{238, 100};
        return new int[]{rw, rh};
    }

    static boolean isPipEligible(boolean enabled, boolean sdkSupported, boolean hasFeature,
                                 boolean videoVisible, boolean hasLivePlayer) {
        return enabled && sdkSupported && hasFeature && videoVisible && hasLivePlayer;
    }

    static boolean shouldAutoEnter(boolean pipEnabled, boolean autoEnterEnabled,
                                   boolean videoVisible, boolean isPlaying, boolean alreadyInPip) {
        return pipEnabled && autoEnterEnabled && videoVisible && isPlaying && !alreadyInPip;
    }

    static boolean shouldBlockExoPlayStart(boolean systemPipActive, boolean isSystemPipOwner,
                                           boolean commentForeground, boolean isPhotoViewerOwner,
                                           boolean isCommentOwner) {
        if (systemPipActive && !isSystemPipOwner) return true;
        return commentForeground && !isPhotoViewerOwner && !isCommentOwner;
    }

    private static int gcd(int a, int b) {
        a = Math.abs(a);
        b = Math.abs(b);
        while (b != 0) {
            int t = a % b;
            a = b;
            b = t;
        }
        return a == 0 ? 1 : a;
    }

    // ---- Settings ----

    public static boolean isEnabled(Context context) {
        Boolean cached = sEnabled;
        if (cached != null) return cached;
        if (context == null) return true;
        try {
            boolean val = prefs(context).getBoolean(KEY_PIP_ENABLED, true);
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
            prefs(context).edit().putBoolean(KEY_PIP_ENABLED, enabled).apply();
        } catch (Throwable ignored) {
        }
    }

    public static boolean isAutoEnterEnabled(Context context) {
        Boolean cached = sAutoEnterEnabled;
        if (cached != null) return cached;
        if (context == null) return true;
        try {
            boolean val = prefs(context).getBoolean(KEY_PIP_AUTO_ENTER, true);
            sAutoEnterEnabled = val;
            return val;
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static void setAutoEnterEnabled(Context context, boolean enabled) {
        sAutoEnterEnabled = enabled;
        if (context == null) return;
        try {
            prefs(context).edit().putBoolean(KEY_PIP_AUTO_ENTER, enabled).apply();
        } catch (Throwable ignored) {
        }
    }

    public static boolean isSupportedAndEnabled(Context context) {
        if (context == null || Build.VERSION.SDK_INT < 26) return false;
        if (!isEnabled(context)) return false;
        try {
            return context.getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isInPip(Activity activity) {
        if (activity == null) return false;
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                if (activity.isInPictureInPictureMode()) return true;
            } catch (Throwable ignored) {
            }
        }
        synchronized (SESSIONS) {
            PipSession s = SESSIONS.get(activity);
            return s != null && s.inPip;
        }
    }

    private static SharedPreferences prefs(Context context) {
        Context app = context.getApplicationContext();
        if (app == null) app = context;
        return app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ---- Activity lifecycle hooks ----

    public static void onCreate(Activity activity) {
        if (activity == null || !isPhotoViewer(activity)) return;
        try {
            Activity old = sActivePipRef.get();
            if (old != null && old != activity && !old.isFinishing()) {
                releaseVideoForActivity(old);
                old.finish();
            }
            getOrCreateSession(activity);
        } catch (Throwable ignored) {
        }
    }

    public static void onResume(Activity activity) {
        if (activity == null || !isPhotoViewer(activity)) return;
        try {
            PipSession session = getOrCreateSession(activity);
            session.enteringPip = false;
            if (session.inPip && !isActivityInPipApi(activity)) {
                onPipModeChanged(activity, false);
            }
            updateClassicPipButton(activity, session);
            if (Build.VERSION.SDK_INT >= 26) {
                updatePipParams(activity, session);
            }
        } catch (Throwable ignored) {
        }
    }

    public static void onPause(Activity activity) {
        if (activity == null || !isPhotoViewer(activity)) return;
        // Intentionally do not release ExoPlayer here: PiP keeps playing through onPause().
        // Non-PiP teardown happens in onStop() (and in Lja/v;.onPause() when not entering PiP).
    }

    public static void onStop(Activity activity) {
        if (activity == null || !isPhotoViewer(activity)) return;
        try {
            PipSession session;
            synchronized (SESSIONS) {
                session = SESSIONS.get(activity);
            }
            // Always release video player on onStop() so dismissed PiP or backgrounding never leaks audio/battery.
            releaseVideoForActivity(activity);
            if (session != null) {
                session.enteringPip = false;
                unregisterReceiver(activity, session);
                if (session.wasInPip) {
                    if (sActivePipRef.get() == activity) {
                        sActivePipRef = new WeakReference<>(null);
                    }
                    session.inPip = false;
                    session.wasInPip = false;
                    if (!activity.isFinishing()) {
                        activity.finish();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    public static void onDestroy(Activity activity) {
        if (activity == null) return;
        try {
            PipSession session;
            synchronized (SESSIONS) {
                session = SESSIONS.remove(activity);
            }
            if (sActivePipRef.get() == activity) {
                sActivePipRef = new WeakReference<>(null);
            }
            if (session != null) {
                unregisterReceiver(activity, session);
                View btn = session.classicPipBtnRef.get();
                if (btn != null && btn.getParent() instanceof ViewGroup) {
                    ((ViewGroup) btn.getParent()).removeView(btn);
                }
                session.classicPipBtnRef = new WeakReference<>(null);
            }
        } catch (Throwable ignored) {
        }
    }

    public static void onUserLeaveHint(Activity activity) {
        if (activity == null || Build.VERSION.SDK_INT < 26 || !isPhotoViewer(activity)) return;
        try {
            PipSession session;
            synchronized (SESSIONS) {
                session = SESSIONS.get(activity);
            }
            if (session == null) return;
            boolean videoVisible = isVideoVisible(activity);
            boolean already = isActivityInPipApi(activity) || session.inPip;
            if (shouldAutoEnter(isSupportedAndEnabled(activity), isAutoEnterEnabled(activity),
                    videoVisible, session.isPlaying, already)) {
                enterPip(activity);
            }
        } catch (Throwable ignored) {
        }
    }

    public static void onPipModeChanged(Activity activity, boolean isInPip) {
        if (activity == null || !isPhotoViewer(activity)) return;
        try {
            PipSession session = getOrCreateSession(activity);
            session.enteringPip = false;
            if (session.inPip == isInPip) return;
            session.inPip = isInPip;

            if (isInPip) {
                session.wasInPip = true;
                sActivePipRef = new WeakReference<>(activity);
                registerReceiver(activity, session);
                hideChromeForPip(activity, session, true);
                if (Build.VERSION.SDK_INT >= 26) {
                    updatePipParams(activity, session);
                }
            } else {
                if (sActivePipRef.get() == activity) {
                    sActivePipRef = new WeakReference<>(null);
                }
                hideChromeForPip(activity, session, false);
                updateClassicPipButton(activity, session);
            }
        } catch (Throwable ignored) {
        }
    }

    public static boolean shouldKeepPlayingOnPause(Object jaVFragment) {
        if (jaVFragment == null || Build.VERSION.SDK_INT < 26) return false;
        try {
            ensureReflection();
            if (sFragGetActivityMethod == null) return false;
            Object actObj = sFragGetActivityMethod.invoke(jaVFragment);
            if (!(actObj instanceof Activity)) return false;
            Activity activity = (Activity) actObj;
            if (!isPhotoViewer(activity) || !isEnabled(activity)) return false;
            if (isActivityInPipApi(activity)) return true;
            synchronized (SESSIONS) {
                PipSession s = SESSIONS.get(activity);
                return s != null && (s.inPip || s.enteringPip);
            }
        } catch (Throwable ignored) {
            return false;
        }
    }

    // ---- Protection hooks (prevent competing players from killing PiP) ----

    public static boolean isAnySystemPipActive() {
        Activity active = sActivePipRef.get();
        if (active != null && !active.isFinishing()) {
            if (isActivityInPipApi(active)) return true;
        }
        synchronized (SESSIONS) {
            for (PipSession s : SESSIONS.values()) {
                if (s != null && (s.inPip || s.enteringPip)) return true;
            }
        }
        return false;
    }

    public static boolean shouldProtectExoHelper(Object exoHelper) {
        if (exoHelper == null) return false;
        try {
            Activity pv = ownerPhotoViewer(exoHelper);
            if (pv == null) return false;
            if (isActivityInPipApi(pv)) return true;
            synchronized (SESSIONS) {
                PipSession s = SESSIONS.get(pv);
                return s != null && (s.inPip || s.enteringPip);
            }
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean beforeExoPlayStart(Object exoHelper) {
        if (exoHelper == null) return false;
        try {
            Activity ownerAct = ownerActivity(exoHelper);
            if (isAnySystemPipActive() && !shouldProtectExoHelper(exoHelper)) {
                releaseExoHelperI1(exoHelper);
                return true;
            }
            if (CommentVideoPip.shouldBlockExoStart(exoHelper, ownerAct)) {
                releaseExoHelperI1(exoHelper);
                return true;
            }
            CommentVideoPip.onAnotherExoStarting(exoHelper);
            releaseOtherPlayers(exoHelper);
        } catch (Throwable ignored) {
        }
        return false;
    }

    public static void releaseOtherPlayers(Object currentHelper) {
        try {
            ensureReflection();
            if (sExoListField == null) return;
            Object listObj = sExoListField.get(null);
            if (!(listObj instanceof List)) return;
            List<?> snapshot = new ArrayList<>((List<?>) listObj);
            for (int i = 0; i < snapshot.size(); i++) {
                Object other = snapshot.get(i);
                if (other == null || other == currentHelper) continue;
                if (shouldProtectExoHelper(other)) continue;
                releaseExoHelperI1(other);
            }
        } catch (Throwable ignored) {
        }
    }

    static void releasePlayersOwnedBy(Activity targetActivity) {
        if (targetActivity == null) return;
        try {
            ensureReflection();
            if (sExoListField == null) return;
            Object listObj = sExoListField.get(null);
            if (!(listObj instanceof List)) return;
            List<?> snapshot = new ArrayList<>((List<?>) listObj);
            for (int i = 0; i < snapshot.size(); i++) {
                Object other = snapshot.get(i);
                if (other == null || shouldProtectExoHelper(other)) continue;
                if (ownerActivity(other) == targetActivity) {
                    releaseExoHelperI1(other);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    static void releasePlayersNotOwnedBy(Activity keepActivity) {
        if (keepActivity == null) return;
        try {
            ensureReflection();
            if (sExoListField == null) return;
            Object listObj = sExoListField.get(null);
            if (!(listObj instanceof List)) return;
            List<?> snapshot = new ArrayList<>((List<?>) listObj);
            for (int i = 0; i < snapshot.size(); i++) {
                Object other = snapshot.get(i);
                if (other == null || shouldProtectExoHelper(other)) continue;
                if (ownerActivity(other) != keepActivity) {
                    releaseExoHelperI1(other);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    static void releaseCommentPlayersOffScreen(Activity commentActivity) {
        if (commentActivity == null) return;
        try {
            ensureReflection();
            if (sExoListField == null) return;
            Object listObj = sExoListField.get(null);
            if (!(listObj instanceof List)) return;
            List<?> snapshot = new ArrayList<>((List<?>) listObj);
            for (int i = 0; i < snapshot.size(); i++) {
                Object other = snapshot.get(i);
                if (other == null || shouldProtectExoHelper(other)) continue;
                if (ownerActivity(other) != commentActivity) continue;
                View exoView = readExoView(other);
                View rv = CommentVideoPip.findOwningRecyclerView(exoView);
                if (rv != null && rv.getWidth() > 0 && !CommentVideoPip.isRvOnScreen(commentActivity, rv)) {
                    releaseExoHelperI1(other);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    public static boolean shouldBlockCompetingAutoplay(Object holder) {
        if (isAnySystemPipActive()) return true;
        try {
            return CommentVideoPip.onHolderAutoplayAttempt(holder);
        } catch (Throwable ignored) {
            return false;
        }
    }

    // ---- ExoPlayer hooks (scoped strictly to PhotoViewer, forwarded to CommentVideoPip) ----

    public static void onExoStateChanged(Object exoHelper, boolean playWhenReady, int playbackState) {
        if (exoHelper == null) return;
        try {
            CommentVideoPip.onExoStateChanged(exoHelper, playWhenReady, playbackState);
        } catch (Throwable ignored) {
        }
        if (Build.VERSION.SDK_INT < 26) return;
        try {
            Activity pv = ownerPhotoViewer(exoHelper);
            if (pv == null) return;
            PipSession session = getOrCreateSession(pv);
            session.exoHelperRef = new WeakReference<>(exoHelper);
            session.isPlaying = playWhenReady && playbackState == 3;
            Object player = readExoPlayer(exoHelper);
            if (player != null) {
                session.muted = readPlayerVolume(player) <= 0.01f;
            }
            mainHandler().post(() -> {
                if (pv.isFinishing()) return;
                updateClassicPipButton(pv, session);
                updatePipParams(pv, session);
            });
        } catch (Throwable ignored) {
        }
    }

    public static void onExoVideoSize(Object exoHelper, Object videoSize) {
        if (exoHelper == null || videoSize == null) return;
        int w = readIntFieldFallback(videoSize, "b", "width");
        int h = readIntFieldFallback(videoSize, "c", "height");
        if (w > 0 && h > 0) {
            try {
                CommentVideoPip.onExoVideoSize(exoHelper, w, h);
            } catch (Throwable ignored) {
            }
        }
        if (Build.VERSION.SDK_INT < 26) return;
        try {
            Activity pv = ownerPhotoViewer(exoHelper);
            if (pv == null) return;
            PipSession session = getOrCreateSession(pv);
            session.exoHelperRef = new WeakReference<>(exoHelper);
            if (w > 0 && h > 0) {
                session.videoWidth = w;
                session.videoHeight = h;
                mainHandler().post(() -> {
                    if (!pv.isFinishing()) updatePipParams(pv, session);
                });
            }
        } catch (Throwable ignored) {
        }
    }

    // ---- Enter PiP & RemoteActions ----

    public static void enterPip(Activity activity) {
        if (activity == null || Build.VERSION.SDK_INT < 26 || !isPhotoViewer(activity)) return;
        try {
            if (activity.isFinishing()) return;
            PipSession session = getOrCreateSession(activity);
            Object exoHelper = resolveExoHelper(activity, session);
            boolean hasLive = exoHelper != null && readExoPlayer(exoHelper) != null;
            boolean videoVisible = isVideoVisible(activity);
            if (!isPipEligible(isEnabled(activity), Build.VERSION.SDK_INT >= 26,
                    hasPipFeature(activity), videoVisible, hasLive)) {
                return;
            }
            registerReceiver(activity, session);
            PictureInPictureParams params = buildPipParams(activity, session);
            session.enteringPip = true;
            boolean entered = activity.enterPictureInPictureMode(params);
            if (!entered) {
                session.enteringPip = false;
            }
        } catch (Throwable ignored) {
            synchronized (SESSIONS) {
                PipSession s = SESSIONS.get(activity);
                if (s != null) s.enteringPip = false;
            }
        }
    }

    private static void updatePipParams(Activity activity, PipSession session) {
        if (Build.VERSION.SDK_INT < 26 || activity == null || activity.isFinishing()) return;
        try {
            if (!hasPipFeature(activity)) return;
            PictureInPictureParams params = buildPipParams(activity, session);
            activity.setPictureInPictureParams(params);
        } catch (Throwable ignored) {
        }
    }

    private static PictureInPictureParams buildPipParams(Activity activity, PipSession session) {
        PictureInPictureParams.Builder builder = new PictureInPictureParams.Builder();
        int[] ar = computeClampedAspectRatio(session.videoWidth, session.videoHeight);
        builder.setAspectRatio(new Rational(ar[0], ar[1]));

        View videoView = findVideoView(activity);
        if (videoView != null && videoView.getVisibility() == View.VISIBLE && videoView.getWidth() > 0) {
            Rect hint = new Rect();
            if (videoView.getGlobalVisibleRect(hint)) {
                builder.setSourceRectHint(hint);
            }
        }

        List<RemoteAction> actions = new ArrayList<>(2);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) piFlags |= PendingIntent.FLAG_IMMUTABLE;

        Intent playIntent = new Intent(session.actionTogglePlay).setPackage(activity.getPackageName());
        PendingIntent playPi = PendingIntent.getBroadcast(activity, 1, playIntent, piFlags);
        Bitmap playBmp = session.isPlaying ? iconPause() : iconPlay();
        String playTitle = session.isPlaying ? "Pause" : "Play";
        actions.add(new RemoteAction(Icon.createWithBitmap(playBmp), playTitle, playTitle, playPi));

        Intent muteIntent = new Intent(session.actionToggleMute).setPackage(activity.getPackageName());
        PendingIntent mutePi = PendingIntent.getBroadcast(activity, 2, muteIntent, piFlags);
        Bitmap muteBmp = session.muted ? iconMuted() : iconUnmuted();
        String muteTitle = session.muted ? "Unmute" : "Mute";
        actions.add(new RemoteAction(Icon.createWithBitmap(muteBmp), muteTitle, muteTitle, mutePi));

        builder.setActions(actions);

        if (Build.VERSION.SDK_INT >= 31) {
            applyApi31Options(builder,
                    shouldAutoEnter(isSupportedAndEnabled(activity), isAutoEnterEnabled(activity),
                            isVideoVisible(activity), session.isPlaying, false));
        }

        return builder.build();
    }

    private static void applyApi31Options(PictureInPictureParams.Builder builder, boolean autoEnter) {
        try {
            if (!sApi31Checked) {
                sApi31Checked = true;
                try {
                    sSetAutoEnterMethod = builder.getClass().getMethod("setAutoEnterEnabled", boolean.class);
                } catch (Throwable ignored) {
                }
                try {
                    sSetSeamlessResizeMethod = builder.getClass().getMethod("setSeamlessResizeEnabled", boolean.class);
                } catch (Throwable ignored) {
                }
            }
            if (sSetAutoEnterMethod != null) {
                sSetAutoEnterMethod.invoke(builder, autoEnter);
            }
            if (sSetSeamlessResizeMethod != null) {
                sSetSeamlessResizeMethod.invoke(builder, Boolean.TRUE);
            }
        } catch (Throwable ignored) {
        }
    }

    // ---- Broadcast receiver for PiP actions ----

    private static final class PipReceiver extends BroadcastReceiver {
        private final WeakReference<Activity> actRef;
        private final WeakReference<PipSession> sessionRef;

        PipReceiver(Activity activity, PipSession session) {
            this.actRef = new WeakReference<>(activity);
            this.sessionRef = new WeakReference<>(session);
        }

        @Override
        public void onReceive(Context context, Intent intent) {
            Activity act = actRef.get();
            PipSession session = sessionRef.get();
            if (intent == null || act == null || session == null || act.isFinishing()) return;
            String actName = intent.getAction();
            Object exoHelper = resolveExoHelper(act, session);
            Object player = exoHelper == null ? null : readExoPlayer(exoHelper);
            if (player == null) return;
            if (session.actionTogglePlay.equals(actName)) {
                boolean nextPlay = !session.isPlaying;
                setPlayerPlayWhenReady(player, nextPlay);
                session.isPlaying = nextPlay;
                updatePipParams(act, session);
            } else if (session.actionToggleMute.equals(actName)) {
                boolean nextMute = !session.muted;
                setPlayerVolume(player, nextMute ? 0f : 1f);
                session.muted = nextMute;
                updatePipParams(act, session);
            }
        }
    }

    private static void registerReceiver(Activity activity, PipSession session) {
        if (session.receiverRegistered) return;
        try {
            if (session.receiver == null) {
                session.receiver = new PipReceiver(activity, session);
            }
            IntentFilter filter = new IntentFilter();
            filter.addAction(session.actionTogglePlay);
            filter.addAction(session.actionToggleMute);
            if (Build.VERSION.SDK_INT >= 33) {
                activity.registerReceiver(session.receiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                activity.registerReceiver(session.receiver, filter);
            }
            session.receiverRegistered = true;
        } catch (Throwable ignored) {
        }
    }

    private static void unregisterReceiver(Activity activity, PipSession session) {
        if (!session.receiverRegistered || session.receiver == null) return;
        try {
            activity.unregisterReceiver(session.receiver);
        } catch (Throwable ignored) {
        } finally {
            session.receiverRegistered = false;
            session.receiver = null;
        }
    }

    // ---- Chrome hiding & Classic PiP button ----

    private static void hideChromeForPip(Activity activity, PipSession session, boolean hide) {
        try {
            ViewerDock.onPipModeChanged(activity, hide);
        } catch (Throwable ignored) {
        }
        try {
            ensureReflection();
            if (sPvAppBarField != null && sPvAppBarField.getDeclaringClass().isInstance(activity)) {
                View appBar = (View) sPvAppBarField.get(activity);
                if (appBar != null) appBar.setVisibility(hide ? View.GONE : View.VISIBLE);
            }
        } catch (Throwable ignored) {
        }
        String pkg = activity.getPackageName();
        for (String idName : new String[]{"toolbar", "media_viewer_controls_container", "exo_controls_container"}) {
            try {
                int id = activity.getResources().getIdentifier(idName, "id", pkg);
                if (id != 0) {
                    View v = activity.findViewById(id);
                    if (v != null && !ViewerDock.owns(activity)) {
                        v.setVisibility(hide ? View.GONE : View.VISIBLE);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        View classicPipBtn = session.classicPipBtnRef.get();
        if (classicPipBtn != null) {
            classicPipBtn.setVisibility(hide ? View.GONE : View.VISIBLE);
        }
        try {
            Object exoHelper = resolveExoHelper(activity, session);
            if (exoHelper != null) {
                ensureReflection();
                View playerView = sExoViewField == null ? null : (View) sExoViewField.get(exoHelper);
                if (playerView != null) {
                    if (hide) {
                        try {
                            playerView.getClass().getMethod("v").invoke(playerView);
                        } catch (Throwable ignored) {
                            try {
                                playerView.getClass().getMethod("hideController").invoke(playerView);
                            } catch (Throwable ignored2) {
                            }
                        }
                        try {
                            playerView.getClass().getMethod("setUseController", boolean.class)
                                    .invoke(playerView, Boolean.FALSE);
                        } catch (Throwable ignored) {
                        }
                        hideShutter(playerView);
                        playerView.setVisibility(View.VISIBLE);
                        playerView.setAlpha(1f);
                        playerView.setTranslationX(0f);
                        playerView.setTranslationY(0f);
                        Object player = readExoPlayer(exoHelper);
                        if (player != null && session.isPlaying) {
                            setPlayerPlayWhenReady(player, true);
                        }
                    } else {
                        try {
                            playerView.getClass().getMethod("setUseController", boolean.class)
                                    .invoke(playerView, Boolean.TRUE);
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    static void hideShutter(View playerView) {
        if (playerView == null) return;
        try {
            ensureReflection();
            if (sZsevShutterField != null && sZsevShutterField.getDeclaringClass().isInstance(playerView)) {
                Object shutter = sZsevShutterField.get(playerView);
                if (shutter instanceof View) {
                    ((View) shutter).setVisibility(View.GONE);
                    return;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            int id = playerView.getResources().getIdentifier("exo_shutter", "id", playerView.getContext().getPackageName());
            if (id != 0) {
                View shutter = playerView.findViewById(id);
                if (shutter != null) shutter.setVisibility(View.GONE);
            }
        } catch (Throwable ignored) {
        }
    }

    /** Creates the circular PiP button shared between ViewerDock (Modern UI) and Classic PhotoViewer. */
    static ImageView createPipButton(Activity activity) {
        float density = activity.getResources().getDisplayMetrics().density;
        ImageView button = new ImageView(activity);
        GradientDrawable disc = new GradientDrawable();
        disc.setShape(GradientDrawable.OVAL);
        disc.setColor(0x66000000);
        button.setBackground(disc);
        button.setImageDrawable(new PipIconDrawable());
        int pad = Math.round(10f * density);
        button.setPadding(pad, pad, pad, pad);
        button.setContentDescription("Picture-in-picture");
        button.setOnClickListener(v -> enterPip(activity));
        return button;
    }

    private static void updateClassicPipButton(Activity activity, PipSession session) {
        View classicPipBtn = session.classicPipBtnRef.get();
        if (ViewerDock.owns(activity)) {
            if (classicPipBtn != null) {
                classicPipBtn.setVisibility(View.GONE);
            }
            return;
        }
        boolean show = isSupportedAndEnabled(activity) && isVideoVisible(activity) && !session.inPip;
        if (!show) {
            if (classicPipBtn != null) classicPipBtn.setVisibility(View.GONE);
            return;
        }
        if (classicPipBtn == null || classicPipBtn.getParent() == null) {
            View content = activity.findViewById(android.R.id.content);
            if (!(content instanceof FrameLayout)) return;
            View existing = content.findViewWithTag(CLASSIC_PIP_TAG);
            if (existing != null) {
                classicPipBtn = existing;
                session.classicPipBtnRef = new WeakReference<>(existing);
            } else {
                float density = activity.getResources().getDisplayMetrics().density;
                ImageView btn = createPipButton(activity);
                btn.setTag(CLASSIC_PIP_TAG);
                int size = Math.round(44f * density);
                FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size, Gravity.TOP | Gravity.END);
                int bar = activity.getResources().getIdentifier("status_bar_height", "dimen", "android");
                int inset = bar > 0 ? activity.getResources().getDimensionPixelSize(bar) : 0;
                lp.topMargin = inset + Math.round(64f * density);
                lp.rightMargin = Math.round(12f * density);
                ((FrameLayout) content).addView(btn, lp);
                classicPipBtn = btn;
                session.classicPipBtnRef = new WeakReference<>(btn);
            }
        }
        classicPipBtn.setVisibility(View.VISIBLE);
    }

    // ---- Reflection & lookup helpers ----

    private static PipSession getOrCreateSession(Activity activity) {
        synchronized (SESSIONS) {
            PipSession s = SESSIONS.get(activity);
            if (s != null) return s;
            s = new PipSession(activity);
            SESSIONS.put(activity, s);
            return s;
        }
    }

    static boolean isPhotoViewerActivity(Activity activity) {
        return isPhotoViewer(activity);
    }

    private static boolean isPhotoViewer(Activity activity) {
        return activity != null && activity.getClass().getName().endsWith(".PhotoViewer");
    }

    private static boolean hasPipFeature(Context ctx) {
        try {
            return ctx.getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isActivityInPipApi(Activity activity) {
        if (Build.VERSION.SDK_INT < 26 || activity == null) return false;
        try {
            return activity.isInPictureInPictureMode();
        } catch (Throwable ignored) {
            return false;
        }
    }

    static View readExoView(Object exoHelper) {
        if (exoHelper == null) return null;
        try {
            ensureReflection();
            if (sExoViewField == null) return null;
            Object viewObj = sExoViewField.get(exoHelper);
            return viewObj instanceof View ? (View) viewObj : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static Activity ownerActivity(Object exoHelper) {
        try {
            View v = readExoView(exoHelper);
            if (v == null) return null;
            Context ctx = v.getContext();
            while (ctx instanceof ContextWrapper) {
                if (ctx instanceof Activity) return (Activity) ctx;
                ctx = ((ContextWrapper) ctx).getBaseContext();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Activity ownerPhotoViewer(Object exoHelper) {
        Activity a = ownerActivity(exoHelper);
        return isPhotoViewer(a) ? a : null;
    }

    private static Object resolveExoHelper(Activity activity, PipSession session) {
        Object cached = session.exoHelperRef.get();
        if (cached != null) return cached;
        try {
            ensureReflection();
            if (sPvFragField == null || sJaVExoField == null) return null;
            Object frag = sPvFragField.get(activity);
            if (frag == null) return null;
            Object helper = sJaVExoField.get(frag);
            if (helper != null) session.exoHelperRef = new WeakReference<>(helper);
            return helper;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void releaseVideoForActivity(Activity activity) {
        try {
            ensureReflection();
            if (sPvFragField == null || sJaVExoField == null) return;
            Object frag = sPvFragField.get(activity);
            if (frag == null) return;
            Object helper = sJaVExoField.get(frag);
            if (helper == null) return;
            helper.getClass().getMethod("g1").invoke(helper);
        } catch (Throwable ignored) {
        }
    }

    private static View findVideoView(Activity activity) {
        try {
            int id = activity.getResources().getIdentifier("videoView", "id", activity.getPackageName());
            if (id != 0) return activity.findViewById(id);
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean isVideoVisible(Activity activity) {
        View vv = findVideoView(activity);
        return vv != null && vv.getVisibility() == View.VISIBLE;
    }

    static void releaseExoHelperG1(Object helper) {
        if (helper == null) return;
        try {
            helper.getClass().getMethod("g1").invoke(helper);
        } catch (Throwable ignored) {
        }
    }

    static void releaseExoHelperI1(Object helper) {
        if (helper == null) return;
        try {
            ensureReflection();
            if (sExoReleaseI1Method != null && sExoReleaseI1Method.getDeclaringClass().isInstance(helper)) {
                sExoReleaseI1Method.invoke(helper);
                return;
            }
        } catch (Throwable ignored) {
        }
        try {
            Method m = helper.getClass().getDeclaredMethod("i1");
            m.setAccessible(true);
            m.invoke(helper);
        } catch (Throwable ignored) {
        }
    }

    static Object readExoPlayer(Object exoHelper) {
        if (exoHelper == null) return null;
        try {
            ensureReflection();
            return sExoPlayerField == null ? null : sExoPlayerField.get(exoHelper);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static float readPlayerVolume(Object player) {
        if (player == null) return 1f;
        try {
            Object v = player.getClass().getMethod("x0").invoke(player);
            return v instanceof Float ? (Float) v : 1f;
        } catch (NoSuchMethodException ignored) {
            try {
                Object v = player.getClass().getMethod("getVolume").invoke(player);
                return v instanceof Float ? (Float) v : 1f;
            } catch (Throwable ignored2) {
                return 1f;
            }
        } catch (Throwable ignored) {
            return 1f;
        }
    }

    static void setPlayerVolume(Object player, float vol) {
        if (player == null) return;
        try {
            player.getClass().getMethod("A0", float.class).invoke(player, vol);
        } catch (NoSuchMethodException ignored) {
            try {
                player.getClass().getMethod("setVolume", float.class).invoke(player, vol);
            } catch (Throwable ignored2) {
            }
        } catch (Throwable ignored) {
        }
    }

    static void setPlayerPlayWhenReady(Object player, boolean play) {
        if (player == null) return;
        try {
            player.getClass().getMethod("q", boolean.class).invoke(player, play);
        } catch (NoSuchMethodException ignored) {
            try {
                player.getClass().getMethod("setPlayWhenReady", boolean.class).invoke(player, play);
            } catch (Throwable ignored2) {
            }
        } catch (Throwable ignored) {
        }
    }

    static int readIntFieldFallback(Object obj, String primary, String fallback) {
        try {
            Field f = obj.getClass().getDeclaredField(primary);
            f.setAccessible(true);
            return f.getInt(obj);
        } catch (Throwable ignored) {
        }
        try {
            Field f = obj.getClass().getField(fallback);
            return f.getInt(obj);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static void ensureReflection() {
        if (sExoFieldsDone) return;
        synchronized (VideoPip.class) {
            if (sExoFieldsDone) return;
            try {
                Class<?> exoCls = Class.forName("ab.c");
                sExoViewField = declared(exoCls, "i");
                sExoPlayerField = declared(exoCls, "j");
                sExoListField = declared(exoCls, "v0");
                Method i1 = exoCls.getDeclaredMethod("i1");
                i1.setAccessible(true);
                sExoReleaseI1Method = i1;
            } catch (Throwable ignored) {
            }
            try {
                Class<?> zsevCls = Class.forName("o.o.joey.CustomViews.ZSimpleExoplayerView");
                sZsevShutterField = declared(zsevCls, "d");
            } catch (Throwable ignored) {
            }
            try {
                Class<?> pvCls = Class.forName("o.o.joey.Activities.PhotoViewer");
                sPvFragField = declared(pvCls, "T0");
                sPvAppBarField = declared(pvCls, "f1");
            } catch (Throwable ignored) {
            }
            try {
                Class<?> fragCls = Class.forName("ja.v");
                sJaVExoField = declared(fragCls, "w");
                sFragGetActivityMethod = fragCls.getMethod("getActivity");
            } catch (Throwable ignored) {
            }
            sExoFieldsDone = true;
        }
    }

    private static Field declared(Class<?> cls, String name) throws NoSuchFieldException {
        Field f = cls.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    // ---- Crisp vector-drawn bitmaps & icons (no APK resource dependency for RemoteAction) ----

    static Bitmap iconPlay() {
        if (sIconPlay != null) return sIconPlay;
        Bitmap bmp = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = fillPaint();
        Path path = new Path();
        path.moveTo(15f, 10f);
        path.lineTo(38f, 24f);
        path.lineTo(15f, 38f);
        path.close();
        c.drawPath(path, p);
        sIconPlay = bmp;
        return bmp;
    }

    static Bitmap iconPause() {
        if (sIconPause != null) return sIconPause;
        Bitmap bmp = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = fillPaint();
        c.drawRoundRect(new RectF(12f, 10f, 20f, 38f), 2f, 2f, p);
        c.drawRoundRect(new RectF(28f, 10f, 36f, 38f), 2f, 2f, p);
        sIconPause = bmp;
        return bmp;
    }

    static Bitmap iconUnmuted() {
        if (sIconUnmuted != null) return sIconUnmuted;
        Bitmap bmp = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = fillPaint();
        Path speaker = new Path();
        speaker.moveTo(8f, 19f);
        speaker.lineTo(16f, 19f);
        speaker.lineTo(26f, 10f);
        speaker.lineTo(26f, 38f);
        speaker.lineTo(16f, 29f);
        speaker.lineTo(8f, 29f);
        speaker.close();
        c.drawPath(speaker, p);
        Paint s = strokePaint(3.2f);
        c.drawArc(new RectF(24f, 16f, 34f, 32f), -50f, 100f, false, s);
        c.drawArc(new RectF(25f, 10f, 41f, 38f), -52f, 104f, false, s);
        sIconUnmuted = bmp;
        return bmp;
    }

    static Bitmap iconMuted() {
        if (sIconMuted != null) return sIconMuted;
        Bitmap bmp = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = fillPaint();
        Path speaker = new Path();
        speaker.moveTo(8f, 19f);
        speaker.lineTo(16f, 19f);
        speaker.lineTo(26f, 10f);
        speaker.lineTo(26f, 38f);
        speaker.lineTo(16f, 29f);
        speaker.lineTo(8f, 29f);
        speaker.close();
        c.drawPath(speaker, p);
        Paint s = strokePaint(3.6f);
        c.drawLine(31f, 18f, 41f, 30f, s);
        c.drawLine(41f, 18f, 31f, 30f, s);
        sIconMuted = bmp;
        return bmp;
    }

    private static Paint fillPaint() {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.WHITE);
        p.setStyle(Paint.Style.FILL);
        return p;
    }

    private static Paint strokePaint(float width) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.WHITE);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(width);
        p.setStrokeCap(Paint.Cap.ROUND);
        return p;
    }

    private static final class PipIconDrawable extends Drawable {
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);

        PipIconDrawable() {
            stroke.setColor(Color.WHITE);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeJoin(Paint.Join.ROUND);
            fill.setColor(Color.WHITE);
            fill.setStyle(Paint.Style.FILL);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float w = b.width();
            float h = b.height();
            float sw = Math.max(2f, w * 0.085f);
            stroke.setStrokeWidth(sw);
            float padX = w * 0.08f;
            float padY = h * 0.16f;
            RectF outer = new RectF(b.left + padX, b.top + padY, b.right - padX, b.bottom - padY);
            canvas.drawRoundRect(outer, w * 0.10f, h * 0.10f, stroke);
            RectF inner = new RectF(
                    outer.left + outer.width() * 0.45f,
                    outer.top + outer.height() * 0.42f,
                    outer.right - outer.width() * 0.12f,
                    outer.bottom - outer.height() * 0.14f);
            canvas.drawRoundRect(inner, w * 0.06f, h * 0.06f, fill);
        }

        @Override
        public void setAlpha(int alpha) {
            stroke.setAlpha(alpha);
            fill.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            stroke.setColorFilter(colorFilter);
            fill.setColorFilter(colorFilter);
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
