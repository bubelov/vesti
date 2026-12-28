package org.vestifeed.web

import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.web.WebWorkerSQLiteDriver
import org.w3c.dom.Worker

/**
 * Creates the module worker the database driver talks to, reusing the worker
 * index.html already started while the wasm bundle was loading when present.
 */
@JsFun(
    """(url) => {
    if (!globalThis.__vestiDbWorker) {
        globalThis.__vestiDbWorker = new Worker(url, { type: 'module' });
    }
    return globalThis.__vestiDbWorker;
}""",
)
private external fun createModuleWorker(url: String): Worker

/**
 * Releases the worker's OPFS locks when the page is hidden or cached for
 * back/forward navigation, and reloads if the browser restores that cached
 * page so it starts with a fresh worker instead of the terminated one.
 */
@JsFun(
    """(worker) => {
    window.addEventListener('pagehide', () => {
        try {
            worker.terminate();
        } catch (_) {
        }
    });
    window.addEventListener('pageshow', (event) => {
        if (event.persisted) window.location.reload();
    });
}""",
)
private external fun installWorkerLifecycle(worker: Worker)

/**
 * The browser's SQLite: a content-addressed module Web Worker running
 * `sqlite-wasm` over the OPFS storage pool, which is what persists the database
 * across reloads. A context without OPFS (a private window) gets an in-memory
 * database for that tab instead, which works but is discarded when the tab
 * closes.
 */
fun createWebDatabaseDriver(): SQLiteDriver {
    val worker = createModuleWorker(WEB_SQLITE_WORKER_URL)
    installWorkerLifecycle(worker)
    return WebWorkerSQLiteDriver(worker)
}
