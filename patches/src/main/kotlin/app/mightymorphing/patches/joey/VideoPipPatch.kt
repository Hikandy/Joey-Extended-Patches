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
    }
}
