package com.example.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        AlertHistoryEntity::class,
        AutoMuteZoneEntity::class,
        RejectedSuggestionEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class RadarAlertDatabase : RoomDatabase() {
    abstract fun alertHistoryDao(): AlertHistoryDao
    abstract fun autoMuteZoneDao(): AutoMuteZoneDao
    abstract fun rejectedSuggestionDao(): RejectedSuggestionDao

    companion object {
        private const val DATABASE_NAME = "radarhud_alerts_v1.db"

        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE alert_history ADD COLUMN maxBars INTEGER NOT NULL DEFAULT 8")
                db.execSQL("ALTER TABLE alert_history ADD COLUMN peakStrengthTen INTEGER NOT NULL DEFAULT 2")
                db.execSQL("ALTER TABLE alert_history ADD COLUMN excludedWeakSignal INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE alert_history ADD COLUMN isBsmFlagged INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE alert_history ADD COLUMN travelDistanceMeters REAL NOT NULL DEFAULT 0.0")
                db.execSQL("ALTER TABLE alert_history ADD COLUMN tripSessionId TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE alert_history ADD COLUMN telemetryTickCount INTEGER NOT NULL DEFAULT 1")
                db.execSQL(
                    "UPDATE alert_history SET peakStrengthTen = CASE " +
                        "WHEN peakBars <= 0 THEN 1 " +
                        "WHEN CAST(ROUND(peakBars * 10.0 / 8.0) AS INTEGER) > 10 THEN 10 " +
                        "WHEN CAST(ROUND(peakBars * 10.0 / 8.0) AS INTEGER) < 1 THEN 1 " +
                        "ELSE CAST(ROUND(peakBars * 10.0 / 8.0) AS INTEGER) END"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_alert_history_radarBand_excludedWeakSignal " +
                        "ON alert_history(radarBand, excludedWeakSignal)"
                )

                db.execSQL("ALTER TABLE auto_mute_zones ADD COLUMN headingToleranceDeg REAL NOT NULL DEFAULT 45.0")
                db.execSQL("ALTER TABLE auto_mute_zones ADD COLUMN matchHeading INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE auto_mute_zones ADD COLUMN lastMatchedAtMs INTEGER")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_auto_mute_zones_radarBand_enabled " +
                        "ON auto_mute_zones(radarBand, enabled)"
                )
            }
        }

        @Volatile
        private var instance: RadarAlertDatabase? = null

        fun getInstance(context: Context): RadarAlertDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    RadarAlertDatabase::class.java,
                    DATABASE_NAME
                )
                    .addMigrations(MIGRATION_1_2)
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { instance = it }
            }
        }

        internal fun createInMemoryForTest(context: Context): RadarAlertDatabase {
            return Room.inMemoryDatabaseBuilder(
                context.applicationContext,
                RadarAlertDatabase::class.java
            )
                .allowMainThreadQueries()
                .build()
        }
    }
}
