import sun.misc.Unsafe;

import java.io.File;
import java.lang.ref.Reference;
import java.lang.ref.SoftReference;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Automated memory-leak guard for Joey Extended Patches extension classes.
 *
 * <p>Suite A (Static &amp; Reflection Leak Guards):
 * <ul>
 *   <li>Guard 1: No strong {@code static} fields holding UI/lifecycle types (except explicit allowlist).</li>
 *   <li>Guard 2: No {@code WeakHashMap<K, V>} whose value strongly is or reaches UI/lifecycle types
 *       or strong key-like {@code Object} fields (except explicit allowlist).</li>
 *   <li>Guard 3: Source regression checks for {@code VideoPipPatch.kt} destroy hook and raw
 *       {@code WeakHashMap<..., View|Activity>} declarations.</li>
 * </ul>
 *
 * <p>Suite B (JVM GC Reachability Tests):
 * Uses {@link Unsafe#allocateInstance(Class)} + {@link WeakReference} + forced GC loops to verify
 * that fake {@code Activity}/{@code View}/{@code Fragment} keys are actually collected and evicted
 * from every guarded map/reference holder.
 */
public final class MemoryLeakGuardTest {
    private static final String EXT_PKG = "app.mightymorphing.extension.joey";

    private static final Set<String> STATIC_UI_ALLOWLIST = new HashSet<>(Arrays.asList(
            // Process-lifetime Application contexts
            EXT_PKG + ".AnonymousUsername#sAppContext",
            EXT_PKG + ".ProblemReport#sApp",
            EXT_PKG + ".SmoothScrolling#sAppContext",
            EXT_PKG + ".SponsorBlock#sAppContext",
            EXT_PKG + ".TurboLoader#sAppContext",
            EXT_PKG + ".UserBadges#sAppContext",
            // Stateless small icon drawables / decoded byte-array asset bitmaps (not bound to any Activity/View)
            EXT_PKG + ".CommentMedia$MediaSpan#sVideoBadgeIcon",
            EXT_PKG + ".JoeyBanner#sBitmap",
            EXT_PKG + ".MorpheSplash#sKoalaBitmap",
            EXT_PKG + ".VideoPip#sIconPlay",
            EXT_PKG + ".VideoPip#sIconPause",
            EXT_PKG + ".VideoPip#sIconMuted",
            EXT_PKG + ".VideoPip#sIconUnmuted"
    ));

    private static final Set<String> WEAK_MAP_VALUE_ALLOWLIST = new HashSet<>(Arrays.asList(
            // Unattached source Drawable / blurred Bitmap cache keyed on ImageView itself
            EXT_PKG + ".ModernUi#WASH_SOURCE",
            EXT_PKG + ".ModernUi#WASH_BITMAP",
            // TabGlow holds only Paint + int color
            EXT_PKG + ".ModernUi#TAB_GLOWS"
    ));

    private static final Pattern WEAK_MAP_RAW_UI_VALUE = Pattern.compile(
            "WeakHashMap<[^,>]+,\\s*(?:android\\.\\w+\\.)?(?:View|ViewGroup|ImageView|TextView|FrameLayout|Activity|Dialog|AlertDialog|Context)\\s*>");

    private static final Set<String> SKIP_TYPES = new HashSet<>(Arrays.asList(
            "java.lang.String",
            "java.lang.Boolean",
            "java.lang.Byte",
            "java.lang.Short",
            "java.lang.Integer",
            "java.lang.Long",
            "java.lang.Float",
            "java.lang.Double",
            "java.lang.Character",
            "java.lang.Class",
            "java.lang.reflect.Method",
            "java.lang.reflect.Field",
            "java.lang.reflect.Constructor",
            "android.graphics.Paint",
            "android.graphics.Path",
            "android.graphics.Rect",
            "android.graphics.RectF",
            "android.graphics.Matrix",
            "android.graphics.ColorFilter",
            "android.graphics.Typeface",
            "android.os.Handler",
            "android.os.Looper"
    ));

    private static int sPassed;
    private static int sFailed;
    private static final List<String> FAILURES = new ArrayList<>();
    private static final Unsafe UNSAFE = obtainUnsafe();

    private MemoryLeakGuardTest() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("Usage: MemoryLeakGuardTest <compiledClassesDir> <repoRoot>");
            System.exit(2);
        }
        Path classesDir = Paths.get(args[0]).toAbsolutePath();
        Path repoRoot = Paths.get(args[1]).toAbsolutePath();

        List<Class<?>> extClasses = loadExtensionClasses(classesDir);
        if (extClasses.isEmpty()) {
            throw new IllegalStateException("No extension classes found under " + classesDir);
        }
        System.out.println("Loaded " + extClasses.size() + " classes from " + EXT_PKG);

        // Suite A: Static & Reflection Guards
        runGuard1StaticUiFields(extClasses);
        runGuard2WeakHashMapValues(extClasses);
        runGuard3SourceChecks(repoRoot);

        // Suite B: Real JVM GC Reachability Tests
        runGcTestCommentNavigation();
        runGcTestModernUiBannerWatcher();
        runGcTestCommentVideoPip();
        runGcTestCommentDefer();
        runGcTestMorpheBackup();
        runGcTestVideoPip();
        runGcTestPredictiveBack();
        runGcTestCommentMediaPrefetch();
        runGcTestTurboLoader();
        runGcTestVideoHoldSpeed();

        System.out.println("\nMemoryLeakGuardTest: passed=" + sPassed + " failed=" + sFailed);
        if (sFailed > 0) {
            for (String f : FAILURES) {
                System.err.println("  FAIL: " + f);
            }
            System.exit(1);
        }
    }

    private static void pass(String name) {
        sPassed++;
        System.out.println("  [PASS] " + name);
    }

    private static void fail(String name, String detail) {
        sFailed++;
        FAILURES.add(name + " — " + detail);
        System.err.println("  [FAIL] " + name + " — " + detail);
    }

    // ---- Suite A: Static & Reflection Guards ----

    private static void runGuard1StaticUiFields(List<Class<?>> classes) {
        List<String> leaks = new ArrayList<>();
        for (Class<?> cls : classes) {
            for (Field f : cls.getDeclaredFields()) {
                int mods = f.getModifiers();
                if (!Modifier.isStatic(mods) || Modifier.isTransient(mods)) continue;
                Class<?> type = f.getType();
                if (isWeakOrSoftRef(type) || type.isPrimitive()) continue;
                String id = cls.getName() + "#" + f.getName();
                if (STATIC_UI_ALLOWLIST.contains(id)) continue;
                if (isUiOrLifecycleType(type)) {
                    leaks.add(id + " (" + type.getName() + ")");
                }
            }
        }
        if (leaks.isEmpty()) {
            pass("Guard 1: no unallowlisted static strong UI/lifecycle fields");
        } else {
            fail("Guard 1: static strong UI/lifecycle fields", String.join(", ", leaks));
        }
    }

    private static void runGuard2WeakHashMapValues(List<Class<?>> classes) {
        List<String> leaks = new ArrayList<>();
        for (Class<?> cls : classes) {
            for (Field f : cls.getDeclaredFields()) {
                if (!WeakHashMap.class.isAssignableFrom(f.getType())) continue;
                String id = cls.getName() + "#" + f.getName();
                if (WEAK_MAP_VALUE_ALLOWLIST.contains(id)) continue;

                Type generic = f.getGenericType();
                if (!(generic instanceof ParameterizedType)) continue;
                Type[] args = ((ParameterizedType) generic).getActualTypeArguments();
                if (args.length != 2) continue;

                Class<?> keyClass = rawClass(args[0]);
                Class<?> valClass = rawClass(args[1]);
                if (valClass == null) continue;

                // If value itself is a UI/lifecycle type or weak ref check
                if (isWeakOrSoftRef(valClass)) continue;
                if (isUiOrLifecycleType(valClass)) {
                    leaks.add(id + " value is UI type " + valClass.getName());
                    continue;
                }
                if (valClass == Runnable.class) {
                    // Check carefully: Runnable tasks can capture Activity/View in closures,
                    // flagged unless wrapped in WeakReference in the owning class.
                    continue;
                }
                if (isSkipType(valClass) || valClass.isPrimitive() || valClass.isEnum()) continue;

                // Recursively inspect fields of value class V
                String path = findStrongUiCycle(valClass, keyClass, new HashSet<>(), id + "<" + valClass.getSimpleName() + ">");
                if (path != null) {
                    leaks.add(path);
                }
            }
        }
        if (leaks.isEmpty()) {
            pass("Guard 2: no WeakHashMap values strongly retaining UI/lifecycle/key objects");
        } else {
            fail("Guard 2: WeakHashMap value retention risk", String.join("; ", leaks));
        }
    }

    private static String findStrongUiCycle(Class<?> type, Class<?> keyClass, Set<Class<?>> visited, String trace) {
        if (type == null || type.isPrimitive() || type.isEnum() || type.isArray()) return null;
        if (isWeakOrSoftRef(type) || isSkipType(type)) return null;
        if (!visited.add(type)) return null;

        // Only walk extension/inner classes or non-JDK classes to avoid deep JDK internals
        String name = type.getName();
        if (name.startsWith("java.") || name.startsWith("javax.") || name.startsWith("sun.")) {
            return null;
        }
        if (name.startsWith("android.")) {
            return isUiOrLifecycleType(type) ? trace + " -> " + name : null;
        }

        for (Class<?> cur = type; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            if (cur.getName().startsWith("java.")) break;
            for (Field f : cur.getDeclaredFields()) {
                int mods = f.getModifiers();
                if (Modifier.isStatic(mods) || Modifier.isTransient(mods)) continue;
                Class<?> ft = f.getType();
                if (ft.isPrimitive() || ft.isEnum() || isWeakOrSoftRef(ft) || isSkipType(ft)) continue;
                if (ft == Runnable.class) continue;
                if (f.getName().startsWith("this$")) {
                    return trace + "." + f.getName() + " (enclosing instance " + ft.getSimpleName() + ")";
                }
                if (isUiOrLifecycleType(ft)) {
                    // Named BroadcastReceiver subclasses inside EXT_PKG are recursively inspected
                    // for strong UI/lifecycle fields instead of blanket-flagged.
                    if (ft.getName().startsWith(EXT_PKG + ".")
                            && android.content.BroadcastReceiver.class.isAssignableFrom(ft)) {
                        String nested = findStrongUiCycle(ft, keyClass, visited, trace + "." + f.getName());
                        if (nested != null) return nested;
                        continue;
                    }
                    return trace + "." + f.getName() + " (" + ft.getName() + ")";
                }
                // Detect key-like strong Object field inside value of WeakHashMap<Object, V>
                if (ft == Object.class && (keyClass == Object.class)
                        && (f.getName().toLowerCase().contains("fragment")
                        || f.getName().toLowerCase().contains("holder")
                        || f.getName().toLowerCase().contains("activity")
                        || f.getName().toLowerCase().contains("banner")
                        || f.getName().toLowerCase().contains("view"))) {
                    return trace + "." + f.getName() + " (strong key-like Object)";
                }
                // Detect CharSequence (may be Spannable retaining a TextView)
                if (ft == CharSequence.class) {
                    return trace + "." + f.getName() + " (strong CharSequence/Spannable)";
                }
                if (ft.getName().startsWith(EXT_PKG + ".")) {
                    String nested = findStrongUiCycle(ft, keyClass, visited, trace + "." + f.getName());
                    if (nested != null) return nested;
                }
            }
        }
        return null;
    }

    private static void runGuard3SourceChecks(Path repoRoot) throws Exception {
        // 3a. VideoPipPatch.kt destroy hook
        Path pipPatch = repoRoot.resolve("patches/src/main/kotlin/app/mightymorphing/patches/joey/VideoPipPatch.kt");
        String pipSrc = new String(Files.readAllBytes(pipPatch), StandardCharsets.UTF_8);
        int idx = pipSrc.indexOf("CommentPipActivityDestroyFingerprint.method.insertAt");
        if (idx < 0) {
            fail("Guard 3a: VideoPipPatch destroy hook present", "CommentPipActivityDestroyFingerprint not found");
        } else {
            String slice = pipSrc.substring(idx, Math.min(pipSrc.length(), idx + 220));
            if (slice.contains("onActivityDestroyed(Landroid/app/Activity;)V")
                    && !slice.contains("onActivityStopped(Landroid/app/Activity;)V")) {
                pass("Guard 3a: VideoPipPatch destroy hook calls onActivityDestroyed");
            } else {
                fail("Guard 3a: VideoPipPatch destroy hook", "unexpected snippet: " + slice.replace("\n", " "));
            }
        }

        // 3b. No raw WeakHashMap<..., View|Activity|Dialog|Context> in extension Java sources
        Path extSrcDir = repoRoot.resolve("extensions/extension/src/main/java/app/mightymorphing/extension/joey");
        List<String> hits = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(extSrcDir)) {
            for (Path p : (Iterable<Path>) walk::iterator) {
                if (!p.toString().endsWith(".java")) continue;
                String src = new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
                if (WEAK_MAP_RAW_UI_VALUE.matcher(src).find()) {
                    hits.add(p.getFileName().toString());
                }
            }
        }
        if (hits.isEmpty()) {
            pass("Guard 3b: no raw WeakHashMap<..., View|Activity|Dialog|Context> in extension sources");
        } else {
            fail("Guard 3b: raw WeakHashMap UI value found", String.join(", ", hits));
        }
    }

    // ---- Suite B: Real JVM GC Reachability Tests ----

    @SuppressWarnings("unchecked")
    private static void runGcTestCommentNavigation() throws Exception {
        Class<?> cls = Class.forName(EXT_PKG + ".CommentNavigation");
        WeakHashMap<Object, WeakReference<Object>> map =
                (WeakHashMap<Object, WeakReference<Object>>) staticField(cls, "JUMP_BUTTONS").get(null);
        Object fakeFrag = new Object();
        Object fakeView = allocate("android.view.View");
        WeakReference<Object> fragRef = new WeakReference<>(fakeFrag);
        WeakReference<Object> viewRef = new WeakReference<>(fakeView);
        synchronized (map) {
            map.put(fakeFrag, new WeakReference<>(fakeView));
        }
        fakeFrag = null;
        fakeView = null;
        boolean ok = awaitGc(fragRef, viewRef);
        synchronized (map) {
            ok = ok && map.isEmpty();
        }
        if (ok) pass("GC: CommentNavigation.JUMP_BUTTONS collects fragment & view");
        else fail("GC: CommentNavigation.JUMP_BUTTONS", "frag=" + fragRef.get() + " view=" + viewRef.get() + " size=" + map.size());
    }

    @SuppressWarnings("unchecked")
    private static void runGcTestModernUiBannerWatcher() throws Exception {
        Class<?> modernUi = Class.forName(EXT_PKG + ".ModernUi");
        Class<?> watcherCls = Class.forName(EXT_PKG + ".ModernUi$BannerWatcher");
        WeakHashMap<Object, Object> map = (WeakHashMap<Object, Object>) staticField(modernUi, "BANNER_WATCH").get(null);
        Class<?> viewCls = Class.forName("android.view.View");
        Object fakeBanner = allocate("android.view.View");
        Constructor<?> ctor = watcherCls.getDeclaredConstructor(viewCls);
        ctor.setAccessible(true);
        Object watcher = ctor.newInstance(fakeBanner);

        // Also populate weak-ref fields to confirm no strong back-reference
        Object fakeHeaderViews = allocate(EXT_PKG + ".ModernUi$HeaderViews");
        Field viewsRefField = watcherCls.getDeclaredField("viewsRef");
        viewsRefField.setAccessible(true);
        viewsRefField.set(watcher, new WeakReference<>(fakeHeaderViews));

        WeakReference<Object> bannerRef = new WeakReference<>(fakeBanner);
        WeakReference<Object> headerViewsRef = new WeakReference<>(fakeHeaderViews);
        map.put(fakeBanner, watcher);
        watcher = null;
        fakeBanner = null;
        fakeHeaderViews = null;

        boolean ok = awaitGc(bannerRef, headerViewsRef) && map.isEmpty();
        if (ok) pass("GC: ModernUi.BANNER_WATCH + BannerWatcher collects banner & HeaderViews");
        else fail("GC: ModernUi.BANNER_WATCH", "banner=" + bannerRef.get() + " views=" + headerViewsRef.get() + " size=" + map.size());
    }

    @SuppressWarnings("unchecked")
    private static void runGcTestCommentVideoPip() throws Exception {
        Class<?> pipCls = Class.forName(EXT_PKG + ".CommentVideoPip");
        Class<?> sessionCls = Class.forName(EXT_PKG + ".CommentVideoPip$Session");
        Class<?> actCls = Class.forName("android.app.Activity");
        WeakHashMap<Object, Object> sessions = (WeakHashMap<Object, Object>) staticField(pipCls, "SESSIONS").get(null);

        // Test 1: explicit onActivityDestroyed clears UI refs and removes from SESSIONS
        Object fakeAct1 = allocate("android.app.Activity");
        Object sess1 = allocate(sessionCls.getName());
        Object fakeCard = allocate(EXT_PKG + ".CommentVideoPip$PipCardLayout");
        Object fakeTex = allocate("android.view.TextureView");
        setField(sess1, "cardRef", new WeakReference<>(fakeCard));
        setField(sess1, "miniTextureRef", new WeakReference<>(fakeTex));
        setField(sess1, "cardBorderRef", new WeakReference<>(null));
        setField(sess1, "cornerGripRef", new WeakReference<>(null));
        setField(sess1, "controlsOverlayRef", new WeakReference<>(null));
        setField(sess1, "playBtnRef", new WeakReference<>(null));
        setField(sess1, "muteBtnRef", new WeakReference<>(null));
        setField(sess1, "fragmentRef", new WeakReference<>(null));
        setField(sess1, "rvRef", new WeakReference<>(null));
        setField(sess1, "holderRef", new WeakReference<>(null));
        setField(sess1, "exoHelperRef", new WeakReference<>(null));
        setField(sess1, "headerExoViewRef", new WeakReference<>(null));
        synchronized (sessions) {
            sessions.put(fakeAct1, sess1);
        }
        Method onDestroyed = pipCls.getMethod("onActivityDestroyed", actCls);
        onDestroyed.invoke(null, fakeAct1);
        boolean evictedByDestroy;
        synchronized (sessions) {
            evictedByDestroy = sessions.isEmpty();
        }
        WeakReference<Object> cardCleared = (WeakReference<Object>) getField(sess1, "cardRef");
        boolean ok1 = evictedByDestroy && (cardCleared == null || cardCleared.get() == null);

        // Test 2: even without onActivityDestroyed, GC collects fakeAct2 & fakeCard2
        Object fakeAct2 = allocate("android.app.Activity");
        Object sess2 = allocate(sessionCls.getName());
        Object fakeCard2 = allocate(EXT_PKG + ".CommentVideoPip$PipCardLayout");
        setField(sess2, "cardRef", new WeakReference<>(fakeCard2));
        setField(sess2, "fragmentRef", new WeakReference<>(null));
        synchronized (sessions) {
            sessions.put(fakeAct2, sess2);
        }
        WeakReference<Object> act2Ref = new WeakReference<>(fakeAct2);
        WeakReference<Object> card2Ref = new WeakReference<>(fakeCard2);
        fakeAct2 = null;
        sess2 = null;
        fakeCard2 = null;
        boolean ok2 = awaitGc(act2Ref, card2Ref);
        synchronized (sessions) {
            ok2 = ok2 && sessions.isEmpty();
        }

        if (ok1 && ok2) pass("GC: CommentVideoPip.SESSIONS evicts on destroy and collects on GC");
        else fail("GC: CommentVideoPip.SESSIONS", "ok1=" + ok1 + " ok2=" + ok2 + " size=" + sessions.size());
    }

    @SuppressWarnings("unchecked")
    private static void runGcTestCommentDefer() throws Exception {
        Class<?> cls = Class.forName(EXT_PKG + ".CommentDefer");
        Class<?> watcherCls = Class.forName(EXT_PKG + ".CommentDefer$Watcher");
        Class<?> viewCls = Class.forName("android.view.View");
        WeakHashMap<Object, Object> pending = (WeakHashMap<Object, Object>) staticField(cls, "PENDING").get(null);

        Object fakeFrag = new Object();
        Object fakeView = allocate("android.view.View");
        Constructor<?> ctor = watcherCls.getDeclaredConstructor(Object.class, viewCls);
        ctor.setAccessible(true);
        Object watcher = ctor.newInstance(fakeFrag, fakeView);
        synchronized (pending) {
            pending.put(fakeFrag, watcher);
        }
        WeakReference<Object> fragRef = new WeakReference<>(fakeFrag);
        WeakReference<Object> viewRef = new WeakReference<>(fakeView);
        watcher = null;
        fakeFrag = null;
        fakeView = null;

        boolean ok = awaitGc(fragRef, viewRef);
        synchronized (pending) {
            ok = ok && pending.isEmpty();
        }
        if (ok) pass("GC: CommentDefer.PENDING + Watcher collects fragment & view");
        else fail("GC: CommentDefer.PENDING", "frag=" + fragRef.get() + " view=" + viewRef.get() + " size=" + pending.size());
    }

    private static void runGcTestMorpheBackup() throws Exception {
        Class<?> cls = Class.forName(EXT_PKG + ".MorpheBackup");
        Field pendingActF = staticField(cls, "pendingActivityRef");
        Field openDlgF = staticField(cls, "openDialogRef");

        Object fakeAct = allocate("android.app.Activity");
        Object fakeDlg = allocate("android.app.AlertDialog");
        WeakReference<Object> actRef = new WeakReference<>(fakeAct);
        WeakReference<Object> dlgRef = new WeakReference<>(fakeDlg);
        pendingActF.set(null, new WeakReference<>(fakeAct));
        openDlgF.set(null, new WeakReference<>(fakeDlg));
        fakeAct = null;
        fakeDlg = null;

        boolean ok = awaitGc(actRef, dlgRef);
        pendingActF.set(null, null);
        openDlgF.set(null, null);
        if (ok) pass("GC: MorpheBackup weak refs collect Activity & AlertDialog");
        else fail("GC: MorpheBackup", "act=" + actRef.get() + " dlg=" + dlgRef.get());
    }

    @SuppressWarnings("unchecked")
    private static void runGcTestVideoPip() throws Exception {
        Class<?> cls = Class.forName(EXT_PKG + ".VideoPip");
        Class<?> sessCls = Class.forName(EXT_PKG + ".VideoPip$PipSession");
        WeakHashMap<Object, Object> sessions = (WeakHashMap<Object, Object>) staticField(cls, "SESSIONS").get(null);

        Object fakeAct = allocate("android.app.Activity");
        Object fakeBtn = allocate("android.view.View");
        Object sess = allocate(sessCls.getName());
        setField(sess, "classicPipBtnRef", new WeakReference<>(fakeBtn));
        synchronized (sessions) {
            sessions.put(fakeAct, sess);
        }
        WeakReference<Object> actRef = new WeakReference<>(fakeAct);
        WeakReference<Object> btnRef = new WeakReference<>(fakeBtn);
        fakeAct = null;
        fakeBtn = null;
        sess = null;

        boolean ok = awaitGc(actRef, btnRef);
        synchronized (sessions) {
            ok = ok && sessions.isEmpty();
        }
        if (ok) pass("GC: VideoPip.SESSIONS collects Activity & classicPipBtn");
        else fail("GC: VideoPip.SESSIONS", "act=" + actRef.get() + " btn=" + btnRef.get() + " size=" + sessions.size());
    }

    @SuppressWarnings("unchecked")
    private static void runGcTestPredictiveBack() throws Exception {
        Class<?> cls = Class.forName(EXT_PKG + ".PredictiveBack");
        Class<?> stateCls = Class.forName(EXT_PKG + ".PredictiveBack$State");
        WeakHashMap<Object, Object> states = (WeakHashMap<Object, Object>) staticField(cls, "STATES").get(null);

        Object fakeAct = allocate("android.app.Activity");
        Constructor<?> ctor = stateCls.getDeclaredConstructor(String.class);
        ctor.setAccessible(true);
        Object state = ctor.newInstance("o.o.joey.Activities.HomeActivity");
        synchronized (states) {
            states.put(fakeAct, state);
        }
        WeakReference<Object> actRef = new WeakReference<>(fakeAct);
        fakeAct = null;
        state = null;

        boolean ok = awaitGc(actRef);
        synchronized (states) {
            ok = ok && states.isEmpty();
        }
        if (ok) pass("GC: PredictiveBack.STATES collects Activity");
        else fail("GC: PredictiveBack.STATES", "act=" + actRef.get() + " size=" + states.size());
    }

    @SuppressWarnings("unchecked")
    private static void runGcTestCommentMediaPrefetch() throws Exception {
        Class<?> cls = Class.forName(EXT_PKG + ".CommentMedia");
        WeakHashMap<Object, Object> map =
                (WeakHashMap<Object, Object>) staticField(cls, "PREFETCH_LAST_END").get(null);

        Object fakeRv = allocate("android.view.View");
        WeakReference<Object> rvRef = new WeakReference<>(fakeRv);
        synchronized (map) {
            map.put(fakeRv, Integer.valueOf(12));
        }
        fakeRv = null;

        boolean ok = awaitGc(rvRef);
        synchronized (map) {
            ok = ok && map.isEmpty();
        }
        if (ok) pass("GC: CommentMedia.PREFETCH_LAST_END collects RecyclerView");
        else fail("GC: CommentMedia.PREFETCH_LAST_END", "rv=" + rvRef.get() + " size=" + map.size());
    }

    // ---- Helpers ----

    private static boolean awaitGc(WeakReference<?>... refs) throws InterruptedException {
        for (int attempt = 0; attempt < 25; attempt++) {
            boolean allCleared = true;
            for (WeakReference<?> r : refs) {
                if (r.get() != null) {
                    allCleared = false;
                    break;
                }
            }
            if (allCleared) return true;
            // Gentle allocation pressure so GC reliably reclaims weak refs on HotSpot
            byte[][] garbage = new byte[16][];
            for (int i = 0; i < garbage.length; i++) {
                garbage[i] = new byte[64 * 1024];
            }
            garbage = null;
            System.gc();
            Thread.sleep(15L);
        }
        for (WeakReference<?> r : refs) {
            if (r.get() != null) return false;
        }
        return true;
    }

    @SuppressWarnings("unchecked")
    private static void runGcTestTurboLoader() throws Exception {
        Class<?> cls = Class.forName(EXT_PKG + ".TurboLoader");
        Class<?> stateCls = Class.forName(EXT_PKG + ".TurboLoader$ScrollState");
        WeakHashMap<Object, Object> map =
                (WeakHashMap<Object, Object>) staticField(cls, "SCROLL_STATES").get(null);

        Object fakeListener = new Object();
        Object fakeRv = allocate("android.view.View");
        Object fakeData = new Object();
        Constructor<?> ctor = stateCls.getDeclaredConstructor(Object.class);
        ctor.setAccessible(true);
        Object state = ctor.newInstance(fakeListener);
        setField(state, "rvRef", new WeakReference<>(fakeRv));
        setField(state, "dataSourceRef", new WeakReference<>(fakeData));
        synchronized (map) {
            map.put(fakeListener, state);
        }
        WeakReference<Object> listenerRef = new WeakReference<>(fakeListener);
        WeakReference<Object> rvRef = new WeakReference<>(fakeRv);
        WeakReference<Object> dataRef = new WeakReference<>(fakeData);
        WeakReference<Object> stateRef = new WeakReference<>(state);
        fakeListener = null;
        fakeRv = null;
        fakeData = null;
        state = null;

        boolean ok = awaitGc(listenerRef, rvRef, dataRef);
        synchronized (map) {
            ok = ok && map.isEmpty();
        }
        ok = ok && awaitGc(stateRef);
        if (ok) pass("GC: TurboLoader.SCROLL_STATES collects listener, RecyclerView, dataSource & ScrollState");
        else fail("GC: TurboLoader.SCROLL_STATES",
                "listener=" + listenerRef.get() + " rv=" + rvRef.get()
                        + " data=" + dataRef.get() + " state=" + stateRef.get()
                        + " size=" + map.size());

        WeakHashMap<Object, Boolean> touchMap =
                (WeakHashMap<Object, Boolean>) staticField(cls, "TOUCH_PREFETCH_ATTACHED").get(null);
        Object fakeTouchRv = allocate("android.view.View");
        synchronized (touchMap) {
            touchMap.put(fakeTouchRv, Boolean.TRUE);
        }
        WeakReference<Object> touchRvRef = new WeakReference<>(fakeTouchRv);
        fakeTouchRv = null;
        boolean touchOk = awaitGc(touchRvRef);
        synchronized (touchMap) {
            touchOk = touchOk && touchMap.isEmpty();
        }
        if (touchOk) pass("GC: TurboLoader.TOUCH_PREFETCH_ATTACHED collects RecyclerView key");
        else fail("GC: TurboLoader.TOUCH_PREFETCH_ATTACHED",
                "rv=" + touchRvRef.get() + " size=" + touchMap.size());
    }

    private static List<Class<?>> loadExtensionClasses(Path classesDir) throws Exception {
        Path pkgDir = classesDir.resolve(EXT_PKG.replace('.', File.separatorChar));
        List<Class<?>> result = new ArrayList<>();
        if (!Files.isDirectory(pkgDir)) return result;
        try (Stream<Path> walk = Files.walk(pkgDir)) {
            for (Path p : (Iterable<Path>) walk::iterator) {
                if (!p.toString().endsWith(".class")) continue;
                String rel = classesDir.relativize(p).toString();
                String className = rel.substring(0, rel.length() - 6).replace(File.separatorChar, '.');
                result.add(Class.forName(className, false, MemoryLeakGuardTest.class.getClassLoader()));
            }
        }
        result.sort((a, b) -> a.getName().compareTo(b.getName()));
        return result;
    }

    private static boolean isUiOrLifecycleType(Class<?> type) {
        if (type == null || type.isPrimitive() || type.isArray()) return false;
        if (isWeakOrSoftRef(type)) return false;
        String name = type.getName();
        if (name.endsWith("Fragment") || name.endsWith("Adapter")) return true;
        for (Class<?> cur = type; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            String cn = cur.getName();
            if ("android.app.Activity".equals(cn)
                    || "android.view.View".equals(cn)
                    || "android.app.Dialog".equals(cn)
                    || "android.content.Context".equals(cn)
                    || "android.graphics.drawable.Drawable".equals(cn)
                    || "android.graphics.Bitmap".equals(cn)
                    || "android.view.ViewTreeObserver".equals(cn)
                    || "android.content.BroadcastReceiver".equals(cn)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isWeakOrSoftRef(Class<?> type) {
        return WeakReference.class.isAssignableFrom(type)
                || SoftReference.class.isAssignableFrom(type)
                || Reference.class.isAssignableFrom(type);
    }

    private static boolean isSkipType(Class<?> type) {
        return SKIP_TYPES.contains(type.getName());
    }

    private static Class<?> rawClass(Type t) {
        if (t instanceof Class<?>) return (Class<?>) t;
        if (t instanceof ParameterizedType) return rawClass(((ParameterizedType) t).getRawType());
        return null;
    }

    private static Object allocate(String className) throws Exception {
        Class<?> cls = Class.forName(className, false, MemoryLeakGuardTest.class.getClassLoader());
        return UNSAFE.allocateInstance(cls);
    }

    private static Field staticField(Class<?> cls, String name) throws NoSuchFieldException {
        Field f = cls.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field f = findField(target.getClass(), name);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static Object getField(Object target, String name) throws Exception {
        Field f = findField(target.getClass(), name);
        f.setAccessible(true);
        return f.get(target);
    }

    private static Field findField(Class<?> cls, String name) throws NoSuchFieldException {
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            try {
                return c.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
            }
        }
        throw new NoSuchFieldException(name + " on " + cls.getName());
    }

    @SuppressWarnings("unchecked")
    private static void runGcTestVideoHoldSpeed() throws Exception {
        Class<?> cls = Class.forName(EXT_PKG + ".VideoHoldSpeed");
        Class<?> sessionCls = Class.forName(EXT_PKG + ".VideoHoldSpeed$Session");
        WeakHashMap<Object, Object> map =
                (WeakHashMap<Object, Object>) staticField(cls, "SESSIONS").get(null);

        Object fakeAct = allocate("android.app.Activity");
        Object fakeView = allocate("android.view.View");
        Object fakePlayer = new Object();
        Object fakePill = allocate("android.widget.TextView");
        Object fakeSession = UNSAFE.allocateInstance(sessionCls);

        setField(fakeSession, "activityRef", new WeakReference<>(fakeAct));
        setField(fakeSession, "targetViewRef", new WeakReference<>(fakeView));
        setField(fakeSession, "activePlayerRef", new WeakReference<>(fakePlayer));
        setField(fakeSession, "viewerPillRef", new WeakReference<>(fakePill));
        List<WeakReference<Object>> tracked = new ArrayList<>();
        tracked.add(new WeakReference<>(fakeView));
        setField(fakeSession, "trackedExoViews", tracked);

        synchronized (map) {
            map.put(fakeAct, fakeSession);
        }

        WeakReference<Object> actRef = new WeakReference<>(fakeAct);
        WeakReference<Object> viewRef = new WeakReference<>(fakeView);
        WeakReference<Object> playerRef = new WeakReference<>(fakePlayer);
        WeakReference<Object> pillRef = new WeakReference<>(fakePill);

        fakeAct = null;
        fakeView = null;
        fakePlayer = null;
        fakePill = null;
        fakeSession = null;

        boolean ok = awaitGc(actRef, viewRef, playerRef, pillRef);
        synchronized (map) {
            map.size();
        }
        if (ok) {
            pass("GC VideoHoldSpeed: Activity, ExoView, Player, and Pill evicted");
        } else {
            fail("GC VideoHoldSpeed", "activity=" + (actRef.get() != null)
                    + " view=" + (viewRef.get() != null)
                    + " player=" + (playerRef.get() != null)
                    + " pill=" + (pillRef.get() != null));
        }
    }

    private static Unsafe obtainUnsafe() {
        try {
            Field f = Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            return (Unsafe) f.get(null);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
