package app.mightymorphing.patches.joey

import app.mightymorphing.patches.shared.Constants.JOEY
import app.mightymorphing.patches.shared.indexOfReference
import app.mightymorphing.patches.shared.insertAt
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.resourcePatch
import app.morphe.patcher.util.smali.ExternalLabel
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import org.w3c.dom.Element

private const val WHATSAPP_STICKERS = "Lapp/mightymorphing/extension/joey/WhatsAppStickers;"
private const val PROVIDER_CLASS = "app.mightymorphing.extension.joey.WhatsAppStickerProvider"

private val WHATSAPP_PACKAGES = listOf(
    "com.whatsapp",
    "com.whatsapp.w4b",
)

private val WHATSAPP_WHITELIST_PROVIDERS = listOf(
    "com.whatsapp.provider.sticker_whitelist_check",
    "com.whatsapp.w4b.provider.sticker_whitelist_check",
)

internal val whatsAppStickerManifestPatch = resourcePatch {
    compatibleWith(JOEY)

    execute {
        document("AndroidManifest.xml").use { manifest ->
            val root = manifest.documentElement
            val pkg = root.getAttribute("package").ifBlank { "o.o.joey" }
            val authority = "$pkg.whatsappstickers"

            // Register WhatsAppStickerProvider under <application> idempotently.
            val apps = root.getElementsByTagName("application")
            if (apps.length > 0) {
                val app = apps.item(0) as Element
                var hasProvider = false
                val providers = app.getElementsByTagName("provider")
                for (i in 0 until providers.length) {
                    val el = providers.item(i) as Element
                    if (el.getAttribute("android:name") == PROVIDER_CLASS) {
                        hasProvider = true
                        break
                    }
                }
                if (!hasProvider) {
                    val provider = manifest.createElement("provider")
                    provider.setAttribute("android:name", PROVIDER_CLASS)
                    provider.setAttribute("android:authorities", authority)
                    provider.setAttribute("android:enabled", "true")
                    provider.setAttribute("android:exported", "true")
                    provider.setAttribute("android:grantUriPermissions", "true")
                    provider.setAttribute("android:readPermission", "com.whatsapp.sticker.READ")
                    app.appendChild(provider)
                }
            }

            // Ensure <queries> declares WhatsApp / WhatsApp Business packages and whitelist providers.
            val existingQueries = root.getElementsByTagName("queries")
            val queries = if (existingQueries.length > 0) {
                existingQueries.item(0) as Element
            } else {
                manifest.createElement("queries").also { root.appendChild(it) }
            }

            val existingPackages = mutableSetOf<String>()
            val pkgNodes = queries.getElementsByTagName("package")
            for (i in 0 until pkgNodes.length) {
                existingPackages.add((pkgNodes.item(i) as Element).getAttribute("android:name"))
            }
            for (waPkg in WHATSAPP_PACKAGES) {
                if (waPkg in existingPackages) continue
                val el = manifest.createElement("package")
                el.setAttribute("android:name", waPkg)
                queries.appendChild(el)
            }

            val existingProviders = mutableSetOf<String>()
            val queryProviderNodes = queries.getElementsByTagName("provider")
            for (i in 0 until queryProviderNodes.length) {
                existingProviders.add((queryProviderNodes.item(i) as Element).getAttribute("android:authorities"))
            }
            for (whitelistAuth in WHATSAPP_WHITELIST_PROVIDERS) {
                if (whitelistAuth in existingProviders) continue
                val el = manifest.createElement("provider")
                el.setAttribute("android:authorities", whitelistAuth)
                queries.appendChild(el)
            }
        }
    }
}

/** No name, so it is not listed separately in Morphe. Pulled in by Inline comment media and Media and tweaks. */
internal val whatsAppStickerHooksPatch = bytecodePatch {
    compatibleWith(JOEY)
    dependsOn(whatsAppStickerManifestPatch)
    extendWith("extensions/extension.mpe")

    execute {
        // 1. PhotoViewer.onCreateOptionsMenu(Menu)Z
        //    registers=4, ins=2 (v2=this, v3=Menu). Insert right after MenuInflater.inflate(),
        //    before const/4 v3, 0x1 overwrites Menu register.
        val createMenu = Fingerprint(
            definingClass = "Lo/o/joey/Activities/PhotoViewer;",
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
            invoke-static {p0, $menuReg}, $WHATSAPP_STICKERS->onCreateViewerMenu(Landroid/app/Activity;Landroid/view/Menu;)V
            """,
        )

        // 2. PhotoViewer.onOptionsItemSelected(MenuItem)Z
        //    registers=5, ins=2. v0 is free at index 0.
        val selectMenu = Fingerprint(
            definingClass = "Lo/o/joey/Activities/PhotoViewer;",
            name = "onOptionsItemSelected",
            returnType = "Z",
            parameters = listOf("Landroid/view/MenuItem;"),
        ).method
        selectMenu.insertAt(
            0,
            """
            invoke-static {p0, p1}, $WHATSAPP_STICKERS->onViewerMenuSelected(Landroid/app/Activity;Landroid/view/MenuItem;)Z
            move-result v0
            if-eqz v0, :joey_pv_options_item
            const/4 v0, 0x1
            return v0
            """,
            ExternalLabel("joey_pv_options_item", selectMenu.instructions[0]),
        )

        // 3. Lja/v;.onCreateView(...) — inject 1-tap WhatsApp sticker icon into
        //    media_viewer_controls_container (works in PhotoViewer and BaseAlbumActivity).
        val viewerCreateView = Fingerprint(
            definingClass = "Lja/v;",
            name = "onCreateView",
            returnType = "Landroid/view/View;",
            parameters = listOf(
                "Landroid/view/LayoutInflater;",
                "Landroid/view/ViewGroup;",
                "Landroid/os/Bundle;",
            ),
        ).method
        viewerCreateView.insertAt(
            viewerCreateView.instructions.lastIndex,
            """
            invoke-static {p0}, $WHATSAPP_STICKERS->onViewerFragmentViewCreated(Ljava/lang/Object;)V
            """,
        )

        // 4. Lab/c;.h0(ZI)V — show/hide bottom-bar sticker button once ExoPlayer resolves audio tracks
        //    (independent of the Media info badge toggle).
        val exoState = Fingerprint(
            definingClass = "Lab/c;",
            name = "h0",
            returnType = "V",
            parameters = listOf("Z", "I"),
        ).method
        exoState.insertAt(
            0,
            """
            invoke-static {p0, p2}, $WHATSAPP_STICKERS->onViewerExoStateChanged(Ljava/lang/Object;I)V
            """,
        )
    }
}
