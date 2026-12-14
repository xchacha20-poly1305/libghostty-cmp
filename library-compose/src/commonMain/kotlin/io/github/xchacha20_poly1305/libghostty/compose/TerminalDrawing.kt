package io.github.xchacha20_poly1305.libghostty.compose

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PaintingStyle
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.xchacha20_poly1305.libghostty.GhosttyCellFlags
import io.github.xchacha20_poly1305.libghostty.GhosttyCursorStyle
import io.github.xchacha20_poly1305.libghostty.GhosttyImageLayer
import io.github.xchacha20_poly1305.libghostty.GhosttyRenderState
import kotlin.math.max
import kotlin.math.min

/** Where the selection handles are drawn, shared with hit testing. */
internal object SelectionHandles {
    val radius = 11.dp
    val hitSlop = 24.dp

    /** The point a handle's stem touches: the bottom corner of the first or last selected cell. */
    fun anchors(controller: TerminalController): Pair<Offset, Offset>? {
        val glyphs = controller.glyphs ?: return null
        val (first, last) = controller.selectionBounds() ?: return null
        val origin = controller.gridOrigin
        return origin + Offset(first.column * glyphs.cellWidth, (first.row + 1f) * glyphs.cellHeight) to
                origin + Offset((last.column + 1) * glyphs.cellWidth, (last.row + 1f) * glyphs.cellHeight)
    }
}

private inline fun DrawScope.drawGrid(
    controller: TerminalController,
    draw: DrawScope.(GhosttyRenderState, GlyphPainter, Float, Float) -> Unit,
) {
    val glyphs = controller.glyphs ?: return
    val render = controller.render
    if (render.columns == 0 || render.rows == 0) return
    val cellWidth = glyphs.cellWidth
    val cellHeight = glyphs.cellHeight.toFloat()
    val clipOrigin = controller.viewportClipOrigin
    val scrollOffsetPx = controller.scrollOffsetPx
    translate(clipOrigin.x, clipOrigin.y) {
        clipRect(right = render.columns * cellWidth, bottom = render.rows * cellHeight) {
            if (scrollOffsetPx != 0f) {
                translate(0f, -scrollOffsetPx) {
                    draw(render, glyphs, cellWidth, cellHeight)
                }
            } else {
                draw(render, glyphs, cellWidth, cellHeight)
            }
        }
    }
}

internal class AsciiRunScratch {
    var chars = CharArray(0)
        private set
    var columns = IntArray(0)
        private set
    val fillPaint = Paint()
    val strokePaint = Paint().apply {
        style = PaintingStyle.Stroke
    }
    val curlyPath = Path()

    fun ensureCapacity(size: Int) {
        if (chars.size < size) {
            chars = CharArray(size)
            columns = IntArray(size)
        }
    }
}

internal fun DrawScope.drawTerminalContent(controller: TerminalController) {
    if (controller.glyphs == null) return
    drawRect(Color(controller.render.defaultBackground))
    drawGrid(controller) { render, glyphs, cellWidth, cellHeight ->
        drawKittyImages(controller, cellWidth, cellHeight, GhosttyImageLayer.BELOW_BACKGROUND)
        drawBackgrounds(render, cellWidth, cellHeight)
        drawKittyImages(controller, cellWidth, cellHeight, GhosttyImageLayer.BELOW_TEXT)
        drawText(
            render,
            glyphs,
            cellWidth,
            cellHeight,
            controller.hoveredLink()?.cells,
            controller.asciiRunScratch,
            controller.rowDrawCache,
        )
        drawKittyImages(controller, cellWidth, cellHeight, GhosttyImageLayer.ABOVE_TEXT)
    }
}

internal fun DrawScope.drawTerminalOverlay(controller: TerminalController, handleColor: Color) {
    drawGrid(controller) { render, glyphs, cellWidth, cellHeight ->
        if (controller.cursorBlinkOn || !render.cursorBlinking) {
            drawCursor(render, glyphs, cellWidth, cellHeight)
        }
        drawComposingText(controller, glyphs, cellWidth, cellHeight)
        drawPasswordIndicator(render, cellWidth, cellHeight)
    }
    if (controller.selectionActive) {
        drawSelectionHandles(controller, handleColor)
    }
}

internal fun DrawScope.drawBackgrounds(render: GhosttyRenderState, cellWidth: Float, cellHeight: Float) {
    // Adjacent cell backgrounds must fully cover shared pixels. Antialiased edges blend each
    // rectangle with the surface underneath and leave seams at fractional cell boundaries.
    val paint = Paint().apply {
        isAntiAlias = false
    }
    drawIntoCanvas { canvas ->
        for (row in -render.overscanAbove until render.rows + render.overscanBelow) {
            val top = row * cellHeight
            val bottom = (row + 1) * cellHeight
            var column = 0
            while (column < render.columns) {
                val color = render.background(column, row)
                val hasBackground = render.hasBackground(column, row)
                var end = column + 1
                while (end < render.columns
                    && render.background(end, row) == color
                    && render.hasBackground(end, row) == hasBackground
                ) {
                    end++
                }
                if (hasBackground) {
                    paint.color = Color(color)
                    canvas.drawRect(
                        left = column * cellWidth,
                        top = top,
                        right = end * cellWidth,
                        bottom = bottom,
                        paint = paint,
                    )
                }
                column = end
            }
        }
    }
}

internal fun DrawScope.drawText(
    render: GhosttyRenderState,
    glyphs: GlyphPainter,
    cellWidth: Float,
    cellHeight: Float,
    linkCells: IntRange?,
    scratch: AsciiRunScratch = AsciiRunScratch(),
    rowCache: RowDrawCache? = null,
) {
    val cols = render.columns
    val rows = render.rows
    if (cols == 0 || rows == 0) return
    val overscanAbove = render.overscanAbove
    val overscanBelow = render.overscanBelow
    val totalRows = overscanAbove + rows + overscanBelow
    scratch.ensureCapacity(cols)
    val thickness = underlineThickness()
    val baseline = glyphs.baseline
    val rowWidth = cols * cellWidth
    rowCache?.prepare(glyphs, cols, totalRows, cellWidth, cellHeight, thickness)
    drawIntoCanvas { canvas ->
        for (row in -overscanAbove until rows + overscanBelow) {
            val top = row * cellHeight
            val rowStartCell = row * cols
            val rowHasLink = row in 0 until rows &&
                linkCells != null &&
                !linkCells.isEmpty() &&
                linkCells.first < rowStartCell + cols &&
                linkCells.last >= rowStartCell
            if (rowCache != null) {
                rowCache.drawRow(
                    canvas = canvas,
                    render = render,
                    row = row,
                    top = top,
                    rowWidth = rowWidth,
                    cellHeight = cellHeight,
                    bypassCache = rowHasLink,
                ) { targetCanvas, targetTop ->
                    drawRowTextAndDecorations(
                        canvas = targetCanvas,
                        render = render,
                        row = row,
                        cols = cols,
                        top = targetTop,
                        baseline = baseline,
                        glyphs = glyphs,
                        cellWidth = cellWidth,
                        cellHeight = cellHeight,
                        thickness = thickness,
                        rowStartCell = rowStartCell,
                        rowHasLink = rowHasLink,
                        linkCells = linkCells,
                        scratch = scratch,
                    )
                }
            } else {
                drawRowTextAndDecorations(
                    canvas = canvas,
                    render = render,
                    row = row,
                    cols = cols,
                    top = top,
                    baseline = baseline,
                    glyphs = glyphs,
                    cellWidth = cellWidth,
                    cellHeight = cellHeight,
                    thickness = thickness,
                    rowStartCell = rowStartCell,
                    rowHasLink = rowHasLink,
                    linkCells = linkCells,
                    scratch = scratch,
                )
            }
        }
    }
}

private fun drawRowTextAndDecorations(
    canvas: Canvas,
    render: GhosttyRenderState,
    row: Int,
    cols: Int,
    top: Float,
    baseline: Float,
    glyphs: GlyphPainter,
    cellWidth: Float,
    cellHeight: Float,
    thickness: Float,
    rowStartCell: Int,
    rowHasLink: Boolean,
    linkCells: IntRange?,
    scratch: AsciiRunScratch,
) {
    val baselineY = top + baseline
    val chars = render.rowText(row)
    val runChars = scratch.chars
    val runCols = scratch.columns
    var hasDecorations = rowHasLink

    var runCount = 0
    var runColor = 0
    var runBold = false
    var runItalic = false

    for (col in 0 until cols) {
        val flags = render.flags(col, row)
        if (flags and (GhosttyCellFlags.SPACER or GhosttyCellFlags.INVISIBLE) != 0) {
            continue
        }
        if (!hasDecorations && (
                flags and (GhosttyCellFlags.UNDERLINE or GhosttyCellFlags.STRIKETHROUGH) != 0 ||
                render.underline(col, row) != 0
            )
        ) {
            hasDecorations = true
        }
        val length = render.textLength(col, row)
        if (length == 0) continue

        val offset = render.textOffset(col, row)
        val isWide = flags and GhosttyCellFlags.WIDE != 0
        if (!isWide && length == 1) {
            val ch = chars[offset]
            val code = ch.code
            if (code == 0x20) continue
            if (code in 0x21..0x7E) {
                val color = textColor(render.foreground(col, row), flags)
                val bold = flags and GhosttyCellFlags.BOLD != 0
                val italic = flags and GhosttyCellFlags.ITALIC != 0
                if (runCount > 0 && (color != runColor || bold != runBold || italic != runItalic)) {
                    glyphs.drawAsciiRun(
                        canvas, runChars, runCols, runCount, cellWidth, baselineY,
                        runColor, runBold, runItalic,
                    )
                    runCount = 0
                }
                if (runCount == 0) {
                    runColor = color
                    runBold = bold
                    runItalic = italic
                }
                runChars[runCount] = ch
                runCols[runCount] = col
                runCount++
                continue
            }
        }

        if (runCount > 0) {
            glyphs.drawAsciiRun(
                canvas, runChars, runCols, runCount, cellWidth, baselineY,
                runColor, runBold, runItalic,
            )
            runCount = 0
        }
        val color = textColor(render.foreground(col, row), flags)
        glyphs.draw(
            canvas, chars, offset, length, col * cellWidth, baselineY, color,
            bold = flags and GhosttyCellFlags.BOLD != 0,
            italic = flags and GhosttyCellFlags.ITALIC != 0,
        )
    }
    if (runCount > 0) {
        glyphs.drawAsciiRun(
            canvas, runChars, runCols, runCount, cellWidth, baselineY,
            runColor, runBold, runItalic,
        )
    }

    if (hasDecorations) {
        val fillPaint = scratch.fillPaint
        val strokePaint = scratch.strokePaint
        val curlyPath = scratch.curlyPath
        for (col in 0 until cols) {
            val flags = render.flags(col, row)
            if (flags and (GhosttyCellFlags.SPACER or GhosttyCellFlags.INVISIBLE) != 0) {
                continue
            }
            val underline = linkUnderline(
                render.underline(col, row),
                rowHasLink && linkCells?.contains(rowStartCell + col) == true,
            )
            val hasUnderline = flags and GhosttyCellFlags.UNDERLINE != 0 || underline != 0
            val hasStrike = flags and GhosttyCellFlags.STRIKETHROUGH != 0
            if (!hasUnderline && !hasStrike) continue
            val color = Color(textColor(render.foreground(col, row), flags))
            val x = col * cellWidth
            val runWidth = if (flags and GhosttyCellFlags.WIDE != 0) {
                cellWidth * 2
            } else {
                cellWidth
            }
            if (hasUnderline) {
                drawUnderline(canvas, x, top + cellHeight, runWidth, underline, color, thickness, fillPaint, strokePaint, curlyPath)
            }
            if (hasStrike) {
                val strikeTop = top + cellHeight / 2 - thickness / 2
                fillPaint.color = color
                canvas.drawRect(x, strikeTop, x + runWidth, strikeTop + thickness, fillPaint)
            }
        }
    }
}

private fun textColor(color: Int, flags: Int): Int = if (flags and GhosttyCellFlags.FAINT != 0) {
    (color and 0x00FFFFFF) or (FAINT_ALPHA shl 24)
} else {
    color
}

private fun DrawScope.underlineThickness(): Float = max(1f, 1.dp.toPx())

private fun drawUnderline(
    canvas: Canvas,
    x: Float,
    bottom: Float,
    width: Float,
    style: Int,
    color: Color,
    thickness: Float,
    fillPaint: Paint,
    strokePaint: Paint,
    curlyPath: Path,
) {
    when (style) {
        GhosttyCellFlags.UNDERLINE_DOUBLE -> {
            fillPaint.color = color
            canvas.drawRect(x, bottom - 3 * thickness, x + width, bottom - 2 * thickness, fillPaint)
            canvas.drawRect(x, bottom - thickness, x + width, bottom, fillPaint)
        }

        GhosttyCellFlags.UNDERLINE_CURLY -> {
            val amplitude = max(2f, thickness * 1.5f)
            val halfPeriod = max(2f, thickness * 2)
            curlyPath.reset()
            curlyPath.moveTo(x, bottom - thickness / 2)
            var waveX = x
            var crest = true
            while (waveX < x + width) {
                waveX = min(waveX + halfPeriod, x + width)
                curlyPath.lineTo(waveX, bottom - thickness / 2 - if (crest) amplitude else 0f)
                crest = !crest
            }
            strokePaint.color = color
            strokePaint.strokeWidth = thickness
            canvas.drawPath(curlyPath, strokePaint)
        }

        GhosttyCellFlags.UNDERLINE_DOTTED -> {
            fillPaint.color = color
            var dotX = x
            while (dotX < x + width) {
                val dotW = min(thickness, x + width - dotX)
                canvas.drawRect(dotX, bottom - thickness, dotX + dotW, bottom, fillPaint)
                dotX += thickness * 3
            }
        }

        GhosttyCellFlags.UNDERLINE_DASHED -> {
            fillPaint.color = color
            val dash = width / 4
            var dashX = x
            while (dashX < x + width) {
                val dashW = min(dash, x + width - dashX)
                canvas.drawRect(dashX, bottom - thickness, dashX + dashW, bottom, fillPaint)
                dashX += dash * 2
            }
        }

        else -> {
            fillPaint.color = color
            canvas.drawRect(x, bottom - thickness, x + width, bottom, fillPaint)
        }
    }
}

private fun DrawScope.drawKittyImages(
    controller: TerminalController,
    cellWidth: Float,
    cellHeight: Float,
    layer: GhosttyImageLayer,
) {
    for (placement in controller.render.kittyPlacements) {
        if (placement.layer != layer) continue
        val image = controller.kittyImage(placement.imageGeneration) ?: continue
        drawImage(
            image,
            srcOffset = IntOffset(placement.sourceX, placement.sourceY),
            srcSize = IntSize(placement.sourceWidth, placement.sourceHeight),
            dstOffset = IntOffset(
                (placement.column * cellWidth + placement.offsetX).toInt(),
                (placement.row * cellHeight + placement.offsetY).toInt(),
            ),
            dstSize = IntSize(placement.width, placement.height),
            filterQuality = FilterQuality.Low,
        )
    }
}

private fun DrawScope.drawCursor(
    render: GhosttyRenderState,
    glyphs: GlyphPainter,
    cellWidth: Float,
    cellHeight: Float
) {
    if (!render.cursorVisible || render.cursorColumn < 0 || render.cursorRow < 0) return
    if (render.cursorRow >= render.rows || render.cursorColumn >= render.columns) return
    var col = render.cursorColumn
    val row = render.cursorRow
    // A cursor on the spacer of a wide character covers the character.
    if (col > 0 && render.flags(col, row) and GhosttyCellFlags.SPACER != 0 &&
        render.flags(col - 1, row) and GhosttyCellFlags.WIDE != 0
    ) {
        col--
    }
    val flags = render.flags(col, row)
    val width = if (flags and GhosttyCellFlags.WIDE != 0) {
        cellWidth * 2
    } else {
        cellWidth
    }
    val x = col * cellWidth
    val top = row * cellHeight
    val color = Color(render.cursorColor ?: render.defaultForeground)
    when (render.cursorStyle) {
        GhosttyCursorStyle.BAR -> drawRect(color, Offset(x, top), Size(cellWidth / 4, cellHeight))
        GhosttyCursorStyle.UNDERLINE -> drawRect(
            color,
            Offset(x, top + cellHeight * 3 / 4),
            Size(width, cellHeight / 4)
        )

        GhosttyCursorStyle.BLOCK_HOLLOW -> {
            val thickness = underlineThickness()
            drawRect(
                color,
                Offset(x + thickness / 2, top + thickness / 2),
                Size(width - thickness, cellHeight - thickness),
                style = Stroke(thickness),
            )
        }

        GhosttyCursorStyle.BLOCK -> {
            drawRect(color, Offset(x, top), Size(width, cellHeight))
            val length = render.textLength(col, row)
            if (length == 0 || flags and GhosttyCellFlags.INVISIBLE != 0) return
            drawIntoCanvas {
                glyphs.draw(
                    it, render.rowText(row), render.textOffset(col, row), length, x, top + glyphs.baseline,
                    render.background(col, row),
                    bold = flags and GhosttyCellFlags.BOLD != 0,
                    italic = flags and GhosttyCellFlags.ITALIC != 0,
                )
            }
        }
    }
}

/** Input method composition, drawn inverted at the cursor until it is committed. */
private fun DrawScope.drawComposingText(
    controller: TerminalController,
    glyphs: GlyphPainter,
    cellWidth: Float,
    cellHeight: Float,
) {
    val text = controller.composingText ?: return
    val render = controller.render
    if (render.cursorColumn < 0 || render.cursorRow < 0) return
    val width = glyphs.measure(text)
    val right = render.columns * cellWidth
    val left = (render.cursorColumn * cellWidth).let {
        if (it + width > right) {
            max(0f, right - width)
        } else {
            it
        }
    }
    val top = render.cursorRow * cellHeight
    drawRect(Color(render.defaultForeground), Offset(left, top), Size(width, cellHeight))
    val chars = text.toCharArray()
    drawIntoCanvas {
        glyphs.draw(it, chars, 0, chars.size, left, top + glyphs.baseline, render.defaultBackground, false, false)
    }
}

/** A padlock next to the cursor while the program reads a password. */
private fun DrawScope.drawPasswordIndicator(render: GhosttyRenderState, cellWidth: Float, cellHeight: Float) {
    if (!render.passwordInput || render.cursorColumn < 0 || render.cursorRow < 0) return
    val size = cellHeight * 0.5f
    var left = (render.cursorColumn + 1) * cellWidth + size * 0.25f
    if (left + size > render.columns * cellWidth) left = max(0f, render.cursorColumn * cellWidth - size * 1.25f)
    val top = render.cursorRow * cellHeight + (cellHeight - size) / 2f
    val color = Color(render.cursorColor ?: render.defaultForeground)
    val thickness = underlineThickness()
    val shackleRadius = size * 0.28f
    drawArc(
        color,
        startAngle = 180f,
        sweepAngle = 180f,
        useCenter = false,
        topLeft = Offset(left + size / 2 - shackleRadius, top),
        size = Size(shackleRadius * 2, shackleRadius * 2),
        style = Stroke(thickness),
    )
    drawRoundRect(
        color,
        Offset(left, top + shackleRadius),
        Size(size, size - shackleRadius),
        CornerRadius(thickness),
    )
}

private fun DrawScope.drawSelectionHandles(controller: TerminalController, color: Color) {
    val (start, end) = SelectionHandles.anchors(controller) ?: return
    val radius = SelectionHandles.radius.toPx()
    // Teardrops pointing at the anchor: the start handle hangs to the left of it, the end handle to the right.
    drawCircle(color, radius, Offset(start.x - radius, start.y + radius))
    drawRect(color, Offset(start.x - radius, start.y), Size(radius, radius))
    drawCircle(color, radius, Offset(end.x + radius, end.y + radius))
    drawRect(color, Offset(end.x, end.y), Size(radius, radius))
}

private const val FAINT_ALPHA = 160

/** Apply hover decoration without changing the terminal's stored attributes. */
internal fun linkUnderline(original: Int, hovered: Boolean): Int = if (hovered) {
    if (original == GhosttyCellFlags.UNDERLINE_SINGLE) {
        GhosttyCellFlags.UNDERLINE_DOUBLE
    } else {
        GhosttyCellFlags.UNDERLINE_SINGLE
    }
} else {
    original
}
