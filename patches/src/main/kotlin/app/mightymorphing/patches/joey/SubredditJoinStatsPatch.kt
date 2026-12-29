package app.mightymorphing.patches.joey

import app.mightymorphing.patches.shared.Constants.JOEY
import app.mightymorphing.patches.shared.insertAt
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.bytecodePatch

private const val JOIN_STATS = "Lapp/mightymorphing/extension/joey/SubredditJoinStats;"

/** TopCardViewModel.n(Subreddit, List) — receives full Subreddit metadata for the header. */
private object TopCardBindSubredditFingerprint : Fingerprint(
    definingClass = "Lbc/h;",
    name = "n",
    returnType = "V",
    parameters = listOf("Lnet/dean/jraw/models/Subreddit;", "Ljava/util/List;"),
)

/** TopStatsViewModel.j(Subreddit) — receives full Subreddit metadata for header stats. */
private object TopStatsBindSubredditFingerprint : Fingerprint(
    definingClass = "Lbc/d;",
    name = "j",
    returnType = "V",
    parameters = listOf("Lnet/dean/jraw/models/Subreddit;"),
)

/** HomeActivity$a0$c.run() — populates top_info_chipGroup with Joey's Chip views. */
private object HeaderChipsPopulateFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/Activities/HomeActivity\$a0\$c;",
    name = "run",
    returnType = "V",
    parameters = emptyList(),
)

/** No name, so it is not listed separately in Morphe. Pulled in by Media and tweaks & Modern UI. */
internal val subredditJoinStatsHooksPatch = bytecodePatch {
    compatibleWith(JOEY)
    extendWith("extensions/extension.mpe")

    execute {
        TopCardBindSubredditFingerprint.method.insertAt(
            0,
            "invoke-static {p1}, $JOIN_STATS->record(Ljava/lang/Object;)V",
        )

        TopStatsBindSubredditFingerprint.method.insertAt(
            0,
            "invoke-static {p1}, $JOIN_STATS->record(Ljava/lang/Object;)V",
        )

        val runMethod = HeaderChipsPopulateFingerprint.method
        runMethod.insertAt(
            runMethod.instructions.lastIndex,
            """
            iget-object v0, p0, Lo/o/joey/Activities/HomeActivity${'$'}a0${'$'}c;->b:Lcom/google/android/material/chip/ChipGroup;
            iget-object v1, p0, Lo/o/joey/Activities/HomeActivity${'$'}a0${'$'}c;->c:Lbc/g;
            invoke-static {v0, v1}, $JOIN_STATS->onChipsBound(Ljava/lang/Object;Ljava/lang/Object;)V
            """,
        )
    }
}
