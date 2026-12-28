package app.mightymorphing.extension.joey;

import android.util.DisplayMetrics;
import android.view.View;

import java.lang.reflect.Method;

/**
 * Telephoto/Sync-style deep tiled zoom for Joey's SubsamplingScaleImageView (used by both the
 * single-photo viewer and album viewer). Raises tile sharpness to native display DPI and unlocks
 * high max scale, comfortable double-tap zoom, and one-handed quick scale.
 */
public final class SuperZoom {
    private static final int MIN_TILE_DPI = 160;
    private static final int MAX_TILE_DPI = 480;
    private static final float FIT_ZOOM_MULTIPLIER = 20f;
    private static final float MIN_RAW_MAX_SCALE = 12f;
    private static final float ABS_MAX_SCALE = 64f;
    private static final float DOUBLE_TAP_MULTIPLIER = 3.0f;
    private static final float MIN_DOUBLE_TAP_SCALE = 1.5f;
    private static final int DOUBLE_TAP_DURATION_MS = 250;

    private static volatile Class<?> sCachedClass;
    private static Method sGetMinScale;
    private static Method sGetMaxScale;
    private static Method sSetMaxScale;
    private static Method sSetDoubleTapZoomScale;
    private static Method sSetDoubleTapZoomDuration;
    private static Method sSetQuickScaleEnabled;

    private SuperZoom() {
    }

    static int computeTileDpi(int requestedDpi, int nativeDpi) {
        int clampedNative = Math.min(Math.max(nativeDpi, MIN_TILE_DPI), MAX_TILE_DPI);
        return Math.max(requestedDpi, clampedNative);
    }

    static float[] computeZoomParams(float minScale, float curMax) {
        float superMax = Math.max(minScale * FIT_ZOOM_MULTIPLIER, Math.max(MIN_RAW_MAX_SCALE, curMax));
        if (superMax > ABS_MAX_SCALE) superMax = ABS_MAX_SCALE;
        float doubleTap = Math.min(superMax, Math.max(minScale * DOUBLE_TAP_MULTIPLIER, MIN_DOUBLE_TAP_SCALE));
        return new float[]{superMax, doubleTap};
    }

    /** Hooked at the start of SubsamplingScaleImageView.setMinimumTileDpi(int). */
    public static int tileDpi(View view, int requestedDpi) {
        if (view == null || !ModernUi.superZoom(view.getContext())) return requestedDpi;
        try {
            DisplayMetrics dm = view.getResources().getDisplayMetrics();
            float avg = (dm.xdpi + dm.ydpi) * 0.5f;
            int nativeDpi = avg >= 72f && avg <= 1200f ? Math.round(avg) : dm.densityDpi;
            return computeTileDpi(requestedDpi, nativeDpi);
        } catch (Throwable ignored) {
            return requestedDpi;
        }
    }

    /** Hooked at the start of SubsamplingScaleImageView.onReady(). */
    public static void onReady(View view) {
        if (view == null || !ModernUi.superZoom(view.getContext())) return;
        try {
            ensureMethods(view.getClass());
            float minScale = (Float) sGetMinScale.invoke(view);
            float curMax = (Float) sGetMaxScale.invoke(view);
            if (minScale <= 0f || Float.isNaN(minScale) || Float.isInfinite(minScale)) return;
            if (Float.isNaN(curMax) || Float.isInfinite(curMax)) curMax = 0f;
            float[] params = computeZoomParams(minScale, curMax);
            sSetMaxScale.invoke(view, params[0]);
            sSetDoubleTapZoomScale.invoke(view, params[1]);
            sSetDoubleTapZoomDuration.invoke(view, DOUBLE_TAP_DURATION_MS);
            sSetQuickScaleEnabled.invoke(view, Boolean.TRUE);
        } catch (Throwable ignored) {
        }
    }

    private static void ensureMethods(Class<?> type) throws NoSuchMethodException {
        if (sCachedClass == type) return;
        synchronized (SuperZoom.class) {
            if (sCachedClass == type) return;
            Method getMinScale = type.getMethod("getMinScale");
            Method getMaxScale = type.getMethod("getMaxScale");
            Method setMaxScale = type.getMethod("setMaxScale", float.class);
            Method setDoubleTapZoomScale = type.getMethod("setDoubleTapZoomScale", float.class);
            Method setDoubleTapZoomDuration = type.getMethod("setDoubleTapZoomDuration", int.class);
            Method setQuickScaleEnabled = type.getMethod("setQuickScaleEnabled", boolean.class);
            sGetMinScale = getMinScale;
            sGetMaxScale = getMaxScale;
            sSetMaxScale = setMaxScale;
            sSetDoubleTapZoomScale = setDoubleTapZoomScale;
            sSetDoubleTapZoomDuration = setDoubleTapZoomDuration;
            sSetQuickScaleEnabled = setQuickScaleEnabled;
            sCachedClass = type;
        }
    }
}
