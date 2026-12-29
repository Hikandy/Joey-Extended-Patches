package app.mightymorphing.patches.joey

import app.mightymorphing.patches.shared.Constants.JOEY
import app.mightymorphing.patches.shared.insertAt
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.patch.bytecodePatch

private const val SPONSOR_BLOCK = "Lapp/mightymorphing/extension/joey/SponsorBlock;"

/**
 * Hooks Joey's ExoPlayer controller (Lab/c;) for privacy-preserving SponsorBlock skipping:
 * - h0(ZI)V: playback state & playWhenReady changes (chains cleanly with MediaPatch.kt)
 * - O1()V: existing timebar progress updater (zero custom polling timer)
 * - i1()V: ExoPlayer release (clears active session & stale segments)
 */
internal val sponsorBlockHooksPatch = bytecodePatch {
    compatibleWith(JOEY)
    extendWith("extensions/extension.mpe")

    execute {
        // Lab/c;.h0(ZI)V: registers=6, ins=3 (p0=v3, p1=v4, p2=v5), outs=4, catches=none.
        val stateChanged = Fingerprint(
            definingClass = "Lab/c;",
            name = "h0",
            returnType = "V",
            parameters = listOf("Z", "I"),
        ).method
        stateChanged.insertAt(
            0,
            """
            invoke-static {p0, p1, p2}, $SPONSOR_BLOCK->onStateChanged(Ljava/lang/Object;ZI)V
            """,
        )

        // Lab/c;.O1()V: registers=12, ins=1 (p0=v11), outs=4, catches=0x0040..0x0043 only.
        val progress = Fingerprint(
            definingClass = "Lab/c;",
            name = "O1",
            returnType = "V",
            parameters = emptyList(),
        ).method
        progress.insertAt(
            0,
            """
            invoke-static {p0}, $SPONSOR_BLOCK->onProgress(Ljava/lang/Object;)V
            """,
        )

        // Lab/c;.i1()V: registers=4, ins=1 (p0=v3), outs=2, catches=none.
        val release = Fingerprint(
            definingClass = "Lab/c;",
            name = "i1",
            returnType = "V",
            parameters = emptyList(),
        ).method
        release.insertAt(
            0,
            """
            invoke-static {p0}, $SPONSOR_BLOCK->onRelease(Ljava/lang/Object;)V
            """,
        )
    }
}
