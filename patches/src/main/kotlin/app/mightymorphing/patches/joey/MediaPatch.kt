package app.mightymorphing.patches.joey

import app.mightymorphing.patches.shared.Constants.JOEY
import app.mightymorphing.patches.shared.indexOfReference
import app.mightymorphing.patches.shared.insertAt
import app.mightymorphing.patches.shared.nextReference
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.resourcePatch
import app.morphe.patcher.util.smali.ExternalLabel
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction

/*
 * Media features shared by Modern UI and Media and tweaks: downloads, full screen media,
 * hide controls on open, the album viewer and swipe albums closed. Both depend on
 * mediaHooksPatch, so the hooks below are added once whichever is picked. The features run in
 * Modern and in Classic; each has its own switch in Morphe Settings (Media).
 */

private const val SETTINGS = "Lapp/mightymorphing/extension/joey/MorpheSettings;"
private const val MODERN_UI = "Lapp/mightymorphing/extension/joey/ModernUi;"
private const val POSTS = "Lapp/mightymorphing/extension/joey/PostLayout;"
private const val DOWNLOADS = "Lapp/mightymorphing/extension/joey/MediaDownload;"
private const val ALBUM = "Lapp/mightymorphing/extension/joey/AlbumChrome;"
private const val SUPER_ZOOM = "Lapp/mightymorphing/extension/joey/SuperZoom;"
private const val IMGUR = "Lapp/mightymorphing/extension/joey/ImgurViewer;"
private const val IMAGE_LOADER = "Lapp/mightymorphing/extension/joey/FastImageLoader;"
private const val IMAGE_METADATA = "Lapp/mightymorphing/extension/joey/ImageMetadata;"
private const val SUBREDDIT_SEARCH = "Lapp/mightymorphing/extension/joey/SubredditSearch;"

private val mediaResources = resourcePatch {
    compatibleWith(JOEY)

    execute {
        val drawable = get("res").resolve("drawable")
        drawable.mkdirs()
        drawable.resolve("morphe_download.xml").writeText(
            """
            <?xml version="1.0" encoding="utf-8"?>
            <vector xmlns:android="http://schemas.android.com/apk/res/android"
                android:width="24dp"
                android:height="24dp"
                android:viewportWidth="24"
                android:viewportHeight="24">
                <path
                    android:fillColor="#FFFFFFFF"
                    android:fillType="evenOdd"
                    android:pathData="M17,3H5C3.89,3 3,3.9 3,5V19C3,20.1 3.89,21 5,21H19C20.1,21 21,20.1 21,19V7L17,3M19,19H5V5H16.17L19,7.83V19M12,12C10.34,12 9,13.34 9,15S10.34,18 12,18 15,16.66 15,15 13.66,12 12,12M6,6H15V10H6V6Z" />
            </vector>
            """.trimIndent(),
        )
    }
}

/** No name, so it is not listed in Morphe. Pulled in by Modern UI and Media and tweaks. */
internal val mediaHooksPatch = bytecodePatch {
    compatibleWith(JOEY)

    dependsOn(mediaResources, dismissWithoutTearingPatch, hideReadLoadMoreHooksPatch, whatsAppStickerHooksPatch, videoHoldSpeedHooksPatch)
    extendWith("extensions/extension.mpe")

    execute {
        SettingsHookFingerprint.method.insertAt(
            0,
            """
            invoke-static {}, $SETTINGS->enableMediaEnhancements()V
            """,
        )

        // Classic: the download button on Joey's own post bar, after each bind (u(Z), the
        // bind for feed, comment screen, profile and search). Modern places it through PostLayout.
        val bind = Fingerprint(
            definingClass = "Ljc/d;",
            name = "u",
            returnType = "V",
            parameters = listOf("Z"),
        ).method
        bind.insertAt(
            bind.instructions.lastIndex,
            """
            invoke-static {p0}, $POSTS->classicPost(Ljava/lang/Object;)V
            """,
        )

        val open = Fingerprint(
            definingClass = "Loa/f;",
            name = "e",
            returnType = "V",
            parameters = listOf(
                "Lnet/dean/jraw/models/Submission;",
                "Landroid/app/Activity;",
                "Z",
            ),
        ).method
        open.insertAt(
            0,
            """
            invoke-static {p0}, $DOWNLOADS->note(Ljava/lang/Object;)V
            """,
        )

        val save = DownloadMediaFingerprint.method
        save.insertAt(
            0,
            """
            invoke-static {p0, p1}, $DOWNLOADS->prepare(Landroid/app/Activity;Ljava/lang/String;)V
            """,
        )

        PhotoViewerFingerprint.method.insertAt(
            0,
            """
            invoke-static {p0}, $MODERN_UI->setupPhotoViewer(Landroid/app/Activity;)V
            """,
        )

        val album = Fingerprint(
            definingClass = "Lo/o/joey/Activities/BaseAlbumActivity;",
            name = "onCreate",
            returnType = "V",
            parameters = listOf("Landroid/os/Bundle;"),
        ).method
        album.insertAt(
            album.instructions.lastIndex,
            """
            invoke-static {p0}, $MODERN_UI->setupAlbumViewer(Landroid/app/Activity;)V
            """,
        )

        // Horizontal album viewer hooks on VerticalViewPager (scoped per-instance via HORIZONTAL_TAG
        // so GallaryActivity and QAActivity remain vertical).
        val vpSwap = Fingerprint(
            definingClass = "Landroidx/viewpager/widget/VerticalViewPager;",
            name = "c0",
            returnType = "Landroid/view/MotionEvent;",
            parameters = listOf("Landroid/view/MotionEvent;"),
        ).method
        vpSwap.insertAt(
            0,
            """
            invoke-static {p0}, $ALBUM->isHorizontal(Landroid/view/View;)Z
            move-result v0
            if-eqz v0, :vertical_c0
            return-object p1
            """,
            ExternalLabel("vertical_c0", vpSwap.instructions[0]),
        )

        val vpCanScroll = Fingerprint(
            definingClass = "Landroidx/viewpager/widget/VerticalViewPager;",
            name = "g",
            returnType = "Z",
            parameters = listOf("Landroid/view/View;", "Z", "I", "I", "I"),
        ).method
        vpCanScroll.insertAt(
            0,
            """
            invoke-static/range {p0 .. p0}, $ALBUM->isHorizontal(Landroid/view/View;)Z
            move-result v0
            if-eqz v0, :vertical_g
            invoke-static/range {p0 .. p5}, $ALBUM->canScrollHorizontal(Landroid/view/View;Landroid/view/View;ZIII)Z
            move-result v0
            return v0
            """,
            ExternalLabel("vertical_g", vpCanScroll.instructions[0]),
        )

        // Telephoto/Sync-style Super Zoom hooks on SubsamplingScaleImageView (albums & single photos).
        val ssivTileDpi = Fingerprint(
            definingClass = "Lcom/davemorrissey/labs/subscaleview/SubsamplingScaleImageView;",
            name = "setMinimumTileDpi",
            returnType = "V",
            parameters = listOf("I"),
        ).method
        ssivTileDpi.insertAt(
            0,
            """
            invoke-static {p0, p1}, $SUPER_ZOOM->tileDpi(Landroid/view/View;I)I
            move-result p1
            """,
        )

        val ssivReady = Fingerprint(
            definingClass = "Lcom/davemorrissey/labs/subscaleview/SubsamplingScaleImageView;",
            name = "onReady",
            returnType = "V",
            parameters = emptyList(),
        ).method
        ssivReady.insertAt(
            0,
            """
            invoke-static {p0}, $SUPER_ZOOM->onReady(Landroid/view/View;)V
            invoke-static {p0}, $IMAGE_METADATA->onImageReady(Landroid/view/View;)V
            """,
        )

        val photoReady = Fingerprint(
            definingClass = "Lja/v\$a;",
            name = "run",
            returnType = "V",
            parameters = emptyList(),
        ).method
        // Insert right after Lzd/w;.m(File) check (before tiling branch at Lzd/c0;.a) so BOTH
        // tiled (> 2048px) and non-tiled (<= 2048px) images get the metadata badge.
        val boundsIndex = photoReady.indexOfReference("Lzd/c0;->a(Ljava/io/File;)[I")
        photoReady.insertAt(
            boundsIndex,
            """
            iget-object v4, p0, Lja/v${'$'}a;->d:Lja/v;
            invoke-static {v4}, Lja/v;->k0(Lja/v;)Lcom/davemorrissey/labs/subscaleview/SubsamplingScaleImageView;
            move-result-object v4
            iget-object v6, p0, Lja/v${'$'}a;->c:Ljava/lang/String;
            invoke-static {v4, v6, v1}, $IMAGE_METADATA->attach(Landroid/view/View;Ljava/lang/String;Ljava/io/File;)V
            """,
        )

        // Video metadata badge hooks on Joey's ExoPlayer controller (ab.c) — scoped to viewers.
        ExoPrepareMediaFingerprint.method.insertAt(
            0,
            """
            invoke-static {p0, p2}, $IMAGE_METADATA->onExoPrepare(Ljava/lang/Object;Landroid/net/Uri;)V
            """,
        )

        val exoState = Fingerprint(
            definingClass = "Lab/c;",
            name = "h0",
            returnType = "V",
            parameters = listOf("Z", "I"),
        ).method
        exoState.insertAt(
            0,
            """
            invoke-static {p0, p2}, $IMAGE_METADATA->onExoStateChanged(Ljava/lang/Object;I)V
            """,
        )

        val exoSize = Fingerprint(
            definingClass = "Lab/c;",
            name = "m",
            returnType = "V",
            parameters = listOf("Lcom/google/android/exoplayer2/video/VideoSize;"),
        ).method
        exoSize.insertAt(
            0,
            """
            invoke-static {p0, p1}, $IMAGE_METADATA->onExoVideoSize(Ljava/lang/Object;Ljava/lang/Object;)V
            """,
        )

        // Raw animated GIF metadata badge hook (Lzd/c0;.d has outs=2, so pass 2 args only).
        val rawGif = Fingerprint(
            definingClass = "Lzd/c0;",
            name = "d",
            returnType = "Z",
            parameters = listOf("Landroid/widget/ImageView;", "Ljava/io/File;"),
        ).method
        val setGifDrawable = rawGif.indexOfReference(
            "Landroid/widget/ImageView;->setImageDrawable(Landroid/graphics/drawable/Drawable;)V",
        )
        rawGif.insertAt(
            setGifDrawable + 1,
            """
            invoke-static {p0, p1}, $IMAGE_METADATA->attachGif(Landroid/widget/ImageView;Ljava/io/File;)V
            """,
        )

        // Native Imgur album/gallery viewer hooks: restore IAActivity launch, fix SEO-slug ID
        // extraction, and replace Joey's defunct Imgur API loader.
        val imgurOpen = Fingerprint(
            definingClass = "Lz8/e;",
            name = "b",
            returnType = "V",
            parameters = listOf("Ljava/lang/String;", "Landroid/content/Context;"),
        ).method
        imgurOpen.insertAt(
            0,
            """
            invoke-static {p0, p1}, $IMGUR->openAlbum(Ljava/lang/String;Landroid/content/Context;)Z
            move-result v0
            if-eqz v0, :joey_imgur_open
            return-void
            """,
            ExternalLabel("joey_imgur_open", imgurOpen.instructions[0]),
        )

        val imgurId = Fingerprint(
            definingClass = "Lz8/d;",
            name = "e",
            returnType = "Ljava/lang/String;",
            parameters = listOf("Ljava/lang/String;"),
        ).method
        imgurId.insertAt(
            0,
            """
            invoke-static {p0}, $IMGUR->extractAlbumKey(Ljava/lang/String;)Ljava/lang/String;
            move-result-object v0
            invoke-virtual {v0}, Ljava/lang/String;->isEmpty()Z
            move-result v1
            if-nez v1, :joey_imgur_id
            return-object v0
            """,
            ExternalLabel("joey_imgur_id", imgurId.instructions[0]),
        )

        // z8.d$a.c has registers=2, ins=2 (no v* locals). p0 (this) is never read by the original
        // method, so reuse p0 only for checking/returning the fetched JSON; p1 stays intact on fallback.
        val imgurFetch = Fingerprint(
            definingClass = "Lz8/d\$a;",
            name = "c",
            returnType = "Ljava/lang/String;",
            parameters = listOf("Ljava/lang/String;"),
        ).method
        imgurFetch.insertAt(
            0,
            """
            invoke-static {p1}, $IMGUR->fetchAlbumJson(Ljava/lang/String;)Ljava/lang/String;
            move-result-object p0
            if-eqz p0, :joey_imgur_fetch
            return-object p0
            """,
            ExternalLabel("joey_imgur_fetch", imgurFetch.instructions[0]),
        )

        // Joey leaves fullscreen when a screen opens with its Immersive mode off (BaseActivity.B1),
        // and its picture viewer resets the system bars on every tap (ja.v.T0). In Modern the
        // viewers stay fullscreen, so both return early there. Both have v0 free at the start.
        val leaveFullscreen = Fingerprint(
            definingClass = "Lo/o/joey/Activities/BaseActivity;",
            name = "B1",
            returnType = "V",
            parameters = emptyList(),
        ).method
        leaveFullscreen.insertAt(
            0,
            """
            invoke-static {p0}, $MODERN_UI->keepViewerFullscreen(Landroid/app/Activity;)Z
            move-result v0
            if-eqz v0, :leave_fullscreen_joey
            return-void
            """,
            ExternalLabel("leave_fullscreen_joey", leaveFullscreen.instructions[0]),
        )
        val viewerBars = Fingerprint(
            definingClass = "Lja/v;",
            name = "T0",
            returnType = "V",
            parameters = listOf("Z"),
        ).method
        viewerBars.insertAt(
            0,
            """
            invoke-static {p0}, $MODERN_UI->ownsViewerBars(Ljava/lang/Object;)Z
            move-result v0
            if-eqz v0, :viewer_bars_joey
            return-void
            """,
            ExternalLabel("viewer_bars_joey", viewerBars.instructions[0]),
        )

        // Joey's album grid overview (J3) opens as a small dialog. In Modern the same grid view,
        // adapter and tap handler are shown full screen by AlbumChrome, and Joey's dialog is not
        // shown. v0 is Joey's dialog, v1 its GridView; v2 is free after the tap handler is set.
        for (album in listOf("RedditGalleryActivity", "IAActivity")) {
            val overview = Fingerprint(
                definingClass = "Lo/o/joey/Activities/$album;",
                name = "J3",
                returnType = "V",
                parameters = emptyList(),
            ).method
            val show = overview.indexOfReference("Lzd/c;->e0(Landroid/app/Dialog;)V")
            overview.insertAt(
                show,
                """
                invoke-static {p0, v0, v1}, $ALBUM->grid(Landroid/app/Activity;Landroid/app/Dialog;Landroid/widget/GridView;)Z
                move-result v2
                if-eqz v2, :album_grid_joey
                return-void
                """,
                ExternalLabel("album_grid_joey", overview.instructions[show]),
            )
        }

        VActivityFingerprint.method.insertAt(
            0,
            """
            invoke-static {p0}, $MODERN_UI->setupVideoViewer(Landroid/app/Activity;)V
            """,
        )

        // Upgrade UIL network image fetching to OkHttp3 HTTP/2 + smart multi-thread Range chunks
        // (>= 1 MB), and raise UIL worker thread priority from MIN_PRIORITY (1) to 4.
        val uilNetwork = Fingerprint(
            definingClass = "Lg5/a;",
            name = "h",
            returnType = "Ljava/io/InputStream;",
            parameters = listOf("Ljava/lang/String;", "Ljava/lang/Object;"),
        ).method
        uilNetwork.insertAt(
            0,
            """
            iget-object v0, p0, Lg5/a;->a:Landroid/content/Context;
            invoke-static {v0, p1, p2}, $IMAGE_LOADER->getStreamFromNetwork(Landroid/content/Context;Ljava/lang/String;Ljava/lang/Object;)Ljava/io/InputStream;
            move-result-object v0
            if-eqz v0, :joey_uil_network
            return-object v0
            """,
            ExternalLabel("joey_uil_network", uilNetwork.instructions[0]),
        )

        val uilPriority = Fingerprint(
            definingClass = "Lb5/e\$b;",
            name = "z",
            returnType = "Lb5/e\$b;",
            parameters = listOf("I"),
        ).method
        uilPriority.insertAt(
            0,
            """
            invoke-static {p1}, $IMAGE_LOADER->adjustThreadPriority(I)I
            move-result p1
            """,
        )

        // Joey names the saved file from the URL. Swap in the chosen name as it is filed.
        for (name in listOf("E", "F")) {
            val filing = Fingerprint(
                definingClass = "Lo/o/joey/Download/DownloadService;",
                name = name,
                returnType = "V",
                parameters = listOf("Ljava/lang/String;", "Ljava/lang/String;"),
            ).method
            filing.insertAt(
                0,
                """
                invoke-static {p2}, $DOWNLOADS->fileName(Ljava/lang/String;)Ljava/lang/String;
                move-result-object p2
                """,
            )
        }

        // Share-as-image (post, comment, comment+ancestors, and long-back screen share) appends
        // Joey's bottom branding banner via ab.e.b(view) + ab.e.a(bitmap, footer) after drawing
        // the card-colored screenshot. Skip only the branding step so background fill stays intact.
        val shareImageFile = Fingerprint(
            definingClass = "Lab/e;",
            name = "f",
            returnType = "Ljava/io/File;",
            parameters = listOf("Landroid/view/View;", "Z"),
        ).method
        val footerIndex = shareImageFile.indexOfReference(
            "Lab/e;->b(Landroid/view/View;)Landroid/graphics/Bitmap;",
        )
        val stitchIndex = shareImageFile.nextReference(
            footerIndex,
            "Lab/e;->a(Landroid/graphics/Bitmap;Landroid/graphics/Bitmap;)Landroid/graphics/Bitmap;",
        )
        val saveFileIndex = shareImageFile.nextReference(stitchIndex, "Ljava/io/File;")
        shareImageFile.insertAt(
            footerIndex,
            """
            invoke-static {p0}, $SETTINGS->removeShareImageWatermark(Landroid/view/View;)Z
            move-result p1
            if-nez p1, :skip_share_watermark
            """,
            ExternalLabel("skip_share_watermark", shareImageFile.instructions[saveFileIndex]),
        )
    }
}

/** Sidebar subreddit search (SearchSubredditTask -> r7.e.E(query, includeOver18)). */
private object SubredditSearchEndpointFingerprint : Fingerprint(
    definingClass = "Lr7/e;",
    name = "E",
    returnType = "Ljava/util/List;",
    parameters = listOf("Ljava/lang/String;", "Z"),
)

internal val subredditSearchHooksPatch = bytecodePatch(
    description = "Paginates subreddit search to 25 results per page with a 'Load 25 more' row in the sidebar.",
) {
    compatibleWith(JOEY)
    extendWith("extensions/extension.mpe")

    execute {
        val search = SubredditSearchEndpointFingerprint.method
        search.insertAt(
            0,
            """
            invoke-static {p0, p1, p2}, $SUBREDDIT_SEARCH->search(Ljava/lang/Object;Ljava/lang/String;Z)Ljava/util/List;
            move-result-object v0
            if-eqz v0, :joey_subreddit_search
            return-object v0
            """,
            ExternalLabel("joey_subreddit_search", search.instructions[0]),
        )

        val sidebarResults = Fingerprint(
            definingClass = "Lva/g;",
            name = "g",
            returnType = "V",
            parameters = listOf("Ljava/lang/String;", "Ljava/util/List;", "Ljava/util/List;"),
        ).method
        val updateCountIdx = sidebarResults.indexOfReference("Lva/g;->K(Lq5/c;)V")
        val updateCall = sidebarResults.instructions[updateCountIdx] as FiveRegisterInstruction
        val entryReg = "v${updateCall.registerC}"
        val adapterReg = "v${updateCall.registerD}"
        sidebarResults.insertAt(
            updateCountIdx,
            """
            invoke-static {$entryReg, $adapterReg}, $SUBREDDIT_SEARCH->onSidebarResults(Ljava/lang/Object;Ljava/lang/Object;)V
            """,
        )

        val subItemBind = Fingerprint(
            definingClass = "Lva/l;",
            name = "x",
            returnType = "V",
            parameters = listOf("Lq5/c;", "Lva/l\$e;", "I", "Ljava/util/List;"),
        ).method
        subItemBind.insertAt(
            0,
            """
            invoke-static {p0, p1, p2}, $SUBREDDIT_SEARCH->bindMoreRow(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Z
            move-result v0
            if-eqz v0, :joey_va_l_bind
            return-void
            """,
            ExternalLabel("joey_va_l_bind", subItemBind.instructions[0]),
        )
    }
}

@Suppress("unused")
val mediaAndTweaksPatch = bytecodePatch(
    name = "Media and tweaks",
    description = "Your own download names and folder, full screen media, horizontal album viewer with vertical swipe-to-dismiss, " +
        "thumbnails, grid and expandable captions, Telephoto/Sync-style super zoom, horizontal video/GIF scrubbing, YouTube-style hold for 2\u00D7 video speed (feed, comments, albums & fullscreen), video Picture-in-Picture (PiP), batch album 'Download all', fast multi-thread video downloads, smooth swipe-to-dismiss on photos, OkHttp3 HTTP/2 + multi-thread chunked image downloads, and a media metadata badge (photos, videos & GIFs) with full details. Removes Joey branding from share-as-image screenshots and hides your logged-in username as anonymous throughout the app. Adds Apollo-style collapse-to-root, a draggable floating comment jump button, and smooth 120 Hz scrolling (RAM image cache, ahead-of-scroll preloading, skipped video pause readbacks, deferred drag autoplay, mark-as-read batching, and larger RecyclerView pools). Also adds RES-style user tags and inline baby face (\uD83D\uDC76) new-account badges in comments & profiles (with battery-efficient t2_ pre-filtered batch lookups), share/copy link tracking-parameter stripping, escaped Markdown/URL and Streamable preview fixes, working r/random & r/randnsfw, turns off " +
        "Joey's first-run tips, opens the keyboard automatically for homepage and comment search, paginates subreddit search to 25 results per page with a 'Load 25 more' button, and adds subreddit suffix filters with " +
        "filters you can switch on or off without deleting them. Works with Classic Joey or Modern UI. Options can be switched off in Joey Settings - Morphe Settings.",
    default = true,
) {
    compatibleWith(JOEY)

    dependsOn(
        problemReportPatch,
        mediaHooksPatch,
        disableTooltipsHooksPatch,
        searchKeyboardHooksPatch,
        subredditFiltersHooksPatch,
        subredditSearchHooksPatch,
        apiUsageHooksPatch,
        subredditJoinStatsHooksPatch,
        trendingFeedHooksPatch,
        predictiveBackHooksPatch,
        commentScrollRestoreHooksPatch,
        linkAndRandomFixesHooksPatch,
        videoScrubberHooksPatch,
        albumDownloaderHooksPatch,
        fastVideoDownloadHooksPatch,
        userBadgesHooksPatch,
        anonymousUsernameHooksPatch,
        commentNavigationHooksPatch,
        videoPipHooksPatch,
        smoothScrollingHooksPatch,
    )
}
