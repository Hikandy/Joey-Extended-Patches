package app.mightymorphing.patches.joey

import app.mightymorphing.patches.shared.Constants.JOEY
import app.mightymorphing.patches.shared.insertAt
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.util.smali.ExternalLabel

private const val TAP_TO_TOP = "Lapp/mightymorphing/extension/joey/TapToTopReturn;"

private object BaseActivitySetupToolbarFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/Activities/BaseActivity;",
    name = "M2",
    returnType = "V",
    parameters = listOf("Ljava/lang/String;", "I", "Z", "Z", "I"),
)

private object BaseActivityResumeToolbarFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/Activities/BaseActivity;",
    name = "onResume",
    returnType = "V",
    parameters = emptyList(),
)

private object CommentActivityToolbarOnCreateFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/Activities/CommentActivity;",
    name = "onCreate",
    returnType = "V",
    parameters = listOf("Landroid/os/Bundle;"),
)

private object JumpToTopFabClickFingerprint : Fingerprint(
    definingClass = "Lfa/b\$d;",
    name = "a",
    returnType = "V",
    parameters = listOf("Landroid/view/View;"),
)

private object HomeTabReselectedFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/Activities/HomeActivity\$h0;",
    name = "onTabReselected",
    returnType = "V",
    parameters = listOf("Lcom/google/android/material/tabs/TabLayout\$Tab;"),
)

private object BbcTabReselectedFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/Activities/BaseBBCActivity\$a;",
    name = "onTabReselected",
    returnType = "V",
    parameters = listOf("Lcom/google/android/material/tabs/TabLayout\$Tab;"),
)

/**
 * Apollo-style Tap-to-Top & Tap-Again-to-Return.
 * Hooks Toolbar setup (BaseActivity.M2, CommentActivity.onCreate) and Joey's "Go to top" FAB (Lfa/b$d;.a).
 * No name, so it is not listed separately in Morphe; pulled in by Media and tweaks & Modern UI.
 */
internal val tapToTopReturnHooksPatch = bytecodePatch {
    compatibleWith(JOEY)
    extendWith("extensions/extension.mpe")

    execute {
        val baseToolbar = BaseActivitySetupToolbarFingerprint.method
        baseToolbar.insertAt(
            baseToolbar.instructions.lastIndex,
            "invoke-static {p0}, $TAP_TO_TOP->attachToolbar(Landroid/app/Activity;)V",
        )

        val baseResume = BaseActivityResumeToolbarFingerprint.method
        baseResume.insertAt(
            baseResume.instructions.lastIndex,
            "invoke-static {p0}, $TAP_TO_TOP->attachToolbar(Landroid/app/Activity;)V",
        )

        val commentCreate = CommentActivityToolbarOnCreateFingerprint.method
        commentCreate.insertAt(
            commentCreate.instructions.lastIndex,
            "invoke-static {p0}, $TAP_TO_TOP->attachToolbar(Landroid/app/Activity;)V",
        )

        val fabClick = JumpToTopFabClickFingerprint.method
        val origFirst = fabClick.instructions[0]
        fabClick.insertAt(
            0,
            """
            invoke-static {p0, p1}, $TAP_TO_TOP->onJumpToTopFabClick(Ljava/lang/Object;Landroid/view/View;)Z
            move-result v0
            if-eqz v0, :morphe_orig_goto_top
            return-void
            """,
            ExternalLabel("morphe_orig_goto_top", origFirst),
        )

        for (fp in listOf(HomeTabReselectedFingerprint, BbcTabReselectedFingerprint)) {
            val m = fp.method
            val first = m.instructions[0]
            m.insertAt(
                0,
                """
                invoke-static {p0, p1}, $TAP_TO_TOP->onTabReselected(Ljava/lang/Object;Ljava/lang/Object;)Z
                move-result v0
                if-eqz v0, :morphe_orig_tab_reselect
                return-void
                """,
                ExternalLabel("morphe_orig_tab_reselect", first),
            )
        }
    }
}
