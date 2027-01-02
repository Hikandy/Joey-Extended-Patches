package app.mightymorphing.patches.joey

import app.mightymorphing.patches.shared.Constants.JOEY
import app.mightymorphing.patches.shared.indexOfReference
import app.mightymorphing.patches.shared.insertAt
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.util.smali.ExternalLabel

private const val VIDEO_HOLD_SPEED = "Lapp/mightymorphing/extension/joey/VideoHoldSpeed;"

private object BaseActivityDispatchTouchFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/Activities/BaseActivity;",
    name = "dispatchTouchEvent",
    returnType = "Z",
    parameters = listOf("Landroid/view/MotionEvent;"),
)

private object BaseActivityDestroyFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/Activities/BaseActivity;",
    name = "onDestroy",
    returnType = "V",
    parameters = emptyList(),
)

private object ExoViewSetPlayerFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/CustomViews/ZSimpleExoplayerView;",
    name = "setPlayer",
    returnType = "V",
    parameters = listOf("Lcom/google/android/exoplayer2/Player;"),
)

private object ExoViewSetVisibilityFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/CustomViews/ZSimpleExoplayerView;",
    name = "setVisibility",
    returnType = "V",
    parameters = listOf("I"),
)

/**
 * YouTube-style hold for 2x video playback speed across inline feed autoplay videos,
 * comment-header videos, album video slides, and fullscreen PhotoViewer (including native YouTube).
 * No name, so it is not listed separately in Morphe; pulled in by Media and tweaks, Modern UI,
 * and YouTube native player.
 */
internal val videoHoldSpeedHooksPatch = bytecodePatch {
    compatibleWith(JOEY)
    extendWith("extensions/extension.mpe")

    execute {
        val dispatch = BaseActivityDispatchTouchFingerprint.method
        val nbIdx = dispatch.indexOfReference("Lnb/a;->a()Z")
        dispatch.insertAt(
            nbIdx,
            """
            invoke-static {p0, p1}, $VIDEO_HOLD_SPEED->onDispatchTouchEvent(Landroid/app/Activity;Landroid/view/MotionEvent;)Z
            move-result v0
            if-eqz v0, :vhs_dispatch_pass
            const/4 v0, 0x1
            return v0
            """,
            ExternalLabel("vhs_dispatch_pass", dispatch.instructions[nbIdx]),
        )

        BaseActivityPauseFingerprint.method.insertAt(
            0,
            "invoke-static {p0}, $VIDEO_HOLD_SPEED->onActivityPaused(Landroid/app/Activity;)V",
        )

        BaseActivityStopFingerprint.method.insertAt(
            0,
            "invoke-static {p0}, $VIDEO_HOLD_SPEED->onActivityPaused(Landroid/app/Activity;)V",
        )

        BaseActivityWindowFocusFingerprint.method.insertAt(
            0,
            "invoke-static {p0, p1}, $VIDEO_HOLD_SPEED->onWindowFocusChanged(Landroid/app/Activity;Z)V",
        )

        BaseActivityDestroyFingerprint.method.insertAt(
            0,
            "invoke-static {p0}, $VIDEO_HOLD_SPEED->onActivityDestroyed(Landroid/app/Activity;)V",
        )

        ExoViewSetPlayerFingerprint.method.insertAt(
            0,
            "invoke-static {p0, p1}, $VIDEO_HOLD_SPEED->onExoViewSetPlayer(Landroid/view/View;Ljava/lang/Object;)V",
        )

        val setVis = ExoViewSetVisibilityFingerprint.method
        setVis.insertAt(
            setVis.instructions.lastIndex,
            "invoke-static {p0, p1}, $VIDEO_HOLD_SPEED->onExoViewSetVisibility(Landroid/view/View;I)V",
        )

        val peek = PeekActionFingerprint.method
        peek.insertAt(
            0,
            """
            invoke-static {p1}, $VIDEO_HOLD_SPEED->shouldSuppressPeek(Landroid/view/View;)Z
            move-result v0
            if-eqz v0, :vhs_peek_pass
            return-void
            """,
            ExternalLabel("vhs_peek_pass", peek.instructions[0]),
        )
    }
}
