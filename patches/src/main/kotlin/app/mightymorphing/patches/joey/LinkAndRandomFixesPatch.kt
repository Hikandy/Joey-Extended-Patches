package app.mightymorphing.patches.joey

import app.mightymorphing.patches.shared.Constants.JOEY
import app.mightymorphing.patches.shared.indexOfReference
import app.mightymorphing.patches.shared.insertAt
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.patch.bytecodePatch

private const val FIXES = "Lapp/mightymorphing/extension/joey/LinkAndRandomFixes;"

/** HtmlDispaly.k(String, boolean) — parses unescaped HTML into a Jsoup Document (cached per post/comment). */
private object HtmlDisplayParseFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/CustomViews/HtmlDispaly;",
    name = "k",
    returnType = "Lorg/jsoup/nodes/f;",
    parameters = listOf("Ljava/lang/String;", "Z"),
)

/** zd.c.l(subject, text, context) — Joey's ACTION_SEND text/plain share sheet helper. */
private object ShareTextIntentFingerprint : Fingerprint(
    definingClass = "Lzd/c;",
    name = "l",
    returnType = "V",
    parameters = listOf("Ljava/lang/String;", "Ljava/lang/String;", "Landroid/content/Context;"),
)

/** zd.k.a(label, text) — Joey's ClipUtil.newPlainText clipboard helper. */
private object ClipNewPlainTextFingerprint : Fingerprint(
    definingClass = "Lzd/k;",
    name = "a",
    returnType = "Landroid/content/ClipData;",
    parameters = listOf("Ljava/lang/CharSequence;", "Ljava/lang/CharSequence;"),
)

/** cc.b$a.i([Void) — background AsyncTask loader that resolves r/random and r/randnsfw feeds. */
private object SubredditLoaderDoInBgFingerprint : Fingerprint(
    definingClass = "Lcc/b\$a;",
    name = "i",
    returnType = "Ljava/util/ArrayList;",
    parameters = listOf("[Ljava/lang/Void;"),
)

/** No name, so it is not listed separately in Morphe. Pulled in by Media and tweaks & Modern UI. */
internal val linkAndRandomFixesHooksPatch = bytecodePatch {
    compatibleWith(JOEY)
    extendWith("extensions/extension.mpe")

    execute {
        // 1. Escaped URLs & broken Markdown/HTML links — run ONCE right after Lye/i;->a unescapes HTML entities.
        // Registers: v0, v1 free; p0=v2 (String html), p1=v3 (boolean); outs=3; no catches.
        val htmlParse = HtmlDisplayParseFingerprint.method
        val unescapeIdx = htmlParse.indexOfReference("Lye/i;->a(Ljava/lang/String;)Ljava/lang/String;")
        htmlParse.insertAt(
            unescapeIdx + 2,
            """
            invoke-static {p0}, $FIXES->sanitizeHtml(Ljava/lang/String;)Ljava/lang/String;
            move-result-object p0
            """,
        )

        // 2. Sanitize share sheet text — run right after Lff/a;->a decodes HTML entities in text (p1=v3).
        // Registers: v0, v1 live (Intent); p0=v2 (subject), p1=v3 (text), p2=v4 (Context); outs=3; no catches.
        val shareText = ShareTextIntentFingerprint.method
        val decodeTextIdx = shareText.indexOfReference("Lff/a;->a(Ljava/lang/String;)Ljava/lang/String;")
        shareText.insertAt(
            decodeTextIdx + 2,
            """
            invoke-static {p2, p1}, $FIXES->sanitizeShareText(Landroid/content/Context;Ljava/lang/String;)Ljava/lang/String;
            move-result-object p1
            """,
        )

        // 3. Sanitize copied link/text in ClipUtil.newPlainText(label, text).
        // Registers: v0, v1 free; p0=v2 (label), p1=v3 (text); outs=3; no catches.
        ClipNewPlainTextFingerprint.method.insertAt(
            0,
            """
            invoke-static {p1}, $FIXES->sanitizeClipText(Ljava/lang/CharSequence;)Ljava/lang/CharSequence;
            move-result-object p1
            """,
        )

        // 4. Resolve r/random and r/randnsfw from cached 30-min OAuth pools before Joey creates its paginator.
        // Registers: v0..v5 free; p0=v6 (Lcc/b$a;), p1=v7 ([Ljava/lang/Void;); outs=4.
        SubredditLoaderDoInBgFingerprint.method.insertAt(
            0,
            "invoke-static {p0}, $FIXES->resolveRandomIfNeeded(Ljava/lang/Object;)V",
        )
    }
}
