package org.vestifeed.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.getString
import org.vestifeed.ai.DeepSeekFetch
import org.vestifeed.ai.DeepSeekReport
import org.vestifeed.ai.DeepSeekReportBody
import org.vestifeed.auth.AuthEvents
import org.vestifeed.backend.backend
import org.vestifeed.curated.CuratedCatalog
import org.vestifeed.db.Database
import org.vestifeed.db.databaseBackupFileName
import org.vestifeed.db.table.ConfTable
import org.vestifeed.db.table.FeedTable
import org.vestifeed.platform.ioDispatcher
import org.vestifeed.sync.BackgroundSyncPolicy
import org.vestifeed.sync.Sync
import org.vestifeed.sync.SyncReason
import org.vestifeed.ui.curated.loadCuratedCatalog
import org.vestifeed.ui.playback.PodcastPlayer
import org.vestifeed.ui.resources.Res
import org.vestifeed.ui.resources.allow_vesti_to_install_updates
import org.vestifeed.ui.resources.could_not_check_for_updates
import org.vestifeed.ui.resources.could_not_export_database
import org.vestifeed.ui.resources.could_not_fetch_full_post
import org.vestifeed.ui.resources.could_not_install_update
import org.vestifeed.ui.resources.could_not_prepare_report
import org.vestifeed.ui.resources.could_not_restore_backup
import org.vestifeed.ui.resources.database_exported
import org.vestifeed.ui.resources.report_sources
import org.vestifeed.ui.resources.session_expired
import org.vestifeed.ui.resources.you_are_up_to_date
import org.vestifeed.ui.updates.UpdateInstallResult
import org.vestifeed.ui.updates.UpdateService
import org.vestifeed.update.UpdateManifest
import org.vestifeed.update.UpdateStatus
import org.vestifeed.update.evaluateUpdate
import org.vestifeed.util.toUrl
import org.vestifeed.util.withHttpsScheme

/** How much streamed report text may accumulate before the reader repaints. */
private const val STREAM_UPDATE_CHARS = 120

/**
 * The single source of truth the shared Compose UI renders from. It owns the
 * database connection, the current configuration and a tiny back stack. Both
 * hosts (Android and the browser) construct it with their own [Database] and
 * [VestiPlatform].
 */
class AppState(
    val platform: VestiPlatform,
    val db: Database,
    val scope: CoroutineScope,
    val userAgent: String,
    /**
     * Hosts that also run background work (Android) pass the same [Sync]
     * instance to both the UI and the worker so their mutex and state are
     * shared; other hosts let the UI create one.
     */
    val sync: Sync = Sync(scope, db, userAgent),
) {
    /**
     * Runs blocking database work on [ioDispatcher] and returns to the caller's
     * dispatcher. The bundled SQLite driver executes synchronously, so touching
     * the database from the Compose/main thread freezes the UI for the length
     * of the query (the Unread list, for one, reads thousands of rows). The
     * shared connection is serialized with a lock, so a single background
     * dispatcher is enough to keep it correct.
     */
    suspend fun <T> withDb(block: suspend () -> T): T = withContext(ioDispatcher) { block() }

    var connected by mutableStateOf(false)
        private set

    var conf by mutableStateOf(ConfTable.defaultConf())
        private set

    /**
     * Why the reader was sent back to the sign-in screen, shown by
     * [org.vestifeed.ui.screens.AuthScreen] above the form. Set when the server
     * rejects the stored token ([invalidateSession]) and cleared by the next
     * sign-in attempt, so it describes this session's eviction rather than
     * lingering as a permanent banner.
     */
    var authNotice by mutableStateOf<String?>(null)

    /**
     * The number of unread, unbookmarked entries — the size of the Unread list,
     * shown in its app-bar title. Kept fresh by [refreshUnreadCount].
     */
    var unreadCount by mutableStateOf(0)
        private set

    /**
     * The number of bookmarked entries — the size of the Saved list, shown in
     * its app-bar title. Kept fresh by [refreshBookmarkedCount].
     */
    var bookmarkedCount by mutableStateOf(0)
        private set

    /**
     * Whether any feed has audio enclosures. The Podcasts tab is hidden even
     * when enabled if there are none, so a reader with no podcast feeds does
     * not see an empty tab. Kept fresh by [refreshHasPodcasts].
     */
    var hasPodcasts by mutableStateOf(false)
        private set

    /**
     * The embedded Awesome RSS Feeds catalog, parsed on first access and kept
     * for the rest of the session. Loaded lazily by [curatedFeeds].
     */
    var curatedCatalog by mutableStateOf<CuratedCatalog?>(null)
        private set

    /**
     * Whether the add-feed dialog is open. The Feeds app-bar action sets it;
     * [org.vestifeed.ui.screens.FeedsScreen] observes it and renders the dialog.
     */
    var addFeedDialogVisible by mutableStateOf(false)

    /**
     * Whether the OPML import dialog is open (Feeds app-bar overflow).
     * [org.vestifeed.ui.screens.FeedsScreen] observes it.
     */
    var opmlImportDialogVisible by mutableStateOf(false)

    /**
     * One-shot request from the Feeds app-bar overflow to export the feeds as
     * OPML. [org.vestifeed.ui.screens.FeedsScreen] consumes and clears it.
     */
    var opmlExportRequested by mutableStateOf(false)

    /**
     * Whether the entry shown by [Screen.EntryDetail] is bookmarked. The entry
     * screen syncs it on load; the app bar renders the toggle from it.
     */
    var entryBookmarked by mutableStateOf(false)

    /** Title of the entry shown by [Screen.EntryDetail], for the share action. */
    var entryTitle by mutableStateOf("")

    /**
     * Name of the feed the entry shown by [Screen.EntryDetail] belongs to. The
     * entry screen publishes it on load and the app bar uses it as the title.
     */
    var entryFeedTitle by mutableStateOf("")

    /** The entry's HTML alternate link, or null. Drives "Open in browser". */
    var entryHref by mutableStateOf<String?>(null)

    /** Whether the entry shown by [Screen.EntryDetail] is read. */
    var entryRead by mutableStateOf(false)

    /**
     * Whether the entry screen's in-entry find bar is open. The app-bar Search
     * action toggles it while on [Screen.EntryDetail]; the screen renders it.
     */
    var entrySearchVisible by mutableStateOf(false)

    /**
     * The experimental full-text fetch, kept in memory for the open entry only:
     * it replaces the feed's own body with what the fetch service reads from
     * [entryHref]. Nothing is written back, and [clearEntryOverrides] drops it
     * when another entry opens.
     */
    private val fullTextFetch by lazy { DeepSeekFetch(userAgent) }

    /**
     * Invalidates the coroutine working on the previously open entry. Fetching
     * and report jobs cannot write their result into the state once the reader
     * has moved to another entry or asked for the other kind of body.
     */
    private var entryRequestToken = 0L
    private var fullTextJob: Job? = null
    private var reportJob: Job? = null

    /** The Markdown of the open entry's full text, or null for the feed's own. */
    var entryFullText by mutableStateOf<String?>(null)
        private set

    /** Whether [fetchEntryFullText] is in flight. */
    var entryFullTextLoading by mutableStateOf(false)
        private set

    /** Why the last full-text fetch failed, ready to show above the body. */
    var entryFullTextError by mutableStateOf<String?>(null)
        private set

    /**
     * Whether the reader has a key for the experimental AI actions. Without one
     * the actions are not offered at all.
     */
    val hasDeepSeekKey: Boolean
        get() = !conf.deepSeekApiKey.isNullOrBlank()

    /**
     * Reads the open entry's page for its full text. No-op without a link, or
     * without a key to pay for the call.
     */
    fun fetchEntryFullText() {
        val href = entryHref ?: return
        val apiKey = conf.deepSeekApiKey?.takeIf { it.isNotBlank() } ?: return
        if (entryFullTextLoading) return

        // One body at a time: asking for the full text drops a report.
        reportJob?.cancel()
        reportJob = null
        entryReportLoading = false
        entryReport = null
        entryReportError = null
        fullTextJob?.cancel()
        entryFullText = null
        entryFullTextError = null
        entryFullTextLoading = true
        val token = ++entryRequestToken
        fullTextJob = scope.launch {
            val result = fullTextFetch.fetch(href, apiKey)
            if (token != entryRequestToken) return@launch
            fullTextJob = null
            entryFullTextLoading = false
            result
                .onSuccess { entryFullText = it.markdown }
                .onFailure {
                    entryFullTextError = getString(
                        Res.string.could_not_fetch_full_post,
                        it.message.orEmpty(),
                    )
                }
        }
    }

    /** Drops the fetched body, the report and their errors when another entry opens. */
    fun clearEntryOverrides() {
        entryRequestToken++
        fullTextJob?.cancel()
        fullTextJob = null
        reportJob?.cancel()
        reportJob = null
        entryFullText = null
        entryFullTextError = null
        entryFullTextLoading = false
        entryReport = null
        entryReportError = null
        entryReportLoading = false
    }

    /**
     * The experimental report: an executive summary of the whole topic, written
     * by the model after researching it. Replaces whatever the full-text fetch
     * produced, since the reader shows one body at a time.
     */
    private val reportWriter by lazy { DeepSeekReport(userAgent) }

    /** The Markdown report for the open entry, or null when none was asked for. */
    var entryReport by mutableStateOf<String?>(null)
        private set

    /** Whether [prepareEntryReport] is in flight. It can take a minute. */
    var entryReportLoading by mutableStateOf(false)
        private set

    /** Why the last report failed, ready to show above the body. */
    var entryReportError by mutableStateOf<String?>(null)
        private set

    /**
     * Researches the open entry and writes a report on it. No-op without a
     * title, which every entry has, so the action stays inert only while a
     * request of its own is already running.
     */
    fun prepareEntryReport() {
        val title = entryTitle.takeIf { it.isNotBlank() } ?: return
        val apiKey = conf.deepSeekApiKey?.takeIf { it.isNotBlank() } ?: return
        if (entryReportLoading) return

        fullTextJob?.cancel()
        fullTextJob = null
        entryFullTextLoading = false
        entryFullText = null
        entryFullTextError = null
        entryReport = null
        entryReportError = null
        entryReportLoading = true
        val token = ++entryRequestToken
        reportJob = scope.launch {
            // The answer is streamed: the reader fills in as it is written. Each
            // update re-parses the Markdown, so they are throttled to visible
            // chunks rather than every few characters.
            var shown = 0
            val result = reportWriter.prepare(title, entryHref, apiKey) { partial ->
                if (token == entryRequestToken && partial.length - shown >= STREAM_UPDATE_CHARS) {
                    shown = partial.length
                    entryReport = partial
                }
            }
            if (token != entryRequestToken) return@launch
            reportJob = null
            entryReportLoading = false
            result
                .onSuccess { entryReport = withSources(it) }
                .onFailure {
                    entryReport = null
                    entryReportError = getString(
                        Res.string.could_not_prepare_report,
                        it.message.orEmpty(),
                    )
                }
        }
    }

    /**
     * The report followed by the pages it cited. The API returns the citations
     * beside the text, so the list is appended here, with the heading in the
     * reader's own language.
     */
    private suspend fun withSources(body: DeepSeekReportBody): String = buildString {
        append(body.markdown)
        if (body.sources.isEmpty()) return@buildString
        append("\n\n## ").append(getString(Res.string.report_sources)).append("\n\n")
        for (source in body.sources) {
            val label = source.title?.takeIf { it.isNotBlank() } ?: source.url
            // Brackets and parentheses are the Markdown link syntax the reader
            // parses back out, so a title carrying them would break the link.
            val safeLabel = label.replace('[', '(').replace(']', ')')
            append("- [").append(safeLabel).append("](")
                .append(source.url.replace("(", "%28").replace(")", "%29"))
                .append(")\n")
        }
    }

    /**
     * Toggles the bookmark on [entryId] for the entry-detail app-bar action,
     * refreshing [entryBookmarked] and the unread and saved counts.
     */
    fun toggleEntryBookmark(entryId: String) {
        scope.launch {
            val next = withDb {
                var result: Boolean? = null
                db.transaction {
                    val entry = db.entry.selectById(entryId) ?: return@transaction
                    val value = !entry.extBookmarked
                    db.entry.updateBookmarkedAndBookmarkedSynced(entryId, value, false)
                    result = value
                }
                result
            } ?: return@launch
            entryBookmarked = next
            refreshUnreadCount()
            refreshBookmarkedCount()
            sync.pushInBackground()
        }
    }

    /**
     * Opens [entryHref] in the platform browser and marks [entryId] read,
     * matching the old entry-screen button. No-op when there is no link.
     */
    fun openEntryInBrowser(entryId: String) {
        val href = entryHref ?: return
        platform.openUrl(href, conf.useBuiltInBrowser)
        scope.launch {
            if (!entryRead) {
                withDb { db.entry.updateReadAndReadSynced(entryId, true, false) }
                entryRead = true
                refreshUnreadCount()
                sync.pushInBackground()
            }
        }
    }

    /** Shares the open entry's title and link via the platform. */
    fun shareEntry() {
        platform.shareText(entryTitle + "\n" + (entryHref ?: ""))
    }

    /** Toggles the read flag on [entryId], refreshing [entryRead] and the count. */
    fun toggleEntryRead(entryId: String) {
        scope.launch {
            val next = withDb {
                var result: Boolean? = null
                db.transaction {
                    val entry = db.entry.selectById(entryId) ?: return@transaction
                    val value = !entry.extRead
                    db.entry.updateReadAndReadSynced(entryId, value, false)
                    result = value
                }
                result
            } ?: return@launch
            entryRead = next
            refreshUnreadCount()
            sync.pushInBackground()
        }
    }

    /**
     * Fetches the feed at [rawUrl] through the active backend and stores it
     * with its entries, the shared path for adding a feed by URL and for
     * following one from a curated collection. Returns the stored feed.
     */
    suspend fun addFeedByUrl(rawUrl: String): Result<FeedTable.Feed> = withDb {
        try {
            val result = backend(db, userAgent).addFeed(rawUrl.trim().withHttpsScheme().toUrl(), null)
            var storedFeed = result.feed
            db.transaction {
                val existing = db.feed.selectById(result.feed.id)
                val feed = if (existing == null) {
                    result.feed
                } else {
                    // Re-adding an existing subscription refreshes its server
                    // metadata but must not reset the reader's per-feed
                    // display overrides.
                    result.feed.copy(
                        title = result.feed.title.ifBlank { existing.title },
                        extOpenEntriesInBrowser = existing.extOpenEntriesInBrowser,
                        extShowPreviewImages = existing.extShowPreviewImages,
                    )
                }
                storedFeed = feed
                db.feed.insertOrReplace(feed)
                // Remove feed-level links the fresh document no longer has,
                // then refresh the rest in place.
                val cachedLinks = db.link.selectByFeedId(feed.id)
                cachedLinks
                    .filter { cached ->
                        result.feedLinks.none { fresh ->
                            cached.href == fresh.href && cached.rel == fresh.rel
                        }
                    }
                    .forEach { link -> link.id?.let { db.link.deleteById(it) } }
                db.link.insertForFeed(feed.id, result.feedLinks)
                val localStates = db.entry.selectLocalStatesByFeedId(feed.id)
                val entries = result.entries.map { (entry, _) ->
                    val local = localStates[entry.id]
                    if (local == null) {
                        entry
                    } else {
                        entry.copy(
                            extRead = local.extRead,
                            extReadSynced = local.extReadSynced,
                            extBookmarked = local.extBookmarked,
                            extBookmarkedSynced = local.extBookmarkedSynced,
                        )
                    }
                }
                db.entry.insertOrReplace(entries)
                result.entries.forEach { (entry, entryLinks) ->
                    db.link.reconcileForEntry(entry.id, entryLinks)
                }
            }
            refreshUnreadCount()
            refreshHasPodcasts()
            // A Miniflux feed creation returns no entries; pull them right
            // away instead of leaving the new subscription empty until the
            // next manual or background sync.
            if (db.conf.select().backend == ConfTable.Backend.Miniflux) {
                sync.runInBackground(SyncReason.Background)
            }
            Result.success(storedFeed)
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /**
     * Deletes [feedId] locally and best-effort on the server, then refreshes
     * the counts that depend on it. Shared by the feeds list and the feed
     * settings screen so both keep the unread badge and the Podcasts tab in
     * step.
     */
    suspend fun deleteFeed(feedId: String) {
        withDb {
            // A server-side delete is best effort; the local rows go either way.
            try {
                backend(db, userAgent).deleteFeed(feedId)
                    .onFailure { println("vesti: could not delete the feed on the server: $it") }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                println("vesti: could not delete the feed on the server: $t")
            }
            db.transaction {
                db.link.deleteForFeed(feedId)
                db.entry.deleteByFeedId(feedId)
                db.feedTag.deleteByFeedId(feedId)
                db.feed.deleteById(feedId)
            }
        }
        refreshUnreadCount()
        refreshBookmarkedCount()
        refreshHasPodcasts()
    }

    /** Loads [curatedCatalog] once, caching it for the session. */
    suspend fun curatedFeeds(): CuratedCatalog {
        curatedCatalog?.let { return it }
        // Reading and parsing the catalog is IO, not UI work.
        val loaded = withDb { loadCuratedCatalog() }
        curatedCatalog = loaded
        return loaded
    }

    /** App-wide podcast playback, shared by the Podcasts tab and the mini player. */
    val podcastPlayer = PodcastPlayer(this)

    /**
     * The host's self-update channel, or null where the app cannot install
     * packages (desktop, browser). Everything below is inert without one.
     */
    private val updates: UpdateService? = platform.updates

    /** Whether this host can install its own updates (Android releases). */
    val supportsUpdates: Boolean get() = updates != null

    /** The running build's label for the settings row, or null without a channel. */
    val currentVersionLabel: String? get() = updates?.currentVersionLabel

    /** The running build's time, or null without an update channel. */
    val currentBuildTime: Long? get() = updates?.currentBuildTime

    /**
     * A newer build the check found, shown as the update prompt. Null when
     * there is nothing to offer or the user dismissed it.
     */
    var availableUpdate by mutableStateOf<UpdateManifest?>(null)
        private set

    /** True while an update check or download is running. */
    var updateBusy by mutableStateOf(false)
        private set

    /** Download progress in `0f..1f`, or null while it is unknown or idle. */
    var updateProgress by mutableStateOf<Double?>(null)
        private set

    /** The latest manual check/install outcome, shown by the settings row. */
    var updateMessage by mutableStateOf<String?>(null)
        private set

    /** True while a database backup is being dumped and saved. */
    var exportingDatabase by mutableStateOf(false)
        private set

    /** The outcome line under the "Export database" row. */
    var databaseExportMessage by mutableStateOf<String?>(null)
        private set

    /** True while a backup file is being picked and restored. */
    var restoringBackup by mutableStateOf(false)
        private set

    /** Why the last restore failed, shown on the sign-in screen. */
    var restoreError by mutableStateOf<String?>(null)

    /**
     * Lets the reader pick a backup file from the sign-in screen and replaces
     * the local database with it. A configured backup goes straight into the
     * app; an empty or unconfigured one stays on the sign-in screen.
     */
    fun restoreBackup() {
        if (restoringBackup) return
        restoringBackup = true
        restoreError = null
        scope.launch {
            try {
                when (val picked = platform.openBackupFile()) {
                    is BackupFileResult.Cancelled -> Unit
                    is BackupFileResult.Failed -> {
                        restoreError = picked.message?.takeIf { it.isNotBlank() }
                            ?.let { "${getString(Res.string.could_not_restore_backup)}: $it" }
                            ?: getString(Res.string.could_not_restore_backup)
                    }
                    is BackupFileResult.Opened -> {
                        withDb { db.restoreBackup(picked.content) }
                        conf = withDb { db.conf.select() }
                        withDb {
                            refreshUnreadCount()
                            refreshBookmarkedCount()
                            refreshHasPodcasts()
                        }
                        authNotice = null
                        AuthEvents.reset()
                        backStack.clear()
                        if (conf.isConfigured) {
                            screen = defaultTab()
                            applyBackgroundSync()
                            if (conf.syncOnStartup) {
                                sync.runInBackground(SyncReason.Startup)
                            }
                        } else {
                            screen = Screen.Auth
                        }
                    }
                }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                println("vesti: could not restore the database: $t")
                restoreError = t.message?.takeIf { it.isNotBlank() }
                    ?.let { "${getString(Res.string.could_not_restore_backup)}: $it" }
                    ?: getString(Res.string.could_not_restore_backup)
            } finally {
                restoringBackup = false
            }
        }
    }

    /**
     * Dumps the whole local database, gzips the SQL script in the host, and
     * asks the host to save it as a local file. The dump includes stored
     * credentials, on the assumption that the user is saving it somewhere only
     * they can access; cloud backups will add encryption when they arrive.
     */
    fun exportDatabase() {
        if (exportingDatabase) return
        exportingDatabase = true
        databaseExportMessage = null
        scope.launch {
            val result = try {
                val dump = withDb { db.exportBackup() }
                platform.saveGzippedTextFile(
                    fileName = databaseBackupFileName(),
                    content = dump,
                )
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                println("vesti: could not export the database: $t")
                SaveFileResult.Failed
            } finally {
                exportingDatabase = false
            }
            databaseExportMessage = when (result) {
                SaveFileResult.Saved -> getString(Res.string.database_exported)
                SaveFileResult.Cancelled -> null
                SaveFileResult.Failed -> getString(Res.string.could_not_export_database)
            }
        }
    }

    /**
     * Looks for a newer build on the update channel. An available build opens
     * the prompt unless [manual] is set (which always surfaces it) or the user
     * already dismissed it. The automatic check runs once on [connect]; the
     * settings row runs it manually.
     */
    fun checkForUpdates(manual: Boolean = false) {
        val service = updates ?: return
        if (updateBusy) return
        updateBusy = true
        if (manual) updateMessage = null
        scope.launch {
            val status = try {
                try {
                    evaluateUpdate(service.currentVersionCode, service.currentBuildTime, service.fetchLatest())
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Throwable) {
                    UpdateStatus.Unknown
                }
            } finally {
                updateBusy = false
            }
            when (status) {
                is UpdateStatus.Available ->
                    if (manual || !service.isDismissed(status.manifest.buildTime)) {
                        availableUpdate = status.manifest
                    }
                UpdateStatus.UpToDate ->
                    if (manual) updateMessage = getString(Res.string.you_are_up_to_date)

                UpdateStatus.Unknown ->
                    if (manual) updateMessage = getString(Res.string.could_not_check_for_updates)
            }
        }
    }

    /** Closes the update prompt and remembers the build as dismissed. */
    fun dismissUpdate() {
        availableUpdate?.let { updates?.dismiss(it.buildTime) }
        availableUpdate = null
        updateMessage = null
    }

    /** Downloads the offered update and hands it to the system installer. */
    fun installUpdate() {
        val service = updates ?: return
        val manifest = availableUpdate ?: return
        if (updateBusy) return
        updateBusy = true
        updateProgress = null
        updateMessage = null
        scope.launch {
            val installFailed = getString(Res.string.could_not_install_update)
            val result = try {
                try {
                    service.install(manifest) { updateProgress = it }
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Throwable) {
                    UpdateInstallResult.Failed(installFailed)
                }
            } finally {
                updateBusy = false
                updateProgress = null
            }
            when (result) {
                UpdateInstallResult.Started -> availableUpdate = null
                UpdateInstallResult.RestartRequired -> {
                    // The replacement is already waiting for this process to
                    // exit; the prompt has done its job.
                    availableUpdate = null
                    platform.restartForUpdate()
                }
                UpdateInstallResult.NeedsPermission ->
                    updateMessage = getString(Res.string.allow_vesti_to_install_updates)
                is UpdateInstallResult.Failed -> updateMessage = result.message
            }
        }
    }

    private val backStack = mutableStateListOf<Screen>()

    var screen by mutableStateOf<Screen>(Screen.Loading)
        private set

    suspend fun connect() {
        if (connected) return
        conf = withDb {
            db.connect()
            db.conf.select()
        }
        screen = if (conf.isConfigured) defaultTab() else Screen.Auth
        connected = true

        withDb {
            refreshUnreadCount()
            refreshBookmarkedCount()
            refreshHasPodcasts()
        }
        // Keep all counts fresh once a background sync lands, wherever the
        // user happens to be.
        scope.launch {
            sync.running.collect { running ->
                if (!running) {
                    refreshUnreadCount()
                    refreshBookmarkedCount()
                    refreshHasPodcasts()
                    // Sync writes the wall-clock timestamps and the cursor
                    // directly to the database, so pull the row back into the
                    // Compose state once the run finishes.
                    conf = withDb { db.conf.select() }
                }
            }
        }
        // A 401 anywhere in the HTTP layer means the stored token is no longer
        // accepted. The HTTP client reports that through [AuthEvents] so the
        // UI can return to the sign-in screen; without a collector here the
        // signal would be dropped and syncs would keep failing silently.
        scope.launch {
            AuthEvents.invalidationCount.filter { it > 0 }.collect { invalidateSession() }
        }
        // Let the host install (or skip) its periodic background sync now that
        // the configuration is known.
        applyBackgroundSync()
        // Honor "Sync on startup": pull from the backend as soon as the app is
        // up so the lists do not open on a stale database. Nothing to sync
        // against until a backend is configured (the auth screen is showing).
        if (conf.isConfigured && conf.syncOnStartup) {
            sync.runInBackground(SyncReason.Startup)
        }
        // Ask the update channel whether a newer build has been rolled out.
        // It is a no-op on hosts with no channel.
        checkForUpdates()
    }

    fun refreshConf() {
        scope.launch { conf = withDb { db.conf.select() } }
    }

    /** Reloads [unreadCount] from the database (see its docs). */
    suspend fun refreshUnreadCount() {
        unreadCount = withDb { db.entry.selectUnreadCount() }
    }

    /** Reloads [bookmarkedCount] from the database (see its docs). */
    suspend fun refreshBookmarkedCount() {
        bookmarkedCount = withDb { db.entry.selectBookmarkedCount() }
    }

    /** Reloads [hasPodcasts] from the database (see its docs). */
    suspend fun refreshHasPodcasts() {
        hasPodcasts = withDb { db.link.hasAudioEnclosures() }
    }

    fun updateConf(block: (ConfTable.Conf) -> ConfTable.Conf) {
        scope.launch {
            val before = conf
            conf = withDb {
                db.conf.update(block)
                db.conf.select()
            }
            if (before.syncInBackground != conf.syncInBackground ||
                before.backgroundSyncIntervalMillis != conf.backgroundSyncIntervalMillis ||
                before.backend != conf.backend
            ) {
                applyBackgroundSync()
            }
        }
    }

    /** Awaitable variant of [updateConf] for flows that must finish first. */
    suspend fun setConf(block: (ConfTable.Conf) -> ConfTable.Conf) {
        conf = withDb {
            db.conf.update(block)
            db.conf.select()
        }
        applyBackgroundSync()
    }

    /**
     * Hands the host the periodic-sync decision derived from [conf]. A host
     * without a scheduler (desktop, browser) always receives `enabled = false`.
     */
    private fun applyBackgroundSync() {
        platform.applyBackgroundSync(
            enabled = platform.supportsBackgroundSync && BackgroundSyncPolicy.isEnabled(conf),
            intervalMillis = conf.backgroundSyncIntervalMillis,
        )
    }

    fun navigate(target: Screen) {
        if (target == screen) return
        backStack.add(screen)
        screen = target
    }

    /** Replaces the whole stack, e.g. selecting a bottom-navigation tab. */
    fun navigateRoot(target: Screen) {
        backStack.clear()
        screen = target
    }

    fun pop() {
        screen = backStack.removeLastOrNull() ?: defaultTab()
    }

    fun canGoBack(): Boolean = backStack.isNotEmpty()

    fun defaultTab(): Screen = Screen.Entries(EntriesList.Unread)

    fun logout() {
        podcastPlayer.stop()
        clearEntryOverrides()
        scope.launch {
            withDb {
                db.transaction {
                    db.conf.delete()
                    db.link.deleteAll()
                    db.entry.deleteAll()
                    db.feed.deleteAll()
                    // Tags outlive their feeds (feed_tag cascades, tag does
                    // not), so they must be cleared explicitly or they would
                    // reappear in the Tags tab after the next sign-in.
                    db.tag.deleteAll()
                }
            }
            conf = ConfTable.defaultConf()
            unreadCount = 0
            bookmarkedCount = 0
            hasPodcasts = false
            authNotice = null
            backStack.clear()
            screen = Screen.Auth
            applyBackgroundSync()
        }
    }

    /**
     * Drops credentials the server has rejected and returns to the sign-in
     * screen, explaining why. Unlike [logout] the cached feeds and entries are
     * kept: only the credentials are invalid, and signing back in must not have
     * to re-download the whole library.
     *
     * A 401 raised while the sign-in screen is already showing came from a
     * rejected login attempt rather than from an established session, so there
     * is nothing to tear down; [org.vestifeed.ui.screens.AuthScreen] shows that
     * error itself.
     */
    private suspend fun invalidateSession() {
        if (!connected || screen is Screen.Auth) {
            AuthEvents.reset()
            return
        }
        podcastPlayer.stop()
        clearEntryOverrides()
        withDb {
            db.conf.update { it.copy(minifluxUrl = null, minifluxToken = null) }
        }
        conf = withDb { db.conf.select() }
        authNotice = getString(Res.string.session_expired)
        backStack.clear()
        screen = Screen.Auth
        // Cancel explicitly rather than deriving from conf: the backend is
        // still Miniflux here, it just has no credentials, so the derived
        // answer would leave work scheduled that can only fail.
        platform.applyBackgroundSync(
            enabled = false,
            intervalMillis = conf.backgroundSyncIntervalMillis,
        )
        // Reset so the counter cannot replay this eviction to a later
        // collector; the next 401 starts from a clean slate.
        AuthEvents.reset()
    }
}
