package app.mightymorphing.patches.joey

import app.mightymorphing.patches.shared.Constants.JOEY
import app.mightymorphing.patches.shared.indexOfReference
import app.mightymorphing.patches.shared.insertAt
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.resourcePatch
import app.morphe.patcher.util.smali.ExternalLabel
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction

private const val TURBO = "Lapp/mightymorphing/extension/joey/TurboLoader;"
private const val SETTINGS = "Lapp/mightymorphing/extension/joey/MorpheSettings;"

private object TurboAppOnCreateFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/MyApplication;",
    name = "onCreate",
    returnType = "V",
    parameters = emptyList(),
)

private object TurboAppOnTrimMemoryFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/MyApplication;",
    name = "onTrimMemory",
    returnType = "V",
    parameters = listOf("I"),
)

private object TurboAppPreloadClientFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/MyApplication;",
    name = "v",
    returnType = "V",
    parameters = emptyList(),
)

private object TurboAccountInitFingerprint : Fingerprint(
    definingClass = "Le9/c;",
    name = "y",
    returnType = "V",
    parameters = listOf("Landroid/content/Context;", "Z", "Le9/c\$f;", "Z", "Z"),
)

private object TurboLoaderExecutorInitFingerprint : Fingerprint(
    definingClass = "Lx8/j;",
    name = "<clinit>",
    returnType = "V",
    parameters = emptyList(),
)

private object TurboJrawAdapterInitFingerprint : Fingerprint(
    definingClass = "Lnet/dean/jraw/http/j;",
    name = "<init>",
    returnType = "V",
    parameters = listOf("Lokhttp3/OkHttpClient;", "Lokhttp3/Protocol;"),
)

private object TurboCommentActivityCreatedFingerprint : Fingerprint(
    definingClass = "Lja/h;",
    name = "onActivityCreated",
    returnType = "V",
    parameters = listOf("Landroid/os/Bundle;"),
)

private object TurboCommentPullRefreshFingerprint : Fingerprint(
    definingClass = "Lja/h\$g;",
    name = "a",
    returnType = "V",
    parameters = emptyList(),
)

private object TurboFeedPaginationTriggerFingerprint : Fingerprint(
    definingClass = "Lja/s;",
    name = "k",
    returnType = "V",
    parameters = listOf("Landroidx/recyclerview/widget/RecyclerView;", "Lx8/b;"),
)

private object TurboFeedOnScrolledFingerprint : Fingerprint(
    definingClass = "Lja/s\$b;",
    name = "onScrolled",
    returnType = "V",
    parameters = listOf("Landroidx/recyclerview/widget/RecyclerView;", "I", "I"),
)

private object TurboSharedOkHttpInitFingerprint : Fingerprint(
    definingClass = "Lzd/r1;",
    name = "l",
    returnType = "V",
    parameters = emptyList(),
)

private object TurboPreloadQueueInitFingerprint : Fingerprint(
    definingClass = "Lsa/b;",
    name = "<init>",
    returnType = "V",
    parameters = listOf("Ljava/lang/String;", "I"),
)

private object TurboExoLoadControlFullInitFingerprint : Fingerprint(
    definingClass = "Lcom/google/android/exoplayer2/DefaultLoadControl;",
    name = "<init>",
    returnType = "V",
    parameters = listOf(
        "Lcom/google/android/exoplayer2/upstream/DefaultAllocator;",
        "I",
        "I",
        "I",
        "I",
        "I",
        "Z",
        "I",
        "Z",
    ),
)

private object TurboFeedAttachScrollFingerprint : Fingerprint(
    definingClass = "Lja/s;",
    name = "f",
    returnType = "V",
    parameters = listOf("Landroidx/recyclerview/widget/RecyclerView;", "Lx8/b;"),
)

private object TurboFeedResetFingerprint : Fingerprint(
    definingClass = "Lx8/b;",
    name = "F",
    returnType = "V",
    parameters = emptyList(),
)

private object TurboOpenSubmissionCommentsFingerprint : Fingerprint(
    definingClass = "Lfb/b;",
    name = "k",
    returnType = "V",
    parameters = listOf(
        "Z",
        "Landroid/content/Context;",
        "Lnet/dean/jraw/models/Submission;",
        "Z",
        "Z",
        "Lx8/j;",
        "Ljava/lang/Integer;",
    ),
)

private object TurboCommentSubmissionTaskFingerprint : Fingerprint(
    definingClass = "Lja/h\$m0;",
    name = "a",
    returnType = "V",
    parameters = listOf("Ljava/util/List;", "Lr7/e;"),
)

private object TurboHomeSetupViewsFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/Activities/HomeActivity;",
    name = "f4",
    returnType = "V",
    parameters = listOf("Landroid/os/Bundle;"),
)

private val turboLoadingResources = resourcePatch {
    compatibleWith(JOEY)

    execute {
        val anim = get("res").resolve("anim")
        anim.mkdirs()
        anim.resolve("morphe_turbo_open.xml").writeText(
            """
            <?xml version="1.0" encoding="utf-8"?>
            <set xmlns:android="http://schemas.android.com/apk/res/android"
                android:shareInterpolator="true"
                android:interpolator="@android:interpolator/fast_out_slow_in"
                android:duration="180">
                <translate android:fromXDelta="8%" android:toXDelta="0%" />
                <alpha android:fromAlpha="0.0" android:toAlpha="1.0" android:duration="140" />
            </set>
            """.trimIndent() + "\n",
        )
        anim.resolve("morphe_turbo_hold.xml").writeText(
            """
            <?xml version="1.0" encoding="utf-8"?>
            <set xmlns:android="http://schemas.android.com/apk/res/android"
                android:shareInterpolator="true"
                android:interpolator="@android:interpolator/fast_out_slow_in"
                android:duration="180">
                <translate android:fromXDelta="0%" android:toXDelta="-3%" />
            </set>
            """.trimIndent() + "\n",
        )
    }
}

@Suppress("unused")
val turboLoadingPatch = bytecodePatch(
    name = "Turbo post & comment loading",
    description = "Maximizes post, comment & comment-GIF loading speed (prioritizing latency over battery/RAM): " +
        "8-thread parallel loader & morechildren pool, HTTP/2 + larger OkHttp3 pools + shared IPv4-first DNS cache " +
        "with TLS pre-warming, zero JRAW pacing sleeps when quota is healthy, 0 ms comment start delay, " +
        "ACTION_DOWN + submission-open urgent prefetch, background Jackson JsonNode pre-parsing, " +
        "page-1 & next-page feed cache + scoped mutation invalidation, 5-tab ViewPager retention, " +
        "comment GIF pre-warming during thread prefetch, 18-post pagination, 250 ms ExoPlayer fast-start, " +
        "and optional 180 ms snappy screen open animation (off by default). Toggleable in Morphe Settings - Performance.",
) {
    compatibleWith(JOEY)
    dependsOn(problemReportPatch, turboLoadingResources)
    extendWith("extensions/extension.mpe")

    execute {
        // 1. Startup DNS warmup & memory pressure trimming.
        TurboAppOnCreateFingerprint.method.apply {
            insertAt(
                instructions.lastIndex,
                "invoke-static {p0}, $TURBO->install(Landroid/content/Context;)V",
            )
        }
        TurboAppOnTrimMemoryFingerprint.method.insertAt(
            1,
            "invoke-static {p1}, $TURBO->onTrimMemory(I)V",
        )

        // 2. Upgrade MyApplication.v() preload client protocols from HTTP/1.1-only to HTTP/2 + HTTP/1.1.
        TurboAppPreloadClientFingerprint.method.apply {
            val protoIdx = indexOfReference(
                "Lokhttp3/OkHttpClient\$Builder;->protocols(Ljava/util/List;)Lokhttp3/OkHttpClient\$Builder;",
            )
            val protoIns = instructions[protoIdx] as? FiveRegisterInstruction
                ?: throw PatchException("$definingClass->$name has unexpected protocols() instruction")
            val listReg = protoIns.registerD
            if (listReg > 15) {
                throw PatchException("$definingClass->$name protocols register v$listReg out of range")
            }
            insertAt(
                protoIdx,
                """
                invoke-static {v$listReg}, $TURBO->upgradeProtocols(Ljava/util/List;)Ljava/util/List;
                move-result-object v$listReg
                """,
            )
        }

        // 3. Account isolation: clear RAM cache/auth headers on account client rebuild.
        TurboAccountInitFingerprint.method.insertAt(
            0,
            "invoke-static {}, $TURBO->onAccountInit()V",
        )

        // 4. Replace serialized x8.j.o loader executor with 8-thread parallel pool (keep e9.c.p single-threaded).
        TurboLoaderExecutorInitFingerprint.method.apply {
            insertAt(
                instructions.lastIndex,
                """
                sget-object v0, Lx8/j;->o:Ljava/util/concurrent/Executor;
                invoke-static {v0}, $TURBO->upgradeLoaderExecutor(Ljava/util/concurrent/Executor;)Ljava/util/concurrent/Executor;
                move-result-object v0
                sput-object v0, Lx8/j;->o:Ljava/util/concurrent/Executor;
                """,
            )
        }

        // 5. Upgrade JRAW OkHttpClient (HTTP/2, 24 idle sockets/10m, 128/32 dispatcher, DNS cache, TLS prewarm)
        //    and convert j.c header map to ConcurrentHashMap.
        TurboJrawAdapterInitFingerprint.method.apply {
            insertAt(
                instructions.lastIndex,
                "invoke-static {p0}, $TURBO->upgradeJrawAdapter(Ljava/lang/Object;)V",
            )
        }

        // 6. Intercept JRAW HTTP calls for RAM LRU cache hits, in-flight coalescing, and predictive prefetch.
        //    Insert return hook FIRST so index 0 stays clean.
        MoreChildrenRequestFingerprint.method.apply {
            val retIdx = instructions.indexOfLast { it.opcode == Opcode.RETURN_OBJECT }
            if (retIdx < 0) {
                throw PatchException("$definingClass->$name missing return-object instruction")
            }
            val retReg = (instructions[retIdx] as OneRegisterInstruction).registerA
            insertAt(
                retIdx,
                "invoke-static {p0, p1, v$retReg}, $TURBO->onResponse(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)V",
            )
            insertAt(
                0,
                """
                invoke-static {p0, p1}, $TURBO->intercept(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;
                move-result-object v0
                if-eqz v0, :turbo_cache_miss
                check-cast v0, Lnet/dean/jraw/http/m;
                return-object v0
                """,
                ExternalLabel("turbo_cache_miss", instructions[0]),
            )
        }

        // 7. Remove JRAW Guava RateLimiter artificial sleeps when quota is healthy.
        RequestPaceFingerprint.method.insertAt(
            0,
            """
            invoke-static {p1}, $TURBO->pace(I)I
            move-result p1
            """,
        )

        // 8. Eliminate Joey's hardcoded 250 ms comment startup delay when PREF_SWIPE_POSTS is enabled.
        TurboCommentActivityCreatedFingerprint.method.apply {
            val delayIdx = indexOfReference(
                "Landroid/view/View;->postDelayed(Ljava/lang/Runnable;J)Z",
            )
            val delayIns = instructions[delayIdx] as? FiveRegisterInstruction
                ?: throw PatchException("$definingClass->$name has unexpected postDelayed() instruction")
            val lo = delayIns.registerE
            val hi = delayIns.registerF
            if (lo > 15 || hi > 15 || hi != lo + 1) {
                throw PatchException("$definingClass->$name unexpected long regs v$lo, v$hi")
            }
            insertAt(
                delayIdx,
                """
                invoke-static {v$lo, v$hi}, $TURBO->commentStartDelayMs(J)J
                move-result-wide v$lo
                """,
            )
        }

        // 9. Invalidate cached comments on explicit pull-to-refresh.
        TurboCommentPullRefreshFingerprint.method.insertAt(
            0,
            """
            iget-object v0, p0, Lja/h${'$'}g;->a:Lja/h;
            invoke-static {v0}, $TURBO->onCommentPullRefresh(Ljava/lang/Object;)V
            """,
        )

        // 10. Trigger feed pagination 18 posts ahead instead of 6.
        TurboFeedPaginationTriggerFingerprint.method.apply {
            val loadIdx = indexOfReference("Lx8/b;->i(Z)V")
            if (loadIdx < 2
                || instructions[loadIdx - 1].opcode != Opcode.IF_LT
                || instructions[loadIdx - 2].opcode != Opcode.ADD_INT_LIT8
            ) {
                throw PatchException("$definingClass->$name unexpected pagination threshold pattern")
            }
            val reg = (instructions[loadIdx - 2] as OneRegisterInstruction).registerA
            if (reg > 15) {
                throw PatchException("$definingClass->$name pagination reg v$reg out of range")
            }
            insertAt(
                loadIdx - 1,
                """
                invoke-static {v$reg}, $TURBO->feedPaginationAhead(I)I
                move-result v$reg
                """,
            )
        }

        // 11. Viewport scroll comment prefetcher (debounced 180 ms).
        // Insert right after invoke-super (index 1) so p1 (RecyclerView) and p3 (dy)
        // are intact and the hook runs regardless of the `this.a == 1` branch.
        TurboFeedOnScrolledFingerprint.method.apply {
            insertAt(
                1,
                "invoke-static {p0, p1, p3}, $TURBO->onFeedScrolled(Ljava/lang/Object;Ljava/lang/Object;I)V",
            )
        }

        // 12. Upgrade zd.r1 shared OkHttpClient (HTTP/2, 20 idle sockets/10m, 128/32 dispatcher, DNS cache).
        TurboSharedOkHttpInitFingerprint.method.apply {
            insertAt(
                instructions.lastIndex,
                "invoke-static {}, $TURBO->upgradeSharedOkHttp()V",
            )
        }

        // 13. Lift Joey's "pcg" preloader thread priority from 1 to 6.
        TurboPreloadQueueInitFingerprint.method.insertAt(
            0,
            """
            invoke-static {p1, p2}, $TURBO->adjustPreloadPriority(Ljava/lang/String;I)I
            move-result p2
            """,
        )

        // 14. Fast-start ExoPlayer buffers via the 10-arg DefaultLoadControl.<init> (never conflicts with BatteryEfficiencyPatch).
        TurboExoLoadControlFullInitFingerprint.method.insertAt(
            1,
            """
            invoke-static {p2}, $TURBO->exoMinBufferMs(I)I
            move-result p2
            invoke-static {p3}, $TURBO->exoMaxBufferMs(I)I
            move-result p3
            invoke-static {p4}, $TURBO->exoPlaybackBufferMs(I)I
            move-result p4
            invoke-static {p5}, $TURBO->exoRebufferMs(I)I
            move-result p5
            """,
        )

        // 15. Bypass Jackson parsing on cached RestResponse.<init> calls using background pre-parsed JsonNode.
        ResponseBuildFingerprint.method.apply {
            val parseIdx = indexOfReference(
                "Lx7/a;->a(Ljava/lang/String;)Lcom/fasterxml/jackson/databind/JsonNode;",
            )
            val parseIns = instructions[parseIdx] as? FiveRegisterInstruction
                ?: throw PatchException("$definingClass->$name has unexpected Lx7/a;->a instruction")
            val moveIns = instructions.getOrNull(parseIdx + 1) as? OneRegisterInstruction
                ?: throw PatchException("$definingClass->$name missing move-result-object after Lx7/a;->a")
            val bodyReg = parseIns.registerC
            val destReg = moveIns.registerA
            if (bodyReg > 15 || destReg > 15) {
                throw PatchException("$definingClass->$name regs out of range: v$bodyReg, v$destReg")
            }
            insertAt(
                parseIdx + 2,
                "check-cast v$destReg, Lcom/fasterxml/jackson/databind/JsonNode;",
            )
            replaceInstruction(
                parseIdx,
                "invoke-static {v$bodyReg}, $TURBO->parseJsonOrCached(Ljava/lang/String;)Ljava/lang/Object;",
            )
        }

        // 16. Invalidate cached feeds on feed pull-to-refresh / sort reset (x8.b.F).
        TurboFeedResetFingerprint.method.insertAt(
            0,
            "invoke-static {}, $TURBO->onFeedRefresh()V",
        )

        // 17. ACTION_DOWN touch-down instant comment prefetch on feed RecyclerViews.
        TurboFeedAttachScrollFingerprint.method.apply {
            insertAt(
                instructions.lastIndex,
                "invoke-static {p1, p2}, $TURBO->attachFeedTouchPrefetch(Ljava/lang/Object;Ljava/lang/Object;)V",
            )
        }

        // 18. Urgent comment prefetch as soon as fb.b.k opens a submission's comment screen.
        TurboOpenSubmissionCommentsFingerprint.method.insertAt(
            0,
            "invoke-static {p2}, $TURBO->onSubmissionOpening(Ljava/lang/Object;)V",
        )

        // 19. Route deep-link submission loader (ja.h$m0.a) onto TurboLoader's parallel pool.
        TurboCommentSubmissionTaskFingerprint.method.apply {
            val execIdx = indexOfReference(
                "Landroid/os/AsyncTask;->execute([Ljava/lang/Object;)Landroid/os/AsyncTask;",
            )
            val execIns = instructions[execIdx] as? FiveRegisterInstruction
                ?: throw PatchException("$definingClass->$name has unexpected AsyncTask.execute instruction")
            val taskReg = execIns.registerC
            val paramsReg = execIns.registerD
            if (taskReg > 15 || paramsReg > 15) {
                throw PatchException("$definingClass->$name regs out of range: v$taskReg, v$paramsReg")
            }
            replaceInstruction(
                execIdx,
                "invoke-static {v$taskReg, v$paramsReg}, $TURBO->executeAsyncTaskOnPool(Landroid/os/AsyncTask;[Ljava/lang/Object;)Landroid/os/AsyncTask;",
            )
        }

        // 20. Retain more HomeActivity ViewPager tabs offscreen (limit 3 -> up to 7 warm tabs).
        TurboHomeSetupViewsFingerprint.method.apply {
            insertAt(
                instructions.lastIndex,
                "invoke-static {p0}, $TURBO->configureHomeActivity(Landroid/app/Activity;)V",
            )
        }

        // 21. Register toggles in Morphe Settings - Performance.
        SettingsHookFingerprint.method.insertAt(
            0,
            """
            invoke-static {}, $SETTINGS->enableTurboLoading()V
            invoke-static {p0}, $SETTINGS->attach(Landroid/app/Activity;)V
            """,
        )
    }
}
