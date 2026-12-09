package app.scratchnotes.data

import androidx.room.migration.Migration
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        AppDb::class.java,
    )

    @Test
    fun `migration 1 to 3 preserves note and adds draft columns and note indices`() {
        helper.createDatabase(DB_NAME, 1).apply {
            execSQL(
                """INSERT INTO notes
                    (id, body, title, titleSource, pinned, trashedAt, eventAtUtc, eventZone,
                     eventAllDay, dismissedEventAtUtc, enrichStatus, enrichError, revision,
                     createdAt, updatedAt)
                    VALUES (7, 'legacy body', 'legacy title', 'USER', 1, NULL, 1234,
                            'America/New_York', 0, 1111, 'DONE', NULL, 4, 100, 200)"""
            )
            execSQL("INSERT INTO draft (id, body, pinned, updatedAt) VALUES (0, 'draft', 1, 300)")
            close()
        }

        val migrated = helper.runMigrationsAndValidate(
            DB_NAME, 3, true, migration("MIGRATION_1_2"), migration("MIGRATION_2_3")
        )
        migrated.query("SELECT * FROM notes WHERE id = 7").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("legacy body", cursor.getString(cursor.getColumnIndexOrThrow("body")))
            assertEquals("legacy title", cursor.getString(cursor.getColumnIndexOrThrow("title")))
            assertEquals("USER", cursor.getString(cursor.getColumnIndexOrThrow("titleSource")))
            assertEquals(1, cursor.getInt(cursor.getColumnIndexOrThrow("pinned")))
            assertEquals(1234L, cursor.getLong(cursor.getColumnIndexOrThrow("eventAtUtc")))
            assertEquals("America/New_York", cursor.getString(cursor.getColumnIndexOrThrow("eventZone")))
            assertEquals(4L, cursor.getLong(cursor.getColumnIndexOrThrow("revision")))
            assertEquals(100L, cursor.getLong(cursor.getColumnIndexOrThrow("createdAt")))
            assertEquals(200L, cursor.getLong(cursor.getColumnIndexOrThrow("updatedAt")))
        }
        migrated.query("SELECT manualEventAtUtc, manualEventAllDay FROM draft WHERE id = 0").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertTrue(cursor.isNull(0))
            assertEquals(0, cursor.getInt(1))
        }
        assertTrue(indexNames(migrated).contains("index_notes_trashedAt_pinned_updatedAt"))
        assertTrue(indexNames(migrated).contains("index_notes_eventAtUtc"))
        migrated.close()
    }

    @Test
    fun `migration 3 to 4 backfills unique syncIds and adds the index`() {
        helper.createDatabase(DB_NAME, 3).apply {
            for (id in 1..3) {
                execSQL(
                    """INSERT INTO notes
                        (id, body, title, titleSource, pinned, trashedAt, eventAtUtc, eventZone,
                         eventAllDay, dismissedEventAtUtc, enrichStatus, enrichError, revision,
                         createdAt, updatedAt)
                        VALUES ($id, 'body $id', 'title $id', 'USER', 0, NULL, NULL, NULL,
                                0, NULL, 'IDLE', NULL, 0, $id, $id)"""
                )
            }
            close()
        }

        val migrated = helper.runMigrationsAndValidate(DB_NAME, 4, true, migration("MIGRATION_3_4"))
        val syncIds = mutableListOf<String>()
        migrated.query("SELECT syncId FROM notes").use { cursor ->
            while (cursor.moveToNext()) syncIds.add(cursor.getString(0))
        }
        assertEquals(3, syncIds.size)
        assertTrue(syncIds.all { it.isNotBlank() })
        assertEquals(3, syncIds.toSet().size)
        assertTrue(indexNames(migrated).contains("index_notes_syncId"))
        migrated.close()
    }

    @Test
    fun `migration 4 to 5 adds a null archivedAt column`() {
        helper.createDatabase(DB_NAME, 4).apply {
            execSQL(
                """INSERT INTO notes
                    (id, syncId, body, title, titleSource, pinned, trashedAt, eventAtUtc, eventZone,
                     eventAllDay, dismissedEventAtUtc, enrichStatus, enrichError, revision,
                     createdAt, updatedAt)
                    VALUES (1, 'sync-1', 'body', 'title', 'USER', 0, NULL, NULL, NULL,
                            0, NULL, 'IDLE', NULL, 0, 100, 200)"""
            )
            close()
        }

        val migrated = helper.runMigrationsAndValidate(DB_NAME, 5, true, migration("MIGRATION_4_5"))
        migrated.query("SELECT archivedAt FROM notes WHERE id = 1").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertTrue(cursor.isNull(0))
        }
        migrated.close()
    }

    private fun migration(name: String): Migration {
        // AppDb.build() installs these migrations, but they are private. Reflection keeps
        // this test exercising the exact production Migration objects rather than copies.
        val field = AppDb::class.java.getDeclaredField(name).apply { isAccessible = true }
        return field.get(null) as Migration
    }

    private fun indexNames(db: SupportSQLiteDatabase): Set<String> =
        db.query("PRAGMA index_list('notes')").use { cursor ->
            buildSet {
                val name = cursor.getColumnIndexOrThrow("name")
                while (cursor.moveToNext()) add(cursor.getString(name))
            }
        }

    private companion object {
        const val DB_NAME = "migration-test"
    }
}
