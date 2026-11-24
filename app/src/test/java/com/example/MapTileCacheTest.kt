package com.example

import android.app.Application
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.phone.MapTileCacheCardContent
import com.example.service.DualTtlTileCacheWriter
import com.example.service.MapTileCacheManager
import com.example.service.MapTileCachePolicy
import com.example.service.MapTileCacheStats
import com.example.state.AppThemeMode
import com.example.ui.theme.RadarHudTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.modules.IFilesystemCache
import org.osmdroid.tileprovider.tilesource.ITileSource
import org.osmdroid.tileprovider.tilesource.XYTileSource
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.InputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MapTileCacheTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class FakeFilesystemCache : IFilesystemCache {
        val expirations = mutableMapOf<String, Long>()
        val payloads = mutableMapOf<String, ByteArray>()
        var detachCount = 0

        private fun key(source: ITileSource, tileIndex: Long): String = "${source.name()}:$tileIndex"

        override fun saveFile(
            pTileSourceInfo: ITileSource?,
            pMapTileIndex: Long,
            pStream: InputStream?,
            pExpirationTime: Long?
        ): Boolean {
            if (pTileSourceInfo == null || pStream == null) return false
            val k = key(pTileSourceInfo, pMapTileIndex)
            payloads[k] = pStream.readBytes()
            if (pExpirationTime != null) expirations[k] = pExpirationTime
            return true
        }

        override fun exists(pTileSource: ITileSource?, pMapTileIndex: Long): Boolean {
            if (pTileSource == null) return false
            return payloads.containsKey(key(pTileSource, pMapTileIndex))
        }

        override fun onDetach() {
            detachCount += 1
        }

        override fun remove(tileSource: ITileSource?, pMapTileIndex: Long): Boolean {
            if (tileSource == null) return false
            val k = key(tileSource, pMapTileIndex)
            expirations.remove(k)
            return payloads.remove(k) != null
        }

        override fun getExpirationTimestamp(pTileSource: ITileSource?, pMapTileIndex: Long): Long? {
            if (pTileSource == null) return null
            return expirations[key(pTileSource, pMapTileIndex)]
        }

        override fun loadTile(pTileSource: ITileSource?, pMapTileIndex: Long): Drawable? {
            if (pTileSource == null) return null
            return if (payloads.containsKey(key(pTileSource, pMapTileIndex))) ColorDrawable(0xFF112233.toInt()) else null
        }
    }

    private fun testSource(name: String): ITileSource =
        XYTileSource(name, 1, 19, 256, ".png", arrayOf("https://example.invalid/"))

    @Test
    fun `MapTileCachePolicy enforces 21 days for static base-satellite-label tiles and 3-5 min for live overlays`() {
        assertEquals(21L * 24L * 60L * 60L * 1000L, MapTileCachePolicy.ttlMillisForSource("TomTomBasicMain"))
        assertEquals(21L * 24L * 60L * 60L * 1000L, MapTileCachePolicy.ttlMillisForSource("TomTomBasicNight"))
        assertEquals(21L * 24L * 60L * 60L * 1000L, MapTileCachePolicy.ttlMillisForSource("TomTomSatelliteMain"))
        assertEquals(21L * 24L * 60L * 60L * 1000L, MapTileCachePolicy.ttlMillisForSource("TomTomHybridNight"))
        assertFalse(MapTileCachePolicy.isLiveOverlaySource("TomTomSatelliteMain"))

        assertEquals(3L * 60L * 1000L, MapTileCachePolicy.ttlMillisForSource("TomTomOrbisTrafficFlowDark"))
        assertEquals(3L * 60L * 1000L, MapTileCachePolicy.ttlMillisForSource("TomTomOrbisIncidentsLight"))
        assertEquals(5L * 60L * 1000L, MapTileCachePolicy.ttlMillisForSource("NwsNexrad"))
        assertTrue(MapTileCachePolicy.isLiveOverlaySource("TomTomOrbisTrafficFlowDark"))
        assertTrue(MapTileCachePolicy.isLiveOverlaySource("NwsNexrad"))
    }

    @Test
    fun `DualTtlTileCacheWriter caches static tiles for 21 days regardless of short HTTP expiry and expires live traffic after 3 min`() {
        var nowMs = 1_700_000_000_000L
        val fakeDelegate = FakeFilesystemCache()
        var hitCount = 0
        val savedSizes = mutableListOf<Long>()

        val writer = DualTtlTileCacheWriter(
            delegate = fakeDelegate,
            clockMs = { nowMs },
            onCacheHit = { hitCount += 1 },
            onNetworkSave = { _, bytes -> savedSizes.add(bytes) },
            allowDetachDelegate = false
        )

        val satSource = testSource("TomTomSatelliteMain")
        val trafficSource = testSource("TomTomOrbisTrafficFlowDark")
        val sampleBytes = ByteArray(16_384) { 42 }

        // Save static satellite tile with a short 1-hour server expiration -> writer overrides to 21 full days
        assertTrue(
            writer.saveFile(satSource, 1001L, ByteArrayInputStream(sampleBytes), nowMs + 3_600_000L)
        )
        assertEquals(listOf(16_384L), savedSizes)
        assertEquals(
            nowMs + MapTileCachePolicy.STATIC_TILE_TTL_MS,
            writer.getExpirationTimestamp(satSource, 1001L)
        )

        // Save live traffic tile -> writer enforces 3-minute TTL
        assertTrue(
            writer.saveFile(trafficSource, 2002L, ByteArrayInputStream(sampleBytes), nowMs + MapTileCachePolicy.STATIC_TILE_TTL_MS)
        )
        assertEquals(
            nowMs + MapTileCachePolicy.TRAFFIC_TILE_TTL_MS,
            writer.getExpirationTimestamp(trafficSource, 2002L)
        )

        // 2 minutes later: both static satellite and live traffic are cache hits
        nowMs += 2L * 60L * 1000L
        assertNotNull(writer.loadTile(satSource, 1001L))
        assertNotNull(writer.loadTile(trafficSource, 2002L))
        assertEquals(2, hitCount)

        // 4 minutes after save: live traffic expired -> returns null so network fetches fresh traffic,
        // while static satellite tile still serves from disk with zero API call
        nowMs += 2L * 60L * 1000L + 1_000L
        assertFalse(writer.exists(trafficSource, 2002L))
        assertNull(writer.loadTile(trafficSource, 2002L))
        assertNotNull(writer.loadTile(satSource, 1001L))
        assertEquals(3, hitCount)

        // Day 20: static satellite tile is STILL fresh and counted as a cache hit!
        nowMs = 1_700_000_000_000L + 20L * 24L * 60L * 60L * 1000L
        assertNotNull(writer.loadTile(satSource, 1001L))
        assertEquals(4, hitCount)

        // Shared writer ignores per-overlay detach calls so sibling maps keep SQLite open
        writer.onDetach()
        assertEquals(0, fakeDelegate.detachCount)
    }

    @Test
    fun `RadarHudApplication configures durable noBackupFilesDir with 21-day expiration and 500 MB cap`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val osmConfig = Configuration.getInstance()
        RadarHudApplication.configureOsmDroidTileCache(app, osmConfig)

        assertEquals(21L * 24L * 60L * 60L * 1000L, osmConfig.expirationOverrideDuration)
        assertEquals(500L * 1024L * 1024L, osmConfig.tileFileSystemCacheMaxBytes)
        assertEquals(400L * 1024L * 1024L, osmConfig.tileFileSystemCacheTrimBytes)
        assertEquals(
            MapTileCacheManager.resolveDurableOsmBaseDir(app).absolutePath,
            osmConfig.osmdroidBasePath.absolutePath
        )
        assertFalse(osmConfig.osmdroidBasePath.absolutePath.startsWith(app.cacheDir.absolutePath))
    }

    @Test
    fun `MapTileCacheStats computes hit rate, storage fraction, and formatted byte units accurately`() {
        val stats = MapTileCacheStats(
            usedBytes = 125L * 1024L * 1024L,
            maxBytes = 500L * 1024L * 1024L,
            cachedTileCount = 4_200L,
            apiCallsSaved = 750L,
            networkFetches = 250L,
            estimatedBytesSaved = 15L * 1024L * 1024L
        )
        assertEquals(75, stats.hitRatePercent)
        assertEquals(0.25f, stats.usedFraction, 0.001f)
        assertEquals("125.0 MB", stats.formattedUsedMb())
        assertEquals("500 MB", stats.formattedMaxMb())
        assertEquals("15.0 MB", stats.formattedDataSaved())
    }

    @Test
    fun `MapTileCacheCardContent renders usage, API calls saved, hit rate, and invokes refresh and confirmed clear`() {
        var refreshed = false
        var cleared = false
        val stats = MapTileCacheStats(
            usedBytes = 84_200_000L,
            maxBytes = 500L * 1024L * 1024L,
            cachedTileCount = 4_612L,
            apiCallsSaved = 1_840L,
            networkFetches = 520L,
            estimatedBytesSaved = 34_200_000L
        )

        composeRule.setContent {
            RadarHudTheme(appThemeMode = AppThemeMode.NIGHT) {
                MapTileCacheCardContent(
                    stats = stats,
                    onRefresh = { refreshed = true },
                    onClearCache = { cleared = true }
                )
            }
        }

        composeRule.onNodeWithTag("map_tile_cache_card").assertIsDisplayed()
        composeRule.onNodeWithText("21D • 500 MB").assertIsDisplayed()
        composeRule.onNodeWithText("1,840").assertIsDisplayed()
        composeRule.onNodeWithText("77% cache hit rate").assertIsDisplayed()

        composeRule.onNodeWithTag("map_cache_refresh_button").performClick()
        assertTrue(refreshed)

        composeRule.onNodeWithTag("map_cache_clear_button").performClick()
        composeRule.onNodeWithTag("confirm_clear_map_cache_button").assertIsDisplayed().performClick()
        assertTrue(cleared)
    }
}
