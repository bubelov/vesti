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
| Linux desktop | [`linux/`](linux/) | `--linux` | `vesti.AppImage` + `linux-update-metadata.json` | `linux-update-metadata.json` |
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
- Each self-updating package gets a standalone flat metadata file beside it:
  `android-update-metadata.json` for the APK and
  `linux-update-metadata.json` for the AppImage. Both contain `versionCode`,
  `versionName`, `buildTime`, `sha256` and `apk` (the package download URL).
  Metadata is uploaded after all packages so it never points at a partially
  uploaded file.
- The proxy, Caddy config and systemd unit used by the web app live in
  [`web/`](web/). Linux and Android have no server-side config files; their
  packaging and updater code are in `devtools`, the Gradle build files and the
  app sources linked from each folder's README.
