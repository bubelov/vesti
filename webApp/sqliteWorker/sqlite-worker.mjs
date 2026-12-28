/**
 * Copyright 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

// Vendored from the AndroidX sqlite-web worker. It implements the message
// protocol of androidx.sqlite.driver.web.WebWorkerSQLiteDriver on top of
// @sqlite.org/sqlite-wasm.
//
// The worker and the SQLite runtime files it imports are served together from
// one content-addressed directory (see webApp/build.gradle.kts), so a deploy
// can never mix a cached wasm binary with a newer JS module.
//
// The database uses SQLite's OPFS SAH (sync access handle) pool when the
// browser offers it. Unlike the plain OPFS VFS it needs no COOP/COEP
// cross-origin isolation headers. Private windows and browsers without OPFS
// fall back to a per-tab in-memory database; the app still runs, it just does
// not persist.
import sqlite3InitModule from './sqlite3.mjs';

let sqlite3 = null;
// The class the worker opens databases with: the OPFS pool's database class
// when OPFS is available, otherwise sqlite3's in-memory database.
let Db = null;
// Why the database could not be opened, if it could not. Requests are answered
// with this instead of being left pending.
let initError = null;
// The OPFS pool helper (null when OPFS is unavailable). Kept referenced so
// the pool stays alive for the worker's lifetime.
let poolUtil = null;

const BUSY_MESSAGE = 'Could not open the local database. Vesti is probably ' +
    'already open in another tab; close the other tabs and reload this page.';

const databases = new Map();
const statements = new Map();

let nextDatabaseId = 0;
let nextStatementId = 0;

function openRequest(id, requestData) {
    try {
        const newDatabaseId = nextDatabaseId++;
        const newDatabase = new Db(requestData.fileName);
        databases.set(newDatabaseId, newDatabase);
        postMessage({'id': id, data: {'databaseId': newDatabaseId}});
    } catch (error) {
        postMessage({'id': id, error: error.message});
    }
}

function prepareRequest(id, requestData) {
    try {
        const newStatementId = nextStatementId++;
        const resultData = {
            'statementId': newStatementId,
            'parameterCount': 0,
            'columnNames': []
        };
        const database = databases.get(requestData.databaseId);
        if (!database) {
            postMessage({'id': id, error: "Invalid database ID: " + requestData.databaseId});
            return;
        }
        const statement = database.prepare(requestData.sql);
        statements.set(newStatementId, statement);
        resultData.parameterCount = sqlite3.capi.sqlite3_bind_parameter_count(statement);
        for (let i = 0; i < statement.columnCount; i++) {
            resultData.columnNames.push(sqlite3.capi.sqlite3_column_name(statement, i));
        }
        postMessage({'id': id, data: resultData});
    } catch (error) {
        postMessage({'id': id, error: error.message});
    }
}

function stepRequest(id, requestData) {
    const statement = statements.get(requestData.statementId);
    if (!statement) {
        postMessage({'id': id, error: "Invalid statement ID: " + requestData.statementId});
        return;
    }
    try {
        const resultData = {
            'rows': [],
            'columnTypes': []
        };
        // In sqlite-wasm, reset() throws the previous step's error code even
        // though sqlite3_reset has already reset the statement. Ignore that
        // stale error so corrected bindings can retry on the same statement.
        try {
            statement.reset();
        } catch (_) {
        }
        statement.clearBindings();
        for (let i = 0; i < requestData.bindings.length; i++) {
            statement.bind(i + 1, requestData.bindings[i]);
        }
        while (statement.step()) {
            if (!resultData.columnTypes.length) {
                for (let i = 0; i < statement.columnCount; i++) {
                    resultData.columnTypes.push(sqlite3.capi.sqlite3_column_type(statement, i));
                }
            }
            resultData.rows.push(statement.get([]));
        }
        postMessage({'id': id, data: resultData});
    } catch (error) {
        postMessage({'id': id, error: error.message});
    }
}

function closeRequest(id, requestData) {
    if (requestData.statementId !== undefined && requestData.statementId != null) {
        const statement = statements.get(requestData.statementId);
        if (!statement) {
            postMessage({'id': id, error: "Invalid statement ID: " + requestData.statementId});
            return;
        }
        try {
            statement.finalize();
            statements.delete(requestData.statementId);
        } catch (error) {
            postMessage({'id': id, error: error.message});
            return;
        }
    }

    if (requestData.databaseId !== undefined && requestData.databaseId != null) {
        const database = databases.get(requestData.databaseId);
        if (!database) {
            postMessage({'id': id, error: "Invalid database ID: " + requestData.databaseId});
            return;
        }
        try {
            database.close();
            databases.delete(requestData.databaseId);
        } catch (error) {
            postMessage({'id': id, error: error.message});
            return;
        }
    }
}

const commandMap = {
    'open': openRequest,
    'prepare': prepareRequest,
    'step': stepRequest,
    'close': closeRequest,
};

function handleMessage(e) {
    const requestMsg = e.data;
    if (!requestMsg || !Object.hasOwn(requestMsg, 'data') || requestMsg.data == null) {
        postMessage({'id': requestMsg && requestMsg.id, 'error': "Invalid request, missing 'data'."});
        return;
    }
    if (typeof requestMsg.data !== 'object' ||
        !Object.hasOwn(requestMsg.data, 'cmd') || requestMsg.data.cmd == null) {
        postMessage({'id': requestMsg.id, 'error': "Invalid request, missing 'cmd'."});
        return;
    }
    const command = requestMsg.data.cmd;
    const requestHandler = Object.hasOwn(commandMap, command) ? commandMap[command] : null;
    if (requestHandler) {
        requestHandler(requestMsg.id, requestMsg.data);
    } else {
        postMessage({'id': requestMsg.id, 'error': "Invalid request, unknown command: '" + command + "'."});
    }
}

const messageQueue = [];
onmessage = (e) => {
    if (Db) {
        handleMessage(e);
    } else if (initError) {
        postMessage({'id': e.data && e.data.id, 'error': initError});
    } else {
        messageQueue.push(e);
    }
};

/**
 * Answers every queued request with [initError], so the host's database open
 * fails with a message instead of waiting forever.
 */
function failQueuedRequests() {
    while (messageQueue.length > 0) {
        const queued = messageQueue.shift();
        postMessage({'id': queued.data && queued.data.id, 'error': initError});
    }
}

/**
 * Whether this context can open an OPFS database. Private windows (Firefox
 * among them) reject the directory lookup even though the API exists, and
 * those get an in-memory database instead of a shared, locked one.
 */
async function hasOpfs() {
    try {
        if (!navigator.storage || !navigator.storage.getDirectory) return false;
        await navigator.storage.getDirectory();
        return true;
    } catch {
        return false;
    }
}

function isPoolBusyError(error) {
    if (!error) return false;
    const name = String(error.name || '');
    const message = String(error.message || error);
    return name === 'NoModificationAllowedError' ||
        name === 'InvalidStateError' ||
        /lock|busy|in use|already open|access handle/i.test(message);
}

function sleep(ms) {
    return new Promise((resolve) => setTimeout(resolve, ms));
}

/**
 * Installs the single-tab OPFS pool, retrying briefly while a previous page
 * or worker is still releasing its handles (notably during a reload).
 * `preserveOnInitFailure` keeps the stored database intact when an attempt
 * fails, so the retry or the next page load can open it.
 */
async function openOpfsPool() {
    const attempts = 5;
    let lastError;
    for (let attempt = 0; attempt < attempts; attempt++) {
        try {
            return await sqlite3.installOpfsSAHPoolVfs({
                name: 'vesti-sahpool',
                preserveOnInitFailure: true,
                forceReinitIfPreviouslyFailed: true,
            });
        } catch (error) {
            lastError = error;
            if (!isPoolBusyError(error) || attempt === attempts - 1) throw error;
            console.info(
                'vesti: OPFS database is busy, retrying',
                attempt + 1,
                error,
            );
            await sleep(200 * (attempt + 1));
        }
    }
    throw lastError;
}

sqlite3InitModule().then(async instance => {
    sqlite3 = instance;
    if (await hasOpfs()) {
        try {
            poolUtil = await openOpfsPool();
            Db = poolUtil.OpfsSAHPoolDb;
        } catch (error) {
            console.warn('vesti: could not open the OPFS database', error);
            if (isPoolBusyError(error)) {
                // The pool is single-tab: a second tab (or a page still in
                // back/forward cache) cannot share it. Refuse to start rather
                // than silently writing to a throwaway in-memory database
                // while another page holds the real one.
                initError = BUSY_MESSAGE;
                failQueuedRequests();
                return;
            }
            // OPFS exists but is unusable here (for example a private window
            // or a browser whose sync access handles are blocked). Fall back
            // to the same per-tab in-memory database as a browser without OPFS.
            console.info('vesti: OPFS unavailable, using an in-memory database');
            Db = sqlite3.oo1.DB;
        }
    } else {
        // No OPFS at all: a private window, or a browser that does not offer
        // it. Every tab gets its own in-memory database, so there is nothing
        // to lock.
        console.info('vesti: no OPFS, using an in-memory database');
        Db = sqlite3.oo1.DB;
    }
    while (messageQueue.length > 0) {
        handleMessage(messageQueue.shift());
    }
}).catch(error => {
    console.error('vesti: SQLite initialization failed:', error);
    initError = "SQLite initialization failed: " + (error && error.message ? error.message : String(error));
    failQueuedRequests();
});
