# Threadkeeper

Threadkeeper is a read-only news website that follows stories, their
developments and the threads that tie them together. This repository holds
the Threadkeeper Android app, a thin wrapper around the website.

## The Android app

The app opens the Threadkeeper website full screen and adds:

- the last page you were reading, reopened when you come back;
- the back button going back a page (at the first page it puts the app in the background);
- **pull down to refresh** when the page is scrolled to the top;
- a small round **Share** button in the bottom-right corner that sends the
  page through Android's share sheet. The link uses the public address
  (https://threadkeeper.com by default) with the same path, so the people
  you send it to don't get a home-network address;
- long-press shortcuts on the app icon: Share, Reload and Server settings;
- links to other sites opening in your normal browser.

It only asks for internet access.

### Install

1. On your phone, open the repository's
   [`android-latest` release](../../releases/tag/android-latest) and
   download `threadkeeper-android.apk`.
2. Open the downloaded file. Android will ask you to allow installs from
   your browser (Settings → Apps → *your browser* → Install unknown apps →
   Allow). Allow it, go back and tap **Install**.
3. Open **Threadkeeper**. It goes straight to the built-in address,
   `http://192.0.2.10:8765`, with no set-up.

To update, download and install the new APK the same way; your settings stay.

### Change the server address

Long-press the Threadkeeper icon and choose **Server settings** (or tap
**Change server** on the "Can't reach Threadkeeper" screen). There are two fields:

- the top field, the **server address**: the website the app opens, for example
  `http://192.0.2.10:8765` now, or `https://threadkeeper.com` later.
- **Public share address**, below it: the address shared links point to
  (default `https://threadkeeper.com`).

Tap **Save and open**. Leaving a field blank, or tapping **Use the built-in
addresses**, puts the defaults back.

### Build

Needs JDK 17 and the Android SDK (platform 35, build-tools 35.0.0).

```
cd android
./gradlew assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest      # address and share-link tests
```

The version is set once, in `android/app/build.gradle.kts`
(`versionCode`, `versionName`); the app reads it from `BuildConfig`.

### Release signing

`assembleRelease` signs with the release key when these environment
variables are set, and with the Android debug key otherwise:

- `THREADKEEPER_KEYSTORE`: path to the PKCS12 keystore (key alias `threadkeeper`)
- `THREADKEEPER_KEYSTORE_PASSWORD`: its password (store and key)

The key is never stored in this repository. On GitHub, the
`.github/workflows/android.yml` workflow builds on every push to `main`
that touches `android/` (or by hand from the Actions tab) and replaces
`threadkeeper-android.apk` on the `android-latest` pre-release. It needs two
repository secrets:

- `ANDROID_KEYSTORE_B64`: the keystore file, base64-encoded
- `ANDROID_KEYSTORE_PASSWORD`: its password

Without them it still builds, with the debug key, but publishes nothing.
