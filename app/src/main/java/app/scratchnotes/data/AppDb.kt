package app.scratchnotes.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [Note::class, Draft::class, Tag::class, NoteTag::class, TagSuppression::class],
    version = 5,
    exportSchema = true,
)
abstract class AppDb : RoomDatabase() {
    abstract fun draftDao(): DraftDao
    abstract fun noteDao(): NoteDao
    abstract fun tagDao(): TagDao

    companion object {
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE draft ADD COLUMN manualEventAtUtc INTEGER")
                db.execSQL("ALTER TABLE draft ADD COLUMN manualEventAllDay INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS index_notes_trashedAt_pinned_updatedAt ON notes (trashedAt, pinned, updatedAt)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_notes_eventAtUtc ON notes (eventAtUtc)")
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE notes ADD COLUMN syncId TEXT NOT NULL DEFAULT ''")
                // Backfill existing rows with random ids (uuid-like hex).
                db.execSQL("UPDATE notes SET syncId = lower(hex(randomblob(16))) WHERE syncId = ''")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_notes_syncId ON notes (syncId)")
            }
        }

        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE notes ADD COLUMN archivedAt INTEGER")
            }
        }

        fun build(context: Context): AppDb =
            Room.databaseBuilder(context, AppDb::class.java, "scratch.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
                .build()
    }
}
