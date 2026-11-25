package com.example.auto

import android.content.Context
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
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
    }

    private val density = context.resources.displayMetrics.density
    private fun dp(value: Float): Int = (value * density).roundToInt()

    private data class RailButtonSlot(
        val action: RightRailAction,
        val container: FrameLayout,
        val bg: GradientDrawable,
        val icon: ImageView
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
    private var lastIsNavigating: Boolean? = null

    val isNavigatingContext: Boolean get() = lastIsNavigating == true
    val containerBackgroundColorArgb: Int get() = CONTAINER_BG_ARGB

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        clipToPadding = false
        clipChildren = false
        val pad = dp(6f)
        setPadding(pad, pad, pad, pad)
        elevation = dp(8f).toFloat()
        background = containerBg

        searchSlot = createRailButton(
            action = RightRailAction.SEARCH,
            iconRes = R.drawable.ic_route_search,
            description = "Search destination",
            bottomGapDp = 6f
        )
        smartContextSlot = createRailButton(
            action = RightRailAction.SMART_CONTEXT,
            iconRes = R.drawable.ic_radar_telemetry,
            description = "Radar bands dashboard",
            bottomGapDp = 6f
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
        val sizePx = dp(48f)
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
        return RailButtonSlot(action = action, container = container, bg = bg, icon = iconView)
    }

    fun updateState(isNight: Boolean, isNavigating: Boolean) {
        val themeChanged = lastIsNight != isNight
        val navChanged = lastIsNavigating != isNavigating
        if (!themeChanged && !navChanged) return
        lastIsNight = isNight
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

        // High-contrast dark translucent backing container keeps icons crisp over heatmap blobs
        containerBg.setColor(CONTAINER_BG_ARGB)
        containerBg.setStroke(
            dp(1.4f).coerceAtLeast(1),
            if (isNight) CONTAINER_BORDER_NIGHT_ARGB else CONTAINER_BORDER_DAY_ARGB
        )

        val fillColor = Color.argb(235, 15, 23, 42)
        val strokeColor = if (isNight) Color.argb(190, 0, 229, 255) else Color.argb(210, 148, 163, 184)
        val iconTint = Color.WHITE
        val accentTint = Color.rgb(0, 229, 255)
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

    fun hitTest(screenX: Float, screenY: Float): RightRailAction? {
        if (visibility != View.VISIBLE) return null
        val railLoc = IntArray(2)
        getLocationInWindow(railLoc)
        val localX = screenX - railLoc[0]
        val localY = screenY - railLoc[1]
        val pad = 3f * density
        for (slot in allSlots) {
            val view = slot.container
            if (view.visibility != View.VISIBLE) continue
            if (localX in (view.left - pad)..(view.right + pad) &&
                localY in (view.top - pad)..(view.bottom + pad)
            ) {
                return slot.action
            }
        }
        return null
    }
}
