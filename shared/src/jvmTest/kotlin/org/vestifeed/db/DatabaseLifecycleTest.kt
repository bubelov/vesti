package org.vestifeed.db

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
     * A close that arrives while [Database.connect] is still opening the file
     * must win: publishing the handle afterwards would leave the database
     * looking closed while a connection nobody owns stays open (and, on
     * Windows, keeps the file locked).
     *
     * The driver holds `open()` until the test has closed the database, which
     * makes the interleaving deterministic instead of a race.
     */
    @Test
    fun closeWhileConnectingClosesTheFreshHandleAndPublishesNothing() = runBlocking<Unit> {
        val openEntered = CountDownLatch(1)
        val releaseOpen = CountDownLatch(1)
        val bundled = BundledSQLiteDriver()
        var handleClosed = false

        val driver = object : SQLiteDriver {
            override fun open(fileName: String): SQLiteConnection {
                openEntered.countDown()
                assertTrue(
                    "the test never released open()",
                    releaseOpen.await(5, TimeUnit.SECONDS),
                )
                val conn = bundled.open(fileName)
                return object : SQLiteConnection by conn {
                    override fun close() {
                        handleClosed = true
                        conn.close()
                    }
                }
            }
        }

        val db = Database(driver, file.absolutePath)
        val connecting = launch(Dispatchers.IO) { db.connect() }
        assertTrue("connect() never reached the driver", openEntered.await(5, TimeUnit.SECONDS))

        // connect() is parked inside open(); close before it can publish.
        db.close()
        releaseOpen.countDown()
        connecting.join()

        assertTrue("the handle opened by the cancelled connect must be closed", handleClosed)
        assertFalse(
            "connect() must not publish a handle after close()",
            runCatching { db.entry.selectCount() }.isSuccess,
        )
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
