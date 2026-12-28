# Website deployment

The static landing page at **https://vestifeed.org** lives in
[`../../website/`](../../website/): `index.html`, `styles.css`, logos,
screenshots, store badge and bundled fonts. It has no build step.

## Deploying

```bash
./devtools deploy --website
```

`deploy_website_site()` in [`../../devtools`](../../devtools) checks that
`website/index.html` exists and rsyncs the tree to
`vesti:/srv/http/vestifeed.org/` with `--delete`.

The `/builds/` directory is excluded from both transfer and deletion: release
packages and update metadata are uploaded there directly by
`./devtools deploy --android` and `--linux`. The local `website/builds/`
directory is gitignored and not part of a website deploy.

The wasm app at `app.vestifeed.org` is a separate target and uses
`./devtools deploy --webapp` (see [`../web/`](../web/)).

## Self-update

The website is plain static files with no versioning or self-update mechanism;
a deploy replaces the published files directly.
