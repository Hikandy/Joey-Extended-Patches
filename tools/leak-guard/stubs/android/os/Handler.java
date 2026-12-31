package android.os;

/** Minimal JVM stub for {@code android.os.Handler} used only by {@code MemoryLeakGuardTest}. */
public class Handler {
    public Handler() {
    }

    public Handler(Looper looper) {
    }

    public boolean post(Runnable r) {
        return false;
    }

    public boolean postDelayed(Runnable r, long delayMillis) {
        return false;
    }

    public boolean postAtTime(Runnable r, Object token, long uptimeMillis) {
        return false;
    }

    public void removeCallbacks(Runnable r) {
    }

    public void removeCallbacks(Runnable r, Object token) {
    }

    public void removeCallbacksAndMessages(Object token) {
    }
}
