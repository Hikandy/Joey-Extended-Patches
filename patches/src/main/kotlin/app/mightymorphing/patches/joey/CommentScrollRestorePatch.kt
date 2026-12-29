package app.mightymorphing.patches.joey

import app.mightymorphing.patches.shared.Constants.JOEY
import app.mightymorphing.patches.shared.indexOfReference
import app.mightymorphing.patches.shared.insertAt
import app.mightymorphing.patches.shared.writeBody
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.util.smali.ExternalLabel
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction

private const val SCROLL_MEM = "Lapp/mightymorphing/extension/joey/CommentScrollMemory;"

private object CommentFragmentActivityCreatedFingerprint : Fingerprint(
    definingClass = "Lja/h;",
    name = "onActivityCreated",
    returnType = "V",
    parameters = listOf("Landroid/os/Bundle;"),
)

private object CommentRestoreRunnableFingerprint : Fingerprint(
    definingClass = "Lja/h\$m;",
    name = "run",
    returnType = "V",
    parameters = emptyList(),
)

private object CommentMemoryClinitFingerprint : Fingerprint(
    definingClass = "Ln9/f;",
    name = "<clinit>",
    returnType = "V",
    parameters = emptyList(),
)

private object CommentMemorySaveFingerprint : Fingerprint(
    definingClass = "Ln9/f;",
    name = "c",
    returnType = "V",
    parameters = listOf("Lnet/dean/jraw/models/Submission;", "Ln9/f\$a;"),
)

private object CommentMemoryClearFingerprint : Fingerprint(
    definingClass = "Ln9/f;",
    name = "a",
    returnType = "V",
    parameters = emptyList(),
)

private object CommentLoadCompleteRunnableFingerprint : Fingerprint(
    definingClass = "Lja/h\$j0;",
    name = "run",
    returnType = "V",
    parameters = emptyList(),
)

private object MyApplicationTrimMemoryFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/MyApplication;",
    name = "onTrimMemory",
    returnType = "V",
    parameters = listOf("I"),
)

private object PostSwipeCardAttachFingerprint : Fingerprint(
    definingClass = "Loa/g;",
    name = "d0",
    returnType = "V",
    parameters = emptyList(),
)

private object CommentActivityDirectAttachFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/Activities/CommentActivity;",
    name = "B3",
    returnType = "V",
    parameters = emptyList(),
)

private object FeedDataAgentInitFingerprint : Fingerprint(
    definingClass = "Loa/e;",
    name = "R",
    returnType = "V",
    parameters = emptyList(),
)

/**
 * Restores Joey's remembered comment scroll position synchronously right after setAdapter(...)
 * so frame 1 lays out directly at the saved comment instead of flashing position 0 first,
 * populates CommentActivity's post-pager list synchronously so ViewPager opens directly on the
 * tapped post without flashing Post #0, attaches the active post's child fragments synchronously
 * and triggers its initial load immediately (eliminating the blank black frame and 250 ms delay),
 * and expands CommentMemory to an 8-post access-order LRU tree cache (with onTrimMemory trimming)
 * plus a 50-post lightweight in-memory scroll-position fallback map.
 * No name, so it is not listed separately in Morphe. Pulled in by Media and tweaks & Modern UI.
 */
internal val commentScrollRestoreHooksPatch = bytecodePatch {
    compatibleWith(JOEY)
    extendWith("extensions/extension.mpe")

    execute {
        val created = CommentFragmentActivityCreatedFingerprint.method
        val setAdapterIdx = created.indexOfReference(
            "Landroidx/recyclerview/widget/RecyclerView;->setAdapter(Landroidx/recyclerview/widget/RecyclerView\$h;)V",
        )
        created.insertAt(
            setAdapterIdx + 1,
            """
            iget-boolean v0, p0, Lja/h;->G0:Z
            if-eqz v0, :morphe_no_cached_scroll
            iget-object v0, p0, Lja/h;->v:Lnet/dean/jraw/models/Submission;
            invoke-static {v0}, Ln9/f;->b(Lnet/dean/jraw/models/Submission;)Ln9/f${'$'}a;
            move-result-object v0
            if-eqz v0, :morphe_no_cached_scroll
            iget-object v1, p0, Lja/h;->Q:Lo/o/joey/CustomViews/LinearLayoutManagerS;
            if-eqz v1, :morphe_no_cached_scroll
            invoke-virtual {v0}, Ln9/f${'$'}a;->d()I
            move-result v2
            invoke-virtual {v0}, Ln9/f${'$'}a;->c()I
            move-result v0
            if-gtz v2, :morphe_apply_cached_scroll
            if-eqz v0, :morphe_no_cached_scroll
            :morphe_apply_cached_scroll
            invoke-virtual {v1, v2, v0}, Landroidx/recyclerview/widget/LinearLayoutManager;->scrollToPositionWithOffset(II)V
            """,
            ExternalLabel("morphe_no_cached_scroll", created.instructions[setAdapterIdx + 1]),
        )

        // Skip Joey's 250 ms postDelayed / 1-frame post before calling j1(true) when this
        // comment fragment is the active visible post so Frame 1 renders post/comments immediately.
        val mbOIdx = created.indexOfReference("Lmb/o;->i()Lmb/o;")
        created.insertAt(
            mbOIdx,
            """
            invoke-static {p0}, $SCROLL_MEM->shouldLoadImmediately(Ljava/lang/Object;)Z
            move-result v0
            if-eqz v0, :morphe_defer_comment_load
            const/4 v0, 0x1
            invoke-virtual {p0, v0}, Lja/h;->j1(Z)V
            return-void
            """,
            ExternalLabel("morphe_defer_comment_load", created.instructions[mbOIdx]),
        )

        // Attach child Lja/k; synchronously for the visible post card (offscreen neighbors stay async).
        val cardAttach = PostSwipeCardAttachFingerprint.method
        val cardCommitIdx = cardAttach.indexOfReference("Landroidx/fragment/app/r;->h()I")
        val cardTxReg = (cardAttach.instructions[cardCommitIdx] as FiveRegisterInstruction).registerC
        cardAttach.replaceInstruction(
            cardCommitIdx,
            "invoke-static {p0, v$cardTxReg}, $SCROLL_MEM->commitForCard(Ljava/lang/Object;Ljava/lang/Object;)V",
        )

        // Direct post opens (links/notifications/search) attach Lja/k; synchronously on Frame 1.
        val directAttach = CommentActivityDirectAttachFingerprint.method
        val directCommitIdx = directAttach.indexOfReference("Landroidx/fragment/app/r;->h()I")
        val directTxReg = (directAttach.instructions[directCommitIdx] as FiveRegisterInstruction).registerC
        directAttach.replaceInstruction(
            directCommitIdx,
            "invoke-static {v$directTxReg}, $SCROLL_MEM->commitNowOrFallback(Ljava/lang/Object;)V",
        )

        // Populate CommentActivity's post-pager list synchronously before ViewPager.setAdapter /
        // setCurrentItem(w1) so T0 starts directly on the tapped post w1 instead of flashing Post #0.
        val feedInit = FeedDataAgentInitFingerprint.method
        feedInit.insertAt(
            0,
            """
            invoke-static {p0}, $SCROLL_MEM->populateFeedSync(Ljava/lang/Object;)Z
            move-result v0
            if-eqz v0, :morphe_async_feed_init
            return-void
            """,
            ExternalLabel("morphe_async_feed_init", feedInit.instructions[0]),
        )

        // Lja/h$m;.run() previously performed the post-frame-1 scrollToPositionWithOffset.
        // Keep only the FAB state update (Lja/h;->t0) now that scroll restore runs before frame 1.
        writeBody(
            CommentRestoreRunnableFingerprint.method,
            3,
            """
            iget-object v0, p0, Lja/h${'$'}m;->c:Lja/h;
            iget-object v1, v0, Lja/h;->v:Lnet/dean/jraw/models/Submission;
            invoke-static {v0, v1}, Lja/h;->t0(Lja/h;Lnet/dean/jraw/models/Submission;)V
            return-void
            """,
        )

        // Replace new Lzd/k0;(1) with an 8-post access-order LRU cache.
        writeBody(
            CommentMemoryClinitFingerprint.method,
            1,
            """
            invoke-static {}, $SCROLL_MEM->createTreeCache()Ljava/util/Map;
            move-result-object v0
            sput-object v0, Ln9/f;->a:Ljava/util/Map;
            return-void
            """,
        )

        // Record (pos, offset, sort) in the 50-post fallback map and patch immediate post-restore saves.
        CommentMemorySaveFingerprint.method.insertAt(
            0,
            "invoke-static {p0, p1}, $SCROLL_MEM->onSave(Ljava/lang/Object;Ljava/lang/Object;)V",
        )

        // Keep fallback map in sync when CommentMemory.a() clears remembered comments.
        CommentMemoryClearFingerprint.method.insertAt(
            0,
            "invoke-static {}, $SCROLL_MEM->clearPositions()V",
        )

        // On comment load completion for older evicted posts, restore from the 50-post fallback map.
        // Insert at q0Idx + 1 FIRST so q0Idx does not shift.
        val loadComplete = CommentLoadCompleteRunnableFingerprint.method
        val q0Idx = loadComplete.indexOfReference("Lja/h;->q0(Lja/h;)V")
        val fragReg = (loadComplete.instructions[q0Idx] as FiveRegisterInstruction).registerC
        loadComplete.insertAt(
            q0Idx + 1,
            "invoke-static {}, $SCROLL_MEM->clearPendingRestore()V",
        )
        loadComplete.insertAt(
            q0Idx,
            "invoke-static {v$fragReg}, $SCROLL_MEM->onCommentsLoaded(Ljava/lang/Object;)V",
        )

        // Trim heavy comment trees under OS memory pressure (never on UI_HIDDEN).
        MyApplicationTrimMemoryFingerprint.method.insertAt(
            0,
            "invoke-static {p1}, $SCROLL_MEM->onTrimMemory(I)V",
        )
    }
}
