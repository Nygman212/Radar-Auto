package com.example.state

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Pure-JVM JUnit 4 verification suite (zero Robolectric) for Build 108 Slice 1:
 * Single arbitrated speed source (`CAR_SPEED` priority window), projection motion lock
 * release hysteresis (`> 3.0 mph` hold / `<= 3.0 mph` for `5_000L ms`), 0 ms immediate
 * clear on projection drop or Re-lock, and 7-arg backward compatibility.
 */
class ProjectionMotionLockHysteresisTest {

    @Before
    fun setUp() {
        RadarAppState.resetSessionLifecycleForTest()
    }

    @After
    fun tearDown() {
        RadarAppState.resetSessionLifecycleForTest()
    }

    @Test
    fun constantsMatchBuild108HysteresisSpec() {
        assertEquals(2_500L, RadarAppState.CAR_HARDWARE_SPEED_PRIORITY_WINDOW_MS)
        assertEquals(3.0, RadarAppState.PASSENGER_LOCK_RELEASE_SPEED_MPH, 1e-6)
        assertEquals(5_000L, RadarAppState.PASSENGER_LOCK_LOW_SPEED_HOLD_MS)
        assertEquals(5.0, RadarAppState.PASSENGER_MOTION_LOCK_SPEED_MPH, 1e-6)
        assertEquals(35f, RadarAppState.PASSENGER_MOTION_LOCK_MAX_GPS_ACCURACY_METERS, 1e-6f)
        assertEquals(2, RadarAppState.PASSENGER_MOTION_LOCK_MIN_CONSECUTIVE_TICKS)
    }

    @Test
    fun interleavedCarSpeedAndZeroMphPhoneGnssStaysSolidlyLockedWithZeroFlapping() {
        RadarAppState.onCarConnected()
        val baseMs = 1_750_000_000_000L

        // First CAR_SPEED tick > 5 mph (tick 1 of 2 — not yet latched)
        assertFalse(
            RadarAppState.updatePassengerMotionSpeedSample(
                speedMph = 18.0,
                accuracyMeters = null,
                isCarHardwareSpeed = true,
                nowMs = baseMs
            )
        )

        // Interleaved phone GNSS 0.0 mph within 2,500 ms priority window must NOT reset tick counter
        assertFalse(
            RadarAppState.updatePassengerMotionSpeedSample(
                speedMph = 0.0,
                accuracyMeters = 12f,
                isCarHardwareSpeed = false,
                nowMs = baseMs + 100L
            )
        )

        // Second CAR_SPEED tick > 5 mph latches motion lock immediately
        assertTrue(
            RadarAppState.updatePassengerMotionSpeedSample(
                speedMph = 19.5,
                accuracyMeters = null,
                isCarHardwareSpeed = true,
                nowMs = baseMs + 200L
            )
        )
        assertTrue(RadarAppState.isPassengerMotionLocked.value)

        // Stream ~5 Hz CAR_SPEED (17–23 mph) interleaved with 1 Hz 0.0 mph phone GNSS (acc = 12f)
        val carSpeeds = doubleArrayOf(17.2, 18.4, 20.1, 21.8, 22.9, 21.0, 19.6, 17.8)
        for (i in 1..40) {
            val tickMs = baseMs + 200L + (i * 200L)
            val carLocked = RadarAppState.updatePassengerMotionSpeedSample(
                speedMph = carSpeeds[i % carSpeeds.size],
                accuracyMeters = null,
                isCarHardwareSpeed = true,
                nowMs = tickMs
            )
            assertTrue("CAR_SPEED tick #$i must remain locked", carLocked)
            assertTrue("StateFlow must remain locked on CAR_SPEED tick #$i", RadarAppState.isPassengerMotionLocked.value)

            // Every 5th tick (1 Hz), inject cabin phone GNSS 0.0 mph (acc = 12f)
            if (i % 5 == 0) {
                val gnssIgnoredResult = RadarAppState.updatePassengerMotionSpeedSample(
                    speedMph = 0.0,
                    accuracyMeters = 12f,
                    isCarHardwareSpeed = false,
                    nowMs = tickMs + 50L
                )
                assertTrue("1 Hz phone GNSS 0.0 mph must be ignored while CAR_SPEED is fresh", gnssIgnoredResult)
                assertTrue("StateFlow must not flap on interleaved phone GNSS tick #$i", RadarAppState.isPassengerMotionLocked.value)
            }
        }
    }

    @Test
    fun phoneGnssStandbyFallbackWorksWhenCarSpeedAbsentOrStale() {
        RadarAppState.onCarConnected()
        val baseMs = 1_750_000_100_000L

        // Case 1: CAR_SPEED absent — poor accuracy (> 35f) rejected; crisp GNSS (<= 35f, 2 ticks > 5 mph) locks
        assertFalse(
            RadarAppState.updatePassengerMotionSpeedSample(
                speedMph = 24.0,
                accuracyMeters = 42f,
                isCarHardwareSpeed = false,
                nowMs = baseMs
            )
        )
        assertFalse(
            RadarAppState.updatePassengerMotionSpeedSample(
                speedMph = 24.0,
                accuracyMeters = 42f,
                isCarHardwareSpeed = false,
                nowMs = baseMs + 1_000L
            )
        )
        assertFalse(
            RadarAppState.updatePassengerMotionSpeedSample(
                speedMph = 12.5,
                accuracyMeters = 20f,
                isCarHardwareSpeed = false,
                nowMs = baseMs + 2_000L
            )
        )
        assertTrue(
            RadarAppState.updatePassengerMotionSpeedSample(
                speedMph = 14.0,
                accuracyMeters = 35f,
                isCarHardwareSpeed = false,
                nowMs = baseMs + 3_000L
            )
        )
        assertTrue(RadarAppState.isPassengerMotionLocked.value)

        // Case 2: CAR_SPEED present then becomes stale (> 2_500L ms) -> phone GNSS takes over cleanly
        RadarAppState.resetSessionLifecycleForTest()
        RadarAppState.onCarConnected()
        val t0 = baseMs + 50_000L

        // Fresh CAR_SPEED at 0.0 mph establishes priority window [t0, t0 + 2_500L]
        assertFalse(
            RadarAppState.updatePassengerMotionSpeedSample(
                speedMph = 0.0,
                accuracyMeters = null,
                isCarHardwareSpeed = true,
                nowMs = t0
            )
        )
        // Exact boundary 2_500L ms: CAR_SPEED still fresh, phone GNSS > 5 mph ignored
        assertFalse(
            RadarAppState.updatePassengerMotionSpeedSample(
                speedMph = 22.0,
                accuracyMeters = 10f,
                isCarHardwareSpeed = false,
                nowMs = t0 + 2_500L
            )
        )
        // Past priority window (2_501L ms): phone GNSS tick 1 accepted (still needs 2 consecutive ticks)
        assertFalse(
            RadarAppState.updatePassengerMotionSpeedSample(
                speedMph = 22.0,
                accuracyMeters = 10f,
                isCarHardwareSpeed = false,
                nowMs = t0 + 2_501L
            )
        )
        // Second crisp phone GNSS tick > 5.0 mph latches locked
        assertTrue(
            RadarAppState.updatePassengerMotionSpeedSample(
                speedMph = 24.0,
                accuracyMeters = 12f,
                isCarHardwareSpeed = false,
                nowMs = t0 + 3_501L
            )
        )
        assertTrue(RadarAppState.isPassengerMotionLocked.value)
    }

    @Test
    fun hysteresisHoldsAbove3MphAndUnlocksOnlyAfter5000MsAtOrBelow3Mph() {
        RadarAppState.onCarConnected()
        val t0 = 1_750_000_200_000L

        // Engage lock (> 5.0 mph x2)
        assertFalse(RadarAppState.updatePassengerMotionSpeedSample(20.0, null, true, t0))
        assertTrue(RadarAppState.updatePassengerMotionSpeedSample(21.0, null, true, t0 + 200L))

        // Dip to 4.2 mph (> 3.0 mph): must NEVER start the release timer even across > 10 seconds
        assertTrue(RadarAppState.updatePassengerMotionSpeedSample(4.2, null, true, t0 + 1_000L))
        assertTrue(RadarAppState.updatePassengerMotionSpeedSample(4.2, null, true, t0 + 4_000L))
        assertTrue(RadarAppState.updatePassengerMotionSpeedSample(4.2, null, true, t0 + 7_000L))
        assertTrue(RadarAppState.updatePassengerMotionSpeedSample(4.2, null, true, t0 + 11_000L))
        assertTrue(RadarAppState.isPassengerMotionLocked.value)

        // Drop to <= 3.0 mph starts the 5,000 ms low-speed hold timer
        val lowStartMs = t0 + 12_000L
        assertTrue(RadarAppState.updatePassengerMotionSpeedSample(3.0, null, true, lowStartMs))
        assertTrue(RadarAppState.updatePassengerMotionSpeedSample(0.0, null, true, lowStartMs + 2_500L))
        assertTrue(RadarAppState.updatePassengerMotionSpeedSample(2.8, null, true, lowStartMs + 4_999L))
        assertTrue(
            "Must remain locked at 4,999 ms continuous <= 3.0 mph",
            RadarAppState.isPassengerMotionLocked.value
        )

        // At exactly 5,000 ms continuous <= 3.0 mph, lock releases to false
        assertFalse(RadarAppState.updatePassengerMotionSpeedSample(2.8, null, true, lowStartMs + 5_000L))
        assertFalse(RadarAppState.isPassengerMotionLocked.value)

        // Verify brief dip <= 3.0 mph followed by recovery > 3.0 mph cancels the hold timer
        val t2 = lowStartMs + 10_000L
        assertFalse(RadarAppState.updatePassengerMotionSpeedSample(15.0, null, true, t2))
        assertTrue(RadarAppState.updatePassengerMotionSpeedSample(16.0, null, true, t2 + 200L))
        assertTrue(RadarAppState.updatePassengerMotionSpeedSample(1.5, null, true, t2 + 1_000L))
        assertTrue(RadarAppState.updatePassengerMotionSpeedSample(1.5, null, true, t2 + 5_500L))
        // Speed rises back to 4.2 mph before 5,000 ms elapses -> cancels lowSpeedHoldSinceMs
        assertTrue(RadarAppState.updatePassengerMotionSpeedSample(4.2, null, true, t2 + 5_800L))
        assertTrue(RadarAppState.updatePassengerMotionSpeedSample(4.2, null, true, t2 + 8_000L))
        assertTrue(RadarAppState.isPassengerMotionLocked.value)

        // Verify staleness path holds for 4,999 ms past stale onset and unlocks at 5,000 ms
        val staleOnsetMs = t2 + 8_000L + RadarAppState.PASSENGER_MOTION_LOCK_STALE_SPEED_MS
        assertTrue(RadarAppState.evaluatePassengerMotionLockStaleness(staleOnsetMs + 4_999L))
        assertFalse(RadarAppState.evaluatePassengerMotionLockStaleness(staleOnsetMs + 5_000L))
        assertFalse(RadarAppState.isPassengerMotionLocked.value)
    }

    @Test
    fun projectionDropClearsMotionLockAndPassengerOverrideInZeroMs() {
        RadarAppState.onCarConnected()
        val t0 = 1_750_000_300_000L

        assertFalse(RadarAppState.updatePassengerMotionSpeedSample(25.0, null, true, t0))
        assertTrue(RadarAppState.updatePassengerMotionSpeedSample(26.0, null, true, t0 + 200L))
        RadarAppState.confirmPassengerOverride()
        assertTrue(RadarAppState.isPassengerMotionLocked.value)
        assertTrue(RadarAppState.passengerOverrideConfirmed.value)

        // Projection drop clears both lock and passenger override immediately (0 ms, bypassing 5,000 ms hold)
        RadarAppState.onCarDisconnected()
        assertFalse(RadarAppState.carSessionActive.value)
        assertFalse(RadarAppState.isPassengerMotionLocked.value)
        assertFalse(RadarAppState.passengerOverrideConfirmed.value)

        // Direct pure-JVM evaluator also returns false immediately when carSessionActive == false
        assertFalse(
            RadarAppState.evaluateProjectionMotionLock(
                carSessionActive = false,
                speedMph = 26.0,
                accuracyMeters = null,
                isCarHardwareSpeed = true,
                consecutiveAboveTicks = 2,
                lastValidSpeedMs = t0 + 200L,
                nowMs = t0 + 200L,
                currentlyLocked = true,
                lowSpeedSinceMs = null
            )
        )
    }

    @Test
    fun clearPassengerOverrideClearsOverrideInZeroMs() {
        RadarAppState.onCarConnected()
        val t0 = 1_750_000_400_000L

        assertFalse(RadarAppState.updatePassengerMotionSpeedSample(22.0, null, true, t0))
        assertTrue(RadarAppState.updatePassengerMotionSpeedSample(23.0, null, true, t0 + 200L))
        RadarAppState.confirmPassengerOverride()
        assertTrue(RadarAppState.isPassengerMotionLocked.value)
        assertTrue(RadarAppState.passengerOverrideConfirmed.value)

        // Settings Re-lock tap clears passengerOverrideConfirmed in 0 ms while projection motion lock stays engaged
        RadarAppState.clearPassengerOverride()
        assertFalse(RadarAppState.passengerOverrideConfirmed.value)
        assertTrue(RadarAppState.isPassengerMotionLocked.value)
    }

    @Test
    fun sevenArgEvaluateProjectionMotionLockRemainsBackwardCompatible() {
        val nowMs = 1_750_000_500_000L

        // Exact 7-arg calls (omitting currentlyLocked & lowSpeedSinceMs defaults)
        assertFalse(
            RadarAppState.evaluateProjectionMotionLock(
                carSessionActive = false,
                speedMph = 35.0,
                accuracyMeters = 5f,
                isCarHardwareSpeed = true,
                consecutiveAboveTicks = 3,
                lastValidSpeedMs = nowMs - 500L,
                nowMs = nowMs
            )
        )
        assertTrue(
            RadarAppState.evaluateProjectionMotionLock(
                carSessionActive = true,
                speedMph = 12.0,
                accuracyMeters = 10f,
                isCarHardwareSpeed = false,
                consecutiveAboveTicks = 2,
                lastValidSpeedMs = nowMs - 1_000L,
                nowMs = nowMs
            )
        )
        assertFalse(
            RadarAppState.evaluateProjectionMotionLock(
                carSessionActive = true,
                speedMph = 5.0,
                accuracyMeters = 8f,
                isCarHardwareSpeed = true,
                consecutiveAboveTicks = 2,
                lastValidSpeedMs = nowMs - 500L,
                nowMs = nowMs
            )
        )
        assertFalse(
            RadarAppState.evaluateProjectionMotionLock(
                carSessionActive = true,
                speedMph = 20.0,
                accuracyMeters = 45f,
                isCarHardwareSpeed = false,
                consecutiveAboveTicks = 2,
                lastValidSpeedMs = nowMs - 500L,
                nowMs = nowMs
            )
        )
        assertFalse(
            RadarAppState.evaluateProjectionMotionLock(
                carSessionActive = true,
                speedMph = 20.0,
                accuracyMeters = 8f,
                isCarHardwareSpeed = true,
                consecutiveAboveTicks = 2,
                lastValidSpeedMs = nowMs - 6_000L,
                nowMs = nowMs
            )
        )

        // Positional 7-arg call also compiles and matches legacy contract
        assertTrue(
            RadarAppState.evaluateProjectionMotionLock(
                true,
                18.0,
                null,
                true,
                2,
                nowMs - 200L,
                nowMs
            )
        )

        // Extended 9-arg hysteresis contract
        assertTrue(
            RadarAppState.evaluateProjectionMotionLock(
                carSessionActive = true,
                speedMph = 4.2,
                accuracyMeters = null,
                isCarHardwareSpeed = true,
                consecutiveAboveTicks = 0,
                lastValidSpeedMs = nowMs - 200L,
                nowMs = nowMs,
                currentlyLocked = true,
                lowSpeedSinceMs = null
            )
        )
        assertTrue(
            RadarAppState.evaluateProjectionMotionLock(
                carSessionActive = true,
                speedMph = 2.0,
                accuracyMeters = null,
                isCarHardwareSpeed = true,
                consecutiveAboveTicks = 0,
                lastValidSpeedMs = nowMs - 200L,
                nowMs = nowMs,
                currentlyLocked = true,
                lowSpeedSinceMs = nowMs - 4_999L
            )
        )
        assertFalse(
            RadarAppState.evaluateProjectionMotionLock(
                carSessionActive = true,
                speedMph = 2.0,
                accuracyMeters = null,
                isCarHardwareSpeed = true,
                consecutiveAboveTicks = 0,
                lastValidSpeedMs = nowMs - 200L,
                nowMs = nowMs,
                currentlyLocked = true,
                lowSpeedSinceMs = nowMs - 5_000L
            )
        )
    }
}
