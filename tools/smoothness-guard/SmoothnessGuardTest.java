import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Automated 120 Hz smoothness guard for Joey Extended Patches.
 *
 * <p>Suite A (Source, Patch &amp; Bytecode Smoothness Regression Guards):
 * <ul>
 *   <li>Guard 1: Critical 120 Hz {@code SmoothScrollingPatch.kt} hooks remain intact.</li>
 *   <li>Guard 2: Native open animations stay on by default, snappy open uses parallax hold, and
 *       no post-card gesture-vote click hijacking exists.</li>
 *   <li>Guard 3: {@code javap -c -p} bytecode audit verifies zero blocking waits, network calls,
 *       disk stream opens, or synchronous decode/encode work inside UI hot-path methods.</li>
 *   <li>Guard 4: Forbids broken {@code ImageView} private-field reflection, unmatched permanent
 *       {@code LAYER_TYPE_HARDWARE} calls, and {@code CallerRunsPolicy} on background executors.</li>
 *   <li>Guard 5: Verifies bounded thread pools, background priority, and key tuning constants.</li>
 * </ul>
 *
 * <p>Suite B (Live JVM 120 Hz Frame-Budget Micro-Benchmarks &amp; Invariants):
 * <ul>
 *   <li>{@code SmoothScrolling} fast-path defaults &amp; latency (&lt; 150 ms per 10,000 calls).</li>
 *   <li>{@code WhatsAppStickers} pure hot-path latency (&lt; 150 ms per 10,000 calls).</li>
 *   <li>{@code WhatsAppStickers} background daemon worker isolation.</li>
 * </ul>
 */
public final class SmoothnessGuardTest {
    private static final String EXT_PKG = "app.mightymorphing.extension.joey";
    private static final long HOT_PATH_BUDGET_MS = 150L;
    private static final int BENCH_ITERS = 10_000;

    private static final String[] REQUIRED_SMOOTH_HOOKS = {
            "resolveImageViewMaxDimension",
            "shouldUseSwipeBackLayer",
            "shouldSkipSwipeBackBuildLayer",
            "shouldSkipVideoSnapshot",
            "shouldDeferDragAutoplay",
            "onFeedScrolled",
            "onFeedScrollStateChanged",
            "onMarkReadNotify",
            "tryDisplayFromMemoryCache",
            "prepareDecodedBitmap",
            "configureDecodeOptions",
            "tuneFeedRecyclerView",
            "tuneCommentRecyclerView",
            "applyHighRefreshRate",
            "shouldAllowAutoplay",
            "configureExoPlayerBuilder",
    };

    private static final String[] FORBIDDEN_UI_CALLS = {
            "java/lang/Thread.sleep",
            "java/util/concurrent/CountDownLatch.await",
            "java/util/concurrent/Future.get",
            "java/lang/Object.wait",
            "java/net/URL.openConnection",
            "java/net/HttpURLConnection",
            "okhttp3/Call.execute",
            "java/io/FileInputStream.<init>",
            "java/io/FileOutputStream.<init>",
            "java/io/RandomAccessFile.<init>",
            "CommentMedia.readDiskCache",
            "CommentMedia.downloadNetwork",
            "CommentMedia.fetch",
            "CommentMedia.loadOrFetchBytesBlocking",
            "android/graphics/BitmapFactory.decode",
            "android/graphics/ImageDecoder.decode",
            "android/graphics/Movie.decode",
            "android/media/MediaMetadataRetriever",
            "android/graphics/Bitmap.compress",
            "WhatsAppStickers.encodeStickerWebp",
            "WhatsAppStickers.decodeMediaToFrames",
            "WhatsAppStickers.downloadDirectBlocking",
    };

    private static final Pattern INVOKE_LINE = Pattern.compile("invoke(?:static|virtual|special|interface)\\s+#\\d+\\s+//\\s+Method\\s+(.+)");

    private static int sPassed;
    private static int sFailed;
    private static final List<String> FAILURES = new ArrayList<>();

    private SmoothnessGuardTest() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("Usage: SmoothnessGuardTest <compiledClassesDir> <repoRoot>");
            System.exit(2);
        }
        Path classesDir = Paths.get(args[0]).toAbsolutePath();
        Path repoRoot = Paths.get(args[1]).toAbsolutePath();

        if (!Files.isDirectory(classesDir)) {
            throw new IllegalStateException("Compiled classes dir not found: " + classesDir);
        }

        // Suite A: Source, Patch & Bytecode Guards
        runGuard1SmoothScrollingHooks(repoRoot);
        runGuard2TransitionAndGestureInvariants(repoRoot);
        runGuard3BytecodeUiHotPathAudit(classesDir);
        runGuard4SourceAntiPatterns(repoRoot);
        runGuard5WorkerPoolAndConstantHygiene(classesDir, repoRoot);

        // Suite B: Live JVM 120 Hz Frame-Budget Micro-Benchmarks & Invariants
        runBenchSmoothScrollingFastPaths();
        runBenchWhatsAppStickersHotPaths();
        runBenchSettingsSearchHotPaths();
        runBenchVideoHoldSpeedHotPaths();
        runTestWhatsAppWorkerIsolation();

        System.out.println("\nSmoothnessGuardTest: passed=" + sPassed + " failed=" + sFailed);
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

    private static String readUtf8(Path path) throws Exception {
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
    }

    // ---- Suite A: Source, Patch & Bytecode Guards ----

    private static void runGuard1SmoothScrollingHooks(Path repoRoot) throws Exception {
        Path patchFile = repoRoot.resolve("patches/src/main/kotlin/app/mightymorphing/patches/joey/SmoothScrollingPatch.kt");
        if (!Files.isRegularFile(patchFile)) {
            fail("Guard 1: SmoothScrollingPatch.kt missing", patchFile.toString());
            return;
        }
        String src = readUtf8(patchFile);
        List<String> missing = new ArrayList<>();
        for (String hook : REQUIRED_SMOOTH_HOOKS) {
            if (!src.contains("$SMOOTH->" + hook + "(")) {
                missing.add(hook);
            }
        }
        if (missing.isEmpty()) {
            pass("Guard 1: all " + REQUIRED_SMOOTH_HOOKS.length + " SmoothScrollingPatch 120 Hz hooks intact");
        } else {
            fail("Guard 1: missing SmoothScrollingPatch hooks", String.join(", ", missing));
        }
    }

    private static void runGuard2TransitionAndGestureInvariants(Path repoRoot) throws Exception {
        List<String> issues = new ArrayList<>();
        Path turboLoader = repoRoot.resolve("extensions/extension/src/main/java/app/mightymorphing/extension/joey/TurboLoader.java");
        Path turboPatch = repoRoot.resolve("patches/src/main/kotlin/app/mightymorphing/patches/joey/TurboLoadingPatch.kt");
        Path navJava = repoRoot.resolve("extensions/extension/src/main/java/app/mightymorphing/extension/joey/CommentNavigation.java");
        Path navPatch = repoRoot.resolve("patches/src/main/kotlin/app/mightymorphing/patches/joey/CommentNavigationPatch.kt");

        if (Files.isRegularFile(turboLoader)) {
            String src = readUtf8(turboLoader);
            if (!src.contains("KEY_TURBO_FAST_OPEN = \"turbo_loading_fast_open_v2\"")) {
                issues.add("TurboLoader.KEY_TURBO_FAST_OPEN changed or missing");
            }
            if (!src.contains(".getBoolean(KEY_TURBO_FAST_OPEN, false)")) {
                issues.add("TurboLoader fast-open must default to false to preserve native smooth animations");
            }
        } else {
            issues.add("TurboLoader.java missing");
        }

        if (Files.isRegularFile(turboPatch)) {
            String src = readUtf8(turboPatch);
            if (!src.contains("morphe_turbo_open.xml") || !src.contains("morphe_turbo_hold.xml")) {
                issues.add("TurboLoadingPatch must pair morphe_turbo_open.xml with morphe_turbo_hold.xml");
            }
        } else {
            issues.add("TurboLoadingPatch.kt missing");
        }

        if (Files.isRegularFile(navJava)) {
            String src = readUtf8(navJava);
            if (src.contains("bindInstantOpenTargets") || src.contains("InstantOpenClickListener")) {
                issues.add("CommentNavigation.java contains reverted split-zone gesture hijack");
            }
        }
        if (Files.isRegularFile(navPatch)) {
            String src = readUtf8(navPatch);
            if (src.contains("bindInstantOpenTargets")) {
                issues.add("CommentNavigationPatch.kt contains reverted split-zone gesture hijack");
            }
        }

        if (issues.isEmpty()) {
            pass("Guard 2: native open animation defaults, parallax hold, and reverted gesture guard intact");
        } else {
            fail("Guard 2: transition/gesture smoothness invariant broken", String.join("; ", issues));
        }
    }

    private static void runGuard3BytecodeUiHotPathAudit(Path classesDir) throws Exception {
        Map<String, Set<String>> audited = new LinkedHashMap<>();
        audited.put("SmoothScrolling", new HashSet<>(Arrays.asList(
                "onFeedScrolled", "onFeedScrollStateChanged", "tryDisplayFromMemoryCache",
                "resolveImageViewMaxDimension", "shouldUseSwipeBackLayer", "shouldSkipSwipeBackBuildLayer",
                "shouldSkipVideoSnapshot", "shouldDeferDragAutoplay", "onMarkReadNotify",
                "applyHighRefreshRate")));
        audited.put("PostLayout", new HashSet<>(Arrays.asList("begin", "apply", "refresh", "classicPost")));
        audited.put("ModernFonts", new HashSet<>(Arrays.asList("fit", "fixed", "flair")));
        audited.put("CommentMedia", new HashSet<>(Arrays.asList(
                "bind", "touch", "onInlineLongPressTimeout", "peekRamCache")));
        audited.put("CommentMedia$MediaSpan", new HashSet<>(Arrays.asList(
                "draw", "getSize", "dragTo", "invalidateDrawable")));
        audited.put("CommentNavigation", new HashSet<>(Collections.singletonList("attachJumpButton")));
        audited.put("WhatsAppStickers", new HashSet<>(Arrays.asList(
                "onCommentGifLongPress", "onCreateViewerMenu", "onViewerMenuSelected", "isEnabled",
                "onViewerFragmentViewCreated", "onViewerExoStateChanged", "onViewerStaticOrGifLoaded")));
        audited.put("SettingsSearch", new HashSet<>(Arrays.asList(
                "attachToJoeySettings", "filterEntries", "pulseHighlightRow")));
        audited.put("VideoHoldSpeed", new HashSet<>(Arrays.asList(
                "onDispatchTouchEvent", "onExoViewSetPlayer", "onExoViewSetVisibility",
                "shouldSuppressPeek", "isEnabled")));

        String javap = new File(System.getProperty("java.home"), "bin/javap").getAbsolutePath();
        String pkgRel = EXT_PKG.replace('.', File.separatorChar);
        List<String> violations = new ArrayList<>();
        int methodsChecked = 0;

        for (Map.Entry<String, Set<String>> entry : audited.entrySet()) {
            String simpleClass = entry.getKey();
            Path classFile = classesDir.resolve(pkgRel).resolve(simpleClass + ".class");
            if (!Files.isRegularFile(classFile)) {
                violations.add("missing class file: " + simpleClass + ".class");
                continue;
            }
            String disassembly = runJavap(javap, classFile.toAbsolutePath().toString());
            Map<String, List<String>> callsByMethod = parseMethodInvocations(disassembly);
            for (String methodName : entry.getValue()) {
                List<String> calls = callsByMethod.get(methodName);
                if (calls == null) continue;
                methodsChecked++;
                for (String call : calls) {
                    for (String forbidden : FORBIDDEN_UI_CALLS) {
                        if (call.contains(forbidden)) {
                            violations.add(simpleClass + "." + methodName + " calls forbidden " + call);
                        }
                    }
                }
            }
        }

        if (violations.isEmpty() && methodsChecked > 0) {
            pass("Guard 3: bytecode audit verified " + methodsChecked + " UI hot-path methods have zero blocking/I/O/decode calls");
        } else {
            fail("Guard 3: UI hot-path blocking call detected",
                    violations.isEmpty() ? "no methods audited" : String.join("; ", violations));
        }
    }

    private static String runJavap(String javap, String classPath) throws Exception {
        Process proc = new ProcessBuilder(javap, "-c", "-p", classPath)
                .redirectErrorStream(true)
                .start();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (InputStream in = proc.getInputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) baos.write(buf, 0, n);
        }
        int exit = proc.waitFor();
        if (exit != 0) {
            throw new IllegalStateException("javap failed (" + exit + ") for " + classPath);
        }
        return new String(baos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static Map<String, List<String>> parseMethodInvocations(String javapOutput) {
        Map<String, List<String>> result = new HashMap<>();
        String currentMethod = null;
        boolean inCode = false;
        Pattern methodHeader = Pattern.compile("^\\s{2}(?:public |private |protected |static |final |synchronized |native |abstract )*[^\\s(]+\\s+([A-Za-z0-9_$<>]+)\\([^)]*\\)");
        for (String line : javapOutput.split("\\r?\\n")) {
            if (line.equals("}")) {
                currentMethod = null;
                inCode = false;
                continue;
            }
            if (line.startsWith("  ") && !line.startsWith("    ") && line.contains("(") && line.endsWith(";")) {
                Matcher mh = methodHeader.matcher(line);
                if (mh.find()) {
                    currentMethod = mh.group(1);
                    result.computeIfAbsent(currentMethod, k -> new ArrayList<>());
                }
                inCode = false;
                continue;
            }
            if (currentMethod != null && line.trim().equals("Code:")) {
                inCode = true;
                continue;
            }
            if (currentMethod != null && inCode) {
                if (line.startsWith("      Exception table:") || line.startsWith("      LineNumberTable:")
                        || line.startsWith("      StackMapTable:")) {
                    inCode = false;
                    continue;
                }
                Matcher im = INVOKE_LINE.matcher(line);
                if (im.find()) {
                    result.get(currentMethod).add(im.group(1));
                }
            }
        }
        return result;
    }

    private static void runGuard4SourceAntiPatterns(Path repoRoot) throws Exception {
        Path srcDir = repoRoot.resolve("extensions/extension/src/main/java");
        if (!Files.isDirectory(srcDir)) {
            fail("Guard 4: extension source dir missing", srcDir.toString());
            return;
        }
        List<String> issues = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(srcDir)) {
            List<Path> javaFiles = new ArrayList<>();
            walk.filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".java")).forEach(javaFiles::add);
            for (Path file : javaFiles) {
                String src = readUtf8(file);
                String rel = repoRoot.relativize(file).toString();
                if (src.contains("getDeclaredField(\"mMaxWidth\")") || src.contains("getDeclaredField(\"mMaxHeight\")")) {
                    issues.add(rel + ": broken ImageView.mMaxWidth/mMaxHeight reflection");
                }
                if (src.contains("CallerRunsPolicy")) {
                    issues.add(rel + ": CallerRunsPolicy can dump background tasks onto the UI thread");
                }
                if (src.contains("LAYER_TYPE_HARDWARE") && !src.contains("LAYER_TYPE_NONE")) {
                    issues.add(rel + ": LAYER_TYPE_HARDWARE without matching LAYER_TYPE_NONE cleanup");
                }
            }
        }
        if (issues.isEmpty()) {
            pass("Guard 4: no broken ImageView reflection, unmatched hardware layers, or CallerRunsPolicy");
        } else {
            fail("Guard 4: smoothness anti-pattern found", String.join("; ", issues));
        }
    }

    private static long getStaticLong(Class<?> cls, String name) throws Exception {
        Field f = cls.getDeclaredField(name);
        f.setAccessible(true);
        return f.getLong(null);
    }

    private static int getStaticInt(Class<?> cls, String name) throws Exception {
        Field f = cls.getDeclaredField(name);
        f.setAccessible(true);
        return f.getInt(null);
    }

    private static void runGuard5WorkerPoolAndConstantHygiene(Path classesDir, Path repoRoot) throws Exception {
        List<String> issues = new ArrayList<>();
        Class<?> smoothCls = Class.forName(EXT_PKG + ".SmoothScrolling");
        long autoplayDelay = getStaticLong(smoothCls, "AUTOPLAY_IDLE_DELAY_MS");
        int maxDecodeThreads = getStaticInt(smoothCls, "MAX_DECODE_THREADS");
        int minCacheBytes = getStaticInt(smoothCls, "MIN_CACHE_BYTES");
        int feedPoolMax = getStaticInt(smoothCls, "FEED_POOL_MAX");
        int commentPoolMax = getStaticInt(smoothCls, "COMMENT_POOL_MAX");
        if (autoplayDelay < 200L) issues.add("AUTOPLAY_IDLE_DELAY_MS=" + autoplayDelay + " (<200)");
        if (maxDecodeThreads > 8) issues.add("MAX_DECODE_THREADS=" + maxDecodeThreads + " (>8)");
        if (minCacheBytes < 16 * 1024 * 1024) issues.add("MIN_CACHE_BYTES=" + minCacheBytes + " (<16MB)");
        if (feedPoolMax < 16) issues.add("FEED_POOL_MAX=" + feedPoolMax + " (<16)");
        if (commentPoolMax < 20) issues.add("COMMENT_POOL_MAX=" + commentPoolMax + " (<20)");

        Class<?> commentMediaCls = Class.forName(EXT_PKG + ".CommentMedia");
        for (String poolName : new String[]{"LOADER", "MEDIA_POOL", "POSTER_POOL"}) {
            Field f = commentMediaCls.getDeclaredField(poolName);
            f.setAccessible(true);
            Object pool = f.get(null);
            if (!(pool instanceof ThreadPoolExecutor)) {
                issues.add("CommentMedia." + poolName + " is not a ThreadPoolExecutor");
            } else {
                ThreadPoolExecutor exec = (ThreadPoolExecutor) pool;
                if (exec.getCorePoolSize() > 8 || exec.getMaximumPoolSize() > 8) {
                    issues.add("CommentMedia." + poolName + " exceeds 8 threads (" + exec.getMaximumPoolSize() + ")");
                }
            }
        }

        Class<?> waCls = Class.forName(EXT_PKG + ".WhatsAppStickers");
        Method workerM = waCls.getDeclaredMethod("workerForTest");
        workerM.setAccessible(true);
        ThreadPoolExecutor waExec = (ThreadPoolExecutor) workerM.invoke(null);
        if (waExec.getCorePoolSize() != 1 || waExec.getMaximumPoolSize() != 1) {
            issues.add("WhatsAppStickers worker must be 1/1, got " + waExec.getCorePoolSize() + "/" + waExec.getMaximumPoolSize());
        }

        Class<?> ssCls = Class.forName(EXT_PKG + ".SettingsSearch");
        Method indexerM = ssCls.getDeclaredMethod("indexerForTest");
        indexerM.setAccessible(true);
        ThreadPoolExecutor ssExec = (ThreadPoolExecutor) indexerM.invoke(null);
        if (ssExec.getCorePoolSize() != 1 || ssExec.getMaximumPoolSize() != 1) {
            issues.add("SettingsSearch indexer must be 1/1, got " + ssExec.getCorePoolSize() + "/" + ssExec.getMaximumPoolSize());
        }

        if (issues.isEmpty()) {
            pass("Guard 5: SmoothScrolling constants, CommentMedia pools (<=8), WhatsAppStickers (1/1), and SettingsSearch (1/1) verified");
        } else {
            fail("Guard 5: worker/constant hygiene failure", String.join("; ", issues));
        }
    }

    // ---- Suite B: Live JVM 120 Hz Frame-Budget Micro-Benchmarks & Invariants ----

    private static void runBenchSmoothScrollingFastPaths() throws Exception {
        Class<?> cls = Class.forName(EXT_PKG + ".SmoothScrolling");
        Method isEnabled = cls.getMethod("isEnabled", android.content.Context.class);
        Method useLayer = cls.getMethod("shouldUseSwipeBackLayer", boolean.class);
        Method skipBuild = cls.getMethod("shouldSkipSwipeBackBuildLayer");
        Method fadeFromCache = cls.getMethod("fadeFromCache", boolean.class);
        Method resetBeforeLoad = cls.getMethod("resetViewBeforeLoading", boolean.class);
        Method deferDrag = cls.getMethod("shouldDeferDragAutoplay");
        Method resolveMaxDim = cls.getMethod("resolveImageViewMaxDimension", Object.class, String.class);

        if (!Boolean.TRUE.equals(isEnabled.invoke(null, (Object) null))) {
            fail("Bench SmoothScrolling defaults", "isEnabled(null) should be true");
            return;
        }
        if (!Boolean.FALSE.equals(useLayer.invoke(null, Boolean.TRUE))) {
            fail("Bench SmoothScrolling defaults", "shouldUseSwipeBackLayer(true) should be false");
            return;
        }
        if (!Boolean.TRUE.equals(skipBuild.invoke(null))) {
            fail("Bench SmoothScrolling defaults", "shouldSkipSwipeBackBuildLayer() should be true");
            return;
        }
        if (!Boolean.FALSE.equals(fadeFromCache.invoke(null, Boolean.TRUE))) {
            fail("Bench SmoothScrolling defaults", "fadeFromCache(true) should be false");
            return;
        }
        if (!Boolean.FALSE.equals(resetBeforeLoad.invoke(null, Boolean.TRUE))) {
            fail("Bench SmoothScrolling defaults", "resetViewBeforeLoading(true) should be false");
            return;
        }

        // Warmup
        for (int i = 0; i < 500; i++) {
            resolveMaxDim.invoke(null, null, "mMaxWidth");
            deferDrag.invoke(null);
        }

        long startNs = System.nanoTime();
        int sink = 0;
        for (int i = 0; i < BENCH_ITERS; i++) {
            sink += (Integer) resolveMaxDim.invoke(null, null, "mMaxWidth");
            if (Boolean.TRUE.equals(deferDrag.invoke(null))) sink++;
        }
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs);
        if (elapsedMs <= HOT_PATH_BUDGET_MS && sink >= 0) {
            pass("Bench SmoothScrolling hot paths: " + BENCH_ITERS + " iters in " + elapsedMs + " ms (budget " + HOT_PATH_BUDGET_MS + " ms)");
        } else {
            fail("Bench SmoothScrolling hot paths", "took " + elapsedMs + " ms (budget " + HOT_PATH_BUDGET_MS + " ms)");
        }
    }

    private static void runBenchWhatsAppStickersHotPaths() throws Exception {
        Class<?> cls = Class.forName(EXT_PKG + ".WhatsAppStickers");
        Method isEnabled = cls.getMethod("isEnabled", android.content.Context.class);
        Method isSafe = cls.getDeclaredMethod("isSafeAssetSegment", String.class);
        isSafe.setAccessible(true);
        Method displayed = cls.getDeclaredMethod("computeDisplayedStickerFiles", List.class);
        displayed.setAccessible(true);
        Method isCandidate = cls.getDeclaredMethod("isStickerCandidateUrl", String.class);
        isCandidate.setAccessible(true);

        List<String> oneSticker = Collections.singletonList("sticker_1.webp");
        // Warmup
        for (int i = 0; i < 500; i++) {
            isEnabled.invoke(null, (Object) null);
            isSafe.invoke(null, "sticker_1.webp");
            displayed.invoke(null, oneSticker);
            isCandidate.invoke(null, "https://media.giphy.com/media/abc/200.webp");
        }

        long startNs = System.nanoTime();
        int sink = 0;
        for (int i = 0; i < BENCH_ITERS; i++) {
            if (Boolean.TRUE.equals(isEnabled.invoke(null, (Object) null))) sink++;
            if (Boolean.TRUE.equals(isSafe.invoke(null, "sticker_1.webp"))) sink++;
            @SuppressWarnings("unchecked")
            List<String> list = (List<String>) displayed.invoke(null, oneSticker);
            sink += list.size();
            if (Boolean.TRUE.equals(isCandidate.invoke(null, "https://media.giphy.com/media/abc/200.webp"))) sink++;
        }
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs);
        if (elapsedMs <= HOT_PATH_BUDGET_MS && sink > 0) {
            pass("Bench WhatsAppStickers hot paths: " + BENCH_ITERS + " iters in " + elapsedMs + " ms (budget " + HOT_PATH_BUDGET_MS + " ms)");
        } else {
            fail("Bench WhatsAppStickers hot paths", "took " + elapsedMs + " ms (budget " + HOT_PATH_BUDGET_MS + " ms)");
        }
    }

    private static void runBenchSettingsSearchHotPaths() throws Exception {
        Class<?> ssCls = Class.forName(EXT_PKG + ".SettingsSearch");
        Class<?> entryCls = Class.forName(EXT_PKG + ".SettingsSearch$SettingEntry");
        java.lang.reflect.Constructor<?> ctor = entryCls.getDeclaredConstructor(
                boolean.class, String.class, String.class, String.class, String.class, String.class);
        ctor.setAccessible(true);
        List<Object> entries = new ArrayList<>(150);
        for (int i = 0; i < 150; i++) {
            entries.add(ctor.newInstance(
                    i % 3 == 0,
                    i % 2 == 0 ? "Media" : "Comments",
                    "Setting option " + i + (i == 42 ? " WhatsApp sticker export" : ""),
                    "Description subtitle for toggle number " + i,
                    i == 42 ? "gif webp animated" : "scroll cache theme font",
                    null));
        }
        Method filterM = ssCls.getDeclaredMethod("filterEntries", List.class, String.class);
        filterM.setAccessible(true);

        // Warmup
        for (int i = 0; i < 100; i++) {
            filterM.invoke(null, entries, "whatsapp sticker");
        }
        long startNs = System.nanoTime();
        int sink = 0;
        for (int i = 0; i < 2000; i++) {
            @SuppressWarnings("unchecked")
            List<Object> hits = (List<Object>) filterM.invoke(null, entries, i % 2 == 0 ? "whatsapp sticker" : "media 42");
            sink += hits.size();
        }
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs);
        if (elapsedMs <= HOT_PATH_BUDGET_MS && sink > 0) {
            pass("Bench SettingsSearch filterEntries: 2000 queries x 150 entries in " + elapsedMs + " ms (budget " + HOT_PATH_BUDGET_MS + " ms)");
        } else {
            fail("Bench SettingsSearch filterEntries", "took " + elapsedMs + " ms (budget " + HOT_PATH_BUDGET_MS + " ms)");
        }
    }

    private static void runBenchVideoHoldSpeedHotPaths() throws Exception {
        Class<?> cls = Class.forName(EXT_PKG + ".VideoHoldSpeed");
        Method isEnabled = cls.getMethod("isEnabled", android.content.Context.class);
        Method isEdge = cls.getMethod("isInEdgeGuard", float.class, int.class, float.class);
        Method inSlop = cls.getMethod("isWithinHoldSlop", float.class, float.class, float.class);
        Method formatPill = cls.getMethod("formatSpeedPillText", float.class);
        Method suppressPeek = cls.getMethod("shouldSuppressPeek", android.view.View.class);

        if (!Boolean.TRUE.equals(isEnabled.invoke(null, (Object) null))) {
            fail("Bench VideoHoldSpeed defaults", "isEnabled(null) should be true");
            return;
        }
        String pill = (String) formatPill.invoke(null, 2.0f);
        if (!"2\u00D7 \u25B6\u25B6".equals(pill)) {
            fail("Bench VideoHoldSpeed pill text", "unexpected pill=" + pill);
            return;
        }

        // Warmup
        for (int i = 0; i < 200; i++) {
            isEnabled.invoke(null, (Object) null);
            isEdge.invoke(null, 500f, 1080, 72f);
            inSlop.invoke(null, 3f, 4f, 24f);
            formatPill.invoke(null, 2.0f);
            suppressPeek.invoke(null, (Object) null);
        }
        long startNs = System.nanoTime();
        int sink = 0;
        for (int i = 0; i < BENCH_ITERS; i++) {
            if (Boolean.TRUE.equals(isEnabled.invoke(null, (Object) null))) sink++;
            if (!Boolean.TRUE.equals(isEdge.invoke(null, 500f, 1080, 72f))) sink++;
            if (Boolean.TRUE.equals(inSlop.invoke(null, 3f, 4f, 24f))) sink++;
            sink += ((String) formatPill.invoke(null, 2.0f)).length();
            if (!Boolean.TRUE.equals(suppressPeek.invoke(null, (Object) null))) sink++;
        }
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs);
        if (elapsedMs <= HOT_PATH_BUDGET_MS && sink > 0) {
            pass("Bench VideoHoldSpeed hot paths: " + BENCH_ITERS + " iters in " + elapsedMs + " ms (budget " + HOT_PATH_BUDGET_MS + " ms)");
        } else {
            fail("Bench VideoHoldSpeed hot paths", "took " + elapsedMs + " ms (budget " + HOT_PATH_BUDGET_MS + " ms)");
        }
    }

    private static void runTestWhatsAppWorkerIsolation() throws Exception {
        Class<?> cls = Class.forName(EXT_PKG + ".WhatsAppStickers");
        Method workerM = cls.getDeclaredMethod("workerForTest");
        workerM.setAccessible(true);
        ThreadPoolExecutor exec = (ThreadPoolExecutor) workerM.invoke(null);

        Thread caller = Thread.currentThread();
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<String> nameRef = new AtomicReference<>();
        AtomicBoolean daemonRef = new AtomicBoolean(false);
        AtomicInteger prioRef = new AtomicInteger(Thread.MAX_PRIORITY);
        AtomicBoolean diffThread = new AtomicBoolean(false);

        exec.execute(() -> {
            Thread t = Thread.currentThread();
            nameRef.set(t.getName());
            daemonRef.set(t.isDaemon());
            prioRef.set(t.getPriority());
            diffThread.set(t != caller);
            latch.countDown();
        });

        boolean completed = latch.await(5, TimeUnit.SECONDS);
        if (completed && diffThread.get() && daemonRef.get()
                && "morphe-whatsapp-sticker".equals(nameRef.get())
                && prioRef.get() < Thread.MAX_PRIORITY) {
            pass("WhatsAppStickers worker isolated on daemon thread '" + nameRef.get()
                    + "' (prio=" + prioRef.get() + ")");
        } else {
            fail("WhatsAppStickers worker isolation",
                    "completed=" + completed + " diff=" + diffThread.get()
                            + " daemon=" + daemonRef.get() + " name=" + nameRef.get()
                            + " prio=" + prioRef.get());
        }
    }
}
