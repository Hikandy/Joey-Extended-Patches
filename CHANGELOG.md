# Changelog

All notable changes to **Joey Extended Patches** (by **Hikandy**) are documented here.
Earlier history (`v1.0.0`–`v1.7.0`) is preserved below from upstream **Mighty Morphing** by **ZoomSass**.

---

## [2.2.27](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.26...v2.2.27) (2027-01-02)

### Features
* **1-tap WhatsApp sticker icon on the media viewer bottom bar (silent media only) (`WhatsAppStickers.java`, `WhatsAppStickerPatch.kt`, `ImageMetadata.java`):**
  * Added a native-styled sticker icon button right next to **Download** inside `media_viewer_controls_container` across both single posts (`PhotoViewer`) and albums (`BaseAlbumActivity`), in both Modern UI and Classic Joey.
  * Enabled for **static images, GIFs, and silent looping clips**, and **strictly hidden for any media with sound** (YouTube or ExoPlayer streams with an `audio/*` track). Track inspection runs even when the Media info badge toggle is disabled.
* **Rolling 30-sticker live WhatsApp pack & instant 1-gesture defaults (`WhatsAppStickers.java`, `MorpheSettingsActivity.java`):**
  * Switched **Export immediately on GIF long-press** to **ON** by default (`whatsapp_stickers_direct_long_press_v2`).
  * Enabled **Rolling 30-sticker live pack** by default (`whatsapp_stickers_rolling_pack`): newest stickers always prepend at **#1**, evicting the oldest #31st sticker and bumping a strictly monotonic persisted `next_version` counter (`image_data_version`) + `ContentResolver.notifyChange` so one-time linking covers all future exports without spawning new packs.
  * Added a 1-tap **Link Joey Stickers to WhatsApp** row in **Morphe Settings → Media** showing live whitelist status.
* **Unified instant settings search (`SettingsSearch.java`, `MorpheSettings.java`, `MorpheSettingsActivity.java`):**
  * Added a pinned live search bar at the top of **Joey Settings** searching **both Morphe Settings and all 27 native Joey `SettingActivities/*` screens** (indexed once on a low-priority background daemon thread via `Resources.getLayout` XML parsing), tapping through with auto-scroll & accent highlight pulse.
  * Added a live in-place filter search bar at the top of **Morphe Settings** that filters cards/rows in `0 ms` (revealing matching dependent sub-rows while preserving original toggle state when cleared).

### Testing & Verification
* Extended `SmoothnessGuardTest` (`:patches:verifySmoothness`) to audit `onViewerFragmentViewCreated`, `onViewerExoStateChanged`, `onViewerStaticOrGifLoaded`, `SettingsSearch.attachToJoeySettings`, `filterEntries`, `pulseHighlightRow`, `SettingsSearch` worker bounds (`1/1`), and added a `2,000 × 150` `filterEntries` frame-budget micro-benchmark.

---

## [2.2.26](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.25...v2.2.26) (2027-01-02)

### Features
* **Direct WhatsApp animated sticker export (`WhatsAppStickerProvider.java`, `WhatsAppStickers.java`, `WhatsAppStickerPatch.kt`, `CommentMedia.java`, `ImageMetadata.java`, `MorpheSettingsActivity.java`):**
  * **Long-press inline comment GIFs** (Giphy `200.webp`, `.gif`, comment videos) to export them directly as `512 × 512` Animated WebP stickers (`<= 480 KB`, `<= 9.5 s`, transparent letterbox) to **WhatsApp (`com.whatsapp`)** and **WhatsApp Business (`com.whatsapp.w4b`)**.
  * Also available from **`PhotoViewer`'s `⋮` overflow menu** (`"Add as WhatsApp sticker"`) and **`ImageMetadata`'s `"GIF details"` / silent `"Video details"` dialog**.
  * Pure-Java RFC 9649 RIFF Animated WebP muxer & demuxer (zero native `.so`), auto-padding packs with 1–2 stickers to WhatsApp's `3..30` requirement (`pad_1.webp` / `pad_2.webp`), automatic pack rollover after `30` stickers (`Joey Stickers 2`), and whitelist-aware `ENABLE_STICKER_PACK` / `notifyChange` sync.
  * Runs strictly on a single low-priority background daemon thread (`morphe-whatsapp-sticker`) with zero UI/Context static references and zero network overhead when already cached inline.
  * Added **WhatsApp sticker export**, **Export immediately on GIF long-press**, and **Manage WhatsApp stickers** controls in **Morphe Settings → Media** (and **Comments** fallback when only `Inline comment media` is patched).

### Testing & Verification
* **Automated 120 Hz Smoothness Guard (`tools/smoothness-guard/SmoothnessGuardTest.java`, `:patches:verifySmoothness`):**
  * Wired into `:patches:check` and `:patches:generatePatchesList` alongside `:patches:verifyMemoryLeaks`.
  * Verifies `SmoothScrollingPatch.kt` 120 Hz hooks, native open animation defaults & parallax hold, absence of reverted split-zone gesture hijack, `javap -c -p` bytecode audit of UI hot-path methods (forbidding blocking waits, network calls, disk stream opens, and synchronous decode/encode on the main thread), bounded background worker pools, and JVM frame-budget micro-benchmarks.
* **Eliminated uncached `Class.forName("o.o.joey.MyApplication")` hot-path lookups (`ModernUi.java`, `SmoothScrolling.java`):** Immediately caught by the new `SmoothnessGuardTest` frame-budget benchmark; added cached `Method` + negative-cache guards (`sMyAppGetMethod` / `sMyAppLookupFailed`).

---

## [2.2.25](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.24...v2.2.25) (2027-01-01)

### Removed
* **Reverted split-zone instant title & media tap (`CommentNavigationPatch.kt`, `CommentNavigation.java`, `MorpheSettingsActivity.java`):**
  * Removed the `v2.2.24` `Ljc/d;.u(Z)V` split-zone click hooks and the **Instant title & media tap** toggle from **Morphe Settings → Navigation & Comments**, restoring exact `v2.2.23` gesture behavior.

---

## [2.2.24](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.23...v2.2.24) (2027-01-01)

### Navigation & Gestures
* **Split-zone instant title & media tap with gesture voting (`CommentNavigationPatch.kt`, `CommentNavigation.java`, `MorpheSettingsActivity.java`):**
  * When Joey's double-tap upvote / triple-tap downvote (`PREF_GESTURE_VOTE`) is enabled, single-tapping a post's **title**, **action-bar comment count/icon**, or **media/thumbnail/inline video preview** now opens the post or media **instantly (`0 ms`)** by bypassing `DoubleTripleClickListener`'s ~300 ms wait timer and cancelling any pending double-tap handler callbacks.
  * Double-tap upvote and triple-tap downvote remain active on **all comments**, on a post card's **info line, self-text preview, action-bar blank space, and card background**, and on the **comment-screen post header**.
  * Added an **Instant title & media tap** toggle in **Morphe Settings → Navigation & Comments** (enabled by default, active in both Modern UI and Classic Joey).

---

## [2.2.23](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.22...v2.2.23) (2027-01-01)

### Bug Fixes & Smoothness
* **Eliminated UIL 1.9.5 main-thread `NoSuchFieldException` error spam (`SmoothScrollingPatch.kt`, `SmoothScrolling.java`):** Replaced `Lh5/b;.h` (`ImageViewAware`) broken reflection against removed `ImageView.mMaxWidth`/`mMaxHeight` fields with public `ImageView.getMaxWidth()`/`getMaxHeight()`, stopping synchronous exception stack-trace formatting and `Log.e` stalls during image binding while returning accurate max bounds.
* **Background GPU pre-upload for static inline comment images (`CommentMedia.java`):** Calls `SmoothScrolling.prepareDecodedBitmap()` on API 28+ `ImageDecoder` static `BitmapDrawable`s, pre-API-28 decoded bitmaps, and partial GIF `openingFrames()` to reduce main-thread bitmap upload delays.
* **Native open animations restored by default & fixed Snappy fast-open (`TurboLoader.java`, `TurboLoadingPatch.kt`, `PredictiveBack.java`, `MorpheSettingsActivity.java`):**
  * Switched **Snappy screen open animation** (`turbo_loading_fast_open_v2`) to **OFF** by default so Android / One UI's native smooth open animations run out of the box.
  * When opted back **ON**, bumped `morphe_turbo_open.xml` from `95 ms` / `4%` to `180 ms` / `8%` (still clearly visible even at `0.5x` animation scale) and paired it with a new `morphe_turbo_hold.xml` outgoing parallax hold instead of `exitAnim = 0` black cuts.

---

## [2.2.22](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.21...v2.2.22) (2027-01-01)

### Performance & Smoothness (120 Hz Live-Profiled Fixes)
* **Fixed live-profiled scroll jank, full-screen layer stalls & GC churn (`SmoothScrolling`, `SmoothScrollingPatch.kt`, `TurboLoader`, `CommentMedia`, `PostLayout`, `ModernFonts`):**
  * **Disabled legacy `SwipeBack` hardware layers (`BuildLayerFrameLayout`, `DraggableSwipeBack`, `OverlaySwipeBack`):** Stops Joey's 2014 API-14 `SwipeBack.J = true` flag from wrapping Activities in permanent full-screen `LAYER_TYPE_HARDWARE` FBOs and running `buildLayer()` thrashing (`W HWUI: Incorrectly called buildLayer`).
  * **Offscreen `ViewPager` tab AutoPlay guard & 5 warm tabs (`Lx8/f0;.m`, `TurboLoader`):** Stops offscreen `FeedFragment` tabs (`isResumed() == true` with `getUserVisibleHint() == false`) from fighting over `AutoPlayGuy` and trims `HomeActivity`'s `offscreenPageLimit` from `3` (7 tabs) to `2` (5 tabs, still backed by RAM-cached page-1 feeds) to cut Large Object Space RAM pressure.
  * **Fling-aware video pause, 260 ms idle debounce & shared ExoPlayer thread (`Lab/c;.Y0`):** Raises feed autoplay idle debounce from `140 ms` → `260 ms`, pauses active feed `SimpleExoPlayer` during flings / sustained drags (`> 72 dp`) to eliminate `19.4 ms` `TextureView` GPU frame bursts, and shares a single `morphe-exo-playback` `HandlerThread` (`THREAD_PRIORITY_AUDIO`) across feed ExoPlayers so switching videos no longer spawns/joins a thread on the UI thread.
  * **Native `inScaled` downscaling & 16 MP texture pre-upload (`Le5/a;.a`, `CommentMedia`):** Configures `BitmapFactory.Options` `inScaled` + `inDensity`/`inTargetDensity` so UIL decodes straight to target dimensions in native `libhwui` (avoiding the second intermediate Java `LOS` bitmap allocation), raises `prepareToDraw()` limit from `2.4 MP` → `16 MP` (max `4096 px` per side), and calls `prepareToDraw()` on decoded comment posters and extracted video frames.
  * **Coalesced feed preload & cached settings:** Defers `onFeedScrolled` preload via `postOnAnimation`, skips preload during fast flings (`|dy| > 140 px`), and caches feed column width / 16:9 / NSFW settings for 2 s.
  * **Per-bind fast paths (`PostLayout`, `ModernFonts`, `CommentMedia`):** Caches resolved child views per `itemView` and `CardView` chrome state in `PostLayout` while guarding `setPadding`/`setTextSize` to avoid redundant relayouts; caches `joeyReference` `Typeface[]`, font-height metrics, and per-`TextView` `AppliedFit` tags in `ModernFonts` so recycled comment rows exit `fit()`/`fitBody()` in `O(1)`; and caches reflection handles, reuses a `ThreadLocal<Rect>`, and throttles comment scroll prefetch checks (`48 ms`) in `CommentMedia`.

---

## [2.2.21](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.20...v2.2.21) (2027-01-01)

### Performance & Media
* **Full Post, Comment & Comment-GIF Turbo Speed Upgrade (`TurboLoadingPatch.kt`, `TurboLoader.java`, `CommentMedia.java`, `FastImageLoader.java`, `ExternalPreview.java`, `MoreComments.java`, `PredictiveBack.java`):**
  * **Background Jackson `JsonNode` pre-parsing (`RestResponse.<init>`):** Pre-parses prefetched JSON responses on background threads via `x7.a.a()` and hands the ready `JsonNode` straight to JRAW via `TurboLoader.parseJsonOrCached()`, cutting post/comment open CPU parse wait to `~0 ms`.
  * **Smart scoped mutation invalidation & dedup fix:** Upvoting/saving/hiding a post no longer wipes unrelated prefetched comment threads in RAM (`/api/hide` clears feeds only; `/api/vote`/`/api/save` only clear the target post + feeds), and `invalidateAllComments()` / `invalidateAllFeeds()` now clear matching `RECENT_PREFETCHED` dedup entries.
  * **Page-1 feed & multireddit cache + pull-to-refresh invalidation + 7 warm tabs:** Caches page-1 feeds (`60 s` TTL, including `/m/` multireddits), invalidates cached feeds on `x8.b.F()`, and sets `HomeActivity`'s `ViewPager` offscreen limit to `3` (up to 7 warm tabs).
  * **Cold-start sort match, `ACTION_DOWN` + submission-open urgent prefetch & wider lookahead:** Matches `Ln9/j;.h` exact comment sort on cold start, triggers urgent comment fetches on finger touch-down (`RecyclerView.OnItemTouchListener`) and `fb.b.k()`, allows initial `dy == 0` viewport prefetch, raises feed comment prefetch from `3` → `6` posts (`64` entries / `12 MB` RAM LRU / `18` prefetches per 30 s), routes deep-link `ja.h$m0.a` onto the parallel pool, and parallelizes remaining `/api/morechildren` fetches across `TurboLoader`'s pool.
  * **`MoreComments.rememberUrl()` sync on cache hits:** Keeps `MoreComments.RECENT` updated even when `/comments/{id}` is served straight from RAM or coalesced in flight.
  * **Comment GIF turbo pipeline:** Pre-warms top 6 comment GIFs directly from `TurboLoader`'s background comment JSON prefetch (`prewarmFromCommentJson`), upgrades `FastImageLoader`'s HTTP/2 client to `Dispatcher(128, 32)` + `20` idle sockets (`5 min`) + shared IPv4-first DNS cache + Reddit `User-Agent`/`Referer` headers, adds a dedicated 4-thread `POSTER_POOL` (`PREDECODED_ANIM` `16` → `24`), routes `ExternalPreview` (Tenor/RedGIFs/Streamable) through HTTP/2 with a 128-entry LRU + cached RedGIFs v2 token + lookahead prefetch, and fixes the `morphe-video-frame.mp4` temp-file race.
  * **Optional `95 ms` snappy screen open animation (`morphe_turbo_open`):** Shortens post & media open glides while keeping native Predictive Back swipe-close intact (toggleable in Morphe Settings → Performance).

---

## [2.2.20](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.19...v2.2.20) (2027-01-01)

### Bug Fixes
* **Fixed media info pill showing all videos as GIF (`ImageMetadata.java`, `MediaPatch.kt`):**
  * **Stopped reading `Lab/c;.D:Z` as `isGif`:** That field is Joey's `RedditVideoCacheGuy` cache-enabled flag (`true` for almost every video URL except `watch.redd.it` or failed cache entries), which forced videos to show `GIF` instead of their codec (`H.264`, `HEVC`, `VP9`, `AV1`, `DASH`, `HLS`) and opened **GIF details** without Frame rate, Video stream, or Audio stream rows.
  * **Accurate audio/URL-based GIF vs video detection:** Classifies ExoPlayer media as a GIF only when it has no audio track and the original or stream URL is GIF-like (`.gif`, `.gifv`, Reddit `format=mp4`/`fm=mp4`, Giphy, Tenor). Dedicated video hosts (`v.redd.it`, `watch.redd.it`, `redgifs.com`, `streamable.com`, YouTube) always display as videos even when muted.
  * **Fixed pre-downloaded local MP4 URI & file size resolution:** Hooks `ExoPrepareMediaFingerprint` (`Lab/c;.e1`) to tag the prepared URI (including bare absolute paths when Joey skips assigning `Lab/c;.E`), restores the viewer's original URL from `PhotoViewerFragment` (`ja.v`), and resolves local file size reliably.

---

## [2.2.19](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.18...v2.2.19) (2026-12-31)

### New Features
* **Turbo post & comment loading (`TurboLoadingPatch.kt`, `TurboLoader.java` — toggle in Morphe Settings → Performance):**
  * **8-thread parallel loader executor (`Lx8/j;.o`):** Replaces Joey's single-thread feed/comment loader with an 8-core / 12-max high-priority daemon pool while keeping `e9.c.p` single-threaded for safe OAuth token refreshes.
  * **HTTP/2 + larger OkHttp3 pools + cached IPv4-first DNS:** Upgrades JRAW (`net.dean.jraw.http.j`), shared media (`zd.r1`), and preload (`MyApplication.v`) OkHttp3 clients from HTTP/1.1/SPDY_3 to HTTP/2 + HTTP/1.1 with 24/20 idle sockets (10 min keep-alive), 128/32 dispatcher concurrency, 10-minute IPv4-first DNS caching, startup DNS pre-resolution, and TLS pre-warming (`HEAD https://oauth.reddit.com/robots.txt`).
  * **Zero pacing sleeps & faster startup:** Bypasses JRAW's Guava `RateLimiter` sleeps when Reddit quota is healthy (still backing off at `<= 15` remaining and on `429`), removes Joey's hardcoded `250 ms` comment start delay, triggers feed pagination 18 posts ahead (up from 6), lifts the `"pcg"` preloader thread priority (`1` → `6`), and lowers ExoPlayer `bufferForPlaybackMs` to `250 ms`.
  * **RAM LRU response cache, in-flight coalescing & rate-limit-budgeted prefetch:** Caches comment threads (`120 s` TTL) and next-page feed listings (`90 s` TTL) in a bounded 48-entry / 8 MB RAM LRU (stripping `x-ratelimit-*` headers on hits to keep `ApiUsage` accurate), coalesces concurrent identical requests, invalidates on pull-to-refresh/mutations/account switches/`onTrimMemory`, and speculatively prefetches next feed pages and top upcoming post comments (capped at 12 prefetches / 30 s and paused when remaining `<= 40`).

---

## [2.2.18](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.17...v2.2.18) (2026-12-31)

### Performance & Media
* **Instant zero-grey-box comment GIFs & faster Giphy loading (`CommentMedia`, `CommentDefer`):**
  * **Synchronous pre-decoded attachment in `bind()`:** Added `PREDECODED_ANIM` (16 unattached pre-decoded animated drawables, consumed on take) and `POSTER_BITMAPS` (16 MB sampled static poster/frame-0 cache) so prefetched and revisited comment GIFs render on frame 1 at `0 ms` with zero grey-box flash and zero layout jump.
  * **Fast Giphy WebP (`200.webp`) + static `200_s.gif` posters:** Uses Giphy's 4×–15× smaller `200.webp` rendition inline on Android 9+ (`200.gif` fallback on older APIs, `giphy.gif` final fallback) with instant `200_s.gif` preview posters while keeping original `giphy.gif` for Save/Download.
  * **OkHttp3 HTTP/2 & chunked fetching:** Routed `CommentMedia` downloads through `FastImageLoader.getStreamFromNetwork()` (HTTP/2 pooling + parallel Range chunks for `>= 1 MB`) with automatic `HttpURLConnection` fallback, and widened `MEDIA_POOL` from 6 to 8 threads.
  * **Fixed thread-open & scroll prefetching:** Uses `getUserVisibleHint()` so the opened post prefetches immediately before initial `RecyclerView` layout, expands lookahead (80 initial comments / 16 seeds, 30 scroll comments / 12 seeds, 24 queued tasks), fixes `JsonNode.asText()` reading of `body_html`, prefetches external Giphy/Imgur links, and triggers prefetch on horizontal swipe via `CommentDefer.visible()`.

---

## [2.2.17](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.16...v2.2.17) (2026-12-31)

### Removed
* **Removed Tap-to-Top & Tap-Again-to-Return patch (`TapToTopReturnPatch.kt`, `TapToTopReturn.java`):**
  * Removed all toolbar, Go-to-top FAB, and bottom-tab reselect hooks from `Modern UI` and `Media and tweaks`.
  * Removed the `Tap-to-top & return` toggle from Morphe Settings → Navigation & Comments (keeping `Collapse to root` and `Floating comment jump button`).

---

## [2.2.16](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.15...v2.2.16) (2026-12-31)

### New Features
* **YouTube/Netflix-style fling physics, dismiss & edge stash for Comment PiP (`CommentVideoPip`):**
  * **120 Hz velocity-preserving spring physics (`Choreographer` + `VelocityTracker` + closed-form `SpringAxis`):** Tracks release velocity in raw screen coordinates, projects momentum, and settles smoothly with natural spring feel (interruptible mid-flight on grab).
  * **Magnetic left/right edge snapping:** Throwing or releasing the mini-player snaps it cleanly against the projected left or right edge inside safe viewport bounds.
  * **Fling-to-dismiss:** Flicking down rapidly or dragging past the bottom edge fades out the mini-player smoothly with a light haptic tick and closes it.
  * **Edge stash/tuck:** Dragging or flicking the mini-player off the left or right edge tucks it aside while keeping audio playing, showing a subtle pull tab (`StashHandleView`) with an inward chevron — tap or pull inward to pop it back onto screen. Stashed positions are never persisted so reopening PiP always starts on-screen.

---

## [2.2.15](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.14...v2.2.15) (2026-12-31)

### Performance & Media
* **Faster inline comment GIF & media loading (`CommentMedia`, `CommentNavigation`, `CommentVideoPip`, `SmoothScrolling`):**
  * **Fixed > 4 MB GIF double-download & added request coalescing:** Removed the second `readFully()` HTTP request when a GIF exceeded 4 MB — responses now stream in a single pass with `CountDownLatch` coalescing so duplicate concurrent requests share one download.
  * **Persistent LRU disk cache (`morphe-comment-media`):** Added a 64 MB / 120-file LRU disk cache (16 MB per-entry cap, atomic `.tmp` rename, automatic oldest-first trimming) plus a 32 MB RAM cache cleared on OS memory pressure via `SmoothScrolling.clearImageMemoryCache()`.
  * **Prioritized 6-thread pool & stale-row cancellation:** Replaced the shared 3-thread FIFO queue with a 6-thread `PriorityBlockingQueue` pool (`LIFO` for visible binds so the GIF you stopped on jumps ahead of scrolled-past rows; `FIFO` for low-priority prefetch). Tagging each `TextView` with a bind generation cancels queued downloads/decodes for recycled rows.
  * **Instant static preview poster:** Shows Reddit's `p[]` preview frame immediately while the full animated GIF streams in the background (without flashing play/`gif` badges), then swaps seamlessly to live animation.
  * **Ahead-of-scroll comment media prefetch:** Prefetches inline images/GIFs up to 8 comments ahead while scrolling (and 10 comments on initial thread load) only on the visible comment `RecyclerView` (`>= 50%` horizontal overlap guard so off-screen ViewPager neighbour posts never prefetch).

---

## [2.2.14](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.13...v2.2.14) (2026-12-31)

### Bug Fixes & Memory Stability
* **Fixed Activity/View memory leaks causing OS background kills & Joey splash reloads:**
  * **`CommentNavigation.JUMP_BUTTONS`:** Changed `WeakHashMap<Object, View>` to `WeakHashMap<Object, WeakReference<View>>`, switched layout/position/touch closures to `WeakReference` + application `Context`, and added `OnAttachStateChangeListener` cleanup on detach so every closed `CommentActivity` is released immediately.
  * **`ModernUi.BANNER_WATCH` (`BannerWatcher`):** Converted all strong `View` / `ViewTreeObserver` / `TextView` / `HeaderViews` / `Drawable` / `CharSequence` fields inside `BannerWatcher` to `WeakReference`s so `SubredditActivity` and `HomeActivity` are never pinned by their own banner watchers.
  * **`CommentVideoPip.SESSIONS` & `VideoPipPatch.kt`:** Converted `Session` UI fields (`card`, `cardBorder`, `cornerGrip`, `miniTexture`, `controlsOverlay`, `playBtn`, `muteBtn`) to `WeakReference`s with `clearUiRefs()`, used `WeakReference`s in `ensureCardUi` listeners and `scheduleHideControls`, added `CommentVideoPip.onActivityDestroyed(Activity)` to evict and detach on destroy, and wired `CommentPipActivityDestroyFingerprint` to `onActivityDestroyed` instead of `onActivityStopped`.
  * **`CommentDefer.PENDING` (`Watcher`):** Converted `Watcher.fragment` and `Watcher.view` to `WeakReference`s and cleared `viewRef` on `detach()`.
* **Defense-in-depth lifecycle cleanup:**
  * **`MorpheBackup`:** Stored `pendingActivityRef` and `openDialogRef` as `WeakReference`s and cleared `pendingActivityRef` immediately in `onActivityResult()`.
  * **`VideoPip`:** Converted `PipSession.classicPipBtn` to `WeakReference<View>`, used `WeakReference<Activity>` inside the PiP `BroadcastReceiver`, and nulled `session.receiver` in `unregisterReceiver()`.
  * **`PredictiveBack`:** Captured `WeakReference<Activity>` inside `sync()`'s back callback lambda.
  * **`YouTubePlayer`:** Captured `WeakReference<Activity>` in `RESUME_PENDING` tasks and `WeakReference<Object>` / `WeakReference<Context>` in `FEED_PENDING` autoplay tasks.
* **Memory pressure cache trimming (`SmoothScrolling.shouldTrimMemoryCache`):**
  * Broadened image RAM cache eviction to trigger on `TRIM_MEMORY_RUNNING_LOW` (10) and `TRIM_MEMORY_MODERATE` (60) in addition to `RUNNING_CRITICAL` (15) and `COMPLETE` (80), while still keeping the cache warm on `UI_HIDDEN` (20) and `BACKGROUND` (40).

### Tests & Verification
* **Added automated memory-leak guard (`tools/leak-guard/MemoryLeakGuardTest.java`, `:patches:verifyMemoryLeaks`):**
  * Reflection guards verify zero unallowlisted static strong UI/lifecycle fields and zero `WeakHashMap` values strongly retaining UI/lifecycle/key objects across all extension classes.
  * Source regression checks guard `VideoPipPatch.kt`'s `onActivityDestroyed` hook and disallow raw `WeakHashMap<..., View|Activity|Dialog|Context>`.
  * Real JVM GC reachability tests (`Unsafe.allocateInstance` + `WeakReference` + forced GC) verify collection and map eviction for `CommentNavigation`, `ModernUi.BannerWatcher`, `CommentVideoPip`, `CommentDefer`, `MorpheBackup`, `VideoPip`, and `PredictiveBack`.
  * Wired `:patches:verifyMemoryLeaks` into both `check` and `generatePatchesList`.

---

## [2.2.13](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.12...v2.2.13) (2026-12-31)

### Performance & Smoothness
* **Eliminated mid-scroll bitmap upload stalls & GPU cache thrashing (`SmoothScrolling`, `Le5/a;.a`):**
  * **Background GPU texture pre-upload (`Bitmap.prepareToDraw()`):** Pre-uploads decoded feed bitmaps (`<= 2.4 MP`) to Vulkan GPU memory on UIL's background decode thread before they scroll on screen, keeping synchronous UI-thread cache hits upload-free.
  * **1600 px preload height cap & tall-image skip:** Caps ahead-of-scroll preloading at `<= 1600 px` and skips eagerly preloading extra-tall multi-screen posts (e.g., long comics/screenshots) so Skia's `120 MB` GPU texture cache stays comfortably below saturation. Tall images still load at full original resolution when scrolled into view or opened in the viewer.

---

## [2.2.12](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.11...v2.2.12) (2026-12-31)

### Performance & Smoothness
* **Eliminated preload cache-key mismatches & double image decodes (`SmoothScrolling`, `La5/a;`, `Lz9/h;.d`):**
  * **Exact feed card preload sizing:** Preloader now computes each post's exact card `(width, height)` using `Thumbnails` source aspect ratio, `Lzd/n0;.j(Ljc/l;.e)` column width, and `16:9` / square fallbacks (mirroring `Ljc/d;.M()`), with an NSFW privacy guard so blurred NSFW posts are never pre-decoded unblurred.
  * **O(1) fuzzy same-URL RAM cache lookup (`La5/a;`):** Indexes cached `url_` prefixes to their latest `url_WxH` key (bounded to 512 string entries, cleared on `clear()`) so minor padding/margin size differences hit the existing RAM bitmap instead of evicting & re-decoding, while enforcing a 75% minimum dimension guard so tiny thumbnails never satisfy full-screen viewer requests.
  * **0 ms synchronous RAM-cache display (`Lz9/h;.d`):** Serves already-cached feed card bitmaps directly on the UI thread via `iv.setImageBitmap()`, bypassing background executor hops, disk `File.exists()` checks, and UI re-post allocations.

---

## [2.2.11](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.10...v2.2.11) (2026-12-31)

### Performance & Smoothness
* **120 Hz Smooth Scrolling Engine (`Media and tweaks`, `Modern UI` — toggle in Morphe Settings → Performance → Smooth scrolling):**
  * **Enabled UIL RAM bitmap caching (`Lpa/c;.i`, `Ljc/d;.g0`, `Lb5/a;.g`):** Overrides Joey's `cacheInMemory(false)` with a sized LRU memory cache (`25%` of large heap, clamped `32–128 MB`, with `onTrimMemory` cleanup only under critical/complete pressure), disables `resetViewBeforeLoading`, raises UIL decode thread priority (`1` → `4`) and thread pool size (up to `8` cores), and skips `250 ms` `FadeInBitmapDisplayer` animations on RAM/disk cache hits.
  * **Ahead-of-scroll image preloading (`Lja/s$b;.onScrolled`):** Preloads upcoming post preview images (`4` down / `3` up) into UIL's RAM cache with bounded 96-URL LRU deduplication.
  * **Eliminated mid-scroll GPU readbacks (`Lx8/f0;.P`):** Skips synchronous `TextureView.getBitmap()` readbacks when autoplaying videos pause during scroll, eliminating major UI-thread stalls and Large Object Space bitmap GC churn.
  * **Deferred drag autoplay & mark-as-read batching (`Lja/s;.g`, `Lja/s$b;`, `Lja/s$c;`, `Lja/s;.m`):** Stops spinning up `SimpleExoPlayer` / `Codec2Client` mid-drag, debounces idle autoplay by `140 ms`, defers mark-as-read `notifyItemChanged` rebinds until scroll hits idle, and reuses a thread-local scratch `int[]` buffer in `Lja/s;.m()`.
  * **Tuned feed & comment `RecyclerView`s (`Lja/s;.o`, `Lja/u;.onCreateView`, `Lja/d;.onCreateView`, `Lnc/b;.a`):** Raises `itemViewCacheSize` (`12` feed / `14` comments) and `RecycledViewPool` caps (`20` feed / `24` comments), enables item prefetch, sets `GAP_HANDLING_NONE` for 1-column `StaggeredGridLayoutManager`, disables `SimpleItemAnimator` change cross-fade animations, and pre-warms up to 4 submission `ViewHolder`s during idle frames.
  * **120 Hz refresh rate window hint (`BaseActivity.onResume`, `CommentActivity.onResume`):** Requests the display's highest native refresh rate mode at current resolution.
  * **Per-bind extension fast paths (`PostLayout.begin`, `MediaDownload.attach`):** Short-circuits `PostLayout.begin()` immediately in Classic UI and caches per-card view slots + last floppy tint/size in `MediaDownload`.

---

## [2.2.10](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.9...v2.2.10) (2026-12-30)

### Bug Fixes
* **Fixed accidental swipe-back when moving or resizing Comment PiP (`Media and tweaks`, `Modern UI`):**
  * Replaced the plain `FrameLayout` card container with `PipCardLayout`, calling `requestDisallowInterceptTouchEvent(true)` on `ACTION_DOWN` / `ACTION_POINTER_DOWN` / `ACTION_MOVE` (releasing on `ACTION_UP` / `ACTION_CANCEL`) so Joey's full-screen `SlidingSwipeBack` cannot steal rightward drags or corner resizes.
  * Returned `true` from `canScrollHorizontally` and `canScrollVertically` as defense-in-depth for `SwipeBack` and `CustomViewPager`.
  * Added Android 10+ (API 29+) `setSystemGestureExclusionRects` covering the mini-player (automatically splitting tall cards above `200dp` into top and bottom edge bands) and re-syncing on layout, size, visibility, drag-end, and resize-end so OS edge-back gestures don't trigger while grabbing corners near screen edges.

---

## [2.2.9](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.8...v2.2.9) (2026-12-30)

### Bug Fixes
* **Fixed Comment PiP not docking back / disappearing when scrolling back up (`Media and tweaks`, `Modern UI`):**
  * Replaced `ViewTreeObserver.OnScrollChangedListener` (which does not fire on `RecyclerView` child offsets) with native `RecyclerView.OnScrollListener` hooks on `Lnc/b$a;.onScrolled` and `Lnc/b$a;.onScrollStateChanged`, plus `Lx8/f0$b;.onViewAttachedToWindow` so scrolling back to the post header docks back immediately.
  * Stopped adjacent `CustomViewPager` comment pages (`N-1`, `N+1`) from overwriting the active `RecyclerView` reference by deriving each holder's owning `RecyclerView` from its parent hierarchy.
  * Lowered `DOCK_BACK_RATIO` from `0.60` to `0.45` and added top-of-list docking (`!canScrollVertically(-1)`) so tall portrait videos dock reliably at the top.
* **Fixed multiple videos playing audio simultaneously across feed, comment header, and PiP:**
  * Moved Comment PiP auto-minimize from `Lx8/f0;.o()` (also called on lifecycle/AutoPlayGuy pauses) to `Lx8/f0$b;.onViewDetachedFromWindow` (scroll detach only), and removed Comment PiP's protection exemption from `Lab/c;.y0` / `Lab/c;.onEvent(Lea/b2;)`.
  * Enforced global single-player audio at `Lab/c;.w1()` (`VideoPip.beforeExoPlayStart`) right before `SimpleExoPlayer.q(true)` so first-play videos also silence competing players, block background feed/offscreen starts, and dismiss any lingering floating mini-player.
  * Hooked `CommentActivity.onResume` (silence background feed players & clear paused flag), `CommentActivity$a;.onPageSelected` (dismiss PiP & stop offscreen pages on horizontal swipe), and `CommentActivity.onPause/onDestroy` (release all `CommentActivity`-owned players).
  * Fixed `CommentVideoPip.onExoStateChanged` so unrelated helpers never overwrite the active floating helper reference, and stopped `Lja/h;.onPause/onDestroyView` from locking `activityPaused = true` for the active `CommentActivity`.

---

## [2.2.8](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.7...v2.2.8) (2026-12-30)

### New Features
* **Corner-drag & pinch resizing for Comment PiP Mini-Player (`Media and tweaks`, `Modern UI`):**
  * Drag any of the 4 corners (`28dp` hit zones) of the floating comment mini-player to resize smoothly like YouTube's PiP window — locks the video's exact aspect ratio, pins the opposite corner, clamps safely inside viewport bounds, and scales up to `94%` width / `62%` height.
  * Also supports **2-finger pinch-to-resize** around the mini-player's center.
  * Shows a subtle L-shaped corner grip (`CornerGripView`) that automatically moves to the free inner corner facing the screen center, highlights the border with a light haptic tick while resizing, and persists your preferred size (`comment_pip_scale`) across sessions and Morphe Backup.

---

## [2.2.7](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.6...v2.2.7) (2026-12-30)

### Bug Fixes
* **Tap-to-Top & Tap-Again-to-Return (Bottom Navigation & Feed fixes):**
  * Fixed ProGuard-obfuscated `StaggeredGridLayoutManager` first-visible lookup (`B(int[])`) so Home/subreddit feeds save and restore your exact scroll position instead of returning `{0, 0}`.
  * Fixed ProGuard-obfuscated `DrawerLayout.LayoutParams.gravity` (`a`) and added horizontal viewport overlap checks so drawer and offscreen `ViewPager` lists never interfere.
  * Unwrapped `fa.b$d.c` before reading `fa.b.e` when closing the "Go to top" FAB menu.
  * Hardened `Toolbar` click attachment for Bottom Navigation (clickable toolbar + non-clickable title `TextView`) and restored `id/bottom_toolbar` translation on jump-to-top.
  * Added **active tab re-tap support** (`HomeActivity$h0.onTabReselected` & `BaseBBCActivity$a.onTabReselected`) so re-tapping the current bottom/top tab triggers two-way Tap-to-Top & Return.
* **Fixed black `PhotoViewer` Picture-in-Picture (PiP) window:**
  * Prevented competing players (`Lab/c;.y0` & `Lab/c;.onEvent(Lea/b2;)`) and background feed autoplay (`Lx8/f0;.m()`) from releasing or pausing an active PiP player.
  * Fixed obfuscated ExoPlayer/PlayerView API calls: `VideoSize` (`b`/`c`), `SimpleExoPlayer` (`x0`/`A0`/`q`), and `ZSimpleExoplayerView` (`v()` hideController), and hid `exo_shutter` while keeping the video surface visible during PiP.

### New Features
* **Comment Scroll Hovering Mini-Player (PiP) (`Media and tweaks`, `Modern UI`):**
  * When you open a video post and scroll down into the comments, the playing video automatically minimizes into a rounded, draggable floating PiP overlay with zero re-buffering (`TextureView` handoff via `Player.C`/`Player.K`).
  * Tap the mini-player to toggle **Back to post (`⤢`)**, **Close (`×`)**, **Play/Pause**, and **Mute/Unmute** controls (auto-hides after 2.5 s). Drag anywhere on screen; position persists across sessions.
  * Scrolls back up to dock seamlessly into the post header, and strictly tears down playback on close, swipe to another post, fragment pause/destroy, or `CommentActivity` pause/destroy.
  * Toggle under *Morphe Settings → Media → Comment scroll mini-player (PiP)* (default **ON**).

---

## [2.2.6](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.5...v2.2.6) (2026-12-30)

### Bug Fixes
* **Fix broken Morphe Android release bundle:** Rebuilt with `:patches:buildAndroid` so Android `classes.dex` is properly packaged into `patches-2.2.6.mpp` (the initial `v2.2.5` release was built with `:patches:build`, which omitted `classes.dex` and caused Morphe Manager to report a broken release). Also includes `patches-list.json` on the GitHub Release and ships all `v2.2.5` Apollo features cleanly:
  * **Tap-to-Top & Tap-Again-to-Return** (`Media and tweaks`, `Modern UI`)
  * **Collapse-to-Root & Draggable Floating Comment Jump Button** (`Media and tweaks`, `Modern UI`)
  * **Video Picture-in-Picture (PiP)** (`Media and tweaks`, `Modern UI`)

---

## [2.2.5](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.4...v2.2.5) (2026-12-30)

### New Features (Apollo for Reddit Pack)
* **Tap-to-Top & Tap-Again-to-Return (`Media and tweaks`, `Modern UI`):**
  * Tap the empty/title area of the toolbar or Joey's "Go to top" FAB to jump straight to the top of any feed, comment thread, profile, search, or inbox list — tap a second time to jump back to your exact previous scroll position and offset.
  * Automatically clears the saved return anchor on manual drag/fling scrolling away from the top, clamps safely if list items shrink, expands the `AppBarLayout` on scroll-to-top, and uses smooth scroll near the top / instant jump from deep lists.
  * Toggleable under *Morphe Settings → Navigation & Comments → Tap-to-top & return* (default **ON**).
* **Collapse-to-Root & Draggable Floating Comment Jump Button (`Media and tweaks`, `Modern UI`):**
  * **Collapse to root:** Adds a *"Collapse to root"* tile to the comment `⋮` overflow bottom sheet (for nested replies) and enables long-pressing the ancestor arrow icon to collapse the entire enclosing top-level thread, scrolling up to the collapsed root if it sits above the viewport.
  * **Draggable floating comment jump button:** A theme-aware circular chevron overlay in comments — tap to jump to the next top-level comment, long-press to jump to the previous top-level comment (or post top), and drag anywhere on screen to reposition (normalized coordinates persist across sessions and clear Joey's bottom `stream_container` navigator bar and gesture insets).
  * Toggleable under *Morphe Settings → Navigation & Comments → Collapse to root* and *Floating comment jump button* (both default **ON**).
* **Picture-in-Picture (PiP) for Video Posts (`Media and tweaks`, `Modern UI`):**
  * Adds `android:supportsPictureInPicture="true"` on `PhotoViewer`, a crisp top-right circular PiP button (Modern UI via `ViewerDock` and Classic Joey overlay), optional auto-enter on Home (with Android 12+ `setAutoEnterEnabled` / `setSeamlessResizeEnabled`), aspect-ratio clamping inside Android's safe `[0.42, 2.38]` bounds, and bitmap-rendered `RemoteAction` **Play/Pause** and **Mute/Unmute** controls.
  * Keeps ExoPlayer playing seamlessly through `onPause()` when entering/in PiP, cleanly hides all overlays/controllers, blocks `VideoScrubber` touches while in PiP, finishes superseded PiP windows, and strictly releases ExoPlayer on `onStop()` so dismissed PiP never leaks audio or battery.
  * Toggleable under *Morphe Settings → Media → Video Picture-in-Picture (PiP)* and *Auto-enter PiP on Home* (both default **ON**).
* **Zero background battery overhead:** All three features are 100% UI/event-driven with no background services, polling, or timers; all preferences live in `mighty_morphing` so Morphe Backup includes them automatically.

---

## [2.2.4](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.3...v2.2.4) (2026-12-30)

### New Features & Privacy
* **Hide logged-in username as `"anonymous"` throughout the app (`Media and tweaks`, `Modern UI`):**
  * Visually replaces your logged-in Reddit username with `anonymous` (preserving prefixes like `u/anonymous`, `/u/anonymous`, `/user/anonymous`, and `u_anonymous`) across the sidebar header & account switcher, post author lines, comment author lines, profile toolbar & header card, profile overview/comments (`u/...`), selftext post author pill, post `⋮` menu label, inbox `from:/to:` headers, mail notifications, user-tag editor dialog title, and Morphe Backup UI/default filename.
  * **Display-only & zero side effects:** Does **not** hook `Le9/c;.o()`. Authentication, OAuth tokens, API requests, SharedPreferences keys, subscriptions, click spans (tapping `anonymous` still opens your profile), `YOU` badges, and backup account matching continue using your real username underneath.
  * Uses cached volatile reads backed by `OnSharedPreferenceChangeListener` on `Authentication` and `mighty_morphing` (no reflection or disk I/O during feed/comment scrolling; guest/logged-out sessions are unaffected).
  * Toggleable under *Morphe Settings → Privacy, Links & User tags → Hide username as "anonymous"* (default **ON**, immediately updates the sidebar header without restart, backed up via Morphe Backup).

---

## [2.2.3](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.2...v2.2.3) (2026-12-30)

### New Features & Visual Polish
* **Remove Joey branding from share-as-image screenshots (`Media and tweaks`, `Modern UI`):**
  * Omits the `"Joey for Reddit"` logo/text footer (and its extra padding) from all Share-as-Image screenshots — posts, comments, comment + ancestors, and long-back screen captures — by skipping `Lab/e;.b` and `Lab/e;.a` inside `Lab/e;.f(View, boolean)`.
  * Preserves the solid theme card background fill (`eraseColor`) and skips the second full-size bitmap allocation, halving peak memory during screenshot export.
  * Toggleable under *Morphe Settings → Media → Remove share-as-image branding* (default **ON**, works in both Modern UI and Classic Joey, automatically included in Morphe Backup).

---

## [2.2.2](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.1...v2.2.2) (2026-12-30)

### New Features & Visual Polish
* **Battery-efficient inline `👶` new-account badge in comments & profiles (`Media and tweaks`, `Modern UI`):**
  * Replaces the colored `NEW · Xd` text pill with a clean inline baby face emoji (`👶`) next to Reddit accounts under 30 days old (profile subtitle shows `👶 <age detail>` without a pill box; RES custom user tags remain colored pills).
  * Automatically detects new accounts in comment threads using Joey's dormant built-in bulk OAuth endpoint (`GET /api/user_data_by_account_ids`, up to 100 unseen authors per request) with a **monotonic top-2 `> 60d` `t2_` base36 ID cutoff** persisted in `SharedPreferences("mighty_morphing")` under `"morphe_user_age_cutoff"`. Older established accounts below the cutoff are skipped locally in nanoseconds with zero network calls.
  * Caches up to 2,048 entries in memory (512 persisted on disk) using a **30-day TTL** for established `≥ 30d` accounts and a **7-day TTL** for `< 30d` accounts, guards against screen-off requests, updates visible comment headers live when lookups finish, and adds `userBadgesHooksPatch` as a dependency of `Modern UI` so the badge works even if `Media and tweaks` is unchecked.
  * Built cleanly on top of `v2.2.1` (`f55c99e`) — does **not** re-introduce any `v2.2.0` animations or extra battery patches.

---

## [2.2.1](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.0...v2.2.1) (2026-12-29)

### Reverted
* **Rolled back `v2.2.0` (`dfecc3d`) to `v2.1.0` (`30810e8`):** Cleanly reverts the combined `v2.2.0` release, removing the `v2.2.0` battery/startup changes (`BatteryStartupPatch`, `MutedFeedAudio`, `FeedBitmapOptimizer`, expanded `BatteryCleanup` pool eviction), smooth animations (`ScrollAnimations`, `MediaMotion`, `MicroAnimations`), and inline `👶` new-account badge update. All features and fixes through `v2.1.0` (including the `NEW · Xd` new-account badge and RES-style user tags) are preserved.

---

## [2.2.0](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.1.0...v2.2.0) (2026-12-29)

### Battery & Startup Efficiency
* **Disable remaining zombie SDK components (`Battery efficiency`):** Sets `android:enabled="false"` on residual AdMob/Meta/AppLovin init providers (`MobileAdsInitProvider`, `AudienceNetworkContentProvider`, `AppLovinInitProvider`) and zombie services (`AppKilledService`, `FullscreenAdService`, `TransportBackendDiscovery`). Leaves `FirebaseInitProvider` and `ComponentDiscoveryService` enabled to preserve Remote Config defaults and Crashlytics safety.
* **Skip idle boot/resume WorkManager spin-up (`Battery efficiency`):** Gates `BootBroadCastReceiver.c()` so Mail and Track WorkManager schedulers are skipped on boot and `MyApplication.onActivityResumed()` when mail checks and tracked posts are both inactive (fails open on error).
* **Evict all idle OkHttp pools on background (`Battery efficiency`):** Extends `BatteryCleanup.onHomeStopped` to evict idle connections across Joey's main client (`zd.r1.a`), JRAW's separate OkHttp pool (`e9.c.o -> k -> a`), and `YouTubePlayer.sYtOkHttpClient` with pool-identity deduplication and cached reflection handles.
* **Skip muted feed audio (`Battery efficiency`, opt-in, default OFF):** Toggle under *Morphe Settings → Battery* disables ExoPlayer audio track selection on muted inline feed videos (scoped strictly to feed activities; immediately re-enables audio before unmuting).
* **16-bit feed thumbnails (`Battery efficiency`, opt-in, default OFF):** Toggle under *Morphe Settings → Battery* decodes opaque JPEG feed thumbnails (≤ 1600 px, non-fullscreen) in `RGB_565` to cut bitmap memory in half while enforcing `ARGB_8888` on PNG/WebP/GIF/oversized images and fullscreen viewers.

### Visual Polish & Badges
* **Inline `👶` new-account badge (`Media and tweaks`):** Replaces the colored `NEW · Xd` text pill with a clean inline baby face emoji (`👶`) next to Reddit accounts under 30 days old (profile subtitle and tag editor show `👶 <age detail>` without a pill box; RES custom user tags remain colored pills).

### Smooth Animations (*Morphe Settings → Animations*, default ON)
All animations run on GPU/RenderThread properties with zero polling loops, respect `ANIMATOR_DURATION_SCALE > 0` and Power Save mode, and clean up immediately on detach.
* **Elastic stretch overscroll:** Rubber-band vertical `scaleY` stretch at `RecyclerView` edges replacing the legacy semicircular glow (suppresses Android 12+ double-stretch).
* **Photo zoom-from-thumbnail:** Smooth shared-element zoom entrance/exit from the tapped thumbnail in `PhotoViewer` and `BaseAlbumActivity` (skipped automatically for videos to avoid `TextureView` flicker).
* **Spring swipe-to-dismiss:** Velocity-preserving damped harmonic spring snap-back and dismiss with progressive shrinking (`1.0 → 0.88`) and rounded corners (`0 → 24 dp`) in `ViewerDock`.
* **Rolling vote counter:** Odometer-style rolling score transition triggered only on user post/comment upvote and downvote clicks (never on `RecyclerView` bind/scroll).
* **Smooth comment collapse:** Caps Joey's comment `ItemAnimator` durations to ≤ 160 ms for crisp, responsive thread collapse and expand transitions.
* **Spring dialogs & jump FABs:** Tactile spring entrance animations for `MorpheDialog` popups and directional tap pulses on comment jump, navigator, and reply FABs.
* **Shimmer loading placeholders:** Subtle `LinearGradient` shimmer on network image misses (capped at 6 repeats, skipped on cache hits, tiny icons, and fullscreen viewers).

---

## [2.1.0](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.0.0...v2.1.0) (2026-12-29)

### New Features
* **SponsorBlock auto-skip (`YouTube native player`):** Automatically skips sponsored segments, self-promotions, interaction reminders, and optional intros/outros in Joey's native YouTube ExoPlayer using privacy-preserving 4-char SHA-256 prefix lookups (`sponsor.ajay.app`), overlapping segment merging, 64-entry LRU + 404 negative caching, and zero custom polling timers. Toggle and pick categories under *Morphe Settings → YouTube player*.
* **Horizontal video & GIF scrubbing (`Media and tweaks`):** Drag horizontally anywhere across videos and animated GIFs in `PhotoViewer` to seek smoothly with an adaptive drag span (15 s–90 s), translucent time/delta pill, 28 dp Predictive Back edge guard, 1.4× horizontal lock (preserving vertical swipe-to-dismiss), and automatic pause/restore. Toggle *Swipe to scrub video* under *Morphe Settings → Media*.
* **Fast multi-thread video downloads (`Media and tweaks`):** Accelerates direct video downloads in `DownloadService` (and Reddit video/audio tracks) with parallel HTTP/1.1 `Range` chunking writing directly to file offsets via `FileChannel`, reusing the existing *Multi-thread image download* thread count (`YouTube` downloads capped at 4 threads). Includes notification Cancel handling, HTTP 429/non-Range single-stream fallback, and atomic `.fvpart` writes. Toggle *Fast multi-thread video downloads* under *Morphe Settings → Media*.
* **Album "Download all" (`Media and tweaks`):** Batch-downloads full-resolution Reddit, Imgur, and Vgy albums via the menu item or a floating **Download all (N)** pill with progress notifications, duplicate-run guard, optional confirmation dialog, and sanitized per-album subfolders (`MediaStore` / SAF). Toggle and configure under *Morphe Settings → Media*.
* **RES-style user tags & new-account badges (`Media and tweaks`):** Color-coded user tags (10 colors + optional note) shown as crisp pills across posts, comments, and profiles, with a tag manager in *Morphe Settings → Links & User tags* (automatically persisted and backed up via `MorpheBackup`). Also adds Apollo-style `NEW · Xd` badges for accounts under 30 days old using JRAW's already-loaded profile account first (single delayed on-demand fallback on profiles only, zero feed/comment network fetches).

### Bug Fixes & Link Hygiene
* **Sanitize share & copy links:** Strips tracking query parameters (`utm_*`, `si`, `fbclid`, `gclid`, `igsh`, `share_id`, `ref*`, `rdt*`, etc.) from shared and copied URLs while preserving functional parameters (`v`, `t`, `start`, `context`, `sort`, `q`, `#fragment`). Toggle *Sanitize share links* under *Morphe Settings → Links & User tags*.
* **Escaped URLs & Markdown/HTML cleanup:** Repairs bogus backslash escapes (`\_`, `\-`, `\.`, `\[`, `\]`), bare `r/sub` / `u/user` hrefs, and escaped subreddit/user Markdown links in `HtmlDispaly` while leaving code blocks and `<pre>`/`<code>` untouched.
* **Working `r/random` & `r/randnsfw`:** Replaces Joey's broken random subreddit endpoints with 30-minute cached, shuffled OAuth pools (screen-off/locked guard, no immediate back-to-back repeats).
* **Streamable preview fix (`Inline comment media`):** Prepends `https:` to protocol-relative (`//...`) Streamable thumbnail URLs so previews load cleanly.

---

## [2.0.0](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.34...v2.0.0) (2026-12-29)

First public launch of **Joey Extended Patches** — rebranded from the personal fork of **Mighty Morphing** (by ZoomSass), with complete release history, updated tooling, and new artwork.

### Branding & Public Release
* **Rebranded to Joey Extended Patches:** Updated Morphe bundle metadata (`patches/build.gradle.kts`), Gradle project name (`settings.gradle.kts`), in-app Problem Report strings/links, GitHub issue template, `README.md`, and `banner.png` / `patches-bundle.png` artwork.
* **Author & Credits:** Author set to **Hikandy** with full attribution to **ZoomSass** ([Mighty Morphing](https://github.com/ZoomSass/Mighty-Morphing)) and upstream GPLv3 license / Morphe `NOTICE` compliance.
* **Safe Upgrade Path:** Internal package IDs (`app.mightymorphing`), `SharedPreferences` keys, theme export format, and all 21 patch names remain unchanged so existing installs keep every setting, theme, backup, and patch selection intact.
* **Complete Changelog & Tooling:** Backfilled every version from `v1.7.1` through `v1.8.34` in `CHANGELOG.md`; updated `PatchListGenerator.kt` to always read the newest `.mpp` artifact; added `YouTube native player` and `API usage badge` to `ProblemReport.java`.

### Highlights Since Mighty Morphing v1.7.0
* **YouTube native ExoPlayer patch:** Plays YouTube links directly in Joey's native player (adaptive DASH up to 4K, timestamp auto-seek, inline feed autoplay, position sync, hold-to-preview Media Peek, native downloads with muxed audio, 50 MB LRU cache, and age-restricted external fallback).
* **Faster Image Loading:** Replaced UIL's legacy `HttpURLConnection` fetcher with OkHttp3 HTTP/2 + smart multi-threaded HTTP `Range` chunk downloading (Off / 2 / 4 / 8 / 16 threads for ≥ 1 MB images).
* **Media Metadata Badge & Details Sheet:** Translucent viewer pill + tappable details sheet on photos, videos, and GIFs (resolution, megapixels/aspect ratio, duration, exact or estimated size, codec/stream type, frame rate, audio stream, transfer telemetry, URL copy, lazy EXIF).
* **Album & Photo Upgrades:** Horizontal album viewer with vertical swipe-to-dismiss, edge-handoff panning, fullscreen grid, rounded expandable captions, Telephoto/Sync-style Super Zoom (20×+), and native Imgur album/gallery viewing.
* **Media Uploads:** Restored video/GIF uploads in posts and comments with streaming S3 uploads, optional body text on media posts, and *Post as GIF (no sound)* toggle.
* **Smooth Navigation & Comment Memory:** Android 13–16 Predictive Back, eliminated blank/white/Post #0 flashes on post open, instant scroll-position restoration, 8-post LRU comment tree cache, and 50-post scroll-position memory.
* **Sidebar, Search & Feeds:** Live Reddit API usage pill next to username, subscriber count in Join button (dead `0 online` hidden), working Trending feed (`/r/popular/rising`), 25/page paginated subreddit search with **Load 25 more**, and hide-read auto-pagination.
* **Extensive Battery & CPU Efficiency:** Expanded `Battery efficiency` patch to stop DataTransport/Crashlytics/Analytics/Billing/Ad SDK wakeups, gate WorkManager jobs, pause feed video on background/lock across all feeds, eliminate polling loops, and cache hot reflection handles.

---

## [1.8.34](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.33...v1.8.34) (2026-12-29)

### New Features
* **Video & GIF metadata badge + details sheet:** Extends the translucent viewer pill and full details sheet to ExoPlayer videos/looping GIFs and raw animated GIFs in `PhotoViewer` / `BaseAlbumActivity` (resolution, aspect ratio, duration, frame rate, video codec/bitrate, audio stream details or muted status, exact or bitrate-estimated file size, stream/container type, source/URL + Copy URL). Renamed toggle to *Media info badge* in *Morphe Settings → Media*.
* **Paginated subreddit search (25 at a time):** Limits sidebar subreddit search to 25 results per page and adds a bold **Load 25 more** row at the bottom of the list that loads the next page on demand with loading/retry states, deduplication against subscribed rows, and recycled-holder listener restoration.

## [1.8.33](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.32...v1.8.33) (2026-12-29)

### New Features
* **Image metadata badge & details sheet:** Shows a compact translucent pill (`3840×2160 · 2.41 MB · PNG ⓘ`) on both single photos and album pages, fading cleanly with viewer controls and respecting *Hide controls on open*.
* Tap the badge to open **Image details**: resolution, megapixels, aspect ratio, exact file size, magic-byte format detection, download telemetry (`HTTP/2`, chunk count, speed, or `Disk cache`), source host/filename & URL (with **Copy URL**), and lazy **EXIF** metadata when present.
* Toggleable under *Morphe Settings → Media → Image info badge* (enabled by default).

## [1.8.32](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.31...v1.8.32) (2026-12-29)

### Performance & Battery
* **OkHttp3 HTTP/2 image loader:** Replaced Universal Image Loader's legacy `HttpURLConnection` fetcher with an OkHttp3 client supporting HTTP/2 multiplexing and keep-alive connection pooling.
* **Thread priority lift:** Raised UIL's image loader thread priority from `1` (`Thread.MIN_PRIORITY`) to `4` so scrolling no longer starves image loads.
* **Smart multi-threaded HTTP `Range` chunk downloading:** Splits images **≥ 1 MB** into parallel HTTP/1.1 connections when `Accept-Ranges: bytes` is advertised (zero extra overhead for smaller images).
* Added **Multi-thread image download** selector in *Morphe Settings → Media*: **Off / 2 / 4 (default) / 8 / 16 threads**.
* Includes 302 final-URL targeting, `429`/truncation retries (switching to HTTP/2 on `429`), automatic blocklisting for servers ignoring `Range`, safe cancellation/temp-file cleanup, and idle socket eviction when Joey is backgrounded.

## [1.8.31](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.30...v1.8.31) (2026-12-29)

### Bug Fixes
* **Eliminated brief Post #0 flash when opening a post:** Synchronously populates `CommentActivity`'s post-pager list in `Loa/e;.R()` when feed items are already in memory, so `ViewPager.setCurrentItem(w1)` selects the tapped post immediately instead of dropping `w1`, briefly rendering Post #0, and jumping. Also avoids wasting a comments request and layout pass on Post #0.

## [1.8.30](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.29...v1.8.30) (2026-12-29)

### Bug Fixes
* **Eliminated blank black page when opening posts:** Synchronously attaches the opened post's comment fragments (`Loa/g;.d0` when visible and `CommentActivity.B3` for direct opens) using safe `commitNowAllowingStateLoss()` fallback so Frame 1 renders real content instead of an empty container.
* **Immediate Frame 1 comment/post rendering:** Runs `Lja/h;.j1(true)` immediately for the active visible post (skipping Joey's hardcoded 250 ms post-open delay) and bypasses `CommentDefer` only for the active visible post, keeping offscreen neighbor posts lazy and async.

## [1.8.29](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.28...v1.8.29) (2026-12-29)

### Bug Fixes
* **Smooth native activity transitions & Predictive Back:** Replaced Joey's legacy `overridePendingTransition` calls on opaque screens (`SlidingBaseActivity`, `PhotoViewer`, `BaseAlbumActivity`, `GallaryActivity`, `QAActivity`) so Android's native open/close and Predictive Back Shell animations run cleanly.
* **Eliminated dark-mode white window flash:** Added day/night `morphe_window_bg` defaults to `baseThemeLight`, added `baseThemeLight.Media` with a black backdrop for media viewers, and applied each activity's theme canvas color on creation.
* **Fixed swipe-back / viewer translucency leaks:** Deferred transparent window background wipes until a drag actually begins, guarded `Lv9/l;.b` against zero-offset drags, and restored opaque window state when a swipe drag is cancelled (`Lv9/l;.c`, `PhotoViewer.D`, `ViewerDock.park`).

## [1.8.28](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.27...v1.8.28) (2026-12-29)

### New Features
* **Multi-post comment memory:** Expanded Joey's comment cache from **1 post** to an **8-post LRU tree cache** (instant reopen with zero extra API calls), trimmed automatically under OS memory pressure (`onTrimMemory`). Added a lightweight **50-post in-memory scroll-position fallback map** (~3 KB) so older evicted posts still jump back to your saved comment position once reloaded.

## [1.8.27](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.26...v1.8.27) (2026-12-29)

### Bug Fixes
* **Instant comment scroll position restore:** Reopening a post with a remembered comment position now restores the scroll position synchronously right after `setAdapter(...)`, eliminating the 1-frame flash/jump from the top of the post before snapping down to the saved comment.

## [1.8.26](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.25...v1.8.26) (2026-12-29)

### Bug Fixes
* **Predictive Back cross-activity animations:** Set `android:windowIsTranslucent="false"` on Joey's `baseThemeLight` style so child activities launch opaque and trigger Android's predictive back animations across posts, subreddits, profiles, settings, search, and media. Kept `OpenInApp`, `SentinalActivity`, `ExitActivity`, and `AlbumLoadingActivity` on `@style/baseThemeLight.Transparent`, and preserved dynamic `setTranslucent(true)` for swipe-to-dismiss gestures.

## [1.8.25](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.24...v1.8.25) (2026-12-29)

### New Features
* **Predictive Back Navigation (Android 13–16):** Enabled `android:enableOnBackInvokedCallback="true"` with an event-driven `OnBackInvokedCallback` bridge. Works across posts, subreddits, profiles, settings, search, and media while preserving drawers, profile search, Morphe Settings, and draft discard dialogs.

## [1.8.24](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.23...v1.8.24) (2026-12-29)

### Bug Fixes
* **Working Trending tab in right sidebar (`All` / `Frontpage` / `Popular`):** Replaced Joey's shut-down `/api/trending_searches_v1` and `r/trendingsubreddits` endpoints with Reddit's working OAuth `/r/popular/rising` feed (`/r/popular/top?t=hour` fallback), with a 15-minute in-memory cache, 15-second pull-to-refresh cooldown, and screen-off/locked guard.

## [1.8.23](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.22...v1.8.23) (2026-12-29)

### Performance & Battery
* **Zero API-usage UI wakeups while drawer is closed:** `ApiUsage` tracks `MyDrawerLayout` visibility and skips UI runnables, `getIdentifier` lookups, and pill redraws while the left drawer is closed.
* **Removed `CommentDefer` polling loop:** Replaced the repeating 1.5s `postDelayed` loop on off-screen `ViewPager` neighbor fragments with event-driven attach/layout listeners, cached reflection, and a single-shot safety check.
* **Micro-optimizations across `SubredditJoinStats`, `ModernUi`, and `Sidebar`:** Deduplicated back-to-back `record()` calls, added O(1) chip-tag fast path, cached Material `Chip` reflection methods, skipped unchanged `ColorStateList` allocations, and throttled mid-scroll `Sidebar` deferrals to 64 ms.

### Bug Fixes
* **Hide dead `0 online` labels:** Community Info drawer and subreddit listings now hide the dead `0 online` counter (Reddit no longer returns live online counts via OAuth) while keeping subscriber counts in the Join button.

## [1.8.22](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.21...v1.8.22) (2026-12-29)

### New Features
* **Subscriber & active counts in Join button:** The Join / Joined chip on subreddit pages and tabs displays subscriber and online counts (e.g., `Join · 2.6M`) in both Modern UI and Classic Joey, reusing Joey's already-fetched metadata with zero extra API calls.

## [1.8.21](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.20...v1.8.21) (2026-12-28)

### Performance & Battery
* **All feed screens pause/release video immediately:** Extended `BatteryCleanup` and `YouTubePlayer` pause/stop/resume hooks to `SubredditActivity`, `SearchActivity`, `UserProfileActivity`, and `MultiredditActivity` via `BaseActivity`.
* **Cancel pending YouTube autoplay on pause:** Backgrounding or locking cancels queued feed autoplay debounce runnables and blocks in-flight extractions if the screen locked mid-request.
* **Prefetch respects Battery Saver & metered data:** Speculative next-card YouTube metadata prefetch skips during Battery Saver, screen-off/locked, or metered cellular connections.
* **Cleanup & reflection caching:** Removed `Sidebar.diagnoseDrawer`'s delayed dumps, bounded `Undelete`'s cache to 128 LRU entries, cached hot reflection handles across extension classes, and reused scratch `RectF`/`int[]` buffers in `AlbumChrome`.

## [1.8.20](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.19...v1.8.20) (2026-12-28)

### New Features
* **Live Reddit API usage pill:** Shows your current 10-minute rolling window usage (`used/limit`, e.g. `42/1000`) next to your username in the left sidebar header, turning amber at 70%+ and red at 90%+ or 429. Tap for a full breakdown. Zero extra requests or timers. Toggle **API usage badge** in *Morphe Settings → API usage*.

## [1.8.19](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.18...v1.8.19) (2026-12-28)

### New Features
* **Expanded subreddit search results:** Sidebar subreddit search queries paginated `GET /subreddits/search?limit=100` (up to ~250 results across 3 pages) instead of Reddit's small 5–10 result autocomplete cap, with a single-word prefix fallback and NSFW preference support. *(Later refined to 25/page + "Load 25 more" in `v1.8.34`.)*

### Bug Fixes
* **Reverted to Arctic Shift:** Restored the original inline Arctic Shift restore button (undoing the Reveddit browser link from `v1.8.18`).

## [1.8.18](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.17...v1.8.18) (2026-12-28)

### New Features
* **Replaced Arctic Shift with Reveddit:** Temporarily replaced the inline Arctic Shift button with a direct `reveddit.com` browser link while Arctic Shift's API was offline. *(Reverted in `v1.8.19`.)*

## [1.8.17](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.16...v1.8.17) (2026-12-28)

### New Features
* **Native Imgur album & gallery viewer:** Imgur `/a/`, `/gallery/`, `/t/`, `/r/`, and multi-image links open inside Joey's `IAActivity` viewer instead of bouncing to the browser.
* **Modern Imgur SEO slugs & live API:** Fixed album ID extraction for slug URLs like `/gallery/title-ID` and replaced Joey's defunct endpoint with Imgur's live `post/v1` + `v3` APIs (images, GIFs, and MP4 videos). Toggle **Imgur albums in viewer** in *Morphe Settings → Media*.

## [1.8.16](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.15...v1.8.16) (2026-12-28)

### Bug Fixes
* **Horizontal album swipe-right dismiss:** Disabled Joey's `SlidingBaseActivity` swipe-back gesture when horizontal albums are active so swiping right navigates to the previous image (or pans a zoomed image) instead of dismissing the album. Vertical swipe-to-dismiss and Back still close albums.

## [1.8.15](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.14...v1.8.15) (2026-12-28)

### New Features
* **Horizontal album viewer:** Albums (`RedditGalleryActivity`, `IAActivity`, `VgyAlbumActivity`) swipe horizontally with a 12dp page gap and zoomed-image edge handoff (`GallaryActivity` and `QAActivity` stay vertical). Toggle **Horizontal albums** in *Morphe Settings → Media*.
* **Vertical swipe-to-dismiss:** Dragging up or down closes horizontal albums (blocked while zoomed in or touching chrome).
* **Grid & captions polish:** Tapping the `1 of N` counter pill opens the fullscreen grid overview, page changes sync the thumbnail strip immediately, and expanded captions use a rounded dark card.
* **Super zoom (albums & single photos):** Raises `SubsamplingScaleImageView` tile sharpness up to native DPI (max 480 DPI vs Joey's 160 DPI), unlocks 20×+ zoom (capped at 64×), sets 3× double-tap zoom (250 ms), and enables one-handed quick scale. Toggle **Super zoom** in *Morphe Settings → Media*.

## [1.8.14](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.13...v1.8.14) (2026-12-28)

### Performance & Battery
* **Skip primary YouTube range probe:** `ANDROID_VR` direct streams start immediately without a throwaway probe (~250–500 ms faster), with automatic single-retry fallback in `ab.c.c0(PlaybackException)`.
* **Faster ExoPlayer start buffer:** Lowered `DefaultLoadControl` `bufferForPlaybackMs` from 1500 ms to 500 ms and `bufferForPlaybackAfterRebufferMs` from 2500 ms to 2000 ms (keeping 5 s min / 15 s max).
* **Warm OkHttp HTTP/2 extraction:** InnerTube requests reuse Joey's `OkHttpClient` (`zd.r1.k()`) connection pool.
* **Faster feed debounce:** Reduced uncached YouTube feed settle debounce from 180 ms to 100 ms (cached: 40 ms to 30 ms).
* **Metadata prefetch:** Pre-fetches InnerTube JSON metadata (0 video bytes) for up to 1 adjacent visible YouTube card.
* **50 MB LRU disk cache:** Non-HLS YouTube streams cache via ExoPlayer's `SimpleCache` (`morphe_yt_exo`) for instant feed-to-fullscreen and scroll-back replay.

## [1.8.13](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.12...v1.8.13) (2026-12-28)

### Bug Fixes
* **Smart centered-card feed autoplay:** In single-column feeds, autoplay selects the substantially visible playable video closest to vertical screen center instead of stopping on a short non-video post above it.
* **Faster, non-cancelling YouTube feed loading:** Repeated autoplay ticks for the same card/URL no longer cancel an active debounce or in-flight extraction; reduced settle debounce from 400 ms to 180 ms (cached: 80 ms to 40 ms).
* **Quicker transient retry & worker headroom:** Transient YouTube extraction failures cool down for 20 s instead of 5 min, and the extraction pool scaled to 3 idle-timeout threads.
* **Autoplay on feed resume & register fix:** Returning to the feed re-triggers autoplay for the centered playable card after 150 ms, and avoided clobbering `v0` in `Lx8/f0;.m()` for non-YouTube videos.

## [1.8.12](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.11...v1.8.12) (2026-12-27)

### Bug Fixes
* **Fix Morphe patch loading:** Rebuilt release with `:patches:buildAndroid` (`classes.dex` included) and regenerated `patches-list.json` so Morphe loads the `v1.8.11` upload features cleanly.

## [1.8.11](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.10...v1.8.11) (2026-12-27)

### New Features
* **Video & GIF uploads restored:** Re-enabled the native `video/*` and `image/gif` file picker in both posts and comments/text-posts.
* **Streaming post media uploads:** Added `PostUpload` for direct streaming S3 uploads (32 KB buffer, 120s timeout, cancel support, magic-byte MIME detection including `.mov`/`video/quicktime`, and JPEG poster thumbnails).
* **Body text on media posts:** Added an optional multi-line body text field and a **Post as GIF (no sound)** toggle on the Submit Media tab, wired into `/api/submit` with draft-discard protection on Back.
* **Comment/text-post improvements:** `EditorUpload` streams `.mp4`/`.mov` video uploads and converts inline `reddit-media:` markers in self posts to `richtext_json`.

## [1.8.10](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.9...v1.8.10) (2026-12-25)

### New Features
* **Hold-to-preview (Media Peek) for YouTube posts:** Long-pressing a YouTube post thumbnail or card image plays the video directly inside Joey's Media Peek overlay via ExoPlayer, matching regular videos.
* **Lifecycle & fallback guards:** Releasing mid-extraction cancels cleanly without leaking a player; failures fall back to the static thumbnail instead of launching an external app.

## [1.8.9](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.8...v1.8.9) (2026-12-25)

### Bug Fixes
* **Age-restricted YouTube links:** Detects 18+ age-gate responses without poisoning the `ANDROID_VR` bot-check cooldown, skips redundant unauthenticated retries, and opens fallback links externally in YouTube/browser (`ACTION_VIEW`) with a toast instead of Joey's broken `YtActivity` WebView embed.

## [1.8.8](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.7...v1.8.8) (2026-12-25)

### Bug Fixes
* **Fix blank feed after "Temporary hide read" / "Hide read":** When hiding read posts clears all (or ≤ 3) loaded posts in a subreddit, multireddit, OC, or search feed, `HideReadPagination` resets the adapter cleanly, automatically loads the next page, or displays the empty-state view when no more pages exist.

## [1.8.7](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.6...v1.8.7) (2026-12-24)

### Performance & Battery
* **R1 — Stop `DataTransport` & `FirebaseCrashlytics` wakeups:** No-ops `JobInfoScheduler.b(...)`, forces `DataCollectionArbiter` off, and disables crashlytics/analytics/ad/transport receivers and services in `AndroidManifest.xml`.
* **R2 — Tame WorkManager polling:** Enforces `batteryNotLow=true` on `MailSchedulerWorker` and `TrackSchedulerWorker`, skips/cancels `TrackSchedulerWorker` when 0 posts are tracked, and reschedules dynamically.
* **R3 — Coalesce duplicate YouTube extractions:** Deduplicates concurrent in-flight `YouTubePlayer.getOrExtract` calls per `videoId@maxHeight`.
* **R4 — Pause feed video on screen-off/background:** Hooks `HomeActivity` lifecycle and `BaseActivity.onWindowFocusChanged` to immediately pause/release feed ExoPlayer instances while paused or locked.
* **R5 — Cut 60–120 Hz `OnPreDrawListener` work:** Fast-paths `ViewerDock.adopt()`, disarms `ModernUi`'s `BannerWatcher` once settled/off-screen, and fast-paths `AlbumChrome.update()`.
* **R6 — Bounded thread pool:** Replaces `Executors.newCachedThreadPool()` in `Undelete.java` with `CommentMedia.idlePool(2)`.

## [1.8.6](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.5...v1.8.6) (2026-12-24)

### Bug Fixes
* **YouTube URL parsing & backstop hook:** Handles Reddit Markdown backslash-escaped IDs (`\_` / `%5C_`), HTML `&amp;` entities, `attribution_link?u=...` wrappers, illegal `URI` characters, `www.m.`/`gaming.` subdomains, `/vi/`, `?vi=`, `/u/<user>/`, `youtu.be/watch?v=...`, and scheme-less links. Adds a backstop hook on `fb.a.I` (the sole `YtActivity` launcher) with bypass tracking to prevent loops.

## [1.8.5](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.4...v1.8.5) (2026-12-24)

### New Features
* **YouTube native downloads:** Tapping the download icon on a YouTube video (in fullscreen `PhotoViewer` or on feed post cards) downloads video + audio using chunked HTTP range requests, muxes adaptive tracks locally with zero re-encoding (`MediaExtractor`/`MediaMuxer`), and saves to Joey's download folder (with `MediaStore` fallback, custom filenames, progress notifications, and stale temp cleanup).

## [1.8.4](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.3...v1.8.4) (2026-12-24)

### Bug Fixes
* **YouTube adaptive playback via `DashMediaSource`:** Builds an in-memory DASH MPD from YouTube's `initRange`/`indexRange`/`approxDurationMs`, fixing video freezing while audio continues after seeking/syncing between feed and fullscreen.
* Prefers MP4 AAC (`mp4a`) over WebM Opus in the 96–192 kbps range and adds a 5-minute negative cache for unplayable/geo-blocked YouTube videos.

## [1.8.3](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.2...v1.8.3) (2026-12-24)

### Bug Fixes
* **Sync YouTube playback position:** Uses a deterministic per-video synthetic URI (`https://morphe-yt.invalid/<videoId>.mp4`) so Joey's built-in playback position cache (`Lab/i`) syncs progress seamlessly between inline feed autoplay and fullscreen `PhotoViewer`.

## [1.8.2](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.1...v1.8.2) (2026-12-24)

### New Features
* **Inline YouTube feed autoplay:** Autoplays YouTube posts directly inside Joey's feed via `ZSimpleExoplayerView` + hardware-decoded ExoPlayer, respecting Joey's autoplay (Always / Wi-Fi only / Off) and mute settings with a scroll-settle debounce and safe cancellation. Toggle under *Morphe Settings → YouTube player → Autoplay YouTube in feed*.

## [1.8.1](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.0...v1.8.1) (2026-12-24)

### Bug Fixes
* **YouTube stream probing & PoToken headers:** Replaced HTTP `HEAD` probing with HTTP `GET` `Range: bytes=0-1023`, added `ANDROID` (`20.10.38`) + `visitorData`-bound `PotHelper` PoToken extraction with client headers, added a 10-minute cooldown when `ANDROID_VR` hits `LOGIN_REQUIRED`, and added mid-audio `Range` verification to prevent Error 153 fallbacks.

## [1.8.0](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.7.2...v1.8.0) (2026-12-24)

### New Features
* **New Patch — YouTube native player:** Intercepts YouTube links from posts and comments (`watch?v=`, `youtu.be/`, `/shorts/`, `/embed/`, `/live/`, `m.youtube.com`, `music.youtube.com`) and plays them inside Joey's native `PhotoViewer` using hardware-decoded adaptive video + audio, HLS, or progressive MP4.
* **Preferred quality & auto-seek:** Defaults to **720p** (configurable: `360p`, `480p`, `720p`, `1080p`, `1440p`, `Max`) and automatically seeks to `?t=` / `&start=` / `#t=` timestamps.
* **InnerTube + PotHelper fallback:** Uses `ANDROID_VR` direct streams with offline `app.morphe.pot.helper` (or Morphe MicroG) PoToken fallback, `IOS` / `TVHTML5_SIMPLY_EMBEDDED_PLAYER` fallbacks, and automatic fallback to Joey's normal handler on failure.

## [1.7.2](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.7.1...v1.7.2) (2026-12-18)

### Bug Fixes
* **Exact inline media aspect ratio on initial load:** Fixed inline GIFs and pictures in comments and post previews with unknown HTML dimensions stretching vertically into a square placeholder until drag-resized.
* **Dimension cache & relayout:** Cached decoded dimensions per URL (`KNOWN_SIZES` bounded LRU) to prevent layout jumps on rebind, fixed unloaded comment video decode height, and preserved per-tile aspect ratios in multi-image galleries.

## [1.7.1](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.7.0...v1.7.1) (2026-12-02)

### New Features
* **Fork patches added:** `Battery efficiency`, `Auto load sidebar` (with 350 ms settle debounce and account-scoped cache), `More link previews`, `Reply auto open keyboard` (with reply card expand keyboard fix), and `Download GIFs as .gif`.
* **Upstream Sync (`v1.7.0`):** Merged `Comment loading fixes`, `Media and tweaks`, Fonts window with `.ttf`/`.otf` import, left-side thumbnails, video/GIF Back button, Modern UI bottom toolbar fix, midnight rollover fix for seasonal banners, and redesigned Problem Report.

### Performance & Battery
* **Initial `Battery efficiency` patch:** Blocks residual ad SDKs (AppLovin, Meta Audience Network, AdMob), Firebase/GMS analytics, DataTransport, Remote Config listeners/fetches, Crashlytics logging, Play Billing reconnects/pause checks, PiracyChecker, and Gfycat SDK; caps ExoPlayer feed video buffer (5 s min / 15 s max); unbinds `:filedownloader` when idle; adds `IdleThreadPool`, GIF 2× decode cap, cached hot `MorpheSettings` flags, reused draw objects, offscreen banner fast-exit, and `ViewerDock` per-frame caching.

### Bug Fixes
* Fixed inline comment GIF autoplay freeze when scrolling comments (`CommentGifWatcher`).
* Fixed `Auto load sidebar` `ExternalLabel` crash.

---

## Upstream History — Mighty Morphing (by ZoomSass)

## [1.7.0](https://github.com/ZoomSass/Mighty-Morphing/compare/v1.6.1...v1.7.0) (2026-12-01)

### 🐛 Bug Fixes

* Modern UI keeps Joey's bottom toolbar when it's turned on. ([d4d5a4e](https://github.com/ZoomSass/Mighty-Morphing/commit/d4d5a4e643197b180f392840ed7d349000ef194e))
* The seasonal banner now switches on the day the season starts, even if Joey was left open overnight. ([b983a21](https://github.com/ZoomSass/Mighty-Morphing/commit/b983a21b6572780205545abd66dd41aed6d49a73))
* Video and GIF pages have a Back button. ([78b2ced](https://github.com/ZoomSass/Mighty-Morphing/commit/78b2ced36eaf3362ee98a5f8cc70bdda7a5f88e3))

### ✨ New Features

* Fonts: new Fonts window with a live preview, one font for all text in a single tap, imported .ttf and .otf fonts. Finer testing likely needed here so report any issues. ([b982d4e](https://github.com/ZoomSass/Mighty-Morphing/commit/b982d4e1d68a6e1a620a65b0651e9360ad156f2e))
* Patches are tidier: 21 become 16. Comment loading fixes replaces Fix collapsed replies and Reddit rate limit, and Media and tweaks replaces Media enhancements, Dismiss without tearing, Disable tooltips, Search auto open keyboard and Subreddit filter options. ([d1fa2eb](https://github.com/ZoomSass/Mighty-Morphing/commit/d1fa2eb6bcc4227d8a380c567cd68780a7ab5424))
* Post titles now use the font you pick, and tags and flair have a tickbox to use the phone's font. ([c908c26](https://github.com/ZoomSass/Mighty-Morphing/commit/c908c26266b4840e45a1b0c26a9c4036dd0b2032))
* Rate limits (off by default, in Morphe Settings; not needed with your own client ID): when Reddit says to wait, Joey shows how long and stops retrying until then. Comments for neighbouring posts load only when you swipe to them, so one post costs one request. ([7dfda16](https://github.com/ZoomSass/Mighty-Morphing/commit/7dfda163a5e90894089d6ba87738e3ec79df3d1e))
* Report a problem is now for users: pick what's wrong, review the report, and choose Copy, Share or Upload. It leaves out names, post IDs and links. ([44766c3](https://github.com/ZoomSass/Mighty-Morphing/commit/44766c3f258ef857ae8c06ac8df7fff4e8a2aca3))
* Thumbnail can sit on the left in the Thumbnail post style. ([e2e650d](https://github.com/ZoomSass/Mighty-Morphing/commit/e2e650d5336517bbda30c0035c0fc5809f6f8f34))

## [1.6.1](https://github.com/ZoomSass/Mighty-Morphing/compare/v1.6.0...v1.6.1) (2026-11-23)

### 🐛 Bug Fixes

* Extra comment request logging and load-more fixes (test build) ([78cf4a7](https://github.com/ZoomSass/Mighty-Morphing/commit/78cf4a7fdd78a72c695d20751c1762f0d29091aa))

## [1.6.1-dev.1](https://github.com/ZoomSass/Mighty-Morphing/compare/v1.6.0...v1.6.1-dev.1) (2026-11-23)

### 🐛 Bug Fixes

* Extra comment request logging and load-more fixes (test build) ([78cf4a7](https://github.com/ZoomSass/Mighty-Morphing/commit/78cf4a7fdd78a72c695d20751c1762f0d29091aa))

## [1.6.0](https://github.com/ZoomSass/Mighty-Morphing/compare/v1.5.0...v1.6.0) (2026-11-22)

### ✨ New Features

* Theme Manager, global colours, new editor zones, adaptive icon fix (1.6.0) ([bce6204](https://github.com/ZoomSass/Mighty-Morphing/commit/bce62044fe22b9adcd4dfc3787d347d4e44815b5))

## [1.5.0](https://github.com/ZoomSass/Mighty-Morphing/compare/v1.4.5...v1.5.0) (2026-11-15)

### ✨ New Features

* Media enhancements patch for Classic Joey ([92da974](https://github.com/ZoomSass/Mighty-Morphing/commit/92da974c2407d24677c3495f8611f1671d724a76))

## [1.4.5](https://github.com/ZoomSass/Mighty-Morphing/compare/v1.4.4...v1.4.5) (2026-11-15)

### 🐛 Bug Fixes

* Link preview fix. ([ddcacab](https://github.com/ZoomSass/Mighty-Morphing/commit/ddcacab76cd33cc1da6af992f3f78cbef41ff481))

## [1.4.4](https://github.com/ZoomSass/Mighty-Morphing/compare/v1.4.3...v1.4.4) (2026-11-15)

### 🐛 Bug Fixes

* Image style refinements. ([68adb55](https://github.com/ZoomSass/Mighty-Morphing/commit/68adb555a198cd84fddd75e379add3ac8766d1e9))

## [1.4.3](https://github.com/ZoomSass/Mighty-Morphing/compare/v1.4.2...v1.4.3) (2026-11-15)

### 🐛 Bug Fixes

* New Arctic Shift restore patch (initial release). README credits and to be added updates. ([15aa749](https://github.com/ZoomSass/Mighty-Morphing/commit/15aa749dc03407b2f2bce18fb6b64584c8ba3a04))

## [1.4.2](https://github.com/ZoomSass/Mighty-Morphing/compare/v1.4.1...v1.4.2) (2026-11-15)

### 🐛 Bug Fixes

* Reply button bug fix. Revised a couple of settings names and descriptions. ([20a8f62](https://github.com/ZoomSass/Mighty-Morphing/commit/20a8f620c681a993c8dc8350e5a1ab5f77b7fa1b))

## [1.4.1](https://github.com/ZoomSass/Mighty-Morphing/compare/v1.4.0...v1.4.1) (2026-11-15)

### 🐛 Bug Fixes

* Opened post image style can be changed in Morphe Settings - Appearance - Image style to match Joey stock options. ([8aae485](https://github.com/ZoomSass/Mighty-Morphing/commit/8aae4855992ac774d72021d1df60cdaee95cbfc2))

## [1.4.0](https://github.com/ZoomSass/Mighty-Morphing/compare/v1.3.8...v1.4.0) (2026-11-14)

### ✨ New Features

* Seasonal sidebar banner, post actions, full screen media and new album viewer ([4c7a6ad](https://github.com/ZoomSass/Mighty-Morphing/commit/4c7a6adf5b84e0cddb120621b587847be654d754))

## [1.3.8](https://github.com/ZoomSass/Mighty-Morphing/compare/v1.3.7...v1.3.8) (2026-11-13)

### 🐛 Bug Fixes

* Modern UI note now says v1.3.7. ([14708cb](https://github.com/ZoomSass/Mighty-Morphing/commit/14708cb3a7f6e055b43fc59eeb3a666dc2a0fec6))

## [1.3.7](https://github.com/ZoomSass/Mighty-Morphing/compare/v1.3.6...v1.3.7) (2026-11-13)

### 🐛 Bug Fixes

* AMOLED black now appears in settings. ([2fa67cb](https://github.com/ZoomSass/Mighty-Morphing/commit/2fa67cbce1015cbd87068e72f53f0d7b7d397d24))
* Loads replies that stay hidden when Reddit will not open them. Based on the Patcheddit fix. ([7a96b8d](https://github.com/ZoomSass/Mighty-Morphing/commit/7a96b8df2430fe5fe0f6b1f3b249464cf6aebf16))

## [1.3.6](https://github.com/ZoomSass/Mighty-Morphing/compare/v1.3.5...v1.3.6) (2026-11-09)

### 🐛 Bug Fixes

* Classic Joey can be turned back on. The Joey bird image in sidebar can be toggled on when using ModernUI. Performance improvements for Modern UI. ([3fe17bc](https://github.com/ZoomSass/Mighty-Morphing/commit/3fe17bcd2c96ffb1a432dde79cd808834ae4df21))
* Post style settings are back, without post layout, thumbnail side, or corner roundness. Thumbnail post style ui fixes. ([ef85301](https://github.com/ZoomSass/Mighty-Morphing/commit/ef85301121a278d48373cc8d94705a4962589b9a))

## [1.3.5](https://github.com/ZoomSass/Mighty-Morphing/compare/v1.3.4...v1.3.5) (2026-11-09)

### 🐛 Bug Fixes

* Splash animation can be disabled ([5ef60c2](https://github.com/ZoomSass/Mighty-Morphing/commit/5ef60c25472a55cc740d1cfd870a8066b9fb86b7))

## [1.3.4](https://github.com/ZoomSass/Mighty-Morphing/compare/v1.3.3...v1.3.4) (2026-11-09)

### 🐛 Bug Fixes

* Fix the subreddit header scrolling away ([4e4b79b](https://github.com/ZoomSass/Mighty-Morphing/commit/4e4b79b8f24d78542e73ae5ce8facc5f733b8dac))

## [1.3.3](https://github.com/ZoomSass/Mighty-Morphing/compare/v1.3.2...v1.3.3) (2026-11-09)

### 🐛 Bug Fixes

* Media viewer fixes ([5ffece0](https://github.com/ZoomSass/Mighty-Morphing/commit/5ffece0a339170e9ac26c69b8254486187846f3c))

## [1.3.2](https://github.com/ZoomSass/Mighty-Morphing/compare/v1.3.1...v1.3.2) (2026-11-09)

### 🐛 Bug Fixes

* Move the vote buttons back beside the score ([d24fef6](https://github.com/ZoomSass/Mighty-Morphing/commit/d24fef612867ba572709216656f12e68e86be960))

## [1.3.1](https://github.com/ZoomSass/Mighty-Morphing/compare/v1.3.0...v1.3.1) (2026-11-09)

### 🐛 Bug Fixes

* Add a slight theme-coloured line between posts ([4e2944e](https://github.com/ZoomSass/Mighty-Morphing/commit/4e2944e2cc3e4d7af0e6aaef9cdb1f6b6a4ad1ad))

## [1.3.0](https://github.com/ZoomSass/Mighty-Morphing/compare/v1.2.2...v1.3.0) (2026-11-09)

### ✨ New Features

* Add Modern UI, Splash Screen, and updates to comments, show and hide, and backup ([ba410e3](https://github.com/ZoomSass/Mighty-Morphing/commit/ba410e304a98e72c5e33339da44ed514e73da5ce))

## [1.2.2](https://github.com/ZoomSass/Mighty-Morphing/compare/v1.2.1...v1.2.2) (2026-10-29)

### 🐛 Bug Fixes

* Redesign YouTube inline video card with 16:9 previews and titles ([9f76c89](https://github.com/ZoomSass/Mighty-Morphing/commit/9f76c891983f49ff98b5f85013964a8662c178a2))

## [1.2.1](https://github.com/ZoomSass/Mighty-Morphing/compare/v1.2.0...v1.2.1) (2026-10-29)

### 🐛 Bug Fixes

* Tweak patch descriptions to highlight v1.2 updates ([6bd5407](https://github.com/ZoomSass/Mighty-Morphing/commit/6bd5407c15e1ce5974378ec28493327d50de1f5f))

## [1.2.0](https://github.com/ZoomSass/Mighty-Morphing/compare/v1.1.0...v1.2.0) (2026-10-29)

### ✨ New Features

* Add Reddit link handling, Subreddit filters, and Toolbar customizations ([f997884](https://github.com/ZoomSass/Mighty-Morphing/commit/f9978845f97f5b3a32f54dda4a7c6ff0ab14d130))

## [1.1.0](https://github.com/ZoomSass/Mighty-Morphing/compare/v1.0.5...v1.1.0) (2026-10-23)

### ✨ New Features

* add comment media, uploads, and Joey settings ([da8edf0](https://github.com/ZoomSass/Mighty-Morphing/commit/da8edf028847aceeb7fffa5438ce37ecaac168e9))

## [1.0.5](https://github.com/ZoomSass/Mighty-Morphing/compare/v1.0.4...v1.0.5) (2026-10-18)

### 🐛 Bug Fixes

* replace methods whose try blocks cannot be cleared ([48276a4](https://github.com/ZoomSass/Mighty-Morphing/commit/48276a4856eacc83086b4a2bc542b4a1a1494533))

## [1.0.4](https://github.com/ZoomSass/Mighty-Morphing/compare/v1.0.3...v1.0.4) (2026-10-18)

### 🐛 Bug Fixes

* compile the rebuilt method body on Morphe 2.0 ([958b247](https://github.com/ZoomSass/Mighty-Morphing/commit/958b247db2ffc31153d4ee4f79978cb3298c1b1a))
* rebuild methods that need more registers on Morphe 2.0 ([2e8f157](https://github.com/ZoomSass/Mighty-Morphing/commit/2e8f157fe3363b51d6fdd4e17c891b13d539ec4))

## [1.0.3](https://github.com/ZoomSass/Mighty-Morphing/compare/v1.0.2...v1.0.3) (2026-10-18)

### 🐛 Bug Fixes

* raise the register count on Morphe 2.0 and leave the client ID patch off ([02820b3](https://github.com/ZoomSass/Mighty-Morphing/commit/02820b32845b1844b7556b45cf2badfa297263bf))

## [1.0.2](https://github.com/ZoomSass/Mighty-Morphing/compare/v1.0.1...v1.0.2) (2026-10-18)

### 🐛 Bug Fixes

* build a new method when Morphe 2.0 hides the register count ([f55ad2b](https://github.com/ZoomSass/Mighty-Morphing/commit/f55ad2b62f06c5eace7a96126b3c14774508af69))

## [1.0.1](https://github.com/ZoomSass/Mighty-Morphing/compare/v1.0.0...v1.0.1) (2026-10-18)

### 🐛 Bug Fixes

* patch Joey on Morphe 2.0 ([468dce4](https://github.com/ZoomSass/Mighty-Morphing/commit/468dce483da9236032e6f723e0fba55feb3aee91))

## 1.0.0 (2026-10-15)

### ✨ New Features

* add Joey 2.1.6.5 patches ([f433db4](https://github.com/ZoomSass/Mighty-Morphing/commit/f433db427b1a1fad86da150f6e2dcba4b92e5ede))
