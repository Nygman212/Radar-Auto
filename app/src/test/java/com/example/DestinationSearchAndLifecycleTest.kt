package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.service.DestinationSuggestion
import com.example.state.RadarAppState
import com.example.state.RadarCommand
import com.example.state.RecentDestinationsStore
import com.example.state.RouteDestination
import com.example.state.SessionExitPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DestinationSearchAndLifecycleTest {

    @After
    fun tearDown() {
        RadarAppState.resetSessionLifecycleForTest()
    }

    @Test
    fun `SessionExitPolicy disconnects and exits only when trip is over and Android Auto disconnects`() {
        // Not connected via Auto -> do not auto-kill standalone phone session
        assertFalse(
            SessionExitPolicy.shouldDisconnectAndExit(
                carWasConnectedInSession = false,
                carSessionCurrentlyActive = false,
                tripCompleted = true,
                hasActiveDestination = false
            )
        )

        // Car is still active -> stay running even after tripCompleted fires until Auto unplugs
        assertFalse(
            SessionExitPolicy.shouldDisconnectAndExit(
                carWasConnectedInSession = true,
                carSessionCurrentlyActive = true,
                tripCompleted = true,
                hasActiveDestination = false
            )
        )

        // Car disconnected, trip still actively navigating -> keep nav service alive
        assertFalse(
            SessionExitPolicy.shouldDisconnectAndExit(
                carWasConnectedInSession = true,
                carSessionCurrentlyActive = false,
                tripCompleted = false,
                hasActiveDestination = true
            )
        )

        // Trip is over AND Android Auto disconnected -> disconnect & exit
        assertTrue(
            SessionExitPolicy.shouldDisconnectAndExit(
                carWasConnectedInSession = true,
                carSessionCurrentlyActive = false,
                tripCompleted = true,
                hasActiveDestination = false
            )
        )

        // Auto unplugged with no active destination remaining -> disconnect & exit
        assertTrue(
            SessionExitPolicy.shouldDisconnectAndExit(
                carWasConnectedInSession = true,
                carSessionCurrentlyActive = false,
                tripCompleted = false,
                hasActiveDestination = false
            )
        )
    }

    @Test
    fun `RadarAppState disconnects and signals exit once trip arrives and Android Auto disconnects`() {
        RadarAppState.resetSessionLifecycleForTest()
        var exitCallbackCount = 0
        val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val collectJob = collectorScope.launch {
            RadarAppState.commands.collect { cmd ->
                if (cmd is RadarCommand.DisconnectAndExit) exitCallbackCount++
            }
        }
        try {
            val dest = RouteDestination(
                placeId = "place-austin-1",
                name = "Austin Capitol",
                address = "1100 Congress Ave, Austin, TX",
                lat = 30.2747,
                lng = -97.7404
            )

            RadarAppState.onCarConnected()
            RadarAppState.startNavigation(dest)
            assertTrue(RadarAppState.carSessionActive.value)
            assertFalse(RadarAppState.shouldExitApp.value)

            // Arriving while car still connected clears destination & marks trip completed, but waits for unplug
            RadarAppState.markTripCompleted("Arrived at destination")
            assertTrue(RadarAppState.tripCompleted.value)
            assertNull(RadarAppState.activeDestination.value)
            assertFalse(RadarAppState.shouldExitApp.value)
            assertEquals(0, exitCallbackCount)

            // Now Android Auto disconnects -> triggers disconnect & exit
            RadarAppState.onCarDisconnected()
            assertFalse(RadarAppState.carSessionActive.value)
            assertTrue(RadarAppState.shouldExitApp.value)
            assertEquals(1, exitCallbackCount)

            RadarAppState.acknowledgeExitHandled()
            assertFalse(RadarAppState.shouldExitApp.value)
        } finally {
            collectJob.cancel()
            collectorScope.cancel()
        }
    }

    @Test
    fun `RadarAppState disconnects and signals exit if Auto disconnected mid-route and trip then ends`() {
        RadarAppState.resetSessionLifecycleForTest()
        var exitCallbackCount = 0
        val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val collectJob = collectorScope.launch {
            RadarAppState.commands.collect { cmd ->
                if (cmd is RadarCommand.DisconnectAndExit) exitCallbackCount++
            }
        }
        try {
            val dest = RouteDestination("p2", "Target", "Austin, TX", 30.2, -97.7)
            RadarAppState.onCarConnected()
            RadarAppState.startNavigation(dest)

            // Auto disconnects while route still marked active
            RadarAppState.onCarDisconnected()
            assertFalse(RadarAppState.shouldExitApp.value)
            assertEquals(0, exitCallbackCount)

            // User stops/ends navigation -> trip is over and Auto is already disconnected -> exit!
            RadarAppState.stopNavigation(markTripEnded = true)
            assertTrue(RadarAppState.tripCompleted.value)
            assertTrue(RadarAppState.shouldExitApp.value)
            assertEquals(1, exitCallbackCount)
        } finally {
            collectJob.cancel()
            collectorScope.cancel()
        }
    }

    @Test
    fun `DestinationSuggestion formats distance in miles and secondary line cleanly`() {
        val near = DestinationSuggestion(
            placeId = "id1",
            primaryText = "Shell",
            secondaryText = "1200 Lamar Blvd, Austin, TX",
            distanceMeters = 2414
        )
        assertEquals("1.5 mi", near.formattedDistanceMiles())
        assertEquals("1.5 mi • 1200 Lamar Blvd, Austin, TX", near.formattedSecondaryLine())

        val far = DestinationSuggestion(
            placeId = "id2",
            primaryText = "Dallas",
            secondaryText = "TX",
            distanceMeters = 313_820
        )
        assertEquals("195 mi", far.formattedDistanceMiles())
        assertNull(near.copy(distanceMeters = null).formattedDistanceMiles())
    }

    @Test
    fun `RecentDestinationsStore deduplicates and persists destinations in DataStore`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = RecentDestinationsStore(context)
        store.clear()

        val first = RouteDestination("p1", "Shell Station", "101 Main St", 30.26, -97.74)
        val second = RouteDestination("p2", "HEB Plus", "202 Congress Ave", 30.28, -97.75)

        store.saveDestination(first)
        store.saveDestination(second)
        store.saveDestination(first) // Re-selecting moves it to top without duplicate

        val saved = store.recentDestinationsFlow.first()
        assertEquals(2, saved.size)
        assertEquals("p1", saved[0].placeId)
        assertEquals("p2", saved[1].placeId)

        val roundTrip = RecentDestinationsStore.deserialize(RecentDestinationsStore.serialize(saved))
        assertEquals(saved, roundTrip)

        store.clear()
        assertTrue(store.recentDestinationsFlow.first().isEmpty())
    }
}
