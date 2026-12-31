package android.graphics;

/**
 * Minimal JVM stub for {@code android.graphics.Rect} used only by {@code MemoryLeakGuardTest}
 * so classes with {@code private static final Rect ... = new Rect();} initialize cleanly on JDK.
 */
public final class Rect {
    public int left;
    public int top;
    public int right;
    public int bottom;

    public Rect() {
    }

    public Rect(int left, int top, int right, int bottom) {
        this.left = left;
        this.top = top;
        this.right = right;
        this.bottom = bottom;
    }
}
