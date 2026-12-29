package app.mightymorphing.patches.joey

import app.mightymorphing.patches.shared.Constants.JOEY
import app.mightymorphing.patches.shared.insertAt
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction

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

/** SubInfoGuy.s() — binds Community Info drawer subscriber/online labels. */
private object CommunityInfoStatsFingerprint : Fingerprint(
    definingClass = "Lqd/h;",
    name = "s",
    returnType = "V",
    parameters = emptyList(),
)

/** Subreddit.z() — active_user_count / accounts_active getter (only 3 callers, all null-safe). */
private object SubredditActiveUsersFingerprint : Fingerprint(
    definingClass = "Lnet/dean/jraw/models/Subreddit;",
    name = "z",
    returnType = "Ljava/lang/Integer;",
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

        val infoStats = CommunityInfoStatsFingerprint.method
        infoStats.insertAt(
            infoStats.instructions.lastIndex,
            "invoke-static {p0}, $JOIN_STATS->onCommunityInfoBound(Ljava/lang/Object;)V",
        )

        val activeGetter = SubredditActiveUsersFingerprint.method
        val lastIdx = activeGetter.instructions.lastIndex
        val retReg = (activeGetter.instructions[lastIdx] as OneRegisterInstruction).registerA
        activeGetter.insertAt(
            lastIdx,
            """
            invoke-static {v$retReg}, $JOIN_STATS->nonZeroOrNull(Ljava/lang/Integer;)Ljava/lang/Integer;
            move-result-object v$retReg
            """,
        )
    }
}
