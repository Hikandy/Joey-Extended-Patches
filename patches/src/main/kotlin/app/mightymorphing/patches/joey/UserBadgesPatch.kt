package app.mightymorphing.patches.joey

import app.mightymorphing.patches.shared.Constants.JOEY
import app.mightymorphing.patches.shared.indexOfReference
import app.mightymorphing.patches.shared.insertAt
import app.mightymorphing.patches.shared.nextReference
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.util.smali.ExternalLabel
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction

private const val USER_BADGES = "Lapp/mightymorphing/extension/joey/UserBadges;"

/** Post author line builder: zd.n.t(Lec/j; PublicContribution) -> SpannableStringBuilder. */
private object PostAuthorSpanFingerprint : Fingerprint(
    definingClass = "Lzd/n;",
    name = "t",
    returnType = "Landroid/text/SpannableStringBuilder;",
    parameters = listOf("Lec/j;", "Lnet/dean/jraw/models/PublicContribution;"),
)

/** Comment author line builder: zd.n.u(Submission, Comment, Lec/j) -> SpannableStringBuilder. */
private object CommentAuthorSpanFingerprint : Fingerprint(
    definingClass = "Lzd/n;",
    name = "u",
    returnType = "Landroid/text/SpannableStringBuilder;",
    parameters = listOf("Lnet/dean/jraw/models/Submission;", "Lnet/dean/jraw/models/Comment;", "Lec/j;"),
)

/** UserProfileActivity.onCreate(Bundle). */
private object UserProfileOnCreateFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/Activities/UserProfileActivity;",
    name = "onCreate",
    returnType = "V",
    parameters = listOf("Landroid/os/Bundle;"),
)

/** UserProfileActivity.onCreateOptionsMenu(Menu)Z. */
private object UserProfileCreateMenuFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/Activities/UserProfileActivity;",
    name = "onCreateOptionsMenu",
    returnType = "Z",
    parameters = listOf("Landroid/view/Menu;"),
)

/** UserProfileActivity.onOptionsItemSelected(MenuItem)Z. */
private object UserProfileOptionsSelectedFingerprint : Fingerprint(
    definingClass = "Lo/o/joey/Activities/UserProfileActivity;",
    name = "onOptionsItemSelected",
    returnType = "Z",
    parameters = listOf("Landroid/view/MenuItem;"),
)

/** Profile loader Account setter: gc.f.a(gc.f, Account). */
private object ProfileAccountSetterFingerprint : Fingerprint(
    definingClass = "Lgc/f;",
    name = "a",
    returnType = "V",
    parameters = listOf("Lgc/f;", "Lnet/dean/jraw/models/Account;"),
)

/** No name, so it is not listed separately in Morphe. Pulled in by Media and tweaks / Modern UI. */
internal val userBadgesHooksPatch = bytecodePatch {
    compatibleWith(JOEY)
    extendWith("extensions/extension.mpe")

    execute {
        // 1. Post author line: insert pill right after the SPAN_EXCLUSIVE_EXCLUSIVE username click span
        //    so v9/z stays strictly on the username and OP/MOD/flair follow after the badge.
        //    zd.n.t has registers=8, ins=2 (v6=Lec/j, v7=PublicContribution), outs=5.
        val postAuthor = PostAuthorSpanFingerprint.method
        val postSetSpanIdx = postAuthor.indexOfReference("Landroid/text/SpannableStringBuilder;->setSpan(")
        val postSetSpan = postAuthor.instructions[postSetSpanIdx] as FiveRegisterInstruction
        val postSbReg = postSetSpan.registerC
        if (postSbReg > 15) throw PatchException("zd.n.t sb register v$postSbReg out of range")
        postAuthor.insertAt(
            postSetSpanIdx + 1,
            "invoke-static {v$postSbReg, p1}, $USER_BADGES->appendForContribution(Landroid/text/SpannableStringBuilder;Ljava/lang/Object;)V",
        )

        // 2. Comment author line: insert pill right after the bold StyleSpan on the username
        //    (both Lv9/z and StyleSpan are SPAN_EXCLUSIVE_EXCLUSIVE so neither stretches onto the pill).
        //    zd.n.u has registers=8, ins=3 (v5=Submission, v6=Comment, v7=Lec/j), outs=5.
        val commentAuthor = CommentAuthorSpanFingerprint.method
        val styleInitIdx = commentAuthor.indexOfReference("Landroid/text/style/StyleSpan;-><init>(")
        val commentSetSpanIdx = commentAuthor.nextReference(styleInitIdx, "Landroid/text/SpannableStringBuilder;->setSpan(")
        val commentSetSpan = commentAuthor.instructions[commentSetSpanIdx] as FiveRegisterInstruction
        val commentSbReg = commentSetSpan.registerC
        if (commentSbReg > 15) throw PatchException("zd.n.u sb register v$commentSbReg out of range")
        commentAuthor.insertAt(
            commentSetSpanIdx + 1,
            "invoke-static {v$commentSbReg}, $USER_BADGES->appendForUsername(Landroid/text/SpannableStringBuilder;)V",
        )

        // 3. UserProfileActivity.onCreate: update profile subtitle & trigger lazy on-demand age cache lookup.
        //    registers=5, ins=2 (v3=p0=this, v4=p1=Bundle), outs=5; v0 is dead before return-void.
        val profileCreate = UserProfileOnCreateFingerprint.method
        profileCreate.insertAt(
            profileCreate.instructions.lastIndex,
            """
            iget-object v0, p0, Lo/o/joey/Activities/UserProfileActivity;->R0:Ljava/lang/String;
            invoke-static {p0, v0}, $USER_BADGES->onProfileOpened(Landroid/app/Activity;Ljava/lang/String;)V
            """,
        )

        // 4. UserProfileActivity.onCreateOptionsMenu: add "Tag user" / "Edit tag (...)" menu item.
        //    registers=4, ins=2 (v2=p0=this, v3=p1=Menu), outs=3; v0 is dead after inflate().
        val profileMenu = UserProfileCreateMenuFingerprint.method
        val inflateIdx = profileMenu.indexOfReference("Landroid/view/MenuInflater;->inflate(")
        profileMenu.insertAt(
            inflateIdx + 1,
            """
            iget-object v0, p0, Lo/o/joey/Activities/UserProfileActivity;->R0:Ljava/lang/String;
            invoke-static {p0, p1, v0}, $USER_BADGES->onCreateProfileMenu(Landroid/app/Activity;Landroid/view/Menu;Ljava/lang/String;)V
            """,
        )

        // 5. UserProfileActivity.onOptionsItemSelected: handle our menu item before Joey's switch.
        //    registers=4, ins=2 (v2=p0=this, v3=p1=MenuItem), outs=2; v0 is overwritten by getItemId().
        val profileSelect = UserProfileOptionsSelectedFingerprint.method
        val origFirst = profileSelect.instructions[0]
        profileSelect.insertAt(
            0,
            """
            invoke-static {p0, p1}, $USER_BADGES->onProfileMenuSelected(Landroid/app/Activity;Landroid/view/MenuItem;)Z
            move-result v0
            if-eqz v0, :ub_not_tag
            const/4 v0, 0x1
            return v0
            """,
            ExternalLabel("ub_not_tag", origFirst),
        )

        // 6. gc.f.a(gc.f, Account): capture JRAW's already-loaded Account.created_utc (0 extra HTTP calls!).
        //    registers=2, ins=2 (p0=v0=gc.f, p1=v1=Account).
        val accountSetter = ProfileAccountSetterFingerprint.method
        accountSetter.insertAt(
            accountSetter.instructions.lastIndex,
            "invoke-static {p0, p1}, $USER_BADGES->recordProfileAccount(Ljava/lang/Object;Ljava/lang/Object;)V",
        )

        // 7. Ln9/b;.L(Submission, CommentNode[]): battery-efficient batched OAuth lookup
        //    pre-filtered by monotonic >60d t2_ base36 cutoff. Non-blocking (dispatches to NET).
        //    registers=4, ins=2 (p0=Submission, p1=CommentNode[]), outs=2.
        val commentsLoaded = Fingerprint(
            definingClass = "Ln9/b;",
            name = "L",
            returnType = "V",
            parameters = listOf("Lnet/dean/jraw/models/Submission;", "[Lnet/dean/jraw/models/CommentNode;"),
        ).method
        commentsLoaded.insertAt(
            0,
            "invoke-static {p0, p1}, $USER_BADGES->onCommentsLoaded(Ljava/lang/Object;[Ljava/lang/Object;)V",
        )

        // 8. Ln9/k$e0;.b(Void): track comment author TextView (Ln9/h;.f) right after setText so
        //    inline 👶 updates live once a batched lookup finishes (or immediately on cache race).
        //    registers=10, ins=2, outs=7.
        val commentBindDone = Fingerprint(
            definingClass = "Ln9/k\$e0;",
            name = "b",
            returnType = "V",
            parameters = listOf("Ljava/lang/Void;"),
        ).method
        val authorTvFieldIdx = commentBindDone.indexOfReference("Ln9/h;->f:Landroid/widget/TextView;")
        val authorSetTextIdx = commentBindDone.nextReference(
            authorTvFieldIdx,
            "Landroid/widget/TextView;->setText(Ljava/lang/CharSequence;)V",
        )
        val authorSetTextInsn = commentBindDone.instructions[authorSetTextIdx] as FiveRegisterInstruction
        val authorTvReg = authorSetTextInsn.registerC
        if (authorTvReg > 15) throw PatchException("Ln9/k\$e0;.b author TextView register v$authorTvReg out of range")
        commentBindDone.insertAt(
            authorSetTextIdx + 1,
            "invoke-static {v$authorTvReg}, $USER_BADGES->trackCommentAuthorView(Landroid/widget/TextView;)V",
        )
    }
}
