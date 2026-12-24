# Threadkeeper

Threadkeeper is a read-only news website that follows stories, their
developments and the threads that tie them together. This repository holds
the Threadkeeper Android app, a thin wrapper around the website.

This repository is public and holds no secrets: no signing key, password or
token is stored in it or its history. Those live only on the build machine.

## The Android app

The app opens the Threadkeeper website full screen and adds:

- the last page you were reading, reopened when you come back;
- the back button going back a page (at the first page it puts the app in the background);
- **pull down to refresh** when the page is scrolled to the top;
- a small round **Share** button in the bottom-right corner (above the
  site's own "Next" bar when a page has one) that sends the
  page through Android's share sheet. The link uses the public address
  (https://threadkeeper.org by default) with the same path, so the people
  you send it to don't get a home-network address;
- **saved copies**: when the server can't be reached (or doesn't answer within
  8 seconds), a page you opened before is shown from the app's own copy, with
  a bar saying when it was saved and **Try again**. The front page is always
  saved, even if you haven't opened it lately. The oldest copies go at 80 MB;
- **Read later**: the round bookmark button saves the thread or story on screen
  to a list that is kept only on the phone (no account), and opens that list.
  Saved pages open without the server, and are refreshed about once a day;
- long-press shortcuts on the app icon: Threads, Search, Share, Server settings,
  Updates (check for updates) and Reload. Many phones show only the first four;
- links to other sites opening in your normal browser;
- the phone's dark or light mode, followed at once, by the app's own screens
  and by the website (which has its own dark colours);
- a bar at the bottom, "New version x.y.z available", when a newer build is
  on the `android-latest` release, with a one-tap **Update** (see
  [Updates](#updates)).

It asks for internet access, and for permission to install apps (only used
to install its own updates).

### Install

1. On your phone, open the repository's
   [`android-latest` release](../../releases/tag/android-latest) and
   download `threadkeeper-android.apk`.
2. Open the downloaded file. Android will ask you to allow installs from
   your browser (Settings → Apps → *your browser* → Install unknown apps →
   Allow). Allow it, go back and tap **Install**.
3. Open **Threadkeeper**. On first launch it asks for your Threadkeeper
   server address (the one you would type in a browser), then opens it.

### Updates

The app asks the `android-latest` release for `version.json` when it starts
and whenever you come back to it, at most once an hour, in the background
and silently on failure. When there is a newer version, a bar at the bottom
says "New version x.y.z available" (the Share button sits just above it):

- **Update** downloads the new APK inside the app ("Downloading… 45%";
  **Cancel** stops it), checks that it is Threadkeeper, newer than the
  installed version, and signed with the same key, then opens Android's
  install screen; tap **Install** there. If the check fails, the file is
  deleted and the bar says why. Android may ask you to allow Threadkeeper to
  install apps.
- **×** hides the bar until a still newer version is posted.

To check by hand, tap **Check for updates** in Server settings, or
long-press the icon and choose **Updates**. A manual check ignores the
hourly limit and brings back a hidden version. It says "Checking…", then
"You're up to date (x.y.z)", offers **Update**, or says "Couldn't check —
try again later". Your settings stay across updates. You can still download
the APK from the release page and install it by hand.

### Change the server address

Long-press the Threadkeeper icon and choose **Server settings** (or tap
**Change server** on the "Can't reach Threadkeeper" screen). There are two fields:

- the top field, the **server address**: the website the app opens, for example
  `http://192.0.2.10:8765` or `https://threadkeeper.org`.
- **Public share address**, below it: the address shared links point to
  (default `https://threadkeeper.org`).

Tap **Save and open**. Leaving the share address blank, or tapping **Use the
default share address**, puts `https://threadkeeper.org` back.

### Build

Needs JDK 17 and the Android SDK (platform 35, build-tools 35.0.0).

```
cd android
./gradlew assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest      # address, share-link and update-check tests
```

The version is set once, in `android/app/build.gradle.kts`
(`versionCode`, `versionName`); the app reads it from `BuildConfig`.

### Release signing

`assembleRelease` signs with the release key when these environment
variables are set, and with the Android debug key otherwise:

- `THREADKEEPER_KEYSTORE`: path to the PKCS12 keystore (key alias `threadkeeper`)
- `THREADKEEPER_KEYSTORE_PASSWORD`: its password (store and key)

The key is never stored in this repository.

### Publish a release (on the build machine)

Bump `versionCode` and `versionName` in `android/app/build.gradle.kts`,
commit, push, then run:

```
export JAVA_HOME=$HOME/jdk-17 ANDROID_HOME=$HOME/android-sdk
tools/release.sh --dry-run   # build and check the signature only
tools/release.sh             # build, check, publish
```

`tools/release.sh` reads three files from `~/.config/threadkeeper-app/`
(outside the repository; trailing whitespace and newlines are ignored):

- `keystore-b64.txt`: the keystore, base64-encoded
- `keystore-password.txt`: its password
- `github-token.txt`: a GitHub token that can write releases on this repository

It refuses to run if any of them is empty, or if the working tree has
uncommitted changes or `HEAD` is not what the remote has for the branch. It
then decodes the key into a private temporary folder (deleted on exit), runs
`assembleRelease`, checks with `apksigner` that the APK carries the release
certificate (SHA-256 `b92d200d36280819801e7c67e79aae1fcb40a63575a6f075fc500f54ec9f78e3`),
writes `version.json` from the Gradle version, and through the GitHub API
replaces the `android-latest` release with a fresh one (titled with the
version, marked Latest, its tag on the commit just built) and uploads
`threadkeeper-android.apk` and `version.json`. The
app reads that `version.json` to offer the update. `--dry-run` does
everything except the GitHub calls. The token, password and key are never
printed. It needs `curl`, `python3` and the Android build-tools.

### GitHub Actions (by hand only)

`.github/workflows/android.yml` runs only when you press **Run workflow** on
the Actions tab; pushes do not build. It does the same build and uploads the
APK and `version.json` to `android-latest`. It needs two repository secrets:

- `ANDROID_KEYSTORE_B64`: the keystore file, base64-encoded
- `ANDROID_KEYSTORE_PASSWORD`: its password

Without them it still builds, with the debug key, but publishes nothing.

## License

The app's code is under the [MIT License](LICENSE). Libraries it ships with are listed in
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). The license covers this app only, not the Threadkeeper
website or its content.
