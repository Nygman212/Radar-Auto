package com.example.auto

import android.content.Context
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.annotation.DrawableRes
import com.example.R
import kotlin.math.roundToInt

/**
 * Actions hosted in the compact right-edge vertical map action rail docked directly below
 * the locked top HUD bar on Android Auto.
 */
enum class RightRailAction {
    SEARCH,
    SMART_CONTEXT,
    SETTINGS
}

/**
 * Compact vertical glass action rail anchored on the right edge directly beneath the merged
 * top HUD bar so map controls (`Search`, context-aware `Detour` / `Radar Bands`, and `Settings`)
 * stay reachable with >= 48dp touch targets and never collide with or push down the top HUD.
 */
class AutoRightActionRailView(context: Context) : LinearLayout(context) {

    companion object {
        val CONTAINER_BG_ARGB: Int = Color.argb(217, 15, 23, 42) // rgba(15, 23, 42, 0.85)
        val CONTAINER_BORDER_NIGHT_ARGB: Int = Color.argb(215, 148, 163, 184)
        val CONTAINER_BORDER_DAY_ARGB: Int = Color.argb(225, 15, 23, 42)

        const val STANDARD_CONTAINER_PAD_DP: Float = 6f
        const val COMPACT_CONTAINER_PAD_DP: Float = 4f
        const val STANDARD_BUTTON_SIZE_DP: Float = 48f
        const val COMPACT_BUTTON_WIDTH_DP: Float = 46f
        const val COMPACT_BUTTON_HEIGHT_DP: Float = 44f
        const val STANDARD_BUTTON_GAP_DP: Float = 6f
        const val COMPACT_BUTTON_GAP_DP: Float = 4f
        const val MIN_TOUCH_TARGET_DP: Float = 48f
        const val STANDARD_TOTAL_HEIGHT_DP: Float = 168f
        const val COMPACT_TOTAL_HEIGHT_DP: Float = 148f

        fun expectedHeightPx(density: Float, isCompactLowDpi: Boolean): Int {
            val totalDp = if (isCompactLowDpi) COMPACT_TOTAL_HEIGHT_DP else STANDARD_TOTAL_HEIGHT_DP
            return (totalDp * density.coerceAtLeast(1f)).roundToInt()
        }
    }

    private val density = context.resources.displayMetrics.density
    private fun dp(value: Float): Int = (value * density).roundToInt()

    private data class RailButtonSlot(
        val action: RightRailAction,
        val container: FrameLayout,
        val bg: GradientDrawable,
        val icon: ImageView,
        val hasBottomGap: Boolean
    )

    private val containerBg = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(18f).toFloat()
        setColor(CONTAINER_BG_ARGB)
        setStroke(dp(1.4f).coerceAtLeast(1), CONTAINER_BORDER_NIGHT_ARGB)
    }

    private val searchSlot: RailButtonSlot
    private val smartContextSlot: RailButtonSlot
    private val settingsSlot: RailButtonSlot
    private val allSlots: List<RailButtonSlot>

    private var lastIsNight: Boolean? = null
    private var lastIsBanditMode: Boolean? = null
    private var lastIsNavigating: Boolean? = null
    var isCompactLowDpiMode: Boolean = false
        private set

    val isNavigatingContext: Boolean get() = lastIsNavigating == true
    val containerBackgroundColorArgb: Int
        get() = if (com.example.state.RadarAppState.banditModeEnabled.value) {
            Color.argb(242, 9, 9, 11)
        } else {
            CONTAINER_BG_ARGB
        }

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        clipToPadding = false
        clipChildren = false
        val pad = dp(STANDARD_CONTAINER_PAD_DP)
        setPadding(pad, pad, pad, pad)
        elevation = dp(8f).toFloat()
        background = containerBg

        searchSlot = createRailButton(
            action = RightRailAction.SEARCH,
            iconRes = R.drawable.ic_route_search,
            description = "Search destination",
            bottomGapDp = STANDARD_BUTTON_GAP_DP
        )
        smartContextSlot = createRailButton(
            action = RightRailAction.SMART_CONTEXT,
            iconRes = R.drawable.ic_radar_telemetry,
            description = "Radar bands dashboard",
            bottomGapDp = STANDARD_BUTTON_GAP_DP
        )
        settingsSlot = createRailButton(
            action = RightRailAction.SETTINGS,
            iconRes = R.drawable.ic_settings_gear,
            description = "Radar HUD settings",
            bottomGapDp = 0f
        )

        allSlots = listOf(searchSlot, smartContextSlot, settingsSlot)
        allSlots.forEach { addView(it.container) }
        updateState(isNight = true, isNavigating = false)
    }

    private fun createRailButton(
        action: RightRailAction,
        @DrawableRes iconRes: Int,
        description: String,
        bottomGapDp: Float
    ): RailButtonSlot {
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(13f).toFloat()
        }
        val iconView = ImageView(context).apply {
            setImageResource(iconRes)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = description
        }
        val sizePx = dp(STANDARD_BUTTON_SIZE_DP)
        val iconSizePx = dp(24f)
        val container = FrameLayout(context).apply {
            minimumWidth = sizePx
            minimumHeight = sizePx
            elevation = dp(2f).toFloat()
            background = bg
            contentDescription = description
            layoutParams = LayoutParams(sizePx, sizePx).apply {
                if (bottomGapDp > 0f) {
                    bottomMargin = dp(bottomGapDp)
                }
            }
            addView(
                iconView,
                FrameLayout.LayoutParams(iconSizePx, iconSizePx, Gravity.CENTER)
            )
        }
        return RailButtonSlot(
            action = action,
            container = container,
            bg = bg,
            icon = iconView,
            hasBottomGap = bottomGapDp > 0f
        )
    }

    fun setCompactLowDpiMode(compact: Boolean) {
        if (isCompactLowDpiMode == compact) return
        isCompactLowDpiMode = compact
        val padPx = dp(if (compact) COMPACT_CONTAINER_PAD_DP else STANDARD_CONTAINER_PAD_DP)
        setPadding(padPx, padPx, padPx, padPx)
        containerBg.cornerRadius = dp(if (compact) 15f else 18f).toFloat()
        val btnW = dp(if (compact) COMPACT_BUTTON_WIDTH_DP else STANDARD_BUTTON_SIZE_DP)
        val btnH = dp(if (compact) COMPACT_BUTTON_HEIGHT_DP else STANDARD_BUTTON_SIZE_DP)
        val gapPx = dp(if (compact) COMPACT_BUTTON_GAP_DP else STANDARD_BUTTON_GAP_DP)
        val iconPx = dp(if (compact) 22f else 24f)
        val btnRadius = dp(if (compact) 11f else 13f).toFloat()

        allSlots.forEach { slot ->
            slot.bg.cornerRadius = btnRadius
            slot.container.minimumWidth = btnW
            slot.container.minimumHeight = btnH
            val lp = (slot.container.layoutParams as? LayoutParams) ?: LayoutParams(btnW, btnH)
            lp.width = btnW
            lp.height = btnH
            lp.bottomMargin = if (slot.hasBottomGap) gapPx else 0
            slot.container.layoutParams = lp

            val iconLp = (slot.icon.layoutParams as? FrameLayout.LayoutParams)
                ?: FrameLayout.LayoutParams(iconPx, iconPx, Gravity.CENTER)
            iconLp.width = iconPx
            iconLp.height = iconPx
            iconLp.gravity = Gravity.CENTER
            slot.icon.layoutParams = iconLp
        }
        requestLayout()
        invalidate()
    }

    fun updateState(isNight: Boolean, isNavigating: Boolean) {
        val isBandit = com.example.state.RadarAppState.banditModeEnabled.value
        val themeChanged = lastIsNight != isNight || lastIsBanditMode != isBandit
        val navChanged = lastIsNavigating != isNavigating
        if (!themeChanged && !navChanged) return
        lastIsNight = isNight
        lastIsBanditMode = isBandit
        lastIsNavigating = isNavigating

        if (navChanged) {
            if (isNavigating) {
                smartContextSlot.icon.setImageResource(R.drawable.ic_detour)
                smartContextSlot.icon.contentDescription = "Find fastest detour"
                smartContextSlot.container.contentDescription = "Find fastest detour"
            } else {
                smartContextSlot.icon.setImageResource(R.drawable.ic_radar_telemetry)
                smartContextSlot.icon.contentDescription = "Radar bands dashboard"
                smartContextSlot.container.contentDescription = "Radar bands dashboard"
            }
        }

        val banditGold = Color.rgb(212, 175, 55)         // #D4AF37
        val banditGlossBlack = Color.argb(242, 9, 9, 11) // #09090B

        if (isBandit) {
            containerBg.setColor(banditGlossBlack)
            containerBg.setStroke(dp(2.5f).coerceAtLeast(1), banditGold)
        } else {
            // High-contrast dark translucent backing container keeps icons crisp over heatmap blobs
            containerBg.setColor(CONTAINER_BG_ARGB)
            containerBg.setStroke(
                dp(1.4f).coerceAtLeast(1),
                if (isNight) CONTAINER_BORDER_NIGHT_ARGB else CONTAINER_BORDER_DAY_ARGB
            )
        }

        val fillColor = if (isBandit) Color.argb(238, 20, 20, 23) else Color.argb(235, 15, 23, 42)
        val strokeColor = when {
            isBandit -> Color.argb(210, 212, 175, 55)
            isNight -> Color.argb(190, 0, 229, 255)
            else -> Color.argb(210, 148, 163, 184)
        }
        val iconTint = if (isBandit) banditGold else Color.WHITE
        val accentTint = if (isBandit) banditGold else Color.rgb(0, 229, 255)
        val strokePx = dp(1.2f).coerceAtLeast(1)

        allSlots.forEach { slot ->
            slot.bg.setColor(fillColor)
            slot.bg.setStroke(strokePx, strokeColor)
            val tint = if (slot.action == RightRailAction.SMART_CONTEXT && isNavigating) {
                accentTint
            } else {
                iconTint
            }
            slot.icon.colorFilter = PorterDuffColorFilter(tint, PorterDuff.Mode.SRC_IN)
        }
    }

    private fun resolveRailScreenOrigin(): Pair<Float, Float> {
        val railLoc = IntArray(2)
        getLocationInWindow(railLoc)
        var left = railLoc[0].toFloat()
        var top = railLoc[1].toFloat()
        if (left == 0f && top == 0f && (this.left != 0 || this.top != 0 || this.parent is View)) {
            var cur: View? = this
            var accX = 0f
            var accY = 0f
            while (cur != null) {
                accX += cur.left - cur.scrollX
                accY += cur.top - cur.scrollY
                cur = cur.parent as? View
            }
            left = accX
            top = accY
        }
        return left to top
    }

    /**
     * Returns the exact rendered screen-space bounding box of this right action rail.
     */
    fun getRenderedRailScreenBounds(): RectF {
        val (originX, originY) = resolveRailScreenOrigin()
        return RectF(originX, originY, originX + width, originY + height)
    }

    /**
     * Returns the exact rendered screen-space bounding box of the button for [action].
     */
    fun getRenderedButtonScreenBounds(action: RightRailAction): RectF? {
        val slot = allSlots.firstOrNull { it.action == action } ?: return null
        val view = slot.container
        if (view.visibility != View.VISIBLE || view.width <= 0 || view.height <= 0) return null
        val (originX, originY) = resolveRailScreenOrigin()
        return RectF(
            originX + view.left,
            originY + view.top,
            originX + view.right,
            originY + view.bottom
        )
    }

    fun hitTest(screenX: Float, screenY: Float): RightRailAction? {
        if (visibility != View.VISIBLE || width <= 0 || height <= 0) return null
        var p: android.view.ViewParent? = parent
        while (p is View) {
            if ((p as View).visibility != View.VISIBLE) return null
            p = p.parent
        }
        val (originX, originY) = resolveRailScreenOrigin()
        val localX = screenX - originX
        val localY = screenY - originY
        // Strictly constrain hit-testing inside the rail's rendered container bounds so taps never
        // collide with SESSION, TopRightAlertHudView, or the bottom-right telemetry pod.
        if (localX !in 0f..width.toFloat() || localY !in 0f..height.toFloat()) {
            return null
        }
        val visibleSlots = allSlots.filter { it.container.visibility == View.VISIBLE }
        val minTouchPx = MIN_TOUCH_TARGET_DP * density
        val pad = 3f * density
        for (i in visibleSlots.indices) {
            val slot = visibleSlots[i]
            val view = slot.container
            val centerX = (view.left + view.right) * 0.5f
            val halfW = maxOf(view.width * 0.5f + pad, minTouchPx * 0.5f)
            val hitLeft = (centerX - halfW).coerceAtLeast(0f)
            val hitRight = (centerX + halfW).coerceAtMost(width.toFloat())

            val centerY = (view.top + view.bottom) * 0.5f
            val halfH = maxOf(view.height * 0.5f + pad, minTouchPx * 0.5f)
            val minY = if (i > 0) {
                (visibleSlots[i - 1].container.bottom + view.top) * 0.5f
            } else {
                0f
            }
            val maxY = if (i < visibleSlots.lastIndex) {
                (view.bottom + visibleSlots[i + 1].container.top) * 0.5f
            } else {
                height.toFloat()
            }
            val hitTop = (centerY - halfH).coerceAtLeast(minY)
            val hitBottom = (centerY + halfH).coerceAtMost(maxY)

            if (localX in hitLeft..hitRight && localY in hitTop..hitBottom) {
                return slot.action
            }
        }
        return null
    }
}
