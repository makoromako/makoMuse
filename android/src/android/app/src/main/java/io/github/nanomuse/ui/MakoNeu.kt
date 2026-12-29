package io.github.nanomuse.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.openminis.app.ui.theme.ChatColors
import com.openminis.app.ui.theme.ChatPalette
import io.github.nanomuse.MakoMuse

/**
 * makoMuse: the soft, neumorphic look of the light theme (the dark theme keeps its own). One grey
 * for the page and everything on it; a part stands out by its shadows, a light one up and to the
 * left and a darker one down and to the right ([raised]), or sits in the page with them inside
 * its edge ([inset]). Cards that draw no shadows of their own get [card], a shade lighter, so
 * they still read as cards.
 */
object MakoNeu {
    /** The page and every raised or inset part. */
    val base = Color(0xFFECEEF1)

    /** Cards and sheets that carry no shadows of their own. */
    val card = Color(0xFFF4F5F7)

    /** A selected row, a pressed segment. */
    val fill = Color(0xFFE3E6EA)

    val hairline = Color(0xFFDCE0E5)
    val ink = Color(0xFF2C2F33)
    val softInk = Color(0xFF6A7079)

    /** The shadow that lifts a part: down and to the right. */
    val shade = Color(0xFFC3C9D2)

    /** The light from up and to the left. */
    val light = Color(0xFFFFFFFF)

    /** True when the soft look applies: the switch on and the light theme showing. */
    val on: Boolean
        @Composable @ReadOnlyComposable get() = MakoMuse.NEUMORPHIC && !ChatColors.isDark

    /** The light Material scheme in the soft greys; the dark one unchanged. */
    fun scheme(s: ColorScheme, dark: Boolean): ColorScheme = if (!MakoMuse.NEUMORPHIC || dark) s else s.copy(
        background = base,
        surface = base,
        surfaceVariant = card,
        onSurface = ink,
        onBackground = ink,
        surfaceContainerLowest = base,
        surfaceContainerLow = card,
        surfaceContainer = card,
        surfaceContainerHigh = card,
        surfaceContainerHighest = card,
        outline = Color(0xFFB9C0C9),
        outlineVariant = hairline,
    )

    /**
     * The light chat palette in the soft greys: the page, the composer and both bubbles share the
     * grey (the user's bubble stands out by its shadows, its words dark). Bubble colours chosen
     * under Settings → Appearance still win, as they are applied after this.
     */
    fun palette(p: ChatPalette): ChatPalette = if (!MakoMuse.NEUMORPHIC || p.isDark) p else p.copy(
        background = base,
        secondaryBg = fill,
        inputBg = base,
        inputIconBg = base,
        inputBorder = Color.Transparent,
        primaryText = ink,
        userBubble = base,
        onUserBubble = ink,
        assistantBubble = base,
        toolBg = card,
        toolCapsuleBg = card,
        inlineCodeBg = fill,
        sendButton = ink,
        sheetHeaderBg = base,
    )
}

/**
 * Raised: filled with [color], lit from up and to the left, shadowed down and to the right.
 * Draws behind the content, outside the bounds too, so leave the part room for its shadow.
 */
fun Modifier.neuRaised(
    shape: Shape,
    color: Color = MakoNeu.base,
    distance: Dp = 5.dp,
    blur: Dp = 10.dp,
): Modifier = drawBehind {
    val outline = shape.createOutline(size, layoutDirection, this)
    val path = Path().apply { addOutline(outline) }.asAndroidPath()
    val d = distance.toPx()
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { this.color = color.toArgb() }
    drawIntoCanvas { canvas ->
        paint.setShadowLayer(blur.toPx(), d, d, MakoNeu.shade.toArgb())
        canvas.nativeCanvas.drawPath(path, paint)
        paint.setShadowLayer(blur.toPx(), -d, -d, MakoNeu.light.toArgb())
        canvas.nativeCanvas.drawPath(path, paint)
    }
}

/**
 * Inset: filled with [color] and pressed into the page, the shadow inside the top and left
 * edges and the light inside the bottom and right ones.
 */
fun Modifier.neuInset(
    shape: Shape,
    color: Color = MakoNeu.base,
    distance: Dp = 3.dp,
    blur: Dp = 6.dp,
): Modifier = drawBehind {
    val outline = shape.createOutline(size, layoutDirection, this)
    val inside = Path().apply { addOutline(outline) }
    drawPath(inside, color)
    // a frame around the shape, clipped away: only its shadows fall inside the edge
    val frame = Path().apply {
        fillType = PathFillType.EvenOdd
        addRect(Rect(-size.width, -size.height, size.width * 2, size.height * 2))
        addOutline(outline)
    }.asAndroidPath()
    val d = distance.toPx()
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { this.color = color.toArgb() }
    clipPath(inside) {
        drawIntoCanvas { canvas ->
            paint.setShadowLayer(blur.toPx(), d, d, MakoNeu.shade.toArgb())
            canvas.nativeCanvas.drawPath(frame, paint)
            paint.setShadowLayer(blur.toPx(), -d, -d, MakoNeu.light.toArgb())
            canvas.nativeCanvas.drawPath(frame, paint)
        }
    }
}
