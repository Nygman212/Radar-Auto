package com.example.phone

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.util.AttributeSet
import android.view.View
import com.example.auto.TelemetryGaugeCanvasRenderer
import com.example.state.ActiveTelemetryGauge
import com.example.state.TelemetryGaugeState
import com.example.state.TelemetryRenderDataHub
import com.example.theme.RuntimeThemeResolver
import kotlin.math.roundToInt

/**
 * Hardware-accelerated phone-side telemetry canvas view embedded inside [PhoneTelemetryGaugeTile].
 *
 * Isolates high-frequency 60 fps G-force comet-tail / peak-hold rendering and dynamically scaling
 * altimeter elevation curve drawing from Jetpack Compose recomposition, confining invalidations
 * strictly to this view's tight local gauge dirty rect.
 */
class PhoneTelemetryGaugeCanvasView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = context.resources.displayMetrics.density
    private val renderer = TelemetryGaugeCanvasRenderer(
        density = density,
        densityDpi = context.resources.displayMetrics.densityDpi
    )
    private val dirtyRect = Rect()

    private var state: TelemetryGaugeState = TelemetryGaugeState()
    private var useMetricUnits: Boolean = false
    private var isNightTheme: Boolean = true
    private var lastThemeSignature: String = ""

    @Volatile private var frameScheduled: Boolean = false
    private val frameInvalidator = Runnable {
        frameScheduled = false
        if (visibility == VISIBLE && isAttachedToWindow && width > 0 && height > 0) {
            dirtyRect.set(0, 0, width, height)
            @Suppress("DEPRECATION")
            invalidate(dirtyRect)
        }
    }
    private val hubListener = TelemetryRenderDataHub.FrameInvalidationListener {
        scheduleTightDirtyRedraw()
    }

    init {
        setLayerType(LAYER_TYPE_NONE, null)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        TelemetryRenderDataHub.addFrameListener(hubListener)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(frameInvalidator)
        frameScheduled = false
        TelemetryRenderDataHub.removeFrameListener(hubListener)
        renderer.release()
        super.onDetachedFromWindow()
    }

    private fun scheduleTightDirtyRedraw() {
        if (visibility != VISIBLE || !isAttachedToWindow || frameScheduled) return
        frameScheduled = true
        postOnAnimation(frameInvalidator)
    }

    fun updateState(
        nextState: TelemetryGaugeState,
        useMetricUnits: Boolean,
        isNight: Boolean
    ) {
        val nextThemeSig = RuntimeThemeResolver.current().signature
        if (nextState == state &&
            useMetricUnits == this.useMetricUnits &&
            isNight == this.isNightTheme &&
            nextThemeSig == this.lastThemeSignature
        ) {
            return
        }
        this.state = nextState
        this.useMetricUnits = useMetricUnits
        this.isNightTheme = isNight
        this.lastThemeSignature = nextThemeSig
        scheduleTightDirtyRedraw()
    }

    internal val canvasRenderer: TelemetryGaugeCanvasRenderer get() = renderer

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val effectiveNight = isNightTheme || RuntimeThemeResolver.current().isBanditOverride
        val nowMs = System.currentTimeMillis()
        when (state.visibleGauge) {
            ActiveTelemetryGauge.G_FORCE -> {
                renderer.drawGForceDial(
                    canvas = canvas,
                    left = 0f,
                    top = 0f,
                    width = w,
                    height = h,
                    state = state,
                    isNight = effectiveNight,
                    nowMs = nowMs
                )
                val tailWindowMs = (state.cometTailSeconds * 1000f).roundToInt().toLong()
                if (tailWindowMs > 0L &&
                    TelemetryRenderDataHub.cometTrail.size() > 0 &&
                    (nowMs - TelemetryRenderDataHub.lastGUpdateMs) <= tailWindowMs + 80L
                ) {
                    scheduleTightDirtyRedraw()
                }
            }
            ActiveTelemetryGauge.ALTIMETER -> {
                renderer.drawAltimeterGraph(
                    canvas = canvas,
                    left = 0f,
                    top = 0f,
                    width = w,
                    height = h,
                    state = state,
                    useMetricUnits = useMetricUnits,
                    isNight = effectiveNight
                )
            }
            null -> Unit
        }
    }
}
