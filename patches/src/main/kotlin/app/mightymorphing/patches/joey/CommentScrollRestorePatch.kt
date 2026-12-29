package app.mightymorphing.patches.joey

import app.mightymorphing.patches.shared.Constants.JOEY
import app.mightymorphing.patches.shared.indexOfReference
import app.mightymorphing.patches.shared.insertAt
import app.mightymorphing.patches.shared.writeBody
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.instructions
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

/**
 * Restores Joey's remembered comment scroll position synchronously right after setAdapter(...)
 * so frame 1 lays out directly at the saved comment instead of flashing position 0 first, and
 * expands CommentMemory to an 8-post access-order LRU tree cache (with onTrimMemory trimming) plus
 * a 50-post lightweight in-memory scroll-position fallback map.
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
