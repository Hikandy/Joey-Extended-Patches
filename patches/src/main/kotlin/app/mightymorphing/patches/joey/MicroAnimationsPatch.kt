package app.mightymorphing.patches.joey

import app.mightymorphing.patches.shared.Constants.JOEY
import app.mightymorphing.patches.shared.indexOfReference
import app.mightymorphing.patches.shared.insertAt
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.util.smali.ExternalLabel
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction

private const val MICRO_ANIM = "Lapp/mightymorphing/extension/joey/MicroAnimations;"

/**
 * Micro-animation hooks for Joey:
 *
 * 1. Odometer / rolling vote counter (`anim_vote_roll`, default true):
 *    ONLY hooked on actual user vote click paths (never on RecyclerView bind/scroll).
 *    Note Lu7/e (VoteDirection.java, classes3.dex <clinit>):
 *      Lu7/e.c = UPVOTE (+1), Lu7/e.d = DOWNVOTE (-1), Lu7/e.e = NO_VOTE (0).
 *    - Loa/f;.b (classes4.dex, registers=15, ins=8, outs=7, catches=none): post downvote toggle.
 *      p4 (v11) = score TextView, p7 (v14) = old VoteDirection after Ls8/f;.b(Submission).
 *    - Loa/f;.c (classes4.dex, registers=15, ins=8, outs=7, catches=none): post upvote toggle.
 *      p4 (v11) = score TextView, p7 (v14) = old VoteDirection after Ls8/f;.b(Submission).
 *    - Ln9/k;.H (classes4.dex, registers=6, ins=2, outs=4, catches=none): comment downvote toggle.
 *      p0 (v4) = Ln9/k, v0 = old VoteDirection after Ls8/f;.b(Comment), Ln9/h;.s = score/meta TextView.
 *    - Ln9/k;.T (classes4.dex, registers=6, ins=2, outs=4, catches=none): comment upvote toggle.
 *      p0 (v4) = Ln9/k, v0 = old VoteDirection after Ls8/f;.b(Comment), Ln9/h;.s = score/meta TextView.
 *
 * 2. Comment navigator & reply FAB tap spring pulses (`anim_spring_ui`, default true):
 *    - Lja/h$o;.a(Landroid/view/View;)V (classes3.dex, registers=2, ins=2, outs=1, catches=none): prev parent comment (up).
 *    - Lja/h$p;.a(Landroid/view/View;)V (classes3.dex, registers=2, ins=2, outs=1, catches=none): next parent comment (down).
 *    - Lja/h$r;.a(Landroid/view/View;)V (classes3.dex, registers=6, ins=2, outs=5, catches=none): compass navigator button.
 *    - Lja/h$e;.a(Landroid/view/View;)V (classes3.dex, registers=3, ins=2, outs=2, catches=none): reply FAB (Lja/h;.y0).
 *
 * Dialog spring entrance is exposed as `MicroAnimations.animateDialogIn(AlertDialog, View)`
 * for MorpheDialog.show(...).
 */
internal val microAnimationsHooksPatch = bytecodePatch {
    compatibleWith(JOEY)
    extendWith("extensions/extension.mpe")

    execute {
        val postVoteParams = listOf(
            "Landroid/app/Activity;",
            "Lnet/dean/jraw/models/Submission;",
            "Landroid/widget/ImageView;",
            "Landroid/widget/ImageView;",
            "Landroid/widget/TextView;",
            "I",
            "Z",
            "Loa/f\$i;",
        )

        // Post votes: Loa/f;.b = downvote toggle (false), Loa/f;.c = upvote toggle (true).
        for ((methodName, isUpvote) in listOf("b" to false, "c" to true)) {
            val method = Fingerprint(
                definingClass = "Loa/f;",
                name = methodName,
                returnType = "V",
                parameters = postVoteParams,
            ).method
            val impl = method.implementation
                ?: throw PatchException("Loa/f;->$methodName has no implementation")
            val firstParam = impl.registerCount - 8
            val tvReg = firstParam + 4 // p4 = score TextView (v11)
            val oldVoteReg = firstParam + 7 // p7 = overwritten with old VoteDirection (v14)
            if (tvReg > 15 || oldVoteReg > 15) {
                throw PatchException("Loa/f;->$methodName param registers out of 4-bit range: v$tvReg, v$oldVoteReg")
            }

            val voteReadIdx = method.indexOfReference(
                "Ls8/f;->b(Lnet/dean/jraw/models/PublicContribution;)Lu7/e;",
            )
            val moveResultIdx = voteReadIdx + 1
            val moveInsn = method.instructions[moveResultIdx]
            if (moveInsn.opcode != Opcode.MOVE_RESULT_OBJECT ||
                (moveInsn as? OneRegisterInstruction)?.registerA != oldVoteReg
            ) {
                throw PatchException("Loa/f;->$methodName unexpected move-result after Ls8/f;->b")
            }

            val updateCalls = method.instructions.withIndex()
                .filter { (_, insn) ->
                    val ref = (insn as? ReferenceInstruction)?.reference?.toString() ?: return@filter false
                    ref.contains("Loa/f;->d(")
                }
                .map { it.index }
            if (updateCalls.size != 2) {
                throw PatchException("Loa/f;->$methodName expected 2 Loa/f;->d calls, found ${updateCalls.size}")
            }

            val isUpvoteLiteral = if (isUpvote) "0x1" else "0x0"
            // Insert bottom-up so earlier indices remain valid.
            for (updateIdx in updateCalls.reversed()) {
                // v0 is dead immediately after Loa/f;->d(...) in both branches (followed by goto/return).
                method.insertAt(
                    updateIdx + 1,
                    """
                    const/4 v0, $isUpvoteLiteral
                    invoke-static {v$tvReg, v$oldVoteReg, v0}, $MICRO_ANIM->onPostVoteAfter(Landroid/widget/TextView;Ljava/lang/Object;Z)V
                    """,
                )
            }

            // Capture old score TextView text & VoteDirection before Loa/f;.d updates the view.
            method.insertAt(
                moveResultIdx + 1,
                """
                invoke-static {v$tvReg, v$oldVoteReg}, $MICRO_ANIM->onPostVoteBefore(Landroid/widget/TextView;Ljava/lang/Object;)V
                """,
            )
        }

        // Comment votes: Ln9/k;.H = downvote toggle (false), Ln9/k;.T = upvote toggle (true).
        for ((methodName, isUpvote) in listOf("H" to false, "T" to true)) {
            val method = Fingerprint(
                definingClass = "Ln9/k;",
                name = methodName,
                returnType = "V",
                parameters = listOf("Z"),
            ).method
            val voteReadIdx = method.indexOfReference(
                "Ls8/f;->b(Lnet/dean/jraw/models/PublicContribution;)Lu7/e;",
            )
            val moveResultIdx = voteReadIdx + 1
            val moveInsn = method.instructions[moveResultIdx]
            val oldVoteReg = (moveInsn as? OneRegisterInstruction)?.registerA
                ?: throw PatchException("Ln9/k;->$methodName unexpected move-result after Ls8/f;->b")
            if (moveInsn.opcode != Opcode.MOVE_RESULT_OBJECT || oldVoteReg != 0) {
                throw PatchException("Ln9/k;->$methodName expected oldVote in v0, got v$oldVoteReg")
            }

            val isUpvoteLiteral = if (isUpvote) "0x1" else "0x0"
            // At moveResultIdx + 1: v0 holds oldVote, v1 and v2 are dead (overwritten right after), p0 is Ln9/k.
            val skipTarget = method.instructions[moveResultIdx + 1]
            method.insertAt(
                moveResultIdx + 1,
                """
                iget-object v1, p0, Ln9/k;->b:Ln9/h;
                if-eqz v1, :mm_skip_comment_vote
                iget-object v1, v1, Ln9/h;->s:Landroid/widget/TextView;
                const/4 v2, $isUpvoteLiteral
                invoke-static {v1, v0, v2}, $MICRO_ANIM->onCommentVote(Landroid/widget/TextView;Ljava/lang/Object;Z)V
                """,
                ExternalLabel("mm_skip_comment_vote", skipTarget),
            )
        }

        // Comment navigator & reply FAB tap spring pulses.
        // In all four Lv9/n subclasses, insert at index 0 BEFORE p1 (View) is overwritten by iget-object.
        val fabHooks = listOf(
            "Lja/h\$o;" to "pulseFabUp",   // prev parent comment (scroll up)
            "Lja/h\$p;" to "pulseFabDown", // next parent comment (scroll down)
            "Lja/h\$r;" to "pulseFabSpin", // compass comment navigator button
            "Lja/h\$e;" to "pulseFabPop",  // reply FAB (Lja/h;.y0)
        )
        for ((listenerClass, helperMethod) in fabHooks) {
            val onClick = Fingerprint(
                definingClass = listenerClass,
                name = "a",
                returnType = "V",
                parameters = listOf("Landroid/view/View;"),
            ).method
            onClick.insertAt(
                0,
                """
                invoke-static {p1}, $MICRO_ANIM->$helperMethod(Landroid/view/View;)V
                """,
            )
        }
    }
}
