package app.mightymorphing.patches.joey

import app.mightymorphing.patches.shared.Constants.JOEY
import app.mightymorphing.patches.shared.writeBody
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.resourcePatch
import org.w3c.dom.Element

private const val CLEANUP = "Lapp/mightymorphing/extension/joey/BatteryCleanup;"

private val DISABLED_STARTUP_PROVIDERS = setOf(
    "com.google.android.gms.ads.MobileAdsInitProvider",
    "com.facebook.ads.AudienceNetworkContentProvider",
    "com.applovin.sdk.AppLovinInitProvider",
)

private val DISABLED_STARTUP_SERVICES = setOf(
    "com.applovin.impl.sdk.utils.AppKilledService",
    "com.applovin.impl.adview.activity.FullscreenAdService",
    "com.google.android.datatransport.runtime.backends.TransportBackendDiscovery",
)

/** BootBroadCastReceiver.c() — dispatches a() (Mail) and b() (Track) WorkManager schedulers. */
private object BootScheduleAllFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/NotificationStuff/BootBroadCastReceiver;",
    name = "c",
    returnType = "V",
    parameters = emptyList(),
)

/**
 * Disables remaining zombie Ad SDK and DataTransport manifest components.
 *
 * Intentionally leaves FirebaseInitProvider and ComponentDiscoveryService enabled:
 * - zd.w0 keeps bundled Remote Config defaults via FirebaseRemoteConfig.j() -> FirebaseApp.k()
 *   and has 104+ getter call sites (.i/.l/.m) that would NPE if zd.w0.b stayed null.
 * - 31 non-Firebase methods (including 29 catch blocks) call FirebaseCrashlytics.getInstance()
 *   -> FirebaseApp.k(), which throws IllegalStateException if FirebaseApp is uninitialized.
 * - MyApplication.u()/w() invoke FirebaseApp.p(Context), which uses ComponentDiscoveryService
 *   metadata to register Remote Config and Crashlytics components.
 */
private val batteryStartupManifestPatch = resourcePatch {
    compatibleWith(JOEY)

    execute {
        document("AndroidManifest.xml").use { manifest ->
            val applications = manifest.getElementsByTagName("application")
            if (applications.length == 0) {
                error("application element was not found in AndroidManifest.xml")
            }
            val application = applications.item(0) as Element

            fun disableComponents(tagName: String, targets: Set<String>) {
                val nodes = application.getElementsByTagName(tagName)
                for (i in 0 until nodes.length) {
                    val node = nodes.item(i) as Element
                    if (node.parentNode !== application) continue
                    if (node.getAttribute("android:name") in targets) {
                        node.setAttribute("android:enabled", "false")
                    }
                }
            }

            disableComponents("provider", DISABLED_STARTUP_PROVIDERS)
            disableComponents("service", DISABLED_STARTUP_SERVICES)
        }
    }
}

/** No name, so it is not listed separately in Morphe. Pulled in by Battery efficiency. */
internal val batteryStartupHooksPatch = bytecodePatch {
    compatibleWith(JOEY)
    dependsOn(batteryStartupManifestPatch)
    extendWith("extensions/extension.mpe")

    execute {
        // BootBroadCastReceiver.c() originally has registers=0, ins=0, outs=0, insns=7:
        //   invoke-static {}, BootBroadCastReceiver;->a()V
        //   invoke-static {}, BootBroadCastReceiver;->b()V
        //   return-void
        // Skip WorkManager spin-up on boot and MyApplication.onActivityResumed() when both
        // mail checks and tracked posts are inactive; fail open (true) on reflection error.
        writeBody(
            BootScheduleAllFingerprint.method,
            1,
            """
            invoke-static {}, $CLEANUP->shouldScheduleBootWork()Z
            move-result v0
            if-nez v0, :morphe_boot_proceed
            return-void
            :morphe_boot_proceed
            invoke-static {}, Lo/o/joey/NotificationStuff/BootBroadCastReceiver;->a()V
            invoke-static {}, Lo/o/joey/NotificationStuff/BootBroadCastReceiver;->b()V
            return-void
            """,
        )
    }
}
