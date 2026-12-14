package io.github.xchacha20_poly1305.libghostty.compose

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.magnifier
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import io.github.xchacha20_poly1305.libghostty.GhosttyAndroidClipboard
import io.github.xchacha20_poly1305.libghostty.GhosttyClipboard
import kotlin.math.abs
import kotlin.math.ceil

internal actual fun GlyphPainter(
    fontFamily: FontFamily,
    fontSizePx: Float,
    resolver: FontFamily.Resolver,
): GlyphPainter {
    val typeface = resolver.resolve(fontFamily, FontWeight.Normal, FontStyle.Normal).value as? Typeface
        ?: Typeface.MONOSPACE
    return AndroidGlyphPainter(typeface, fontSizePx)
}

private const val ASCII_SPACE = 0x20
private const val ASCII_PRINTABLE_END = 0x7E
private const val ASCII_WIDTH_EPSILON = 0.01f

private class AndroidGlyphPainter(typeface: Typeface, sizePx: Float) : GlyphPainter {
    private val regular = paint(typeface, sizePx)
    private val bold = paint(Typeface.create(typeface, Typeface.BOLD), sizePx)
    private val italic = paint(Typeface.create(typeface, Typeface.ITALIC), sizePx)
    private val boldItalic = paint(Typeface.create(typeface, Typeface.BOLD_ITALIC), sizePx)

    override val cellWidth: Float = regular.measureText("M")
    override val cellHeight: Int = ceil(regular.fontMetrics.descent - regular.fontMetrics.ascent).toInt()
    override val baseline: Float = -regular.fontMetrics.ascent

    private val regularUniformAscii = isUniformAscii(regular)
    private val boldUniformAscii = isUniformAscii(bold)
    private val italicUniformAscii = isUniformAscii(italic)
    private val boldItalicUniformAscii = isUniformAscii(boldItalic)
    private var runBuffer = CharArray(0)

    override fun measure(text: String): Float = regular.measureText(text)

    override fun draw(
        canvas: Canvas,
        text: CharArray,
        offset: Int,
        length: Int,
        x: Float,
        baselineY: Float,
        color: Int,
        bold: Boolean,
        italic: Boolean,
    ) {
        val paint = styledPaint(bold, italic)
        paint.color = color
        canvas.nativeCanvas.drawText(text, offset, length, x, baselineY, paint)
    }

    override fun drawAsciiRun(
        canvas: Canvas,
        chars: CharArray,
        columns: IntArray,
        count: Int,
        cellWidth: Float,
        baselineY: Float,
        color: Int,
        bold: Boolean,
        italic: Boolean,
    ) {
        if (count <= 0) return
        val paint = styledPaint(bold, italic)
        paint.color = color
        val uniform = when {
            bold && italic -> boldItalicUniformAscii
            bold -> boldUniformAscii
            italic -> italicUniformAscii
            else -> regularUniformAscii
        } && abs(cellWidth - this.cellWidth) <= ASCII_WIDTH_EPSILON
        if (!uniform) {
            for (i in 0 until count) {
                canvas.nativeCanvas.drawText(chars, i, 1, columns[i] * cellWidth, baselineY, paint)
            }
            return
        }
        val startCol = columns[0]
        val endCol = columns[count - 1]
        val span = endCol - startCol + 1
        if (runBuffer.size < span) {
            runBuffer = CharArray(span)
        }
        var writePos = 0
        for (i in 0 until count) {
            val targetPos = columns[i] - startCol
            while (writePos < targetPos) {
                runBuffer[writePos++] = ' '
            }
            runBuffer[writePos++] = chars[i]
        }
        canvas.nativeCanvas.drawText(runBuffer, 0, span, startCol * cellWidth, baselineY, paint)
    }

    private fun styledPaint(bold: Boolean, italic: Boolean): Paint = when {
        bold && italic -> boldItalic
        bold -> this.bold
        italic -> this.italic
        else -> regular
    }

    private fun isUniformAscii(paint: Paint): Boolean {
        if (cellWidth <= 0f) return false
        val sample = CharArray(ASCII_PRINTABLE_END - ASCII_SPACE + 1) { (ASCII_SPACE + it).toChar() }
        val widths = FloatArray(sample.size)
        if (paint.getTextWidths(sample, 0, sample.size, widths) != sample.size) return false
        for (width in widths) {
            if (abs(width - cellWidth) > ASCII_WIDTH_EPSILON) return false
        }
        return true
    }

    private fun paint(typeface: Typeface, sizePx: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.typeface = typeface
        textSize = sizePx
        fontFeatureSettings = "'liga' 0, 'clig' 0, 'calt' 0, 'kern' 0"
    }
}

internal actual fun imageBitmapOf(width: Int, height: Int, argb: IntArray): ImageBitmap =
    Bitmap.createBitmap(argb, width, height, Bitmap.Config.ARGB_8888).asImageBitmap()

@Composable
internal actual fun rememberPlatformClipboard(): GhosttyClipboard {
    val context = LocalContext.current
    return remember(context) { GhosttyAndroidClipboard(context) }
}

internal actual fun Modifier.selectionMagnifier(center: () -> Offset): Modifier =
    magnifier(sourceCenter = { center() })

internal actual fun wheelScrollRows(
    event: PointerEvent,
    deltaY: Float,
    density: Float,
    cellHeight: Float,
    visibleRows: Int,
): Float = deltaY * WHEEL_SCROLL_ROWS
