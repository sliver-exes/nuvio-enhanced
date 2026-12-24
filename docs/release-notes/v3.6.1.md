## Changed behaviour
- HTTPS certificates are now checked on public servers. Local network addresses still work as before. A new Android setting, "Allow untrusted HTTPS certificates", lets you use servers with broken certificates.
- No subtitle is shown automatically when none of your preferred languages exists.
- Exit now closes the app instead of killing it.
- Streams without a binge group now get one from their release details, so next-episode picks can differ.

## Fixed

### Playback
- Black screen with audio on 4K Dolby Vision files now recovers by retrying decoders and then switching player.
- Video files served at a .m3u8 address start quickly instead of loading for a long time or failing.
- HLS streams switch to another quality when one rendition's segment is missing, and quality variants work when the stream URL has a token.
- Live streams opened from addons no longer leave a resume entry in Continue Watching.
- If a stream dies right after the resume seek, your saved position is kept.
- When a stream stops after you seek far ahead, progress is saved at the last position that actually played and the episode is not marked watched.
- Leaving an episode before its credits start no longer marks it as watched at 90%.
- The screen no longer stays stuck in landscape after leaving the player.
- The skip-intro pill no longer covers the video in picture-in-picture.
- Picking a slow debrid or Usenet source no longer jumps playback to the old source after you chose another.
- Double-tap seeking respects the seek cache, and the seek cache no longer crashes when it closes while filling or keeps a second idle connection.
- Locking the player controls no longer breaks next-episode auto-play, and auto-play opens nuvio:// links instead of showing the source list.
- Double-tapping Play or a stream no longer opens the player twice.
- Casting the next episode starts at the right position, and leaving the player stops Cast device scanning.
- Seek-bar previews no longer freeze or stay stuck on truncated, corrupt or broken files, and huge or malformed MKV font attachments no longer crash the app.
- Blu-ray ISO playback recovers after a brief network hiccup.
- Volume and audio amplification no longer override each other on the libmpv player, and the HDR switch is hidden when tunneling is on, since it had no effect.
- A brief connection drop no longer replays the parental guide or cancels next-episode autoplay.
- Choosing a server audio or subtitle track while another switch runs is no longer ignored, and a failed switch no longer shows the wrong subtitle state.
- Opening local or imported files no longer risks freezing the app on slow storage.
- Leaving the player while a live channel loads no longer adds that channel to your history.
- The mini player shows the season and episode in your app language. Playback info shows 44.1 kHz audio correctly, and stream info labels 4:3 and ultra-wide video correctly.
- Infuse and other external players resume from the right spot when Trakt only knows a percentage.

### Subtitles, audio sync and skip intro
- Norwegian and Chinese variant subtitle tracks are matched to your language preference, and the wrong language is no longer auto-shown. Castilian Spanish is no longer treated as Latin American Spanish.
- Addon subtitles are matched by their declared language, no longer disappear when toggling HDR or when the player restarts, and load with special request headers in the MPV player.
- Subtitles in older encodings (Windows-1250 and similar) no longer show garbled letters, and Arabic subtitles keep their own direction marks.
- External players receive every subtitle track from an addon, and subtitles sent to them no longer overwrite each other or lose their file type.
- An imported subtitle font stays selected after a restart or a sync, and the font picker no longer freezes on slow storage.
- Audio and subtitle auto-sync lock onto the right timing more reliably, no longer drop short speech segments, work for downloaded videos offline, and no longer crash on bogus timestamps or fail to start when references finish loading together.
- Skip-intro lookups that failed on a weak network are retried, anime skip-intro ignores specials when show data is incomplete, and parental guide info loads again after a failed request.
- Submitting intro timestamps tells you when the times are invalid or the submission fails, and accepts decimal commas, h:mm:ss and decimal seconds.

### Streams and add-ons
- Quickly switching episodes no longer shows streams from the previous one.
- Removing, reordering or disabling an addon is no longer undone by a failed sync, and renamed addons show their new name.
- A temporary download failure no longer removes a plugin scraper or re-enables one you turned off, and switching profiles during a plugin refresh no longer writes results into the new profile.
- The same release is reused for the next episode even when the add-on sends no binge group, and Prefer Binge Group works with plugin streams.
- Plugin streams show their scraper logo, and title-based badges match them.
- Home respects addon catalogs that opt out of Home or require a genre, and addon logos with root-relative paths load.
- Catalog and Discover lists show a Retry button when loading more fails.
- Plugin fixes: password fields are masked, a malformed settings layout no longer crashes the dialog, stopping a provider test no longer leaves rows stuck, cheerio filter(selector), children() and $.html(el) return correct results, URL parameters with "=" or repeated keys parse correctly, new URL() validation works as in a browser, more HTML pages can load per run, and slow or abandoned searches no longer keep running.
- File sizes like 2.0 GB are no longer mistaken for stereo audio. Usenet results with episode numbers like E480 get the right resolution, and films named Cam or TS are no longer hidden as cam rips.
- Cached Torbox streams are no longer marked as not cached after a rate-limited or incomplete answer.
- Server logins are no longer wiped by a temporary Android Keystore error, removing a disabled server also signs it out, and double-tapping a connect button no longer runs the switch twice.
- Backing out of a Jellyfin or Emby stream before it starts keeps your resume point, and Emby downloads fetch the version you picked.

### Downloads
- The download folder is one setting for the whole device, whichever profile is active, and settings no longer read as defaults right after launch.
- Downloads to a custom folder are no longer marked complete when the copy ran out of space, and finishing into a slow cloud folder no longer freezes the app.
- Deleting several downloads at once no longer freezes the app, and tapping Play on a not-yet-downloaded item no longer stutters.
- The ongoing downloads notification disappears when the last download is cancelled, and P2P speed and size text shows the right decimal digit.
- Batch downloads pick the right file when sizes are written like 1,400 MB or include a bitrate, and use the stream you chose for matching episodes.
- Downloads that fail to load after an update are kept as a backup instead of being dropped.
- Switching profile no longer disrupts running downloads, and the cloud library no longer shows another profile's files.
- The Android storage bar no longer disappears for some custom download folders.

### Sync and profiles
- Library, home catalog, collection, home row and settings edits made offline, interrupted or just before closing the app now sync instead of being lost or overwritten by older synced data.
- Failed profile settings syncs are detected and retried, and settings sync no longer resets settings from an empty server copy.
- API keys typed while offline are no longer erased by the next sync.
- Un-marking something as watched while offline sticks, and removing an item from Continue Watching offline no longer brings it back.
- Cloud-library playback is no longer uploaded to Nuvio Sync as watch progress.
- Fixed rare loss of watched marks after quick successive changes, rare missed progress syncs on iPhone, and watch progress not saving right after switching profiles.
- Watch history sync no longer blocks marking things watched or rating.
- Plugin on/off choices, your debrid resolver choice and Home hero sources survive signing out and in. Preferred anime addon and party autoplay are now per profile.
- Swipe-to-seek, recommendations and auto-subtitle toggles follow synced profile settings.
- Deleting the profile you are using fully switches to another profile, and Remember Last Profile opens the PIN entry for a locked profile at startup.
- Profile PIN lockout can no longer be skipped by changing the device clock, and the PIN prompt shows the correct offline or PIN-changed message.
- After Android restores the app, editing a profile no longer becomes an empty Add profile form, sign-in no longer gets stuck loading, and a rare wrong screen or lost resume prompt is fixed.
- Signing out or deleting your account also removes saved TMDB and OMDb keys, custom poster link, card style, recent searches and cached home data. On iPhone it also resets player and torrent settings for the next account.
- Importing settings no longer turns on torrent streaming or upload without consent, and backups without sensitive data no longer include the custom poster URL.
- Watch parties: avatars show emoji at the start of a name, joining from a link no longer overwrites what you type, and leaving or ending a party is retried on a flaky connection.

### Trackers
- A new episode airing no longer wipes the show's watched history from Trakt, Simkl and MDBList.
- Trakt: refreshes wait out rate limits and only re-download changed lists, watched history no longer loses items after a temporary error, episode mapping recovers after a failed metadata load, items paused near 1% are no longer treated as watched, sign-in links you did not start are rejected, and device sign-in stops right away when denied or expired.
- Trakt and Simkl data no longer leaks between profiles after a quick switch, and Simkl no longer signs you out after a temporary keystore or keychain error.
- Simkl: unmarking a movie removes it, one episode no longer removes Continue Watching entries for other episodes, and the first sync no longer misses changes made while the library downloads.
- MDBList: no longer clears and re-adds a show's watched mark on every sync, scrobbling uses the current API and records repeated stops, and sign-in and sync no longer wait behind slow requests.
- AniList: unmarking one episode in the middle no longer erases later progress, and failed anime id lookups are retried.
- Trakt and Simkl code sign-in shows an error instead of spinning forever. Old Next Up cards disappear after shortening the continue-watching window.

### Live TV
- Stalker portals recover on refresh when the login token was dropped, and load every channel instead of the first 20 pages.
- Large local playlists no longer hang or freeze the app when imported or crash it in the background, oversized playlists no longer load a cut-off channel list, and a BOM no longer creates a bogus first channel.
- Imported playlists are no longer lost when their saved file cannot be read.
- Favorites and recent channels survive provider playlist changes, and removed providers' channels no longer reappear.

### Details and browsing
- Retry on studio, network, cast and crew pages now reloads them, and cast, trailers, ratings and artwork that failed on a bad connection are fetched again next time.
- Turning TMDB trailers, collections or more-like-this on shows them right away, and person pages no longer hide a series that shares a TMDB id with one of their movies.
- Opening a title quickly after another no longer shows the wrong title's details, and trailers no longer stop silently when a video chunk fails.
- Ratings for anime, movies and episodes go to the right place even if provider data was not ready at first.
- PublicMetaDB: ratings made on the website can be changed or removed in the app, changing a rating no longer loses the old one if saving fails, and the key survives a temporary keystore error.
- Collections: no error flash or false "list not found" when switching between folders or leaving a TMDB collection, no stale TMDB search results in the editor, sources and covers no longer land in the wrong folder, and real network or key errors are shown.
- The home hero no longer shows items from collections you removed or disabled, and folder tabs no longer stay on a spinner when several sources load at once.

### Settings
- Settings search finds Night mode on iPhone and shows the correct external player description and app row.
- Debrid settings: limit dialogs have the right titles, loading no longer blocks the UI, device login offers Retry after the code expires, and saving a key offline says the service could not be reached.
- IntroDB key check says when it could not connect instead of calling the key invalid.
- Hidden home rows start collapsed in Homescreen settings, and profile insights keeps loading remaining titles after a pause.
- Opening links in About and Licenses no longer crashes without a browser, and the Licenses page credits libmpv on Android.
- Silo sign-in keeps your password in the field if sign-in fails. Beta update checks no longer fail with many releases, update download progress stays visible during a check, and Discord login no longer asks to log in again after network errors.

### iPhone
- Encrypted ClearKey streams no longer fail, and a rare player crash when leaving playback is fixed.
- Audio track and addon subtitle are kept after a GPU reset, and switching subtitles quickly keeps the last one you picked.
- No bogus engine-switch toast on the first playback error, and Android-only external player options no longer take effect. The "send skip segments" setting syncs.
- Release dates and "today" are correct on non-Gregorian calendars and non-Latin digits.
- Seek-cache probing recovers when a server stops supporting seeking.
- The storage bar reflects the chosen download folder.
- Other profiles' downloads are no longer discarded on restart, resumed downloads restart cleanly if the source file changed, a rare subtitle-download crash is fixed, and a stale download Live Activity no longer shows after relaunch.
- MDBList network errors are handled correctly, corrupt guide data no longer silently shows an empty guide, and corrupted cached profile images are fixed.
- Animated backgrounds no longer hang or cache error pages when a server stalls, and a rare crash when related titles load together is fixed.

### Privacy and security
- Stream credentials are no longer sent to a different host after a redirect, to third-party subtitle servers, or to other websites by web page sources.
- Tokens, API keys, debrid keys and stream links are hidden in playback logs, error logs, diagnostics and device logs, including iPhone playback errors.
- Provider passwords, API keys and your sign-in password are no longer written to saved app state, and Live TV provider passwords go to the secure keystore.
- Old temporary stream playlists with access tokens are cleaned out of the app cache.

## Improved
- Animated accent moves smoothly on 90 and 120 Hz screens.
- Long browsing sessions and large plugin responses use less memory, and a small memory build-up in the ASS subtitle renderer is gone.
- Exiting the app no longer risks losing the last saved changes, and a replaced deep link no longer navigates to the old one.
- Calendar data and month names stay current, including right after you change the app language.
- Plugin scrapers no longer slow down the rest of the app on Android.

Thanks to NuvioMobile and NuvioMobile-Enhanced for the ported fixes.
