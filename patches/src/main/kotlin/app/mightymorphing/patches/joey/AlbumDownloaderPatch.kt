package app.mightymorphing.patches.joey

import app.mightymorphing.patches.shared.Constants.JOEY
import app.mightymorphing.patches.shared.indexOfReference
import app.mightymorphing.patches.shared.insertAt
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.util.smali.ExternalLabel
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction

private const val ALBUM_DOWNLOADER = "Lapp/mightymorphing/extension/joey/AlbumDownloader;"

/** No name, so it is not listed separately in Morphe. Pulled in by Media and tweaks / Modern UI. */
internal val albumDownloaderHooksPatch = bytecodePatch {
    compatibleWith(JOEY)
    extendWith("extensions/extension.mpe")

    execute {
        // 1. BaseAlbumActivity.onCreateOptionsMenu(Menu)Z
        //    registers=4, ins=2, outs=3, insns=24.
        //    Right after MenuInflater.inflate(ILandroid/view/Menu;)V, v2=this and v3=Menu.
        val createMenu = Fingerprint(
            definingClass = "Lo/o/joey/Activities/BaseAlbumActivity;",
            name = "onCreateOptionsMenu",
            returnType = "Z",
            parameters = listOf("Landroid/view/Menu;"),
        ).method
        val inflateIdx = createMenu.indexOfReference("Landroid/view/MenuInflater;->inflate(ILandroid/view/Menu;)V")
        val inflateCall = createMenu.instructions[inflateIdx] as FiveRegisterInstruction
        val menuReg = "v${inflateCall.registerE}"
        createMenu.insertAt(
            inflateIdx + 1,
            """
            invoke-static {p0, $menuReg}, $ALBUM_DOWNLOADER->onCreateOptionsMenu(Landroid/app/Activity;Landroid/view/Menu;)V
            """,
        )

        // 2. BaseAlbumActivity.onOptionsItemSelected(MenuItem)Z
        //    registers=5, ins=2, outs=3, insns=120.
        //    v0 is free at entry (first instruction overwrites v0 with getItemId()).
        val selectMenu = Fingerprint(
            definingClass = "Lo/o/joey/Activities/BaseAlbumActivity;",
            name = "onOptionsItemSelected",
            returnType = "Z",
            parameters = listOf("Landroid/view/MenuItem;"),
        ).method
        selectMenu.insertAt(
            0,
            """
            invoke-static {p0, p1}, $ALBUM_DOWNLOADER->onOptionsItemSelected(Landroid/app/Activity;Landroid/view/MenuItem;)Z
            move-result v0
            if-eqz v0, :joey_album_options_item
            const/4 v0, 0x1
            return v0
            """,
            ExternalLabel("joey_album_options_item", selectMenu.instructions[0]),
        )

        // 3. BaseAlbumActivity.onResume()V
        //    registers=2, ins=1, outs=2, insns=12.
        //    Attach the floating "Download all" pill after Joey finishes onResume().
        val onResume = Fingerprint(
            definingClass = "Lo/o/joey/Activities/BaseAlbumActivity;",
            name = "onResume",
            returnType = "V",
            parameters = emptyList(),
        ).method
        onResume.insertAt(
            onResume.instructions.lastIndex,
            """
            invoke-static {p0}, $ALBUM_DOWNLOADER->attach(Landroid/app/Activity;)V
            """,
        )

        // 4. BaseAlbumActivity.y3()V
        //    registers=5, ins=1, outs=2, insns=128.
        //    Called by RedditGalleryActivity$b, IAActivity$b, and VgyAlbumActivity$b once items load.
        val itemsReady = Fingerprint(
            definingClass = "Lo/o/joey/Activities/BaseAlbumActivity;",
            name = "y3",
            returnType = "V",
            parameters = emptyList(),
        ).method
        itemsReady.insertAt(
            0,
            """
            invoke-static {p0}, $ALBUM_DOWNLOADER->onItemsReady(Landroid/app/Activity;)V
            """,
        )

        // 5. BaseAlbumActivity.z3()V
        //    registers=1, ins=1, outs=1, insns=4.
        //    Called by Joey's existing "Download album" menu item (0x7f0a0279) on a background thread.
        //    Zero free locals, so delegate directly to void helper (which falls back to A3() if disabled/empty).
        val joeyDownloadAll = Fingerprint(
            definingClass = "Lo/o/joey/Activities/BaseAlbumActivity;",
            name = "z3",
            returnType = "V",
            parameters = emptyList(),
        ).method
        joeyDownloadAll.insertAt(
            0,
            """
            invoke-static {p0}, $ALBUM_DOWNLOADER->downloadFromJoeyMenu(Landroid/app/Activity;)V
            return-void
            """,
        )
    }
}
