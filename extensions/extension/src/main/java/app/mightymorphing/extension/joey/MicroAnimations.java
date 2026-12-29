package app.mightymorphing.extension.joey;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.animation.Interpolator;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.util.WeakHashMap;

/**
 * Lightweight, GPU/RenderThread-only micro-animations for Joey:
 * - #4 Odometer / rolling vote counter on actual user vote clicks (`anim_vote_roll`, default true)
 * - #6a Spring entrance for Morphe dialogs & crisp tap pulse for comment jump FABs (`anim_spring_ui`, default true)
 *
 * Battery & motion safety:
 * - Zero polling timers or background threads.
 * - Pure ViewPropertyAnimator (GPU/RenderThread) property updates.
 * - Respects Settings.Global.ANIMATOR_DURATION_SCALE > 0f and !PowerManager.isPowerSaveMode().
 * - Cancels animators and resets transforms cleanly on detach or re-trigger.
 * - Zero reflection; WeakReferences / WeakHashMaps only; all entrypoints wrapped in try/catch (Throwable).
 */
public final class MicroAnimations {
    public static final String PREFS_NAME = "mighty_morphing";
    public static final String KEY_VOTE_ROLL = "anim_vote_roll";
    public static final String KEY_SPRING_UI = "anim_spring_ui";
    public static final boolean DEFAULT_VOTE_ROLL = true;
    public static final boolean DEFAULT_SPRING_UI = true;

    public static final float VOTE_ROLL_OFFSET_DP = 10f;
    public static final long VOTE_ROLL_DURATION_MS = 160L;
    public static final float VOTE_ROLL_START_ALPHA = 0.25f;

    public static final float DIALOG_ENTER_OFFSET_DP = 18f;
    public static final float DIALOG_ENTER_START_SCALE = 0.94f;
    public static final long DIALOG_ENTER_DURATION_MS = 220L;

    public static final float FAB_PRESS_SCALE = 0.88f;
    public static final float FAB_UP_ROTATION_DEG = -10f;
    public static final float FAB_DOWN_ROTATION_DEG = 10f;
    public static final float FAB_SPIN_ROTATION_DEG = 24f;
    public static final float FAB_POP_ROTATION_DEG = 8f;
    public static final long FAB_PRESS_DURATION_MS = 55L;
    public static final long FAB_SPRING_DURATION_MS = 200L;

    private static final long PENDING_VOTE_TTL_MS = 2000L;

    // Spring overshoot curve parameters (critically-underdamped overshoot, settles cleanly to 1.0).
    static final float VOTE_OVERSHOOT_TENSION = 1.6f;
    static final float DIALOG_OVERSHOOT_TENSION = 1.25f;
    static final float FAB_OVERSHOOT_TENSION = 2.0f;

    private static final Interpolator VOTE_SPRING = new SpringOvershootInterpolator(VOTE_OVERSHOOT_TENSION);
    private static final Interpolator DIALOG_SPRING = new SpringOvershootInterpolator(DIALOG_OVERSHOOT_TENSION);
    private static final Interpolator FAB_SPRING = new SpringOvershootInterpolator(FAB_OVERSHOOT_TENSION);

    // Cached hot preference flags + strong ref to change listener so SharedPreferences doesn't GC it.
    private static volatile SharedPreferences sPrefs;
    private static SharedPreferences.OnSharedPreferenceChangeListener sPrefListener;
    private static volatile boolean sVoteRollEnabled = DEFAULT_VOTE_ROLL;
    private static volatile boolean sSpringUiEnabled = DEFAULT_SPRING_UI;

    // Pending post vote state captured immediately before Loa/f;.d updates the score TextView.
    private static final WeakHashMap<TextView, PendingVote> sPendingPostVotes = new WeakHashMap<>();

    // Per-view detach listeners so running animations & pre-draw hooks always cancel cleanly.
    private static final WeakHashMap<View, DetachCleanup> sDetachListeners = new WeakHashMap<>();

    private MicroAnimations() {
    }

    // -------------------------------------------------------------------------
    // Preferences
    // -------------------------------------------------------------------------

    private static SharedPreferences ensurePrefs(Context context) {
        SharedPreferences prefs = sPrefs;
        if (prefs != null || context == null) return prefs;
        synchronized (MicroAnimations.class) {
            if (sPrefs != null) return sPrefs;
            Context app = context.getApplicationContext();
            if (app == null) app = context;
            prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            sVoteRollEnabled = prefs.getBoolean(KEY_VOTE_ROLL, DEFAULT_VOTE_ROLL);
            sSpringUiEnabled = prefs.getBoolean(KEY_SPRING_UI, DEFAULT_SPRING_UI);
            SharedPreferences.OnSharedPreferenceChangeListener listener =
                    (sp, key) -> {
                        if (key == null || KEY_VOTE_ROLL.equals(key)) {
                            sVoteRollEnabled = sp.getBoolean(KEY_VOTE_ROLL, DEFAULT_VOTE_ROLL);
                        }
                        if (key == null || KEY_SPRING_UI.equals(key)) {
                            sSpringUiEnabled = sp.getBoolean(KEY_SPRING_UI, DEFAULT_SPRING_UI);
                        }
                    };
            sPrefListener = listener;
            prefs.registerOnSharedPreferenceChangeListener(listener);
            sPrefs = prefs;
            return prefs;
        }
    }

    public static boolean isVoteRollEnabled(Context context) {
        try {
            if (sPrefs == null && context != null) ensurePrefs(context);
            return sVoteRollEnabled;
        } catch (Throwable t) {
            return DEFAULT_VOTE_ROLL;
        }
    }

    public static void setVoteRollEnabled(Context context, boolean enabled) {
        try {
            sVoteRollEnabled = enabled;
            SharedPreferences prefs = ensurePrefs(context);
            if (prefs != null) {
                prefs.edit().putBoolean(KEY_VOTE_ROLL, enabled).apply();
            }
        } catch (Throwable ignored) {
        }
    }

    public static boolean isSpringUiEnabled(Context context) {
        try {
            if (sPrefs == null && context != null) ensurePrefs(context);
            return sSpringUiEnabled;
        } catch (Throwable t) {
            return DEFAULT_SPRING_UI;
        }
    }

    public static void setSpringUiEnabled(Context context, boolean enabled) {
        try {
            sSpringUiEnabled = enabled;
            SharedPreferences prefs = ensurePrefs(context);
            if (prefs != null) {
                prefs.edit().putBoolean(KEY_SPRING_UI, enabled).apply();
            }
        } catch (Throwable ignored) {
        }
    }

    // -------------------------------------------------------------------------
    // Motion & battery gate
    // -------------------------------------------------------------------------

    private static boolean canAnimate(Context context) {
        if (context == null) return false;
        try {
            if (Settings.Global.getFloat(
                    context.getContentResolver(),
                    Settings.Global.ANIMATOR_DURATION_SCALE,
                    1f) <= 0f) {
                return false;
            }
        } catch (Throwable ignored) {
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
                if (pm != null && pm.isPowerSaveMode()) {
                    return false;
                }
            }
        } catch (Throwable ignored) {
        }
        return true;
    }

    // -------------------------------------------------------------------------
    // #4 Odometer / Rolling Vote Counter
    // -------------------------------------------------------------------------

    /**
     * Called inside Loa/f;->b (downvote) and Loa/f;->c (upvote) right after reading
     * the previous VoteDirection, before Loa/f;.d updates the score TextView.
     */
    public static void onPostVoteBefore(TextView scoreView, Object oldVote) {
        try {
            if (scoreView == null) return;
            Context ctx = scoreView.getContext();
            if (!isVoteRollEnabled(ctx)) return;
            CharSequence oldText = scoreView.getText();
            String oldVoteName = enumName(oldVote);
            synchronized (sPendingPostVotes) {
                sPendingPostVotes.put(scoreView, new PendingVote(oldText, oldVoteName, SystemClock.uptimeMillis()));
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Called inside Loa/f;->b (isUpvoteButton=false) and Loa/f;->c (isUpvoteButton=true)
     * immediately after Loa/f;.d updates the score TextView.
     */
    public static void onPostVoteAfter(TextView scoreView, Object oldVote, boolean isUpvoteButton) {
        try {
            if (scoreView == null) return;
            PendingVote pending;
            synchronized (sPendingPostVotes) {
                pending = sPendingPostVotes.remove(scoreView);
            }
            Context ctx = scoreView.getContext();
            if (!isVoteRollEnabled(ctx) || !canAnimate(ctx)) return;

            String oldVoteName = pending != null ? pending.oldVoteName : enumName(oldVote);
            CharSequence oldText = (pending != null && (SystemClock.uptimeMillis() - pending.timeMs) <= PENDING_VOTE_TTL_MS)
                    ? pending.oldText
                    : null;
            CharSequence newText = scoreView.getText();
            int voteDelta = computeVoteTransitionDelta(oldVoteName, isUpvoteButton);
            int dir = resolvePostVoteRollDirection(oldText, newText, voteDelta);
            if (dir != 0) {
                rollScoreView(scoreView, dir);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Called inside Ln9/k;->T (upvote, isUpvoteButton=true) and Ln9/k;->H (downvote,
     * isUpvoteButton=false) after Joey verifies the comment is votable and before
     * toggling vote state. Only runs on real user vote actions, never on scroll rebinds.
     */
    public static void onCommentVote(TextView scoreView, Object oldVote, boolean isUpvoteButton) {
        try {
            if (scoreView == null) return;
            Context ctx = scoreView.getContext();
            if (!isVoteRollEnabled(ctx) || !canAnimate(ctx)) return;

            // Comment header TextView (Ln9/h;.s) contains score + timestamp (e.g. "42 points • 2h"
            // or "• • 2h" when hidden). Skip rolling if the score appears hidden.
            CharSequence headerText = scoreView.getText();
            if (isCommentScoreHidden(headerText)) return;

            int voteDelta = computeVoteTransitionDelta(enumName(oldVote), isUpvoteButton);
            int dir = resolveVoteDirection(voteDelta);
            if (dir != 0) {
                rollScoreView(scoreView, dir);
            }
        } catch (Throwable ignored) {
        }
    }

    /** Pure GPU slide + fade + spring overshoot for a score TextView. */
    static void rollScoreView(TextView view, int direction) {
        if (view == null || direction == 0) return;
        float density = view.getResources().getDisplayMetrics().density;
        float offsetPx = VOTE_ROLL_OFFSET_DP * density;
        // Upvote (dir > 0): enter from below (+10dp -> 0).
        // Downvote (dir < 0): enter from above (-10dp -> 0) + subtle tick haptic.
        float startY = direction > 0 ? offsetPx : -offsetPx;

        cancelAndReset(view);
        ensureDetachCleanup(view);

        if (direction < 0) {
            try {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            } catch (Throwable ignored) {
            }
        }

        view.setTranslationY(startY);
        view.setAlpha(VOTE_ROLL_START_ALPHA);
        view.animate()
                .translationY(0f)
                .alpha(1f)
                .setStartDelay(0L)
                .setDuration(VOTE_ROLL_DURATION_MS)
                .setInterpolator(VOTE_SPRING)
                .withEndAction(() -> detachCleanup(view))
                .start();
    }

    // -------------------------------------------------------------------------
    // #6a Material 3 Spring Dialogs & Comment Jump FABs
    // -------------------------------------------------------------------------

    /**
     * Clean 1-line entrance hook for MorpheDialog.show(...).
     * Slides content up 18dp -> 0, scales 0.94 -> 1.0, fades alpha 0 -> 1 with a subtle
     * spring overshoot (~220 ms) on first pre-draw so pivot is centered with zero flash.
     */
    public static void animateDialogIn(AlertDialog dialog, View content) {
        try {
            View target = content;
            if (target == null && dialog != null) {
                Window window = dialog.getWindow();
                if (window != null) target = window.getDecorView();
            }
            if (target == null) return;
            Context ctx = target.getContext();
            if (!isSpringUiEnabled(ctx) || !canAnimate(ctx)) return;

            float density = target.getResources().getDisplayMetrics().density;
            float startY = DIALOG_ENTER_OFFSET_DP * density;

            cancelAndReset(target);
            target.setTranslationY(startY);
            target.setScaleX(DIALOG_ENTER_START_SCALE);
            target.setScaleY(DIALOG_ENTER_START_SCALE);
            target.setAlpha(0f);

            final View animTarget = target;
            WeakReference<View> ref = new WeakReference<>(animTarget);
            ViewTreeObserver.OnPreDrawListener[] holder = new ViewTreeObserver.OnPreDrawListener[1];
            ViewTreeObserver.OnPreDrawListener preDraw = () -> {
                View v = ref.get();
                if (v == null) return true;
                try {
                    if (holder[0] != null && v.getViewTreeObserver().isAlive()) {
                        v.getViewTreeObserver().removeOnPreDrawListener(holder[0]);
                    }
                    holder[0] = null;
                    if (!isSpringUiEnabled(v.getContext()) || !canAnimate(v.getContext())) {
                        resetViewProperties(v);
                        detachCleanup(v);
                        return true;
                    }
                    if (v.getWidth() > 0 && v.getHeight() > 0) {
                        v.setPivotX(v.getWidth() * 0.5f);
                        v.setPivotY(v.getHeight() * 0.5f);
                    }
                    v.animate()
                            .translationY(0f)
                            .scaleX(1f)
                            .scaleY(1f)
                            .alpha(1f)
                            .setStartDelay(0L)
                            .setDuration(DIALOG_ENTER_DURATION_MS)
                            .setInterpolator(DIALOG_SPRING)
                            .withEndAction(() -> detachCleanup(v))
                            .start();
                } catch (Throwable t) {
                    resetViewProperties(v);
                    detachCleanup(v);
                }
                return true;
            };
            holder[0] = preDraw;

            DetachCleanup cleanup = ensureDetachCleanup(animTarget);
            cleanup.setPreDrawListener(preDraw);
            ViewTreeObserver vto = animTarget.getViewTreeObserver();
            if (vto != null && vto.isAlive()) {
                vto.addOnPreDrawListener(preDraw);
            } else {
                // Fallback if VTO is unavailable: animate immediately.
                animTarget.animate()
                        .translationY(0f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .alpha(1f)
                        .setStartDelay(0L)
                        .setDuration(DIALOG_ENTER_DURATION_MS)
                        .setInterpolator(DIALOG_SPRING)
                        .withEndAction(() -> detachCleanup(animTarget))
                        .start();
            }
        } catch (Throwable ignored) {
            if (content != null) resetViewProperties(content);
        }
    }

    /** Jump-to-previous parent comment FAB (Lja/h$o;->a). */
    public static void pulseFabUp(View view) {
        pulseFab(view, FAB_UP_ROTATION_DEG);
    }

    /** Jump-to-next parent comment FAB (Lja/h$p;->a). */
    public static void pulseFabDown(View view) {
        pulseFab(view, FAB_DOWN_ROTATION_DEG);
    }

    /** Comment navigator compass button (Lja/h$r;->a). */
    public static void pulseFabSpin(View view) {
        pulseFab(view, FAB_SPIN_ROTATION_DEG);
    }

    /** Comment screen reply FAB (Lja/h$e;->a). */
    public static void pulseFabPop(View view) {
        pulseFab(view, FAB_POP_ROTATION_DEG);
    }

    private static void pulseFab(View view, float peakRotationDeg) {
        try {
            if (view == null) return;
            Context ctx = view.getContext();
            if (!isSpringUiEnabled(ctx) || !canAnimate(ctx)) return;

            cancelAndReset(view);
            ensureDetachCleanup(view);

            WeakReference<View> ref = new WeakReference<>(view);
            view.animate()
                    .scaleX(FAB_PRESS_SCALE)
                    .scaleY(FAB_PRESS_SCALE)
                    .rotation(peakRotationDeg)
                    .setStartDelay(0L)
                    .setDuration(FAB_PRESS_DURATION_MS)
                    .setInterpolator(null)
                    .withEndAction(() -> {
                        View v = ref.get();
                        if (v == null || !v.isAttachedToWindow()) {
                            if (v != null) {
                                resetViewProperties(v);
                                detachCleanup(v);
                            }
                            return;
                        }
                        v.animate()
                                .scaleX(1f)
                                .scaleY(1f)
                                .rotation(0f)
                                .setStartDelay(0L)
                                .setDuration(FAB_SPRING_DURATION_MS)
                                .setInterpolator(FAB_SPRING)
                                .withEndAction(() -> detachCleanup(v))
                                .start();
                    })
                    .start();
        } catch (Throwable ignored) {
        }
    }

    // -------------------------------------------------------------------------
    // Cleanup helpers
    // -------------------------------------------------------------------------

    private static void cancelAndReset(View view) {
        try {
            view.animate().cancel();
            DetachCleanup existing;
            synchronized (sDetachListeners) {
                existing = sDetachListeners.get(view);
            }
            if (existing != null) {
                existing.removePreDraw(view);
            }
            resetViewProperties(view);
        } catch (Throwable ignored) {
        }
    }

    private static void resetViewProperties(View view) {
        if (view == null) return;
        try {
            view.setTranslationY(0f);
            view.setScaleX(1f);
            view.setScaleY(1f);
            view.setRotation(0f);
            view.setAlpha(1f);
        } catch (Throwable ignored) {
        }
    }

    private static DetachCleanup ensureDetachCleanup(View view) {
        synchronized (sDetachListeners) {
            DetachCleanup existing = sDetachListeners.get(view);
            if (existing != null) return existing;
            DetachCleanup cleanup = new DetachCleanup();
            sDetachListeners.put(view, cleanup);
            view.addOnAttachStateChangeListener(cleanup);
            return cleanup;
        }
    }

    private static void detachCleanup(View view) {
        if (view == null) return;
        DetachCleanup cleanup;
        synchronized (sDetachListeners) {
            cleanup = sDetachListeners.remove(view);
        }
        if (cleanup != null) {
            cleanup.removePreDraw(view);
            try {
                view.removeOnAttachStateChangeListener(cleanup);
            } catch (Throwable ignored) {
            }
        }
    }

    private static String enumName(Object value) {
        if (value instanceof Enum<?>) {
            return ((Enum<?>) value).name();
        }
        return null;
    }

    // -------------------------------------------------------------------------
    // Pure logic helpers (directly host-JVM unit-testable)
    // -------------------------------------------------------------------------

    /**
     * Maps a score delta to roll direction:
     * - scoreDelta > 0 -> +1 (slide up from below)
     * - scoreDelta < 0 -> -1 (slide down from above + CLOCK_TICK)
     * - scoreDelta == 0 -> 0 (no animation)
     */
    public static int resolveVoteDirection(int scoreDelta) {
        if (scoreDelta > 0) return 1;
        if (scoreDelta < 0) return -1;
        return 0;
    }

    /**
     * Computes logical vote delta from previous VoteDirection enum name and which button was tapped.
     * Matches Reddit/Joey toggle semantics:
     * - UPVOTE button: NO_VOTE -> +1, DOWNVOTE -> +2, UPVOTE (toggle off) -> -1
     * - DOWNVOTE button: NO_VOTE -> -1, UPVOTE -> -2, DOWNVOTE (toggle off) -> +1
     */
    public static int computeVoteTransitionDelta(String oldVoteName, boolean isUpvoteButton) {
        String old = oldVoteName == null ? "NO_VOTE" : oldVoteName;
        if (isUpvoteButton) {
            if ("UPVOTE".equals(old)) return -1;
            if ("DOWNVOTE".equals(old)) return 2;
            return 1;
        } else {
            if ("DOWNVOTE".equals(old)) return 1;
            if ("UPVOTE".equals(old)) return -2;
            return -1;
        }
    }

    /**
     * Returns true when a score text represents a hidden or non-numeric placeholder
     * (e.g. null, empty, "•", "·", "?", "hidden", "[score hidden]").
     */
    public static boolean isHiddenScore(CharSequence text) {
        if (text == null) return true;
        String s = text.toString().trim();
        if (s.isEmpty()) return true;
        if ("•".equals(s) || "·".equals(s) || "?".equals(s) || "-".equals(s) || "—".equals(s)) {
            return true;
        }
        String lower = s.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("hidden") || lower.equals("vote") || lower.equals("score")) {
            return true;
        }
        boolean hasDigit = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9') {
                hasDigit = true;
                break;
            }
        }
        return !hasDigit;
    }

    /**
     * Checks whether a comment metadata header line (e.g. "   12 • 2h", "   •   2h", "   1.2k   3h")
     * has a hidden score marker. Only treats standalone bullet/hidden tokens as hidden.
     */
    public static boolean isCommentScoreHidden(CharSequence headerText) {
        if (headerText == null) return false;
        String s = headerText.toString().trim();
        if (s.isEmpty()) return true;
        String lower = s.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("score hidden") || lower.contains("hidden")) {
            return true;
        }
        // Joey's Lzd/n;.N outputs "•" when score is hidden, typically prefixed by whitespace
        // right before the age token (e.g. "•   2h" or "123  •  2h"). If the first non-whitespace
        // token is a bullet placeholder, treat score as hidden.
        String[] tokens = s.split("\\s+");
        if (tokens.length > 0) {
            String first = tokens[0];
            if ("•".equals(first) || "·".equals(first) || "?".equals(first)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Parses exact ("42", "-3", "1,234") or abbreviated ("1.2k", "3.4m", "1b") Reddit score strings.
     * Returns null for hidden/invalid placeholders ("•", "", "hidden", etc.).
     */
    public static Double parseScoreValue(CharSequence text) {
        if (isHiddenScore(text)) return null;
        String s = text.toString().trim().replace(",", "").replace(" ", "");
        // Strip leading '+' if present.
        if (s.startsWith("+")) s = s.substring(1);
        if (s.isEmpty()) return null;

        double multiplier = 1.0;
        char last = s.charAt(s.length() - 1);
        if (last == 'k' || last == 'K') {
            multiplier = 1_000.0;
            s = s.substring(0, s.length() - 1);
        } else if (last == 'm' || last == 'M') {
            multiplier = 1_000_000.0;
            s = s.substring(0, s.length() - 1);
        } else if (last == 'b' || last == 'B') {
            multiplier = 1_000_000_000.0;
            s = s.substring(0, s.length() - 1);
        }
        if (s.isEmpty()) return null;
        try {
            double val = Double.parseDouble(s);
            if (Double.isNaN(val) || Double.isInfinite(val)) return null;
            return val * multiplier;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Returns true if the score string uses an abbreviation suffix (k/m/b).
     */
    public static boolean isAbbreviatedScore(CharSequence text) {
        if (text == null) return false;
        String s = text.toString().trim();
        if (s.length() < 2) return false;
        char last = s.charAt(s.length() - 1);
        return last == 'k' || last == 'K' || last == 'm' || last == 'M' || last == 'b' || last == 'B';
    }

    /**
     * Pure comparison between two displayed score strings.
     * - Returns +1 if after > before
     * - Returns -1 if after < before
     * - Returns 0 if equal, hidden, or unparseable (e.g. "1.2k" -> "1.2k", "•" -> "•", "" -> "5")
     */
    public static int detectVoteDirection(CharSequence before, CharSequence after) {
        Double b = parseScoreValue(before);
        Double a = parseScoreValue(after);
        if (b == null || a == null) return 0;
        double delta = a - b;
        if (delta > 0.0) return 1;
        if (delta < 0.0) return -1;
        return 0;
    }

    /**
     * Resolves post score roll direction after a confirmed user vote click:
     * - Hidden/unparseable new score -> 0 (never animate "•" or hidden scores)
     * - Exact integer before & after -> sign of (after - before)
     * - Abbreviated score (e.g. "1.2k" -> "1.2k") -> uses visible delta if changed, else voteDelta
     * - Missing old text -> falls back to voteDelta sign
     */
    public static int resolvePostVoteRollDirection(CharSequence before, CharSequence after, int voteDelta) {
        if (isHiddenScore(after)) return 0;
        Double a = parseScoreValue(after);
        if (a == null) return 0;
        Double b = parseScoreValue(before);
        if (b == null) {
            return resolveVoteDirection(voteDelta);
        }
        double delta = a - b;
        if (delta > 0.0) return 1;
        if (delta < 0.0) return -1;
        if (isAbbreviatedScore(after) || isAbbreviatedScore(before)) {
            return resolveVoteDirection(voteDelta);
        }
        return 0;
    }

    /**
     * Evaluates the cubic overshoot easing curve at normalized progress t in [0, 1].
     * Matches Android's OvershootInterpolator formula:
     *   u = t - 1; result = u * u * ((tension + 1) * u + tension) + 1
     * Exact at endpoints: f(0) = 0, f(1) = 1, overshoots smoothly > 1 for tension > 0.
     */
    public static float evaluateSpringOvershoot(float t, float tension) {
        if (t <= 0f) return 0f;
        if (t >= 1f) return 1f;
        float u = t - 1f;
        return u * u * ((tension + 1f) * u + tension) + 1f;
    }

    /** Pure-Java Interpolator wrapper for spring overshoot curves. */
    static final class SpringOvershootInterpolator implements Interpolator {
        private final float tension;

        SpringOvershootInterpolator(float tension) {
            this.tension = tension;
        }

        @Override
        public float getInterpolation(float input) {
            return evaluateSpringOvershoot(input, tension);
        }
    }

    private static final class PendingVote {
        final CharSequence oldText;
        final String oldVoteName;
        final long timeMs;

        PendingVote(CharSequence oldText, String oldVoteName, long timeMs) {
            this.oldText = oldText;
            this.oldVoteName = oldVoteName;
            this.timeMs = timeMs;
        }
    }

    private static final class DetachCleanup implements View.OnAttachStateChangeListener {
        private ViewTreeObserver.OnPreDrawListener preDraw;

        void setPreDrawListener(ViewTreeObserver.OnPreDrawListener listener) {
            this.preDraw = listener;
        }

        void removePreDraw(View view) {
            ViewTreeObserver.OnPreDrawListener listener = this.preDraw;
            this.preDraw = null;
            if (listener != null && view != null) {
                try {
                    ViewTreeObserver vto = view.getViewTreeObserver();
                    if (vto != null && vto.isAlive()) {
                        vto.removeOnPreDrawListener(listener);
                    }
                } catch (Throwable ignored) {
                }
            }
        }

        @Override
        public void onViewAttachedToWindow(View v) {
        }

        @Override
        public void onViewDetachedFromWindow(View v) {
            removePreDraw(v);
            try {
                v.animate().cancel();
            } catch (Throwable ignored) {
            }
            resetViewProperties(v);
            synchronized (sDetachListeners) {
                sDetachListeners.remove(v);
            }
            try {
                v.removeOnAttachStateChangeListener(this);
            } catch (Throwable ignored) {
            }
        }
    }
}
