# Linux desktop deployment

The Linux release is a single-file x86_64 AppImage published at
**https://vestifeed.org/releases/vesti-beta.AppImage**. Its build and packaging
logic lives in `build_desktop_appimage()` and `cmd_deploy()` in
[`../../devtools`](../../devtools), with the application package configured by
[`desktopApp/build.gradle.kts`](../../desktopApp/build.gradle.kts). The updater
lives in
[`DesktopUpdateService.kt`](../../desktopApp/src/jvmMain/kotlin/org/vestifeed/desktop/update/DesktopUpdateService.kt).

## Deploying

```bash
./devtools deploy --linux
./devtools deploy --linux --no-deploy   # build locally, do not upload
```

The deploy:

1. Runs `:desktopApp:createDistributable` with `-PvestiBuildTime=<epoch ms>`.
   `:desktopApp:writeDesktopBuildInfo` generates
   `desktopApp/build/generated/build-info/desktop-build.properties` containing
   `versionName`, `versionCode` and `buildTime`. The version comes from
   `app/build.gradle.kts`, and the properties file is packaged into the app as
   the `desktop-build.properties` resource.
2. Wraps the jpackage app image in `Vesti.AppDir` and packs it with
   `appimagetool` into `desktopApp/build/compose/appimage/vesti-beta.AppImage`.
   `appimagetool` is downloaded and extracted on first use into
   `~/.cache/vesti/appimagetool`; set `APPIMAGETOOL=/path` to use an existing
   binary or `APPIMAGETOOL_URL` to pin a version. `rsvg-convert`, when present,
   renders the 16–256 px icon ladder from the vector icon.
3. The generated AppRun installs/refreshes the user-level `.desktop` entry and
   icons under `$XDG_DATA_HOME` (or `~/.local/share`) on launch, pointing Exec
   at the running AppImage path and using `StartupWMClass=org-vestifeed-desktop-MainKt`.
   Set `VESTI_NO_DESKTOP_INTEGRATION=1` to skip that integration. Packaging also
   records a class-data-sharing archive (`vesti.jsa`) via the
   `--exit-after-first-frame` run and wires it into the launcher config.
4. Reads `versionCode`/`versionName` from the packaged build info, computes the
   AppImage's SHA-256 and updates the `appimage-beta` entry in
   `metadata.json` (`code`, `name`, `buildTime`, `sha256`, `url` pointing at
   `https://vestifeed.org/releases/vesti-beta.AppImage`), preserving the
   `android-beta` entry.
5. Uploads `vesti-beta.AppImage` (mode 755) and then `metadata.json` to
   `root@vestifeed.org:/srv/http/vestifeed.org/releases`. Metadata goes last so
   an updater never sees an entry whose download is only partially uploaded.

The landing page at `https://vestifeed.org` links to
`releases/vesti-beta.AppImage`.

## Self-update

Only the AppImage self-updates. `DesktopUpdateService.forCurrentBuild()` reads
the `APPIMAGE` environment variable exposed by the AppImage runtime and returns
`null` outside an AppImage, so `./devtools run`, the `.deb` package and other
development runs hide the update UI.

### Check

- The channel is `https://vestifeed.org/releases/metadata.json`, parsed by
  `parseBuildMetadata(text, "appimage-beta")` in
  `shared/src/commonMain/kotlin/org/vestifeed/update/UpdateManifest.kt`.
- `DesktopBuildInfo` reads the packaged `desktop-build.properties` for the
  running build's `versionCode` and `buildTime`; the label shown in settings is
  `versionName (yyyy-MM-dd HH:mm)` in UTC.
- `evaluateUpdate()` treats a build as newer when `versionCode` is higher, or
  when `versionCode` is equal and `buildTime` is later. The build time
  tie-breaker is what lets a rebuilt AppImage at the same version reach users.
- The check runs automatically once on app connect and manually from
  Settings → About → "Check for updates". Settings also shows the current
  version label. A dismissed prompt is remembered per build time in
  `updates.properties` (`dismissedBuildTime`) under the user data directory
  (`$XDG_DATA_HOME/Vesti` or `~/.local/share/Vesti`).

### Install and restart

`DesktopUpdateService.install()` runs when the user accepts the update prompt:

1. The target is the real path of the running AppImage. Its containing
   directory must be writable; otherwise the update fails with a message and
   leaves the old file untouched.
2. Downloads to a temporary `.vesti-update-*.part` file in the same directory
   (connect timeout 15 s, read timeout 30 s) while reporting progress.
3. If the manifest carries a `sha256` (deploy always publishes one), verifies
   the downloaded bytes first. On mismatch or any error the partial file is
   deleted and the running AppImage is unchanged.
4. Preserves the old file's POSIX permissions (falling back to owner-execute
   only if permissions cannot be read), then replaces the AppImage with an
   atomic move, falling back to a regular replace on filesystems without atomic
   rename support.
5. Spawns a small `sh` helper that waits for the old process PID to exit and
   then `exec`s the replaced AppImage. The UI receives `RestartRequired` and
   calls `restartForUpdate()`, which halts the old process; this releases the
   SQLite database and the single-instance lock before the new build starts. If
   the helper cannot be started the update reports that it is installed but
   must be opened manually.

The update is delivered over HTTPS and checked against the SHA-256 published in
`metadata.json`; the AppImage itself is not additionally code-signed.
