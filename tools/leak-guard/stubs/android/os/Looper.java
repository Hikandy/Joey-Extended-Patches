package android.os;

/** Minimal JVM stub for {@code android.os.Looper} used only by {@code MemoryLeakGuardTest}. */
public final class Looper {
    private static final Looper MAIN = new Looper();

    private Looper() {
    }

    public static Looper getMainLooper() {
        return MAIN;
    }

    public static Looper myLooper() {
        return MAIN;
    }
}
