package app.mightymorphing.patches.joey

import app.mightymorphing.patches.shared.Constants.JOEY
import app.mightymorphing.patches.shared.indexOfReference
import app.mightymorphing.patches.shared.insertAt
import app.mightymorphing.patches.shared.writeBody
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.util.smali.ExternalLabel
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction

private const val SMOOTH = "Lapp/mightymorphing/extension/joey/SmoothScrolling;"

private object UilInitFingerprint : Fingerprint(
    definingClass = "Lpa/c;",
    name = "i",
    returnType = "V",
    parameters = listOf("Landroid/content/Context;"),
)

private object CardImageOptionsFingerprint : Fingerprint(
    definingClass = "Ljc/d;",
    name = "g0",
    returnType = "Lb5/c;",
    parameters = emptyList(),
)

private object UilMemoryCacheFactoryFingerprint : Fingerprint(
    definingClass = "Lb5/a;",
    name = "g",
    returnType = "Lz4/a;",
    parameters = listOf("Landroid/content/Context;", "I"),
)

private object FadeInDisplayerInitFingerprint : Fingerprint(
    definingClass = "Lf5/b;",
    name = "<init>",
    returnType = "V",
    parameters = listOf("I"),
)

private object VideoSnapshotFingerprint : Fingerprint(
    definingClass = "Lx8/f0;",
    name = "P",
    returnType = "V",
    parameters = emptyList(),
)

private object FeedDragAutoplayFingerprint : Fingerprint(
    definingClass = "Lja/s;",
    name = "g",
    returnType = "V",
    parameters = listOf("Ljava/lang/Runnable;"),
)

private object FeedScrollStateListenerFingerprint : Fingerprint(
    definingClass = "Lja/s\$b;",
    name = "onScrollStateChanged",
    returnType = "V",
    parameters = listOf("Landroidx/recyclerview/widget/RecyclerView;", "I"),
)

private object FeedOnScrolledListenerFingerprint : Fingerprint(
    definingClass = "Lja/s\$b;",
    name = "onScrolled",
    returnType = "V",
    parameters = listOf("Landroidx/recyclerview/widget/RecyclerView;", "I", "I"),
)

private object MarkReadNotifyRunnableFingerprint : Fingerprint(
    definingClass = "Lja/s\$c;",
    name = "run",
    returnType = "V",
    parameters = emptyList(),
)

private object FeedMarkReadUpwardFingerprint : Fingerprint(
    definingClass = "Lja/s;",
    name = "m",
    returnType = "V",
    parameters = listOf("Landroidx/recyclerview/widget/RecyclerView;", "Lx8/b;"),
)

private object FeedLayoutManagerSetupFingerprint : Fingerprint(
    definingClass = "Lja/s;",
    name = "o",
    returnType = "V",
    parameters = listOf("Landroidx/recyclerview/widget/RecyclerView;", "Z"),
)

private object FeedFragmentCreateViewFingerprint : Fingerprint(
    definingClass = "Lja/u;",
    name = "onCreateView",
    returnType = "Landroid/view/View;",
    parameters = listOf("Landroid/view/LayoutInflater;", "Landroid/view/ViewGroup;", "Landroid/os/Bundle;"),
)

private object BbcFragmentCreateViewFingerprint : Fingerprint(
    definingClass = "Lja/d;",
    name = "onCreateView",
    returnType = "Landroid/view/View;",
    parameters = listOf("Landroid/view/LayoutInflater;", "Landroid/view/ViewGroup;", "Landroid/os/Bundle;"),
)

private object CommentRecyclerAttachFingerprint : Fingerprint(
    definingClass = "Lnc/b;",
    name = "a",
    returnType = "V",
    parameters = listOf("Landroidx/recyclerview/widget/RecyclerView;"),
)

private object SmoothBaseActivityResumeFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/Activities/BaseActivity;",
    name = "onResume",
    returnType = "V",
    parameters = emptyList(),
)

private object SmoothCommentActivityResumeFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/Activities/CommentActivity;",
    name = "onResume",
    returnType = "V",
    parameters = emptyList(),
)

private object FuzzyMemoryCacheGetFingerprint : Fingerprint(
    definingClass = "La5/a;",
    name = "a",
    returnType = "Landroid/graphics/Bitmap;",
    parameters = listOf("Ljava/lang/String;"),
)

private object FuzzyMemoryCachePutFingerprint : Fingerprint(
    definingClass = "La5/a;",
    name = "c",
    returnType = "Z",
    parameters = listOf("Ljava/lang/String;", "Landroid/graphics/Bitmap;"),
)

private object FuzzyMemoryCacheClearFingerprint : Fingerprint(
    definingClass = "La5/a;",
    name = "clear",
    returnType = "V",
    parameters = emptyList(),
)

private object FeedImageLoaderDisplayFingerprint : Fingerprint(
    definingClass = "Lz9/h;",
    name = "d",
    returnType = "V",
    parameters = listOf(
        "Landroid/widget/ImageView;",
        "Ljava/lang/String;",
        "Lz9/d\$b;",
        "Li5/c;",
        "Z",
    ),
)

private object UilDecodeBitmapFingerprint : Fingerprint(
    definingClass = "Le5/a;",
    name = "a",
    returnType = "Landroid/graphics/Bitmap;",
    parameters = listOf("Le5/c;"),
)

private object BuildLayerInit1Fingerprint : Fingerprint(
    definingClass = "Lcom/hannesdorfmann/swipeback/BuildLayerFrameLayout;",
    name = "<init>",
    returnType = "V",
    parameters = listOf("Landroid/content/Context;"),
)

private object BuildLayerInit2Fingerprint : Fingerprint(
    definingClass = "Lcom/hannesdorfmann/swipeback/BuildLayerFrameLayout;",
    name = "<init>",
    returnType = "V",
    parameters = listOf("Landroid/content/Context;", "Landroid/util/AttributeSet;"),
)

private object BuildLayerInit3Fingerprint : Fingerprint(
    definingClass = "Lcom/hannesdorfmann/swipeback/BuildLayerFrameLayout;",
    name = "<init>",
    returnType = "V",
    parameters = listOf("Landroid/content/Context;", "Landroid/util/AttributeSet;", "I"),
)

private object BuildLayerOnSizeChangedFingerprint : Fingerprint(
    definingClass = "Lcom/hannesdorfmann/swipeback/BuildLayerFrameLayout;",
    name = "onSizeChanged",
    returnType = "V",
    parameters = listOf("I", "I", "I", "I"),
)

private object BuildLayerRunnableFingerprint : Fingerprint(
    definingClass = "Lcom/hannesdorfmann/swipeback/BuildLayerFrameLayout\$b;",
    name = "run",
    returnType = "V",
    parameters = emptyList(),
)

private object DraggableSwipeBackLayerFingerprint : Fingerprint(
    definingClass = "Lcom/hannesdorfmann/swipeback/DraggableSwipeBack;",
    name = "h0",
    returnType = "V",
    parameters = emptyList(),
)

private object OverlaySwipeBackLayerFingerprint : Fingerprint(
    definingClass = "Lcom/hannesdorfmann/swipeback/OverlaySwipeBack;",
    name = "h0",
    returnType = "V",
    parameters = emptyList(),
)

private object VideoHolderStartAutoplayFingerprint : Fingerprint(
    definingClass = "Lx8/f0;",
    name = "m",
    returnType = "V",
    parameters = emptyList(),
)

private object ExoPlayerInitFingerprint : Fingerprint(
    definingClass = "Lab/c;",
    name = "Y0",
    returnType = "V",
    parameters = emptyList(),
)

private object ImageViewAwareMaxFieldFingerprint : Fingerprint(
    definingClass = "Lh5/b;",
    name = "h",
    returnType = "I",
    parameters = listOf("Ljava/lang/Object;", "Ljava/lang/String;"),
)

/**
 * Smooth-scrolling hooks for 120 Hz feeds and comments: UIL RAM caching, decode priority/pool,
 * cache fade-in skip, TextureView readback skip, deferred drag autoplay, mark-as-read batching,
 * ahead-of-scroll image preloading, RecyclerView pool/cache/gap/animator tuning, and 120 Hz hints.
 * No name, so it is not listed separately in Morphe; pulled in by Media and tweaks & Modern UI.
 */
internal val smoothScrollingHooksPatch = bytecodePatch {
    compatibleWith(JOEY)
    extendWith("extensions/extension.mpe")

    execute {
        // 1. Lpa/c;.i(Context) — keep v2 = 1 untouched until after z(I)!
        UilInitFingerprint.method.apply {
            val zIdx = indexOfReference("Lb5/e\$b;->z(I)Lb5/e\$b;")
            insertAt(
                zIdx,
                """
                invoke-static {v2}, $SMOOTH->decodeThreadPriority(I)I
                move-result v2
                """,
            )
            val yIdx = indexOfReference("Lb5/e\$b;->y(I)Lb5/e\$b;")
            insertAt(
                yIdx,
                """
                invoke-static {v5}, $SMOOTH->decodeThreadPoolSize(I)I
                move-result v5
                """,
            )
            val resetIdx = indexOfReference("Lb5/c\$b;->A(Z)Lb5/c\$b;")
            replaceInstruction(
                resetIdx,
                "invoke-virtual {v1, v3}, Lb5/c\$b;->A(Z)Lb5/c\$b;",
            )
            insertAt(
                resetIdx,
                """
                invoke-static {v2}, $SMOOTH->resetViewBeforeLoading(Z)Z
                move-result v3
                """,
            )
            val memIdx = indexOfReference("Lb5/c\$b;->v(Z)Lb5/c\$b;")
            insertAt(
                memIdx,
                """
                invoke-static {v3}, $SMOOTH->cacheInMemory(Z)Z
                move-result v3
                """,
            )
        }

        // 2. Ljc/d;.g0()Lb5/c; — compute cacheInMemory into v2 so v1 stays 0 for A(Z).
        CardImageOptionsFingerprint.method.apply {
            val memIdx = indexOfReference("Lb5/c\$b;->v(Z)Lb5/c\$b;")
            replaceInstruction(
                memIdx,
                "invoke-virtual {v0, v2}, Lb5/c\$b;->v(Z)Lb5/c\$b;",
            )
            insertAt(
                memIdx,
                """
                invoke-static {v1}, $SMOOTH->cacheInMemory(Z)Z
                move-result v2
                """,
            )
        }

        // 3. Lb5/a;.g(Context, I)Lz4/a; — size UIL memory cache to 25% of large heap (32–128 MB).
        UilMemoryCacheFactoryFingerprint.method.insertAt(
            0,
            """
            invoke-static {p0, p1}, $SMOOTH->computeMemoryCacheSize(Landroid/content/Context;I)I
            move-result p1
            """,
        )

        // 4. Lf5/b;.<init>(I)V — shorten fade duration and skip fade-in for RAM/disk cache hits.
        writeBody(
            FadeInDisplayerInitFingerprint.method,
            4,
            """
            invoke-static {p1}, $SMOOTH->fadeDuration(I)I
            move-result p1
            const/4 v0, 0x1
            invoke-static {v0}, $SMOOTH->fadeFromCache(Z)Z
            move-result v1
            invoke-direct {p0, p1, v0, v1, v1}, Lf5/b;-><init>(IZZZ)V
            return-void
            """,
        )

        // 5. Lx8/f0;.P()V — skip synchronous TextureView.getBitmap() GPU readback on video pause.
        VideoSnapshotFingerprint.method.apply {
            val first = instructions[0]
            insertAt(
                0,
                """
                invoke-static {p0}, $SMOOTH->shouldSkipVideoSnapshot(Ljava/lang/Object;)Z
                move-result v0
                if-eqz v0, :morphe_orig_snapshot
                return-void
                """,
                ExternalLabel("morphe_orig_snapshot", first),
            )
        }

        // 6. Lja/s;.g(Runnable) — defer autoplay while user is actively dragging.
        FeedDragAutoplayFingerprint.method.apply {
            val first = instructions[0]
            insertAt(
                0,
                """
                invoke-static {}, $SMOOTH->shouldDeferDragAutoplay()Z
                move-result v0
                if-eqz v0, :morphe_orig_drag_play
                return-void
                """,
                ExternalLabel("morphe_orig_drag_play", first),
            )
        }

        // 7. Lja/s$b;.onScrollStateChanged(RecyclerView, I) — cancel on scroll, flush & debounce on idle.
        FeedScrollStateListenerFingerprint.method.apply {
            val postIdx = indexOfReference("Landroid/os/Handler;->post(Ljava/lang/Runnable;)Z")
            if (postIdx + 1 < instructions.size && instructions[postIdx + 1].opcode == Opcode.MOVE_RESULT) {
                throw PatchException("Lja/s\$b;->onScrollStateChanged unexpected move-result after Handler.post")
            }
            replaceInstruction(
                postIdx,
                "invoke-static {v3, v4}, $SMOOTH->postFeedAutoplay(Landroid/os/Handler;Ljava/lang/Runnable;)V",
            )
            insertAt(
                1,
                """
                invoke-static {p0, p1, p2}, $SMOOTH->onFeedScrollStateChanged(Ljava/lang/Object;Ljava/lang/Object;I)V
                """,
            )
        }

        // 8. Lja/s$b;.onScrolled(RecyclerView, I, I) — ahead-of-scroll image preload.
        // Note: p2 (dx) is unused after invoke-super, and v2 is overwritten immediately after.
        FeedOnScrolledListenerFingerprint.method.insertAt(
            1,
            """
            iget-object v2, p0, Lja/s${'$'}b;->c:Lx8/b;
            invoke-static {p1, v2, p3}, $SMOOTH->onFeedScrolled(Ljava/lang/Object;Ljava/lang/Object;I)V
            """,
        )

        // 9. Lja/s$c;.run() — defer mark-as-read notifyItemChanged while scrolling.
        MarkReadNotifyRunnableFingerprint.method.apply {
            val first = instructions[0]
            insertAt(
                0,
                """
                iget-object v0, p0, Lja/s${'$'}c;->b:Landroidx/recyclerview/widget/RecyclerView;
                iget v1, p0, Lja/s${'$'}c;->c:I
                invoke-static {v0, v1}, $SMOOTH->onMarkReadNotify(Ljava/lang/Object;I)Z
                move-result v0
                if-eqz v0, :morphe_orig_mark_read
                return-void
                """,
                ExternalLabel("morphe_orig_mark_read", first),
            )
        }

        // 10. Lja/s;.m(RecyclerView, Lx8/b;) — reuse scratch int[] instead of allocating per frame.
        FeedMarkReadUpwardFingerprint.method.apply {
            val bIdx = indexOfReference("Landroidx/recyclerview/widget/StaggeredGridLayoutManager;->B([I)[I")
            if (bIdx < 1 || instructions[bIdx - 1].opcode != Opcode.CONST_4) {
                throw PatchException("Lja/s;->m expected const/4 v1, 0 before B([I)[I")
            }
            replaceInstruction(
                bIdx - 1,
                "invoke-static {v0}, $SMOOTH->scratchSpanBuffer(Ljava/lang/Object;)[I",
            )
            insertAt(
                bIdx,
                "move-result-object v1",
            )
        }

        // 11. Feed & comment RecyclerView tuning (cache, pool, prefetch, gap strategy, change animations, pre-warm).
        FeedLayoutManagerSetupFingerprint.method.apply {
            val setLmIndices = instructions.mapIndexedNotNull { idx, insn ->
                val ref = (insn as? com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction)
                    ?.reference?.toString()
                if (ref != null && ref.contains("Landroidx/recyclerview/widget/RecyclerView;->setLayoutManager(")) idx else null
            }
            if (setLmIndices.size != 2) {
                throw PatchException("Lja/s;->o expected 2 setLayoutManager calls, found ${setLmIndices.size}")
            }
            for (idx in setLmIndices.asReversed()) {
                insertAt(
                    idx + 1,
                    "invoke-static {p1}, $SMOOTH->tuneFeedRecyclerView(Ljava/lang/Object;)V",
                )
            }
        }
        FeedFragmentCreateViewFingerprint.method.apply {
            val animIdx = indexOfReference("Landroidx/recyclerview/widget/RecyclerView;->setItemAnimator(")
            insertAt(
                animIdx + 1,
                """
                iget-object v10, v8, Lja/u;->B:Landroidx/recyclerview/widget/RecyclerView;
                invoke-static {v10}, $SMOOTH->tuneFeedRecyclerView(Ljava/lang/Object;)V
                """,
            )
        }
        BbcFragmentCreateViewFingerprint.method.apply {
            val retIdx = instructions.lastIndex
            insertAt(
                retIdx,
                """
                iget-object v11, v9, Lja/d;->p:Landroidx/recyclerview/widget/RecyclerView;
                invoke-static {v11}, $SMOOTH->tuneFeedRecyclerView(Ljava/lang/Object;)V
                """,
            )
        }
        CommentRecyclerAttachFingerprint.method.apply {
            val retIdx = instructions.lastIndex
            insertAt(
                retIdx,
                "invoke-static {p0}, $SMOOTH->tuneCommentRecyclerView(Ljava/lang/Object;)V",
            )
        }

        // 12. 120 Hz high refresh rate window hint on BaseActivity & CommentActivity resume.
        SmoothBaseActivityResumeFingerprint.method.apply {
            insertAt(
                instructions.lastIndex,
                "invoke-static {p0}, $SMOOTH->applyHighRefreshRate(Landroid/app/Activity;)V",
            )
        }
        SmoothCommentActivityResumeFingerprint.method.apply {
            insertAt(
                instructions.lastIndex,
                "invoke-static {p0}, $SMOOTH->applyHighRefreshRate(Landroid/app/Activity;)V",
            )
        }

        // 13. O(1) fuzzy same-URL lookup on UIL FuzzyKeyMemoryCache (La5/a;).
        writeBody(
            FuzzyMemoryCacheGetFingerprint.method,
            3,
            """
            iget-object v0, p0, La5/a;->a:Lz4/a;
            invoke-interface {v0, p1}, Lz4/a;->a(Ljava/lang/String;)Landroid/graphics/Bitmap;
            move-result-object v0
            invoke-static {p0, p1, v0}, $SMOOTH->resolveCachedBitmap(Ljava/lang/Object;Ljava/lang/String;Landroid/graphics/Bitmap;)Landroid/graphics/Bitmap;
            move-result-object v0
            return-object v0
            """,
        )
        FuzzyMemoryCachePutFingerprint.method.apply {
            val putIdx = indexOfReference("Lz4/a;->c(Ljava/lang/String;Landroid/graphics/Bitmap;)Z")
            insertAt(
                putIdx,
                "invoke-static {p1}, $SMOOTH->onMemoryCachePut(Ljava/lang/String;)V",
            )
        }
        FuzzyMemoryCacheClearFingerprint.method.insertAt(
            0,
            "invoke-static {}, $SMOOTH->onMemoryCacheClear()V",
        )

        // 14. 0 ms synchronous RAM-cache display short-circuit on Lz9/h;.d.
        FeedImageLoaderDisplayFingerprint.method.apply {
            val setTagIdx = indexOfReference("Landroid/view/View;->setTag(ILjava/lang/Object;)V")
            val nextInsn = instructions[setTagIdx + 1]
            insertAt(
                setTagIdx + 1,
                """
                invoke-static {p1, p2, p4, p5}, $SMOOTH->tryDisplayFromMemoryCache(Landroid/widget/ImageView;Ljava/lang/String;Ljava/lang/Object;Z)Z
                move-result v0
                if-eqz v0, :morphe_orig_z9_h_d
                return-void
                """,
                ExternalLabel("morphe_orig_z9_h_d", nextInsn),
            )
        }

        // 15. Background GPU texture pre-upload via Bitmap.prepareToDraw() & native inScaled downscale.
        UilDecodeBitmapFingerprint.method.apply {
            val scaleIdx = indexOfReference(
                "Le5/a;->c(Landroid/graphics/Bitmap;Le5/c;IZ)Landroid/graphics/Bitmap;",
            )
            if (scaleIdx + 1 >= instructions.size ||
                instructions[scaleIdx + 1].opcode != Opcode.MOVE_RESULT_OBJECT
            ) {
                throw PatchException("Le5/a;->a expected move-result-object after Le5/a;->c")
            }
            insertAt(
                scaleIdx + 2,
                "invoke-static {v1}, $SMOOTH->prepareDecodedBitmap(Landroid/graphics/Bitmap;)V",
            )
            val decodeIdx = indexOfReference(
                "Landroid/graphics/BitmapFactory;->decodeStream(Ljava/io/InputStream;Landroid/graphics/Rect;Landroid/graphics/BitmapFactory\$Options;)Landroid/graphics/Bitmap;",
            )
            val decodeInsn = instructions[decodeIdx] as? FiveRegisterInstruction
                ?: throw PatchException("Le5/a;->a expected FiveRegisterInstruction for BitmapFactory.decodeStream")
            if (decodeInsn.registerE != 5) {
                throw PatchException("Le5/a;->a expected options in v5 for decodeStream, got v${decodeInsn.registerE}")
            }
            insertAt(
                decodeIdx,
                "invoke-static {v5, v4, p1}, $SMOOTH->configureDecodeOptions(Landroid/graphics/BitmapFactory\$Options;Ljava/lang/Object;Ljava/lang/Object;)V",
            )
        }

        // 16. Disable legacy SwipeBack hardware layers & BuildLayerFrameLayout$b.run().
        fun guardSwipeBackFlag(fp: Fingerprint, label: String) {
            fp.method.apply {
                val idx = indexOfReference("Lcom/hannesdorfmann/swipeback/SwipeBack;->J:Z")
                val insn = instructions[idx]
                if (insn.opcode != Opcode.SGET_BOOLEAN || insn !is OneRegisterInstruction) {
                    throw PatchException("$label expected sget-boolean SwipeBack.J")
                }
                val reg = insn.registerA
                insertAt(
                    idx + 1,
                    """
                    invoke-static {v$reg}, $SMOOTH->shouldUseSwipeBackLayer(Z)Z
                    move-result v$reg
                    """,
                )
            }
        }
        guardSwipeBackFlag(BuildLayerInit1Fingerprint, "BuildLayerFrameLayout.<init>(Context)")
        guardSwipeBackFlag(BuildLayerInit2Fingerprint, "BuildLayerFrameLayout.<init>(Context, AttributeSet)")
        guardSwipeBackFlag(BuildLayerInit3Fingerprint, "BuildLayerFrameLayout.<init>(Context, AttributeSet, I)")
        guardSwipeBackFlag(BuildLayerOnSizeChangedFingerprint, "BuildLayerFrameLayout.onSizeChanged")
        guardSwipeBackFlag(DraggableSwipeBackLayerFingerprint, "DraggableSwipeBack.h0")
        guardSwipeBackFlag(OverlaySwipeBackLayerFingerprint, "OverlaySwipeBack.h0")
        BuildLayerRunnableFingerprint.method.apply {
            val first = instructions[0]
            insertAt(
                0,
                """
                invoke-static {}, $SMOOTH->shouldSkipSwipeBackBuildLayer()Z
                move-result v0
                if-eqz v0, :morphe_orig_build_layer
                return-void
                """,
                ExternalLabel("morphe_orig_build_layer", first),
            )
        }

        // 17. Guard offscreen ViewPager tabs from fighting over feed video autoplay (Lx8/f0;.m()V).
        VideoHolderStartAutoplayFingerprint.method.apply {
            val first = instructions[0]
            insertAt(
                0,
                """
                invoke-static {p0}, $SMOOTH->shouldAllowAutoplay(Ljava/lang/Object;)Z
                move-result v0
                if-nez v0, :morphe_orig_autoplay_m
                return-void
                """,
                ExternalLabel("morphe_orig_autoplay_m", first),
            )
        }

        // 18. Shared ExoPlayer playback HandlerThread (Lab/c;.Y0()V).
        ExoPlayerInitFingerprint.method.apply {
            val buildIdx = indexOfReference(
                "Lcom/google/android/exoplayer2/SimpleExoPlayer\$Builder;->a()Lcom/google/android/exoplayer2/SimpleExoPlayer;",
            )
            val buildInsn = instructions[buildIdx] as? FiveRegisterInstruction
                ?: throw PatchException("Lab/c;->Y0 expected FiveRegisterInstruction for SimpleExoPlayer\$Builder.a()")
            val reg = buildInsn.registerC
            insertAt(
                buildIdx,
                "invoke-static {v$reg}, $SMOOTH->configureExoPlayerBuilder(Ljava/lang/Object;)V",
            )
        }

        // 19. Replace UIL ImageViewAware.getImageViewFieldValue (Lh5/b;.h) broken mMaxWidth/mMaxHeight reflection
        // with public ImageView.getMaxWidth()/getMaxHeight() so unmeasured ImageViews don't throw & log on UI thread.
        writeBody(
            ImageViewAwareMaxFieldFingerprint.method,
            3,
            """
            invoke-static {p0, p1}, $SMOOTH->resolveImageViewMaxDimension(Ljava/lang/Object;Ljava/lang/String;)I
            move-result v0
            return v0
            """,
        )
    }
}
