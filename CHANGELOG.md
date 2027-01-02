## [2.2.28](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.27...v2.2.28) (2027-01-02)

### ✨ New Features
* **YouTube-style hold for 2× video speed:** Press and hold any actively playing video for `220 ms` across inline feed autoplay videos, comment-header videos, album video slides (`BaseAlbumActivity`), and fullscreen videos / native YouTube (`PhotoViewer`) to play at pitch-corrected `2×` speed with a compact `2× ▶▶` pill and haptic tick.
* **Exact speed restore & zero gesture conflicts:** Releasing your finger (or cancelling, scrolling, pausing, or losing focus) restores the exact previous playback speed and pitch without opening posts or toggling controls, while keeping **Media Peek** (on static images/unplayed thumbnails), **Swipe to scrub**, and Predictive Back edge guards intact.
* **Settings toggle & instant search:** Added **Hold for 2× video speed** (default ON) in Morphe Settings → Media (and YouTube player for standalone YouTube-only installs), indexed in Settings Search.

### 🔧 Improvements
* **Leak & 120 Hz smoothness guard coverage:** Added `runGcTestVideoHoldSpeed` in `MemoryLeakGuardTest` plus `VideoHoldSpeed` bytecode UI hot-path audits and frame-budget benchmarks in `SmoothnessGuardTest`.

## [2.2.27](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.26...v2.2.27) (2027-01-02)

### ✨ New Features
* **1-tap WhatsApp sticker icon:** Added a native-styled sticker button next to Download inside `media_viewer_controls_container` in `PhotoViewer` and `BaseAlbumActivity` (Modern UI and Classic Joey), shown for static images, GIFs, and silent looping clips and strictly hidden for any media with sound (including YouTube and ExoPlayer `audio/*` tracks).
* **Track inspection without badge:** Viewer audio-track inspection runs even when the Media info badge toggle is disabled so the sticker button stays accurately hidden for videos with sound.
* **Rolling 30-sticker live WhatsApp pack:** Enabled `whatsapp_stickers_rolling_pack` by default so newest stickers prepend at `#1` in `joey_anim_1`, evict the oldest `#31` sticker, and bump a strictly monotonic persisted `image_data_version` counter with `ContentResolver.notifyChange`.
* **Instant 1-gesture sticker defaults:** Switched **Export immediately on GIF long-press** (`whatsapp_stickers_direct_long_press_v2`) to ON by default and added a 1-tap **Link Joey Stickers to WhatsApp** row in Morphe Settings → Media showing live whitelist status.
* **Unified Joey Settings search:** Added a pinned live search bar at the top of Joey Settings indexing both Morphe Settings and all 27 native `SettingActivities/*` screens once on a low-priority background daemon thread via `Resources.getLayout`, tapping through with auto-scroll and accent highlight pulse.
* **Morphe Settings live filter:** Added a live in-place filter search bar at the top of Morphe Settings that filters cards and rows in `0 ms`, revealing matching dependent sub-rows while preserving original toggle state when cleared.

### 🔧 Improvements
* **Smoothness guard coverage:** Extended `SmoothnessGuardTest` (`:patches:verifySmoothness`) to audit `onViewerFragmentViewCreated`, `onViewerExoStateChanged`, `onViewerStaticOrGifLoaded`, `SettingsSearch.attachToJoeySettings`, `filterEntries`, `pulseHighlightRow`, `SettingsSearch` worker bounds (`1/1`), and a `2,000 × 150` `filterEntries` frame-budget benchmark.

## [2.2.26](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.25...v2.2.26) (2027-01-02)

### ✨ New Features
* **Direct WhatsApp animated sticker export:** Long-press inline comment GIFs (Giphy `200.webp`, `.gif`, comment videos) to export directly as `512 × 512` Animated WebP stickers (`<= 480 KB`, `<= 9.5 s`, transparent letterbox) to **WhatsApp** (`com.whatsapp`) and **WhatsApp Business** (`com.whatsapp.w4b`).
* **Viewer & details export options:** Added `"Add as WhatsApp sticker"` to `PhotoViewer`'s `⋮` overflow menu and `ImageMetadata`'s **GIF details** / silent **Video details** dialog.
* **Pure-Java Animated WebP muxer & pack rollover:** Added a zero-native-`.so` RFC 9649 RIFF Animated WebP muxer and demuxer (`WhatsAppStickerProvider.java`, `WhatsAppStickers.java`), auto-padding 1–2 sticker packs to WhatsApp's `3..30` requirement, rolling over past `30` stickers (`Joey Stickers 2`), and syncing via `ENABLE_STICKER_PACK` / `notifyChange`.
* **Background-only sticker processing:** Runs strictly on a single low-priority daemon thread (`morphe-whatsapp-sticker`) with zero UI/Context static references and zero network overhead when already cached inline.
* **Sticker settings controls:** Added **WhatsApp sticker export**, **Export immediately on GIF long-press**, and **Manage WhatsApp stickers** in Morphe Settings → Media (and Comments fallback when only `Inline comment media` is patched).

### 🔧 Improvements
* **Automated 120 Hz smoothness guard:** Added `tools/smoothness-guard/SmoothnessGuardTest.java` (`:patches:verifySmoothness`), wired into `:patches:check` and `:patches:generatePatchesList` to verify `SmoothScrollingPatch.kt` hooks, native open animation defaults, `javap -c -p` UI hot-path audits, bounded worker pools, and frame-budget benchmarks.
* **Cached `MyApplication.p()` lookups:** Fixed uncached `Class.forName("o.o.joey.MyApplication")` hot-path reflection stalls in `ModernUi.java` and `SmoothScrolling.java` caught by `SmoothnessGuardTest`, adding cached `Method` and negative-cache guards (`sMyAppGetMethod` / `sMyAppLookupFailed`).

## [2.2.25](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.24...v2.2.25) (2027-01-01)

### 🔧 Improvements
* **Reverted split-zone instant title & media tap:** Removed the `v2.2.24` `Ljc/d;.u(Z)V` split-zone click hooks and the **Instant title & media tap** toggle from Morphe Settings → Navigation & Comments (`CommentNavigationPatch.kt`, `CommentNavigation.java`, `MorpheSettingsActivity.java`), restoring exact `v2.2.23` gesture behavior.

## [2.2.24](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.23...v2.2.24) (2027-01-01)

### 🔧 Improvements
* **Split-zone instant title & media tap:** When double-tap upvote / triple-tap downvote (`PREF_GESTURE_VOTE`) is enabled, single-tapping a post's title, action-bar comment count/icon, or media/thumbnail/inline video preview opens instantly (`0 ms`) by bypassing `DoubleTripleClickListener`'s ~300 ms wait timer.
* **Gesture voting preserved elsewhere:** Double-tap upvote and triple-tap downvote remain active on all comments, post card info lines, self-text previews, action-bar blank space, card backgrounds, and comment-screen post headers.
* **Instant tap toggle:** Added **Instant title & media tap** in Morphe Settings → Navigation & Comments (enabled by default in both Modern UI and Classic Joey).

## [2.2.23](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.22...v2.2.23) (2027-01-01)

### 🐛 Bug Fixes
* **Eliminated UIL 1.9.5 `NoSuchFieldException` spam:** Replaced `Lh5/b;.h` (`ImageViewAware`) broken reflection on removed `ImageView.mMaxWidth`/`mMaxHeight` fields with public `ImageView.getMaxWidth()`/`getMaxHeight()`, stopping main-thread stack-trace formatting and `Log.e` stalls (`SmoothScrollingPatch.kt`, `SmoothScrolling.java`).
* **Background GPU pre-upload for comment images:** Calls `SmoothScrolling.prepareDecodedBitmap()` on API 28+ `ImageDecoder` static `BitmapDrawable`s, pre-API-28 decoded bitmaps, and partial GIF `openingFrames()` in `CommentMedia.java` to reduce main-thread bitmap upload delays.
* **Native open animations restored by default:** Switched **Snappy screen open animation** (`turbo_loading_fast_open_v2`) to OFF by default so Android / One UI native open animations run out of the box (`TurboLoader.java`, `TurboLoadingPatch.kt`, `PredictiveBack.java`, `MorpheSettingsActivity.java`).
* **Smoother opt-in snappy open animation:** Raised `morphe_turbo_open.xml` from `95 ms` / `4%` to `180 ms` / `8%` and paired it with a new `morphe_turbo_hold.xml` outgoing parallax hold instead of `exitAnim = 0` black cuts.

## [2.2.22](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.21...v2.2.22) (2027-01-01)

### ⚡ Performance Improvements
* **Disabled legacy `SwipeBack` hardware layers:** Stops Joey's 2014 `SwipeBack.J = true` flag (`BuildLayerFrameLayout`, `DraggableSwipeBack`, `OverlaySwipeBack`) from wrapping Activities in permanent full-screen `LAYER_TYPE_HARDWARE` FBOs and thrashing `buildLayer()`.
* **Offscreen `ViewPager` AutoPlay guard & 5 warm tabs:** Stops offscreen `FeedFragment` tabs (`Lx8/f0;.m`) from fighting over `AutoPlayGuy` and trims `HomeActivity`'s `offscreenPageLimit` from `3` (7 tabs) to `2` (5 tabs, still backed by RAM-cached page-1 feeds) to reduce Large Object Space RAM pressure.
* **Fling-aware video pause & shared ExoPlayer thread:** Raises feed autoplay idle debounce from `140 ms` → `260 ms`, pauses active feed `SimpleExoPlayer` during flings and drags (`> 72 dp`) to eliminate `19.4 ms` `TextureView` frame bursts, and shares one `morphe-exo-playback` `HandlerThread` (`THREAD_PRIORITY_AUDIO`) across feed ExoPlayers (`Lab/c;.Y0`).
* **Native `inScaled` downscaling & 16 MP texture pre-upload:** Configures `BitmapFactory.Options` `inScaled` + `inDensity`/`inTargetDensity` (`Le5/a;.a`) to avoid intermediate Java LOS bitmap allocations, raises `prepareToDraw()` limit from `2.4 MP` → `16 MP` (`4096 px` max side), and pre-uploads decoded comment posters and video frames.
* **Coalesced feed preload & cached settings:** Defers `onFeedScrolled` preload via `postOnAnimation`, skips preload during fast flings (`|dy| > 140 px`), and caches feed column width / 16:9 / NSFW settings for 2 s.
* **Per-bind fast paths:** Caches resolved child views and `CardView` chrome state in `PostLayout`, caches `joeyReference` `Typeface[]` / metrics / per-`TextView` `AppliedFit` tags in `ModernFonts`, and caches reflection handles with a `ThreadLocal<Rect>` and `48 ms` scroll prefetch throttle in `CommentMedia`.

## [2.2.21](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.20...v2.2.21) (2027-01-01)

### ⚡ Performance Improvements
* **Background Jackson `JsonNode` pre-parsing:** Pre-parses prefetched JSON responses on background threads via `x7.a.a()` (`RestResponse.<init>`) and hands ready `JsonNode`s to JRAW via `TurboLoader.parseJsonOrCached()`, cutting post/comment open parse wait to `~0 ms`.
* **Smart scoped mutation invalidation:** Upvoting, saving, or hiding a post no longer wipes unrelated prefetched comment threads in RAM (`/api/hide` clears feeds only; `/api/vote`/`/api/save` clear only the target post and feeds), and `invalidateAllComments()` / `invalidateAllFeeds()` clear matching `RECENT_PREFETCHED` entries.
* **Page-1 feed & multireddit cache:** Caches page-1 feeds (`60 s` TTL, including `/m/` multireddits), invalidates cached feeds on `x8.b.F()`, and expands `HomeActivity`'s `ViewPager` offscreen limit to `3` (up to 7 warm tabs).
* **Urgent touch-down prefetch & wider lookahead:** Matches `Ln9/j;.h` comment sort on cold start, triggers urgent comment fetches on `ACTION_DOWN` and `fb.b.k()`, allows initial `dy == 0` viewport prefetch, raises feed comment prefetch from `3` → `6` posts (`64` entries / `12 MB` RAM LRU / `18` prefetches per 30 s), and parallelizes deep-link `ja.h$m0.a` and `/api/morechildren` fetches.
* **`MoreComments.rememberUrl()` cache-hit sync:** Keeps `MoreComments.RECENT` updated even when `/comments/{id}` is served straight from RAM or coalesced in flight.
* **Comment GIF turbo pipeline:** Pre-warms top 6 comment GIFs from `TurboLoader` comment JSON (`prewarmFromCommentJson`), upgrades `FastImageLoader` HTTP/2 to `Dispatcher(128, 32)` + `20` idle sockets (`5 min`) + shared IPv4-first DNS + Reddit headers, adds a 4-thread `POSTER_POOL` (`PREDECODED_ANIM` `16` → `24`), routes `ExternalPreview` through HTTP/2 with a 128-entry LRU + cached RedGIFs v2 token, and fixes the `morphe-video-frame.mp4` temp-file race.
* **Optional snappy screen open animation:** Added optional `95 ms` `morphe_turbo_open` glide for post and media opens while preserving native Predictive Back swipe-close (toggle in Morphe Settings → Performance).

## [2.2.20](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.19...v2.2.20) (2027-01-01)

### 🐛 Bug Fixes
* **Fixed videos incorrectly labeled as GIF:** Stopped reading `Lab/c;.D:Z` as `isGif` in `ImageMetadata.java` (that field is Joey's `RedditVideoCacheGuy` cache-enabled flag, true for nearly every video), which forced videos to show `GIF` instead of `H.264`, `HEVC`, `VP9`, `AV1`, `DASH`, or `HLS`.
* **Accurate audio/URL GIF detection:** Classifies ExoPlayer media as a GIF only when it has no audio track and the original or stream URL is GIF-like (`.gif`, `.gifv`, Reddit `format=mp4`/`fm=mp4`, Giphy, Tenor); dedicated video hosts (`v.redd.it`, `watch.redd.it`, `redgifs.com`, `streamable.com`, YouTube) always display as videos even when muted.
* **Fixed local MP4 URI & file size resolution:** Hooked `ExoPrepareMediaFingerprint` (`Lab/c;.e1`) in `MediaPatch.kt` to tag the prepared URI (including bare absolute paths), restore the viewer's original URL from `PhotoViewerFragment` (`ja.v`), and report accurate local file sizes.

## [2.2.19](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.18...v2.2.19) (2026-12-31)

### ✨ New Features
* **8-thread parallel loader executor:** Replaces Joey's single-thread feed/comment loader (`Lx8/j;.o`) with an 8-core / 12-max high-priority daemon pool while keeping `e9.c.p` single-threaded for safe OAuth token refreshes (toggle **Turbo post & comment loading** in Morphe Settings → Performance).
* **HTTP/2 + OkHttp3 pools + cached DNS:** Upgrades JRAW (`net.dean.jraw.http.j`), shared media (`zd.r1`), and preload (`MyApplication.v`) OkHttp3 clients to HTTP/2 + HTTP/1.1 with 24/20 idle sockets (`10 min`), 128/32 dispatcher concurrency, 10-minute IPv4-first DNS caching, startup DNS pre-resolution, and TLS pre-warming (`HEAD https://oauth.reddit.com/robots.txt`).
* **Zero pacing sleeps & faster startup:** Bypasses JRAW's Guava `RateLimiter` sleeps when quota is healthy (still backing off at `<= 15` remaining and on `429`), removes Joey's hardcoded `250 ms` comment start delay, triggers feed pagination 18 posts ahead (up from 6), lifts `"pcg"` preloader priority (`1` → `6`), and lowers ExoPlayer `bufferForPlaybackMs` to `250 ms`.
* **RAM LRU response cache & request coalescing:** Caches comment threads (`120 s` TTL) and next-page feed listings (`90 s` TTL) in a 48-entry / 8 MB RAM LRU (stripping `x-ratelimit-*` headers on hits), coalesces concurrent duplicate requests, invalidates on refresh/mutations/account switches/`onTrimMemory`, and speculatively prefetches next pages and upcoming post comments (capped at 12 / 30 s, paused when remaining `<= 40`).

## [2.2.18](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.17...v2.2.18) (2026-12-31)

### ⚡ Performance Improvements
* **Synchronous pre-decoded comment GIFs:** Added `PREDECODED_ANIM` (16 unattached pre-decoded animated drawables) and `POSTER_BITMAPS` (16 MB static poster/frame-0 cache) in `CommentMedia` so prefetched and revisited comment GIFs render on frame 1 at `0 ms` with zero grey-box flash and zero layout jump.
* **Fast Giphy WebP (`200.webp`) & `200_s.gif` posters:** Uses Giphy's 4×–15× smaller `200.webp` rendition inline on Android 9+ (`200.gif` fallback on older APIs, `giphy.gif` final fallback) with instant `200_s.gif` preview posters while keeping original `giphy.gif` for Save/Download.
* **OkHttp3 HTTP/2 & chunked GIF fetching:** Routed `CommentMedia` downloads through `FastImageLoader.getStreamFromNetwork()` (HTTP/2 pooling + parallel Range chunks for `>= 1 MB`) with `HttpURLConnection` fallback, and widened `MEDIA_POOL` from 6 to 8 threads.
* **Fixed thread-open & scroll prefetching:** Uses `getUserVisibleHint()` to prefetch immediately before initial `RecyclerView` layout, expands lookahead (80 initial comments / 16 seeds, 30 scroll comments / 12 seeds, 24 queued tasks), fixes `JsonNode.asText()` reading of `body_html`, prefetches external Giphy/Imgur links, and triggers prefetch on horizontal swipe via `CommentDefer.visible()`.

## [2.2.17](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.16...v2.2.17) (2026-12-31)

### 🔧 Improvements
* **Removed Tap-to-Top & Tap-Again-to-Return patch:** Removed `TapToTopReturnPatch.kt`, `TapToTopReturn.java`, and all toolbar, Go-to-top FAB, and bottom-tab reselect hooks from `Modern UI` and `Media and tweaks`.
* **Removed Tap-to-top setting:** Removed the **Tap-to-top & return** toggle from Morphe Settings → Navigation & Comments while keeping **Collapse to root** and **Floating comment jump button**.

## [2.2.16](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.15...v2.2.16) (2026-12-31)

### ✨ New Features
* **120 Hz spring physics for Comment PiP:** Added `Choreographer` + `VelocityTracker` + closed-form `SpringAxis` physics to `CommentVideoPip` so dragging and throwing the mini-player preserves release velocity and settles smoothly (interruptible mid-flight on grab).
* **Magnetic edge snapping:** Throwing or releasing the mini-player snaps it cleanly against the projected left or right edge inside safe viewport bounds.
* **Fling-to-dismiss:** Flicking down rapidly or dragging past the bottom edge fades out the mini-player smoothly with a light haptic tick and closes it.
* **Edge stash/tuck:** Dragging or flicking the mini-player off the left or right edge tucks it aside while keeping audio playing behind a subtle pull tab (`StashHandleView`); stashed positions are never persisted so reopening PiP always starts on-screen.

## [2.2.15](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.14...v2.2.15) (2026-12-31)

### ⚡ Performance Improvements
* **Single-pass > 4 MB GIF downloads & coalescing:** Removed the duplicate `readFully()` HTTP request when a GIF exceeded 4 MB in `CommentMedia`; responses now stream once with `CountDownLatch` coalescing so duplicate requests share one download.
* **Persistent 64 MB LRU disk cache:** Added `morphe-comment-media` (64 MB / 120 files, 16 MB per-entry cap, atomic `.tmp` rename) plus a 32 MB RAM cache cleared on memory pressure via `SmoothScrolling.clearImageMemoryCache()`.
* **Prioritized 6-thread pool & stale cancellation:** Replaced the 3-thread FIFO queue with a 6-thread `PriorityBlockingQueue` (`LIFO` for visible binds, `FIFO` for prefetch) and bind-generation tagging to cancel downloads/decodes for recycled rows.
* **Instant static preview poster:** Shows Reddit's `p[]` preview frame immediately while the full animated GIF streams in the background without flashing play/`gif` badges, then swaps cleanly to live animation.
* **Ahead-of-scroll comment media prefetch:** Prefetches inline images/GIFs up to 8 comments ahead while scrolling (10 on thread load) strictly on the visible comment `RecyclerView` (`>= 50%` horizontal overlap guard).

## [2.2.14](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.13...v2.2.14) (2026-12-31)

### 🐛 Bug Fixes
* **Fixed `CommentNavigation.JUMP_BUTTONS` Activity leak:** Changed `WeakHashMap<Object, View>` to `WeakHashMap<Object, WeakReference<View>>`, switched closures to `WeakReference` + application `Context`, and added `OnAttachStateChangeListener` detach cleanup so closed `CommentActivity` instances are released immediately.
* **Fixed `ModernUi.BannerWatcher` leak:** Converted all strong `View` / `ViewTreeObserver` / `TextView` / `HeaderViews` / `Drawable` / `CharSequence` fields inside `BannerWatcher` to `WeakReference`s so `SubredditActivity` and `HomeActivity` are never pinned.
* **Fixed `CommentVideoPip.SESSIONS` leak:** Converted `Session` UI fields to `WeakReference`s with `clearUiRefs()`, added `CommentVideoPip.onActivityDestroyed(Activity)` eviction, and wired `CommentPipActivityDestroyFingerprint` in `VideoPipPatch.kt` to `onActivityDestroyed` instead of `onActivityStopped`.
* **Fixed `CommentDefer.PENDING` leak:** Converted `Watcher.fragment` and `Watcher.view` to `WeakReference`s and cleared `viewRef` on `detach()`.
* **Defense-in-depth lifecycle cleanup:** Converted strong UI refs to `WeakReference`s across `MorpheBackup`, `VideoPip` (nulling `session.receiver` in `unregisterReceiver()`), `PredictiveBack`, and `YouTubePlayer` pending tasks.
* **Broadened memory-pressure cache trimming:** Updated `SmoothScrolling.shouldTrimMemoryCache` to evict image RAM caches on `TRIM_MEMORY_RUNNING_LOW` (10) and `TRIM_MEMORY_MODERATE` (60) in addition to `RUNNING_CRITICAL` (15) and `COMPLETE` (80), while keeping caches warm on `UI_HIDDEN` (20) and `BACKGROUND` (40).

### 🔧 Improvements
* **Automated memory-leak guard:** Added `tools/leak-guard/MemoryLeakGuardTest.java` (`:patches:verifyMemoryLeaks`), wired into `check` and `generatePatchesList` with reflection checks for static strong UI fields, source regression checks, and real JVM GC reachability tests across extension classes.

## [2.2.13](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.12...v2.2.13) (2026-12-31)

### ⚡ Performance Improvements
* **Background GPU texture pre-upload:** Calls `Bitmap.prepareToDraw()` on decoded feed bitmaps (`<= 2.4 MP`) on UIL's background decode thread (`Le5/a;.a`) before they scroll on screen so UI-thread cache hits stay upload-free.
* **1600 px preload height cap:** Caps ahead-of-scroll preloading at `<= 1600 px` and skips extra-tall multi-screen posts so Skia's `120 MB` GPU texture cache avoids thrashing; tall images still load at full resolution when scrolled into view or opened.

## [2.2.12](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.11...v2.2.12) (2026-12-31)

### ⚡ Performance Improvements
* **Exact feed card preload sizing:** Computes each post's exact card `(width, height)` using `Thumbnails` aspect ratio, `Lzd/n0;.j(Ljc/l;.e)` column width, and `16:9`/square fallbacks (mirroring `Ljc/d;.M()`), with an NSFW privacy guard so blurred posts are never pre-decoded unblurred.
* **O(1) fuzzy RAM cache lookup (`La5/a;`):** Indexes cached `url_` prefixes to their latest `url_WxH` key (bounded to 512 entries, cleared on `clear()`) with a 75% minimum dimension guard so minor padding differences reuse existing RAM bitmaps instead of re-decoding.
* **0 ms synchronous RAM-cache display (`Lz9/h;.d`):** Serves already-cached feed card bitmaps directly on the UI thread via `iv.setImageBitmap()`, bypassing background executor hops, disk `File.exists()` checks, and UI re-post allocations.

## [2.2.11](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.10...v2.2.11) (2026-12-31)

### ⚡ Performance Improvements
* **Enabled UIL RAM bitmap caching:** Overrides Joey's `cacheInMemory(false)` (`Lpa/c;.i`, `Ljc/d;.g0`, `Lb5/a;.g`) with a sized LRU cache (`25%` of large heap, clamped `32–128 MB`), disables `resetViewBeforeLoading`, lifts UIL decode priority (`1` → `4`) and threads (up to `8` cores), and skips `250 ms` `FadeInBitmapDisplayer` animations on cache hits (toggle in Morphe Settings → Performance → Smooth scrolling).
* **Ahead-of-scroll image preloading:** Preloads upcoming post preview images (`4` down / `3` up) in `Lja/s$b;.onScrolled` into UIL's RAM cache with bounded 96-URL LRU deduplication.
* **Eliminated mid-scroll GPU readbacks:** Skips synchronous `TextureView.getBitmap()` readbacks in `Lx8/f0;.P` when autoplaying videos pause during scroll, eliminating UI-thread stalls and LOS bitmap GC churn.
* **Deferred drag autoplay & mark-as-read batching:** Stops spinning up `SimpleExoPlayer`/`Codec2Client` mid-drag, debounces idle autoplay by `140 ms`, defers mark-as-read `notifyItemChanged` until scroll hits idle, and reuses a thread-local `int[]` buffer in `Lja/s;.m()`.
* **Tuned feed & comment `RecyclerView`s:** Raises `itemViewCacheSize` (`12` feed / `14` comments) and `RecycledViewPool` caps (`20` feed / `24` comments), enables item prefetch, sets `GAP_HANDLING_NONE` for 1-column `StaggeredGridLayoutManager`, disables change cross-fades, and pre-warms up to 4 submission `ViewHolder`s during idle frames.
* **120 Hz refresh rate hint & per-bind fast paths:** Requests the highest native display refresh rate in `BaseActivity.onResume` / `CommentActivity.onResume`, short-circuits `PostLayout.begin()` in Classic UI, and caches view slots/tints in `MediaDownload.attach`.

## [2.2.10](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.9...v2.2.10) (2026-12-30)

### 🐛 Bug Fixes
* **Fixed accidental swipe-back on Comment PiP:** Replaced the plain `FrameLayout` card with `PipCardLayout` calling `requestDisallowInterceptTouchEvent(true)` on drag/resize touches (and returning `true` from `canScrollHorizontally`/`canScrollVertically`) so Joey's `SlidingSwipeBack` and `CustomViewPager` cannot steal gestures.
* **Android 10+ gesture exclusion rects:** Added `setSystemGestureExclusionRects` covering the mini-player (splitting tall cards above `200dp` into top and bottom edge bands), re-synced on layout, size, visibility, drag-end, and resize-end so OS edge-back won't fire near corners.

## [2.2.9](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.8...v2.2.9) (2026-12-30)

### 🐛 Bug Fixes
* **Fixed Comment PiP dock-back on scroll up:** Replaced `ViewTreeObserver.OnScrollChangedListener` with native `RecyclerView.OnScrollListener` hooks (`Lnc/b$a`) and `Lx8/f0$b;.onViewAttachedToWindow`, derived each holder's owning `RecyclerView` so adjacent `CustomViewPager` pages don't overwrite the active list, lowered `DOCK_BACK_RATIO` from `0.60` to `0.45`, and added top-of-list docking (`!canScrollVertically(-1)`).
* **Moved Comment PiP minimize to scroll detach:** Moved auto-minimize from `Lx8/f0;.o()` to `Lx8/f0$b;.onViewDetachedFromWindow` and removed Comment PiP's protection exemption from `Lab/c;.y0` / `Lab/c;.onEvent(Lea/b2;)`.
* **Enforced single-player audio globally:** Called `VideoPip.beforeExoPlayStart` at `Lab/c;.w1()` before `SimpleExoPlayer.q(true)` to silence competing players, block background starts, and dismiss lingering mini-players.
* **Fixed lifecycle & page-swipe teardown:** Hooked `CommentActivity.onResume`, `CommentActivity$a;.onPageSelected`, and `CommentActivity.onPause/onDestroy` to silence background players and release owned players cleanly, fixed `CommentVideoPip.onExoStateChanged` helper tracking, and prevented `Lja/h;.onPause/onDestroyView` from locking `activityPaused = true`.

## [2.2.8](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.7...v2.2.8) (2026-12-30)

### ✨ New Features
* **Comment PiP corner-drag resizing:** Drag any of the 4 corners (`28dp` hit zones) of the floating comment mini-player to resize while locking the video aspect ratio, pinning the opposite corner, clamping inside viewport bounds, and scaling up to `94%` width / `62%` height.
* **Pinch-to-resize & persisted scale:** Added 2-finger pinch-to-resize, a dynamic L-shaped inner corner grip (`CornerGripView`) with light haptic feedback, and persisted `comment_pip_scale` (included in Morphe Backup).

## [2.2.7](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.6...v2.2.7) (2026-12-30)

### 🐛 Bug Fixes
* **Tap-to-Top `StaggeredGridLayoutManager` & drawer fixes:** Fixed obfuscated `B(int[])` first-visible lookup, `DrawerLayout.LayoutParams.gravity` (`a`) check, horizontal viewport overlap checks, and `fa.b$d.c` unwrapping when closing the "Go to top" FAB menu.
* **Bottom Navigation & tab re-tap support:** Hardened clickable `Toolbar` attachment, restored `id/bottom_toolbar` translation on jump-to-top, and added active tab re-tap support (`HomeActivity$h0.onTabReselected` & `BaseBBCActivity$a.onTabReselected`).
* **Fixed black `PhotoViewer` PiP window:** Prevented competing players and feed autoplay from releasing or pausing an active PiP player, fixed obfuscated `VideoSize`/`SimpleExoPlayer`/`ZSimpleExoplayerView` calls, and hid `exo_shutter` during PiP.

### ✨ New Features
* **Comment scroll hovering mini-player (PiP):** Scrolling down into comments minimizes playing videos into a rounded, draggable floating PiP overlay with zero re-buffering (`TextureView` handoff via `Player.C`/`Player.K`), tap controls (`⤢`, `×`, Play/Pause, Mute/Unmute), dock-back on scroll up, and strict teardown on close/swipe/pause/destroy (default ON in Morphe Settings → Media).

## [2.2.6](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.5...v2.2.6) (2026-12-30)

### 🐛 Bug Fixes
* **Fixed broken Morphe Android release bundle:** Rebuilt with `:patches:buildAndroid` so Android `classes.dex` is properly packaged into `patches-2.2.6.mpp` (the initial `v2.2.5` release omitted `classes.dex`), attached `patches-list.json` to the release, and shipped Tap-to-Top & Return, Collapse-to-Root, Floating Comment Jump Button, and Video PiP cleanly.

## [2.2.5](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.4...v2.2.5) (2026-12-30)

### ✨ New Features
* **Tap-to-Top & Tap-Again-to-Return:** Tap the toolbar title/empty area or "Go to top" FAB to jump to the top of any feed, comment thread, profile, search, or inbox list — tap again to return to your exact previous scroll position (default ON in Morphe Settings → Navigation & Comments).
* **Collapse-to-root comments:** Adds a *"Collapse to root"* tile to the nested comment `⋮` overflow sheet and lets long-pressing the ancestor arrow collapse the enclosing top-level thread, scrolling up to the root if off-screen (default ON).
* **Draggable floating comment jump button:** Theme-aware circular chevron overlay in comments — tap for next top-level comment, long-press for previous (or post top), drag anywhere to reposition with persisted normalized coordinates clearing bottom navigation and gesture insets (default ON).
* **Video Picture-in-Picture (PiP):** Enables `supportsPictureInPicture` on `PhotoViewer` with a top-right PiP button, optional auto-enter on Home (Android 12+ `setAutoEnterEnabled` / `setSeamlessResizeEnabled`), `[0.42, 2.38]` aspect-ratio clamping, and Play/Pause + Mute/Unmute `RemoteAction` controls (default ON in Morphe Settings → Media).
* **Zero background battery overhead:** All Apollo pack features are 100% UI/event-driven with no services, polling, or timers, and all preferences live in `mighty_morphing` for Morphe Backup.

## [2.2.4](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.3...v2.2.4) (2026-12-30)

### ✨ New Features
* **Hide logged-in username as `"anonymous"`:** Visually replaces your Reddit username with `anonymous` (preserving `u/`, `/u/`, `/user/`, and `u_` prefixes) across sidebar, posts, comments, profiles, selftext author pills, `⋮` menus, inbox headers, mail notifications, user-tag editor, and Morphe Backup defaults (default ON in Morphe Settings → Privacy, Links & User tags).
* **Display-only with zero side effects:** Does not hook `Le9/c;.o()` — OAuth tokens, API requests, SharedPreferences keys, subscriptions, profile click spans, `YOU` badges, and backup account matching keep using your real username; uses cached volatile reads backed by `OnSharedPreferenceChangeListener`.

## [2.2.3](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.2...v2.2.3) (2026-12-30)

### ✨ New Features
* **Remove share-as-image branding:** Omits the `"Joey for Reddit"` logo/text footer and padding from all Share-as-Image screenshots (posts, comments, ancestors, and long-back captures) by skipping `Lab/e;.b` and `Lab/e;.a` in `Lab/e;.f(View, boolean)` while preserving solid card background fill and halving peak bitmap memory (default ON in Morphe Settings → Media).

## [2.2.2](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.1...v2.2.2) (2026-12-30)

### ✨ New Features
* **Inline `👶` new-account badge:** Replaces the colored `NEW · Xd` text pill with a clean inline baby face emoji (`👶`) next to Reddit accounts under 30 days old in comments and profiles (RES custom user tags remain colored pills).
* **Bulk `/api/user_data_by_account_ids` detection:** Automatically checks up to 100 unseen comment authors per request using Joey's dormant built-in bulk endpoint with a monotonic persisted `> 60d` `t2_` base36 cutoff (`morphe_user_age_cutoff`) so older accounts skip network calls completely.
* **Bounded caching & patch dependency:** Caches up to 2,048 entries in memory (512 on disk) with 30-day TTL for `≥ 30d` accounts and 7-day TTL for `< 30d` accounts, guards against screen-off fetches, updates visible comment headers live, and adds `userBadgesHooksPatch` as a dependency of `Modern UI`.

## [2.2.1](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.2.0...v2.2.1) (2026-12-29)

### 🔧 Improvements
* **Rolled back `v2.2.0` to `v2.1.0`:** Cleanly reverted the combined `v2.2.0` release (`dfecc3d` → `30810e8`), removing `BatteryStartupPatch`, `MutedFeedAudio`, `FeedBitmapOptimizer`, expanded `BatteryCleanup` eviction, `v2.2.0` animations, and the inline `👶` badge update while preserving everything through `v2.1.0`.

## [2.2.0](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.1.0...v2.2.0) (2026-12-29)

### ⚡ Performance Improvements
* **Disabled remaining zombie SDK components:** Set `android:enabled="false"` on residual AdMob/Meta/AppLovin init providers and zombie services (`AppKilledService`, `FullscreenAdService`, `TransportBackendDiscovery`) while leaving `FirebaseInitProvider` and `ComponentDiscoveryService` enabled.
* **Skipped idle boot/resume WorkManager spin-up:** Gated `BootBroadCastReceiver.c()` so Mail and Track WorkManager schedulers are skipped on boot and resume when mail checks and tracked posts are inactive.
* **Evicted all idle OkHttp pools on background:** Extended `BatteryCleanup.onHomeStopped` to evict idle connections across Joey's main client (`zd.r1.a`), JRAW (`e9.c.o -> k -> a`), and `YouTubePlayer.sYtOkHttpClient` with pool deduplication.
* **Skip muted feed audio (opt-in):** Toggle in Morphe Settings → Battery (default OFF) disables ExoPlayer audio track selection on muted inline feed videos and re-enables immediately before unmuting.
* **16-bit feed thumbnails (opt-in):** Toggle in Morphe Settings → Battery (default OFF) decodes opaque JPEG feed thumbnails (`≤ 1600 px`) in `RGB_565` while enforcing `ARGB_8888` on PNG/WebP/GIF/oversized images and fullscreen viewers.

### ✨ New Features
* **Inline `👶` new-account badge:** Replaced the colored `NEW · Xd` pill with an inline `👶` badge for accounts under 30 days old in comments, profiles, and the tag editor.
* **Elastic stretch overscroll:** GPU/RenderThread rubber-band vertical `scaleY` stretch at `RecyclerView` edges (all animations respect `ANIMATOR_DURATION_SCALE > 0`, Power Save mode, and clean up on detach; toggle in Morphe Settings → Animations, default ON).
* **Photo zoom-from-thumbnail:** Shared-element zoom entrance/exit from tapped thumbnails in `PhotoViewer` and `BaseAlbumActivity` (skipped for videos to avoid `TextureView` flicker).
* **Spring swipe-to-dismiss:** Velocity-preserving damped harmonic spring snap-back and dismiss with progressive scaling (`1.0 → 0.88`) and rounded corners (`0 → 24 dp`) in `ViewerDock`.
* **Rolling vote counter & smooth comment collapse:** Odometer-style rolling score transition on user votes only, plus comment `ItemAnimator` durations capped at `≤ 160 ms`.
* **Spring dialogs, jump FABs & shimmer placeholders:** Tactile spring entrances for `MorpheDialog` popups, directional pulses on jump/navigator/reply FABs, and subtle `LinearGradient` shimmer on network image misses (capped at 6 repeats).

## [2.1.0](https://github.com/Hikandy/Joey-Extended-Patches/compare/v2.0.0...v2.1.0) (2026-12-29)

### ✨ New Features
* **SponsorBlock auto-skip:** Automatically skips sponsored segments, self-promotions, interaction reminders, and optional intros/outros in Joey's native YouTube ExoPlayer using 4-char SHA-256 prefix lookups (`sponsor.ajay.app`), overlapping segment merging, and 64-entry LRU + 404 negative caching (Morphe Settings → YouTube player).
* **Horizontal video & GIF scrubbing:** Drag horizontally anywhere across videos and animated GIFs in `PhotoViewer` to seek smoothly with an adaptive span (15 s–90 s), translucent time/delta pill, 28 dp Predictive Back edge guard, and 1.4× horizontal lock.
* **Fast multi-thread video downloads:** Accelerates direct video and Reddit video/audio downloads in `DownloadService` with parallel HTTP/1.1 `Range` chunking via `FileChannel` (YouTube capped at 4 threads), Cancel handling, 429/non-Range fallback, and atomic `.fvpart` writes.
* **Album "Download all":** Batch-downloads full-resolution Reddit, Imgur, and Vgy albums via menu item or floating **Download all (N)** pill with progress notifications, duplicate-run guard, and per-album subfolders (`MediaStore` / SAF).
* **RES-style user tags & new-account badges:** Color-coded user tags (10 colors + optional note) across posts, comments, and profiles with tag manager in Morphe Settings → Links & User tags, plus Apollo-style `NEW · Xd` badges for accounts under 30 days old.

### 🐛 Bug Fixes
* **Sanitize share & copy links:** Strips tracking query parameters (`utm_*`, `si`, `fbclid`, `gclid`, `igsh`, `share_id`, `ref*`, `rdt*`) from shared and copied URLs while preserving functional parameters (`v`, `t`, `start`, `context`, `sort`, `q`, `#fragment`).
* **Escaped URLs & Markdown/HTML cleanup:** Repairs bogus backslash escapes (`\_`, `\-`, `\.`, `\[`, `\]`), bare `r/sub` / `u/user` hrefs, and escaped Markdown links in `HtmlDispaly` while leaving code blocks untouched.
* **Working `r/random` & `r/randnsfw`:** Replaces Joey's broken random subreddit endpoints with 30-minute cached, shuffled OAuth pools with screen-off guards and no immediate back-to-back repeats.
* **Streamable preview fix:** Prepends `https:` to protocol-relative (`//...`) Streamable thumbnail URLs so inline comment previews load cleanly.

## [2.0.0](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.34...v2.0.0) (2026-12-29)

### 🔧 Improvements
* **First public release & rebrand:** Rebranded from Mighty Morphing to **Joey Extended Patches** across Morphe bundle metadata (`patches/build.gradle.kts`), `settings.gradle.kts`, Problem Report strings/links, GitHub issue template, `README.md`, and banner/bundle artwork.
* **Author & credits:** Author set to **Hikandy** with full attribution to **ZoomSass** ([Mighty Morphing](https://github.com/ZoomSass/Mighty-Morphing)) and upstream GPLv3 license / Morphe `NOTICE` compliance.
* **Safe upgrade path:** Internal package IDs (`app.mightymorphing`), `SharedPreferences` keys, theme export format, and all 21 patch names remain unchanged so existing installs keep every setting, theme, backup, and patch selection.
* **Complete changelog & tooling:** Backfilled `v1.7.1`–`v1.8.34` in `CHANGELOG.md`, updated `PatchListGenerator.kt` to pick the newest `.mpp` artifact, and added `YouTube native player` and `API usage badge` to `ProblemReport.java`.

### ✨ New Features
* **YouTube native ExoPlayer patch:** Plays YouTube links directly in Joey's native player (adaptive DASH up to 4K, timestamp auto-seek, inline feed autoplay, position sync, Media Peek, native muxed downloads, 50 MB LRU cache, and age-restricted fallback).
* **Faster image loading:** Replaced UIL's legacy `HttpURLConnection` fetcher with OkHttp3 HTTP/2 + smart multi-threaded HTTP `Range` chunk downloading (Off / 2 / 4 / 8 / 16 threads for ≥ 1 MB images).
* **Media metadata badge & details sheet:** Translucent viewer pill + tappable details sheet on photos, videos, and GIFs (resolution, megapixels/aspect ratio, duration, exact/estimated size, codec/stream type, frame rate, audio stream, telemetry, URL copy, lazy EXIF).
* **Album & photo upgrades:** Horizontal album viewer with vertical swipe-to-dismiss, edge-handoff panning, fullscreen grid, rounded expandable captions, Super Zoom (20×+), and native Imgur album/gallery viewing.
* **Media uploads:** Restored video/GIF uploads in posts and comments with streaming S3 uploads, optional body text on media posts, and *Post as GIF (no sound)* toggle.
* **Smooth navigation & comment memory:** Android 13–16 Predictive Back, eliminated blank/white/Post #0 flashes on post open, instant scroll-position restore, 8-post LRU comment tree cache, and 50-post scroll memory.
* **Sidebar, search & feeds:** Live Reddit API usage pill, subscriber count in Join button (dead `0 online` hidden), working Trending feed (`/r/popular/rising`), 25/page paginated subreddit search with **Load 25 more**, and hide-read auto-pagination.

### ⚡ Performance Improvements
* **Expanded `Battery efficiency` patch:** Stops DataTransport/Crashlytics/Analytics/Billing/Ad SDK wakeups, gates WorkManager jobs, pauses feed video on background/lock across all feeds, eliminates polling loops, and caches hot reflection handles.

## [1.8.34](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.33...v1.8.34) (2026-12-29)

### ✨ New Features
* **Video & GIF metadata badge + details sheet:** Extends the translucent viewer pill and details sheet to ExoPlayer videos/looping GIFs and raw animated GIFs in `PhotoViewer` / `BaseAlbumActivity` (renamed toggle to *Media info badge* in Morphe Settings → Media).
* **Paginated subreddit search (25 at a time):** Limits sidebar subreddit search to 25 results per page with a bold **Load 25 more** row at the bottom featuring loading/retry states, deduplication, and recycled-holder listener restoration.

## [1.8.33](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.32...v1.8.33) (2026-12-29)

### ✨ New Features
* **Image metadata badge & details sheet:** Shows a compact translucent pill (`3840×2160 · 2.41 MB · PNG ⓘ`) on single photos and album pages fading cleanly with viewer controls and respecting *Hide controls on open* (default ON in Morphe Settings → Media).
* **Image details dialog:** Tapping the badge displays resolution, megapixels, aspect ratio, exact file size, magic-byte format detection, download telemetry (`HTTP/2`, chunk count, speed, or `Disk cache`), source host/URL with Copy URL, and lazy EXIF metadata.

## [1.8.32](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.31...v1.8.32) (2026-12-29)

### ⚡ Performance Improvements
* **OkHttp3 HTTP/2 image loader:** Replaced Universal Image Loader's legacy `HttpURLConnection` fetcher with an OkHttp3 client supporting HTTP/2 multiplexing and keep-alive connection pooling.
* **Image loader thread priority lift:** Raised UIL's thread priority from `1` (`Thread.MIN_PRIORITY`) to `4` so scrolling no longer starves image loads.
* **Multi-threaded HTTP `Range` downloading:** Splits images **≥ 1 MB** into parallel HTTP/1.1 connections when `Accept-Ranges: bytes` is advertised (**Off / 2 / 4 (default) / 8 / 16 threads** in Morphe Settings → Media), with 302 final-URL targeting, `429`/truncation retries, blocklisting, safe cleanup, and idle socket eviction.

## [1.8.31](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.30...v1.8.31) (2026-12-29)

### 🐛 Bug Fixes
* **Eliminated Post #0 flash on open:** Synchronously populates `CommentActivity`'s post-pager list in `Loa/e;.R()` when feed items are in memory so `ViewPager.setCurrentItem(w1)` selects the tapped post immediately without briefly rendering Post #0 or wasting an extra comments request.

## [1.8.30](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.29...v1.8.30) (2026-12-29)

### 🐛 Bug Fixes
* **Eliminated blank black page on post open:** Synchronously attaches the opened post's comment fragments (`Loa/g;.d0` and `CommentActivity.B3`) using safe `commitNowAllowingStateLoss()` fallback so Frame 1 renders real content.
* **Immediate Frame 1 comment rendering:** Runs `Lja/h;.j1(true)` immediately for the active visible post (skipping Joey's hardcoded 250 ms delay) and bypasses `CommentDefer` only for the visible post while keeping neighbors lazy.

## [1.8.29](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.28...v1.8.29) (2026-12-29)

### 🐛 Bug Fixes
* **Smooth native transitions & Predictive Back:** Replaced legacy `overridePendingTransition` calls on opaque screens (`SlidingBaseActivity`, `PhotoViewer`, `BaseAlbumActivity`, `GallaryActivity`, `QAActivity`) so Android native open/close and Predictive Back animations run cleanly.
* **Eliminated dark-mode white window flash:** Added day/night `morphe_window_bg` defaults to `baseThemeLight`, added `baseThemeLight.Media` with a black backdrop for media viewers, and applied each activity's theme canvas color on creation.
* **Fixed swipe-back translucency leaks:** Deferred transparent window wipes until a drag starts, guarded `Lv9/l;.b` against zero-offset drags, and restored opaque window state on cancelled drags (`Lv9/l;.c`, `PhotoViewer.D`, `ViewerDock.park`).

## [1.8.28](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.27...v1.8.28) (2026-12-29)

### ✨ New Features
* **Multi-post comment memory:** Expanded Joey's comment cache from 1 post to an **8-post LRU tree cache** (trimmed automatically on `onTrimMemory`) plus a **50-post in-memory scroll-position fallback map** (~3 KB) so older evicted posts still restore your saved comment position.

## [1.8.27](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.26...v1.8.27) (2026-12-29)

### 🐛 Bug Fixes
* **Instant comment scroll position restore:** Reopening a post with a remembered comment position now restores scroll position synchronously right after `setAdapter(...)`, eliminating the 1-frame jump from the top.

## [1.8.26](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.25...v1.8.26) (2026-12-29)

### 🐛 Bug Fixes
* **Predictive Back cross-activity animations:** Set `android:windowIsTranslucent="false"` on Joey's `baseThemeLight` style so child activities launch opaque and trigger Predictive Back animations across posts, subreddits, profiles, settings, search, and media (keeping transparent helper activities on `@style/baseThemeLight.Transparent`).

## [1.8.25](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.24...v1.8.25) (2026-12-29)

### ✨ New Features
* **Predictive Back navigation (Android 13–16):** Enabled `android:enableOnBackInvokedCallback="true"` with an event-driven `OnBackInvokedCallback` bridge across posts, subreddits, profiles, settings, search, and media while preserving drawers, profile search, Morphe Settings, and draft discard dialogs.

## [1.8.24](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.23...v1.8.24) (2026-12-29)

### 🐛 Bug Fixes
* **Working Trending tab in right sidebar:** Replaced Joey's shut-down `/api/trending_searches_v1` and `r/trendingsubreddits` endpoints with Reddit's working OAuth `/r/popular/rising` feed (`/r/popular/top?t=hour` fallback), with a 15-minute cache, 15-second refresh cooldown, and screen-off guard.

## [1.8.23](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.22...v1.8.23) (2026-12-29)

### ⚡ Performance Improvements
* **Zero API-usage wakeups while drawer closed:** `ApiUsage` tracks `MyDrawerLayout` visibility and skips UI runnables, `getIdentifier` lookups, and pill redraws while the left drawer is closed.
* **Removed `CommentDefer` polling loop:** Replaced the repeating 1.5s `postDelayed` loop on off-screen `ViewPager` neighbor fragments with event-driven attach/layout listeners, cached reflection, and a single-shot safety check.
* **Micro-optimizations across `SubredditJoinStats`, `ModernUi`, and `Sidebar`:** Deduplicated back-to-back `record()` calls, added O(1) chip-tag fast path, cached Material `Chip` reflection methods, skipped unchanged `ColorStateList` allocations, and throttled mid-scroll `Sidebar` deferrals to 64 ms.

### 🐛 Bug Fixes
* **Hide dead `0 online` labels:** Community Info drawer and subreddit listings now hide the dead `0 online` counter while keeping subscriber counts in the Join button.

## [1.8.22](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.21...v1.8.22) (2026-12-29)

### ✨ New Features
* **Subscriber count in Join button:** The Join / Joined chip on subreddit pages and tabs displays subscriber counts (e.g., `Join · 2.6M`) in both Modern UI and Classic Joey, reusing Joey's already-fetched metadata with zero extra API calls.

## [1.8.21](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.20...v1.8.21) (2026-12-28)

### ⚡ Performance Improvements
* **All feed screens pause/release video immediately:** Extended `BatteryCleanup` and `YouTubePlayer` pause/stop/resume hooks to `SubredditActivity`, `SearchActivity`, `UserProfileActivity`, and `MultiredditActivity` via `BaseActivity`.
* **Cancel pending YouTube autoplay on pause:** Backgrounding or locking cancels queued feed autoplay debounce runnables and blocks in-flight extractions if the screen locked mid-request.
* **Prefetch respects Battery Saver & metered data:** Speculative next-card YouTube metadata prefetch skips during Battery Saver, screen-off/locked, or metered cellular connections.
* **Cleanup & reflection caching:** Removed `Sidebar.diagnoseDrawer`'s delayed dumps, bounded `Undelete`'s cache to 128 LRU entries, cached hot reflection handles across extension classes, and reused scratch `RectF`/`int[]` buffers in `AlbumChrome`.

## [1.8.20](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.19...v1.8.20) (2026-12-28)

### ✨ New Features
* **Live Reddit API usage pill:** Shows your 10-minute rolling window usage (`used/limit`, e.g. `42/1000`) next to your username in the left sidebar header, turning amber at 70%+ and red at 90%+ or 429, with a tap breakdown and zero extra requests or timers (toggle in Morphe Settings → API usage).

## [1.8.19](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.18...v1.8.19) (2026-12-28)

### ✨ New Features
* **Expanded subreddit search results:** Sidebar subreddit search queries paginated `GET /subreddits/search?limit=100` (up to ~250 results across 3 pages) instead of Reddit's 5–10 result autocomplete cap, with single-word prefix fallback and NSFW preference support *(later refined to 25/page + "Load 25 more" in `v1.8.34`)*.

### 🐛 Bug Fixes
* **Reverted to Arctic Shift:** Restored the original inline Arctic Shift restore button, undoing the Reveddit browser link from `v1.8.18`.

## [1.8.18](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.17...v1.8.18) (2026-12-28)

### ✨ New Features
* **Replaced Arctic Shift with Reveddit:** Temporarily replaced the inline Arctic Shift button with a direct `reveddit.com` browser link while Arctic Shift's API was offline *(reverted in `v1.8.19`)*.

## [1.8.17](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.16...v1.8.17) (2026-12-28)

### ✨ New Features
* **Native Imgur album & gallery viewer:** Imgur `/a/`, `/gallery/`, `/t/`, `/r/`, and multi-image links open inside Joey's `IAActivity` viewer instead of bouncing to the browser.
* **Modern Imgur SEO slugs & live API:** Fixed album ID extraction for slug URLs like `/gallery/title-ID` and replaced Joey's defunct endpoint with Imgur's live `post/v1` + `v3` APIs (toggle **Imgur albums in viewer** in Morphe Settings → Media).

## [1.8.16](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.15...v1.8.16) (2026-12-28)

### 🐛 Bug Fixes
* **Horizontal album swipe-right dismiss:** Disabled Joey's `SlidingBaseActivity` swipe-back gesture when horizontal albums are active so swiping right navigates to the previous image (or pans a zoomed image) instead of dismissing the album.

## [1.8.15](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.14...v1.8.15) (2026-12-28)

### ✨ New Features
* **Horizontal album viewer:** Albums (`RedditGalleryActivity`, `IAActivity`, `VgyAlbumActivity`) swipe horizontally with a 12dp page gap and zoomed-image edge handoff (`GallaryActivity` and `QAActivity` stay vertical; toggle in Morphe Settings → Media).
* **Vertical swipe-to-dismiss:** Dragging up or down closes horizontal albums (blocked while zoomed in or touching chrome).
* **Grid & captions polish:** Tapping the `1 of N` counter pill opens the fullscreen grid overview, page changes sync the thumbnail strip immediately, and expanded captions use a rounded dark card.
* **Super zoom (albums & single photos):** Raises `SubsamplingScaleImageView` tile sharpness up to native DPI (max 480 DPI vs Joey's 160 DPI), unlocks 20×+ zoom (capped at 64×), sets 3× double-tap zoom (250 ms), and enables one-handed quick scale.

## [1.8.14](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.13...v1.8.14) (2026-12-28)

### ⚡ Performance Improvements
* **Skip primary YouTube range probe:** `ANDROID_VR` direct streams start immediately without a throwaway probe (~250–500 ms faster), with automatic single-retry fallback in `ab.c.c0(PlaybackException)`.
* **Faster ExoPlayer start buffer:** Lowered `DefaultLoadControl` `bufferForPlaybackMs` from 1500 ms to 500 ms and `bufferForPlaybackAfterRebufferMs` from 2500 ms to 2000 ms (keeping 5 s min / 15 s max).
* **Warm OkHttp HTTP/2 extraction:** InnerTube requests reuse Joey's `OkHttpClient` (`zd.r1.k()`) connection pool.
* **Faster feed debounce:** Reduced uncached YouTube feed settle debounce from 180 ms to 100 ms (cached: 40 ms to 30 ms).
* **Metadata prefetch:** Pre-fetches InnerTube JSON metadata (0 video bytes) for up to 1 adjacent visible YouTube card.
* **50 MB LRU disk cache:** Non-HLS YouTube streams cache via ExoPlayer's `SimpleCache` (`morphe_yt_exo`) for instant feed-to-fullscreen and scroll-back replay.

## [1.8.13](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.12...v1.8.13) (2026-12-28)

### 🐛 Bug Fixes
* **Smart centered-card feed autoplay:** In single-column feeds, autoplay selects the substantially visible playable video closest to vertical screen center instead of stopping on a short non-video post above it.
* **Faster, non-cancelling YouTube feed loading:** Repeated autoplay ticks for the same card/URL no longer cancel an active debounce or in-flight extraction; reduced settle debounce from 400 ms to 180 ms (cached: 80 ms to 40 ms).
* **Quicker transient retry & worker headroom:** Transient YouTube extraction failures cool down for 20 s instead of 5 min, and the extraction pool scaled to 3 idle-timeout threads.
* **Autoplay on feed resume & register fix:** Returning to the feed re-triggers autoplay for the centered playable card after 150 ms, and avoided clobbering `v0` in `Lx8/f0;.m()` for non-YouTube videos.

## [1.8.12](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.11...v1.8.12) (2026-12-27)

### 🐛 Bug Fixes
* **Fix Morphe patch loading:** Rebuilt release with `:patches:buildAndroid` (`classes.dex` included) and regenerated `patches-list.json` so Morphe loads the `v1.8.11` upload features cleanly.

## [1.8.11](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.10...v1.8.11) (2026-12-27)

### ✨ New Features
* **Video & GIF uploads restored:** Re-enabled the native `video/*` and `image/gif` file picker in both posts and comments/text-posts.
* **Streaming post media uploads:** Added `PostUpload` for direct streaming S3 uploads (32 KB buffer, 120s timeout, cancel support, magic-byte MIME detection including `.mov`/`video/quicktime`, and JPEG poster thumbnails).
* **Body text on media posts:** Added an optional multi-line body text field and a **Post as GIF (no sound)** toggle on the Submit Media tab, wired into `/api/submit` with draft-discard protection on Back.
* **Comment/text-post improvements:** `EditorUpload` streams `.mp4`/`.mov` video uploads and converts inline `reddit-media:` markers in self posts to `richtext_json`.

## [1.8.10](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.9...v1.8.10) (2026-12-25)

### ✨ New Features
* **Hold-to-preview (Media Peek) for YouTube posts:** Long-pressing a YouTube post thumbnail or card image plays the video directly inside Joey's Media Peek overlay via ExoPlayer, matching regular videos.
* **Lifecycle & fallback guards:** Releasing mid-extraction cancels cleanly without leaking a player; failures fall back to the static thumbnail instead of launching an external app.

## [1.8.9](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.8...v1.8.9) (2026-12-25)

### 🐛 Bug Fixes
* **Age-restricted YouTube links:** Detects 18+ age-gate responses without poisoning the `ANDROID_VR` bot-check cooldown, skips redundant unauthenticated retries, and opens fallback links externally in YouTube/browser (`ACTION_VIEW`) with a toast instead of Joey's broken `YtActivity` WebView embed.

## [1.8.8](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.7...v1.8.8) (2026-12-25)

### 🐛 Bug Fixes
* **Fix blank feed after "Temporary hide read" / "Hide read":** When hiding read posts clears all (or ≤ 3) loaded posts in a subreddit, multireddit, OC, or search feed, `HideReadPagination` resets the adapter cleanly, automatically loads the next page, or displays the empty-state view when no more pages exist.

## [1.8.7](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.6...v1.8.7) (2026-12-24)

### ⚡ Performance Improvements
* **Stop `DataTransport` & `FirebaseCrashlytics` wakeups:** No-ops `JobInfoScheduler.b(...)`, forces `DataCollectionArbiter` off, and disables crashlytics/analytics/ad/transport receivers and services in `AndroidManifest.xml`.
* **Tame WorkManager polling:** Enforces `batteryNotLow=true` on `MailSchedulerWorker` and `TrackSchedulerWorker`, skips/cancels `TrackSchedulerWorker` when 0 posts are tracked, and reschedules dynamically.
* **Coalesce duplicate YouTube extractions:** Deduplicates concurrent in-flight `YouTubePlayer.getOrExtract` calls per `videoId@maxHeight`.
* **Pause feed video on screen-off/background:** Hooks `HomeActivity` lifecycle and `BaseActivity.onWindowFocusChanged` to immediately pause/release feed ExoPlayer instances while paused or locked.
* **Cut 60–120 Hz `OnPreDrawListener` work:** Fast-paths `ViewerDock.adopt()`, disarms `ModernUi`'s `BannerWatcher` once settled/off-screen, and fast-paths `AlbumChrome.update()`.
* **Bounded thread pool:** Replaces `Executors.newCachedThreadPool()` in `Undelete.java` with `CommentMedia.idlePool(2)`.

## [1.8.6](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.5...v1.8.6) (2026-12-24)

### 🐛 Bug Fixes
* **YouTube URL parsing & backstop hook:** Handles Reddit Markdown backslash-escaped IDs (`\_` / `%5C_`), HTML `&amp;` entities, `attribution_link?u=...` wrappers, illegal `URI` characters, `www.m.`/`gaming.` subdomains, `/vi/`, `?vi=`, `/u/<user>/`, `youtu.be/watch?v=...`, and scheme-less links. Adds a backstop hook on `fb.a.I` (the sole `YtActivity` launcher) with bypass tracking to prevent loops.

## [1.8.5](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.4...v1.8.5) (2026-12-24)

### ✨ New Features
* **YouTube native downloads:** Tapping the download icon on a YouTube video (in fullscreen `PhotoViewer` or on feed post cards) downloads video + audio using chunked HTTP range requests, muxes adaptive tracks locally with zero re-encoding (`MediaExtractor`/`MediaMuxer`), and saves to Joey's download folder (with `MediaStore` fallback, custom filenames, progress notifications, and stale temp cleanup).

## [1.8.4](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.3...v1.8.4) (2026-12-24)

### 🐛 Bug Fixes
* **YouTube adaptive playback via `DashMediaSource`:** Builds an in-memory DASH MPD from YouTube's `initRange`/`indexRange`/`approxDurationMs`, fixing video freezing while audio continues after seeking/syncing between feed and fullscreen.
* **MP4 AAC preference & negative cache:** Prefers MP4 AAC (`mp4a`) over WebM Opus in the 96–192 kbps range and adds a 5-minute negative cache for unplayable/geo-blocked YouTube videos.

## [1.8.3](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.2...v1.8.3) (2026-12-24)

### 🐛 Bug Fixes
* **Sync YouTube playback position:** Uses a deterministic per-video synthetic URI (`https://morphe-yt.invalid/<videoId>.mp4`) so Joey's built-in playback position cache (`Lab/i`) syncs progress seamlessly between inline feed autoplay and fullscreen `PhotoViewer`.

## [1.8.2](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.1...v1.8.2) (2026-12-24)

### ✨ New Features
* **Inline YouTube feed autoplay:** Autoplays YouTube posts directly inside Joey's feed via `ZSimpleExoplayerView` + hardware-decoded ExoPlayer, respecting Joey's autoplay (Always / Wi-Fi only / Off) and mute settings with a scroll-settle debounce and safe cancellation (Morphe Settings → YouTube player → Autoplay YouTube in feed).

## [1.8.1](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.8.0...v1.8.1) (2026-12-24)

### 🐛 Bug Fixes
* **YouTube stream probing & PoToken headers:** Replaced HTTP `HEAD` probing with HTTP `GET` `Range: bytes=0-1023`, added `ANDROID` (`20.10.38`) + `visitorData`-bound `PotHelper` PoToken extraction with client headers, added a 10-minute cooldown when `ANDROID_VR` hits `LOGIN_REQUIRED`, and added mid-audio `Range` verification to prevent Error 153 fallbacks.

## [1.8.0](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.7.2...v1.8.0) (2026-12-24)

### ✨ New Features
* **YouTube native player:** Intercepts YouTube links from posts and comments (`watch?v=`, `youtu.be/`, `/shorts/`, `/embed/`, `/live/`, `m.youtube.com`, `music.youtube.com`) and plays them inside Joey's native `PhotoViewer` using hardware-decoded adaptive video + audio, HLS, or progressive MP4.
* **Preferred quality & auto-seek:** Defaults to **720p** (configurable: `360p`, `480p`, `720p`, `1080p`, `1440p`, `Max`) and automatically seeks to `?t=` / `&start=` / `#t=` timestamps.
* **InnerTube + PotHelper fallback:** Uses `ANDROID_VR` direct streams with offline `app.morphe.pot.helper` (or Morphe MicroG) PoToken fallback, `IOS` / `TVHTML5_SIMPLY_EMBEDDED_PLAYER` fallbacks, and automatic fallback to Joey's normal handler on failure.

## [1.7.2](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.7.1...v1.7.2) (2026-12-18)

### 🐛 Bug Fixes
* **Exact inline media aspect ratio:** Fixed inline GIFs and pictures in comments and post previews with unknown HTML dimensions stretching vertically into a square placeholder until drag-resized.
* **Dimension cache & relayout:** Cached decoded dimensions per URL (`KNOWN_SIZES` bounded LRU) to prevent layout jumps on rebind, fixed unloaded comment video decode height, and preserved per-tile aspect ratios in multi-image galleries.

## [1.7.1](https://github.com/Hikandy/Joey-Extended-Patches/compare/v1.7.0...v1.7.1) (2026-12-02)

### ✨ New Features
* **Fork patches added:** `Battery efficiency`, `Auto load sidebar` (with 350 ms settle debounce and account-scoped cache), `More link previews`, `Reply auto open keyboard` (with reply card expand keyboard fix), and `Download GIFs as .gif`.
* **Upstream Sync (`v1.7.0`):** Merged `Comment loading fixes`, `Media and tweaks`, Fonts window with `.ttf`/`.otf` import, left-side thumbnails, video/GIF Back button, Modern UI bottom toolbar fix, midnight rollover fix for seasonal banners, and redesigned Problem Report.

### ⚡ Performance Improvements
* **Initial `Battery efficiency` patch:** Blocks residual ad SDKs (AppLovin, Meta Audience Network, AdMob), Firebase/GMS analytics, DataTransport, Remote Config listeners/fetches, Crashlytics logging, Play Billing reconnects/pause checks, PiracyChecker, and Gfycat SDK; caps ExoPlayer feed video buffer (5 s min / 15 s max); unbinds `:filedownloader` when idle; adds `IdleThreadPool`, GIF 2× decode cap, cached hot `MorpheSettings` flags, reused draw objects, offscreen banner fast-exit, and `ViewerDock` per-frame caching.

### 🐛 Bug Fixes
* **Inline comment GIF autoplay:** Fixed inline comment GIF autoplay freeze when scrolling comments (`CommentGifWatcher`).
* **Auto load sidebar crash:** Fixed `Auto load sidebar` `ExternalLabel` crash.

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
