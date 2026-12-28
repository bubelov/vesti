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

Deploy the app with:

```bash
./devtools deploy --web
```

The command builds the wasm bundle (`:webApp:wasmJsBrowserDistribution`),
installs the proxy script and service, installs and validates the Caddy site
config (rolling back to the previous copy if Caddy rejects it), and rsyncs the
distribution to `/srv/http/app.vestifeed.org` on the `vesti` host, excluding
source maps. Old content-hashed assets are kept for a day, so a CDN edge or
browser holding a stale `index.html`/`vesti.js` for the five-minute
`s-maxage=300` window can still load them without a manual pull-zone purge.
Use `--web --no-deploy` to build the bundle without touching the server.

The site config serves `origin.app.vestifeed.org`, reverse-proxies `/proxy*` to
the proxy service and negotiates zstd/gzip compression. The proxy only relays
http(s) to public IPs, rejecting loopback/private/link-local addresses on the
initial request and on every redirect.

The SQLite worker runs on SQLite's OPFS SAH pool, which does not need
cross-origin isolation, so the site no longer sends COOP/COEP headers. The
build post-processes the distribution to hash `vesti.js`, inject wasm preloads
and early SQLite worker startup into `index.html`. The worker and its SQLite
runtime live under one content-addressed directory, and hashed wasm/JS/worker
files are cached immutably; `index.html` is revalidated by browsers and held by
Bunny for at most five minutes.

Precompressed origin sidecars are not used: Bunny recompresses responses at the
edge, so serving origin `.br`/`.zst` files did not reduce browser transfer
sizes. Caddy's normal `encode zstd gzip` handles compression instead.
