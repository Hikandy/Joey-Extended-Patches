package app.mightymorphing.extension.joey;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Rect;
import android.view.View;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.WeakHashMap;

/**
 * Joey's post pager keeps the posts either side of the open one built, and each of them loads its
 * comments as soon as it is created. Opening one post therefore sends three comment requests, and
 * two of them are for posts that may never be looked at. That is a third of the Reddit limit gone for
 * nothing.
 *
 * Here a comments page that is not on screen holds its first load. It goes ahead when the page comes
 * on screen: Joey's own "now visible" call (CommentsFragment.T) or, as a safety net, layout/attach
 * listeners plus a single-shot check after initial layout (no repeating polling loop).
 */
public final class CommentDefer {
    private static final long SAFETY_CHECK_MS = 600L;

    private static final WeakHashMap<Object, Watcher> PENDING = new WeakHashMap<>();
    private static final Rect SCRATCH_RECT = new Rect();

    private static volatile Class<?> sCachedClass;
    private static volatile Method sGetViewMethod;
    private static volatile Method sLoadMethod;

    private CommentDefer() {
    }

    /** Joey's CommentsFragment.j1(Z), first thing. True means "do not load yet". */
    public static boolean skip(Object fragment) {
        try {
            if (fragment == null) return false;
            View view = viewOf(fragment);
            if (!enabled(view)) return false;
            if (view == null || onScreen(view) || CommentScrollMemory.shouldLoadImmediately(fragment)) {
                detachWatcher(fragment);
                return false;
            }
            Watcher existing;
            synchronized (PENDING) {
                existing = PENDING.get(fragment);
                if (existing == null) {
                    existing = new Watcher(fragment, view);
                    PENDING.put(fragment, existing);
                } else {
                    return true;
                }
            }
            existing.attach();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Joey's CommentsFragment.T(): the page is on screen now. Run the load it was holding. */
    public static void visible(Object fragment) {
        release(fragment);
        try {
            CommentMedia.prefetchFromFragment(fragment);
        } catch (Throwable ignored) {
        }
    }

    private static void detachWatcher(Object fragment) {
        Watcher watcher;
        synchronized (PENDING) {
            watcher = PENDING.remove(fragment);
        }
        if (watcher != null) watcher.detach();
    }

    private static void release(Object fragment) {
        Watcher watcher;
        synchronized (PENDING) {
            watcher = PENDING.remove(fragment);
        }
        if (watcher == null) return;
        watcher.detach();
        try {
            ensureMethods(fragment.getClass());
            if (sLoadMethod != null) sLoadMethod.invoke(fragment, Boolean.TRUE);
        } catch (Throwable ignored) {
        }
    }

    private static final class Watcher implements View.OnAttachStateChangeListener,
            View.OnLayoutChangeListener, Runnable {
        private final WeakReference<Object> fragmentRef;
        private WeakReference<View> viewRef;
        private boolean attached;

        Watcher(Object fragment, View view) {
            this.fragmentRef = new WeakReference<>(fragment);
            this.viewRef = view == null ? null : new WeakReference<>(view);
        }

        void attach() {
            View view = viewRef != null ? viewRef.get() : null;
            if (attached || view == null) return;
            attached = true;
            view.addOnAttachStateChangeListener(this);
            view.addOnLayoutChangeListener(this);
            view.post(this);
            view.postDelayed(this, SAFETY_CHECK_MS);
        }

        void detach() {
            if (!attached) {
                viewRef = null;
                return;
            }
            attached = false;
            View view = viewRef != null ? viewRef.get() : null;
            if (view != null) {
                view.removeCallbacks(this);
                view.removeOnAttachStateChangeListener(this);
                view.removeOnLayoutChangeListener(this);
            }
            viewRef = null;
        }

        private void check() {
            if (!attached) return;
            Object fragment = fragmentRef.get();
            if (fragment == null) {
                detach();
                return;
            }
            View now = viewOf(fragment);
            if (now == null || !now.isAttachedToWindow()) {
                detachWatcher(fragment);
                return;
            }
            View view = viewRef != null ? viewRef.get() : null;
            if (now != view) {
                if (view != null) {
                    view.removeCallbacks(this);
                    view.removeOnAttachStateChangeListener(this);
                    view.removeOnLayoutChangeListener(this);
                }
                viewRef = new WeakReference<>(now);
                now.addOnAttachStateChangeListener(this);
                now.addOnLayoutChangeListener(this);
            }
            if (onScreen(now)) {
                release(fragment);
            }
        }

        @Override
        public void run() {
            check();
        }

        @Override
        public void onViewAttachedToWindow(View v) {
            check();
        }

        @Override
        public void onViewDetachedFromWindow(View v) {
            Object fragment = fragmentRef.get();
            if (fragment != null) {
                detachWatcher(fragment);
            } else {
                detach();
            }
        }

        @Override
        public void onLayoutChange(View v, int left, int top, int right, int bottom,
                int oldLeft, int oldTop, int oldRight, int oldBottom) {
            if (left != oldLeft || top != oldTop || right != oldRight || bottom != oldBottom) {
                check();
            }
        }
    }

    private static boolean onScreen(View view) {
        return view.getWidth() > 0
                && view.getWindowVisibility() == View.VISIBLE
                && view.isShown()
                && view.getGlobalVisibleRect(SCRATCH_RECT);
    }

    private static void ensureMethods(Class<?> cls) {
        if (sCachedClass == cls && sGetViewMethod != null && sLoadMethod != null) return;
        try {
            if (sGetViewMethod == null || sCachedClass != cls) {
                sGetViewMethod = cls.getMethod("getView");
            }
        } catch (Throwable ignored) {
        }
        try {
            if (sLoadMethod == null || sCachedClass != cls) {
                sLoadMethod = cls.getMethod("j1", boolean.class);
            }
        } catch (Throwable ignored) {
        }
        sCachedClass = cls;
    }

    private static View viewOf(Object fragment) {
        try {
            ensureMethods(fragment.getClass());
            if (sGetViewMethod == null) return null;
            Object view = sGetViewMethod.invoke(fragment);
            return view instanceof View ? (View) view : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean enabled(View view) {
        if (view == null) return false;
        Context context = view.getContext().getApplicationContext();
        SharedPreferences prefs = context.getSharedPreferences("mighty_morphing", Context.MODE_PRIVATE);
        return prefs.getBoolean(MorpheSettings.KEY_DEFER_COMMENTS, false);
    }
}
