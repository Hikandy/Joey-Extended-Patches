# Joey Extended Patches

![Joey Extended Patches](banner.png)

Extended patches for **Joey for Reddit `2.1.6.5`**, compatible with **Morphe**. Maintained by **Hikandy** as a community fork of [Mighty Morphing](https://github.com/ZoomSass/Mighty-Morphing) by **ZoomSass**.

## Install in Morphe

Click below to add **Joey Extended Patches** directly to your Morphe sources:

https://morphe.software/add-source?github=Hikandy/Joey-Extended-Patches

> **Upgrading from Mighty Morphing?** All internal settings keys, themes, backups, and patch selections stay intact — no data loss or reconfiguration needed.

See the full version-by-version history in [CHANGELOG.md](CHANGELOG.md).

## Included Patches

<!-- PATCHES_START EXPANDED -->
- <span style="color:#d85a45">**Arctic Shift restore:**</span> Adds a Restore button to removed and deleted comments, and to removed posts on the comments screen, that brings back the archived text from Arctic Shift. Nothing is fetched until you tap it. Works with Modern UI or Classic. Turn it on in Joey Settings - Morphe Settings.
- <span style="color:#d85a45">**Auto load sidebar:**</span> Loads the subreddit sidebar automatically with a 350 ms settle debounce for ViewPager swipes and an account-scoped in-memory cache so revisiting recent tabs does not re-fetch sidebar info.
- <span style="color:#d85a45">**Backup and restore:**</span> Saves your Joey and Morphe settings to a file. Access via Joey Settings - Morphe Settings.
- <span style="color:#d85a45">**Battery efficiency:**</span> Stops background ad SDK initializers/providers (AppLovin, Meta Audience Network, AdMob), Firebase/GMS analytics, DataTransport job scheduling/services, Crashlytics data collection and breadcrumb/key logging, Remote Config listeners/fetches, per-request analytics regex matching, Play Billing reconnects and pause checks, PiracyChecker, and the defunct Gfycat SDK; skips Boot/WorkManager spin-up when mail checks and tracked posts are idle; enforces battery-not-low constraints on Mail/Track WorkManager polling; tightens ExoPlayer feed video buffering (5 s min / 15 s max), pauses/releases feed video immediately on screen-off or background, evicts idle OkHttp pools (including JRAW and YouTube), and unbinds the :filedownloader process after downloads finish. Also adds opt-in Battery toggles in Morphe Settings to skip muted feed audio and use 16-bit RGB_565 feed thumbnails.
- <span style="color:#d85a45">**Comment loading fixes:**</span> Loads replies that stay hidden when Reddit will not open them. Based on the Patcheddit fix. Also has two options, off by default, in Joey Settings - Morphe Settings: Wait out rate limit (when Reddit says you've made too many requests, Joey shows how long to wait and stops retrying until then) and Load comments for current post only (neighbouring posts load when you swipe to them). Not needed if you use Log in with your own client ID.
- <span style="color:#d85a45">**Editor image and GIF upload:**</span> Uploads images, GIFs, and videos straight to Reddit in posts, comments, and edits (streaming S3 uploads with JPEG video thumbnails). Adds optional body text on media posts and a Post as GIF toggle for videos. Also adds keyboard GIF upload and explains subreddit comment media rules.
- <span style="color:#d85a45">**Fix adaptive icon:**</span> Fixes the inverted colours in Joey's themed launcher icon. Fix by IchinichiQ.
- <span style="color:#d85a45">**Fix login page:**</span> Makes Reddit's login page load and work properly inside Joey.
- <span style="color:#d85a45">**Inline comment media:**</span> Shows GIFs, pictures, subreddit emojis and Reddit videos in comments instead of links. Tap to open, drag left or right to resize. YouTube links get a 16:9 preview with the title. Extra settings in Joey Settings - Morphe Settings.
- <span style="color:#d85a45">**Log in with your own client ID:**</span> Lets Joey log in with another app's client ID, for when Joey's own login stops working. Normal option here is to sign in to RedReader once, then paste the App ID from Reddit's "you authorized an app" email into this patch's settings in expert mode.
- <span style="color:#d85a45">**Media and tweaks:**</span> Your own download names and folder, full screen media, horizontal album viewer with vertical swipe-to-dismiss, thumbnails, grid and expandable captions, Telephoto/Sync-style super zoom, horizontal video/GIF scrubbing, batch album 'Download all', fast multi-thread video downloads, smooth swipe-to-dismiss on photos, OkHttp3 HTTP/2 + multi-thread chunked image downloads, and a media metadata badge (photos, videos & GIFs) with full details. Also adds RES-style user tags and inline baby face (👶) new-account badges, share/copy link tracking-parameter stripping, escaped Markdown/URL and Streamable preview fixes, working r/random & r/randnsfw, smooth animations (elastic stretch overscroll, photo zoom-from-thumbnail, spring swipe-to-dismiss, rolling vote counter, crisp comment collapse, spring dialogs & jump FABs, shimmer loading placeholders), turns off Joey's first-run tips, opens the keyboard automatically for homepage and comment search, paginates subreddit search to 25 results per page with a 'Load 25 more' button, and adds subreddit suffix filters with filters you can switch on or off without deleting them. Works with Classic Joey or Modern UI. Options can be switched off in Joey Settings - Morphe Settings.
- <span style="color:#d85a45">**Modern UI:**</span> A cleaner layout, on by default. 12 new themes plus Joey's originals, a Theme Manager to make and share your own, card or compact posts, icon packs, fonts, and editors for post buttons, the info line, text formatting and subreddit bars. Joey's own themes are off while it's on, and Classic Joey can be switched back on any time. Settings in Joey Settings - Morphe Settings.
- <span style="color:#d85a45">**More link previews:**</span> Removes Joey's 4-link preview limit in posts and comments, with an option to pick a preset, custom cap, or Unlimited in Joey Settings - Morphe Settings.
- <span style="color:#d85a45">**Open Reddit share links:**</span> Opens Reddit share links straight to the right post or comment in Joey. For links from other apps, tick all links in Android Settings - Apps - Joey - Open by default.
- <span style="color:#d85a45">**RedGifs with sound:**</span> RedGifs clips play with their sound, in HD when it's available.
- <span style="color:#d85a45">**Reply auto open keyboard:**</span> Opens the keyboard automatically when replying to a comment or post, or editing a comment.
- <span style="color:#d85a45">**Seasonal sidebar banner:**</span> Shows a picture in the sidebar header that changes with the season, or one you choose. If you set it back to Joey's image, any picture Joey had already saved is still there and gets used again.
- <span style="color:#d85a45">**Show/Hide:**</span> Choose which comment editor buttons, sidebar entries, subreddit toolbar items and post actions show, and drag to reorder them. What doesn't fit on a post goes in its menu. Settings in Joey Settings - Morphe Settings.
- <span style="color:#d85a45">**Skip ads and checks:**</span> Removes ads everywhere and also drops the Play Store install check and crash reporting.
- <span style="color:#d85a45">**Splash Screen:**</span> Logo inspired by u/otheast. Change the logo, colours and animation, follow your theme, or turn the splash off, in Joey Settings - Morphe Settings.
- <span style="color:#d85a45">**YouTube native player:**</span> Plays YouTube links from posts and comments in Joey's native ExoPlayer viewer with SponsorBlock auto-skip, centered-card feed autoplay (100 ms settle debounce), OkHttp HTTP/2 extraction, metadata prefetch, 50 MB LRU disk cache, auto-retry on playback error, hold-to-preview (Media Peek), timestamp auto-seek, configurable quality (default 720p), optional PotHelper PoToken support, and native downloads (with audio) from the viewer and post download icons. Extra settings in Joey Settings - Morphe Settings.

<!-- PATCHES_END -->

## Highlights Over Upstream Mighty Morphing (v1.7.0)
- **YouTube native player:** Plays YouTube links from posts and comments inside Joey's native ExoPlayer (adaptive DASH up to 4K, auto-seek timestamps, inline feed autoplay with position sync, hold-to-preview Media Peek, native downloads with muxed audio, 50 MB LRU cache, and external fallback for age-restricted videos).
- **Faster media loading & metadata:** OkHttp3 HTTP/2 + smart multi-threaded HTTP `Range` chunk downloads (`Off / 2 / 4 / 8 / 16` threads for ≥ 1 MB images), plus translucent metadata pills & tappable details sheets for photos, videos, and GIFs (resolution, duration, exact/estimated size, codec, frame rate, audio stream, transfer speed, URL copy, lazy EXIF).
- **Album, zoom & Imgur upgrades:** Horizontal album viewer with vertical swipe-to-dismiss and edge-handoff panning, fullscreen grid, rounded expandable captions, Telephoto/Sync-style Super Zoom (20×+), and native Imgur album/gallery viewing.
- **Restored uploads:** Video and GIF uploads in posts and comments via streaming S3 uploads, optional body text on media posts, and *Post as GIF (no sound)*.
- **Navigation & comment memory:** Android 13–16 Predictive Back, eliminated blank/white/Post #0 flashes on post open, instant scroll-position restoration, 8-post LRU comment tree cache, and 50-post scroll-position memory.
- **Sidebar, search & feeds:** Live Reddit API usage pill next to your username, subscriber counts in the Join button (dead `0 online` hidden), working Trending feed (`/r/popular/rising`), 25/page paginated subreddit search with **Load 25 more**, and hide-read auto-pagination.
- **Battery & CPU efficiency:** Blocks background ad/analytics/DataTransport/Crashlytics/Billing SDK wakeups, gates WorkManager jobs, pauses feed video on background/lock across all feeds, removes polling loops, and caches hot reflection handles.

## Credits
- **ZoomSass ([Mighty Morphing](https://github.com/ZoomSass/Mighty-Morphing)):** Original creator of Mighty Morphing Patches — Modern UI, Theme Manager, inline comment media, media viewer, Problem Report, Show/Hide, backup/restore, Arctic Shift restore, and much of the foundation this fork builds upon.
- **Morphe:** The patcher these patches are compatible with.
- **Patcheddit:** The collapsed replies fix and login page fix are based on its patches.
- **Infinity for Reddit:** Inline comment media reads Reddit's gallery and emoji data in the same style.
- **Arctic Shift:** Restore uses Arthur Heitmann's [Arctic Shift](https://github.com/ArthurHeitmann/arctic_shift) archive.
- **NewPipe / InnerTube & PotHelper:** YouTube stream extraction uses InnerTube client flows with optional `app.morphe.pot.helper` PoToken support.

## Feedback & Issues
- Found a bug or have a feature request? Open an issue on [GitHub Issues](https://github.com/Hikandy/Joey-Extended-Patches/issues).
- If you appreciate the original Mighty Morphing patches that made this possible, check out [ZoomSass's repository](https://github.com/ZoomSass/Mighty-Morphing).

## License
- **Joey Extended Patches** is licensed under the [GNU General Public License v3.0](LICENSE) and includes the Morphe [NOTICE](NOTICE).
