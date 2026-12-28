package app.mightymorphing.patches.joey

import app.mightymorphing.patches.shared.Constants.JOEY
import app.mightymorphing.patches.shared.insertAt
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.bytecodePatch

private const val API_USAGE = "Lapp/mightymorphing/extension/joey/ApiUsage;"
private const val SETTINGS = "Lapp/mightymorphing/extension/joey/MorpheSettings;"

/** Account header row in Joey's left navigation drawer (contains currentusername). */
private object DrawerAccountBindFingerprint : Fingerprint(
    definingClass = "Lva/c;",
    name = "p",
    returnType = "V",
    parameters = listOf(
        "Lq5/c;",
        "Landroidx/recyclerview/widget/RecyclerView\$c0;",
        "I",
        "Ljava/util/List;",
    ),
)

/** No name, so it is not listed separately in Morphe. Pulled in by Media and tweaks & Modern UI. */
internal val apiUsageHooksPatch = bytecodePatch {
    compatibleWith(JOEY)
    dependsOn(problemReportPatch)
    extendWith("extensions/extension.mpe")

    execute {
        // Every reply Joey builds (net.dean.jraw.http.m.<init>): p3 = headers, p4 = status code.
        ResponseBuildFingerprint.method.insertAt(
            1,
            "invoke-static {p4, p3}, $API_USAGE->record(ILjava/lang/Object;)V",
        )

        // Account header row in left drawer (works in both Modern UI and Classic Joey).
        val bind = DrawerAccountBindFingerprint.method
        bind.insertAt(
            bind.instructions.lastIndex,
            "invoke-static {p2}, $API_USAGE->attach(Ljava/lang/Object;)V",
        )

        // Morphe Settings toggle.
        SettingsHookFingerprint.method.insertAt(
            0,
            """
            invoke-static {}, $SETTINGS->enableApiUsage()V
            invoke-static {p0}, $SETTINGS->attach(Landroid/app/Activity;)V
            """,
        )
    }
}
