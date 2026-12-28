# Deployment

Deployment is driven by `./devtools deploy`, which builds, stamps, uploads and
publishes the selected release packages:

```bash
./devtools deploy --webapp
./devtools deploy --website
./devtools deploy --linux
./devtools deploy --android
./devtools deploy --linux --android       # combine platforms
./devtools deploy --webapp --no-deploy    # build locally only
```

Each platform has its own folder describing its build, published files and
self-update channel:

| Platform | Folder | Command | Published artifact | Self-update |
| --- | --- | --- | --- | --- |
| Website (`vestifeed.org`) | [`website/`](website/) | `--website` | Static landing page on `vesti` | None |
| Web app (`app.vestifeed.org`) | [`web/`](web/) | `--webapp` | Static wasm bundle on `vesti` | None; browsers load the latest shell on reload |
| Linux desktop | [`linux/`](linux/) | `--linux` | `vesti-beta.AppImage` | `metadata.json` → `appimage-beta` |
| Android | [`android/`](android/) | `--android` | `vesti.apk` + `android-update-metadata.json` | `android-update-metadata.json` |

## Shared release details

- Release packages go to `root@vestifeed.org:/srv/http/vestifeed.org/builds`
  and are served from `https://vestifeed.org/builds/`. `--website` syncs the
  static site to `/srv/http/vestifeed.org/` on `vesti` while excluding
  `builds/`, so deploying the site never touches the uploaded packages.
- `devtools deploy` stamps one epoch-millisecond build time and passes it to
  Gradle as `-PvestiBuildTime`. The APK, AppImage build info and published
  metadata all carry the same stamp, so rebuilds of the same version are
  ordered by build time.
- The version code and name come from `app/build.gradle.kts`; the web build and
  the desktop AppImage read them from there rather than defining their own.
- `metadata.json` is a JSON object keyed by package id, currently `android` and
  `appimage-beta`. Each entry contains `code`, `name`, `buildTime`, `sha256`
  and `url`. A single-platform deploy fetches the current server file first and
  updates only its own entry, preserving the other platform. The metadata is
  uploaded last so it never points at a partially uploaded package.
- The Android APK also gets `android-update-metadata.json`, the flat manifest
  read by the app's self-update channel for version code, build time, APK URL
  and SHA-256 checksum.
- The proxy, Caddy config and systemd unit used by the web app live in
  [`web/`](web/). Linux and Android have no server-side config files; their
  packaging and updater code are in `devtools`, the Gradle build files and the
  app sources linked from each folder's README.
