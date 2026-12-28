# Web deployment

Files backing the origin behind **https://app.vestifeed.org** on the `vesti`
host. `origin.app.vestifeed.org` points directly at the server and is what the
BunnyCDN pull zone fetches from; `app.vestifeed.org` is a CNAME to the pull
zone.

| File | Installed to |
| --- | --- |
| `app.vestifeed.org.caddy` | `/etc/caddy/conf.d/app.vestifeed.org` |
| `vesti-web-proxy.py` | `/usr/local/bin/vesti-web-proxy.py` (mode 755) |
| `vesti-web-proxy.service` | `/etc/systemd/system/vesti-web-proxy.service` |

The deployment logic is `deploy_web_site()` in [`../../devtools`](../../devtools);
the bundle itself is built by `webApp/build.gradle.kts` and post-processed by
[`webApp/finalize_dist.py`](../../webApp/finalize_dist.py).

## Deploying

Deploy the app with:

```bash
./devtools deploy --webapp
```

The command:

1. Builds the wasm bundle (`:webApp:wasmJsBrowserDistribution`) and runs
   `finalizeWebDistribution`, which hashes `vesti.js` and the wasm modules,
   injects wasm preloads and early SQLite worker startup into `index.html`, and
   removes any stale precompressed `.br`/`.zst` sidecars.
2. Copies the proxy script and systemd unit to the `vesti` host, installs them,
   reloads systemd, restarts `vesti-web-proxy` and verifies it is active.
3. Installs and validates the Caddy site config, saving the previous copy first
   and rolling back to it if `caddy validate` rejects the new config, then
   reloads Caddy.
4. Rsyncs the distribution to `/srv/http/app.vestifeed.org` on the `vesti`
   host, excluding source maps. Old content-hashed wasm files, hashed entry
   scripts and worker directories are kept for a day rather than deleted by
   rsync, so a CDN edge or browser holding a stale shell for the five-minute
   `s-maxage=300` window can still load the files it references without a manual
   pull-zone purge.

Use `--webapp --no-deploy` to build the bundle without touching the server.

The site config serves `origin.app.vestifeed.org`, reverse-proxies `/proxy*` to
the proxy service and negotiates zstd/gzip compression. The proxy only relays
http(s) to public IPs, rejecting loopback/private/link-local addresses on the
initial request and on every redirect, pins the validated DNS address and
applies systemd sandboxing plus `IPAddressDeny` rules.

The SQLite worker runs on SQLite's OPFS SAH pool, which does not need
cross-origin isolation, so the site does not send COOP/COEP headers. The worker
and its SQLite runtime live under one content-addressed directory, and hashed
wasm/JS/worker files are cached immutably; `index.html` is revalidated by
browsers and held by Bunny for at most five minutes.

Precompressed origin sidecars are not used: Bunny recompresses responses at the
edge, so serving origin `.br`/`.zst` files did not reduce browser transfer
sizes. Caddy's normal `encode zstd gzip` handles compression instead.

## Self-update

The web app has no package self-update channel: the browser fetches the shell
from `app.vestifeed.org` on every load.

- `index.html` is served with
  `Cache-Control: public, max-age=0, s-maxage=300, must-revalidate`. Browsers
  revalidate it, while the Bunny edge may hold a copy for up to five minutes.
- `index.html` references the hashed entry script and preloads hashed wasm
  files; those content-addressed artifacts and the content-addressed SQLite
  worker directory are served with
  `Cache-Control: public, max-age=31536000, immutable`.
- A rollout changes the hashes referenced by the new `index.html`. Old hashed
  files stay on the origin for 24 hours after a deploy, covering browsers or
  edges that still have the previous shell for the five-minute CDN window.
- There is no service worker or client-side installer. A reload picks up the
  new shell once the edge serves the new `index.html`; opening the app later
  does the same.
