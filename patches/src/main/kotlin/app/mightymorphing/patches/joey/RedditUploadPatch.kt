package app.mightymorphing.patches.joey

import app.mightymorphing.patches.shared.Constants.JOEY
import app.mightymorphing.patches.shared.insertAt
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.resourcePatch
import app.morphe.patcher.util.smali.ExternalLabel
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import org.w3c.dom.Element

private const val POST_UPLOAD_EXTENSION = "Lapp/mightymorphing/extension/joey/PostUpload;"

private val editorHostStringPatch = resourcePatch {
    compatibleWith(JOEY)

    execute {
        document("res/values/strings.xml").use { strings ->
            val nodes = strings.getElementsByTagName("string")
            var button = false
            var notice = false
            for (index in 0 until nodes.length) {
                val node = nodes.item(index) as Element
                when (node.getAttribute("name")) {
                    "select_gif" -> {
                        node.textContent = "SELECT VIDEO / GIF"
                        button = true
                    }
                    "external_media_host_tutorial" -> {
                        node.textContent = "Images, GIFs, and videos are uploaded directly to Reddit."
                        notice = true
                    }
                }
            }
            if (!button || !notice) error("Joey editor upload strings were not found")
        }
        document("res/layout/editor_actions.xml").use { layout ->
            val nodes = layout.getElementsByTagName("*")
            var icon = false
            for (index in 0 until nodes.length) {
                val node = nodes.item(index) as Element
                if (!node.getAttribute("android:id").endsWith("editor_actions_gif")) continue
                val attrs = node.attributes
                for (attrIndex in 0 until attrs.length) {
                    val attr = attrs.item(attrIndex)
                    if (attr.nodeValue?.contains("animation_outline") == true) {
                        attr.nodeValue = attr.nodeValue.replace("animation_outline", "video_outline")
                        icon = true
                    } else if (attr.nodeValue?.contains("video_outline") == true) {
                        icon = true
                    }
                }
            }
            if (!icon) error("Editor video button icon was not found")
        }
    }
}

@Suppress("unused")
val redditUploadPatch = bytecodePatch(
    name = "Editor image and GIF upload",
    description = "Uploads images, GIFs, and videos straight to Reddit in posts, comments, and edits (streaming S3 uploads with JPEG video thumbnails). Adds optional body text on media posts and a Post as GIF toggle for videos. Also adds keyboard GIF upload and explains subreddit comment media rules.",
) {
    compatibleWith(JOEY)
    dependsOn(editorHostStringPatch)
    extendWith("extensions/extension.mpe")

    execute {
        val upload = EditorUploadFingerprint.method
        upload.insertAt(
            0,
            """
            invoke-static {p0, p1, p2}, Lapp/mightymorphing/extension/joey/EditorUpload;->still(Landroid/app/Activity;Ljava/util/List;Z)Z
            move-result v0
            if-nez v0, :morphe_editor_image
            invoke-static {p0, p1, p2}, Lapp/mightymorphing/extension/joey/EditorUpload;->clip(Landroid/app/Activity;Ljava/util/List;Z)Z
            move-result v0
            if-nez v0, :morphe_editor_image
            invoke-static {p0, p1, p2}, $POST_UPLOAD_EXTENSION->uploadPostMedia(Landroid/app/Activity;Ljava/util/List;Z)Z
            move-result v0
            if-nez v0, :morphe_editor_image
            """,
            ExternalLabel("morphe_editor_image", upload.instructions.last()),
        )
        for ((submit, hook) in listOf(
            CommentSubmitFingerprint.method to "attach",
            EditSubmitFingerprint.method to "attachEdit",
        )) {
            val form = submit.instructions.indexOfFirst {
                it is ReferenceInstruction && it.reference.toString().contains("f\$b;->y(Ljava/util/Map;)")
            }
            if (form < 0) error("${submit.definingClass} did not build its comment form")
            submit.insertAt(
                form,
                """
                invoke-static {p1}, Lapp/mightymorphing/extension/joey/EditorUpload;->$hook(Ljava/util/Map;)V
                """,
            )
        }
        val comment = CommentSubmitFingerprint.method
        val jsonGet = comment.instructions.indexOfFirst {
            it is ReferenceInstruction && it.reference.toString().contains("JsonNode;->get(Ljava/lang/String;)")
        }
        val continueAt = comment.instructions[jsonGet + 2]
        comment.insertAt(
            jsonGet + 2,
            """
            invoke-static {p1}, Lapp/mightymorphing/extension/joey/EditorUpload;->submittedId(Ljava/lang/Object;)Ljava/lang/String;
            move-result-object v5
            if-eqz v5, :morphe_comment_id
            return-object v5
            """,
            ExternalLabel("morphe_comment_id", continueAt),
        )
        val result = ReplyResultFingerprint.method
        val handler = result.instructions.indexOfLast { it.opcode == Opcode.MOVE_EXCEPTION }
        result.insertAt(
            handler + 1,
            """
            const/4 p1, 0x0
            invoke-static {p1}, Lapp/mightymorphing/extension/joey/EditorUpload;->submittedId(Ljava/lang/Object;)Ljava/lang/String;
            move-result-object p1
            if-eqz p1, :morphe_reply_error
            return-object p1
            """,
            ExternalLabel("morphe_reply_error", result.instructions[handler + 1]),
        )
        ReplyErrorFingerprint.method.insertAt(
            0,
            """
            invoke-static {p0, p1}, Lapp/mightymorphing/extension/joey/CommentRules;->explain(Landroid/app/Activity;Ljava/lang/String;)Ljava/lang/String;
            move-result-object p1
            """,
        )
        // Looks up what the subreddit allows in comments as the reply screen opens.
        ReplyContextFingerprint.method.insertAt(
            0,
            """
            invoke-static {p0}, Lapp/mightymorphing/extension/joey/CommentRules;->prepare(Landroid/app/Activity;)V
            """,
        )
        val gifHost = upload.instructions.indexOfFirst {
            it is ReferenceInstruction && it.reference.toString().contains("EditorActivity\$k;-><init>")
        }
        if (gifHost > 0) {
            upload.replaceInstruction(gifHost - 1, "new-instance v2, Lo/o/joey/Activities/EditorActivity\$m;")
            upload.replaceInstruction(
                gifHost,
                "invoke-direct {v2, p0, p1, p2}, Lo/o/joey/Activities/EditorActivity\$m;-><init>(Lo/o/joey/Activities/EditorActivity;Ljava/util/List;Z)V",
            )
            upload.replaceInstruction(
                gifHost + 1,
                "iput-object v2, p0, Lo/o/joey/Activities/EditorActivity;->W0:Lo/o/joey/Activities/EditorActivity\$m;",
            )
            upload.replaceInstruction(gifHost + 2, "invoke-static {v2}, Lzd/c;->q(Landroid/os/AsyncTask;)V")
        }

        // Attach optional body text box + videogif toggle on SubmitActivity's Media tab.
        val submitCreate = SubmitActivityCreateFingerprint.method
        submitCreate.insertAt(
            submitCreate.instructions.lastIndex,
            """
            invoke-static {p0}, $POST_UPLOAD_EXTENSION->attachBodyUi(Landroid/app/Activity;)V
            """,
        )

        // Apply media body text to AccountManager$b before submission.
        SubmitActivityApplyBuilderFingerprint.method.insertAt(
            0,
            """
            invoke-static {p0, p1}, $POST_UPLOAD_EXTENSION->applyMediaBody(Landroid/app/Activity;Ljava/lang/Object;)V
            """,
        )

        // Guard back navigation if the user typed body text on the Media tab.
        val submitBack = SubmitActivityBackPressedFingerprint.method
        val superIdx = submitBack.instructions.indexOfFirst {
            it is ReferenceInstruction && it.reference.toString().contains("ComponentActivity;->onBackPressed()V")
        }
        val r4Idx = submitBack.instructions.indexOfFirst {
            it is ReferenceInstruction && it.reference.toString().contains("SubmitActivity;->R4()V")
        }
        if (superIdx < 0 || r4Idx < 0) {
            error("SubmitActivity.onBackPressed did not match expected super/R4 instructions")
        }
        submitBack.insertAt(
            superIdx,
            """
            invoke-static {p0}, $POST_UPLOAD_EXTENSION->hasMediaBody(Landroid/app/Activity;)Z
            move-result v0
            if-nez v0, :morphe_media_body_discard
            """,
            ExternalLabel("morphe_media_body_discard", submitBack.instructions[r4Idx]),
        )

        // Capture builder body text at start of AccountManager.u (before p1 is overwritten)
        // and include it in /api/submit form params (or convert self-post inline media markers).
        val postSubmit = PostSubmitFingerprint.method
        val formIdx = postSubmit.instructions.indexOfFirst {
            it is ReferenceInstruction && it.reference.toString().contains("f\$b;->y(Ljava/util/Map;)")
        }
        if (formIdx < 0) error("${postSubmit.definingClass}->u did not build its submit form")
        val mapReg = (postSubmit.instructions[formIdx] as FiveRegisterInstruction).registerD
        postSubmit.insertAt(
            formIdx,
            """
            invoke-static {v$mapReg}, $POST_UPLOAD_EXTENSION->prepareSubmit(Ljava/util/Map;)V
            """,
        )
        postSubmit.insertAt(
            0,
            """
            invoke-static {p1}, $POST_UPLOAD_EXTENSION->captureBuilder(Ljava/lang/Object;)V
            """,
        )

        val input = EditorInputFingerprint.method
        input.insertAt(
            0,
            """
            invoke-static {p1}, Lapp/mightymorphing/extension/joey/KeyboardGif;->remember(Landroid/view/inputmethod/EditorInfo;)V
            """,
        )
        input.insertAt(
            input.instructions.lastIndex,
            """
            invoke-static {p0, p1}, Lapp/mightymorphing/extension/joey/KeyboardGif;->wrap(Landroid/view/View;Landroid/view/inputmethod/InputConnection;)Landroid/view/inputmethod/InputConnection;
            move-result-object p1
            """,
        )
    }
}
