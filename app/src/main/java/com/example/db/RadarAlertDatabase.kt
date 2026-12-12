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
        RejectedSuggestionEntity::class,
        RouteBreadcrumbEntity::class,
        TrafficCameraEntity::class,
        GpsLossMuteZoneEntity::class,
        PerformanceRunEntity::class,
        LearnedRoadControlEntity::class,
        ImportedTrafficCameraEntity::class
    ],
    version = 7,
    exportSchema = false
)
abstract class RadarAlertDatabase : RoomDatabase() {
    abstract fun alertHistoryDao(): AlertHistoryDao
    abstract fun autoMuteZoneDao(): AutoMuteZoneDao
    abstract fun rejectedSuggestionDao(): RejectedSuggestionDao
    abstract fun routeBreadcrumbDao(): RouteBreadcrumbDao
    abstract fun trafficCameraDao(): TrafficCameraDao
    abstract fun gpsLossMuteZoneDao(): GpsLossMuteZoneDao
    abstract fun performanceRunDao(): PerformanceRunDao
    abstract fun learnedRoadControlDao(): LearnedRoadControlDao
    abstract fun importedTrafficCameraDao(): ImportedTrafficCameraDao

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

        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `route_breadcrumbs` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`startLat` REAL NOT NULL, " +
                        "`startLng` REAL NOT NULL, " +
                        "`endLat` REAL NOT NULL, " +
                        "`endLng` REAL NOT NULL, " +
                        "`corridorKey` TEXT NOT NULL, " +
                        "`recordedAtMs` INTEGER NOT NULL, " +
                        "`tripSessionId` TEXT NOT NULL)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_route_breadcrumbs_recordedAtMs` " +
                        "ON `route_breadcrumbs` (`recordedAtMs`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_route_breadcrumbs_corridorKey` " +
                        "ON `route_breadcrumbs` (`corridorKey`)"
                )

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `traffic_cameras` (" +
                        "`id` TEXT NOT NULL, " +
                        "`cameraType` TEXT NOT NULL, " +
                        "`lat` REAL NOT NULL, " +
                        "`lng` REAL NOT NULL, " +
                        "`bearingDeg` REAL, " +
                        "`speedLimitMph` INTEGER, " +
                        "`roadName` TEXT NOT NULL, " +
                        "`source` TEXT NOT NULL, " +
                        "`updatedAtMs` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`id`))"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_traffic_cameras_cameraType` " +
                        "ON `traffic_cameras` (`cameraType`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_traffic_cameras_updatedAtMs` " +
                        "ON `traffic_cameras` (`updatedAtMs`)"
                )

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `gps_loss_mute_zones` (" +
                        "`id` TEXT NOT NULL, " +
                        "`label` TEXT NOT NULL, " +
                        "`entryLat` REAL NOT NULL, " +
                        "`entryLng` REAL NOT NULL, " +
                        "`radiusMeters` REAL NOT NULL, " +
                        "`hitCount` INTEGER NOT NULL, " +
                        "`enabled` INTEGER NOT NULL, " +
                        "`createdAtMs` INTEGER NOT NULL, " +
                        "`lastTriggeredAtMs` INTEGER, " +
                        "PRIMARY KEY(`id`))"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_gps_loss_mute_zones_enabled` " +
                        "ON `gps_loss_mute_zones` (`enabled`)"
                )

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `performance_runs` (" +
                        "`id` TEXT NOT NULL, " +
                        "`metricType` TEXT NOT NULL, " +
                        "`value` REAL NOT NULL, " +
                        "`startSpeedMph` REAL NOT NULL, " +
                        "`endSpeedMph` REAL NOT NULL, " +
                        "`peakSpeedMph` REAL NOT NULL, " +
                        "`recordedAtMs` INTEGER NOT NULL, " +
                        "`tripSessionId` TEXT NOT NULL, " +
                        "PRIMARY KEY(`id`))"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_performance_runs_metricType_value` " +
                        "ON `performance_runs` (`metricType`, `value`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_performance_runs_recordedAtMs` " +
                        "ON `performance_runs` (`recordedAtMs`)"
                )
            }
        }

        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `performance_runs` " +
                        "ADD COLUMN `vehicleId` TEXT NOT NULL DEFAULT 'unassigned'"
                )
                db.execSQL(
                    "ALTER TABLE `performance_runs` " +
                        "ADD COLUMN `vehicleName` TEXT NOT NULL DEFAULT 'Unassigned'"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_performance_runs_vehicleId_metricType_value` " +
                        "ON `performance_runs` (`vehicleId`, `metricType`, `value`)"
                )
            }
        }

        val MIGRATION_4_5: Migration = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `learned_road_controls` (" +
                        "`id` TEXT NOT NULL, " +
                        "`controlType` TEXT NOT NULL, " +
                        "`latitude` REAL NOT NULL, " +
                        "`longitude` REAL NOT NULL, " +
                        "`headingDeg` REAL, " +
                        "`roadName` TEXT, " +
                        "`stopCount` INTEGER NOT NULL, " +
                        "`passThroughCount` INTEGER NOT NULL, " +
                        "`avgStopDurationMs` INTEGER NOT NULL, " +
                        "`distinctTripIdsCsv` TEXT NOT NULL, " +
                        "`status` TEXT NOT NULL, " +
                        "`createdAtMs` INTEGER NOT NULL, " +
                        "`lastSeenAtMs` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`id`))"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_learned_road_controls_status` " +
                        "ON `learned_road_controls` (`status`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_learned_road_controls_controlType_status` " +
                        "ON `learned_road_controls` (`controlType`, `status`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_learned_road_controls_latitude_longitude` " +
                        "ON `learned_road_controls` (`latitude`, `longitude`)"
                )

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `imported_traffic_cameras` (" +
                        "`id` TEXT NOT NULL, " +
                        "`cameraType` TEXT NOT NULL, " +
                        "`latitude` REAL NOT NULL, " +
                        "`longitude` REAL NOT NULL, " +
                        "`headingDeg` REAL, " +
                        "`speedLimitMph` INTEGER, " +
                        "`roadName` TEXT, " +
                        "`sourceLabel` TEXT NOT NULL, " +
                        "`importedAtMs` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`id`))"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_imported_traffic_cameras_cameraType` " +
                        "ON `imported_traffic_cameras` (`cameraType`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_imported_traffic_cameras_latitude_longitude` " +
                        "ON `imported_traffic_cameras` (`latitude`, `longitude`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_imported_traffic_cameras_importedAtMs` " +
                        "ON `imported_traffic_cameras` (`importedAtMs`)"
                )
            }
        }

        val MIGRATION_5_6: Migration = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `auto_mute_zones` " +
                        "ADD COLUMN `suppressCameraCallout` INTEGER NOT NULL DEFAULT 1"
                )
                db.execSQL(
                    "ALTER TABLE `auto_mute_zones` " +
                        "ADD COLUMN `linkedCameraId` TEXT DEFAULT NULL"
                )
                db.execSQL(
                    "ALTER TABLE `auto_mute_zones` " +
                        "ADD COLUMN `mrcdConfirmed` INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "ALTER TABLE `alert_history` " +
                        "ADD COLUMN `linkedCameraId` TEXT DEFAULT NULL"
                )
                db.execSQL(
                    "ALTER TABLE `alert_history` " +
                        "ADD COLUMN `mrcdConfirmed` INTEGER NOT NULL DEFAULT 0"
                )
            }
        }

        val MIGRATION_6_7: Migration = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `learned_road_controls` " +
                        "ADD COLUMN `userLocked` INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "ALTER TABLE `learned_road_controls` " +
                        "ADD COLUMN `userDeleted` INTEGER NOT NULL DEFAULT 0"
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
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7)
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
