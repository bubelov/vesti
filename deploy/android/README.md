# Android deployment

The side-loaded Android build is the **nightly** APK (`org.vestifeed.nightly`),
published at **https://vestifeed.org/releases/vesti-beta.apk** together with the
update manifest **https://vestifeed.org/releases/vesti-nightly.json**.

Build and publish logic lives in `cmd_deploy()` in
[`../../devtools`](../../devtools), with the Android variant, signing config and
manifest generator in [`app/build.gradle.kts`](../../app/build.gradle.kts). The
updater lives in
[`AndroidUpdateService.kt`](../../ui/src/androidMain/kotlin/org/vestifeed/ui/updates/AndroidUpdateService.kt).

## Deploying

```bash
./devtools deploy --android
./devtools deploy --android --no-deploy   # build locally, do not upload
```

The deploy:

1. Requires the Android SDK, found through `ANDROID_HOME`/`ANDROID_SDK_ROOT`,
   `sdk.dir` in `local.properties`, or `~/Android/Sdk`.
2. Runs `assembleNightly :app:writeUpdateManifest` with
   `-PvestiBuildTime=<epoch ms>`.
3. The `nightly` build type inherits `release` (R8 minify and resource
   shrinking), appends `.nightly` to the application id and uses the
   `release` signing config. Signing credentials come from the gitignored
   `local.properties`: `storeFile` (relative to the repository root; the
   keystore itself is gitignored), `storePassword`, `keyAlias` and optionally
   `keyPassword` (falls back to `storePassword`). Nightly-only resources name
   the app "Vesti Nightly".
4. Produces:
   - `app/build/outputs/apk/nightly/app-nightly.apk`
   - `app/build/updates/vesti-nightly.json`, written by
     `:app:writeUpdateManifest` from the same `versionCode`, `versionName`,
     `buildTime` and fixed APK URL:
     ```json
     {"versionCode":24,"versionName":"0.4.3","buildTime":1790000000000,
      "apk":"https://vestifeed.org/releases/vesti-beta.apk"}
     ```
5. Reads the version back from the generated manifest (so the published
   metadata cannot drift from the APK), computes the APK SHA-256 and updates the
   `android-beta` entry in `metadata.json` (`code`, `name`, `buildTime`,
   `sha256`, `url` pointing at `vesti-beta.apk`), preserving `appimage-beta`.
6. Uploads the APK renamed to `vesti-beta.apk`, uploads the manifest unchanged
   as `vesti-nightly.json` (the filename is baked into installed builds), and
   uploads `metadata.json` last, to
   `root@vestifeed.org:/srv/http/vestifeed.org/releases`.

The release variant (`org.vestifeed`) is distributed through its store listing
(`fastlane/` holds the store metadata) and does not use this self-update
channel. The `.nightly` suffix lets the nightly install alongside the release.

## Self-update

Only the nightly self-updates. `App.updateManifestUrl` in
`app/src/main/kotlin/org/vestifeed/app/App.kt` is
`https://vestifeed.org/releases/vesti-nightly.json` when
`BuildConfig.APPLICATION_ID` ends in `.nightly`, and empty for debug/release.
`AndroidVestiPlatform` creates `AndroidUpdateService` only when that URL is set,
so other builds hide the update UI.

### Check

- `AndroidUpdateService.fetchLatest()` downloads `vesti-nightly.json` and
  parses the flat shape with `parseUpdateManifest()` in
  `shared/src/commonMain/kotlin/org/vestifeed/update/UpdateManifest.kt`
  (`versionCode`, `versionName`, `buildTime`, `apk`; Android ignores the
  optional `sha256` field because the OS verifies the APK signature instead).
- The running build's `versionCode`/`versionName` come from
  `PackageManager`; `currentBuildTime` is `BuildConfig.BUILD_TIME`, computed from
  `-PvestiBuildTime` (default `0`). The settings label is
  `versionName (yyyy-MM-dd HH:mm)` in UTC.
- The same `evaluateUpdate()` rule applies: higher `versionCode` wins, and
  within the same `versionCode` (nightlies share the release version code) a
  later `buildTime` wins.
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
   `downloadToFile()` writes a temporary `.part` file and atomically moves it
   into place, reporting progress.
3. Exposes the APK through the `FileProvider` authority
   `${applicationId}.updates` (`org.vestifeed.nightly.updates`), whose
   `res/xml/update_file_paths.xml` exposes only `cache-path` `updates/`, and
   starts `ACTION_VIEW` for `application/vnd.android.package-archive` with
   `FLAG_GRANT_READ_URI_PERMISSION` and `FLAG_ACTIVITY_NEW_TASK`. The system
   package installer then verifies the APK signature matches the installed app
   and asks the user to confirm the update; the UI returns `Started`.

`AndroidManifest.xml` declares `REQUEST_INSTALL_PACKAGES` and the non-exported
grant-URI `FileProvider` provider for this flow.
