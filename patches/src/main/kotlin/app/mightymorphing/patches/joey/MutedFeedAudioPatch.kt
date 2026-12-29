package app.mightymorphing.patches.joey

import app.mightymorphing.patches.shared.Constants.JOEY
import app.mightymorphing.patches.shared.indexOfReference
import app.mightymorphing.patches.shared.insertAt
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.patch.bytecodePatch

private const val MUTED_FEED_AUDIO = "Lapp/mightymorphing/extension/joey/MutedFeedAudio;"

/**
 * Hooks Joey's ExoPlayer controller (Lab/c;) so muted inline feed videos can skip audio
 * track selection (stopping DASH/HLS audio downloads & decoding) when the opt-in
 * `skip_muted_feed_audio` setting is enabled:
 *
 * - k1(DefaultTrackSelector)V: initial track selector setup before SimpleExoPlayer is built.
 * - o1(F)V: sole caller of SimpleExoPlayer.A0(F) (setVolume) across all DEX files; handles
 *   instant mute/unmute/seekbar transitions.
 * - e1(ZLandroid/net/Uri;Z)V: controller reset/reuse reconciliation.
 * - h1()V: controller activation/playback start reconciliation (covers reused controllers).
 * - i1()V: ExoPlayer release (clears selector tracking state; chains cleanly with SponsorBlockPatch).
 */
internal val mutedFeedAudioHooksPatch = bytecodePatch {
    compatibleWith(JOEY)
    extendWith("extensions/extension.mpe")

    execute {
        // Lab/c;.k1(DefaultTrackSelector)V (classes4.dex):
        // registers=5, ins=2 (p0=v3, p1=v4), outs=2, insns=54, catches=none.
        val configureSelector = Fingerprint(
            definingClass = "Lab/c;",
            name = "k1",
            returnType = "V",
            parameters = listOf("Lcom/google/android/exoplayer2/trackselection/DefaultTrackSelector;"),
        ).method
        val applyParamsIdx = configureSelector.indexOfReference(
            "Lcom/google/android/exoplayer2/trackselection/DefaultTrackSelector;->d0(" +
                "Lcom/google/android/exoplayer2/trackselection/DefaultTrackSelector\$Parameters\$Builder;)V",
        )
        configureSelector.insertAt(
            applyParamsIdx + 1,
            """
            invoke-static {p0, p1}, $MUTED_FEED_AUDIO->onTrackSelectorConfigured(Ljava/lang/Object;Ljava/lang/Object;)V
            """,
        )

        // Lab/c;.o1(F)V (classes4.dex):
        // registers=3, ins=2 (p0=v1, p1=v2), outs=2, insns=8, catches=none.
        val setVolume = Fingerprint(
            definingClass = "Lab/c;",
            name = "o1",
            returnType = "V",
            parameters = listOf("F"),
        ).method
        setVolume.insertAt(
            0,
            """
            invoke-static {p0, p1}, $MUTED_FEED_AUDIO->onVolumeChanged(Ljava/lang/Object;F)V
            """,
        )

        // Lab/c;.e1(ZLandroid/net/Uri;Z)V (classes4.dex):
        // registers=6, ins=4 (p0=v2, p1=v3, p2=v4, p3=v5), outs=3, insns=71, catches=none.
        val resetMedia = Fingerprint(
            definingClass = "Lab/c;",
            name = "e1",
            returnType = "V",
            parameters = listOf("Z", "Landroid/net/Uri;", "Z"),
        ).method
        resetMedia.insertAt(
            0,
            """
            invoke-static {p0}, $MUTED_FEED_AUDIO->onReset(Ljava/lang/Object;)V
            """,
        )

        // Lab/c;.h1()V (classes4.dex):
        // registers=3, ins=1 (p0=v2), outs=2, insns=34, catches=none.
        val prepare = Fingerprint(
            definingClass = "Lab/c;",
            name = "h1",
            returnType = "V",
            parameters = emptyList(),
        ).method
        prepare.insertAt(
            0,
            """
            invoke-static {p0}, $MUTED_FEED_AUDIO->onPrepare(Ljava/lang/Object;)V
            """,
        )

        // Lab/c;.i1()V (classes4.dex):
        // registers=4, ins=1 (p0=v3), outs=2, insns=37, catches=none.
        // Chains cleanly with SponsorBlockPatch.kt which also inserts at index 0.
        val release = Fingerprint(
            definingClass = "Lab/c;",
            name = "i1",
            returnType = "V",
            parameters = emptyList(),
        ).method
        release.insertAt(
            0,
            """
            invoke-static {p0}, $MUTED_FEED_AUDIO->onRelease(Ljava/lang/Object;)V
            """,
        )
    }
}
