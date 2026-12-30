package app.mightymorphing.patches.joey

import app.mightymorphing.patches.shared.Constants.JOEY
import app.mightymorphing.patches.shared.indexOfReference
import app.mightymorphing.patches.shared.indexOfString
import app.mightymorphing.patches.shared.insertAt
import app.mightymorphing.patches.shared.nextReference
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction

private const val ANON = "Lapp/mightymorphing/extension/joey/AnonymousUsername;"

/**
 * Display-only username masking hooks across Joey's UI surfaces.
 * NEVER hooks e9.c.o() directly so auth tokens, OAuth calls, SharedPreferences keys,
 * subscriptions, and author comparisons continue to use the real username.
 *
 * No name, so it is not listed separately in Morphe. Pulled in by Media and tweaks & Modern UI.
 */
internal val anonymousUsernameHooksPatch = bytecodePatch {
    compatibleWith(JOEY)
    dependsOn(userBadgesHooksPatch)
    extendWith("extensions/extension.mpe")

    execute {
        // 1. Drawer account header (currentusername): va.c.B(va.c$d)
        val drawerHeader = Fingerprint(
            definingClass = "Lva/c;",
            name = "B",
            returnType = "V",
            parameters = listOf("Lva/c\$d;"),
        ).method
        val drawerSetTextIdx = drawerHeader.indexOfReference(
            "Landroid/widget/TextView;->setText(Ljava/lang/CharSequence;)V",
        )
        val drawerSetText = drawerHeader.instructions[drawerSetTextIdx] as FiveRegisterInstruction
        val drawerTvReg = drawerSetText.registerC
        val drawerStrReg = drawerSetText.registerD
        if (drawerTvReg > 15 || drawerStrReg > 15) {
            throw PatchException("va.c.B registers v$drawerTvReg/v$drawerStrReg out of range")
        }
        drawerHeader.insertAt(
            drawerSetTextIdx,
            """
            invoke-static {v$drawerTvReg, v$drawerStrReg}, $ANON->maskDrawerUsername(Landroid/widget/TextView;Ljava/lang/String;)Ljava/lang/String;
            move-result-object v$drawerStrReg
            """,
        )

        // 2. Drawer expandable account switcher rows: va.b.x(...)
        val accountRow = Fingerprint(
            definingClass = "Lva/b;",
            name = "x",
            returnType = "V",
            parameters = listOf("Lq5/c;", "Lva/b\$e;", "I", "Ljava/util/List;"),
        ).method
        val accountSetTextIdx = accountRow.indexOfReference(
            "Landroid/widget/TextView;->setText(Ljava/lang/CharSequence;)V",
        )
        val accountStrReg = (accountRow.instructions[accountSetTextIdx] as FiveRegisterInstruction).registerD
        if (accountStrReg > 15) throw PatchException("va.b.x str register v$accountStrReg out of range")
        accountRow.insertAt(
            accountSetTextIdx,
            """
            invoke-static {v$accountStrReg}, $ANON->maskOwnUsername(Ljava/lang/String;)Ljava/lang/String;
            move-result-object v$accountStrReg
            """,
        )

        // 3. Post author line: zd.n.t(...) -> run unconditionally right AFTER click span & UserBadges
        //    so early branch jumps to return-object never skip masking.
        val postAuthor = Fingerprint(
            definingClass = "Lzd/n;",
            name = "t",
            returnType = "Landroid/text/SpannableStringBuilder;",
            parameters = listOf("Lec/j;", "Lnet/dean/jraw/models/PublicContribution;"),
        ).method
        val postBadgeIdx = postAuthor.indexOfReference(
            "Lapp/mightymorphing/extension/joey/UserBadges;->appendForContribution(",
        )
        val postSbReg = (postAuthor.instructions[postBadgeIdx] as FiveRegisterInstruction).registerC
        if (postSbReg > 15) throw PatchException("zd.n.t sb register v$postSbReg out of range")
        postAuthor.insertAt(
            postBadgeIdx + 1,
            "invoke-static {v$postSbReg}, $ANON->maskAuthorSpan(Landroid/text/SpannableStringBuilder;)V",
        )

        // 4. Comment author line: zd.n.u(...) -> run unconditionally right AFTER click span & UserBadges
        //    so early branch jumps to return-object never skip masking.
        val commentAuthor = Fingerprint(
            definingClass = "Lzd/n;",
            name = "u",
            returnType = "Landroid/text/SpannableStringBuilder;",
            parameters = listOf("Lnet/dean/jraw/models/Submission;", "Lnet/dean/jraw/models/Comment;", "Lec/j;"),
        ).method
        val commentBadgeIdx = commentAuthor.indexOfReference(
            "Lapp/mightymorphing/extension/joey/UserBadges;->appendForUsername(",
        )
        val commentSbReg = (commentAuthor.instructions[commentBadgeIdx] as FiveRegisterInstruction).registerC
        if (commentSbReg > 15) throw PatchException("zd.n.u sb register v$commentSbReg out of range")
        commentAuthor.insertAt(
            commentBadgeIdx + 1,
            "invoke-static {v$commentSbReg}, $ANON->maskAuthorSpan(Landroid/text/SpannableStringBuilder;)V",
        )

        // 5. Profile comments/overview "u/<author>": zd.n.Y(Contribution)
        //    Hook right after StringBuilder.toString()'s move-result-object (before goto return).
        val uAuthor = Fingerprint(
            definingClass = "Lzd/n;",
            name = "Y",
            returnType = "Ljava/lang/String;",
            parameters = listOf("Lnet/dean/jraw/models/Contribution;"),
        ).method
        val toStringIdx = uAuthor.indexOfReference(
            "Ljava/lang/StringBuilder;->toString()Ljava/lang/String;",
        )
        val uAuthorRetReg = (uAuthor.instructions[toStringIdx + 1] as OneRegisterInstruction).registerA
        if (uAuthorRetReg > 15) throw PatchException("zd.n.Y return register v$uAuthorRetReg out of range")
        uAuthor.insertAt(
            toStringIdx + 2,
            """
            invoke-static {v$uAuthorRetReg}, $ANON->maskOwnUsername(Ljava/lang/String;)Ljava/lang/String;
            move-result-object v$uAuthorRetReg
            """,
        )

        // 6. Selftext post author pill: ka.h.h0(View)
        val selfTextPill = Fingerprint(
            definingClass = "Lka/h;",
            name = "h0",
            returnType = "V",
            parameters = listOf("Landroid/view/View;"),
        ).method
        val pillSetTextIdx = selfTextPill.indexOfReference(
            "Landroid/widget/TextView;->setText(Ljava/lang/CharSequence;)V",
        )
        val pillStrReg = (selfTextPill.instructions[pillSetTextIdx] as FiveRegisterInstruction).registerD
        if (pillStrReg > 15) throw PatchException("ka.h.h0 str register v$pillStrReg out of range")
        selfTextPill.insertAt(
            pillSetTextIdx,
            """
            invoke-static {v$pillStrReg}, $ANON->maskOwnUsername(Ljava/lang/String;)Ljava/lang/String;
            move-result-object v$pillStrReg
            """,
        )

        // 7. Post overflow menu row label: jc.i.Y(ViewGroup, boolean, int, String)
        val menuRow = Fingerprint(
            definingClass = "Ljc/i;",
            name = "Y",
            returnType = "Landroid/view/View;",
            parameters = listOf("Landroid/view/ViewGroup;", "Z", "I", "Ljava/lang/String;"),
        ).method
        menuRow.insertAt(
            0,
            """
            invoke-static {p3}, $ANON->maskOwnUsername(Ljava/lang/String;)Ljava/lang/String;
            move-result-object p3
            """,
        )

        // 8. Profile toolbar title: UserProfileActivity.onCreate(Bundle)
        val profileCreate = Fingerprint(
            definingClass = "Lo/o/joey/Activities/UserProfileActivity;",
            name = "onCreate",
            returnType = "V",
            parameters = listOf("Landroid/os/Bundle;"),
        ).method
        val toolbarTitleIdx = profileCreate.indexOfReference(
            "Lo/o/joey/Activities/BaseActivity;->L2(Ljava/lang/String;IZZ)V",
        )
        val toolbarTitleReg = (profileCreate.instructions[toolbarTitleIdx] as FiveRegisterInstruction).registerD
        if (toolbarTitleReg > 15) {
            throw PatchException("UserProfileActivity.onCreate title register v$toolbarTitleReg out of range")
        }
        profileCreate.insertAt(
            toolbarTitleIdx,
            """
            invoke-static {v$toolbarTitleReg}, $ANON->maskOwnUsername(Ljava/lang/String;)Ljava/lang/String;
            move-result-object v$toolbarTitleReg
            """,
        )

        // 9. Profile About/Overview header card (username + display title): gc.a.b()
        //    Insert at idx2 FIRST, then idx1 so earlier insertion does not shift idx2.
        val profileCard = Fingerprint(
            definingClass = "Lgc/a;",
            name = "b",
            returnType = "V",
            parameters = emptyList(),
        ).method
        val cardIdx1 = profileCard.indexOfReference(
            "Landroid/widget/TextView;->setText(Ljava/lang/CharSequence;)V",
        )
        val cardIdx2 = profileCard.nextReference(
            cardIdx1 + 1,
            "Landroid/widget/TextView;->setText(Ljava/lang/CharSequence;)V",
        )
        for (idx in listOf(cardIdx2, cardIdx1)) {
            val reg = (profileCard.instructions[idx] as FiveRegisterInstruction).registerD
            if (reg > 15) throw PatchException("gc.a.b str register v$reg out of range")
            profileCard.insertAt(
                idx,
                """
                invoke-static {v$reg}, $ANON->maskOwnUsername(Ljava/lang/String;)Ljava/lang/String;
                move-result-object v$reg
                """,
            )
        }

        // 10. Inbox / Messages header (from:/to:): bb.a.k()
        //     First append after "from: " writes the label (v2); the second append writes the username (v1).
        val inboxRow = Fingerprint(
            definingClass = "Lbb/a;",
            name = "k",
            returnType = "V",
            parameters = emptyList(),
        ).method
        val fromIdx = inboxRow.indexOfString("from: ")
        val labelAppendIdx = inboxRow.nextReference(
            fromIdx,
            "Landroid/text/SpannableStringBuilder;->append(Ljava/lang/CharSequence;)",
        )
        val appendIdx = inboxRow.nextReference(
            labelAppendIdx + 1,
            "Landroid/text/SpannableStringBuilder;->append(Ljava/lang/CharSequence;)",
        )
        val inboxStrReg = (inboxRow.instructions[appendIdx] as FiveRegisterInstruction).registerD
        if (inboxStrReg > 15) throw PatchException("bb.a.k str register v$inboxStrReg out of range")
        inboxRow.insertAt(
            appendIdx,
            """
            invoke-static {v$inboxStrReg}, $ANON->maskOwnUsername(Ljava/lang/String;)Ljava/lang/String;
            move-result-object v$inboxStrReg
            """,
        )

        // 11. Android mail notification summary text: MailService.doWork()
        //     Uses invoke-static/range for high registers (22-register method); insert descending.
        val mailWork = Fingerprint(
            definingClass = "Lo/o/joey/NotificationStuff/MailService;",
            name = "doWork",
            returnType = "Landroidx/work/c\$a;",
            parameters = emptyList(),
        ).method
        val bigTextIdx = mailWork.indexOfReference(
            "Landroidx/core/app/n\$b;->j(Ljava/lang/CharSequence;)Landroidx/core/app/n\$b;",
        )
        val inboxStyleIdx = mailWork.indexOfReference(
            "Landroidx/core/app/n\$e;->j(Ljava/lang/CharSequence;)Landroidx/core/app/n\$e;",
        )
        for (idx in listOf(bigTextIdx, inboxStyleIdx).sortedDescending()) {
            val reg = (mailWork.instructions[idx] as FiveRegisterInstruction).registerD
            mailWork.insertAt(
                idx,
                """
                invoke-static/range {v$reg .. v$reg}, $ANON->maskOwnUsername(Ljava/lang/String;)Ljava/lang/String;
                move-result-object v$reg
                """,
            )
        }
    }
}
