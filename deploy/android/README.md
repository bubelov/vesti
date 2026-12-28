# Android deployment

The Android release APK (`org.vestifeed`) is published at
**https://vestifeed.org/builds/vesti.apk** together with its update metadata at
**https://vestifeed.org/builds/android-update-metadata.json**.

Build and publish logic lives in `cmd_deploy()` in
[`../../devtools`](../../devtools), with the signing config and metadata
generator in [`app/build.gradle.kts`](../../app/build.gradle.kts). The updater
lives in
[`AndroidUpdateService.kt`](../../ui/src/androidMain/kotlin/org/vestifeed/ui/updates/AndroidUpdateService.kt).

## Deploying

```bash
./devtools deploy --android
./devtools deploy --android --no-deploy   # build locally, do not upload
```

The deploy:

1. Requires the Android SDK, found through `ANDROID_HOME`/`ANDROID_SDK_ROOT`,
   `sdk.dir` in `local.properties`, or `~/Android/Sdk`.
2. Runs `assembleRelease :app:writeUpdateManifest` with
   `-PvestiBuildTime=<epoch ms>`.
3. The `release` build type enables R8 minification and resource shrinking and
   uses the `release` signing config. Signing credentials come from the
   gitignored `local.properties`: `storeFile` (relative to the repository
   root; the keystore itself is gitignored), `storePassword`, `keyAlias` and
   optionally `keyPassword` (falls back to `storePassword`). The app is named
   "Vesti" with application id `org.vestifeed`.
4. Produces:
   - `app/build/outputs/apk/release/app-release.apk`
   - `app/build/updates/android-update-metadata.json`, written by
     `:app:writeUpdateManifest` from the same `versionCode`, `versionName`,
     `buildTime`, packaged APK's SHA-256 and fixed APK URL:
     ```json
     {"versionCode":24,"versionName":"0.4.3","buildTime":1790000000000,
      "sha256":"8bb4ca7565f3278e2d8c0ea1e12a41c858a7f4170d0058d109d5f9532483f516",
      "apk":"https://vestifeed.org/builds/vesti.apk"}
     ```
5. Reads the version back from the generated metadata (so the published files
   cannot drift from the APK), computes the APK SHA-256 and updates the
   `android` entry in `metadata.json` (`code`, `name`, `buildTime`, `sha256`,
   `url` pointing at `vesti.apk`), preserving `appimage-beta`.
6. Uploads the APK renamed to `vesti.apk`, uploads `android-update-metadata.json`
   unchanged, and uploads `metadata.json` last, to
   `root@vestifeed.org:/srv/http/vestifeed.org/builds`.

The website links `builds/vesti.apk` from its Android download button. The
`fastlane/` directory holds store metadata for the release variant; the same
release APK is used for direct download.

## Self-update

`App.updateManifestUrl` in
`app/src/main/kotlin/org/vestifeed/app/App.kt` is
`https://vestifeed.org/builds/android-update-metadata.json` for release builds
with application id `org.vestifeed`, and empty for debug builds (`org.vestifeed.debug`).
`AndroidVestiPlatform` creates `AndroidUpdateService` only when that URL is set,
so debug builds hide the update UI.

### Check

- `AndroidUpdateService.fetchLatest()` downloads
  `android-update-metadata.json` and parses the flat shape with
  `parseUpdateManifest()` in
  `shared/src/commonMain/kotlin/org/vestifeed/update/UpdateManifest.kt`
  (`versionCode`, `versionName`, `buildTime`, `sha256`, `apk`). The SHA-256 is
  checked during download when present; the system package installer still
  verifies the APK signature during installation.
- The running build's `versionCode`/`versionName` come from
  `PackageManager`; `currentBuildTime` is `BuildConfig.BUILD_TIME`, computed from
  `-PvestiBuildTime` (default `0`). The settings label is
  `versionName (yyyy-MM-dd HH:mm)` in UTC.
- `evaluateUpdate()` treats a build as newer when `versionCode` is higher, or
  when `versionCode` is equal and `buildTime` is later. The build-time
  tie-breaker lets a rebuilt APK at the same version reach users.
- The check runs automatically once on app connect and manually from
  Settings → About → "Check for updates", which also shows the current version.
  Dismissed updates are remembered per build time in the
  `vesti.updates` SharedPreferences (`dismissedBuildTime`).

### Install

When the user accepts the prompt, `AndroidUpdateService.install()`:

1. Checks `PackageManager.canRequestPackageInstalls()`. If the user has not
   allowed this app to install packages, it opens
   `Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES` for the app's package and
   returns `NeedsPermission`; the UI tells the user to grant it and tap Update
   again.
2. Always re-downloads the APK to `cacheDir/updates/vesti-update.apk` (never
   reuses a cached file, so a stale build cannot be installed). The shared
   `downloadToFile()` writes a temporary `.part` file, verifies the published
   SHA-256 when the manifest carries one, and only then atomically moves it into
   place. A checksum mismatch aborts the update and leaves the running build
   untouched.
3. Exposes the APK through the `FileProvider` authority
   `${applicationId}.updates` (`org.vestifeed.updates`), whose
   `res/xml/update_file_paths.xml` exposes only `cache-path` `updates/`, and
   starts `ACTION_VIEW` for `application/vnd.android.package-archive` with
   `FLAG_GRANT_READ_URI_PERMISSION` and `FLAG_ACTIVITY_NEW_TASK`. The system
   package installer then verifies the APK signature matches the installed app
   and asks the user to confirm the update; the UI returns `Started`.

`AndroidManifest.xml` declares `REQUEST_INSTALL_PACKAGES` and the non-exported
grant-URI `FileProvider` provider for this flow.
