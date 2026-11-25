package com.example.auto

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.Log
import androidx.car.app.CarContext
import androidx.car.app.model.CarIcon
import androidx.car.app.model.DateTimeWithZone
import androidx.car.app.model.Distance
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.car.app.navigation.model.Destination
import androidx.car.app.navigation.model.Maneuver
import androidx.car.app.navigation.model.Step
import androidx.car.app.navigation.model.TravelEstimate
import androidx.car.app.navigation.model.Trip
import androidx.core.graphics.drawable.IconCompat
import com.example.service.DrivingEnvironmentMode
import com.example.state.ClusterTbtMode
import com.example.state.ManeuverDirection
import com.example.state.NavStepPreview
import com.example.state.RouteDestination
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Snapshot passed to [ClusterGatingStateMachine] to evaluate whether Android Auto's native
 * instrument cluster turn-by-turn display should be active right now.
 */
data class ClusterGatingInput(
    val mode: ClusterTbtMode,
    val hasActiveDestination: Boolean,
    val isTripCompleted: Boolean,
    val step: NavStepPreview?,
    val currentSpeedMps: Double,
    val drivingEnvironmentMode: DrivingEnvironmentMode
)

/**
 * Result of a [ClusterGatingStateMachine.evaluate] cycle.
 */
data class ClusterGatingDecision(
    val shouldBeActive: Boolean,
    val triggerReason: String,
    val isHighwayContext: Boolean,
    val maneuverKey: String?
)

/**
 * Pure, deterministic Smart Hybrid Gating state machine with maneuver-level hysteresis for
 * Android Auto instrument cluster turn-by-turn (e.g. Ford SYNC 4A driver display).
 *
 * Rules when [ClusterTbtMode.SMART_HYBRID_GATED] is selected:
 * - **Highway / Controlled-Access Roads:** Activates when EITHER `distanceToNextManeuver <= 3.0 miles`
 *   (15,840 ft / 4,828.032 m) OR `timeToNextManeuver <= 120 seconds` (using live speed, whichever comes first).
 * - **Non-Highway / Surface Streets:** Activates when EITHER `distanceToNextManeuver <= 750 feet`
 *   (228.6 m) OR `timeToNextManeuver <= 25 seconds` (using live GPS speed, whichever comes first).
 * - **Hysteresis:** Once triggered for a maneuver, stays latched active until that maneuver is
 *   completed so GPS speed dips around 25s/120s never cause cluster flapping. When the maneuver
 *   completes and the *next* maneuver is outside its trigger window, deactivates cleanly.
 */
class ClusterGatingStateMachine {

    companion object {
        const val HIGHWAY_TRIGGER_METERS: Double = 4828.032 // 3.0 miles (15,840 ft)
        const val HIGHWAY_TRIGGER_SECONDS: Double = 120.0   // 2 minutes at highway pacing
        const val SURFACE_TRIGGER_METERS: Double = 228.6    // 750 feet
        const val SURFACE_TRIGGER_SECONDS: Double = 25.0
        private const val MIN_SPEED_FOR_TIME_TRIGGER_MPS: Double = 1.0 // ~2.2 mph
        private const val STEP_RESET_DISTANCE_JUMP_METERS: Int = 150
    }

    private var latchedManeuverKey: String? = null
    private var lastObservedManeuverKey: String? = null
    private var lastObservedDistanceMeters: Int? = null

    fun reset() {
        latchedManeuverKey = null
        lastObservedManeuverKey = null
        lastObservedDistanceMeters = null
    }

    fun evaluate(input: ClusterGatingInput): ClusterGatingDecision {
        if (!input.hasActiveDestination ||
            input.isTripCompleted ||
            input.step == null ||
            input.step.isRecalculating
        ) {
            reset()
            return ClusterGatingDecision(
                shouldBeActive = false,
                triggerReason = if (input.step?.isRecalculating == true) "recalculating_clear_stale" else "no_active_trip",
                isHighwayContext = false,
                maneuverKey = null
            )
        }

        val step = input.step
        val hasActionableManeuver = step.instruction.isNotBlank() || step.roadName.isNotBlank()
        if (!hasActionableManeuver) {
            reset()
            return ClusterGatingDecision(
                shouldBeActive = false,
                triggerReason = "no_active_maneuver",
                isHighwayContext = false,
                maneuverKey = null
            )
        }
        val maneuverKey = buildManeuverKey(step)
        val isHighway = isHighwayManeuver(step, input.drivingEnvironmentMode)
        val distanceMeters = step.distanceMeters.coerceAtLeast(0)

        // Detect maneuver completion / advance to a new step
        val prevKey = lastObservedManeuverKey
        val prevDist = lastObservedDistanceMeters
        val maneuverAdvanced = when {
            prevKey == null -> false
            prevKey != maneuverKey -> true
            // Same-named consecutive step (e.g. "Turn Left" onto another street or reset):
            // distance jumps significantly upward once the prior maneuver passes.
            prevDist != null && distanceMeters - prevDist >= STEP_RESET_DISTANCE_JUMP_METERS -> true
            else -> false
        }
        if (maneuverAdvanced) {
            latchedManeuverKey = null
        }

        lastObservedManeuverKey = maneuverKey
        lastObservedDistanceMeters = distanceMeters

        // Always On fallback mode keeps cluster active continuously during an active trip
        if (input.mode == ClusterTbtMode.ALWAYS_ON) {
            latchedManeuverKey = maneuverKey
            return ClusterGatingDecision(
                shouldBeActive = true,
                triggerReason = "always_on",
                isHighwayContext = isHighway,
                maneuverKey = maneuverKey
            )
        }

        // Hysteresis: once triggered for this maneuver, remain active until it completes
        if (latchedManeuverKey == maneuverKey) {
            return ClusterGatingDecision(
                shouldBeActive = true,
                triggerReason = "hysteresis_latched",
                isHighwayContext = isHighway,
                maneuverKey = maneuverKey
            )
        }

        // Evaluate Smart Hybrid trigger thresholds
        val timeSeconds = if (input.currentSpeedMps > MIN_SPEED_FOR_TIME_TRIGGER_MPS) {
            distanceMeters.toDouble() / input.currentSpeedMps
        } else {
            Double.POSITIVE_INFINITY
        }
        val triggeredReason: String? = if (isHighway) {
            val withinHighwayDistance = distanceMeters.toDouble() <= HIGHWAY_TRIGGER_METERS
            val withinHighwayTime = timeSeconds <= HIGHWAY_TRIGGER_SECONDS
            when {
                withinHighwayDistance -> "highway_distance_3_0mi"
                withinHighwayTime -> "highway_time_120s"
                else -> null
            }
        } else {
            val withinSurfaceDistance = distanceMeters.toDouble() <= SURFACE_TRIGGER_METERS
            val withinSurfaceTime = timeSeconds <= SURFACE_TRIGGER_SECONDS
            when {
                withinSurfaceDistance -> "surface_distance_750ft"
                withinSurfaceTime -> "surface_time_25s"
                else -> null
            }
        }

        return if (triggeredReason != null) {
            latchedManeuverKey = maneuverKey
            ClusterGatingDecision(
                shouldBeActive = true,
                triggerReason = triggeredReason,
                isHighwayContext = isHighway,
                maneuverKey = maneuverKey
            )
        } else {
            ClusterGatingDecision(
                shouldBeActive = false,
                triggerReason = "outside_trigger_window",
                isHighwayContext = isHighway,
                maneuverKey = maneuverKey
            )
        }
    }

    internal fun isHighwayManeuver(
        step: NavStepPreview,
        drivingEnvironmentMode: DrivingEnvironmentMode
    ): Boolean {
        if (step.isHighwayRoad) return true
        if (drivingEnvironmentMode == DrivingEnvironmentMode.HIGHWAY) return true
        return step.maneuverDirection == ManeuverDirection.RAMP_LEFT ||
            step.maneuverDirection == ManeuverDirection.RAMP_RIGHT ||
            step.maneuverDirection == ManeuverDirection.MERGE ||
            step.maneuverDirection == ManeuverDirection.MERGE_LEFT ||
            step.maneuverDirection == ManeuverDirection.MERGE_RIGHT
    }

    internal fun buildManeuverKey(step: NavStepPreview): String {
        return "${step.maneuverDirection.name}|${step.roadName.trim()}|${step.instruction.trim()}|${step.exitNumber.orEmpty().trim()}"
    }
}

/**
 * Bridges RadarHUD active navigation state to Android Auto's native [NavigationManager] API
 * so the vehicle's digital instrument cluster (e.g. Ford SYNC 4A) displays turn-by-turn
 * directions according to [ClusterTbtMode] (Smart Hybrid Gated or Always On).
 */
class ClusterNavigationController(
    private val carContext: CarContext,
    navigationManagerOverride: NavigationManager? = null,
    private val onStopNavigationFromCar: () -> Unit
) {

    companion object {
        private const val TAG = "ClusterNavController"
        private const val MIN_UPDATE_INTERVAL_MS = 950L
        private const val SIGNIFICANT_DISTANCE_DELTA_METERS = 30
        private const val METERS_PER_MILE = 1609.344
        private const val METERS_PER_FOOT = 0.3048
        private const val SHORT_DISTANCE_FEET_THRESHOLD_METERS = 322.0 // ~0.2 miles

        private val maneuverIconCache = HashMap<ManeuverDirection, CarIcon>()

        /**
         * Maps RadarHUD's [ManeuverDirection] to Android Auto's native [Maneuver] type constant.
         */
        fun mapManeuverType(direction: ManeuverDirection, exitNumber: String? = null): Int {
            return when (direction) {
                ManeuverDirection.LEFT -> Maneuver.TYPE_TURN_NORMAL_LEFT
                ManeuverDirection.RIGHT -> Maneuver.TYPE_TURN_NORMAL_RIGHT
                ManeuverDirection.SLIGHT_LEFT -> Maneuver.TYPE_TURN_SLIGHT_LEFT
                ManeuverDirection.SLIGHT_RIGHT -> Maneuver.TYPE_TURN_SLIGHT_RIGHT
                ManeuverDirection.SHARP_LEFT -> Maneuver.TYPE_TURN_SHARP_LEFT
                ManeuverDirection.SHARP_RIGHT -> Maneuver.TYPE_TURN_SHARP_RIGHT
                ManeuverDirection.MERGE_LEFT -> Maneuver.TYPE_MERGE_LEFT
                ManeuverDirection.MERGE_RIGHT -> Maneuver.TYPE_MERGE_RIGHT
                ManeuverDirection.MERGE -> Maneuver.TYPE_MERGE_SIDE_UNSPECIFIED
                ManeuverDirection.RAMP_LEFT -> Maneuver.TYPE_OFF_RAMP_NORMAL_LEFT
                ManeuverDirection.RAMP_RIGHT -> Maneuver.TYPE_OFF_RAMP_NORMAL_RIGHT
                ManeuverDirection.FORK_LEFT -> Maneuver.TYPE_FORK_LEFT
                ManeuverDirection.FORK_RIGHT -> Maneuver.TYPE_FORK_RIGHT
                ManeuverDirection.U_TURN -> Maneuver.TYPE_U_TURN_LEFT
                ManeuverDirection.ROUNDABOUT -> {
                    val parsedExit = exitNumber?.filter { it.isDigit() }?.toIntOrNull()
                    if (parsedExit != null && parsedExit > 0) {
                        Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW
                    } else {
                        Maneuver.TYPE_ROUNDABOUT_ENTER_CCW
                    }
                }
                ManeuverDirection.ARRIVE -> Maneuver.TYPE_DESTINATION
                ManeuverDirection.DEPART -> Maneuver.TYPE_DEPART
                ManeuverDirection.STRAIGHT -> Maneuver.TYPE_STRAIGHT
            }
        }

        /**
         * Formats a distance in meters to Android Auto's [Distance] (feet under 0.2 mi,
         * tenths of a mile above 0.2 mi).
         */
        fun buildCarDistance(meters: Int): Distance {
            val safeMeters = meters.coerceAtLeast(0).toDouble()
            return if (safeMeters < SHORT_DISTANCE_FEET_THRESHOLD_METERS) {
                val feet = (safeMeters / METERS_PER_FOOT).roundToInt().coerceAtLeast(0)
                Distance.create(feet.toDouble(), Distance.UNIT_FEET)
            } else {
                val miles = safeMeters / METERS_PER_MILE
                val roundedTenths = (miles * 10.0).roundToInt() / 10.0
                Distance.create(max(0.1, roundedTenths), Distance.UNIT_MILES_P1)
            }
        }

        /**
         * Builds a native Android Auto [Trip] payload containing destination + live destination
         * [TravelEstimate] (remaining miles and ETA) and current road. When [includeManeuverStep]
         * is true, also includes the upcoming maneuver [Step] and step [TravelEstimate]; when
         * false (Smart Hybrid Gated between maneuver thresholds), omits the intermediate step so
         * the cluster continues displaying and decrementing remaining distance to destination
         * without cluttering the driver display with distant turn cards.
         */
        fun buildNativeTrip(
            destination: RouteDestination,
            step: NavStepPreview,
            currentRoadName: String?,
            currentSpeedMps: Double,
            nowEpochMs: Long = System.currentTimeMillis(),
            timeZone: TimeZone = TimeZone.getDefault(),
            includeManeuverStep: Boolean = true
        ): Trip {
            val safeStepMeters = step.distanceMeters.coerceAtLeast(0)
            val safeRemainingMeters = max(step.remainingMeters, safeStepMeters).coerceAtLeast(0)
            val safeRemainingSec = step.remainingSeconds.coerceAtLeast(0).toLong()

            val destArrival = DateTimeWithZone.create(nowEpochMs + safeRemainingSec * 1000L, timeZone)

            val destBuilder = Destination.Builder()
                .setName(destination.name.ifBlank { "Destination" })
            if (destination.address.isNotBlank()) {
                destBuilder.setAddress(destination.address)
            }

            val destEstimate = TravelEstimate.Builder(
                buildCarDistance(safeRemainingMeters),
                destArrival
            )
                .setRemainingTimeSeconds(safeRemainingSec)
                .build()

            val stepRoad = step.roadName.trim()
            val tripBuilder = Trip.Builder()
                .addDestination(destBuilder.build(), destEstimate)
                .setLoading(step.isRecalculating)

            if (includeManeuverStep) {
                val stepEtaSec = if (currentSpeedMps > 1.0) {
                    (safeStepMeters / currentSpeedMps).roundToInt().coerceAtLeast(1).toLong()
                } else {
                    (safeStepMeters / 13.4).roundToInt().coerceAtLeast(1).toLong()
                }.coerceAtMost(max(1L, safeRemainingSec.takeIf { it > 0L } ?: Long.MAX_VALUE))

                val stepArrival = DateTimeWithZone.create(nowEpochMs + stepEtaSec * 1000L, timeZone)

                val maneuverType = mapManeuverType(step.maneuverDirection, step.exitNumber)
                val maneuverBuilder = Maneuver.Builder(maneuverType)
                    .setIcon(getOrCreateManeuverCarIcon(step.maneuverDirection))

                if (maneuverType == Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW) {
                    val parsedExit = step.exitNumber?.filter { it.isDigit() }?.toIntOrNull()
                    if (parsedExit != null && parsedExit > 0) {
                        maneuverBuilder.setRoundaboutExitNumber(parsedExit)
                    }
                }

                val cleanExit = step.exitNumber?.trim()?.takeIf { it.isNotEmpty() }
                val baseCue = step.instruction.trim().ifBlank {
                    if (stepRoad.isNotEmpty()) {
                        "${step.maneuverDirection.shortLabel} onto $stepRoad"
                    } else {
                        step.maneuverDirection.shortLabel
                    }
                }
                val cueText = if (cleanExit != null &&
                    !baseCue.contains("exit", ignoreCase = true) &&
                    (step.maneuverDirection == ManeuverDirection.RAMP_LEFT ||
                        step.maneuverDirection == ManeuverDirection.RAMP_RIGHT ||
                        step.maneuverDirection == ManeuverDirection.FORK_LEFT ||
                        step.maneuverDirection == ManeuverDirection.FORK_RIGHT)
                ) {
                    "Exit $cleanExit • $baseCue"
                } else {
                    baseCue
                }

                val stepBuilder = Step.Builder(cueText)
                    .setManeuver(maneuverBuilder.build())

                if (stepRoad.isNotEmpty()) {
                    stepBuilder.setRoad(stepRoad)
                }

                val stepEstimate = TravelEstimate.Builder(
                    buildCarDistance(safeStepMeters),
                    stepArrival
                )
                    .setRemainingTimeSeconds(stepEtaSec)
                    .build()

                tripBuilder.addStep(stepBuilder.build(), stepEstimate)
            }

            val activeRoad = currentRoadName?.trim()?.takeIf { it.isNotEmpty() }
                ?: stepRoad.takeIf { it.isNotEmpty() }
            if (activeRoad != null) {
                tripBuilder.setCurrentRoad(activeRoad)
            }

            return tripBuilder.build()
        }

        private fun getOrCreateManeuverCarIcon(direction: ManeuverDirection): CarIcon {
            synchronized(maneuverIconCache) {
                maneuverIconCache[direction]?.let { return it }
            }
            val bitmap = renderManeuverArrowBitmap(direction)
            val icon = CarIcon.Builder(IconCompat.createWithBitmap(bitmap)).build()
            synchronized(maneuverIconCache) {
                maneuverIconCache[direction] = icon
            }
            return icon
        }

        private fun renderManeuverArrowBitmap(direction: ManeuverDirection): Bitmap {
            val size = 96
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.STROKE
                strokeWidth = 9f
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.FILL
            }

            val path = Path()
            when (direction) {
                ManeuverDirection.LEFT, ManeuverDirection.SHARP_LEFT -> {
                    path.moveTo(56f, 82f)
                    path.lineTo(56f, 40f)
                    path.lineTo(22f, 40f)
                    canvas.drawPath(path, strokePaint)
                    drawArrowHead(canvas, fillPaint, 16f, 40f, 32f, 26f, 32f, 54f)
                }
                ManeuverDirection.RIGHT, ManeuverDirection.SHARP_RIGHT -> {
                    path.moveTo(40f, 82f)
                    path.lineTo(40f, 40f)
                    path.lineTo(74f, 40f)
                    canvas.drawPath(path, strokePaint)
                    drawArrowHead(canvas, fillPaint, 80f, 40f, 64f, 26f, 64f, 54f)
                }
                ManeuverDirection.SLIGHT_LEFT,
                ManeuverDirection.RAMP_LEFT,
                ManeuverDirection.FORK_LEFT,
                ManeuverDirection.MERGE_LEFT -> {
                    path.moveTo(56f, 82f)
                    path.lineTo(56f, 52f)
                    path.lineTo(28f, 24f)
                    canvas.drawPath(path, strokePaint)
                    drawArrowHead(canvas, fillPaint, 22f, 18f, 42f, 20f, 24f, 38f)
                }
                ManeuverDirection.SLIGHT_RIGHT,
                ManeuverDirection.RAMP_RIGHT,
                ManeuverDirection.FORK_RIGHT,
                ManeuverDirection.MERGE_RIGHT -> {
                    path.moveTo(40f, 82f)
                    path.lineTo(40f, 52f)
                    path.lineTo(68f, 24f)
                    canvas.drawPath(path, strokePaint)
                    drawArrowHead(canvas, fillPaint, 74f, 18f, 54f, 20f, 72f, 38f)
                }
                ManeuverDirection.U_TURN -> {
                    path.moveTo(64f, 82f)
                    path.lineTo(64f, 36f)
                    path.cubicTo(64f, 16f, 32f, 16f, 32f, 36f)
                    path.lineTo(32f, 60f)
                    canvas.drawPath(path, strokePaint)
                    drawArrowHead(canvas, fillPaint, 32f, 68f, 18f, 52f, 46f, 52f)
                }
                ManeuverDirection.ROUNDABOUT -> {
                    canvas.drawCircle(48f, 48f, 22f, strokePaint)
                    canvas.drawLine(48f, 84f, 48f, 70f, strokePaint)
                    drawArrowHead(canvas, fillPaint, 48f, 14f, 35f, 30f, 61f, 30f)
                }
                ManeuverDirection.ARRIVE -> {
                    canvas.drawCircle(48f, 40f, 20f, strokePaint)
                    canvas.drawCircle(48f, 40f, 7f, fillPaint)
                    canvas.drawLine(48f, 60f, 48f, 84f, strokePaint)
                }
                ManeuverDirection.STRAIGHT,
                ManeuverDirection.DEPART,
                ManeuverDirection.MERGE -> {
                    canvas.drawLine(48f, 82f, 48f, 24f, strokePaint)
                    drawArrowHead(canvas, fillPaint, 48f, 14f, 33f, 32f, 63f, 32f)
                }
            }
            return bmp
        }

        private fun drawArrowHead(
            canvas: Canvas,
            paint: Paint,
            tipX: Float,
            tipY: Float,
            leftX: Float,
            leftY: Float,
            rightX: Float,
            rightY: Float
        ) {
            val head = Path().apply {
                moveTo(tipX, tipY)
                lineTo(leftX, leftY)
                lineTo(rightX, rightY)
                close()
            }
            canvas.drawPath(head, paint)
        }
    }

    private val gatingStateMachine = ClusterGatingStateMachine()
    private val navigationManager: NavigationManager? = navigationManagerOverride ?: runCatching {
        carContext.getCarService(NavigationManager::class.java)
    }.onFailure { err ->
        Log.w(TAG, "NavigationManager unavailable in CarContext: ${err.message}")
    }.getOrNull()

    internal var isClusterNavigationActive: Boolean = false
        private set
    private var lastTripPushAtMs: Long = 0L
    private var lastPushedManeuverKey: String? = null
    private var lastPushedDistanceMeters: Int? = null
    private var lastPushedRemainingMeters: Int? = null
    private var lastPushedStepIncluded: Boolean? = null
    private var isReleased: Boolean = false

    private val callback = object : NavigationManagerCallback {
        override fun onStopNavigation() {
            Log.i(TAG, "Vehicle/Android Auto invoked onStopNavigation() — ending active route")
            isClusterNavigationActive = false
            lastTripPushAtMs = 0L
            lastPushedManeuverKey = null
            lastPushedDistanceMeters = null
            lastPushedRemainingMeters = null
            lastPushedStepIncluded = null
            gatingStateMachine.reset()
            onStopNavigationFromCar()
        }

        override fun onAutoDriveEnabled() {
            // RadarHUD uses live GPS / TomTom telemetry directly
        }
    }

    init {
        runCatching {
            navigationManager?.setNavigationManagerCallback(callback)
        }.onFailure { err ->
            Log.w(TAG, "Failed to register NavigationManagerCallback: ${err.message}")
        }
    }

    /**
     * Evaluates the gating state machine and drives [NavigationManager.navigationStarted],
     * throttled [NavigationManager.updateTrip], and [NavigationManager.navigationEnded].
     *
     * Keeps the cluster navigation session active throughout an active trip (unless handed off
     * to an external navigation app such as Google Maps EV preconditioning) so remaining miles
     * and ETA to the destination continuously count down on the instrument cluster even while
     * Smart Hybrid Gated suppresses intermediate turn cards between thresholds.
     */
    fun syncState(
        mode: ClusterTbtMode,
        destination: RouteDestination?,
        step: NavStepPreview?,
        currentRoadName: String?,
        currentSpeedMps: Double,
        drivingEnvironmentMode: DrivingEnvironmentMode,
        isTripCompleted: Boolean,
        isHandedOffToExternalNav: Boolean = false,
        forceUpdate: Boolean = false,
        nowEpochMs: Long = System.currentTimeMillis()
    ) {
        if (isReleased) return

        if (isHandedOffToExternalNav) {
            gatingStateMachine.reset()
            if (isClusterNavigationActive) {
                endClusterSessionInternal(reason = "external_nav_handoff")
            }
            return
        }

        val decision = gatingStateMachine.evaluate(
            ClusterGatingInput(
                mode = mode,
                hasActiveDestination = destination != null,
                isTripCompleted = isTripCompleted,
                step = step,
                currentSpeedMps = currentSpeedMps,
                drivingEnvironmentMode = drivingEnvironmentMode
            )
        )

        if (destination == null || step == null || isTripCompleted) {
            // Immediately clear any stale instrument-cluster / in-dash turn signal when no active maneuver exists
            if (isClusterNavigationActive || lastPushedStepIncluded == true) {
                endClusterSessionInternal(reason = decision.triggerReason)
            }
            return
        }

        val includeManeuverStep = decision.shouldBeActive && !step.isRecalculating

        // Transition: OFF -> ON for the active trip's cluster session
        var justStarted = false
        if (!isClusterNavigationActive) {
            val started = runCatching {
                navigationManager?.navigationStarted()
                true
            }.onFailure { err ->
                Log.w(TAG, "navigationStarted() failed: ${err.message}")
            }.getOrDefault(false)
            if (started) {
                isClusterNavigationActive = true
                justStarted = true
                Log.d(
                    TAG,
                    "Cluster navigationStarted (stepActive=$includeManeuverStep, reason=${decision.triggerReason}, hwy=${decision.isHighwayContext})"
                )
            } else {
                return
            }
        }

        val safeRemainingMeters = max(step.remainingMeters, step.distanceMeters).coerceAtLeast(0)

        // Throttle updateTrip() to ~1 Hz unless just started, step visibility switched, maneuver changed,
        // or remaining/step distance shifted noticeably
        val elapsedMs = nowEpochMs - lastTripPushAtMs
        val stepVisibilityChanged = lastPushedStepIncluded != includeManeuverStep
        val maneuverChanged = includeManeuverStep && decision.maneuverKey != lastPushedManeuverKey
        val stepDistanceDelta = lastPushedDistanceMeters?.let { abs(it - step.distanceMeters) } ?: Int.MAX_VALUE
        val remainingDistanceDelta = lastPushedRemainingMeters?.let { abs(it - safeRemainingMeters) } ?: Int.MAX_VALUE
        val shouldPushTrip = justStarted ||
            forceUpdate ||
            stepVisibilityChanged ||
            maneuverChanged ||
            elapsedMs >= MIN_UPDATE_INTERVAL_MS ||
            remainingDistanceDelta >= SIGNIFICANT_DISTANCE_DELTA_METERS ||
            (includeManeuverStep && stepDistanceDelta >= SIGNIFICANT_DISTANCE_DELTA_METERS)

        if (!shouldPushTrip) return

        val trip = buildNativeTrip(
            destination = destination,
            step = step,
            currentRoadName = currentRoadName,
            currentSpeedMps = currentSpeedMps,
            nowEpochMs = nowEpochMs,
            includeManeuverStep = includeManeuverStep
        )

        try {
            navigationManager?.updateTrip(trip)
            lastTripPushAtMs = nowEpochMs
            lastPushedManeuverKey = if (includeManeuverStep) decision.maneuverKey else null
            lastPushedDistanceMeters = step.distanceMeters
            lastPushedRemainingMeters = safeRemainingMeters
            lastPushedStepIncluded = includeManeuverStep
        } catch (ise: IllegalStateException) {
            // Host externally ended navigation or EV handoff cleared ownership without notifying this controller.
            isClusterNavigationActive = false
            Log.w(TAG, "updateTrip() IllegalStateException (resetting cluster session): ${ise.message}")
            val navMgr = navigationManager
            if (!justStarted && navMgr != null) {
                runCatching {
                    navMgr.navigationStarted()
                    isClusterNavigationActive = true
                    navMgr.updateTrip(trip)
                    lastTripPushAtMs = nowEpochMs
                    lastPushedManeuverKey = if (includeManeuverStep) decision.maneuverKey else null
                    lastPushedDistanceMeters = step.distanceMeters
                    lastPushedRemainingMeters = safeRemainingMeters
                    lastPushedStepIncluded = includeManeuverStep
                }.onFailure { retryErr ->
                    isClusterNavigationActive = false
                    Log.w(TAG, "Cluster navigationStarted/updateTrip recovery failed: ${retryErr.message}")
                }
            }
        } catch (err: Throwable) {
            Log.w(TAG, "updateTrip() failed: ${err.message}")
        }
    }

    /**
     * Cleanly releases active cluster navigation ownership when handing off to an external
     * navigation app (e.g., Google Maps for EV battery preconditioning) while leaving
     * RadarHUD's internal route and background radar/WzSabre alerts uninterrupted.
     */
    fun releaseForExternalNavigation() {
        gatingStateMachine.reset()
        endClusterSessionInternal(reason = "external_nav_handoff")
    }

    /**
     * Immediately ends active cluster navigation (e.g. when the user taps END TRIP or arrives).
     */
    fun endTrip() {
        gatingStateMachine.reset()
        if (isClusterNavigationActive) {
            endClusterSessionInternal(reason = "explicit_end_trip")
        }
    }

    /**
     * Cleans up callback and ends any active cluster session when the Car App Screen is destroyed.
     */
    fun release() {
        if (isReleased) return
        isReleased = true
        endTrip()
        runCatching {
            navigationManager?.clearNavigationManagerCallback()
        }.onFailure { err ->
            Log.w(TAG, "clearNavigationManagerCallback() failed: ${err.message}")
        }
    }

    private fun endClusterSessionInternal(reason: String) {
        isClusterNavigationActive = false
        lastTripPushAtMs = 0L
        lastPushedManeuverKey = null
        lastPushedDistanceMeters = null
        lastPushedRemainingMeters = null
        lastPushedStepIncluded = null
        runCatching {
            navigationManager?.navigationEnded()
            Log.d(TAG, "Cluster navigationEnded ($reason)")
        }.onFailure { err ->
            Log.w(TAG, "navigationEnded() failed: ${err.message}")
        }
    }
}
