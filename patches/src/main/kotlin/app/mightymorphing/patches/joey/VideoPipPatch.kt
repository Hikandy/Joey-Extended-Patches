package app.mightymorphing.patches.joey

import app.mightymorphing.patches.shared.Constants.JOEY
import app.mightymorphing.patches.shared.indexOfReference
import app.mightymorphing.patches.shared.insertAt
import app.mightymorphing.patches.shared.setBody
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.resourcePatch
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod.Companion.toMutable
import app.morphe.patcher.util.smali.ExternalLabel
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodParameter
import org.w3c.dom.Element

private const val VIDEO_PIP = "Lapp/mightymorphing/extension/joey/VideoPip;"
private const val COMMENT_PIP = "Lapp/mightymorphing/extension/joey/CommentVideoPip;"
private const val PHOTO_VIEWER_DESC = "Lo/o/joey/Activities/PhotoViewer;"

private val videoPipManifestPatch = resourcePatch {
    compatibleWith(JOEY)

    execute {
        document("AndroidManifest.xml").use { manifest ->
            val activities = manifest.getElementsByTagName("activity")
            for (i in 0 until activities.length) {
                val el = activities.item(i) as Element
                if (el.getAttribute("android:name") == "o.o.joey.Activities.PhotoViewer") {
                    el.setAttribute("android:supportsPictureInPicture", "true")
                }
            }
        }
    }
}

private object PipPhotoViewerCreateFingerprint : Fingerprint(
    definingClass = PHOTO_VIEWER_DESC,
    name = "onCreate",
    returnType = "V",
    parameters = listOf("Landroid/os/Bundle;"),
)

private object PipPhotoViewerResumeFingerprint : Fingerprint(
    definingClass = PHOTO_VIEWER_DESC,
    name = "onResume",
    returnType = "V",
    parameters = emptyList(),
)

private object PipPhotoViewerPauseFingerprint : Fingerprint(
    definingClass = PHOTO_VIEWER_DESC,
    name = "onPause",
    returnType = "V",
    parameters = emptyList(),
)

private object PipPhotoViewerDestroyFingerprint : Fingerprint(
    definingClass = PHOTO_VIEWER_DESC,
    name = "onDestroy",
    returnType = "V",
    parameters = emptyList(),
)

private object PipJaVPauseFingerprint : Fingerprint(
    definingClass = "Lja/v;",
    name = "onPause",
    returnType = "V",
    parameters = emptyList(),
)

private object PipExoStateFingerprint : Fingerprint(
    definingClass = "Lab/c;",
    name = "h0",
    returnType = "V",
    parameters = listOf("Z", "I"),
)

private object PipExoVideoSizeFingerprint : Fingerprint(
    definingClass = "Lab/c;",
    name = "m",
    returnType = "V",
    parameters = listOf("Lcom/google/android/exoplayer2/video/VideoSize;"),
)

private object PipExoReleaseOthersFingerprint : Fingerprint(
    definingClass = "Lab/c;",
    name = "y0",
    returnType = "V",
    parameters = listOf("Lab/c;"),
)

private object PipExoOtherPlayEventFingerprint : Fingerprint(
    definingClass = "Lab/c;",
    name = "onEvent",
    returnType = "V",
    parameters = listOf("Lea/b2;"),
)

private object PipFeedAutoplayStartFingerprint : Fingerprint(
    definingClass = "Lx8/f0;",
    name = "m",
    returnType = "V",
    parameters = emptyList(),
)

private object PipExoPlayStartFingerprint : Fingerprint(
    definingClass = "Lab/c;",
    name = "w1",
    returnType = "V",
    parameters = emptyList(),
)

private object CommentPipHolderPauseFingerprint : Fingerprint(
    definingClass = "Lx8/f0;",
    name = "o",
    returnType = "V",
    parameters = emptyList(),
)

private object CommentPipHeaderAttachFingerprint : Fingerprint(
    definingClass = "Lx8/f0\$b;",
    name = "onViewAttachedToWindow",
    returnType = "V",
    parameters = listOf("Landroid/view/View;"),
)

private object CommentPipHeaderDetachFingerprint : Fingerprint(
    definingClass = "Lx8/f0\$b;",
    name = "onViewDetachedFromWindow",
    returnType = "V",
    parameters = listOf("Landroid/view/View;"),
)

private object CommentPipHolderResetFingerprint : Fingerprint(
    definingClass = "Lx8/f0;",
    name = "t",
    returnType = "V",
    parameters = emptyList(),
)

private object CommentPipActivityResumeFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/Activities/CommentActivity;",
    name = "onResume",
    returnType = "V",
    parameters = emptyList(),
)

private object CommentPipActivityPauseFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/Activities/CommentActivity;",
    name = "onPause",
    returnType = "V",
    parameters = emptyList(),
)

private object CommentPipActivityDestroyFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/Activities/CommentActivity;",
    name = "onDestroy",
    returnType = "V",
    parameters = emptyList(),
)

private object CommentPipPageSelectedFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/Activities/CommentActivity\$a;",
    name = "onPageSelected",
    returnType = "V",
    parameters = listOf("I"),
)

private object CommentPipScrollStateFingerprint : Fingerprint(
    definingClass = "Lnc/b\$a;",
    name = "onScrollStateChanged",
    returnType = "V",
    parameters = listOf("Landroidx/recyclerview/widget/RecyclerView;", "I"),
)

private object CommentPipFragmentPauseFingerprint : Fingerprint(
    definingClass = "Lja/h;",
    name = "onPause",
    returnType = "V",
    parameters = emptyList(),
)

private object CommentPipFragmentDestroyViewFingerprint : Fingerprint(
    definingClass = "Lja/h;",
    name = "onDestroyView",
    returnType = "V",
    parameters = emptyList(),
)

/**
 * Apollo-style Picture-in-Picture (PiP) for video posts inside Joey's PhotoViewer.
 * No name, so it is not listed separately in Morphe; pulled in by Media and tweaks & Modern UI.
 */
internal val videoPipHooksPatch = bytecodePatch {
    compatibleWith(JOEY)
    dependsOn(videoPipManifestPatch)
    extendWith("extensions/extension.mpe")

    execute {
        PipPhotoViewerCreateFingerprint.method.insertAt(
            0,
            "invoke-static {p0}, $VIDEO_PIP->onCreate(Landroid/app/Activity;)V",
        )

        val pvResume = PipPhotoViewerResumeFingerprint.method
        pvResume.insertAt(
            pvResume.instructions.lastIndex,
            "invoke-static {p0}, $VIDEO_PIP->onResume(Landroid/app/Activity;)V",
        )

        PipPhotoViewerPauseFingerprint.method.insertAt(
            0,
            "invoke-static {p0}, $VIDEO_PIP->onPause(Landroid/app/Activity;)V",
        )

        PipPhotoViewerDestroyFingerprint.method.insertAt(
            0,
            "invoke-static {p0}, $VIDEO_PIP->onDestroy(Landroid/app/Activity;)V",
        )

        // Add virtual lifecycle overrides on PhotoViewer (guarding against duplicates).
        val pvClass = PipPhotoViewerCreateFingerprint.classDef
        fun addVirtualOverride(
            name: String,
            params: List<String>,
            registers: Int,
            body: String,
        ) {
            val alreadyExists = pvClass.methods.any {
                it.name == name && it.parameterTypes.map(CharSequence::toString) == params
            } || pvClass.virtualMethods.any {
                it.name == name && it.parameterTypes.map(CharSequence::toString) == params
            }
            if (alreadyExists) return
            val method = ImmutableMethod(
                PHOTO_VIEWER_DESC,
                name,
                params.map { ImmutableMethodParameter(it, null, null) },
                "V",
                AccessFlags.PUBLIC.value,
                null,
                null,
                MutableMethodImplementation(registers),
            ).toMutable()
            pvClass.methods.add(method)
            pvClass.virtualMethods.add(method)
            method.setBody(registers, body)
        }

        addVirtualOverride(
            name = "onStop",
            params = emptyList(),
            registers = 1,
            body = """
                invoke-super {p0}, Lo/o/joey/Activities/BaseActivity;->onStop()V
                invoke-static {p0}, $VIDEO_PIP->onStop(Landroid/app/Activity;)V
                return-void
            """,
        )

        addVirtualOverride(
            name = "onUserLeaveHint",
            params = emptyList(),
            registers = 1,
            body = """
                invoke-super {p0}, Lo/o/joey/Activities/BaseActivity;->onUserLeaveHint()V
                invoke-static {p0}, $VIDEO_PIP->onUserLeaveHint(Landroid/app/Activity;)V
                return-void
            """,
        )

        addVirtualOverride(
            name = "onPictureInPictureModeChanged",
            params = listOf("Z", "Landroid/content/res/Configuration;"),
            registers = 3,
            body = """
                invoke-super {p0, p1, p2}, Lo/o/joey/Activities/BaseActivity;->onPictureInPictureModeChanged(ZLandroid/content/res/Configuration;)V
                invoke-static {p0, p1}, $VIDEO_PIP->onPipModeChanged(Landroid/app/Activity;Z)V
                return-void
            """,
        )

        addVirtualOverride(
            name = "onPictureInPictureModeChanged",
            params = listOf("Z"),
            registers = 2,
            body = """
                invoke-super {p0, p1}, Lo/o/joey/Activities/BaseActivity;->onPictureInPictureModeChanged(Z)V
                invoke-static {p0, p1}, $VIDEO_PIP->onPipModeChanged(Landroid/app/Activity;Z)V
                return-void
            """,
        )

        // Lja/v;.onPause(): keep ExoPlayer playing while entering/in PiP (teardown happens in onStop()).
        val jaVPause = PipJaVPauseFingerprint.method
        val g1Idx = jaVPause.indexOfReference("Lab/c;->g1()V")
        val retInsn = jaVPause.instructions[g1Idx + 1]
        jaVPause.insertAt(
            g1Idx - 1,
            """
            invoke-static {p0}, $VIDEO_PIP->shouldKeepPlayingOnPause(Ljava/lang/Object;)Z
            move-result v0
            if-nez v0, :morphe_pip_keep_playing
            """,
            ExternalLabel("morphe_pip_keep_playing", retInsn),
        )

        // Lab/c;.h0(ZI) — outs=4 fits 3-arg static call.
        PipExoStateFingerprint.method.insertAt(
            0,
            "invoke-static {p0, p1, p2}, $VIDEO_PIP->onExoStateChanged(Ljava/lang/Object;ZI)V",
        )

        // Lab/c;.m(VideoSize) — outs=2 fits 2-arg static call.
        PipExoVideoSizeFingerprint.method.insertAt(
            0,
            "invoke-static {p0, p1}, $VIDEO_PIP->onExoVideoSize(Ljava/lang/Object;Ljava/lang/Object;)V",
        )

        // Lab/c;.w1() — enforce single-player audio & block competing feed/offscreen starts before q(true).
        val playStart = PipExoPlayStartFingerprint.method
        val qIdx = playStart.indexOfReference("Lcom/google/android/exoplayer2/SimpleExoPlayer;->q(Z)V")
        val playStartTarget = playStart.instructions[qIdx - 2]
        playStart.insertAt(
            qIdx - 2,
            """
            invoke-static {p0}, $VIDEO_PIP->beforeExoPlayStart(Ljava/lang/Object;)Z
            move-result v0
            if-eqz v0, :morphe_pip_allow_play
            return-void
            """,
            ExternalLabel("morphe_pip_allow_play", playStartTarget),
        )

        // Lab/c;.y0(Lab/c;) — skip releasing players protected by system PiP.
        PipExoReleaseOthersFingerprint.method.setBody(
            1,
            """
            invoke-static {p0}, $VIDEO_PIP->releaseOtherPlayers(Ljava/lang/Object;)V
            return-void
            """,
        )

        // Lab/c;.onEvent(Lea/b2;) — ignore pause-other-player events for protected system PiP players.
        val otherPlay = PipExoOtherPlayEventFingerprint.method
        val otherPlayFirst = otherPlay.instructions[0]
        otherPlay.insertAt(
            0,
            """
            invoke-static {p0}, $VIDEO_PIP->shouldProtectExoHelper(Ljava/lang/Object;)Z
            move-result v0
            if-eqz v0, :morphe_pip_allow_event
            return-void
            """,
            ExternalLabel("morphe_pip_allow_event", otherPlayFirst),
        )

        // Lx8/f0;.m() — block competing feed/offscreen autoplay and dock back floating PiP if same holder.
        val feedStart = PipFeedAutoplayStartFingerprint.method
        val feedStartFirst = feedStart.instructions[0]
        feedStart.insertAt(
            0,
            """
            invoke-static {p0}, $VIDEO_PIP->shouldBlockCompetingAutoplay(Ljava/lang/Object;)Z
            move-result v0
            if-eqz v0, :morphe_pip_allow_feed_start
            return-void
            """,
            ExternalLabel("morphe_pip_allow_feed_start", feedStartFirst),
        )

        // Lx8/f0;.o() — non-blocking cleanup when a floating holder is paused by AutoPlayGuy or lifecycle.
        CommentPipHolderPauseFingerprint.method.insertAt(
            0,
            "invoke-static {p0}, $COMMENT_PIP->onHolderPaused(Ljava/lang/Object;)V",
        )

        // Lx8/f0$b;.onViewDetachedFromWindow(View) — auto-minimize & keep playing only on scroll detach.
        val headerDetach = CommentPipHeaderDetachFingerprint.method
        val headerDetachFirst = headerDetach.instructions[0]
        headerDetach.insertAt(
            0,
            """
            invoke-static {p0}, $COMMENT_PIP->shouldKeepPlayingOnHeaderDetach(Ljava/lang/Object;)Z
            move-result v0
            if-eqz v0, :morphe_comment_pip_orig_detach
            return-void
            """,
            ExternalLabel("morphe_comment_pip_orig_detach", headerDetachFirst),
        )

        // Lx8/f0$b;.onViewAttachedToWindow(View) — dock back promptly when post header re-attaches.
        CommentPipHeaderAttachFingerprint.method.setBody(
            2,
            """
            invoke-static {p0}, $COMMENT_PIP->onHeaderViewAttached(Ljava/lang/Object;)V
            return-void
            """,
        )

        // Lx8/f0;.t() — cleanly dismiss floating mini-player before holder reset.
        CommentPipHolderResetFingerprint.method.insertAt(
            0,
            "invoke-static {p0}, $COMMENT_PIP->onHolderReset(Ljava/lang/Object;)V",
        )

        // CommentActivity.onResume / onPause / onDestroy — silence background feed & tear down PiP.
        CommentPipActivityResumeFingerprint.method.insertAt(
            0,
            "invoke-static {p0}, $COMMENT_PIP->onActivityResumed(Landroid/app/Activity;)V",
        )
        CommentPipActivityPauseFingerprint.method.insertAt(
            0,
            "invoke-static {p0}, $COMMENT_PIP->onActivityStopped(Landroid/app/Activity;)V",
        )
        CommentPipActivityDestroyFingerprint.method.insertAt(
            0,
            "invoke-static {p0}, $COMMENT_PIP->onActivityDestroyed(Landroid/app/Activity;)V",
        )

        // CommentActivity$a;.onPageSelected(I) — dismiss floating PiP and stop offscreen page audio on swipe.
        CommentPipPageSelectedFingerprint.method.insertAt(
            0,
            "invoke-static {p0}, $COMMENT_PIP->onViewPagerPageSelected(Ljava/lang/Object;)V",
        )

        // Lnc/b$a; — native RecyclerView.OnScrollListener unconditionally attached to every Lja/h;.y.
        val scrollStateMethod = CommentPipScrollStateFingerprint.method
        scrollStateMethod.insertAt(
            0,
            "invoke-static {p1}, $COMMENT_PIP->onCommentRecyclerScrolled(Landroid/view/View;)V",
        )
        val scrollListenerClass = CommentPipScrollStateFingerprint.classDef
        val onScrolledParams = listOf("Landroidx/recyclerview/widget/RecyclerView;", "I", "I")
        val existingOnScrolled = scrollListenerClass.methods.firstOrNull {
            it.name == "onScrolled" && it.parameterTypes.map(CharSequence::toString) == onScrolledParams
        } ?: scrollListenerClass.virtualMethods.firstOrNull {
            it.name == "onScrolled" && it.parameterTypes.map(CharSequence::toString) == onScrolledParams
        }
        if (existingOnScrolled != null) {
            existingOnScrolled.insertAt(
                0,
                "invoke-static {p1}, $COMMENT_PIP->onCommentRecyclerScrolled(Landroid/view/View;)V",
            )
        } else {
            val onScrolledMethod = ImmutableMethod(
                scrollListenerClass.type,
                "onScrolled",
                onScrolledParams.map { ImmutableMethodParameter(it, null, null) },
                "V",
                AccessFlags.PUBLIC.value,
                null,
                null,
                MutableMethodImplementation(4),
            ).toMutable()
            scrollListenerClass.methods.add(onScrolledMethod)
            scrollListenerClass.virtualMethods.add(onScrolledMethod)
            onScrolledMethod.setBody(
                4,
                """
                invoke-super {p0, p1, p2, p3}, Landroidx/recyclerview/widget/RecyclerView${'$'}s;->onScrolled(Landroidx/recyclerview/widget/RecyclerView;II)V
                invoke-static {p1}, $COMMENT_PIP->onCommentRecyclerScrolled(Landroid/view/View;)V
                return-void
                """,
            )
        }

        // Lja/h;.onPause / onDestroyView — tear down floating mini-player for that page.
        CommentPipFragmentPauseFingerprint.method.insertAt(
            0,
            "invoke-static {p0}, $COMMENT_PIP->onCommentFragmentPaused(Ljava/lang/Object;)V",
        )
        CommentPipFragmentDestroyViewFingerprint.method.insertAt(
            0,
            "invoke-static {p0}, $COMMENT_PIP->onCommentFragmentPaused(Ljava/lang/Object;)V",
        )
    }
}
