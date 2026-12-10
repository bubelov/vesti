package org.vestifeed.db.table

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * A value written by a newer build — one whose schema this build can still
 * open, because adding an enum constant does not bump `user_version` — must
 * not make a read throw. `conf` and `tag` are read on essentially every
 * screen, so a strict lookup would turn a downgrade into a crash.
 */
class EnumDecodingTest {

    @Test
    fun unknownBackendReadsAsNotConfigured() = runBlocking<Unit> {
        BundledSQLiteDriver().open(":memory:").use { conn ->
            conn.execSQL(ConfTable.SCHEMA)
            conn.execSQL(ConfTable.SINGLETON_INDEX)
            val conf = ConfTable(conn)
            conf.insert(ConfTable.defaultConf().copy(backend = ConfTable.Backend.Miniflux))

            conn.execSQL("UPDATE conf SET backend = 'fever';")

            assertNull(conf.select().backend)
            assertEquals(false, conf.select().isConfigured)
        }
    }

    @Test
    fun unknownEntriesViewFallsBackToCards() = runBlocking<Unit> {
        BundledSQLiteDriver().open(":memory:").use { conn ->
            conn.execSQL(ConfTable.SCHEMA)
            conn.execSQL(ConfTable.SINGLETON_INDEX)
            val conf = ConfTable(conn)
            conf.insert(ConfTable.defaultConf().copy(entriesView = ConfTable.EntriesView.List))

            conn.execSQL("UPDATE conf SET entries_view = 'masonry';")

            assertEquals(ConfTable.EntriesView.Cards, conf.select().entriesView)
        }
    }

    @Test
    fun unknownTagSourceStaysLocal() = runBlocking<Unit> {
        BundledSQLiteDriver().open(":memory:").use { conn ->
            conn.execSQL(TagTable.SCHEMA)
            val tags = TagTable(conn)
            tags.insertOrReplace(
                TagTable.Tag(
                    id = "t1",
                    name = "News",
                    extSource = TagTable.Source.Miniflux,
                    extMinifluxId = 7L,
                )
            )

            conn.execSQL("UPDATE tag SET ext_source = 'pocket';")

            // `Embedded` is the safe guess: MinifluxSync only touches tags it
            // knows came from the server, so an unknown one is left alone
            // instead of being deleted as a category the server dropped.
            assertEquals(TagTable.Source.Embedded, tags.selectById("t1")?.extSource)
        }
    }
}
