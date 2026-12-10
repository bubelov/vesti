package org.vestifeed.db

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Closing a database must leave it in a state a later [Database.connect] can
 * recover from: a host that tears down its database handle and opens the same
 * file again in the same process must not be left with a closed connection.
 */
class DatabaseLifecycleTest {

    private lateinit var file: File

    @Before
    fun before() {
        file = File.createTempFile("vesti-lifecycle-test", ".db")
    }

    @After
    fun after() {
        file.delete()
    }

    @Test
    fun closeThenConnect_opensTheFileAgain() = runBlocking<Unit> {
        val db = Database(BundledSQLiteDriver(), file.absolutePath)
        db.connect()
        db.conf.update { it.copy(language = "ru") }

        db.close()
        assertTrue(
            "a closed database must not hand out tables",
            runCatching { db.conf.select() }.isFailure,
        )

        db.connect()
        assertEquals("ru", db.conf.select().language)
    }

    @Test
    fun close_isIdempotent() = runBlocking<Unit> {
        val db = Database(BundledSQLiteDriver(), file.absolutePath)
        db.connect()

        db.close()
        db.close()
    }

    /**
     * A nightly that migrated the schema to a newer version must not be opened
     * by an older build, which would run statements against columns and tables
     * it does not know.
     */
    @Test
    fun connectRefusesADatabaseWrittenByANewerBuild() = runBlocking<Unit> {
        BundledSQLiteDriver().open(file.absolutePath).use { conn ->
            conn.execSQL("CREATE TABLE conf (backend TEXT) STRICT;")
            conn.execSQL("PRAGMA user_version=${Database.SCHEMA_VERSION + 1};")
        }

        val db = Database(BundledSQLiteDriver(), file.absolutePath)
        assertTrue(runCatching { db.connect() }.isFailure)
    }
}
