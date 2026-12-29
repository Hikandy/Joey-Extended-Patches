package app.mightymorphing.patches.joey

import app.mightymorphing.patches.shared.Constants.JOEY
import app.mightymorphing.patches.shared.insertAt
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.util.smali.ExternalLabel

private const val MEDIA_MOTION = "Lapp/mightymorphing/extension/joey/MediaMotion;"

/**
 * Hooks for photo/album zoom-from-thumbnail transitions and dismiss exit scaling.
 *
 * Verified DEX sites (via dexdump -d):
 * - Source thumbnail click listeners (classes3.dex):
 *     Ljc/d$f;->c(Landroid/view/View;)V   (registers=2, ins=2, outs=1)
 *     Ljc/d$g;->a(Landroid/view/View;)V   (registers=2, ins=2, outs=1)
 *     Ljc/d$v;->a(Landroid/view/View;)V   (registers=3, ins=2, outs=2)
 *     Lla/a$m;->a(Landroid/view/View;)V   (registers=2, ins=2, outs=1)
 *     Lla/a$o;->a(Landroid/view/View;)V   (registers=2, ins=2, outs=1)
 *   All invoke MediaMotion.recordSourceView(p1) at index 0 before opening media.
 * - PhotoViewer.A3()V (classes4.dex, registers=1, ins=1, outs=1):
 *   Invokes MediaMotion.onViewerCreate(p0) at index 0.
 * - BaseAlbumActivity.onCreate(Landroid/os/Bundle;)V (classes4.dex, registers=6, ins=2, outs=5):
 *   Invokes MediaMotion.onViewerCreate(p0) at lastIndex before return-void.
 * - PhotoViewer.finish()V (classes4.dex, registers=3, ins=1, outs=3):
 *   Invokes MediaMotion.interceptFinish(p0)Z at index 0 (v0 free before super.finish()).
 * - BaseAlbumActivity.finish()V (classes4.dex, registers=3, ins=1, outs=3):
 *   Invokes MediaMotion.interceptFinish(p0)Z at index 0 (v0 free before super.finish()).
 *
 * Toggle keys in SharedPreferences("mighty_morphing"):
 * - "anim_media_zoom" (default true)
 * - "anim_spring_dismiss" (default true)
 */
internal val mediaMotionHooksPatch = bytecodePatch {
    compatibleWith(JOEY)
    extendWith("extensions/extension.mpe")

    execute {
        val clickListeners = listOf(
            Triple("Ljc/d\$f;", "c", listOf("Landroid/view/View;")),
            Triple("Ljc/d\$g;", "a", listOf("Landroid/view/View;")),
            Triple("Ljc/d\$v;", "a", listOf("Landroid/view/View;")),
            Triple("Lla/a\$m;", "a", listOf("Landroid/view/View;")),
            Triple("Lla/a\$o;", "a", listOf("Landroid/view/View;")),
        )
        for ((owner, name, params) in clickListeners) {
            val method = Fingerprint(
                definingClass = owner,
                name = name,
                returnType = "V",
                parameters = params,
            ).method
            method.insertAt(
                0,
                """
                invoke-static {p1}, $MEDIA_MOTION->recordSourceView(Landroid/view/View;)V
                """,
            )
        }

        PhotoViewerFingerprint.method.insertAt(
            0,
            """
            invoke-static {p0}, $MEDIA_MOTION->onViewerCreate(Landroid/app/Activity;)V
            """,
        )

        val albumCreate = Fingerprint(
            definingClass = "Lo/o/joey/Activities/BaseAlbumActivity;",
            name = "onCreate",
            returnType = "V",
            parameters = listOf("Landroid/os/Bundle;"),
        ).method
        albumCreate.insertAt(
            albumCreate.instructions.lastIndex,
            """
            invoke-static {p0}, $MEDIA_MOTION->onViewerCreate(Landroid/app/Activity;)V
            """,
        )

        val finishTargets = listOf(
            "Lo/o/joey/Activities/PhotoViewer;" to "morphe_pv_finish",
            "Lo/o/joey/Activities/BaseAlbumActivity;" to "morphe_album_finish",
        )
        for ((owner, label) in finishTargets) {
            val finish = Fingerprint(
                definingClass = owner,
                name = "finish",
                returnType = "V",
                parameters = emptyList(),
            ).method
            finish.insertAt(
                0,
                """
                invoke-static {p0}, $MEDIA_MOTION->interceptFinish(Landroid/app/Activity;)Z
                move-result v0
                if-eqz v0, :$label
                return-void
                """,
                ExternalLabel(label, finish.instructions[0]),
            )
        }
    }
}
