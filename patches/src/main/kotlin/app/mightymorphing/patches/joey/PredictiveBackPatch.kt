package app.mightymorphing.patches.joey

import app.mightymorphing.patches.shared.Constants.JOEY
import app.mightymorphing.patches.shared.indexOfReference
import app.mightymorphing.patches.shared.insertAt
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.resourcePatch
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
                if (name in TRANSLUCENT_ACTIVITIES && activity.getAttribute("android:theme").isEmpty()) {
                    activity.setAttribute("android:theme", "@style/baseThemeLight.Transparent")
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
            for (index in 0 until nodes.length) {
                val style = nodes.item(index) as Element
                if (style.getAttribute("name") == "baseThemeLight") {
                    baseStyle = style
                    break
                }
            }
            val target = baseStyle ?: error("style/baseThemeLight was not found in res/values/styles.xml")
            var updated = false
            val items = target.getElementsByTagName("item")
            for (index in 0 until items.length) {
                val item = items.item(index) as Element
                if (item.getAttribute("name") == "android:windowIsTranslucent") {
                    item.textContent = "false"
                    updated = true
                }
            }
            if (!updated) {
                val item = styles.createElement("item")
                item.setAttribute("name", "android:windowIsTranslucent")
                item.textContent = "false"
                target.appendChild(item)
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
    }
}
