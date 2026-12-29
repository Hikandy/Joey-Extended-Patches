package app.mightymorphing.patches.joey

import app.mightymorphing.patches.shared.Constants.JOEY
import app.mightymorphing.patches.shared.indexOfReference
import app.mightymorphing.patches.shared.insertAt
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.util.smali.ExternalLabel
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction

private const val FAST_VIDEO = "Lapp/mightymorphing/extension/joey/FastVideoDownloader;"

private object DownloadServiceDispatchFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/Download/DownloadService;",
    name = "y",
    returnType = "V",
    parameters = listOf("Landroid/content/Intent;"),
)

private object DownloadServiceOnEventFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/Download/DownloadService;",
    name = "onEvent",
    returnType = "V",
    parameters = listOf("Lea/j;"),
)

/**
 * Hooks Joey's DownloadService to accelerate eligible MP4 / v.redd.it downloads >= 1 MB using
 * parallel HTTP Range chunks via FastVideoDownloader, falling back seamlessly to FileDownloader.
 * Pulled in by Media and tweaks / Modern UI.
 */
internal val fastVideoDownloadHooksPatch = bytecodePatch {
    compatibleWith(JOEY)
    extendWith("extensions/extension.mpe")

    execute {
        val y = DownloadServiceDispatchFingerprint.method
        val insns = y.instructions

        // Target for skipping FileDownloader startup: 0573: const/4 v0, #0 right before m(0).
        val mCallIdx = insns.indexOfLast { insn ->
            insn is ReferenceInstruction &&
                insn.reference.toString().contains("Lo/o/joey/Download/DownloadService;->m(I)V")
        }
        if (mCallIdx <= 0 || insns[mCallIdx - 1].opcode != Opcode.CONST_4) {
            throw PatchException("DownloadService.y tail m(0) target not found")
        }
        val doneIdx = mCallIdx - 1
        val doneLabel = ExternalLabel("joey_dl_done", insns[doneIdx])

        // Branch 1 (DOWNLOADURL): right before 0170: invoke-static {}, Ly3/s;->d()Ly3/s;
        // Registers at 0170: v10=this, v0=url, v2=destPath, v3=notifBuilder, v1=notifId; v4 dead.
        val directIdx = y.indexOfReference("Ly3/s;->d()Ly3/s;")
        val directFallbackLabel = ExternalLabel("joey_normal_dl", insns[directIdx])

        // Branch 2 (REDDIT_VIDEO_URL): right before 0309: new-instance v5, DownloadService$i;
        // Registers at 0309: v10=this, v14=List<y3.a>, v9=outPath, v16=notifBuilder,
        // v15=notifId, v13=downloadInCache; v0 & v5 dead.
        val redditIdx = insns.indexOfFirst { insn ->
            insn.opcode == Opcode.NEW_INSTANCE &&
                insn is ReferenceInstruction &&
                insn.reference.toString() == "Lo/o/joey/Download/DownloadService\$i;"
        }
        if (redditIdx <= directIdx) {
            throw PatchException("DownloadService.y REDDIT_VIDEO_URL hook site not found")
        }
        val redditFallbackLabel = ExternalLabel("joey_reddit_normal", insns[redditIdx])

        // Insert in descending index order so earlier indices remain stable.
        y.insertAt(
            redditIdx,
            """
            if-nez v13, :joey_reddit_normal
            move-object/from16 v5, v16
            invoke-static {v10, v14, v9, v5, v15}, $FAST_VIDEO->tryDownloadRedditForService(Ljava/lang/Object;Ljava/util/List;Ljava/lang/String;Ljava/lang/Object;I)Z
            move-result v0
            if-eqz v0, :joey_reddit_normal
            goto/16 :joey_dl_done
            """,
            redditFallbackLabel,
            doneLabel,
        )

        y.insertAt(
            directIdx,
            """
            invoke-static {v10, v0, v2, v3, v1}, $FAST_VIDEO->tryDownloadForService(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;Ljava/lang/Object;I)Z
            move-result v4
            if-eqz v4, :joey_normal_dl
            goto/16 :joey_dl_done
            """,
            directFallbackLabel,
            doneLabel,
        )

        // Propagate notification Cancel button events (ea.j) to active FastVideoDownloader jobs.
        DownloadServiceOnEventFingerprint.method.insertAt(
            0,
            "invoke-static {p1}, $FAST_VIDEO->onCancelEvent(Ljava/lang/Object;)V",
        )
    }
}
