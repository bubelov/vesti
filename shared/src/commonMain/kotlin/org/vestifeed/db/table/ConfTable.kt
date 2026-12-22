package org.vestifeed.db.table

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.execSQL
import org.vestifeed.db.bindTextOrNull
import org.vestifeed.db.getTextOrNull
import org.vestifeed.db.withTransaction
import kotlin.use

class ConfTable(private val conn: SQLiteConnection) {
    companion object {
        const val SCHEMA = """
            CREATE TABLE conf (
                backend TEXT,
                miniflux_url TEXT,
                miniflux_token TEXT,
                minifluxIncrementalSyncTimestamp TEXT,
                show_preview_images INTEGER NOT NULL,
                crop_preview_images INTEGER NOT NULL,
                sync_on_startup INTEGER NOT NULL,
                sync_in_background INTEGER NOT NULL,
                background_sync_interval_millis INTEGER NOT NULL,
                use_built_in_browser INTEGER NOT NULL,
                show_preview_text INTEGER NOT NULL,
                entry_body_font_size INTEGER NOT NULL,
                show_author_name INTEGER NOT NULL DEFAULT 0,
                use_built_in_audio_player INTEGER NOT NULL DEFAULT 0,
                show_tags_tab INTEGER NOT NULL DEFAULT 0,
                show_podcasts_tab INTEGER NOT NULL DEFAULT 0,
                entries_view TEXT NOT NULL DEFAULT 'cards',
                language TEXT,
                last_sync_at TEXT,
                last_prune_at TEXT,
                deepseek_api_key TEXT,
                id INTEGER NOT NULL DEFAULT 1
            ) STRICT;
        """

        /**
         * Makes the table a true singleton. Every insert leaves `id` at its
         * default of 1, so [insert]'s `INSERT OR REPLACE` now replaces the one
         * configuration row instead of appending a second one that `select`
         * could shadow. A unique index rather than a primary key because the
         * column is added to existing databases with `ALTER TABLE`, which
         * cannot add a primary key.
         */
        const val SINGLETON_INDEX = """
            CREATE UNIQUE INDEX index_conf_singleton ON conf(id);
        """

        fun defaultConf(): Conf = Conf(
            backend = null,
            minifluxUrl = null,
            minifluxToken = null,
            minifluxIncrementalSyncTimestamp = null,
            showPreviewImages = true,
            cropPreviewImages = true,
            syncOnStartup = true,
            syncInBackground = true,
            backgroundSyncIntervalMillis = 10800000L,
            useBuiltInBrowser = true,
            showPreviewText = true,
            entryBodyFontSize = 16,
            showAuthorName = false,
            useBuiltInAudioPlayer = true,
            showTagsTab = false,
            showPodcastsTab = true,
            entriesView = EntriesView.Cards,
            language = null,
            lastSyncAt = null,
            lastPruneAt = null,
            deepSeekApiKey = null,
        )
    }

    enum class Backend {
        Miniflux,
        Embedded,
    }

    /** How the entries screens lay their rows out. */
    enum class EntriesView {
        /** One column of compact rows with the preview image on the left. */
        List,

        /** A grid of Material cards with the preview image on top. */
        Cards,
    }

    data class Conf(
        // miniflux or embedded
        val backend: Backend?,
        // https://miniflux.app/docs/api.html
        val minifluxUrl: String?,
        // Per-application API keys (since version 2.0.21) -> preferred method
        val minifluxToken: String?,
        // if null, should fetch read + starred and set to
        // current timestamp to fetch future updates
        val minifluxIncrementalSyncTimestamp: String?,
        // based on HTML OpenGraph tags
        val showPreviewImages: Boolean,
        // fixed height
        val cropPreviewImages: Boolean,
        // default on when it's cheap (Miniflux)
        // default off when it's expensive (embedded)
        val syncOnStartup: Boolean,
        // pre-fetched news speed things up when user comes back
        val syncInBackground: Boolean,
        val backgroundSyncIntervalMillis: Long,
        val useBuiltInBrowser: Boolean,
        val showPreviewText: Boolean,
        // size of the entry body text in sp
        val entryBodyFontSize: Int,
        // off by default; when true the entries adapter shows the author on
        // the secondary line between the feed title and the post date
        val showAuthorName: Boolean,
        // on by default; when true, downloaded audio enclosures are played
        // inside the app instead of being handed off to an external player
        val useBuiltInAudioPlayer: Boolean,
        // off by default; when true, the bottom nav shows a "Tags"
        // tab listing the user's tags and filtering entries by tag on click
        val showTagsTab: Boolean,
        // on by default, but the tab only appears when a feed actually has
        // audio enclosures; when true, the bottom nav shows a "Podcasts" tab
        // listing all audio enclosures on the device, sorted by entry publish
        // date
        val showPodcastsTab: Boolean,
        // how the entries screens lay their rows out
        val entriesView: EntriesView,
        // UI language override as a `values-<code>` qualifier (e.g. "ru"),
        // or null to follow the system locale. The default String? keeps
        // callers that predate this field source-compatible.
        val language: String? = null,
        // Wall-clock instant of the last successful sync, or null before the
        // first one, as the fixed-width text of Instant.toDbString (the same
        // form the entry timestamps use). Unlike minifluxIncrementalSyncTimestamp
        // (a server-side changed_at cursor that may not move at all when
        // nothing changed), this is refreshed after every completed sync.
        val lastSyncAt: String? = null,
        // Wall-clock instant of the last deleted-entry reconcile with the
        // server, or null when it has never run. Used to schedule the prune at
        // most once a day.
        val lastPruneAt: String? = null,
        // The reader's own DeepSeek API key, used by the experimental actions in
        // the entry reader. Null until one is entered, which is also what hides
        // those actions.
        val deepSeekApiKey: String? = null,
    ) {
        /**
         * Whether the selected backend has everything it needs to sync.
         *
         * A Miniflux session whose URL or token was cleared (for example after
         * a 401) still names the backend but cannot reach it; treating that as
         * signed in would open the main UI and schedule work that can only
         * fail.
         */
        val isConfigured: Boolean
            get() = when (backend) {
                ConfTable.Backend.Miniflux ->
                    !minifluxUrl.isNullOrBlank() && !minifluxToken.isNullOrBlank()

                ConfTable.Backend.Embedded -> true
                null -> false
            }
    }

    private fun SQLiteStatement.toConf(): Conf = Conf(
        backend = getBackendOrNull(0),
        minifluxUrl = getTextOrNull(1),
        minifluxToken = getTextOrNull(2),
        minifluxIncrementalSyncTimestamp = getTextOrNull(3),
        showPreviewImages = getInt(4) == 1,
        cropPreviewImages = getInt(5) == 1,
        syncOnStartup = getInt(6) == 1,
        syncInBackground = getInt(7) == 1,
        backgroundSyncIntervalMillis = getLong(8),
        useBuiltInBrowser = getInt(9) == 1,
        showPreviewText = getInt(10) == 1,
        entryBodyFontSize = getInt(11),
        showAuthorName = getInt(12) == 1,
        useBuiltInAudioPlayer = getInt(13) == 1,
        showTagsTab = getInt(14) == 1,
        showPodcastsTab = getInt(15) == 1,
        entriesView = getEntriesView(16),
        language = getTextOrNull(17),
        lastSyncAt = getTextOrNull(18),
        lastPruneAt = getTextOrNull(19),
        deepSeekApiKey = getTextOrNull(20),
    )

    suspend fun insert(conf: Conf) {
        conn.prepare(
            """
            INSERT OR REPLACE INTO conf (backend, miniflux_url, miniflux_token, minifluxIncrementalSyncTimestamp, show_preview_images, crop_preview_images, sync_on_startup, sync_in_background, background_sync_interval_millis, use_built_in_browser, show_preview_text, entry_body_font_size, show_author_name, use_built_in_audio_player, show_tags_tab, show_podcasts_tab, entries_view, language, last_sync_at, last_prune_at, deepseek_api_key)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?);
            """
        ).use { stmt ->
            stmt.bindTextOrNull(1, conf.backend?.name?.lowercase())
            stmt.bindTextOrNull(2, conf.minifluxUrl)
            stmt.bindTextOrNull(3, conf.minifluxToken)
            stmt.bindTextOrNull(4, conf.minifluxIncrementalSyncTimestamp)
            stmt.bindInt(5, if (conf.showPreviewImages) 1 else 0)
            stmt.bindInt(6, if (conf.cropPreviewImages) 1 else 0)
            stmt.bindInt(7, if (conf.syncOnStartup) 1 else 0)
            stmt.bindInt(8, if (conf.syncInBackground) 1 else 0)
            stmt.bindLong(9, conf.backgroundSyncIntervalMillis)
            stmt.bindInt(10, if (conf.useBuiltInBrowser) 1 else 0)
            stmt.bindInt(11, if (conf.showPreviewText) 1 else 0)
            stmt.bindInt(12, conf.entryBodyFontSize)
            stmt.bindInt(13, if (conf.showAuthorName) 1 else 0)
            stmt.bindInt(14, if (conf.useBuiltInAudioPlayer) 1 else 0)
            stmt.bindInt(15, if (conf.showTagsTab) 1 else 0)
            stmt.bindInt(16, if (conf.showPodcastsTab) 1 else 0)
            stmt.bindText(17, conf.entriesView.name.lowercase())
            stmt.bindTextOrNull(18, conf.language)
            stmt.bindTextOrNull(19, conf.lastSyncAt)
            stmt.bindTextOrNull(20, conf.lastPruneAt)
            stmt.bindTextOrNull(21, conf.deepSeekApiKey)
            stmt.step()
        }
    }

    suspend fun select(): Conf {
        conn.prepare(
            """
            SELECT backend, miniflux_url, miniflux_token, minifluxIncrementalSyncTimestamp, show_preview_images, crop_preview_images, sync_on_startup, sync_in_background, background_sync_interval_millis, use_built_in_browser, show_preview_text, entry_body_font_size, show_author_name, use_built_in_audio_player, show_tags_tab, show_podcasts_tab, entries_view, language, last_sync_at, last_prune_at, deepseek_api_key
            FROM conf
            """
        ).use { stmt ->
            return if (stmt.step()) {
                stmt.toConf()
            } else {
                defaultConf()
            }
        }
    }

    suspend fun update(newConf: (Conf) -> Conf) {
        withTransaction(conn) {
            val updatedConf = newConf(select())
            delete()
            insert(updatedConf)
        }
    }

    suspend fun delete() {
        conn.execSQL("DELETE FROM conf")
    }

    /**
     * The stored backend, or null when the column is empty or names a backend
     * this build does not know.
     *
     * Lenient on purpose: a value written by a newer build (a backend we have
     * no code for) must not throw from the settings read that every screen
     * performs. Reporting "not configured" is the honest answer — the app then
     * shows the sign-in screen instead of crashing — and it mirrors what
     * [getEntriesView] already does for an unknown view.
     */
    private fun SQLiteStatement.getBackendOrNull(index: Int): Backend? =
        if (isNull(index)) null else {
            val value = getText(index).lowercase()
            Backend.entries.firstOrNull { it.name.lowercase() == value }
        }

    private fun SQLiteStatement.getEntriesView(index: Int): EntriesView {
        val value = getText(index).lowercase()
        return EntriesView.entries.firstOrNull { it.name.lowercase() == value } ?: EntriesView.Cards
    }
}
