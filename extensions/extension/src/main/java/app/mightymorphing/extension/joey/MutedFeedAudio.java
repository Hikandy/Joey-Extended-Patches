package app.mightymorphing.extension.joey;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.view.View;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Skips audio track selection (and therefore DASH/HLS audio segment downloads & decoding)
 * for muted inline feed videos when the opt-in setting {@code skip_muted_feed_audio} is enabled.
 *
 * <p>Strictly scoped to Joey's five inline feed activities ({@code HomeActivity},
 * {@code SubredditActivity}, {@code SearchActivity}, {@code UserProfileActivity},
 * {@code MultiredditActivity}). Fullscreen viewers ({@code PhotoViewer}, {@code BaseAlbumActivity})
 * are never touched so users always get instant sound there.
 *
 * <p>All hooks attach directly to Joey's {@code ab.c} ExoPlayer controller callbacks:
 * {@code k1} (initial track selector config), {@code o1} (volume/mute/unmute), {@code e1} (reset/reuse),
 * {@code h1} (prepare/activate), and {@code i1} (release). Zero polling loops.
 */
public final class MutedFeedAudio {
    private static final String PREFS_NAME = "mighty_morphing";
    private static final String KEY_ENABLED = "skip_muted_feed_audio";
    private static final boolean DEFAULT_ENABLED = false;

    /** ExoPlayer C.TRACK_TYPE_AUDIO = 1. */
    static final int TRACK_TYPE_AUDIO = 1;

    private static final int MAX_CONTEXT_UNWRAP_DEPTH = 16;

    private static final Set<String> FEED_ACTIVITIES = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "o.o.joey.Activities.HomeActivity",
                    "o.o.joey.Activities.SubredditActivity",
                    "o.o.joey.Activities.SearchActivity",
                    "o.o.joey.Activities.UserProfileActivity",
                    "o.o.joey.Activities.MultiredditActivity"
            ))
    );

    private static final Set<String> VIEWER_ACTIVITIES = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "o.o.joey.Activities.PhotoViewer",
                    "o.o.joey.Activities.BaseAlbumActivity"
            ))
    );

    private static volatile Boolean sEnabled;
    private static volatile boolean sPrefsWatched;
    private static volatile WeakReference<Context> sAppContext;

    private static final SharedPreferences.OnSharedPreferenceChangeListener PREFS_WATCH =
            (sp, key) -> {
                if (key == null || KEY_ENABLED.equals(key)) {
                    sEnabled = null;
                }
            };

    /** Tracks DefaultTrackSelector instances where we disabled TRACK_TYPE_AUDIO. */
    private static final Map<Object, Boolean> DISABLED_SELECTORS = new WeakHashMap<>();

    /** Per-class cached reflection handles (typically 1 entry each in production). */
    private static final Map<Class<?>, ControllerHandles> CONTROLLER_CACHE = new WeakHashMap<>();
    private static final Map<Class<?>, SelectorHandles> SELECTOR_CACHE = new WeakHashMap<>();
    private static final Map<Class<?>, Method> PLAYER_VOLUME_CACHE = new WeakHashMap<>();

    private static volatile boolean sPrefsHelperAttempted;
    private static volatile PrefsHandles sPrefsHandles;

    private MutedFeedAudio() {
    }

    // -------------------------------------------------------------------------
    // Settings API (default OFF)
    // -------------------------------------------------------------------------

    public static boolean isEnabled() {
        Boolean cached = sEnabled;
        if (cached != null) {
            return cached;
        }
        try {
            WeakReference<Context> ref = sAppContext;
            Context ctx = ref != null ? ref.get() : null;
            if (ctx != null) {
                return isEnabled(ctx);
            }
        } catch (Throwable ignored) {
        }
        return DEFAULT_ENABLED;
    }

    public static boolean isEnabled(Context context) {
        if (context == null) {
            return isEnabled();
        }
        try {
            Context app = appContext(context);
            ensurePrefsListener(app);
            Boolean cached = sEnabled;
            if (cached != null) {
                return cached;
            }
            SharedPreferences sp = prefs(app);
            boolean val = sp != null && sp.getBoolean(KEY_ENABLED, DEFAULT_ENABLED);
            sEnabled = val;
            return val;
        } catch (Throwable ignored) {
            return DEFAULT_ENABLED;
        }
    }

    public static void setEnabled(Context context, boolean enabled) {
        sEnabled = enabled;
        if (context == null) {
            return;
        }
        try {
            Context app = appContext(context);
            ensurePrefsListener(app);
            SharedPreferences sp = prefs(app);
            if (sp != null) {
                sp.edit().putBoolean(KEY_ENABLED, enabled).apply();
            }
        } catch (Throwable ignored) {
        }
    }

    private static Context appContext(Context context) {
        Context app = context.getApplicationContext();
        return app != null ? app : context;
    }

    private static SharedPreferences prefs(Context app) {
        return app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private static void ensurePrefsListener(Context app) {
        if (sPrefsWatched) {
            return;
        }
        synchronized (MutedFeedAudio.class) {
            if (sPrefsWatched) {
                return;
            }
            sAppContext = new WeakReference<>(app);
            SharedPreferences sp = prefs(app);
            if (sp != null) {
                sp.registerOnSharedPreferenceChangeListener(PREFS_WATCH);
                sPrefsWatched = true;
            }
        }
    }

    // -------------------------------------------------------------------------
    // DEX Hook Entrypoints (called from MutedFeedAudioPatch.kt)
    // -------------------------------------------------------------------------

    /**
     * Hooked right after {@code DefaultTrackSelector.d0(Builder)} in {@code Lab/c;.k1(DefaultTrackSelector)}.
     * At this point during initial {@code Y0()}, {@code Lab/c;.j} is still null so we also consult
     * Joey's mute prefs ({@code mb.k.h()} / {@code mb.k.C()} / {@code Lab/c;.x0}) to avoid fetching
     * the very first audio segment when starting muted in a feed activity.
     */
    public static void onTrackSelectorConfigured(Object controller, Object trackSelector) {
        try {
            if (controller == null || trackSelector == null) {
                return;
            }
            Context ctx = getControllerContext(controller);
            boolean shouldDisable = isEnabled(ctx)
                    && isFeedActivity(ctx)
                    && isStartingOrCurrentMuted(controller);
            applyAudioDisabled(trackSelector, shouldDisable);
        } catch (Throwable ignored) {
        }
    }

    /**
     * Hooked at the start of {@code Lab/c;.o1(F)}, the sole caller of {@code SimpleExoPlayer.A0(F)}
     * (setVolume) in the entire Joey APK. Re-enables audio immediately on unmute before setVolume runs.
     */
    public static void onVolumeChanged(Object controller, float volume) {
        try {
            if (controller == null) {
                return;
            }
            Object selector = getTrackSelector(controller);
            if (selector == null) {
                return;
            }
            if (volume > 0.0f) {
                // Instant unmute: re-enable audio track selection before SimpleExoPlayer.A0(volume).
                applyAudioDisabled(selector, false);
                return;
            }
            if (volume <= 0.0f) {
                Context ctx = getControllerContext(controller);
                boolean shouldDisable = isEnabled(ctx) && isFeedActivity(ctx);
                applyAudioDisabled(selector, shouldDisable);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Hooked at the start of {@code Lab/c;.e1(ZLandroid/net/Uri;Z)} when a controller is reset/reused.
     * Reconciles any existing {@code DefaultTrackSelector} so audio can never remain stuck disabled
     * when a controller is recycled for unmuted or non-feed/fullscreen playback.
     */
    public static void onReset(Object controller) {
        try {
            reconcileController(controller);
        } catch (Throwable ignored) {
        }
    }

    /**
     * Hooked at the start of {@code Lab/c;.h1()} when a controller becomes active to play.
     * Catches reused controllers (where {@code Y0()} skips {@code k1()}) and setting toggles.
     */
    public static void onPrepare(Object controller) {
        try {
            reconcileController(controller);
        } catch (Throwable ignored) {
        }
    }

    /**
     * Hooked at the start of {@code Lab/c;.i1()} when releasing ExoPlayer.
     * Clears tracking state for the controller's {@code DefaultTrackSelector}.
     */
    public static void onRelease(Object controller) {
        try {
            if (controller == null) {
                return;
            }
            Object selector = getTrackSelector(controller);
            if (selector != null) {
                synchronized (DISABLED_SELECTORS) {
                    DISABLED_SELECTORS.remove(selector);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    // -------------------------------------------------------------------------
    // Core reconciliation & scoping logic
    // -------------------------------------------------------------------------

    private static void reconcileController(Object controller) {
        if (controller == null) {
            return;
        }
        Object selector = getTrackSelector(controller);
        if (selector == null) {
            return;
        }
        Context ctx = getControllerContext(controller);
        boolean shouldDisable = isEnabled(ctx)
                && isFeedActivity(ctx)
                && isStartingOrCurrentMuted(controller);
        applyAudioDisabled(selector, shouldDisable);
    }

    static boolean isFeedActivity(Context context) {
        String className = resolveActivityClassName(context);
        return isFeedActivityClassName(className);
    }

    static boolean isFeedActivityClassName(String className) {
        if (className == null) {
            return false;
        }
        if (VIEWER_ACTIVITIES.contains(className)) {
            return false;
        }
        return FEED_ACTIVITIES.contains(className);
    }

    static String resolveActivityClassName(Context context) {
        Context current = context;
        for (int i = 0; i < MAX_CONTEXT_UNWRAP_DEPTH && current != null; i++) {
            if (current instanceof Activity) {
                return current.getClass().getName();
            }
            if (current instanceof ContextWrapper) {
                Context next = ((ContextWrapper) current).getBaseContext();
                if (next == current) {
                    break;
                }
                current = next;
            } else {
                break;
            }
        }
        return null;
    }

    /**
     * Applies audio track-type disable/enable via ExoPlayer's obfuscated
     * {@code DefaultTrackSelector.D().D0(TRACK_TYPE_AUDIO, disabled)} + {@code d0(builder)}.
     *
     * <p>Idempotent: only calls into {@code DefaultTrackSelector} on actual state transitions.
     *
     * @return {@code true} if {@code DefaultTrackSelector} parameters were updated
     */
    static boolean applyAudioDisabled(Object trackSelector, boolean disabled) {
        if (trackSelector == null) {
            return false;
        }
        boolean currentlyDisabled;
        synchronized (DISABLED_SELECTORS) {
            currentlyDisabled = Boolean.TRUE.equals(DISABLED_SELECTORS.get(trackSelector));
        }
        if (currentlyDisabled == disabled) {
            return false;
        }
        try {
            SelectorHandles handles = getSelectorHandles(trackSelector.getClass());
            if (handles == null) {
                return false;
            }
            Object builder = handles.buildUpon.invoke(trackSelector);
            if (builder == null) {
                return false;
            }
            Object updated = handles.setTrackTypeDisabled.invoke(builder, TRACK_TYPE_AUDIO, disabled);
            Object finalBuilder = updated != null ? updated : builder;
            handles.setParameters.invoke(trackSelector, finalBuilder);
            synchronized (DISABLED_SELECTORS) {
                if (disabled) {
                    DISABLED_SELECTORS.put(trackSelector, Boolean.TRUE);
                } else {
                    DISABLED_SELECTORS.remove(trackSelector);
                }
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static boolean isSelectorDisabled(Object trackSelector) {
        if (trackSelector == null) {
            return false;
        }
        synchronized (DISABLED_SELECTORS) {
            return Boolean.TRUE.equals(DISABLED_SELECTORS.get(trackSelector));
        }
    }

    // -------------------------------------------------------------------------
    // Reflection helpers (cached once per class)
    // -------------------------------------------------------------------------

    private static Context getControllerContext(Object controller) {
        ControllerHandles h = getControllerHandles(controller.getClass());
        if (h == null) {
            return null;
        }
        try {
            Object primary = h.playerView != null ? h.playerView.get(controller) : null;
            if (primary instanceof View) {
                Context ctx = ((View) primary).getContext();
                if (ctx != null) {
                    return ctx;
                }
            }
            Object fallback = h.rootView != null ? h.rootView.get(controller) : null;
            if (fallback instanceof View) {
                return ((View) fallback).getContext();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Object getTrackSelector(Object controller) {
        ControllerHandles h = getControllerHandles(controller.getClass());
        if (h == null || h.trackSelector == null) {
            return null;
        }
        try {
            return h.trackSelector.get(controller);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isStartingOrCurrentMuted(Object controller) {
        ControllerHandles h = getControllerHandles(controller.getClass());
        if (h == null) {
            return false;
        }
        try {
            Object player = h.player != null ? h.player.get(controller) : null;
            if (player != null) {
                Method getVolume = getPlayerVolumeMethod(player.getClass());
                if (getVolume != null) {
                    Object val = getVolume.invoke(player);
                    if (val instanceof Float) {
                        float vol = (Float) val;
                        // NaN <= 0.0f is false (fail-safe: keep audio enabled if volume unknown).
                        return vol <= 0.0f;
                    }
                }
                return false;
            }
            // Initial creation inside Lab/c;.Y0(): player (j) is still null.
            // Mirror Y0() lines 0059..0076 exactly:
            //   if (mb.k.e().h())  -> volume = Lab/c;.x0 (GLOBAL_MUTE_UNMUTE)
            //   else if (mb.k.e().C()) -> volume = 0f    (VIDEO_START_MUTE)
            //   else -> default ExoPlayer volume 1f (unmuted)
            PrefsHandles ph = getPrefsHandles();
            if (ph == null) {
                return false;
            }
            Object prefsSingleton = ph.getInstance.invoke(null);
            if (prefsSingleton == null) {
                return false;
            }
            boolean globalMuteUnmute = Boolean.TRUE.equals(ph.isGlobalMute.invoke(prefsSingleton));
            if (globalMuteUnmute) {
                if (h.globalVolume == null) {
                    return false;
                }
                float savedVolume = h.globalVolume.getFloat(null);
                return savedVolume <= 0.0f;
            }
            return Boolean.TRUE.equals(ph.isStartMute.invoke(prefsSingleton));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static ControllerHandles getControllerHandles(Class<?> cls) {
        synchronized (CONTROLLER_CACHE) {
            if (CONTROLLER_CACHE.containsKey(cls)) {
                return CONTROLLER_CACHE.get(cls);
            }
        }
        ControllerHandles handles = null;
        try {
            Field r = findDeclaredField(cls, "r");
            Field j = findDeclaredField(cls, "j");
            Field i = findDeclaredField(cls, "i");
            Field n = findDeclaredField(cls, "N");
            Field x0 = findDeclaredField(cls, "x0");
            handles = new ControllerHandles(r, j, i, n, x0);
        } catch (Throwable ignored) {
        }
        synchronized (CONTROLLER_CACHE) {
            CONTROLLER_CACHE.put(cls, handles);
        }
        return handles;
    }

    private static SelectorHandles getSelectorHandles(Class<?> cls) {
        synchronized (SELECTOR_CACHE) {
            if (SELECTOR_CACHE.containsKey(cls)) {
                return SELECTOR_CACHE.get(cls);
            }
        }
        SelectorHandles handles = null;
        try {
            // Verified in classes2.dex:
            //   DefaultTrackSelector.D() -> DefaultTrackSelector$Parameters$Builder
            //   DefaultTrackSelector$Parameters$Builder.D0(int trackType, boolean disabled) -> Builder
            //   DefaultTrackSelector.d0(DefaultTrackSelector$Parameters$Builder) -> void
            Method buildUpon = cls.getMethod("D");
            Class<?> builderClass = buildUpon.getReturnType();
            Method setTrackTypeDisabled = builderClass.getMethod("D0", int.class, boolean.class);
            Method setParameters = cls.getMethod("d0", builderClass);
            handles = new SelectorHandles(buildUpon, setTrackTypeDisabled, setParameters);
        } catch (Throwable ignored) {
        }
        synchronized (SELECTOR_CACHE) {
            SELECTOR_CACHE.put(cls, handles);
        }
        return handles;
    }

    private static Method getPlayerVolumeMethod(Class<?> cls) {
        synchronized (PLAYER_VOLUME_CACHE) {
            if (PLAYER_VOLUME_CACHE.containsKey(cls)) {
                return PLAYER_VOLUME_CACHE.get(cls);
            }
        }
        Method m = null;
        try {
            // Verified in classes4.dex: SimpleExoPlayer.x0() -> float (getVolume).
            m = cls.getMethod("x0");
        } catch (Throwable ignored) {
        }
        synchronized (PLAYER_VOLUME_CACHE) {
            PLAYER_VOLUME_CACHE.put(cls, m);
        }
        return m;
    }

    private static PrefsHandles getPrefsHandles() {
        if (sPrefsHelperAttempted) {
            return sPrefsHandles;
        }
        synchronized (MutedFeedAudio.class) {
            if (sPrefsHelperAttempted) {
                return sPrefsHandles;
            }
            try {
                // Verified in classes3.dex: mb.k.e() singleton, h()=GLOBAL_MUTE_UNMUTE, C()=VIDEO_START_MUTE.
                Class<?> prefsClass = Class.forName("mb.k");
                Method getInstance = prefsClass.getMethod("e");
                Method isGlobalMute = prefsClass.getMethod("h");
                Method isStartMute = prefsClass.getMethod("C");
                sPrefsHandles = new PrefsHandles(getInstance, isGlobalMute, isStartMute);
            } catch (Throwable ignored) {
                sPrefsHandles = null;
            }
            sPrefsHelperAttempted = true;
            return sPrefsHandles;
        }
    }

    private static Field findDeclaredField(Class<?> cls, String name) {
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
            }
        }
        return null;
    }

    private static final class ControllerHandles {
        final Field trackSelector;
        final Field player;
        final Field playerView;
        final Field rootView;
        final Field globalVolume;

        ControllerHandles(Field trackSelector, Field player, Field playerView,
                          Field rootView, Field globalVolume) {
            this.trackSelector = trackSelector;
            this.player = player;
            this.playerView = playerView;
            this.rootView = rootView;
            this.globalVolume = globalVolume;
        }
    }

    private static final class SelectorHandles {
        final Method buildUpon;
        final Method setTrackTypeDisabled;
        final Method setParameters;

        SelectorHandles(Method buildUpon, Method setTrackTypeDisabled, Method setParameters) {
            this.buildUpon = buildUpon;
            this.setTrackTypeDisabled = setTrackTypeDisabled;
            this.setParameters = setParameters;
        }
    }

    private static final class PrefsHandles {
        final Method getInstance;
        final Method isGlobalMute;
        final Method isStartMute;

        PrefsHandles(Method getInstance, Method isGlobalMute, Method isStartMute) {
            this.getInstance = getInstance;
            this.isGlobalMute = isGlobalMute;
            this.isStartMute = isStartMute;
        }
    }

    /** Test-only helper to clear cached pref/selector state between host JVM unit tests. */
    static void resetForTest() {
        synchronized (MutedFeedAudio.class) {
            sEnabled = null;
            sPrefsWatched = false;
            sAppContext = null;
            sPrefsHelperAttempted = false;
            sPrefsHandles = null;
        }
        synchronized (DISABLED_SELECTORS) {
            DISABLED_SELECTORS.clear();
        }
        synchronized (CONTROLLER_CACHE) {
            CONTROLLER_CACHE.clear();
        }
        synchronized (SELECTOR_CACHE) {
            SELECTOR_CACHE.clear();
        }
        synchronized (PLAYER_VOLUME_CACHE) {
            PLAYER_VOLUME_CACHE.clear();
        }
    }
}
