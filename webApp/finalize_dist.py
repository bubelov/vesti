#!/usr/bin/env python3
"""Post-process the web distribution.

Run after :webApp:wasmJsBrowserDistribution:

  * rename webpack's vesti.js to a content-hashed name and point the shell at it;
  * inject preload hints for the hashed wasm modules and early-start script for
    the content-addressed SQLite worker.

The script is idempotent: running it again over an already processed directory
does not duplicate hints or recompress unchanged files.
"""
from __future__ import annotations

import hashlib
import os
import re
import shutil
import sys
from pathlib import Path

HASHED_JS_RE = re.compile(r"^vesti\.([0-9a-f]{20})\.js$")
WASM_RE = re.compile(r"^[0-9a-f]{20}\.wasm$")
WORKER_HASH_RE = re.compile(r'WEB_SQLITE_WORKER_URL\s*=\s*"([0-9a-f]{12})/sqlite-worker\.mjs"')
HINTS_START = "<!-- vesti-hints:start -->"
HINTS_END = "<!-- vesti-hints:end -->"
HINTS_RE = re.compile(r"\n?\s*" + re.escape(HINTS_START) + r".*?" + re.escape(HINTS_END) + r"\n?", re.DOTALL)


def find_worker_hash(dist: Path, sqlite_kt: Path | None) -> str:
    if sqlite_kt is not None and sqlite_kt.is_file():
        match = WORKER_HASH_RE.search(sqlite_kt.read_text())
        if match:
            return match.group(1)
    candidates = sorted(
        (p for p in dist.iterdir() if p.is_dir() and re.fullmatch(r"[0-9a-f]{12}", p.name)
         and (p / "sqlite-worker.mjs").is_file()),
        key=lambda p: p.stat().st_mtime,
        reverse=True,
    )
    if not candidates:
        raise SystemExit("finalize_dist: no content-addressed SQLite worker directory found")
    return candidates[0].name


def rename_wasm_assets(dist: Path) -> None:
    """Give the wasm modules SHA-256 content names.

    Webpack's emitted hashes stay stable when unrelated packaging changes and
    are not a plain hash of the file, so replacing them with a deterministic
    SHA-256[:20] name also gives the whole set fresh immutable URLs when the
    asset pipeline changes. References in the webpack entry script are
    rewritten to match.
    """
    wasm_files = sorted(p for p in dist.iterdir() if p.is_file() and WASM_RE.fullmatch(p.name))
    replacements: dict[str, str] = {}
    for path in wasm_files:
        digest = hashlib.sha256(path.read_bytes() + b"\0vesti-web-asset-v3").hexdigest()[:20]
        new_name = f"{digest}.wasm"
        if new_name == path.name:
            continue
        replacements[path.stem] = digest
        new_path = dist / new_name
        if new_path.exists():
            path.unlink()
        else:
            path.rename(new_path)
        for suffix in (".br", ".zst"):
            old_sidecar = dist / (path.name + suffix)
            new_sidecar = dist / (new_name + suffix)
            if old_sidecar.is_file():
                os.replace(old_sidecar, new_sidecar)
    if not replacements:
        return
    entry = dist / "vesti.js"
    if not entry.is_file():
        candidates = [p for p in dist.iterdir() if p.is_file() and HASHED_JS_RE.fullmatch(p.name)]
        if not candidates:
            return
        entry = max(candidates, key=lambda p: p.stat().st_mtime)
    text = entry.read_text()
    for old_stem, new_stem in replacements.items():
        text = text.replace(old_stem, new_stem)
    entry.write_text(text)


def hash_vesti_js(dist: Path) -> Path:
    plain = dist / "vesti.js"
    if plain.is_file():
        digest = hashlib.sha256(plain.read_bytes()).hexdigest()[:20]
        hashed = dist / f"vesti.{digest}.js"
        if hashed.exists():
            plain.unlink()
        else:
            plain.rename(hashed)
        plain_map = dist / "vesti.js.map"
        hashed_map = dist / f"vesti.{digest}.js.map"
        if plain_map.is_file():
            shutil.move(str(plain_map), str(hashed_map))
        return hashed
    hashed = sorted(
        (p for p in dist.iterdir() if p.is_file() and HASHED_JS_RE.fullmatch(p.name)),
        key=lambda p: p.stat().st_mtime,
        reverse=True,
    )
    if not hashed:
        raise SystemExit("finalize_dist: neither vesti.js nor a hashed vesti.<hash>.js found")
    return hashed[0]


def update_index(dist: Path, hashed_js: Path, worker_hash: str) -> None:
    index = dist / "index.html"
    html = index.read_text()
    html = HINTS_RE.sub("", html)

    wasm_files = sorted(p.name for p in dist.iterdir() if p.is_file() and WASM_RE.fullmatch(p.name))
    if not wasm_files:
        raise SystemExit("finalize_dist: no hashed wasm files found in distribution")

    # Keep only the current hashed script reference (the shell has a single
    # dynamic script assignment, and old generated indexes may already be
    # hashed).
    html = re.sub(
        r'script\.src\s*=\s*"(?:/?vesti(?:\.[0-9a-f]{20})?\.js)"',
        f'script.src = "/{hashed_js.name}"',
        html,
    )

    lines = [
        HINTS_START,
        f'    <link rel="preload" href="/{hashed_js.name}" as="script">',
    ]
    for wasm in wasm_files:
        lines.append(f'    <link rel="preload" href="/{wasm}" as="fetch" crossorigin>')
    lines.extend([
        "    <script>",
        "        // Start the content-addressed SQLite worker while the wasm bundle loads.",
        "        // WebDatabase.kt reuses this worker instead of creating another one.",
        "        if (window.Worker && !globalThis.__vestiDbWorker) {",
        "            try {",
        f'                globalThis.__vestiDbWorker = new Worker("/{worker_hash}/sqlite-worker.mjs", {{ type: "module" }});',
        "            } catch (_) {",
        "            }",
        "        }",
        "    </script>",
        HINTS_END,
    ])
    hint_block = "\n".join(lines) + "\n"
    if "</head>" not in html:
        raise SystemExit("finalize_dist: index.html has no </head>")
    html = html.replace("</head>", f"    {hint_block}</head>", 1)
    if html != index.read_text():
        index.write_text(html)


def remove_stale_sidecars(dist: Path) -> None:
    for path in dist.rglob("*"):
        if path.is_file() and path.name.endswith((".br", ".zst", ".br.tmp", ".zst.tmp")):
            path.unlink()


def main() -> int:
    if len(sys.argv) < 2:
        print("usage: finalize_dist.py <dist-dir> [WebSqlite.kt]", file=sys.stderr)
        return 2
    dist = Path(sys.argv[1]).resolve()
    if not (dist / "index.html").is_file():
        print(f"finalize_dist: {dist}/index.html not found", file=sys.stderr)
        return 1
    sqlite_kt = Path(sys.argv[2]).resolve() if len(sys.argv) > 2 else None
    worker_hash = find_worker_hash(dist, sqlite_kt)
    rename_wasm_assets(dist)
    hashed_js = hash_vesti_js(dist)
    update_index(dist, hashed_js, worker_hash)
    remove_stale_sidecars(dist)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
