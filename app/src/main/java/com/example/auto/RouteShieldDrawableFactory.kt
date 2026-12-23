package com.example.auto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.Path as AndroidPath
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.DynamicDrawableSpan
import android.text.style.ImageSpan
import android.util.LruCache
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.Path as ComposePath
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import com.example.service.FormattedRoadDisplay
import com.example.service.RoadRenderToken
import com.example.service.RouteBadgeKind
import com.example.service.RouteBadgeToken
import kotlin.math.roundToInt

data class ShieldCacheKey(
    val badgeId: String,
    val isSatelliteHalo: Boolean,
    val densityBucket: Int
)

/**
 * Play-Store-safe geometric highway/crossing route shield factory for Android Auto Views
 * (bounded [LruCache] bitmaps + vertically centered [ImageSpan]) and Phone Jetpack Compose
 * (lightweight [InlineTextContent] vector [ComposeCanvas] emblems).
 *
 * Strictly uses purely geometric silhouettes — ZERO copyrighted agency logos and ZERO route
 * numbers drawn inside emblem bitmaps (route numbers always render outside after the shield).
 */
object RouteShieldDrawableFactory {

    private const val MAX_CACHE_ENTRIES: Int = 64

    private val bitmapCache = object : LruCache<ShieldCacheKey, Bitmap>(MAX_CACHE_ENTRIES) {
        override fun sizeOf(key: ShieldCacheKey, value: Bitmap): Int = 1
    }

    /** Clears all cached Android Auto shield bitmaps. */
    fun clearCache() {
        bitmapCache.evictAll()
    }

    /** Current cached bitmap count (exposed for diagnostics and verification tests). */
    fun cachedBitmapCount(): Int = bitmapCache.size()

    /**
     * Builds a vertically centered Android Auto [CharSequence] placing each cached geometric shield
     * immediately before its outside route number or concise crossing label (`[I] 287 E`,
     * `Bryant Ave • [CH] 153`, `[BRG] TZB`).
     */
    fun buildAaSpannable(
        context: Context,
        display: FormattedRoadDisplay,
        textSizePx: Float,
        isSatelliteHalo: Boolean
    ): CharSequence {
        if (display.badges.isEmpty() || display.tokens.isEmpty()) {
            return display.plainText
        }

        val targetHeightPx = (textSizePx * 1.12f).roundToInt().coerceIn(16, 96)
        val densityBucket = quantizeDensityBucket(targetHeightPx)
        val sb = SpannableStringBuilder()

        for (token in display.tokens) {
            when (token) {
                is RoadRenderToken.Text -> sb.append(token.text)
                is RoadRenderToken.Badge -> {
                    val badge = token.badge
                    val bitmap = getOrCreateShieldBitmap(
                        badge = badge,
                        heightPx = densityBucket,
                        isSatelliteHalo = isSatelliteHalo,
                        densityBucket = densityBucket
                    )
                    val drawable = BitmapDrawable(context.resources, bitmap).apply {
                        isFilterBitmap = true
                        paint.isFilterBitmap = true
                        paint.isAntiAlias = true
                        val aspect = bitmap.width.toFloat() / bitmap.height.coerceAtLeast(1).toFloat()
                        val drawH = targetHeightPx
                        val drawW = (drawH * aspect).roundToInt().coerceAtLeast(drawH)
                        setBounds(0, 0, drawW, drawH)
                    }
                    val start = sb.length
                    val fallbackText = badge.plainPrefix.ifBlank { "\uFFFC" }
                    sb.append(fallbackText)
                    sb.setSpan(
                        CenteredShieldImageSpan(drawable),
                        start,
                        sb.length,
                        Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                }
            }
        }
        return sb
    }

    /**
     * Builds a Phone Jetpack Compose [AnnotatedString] + [InlineTextContent] map using lightweight
     * vector [ComposeCanvas] badges with zero Android [Bitmap] allocation or leak risk.
     */
    fun buildComposeInlineText(
        display: FormattedRoadDisplay,
        isSatelliteHalo: Boolean,
        badgeSizeSp: TextUnit = 15.sp
    ): Pair<AnnotatedString, Map<String, InlineTextContent>> {
        if (display.badges.isEmpty() || display.tokens.isEmpty()) {
            return AnnotatedString(display.plainText) to emptyMap()
        }

        val baseSpValue = if (badgeSizeSp.isSp && badgeSizeSp.value > 0f) badgeSizeSp.value else 15f
        val inlineMap = LinkedHashMap<String, InlineTextContent>(display.badges.size)

        val annotated = buildAnnotatedString {
            for (token in display.tokens) {
                when (token) {
                    is RoadRenderToken.Text -> append(token.text)
                    is RoadRenderToken.Badge -> {
                        val badge = token.badge
                        appendInlineContent(
                            id = badge.badgeId,
                            alternateText = "[${badge.plainPrefix}]"
                        )
                        if (!inlineMap.containsKey(badge.badgeId)) {
                            val aspectRatio = aspectRatioForKind(badge.kind)
                            val placeholder = Placeholder(
                                width = (baseSpValue * 1.12f * aspectRatio).sp,
                                height = (baseSpValue * 1.12f).sp,
                                placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter
                            )
                            inlineMap[badge.badgeId] = InlineTextContent(placeholder) {
                                ComposeCanvas(modifier = Modifier.fillMaxSize()) {
                                    drawComposeShieldEmblem(
                                        badge = badge,
                                        isSatelliteHalo = isSatelliteHalo
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        return annotated to inlineMap
    }

    /**
     * Retrieves or renders a geometric shield [Bitmap] backed by the bounded [LruCache].
     */
    fun getOrCreateShieldBitmap(
        badge: RouteBadgeToken,
        heightPx: Int,
        isSatelliteHalo: Boolean,
        densityBucket: Int = quantizeDensityBucket(heightPx)
    ): Bitmap {
        val key = ShieldCacheKey(
            badgeId = badge.badgeId,
            isSatelliteHalo = isSatelliteHalo,
            densityBucket = densityBucket
        )
        bitmapCache.get(key)?.let { cached ->
            if (!cached.isRecycled) return cached
        }

        val safeH = densityBucket.coerceIn(16, 96)
        val safeW = (safeH * aspectRatioForKind(badge.kind)).roundToInt().coerceAtLeast(safeH)
        val bitmap = Bitmap.createBitmap(safeW, safeH, Bitmap.Config.ARGB_8888)
        val canvas = AndroidCanvas(bitmap)
        drawAndroidShieldEmblem(
            canvas = canvas,
            w = safeW.toFloat(),
            h = safeH.toFloat(),
            badge = badge,
            isSatelliteHalo = isSatelliteHalo
        )
        bitmapCache.put(key, bitmap)
        return bitmap
    }

    private fun quantizeDensityBucket(rawPx: Int): Int {
        val clamped = rawPx.coerceIn(16, 96)
        return ((clamped + 2) / 4) * 4
    }

    private fun aspectRatioForKind(kind: RouteBadgeKind): Float = when (kind) {
        RouteBadgeKind.BRIDGE_CROSSING,
        RouteBadgeKind.TUNNEL_CROSSING -> 1.24f
        RouteBadgeKind.STATE_ROUTE,
        RouteBadgeKind.PARKWAY_ALIAS,
        RouteBadgeKind.CANADA_TRANS_CANADA -> 1.12f
        else -> 1.06f
    }

    // -------------------------------------------------------------------------
    // Android Canvas Geometric Silhouette Renderer (AA Bitmaps — Zero Text)
    // -------------------------------------------------------------------------

    private fun drawAndroidShieldEmblem(
        canvas: AndroidCanvas,
        w: Float,
        h: Float,
        badge: RouteBadgeToken,
        isSatelliteHalo: Boolean
    ) {
        val pad = if (isSatelliteHalo) minOf(w, h) * 0.11f else minOf(w, h) * 0.05f
        val left = pad
        val top = pad
        val right = w - pad
        val bottom = h - pad
        val iw = (right - left).coerceAtLeast(2f)
        val ih = (bottom - top).coerceAtLeast(2f)
        val strokeW = (minOf(iw, ih) * 0.085f).coerceAtLeast(1.1f)
        val haloW = strokeW * 2.5f

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = strokeW
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = haloW
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = AndroidColor.argb(230, 6, 10, 18)
        }

        when (badge.kind) {
            RouteBadgeKind.INTERSTATE -> {
                val shieldPath = buildAndroidInterstatePath(left, top, right, bottom)
                if (isSatelliteHalo) canvas.drawPath(shieldPath, haloPaint)

                // Blue lower body
                fillPaint.color = AndroidColor.rgb(29, 78, 216) // #1D4ED8
                canvas.drawPath(shieldPath, fillPaint)

                // Red upper crown clipped inside shield
                canvas.save()
                canvas.clipPath(shieldPath)
                fillPaint.color = AndroidColor.rgb(217, 45, 32) // #D92D20
                canvas.drawRect(left, top, right, top + ih * 0.30f, fillPaint)
                fillPaint.color = AndroidColor.WHITE
                canvas.drawRect(left, top + ih * 0.28f, right, top + ih * 0.34f, fillPaint)
                canvas.restore()

                strokePaint.color = AndroidColor.WHITE
                canvas.drawPath(shieldPath, strokePaint)
            }

            RouteBadgeKind.US_HIGHWAY -> {
                val shieldPath = buildAndroidUsHighwayPath(left, top, right, bottom)
                if (isSatelliteHalo) canvas.drawPath(shieldPath, haloPaint)
                fillPaint.color = AndroidColor.rgb(248, 250, 252) // #F8FAFC
                canvas.drawPath(shieldPath, fillPaint)

                // Subtle geometric top divider bar
                strokePaint.color = AndroidColor.rgb(15, 23, 42) // #0F172A
                canvas.drawLine(
                    left + iw * 0.14f,
                    top + ih * 0.27f,
                    right - iw * 0.14f,
                    top + ih * 0.27f,
                    strokePaint
                )
                canvas.drawPath(shieldPath, strokePaint)
            }

            RouteBadgeKind.STATE_ROUTE -> {
                val rect = RectF(left, top + ih * 0.04f, right, bottom - ih * 0.04f)
                val rx = ih * 0.28f
                if (isSatelliteHalo) canvas.drawRoundRect(rect, rx, rx, haloPaint)
                fillPaint.color = AndroidColor.rgb(248, 250, 252)
                canvas.drawRoundRect(rect, rx, rx, fillPaint)

                // Geometric inner accent ring
                strokePaint.color = AndroidColor.rgb(30, 41, 59) // #1E293B
                canvas.drawRoundRect(rect, rx, rx, strokePaint)
                val inset = strokeW * 1.45f
                val innerRect = RectF(
                    rect.left + inset,
                    rect.top + inset,
                    rect.right - inset,
                    rect.bottom - inset
                )
                strokePaint.strokeWidth = strokeW * 0.65f
                strokePaint.color = AndroidColor.rgb(71, 85, 105)
                canvas.drawRoundRect(innerRect, rx * 0.7f, rx * 0.7f, strokePaint)
            }

            RouteBadgeKind.COUNTY_ROUTE -> {
                val pentagon = buildAndroidCountyPentagonPath(left, top, right, bottom)
                if (isSatelliteHalo) canvas.drawPath(pentagon, haloPaint)
                fillPaint.color = AndroidColor.rgb(29, 78, 216) // #1D4ED8
                canvas.drawPath(pentagon, fillPaint)
                strokePaint.color = AndroidColor.rgb(250, 204, 21) // #FACC15
                canvas.drawPath(pentagon, strokePaint)
            }

            RouteBadgeKind.PARKWAY_ALIAS -> {
                val rect = RectF(left, top, right, bottom)
                val rx = ih * 0.26f
                if (isSatelliteHalo) canvas.drawRoundRect(rect, rx, rx, haloPaint)
                fillPaint.color = AndroidColor.rgb(4, 120, 87) // #047857
                canvas.drawRoundRect(rect, rx, rx, fillPaint)
                strokePaint.color = AndroidColor.WHITE
                canvas.drawRoundRect(rect, rx, rx, strokePaint)

                // Minimalist geometric leaf/chevron emblem (no agency logos)
                val cx = (left + right) * 0.5f
                val leafPath = AndroidPath().apply {
                    moveTo(cx, top + ih * 0.22f)
                    quadTo(right - iw * 0.22f, top + ih * 0.48f, cx, bottom - ih * 0.24f)
                    quadTo(left + iw * 0.22f, top + ih * 0.48f, cx, top + ih * 0.22f)
                    close()
                }
                fillPaint.color = AndroidColor.argb(235, 236, 253, 245)
                canvas.drawPath(leafPath, fillPaint)
                strokePaint.color = AndroidColor.rgb(4, 120, 87)
                strokePaint.strokeWidth = strokeW * 0.75f
                canvas.drawLine(cx, top + ih * 0.34f, cx, bottom - ih * 0.20f, strokePaint)
            }

            RouteBadgeKind.TOLL_ROAD -> {
                val diamond = buildAndroidDiamondPath(left, top, right, bottom)
                if (isSatelliteHalo) canvas.drawPath(diamond, haloPaint)
                fillPaint.color = AndroidColor.rgb(217, 119, 6) // #D97706
                canvas.drawPath(diamond, fillPaint)
                strokePaint.color = AndroidColor.WHITE
                canvas.drawPath(diamond, strokePaint)

                // Geometric toll bar motif
                val cy = (top + bottom) * 0.5f
                strokePaint.strokeWidth = strokeW * 1.15f
                canvas.drawLine(left + iw * 0.30f, cy, right - iw * 0.30f, cy, strokePaint)
            }

            RouteBadgeKind.CANADA_TRANS_CANADA -> {
                val rect = RectF(left, top, right, bottom)
                val rx = ih * 0.24f
                if (isSatelliteHalo) canvas.drawRoundRect(rect, rx, rx, haloPaint)
                fillPaint.color = AndroidColor.rgb(21, 128, 61) // #15803D
                canvas.drawRoundRect(rect, rx, rx, fillPaint)
                strokePaint.color = AndroidColor.WHITE
                canvas.drawRoundRect(rect, rx, rx, strokePaint)

                // Geometric 3-point crown/leaf motif
                val cx = (left + right) * 0.5f
                val motif = AndroidPath().apply {
                    moveTo(cx, top + ih * 0.22f)
                    lineTo(cx + iw * 0.14f, top + ih * 0.44f)
                    lineTo(right - iw * 0.20f, top + ih * 0.38f)
                    lineTo(cx + iw * 0.18f, bottom - ih * 0.30f)
                    lineTo(cx, bottom - ih * 0.22f)
                    lineTo(cx - iw * 0.18f, bottom - ih * 0.30f)
                    lineTo(left + iw * 0.20f, top + ih * 0.38f)
                    lineTo(cx - iw * 0.14f, top + ih * 0.44f)
                    close()
                }
                fillPaint.color = AndroidColor.WHITE
                canvas.drawPath(motif, fillPaint)
            }

            RouteBadgeKind.CANADA_PROVINCIAL -> {
                val shieldPath = buildAndroidInterstatePath(left, top, right, bottom)
                if (isSatelliteHalo) canvas.drawPath(shieldPath, haloPaint)
                fillPaint.color = AndroidColor.rgb(248, 250, 252)
                canvas.drawPath(shieldPath, fillPaint)

                canvas.save()
                canvas.clipPath(shieldPath)
                fillPaint.color = AndroidColor.rgb(30, 64, 175) // #1E40AF
                canvas.drawRect(left, top, right, top + ih * 0.30f, fillPaint)
                canvas.restore()

                strokePaint.color = AndroidColor.rgb(15, 23, 42)
                canvas.drawPath(shieldPath, strokePaint)
            }

            RouteBadgeKind.TUNNEL_CROSSING -> {
                val rect = RectF(left, top, right, bottom)
                val rx = ih * 0.24f
                if (isSatelliteHalo) canvas.drawRoundRect(rect, rx, rx, haloPaint)
                fillPaint.color = AndroidColor.rgb(15, 23, 42) // #0F172A
                canvas.drawRoundRect(rect, rx, rx, fillPaint)
                strokePaint.color = AndroidColor.rgb(56, 189, 248) // #38BDF8
                canvas.drawRoundRect(rect, rx, rx, strokePaint)

                // Arched tunnel portal silhouette + converging perspective road lines
                val cx = (left + right) * 0.5f
                val archLeft = left + iw * 0.20f
                val archRight = right - iw * 0.20f
                val archTop = top + ih * 0.22f
                val archBaseY = bottom - ih * 0.18f
                val archPath = AndroidPath().apply {
                    moveTo(archLeft, archBaseY)
                    lineTo(archLeft, top + ih * 0.54f)
                    quadTo(cx, archTop - ih * 0.08f, archRight, top + ih * 0.54f)
                    lineTo(archRight, archBaseY)
                }
                strokePaint.color = AndroidColor.WHITE
                strokePaint.strokeWidth = strokeW * 1.1f
                canvas.drawPath(archPath, strokePaint)

                // Perspective road lanes entering tunnel
                strokePaint.color = AndroidColor.rgb(56, 189, 248)
                strokePaint.strokeWidth = strokeW * 0.85f
                canvas.drawLine(cx - iw * 0.16f, archBaseY, cx - iw * 0.05f, top + ih * 0.56f, strokePaint)
                canvas.drawLine(cx + iw * 0.16f, archBaseY, cx + iw * 0.05f, top + ih * 0.56f, strokePaint)
            }

            RouteBadgeKind.BRIDGE_CROSSING -> {
                val rect = RectF(left, top, right, bottom)
                val rx = ih * 0.24f
                if (isSatelliteHalo) canvas.drawRoundRect(rect, rx, rx, haloPaint)
                fillPaint.color = AndroidColor.rgb(15, 23, 42) // #0F172A
                canvas.drawRoundRect(rect, rx, rx, fillPaint)
                strokePaint.color = AndroidColor.rgb(226, 232, 240) // #E2E8F0
                canvas.drawRoundRect(rect, rx, rx, strokePaint)

                // Suspension bridge silhouette: two towers, main suspension cable, horizontal deck
                val towerLX = left + iw * 0.30f
                val towerRX = right - iw * 0.30f
                val towerTopY = top + ih * 0.22f
                val deckY = bottom - ih * 0.28f
                val cx = (left + right) * 0.5f

                strokePaint.color = AndroidColor.WHITE
                strokePaint.strokeWidth = strokeW * 1.05f
                // Deck
                canvas.drawLine(left + iw * 0.12f, deckY, right - iw * 0.12f, deckY, strokePaint)
                // Two towers
                canvas.drawLine(towerLX, towerTopY, towerLX, deckY + ih * 0.08f, strokePaint)
                canvas.drawLine(towerRX, towerTopY, towerRX, deckY + ih * 0.08f, strokePaint)
                // Main cable curve
                val cablePath = AndroidPath().apply {
                    moveTo(left + iw * 0.14f, deckY)
                    quadTo(towerLX - iw * 0.06f, towerTopY + ih * 0.08f, towerLX, towerTopY)
                    quadTo(cx, deckY - ih * 0.02f, towerRX, towerTopY)
                    quadTo(towerRX + iw * 0.06f, towerTopY + ih * 0.08f, right - iw * 0.14f, deckY)
                }
                strokePaint.strokeWidth = strokeW * 0.85f
                strokePaint.color = AndroidColor.rgb(125, 211, 252) // #7DD3FC
                canvas.drawPath(cablePath, strokePaint)
            }
        }
    }

    private fun buildAndroidInterstatePath(l: Float, t: Float, r: Float, b: Float): AndroidPath {
        val w = r - l
        val h = b - t
        val cx = (l + r) * 0.5f
        return AndroidPath().apply {
            moveTo(l + w * 0.12f, t + h * 0.06f)
            quadTo(cx, t - h * 0.02f, r - w * 0.12f, t + h * 0.06f)
            lineTo(r - w * 0.02f, t + h * 0.24f)
            cubicTo(r, t + h * 0.66f, cx + w * 0.24f, b - h * 0.12f, cx, b)
            cubicTo(cx - w * 0.24f, b - h * 0.12f, l, t + h * 0.66f, l + w * 0.02f, t + h * 0.24f)
            close()
        }
    }

    private fun buildAndroidUsHighwayPath(l: Float, t: Float, r: Float, b: Float): AndroidPath {
        val w = r - l
        val h = b - t
        val cx = (l + r) * 0.5f
        return AndroidPath().apply {
            moveTo(l + w * 0.16f, t)
            quadTo(cx, t + h * 0.12f, r - w * 0.16f, t)
            lineTo(r - w * 0.02f, t + h * 0.20f)
            quadTo(r - w * 0.12f, t + h * 0.34f, r - w * 0.04f, t + h * 0.54f)
            cubicTo(r - w * 0.02f, b - h * 0.20f, cx + w * 0.20f, b - h * 0.10f, cx, b)
            cubicTo(cx - w * 0.20f, b - h * 0.10f, l + w * 0.02f, b - h * 0.20f, l + w * 0.04f, t + h * 0.54f)
            quadTo(l + w * 0.12f, t + h * 0.34f, l + w * 0.02f, t + h * 0.20f)
            close()
        }
    }

    private fun buildAndroidCountyPentagonPath(l: Float, t: Float, r: Float, b: Float): AndroidPath {
        val w = r - l
        val h = b - t
        return AndroidPath().apply {
            moveTo(l + w * 0.10f, t)
            lineTo(r - w * 0.10f, t)
            lineTo(r, t + h * 0.56f)
            lineTo(r - w * 0.22f, b)
            lineTo(l + w * 0.22f, b)
            lineTo(l, t + h * 0.56f)
            close()
        }
    }

    private fun buildAndroidDiamondPath(l: Float, t: Float, r: Float, b: Float): AndroidPath {
        val cx = (l + r) * 0.5f
        val cy = (t + b) * 0.5f
        return AndroidPath().apply {
            moveTo(cx, t)
            lineTo(r, cy)
            lineTo(cx, b)
            lineTo(l, cy)
            close()
        }
    }

    // -------------------------------------------------------------------------
    // Jetpack Compose Vector DrawScope Renderer (Phone — Zero Bitmap Risk)
    // -------------------------------------------------------------------------

    private fun DrawScope.drawComposeShieldEmblem(
        badge: RouteBadgeToken,
        isSatelliteHalo: Boolean
    ) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return

        val pad = if (isSatelliteHalo) minOf(w, h) * 0.11f else minOf(w, h) * 0.05f
        val l = pad
        val t = pad
        val r = w - pad
        val b = h - pad
        val iw = (r - l).coerceAtLeast(2f)
        val ih = (b - t).coerceAtLeast(2f)
        val strokeW = (minOf(iw, ih) * 0.085f).coerceAtLeast(1.1f)
        val haloStroke = Stroke(width = strokeW * 2.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val borderStroke = Stroke(width = strokeW, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val haloColor = ComposeColor(0xE6060A12)

        when (badge.kind) {
            RouteBadgeKind.INTERSTATE -> {
                val path = buildComposeInterstatePath(l, t, r, b)
                if (isSatelliteHalo) drawPath(path = path, color = haloColor, style = haloStroke)
                drawPath(path = path, color = ComposeColor(0xFF1D4ED8))
                // Crown band
                val crownPath = ComposePath().apply {
                    moveTo(l + iw * 0.12f, t + ih * 0.06f)
                    quadraticTo((l + r) * 0.5f, t - ih * 0.02f, r - iw * 0.12f, t + ih * 0.06f)
                    lineTo(r - iw * 0.02f, t + ih * 0.24f)
                    lineTo(r - iw * 0.03f, t + ih * 0.31f)
                    lineTo(l + iw * 0.03f, t + ih * 0.31f)
                    lineTo(l + iw * 0.02f, t + ih * 0.24f)
                    close()
                }
                drawPath(path = crownPath, color = ComposeColor(0xFFD92D20))
                drawLine(
                    color = ComposeColor.White,
                    start = Offset(l + iw * 0.04f, t + ih * 0.31f),
                    end = Offset(r - iw * 0.04f, t + ih * 0.31f),
                    strokeWidth = strokeW * 0.85f
                )
                drawPath(path = path, color = ComposeColor.White, style = borderStroke)
            }

            RouteBadgeKind.US_HIGHWAY -> {
                val path = buildComposeUsHighwayPath(l, t, r, b)
                if (isSatelliteHalo) drawPath(path = path, color = haloColor, style = haloStroke)
                drawPath(path = path, color = ComposeColor(0xFFF8FAFC))
                drawLine(
                    color = ComposeColor(0xFF0F172A),
                    start = Offset(l + iw * 0.14f, t + ih * 0.27f),
                    end = Offset(r - iw * 0.14f, t + ih * 0.27f),
                    strokeWidth = strokeW
                )
                drawPath(path = path, color = ComposeColor(0xFF0F172A), style = borderStroke)
            }

            RouteBadgeKind.STATE_ROUTE -> {
                val topLeft = Offset(l, t + ih * 0.04f)
                val rectSize = Size(iw, ih * 0.92f)
                val cr = CornerRadius(ih * 0.28f, ih * 0.28f)
                if (isSatelliteHalo) {
                    drawRoundRect(color = haloColor, topLeft = topLeft, size = rectSize, cornerRadius = cr, style = haloStroke)
                }
                drawRoundRect(color = ComposeColor(0xFFF8FAFC), topLeft = topLeft, size = rectSize, cornerRadius = cr)
                drawRoundRect(color = ComposeColor(0xFF1E293B), topLeft = topLeft, size = rectSize, cornerRadius = cr, style = borderStroke)
            }

            RouteBadgeKind.COUNTY_ROUTE -> {
                val path = buildComposeCountyPentagonPath(l, t, r, b)
                if (isSatelliteHalo) drawPath(path = path, color = haloColor, style = haloStroke)
                drawPath(path = path, color = ComposeColor(0xFF1D4ED8))
                drawPath(path = path, color = ComposeColor(0xFFFACC15), style = borderStroke)
            }

            RouteBadgeKind.PARKWAY_ALIAS -> {
                val topLeft = Offset(l, t)
                val rectSize = Size(iw, ih)
                val cr = CornerRadius(ih * 0.26f, ih * 0.26f)
                if (isSatelliteHalo) {
                    drawRoundRect(color = haloColor, topLeft = topLeft, size = rectSize, cornerRadius = cr, style = haloStroke)
                }
                drawRoundRect(color = ComposeColor(0xFF047857), topLeft = topLeft, size = rectSize, cornerRadius = cr)
                drawRoundRect(color = ComposeColor.White, topLeft = topLeft, size = rectSize, cornerRadius = cr, style = borderStroke)

                val cx = (l + r) * 0.5f
                val leaf = ComposePath().apply {
                    moveTo(cx, t + ih * 0.22f)
                    quadraticTo(r - iw * 0.22f, t + ih * 0.48f, cx, b - ih * 0.24f)
                    quadraticTo(l + iw * 0.22f, t + ih * 0.48f, cx, t + ih * 0.22f)
                    close()
                }
                drawPath(path = leaf, color = ComposeColor(0xEBECFDF5))
                drawLine(
                    color = ComposeColor(0xFF047857),
                    start = Offset(cx, t + ih * 0.34f),
                    end = Offset(cx, b - ih * 0.20f),
                    strokeWidth = strokeW * 0.75f
                )
            }

            RouteBadgeKind.TOLL_ROAD -> {
                val cx = (l + r) * 0.5f
                val cy = (t + b) * 0.5f
                val diamond = ComposePath().apply {
                    moveTo(cx, t)
                    lineTo(r, cy)
                    lineTo(cx, b)
                    lineTo(l, cy)
                    close()
                }
                if (isSatelliteHalo) drawPath(path = diamond, color = haloColor, style = haloStroke)
                drawPath(path = diamond, color = ComposeColor(0xFFD97706))
                drawPath(path = diamond, color = ComposeColor.White, style = borderStroke)
                drawLine(
                    color = ComposeColor.White,
                    start = Offset(l + iw * 0.30f, cy),
                    end = Offset(r - iw * 0.30f, cy),
                    strokeWidth = strokeW * 1.15f,
                    cap = StrokeCap.Round
                )
            }

            RouteBadgeKind.CANADA_TRANS_CANADA -> {
                val topLeft = Offset(l, t)
                val rectSize = Size(iw, ih)
                val cr = CornerRadius(ih * 0.24f, ih * 0.24f)
                if (isSatelliteHalo) {
                    drawRoundRect(color = haloColor, topLeft = topLeft, size = rectSize, cornerRadius = cr, style = haloStroke)
                }
                drawRoundRect(color = ComposeColor(0xFF15803D), topLeft = topLeft, size = rectSize, cornerRadius = cr)
                drawRoundRect(color = ComposeColor.White, topLeft = topLeft, size = rectSize, cornerRadius = cr, style = borderStroke)
                val cx = (l + r) * 0.5f
                val motif = ComposePath().apply {
                    moveTo(cx, t + ih * 0.22f)
                    lineTo(cx + iw * 0.14f, t + ih * 0.44f)
                    lineTo(r - iw * 0.20f, t + ih * 0.38f)
                    lineTo(cx + iw * 0.18f, b - ih * 0.30f)
                    lineTo(cx, b - ih * 0.22f)
                    lineTo(cx - iw * 0.18f, b - ih * 0.30f)
                    lineTo(l + iw * 0.20f, t + ih * 0.38f)
                    lineTo(cx - iw * 0.14f, t + ih * 0.44f)
                    close()
                }
                drawPath(path = motif, color = ComposeColor.White)
            }

            RouteBadgeKind.CANADA_PROVINCIAL -> {
                val path = buildComposeInterstatePath(l, t, r, b)
                if (isSatelliteHalo) drawPath(path = path, color = haloColor, style = haloStroke)
                drawPath(path = path, color = ComposeColor(0xFFF8FAFC))
                val crownPath = ComposePath().apply {
                    moveTo(l + iw * 0.12f, t + ih * 0.06f)
                    quadraticTo((l + r) * 0.5f, t - ih * 0.02f, r - iw * 0.12f, t + ih * 0.06f)
                    lineTo(r - iw * 0.02f, t + ih * 0.28f)
                    lineTo(l + iw * 0.02f, t + ih * 0.28f)
                    close()
                }
                drawPath(path = crownPath, color = ComposeColor(0xFF1E40AF))
                drawPath(path = path, color = ComposeColor(0xFF0F172A), style = borderStroke)
            }

            RouteBadgeKind.TUNNEL_CROSSING -> {
                val topLeft = Offset(l, t)
                val rectSize = Size(iw, ih)
                val cr = CornerRadius(ih * 0.24f, ih * 0.24f)
                if (isSatelliteHalo) {
                    drawRoundRect(color = haloColor, topLeft = topLeft, size = rectSize, cornerRadius = cr, style = haloStroke)
                }
                drawRoundRect(color = ComposeColor(0xFF0F172A), topLeft = topLeft, size = rectSize, cornerRadius = cr)
                drawRoundRect(color = ComposeColor(0xFF38BDF8), topLeft = topLeft, size = rectSize, cornerRadius = cr, style = borderStroke)

                val cx = (l + r) * 0.5f
                val archLeft = l + iw * 0.20f
                val archRight = r - iw * 0.20f
                val archBaseY = b - ih * 0.18f
                val archPath = ComposePath().apply {
                    moveTo(archLeft, archBaseY)
                    lineTo(archLeft, t + ih * 0.54f)
                    quadraticTo(cx, t + ih * 0.14f, archRight, t + ih * 0.54f)
                    lineTo(archRight, archBaseY)
                }
                drawPath(
                    path = archPath,
                    color = ComposeColor.White,
                    style = Stroke(width = strokeW * 1.1f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
                drawLine(
                    color = ComposeColor(0xFF38BDF8),
                    start = Offset(cx - iw * 0.16f, archBaseY),
                    end = Offset(cx - iw * 0.05f, t + ih * 0.56f),
                    strokeWidth = strokeW * 0.85f,
                    cap = StrokeCap.Round
                )
                drawLine(
                    color = ComposeColor(0xFF38BDF8),
                    start = Offset(cx + iw * 0.16f, archBaseY),
                    end = Offset(cx + iw * 0.05f, t + ih * 0.56f),
                    strokeWidth = strokeW * 0.85f,
                    cap = StrokeCap.Round
                )
            }

            RouteBadgeKind.BRIDGE_CROSSING -> {
                val topLeft = Offset(l, t)
                val rectSize = Size(iw, ih)
                val cr = CornerRadius(ih * 0.24f, ih * 0.24f)
                if (isSatelliteHalo) {
                    drawRoundRect(color = haloColor, topLeft = topLeft, size = rectSize, cornerRadius = cr, style = haloStroke)
                }
                drawRoundRect(color = ComposeColor(0xFF0F172A), topLeft = topLeft, size = rectSize, cornerRadius = cr)
                drawRoundRect(color = ComposeColor(0xFFE2E8F0), topLeft = topLeft, size = rectSize, cornerRadius = cr, style = borderStroke)

                val towerLX = l + iw * 0.30f
                val towerRX = r - iw * 0.30f
                val towerTopY = t + ih * 0.22f
                val deckY = b - ih * 0.28f
                val cx = (l + r) * 0.5f

                drawLine(
                    color = ComposeColor.White,
                    start = Offset(l + iw * 0.12f, deckY),
                    end = Offset(r - iw * 0.12f, deckY),
                    strokeWidth = strokeW * 1.05f,
                    cap = StrokeCap.Round
                )
                drawLine(
                    color = ComposeColor.White,
                    start = Offset(towerLX, towerTopY),
                    end = Offset(towerLX, deckY + ih * 0.08f),
                    strokeWidth = strokeW * 1.05f,
                    cap = StrokeCap.Round
                )
                drawLine(
                    color = ComposeColor.White,
                    start = Offset(towerRX, towerTopY),
                    end = Offset(towerRX, deckY + ih * 0.08f),
                    strokeWidth = strokeW * 1.05f,
                    cap = StrokeCap.Round
                )
                val cable = ComposePath().apply {
                    moveTo(l + iw * 0.14f, deckY)
                    quadraticTo(towerLX - iw * 0.06f, towerTopY + ih * 0.08f, towerLX, towerTopY)
                    quadraticTo(cx, deckY - ih * 0.02f, towerRX, towerTopY)
                    quadraticTo(towerRX + iw * 0.06f, towerTopY + ih * 0.08f, r - iw * 0.14f, deckY)
                }
                drawPath(
                    path = cable,
                    color = ComposeColor(0xFF7DD3FC),
                    style = Stroke(width = strokeW * 0.85f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
            }
        }
    }

    private fun buildComposeInterstatePath(l: Float, t: Float, r: Float, b: Float): ComposePath {
        val w = r - l
        val h = b - t
        val cx = (l + r) * 0.5f
        return ComposePath().apply {
            moveTo(l + w * 0.12f, t + h * 0.06f)
            quadraticTo(cx, t - h * 0.02f, r - w * 0.12f, t + h * 0.06f)
            lineTo(r - w * 0.02f, t + h * 0.24f)
            cubicTo(r, t + h * 0.66f, cx + w * 0.24f, b - h * 0.12f, cx, b)
            cubicTo(cx - w * 0.24f, b - h * 0.12f, l, t + h * 0.66f, l + w * 0.02f, t + h * 0.24f)
            close()
        }
    }

    private fun buildComposeUsHighwayPath(l: Float, t: Float, r: Float, b: Float): ComposePath {
        val w = r - l
        val h = b - t
        val cx = (l + r) * 0.5f
        return ComposePath().apply {
            moveTo(l + w * 0.16f, t)
            quadraticTo(cx, t + h * 0.12f, r - w * 0.16f, t)
            lineTo(r - w * 0.02f, t + h * 0.20f)
            quadraticTo(r - w * 0.12f, t + h * 0.34f, r - w * 0.04f, t + h * 0.54f)
            cubicTo(r - w * 0.02f, b - h * 0.20f, cx + w * 0.20f, b - h * 0.10f, cx, b)
            cubicTo(cx - w * 0.20f, b - h * 0.10f, l + w * 0.02f, b - h * 0.20f, l + w * 0.04f, t + h * 0.54f)
            quadraticTo(l + w * 0.12f, t + h * 0.34f, l + w * 0.02f, t + h * 0.20f)
            close()
        }
    }

    private fun buildComposeCountyPentagonPath(l: Float, t: Float, r: Float, b: Float): ComposePath {
        val w = r - l
        val h = b - t
        return ComposePath().apply {
            moveTo(l + w * 0.10f, t)
            lineTo(r - w * 0.10f, t)
            lineTo(r, t + h * 0.56f)
            lineTo(r - w * 0.22f, b)
            lineTo(l + w * 0.22f, b)
            lineTo(l, t + h * 0.56f)
            close()
        }
    }

    /**
     * API 26+ vertically centered [ImageSpan] aligning the shield drawable center with the text
     * midpoint between ascent and descent.
     */
    private class CenteredShieldImageSpan(drawable: Drawable) :
        ImageSpan(drawable, DynamicDrawableSpan.ALIGN_BASELINE) {

        override fun getSize(
            paint: Paint,
            text: CharSequence?,
            start: Int,
            end: Int,
            fm: Paint.FontMetricsInt?
        ): Int {
            val bounds = drawable.bounds
            if (fm != null) {
                val fontHeight = fm.descent - fm.ascent
                val drawHeight = bounds.height()
                if (drawHeight > fontHeight) {
                    val extra = (drawHeight - fontHeight) / 2
                    fm.ascent -= extra
                    fm.top -= extra
                    fm.descent += extra
                    fm.bottom += extra
                }
            }
            return bounds.right
        }

        override fun draw(
            canvas: AndroidCanvas,
            text: CharSequence?,
            start: Int,
            end: Int,
            x: Float,
            top: Int,
            y: Int,
            bottom: Int,
            paint: Paint
        ) {
            val d = drawable
            canvas.save()
            val fm = paint.fontMetricsInt
            val textMidY = y + (fm.ascent + fm.descent) / 2f
            val transY = textMidY - d.bounds.height() / 2f
            canvas.translate(x, transY)
            d.draw(canvas)
            canvas.restore()
        }
    }
}
