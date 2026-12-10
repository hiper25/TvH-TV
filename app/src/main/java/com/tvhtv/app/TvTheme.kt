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
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.TextUnit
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
    val FocusBorder = Color(0xB393CEFF)
    val ActiveBg = Color(0x2E5FA8F5)
    val PillBg = Color(0x1EFFFFFF)
    val PillBorder = Color(0x28FFFFFF)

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
    val Panel = RoundedCornerShape(18.dp)
    val Row = RoundedCornerShape(12.dp)
    val Compact = RoundedCornerShape(10.dp)
    val Badge = RoundedCornerShape(999.dp)
    val Pill = RoundedCornerShape(999.dp)
    val Track = RoundedCornerShape(999.dp)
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
    // Reset Material3's 24.sp default lineHeight & disable font padding so CJK + Latin + Icons
    // are dead-center vertically inside every pill, badge, button, and menu row.
    val clean = TextStyle(
        platformStyle = PlatformTextStyle(includeFontPadding = false),
        lineHeight = TextUnit.Unspecified,
        lineHeightStyle = LineHeightStyle(
            alignment = LineHeightStyle.Alignment.Center,
            trim = LineHeightStyle.Trim.Both,
        ),
    )
    fun TextStyle.cleaned(): TextStyle = copy(
        lineHeight = TextUnit.Unspecified,
        platformStyle = clean.platformStyle,
        lineHeightStyle = clean.lineHeightStyle,
    )
    base.copy(
        displayLarge = base.displayLarge.cleaned(),
        displayMedium = base.displayMedium.cleaned(),
        displaySmall = base.displaySmall.cleaned(),
        headlineLarge = base.headlineLarge.cleaned(),
        headlineMedium = base.headlineMedium.cleaned(),
        headlineSmall = base.headlineSmall.cleaned(),
        titleLarge = base.titleLarge.cleaned(),
        titleMedium = base.titleMedium.cleaned(),
        titleSmall = base.titleSmall.cleaned(),
        bodyLarge = base.bodyLarge.cleaned(),
        bodyMedium = base.bodyMedium.cleaned(),
        bodySmall = base.bodySmall.cleaned(),
        labelLarge = base.labelLarge.cleaned(),
        labelMedium = base.labelMedium.cleaned(),
        labelSmall = base.labelSmall.cleaned(),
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
                drawRoundRect(tint, pt(3.2f, 4.2f), Size(17.6f * s, 15.6f * s), CornerRadius(2.6f * s), style = stroke)
                drawLine(tint, pt(4f, 9.2f), pt(20f, 9.2f), 1.55f * s, StrokeCap.Round)
                drawLine(tint, pt(9.5f, 9.4f), pt(9.5f, 19.2f), 1.55f * s, StrokeCap.Round)
                drawLine(tint, pt(9.8f, 14.4f), pt(20f, 14.4f), 1.55f * s, StrokeCap.Round)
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
                drawRoundRect(tint, pt(3.2f, 5f), Size(17.6f * s, 14f * s), CornerRadius(2.4f * s), style = stroke)
                drawLine(tint, pt(6.5f, 11.8f), pt(13.2f, 11.8f), 1.55f * s, StrokeCap.Round)
                drawLine(tint, pt(15.6f, 11.8f), pt(17.5f, 11.8f), 1.55f * s, StrokeCap.Round)
                drawLine(tint, pt(6.5f, 15.2f), pt(10.4f, 15.2f), 1.55f * s, StrokeCap.Round)
                drawLine(tint, pt(12.8f, 15.2f), pt(17.5f, 15.2f), 1.55f * s, StrokeCap.Round)
            }
            "deinterlace" -> {
                // Clean progressive frame box with crisp scanline bars
                drawRoundRect(tint, pt(3.2f, 5f), Size(17.6f * s, 14f * s), CornerRadius(2.4f * s), style = stroke)
                drawLine(tint, pt(6.5f, 9.2f), pt(17.5f, 9.2f), 1.5f * s, StrokeCap.Round)
                drawLine(tint, pt(6.5f, 12f), pt(17.5f, 12f), 1.5f * s, StrokeCap.Round)
                drawLine(tint, pt(6.5f, 14.8f), pt(14.2f, 14.8f), 1.5f * s, StrokeCap.Round)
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
            "sharpen" -> {
                // Crisp 4-point clarity diamond / sparkle
                path1.reset()
                path1.moveTo(pt(12f, 3.4f).x, pt(12f, 3.4f).y)
                path1.quadraticTo(pt(12.8f, 11.2f).x, pt(12.8f, 11.2f).y, pt(20.6f, 12f).x, pt(20.6f, 12f).y)
                path1.quadraticTo(pt(12.8f, 12.8f).x, pt(12.8f, 12.8f).y, pt(12f, 20.6f).x, pt(12f, 20.6f).y)
                path1.quadraticTo(pt(11.2f, 12.8f).x, pt(11.2f, 12.8f).y, pt(3.4f, 12f).x, pt(3.4f, 12f).y)
                path1.quadraticTo(pt(11.2f, 11.2f).x, pt(11.2f, 11.2f).y, pt(12f, 3.4f).x, pt(12f, 3.4f).y)
                path1.close()
                drawPath(path1, tint, style = stroke)
                drawCircle(tint, 1.3f * s, pt(12f, 12f), style = Fill)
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
                path1.moveTo(pt(4.5f, 16.5f).x, pt(4.5f, 16.5f).y)
                path1.lineTo(pt(6f, 14.5f).x, pt(6f, 14.5f).y)
                path1.lineTo(pt(6f, 10.5f).x, pt(6f, 10.5f).y)
                path1.cubicTo(
                    pt(6f, 6.6f).x, pt(6f, 6.6f).y,
                    pt(8.6f, 4.4f).x, pt(8.6f, 4.4f).y,
                    pt(12f, 4.4f).x, pt(12f, 4.4f).y,
                )
                path1.cubicTo(
                    pt(15.4f, 4.4f).x, pt(15.4f, 4.4f).y,
                    pt(18f, 6.6f).x, pt(18f, 6.6f).y,
                    pt(18f, 10.5f).x, pt(18f, 10.5f).y,
                )
                path1.lineTo(pt(18f, 14.5f).x, pt(18f, 14.5f).y)
                path1.lineTo(pt(19.5f, 16.5f).x, pt(19.5f, 16.5f).y)
                path1.close()
                drawPath(path1, tint, style = stroke)
                drawArc(
                    color = tint,
                    startAngle = 15f,
                    sweepAngle = 150f,
                    useCenter = false,
                    topLeft = pt(9.6f, 16.4f),
                    size = Size(4.8f * s, 3.6f * s),
                    style = stroke,
                )
            }
            "record" -> {
                drawCircle(tint, 8f * s, pt(12f, 12f), style = stroke)
                drawCircle(tint, 4f * s, pt(12f, 12f), style = Fill)
            }
            "dvr" -> {
                // Sleek modern video playback library frame with centered play glyph
                drawRoundRect(tint, pt(3f, 4.8f), Size(18f * s, 14.4f * s), CornerRadius(2.8f * s), style = stroke)
                path1.reset()
                val p1 = pt(10.2f, 8.8f); val p2 = pt(15.6f, 12f); val p3 = pt(10.2f, 15.2f)
                path1.moveTo(p1.x, p1.y); path1.lineTo(p2.x, p2.y); path1.lineTo(p3.x, p3.y)
                path1.close()
                drawPath(path1, tint, style = Fill)
            }
            "storage" -> {
                // Clean local drive / storage box with status LED
                drawRoundRect(tint, pt(3.2f, 4.8f), Size(17.6f * s, 14.4f * s), CornerRadius(2.6f * s), style = stroke)
                drawLine(tint, pt(4f, 13.4f), pt(20f, 13.4f), 1.6f * s, StrokeCap.Round)
                drawCircle(tint, 1.1f * s, pt(7f, 16.3f), style = Fill)
                drawLine(tint, pt(10.8f, 16.3f), pt(17f, 16.3f), 1.5f * s, StrokeCap.Round)
            }
            "cloud" -> {
                // Clean remote server / cloud outline
                path1.reset()
                path1.moveTo(pt(7.2f, 17.5f).x, pt(7.2f, 17.5f).y)
                path1.lineTo(pt(17.2f, 17.5f).x, pt(17.2f, 17.5f).y)
                path1.cubicTo(
                    pt(19.8f, 17.5f).x, pt(19.8f, 17.5f).y,
                    pt(20.8f, 15.6f).x, pt(20.8f, 15.6f).y,
                    pt(20.2f, 13.5f).x, pt(20.2f, 13.5f).y,
                )
                path1.cubicTo(
                    pt(19.7f, 11.7f).x, pt(19.7f, 11.7f).y,
                    pt(18.1f, 10.9f).x, pt(18.1f, 10.9f).y,
                    pt(16.7f, 10.9f).x, pt(16.7f, 10.9f).y,
                )
                path1.cubicTo(
                    pt(16.2f, 7.6f).x, pt(16.2f, 7.6f).y,
                    pt(13.6f, 6.2f).x, pt(13.6f, 6.2f).y,
                    pt(11f, 6.8f).x, pt(11f, 6.8f).y,
                )
                path1.cubicTo(
                    pt(8.6f, 7.3f).x, pt(8.6f, 7.3f).y,
                    pt(7.4f, 9.3f).x, pt(7.4f, 9.3f).y,
                    pt(7.4f, 11.2f).x, pt(7.4f, 11.2f).y,
                )
                path1.cubicTo(
                    pt(4.8f, 11.4f).x, pt(4.8f, 11.4f).y,
                    pt(3.6f, 13.2f).x, pt(3.6f, 13.2f).y,
                    pt(4.2f, 15.2f).x, pt(4.2f, 15.2f).y,
                )
                path1.cubicTo(
                    pt(4.7f, 16.7f).x, pt(4.7f, 16.7f).y,
                    pt(5.8f, 17.5f).x, pt(5.8f, 17.5f).y,
                    pt(7.2f, 17.5f).x, pt(7.2f, 17.5f).y,
                )
                path1.close()
                drawPath(path1, tint, style = stroke)
            }
            "chevron-left" -> {
                path1.reset()
                val c1 = pt(14.5f, 6.5f); val c2 = pt(9f, 12f); val c3 = pt(14.5f, 17.5f)
                path1.moveTo(c1.x, c1.y); path1.lineTo(c2.x, c2.y); path1.lineTo(c3.x, c3.y)
                drawPath(path1, tint, style = stroke)
            }
            "chevron-right" -> {
                path1.reset()
                val c1 = pt(9.5f, 6.5f); val c2 = pt(15f, 12f); val c3 = pt(9.5f, 17.5f)
                path1.moveTo(c1.x, c1.y); path1.lineTo(c2.x, c2.y); path1.lineTo(c3.x, c3.y)
                drawPath(path1, tint, style = stroke)
            }
            "fast-forward" -> {
                path1.reset()
                val a1 = pt(4.5f, 7.2f); val a2 = pt(11.2f, 12f); val a3 = pt(4.5f, 16.8f)
                path1.moveTo(a1.x, a1.y); path1.lineTo(a2.x, a2.y); path1.lineTo(a3.x, a3.y); path1.close()
                path2.reset()
                val b1 = pt(12.2f, 7.2f); val b2 = pt(19f, 12f); val b3 = pt(12.2f, 16.8f)
                path2.moveTo(b1.x, b1.y); path2.lineTo(b2.x, b2.y); path2.lineTo(b3.x, b3.y); path2.close()
                drawPath(path1, tint, style = Fill)
                drawPath(path2, tint, style = Fill)
            }
            "rewind" -> {
                path1.reset()
                val a1 = pt(19.5f, 7.2f); val a2 = pt(12.8f, 12f); val a3 = pt(19.5f, 16.8f)
                path1.moveTo(a1.x, a1.y); path1.lineTo(a2.x, a2.y); path1.lineTo(a3.x, a3.y); path1.close()
                path2.reset()
                val b1 = pt(11.8f, 7.2f); val b2 = pt(5f, 12f); val b3 = pt(11.8f, 16.8f)
                path2.moveTo(b1.x, b1.y); path2.lineTo(b2.x, b2.y); path2.lineTo(b3.x, b3.y); path2.close()
                drawPath(path1, tint, style = Fill)
                drawPath(path2, tint, style = Fill)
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
                // Optically centered play triangle
                path1.reset()
                val p1 = pt(8.2f, 5.6f); val p2 = pt(18.6f, 12f); val p3 = pt(8.2f, 18.4f)
                path1.moveTo(p1.x, p1.y); path1.lineTo(p2.x, p2.y); path1.lineTo(p3.x, p3.y)
                path1.close()
                drawPath(path1, tint, style = Fill)
            }
            "pause" -> {
                drawRoundRect(tint, pt(6.8f, 5.5f), Size(3.4f * s, 13f * s), CornerRadius(1.2f * s), style = Fill)
                drawRoundRect(tint, pt(13.8f, 5.5f), Size(3.4f * s, 13f * s), CornerRadius(1.2f * s), style = Fill)
            }
            "swap" -> {
                drawLine(tint, pt(8.2f, 5.8f), pt(8.2f, 18.2f), stroke.width, StrokeCap.Round)
                path1.reset()
                val u1 = pt(5.4f, 8.6f); val u2 = pt(8.2f, 5.8f); val u3 = pt(11f, 8.6f)
                path1.moveTo(u1.x, u1.y); path1.lineTo(u2.x, u2.y); path1.lineTo(u3.x, u3.y)
                drawPath(path1, tint, style = stroke)
                drawLine(tint, pt(15.8f, 5.8f), pt(15.8f, 18.2f), stroke.width, StrokeCap.Round)
                path2.reset()
                val d1 = pt(13f, 15.4f); val d2 = pt(15.8f, 18.2f); val d3 = pt(18.6f, 15.4f)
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
                // Clean rounded image frame with sun + smooth rolling horizon
                drawRoundRect(tint, pt(3.2f, 5f), Size(17.6f * s, 14f * s), CornerRadius(2.8f * s), style = stroke)
                drawCircle(tint, 1.5f * s, pt(8.2f, 9.4f), style = Fill)
                path1.reset()
                path1.moveTo(pt(4.4f, 16.6f).x, pt(4.4f, 16.6f).y)
                path1.cubicTo(
                    pt(8f, 12.2f).x, pt(8f, 12.2f).y,
                    pt(10.5f, 12.2f).x, pt(10.5f, 12.2f).y,
                    pt(13.2f, 15.2f).x, pt(13.2f, 15.2f).y,
                )
                path1.cubicTo(
                    pt(15f, 12.8f).x, pt(15f, 12.8f).y,
                    pt(17.2f, 12.8f).x, pt(17.2f, 12.8f).y,
                    pt(19.6f, 16.6f).x, pt(19.6f, 16.6f).y,
                )
                drawPath(path1, tint, style = stroke)
            }
            "remote" -> {
                // Minimalist modern TV remote silhouette
                drawRoundRect(tint, pt(7.2f, 3f), Size(9.6f * s, 18f * s), CornerRadius(3.4f * s), style = stroke)
                drawCircle(tint, 1.05f * s, pt(10.2f, 6.2f), style = Fill)
                drawCircle(tint, 2.4f * s, pt(12f, 11.4f), style = stroke)
                drawCircle(tint, 0.85f * s, pt(12f, 11.4f), style = Fill)
                drawLine(tint, pt(9.8f, 16.8f), pt(14.2f, 16.8f), 1.6f * s, StrokeCap.Round)
            }
            "sync" -> {
                drawArc(
                    color = tint,
                    startAngle = 45f,
                    sweepAngle = 275f,
                    useCenter = false,
                    topLeft = pt(4.8f, 4.8f),
                    size = Size(14.4f * s, 14.4f * s),
                    style = stroke,
                )
                path1.reset()
                val a = pt(18f, 4.2f); val b = pt(17.6f, 7.5f); val c = pt(14.3f, 7.1f)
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
