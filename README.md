<div align="center">

  <img src="iosApp/iosApp/Assets.xcassets/AppIcon.appiconset/app-icon-1024.png" alt="Nuvio Enhanced" width="128" />

  <h1>Nuvio Enhanced</h1>

  <p>
    A free, open-source media app for Android and iOS. Bring your own sources and it builds a library with artwork,
    ratings, subtitles and your place saved on every screen.
  </p>

  <p>
    <a href="https://github.com/sliver-exes/nuvio-enhanced/releases/latest">Releases</a> ·
    <a href="https://github.com/sliver-exes/nuvio-enhanced/issues">Issues</a> ·
    <a href="#install">Install</a> ·
    <a href="#credits">Credits</a>
  </p>

</div>

> **Unofficial.** Nuvio Enhanced is a community fork. It is not affiliated with or supported by the Nuvio team.
> Please report bugs to [this repository's issues](https://github.com/sliver-exes/nuvio-enhanced/issues).

---

## Install

Every release has an Android APK and an iOS IPA on the [Releases page](https://github.com/sliver-exes/nuvio-enhanced/releases/latest).

### Android

Download the `.apk` from the latest release and install it. Updates arrive inside the app (Settings → About → Check for updates), which reads this repository's releases.

### iOS

The IPA is unsigned. Sign and install it with a sideloading tool.

**SideStore / AltStore**: add this source and install Nuvio Enhanced from it:

```
https://raw.githubusercontent.com/sliver-exes/nuvio-enhanced/main/store.json
```

**LiveContainer**: download the IPA from the release and open it in LiveContainer, or install through SideStore with the source above.

**Manual**: download `nuvio-<version>-enhanced-release.ipa` from the release and sign it with your own tool.

Pre-release builds use `store-beta.json` in the same folder. Both sources install the same app, so use only one of them.

## What this fork adds

Everything in upstream Nuvio is still here. On top of it:

### Downloads
- Up to three episodes and three shows download at once, with grouped notifications: one summary and one row per download, each with artwork, speed, time left and a cancel action.
- Notifications for finished downloads, plus the permission prompt when a download starts.
- Torrent streams download through a built-in P2P engine, three in parallel, and the right file is picked from the torrent's file list.
- Play a download while it is still running (from 5%). Playback gets full bandwidth: downloads throttle or yield when the player's buffer runs low.
- Offline skip-intro and next-episode, using the segments saved with the download.
- Multi-select delete for episodes, seasons and shows. If the download folder access is lost, the app asks you to pick it again.
- Season downloads match every episode to the source you chose, by addon and resolution.

### Streams and addons
- Retry a single addon that failed, timed out or found nothing. An addon with no result keeps its tab and shows the reason.
- Prefer an addon for anime in sorting, auto-play and downloads.
- Streams that name another season are hidden behind a row, with specials handled separately. Copy a magnet link for torrent picks.
- Installing an addon with the same manifest id replaces it in place. Addons merge on pull, survive sign-out, and sync again when the app returns to the foreground.

### Player
- Pick the audio variant (Japanese Sub or English Dub) from the audio modal, and remember a hand-picked audio language per title.
- The video shrinks and counts down to the next episode over the credits.
- Skip labels follow the source's segment type (intro, recap, credits). AniSkip is asked with the playing file's length.
- Times follow the device's 12 or 24-hour setting.

### Library and tracking
- Library adds and removals are mirrored to Trakt and Simkl, with a one-time copy of the existing library.
- Trakt sign-in uses PKCE, so no client secret is needed.
- Optional watch-party autoplay for guests.

### Look
- A Light theme, and an optional animated accent gradient.
- Per-title accent colours from the artwork palette, applied to the details page and the player overlay.
- Episode ratings on horizontal and list cards.

### Under the hood
- Builds are produced by CI and signed with one stable key.
- ABI limit option for Android builds (`-Pnuvio.abis=arm64-v8a`).
- Unit tests for the downloads, streams and settings code that upstream's stale tests no longer covered.

## Build from source

```bash
git clone --recurse-submodules https://github.com/sliver-exes/nuvio-enhanced.git
cd nuvio-enhanced
```

The app needs its API keys in `local.properties` (TMDB, Trakt, Simkl and so on, see `composeApp/build.gradle.kts` for the property names). Set `NUVIO_UPDATER_REPO=sliver-exes/nuvio-enhanced` to make the in-app updater read this repository.

### Android

Requires Android Studio, a JDK and the Android SDK.

```bash
./gradlew :androidApp:assembleFullDebug        # sideload flavour
./gradlew :androidApp:assemblePlaystoreDebug   # store flavour
./gradlew :androidApp:assembleFullRelease -Pnuvio.abis=arm64-v8a -Pnuvio.app.versionName=X.Y.Z
```

### iOS

Requires macOS and Xcode.

```bash
./scripts/prepare-ios-dependencies.sh
env NUVIO_IOS_DISTRIBUTION=full xcodebuild \
  -project iosApp/iosApp.xcodeproj \
  -scheme iosApp \
  -configuration Debug \
  -sdk iphonesimulator \
  -derivedDataPath build/ios-derived-full-simulator \
  CODE_SIGNING_ALLOWED=NO \
  build
```

The release version lives in `iosApp/Configuration/Version.xcconfig`. A `vX.Y.Z` tag builds and publishes the APK, and an `ipa/vX.Y.Z` tag attaches the IPA.

## Credits

Nuvio Enhanced stands on other people's work.

- **[Nuvio Mobile](https://github.com/NuvioMedia/NuvioMobile)** by [NuvioMedia](https://github.com/NuvioMedia) and its contributors. All credit for the app itself belongs to them. Licensed under GPL-3.0. Website: [nuvio.tv](https://nuvio.tv), support the project at [nuvio.tv/support](https://nuvio.tv/support). The app still talks to the official Nuvio services (api.nuvio.tv).
- **[NuvioMobile-Enhanced](https://github.com/luqmanfadlli/NuvioMobile-Enhanced)** by [luqmanfadlli](https://github.com/luqmanfadlli), GPL-3.0. This fork started from it: we use its Enhanced feature set (home, player and live TV additions, iOS polish), its MPVKit fork for the iOS player, and its store-source layout.
- **[AdAway](https://github.com/AdAway/adaway.github.io)** default blocklist (CC BY 3.0, contributors Kicelo, Dominik Schuermann and the AdAway community): the host list behind the in-app browser's ad blocking.
- **[EasyList](https://github.com/easylist/easylist)** (GPL-3.0-or-later / CC BY-SA 3.0, the EasyList authors) and the **[AdGuard Mobile filter](https://github.com/AdguardTeam/AdguardFilters)** (GPL-3.0, AdGuard Software Ltd): their plain ad-server rules are the second host list of the in-app browser's ad blocking.
- Our changes on top of both are listed above and in the [commit history](https://github.com/sliver-exes/nuvio-enhanced/commits/main).

Third-party libraries and data sources are listed in the app under Settings → About → Licenses & Attribution.

## License

[GNU General Public License v3.0](./LICENSE), the same as both projects above.
