# <img alt="app icon" src=".github/assets/app_icon.svg" width="48" /> MPV UI
A media player for Android based on [mpv-android](https://github.com/mpv-android/mpv-android) aiming to provide a *nicer* user interface over the original.

Maintained by Rahul482694. This is a fork of the upstream mpvKt (Apache-2.0); licence text is unchanged. Everything upstream ships is here unchanged apart from the additions below.

[![Build](https://github.com/Rahul482694/mpvKt-Plus/actions/workflows/build.yml/badge.svg)](https://github.com/Rahul482694/mpvKt-Plus/actions/workflows/build.yml)

## What this fork adds

- **Online subtitles from Wyzie Subs.** In the player's subtitle sheet, *Download subtitles* searches [sub.wyzie.io](https://sub.wyzie.io) for the file that is playing: the file name is cleaned into a title, Cinemeta turns it into an IMDb id (with season and episode for series), and the results show language, format, release name, hearing-impaired flag and download count. The one you pick is saved beside the video file itself, in the same folder (internal storage, SD card or a download-manager folder such as 1DM), named `<video>.<lang>.srt` (language code and format vary), visible next to the video in a file manager, loaded into mpv straight away, and loaded again automatically when the same video is reopened after closing the app. Only if that folder cannot be resolved or is not writable does it fall back to the app-private `files/subtitles/` folder, and the toast says the actual location either way. A free key from [sub.wyzie.io/redeem](https://sub.wyzie.io/redeem) (1,000 requests a day) goes in Preferences -> Subtitles, or in the sheet the first time it is opened.
- **Media library home screen.** The home screen lists only the video files on the device (all video types, no audio) in a two-column grid (or a vertical list, switchable with the icon next to search and remembered) with thumbnails, duration badges, resolution and size, and a search field. Partly watched videos show a small plain progress bar under the title; finished or near-finished videos show a watched tick. Both are remembered across app restarts, and tapping a video resumes where it left off. Pick a file and Open file picker moved to icons in the top bar. Press and hold any video to enter multi-select mode with checkboxes, a contextual selection top bar (count, select-all, cancel, share one or many files, batch delete with one confirmation showing count and total size), and an overflow menu (play, play from start, mark watched/unwatched, file info, and single-file rename).
- **Direct links.** A floating button opens the Open URL dialog. If a link is already copied, it is pasted in automatically. Page links (YouTube and similar) are resolved with the bundled yt-dlp, which is warmed up and auto-updated from the nightly channel in the background when the home screen opens (never blocking playback), resolves with yt-dlp's current default YouTube clients, caches resolved links for a few hours so re-opening is instant, and keeps a working Cancel button with at most one format retry; if resolving fails with a stale extractor it updates yt-dlp and retries once. (update-on-launch approach inspired by Seal/YTDLnis, resolved-link caching by NewPipe, format selection by mpv's ytdl_hook). Settings → yt-dlp shows the current version, lets you choose the Nightly or Stable (normal) channel, update fully right away with Update yt-dlp now, and toggle weekly auto-update; separate video+audio formats play with the audio as an external track, and errors are shown as one short line; direct media links play as-is. Previously added links are saved under *Recent links* with a *Resume at hh:mm:ss* entry that continues where playback stopped, and finished links are marked watched.
- **In-app updates.** Every time the app opens (and from Settings → About → Check for updates), the app checks Rahul482694/mpvKt-Plus GitHub releases and, when a newer version exists, prompts to download and install the correct APK for the phone's ABI. Later hides the prompt for that session only; the next app open asks again until the update is installed. Offline checks fail silently.
- **In-player quality, audio and subtitles.** The top-right player controls open subtitle, audio and quality sheets directly during playback. For page links (YouTube and similar) the quality sheet lists the heights the source offers; tapping one re-resolves the same link at that height and resumes at the same position (paused stays paused), and the choice becomes the saved quality. HLS/DASH streams with several video variants switch variant in place. Local files show their fixed resolution instead of fake options. Audio/subtitle rows show language, codec and channels, the current track is marked, subtitles have an explicit Off row, and long-press still sets a secondary subtitle.
- **Background caching.** Network videos keep fetching ahead on disk while paused or while the app is in the background (foreground service with notification), so jumping forward inside the cached range is instant. The seekbar shows three levels: played in full solid colour with the thumb on it, cached-ahead in the same colour at about 50% opacity, and uncached as a faint track. Settings → yt-dlp has the Background caching toggle (on by default) and a 256/512/1024 MB cache size limit. Local files are not cached, and closing/stopping playback stops fetching.
- **Delete and rename act on the real file.** Delete removes the actual file from storage (not only its MediaStore row, which on Android 10 could leave the file behind) and only reports the freed size after verifying both the file and the row are gone. There is one confirmation: Android's consent dialog when Android requires it, otherwise the app's own dialog. A one-time broad-access grant (manage-media on Android 12+, all-files on Android 11+, from Settings or the long-press menu) removes the per-file Android dialog; on Android 10 `requestLegacyExternalStorage` plus `WRITE_EXTERNAL_STORAGE` handles primary storage directly and Android's per-file Allow dialog remains the fallback. Rename renames the real file and keeps the watched/progress state under the new name.
- **Its own package id**, `io.github.rahul482694.mpvkt`, so it installs next to an F-Droid or Play copy of mpvKt instead of replacing it (kept unchanged across the MPV UI rename so existing installs update in place).

## What's new in 1.1.21
- **Optional extra format support packs (*Settings → Extra format support*)**: Keeps the base APK light while offering on-demand open-source packs (**International Subtitle Fonts**, **Anime4K Shaders**, and **Autocrop & Deband Helper Script**) with size shown before download, progress, delete support, and persistence across app updates. Playback failure dialog offers one-tap **SW decoder** retry and points to Extra format support.
- **Clean newspaper-style update dialog**: Big `"Update available — vX"` headline, bold **What's New** and **Bug Fixes** sections with rendered bold text and clean bullets, small bottom footer (current version, size, release date), persistent **Later** dismissal per version, and zero raw markdown tables, SHA hashes, commit hashes, or package metadata.
- **Smaller APK without losing features**: Enabled `isShrinkResources = true`, filtered ~80 unused third-party locales down to the app's 7 languages, excluded dead protobuf/Kotlin metadata, and removed an accidental `detekt-gradle-plugin` runtime dependency.
- **A-B repeat + per-video playback speed**: A-B Loop moved cleanly inside the 3-dots **More** menu with A/B markers and highlighted range on the seekbar. Playback speed is now saved and restored automatically per video alongside subtitle delay and track choices.
- **In-app yt-dlp downloader**: Download button in the player top bar, *Open URL* dialog, and *Recent links* opens a full customisation sheet (video heights/codec/fps/size, audio track/language, audio-only MP3/M4A/Opus, subtitles including auto-generated, editable filename, folder picker, remembered defaults). Background `DownloadService` with progress/speed/pause/resume/cancel notifications, auto-merge, MediaStore scan, and a **Downloads** queue/history screen with retry.
- **Playlist queue + natural-order auto-next**: Tap the playing video title to search all storage videos and build a persistent numbered queue (`1, 2, 3`). Same-folder auto-next uses natural episode order (`2 < 10`, `S01E02 < S01E10`), shows a `"Next: <title>"` pill with Cancel near the end, and yields to the manual queue. **Prev/Next buttons stay hidden** for single videos with no blank gap.
- **Hidden private folder (`.mpvui`)**: Long-press the **"MPV UI"** title on Home to set/enter a 4-digit PIN (zero visible button/menu/search entry; wrong PIN returns silently to Home; auto-locks when leaving the folder or app). Moves videos into single-file **Android Keystore AES-256-CTR** encrypted `.mpvui` containers with on-the-fly seekable Range proxy decryption — unplayable outside MPV UI.
- **Automatic Skip Intro / Recap / Outro buttons (Netflix style)**: Resolves timings automatically from embedded chapters → TheIntroDB v3 → AniSkip v2 (via Jikan), cached offline. Button only (never auto-skips), auto-hides after 3s if ignored, reappears with controls inside the window, and disappears once past the segment.
- **Hidden Developer options (Samsung style)**: Tap version 7 times in *Settings → About* to unlock live stats overlay toggle, raw `mpv.conf` editor, app/mpv/yt-dlp/crash log viewer & exporter, yt-dlp manual command runner, cache sizes & clear buttons, guarded resets, Wyzie key tester, and update dialog preview.
- **Full movie/show/episode details (*File info → Show full details*)**: Newspaper layout with poster, rating, genres, plot, director, cast with photos, and episode stills/air date/overview using zero-key public APIs (**Cinemeta + TVMaze**, since official TMDB v3 requires an API key). Quiet Wi-Fi prefetch, 30 MB / 7-day LRU cache, automatic cleanup on delete/move-to-private, cache preservation on rename, and a picker for multiple matches.
- **Fixed Ambient / dynamic lighting everywhere**: Separated Compose live stats overlay above `AmbientBackdrop` and `SurfaceView`, removed `Crossfade` double-alpha flicker, added 5-stop EMA color smoothing and black-frame hold, excluded stats corner and OSD white pixels from `PixelCopy` sampling, fixed exact `Float` letterbox/pillarbox geometry across rotations, and added frame-0 retries while paused.
- Version 1.1.21 (`versionCode` 23).

## What's new in 1.1.20
- **Fixed Wyzie API key removal**: Clearing the key field now keeps the **Save** button enabled, adds a quick clear (`X`) button and a **Remove key** button, deletes the stored key from preferences when saved empty, and keeps both *Preferences → Subtitles* and the in-player subtitle download sheet reactively in sync (reopening the app no longer brings back a removed key).
- **Much faster direct video link playback**: Moved on-disk stream cache pruning off the main thread onto `ioScope`, removed the coroutine/ticker/double-SharedPreferences round-trip before launching direct links, and tuned fast-start mpv options (`demuxer-lavf-probesize=1048576`, `demuxer-lavf-analyzeduration=1.0`, `cache-pause-initial=no`, `cache-pause-wait=0.5`, `audio-wait-open=0`, `network-timeout=15`, HTTP auto-reconnect). Tracks/captions still load after playback starts, and the HQ button stays hidden for direct links, local files, and torrent streams.
- **Direct in-app torrent streaming (WebTorrent-style)**: Powered by open-source `libtorrent4j` (`2.1.0-38`, MIT) — no external server, no account, and no API key. Open `magnet:` links (pasted in *Open URL* or via `ACTION_VIEW`) or pick `.torrent` files directly; multi-file torrents show a video picker; pieces download in streaming order with a local `127.0.0.1` HTTP Range proxy so playback starts before the download finishes and seeking reprioritizes the target pieces immediately. A compact live pill in the player shows connected peers, download speed, and buffered %. Temporary data lives under `cacheDir/torrent-stream-cache/` with a hard **1.5 GB cap**, 24-hour orphan cleanup, and automatic deletion on stop/exit.
- **View toggle + nested Folder view**: The view icon beside search opens a menu to switch between **Grid**, **List**, and **Folder** views (remembered across restarts). Folder view shows the real nested folder tree — only folders containing videos (directly or in subfolders, zero empty folders) — with recursive video counts, one-level-at-a-time Back navigation, breadcrumb header, and full multi-select, delete, rename, share, and playback inside folders.
- **Sort & filter button**: A new button beside the view toggle (always visible, including during search) lets you sort by **Date** (newest/oldest), **Name** (A–Z/Z–A), **Size** (largest/smallest), or **Duration** (longest/shortest) and filter by **All / Unwatched / In progress / Watched** in Grid, List, Folder, and search results. Both choices persist across restarts.
- Version 1.1.20 (`versionCode` 22).

## What's new in 1.1.19
- **Fixed video lag & frame skipping**: Removed permanent per-frame `estimated-frame-number` / `time-pos` JNI observers from `VideoSettings` (Frame Nav now polls lightly on demand only while open), and rewrote `Ambient` to sample via GPU `PixelCopy` instead of stalling `libmpv` with `mpv.grabThumbnail()` during playback.
- **Fixed Ambient in landscape**: Crops out the black letterbox/pillarbox bars from the `PixelCopy` sample before blurring so landscape pillarboxed/letterboxed videos emit real matching colored glow instead of blurring black bars.
- **Fixed Frame Nav & web theme colors**: Replaced the hardcoded light-blue `Frame: X/Y` counter color with the active `MaterialTheme.colorScheme.primary` theme color, added a sleek compact circular slider thumb + slim track, and matched the local web gallery accent to the purple theme.
- **Fixed Local server Wi-Fi broadcasting & Chrome access**: Bound the RFC 6762 mDNS responder explicitly to the active Wi-Fi/hotspot `NetworkInterface` with unicast (`QU`) replies and 30s keepalives. Made the guaranteed-working LAN URL (`http://<ip>:8080`) the primary `Open` / `Copy link` action so Android Chrome never hits `DNS_PROBE_FINISHED_NXDOMAIN`, while keeping the custom `.local` name (`http://mpvui.local:8080`) right below with its own Copy button for Mac, iPhone, Windows 10/11, Linux, and Smart TVs.
- Version 1.1.19 (`versionCode` 21).

## What's new in 1.1.18
- **Frame Nav & Video Screenshot (More menu → Tools)**: Enter a clean full-screen Frame Nav overlay with a centered `Frame: X/Y` counter, horizontal drag or slider scrubbing across the entire video frame by frame, previous/next frame buttons with hold-to-repeat, and instant PNG screenshot capture saved straight to `Pictures/MPV UI` via `MediaStore` (visible immediately in Gallery on Android 7–16, zero UI overlays).
- **Mirror, Flip Vert & Ambient (More menu → Tools)**: Clean Material 3 quick-tool tiles inside the 3-dots More menu for horizontal flip (`Mirror`, `hflip`), vertical flip (`Flip Vert`, `vflip`, automatically switches zero-copy `mediacodec` to `mediacodec-copy` while active so hardware-decoded videos actually flip), and `Ambient` blurred glow inside letterbox/pillarbox bars (persisted across sessions).
- **Local Media Server (Settings → Local server)**: Broadcast your device's video library over local Wi-Fi or hotspot with a custom `.local` hostname (e.g. `http://mpvui.local:8080`) using a built-in RFC 6762 mDNS responder and NSD registration. Open to everyone on the local network with no password and **strictly read-only** (`GET`/`HEAD` only, HTTP Range seeking, dark offline web gallery with thumbnails & player — never modifies your files, watch history, or playback progress).
- Version 1.1.18 (`versionCode` 20).

## What's new in 1.1.17
- **Rebranded to MPV UI**: Updated the app name everywhere user-facing — home screen top bar, launcher label, About screen, update prompts, settings/permission toasts, clipboard error label, crash log filename, User-Agent headers, privacy policy, README, Fastlane metadata, and GitHub release APK filenames/titles (`MPV-UI-v1.1.17-*.apk`).
- **Same theme, fonts, UI, and seamless updates**: Colors, typography, icons, layout, and `applicationId` (`io.github.rahul482694.mpvkt`) are unchanged so existing installs update in place with all settings, playback history, subtitle delays, and Wyzie keys preserved.
- Version 1.1.17 (`versionCode` 19).

## What's new in 1.1.16
- **Per-video memory for subtitle delay and tracks**: Automatically saves and restores subtitle delay (primary and secondary, rounded to exact milliseconds), audio track, and primary + secondary subtitle tracks (including explicit *Off*) for each video whenever reopened. Track and delay changes save automatically with debouncing and apply cleanly after external/Wyzie/network tracks load without overriding manual choices made during playback.
- **Proper multi-select in the media library**: Long-press any video to enter selection mode, tap to select/deselect more, with checkboxes on both grid cards and list rows, a contextual top bar showing selection count, Select all, Cancel, Share (single or multiple via `ACTION_SEND_MULTIPLE`), batch Delete (one confirmation showing count and total size), and an overflow menu with Play, Play from start, Mark watched/unwatched, File info, and single-file-only Rename. On Android 10, batch delete removes the real file first under legacy storage with per-file consent fallback and never deletes the MediaStore row while the real file remains. On Android 11+, one system delete dialog covers all selected files. Every real file is verified gone and any failure is honestly reported.
- **Instant start for yt-dlp links**: Adds an in-memory LRU resolve cache in front of the persistent cache, background prefetching with in-flight deduplication as soon as a valid yt-dlp/YouTube link is entered or pre-filled in the URL dialog, immediate frame-1 audio attachment, deferred post-start loading of captions and extra audio tracks (with background track enrichment if missing), and faster yt-dlp flags (`--playlist-items 1`, `--no-check-formats`, `--retries 1`) while keeping the fast NewPipe YouTube path intact.
- **Release cleanup & links**: Removes the debug APK from GitHub Releases (publishing only signed `arm64-v8a` and `armeabi-v7a` APKs), points custom buttons documentation links to `Rahul482694/mpvKt-Plus`, and bumps to version 1.1.16 (`versionCode` 18).

## What's new in 1.1.14
- Downloaded Wyzie subtitles are saved beside the video file, in the same folder — internal storage, SD card and download-manager folders (such as 1DM) included — named `<video>.<lang>.<format>`, visible next to the video, instead of the hidden app-private folder. The toast names the saved file. If the video's folder cannot be resolved or is not writable, the subtitle falls back to the app-private `files/subtitles/` folder and the toast says so with the actual path; it never claims beside-video when it is not.
- Reopening the same video after closing the app loads that subtitle again automatically (remembered mapping, with a same-folder scan as backup).
- The app now lives in Rahul482694/mpvKt-Plus: every in-app GitHub link and the update check point there, and the About version always matches the build version.
- Version 1.1.14 (versionCode 13).

## What's new in 1.1.10
- Delete flow order fixed (found testing 1.1.9 on Android 10): Android's Allow dialog is now the first and only confirmation, with no error toast before it and no extra write-permission dialog; tapping Allow completes the deletion in the same flow, and only then is success reported. Previously the app tried deleting first, could remove the MediaStore row while the file stayed in storage, reported "Not deleted", and only then showed the Allow dialog.
- Player top-right buttons (chapters, subtitles, audio track, video quality, more) now have proper labels for accessibility and automation; previously they were unlabelled icons.
- Quality sheet is scrollable and height-capped, so in landscape every quality (2160p down to 144p) is reachable by scrolling instead of rows overlapping past the bottom of the screen.
- Audio/subtitle track names are cleaned: when mpv reports a raw stream URL as the track title (the googlevideo query-string pile of text), the row now shows a clean label like "Audio #1 (eng) · opus · stereo · 48 kHz"; real human-readable titles are kept, and long titles ellipsize at two lines.
- YouTube auto-generated subtitles now appear: videos whose only captions are YouTube's speech-recognition track (plus its auto-translations into the phone's language, English and Hindi) previously showed no subtitles at all, because auto-generated tracks were filtered out. Subtitle rows show a clean name only, like "English (auto-generated)" — no URLs or codec text. Works on both the NewPipe and yt-dlp resolve paths, and quality switches keep the tracks.
- Every YouTube audio track now appears in the audio sheet exactly like YouTube's own menu — original, officially dubbed, auto-dubbed (AI), descriptive and secondary — with clean language names ("English (original)", "Hindi", "Hindi (auto-dubbed)"), instead of only the original audio. Tapping a language switches in place, keeping position, quality and subtitles; a quality switch keeps the chosen language. Works on both the NewPipe and yt-dlp resolve paths.
- Emulator test updated for the one-confirmation delete flow and the quality button; login/DRM/rate-limited sources are reported as expected skips instead of failures.
- Version 1.1.10 (versionCode 12).

## What's new in 1.1.9
- Delete fixed: the real file is removed from storage and verified gone (previously it could disappear from the list but stay in storage), with one confirmation instead of app + Android dialogs. Rename renames the real file and keeps progress; duplicate copies with the same name and size both show.
- Update prompt on every app open when a newer GitHub release exists; Later only hides it for that session.
- In-player quality control (re-resolve page links at the chosen height, switch HLS/DASH variants, fixed notice for local files), plus direct audio/subtitle sheets with codec/channel details and a subtitle Off row.
- Background caching for network videos (disk cache, fetching continues while paused/backgrounded), cached range on the seekbar at about 50% opacity, toggle and size limit in Settings → yt-dlp.
- Version 1.1.9 (versionCode 11).

## What's new in 1.1.8
- YouTube links now resolve with the NewPipe Extractor (the extractor the NewPipe app uses) instead of yt-dlp, so playback starts much sooner; yt-dlp still handles other page links.
- Updated player controls, sheets, subtitle tracks and playback service.
- Version 1.1.8 (versionCode 10).

## What's new in 1.1.7
- Updated player and playback service (MediaPlaybackService, PlayerActivity, gestures, seekbar and player view model).
- Updated network-stream handling and home screen (direct links, Recent links and resume).
- Updated yt-dlp settings screen and audio/advanced preferences.
- Subtitle file-name parsing and in-app update handling refreshed.
- Version 1.1.7 (versionCode 9). The media library, Wyzie subtitles and yt-dlp features above are unchanged in purpose.

## Additional features
- Nicer player UI
- Better playback history implementation
- Easier customization
- Sleep timer, Speed presets
- Smoother PiP

## Showcase

<img src="/fastlane/metadata/android/en-US/images/phoneScreenshots/1_en-US.png" width="24%" /> <img src="/fastlane/metadata/android/en-US/images/phoneScreenshots/2_en-US.png" width="24%" /> <img src="/fastlane/metadata/android/en-US/images/phoneScreenshots/3_en-US.png" width="24%"> <img src="/fastlane/metadata/android/en-US/images/phoneScreenshots/4_en-US.png" width="24%" />
<img src="/fastlane/metadata/android/en-US/images/phoneScreenshots/5_en-US.png" width="49%" /> <img src="/fastlane/metadata/android/en-US/images/phoneScreenshots/6_en-US.png" width="49%" />
<img src="/fastlane/metadata/android/en-US/images/phoneScreenshots/7_en-US.png" width="49%" /> <img src="/fastlane/metadata/android/en-US/images/phoneScreenshots/8_en-US.png" width="49%" />

## Installation
Download the APK from this fork's [Releases](https://github.com/Rahul482694/mpvKt-Plus/releases): `MPV-UI-v<version>-arm64-v8a.apk` for most phones, `armeabi-v7a` for older 32-bit devices. Android 7.0 or newer.

Upstream builds are available from the official sources listed below:

[<img src="https://fdroid.gitlab.io/artwork/badge/get-it-on-en.svg" height="80">](https://f-droid.org/en/packages/live.mehiz.mpvkt/)
[<img src="https://gitlab.com/IzzyOnDroid/repo/-/raw/master/assets/IzzyOnDroid.png" height="80">](https://apt.izzysoft.de/fdroid/index/apk/live.mehiz.mpvkt)
[<img src="https://play.google.com/intl/en_us/badges/static/images/badges/en_badge_web_generic.png" height="80">](https://play.google.com/store/apps/details?id=live.mehiz.mpvkt)

## Building and releases
This fork's work lives on the `media-library` branch; `main` is left untouched. Pushing to `media-library` runs the Build and emulator-test workflows. Tagging a version (for example `v1.1.21`) on `media-library` triggers the workflow that builds the signed arm64-v8a and armeabi-v7a APKs and publishes them on the Releases page. Current version: 1.1.21.

## Acknowledgments
- [mpv-android](https://github.com/mpv-android) for the base mpv library to use for this project.

<!-- CI: Build and Media library emulator test run on pushes to media-library. -->

## Licence note

From 1.1.8 the app includes NewPipe Extractor (GPL-3.0), so builds that are shared must be distributed under GPL-3.0.
