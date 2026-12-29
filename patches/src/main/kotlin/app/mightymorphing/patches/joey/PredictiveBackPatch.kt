package app.mightymorphing.patches.joey

import app.mightymorphing.patches.shared.Constants.JOEY
import app.mightymorphing.patches.shared.indexOfReference
import app.mightymorphing.patches.shared.insertAt
import app.mightymorphing.patches.shared.writeBody
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.resourcePatch
import app.morphe.patcher.util.smali.ExternalLabel
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import org.w3c.dom.Element

private const val PREDICTIVE_BACK = "Lapp/mightymorphing/extension/joey/PredictiveBack;"

private object MyApplicationCreateFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/MyApplication;",
    name = "onCreate",
    returnType = "V",
    parameters = emptyList(),
)

private object PredictiveDrawerSlideFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/CustomViews/MyDrawerLayout;",
    name = "l",
    returnType = "V",
    parameters = listOf("Landroid/view/View;", "F"),
)

private object PredictiveDrawerOpenedFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/CustomViews/MyDrawerLayout;",
    name = "k",
    returnType = "V",
    parameters = listOf("Landroid/view/View;"),
)

private object PredictiveDrawerClosedFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/CustomViews/MyDrawerLayout;",
    name = "j",
    returnType = "V",
    parameters = listOf("Landroid/view/View;"),
)

private object MaterialSearchOpenFingerprint : Fingerprint(
    definingClass = "Lcom/miguelcatalan/materialsearchview/MaterialSearchView;",
    name = "A",
    returnType = "V",
    parameters = listOf("Z"),
)

private object MaterialSearchCloseFingerprint : Fingerprint(
    definingClass = "Lcom/miguelcatalan/materialsearchview/MaterialSearchView;",
    name = "m",
    returnType = "V",
    parameters = emptyList(),
)

private object PrefsChangedFingerprint : Fingerprint(
    definingClass = "Lza/a\$a;",
    name = "onSharedPreferenceChanged",
    returnType = "V",
    parameters = listOf("Landroid/content/SharedPreferences;", "Ljava/lang/String;"),
)

private val TRANSLUCENT_ACTIVITIES = setOf(
    "o.o.joey.Activities.OpenInApp",
    "o.o.joey.Activities.SentinalActivity",
    "o.o.joey.Activities.ExitActivity",
    "o.o.joey.Activities.AlbumLoadingActivity",
)

private val MEDIA_ACTIVITIES = setOf(
    "o.o.joey.Activities.PhotoViewer",
    "o.o.joey.Activities.VActivity",
    "o.o.joey.Activities.IAActivity",
    "o.o.joey.Activities.VgyAlbumActivity",
    "o.o.joey.Activities.RedditGalleryActivity",
    "o.o.joey.Activities.SubGallaryActivity",
    "o.o.joey.Activities.SearchGallaryActivity",
    "o.o.joey.Activities.MultiGallaryActivity",
    "o.o.joey.Activities.YtActivity",
)

private val NATIVE_TRANSITION_METHODS = listOf(
    "Lo/o/joey/Activities/SlidingBaseActivity;" to "onCreate",
    "Lo/o/joey/Activities/SlidingBaseActivity;" to "finish",
    "Lo/o/joey/Activities/PhotoViewer;" to "onCreate",
    "Lo/o/joey/Activities/PhotoViewer;" to "finish",
    "Lo/o/joey/Activities/BaseAlbumActivity;" to "onCreate",
    "Lo/o/joey/Activities/BaseAlbumActivity;" to "finish",
    "Lo/o/joey/Activities/GallaryActivity;" to "onCreate",
    "Lo/o/joey/Activities/GallaryActivity;" to "finish",
    "Lo/o/joey/Activities/QAActivity;" to "onCreate",
    "Lo/o/joey/Activities/QAActivity;" to "finish",
)

private object SwipeTransformerInitFingerprint : Fingerprint(
    definingClass = "Lv9/l;",
    name = "a",
    returnType = "V",
    parameters = listOf(
        "Lcom/hannesdorfmann/swipeback/SwipeBack;",
        "Landroid/app/Activity;",
        "Landroid/view/View;",
    ),
)

private object SwipeTransformerDragFingerprint : Fingerprint(
    definingClass = "Lv9/l;",
    name = "b",
    returnType = "V",
    parameters = listOf("Lcom/hannesdorfmann/swipeback/SwipeBack;", "F", "I"),
)

private object SwipeTransformerCancelFingerprint : Fingerprint(
    definingClass = "Lv9/l;",
    name = "c",
    returnType = "V",
    parameters = listOf("Lcom/hannesdorfmann/swipeback/SwipeBack;", "Landroid/app/Activity;"),
)

private object PhotoViewerPostCreateFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/Activities/PhotoViewer;",
    name = "onPostCreate",
    returnType = "V",
    parameters = listOf("Landroid/os/Bundle;"),
)

private object PhotoViewerDragStartFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/Activities/PhotoViewer;",
    name = "m",
    returnType = "V",
    parameters = emptyList(),
)

private object PhotoViewerDragCancelFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/Activities/PhotoViewer;",
    name = "D",
    returnType = "V",
    parameters = emptyList(),
)

private val predictiveBackManifestPatch = resourcePatch {
    compatibleWith(JOEY)

    execute {
        document("AndroidManifest.xml").use { manifest ->
            val apps = manifest.getElementsByTagName("application")
            if (apps.length == 0) error("<application> element not found in AndroidManifest.xml")
            val app = apps.item(0) as Element
            app.setAttribute("android:enableOnBackInvokedCallback", "true")

            val activities = manifest.getElementsByTagName("activity")
            for (index in 0 until activities.length) {
                val activity = activities.item(index) as Element
                val name = activity.getAttribute("android:name")
                if (activity.getAttribute("android:theme").isEmpty()) {
                    when (name) {
                        in TRANSLUCENT_ACTIVITIES ->
                            activity.setAttribute("android:theme", "@style/baseThemeLight.Transparent")
                        in MEDIA_ACTIVITIES ->
                            activity.setAttribute("android:theme", "@style/baseThemeLight.Media")
                    }
                }
            }
        }

        // Day/night window background colors prevent a white starting-window flash in dark mode.
        // Add to existing values/colors.xml and values-night/colors.xml so Morphe's
        // ResourceIdProcessor auto-registers color/morphe_window_bg in public.xml.
        for ((path, hex) in listOf(
            "res/values/colors.xml" to "#FFF5F5F5",
            "res/values-night/colors.xml" to "#FF121417",
        )) {
            document(path).use { colors ->
                val nodes = colors.getElementsByTagName("color")
                var updated = false
                for (index in 0 until nodes.length) {
                    val color = nodes.item(index) as Element
                    if (color.getAttribute("name") == "morphe_window_bg") {
                        color.textContent = hex
                        updated = true
                    }
                }
                if (!updated) {
                    val color = colors.createElement("color")
                    color.setAttribute("name", "morphe_window_bg")
                    color.textContent = hex
                    colors.documentElement.appendChild(color)
                }
            }
        }

        // Joey's baseThemeLight sets android:windowIsTranslucent="true", which makes every child
        // activity non-opaque (occludesParent=false) and suppresses cross-activity predictive back
        // animations. Swipe-to-dismiss viewers and SwipeBack already call setTranslucent(true)
        // dynamically when a drag starts.
        document("res/values/styles.xml").use { styles ->
            val nodes = styles.getElementsByTagName("style")
            var baseStyle: Element? = null
            var hasMediaStyle = false
            for (index in 0 until nodes.length) {
                val style = nodes.item(index) as Element
                when (style.getAttribute("name")) {
                    "baseThemeLight" -> baseStyle = style
                    "baseThemeLight.Media" -> hasMediaStyle = true
                }
            }
            val target = baseStyle ?: error("style/baseThemeLight was not found in res/values/styles.xml")
            var updatedTranslucent = false
            var updatedBackground = false
            val items = target.getElementsByTagName("item")
            for (index in 0 until items.length) {
                val item = items.item(index) as Element
                when (item.getAttribute("name")) {
                    "android:windowIsTranslucent" -> {
                        item.textContent = "false"
                        updatedTranslucent = true
                    }
                    "android:windowBackground" -> {
                        item.textContent = "@color/morphe_window_bg"
                        updatedBackground = true
                    }
                }
            }
            if (!updatedTranslucent) {
                val item = styles.createElement("item")
                item.setAttribute("name", "android:windowIsTranslucent")
                item.textContent = "false"
                target.appendChild(item)
            }
            if (!updatedBackground) {
                val item = styles.createElement("item")
                item.setAttribute("name", "android:windowBackground")
                item.textContent = "@color/morphe_window_bg"
                target.appendChild(item)
            }
            if (!hasMediaStyle) {
                val resources = styles.documentElement
                val mediaStyle = styles.createElement("style")
                mediaStyle.setAttribute("name", "baseThemeLight.Media")
                mediaStyle.setAttribute("parent", "@style/baseThemeLight")
                val bgItem = styles.createElement("item")
                bgItem.setAttribute("name", "android:windowBackground")
                bgItem.textContent = "#FF000000"
                mediaStyle.appendChild(bgItem)
                resources.appendChild(mediaStyle)
            }
        }
    }
}

/** No name, so it is not listed separately in Morphe. Pulled in by Media and tweaks & Modern UI. */
internal val predictiveBackHooksPatch = bytecodePatch {
    compatibleWith(JOEY)
    dependsOn(predictiveBackManifestPatch)
    extendWith("extensions/extension.mpe")

    execute {
        MyApplicationCreateFingerprint.method.insertAt(
            0,
            "invoke-static {p0}, $PREDICTIVE_BACK->install(Landroid/app/Application;)V",
        )

        PredictiveDrawerSlideFingerprint.method.insertAt(
            0,
            "invoke-static {p0, p1, p2}, $PREDICTIVE_BACK->onDrawerSlide(Landroid/view/View;Landroid/view/View;F)V",
        )
        PredictiveDrawerOpenedFingerprint.method.insertAt(
            0,
            "invoke-static {p0, p1}, $PREDICTIVE_BACK->onDrawerOpened(Landroid/view/View;Landroid/view/View;)V",
        )
        PredictiveDrawerClosedFingerprint.method.insertAt(
            0,
            "invoke-static {p0, p1}, $PREDICTIVE_BACK->onDrawerClosed(Landroid/view/View;Landroid/view/View;)V",
        )

        val searchOpen = MaterialSearchOpenFingerprint.method
        searchOpen.insertAt(
            searchOpen.instructions.lastIndex,
            "invoke-static {p0}, $PREDICTIVE_BACK->onSearchOpened(Landroid/view/View;)V",
        )

        val searchClose = MaterialSearchCloseFingerprint.method
        searchClose.insertAt(
            searchClose.instructions.lastIndex,
            "invoke-static {p0}, $PREDICTIVE_BACK->onSearchClosed(Landroid/view/View;)V",
        )

        // Zero-arg call right after sput-boolean Lza/a;.I:Z (registers=25, p0..p2 > v15).
        // Avoids switch-data tail and fires only when PREF_DEFAULT_EXIT_CONFIRMATION changes.
        val prefsChanged = PrefsChangedFingerprint.method
        val exitConfirmWrite = prefsChanged.indexOfReference("Lza/a;->I:Z")
        prefsChanged.insertAt(
            exitConfirmWrite + 1,
            "invoke-static {}, $PREDICTIVE_BACK->onPrefsChanged()V",
        )

        // Replace legacy overridePendingTransition(enter, 0) / (0, exit) on opaque standard screens
        // so Android's native open/close and Predictive Back Shell transitions run smoothly.
        for ((owner, name) in NATIVE_TRANSITION_METHODS) {
            val method = Fingerprint(
                definingClass = owner,
                name = name,
                returnType = "V",
                parameters = if (name == "onCreate") listOf("Landroid/os/Bundle;") else emptyList(),
            ).method
            val at = method.indexOfReference("overridePendingTransition")
            val call = method.instructions[at] as FiveRegisterInstruction
            method.replaceInstruction(
                at,
                "invoke-static {v${call.registerC}, v${call.registerD}, v${call.registerE}}, $PREDICTIVE_BACK->applyActivityTransition(Landroid/app/Activity;II)V",
            )
        }

        // Defer SwipeBack's transparent window wipe until a real drag begins, and restore
        // opacity if the drag is cancelled.
        writeBody(
            SwipeTransformerInitFingerprint.method,
            6,
            """
            iput-object p2, p0, Lv9/l;->a:Landroid/app/Activity;
            const/4 v1, 0x0
            new-instance v0, Lv9/l${'$'}a;
            invoke-direct {v0, p0, v1}, Lv9/l${'$'}a;-><init>(Lv9/l;Lv9/k;)V
            invoke-virtual {p1, v0}, Lcom/hannesdorfmann/swipeback/SwipeBack;->F(Lcom/hannesdorfmann/swipeback/SwipeBack${'$'}e;)Lcom/hannesdorfmann/swipeback/SwipeBack;
            iput-object p3, p0, Lv9/l;->b:Landroid/view/View;
            return-void
            """,
        )

        val swipeDrag = SwipeTransformerDragFingerprint.method
        val swipeP1Idx = swipeDrag.indexOfReference("Lzd/p1;->b(Landroid/app/Activity;)V")
        val swipeActReg = (swipeDrag.instructions[swipeP1Idx] as FiveRegisterInstruction).registerC
        val cPutIdx = swipeDrag.instructions.indexOfFirst { ins ->
            ins.opcode == Opcode.IPUT_BOOLEAN &&
                (ins as? ReferenceInstruction)?.reference?.let { it is FieldReference && it.definingClass == "Lv9/l;" && it.name == "c" } == true
        }
        if (cPutIdx < 0) error("iput-boolean Lv9/l;->c:Z not found in Lv9/l;.b")
        val dReadIdx = swipeDrag.indexOfReference("Lv9/l;->d:I")
        val skipTarget = swipeDrag.instructions[dReadIdx]
        // Insert at higher index first so cPutIdx does not shift.
        swipeDrag.insertAt(
            swipeP1Idx + 1,
            "invoke-static {v$swipeActReg}, $PREDICTIVE_BACK->onSwipeDragStart(Landroid/app/Activity;)V",
        )
        swipeDrag.insertAt(
            cPutIdx,
            """
            const/4 v1, 0x0
            cmpl-float v1, p2, v1
            if-gtz v1, :morphe_swipe_skip_translucent
            """,
            ExternalLabel("morphe_swipe_skip_translucent", skipTarget),
        )

        writeBody(
            SwipeTransformerCancelFingerprint.method,
            4,
            """
            const/4 v0, 0x0
            iput-boolean v0, p0, Lv9/l;->c:Z
            invoke-static {p2}, $PREDICTIVE_BACK->onSwipeDragCancel(Landroid/app/Activity;)V
            return-void
            """,
        )

        // Defer PhotoViewer's transparent window wipe until a drag begins, and restore opacity
        // on cancel so Predictive Back continues to work.
        writeBody(
            PhotoViewerPostCreateFingerprint.method,
            2,
            """
            invoke-super {p0, p1}, Landroidx/appcompat/app/AppCompatActivity;->onPostCreate(Landroid/os/Bundle;)V
            return-void
            """,
        )

        val pvDragStart = PhotoViewerDragStartFingerprint.method
        val pvP1Idx = pvDragStart.indexOfReference("Lzd/p1;->b(Landroid/app/Activity;)V")
        val pvActReg = (pvDragStart.instructions[pvP1Idx] as FiveRegisterInstruction).registerC
        pvDragStart.insertAt(
            pvP1Idx + 1,
            "invoke-static {v$pvActReg}, $PREDICTIVE_BACK->onSwipeDragStart(Landroid/app/Activity;)V",
        )

        PhotoViewerDragCancelFingerprint.method.insertAt(
            0,
            """
            const/4 v0, 0x0
            iput-boolean v0, p0, Lo/o/joey/Activities/PhotoViewer;->X0:Z
            invoke-static {p0}, $PREDICTIVE_BACK->onSwipeDragCancel(Landroid/app/Activity;)V
            """,
        )
    }
}
