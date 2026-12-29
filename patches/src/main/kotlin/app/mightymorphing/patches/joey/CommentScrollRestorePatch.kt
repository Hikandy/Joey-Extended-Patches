package app.mightymorphing.patches.joey

import app.mightymorphing.patches.shared.Constants.JOEY
import app.mightymorphing.patches.shared.indexOfReference
import app.mightymorphing.patches.shared.insertAt
import app.mightymorphing.patches.shared.writeBody
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.util.smali.ExternalLabel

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

/**
 * Restores Joey's remembered comment scroll position synchronously right after setAdapter(...)
 * so frame 1 lays out directly at the saved comment instead of flashing position 0 first.
 * No name, so it is not listed separately in Morphe. Pulled in by Media and tweaks & Modern UI.
 */
internal val commentScrollRestoreHooksPatch = bytecodePatch {
    compatibleWith(JOEY)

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
    }
}
