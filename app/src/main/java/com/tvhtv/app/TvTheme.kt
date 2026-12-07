package com.tvhtv.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp

/**
 * Restrained Enigma2 dark-slate translucent palette combined with subtle MD3 shapes.
 */
object TvColors {
    val WindowBg = Color(0xFF090C11)

    // Translucent floating OSD surfaces (no opaque walls, TV stays clearly visible)
    val Surface = Color(0xCC0F141D)
    val SurfaceDark = Color(0xD80B0F17)
    val SurfaceLight = Color(0xC4141B26)
    val SurfaceSolid = Color(0xF0121822)
    val SurfaceHeader = Color(0x45080B10)
    val SurfaceColumn = Color(0x52090D14)
    val FieldBg = Color(0xFF0C1018)

    // Enigma2 cool sky-blue accent & crisp focus states
    val Accent = Color(0xFF5FA8F5)
    val OnAccent = Color(0xFF0A1320)
    val FocusBg = Color(0xE62E6EC2)
    val FocusBorder = Color(0x998AC8FF)
    val ActiveBg = Color(0x2E5FA8F5)
    val PillBg = Color(0x22FFFFFF)

    // Crisp typography & hairline dividers
    val Text = Color(0xFFF2F5FA)
    val TextSub = Color(0xFFA8B4C6)
    val TextMuted = Color(0xFF6E7B90)
    val TextFocusSub = Color(0xFFDCEBFF)
    val Hairline = Color(0x1FFFFFFF)
    val Edge = Color(0x1AFFFFFF)
    val FieldStroke = Color(0x33FFFFFF)

    // Semantic accents
    val Track = Color(0x2EFFFFFF)
    val Fav = Color(0xFFE8BE5A)
    val Error = Color(0xFFF87171)
}

object TvShapes {
    val Panel = RoundedCornerShape(12.dp)
    val Row = RoundedCornerShape(8.dp)
    val Compact = RoundedCornerShape(6.dp)
    val Track = RoundedCornerShape(2.dp)
}

private val EnigmaColorScheme = darkColorScheme(
    primary = TvColors.Accent,
    onPrimary = TvColors.OnAccent,
    background = TvColors.WindowBg,
    onBackground = TvColors.Text,
    surface = TvColors.SurfaceSolid,
    onSurface = TvColors.Text,
    surfaceVariant = TvColors.SurfaceLight,
    onSurfaceVariant = TvColors.TextSub,
    outline = TvColors.Edge,
    error = TvColors.Error,
)

private val EnigmaShapes = Shapes(
    small = TvShapes.Compact,
    medium = TvShapes.Row,
    large = TvShapes.Panel,
)

@Suppress("DEPRECATION")
private val EnigmaTypography = Typography().let { base ->
    val clean = PlatformTextStyle(includeFontPadding = false)
    base.copy(
        bodyLarge = base.bodyLarge.merge(TextStyle(platformStyle = clean)),
        bodyMedium = base.bodyMedium.merge(TextStyle(platformStyle = clean)),
        bodySmall = base.bodySmall.merge(TextStyle(platformStyle = clean)),
        labelLarge = base.labelLarge.merge(TextStyle(platformStyle = clean)),
        labelMedium = base.labelMedium.merge(TextStyle(platformStyle = clean)),
        labelSmall = base.labelSmall.merge(TextStyle(platformStyle = clean)),
    )
}

private val STAR_POINTS = floatArrayOf(
    14.9f, 9.25f, 21f, 10.15f, 16.5f, 14.55f, 17.6f, 20.75f,
    12f, 17.75f, 6.4f, 20.75f, 7.5f, 14.55f, 3f, 10.15f, 9.1f, 9.25f,
)

@Composable
fun TvHTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = EnigmaColorScheme,
        shapes = EnigmaShapes,
        typography = EnigmaTypography,
        content = content,
    )
}

@Composable
fun TvGlyph(
    name: String,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    val path1 = remember { Path() }
    val path2 = remember { Path() }

    Canvas(modifier = modifier) {
        val side = minOf(size.width, size.height)
        val dx = (size.width - side) / 2f
        val dy = (size.height - side) / 2f
        val s = side / 24f
        val stroke = Stroke(width = 1.8f * s, cap = StrokeCap.Round, join = StrokeJoin.Round)

        fun pt(x: Float, y: Float) = Offset(dx + x * s, dy + y * s)

        when (name) {
            "list" -> {
                drawLine(tint, pt(8.5f, 6f), pt(19.5f, 6f), stroke.width, StrokeCap.Round)
                drawLine(tint, pt(8.5f, 12f), pt(19.5f, 12f), stroke.width, StrokeCap.Round)
                drawLine(tint, pt(8.5f, 18f), pt(19.5f, 18f), stroke.width, StrokeCap.Round)
                drawCircle(tint, 1.15f * s, pt(4.5f, 6f))
                drawCircle(tint, 1.15f * s, pt(4.5f, 12f))
                drawCircle(tint, 1.15f * s, pt(4.5f, 18f))
            }
            "guide" -> {
                drawRoundRect(tint, pt(3f, 4f), Size(18f * s, 16f * s), CornerRadius(2f * s), style = stroke)
                drawLine(tint, pt(3f, 9f), pt(21f, 9f), stroke.width, StrokeCap.Round)
                drawLine(tint, pt(9.5f, 9f), pt(9.5f, 20f), stroke.width, StrokeCap.Round)
                drawLine(tint, pt(9.5f, 14.5f), pt(21f, 14.5f), stroke.width, StrokeCap.Round)
            }
            "server" -> {
                drawRoundRect(tint, pt(3f, 4f), Size(18f * s, 6.5f * s), CornerRadius(2f * s), style = stroke)
                drawRoundRect(tint, pt(3f, 13.5f), Size(18f * s, 6.5f * s), CornerRadius(2f * s), style = stroke)
                drawCircle(tint, 1.1f * s, pt(7f, 7.25f))
                drawCircle(tint, 1.1f * s, pt(7f, 16.75f))
            }
            "star", "star-filled" -> {
                path1.reset()
                val start = pt(12f, 3.25f)
                path1.moveTo(start.x, start.y)
                var i = 0
                while (i < STAR_POINTS.size) {
                    val o = pt(STAR_POINTS[i], STAR_POINTS[i + 1])
                    path1.lineTo(o.x, o.y)
                    i += 2
                }
                path1.close()
                drawPath(path1, tint, style = if (name == "star-filled") Fill else stroke)
            }
            "ratio" -> {
                drawRoundRect(tint, pt(3f, 5f), Size(18f * s, 14f * s), CornerRadius(2f * s), style = stroke)
                path1.reset()
                val a1 = pt(7f, 11f); val b1 = pt(7f, 9f); val c1 = pt(9f, 9f)
                path1.moveTo(a1.x, a1.y); path1.lineTo(b1.x, b1.y); path1.lineTo(c1.x, c1.y)
                path2.reset()
                val a2 = pt(17f, 13f); val b2 = pt(17f, 15f); val c2 = pt(15f, 15f)
                path2.moveTo(a2.x, a2.y); path2.lineTo(b2.x, b2.y); path2.lineTo(c2.x, c2.y)
                drawPath(path1, tint, style = stroke)
                drawPath(path2, tint, style = stroke)
            }
            "audio" -> {
                drawLine(tint, pt(4f, 10f), pt(4f, 14f), stroke.width, StrokeCap.Round)
                drawLine(tint, pt(8f, 7f), pt(8f, 17f), stroke.width, StrokeCap.Round)
                drawLine(tint, pt(12f, 4.5f), pt(12f, 19.5f), stroke.width, StrokeCap.Round)
                drawLine(tint, pt(16f, 8f), pt(16f, 16f), stroke.width, StrokeCap.Round)
                drawLine(tint, pt(20f, 10.5f), pt(20f, 13.5f), stroke.width, StrokeCap.Round)
            }
            "subtitle" -> {
                drawRoundRect(tint, pt(3f, 5f), Size(18f * s, 14f * s), CornerRadius(2.2f * s), style = stroke)
                drawLine(tint, pt(6.5f, 12.5f), pt(13.5f, 12.5f), stroke.width, StrokeCap.Round)
                drawLine(tint, pt(16f, 12.5f), pt(17.5f, 12.5f), stroke.width, StrokeCap.Round)
                drawLine(tint, pt(6.5f, 15.8f), pt(10.5f, 15.8f), stroke.width, StrokeCap.Round)
                drawLine(tint, pt(13f, 15.8f), pt(17.5f, 15.8f), stroke.width, StrokeCap.Round)
            }
            "deinterlace" -> {
                drawLine(tint, pt(4f, 6f), pt(20f, 6f), stroke.width, StrokeCap.Round)
                drawLine(tint, pt(6f, 10f), pt(18f, 10f), stroke.width, StrokeCap.Round)
                drawLine(tint, pt(4f, 14f), pt(20f, 14f), stroke.width, StrokeCap.Round)
                drawLine(tint, pt(6f, 18f), pt(18f, 18f), stroke.width, StrokeCap.Round)
            }
            "hdr" -> {
                drawCircle(tint, 4.5f * s, pt(12f, 12f), style = stroke)
                drawLine(tint, pt(12f, 3f), pt(12f, 5.2f), stroke.width, StrokeCap.Round)
                drawLine(tint, pt(12f, 18.8f), pt(12f, 21f), stroke.width, StrokeCap.Round)
                drawLine(tint, pt(3f, 12f), pt(5.2f, 12f), stroke.width, StrokeCap.Round)
                drawLine(tint, pt(18.8f, 12f), pt(21f, 12f), stroke.width, StrokeCap.Round)
                drawLine(tint, pt(5.6f, 5.6f), pt(7.2f, 7.2f), stroke.width, StrokeCap.Round)
                drawLine(tint, pt(16.8f, 16.8f), pt(18.4f, 18.4f), stroke.width, StrokeCap.Round)
                drawLine(tint, pt(18.4f, 5.6f), pt(16.8f, 7.2f), stroke.width, StrokeCap.Round)
                drawLine(tint, pt(7.2f, 16.8f), pt(5.6f, 18.4f), stroke.width, StrokeCap.Round)
            }
            "decoder" -> {
                drawRoundRect(tint, pt(6.5f, 6.5f), Size(11f * s, 11f * s), CornerRadius(2f * s), style = stroke)
                drawRoundRect(tint, pt(10f, 10f), Size(4f * s, 4f * s), CornerRadius(0.8f * s), style = Fill)
                drawLine(tint, pt(9.5f, 3.2f), pt(9.5f, 6.5f), stroke.width, StrokeCap.Round)
                drawLine(tint, pt(14.5f, 3.2f), pt(14.5f, 6.5f), stroke.width, StrokeCap.Round)
                drawLine(tint, pt(9.5f, 17.5f), pt(9.5f, 20.8f), stroke.width, StrokeCap.Round)
                drawLine(tint, pt(14.5f, 17.5f), pt(14.5f, 20.8f), stroke.width, StrokeCap.Round)
                drawLine(tint, pt(3.2f, 9.5f), pt(6.5f, 9.5f), stroke.width, StrokeCap.Round)
                drawLine(tint, pt(3.2f, 14.5f), pt(6.5f, 14.5f), stroke.width, StrokeCap.Round)
                drawLine(tint, pt(17.5f, 9.5f), pt(20.8f, 9.5f), stroke.width, StrokeCap.Round)
                drawLine(tint, pt(17.5f, 14.5f), pt(20.8f, 14.5f), stroke.width, StrokeCap.Round)
            }
            "bell" -> {
                path1.reset()
                val b0 = pt(6f, 16.5f)
                path1.moveTo(b0.x, b0.y)
                path1.lineTo(pt(6f, 10.5f).x, pt(6f, 10.5f).y)
                path1.cubicTo(
                    pt(6f, 6.5f).x, pt(6f, 6.5f).y,
                    pt(8.5f, 4.5f).x, pt(8.5f, 4.5f).y,
                    pt(12f, 4.5f).x, pt(12f, 4.5f).y,
                )
                path1.cubicTo(
                    pt(15.5f, 4.5f).x, pt(15.5f, 4.5f).y,
                    pt(18f, 6.5f).x, pt(18f, 6.5f).y,
                    pt(18f, 10.5f).x, pt(18f, 10.5f).y,
                )
                path1.lineTo(pt(18f, 16.5f).x, pt(18f, 16.5f).y)
                drawPath(path1, tint, style = stroke)
                drawLine(tint, pt(4.2f, 16.5f), pt(19.8f, 16.5f), stroke.width, StrokeCap.Round)
                drawLine(tint, pt(10.2f, 19.6f), pt(13.8f, 19.6f), stroke.width, StrokeCap.Round)
            }
            "record" -> {
                drawCircle(tint, 8f * s, pt(12f, 12f), style = stroke)
                drawCircle(tint, 4f * s, pt(12f, 12f), style = Fill)
            }
            "dvr" -> {
                drawRoundRect(tint, pt(3f, 5.5f), Size(18f * s, 13f * s), CornerRadius(2.2f * s), style = stroke)
                drawCircle(tint, 2.6f * s, pt(8.5f, 12f), style = stroke)
                drawCircle(tint, 2.6f * s, pt(15.5f, 12f), style = stroke)
                drawLine(tint, pt(8.5f, 14.6f), pt(15.5f, 14.6f), stroke.width, StrokeCap.Round)
            }
            "recall" -> {
                path1.reset()
                val r1 = pt(9f, 6f); val r2 = pt(5f, 9.8f); val r3 = pt(9f, 13.6f)
                path1.moveTo(r1.x, r1.y); path1.lineTo(r2.x, r2.y); path1.lineTo(r3.x, r3.y)
                drawPath(path1, tint, style = stroke)
                drawLine(tint, pt(5.5f, 9.8f), pt(15f, 9.8f), stroke.width, StrokeCap.Round)
                drawArc(
                    color = tint,
                    startAngle = -90f,
                    sweepAngle = 180f,
                    useCenter = false,
                    topLeft = pt(11f, 9.8f),
                    size = Size(8f * s, 8.2f * s),
                    style = stroke,
                )
                drawLine(tint, pt(10.5f, 18f), pt(15f, 18f), stroke.width, StrokeCap.Round)
            }
            "dial" -> {
                val xs = floatArrayOf(6.5f, 12f, 17.5f)
                val ys = floatArrayOf(6.5f, 12f, 17.5f)
                for (yy in ys) {
                    for (xx in xs) {
                        drawCircle(tint, 1.35f * s, pt(xx, yy), style = Fill)
                    }
                }
            }
            "info" -> {
                drawCircle(tint, 8.5f * s, pt(12f, 12f), style = stroke)
                drawCircle(tint, 1.15f * s, pt(12f, 8.1f), style = Fill)
                drawLine(tint, pt(12f, 11.4f), pt(12f, 16.2f), stroke.width, StrokeCap.Round)
            }
            "arrow-left" -> {
                drawLine(tint, pt(19f, 12f), pt(5.5f, 12f), stroke.width, StrokeCap.Round)
                path1.reset()
                val a1 = pt(10.5f, 7f); val a2 = pt(5.2f, 12f); val a3 = pt(10.5f, 17f)
                path1.moveTo(a1.x, a1.y); path1.lineTo(a2.x, a2.y); path1.lineTo(a3.x, a3.y)
                drawPath(path1, tint, style = stroke)
            }
            "play" -> {
                path1.reset()
                val p1 = pt(7.5f, 5.2f); val p2 = pt(18.5f, 12f); val p3 = pt(7.5f, 18.8f)
                path1.moveTo(p1.x, p1.y); path1.lineTo(p2.x, p2.y); path1.lineTo(p3.x, p3.y)
                path1.close()
                drawPath(path1, tint, style = Fill)
            }
            "pause" -> {
                drawLine(tint, pt(8.5f, 5.5f), pt(8.5f, 18.5f), 2.6f * s, StrokeCap.Round)
                drawLine(tint, pt(15.5f, 5.5f), pt(15.5f, 18.5f), 2.6f * s, StrokeCap.Round)
            }
            "swap" -> {
                drawLine(tint, pt(8f, 5f), pt(8f, 19f), stroke.width, StrokeCap.Round)
                path1.reset()
                val u1 = pt(5f, 8.2f); val u2 = pt(8f, 5f); val u3 = pt(11f, 8.2f)
                path1.moveTo(u1.x, u1.y); path1.lineTo(u2.x, u2.y); path1.lineTo(u3.x, u3.y)
                drawPath(path1, tint, style = stroke)
                drawLine(tint, pt(16f, 5f), pt(16f, 19f), stroke.width, StrokeCap.Round)
                path2.reset()
                val d1 = pt(13f, 15.8f); val d2 = pt(16f, 19f); val d3 = pt(19f, 15.8f)
                path2.moveTo(d1.x, d1.y); path2.lineTo(d2.x, d2.y); path2.lineTo(d3.x, d3.y)
                drawPath(path2, tint, style = stroke)
            }
            "update" -> {
                drawLine(tint, pt(12f, 4.5f), pt(12f, 15f), stroke.width, StrokeCap.Round)
                path1.reset()
                val a1 = pt(8f, 11.2f); val a2 = pt(12f, 15.2f); val a3 = pt(16f, 11.2f)
                path1.moveTo(a1.x, a1.y); path1.lineTo(a2.x, a2.y); path1.lineTo(a3.x, a3.y)
                drawPath(path1, tint, style = stroke)
                path2.reset()
                val t1 = pt(5f, 16.5f); val t2 = pt(5f, 19.5f); val t3 = pt(19f, 19.5f); val t4 = pt(19f, 16.5f)
                path2.moveTo(t1.x, t1.y); path2.lineTo(t2.x, t2.y); path2.lineTo(t3.x, t3.y); path2.lineTo(t4.x, t4.y)
                drawPath(path2, tint, style = stroke)
            }
            "alert" -> {
                drawCircle(tint, 8.5f * s, pt(12f, 12f), style = stroke)
                drawLine(tint, pt(12f, 7.5f), pt(12f, 13f), stroke.width, StrokeCap.Round)
                drawCircle(tint, 1.15f * s, pt(12f, 16.4f), style = Fill)
            }
            "logo" -> {
                drawRoundRect(tint, pt(3f, 5f), Size(18f * s, 14f * s), CornerRadius(2.4f * s), style = stroke)
                drawCircle(tint, 1.55f * s, pt(8.5f, 9.8f), style = Fill)
                path1.reset()
                val p1 = pt(5.5f, 16.5f); val p2 = pt(10.2f, 12f); val p3 = pt(13.2f, 14.8f); val p4 = pt(15.6f, 11.6f); val p5 = pt(18.5f, 16.5f)
                path1.moveTo(p1.x, p1.y); path1.lineTo(p2.x, p2.y); path1.lineTo(p3.x, p3.y); path1.lineTo(p4.x, p4.y); path1.lineTo(p5.x, p5.y)
                drawPath(path1, tint, style = stroke)
            }
            "remote" -> {
                drawRoundRect(tint, pt(7f, 2.8f), Size(10f * s, 18.4f * s), CornerRadius(3f * s), style = stroke)
                drawCircle(tint, 1.15f * s, pt(12f, 6.2f), style = Fill)
                drawCircle(tint, 2.3f * s, pt(12f, 11.5f), style = stroke)
                drawLine(tint, pt(10f, 16.2f), pt(14f, 16.2f), stroke.width, StrokeCap.Round)
                drawLine(tint, pt(10f, 18.6f), pt(14f, 18.6f), stroke.width, StrokeCap.Round)
            }
            "sync" -> {
                drawArc(
                    color = tint,
                    startAngle = 38f,
                    sweepAngle = 284f,
                    useCenter = false,
                    topLeft = pt(4.8f, 4.8f),
                    size = Size(14.4f * s, 14.4f * s),
                    style = stroke,
                )
                path1.reset()
                val a = pt(17.9f, 4.1f); val b = pt(17.7f, 7.6f); val c = pt(14.3f, 7.3f)
                path1.moveTo(a.x, a.y); path1.lineTo(b.x, b.y); path1.lineTo(c.x, c.y)
                drawPath(path1, tint, style = stroke)
            }
            "live" -> {
                drawLine(tint, pt(4.5f, 9.5f), pt(4.5f, 15.5f), stroke.width, StrokeCap.Round)
                drawLine(tint, pt(9.5f, 5.5f), pt(9.5f, 18.5f), stroke.width, StrokeCap.Round)
                drawLine(tint, pt(14.5f, 8f), pt(14.5f, 16.5f), stroke.width, StrokeCap.Round)
                drawLine(tint, pt(19.5f, 10.5f), pt(19.5f, 14.5f), stroke.width, StrokeCap.Round)
            }
            else -> {
                drawLine(tint, pt(4f, 6f), pt(20f, 6f), stroke.width, StrokeCap.Round)
                drawLine(tint, pt(4f, 12f), pt(20f, 12f), stroke.width, StrokeCap.Round)
                drawLine(tint, pt(4f, 18f), pt(20f, 18f), stroke.width, StrokeCap.Round)
            }
        }
    }
}
