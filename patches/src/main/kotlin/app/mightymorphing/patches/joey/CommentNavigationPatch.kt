package app.mightymorphing.patches.joey

import app.mightymorphing.patches.shared.Constants.JOEY
import app.mightymorphing.patches.shared.indexOfReference
import app.mightymorphing.patches.shared.insertAt
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.resourcePatch
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction

private const val COMMENT_NAV = "Lapp/mightymorphing/extension/joey/CommentNavigation;"

private val commentNavigationResources = resourcePatch {
    compatibleWith(JOEY)

    execute {
        val drawable = get("res").resolve("drawable")
        drawable.mkdirs()
        drawable.resolve("morphe_collapse_root.xml").writeText(
            """
            <?xml version="1.0" encoding="utf-8"?>
            <vector xmlns:android="http://schemas.android.com/apk/res/android"
                android:width="24dp"
                android:height="24dp"
                android:viewportWidth="24"
                android:viewportHeight="24">
                <path
                    android:fillColor="#FFFFFFFF"
                    android:pathData="M4,5V7H20V5H4M12,9L7.41,13.59L8.83,15L12,11.83L15.17,15L16.59,13.59L12,9M12,14L7.41,18.59L8.83,20L12,16.83L15.17,20L16.59,18.59L12,14Z" />
            </vector>
            """.trimIndent(),
        )
    }
}

private object CommentSheetShowFingerprint : Fingerprint(
    definingClass = "Ljc/b;",
    name = "m",
    returnType = "V",
    parameters = emptyList(),
)

private object CommentAncestorIconFingerprint : Fingerprint(
    definingClass = "Ln9/k;",
    name = "G",
    returnType = "V",
    parameters = emptyList(),
)

private object CommentNavActivityCreatedFingerprint : Fingerprint(
    definingClass = "Lja/h;",
    name = "onActivityCreated",
    returnType = "V",
    parameters = listOf("Landroid/os/Bundle;"),
)

private object CommentNavLoadCompleteFingerprint : Fingerprint(
    definingClass = "Lja/h\$j0;",
    name = "run",
    returnType = "V",
    parameters = emptyList(),
)

private object SubmissionCardBindFingerprint : Fingerprint(
    definingClass = "Ljc/d;",
    name = "u",
    returnType = "V",
    parameters = listOf("Z"),
)

/**
 * Apollo-style Collapse-to-Root (comment overflow sheet tile + ancestor arrow long-press)
 * and draggable floating comment jump button (tap = next root, long-press = previous root).
 * No name, so it is not listed separately in Morphe; pulled in by Media and tweaks & Modern UI.
 */
internal val commentNavigationHooksPatch = bytecodePatch {
    compatibleWith(JOEY)
    dependsOn(commentNavigationResources)
    extendWith("extensions/extension.mpe")

    execute {
        // 1. Ljc/b;.m(): registers=4, ins=1 (p0=v3), outs=3.
        //    After Ljc/b;->b(Lh9/a;)Landroid/view/View; + move-result-object v1, v0=dialog, v1=sheetView.
        val sheetShow = CommentSheetShowFingerprint.method
        val buildViewIdx = sheetShow.indexOfReference("Ljc/b;->b(Lh9/a;)Landroid/view/View;")
        sheetShow.insertAt(
            buildViewIdx + 2,
            "invoke-static {p0, v0, v1}, $COMMENT_NAV->injectCollapseToRootTile(Ljava/lang/Object;Landroid/app/Dialog;Landroid/view/View;)V",
        )

        // 2. Ln9/k;.G(): attach long-press listener on ancestor arrow ImageView (Ln9/h;.p).
        val ancestorIcon = CommentAncestorIconFingerprint.method
        ancestorIcon.insertAt(
            ancestorIcon.instructions.lastIndex,
            "invoke-static {p0}, $COMMENT_NAV->attachAncestorLongPress(Ljava/lang/Object;)V",
        )

        // 3. Lja/h;.onActivityCreated(): insert right after setAdapter(...) so it ALWAYS runs
        //    even when CommentScrollRestorePatch takes its early return-void for immediate load.
        val created = CommentNavActivityCreatedFingerprint.method
        val setAdapterIdx = created.indexOfReference(
            "Landroidx/recyclerview/widget/RecyclerView;->setAdapter(Landroidx/recyclerview/widget/RecyclerView\$h;)V",
        )
        created.insertAt(
            setAdapterIdx + 1,
            "invoke-static {p0}, $COMMENT_NAV->attachJumpButton(Ljava/lang/Object;)V",
        )

        // 4. Lja/h$j0;.run(): refresh jump button visibility after comments finish loading.
        val loadComplete = CommentNavLoadCompleteFingerprint.method
        val q0Idx = loadComplete.indexOfReference("Lja/h;->q0(Lja/h;)V")
        val fragReg = (loadComplete.instructions[q0Idx] as FiveRegisterInstruction).registerC
        loadComplete.insertAt(
            q0Idx + 1,
            "invoke-static {v$fragReg}, $COMMENT_NAV->onCommentsUpdated(Ljava/lang/Object;)V",
        )

        // 5. Ljc/d;.u(Z): split-zone instant title & media tap when gesture voting is enabled.
        val cardBind = SubmissionCardBindFingerprint.method
        cardBind.insertAt(
            cardBind.instructions.lastIndex,
            "invoke-static {p0}, $COMMENT_NAV->applyPostTapZones(Ljava/lang/Object;)V",
        )
        cardBind.insertAt(
            0,
            "invoke-static {p0}, $COMMENT_NAV->preparePostTapZones(Ljava/lang/Object;)V",
        )
    }
}
