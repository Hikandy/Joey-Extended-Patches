package app.mightymorphing.patches.joey

import app.mightymorphing.patches.shared.Constants.JOEY
import app.mightymorphing.patches.shared.indexOfReference
import app.mightymorphing.patches.shared.insertAt
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction

private const val FEED_BITMAP = "Lapp/mightymorphing/extension/joey/FeedBitmapOptimizer;"

/**
 * Opt-in RGB_565 feed thumbnail optimization hooks.
 *
 * Verified DEX sites:
 * - Lpa/c;.i(Landroid/content/Context;)V (classes3.dex, 45fa30, registers=6, ins=1, outs=2)
 *     Calls FeedBitmapOptimizer.init(p0) at index 0 to load cached pref + lifecycle tracker.
 * - Le5/a;.e(Ljava/io/InputStream;Le5/c;)Le5/a$b; (classes3.dex, 3751a0, registers=7, ins=3, outs=4)
 *     After BitmapFactory.decodeStream(v5, v1, v0) with inJustDecodeBounds=true, invokes
 *     FeedBitmapOptimizer.applyConfig(v0, p2) using UIL's already-decoded outMimeType/dimensions.
 * - PhotoViewer.onResume/onPause()V and BaseAlbumActivity.onResume/onPause()V (classes4.dex,
 *     registers=2, ins=1, outs=2): tracks active fullscreen viewers so they always stay ARGB_8888.
 *
 * Toggle key: "rgb565_feed_thumbnails" in SharedPreferences("mighty_morphing"), default false.
 */
internal val feedBitmapHooksPatch = bytecodePatch {
    compatibleWith(JOEY)
    extendWith("extensions/extension.mpe")

    execute {
        val uilInit = Fingerprint(
            definingClass = "Lpa/c;",
            name = "i",
            returnType = "V",
            parameters = listOf("Landroid/content/Context;"),
        ).method
        uilInit.insertAt(
            0,
            """
            invoke-static {p0}, $FEED_BITMAP->init(Landroid/content/Context;)V
            """,
        )

        val readBounds = Fingerprint(
            definingClass = "Le5/a;",
            name = "e",
            returnType = "Le5/a\$b;",
            parameters = listOf("Ljava/io/InputStream;", "Le5/c;"),
        ).method
        val decodeIdx = readBounds.indexOfReference(
            "Landroid/graphics/BitmapFactory;->decodeStream(" +
                "Ljava/io/InputStream;Landroid/graphics/Rect;" +
                "Landroid/graphics/BitmapFactory\$Options;)Landroid/graphics/Bitmap;",
        )
        val decodeInsn = readBounds.instructions[decodeIdx] as? FiveRegisterInstruction
            ?: throw PatchException("Le5/a;->e has unexpected decodeStream instruction")
        val optionsReg = decodeInsn.registerE
        if (optionsReg > 15) {
            throw PatchException("Le5/a;->e BitmapFactory.Options register v$optionsReg is out of range")
        }
        val impl = readBounds.implementation
            ?: throw PatchException("Le5/a;->e has no implementation")
        val infoReg = impl.registerCount - 1 // p2 = Le5/c; (this=p0, stream=p1, decodingInfo=p2)
        if (infoReg > 15) {
            throw PatchException("Le5/a;->e ImageDecodingInfo register v$infoReg is out of range")
        }
        readBounds.insertAt(
            decodeIdx + 1,
            """
            invoke-static {v$optionsReg, p2}, $FEED_BITMAP->applyConfig(Landroid/graphics/BitmapFactory${'$'}Options;Ljava/lang/Object;)V
            """,
        )

        val viewerClasses = listOf(
            "Lo/o/joey/Activities/PhotoViewer;",
            "Lo/o/joey/Activities/BaseAlbumActivity;",
        )
        for (viewerClass in viewerClasses) {
            val onResume = Fingerprint(
                definingClass = viewerClass,
                name = "onResume",
                returnType = "V",
                parameters = emptyList(),
            ).method
            onResume.insertAt(
                0,
                """
                invoke-static {p0}, $FEED_BITMAP->onViewerResumed(Landroid/app/Activity;)V
                """,
            )

            val onPause = Fingerprint(
                definingClass = viewerClass,
                name = "onPause",
                returnType = "V",
                parameters = emptyList(),
            ).method
            onPause.insertAt(
                0,
                """
                invoke-static {p0}, $FEED_BITMAP->onViewerPaused(Landroid/app/Activity;)V
                """,
            )
        }
    }
}
