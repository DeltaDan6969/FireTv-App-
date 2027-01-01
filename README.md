# Cinestash for Amazon Fire TV

Cinestash plays the films and shows in your own cloud storage and home server on a Fire TV, with
posters, Continue Watching, profiles, and a full-screen player made for the remote.

**Download page:** https://deltadan6969.github.io/FireTv-App-/ (`index.html` and `Cinestash-FireTV.apk` at the top of the repo, published with GitHub Pages).

## What's inside

- `web/`: the TV screens and the background service, a copy of the LG TV app's (`webos/` in the
  cinestash-ios repo). `./sync-web.sh /path/to/cinestash-ios` copies them across again.
- `web/firetv/`: the Fire TV's own script and styles (screen fitting, the remote's Back button).
- `app/`: the Android app. It runs the background service with Node.js (nodejs-mobile), shows
  the screens in a WebView, and plays videos in its own player (Media3, with FFmpeg for DTS and
  TrueHD sound). The player has the iPhone player's features: sound and subtitle tracks, subtitle
  size, colour, background, font and height, playback speed, night mode, a sleep timer, picture
  zoom, Skip Intro (learned per show), the time the film ends, an Up next countdown and format badges.
- `index.html`, `banner.png`, `icon.png`: the download page. `Cinestash-FireTV.apk`: the newest APK.

- `bounty-bash/`: a separate download page for the Bounty Bash VR game (Meta Quest),
  https://deltadan6969.github.io/FireTv-App-/bounty-bash/. It isn't part of the Fire TV app.
- `warchest/`: the same for the Warchest VR game (Meta Quest),
  https://deltadan6969.github.io/FireTv-App-/warchest/. Its code is in the Warchest repo.

## Building

Needs the Android SDK (`ANDROID_HOME`) with NDK 29.0.14206865 and CMake 3.31.6, and Java 17+.

    TMDB_KEY=your-tmdb-key ./build.sh      # → dist/Cinestash-FireTV-<version>.apk

The first build downloads Node.js for Android and makes a signing key,
`cinestash-firetv.keystore` with `keystore.properties`. They are not in git. Keep them safe:
every later version must be signed with the same key, or it won't install over the old one.

To publish a new version: bump `versionCode` and `versionName` in `app/build.gradle.kts`, build,
copy the APK to `Cinestash-FireTV.apk`, update the version in `index.html`, and push.

## Remote

| Button | While watching |
| --- | --- |
| Left / Right | Back 10 s / forward 30 s |
| OK | Show the controls, or Skip Intro when it's showing |
| Menu ☰ | Options |
| Back | Hide the controls, then close the player |
