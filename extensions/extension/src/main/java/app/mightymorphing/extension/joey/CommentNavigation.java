package app.mightymorphing.extension.joey;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.RelativeLayout;
import android.widget.TableLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.WeakHashMap;

/**
 * Apollo-style comment navigation features for Joey:
 * <ul>
 *   <li><b>Collapse to root</b> — menu tile in the comment bottom sheet (for nested comments)
 *       and long-press on the ancestor arrow icon collapses the entire enclosing top-level thread.</li>
 *   <li><b>Draggable floating jump button</b> — tap for next top-level comment, long-press for
 *       previous top-level comment, drag anywhere to reposition (saved across sessions).</li>
 * </ul>
 */
@SuppressWarnings("unused")
public final class CommentNavigation {
    private static final String PREFS = "mighty_morphing";
    static final String KEY_COLLAPSE_TO_ROOT = "collapse_to_root_enabled";
    static final String KEY_JUMP_BUTTON = "comment_jump_button_enabled";
    static final String KEY_INSTANT_TITLE_MEDIA_TAP = "instant_title_media_tap";
    static final String KEY_JUMP_X_RATIO = "comment_jump_btn_x";
    static final String KEY_JUMP_Y_RATIO = "comment_jump_btn_y";

    static final float DEFAULT_X_RATIO = 0.88f;
    static final float DEFAULT_Y_RATIO = 0.78f;

    private static final int TAG_JUMP_BTN = 0x4d4f0105;
    private static final int TABLE_ID = 0x7f0a0135;
    private static final int FALLBACK_COLLAPSE_ICON = 0x7f080345;
    private static final int COLLAPSE_THREAD_STR = 0x7f130160;
    private static final long LONG_PRESS_TIMEOUT_MS = 380L;

    private static volatile Boolean sCollapseEnabled;
    private static volatile Boolean sJumpEnabled;
    private static volatile Boolean sInstantTitleMediaTap;

    private static final WeakHashMap<Object, WeakReference<View>> JUMP_BUTTONS = new WeakHashMap<>();

    // Cached reflection handles
    private static volatile boolean sSheetFieldsDone;
    private static volatile Field sSheetN9kField;
    private static volatile Field sSheetN9gField;
    private static volatile Field sSheetCtxField;
    private static volatile Method sSheetColsMethod;
    private static volatile Method sTileRowMethod;
    private static volatile Method sTileCreateMethod;

    private static volatile boolean sN9kFieldsDone;
    private static volatile Field sN9kVhField;
    private static volatile Field sN9kItemField;
    private static volatile Field sN9kDataField;
    private static volatile Field sN9kRvField;
    private static volatile Field sN9hAncestorField;

    private static volatile boolean sCommentItemMethodsDone;
    private static volatile Method sItemNodeMethod;
    private static volatile Method sItemIsCollapsedMethod;
    private static volatile Method sItemToggleMethod;
    private static volatile Method sNodeDepthMethod;
    private static volatile Method sNodeParentMethod;

    private static volatile boolean sN9dMethodsDone;
    private static volatile Method sN9dIndexOfMethod;
    private static volatile Method sN9dCountMethod;
    private static volatile Method sN9dGetMethod;
    private static volatile Method sN9dJumpMethod;
    private static volatile Object sTopLevelEnum;

    private static volatile boolean sFragFieldsDone;
    private static volatile Field sFragDataField;
    private static volatile Field sFragRvField;
    private static volatile Field sFragLmField;
    private static volatile Method sFragGetViewMethod;
    private static volatile Method sFragGetActivityMethod;

    private static volatile boolean sPostTapReflectionDone;
    private static volatile Field sCardSubField;
    private static volatile Field sCardActivityField;
    private static volatile Field sCardScreenField;
    private static volatile Field sCardHolderField;
    private static volatile Field sCardLongClickField;
    private static volatile Field sCardPostClickField;
    private static volatile Field sCardMediaClickField;
    private static volatile Constructor<?> sInstantPostClickCtor;
    private static volatile Constructor<?> sInstantMediaClickCtor;
    private static volatile Field sHolderTitleField;
    private static volatile Field sHolderCommentsTextField;
    private static volatile Field sHolderCommentsIconField;
    private static volatile Method sIsCommentScreenMethod;
    private static volatile Method sIsSelfPostMethod;
    private static volatile Method sGesturePrefsGetMethod;
    private static volatile Method sGestureVoteEnabledMethod;
    private static volatile Method sDoubleTapHandlerMethod;

    private CommentNavigation() {
    }

    // ---- Pure Java helpers (JVM unit-tested) ----

    enum TouchAction {
        NONE,
        TAP,
        DRAG_END
    }

    /**
     * Pure Java touch state machine distinguishing tap, long-press, and drag.
     */
    static final class TouchState {
        float downX;
        float downY;
        boolean down;
        boolean dragging;
        boolean longPressed;

        void onDown(float x, float y) {
            downX = x;
            downY = y;
            down = true;
            dragging = false;
            longPressed = false;
        }

        boolean onMove(float x, float y, float touchSlopPx) {
            if (!down) return false;
            if (!dragging) {
                float dx = x - downX;
                float dy = y - downY;
                if (dx * dx + dy * dy > touchSlopPx * touchSlopPx) {
                    dragging = true;
                    return true;
                }
            }
            return false;
        }

        boolean onLongPressFired() {
            if (!down || dragging || longPressed) return false;
            longPressed = true;
            return true;
        }

        TouchAction onUp() {
            if (!down) return TouchAction.NONE;
            down = false;
            if (dragging) {
                dragging = false;
                return TouchAction.DRAG_END;
            }
            if (longPressed) {
                longPressed = false;
                return TouchAction.NONE;
            }
            return TouchAction.TAP;
        }

        void onCancel() {
            down = false;
            dragging = false;
            longPressed = false;
        }
    }

    static int[] computeClampedPosition(float ratioX, float ratioY,
                                        int hostW, int hostH, int btnSize,
                                        int padLeft, int padTop, int padRight, int padBottom) {
        int minX = padLeft;
        int maxX = Math.max(minX, hostW - padRight - btnSize);
        int minY = padTop;
        int maxY = Math.max(minY, hostH - padBottom - btnSize);
        float rx = Float.isFinite(ratioX) ? Math.max(0f, Math.min(1f, ratioX)) : DEFAULT_X_RATIO;
        float ry = Float.isFinite(ratioY) ? Math.max(0f, Math.min(1f, ratioY)) : DEFAULT_Y_RATIO;
        int x = Math.round(minX + rx * (maxX - minX));
        int y = Math.round(minY + ry * (maxY - minY));
        return new int[]{Math.max(minX, Math.min(x, maxX)), Math.max(minY, Math.min(y, maxY))};
    }

    static float[] computeNormalizedRatio(float x, float y,
                                          int hostW, int hostH, int btnSize,
                                          int padLeft, int padTop, int padRight, int padBottom) {
        int minX = padLeft;
        int maxX = Math.max(minX, hostW - padRight - btnSize);
        int minY = padTop;
        int maxY = Math.max(minY, hostH - padBottom - btnSize);
        float rx = maxX > minX ? (x - minX) / (float) (maxX - minX) : DEFAULT_X_RATIO;
        float ry = maxY > minY ? (y - minY) / (float) (maxY - minY) : DEFAULT_Y_RATIO;
        return new float[]{
                Math.max(0f, Math.min(1f, rx)),
                Math.max(0f, Math.min(1f, ry)),
        };
    }

    static int findRootIndexBackward(int[] depths, int startIndex) {
        if (depths == null || depths.length == 0 || startIndex < 0) return -1;
        int from = Math.min(startIndex, depths.length - 1);
        for (int i = from; i >= 0; i--) {
            if (depths[i] == 1) return i;
        }
        return -1;
    }

    static int findNextTopLevelIndex(int[] depths, int currentFirstVisible, boolean forward) {
        if (depths == null || depths.length == 0) return -1;
        if (forward) {
            int start = Math.max(0, currentFirstVisible + 1);
            for (int i = start; i < depths.length; i++) {
                if (depths[i] == 1) return i;
            }
            return -1;
        } else {
            int start = Math.min(depths.length - 1, currentFirstVisible - 1);
            for (int i = start; i >= 0; i--) {
                if (depths[i] == 1) return i;
            }
            return currentFirstVisible > 0 ? 0 : -1;
        }
    }

    // ---- Settings ----

    public static boolean isCollapseToRootEnabled(Context context) {
        Boolean cached = sCollapseEnabled;
        if (cached != null) return cached;
        if (context == null) return true;
        try {
            boolean val = prefs(context).getBoolean(KEY_COLLAPSE_TO_ROOT, true);
            sCollapseEnabled = val;
            return val;
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static void setCollapseToRootEnabled(Context context, boolean enabled) {
        sCollapseEnabled = enabled;
        if (context == null) return;
        try {
            prefs(context).edit().putBoolean(KEY_COLLAPSE_TO_ROOT, enabled).apply();
        } catch (Throwable ignored) {
        }
    }

    public static boolean isJumpButtonEnabled(Context context) {
        Boolean cached = sJumpEnabled;
        if (cached != null) return cached;
        if (context == null) return true;
        try {
            boolean val = prefs(context).getBoolean(KEY_JUMP_BUTTON, true);
            sJumpEnabled = val;
            return val;
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static void setJumpButtonEnabled(Context context, boolean enabled) {
        sJumpEnabled = enabled;
        if (context == null) return;
        try {
            prefs(context).edit().putBoolean(KEY_JUMP_BUTTON, enabled).apply();
        } catch (Throwable ignored) {
        }
    }

    public static boolean isInstantTitleMediaTapEnabled(Context context) {
        Boolean cached = sInstantTitleMediaTap;
        if (cached != null) return cached;
        try {
            Context target = context != null ? context : ModernUi.getContext();
            if (target == null) return true;
            boolean val = prefs(target).getBoolean(KEY_INSTANT_TITLE_MEDIA_TAP, true);
            sInstantTitleMediaTap = val;
            return val;
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static void setInstantTitleMediaTapEnabled(Context context, boolean enabled) {
        sInstantTitleMediaTap = enabled;
        if (context == null) return;
        try {
            prefs(context).edit().putBoolean(KEY_INSTANT_TITLE_MEDIA_TAP, enabled).apply();
        } catch (Throwable ignored) {
        }
    }

    static boolean shouldInstantOpenMedia(boolean splitZoneSettingOn, boolean gestureVoteOn,
                                          boolean isSelfPost, boolean isCommentScreen) {
        return splitZoneSettingOn && gestureVoteOn && !(isSelfPost && isCommentScreen);
    }

    static boolean shouldInstantOpenTitle(boolean splitZoneSettingOn, boolean gestureVoteOn,
                                          boolean isCommentScreen) {
        return splitZoneSettingOn && gestureVoteOn && !isCommentScreen;
    }

    private static SharedPreferences prefs(Context context) {
        Context app = context.getApplicationContext();
        if (app == null) app = context;
        return app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ---- Part A: Collapse to root ----

    public static void injectCollapseToRootTile(Object commentSheet, Dialog dialog, View sheetView) {
        if (commentSheet == null || sheetView == null) return;
        try {
            ensureSheetReflection();
            if (sSheetN9kField == null || sSheetN9gField == null || sSheetCtxField == null) return;
            Context ctx = (Context) sSheetCtxField.get(commentSheet);
            if (ctx == null || !isCollapseToRootEnabled(ctx)) return;
            Object n9k = sSheetN9kField.get(commentSheet);
            Object n9g = sSheetN9gField.get(commentSheet);
            if (n9k == null || n9g == null) return;

            if (getCommentDepth(n9g) <= 1) return;

            TableLayout table = findTableLayout(sheetView);
            if (table == null) return;

            int cols = 3;
            if (sSheetColsMethod != null) {
                Object c = sSheetColsMethod.invoke(null);
                if (c instanceof Integer && (Integer) c > 0) cols = (Integer) c;
            }
            if (sTileRowMethod == null || sTileCreateMethod == null) return;

            ViewGroup row = (ViewGroup) sTileRowMethod.invoke(null, table, ctx, cols);
            if (row == null) return;

            int iconRes = ctx.getResources().getIdentifier("morphe_collapse_root", "drawable", ctx.getPackageName());
            if (iconRes == 0) iconRes = FALLBACK_COLLAPSE_ICON;
            View tile = (View) sTileCreateMethod.invoke(null, row, iconRes, COLLAPSE_THREAD_STR);
            if (tile == null) return;

            TextView label = findFirstTextView(tile);
            if (label != null) label.setText("Collapse to root");

            row.addView(tile);
            tile.setOnClickListener(v -> {
                try {
                    if (dialog != null && dialog.isShowing()) dialog.dismiss();
                } catch (Throwable ignored) {
                }
                collapseToRoot(n9k);
            });
        } catch (Throwable ignored) {
        }
    }

    public static void attachAncestorLongPress(Object n9k) {
        if (n9k == null) return;
        try {
            ensureN9kReflection();
            if (sN9kVhField == null || sN9kItemField == null || sN9hAncestorField == null) return;
            Object vh = sN9kVhField.get(n9k);
            Object n9g = sN9kItemField.get(n9k);
            if (vh == null || n9g == null) return;
            View ancestorView = (View) sN9hAncestorField.get(vh);
            if (ancestorView == null) return;
            Context ctx = ancestorView.getContext();
            if (!isCollapseToRootEnabled(ctx) || getCommentDepth(n9g) <= 1) {
                ancestorView.setOnLongClickListener(null);
                return;
            }
            ancestorView.setOnLongClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                collapseToRoot(n9k);
                return true;
            });
        } catch (Throwable ignored) {
        }
    }

    private static void collapseToRoot(Object n9k) {
        try {
            ensureN9kReflection();
            ensureN9dReflection();
            ensureCommentItemMethods();
            if (sN9kItemField == null || sN9kDataField == null || sN9kRvField == null) return;
            Object curItem = sN9kItemField.get(n9k);
            Object n9d = sN9kDataField.get(n9k);
            View rv = (View) sN9kRvField.get(n9k);
            if (curItem == null || n9d == null) return;

            Object curNode = sItemNodeMethod.invoke(curItem);
            if (curNode == null) return;
            Object rootNode = curNode;
            int hops = 0;
            while (hops < 128) {
                int depth = (Integer) sNodeDepthMethod.invoke(rootNode);
                if (depth <= 1) break;
                Object parent = sNodeParentMethod.invoke(rootNode);
                if (parent == null) break;
                int parentDepth = (Integer) sNodeDepthMethod.invoke(parent);
                if (parentDepth < 1) break;
                rootNode = parent;
                hops++;
            }

            int curIdx = (Integer) sN9dIndexOfMethod.invoke(n9d, curItem);
            int count = (Integer) sN9dCountMethod.invoke(n9d);
            if (count <= 0) return;

            Object rootItem = null;
            int rootPos = -1;
            int start = curIdx >= 0 ? Math.min(curIdx, count - 1) : count - 1;
            for (int i = start; i >= 0; i--) {
                Object item = sN9dGetMethod.invoke(n9d, i);
                if (!isCommentItem(item)) continue;
                Object node = sItemNodeMethod.invoke(item);
                if (node == null) continue;
                int d = (Integer) sNodeDepthMethod.invoke(node);
                if (node.equals(rootNode) || d == 1) {
                    rootItem = item;
                    rootPos = i;
                    break;
                }
            }

            if (rootItem == null) return;
            boolean alreadyCollapsed = Boolean.TRUE.equals(sItemIsCollapsedMethod.invoke(rootItem));
            if (!alreadyCollapsed) {
                sItemToggleMethod.invoke(rootItem);
            }

            if (rv != null && rootPos >= 0) {
                final int targetPos = rootPos;
                rv.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                rv.post(() -> scrollToRootIfAbove(rv, targetPos));
            }
        } catch (Throwable ignored) {
        }
    }

    private static void scrollToRootIfAbove(View rv, int rootPos) {
        try {
            Object lm = rv.getClass().getMethod("getLayoutManager").invoke(rv);
            if (lm == null) return;
            int firstFull = -1;
            try {
                Object res = lm.getClass().getMethod("findFirstCompletelyVisibleItemPosition").invoke(lm);
                if (res instanceof Integer) firstFull = (Integer) res;
            } catch (Throwable ignored) {
            }
            if (firstFull < 0 || rootPos < firstFull) {
                rv.getClass().getMethod("stopScroll").invoke(rv);
                lm.getClass().getMethod("scrollToPositionWithOffset", int.class, int.class)
                        .invoke(lm, rootPos, 0);
            }
        } catch (Throwable ignored) {
        }
    }

    // ---- Part B: Draggable floating comment jump button ----

    public static void attachJumpButton(Object commentFragment) {
        if (commentFragment == null) return;
        try {
            ensureFragReflection();
            if (sFragGetViewMethod == null || sFragDataField == null || sFragRvField == null) return;
            View rootView = (View) sFragGetViewMethod.invoke(commentFragment);
            if (!(rootView instanceof ViewGroup)) return;
            ViewGroup host = (ViewGroup) rootView;
            Context ctx = host.getContext();
            if (ctx == null) return;

            View existing = host.findViewWithTag(TAG_JUMP_BTN);
            if (!isJumpButtonEnabled(ctx)) {
                if (existing != null) host.removeView(existing);
                synchronized (JUMP_BUTTONS) {
                    JUMP_BUTTONS.remove(commentFragment);
                }
                return;
            }

            if (existing != null) {
                synchronized (JUMP_BUTTONS) {
                    JUMP_BUTTONS.put(commentFragment, new WeakReference<>(existing));
                }
                updateJumpButtonVisibility(commentFragment, existing);
                return;
            }

            // Ensure overlay container supports positioning cleanly (RelativeLayout/FrameLayout/CoordinatorLayout)
            String hostName = host.getClass().getName();
            if (!(host instanceof FrameLayout) && !(host instanceof RelativeLayout)
                    && !hostName.endsWith("CoordinatorLayout")) {
                View rv = (View) sFragRvField.get(commentFragment);
                if (rv != null && rv.getParent() instanceof ViewGroup) {
                    host = (ViewGroup) rv.getParent();
                    View rvExisting = host.findViewWithTag(TAG_JUMP_BTN);
                    if (rvExisting != null) {
                        synchronized (JUMP_BUTTONS) {
                            JUMP_BUTTONS.put(commentFragment, new WeakReference<>(rvExisting));
                        }
                        updateJumpButtonVisibility(commentFragment, rvExisting);
                        return;
                    }
                }
            }

            final ViewGroup finalHost = host;
            float density = ctx.getResources().getDisplayMetrics().density;
            int btnSize = Math.round(46f * density);

            ImageView btn = createJumpButtonView(ctx, density);
            btn.setTag(TAG_JUMP_BTN);
            btn.setContentDescription("Jump to next top-level comment (long-press for previous, drag to move)");
            btn.setVisibility(View.GONE);
            if (Build.VERSION.SDK_INT >= 21) {
                btn.setElevation(6f * density);
            }

            ViewGroup.LayoutParams lp = createTopStartParams(finalHost, btnSize);
            finalHost.addView(btn, lp);

            synchronized (JUMP_BUTTONS) {
                JUMP_BUTTONS.put(commentFragment, new WeakReference<>(btn));
            }

            Context appCtx = ctx.getApplicationContext();
            if (appCtx == null) appCtx = ctx;
            final Context finalAppCtx = appCtx;
            final WeakReference<ViewGroup> hostRef = new WeakReference<>(finalHost);
            final WeakReference<View> btnRef = new WeakReference<>(btn);
            final Runnable applyPos = () -> {
                ViewGroup h = hostRef.get();
                View b = btnRef.get();
                if (h != null && b != null) {
                    positionJumpButton(finalAppCtx, h, b, btnSize, density);
                }
            };
            finalHost.post(applyPos);
            finalHost.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                if ((r - l) != (or - ol) || (b - t) != (ob - ot)) {
                    ViewGroup h = hostRef.get();
                    View jb = btnRef.get();
                    if (h != null && jb != null) {
                        positionJumpButton(finalAppCtx, h, jb, btnSize, density);
                    }
                }
            });

            setupJumpButtonTouch(commentFragment, ctx, finalHost, btn, btnSize, density);
            updateJumpButtonVisibility(commentFragment, btn);
        } catch (Throwable ignored) {
        }
    }

    public static void onCommentsUpdated(Object commentFragment) {
        if (commentFragment == null) return;
        try {
            CommentMedia.prefetchFromFragment(commentFragment);
        } catch (Throwable ignored) {
        }
        try {
            View btn;
            synchronized (JUMP_BUTTONS) {
                WeakReference<View> ref = JUMP_BUTTONS.get(commentFragment);
                btn = ref != null ? ref.get() : null;
            }
            if (btn == null) return;
            Context ctx = btn.getContext();
            if (!isJumpButtonEnabled(ctx)) {
                btn.setVisibility(View.GONE);
                return;
            }
            updateJumpButtonVisibility(commentFragment, btn);
        } catch (Throwable ignored) {
        }
    }

    private static void updateJumpButtonVisibility(Object commentFragment, View btn) {
        try {
            ensureFragReflection();
            ensureN9dReflection();
            if (sFragDataField == null || sN9dCountMethod == null) return;
            Object n9d = sFragDataField.get(commentFragment);
            if (n9d == null) {
                btn.setVisibility(View.GONE);
                return;
            }
            int count = (Integer) sN9dCountMethod.invoke(n9d);
            btn.setVisibility(count > 1 ? View.VISIBLE : View.GONE);
        } catch (Throwable ignored) {
        }
    }

    private static ImageView createJumpButtonView(Context ctx, float density) {
        ImageView btn = new ImageView(ctx);
        int bgColor = 0xE622262C;
        int iconColor = 0xFFFFFFFF;
        boolean dark = true;

        try {
            if (ModernUi.isModernUiEnabled(ctx)) {
                ModernUi.Palette p = ModernUi.getPalette(ctx);
                bgColor = (p.container & 0x00FFFFFF) | 0xEB000000;
                iconColor = p.onSurface | 0xFF000000;
                dark = !p.light;
            } else {
                Class<?> mCls = Class.forName("ec.m");
                Object j = mCls.getMethod("d", Context.class).invoke(null, ctx);
                if (j != null) {
                    Integer card = (Integer) j.getClass().getMethod("k").invoke(j);
                    Integer text = (Integer) j.getClass().getMethod("e").invoke(j);
                    if (card != null) {
                        bgColor = (card & 0x00FFFFFF) | 0xEB000000;
                        int r = Color.red(card), g = Color.green(card), b = Color.blue(card);
                        dark = (0.299 * r + 0.587 * g + 0.114 * b) < 140.0;
                    }
                    if (text != null) iconColor = text | 0xFF000000;
                }
            }
        } catch (Throwable ignored) {
        }

        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(bgColor);
        circle.setStroke(Math.max(1, Math.round(density)), dark ? 0x33FFFFFF : 0x22000000);
        btn.setBackground(circle);
        btn.setImageDrawable(new DownChevronDrawable(iconColor));
        int pad = Math.round(12f * density);
        btn.setPadding(pad, pad, pad, pad);
        return btn;
    }

    private static ViewGroup.LayoutParams createTopStartParams(ViewGroup host, int btnSize) {
        if (host instanceof FrameLayout) {
            return new FrameLayout.LayoutParams(btnSize, btnSize, Gravity.TOP | Gravity.START);
        }
        if (host instanceof RelativeLayout) {
            RelativeLayout.LayoutParams rlp = new RelativeLayout.LayoutParams(btnSize, btnSize);
            rlp.addRule(RelativeLayout.ALIGN_PARENT_TOP);
            rlp.addRule(RelativeLayout.ALIGN_PARENT_LEFT);
            return rlp;
        }
        // CoordinatorLayout or generic ViewGroup: use reflection for LayoutParams(int, int)
        try {
            Class<?> lpCls = Class.forName(host.getClass().getName() + "$LayoutParams");
            Object lp = lpCls.getConstructor(int.class, int.class).newInstance(btnSize, btnSize);
            try {
                Field grav = lpCls.getField("gravity");
                grav.setInt(lp, Gravity.TOP | Gravity.START);
            } catch (Throwable ignored) {
            }
            return (ViewGroup.LayoutParams) lp;
        } catch (Throwable ignored) {
            return new ViewGroup.LayoutParams(btnSize, btnSize);
        }
    }

    private static int[] safeBoundsPadding(Context ctx, ViewGroup host, float density) {
        int padSide = Math.round(12f * density);
        int padTop = Math.round(12f * density);
        int padBottom = Math.round(24f * density);
        try {
            if (Build.VERSION.SDK_INT >= 23) {
                WindowInsets insets = host.getRootWindowInsets();
                if (insets != null) {
                    padBottom += insets.getSystemWindowInsetBottom();
                }
            }
        } catch (Throwable ignored) {
        }
        // Keep clear of Joey's bottom comment navigator bar (stream_container) if visible.
        try {
            int navId = ctx.getResources().getIdentifier("stream_container", "id", ctx.getPackageName());
            if (navId == 0) navId = 0x7f0a06aa;
            View root = host.getRootView();
            View nav = root != null ? root.findViewById(navId) : host.findViewById(navId);
            if (nav != null && nav.getVisibility() == View.VISIBLE && nav.getHeight() > 0) {
                padBottom += nav.getHeight();
            }
        } catch (Throwable ignored) {
        }
        return new int[]{padSide, padTop, padSide, padBottom};
    }

    private static void positionJumpButton(Context ctx, ViewGroup host, View btn, int btnSize, float density) {
        int hostW = host.getWidth();
        int hostH = host.getHeight();
        if (hostW <= 0 || hostH <= 0) return;
        SharedPreferences sp = prefs(ctx);
        float rx = sp.getFloat(KEY_JUMP_X_RATIO, DEFAULT_X_RATIO);
        float ry = sp.getFloat(KEY_JUMP_Y_RATIO, DEFAULT_Y_RATIO);
        int[] pad = safeBoundsPadding(ctx, host, density);
        int[] xy = computeClampedPosition(rx, ry, hostW, hostH, btnSize, pad[0], pad[1], pad[2], pad[3]);
        btn.setX(xy[0]);
        btn.setY(xy[1]);
    }

    private static void setupJumpButtonTouch(Object commentFragment, Context ctx, ViewGroup host,
                                             View btn, int btnSize, float density) {
        final float touchSlop = ViewConfiguration.get(ctx).getScaledTouchSlop();
        Context appCtx = ctx.getApplicationContext();
        if (appCtx == null) appCtx = ctx;
        final Context finalAppCtx = appCtx;
        final WeakReference<Object> fragRef = new WeakReference<>(commentFragment);
        final WeakReference<ViewGroup> hostRef = new WeakReference<>(host);
        final WeakReference<View> btnRef = new WeakReference<>(btn);
        final Handler handler = new Handler(Looper.getMainLooper());
        final TouchState state = new TouchState();
        final float[] startPos = new float[2];

        final Runnable longPress = () -> {
            if (!state.onLongPressFired()) return;
            View jb = btnRef.get();
            Object frag = fragRef.get();
            if (jb == null || frag == null) return;
            jb.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            jb.animate().scaleX(1.08f).scaleY(1.08f).setDuration(90)
                    .withEndAction(() -> {
                        View endBtn = btnRef.get();
                        if (endBtn != null) {
                            endBtn.animate().scaleX(1f).scaleY(1f).setDuration(100).start();
                        }
                    })
                    .start();
            jumpTopLevel(frag, false);
        };

        btn.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                handler.removeCallbacks(longPress);
                state.onCancel();
            }
        });

        btn.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();
            float rawX = event.getRawX();
            float rawY = event.getRawY();
            if (action == MotionEvent.ACTION_DOWN) {
                state.onDown(rawX, rawY);
                startPos[0] = v.getX();
                startPos[1] = v.getY();
                v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(80).start();
                if (v.getParent() != null) {
                    v.getParent().requestDisallowInterceptTouchEvent(true);
                }
                handler.removeCallbacks(longPress);
                handler.postDelayed(longPress, LONG_PRESS_TIMEOUT_MS);
                return true;
            }
            if (action == MotionEvent.ACTION_MOVE) {
                boolean enteredDrag = state.onMove(rawX, rawY, touchSlop);
                if (enteredDrag) {
                    handler.removeCallbacks(longPress);
                    if (v.getParent() != null) {
                        v.getParent().requestDisallowInterceptTouchEvent(true);
                    }
                }
                if (state.dragging) {
                    ViewGroup h = hostRef.get();
                    if (h != null) {
                        int hostW = h.getWidth();
                        int hostH = h.getHeight();
                        if (hostW > 0 && hostH > 0) {
                            int[] pad = safeBoundsPadding(finalAppCtx, h, density);
                            float nx = startPos[0] + (rawX - state.downX);
                            float ny = startPos[1] + (rawY - state.downY);
                            int minX = pad[0];
                            int maxX = Math.max(minX, hostW - pad[2] - btnSize);
                            int minY = pad[1];
                            int maxY = Math.max(minY, hostH - pad[3] - btnSize);
                            v.setX(Math.max(minX, Math.min(nx, maxX)));
                            v.setY(Math.max(minY, Math.min(ny, maxY)));
                        }
                    }
                }
                return true;
            }
            if (action == MotionEvent.ACTION_UP) {
                handler.removeCallbacks(longPress);
                v.animate().scaleX(1f).scaleY(1f).setDuration(110).start();
                TouchAction result = state.onUp();
                if (result == TouchAction.DRAG_END) {
                    ViewGroup h = hostRef.get();
                    if (h != null) {
                        int hostW = h.getWidth();
                        int hostH = h.getHeight();
                        if (hostW > 0 && hostH > 0) {
                            int[] pad = safeBoundsPadding(finalAppCtx, h, density);
                            float[] ratios = computeNormalizedRatio(v.getX(), v.getY(),
                                    hostW, hostH, btnSize, pad[0], pad[1], pad[2], pad[3]);
                            prefs(finalAppCtx).edit()
                                    .putFloat(KEY_JUMP_X_RATIO, ratios[0])
                                    .putFloat(KEY_JUMP_Y_RATIO, ratios[1])
                                    .apply();
                        }
                    }
                } else if (result == TouchAction.TAP) {
                    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    Object frag = fragRef.get();
                    if (frag != null) jumpTopLevel(frag, true);
                }
                return true;
            }
            if (action == MotionEvent.ACTION_CANCEL) {
                handler.removeCallbacks(longPress);
                v.animate().scaleX(1f).scaleY(1f).setDuration(110).start();
                state.onCancel();
                return true;
            }
            return false;
        });
    }

    private static void jumpTopLevel(Object commentFragment, boolean forward) {
        try {
            ensureFragReflection();
            ensureN9dReflection();
            ensureCommentItemMethods();
            if (sFragDataField == null || sFragRvField == null || sFragLmField == null) return;
            Object n9d = sFragDataField.get(commentFragment);
            View rv = (View) sFragRvField.get(commentFragment);
            Object lm = sFragLmField.get(commentFragment);
            if (n9d == null || rv == null || lm == null) return;

            int count = (Integer) sN9dCountMethod.invoke(n9d);
            if (count <= 0) return;

            int firstPos = 0;
            try {
                Object res = lm.getClass().getMethod("findFirstVisibleItemPosition").invoke(lm);
                if (res instanceof Integer && (Integer) res >= 0) firstPos = (Integer) res;
            } catch (Throwable ignored) {
            }

            int target = -1;
            if (sN9dJumpMethod != null && sTopLevelEnum != null) {
                try {
                    Object res = sN9dJumpMethod.invoke(n9d, sTopLevelEnum, firstPos, forward, Boolean.TRUE, null, null);
                    if (res instanceof Integer) {
                        int candidate = (Integer) res;
                        if (forward && candidate > firstPos && candidate < count) {
                            target = candidate;
                        } else if (!forward && candidate >= 0 && candidate < firstPos) {
                            target = candidate;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }

            if (target < 0) {
                if (forward) {
                    for (int i = Math.max(0, firstPos + 1); i < count; i++) {
                        if (isTopLevelCommentItem(sN9dGetMethod.invoke(n9d, i))) {
                            target = i;
                            break;
                        }
                    }
                } else {
                    for (int i = Math.min(count - 1, firstPos - 1); i >= 0; i--) {
                        if (isTopLevelCommentItem(sN9dGetMethod.invoke(n9d, i))) {
                            target = i;
                            break;
                        }
                    }
                    if (target < 0 && firstPos > 0) {
                        target = 0;
                    }
                }
            }

            if (target < 0) return;

            rv.getClass().getMethod("stopScroll").invoke(rv);
            if (sFragGetActivityMethod != null) {
                Object actObj = sFragGetActivityMethod.invoke(commentFragment);
                if (actObj instanceof Activity) {
                    setAppBarExpanded((Activity) actObj, !forward && target == 0);
                }
            }
            lm.getClass().getMethod("scrollToPositionWithOffset", int.class, int.class)
                    .invoke(lm, target, 0);
        } catch (Throwable ignored) {
        }
    }

    private static void setAppBarExpanded(Activity activity, boolean expanded) {
        try {
            int id = activity.getResources().getIdentifier("appbar", "id", activity.getPackageName());
            if (id == 0) id = 0x7f0a00cb;
            View appBar = activity.findViewById(id);
            if (appBar != null && appBar.getClass().getName().endsWith("AppBarLayout")) {
                appBar.getClass().getMethod("setExpanded", boolean.class, boolean.class)
                        .invoke(appBar, expanded, Boolean.TRUE);
            }
        } catch (Throwable ignored) {
        }
    }

    // ---- Reflection helpers ----

    private static int getCommentDepth(Object n9g) {
        try {
            ensureCommentItemMethods();
            Object node = sItemNodeMethod.invoke(n9g);
            if (node == null) return 0;
            Object d = sNodeDepthMethod.invoke(node);
            return d instanceof Integer ? (Integer) d : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static boolean isCommentItem(Object item) {
        if (item == null) return false;
        for (Class<?> c = item.getClass(); c != null; c = c.getSuperclass()) {
            if ("n9.g".equals(c.getName()) || "n9.p".equals(c.getName())) return true;
        }
        return false;
    }

    private static boolean isTopLevelCommentItem(Object item) {
        if (!isCommentItem(item)) return false;
        return getCommentDepth(item) == 1;
    }

    private static TableLayout findTableLayout(View root) {
        View byId = root.findViewById(TABLE_ID);
        if (byId instanceof TableLayout) return (TableLayout) byId;
        if (!(root instanceof ViewGroup)) return null;
        ViewGroup vg = (ViewGroup) root;
        for (int i = 0; i < vg.getChildCount(); i++) {
            TableLayout found = findTableLayout(vg.getChildAt(i));
            if (found != null) return found;
        }
        return null;
    }

    private static TextView findFirstTextView(View root) {
        if (root instanceof TextView) return (TextView) root;
        if (!(root instanceof ViewGroup)) return null;
        ViewGroup vg = (ViewGroup) root;
        for (int i = 0; i < vg.getChildCount(); i++) {
            TextView found = findFirstTextView(vg.getChildAt(i));
            if (found != null) return found;
        }
        return null;
    }

    private static void ensureSheetReflection() {
        if (sSheetFieldsDone) return;
        synchronized (CommentNavigation.class) {
            if (sSheetFieldsDone) return;
            try {
                Class<?> sheetCls = Class.forName("jc.b");
                sSheetN9kField = declaredField(sheetCls, "f");
                sSheetN9gField = declaredField(sheetCls, "c");
                sSheetCtxField = declaredField(sheetCls, "a");
                try {
                    sSheetColsMethod = sheetCls.getDeclaredMethod("k");
                    sSheetColsMethod.setAccessible(true);
                } catch (Throwable ignored) {
                }
                Class<?> helperCls = Class.forName("jc.i");
                sTileRowMethod = helperCls.getDeclaredMethod("X", TableLayout.class, Context.class, int.class);
                sTileRowMethod.setAccessible(true);
                sTileCreateMethod = helperCls.getDeclaredMethod("U", ViewGroup.class, int.class, int.class);
                sTileCreateMethod.setAccessible(true);
            } catch (Throwable ignored) {
            }
            sSheetFieldsDone = true;
        }
    }

    private static void ensureN9kReflection() {
        if (sN9kFieldsDone) return;
        synchronized (CommentNavigation.class) {
            if (sN9kFieldsDone) return;
            try {
                Class<?> kCls = Class.forName("n9.k");
                sN9kVhField = declaredField(kCls, "b");
                sN9kItemField = declaredField(kCls, "c");
                sN9kDataField = declaredField(kCls, "i");
                sN9kRvField = declaredField(kCls, "q");
                Class<?> hCls = Class.forName("n9.h");
                sN9hAncestorField = declaredField(hCls, "p");
            } catch (Throwable ignored) {
            }
            sN9kFieldsDone = true;
        }
    }

    private static void ensureCommentItemMethods() {
        if (sCommentItemMethodsDone) return;
        synchronized (CommentNavigation.class) {
            if (sCommentItemMethodsDone) return;
            try {
                Class<?> pCls = Class.forName("n9.p");
                sItemNodeMethod = pCls.getMethod("e");
                sItemIsCollapsedMethod = pCls.getMethod("i");
                sItemToggleMethod = pCls.getMethod("r");
                Class<?> nodeCls = Class.forName("net.dean.jraw.models.CommentNode");
                sNodeDepthMethod = nodeCls.getMethod("q");
                sNodeParentMethod = nodeCls.getMethod("u");
            } catch (Throwable ignored) {
            }
            sCommentItemMethodsDone = true;
        }
    }

    private static void ensureN9dReflection() {
        if (sN9dMethodsDone) return;
        synchronized (CommentNavigation.class) {
            if (sN9dMethodsDone) return;
            try {
                Class<?> dCls = Class.forName("n9.d");
                Class<?> pCls = Class.forName("n9.p");
                sN9dIndexOfMethod = dCls.getMethod("o", pCls);
                sN9dCountMethod = dCls.getMethod("J");
                sN9dGetMethod = dCls.getMethod("l", int.class);
                Class<?> navEnumCls = Class.forName("n9.j$h");
                Field topField = navEnumCls.getField("d");
                sTopLevelEnum = topField.get(null);
                sN9dJumpMethod = dCls.getMethod("q", navEnumCls, int.class, boolean.class, boolean.class,
                        Integer.class, String.class);
            } catch (Throwable ignored) {
            }
            sN9dMethodsDone = true;
        }
    }

    private static void ensureFragReflection() {
        if (sFragFieldsDone) return;
        synchronized (CommentNavigation.class) {
            if (sFragFieldsDone) return;
            try {
                Class<?> fragCls = Class.forName("ja.h");
                sFragDataField = declaredField(fragCls, "A");
                sFragRvField = declaredField(fragCls, "y");
                sFragLmField = declaredField(fragCls, "Q");
                sFragGetViewMethod = fragCls.getMethod("getView");
                sFragGetActivityMethod = fragCls.getMethod("getActivity");
            } catch (Throwable ignored) {
            }
            sFragFieldsDone = true;
        }
    }

    // ---- Part C: Split-zone instant title & media tap with gesture voting ----

    public static void preparePostTapZones(Object cardBinder) {
        if (cardBinder == null) return;
        try {
            ensurePostTapReflection(cardBinder.getClass().getClassLoader());
            if (sCardMediaClickField == null || sInstantMediaClickCtor == null
                    || sCardSubField == null || sCardScreenField == null) {
                return;
            }
            Object origQ = sCardMediaClickField.get(cardBinder);
            if (!(origQ instanceof View.OnClickListener) || origQ instanceof SplitZoneMediaClickListener) {
                return;
            }
            Object submission = sCardSubField.get(cardBinder);
            Object screenType = sCardScreenField.get(cardBinder);
            boolean isSelfPost = sIsSelfPostMethod != null && submission != null
                    && Boolean.TRUE.equals(sIsSelfPostMethod.invoke(submission));
            boolean isCommentScreen = sIsCommentScreenMethod != null && screenType != null
                    && Boolean.TRUE.equals(sIsCommentScreenMethod.invoke(null, screenType));
            View.OnClickListener instantMedia =
                    (View.OnClickListener) sInstantMediaClickCtor.newInstance(cardBinder);
            sCardMediaClickField.set(cardBinder, new SplitZoneMediaClickListener(
                    (View.OnClickListener) origQ, instantMedia, isSelfPost, isCommentScreen));
        } catch (Throwable ignored) {
        }
    }

    public static void applyPostTapZones(Object cardBinder) {
        if (cardBinder == null) return;
        try {
            ensurePostTapReflection(cardBinder.getClass().getClassLoader());
            if (sCardHolderField == null || sHolderTitleField == null) return;
            Object holder = sCardHolderField.get(cardBinder);
            if (holder == null) return;
            View titleView = (View) sHolderTitleField.get(holder);
            View commentsText = sHolderCommentsTextField != null
                    ? (View) sHolderCommentsTextField.get(holder) : null;
            View commentsIcon = sHolderCommentsIconField != null
                    ? (View) sHolderCommentsIconField.get(holder) : null;
            Object screenType = sCardScreenField != null ? sCardScreenField.get(cardBinder) : null;
            boolean isCommentScreen = sIsCommentScreenMethod != null && screenType != null
                    && Boolean.TRUE.equals(sIsCommentScreenMethod.invoke(null, screenType));
            Object origOObj = sCardPostClickField != null ? sCardPostClickField.get(cardBinder) : null;
            View.OnClickListener origO = origOObj instanceof View.OnClickListener
                    ? (View.OnClickListener) origOObj : null;
            Object longObj = sCardLongClickField != null ? sCardLongClickField.get(cardBinder) : null;
            View.OnLongClickListener longClick = longObj instanceof View.OnLongClickListener
                    ? (View.OnLongClickListener) longObj : null;

            if (!isCommentScreen && isJoeyGestureVoteEnabled() && origO != null
                    && sInstantPostClickCtor != null) {
                View.OnClickListener instantPost =
                        (View.OnClickListener) sInstantPostClickCtor.newInstance(cardBinder);
                SplitZoneTitleClickListener titleClick =
                        new SplitZoneTitleClickListener(origO, instantPost, false);
                if (titleView != null) {
                    titleView.setOnClickListener(titleClick);
                    if (longClick != null) {
                        titleView.setOnLongClickListener(longClick);
                    }
                }
                if (commentsText != null) {
                    commentsText.setOnClickListener(titleClick);
                }
                if (commentsIcon != null) {
                    commentsIcon.setOnClickListener(titleClick);
                }
            } else {
                if (titleView != null) {
                    titleView.setOnClickListener(null);
                    titleView.setOnLongClickListener(null);
                    titleView.setClickable(false);
                    titleView.setLongClickable(false);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean isJoeyGestureVoteEnabled() {
        try {
            if (sGesturePrefsGetMethod == null || sGestureVoteEnabledMethod == null) return false;
            Object gesturePrefs = sGesturePrefsGetMethod.invoke(null);
            return gesturePrefs != null && Boolean.TRUE.equals(sGestureVoteEnabledMethod.invoke(gesturePrefs));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void cancelPendingDoubleTapCallbacks() {
        try {
            if (sDoubleTapHandlerMethod == null) return;
            Object h = sDoubleTapHandlerMethod.invoke(null);
            if (h instanceof Handler) {
                ((Handler) h).removeCallbacksAndMessages(null);
            }
        } catch (Throwable ignored) {
        }
    }

    private static final class SplitZoneMediaClickListener implements View.OnClickListener {
        private final View.OnClickListener fallback;
        private final View.OnClickListener instant;
        private final boolean selfPost;
        private final boolean commentScreen;

        SplitZoneMediaClickListener(View.OnClickListener fallback, View.OnClickListener instant,
                                    boolean selfPost, boolean commentScreen) {
            this.fallback = fallback;
            this.instant = instant;
            this.selfPost = selfPost;
            this.commentScreen = commentScreen;
        }

        @Override
        public void onClick(View v) {
            Context ctx = v != null ? v.getContext() : null;
            if (shouldInstantOpenMedia(isInstantTitleMediaTapEnabled(ctx),
                    isJoeyGestureVoteEnabled(), selfPost, commentScreen)) {
                cancelPendingDoubleTapCallbacks();
                instant.onClick(v);
            } else if (fallback != null) {
                fallback.onClick(v);
            }
        }
    }

    private static final class SplitZoneTitleClickListener implements View.OnClickListener {
        private final View.OnClickListener fallback;
        private final View.OnClickListener instant;
        private final boolean commentScreen;

        SplitZoneTitleClickListener(View.OnClickListener fallback, View.OnClickListener instant,
                                    boolean commentScreen) {
            this.fallback = fallback;
            this.instant = instant;
            this.commentScreen = commentScreen;
        }

        @Override
        public void onClick(View v) {
            Context ctx = v != null ? v.getContext() : null;
            if (shouldInstantOpenTitle(isInstantTitleMediaTapEnabled(ctx),
                    isJoeyGestureVoteEnabled(), commentScreen)) {
                cancelPendingDoubleTapCallbacks();
                instant.onClick(v);
            } else if (fallback != null) {
                fallback.onClick(v);
            }
        }
    }

    private static void ensurePostTapReflection(ClassLoader cl) {
        if (sPostTapReflectionDone) return;
        synchronized (CommentNavigation.class) {
            if (sPostTapReflectionDone) return;
            try {
                ClassLoader loader = cl != null ? cl : CommentNavigation.class.getClassLoader();
                Class<?> dCls = Class.forName("jc.d", true, loader);
                sCardSubField = declaredField(dCls, "b");
                sCardActivityField = declaredField(dCls, "c");
                sCardScreenField = declaredField(dCls, "e");
                sCardHolderField = declaredField(dCls, "f");
                sCardLongClickField = declaredField(dCls, "i");
                sCardPostClickField = declaredField(dCls, "o");
                sCardMediaClickField = declaredField(dCls, "q");

                Class<?> dcCls = Class.forName("jc.d$c", true, loader);
                Constructor<?> postCtor = dcCls.getDeclaredConstructor(dCls);
                postCtor.setAccessible(true);
                sInstantPostClickCtor = postCtor;

                Class<?> dgCls = Class.forName("jc.d$g", true, loader);
                Constructor<?> mediaCtor = dgCls.getDeclaredConstructor(dCls);
                mediaCtor.setAccessible(true);
                sInstantMediaClickCtor = mediaCtor;

                Class<?> holderCls = Class.forName("x8.f0", true, loader);
                sHolderTitleField = declaredField(holderCls, "b");
                sHolderCommentsTextField = declaredField(holderCls, "f");
                sHolderCommentsIconField = declaredField(holderCls, "n");

                Class<?> screenCls = Class.forName("jc.l", true, loader);
                sIsCommentScreenMethod = screenCls.getDeclaredMethod("b", screenCls);
                sIsCommentScreenMethod.setAccessible(true);

                Class<?> subCls = Class.forName("net.dean.jraw.models.Submission", true, loader);
                sIsSelfPostMethod = subCls.getMethod("k0");

                Class<?> gestureCls = Class.forName("mb.g", true, loader);
                sGesturePrefsGetMethod = gestureCls.getMethod("c");
                sGestureVoteEnabledMethod = gestureCls.getMethod("f");

                Class<?> dblCls = Class.forName("pc.a", true, loader);
                sDoubleTapHandlerMethod = dblCls.getMethod("a");
            } catch (Throwable ignored) {
            }
            sPostTapReflectionDone = true;
        }
    }

    private static Field declaredField(Class<?> cls, String name) throws NoSuchFieldException {
        Field f = cls.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private static final class DownChevronDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        DownChevronDrawable(int color) {
            paint.setColor(color);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float w = b.width();
            float h = b.height();
            paint.setStrokeWidth(Math.max(2.2f, w * 0.11f));
            float cx = b.left + w * 0.5f;
            float cy = b.top + h * 0.54f;
            float dx = w * 0.28f;
            float dy = h * 0.18f;
            canvas.drawLine(cx - dx, cy - dy, cx, cy + dy, paint);
            canvas.drawLine(cx, cy + dy, cx + dx, cy - dy, paint);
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
