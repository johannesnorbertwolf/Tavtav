package tavtav.android

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Paint as ComposePaint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.withSaveLayer
import kotlin.math.atan2

private const val BOARD_SIDE = 900f
private const val FRAME = 40f
private const val BAR = 90f
private const val INNER = BOARD_SIDE - 2f * FRAME
private const val HALF_WIDTH = (INNER - BAR) / 2f
private const val POINT_WIDTH = HALF_WIDTH / 6f
private const val POINT_HEIGHT = INNER * 0.4f
private const val CHECKER_RADIUS = POINT_WIDTH * 0.42f
private const val DIE_SIDE = 56f

private fun caramel(dark: Boolean, light: Long, espresso: Long): Color =
    Color(0xFF000000L or (if (dark) espresso else light))

private val pointTips = (1..24).map { point ->
    val column = if (point <= 12) 12 - point else point - 13
    val barGap = if (column < 6) 0f else BAR
    val x = FRAME + (column + 0.5f) * POINT_WIDTH + barGap
    val y = FRAME + POINT_HEIGHT
    Offset(x, if (point <= 12) BOARD_SIDE - y else y)
}

internal fun pointCenterX(point: Int) = pointTips[point - 1].x

// Use the very same path for the board and its highlight. The full lane stays tappable.
private val triangles = pointTips.map { tip ->
    val halfBase = POINT_WIDTH / 2f - 1.5f
    Path().apply {
        val baseline = if (tip.y < BOARD_SIDE / 2f) FRAME else BOARD_SIDE - FRAME
        moveTo(tip.x - halfBase, baseline)
        lineTo(tip.x + halfBase, baseline)
        lineTo(tip.x, tip.y)
        close()
    }
}

private val pointOutlines = Path().apply { triangles.forEach { addPath(it) } }
private val targetStroke = Stroke(width = 5f, join = StrokeJoin.Round)

internal fun DrawScope.drawPointFrame(point: Int, tint: Color) {
    drawPath(triangles[point - 1], tint, style = targetStroke)
}

internal fun DrawScope.drawTable(dark: Boolean) {
    val frameBrush = Brush.verticalGradient(
        0f to caramel(dark, 0xE8C089, 0x6E4526),
        0.55f to caramel(dark, 0xD4A466, 0x553219),
        1f to caramel(dark, 0xA87A3E, 0x341C0C),
        endY = BOARD_SIDE,
    )
    drawRoundRect(frameBrush, size = Size(BOARD_SIDE, BOARD_SIDE), cornerRadius = CornerRadius(10f))
    drawRoundRect(
        caramel(dark, 0xF4D6A3, 0xC8904E), Offset(0.5f, 0.5f), Size(899f, 899f),
        CornerRadius(9.5f), alpha = 0.5f, style = Stroke(1f),
    )

    val playTop = caramel(dark, 0x8A4A22, 0x1F110A)
    val playBottom = caramel(dark, 0x6A361A, 0x140A05)
    val surface = Brush.verticalGradient(listOf(playTop, playBottom), FRAME, BOARD_SIDE - FRAME)
    val innerOrigin = Offset(FRAME, FRAME)
    val innerSize = Size(INNER, INNER)
    drawRect(surface, innerOrigin, innerSize)
    drawRect(Color.Black, innerOrigin, innerSize, alpha = 0.35f, style = Stroke(2f))

    for (y in listOf(FRAME, BOARD_SIDE / 2f)) {
        val origin = Offset(BOARD_SIDE - FRAME + 4f, y + 8f)
        val traySize = Size(FRAME - 8f, INNER / 2f - 16f)
        val corner = CornerRadius(8f)
        drawRoundRect(
            caramel(dark, 0x2A1408, 0x000000), origin, traySize, corner,
            alpha = if (dark) 0.45f else 0.22f,
        )
        drawRoundRect(
            caramel(dark, 0x1A0A04, 0x000000), origin, traySize, corner,
            alpha = 0.45f, style = Stroke(1f),
        )
    }

    val ivory = caramel(dark, 0xFBEED1, 0xEAD09A)
    val outline = caramel(dark, 0x2A1408, 0x0A0503)
    drawPath(pointOutlines, ivory)
    drawPath(pointOutlines, outline, style = Stroke(2.6f, join = StrokeJoin.Round))
    val pip = caramel(dark, 0xFFF5D8, 0xFFF0C8)
    for (tip in pointTips) {
        drawCircle(pip, 4.5f, tip)
        drawCircle(outline, 4.5f, tip, style = Stroke(0.8f))
    }

    val middle = BOARD_SIDE / 2f
    drawLine(
        caramel(dark, 0x2A1408, 0xA8743E), Offset(middle, FRAME),
        Offset(middle, BOARD_SIDE - FRAME), strokeWidth = 1.2f, alpha = 0.55f,
    )
    val leftDiamond = FRAME + HALF_WIDTH / 2f
    drawDiamond(Offset(leftDiamond, middle), dark, ivory, outline)
    drawDiamond(Offset(BOARD_SIDE - leftDiamond, middle), dark, ivory, outline)
}

private fun polygon(points: List<Offset>): Path = Path().apply {
    moveTo(points[0].x, points[0].y)
    for (i in 1 until points.size) lineTo(points[i].x, points[i].y)
    close()
}

private fun DrawScope.drawDiamond(center: Offset, dark: Boolean, ivory: Color, outline: Color) {
    val corners = listOf(
        center + Offset(0f, -69f), center + Offset(39f, 0f),
        center + Offset(0f, 69f), center + Offset(-39f, 0f),
    )
    drawPath(polygon(corners), outline)
    val darkTile = caramel(dark, 0x8A4A22, 0x6E4526)
    val lightTile = caramel(dark, 0xF0DAB0, 0xD9B77C)
    for (side in corners.indices) {
        val start = corners[side]
        val edge = corners[(side + 1) % corners.size] - start
        val rotation = atan2(edge.y, edge.x) * (180f / Math.PI.toFloat()) + 45f
        repeat(8) { tile ->
            val pivot = start + edge * ((tile + 0.5f) / 8f)
            val origin = pivot - Offset(3.4f, 3.4f)
            val tileSize = Size(6.8f, 6.8f)
            val fill = if ((side + tile) % 2 == 0) darkTile else lightTile
            rotate(rotation, pivot) {
                drawRect(fill, origin, tileSize)
                drawRect(outline, origin, tileSize, style = Stroke(0.35f))
            }
        }
    }

    val inset = listOf(
        center + Offset(0f, -61.8f), center + Offset(30f, 0f),
        center + Offset(0f, 61.8f), center + Offset(-30f, 0f),
    )
    val innerPath = polygon(inset)
    drawPath(innerPath, ivory)
    drawPath(innerPath, outline, style = Stroke(0.6f))
    drawCircle(caramel(dark, 0x1A0A04, 0x0A0503), 5.5f, center)
}

internal fun DrawScope.drawChecker(center: Offset, white: Boolean, dark: Boolean, count: Int = 1) {
    val r = CHECKER_RADIUS
    val shadowCenter = center + Offset(0f, 2f)
    val shadowRadius = r + 6f
    val shadow = Brush.radialGradient(
        0f to Color.Black.copy(alpha = 0.28f),
        (r - 3f) / shadowRadius to Color.Black.copy(alpha = 0.25f),
        r / shadowRadius to Color.Black.copy(alpha = 0.14f),
        (r + 3f) / shadowRadius to Color.Black.copy(alpha = 0.04f),
        1f to Color.Transparent,
        center = shadowCenter, radius = shadowRadius,
    )
    drawCircle(shadow, shadowRadius, shadowCenter)

    val hi = if (white) caramel(dark, 0xFBF3D8, 0xFFFAEA) else caramel(dark, 0xDC5040, 0xF0604C)
    val fill = if (white) caramel(dark, 0xF1E6C8, 0xF4E9CD) else caramel(dark, 0xC0392B, 0xD7412F)
    val edge = if (white) caramel(dark, 0x5A4828, 0x3A2D18) else caramel(dark, 0x2A0A04, 0x1A0603)
    val ring = if (white) Color(0xFFA8915F) else caramel(dark, 0x5E160B, 0x6A1A0D)
    val face = Brush.radialGradient(listOf(hi, fill), center - Offset(0.24f * r, 0.36f * r), 1.56f * r)
    drawCircle(face, r, center)
    drawCircle(edge, r, center, style = Stroke(0.7f))
    drawCircle(ring, 0.66f * r, center, alpha = 0.85f, style = Stroke(1.1f))
    drawCircle(ring, 0.52f * r, center, alpha = 0.55f, style = Stroke(0.5f))

    val arc = Path().apply {
        val y = center.y - 0.35f * r
        moveTo(center.x - 0.55f * r, y)
        quadraticTo(center.x, center.y - 0.85f * r, center.x + 0.55f * r, y)
    }
    drawPath(arc, Color.White, alpha = if (white) 0.55f else 0.28f, style = Stroke(0.7f))

    if (count > 1) {
        val label = count.toString()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = (if (white) Color(0xFF2A1408) else Color(0xFFFFF3D6)).toArgb()
            typeface = Typeface.create("serif", Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            textSize = r * 1.2f
            textSize *= minOf(1f, 1.4f * r / measureText(label))
        }
        val baseline = center.y - (paint.ascent() + paint.descent()) / 2f
        drawIntoCanvas { it.nativeCanvas.drawText(label, center.x, baseline, paint) }
    }
}

private val diePips: List<List<Offset>> = run {
    val tl = Offset(0.28f, 0.28f)
    val tr = Offset(0.72f, 0.28f)
    val mid = Offset(0.5f, 0.5f)
    val bl = Offset(0.28f, 0.72f)
    val br = Offset(0.72f, 0.72f)
    listOf(
        emptyList(), listOf(mid), listOf(tl, br), listOf(tl, mid, br),
        listOf(tl, tr, bl, br), listOf(tl, tr, mid, bl, br),
        listOf(tl, tr, Offset(0.28f, 0.5f), Offset(0.72f, 0.5f), bl, br),
    )
}

private val fadedDiePaint = ComposePaint().apply {
    colorFilter = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })
    alpha = 0.4f
}

// The iOS die face is ivory for either player.
@Suppress("UNUSED_PARAMETER")
internal fun DrawScope.drawDie(center: Offset, value: Int, white: Boolean, faded: Boolean, glowing: Boolean) {
    if (faded) {
        val margin = DIE_SIDE / 2f + 10f
        val bounds = Rect(center - Offset(margin, margin), Size(2f * margin, 2f * margin))
        drawContext.canvas.withSaveLayer(bounds, fadedDiePaint) {
            drawDieFace(center, value, glowing)
        }
    } else {
        drawDieFace(center, value, glowing)
    }
}

private val dieShadowAlphas = floatArrayOf(0.02f, 0.03f, 0.05f, 0.07f, 0.11f, 0.15f)

private fun DrawScope.drawDieFace(center: Offset, value: Int, glowing: Boolean) {
    val origin = center - Offset(DIE_SIDE / 2f, DIE_SIDE / 2f)
    val faceSize = Size(DIE_SIDE, DIE_SIDE)
    val radius = DIE_SIDE * 0.107f
    val rim = Color(0xFF2A1408)
    // Layer low-opacity silhouettes for a soft shadow on hardware canvases.
    for ((i, alpha) in dieShadowAlphas.withIndex()) {
        val spread = (dieShadowAlphas.lastIndex - i).toFloat()
        val shadowSide = DIE_SIDE + 2f * spread
        drawRoundRect(
            Color.Black, origin + Offset(-spread, DIE_SIDE * 0.045f - spread),
            Size(shadowSide, shadowSide), CornerRadius(radius + spread), alpha = alpha,
        )
    }
    drawRoundRect(Color(0xFFF5EAD0), origin, faceSize, CornerRadius(radius))
    drawRoundRect(rim, origin, faceSize, CornerRadius(radius), style = Stroke(DIE_SIDE * 0.0214f))
    val inset = DIE_SIDE * 0.018f
    val insetSide = DIE_SIDE - 2f * inset
    drawRoundRect(
        Color.White, origin + Offset(inset, inset), Size(insetSide, insetSide),
        CornerRadius(DIE_SIDE * 0.092f), alpha = 0.7f, style = Stroke(DIE_SIDE * 0.009f),
    )
    if (glowing) {
        drawRoundRect(Color(0xFFF4B400), origin, faceSize, CornerRadius(radius), style = Stroke(5f))
    }
    for (pip in diePips.getOrNull(value).orEmpty()) {
        drawCircle(rim, DIE_SIDE * 0.07f, origin + pip * DIE_SIDE)
    }
}
