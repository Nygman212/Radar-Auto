package com.example

import android.content.Context
import android.content.ContextWrapper
import androidx.car.app.CarContext
import androidx.car.app.HandshakeInfo
import androidx.car.app.Session
import androidx.car.app.hardware.CarHardwareManager
import androidx.car.app.hardware.common.OnCarDataAvailableListener
import androidx.car.app.hardware.info.Accelerometer
import androidx.car.app.hardware.info.CarHardwareLocation
import androidx.car.app.hardware.info.CarInfo
import androidx.car.app.hardware.info.CarSensors
import androidx.car.app.hardware.info.Compass
import androidx.car.app.hardware.info.EnergyLevel
import androidx.car.app.hardware.info.EnergyProfile
import androidx.car.app.hardware.info.EvStatus
import androidx.car.app.hardware.info.Gyroscope
import androidx.car.app.hardware.info.Mileage
import androidx.car.app.hardware.info.Model
import androidx.car.app.hardware.info.Speed
import androidx.car.app.hardware.info.TollCard
import androidx.car.app.managers.Manager
import androidx.car.app.managers.ManagerCache
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ApplicationProvider
import com.example.auto.CarHardwareChannel
import com.example.auto.CarHardwareChannelStatus
import com.example.auto.CarHardwareSnoopLogger
import com.example.auto.CarHardwareTelemetryBridge
import com.example.auto.RadarCarAppService
import com.example.state.RadarAppState
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Step1112VerificationTest {

    private lateinit var context: Context
    private val baseNowMs: Long = 1_870_000_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        RadarAppState.resetSessionLifecycleForTest()
        CarHardwareSnoopLogger.endSession(reason = "TEST_RESET", nowMs = baseNowMs)
        CarHardwareSnoopLogger.clearLog(context = context, resetChannelAvailability = true)
        CarHardwareSnoopLogger.setEnabled(false)
    }

    @After
    fun tearDown() {
        CarHardwareSnoopLogger.endSession(reason = "TEST_TEARDOWN", nowMs = baseNowMs)
        CarHardwareSnoopLogger.clearLog(context = context, resetChannelAvailability = true)
        CarHardwareSnoopLogger.setEnabled(false)
        RadarAppState.resetSessionLifecycleForTest()
    }

    // -------------------------------------------------------------------------
    // Fake CarInfo / CarSensors / CarHardwareManager + CarContext Harness
    // -------------------------------------------------------------------------

    private class FakeCarInfo(
        private val throwOnSpeedListener: Throwable? = null
    ) : CarInfo {
        var fetchModelCalls = 0
        var fetchEnergyProfileCalls = 0
        var addEnergyLevelCalls = 0
        var removeEnergyLevelCalls = 0
        var addSpeedCalls = 0
        var removeSpeedCalls = 0
        var addMileageCalls = 0
        var removeMileageCalls = 0
        var addTollCalls = 0
        var removeTollCalls = 0

        val energyLevelListeners = mutableSetOf<OnCarDataAvailableListener<EnergyLevel>>()
        val speedListeners = mutableSetOf<OnCarDataAvailableListener<Speed>>()
        val mileageListeners = mutableSetOf<OnCarDataAvailableListener<Mileage>>()
        val tollListeners = mutableSetOf<OnCarDataAvailableListener<TollCard>>()

        override fun fetchModel(executor: Executor, listener: OnCarDataAvailableListener<Model>) {
            fetchModelCalls++
        }

        override fun fetchEnergyProfile(
            executor: Executor,
            listener: OnCarDataAvailableListener<EnergyProfile>
        ) {
            fetchEnergyProfileCalls++
        }

        override fun addTollListener(
            executor: Executor,
            listener: OnCarDataAvailableListener<TollCard>
        ) {
            addTollCalls++
            tollListeners.add(listener)
        }

        override fun removeTollListener(listener: OnCarDataAvailableListener<TollCard>) {
            removeTollCalls++
            tollListeners.remove(listener)
        }

        override fun addEnergyLevelListener(
            executor: Executor,
            listener: OnCarDataAvailableListener<EnergyLevel>
        ) {
            addEnergyLevelCalls++
            energyLevelListeners.add(listener)
        }

        override fun removeEnergyLevelListener(listener: OnCarDataAvailableListener<EnergyLevel>) {
            removeEnergyLevelCalls++
            energyLevelListeners.remove(listener)
        }

        override fun addSpeedListener(
            executor: Executor,
            listener: OnCarDataAvailableListener<Speed>
        ) {
            addSpeedCalls++
            throwOnSpeedListener?.let { throw it }
            speedListeners.add(listener)
        }

        override fun removeSpeedListener(listener: OnCarDataAvailableListener<Speed>) {
            removeSpeedCalls++
            speedListeners.remove(listener)
        }

        override fun addMileageListener(
            executor: Executor,
            listener: OnCarDataAvailableListener<Mileage>
        ) {
            addMileageCalls++
            mileageListeners.add(listener)
        }

        override fun removeMileageListener(listener: OnCarDataAvailableListener<Mileage>) {
            removeMileageCalls++
            mileageListeners.remove(listener)
        }

        override fun addEvStatusListener(
            executor: Executor,
            listener: OnCarDataAvailableListener<EvStatus>
        ) {
            // No-op in Step 11.12 verification fake
        }

        override fun removeEvStatusListener(listener: OnCarDataAvailableListener<EvStatus>) {
            // No-op in Step 11.12 verification fake
        }
    }

    private class FakeCarSensors : CarSensors {
        var addLocationCalls = 0
        var removeLocationCalls = 0
        var addAccelerometerCalls = 0
        var removeAccelerometerCalls = 0
        var addGyroscopeCalls = 0
        var removeGyroscopeCalls = 0
        var addCompassCalls = 0
        var removeCompassCalls = 0

        val locationListeners = mutableSetOf<OnCarDataAvailableListener<CarHardwareLocation>>()
        val accelerometerListeners = mutableSetOf<OnCarDataAvailableListener<Accelerometer>>()
        val gyroscopeListeners = mutableSetOf<OnCarDataAvailableListener<Gyroscope>>()
        val compassListeners = mutableSetOf<OnCarDataAvailableListener<Compass>>()

        override fun addAccelerometerListener(
            rate: Int,
            executor: Executor,
            listener: OnCarDataAvailableListener<Accelerometer>
        ) {
            addAccelerometerCalls++
            accelerometerListeners.add(listener)
        }

        override fun removeAccelerometerListener(listener: OnCarDataAvailableListener<Accelerometer>) {
            removeAccelerometerCalls++
            accelerometerListeners.remove(listener)
        }

        override fun addGyroscopeListener(
            rate: Int,
            executor: Executor,
            listener: OnCarDataAvailableListener<Gyroscope>
        ) {
            addGyroscopeCalls++
            gyroscopeListeners.add(listener)
        }

        override fun removeGyroscopeListener(listener: OnCarDataAvailableListener<Gyroscope>) {
            removeGyroscopeCalls++
            gyroscopeListeners.remove(listener)
        }

        override fun addCompassListener(
            rate: Int,
            executor: Executor,
            listener: OnCarDataAvailableListener<Compass>
        ) {
            addCompassCalls++
            compassListeners.add(listener)
        }

        override fun removeCompassListener(listener: OnCarDataAvailableListener<Compass>) {
            removeCompassCalls++
            compassListeners.remove(listener)
        }

        override fun addCarHardwareLocationListener(
            rate: Int,
            executor: Executor,
            listener: OnCarDataAvailableListener<CarHardwareLocation>
        ) {
            addLocationCalls++
            locationListeners.add(listener)
        }

        override fun removeCarHardwareLocationListener(
            listener: OnCarDataAvailableListener<CarHardwareLocation>
        ) {
            removeLocationCalls++
            locationListeners.remove(listener)
        }
    }

    private class FakeCarHardwareManager(
        private val fakeCarInfo: FakeCarInfo,
        private val fakeCarSensors: FakeCarSensors
    ) : CarHardwareManager, Manager {
        override fun getCarInfo(): CarInfo = fakeCarInfo
        override fun getCarSensors(): CarSensors = fakeCarSensors
    }

    private fun prepareCarContextWithHardware(
        carContext: CarContext,
        hardwareManager: FakeCarHardwareManager,
        apiLevel: Int = 5
    ) {
        val attachBaseMethod = ContextWrapper::class.java.getDeclaredMethod(
            "attachBaseContext",
            Context::class.java
        ).apply { isAccessible = true }
        if (carContext.baseContext == null) {
            attachBaseMethod.invoke(carContext, context)
        }

        // Set CarAppApiLevel >= 3 via HandshakeInfo
        val updateHandshakeMethod = CarContext::class.java.getDeclaredMethod(
            "updateHandshakeInfo",
            HandshakeInfo::class.java
        ).apply { isAccessible = true }
        updateHandshakeMethod.invoke(
            carContext,
            HandshakeInfo("com.google.android.projection.gearhead", apiLevel)
        )

        // Inject FakeCarHardwareManager into CarContext's ManagerCache
        val managersField = CarContext::class.java.getDeclaredField("mManagers").apply {
            isAccessible = true
        }
        val managerCache = managersField.get(carContext) as ManagerCache
        val valuesField = ManagerCache::class.java.getDeclaredField("mValues").apply {
            isAccessible = true
        }
        @Suppress("UNCHECKED_CAST")
        val valuesMap = valuesField.get(managerCache) as MutableMap<Class<*>, Manager>
        valuesMap[CarHardwareManager::class.java] = hardwareManager
    }

    private fun createConfiguredCarContext(
        hardwareManager: FakeCarHardwareManager,
        apiLevel: Int = 5
    ): CarContext {
        lateinit var lifecycleRegistry: LifecycleRegistry
        val owner = object : androidx.lifecycle.LifecycleOwner {
            override val lifecycle: Lifecycle get() = lifecycleRegistry
        }
        lifecycleRegistry = LifecycleRegistry(owner)
        val createMethod = CarContext::class.java.getDeclaredMethod(
            "create",
            Lifecycle::class.java
        ).apply { isAccessible = true }
        val carContext = createMethod.invoke(null, lifecycleRegistry) as CarContext
        prepareCarContextWithHardware(carContext, hardwareManager, apiLevel)
        return carContext
    }

    // -------------------------------------------------------------------------
    // Test 1: Android 15 CAR_SPEED SecurityException Isolation
    // -------------------------------------------------------------------------

    @Test
    fun `Android 15 CAR_SPEED SecurityException isolates speed without blocking Model, EnergyLevel, or CarSensors`() {
        CarHardwareSnoopLogger.init(context, initialEnabled = true)
        val fakeCarInfo = FakeCarInfo(
            throwOnSpeedListener = SecurityException("CAR_SPEED permission not granted on Android 15")
        )
        val fakeCarSensors = FakeCarSensors()
        val fakeManager = FakeCarHardwareManager(fakeCarInfo, fakeCarSensors)
        val carContext = createConfiguredCarContext(fakeManager, apiLevel = 5)

        val bridge = CarHardwareTelemetryBridge(carContext)
        bridge.attach()

        // Speed attempted registration and threw SecurityException -> isolated!
        assertEquals(1, fakeCarInfo.addSpeedCalls)
        assertTrue(fakeCarInfo.speedListeners.isEmpty())

        // All sibling CarInfo channels still registered cleanly
        assertEquals(1, fakeCarInfo.fetchModelCalls)
        assertEquals(1, fakeCarInfo.fetchEnergyProfileCalls)
        assertEquals(1, fakeCarInfo.addEnergyLevelCalls)
        assertEquals(1, fakeCarInfo.energyLevelListeners.size)
        assertEquals(1, fakeCarInfo.addMileageCalls)
        assertEquals(1, fakeCarInfo.mileageListeners.size)
        assertEquals(1, fakeCarInfo.addTollCalls)
        assertEquals(1, fakeCarInfo.tollListeners.size)

        // All 4 CarSensors channels still registered cleanly
        assertEquals(1, fakeCarSensors.addLocationCalls)
        assertEquals(1, fakeCarSensors.locationListeners.size)
        assertEquals(1, fakeCarSensors.addAccelerometerCalls)
        assertEquals(1, fakeCarSensors.accelerometerListeners.size)
        assertEquals(1, fakeCarSensors.addGyroscopeCalls)
        assertEquals(1, fakeCarSensors.gyroscopeListeners.size)
        assertEquals(1, fakeCarSensors.addCompassCalls)
        assertEquals(1, fakeCarSensors.compassListeners.size)

        // CarHardwareSnoopLogger recorded DENIED for SPEED and persisted it to disk
        val speedSnap = CarHardwareSnoopLogger.channelStates.value[CarHardwareChannel.SPEED]
        assertNotNull(speedSnap)
        assertEquals(CarHardwareChannelStatus.DENIED, speedSnap!!.status)
        assertTrue(speedSnap.lastValueSummary.contains("DENIED"))

        CarHardwareSnoopLogger.flushToDiskNow()
        val activeFile = CarHardwareSnoopLogger.getActiveLogFile(context)!!
        assertTrue(activeFile.exists())
        val activeBytes = activeFile.readBytes()
        assertTrue(
            "Snoop log must persist SPEED | DENIED line",
            String(activeBytes, Charsets.UTF_8).contains("SPEED | DENIED")
        )

        bridge.detach()
    }

    // -------------------------------------------------------------------------
    // Test 2: 10 MB FIFO Rollover & 8 KB Streamed Export
    // -------------------------------------------------------------------------

    @Test
    fun `10 MB FIFO ring evicts oldest frames after 11_5 MB write and 8 KB streamed export matches byte-for-byte`() {
        CarHardwareSnoopLogger.init(context, initialEnabled = true)
        CarHardwareSnoopLogger.startSession(
            context = context,
            isDarkMode = true,
            carAppApiLevel = 5,
            nowMs = baseNowMs
        )

        val payloadPadding = "X".repeat(450)
        val totalFrames = 23_500 // ~515 bytes each => ~12.1 MB (> 11.5 MB)
        var approxWrittenBytes = 0L
        for (i in 0 until totalFrames) {
            val tag = "FRAME_${i.toString().padStart(6, '0')}_$payloadPadding"
            approxWrittenBytes += tag.length + 64L
            CarHardwareSnoopLogger.logChannelStatus(
                channel = CarHardwareChannel.SPEED,
                status = CarHardwareChannelStatus.SUCCESS,
                detail = tag,
                nowMs = baseNowMs + i
            )
        }
        assertTrue(
            "Synthetic telemetry write must exceed 11.5 MB (actual approx=$approxWrittenBytes)",
            approxWrittenBytes > 11.5 * 1_048_576.0
        )

        CarHardwareSnoopLogger.flushToDiskNow()

        val activeFile = CarHardwareSnoopLogger.getActiveLogFile(context)!!
        val rolloverFile = CarHardwareSnoopLogger.getRolloverLogFile(context)!!
        assertTrue("Active segment must exist", activeFile.exists())
        assertTrue("Rollover (.1) segment must exist after >5 MB write", rolloverFile.exists())

        val activeBytesLen = activeFile.length()
        val rolloverBytesLen = rolloverFile.length()
        val totalDiskFootprint = activeBytesLen + rolloverBytesLen

        assertTrue(
            "Active segment must be <= 5 MB ($activeBytesLen)",
            activeBytesLen <= CarHardwareSnoopLogger.SEGMENT_MAX_BYTES
        )
        assertTrue(
            "Rollover segment must be <= 5 MB ($rolloverBytesLen)",
            rolloverBytesLen <= CarHardwareSnoopLogger.SEGMENT_MAX_BYTES
        )
        assertTrue(
            "Total disk footprint ($totalDiskFootprint B) must be <= 10.0 MB (${CarHardwareSnoopLogger.MAX_TOTAL_BYTES} B)",
            totalDiskFootprint <= CarHardwareSnoopLogger.MAX_TOTAL_BYTES
        )
        assertTrue(
            "Total disk footprint ($totalDiskFootprint B) should hold > 5 MB across dual segments",
            totalDiskFootprint > CarHardwareSnoopLogger.SEGMENT_MAX_BYTES
        )

        // Verify oldest frame evicted FIFO and newest frame retained using streaming 8 KB scan
        assertFalse(
            "Oldest frame FRAME_000000 must be evicted FIFO",
            fileContainsTokenStreaming(rolloverFile, "FRAME_000000") ||
                fileContainsTokenStreaming(activeFile, "FRAME_000000")
        )
        assertTrue(
            "Newest frame FRAME_023499 must be retained in active segment",
            fileContainsTokenStreaming(activeFile, "FRAME_023499")
        )

        // Verify 8 KB streamed raw export matches (rolloverFile + activeFile) byte-for-byte
        val rawStreamOut = ByteArrayOutputStream(totalDiskFootprint.toInt())
        val streamedRawBytes = CarHardwareSnoopLogger.streamToOutputStream(
            context = context,
            output = rawStreamOut,
            includeExportHeader = false,
            nowMs = baseNowMs + 60_000L
        )
        assertEquals(totalDiskFootprint, streamedRawBytes)
        assertStreamMatchesFilesByteForByte(
            streamInput = rawStreamOut.toByteArray().inputStream(),
            rolloverFile = rolloverFile,
            activeFile = activeFile
        )

        // Verify streamExportToFile() writes header + chronological (.1 -> active) body byte-for-byte
        val exportFile = CarHardwareSnoopLogger.streamExportToFile(
            context = context,
            nowMs = baseNowMs + 60_000L
        )
        assertTrue(exportFile.exists())
        BufferedInputStream(FileInputStream(exportFile), CarHardwareSnoopLogger.STREAM_BUFFER_BYTES).use { exportIn ->
            val headerDelimiter = "# -----------------------------------------------------------------------------\n"
                .toByteArray(Charsets.UTF_8)
            val headerBuf = readUntilDelimiterStreaming(exportIn, headerDelimiter)
            val headerStr = String(headerBuf, Charsets.UTF_8)
            assertTrue(headerStr.startsWith("# RadarHUD Android Auto CarHardware Snoop Log"))
            assertStreamMatchesFilesByteForByte(
                streamInput = exportIn,
                rolloverFile = rolloverFile,
                activeFile = activeFile
            )
        }
    }

    // -------------------------------------------------------------------------
    // Test 3: Session ON_DESTROY Cleanup via RadarCarAppService
    // -------------------------------------------------------------------------

    @Test
    fun `RadarCarAppService session attaches CarHardwareTelemetryBridge once and detaches all listeners on ON_DESTROY`() {
        CarHardwareSnoopLogger.init(context, initialEnabled = true)

        val fakeCarInfo = FakeCarInfo()
        val fakeCarSensors = FakeCarSensors()
        val fakeManager = FakeCarHardwareManager(fakeCarInfo, fakeCarSensors)

        val service = Robolectric.buildService(RadarCarAppService::class.java).create().get()
        val session: Session = service.onCreateSession()
        prepareCarContextWithHardware(session.carContext, fakeManager, apiLevel = 5)

        val lifecycleRegistry = session.lifecycle as LifecycleRegistry

        // 1. ON_CREATE attaches bridge & registers each channel once
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        assertEquals(1, fakeCarInfo.fetchModelCalls)
        assertEquals(1, fakeCarInfo.fetchEnergyProfileCalls)
        assertEquals(1, fakeCarInfo.addEnergyLevelCalls)
        assertEquals(1, fakeCarInfo.addSpeedCalls)
        assertEquals(1, fakeCarInfo.addMileageCalls)
        assertEquals(1, fakeCarInfo.addTollCalls)
        assertEquals(1, fakeCarSensors.addLocationCalls)
        assertEquals(1, fakeCarSensors.addAccelerometerCalls)
        assertEquals(1, fakeCarSensors.addGyroscopeCalls)
        assertEquals(1, fakeCarSensors.addCompassCalls)

        val firstSessionId = CarHardwareSnoopLogger.activeSessionId.value
        assertNotNull(firstSessionId)

        // 2. ON_START calls attach() again — must be idempotent (zero duplicate listeners / sessions)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        assertEquals(1, fakeCarInfo.fetchModelCalls)
        assertEquals(1, fakeCarInfo.fetchEnergyProfileCalls)
        assertEquals(1, fakeCarInfo.addEnergyLevelCalls)
        assertEquals(1, fakeCarInfo.addSpeedCalls)
        assertEquals(1, fakeCarInfo.addMileageCalls)
        assertEquals(1, fakeCarInfo.addTollCalls)
        assertEquals(1, fakeCarSensors.addLocationCalls)
        assertEquals(1, fakeCarSensors.addAccelerometerCalls)
        assertEquals(1, fakeCarSensors.addGyroscopeCalls)
        assertEquals(1, fakeCarSensors.addCompassCalls)
        assertEquals(firstSessionId, CarHardwareSnoopLogger.activeSessionId.value)

        // 3. ON_DESTROY detaches all 8 continuous CarInfo & CarSensors listeners and ends snoop session
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)

        assertEquals(1, fakeCarInfo.removeEnergyLevelCalls)
        assertEquals(1, fakeCarInfo.removeSpeedCalls)
        assertEquals(1, fakeCarInfo.removeMileageCalls)
        assertEquals(1, fakeCarInfo.removeTollCalls)
        assertEquals(1, fakeCarSensors.removeLocationCalls)
        assertEquals(1, fakeCarSensors.removeAccelerometerCalls)
        assertEquals(1, fakeCarSensors.removeGyroscopeCalls)
        assertEquals(1, fakeCarSensors.removeCompassCalls)

        assertTrue(fakeCarInfo.energyLevelListeners.isEmpty())
        assertTrue(fakeCarInfo.speedListeners.isEmpty())
        assertTrue(fakeCarInfo.mileageListeners.isEmpty())
        assertTrue(fakeCarInfo.tollListeners.isEmpty())
        assertTrue(fakeCarSensors.locationListeners.isEmpty())
        assertTrue(fakeCarSensors.accelerometerListeners.isEmpty())
        assertTrue(fakeCarSensors.gyroscopeListeners.isEmpty())
        assertTrue(fakeCarSensors.compassListeners.isEmpty())

        assertNull(RadarAppState.carHardwareSpeedMps.value)
        assertNull(CarHardwareSnoopLogger.activeSessionId.value)
    }

    // -------------------------------------------------------------------------
    // 8 KB Streaming Verification Helpers (No readLines() / No Full-File String)
    // -------------------------------------------------------------------------

    private fun fileContainsTokenStreaming(file: File, token: String): Boolean {
        if (!file.exists()) return false
        val needle = token.toByteArray(Charsets.UTF_8)
        val overlap = ByteArray(needle.size)
        var overlapLen = 0
        val buf = ByteArray(CarHardwareSnoopLogger.STREAM_BUFFER_BYTES)
        FileInputStream(file).use { input ->
            var read: Int
            while (input.read(buf).also { read = it } > 0) {
                val combined = ByteArray(overlapLen + read)
                System.arraycopy(overlap, 0, combined, 0, overlapLen)
                System.arraycopy(buf, 0, combined, overlapLen, read)
                if (indexOfBytes(combined, needle) >= 0) return true
                overlapLen = minOf(needle.size - 1, combined.size)
                if (overlapLen > 0) {
                    System.arraycopy(combined, combined.size - overlapLen, overlap, 0, overlapLen)
                }
            }
        }
        return false
    }

    private fun indexOfBytes(haystack: ByteArray, needle: ByteArray): Int {
        if (needle.isEmpty()) return 0
        outer@ for (i in 0..(haystack.size - needle.size)) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }

    private fun readUntilDelimiterStreaming(input: InputStream, delimiter: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(512)
        var matchIdx = 0
        while (true) {
            val b = input.read()
            if (b < 0) {
                throw AssertionError("Export header delimiter not found in streamed export")
            }
            out.write(b)
            if (b.toByte() == delimiter[matchIdx]) {
                matchIdx++
                if (matchIdx == delimiter.size) {
                    return out.toByteArray()
                }
            } else {
                matchIdx = if (b.toByte() == delimiter[0]) 1 else 0
            }
        }
    }

    private fun assertStreamMatchesFilesByteForByte(
        streamInput: InputStream,
        rolloverFile: File,
        activeFile: File
    ) {
        val bufA = ByteArray(CarHardwareSnoopLogger.STREAM_BUFFER_BYTES)
        val bufB = ByteArray(CarHardwareSnoopLogger.STREAM_BUFFER_BYTES)
        for (segment in listOf(rolloverFile, activeFile)) {
            FileInputStream(segment).use { segIn ->
                while (true) {
                    val segRead = segIn.read(bufA)
                    if (segRead <= 0) break
                    var totalStreamRead = 0
                    while (totalStreamRead < segRead) {
                        val r = streamInput.read(bufB, totalStreamRead, segRead - totalStreamRead)
                        assertTrue("Stream ended early while comparing ${segment.name}", r > 0)
                        totalStreamRead += r
                    }
                    assertArrayEquals(
                        "Byte-for-byte mismatch in ${segment.name}",
                        bufA.copyOf(segRead),
                        bufB.copyOf(segRead)
                    )
                }
            }
        }
        assertEquals("Unexpected trailing bytes after active segment", -1, streamInput.read())
    }
}
