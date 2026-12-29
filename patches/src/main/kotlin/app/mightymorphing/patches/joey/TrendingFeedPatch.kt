package app.mightymorphing.patches.joey

import app.mightymorphing.patches.shared.Constants.JOEY
import app.mightymorphing.patches.shared.insertAt
import app.mightymorphing.patches.shared.writeBody
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import app.morphe.patcher.util.smali.ExternalLabel

private const val TRENDING = "Lapp/mightymorphing/extension/joey/TrendingFeed;"

/** Dead `/api/trending_searches_v1` endpoint in RedditClient. */
private object TrendingSearchesEndpointFingerprint : Fingerprint(
    definingClass = "Lr7/e;",
    name = "v",
    returnType = "Lnet/dean/jraw/models/TrendingSearch/TrendingList;",
    parameters = emptyList(),
)

/** Retired `r/trendingsubreddits` endpoint in RedditClient. */
private object TrendingSubredditsEndpointFingerprint : Fingerprint(
    definingClass = "Lr7/e;",
    name = "w",
    returnType = "Ljava/util/List;",
    parameters = emptyList(),
)

/** Pull-to-refresh listener on TrendingFragment. */
private object TrendingRefreshFingerprint : Fingerprint(
    definingClass = "Lja/i0\$a;",
    name = "a",
    returnType = "V",
    parameters = emptyList(),
)

/** Click listener on TrendAdapter cards. */
private object TrendingItemClickFingerprint : Fingerprint(
    definingClass = "Lqd/p\$a;",
    name = "a",
    returnType = "V",
    parameters = listOf("Landroid/view/View;"),
)

/** No name, so it is not listed separately in Morphe. Pulled in by Media and tweaks & Modern UI. */
internal val trendingFeedHooksPatch = bytecodePatch {
    compatibleWith(JOEY)
    extendWith("extensions/extension.mpe")

    execute {
        writeBody(
            TrendingSearchesEndpointFingerprint.method,
            2,
            """
            invoke-static {p0}, $TRENDING->fetchTrendingList(Ljava/lang/Object;)Ljava/lang/Object;
            move-result-object v0
            check-cast v0, Lnet/dean/jraw/models/TrendingSearch/TrendingList;
            return-object v0
            """,
        )

        writeBody(
            TrendingSubredditsEndpointFingerprint.method,
            2,
            """
            invoke-static {p0}, $TRENDING->fetchTrendingSubreddits(Ljava/lang/Object;)Ljava/util/List;
            move-result-object v0
            return-object v0
            """,
        )

        TrendingRefreshFingerprint.method.insertAt(
            0,
            "invoke-static {}, $TRENDING->requestRefresh()V",
        )

        val onClick = TrendingItemClickFingerprint.method
        onClick.insertAt(
            0,
            """
            invoke-static {p0, p1}, $TRENDING->onTrendingClick(Ljava/lang/Object;Landroid/view/View;)Z
            move-result v0
            if-eqz v0, :trending_click_orig
            return-void
            """,
            ExternalLabel("trending_click_orig", onClick.instructions[0]),
        )
    }
}
