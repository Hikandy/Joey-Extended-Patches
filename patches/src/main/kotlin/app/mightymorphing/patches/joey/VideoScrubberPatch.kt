package app.mightymorphing.patches.joey

import app.mightymorphing.patches.shared.Constants.JOEY
import app.mightymorphing.patches.shared.insertAt
import app.mightymorphing.patches.shared.writeBody
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.patch.bytecodePatch

private const val VIDEO_SCRUBBER = "Lapp/mightymorphing/extension/joey/VideoScrubber;"

/**
 * PhotoViewer.dispatchTouchEvent(MotionEvent)Z
 * Original DEX (classes4.dex): registers=2, ins=2, outs=2, catches=none.
 *   0000: invoke-super {v0, v1}, Lo/o/joey/Activities/BaseActivity;.dispatchTouchEvent:(Landroid/view/MotionEvent;)Z
 *   0003: move-result v1
 *   0004: return v1
 */
private object PhotoViewerDispatchTouchFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/Activities/PhotoViewer;",
    name = "dispatchTouchEvent",
    returnType = "Z",
    parameters = listOf("Landroid/view/MotionEvent;"),
)

/**
 * PhotoViewer.onPause()V
 * Original DEX (classes4.dex): registers=2, ins=1, outs=2, catches=none.
 *   0000: invoke-static {v1}, Lzd/s;.b:(Ljava/lang/Object;)V
 *   0003: iget-object v0, v1, Lo/o/joey/Activities/PhotoViewer;.f1:Lcom/google/android/material/appbar/AppBarLayout;
 *   0005: invoke-virtual {v0, v1}, Lcom/google/android/material/appbar/AppBarLayout;.removeOnOffsetChangedListener:(...)V
 *   0008: invoke-super {v1}, Lo/o/joey/Activities/BaseActivity;.onPause:()V
 *   000b: return-void
 */
private object PhotoViewerPauseFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/Activities/PhotoViewer;",
    name = "onPause",
    returnType = "V",
    parameters = emptyList(),
)

/**
 * PhotoViewer.onDestroy()V
 * Original DEX (classes4.dex): registers=1, ins=1, outs=1, catches=none.
 *   0000: invoke-super {v0}, Lo/o/joey/Activities/BaseActivity;.onDestroy:()V
 *   0003: return-void
 */
private object PhotoViewerDestroyFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/Activities/PhotoViewer;",
    name = "onDestroy",
    returnType = "V",
    parameters = emptyList(),
)

/**
 * Apollo-style horizontal drag scrubbing for videos and animated GIFs inside PhotoViewer only.
 * Never hooks BaseAlbumActivity so horizontal album paging stays untouched.
 * No name, so it is not listed separately in Morphe; pulled in by Media and tweaks & Modern UI.
 */
internal val videoScrubberHooksPatch = bytecodePatch {
    compatibleWith(JOEY)
    extendWith("extensions/extension.mpe")

    execute {
        writeBody(
            PhotoViewerDispatchTouchFingerprint.method,
            3,
            """
            invoke-static {p0, p1}, $VIDEO_SCRUBBER->onDispatchTouchEvent(Landroid/app/Activity;Landroid/view/MotionEvent;)Z
            move-result v0
            if-eqz v0, :vs_orig
            const/4 v0, 0x1
            return v0
            :vs_orig
            invoke-super {p0, p1}, Lo/o/joey/Activities/BaseActivity;->dispatchTouchEvent(Landroid/view/MotionEvent;)Z
            move-result v0
            return v0
            """,
        )

        PhotoViewerPauseFingerprint.method.insertAt(
            0,
            "invoke-static {p0}, $VIDEO_SCRUBBER->onPause(Landroid/app/Activity;)V",
        )

        PhotoViewerDestroyFingerprint.method.insertAt(
            0,
            "invoke-static {p0}, $VIDEO_SCRUBBER->onDestroy(Landroid/app/Activity;)V",
        )
    }
}
