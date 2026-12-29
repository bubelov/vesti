package org.vestifeed.db

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import java.io.File
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.vestifeed.db.table.ConfTable
import org.vestifeed.db.table.EntryTable
import org.vestifeed.db.table.FeedTable
import org.vestifeed.db.table.TagTable

class DatabaseBackupTest {

    private lateinit var sourceFile: File
    private lateinit var restoredFile: File

    @Before
    fun before() {
        sourceFile = File.createTempFile("vesti-backup-source", ".db")
        restoredFile = File.createTempFile("vesti-backup-restored", ".db")
        restoredFile.delete()
    }

    @After
    fun after() {
        sourceFile.delete()
        restoredFile.delete()
    }

    @Test
    fun backupFileName_isCompactUtcTimestamp() {
        val instant = Instant.parse("2026-12-29T11:02:33.123Z")
        assertEquals("vesti-backup-20261229-110233.sql.gz", databaseBackupFileName(instant))
    }

    @Test
    fun exportBackup_roundTripsSchemaDataAndCredentials() = runBlocking<Unit> {
        val db = Database(BundledSQLiteDriver(), sourceFile.absolutePath)
        db.connect()

        val token = "token-with-'quotes'-and\nnewline"
        db.conf.update {
            it.copy(
                backend = ConfTable.Backend.Miniflux,
                minifluxUrl = "https://miniflux.example",
                minifluxToken = token,
                deepSeekApiKey = "sk-test-secret",
                language = "ru",
            )
        }
        db.feed.insertOrReplace(
            FeedTable.Feed(
                id = "feed-1",
                title = "Feed's \"quoted\" title\nsecond line",
                extOpenEntriesInBrowser = true,
                extShowPreviewImages = null,
            )
        )
        db.tag.insertOrReplace(
            TagTable.Tag(
                id = "tag-1",
                name = "Tag's name",
                extSource = TagTable.Source.Embedded,
                extMinifluxId = 42L,
            )
        )
        val published = Instant.parse("2026-11-30T10:00:00Z")
        db.entry.insertOrReplace(
            listOf(
                EntryTable.Entry(
                    contentType = "text/html",
                    contentSrc = null,
                    contentText = "<p>Body ' text</p>",
                    summary = "Summary",
                    id = "entry-1",
                    feedId = "feed-1",
                    title = "Entry title",
                    published = published,
                    updated = published,
                    authorName = "Author",
                    extRead = true,
                    extReadSynced = false,
                    extBookmarked = true,
                    extBookmarkedSynced = true,
                    extCommentsUrl = "",
                    extOpenGraphImageChecked = false,
                    extOpenGraphImageUrl = "",
                    extOpenGraphImageFetchedAt = null,
                    extOpenGraphImageLog = "[]",
                )
            )
        )

        val dump = db.exportBackup()
        db.close()

        assertTrue("the dump carries the schema version", dump.contains("PRAGMA user_version=24;"))
        assertTrue("the dump keeps stored credentials verbatim", dump.contains("sk-test-secret"))
        assertTrue(
            "single quotes are escaped",
            dump.contains("'token-with-''quotes''-and\nnewline'"),
        )
        assertTrue("NULL values are preserved", dump.contains("NULL"))
        assertFalse("internal sqlite tables are not dumped", dump.contains("CREATE TABLE sqlite_sequence"))

        val conn = BundledSQLiteDriver().open(restoredFile.absolutePath)
        try {
            for (statement in splitSqlStatements(dump)) {
                conn.execSQL(statement)
            }
        } finally {
            conn.close()
        }

        val restored = Database(BundledSQLiteDriver(), restoredFile.absolutePath)
        try {
            restored.connect()

            val conf = restored.conf.select()
            assertEquals(ConfTable.Backend.Miniflux, conf.backend)
            assertEquals("https://miniflux.example", conf.minifluxUrl)
            assertEquals(token, conf.minifluxToken)
            assertEquals("sk-test-secret", conf.deepSeekApiKey)
            assertEquals("ru", conf.language)

            assertEquals(
                FeedTable.Feed(
                    id = "feed-1",
                    title = "Feed's \"quoted\" title\nsecond line",
                    extOpenEntriesInBrowser = true,
                    extShowPreviewImages = null,
                ),
                restored.feed.selectById("feed-1"),
            )
            assertEquals(
                TagTable.Tag(
                    id = "tag-1",
                    name = "Tag's name",
                    extSource = TagTable.Source.Embedded,
                    extMinifluxId = 42L,
                ),
                restored.tag.selectById("tag-1"),
            )
            val entry = restored.entry.selectById("entry-1")!!
            assertEquals("Entry title", entry.title)
            assertEquals("<p>Body ' text</p>", entry.contentText)
            assertEquals(null, entry.contentSrc)
            assertEquals(true, entry.extRead)
            assertEquals(false, entry.extReadSynced)
            assertEquals(published, entry.published)
        } finally {
            restored.close()
        }
    }

    @Test
    fun restoreBackup_replacesTheCurrentDatabaseAndRejectsNewerSchemas() = runBlocking<Unit> {
        val source = Database(BundledSQLiteDriver(), sourceFile.absolutePath)
        source.connect()
        source.conf.update {
            it.copy(
                backend = ConfTable.Backend.Embedded,
                language = "de",
                deepSeekApiKey = "restored-key",
            )
        }
        source.feed.insertOrReplace(
            FeedTable.Feed(
                id = "restored-feed",
                title = "Restored feed",
                extOpenEntriesInBrowser = null,
                extShowPreviewImages = false,
            )
        )
        val dump = source.exportBackup()
        source.close()

        val target = Database(BundledSQLiteDriver(), restoredFile.absolutePath)
        target.connect()
        target.conf.update {
            it.copy(backend = ConfTable.Backend.Embedded, language = "fr", deepSeekApiKey = "old-key")
        }
        target.feed.insertOrReplace(
            FeedTable.Feed(
                id = "old-feed",
                title = "Old feed",
                extOpenEntriesInBrowser = null,
                extShowPreviewImages = null,
            )
        )

        target.restoreBackup(dump)

        assertEquals("de", target.conf.select().language)
        assertEquals("restored-key", target.conf.select().deepSeekApiKey)
        assertEquals("Restored feed", target.feed.selectById("restored-feed")?.title)
        assertEquals(null, target.feed.selectById("old-feed"))

        val newer = dump.replace("PRAGMA user_version=24;", "PRAGMA user_version=99;")
        val failed = runCatching { target.restoreBackup(newer) }.isFailure
        assertTrue("a newer schema must be refused", failed)
        assertEquals("de", target.conf.select().language)
        assertEquals("Restored feed", target.feed.selectById("restored-feed")?.title)
        target.close()
    }

    /**
     * Splits the dump into statements the way a minimal SQL shell would: a
     * semicolon outside a string literal ends a statement, doubled quotes stay
     * inside the string, and `--` comments are skipped.
     */
    private fun splitSqlStatements(sql: String): List<String> {
        val statements = mutableListOf<String>()
        val current = StringBuilder()
        var inString = false
        var i = 0
        while (i < sql.length) {
            val c = sql[i]
            if (!inString && c == '-' && i + 1 < sql.length && sql[i + 1] == '-') {
                while (i < sql.length && sql[i] != '\n') i++
                continue
            }
            if (c == '\'') {
                if (inString && i + 1 < sql.length && sql[i + 1] == '\'') {
                    current.append("''")
                    i += 2
                    continue
                }
                inString = !inString
            }
            if (!inString && c == ';') {
                val statement = current.toString().trim()
                if (statement.isNotEmpty()) statements.add(statement)
                current.clear()
            } else {
                current.append(c)
            }
            i++
        }
        return statements
    }
}
