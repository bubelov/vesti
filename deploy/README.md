# Deployment

Deployment is driven by `./devtools deploy`, which builds, stamps, uploads and
publishes the selected release packages:

```bash
./devtools deploy --web
./devtools deploy --linux
./devtools deploy --android
./devtools deploy --linux --android   # combine platforms
./devtools deploy --web --no-deploy   # build locally only
```

Each platform has its own folder describing its build, published files and
self-update channel:

| Platform | Folder | Command | Published artifact | Self-update |
| --- | --- | --- | --- | --- |
| Web app (`app.vestifeed.org`) | [`web/`](web/) | `--web` | Static wasm bundle on `vesti` | None; browsers load the latest shell on reload |
| Linux desktop | [`linux/`](linux/) | `--linux` | `vesti-beta.AppImage` | `metadata.json` → `appimage-beta` |
| Android nightly | [`android/`](android/) | `--android` | `vesti-beta.apk` + `vesti-nightly.json` | `vesti-nightly.json` |

## Shared release details

- Release packages go to `root@vestifeed.org:/srv/http/vestifeed.org/releases`
  and are served from `https://vestifeed.org/releases/`.
- `devtools deploy` stamps one epoch-millisecond build time and passes it to
  Gradle as `-PvestiBuildTime`. The APK, AppImage build info and published
  metadata all carry the same stamp, so repeated nightlies and rebuilds of the
  same version are ordered by build time.
- The version code and name come from `app/build.gradle.kts`; the web build and
  the desktop AppImage read them from there rather than defining their own.
- `metadata.json` is a JSON object keyed by package id, currently
  `android-beta` and `appimage-beta`. Each entry contains `code`, `name`,
  `buildTime`, `sha256` and `url`. A single-platform deploy fetches the current
  server file first and updates only its own entry, preserving the other
  platform. The metadata is uploaded last so it never points at a partially
  uploaded package.
- The nightly APK also gets `vesti-nightly.json`, the older single-manifest
  format whose filename is baked into already-installed Android builds.
- The proxy, Caddy config and systemd unit used by the web app live in
  [`web/`](web/). Linux and Android have no server-side config files; their
  packaging and updater code are in `devtools`, the Gradle build files and the
  app sources linked from each folder's README.
