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

private const val SCROLL_ANIM = "Lapp/mightymorphing/extension/joey/ScrollAnimations;"

/**
 * Scroll & loading motion hooks for Joey:
 *
 * Verified DEX sites (all checked with dexdump -d):
 * 1. Landroidx/recyclerview/widget/RecyclerView$z;->a(RecyclerView;I)Landroid/widget/EdgeEffect;
 *    (classes.dex, registers=3, ins=3, outs=2, catches=none)
 *    - Sole EdgeEffectFactory subclass in Joey. Wraps top/bottom edges in StretchEdgeEffect
 *      (pure GPU scaleY rubber-band, suppresses semicircular glow). Falls back cleanly to
 *      default EdgeEffect for left/right or if createEdgeEffect returns null.
 *
 * 2. Lja/h;->onActivityCreated(Landroid/os/Bundle;)V
 *    (classes3.dex, registers=12, ins=2, outs=10, catches=none)
 *    - Inserts configureCommentAnimator(this.y) immediately after T0() (which follows both
 *      CommentScrollRestorePatch's setAdapter+1 hook and Joey's if (mb/a.d()) setItemAnimator branch).
 *
 * 3. Lja/h;->I1(Z)V
 *    (classes3.dex, registers=3, ins=2, outs=2, catches=none)
 *    - Inserts configureCommentAnimator(this.y) immediately after setItemAnimator (only the
 *      mb/a.d() == true branch replaces the ItemAnimator; when false, the animator already
 *      configured in onActivityCreated remains intact).
 *
 * 4. Llc/e;->C0(I)I
 *    (classes3.dex, registers=11, ins=2, outs=2, catches=none)
 *    - Caps Joey's CommentAnimator dynamic duration (200-500ms) via capCommentAnimDuration(p0, vRet)
 *      to <= 160ms when anim_comment_collapse is enabled.
 *
 * 5. Lb5/d;->f(Ljava/lang/String;Lh5/a;Lb5/c;Lc5/e;Li5/a;Li5/b;)V
 *    (classes3.dex, registers=16, ins=7, outs=9, catches=none)
 *    - Anchors strictly on `new-instance v10, Lb5/h;` (00e5, memory cache miss path; NOT 008b
 *      Lb5/i cache hit) and asserts the preceding instruction is Lb5/g;-><init>(...). Skips sync
 *      loads (Lb5/c;->J()Z) and calls attachImageShimmer(v11.a()). v0 is dead after Lb5/g.<init>.
 *
 * Toggles in SharedPreferences("mighty_morphing"):
 *   - "anim_stretch_overscroll" (default true)
 *   - "anim_comment_collapse" (default true)
 *   - "anim_shimmer_loading" (default true)
 */
internal val scrollAnimationsHooksPatch = bytecodePatch {
    compatibleWith(JOEY)
    extendWith("extensions/extension.mpe")

    execute {
        // 1. Modern rubber-band stretch overscroll on RecyclerView default EdgeEffectFactory.
        val edgeFactory = Fingerprint(
            definingClass = "Landroidx/recyclerview/widget/RecyclerView\$z;",
            name = "a",
            returnType = "Landroid/widget/EdgeEffect;",
            parameters = listOf("Landroidx/recyclerview/widget/RecyclerView;", "I"),
        ).method
        edgeFactory.insertAt(
            0,
            """
            invoke-static {p1, p2}, $SCROLL_ANIM->createEdgeEffect(Landroid/view/View;I)Landroid/widget/EdgeEffect;
            move-result-object v0
            if-eqz v0, :morphe_default_edge
            return-object v0
            """,
            ExternalLabel("morphe_default_edge", edgeFactory.instructions[0]),
        )

        // 2. Crisp comment collapse/expand ItemAnimator in CommentFragment.onActivityCreated.
        // Insert after T0() so both branches of Joey's if (mb/a.d()) setItemAnimator execute first,
        // and completely disjoint from CommentScrollRestorePatch (which inserts at setAdapter + 1).
        val commentCreated = Fingerprint(
            definingClass = "Lja/h;",
            name = "onActivityCreated",
            returnType = "V",
            parameters = listOf("Landroid/os/Bundle;"),
        ).method
        val t0Idx = commentCreated.indexOfReference("Lja/h;->T0()V")
        commentCreated.insertAt(
            t0Idx + 1,
            """
            iget-object v11, p0, Lja/h;->y:Landroidx/recyclerview/widget/RecyclerView;
            invoke-static {v11}, $SCROLL_ANIM->configureCommentAnimator(Landroid/view/View;)V
            """,
        )

        // 3. Re-apply comment ItemAnimator configuration when CommentFragment.I1 replaces it.
        // Note: inserting at setItemAnimator + 1 runs on the fallthrough path right after Joey's
        // setItemAnimator(new Llc/e(rv)); when mb/a.d() is false, the animator configured in
        // onActivityCreated is left untouched.
        val commentReload = Fingerprint(
            definingClass = "Lja/h;",
            name = "I1",
            returnType = "V",
            parameters = listOf("Z"),
        ).method
        val reloadSetAnimIdx = commentReload.indexOfReference(
            "Landroidx/recyclerview/widget/RecyclerView;->setItemAnimator(" +
                "Landroidx/recyclerview/widget/RecyclerView\$m;)V",
        )
        commentReload.insertAt(
            reloadSetAnimIdx + 1,
            """
            iget-object v0, p0, Lja/h;->y:Landroidx/recyclerview/widget/RecyclerView;
            invoke-static {v0}, $SCROLL_ANIM->configureCommentAnimator(Landroid/view/View;)V
            """,
        )

        // 4. Cap Joey's CommentAnimator dynamic duration (200-500ms) to <= 160ms.
        val commentDuration = Fingerprint(
            definingClass = "Llc/e;",
            name = "C0",
            returnType = "I",
            parameters = listOf("I"),
        ).method
        val durLast = commentDuration.instructions.lastIndex
        val durReturn = commentDuration.instructions[durLast]
        if (durReturn.opcode != Opcode.RETURN) {
            throw PatchException("Llc/e;->C0 does not end with return")
        }
        val retReg = (durReturn as OneRegisterInstruction).registerA
        if (retReg > 15) {
            throw PatchException("Llc/e;->C0 return register v$retReg is out of range")
        }
        commentDuration.insertAt(
            durLast,
            """
            invoke-static {p0, v$retReg}, $SCROLL_ANIM->capCommentAnimDuration(Ljava/lang/Object;I)I
            move-result v$retReg
            """,
        )

        // 5. Subtle shimmer loading placeholders on UIL memory cache miss (before async load starts).
        // Note: Lb5/d;->f has TWO Lb5/g;-><init>(...) sites (008b -> Lb5/i cache hit, 00e2 -> Lb5/h
        // cache miss). Anchor strictly on the `new-instance ..., Lb5/h;` instruction on the miss path
        // and verify the immediately preceding instruction is Lb5/g;-><init>(...).
        val displayImage = Fingerprint(
            definingClass = "Lb5/d;",
            name = "f",
            returnType = "V",
            parameters = listOf(
                "Ljava/lang/String;",
                "Lh5/a;",
                "Lb5/c;",
                "Lc5/e;",
                "Li5/a;",
                "Li5/b;",
            ),
        ).method
        val afterGInit = displayImage.instructions.indexOfFirst { insn ->
            insn.opcode == Opcode.NEW_INSTANCE &&
                insn is ReferenceInstruction &&
                insn.reference.toString() == "Lb5/h;"
        }
        if (afterGInit <= 0) {
            throw PatchException("Lb5/d;->f has no new-instance Lb5/h; (cache-miss path)")
        }
        val prevInsn = displayImage.instructions[afterGInit - 1]
        if (prevInsn !is ReferenceInstruction || !prevInsn.reference.toString().contains("Lb5/g;-><init>(")) {
            throw PatchException("Lb5/d;->f instruction before new-instance Lb5/h; is not Lb5/g;-><init>")
        }
        displayImage.insertAt(
            afterGInit,
            """
            invoke-virtual {v12}, Lb5/c;->J()Z
            move-result v0
            if-nez v0, :morphe_skip_shimmer
            invoke-interface {v11}, Lh5/a;->a()Landroid/view/View;
            move-result-object v0
            invoke-static {v0}, $SCROLL_ANIM->attachImageShimmer(Landroid/view/View;)V
            """,
            ExternalLabel("morphe_skip_shimmer", displayImage.instructions[afterGInit]),
        )
    }
}
