package io.github.xchacha20_poly1305.libghostty.compose

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.registerSkikoComposeImplementation
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import io.github.xchacha20_poly1305.libghostty.GhosttyRenderState
import io.github.xchacha20_poly1305.libghostty.GhosttyTerminalSession
import org.jetbrains.skia.Surface
import kotlin.math.ceil
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TerminalDrawingTest {

    @OptIn(InternalComposeUiApi::class)
    @Test
    fun fractionalCellBoundariesDoNotBlendWithTheBackground() {
        registerSkikoComposeImplementation()
        val columns = 48
        val session = GhosttyTerminalSession(GhosttyTerminalSession.Options(columns = columns, rows = 2))
        try {
            val gradient = buildString {
                repeat(2) {
                    repeat(columns) { column ->
                        append("\u001b[48;2;${35 + column * 4};${150 + column * 2};${220 - column * 2}m ")
                    }
                }
            }
            session.feedOutput(gradient.encodeToByteArray())
            val render = GhosttyRenderState()
            session.withTerminal {
                render.update(it)
            }
            val colors = buildSet {
                for (x in 0 until columns) {
                    add(render.background(x, 0))
                }
            }
            for (scale in listOf(1f, 1.25f, 1.5f, 2f)) {
                Surface.makeRasterN32Premul(1000, 100).use { surface ->
                    surface.canvas.clear(0xFF212121.toInt())
                    CanvasDrawScope().draw(
                        density = Density(1f),
                        layoutDirection = LayoutDirection.Ltr,
                        canvas = surface.canvas.asComposeCanvas(),
                        size = Size(1000f, 100f),
                    ) {
                        scale(scale, scale, pivot = Offset.Zero) {
                            translate(0.3f, 0.4f) {
                                drawBackgrounds(render, cellWidth = 8.35f, cellHeight = 17.5f)
                            }
                        }
                    }
                    surface.makeImageSnapshot().use { image ->
                        image.peekPixels()!!.use { pixels ->
                            // Include horizontal and vertical cell boundaries, excluding the grid's outer edge.
                            for (y in 2 until (34 * scale).toInt()) {
                                for (x in 2 until (399 * scale).toInt()) {
                                    val color = pixels.getColor(x, y)
                                    assertTrue(color in colors, "Unexpected blended color at ($x, $y), scale=$scale")
                                }
                            }
                        }
                    }
                }
            }
        } finally {
            session.close()
        }
    }

    @OptIn(InternalComposeUiApi::class)
    @Test
    fun asciiDenseScreenBatchesIntoOneRunPerRow() {
        registerSkikoComposeImplementation()
        val columns = 80
        val rows = 24
        val session = GhosttyTerminalSession(GhosttyTerminalSession.Options(columns = columns, rows = rows))
        try {
            val line = "echo terminal throughput 0123456789 | -> != fi ==="
            val screen = buildString {
                repeat(rows) { row ->
                    append("\u001b[${row + 1};1H$row $line")
                }
            }
            session.feedOutput(screen.encodeToByteArray())
            val render = GhosttyRenderState()
            session.withTerminal { render.update(it) }

            val delegate = GlyphPainter(FontFamily.Monospace, 14f, createFontFamilyResolver())
            val recorder = RecordingGlyphPainter(delegate)
            val width = ceil(columns * delegate.cellWidth).toInt()
            val height = rows * delegate.cellHeight
            Surface.makeRasterN32Premul(width, height).use { surface ->
                CanvasDrawScope().draw(
                    density = Density(1f),
                    layoutDirection = LayoutDirection.Ltr,
                    canvas = surface.canvas.asComposeCanvas(),
                    size = Size(width.toFloat(), height.toFloat()),
                ) {
                    drawText(render, recorder, delegate.cellWidth, delegate.cellHeight.toFloat(), linkCells = null)
                }
            }

            assertEquals(0, recorder.singleDrawCalls, "Pure ASCII rows should not call per-cell draw")
            assertEquals(rows, recorder.asciiRunCalls, "Spaces and trailing empty cells should not split ASCII runs")
            assertTrue(recorder.asciiRunChars > 900, "Expected >900 batched ASCII chars, got ${recorder.asciiRunChars}")
        } finally {
            session.close()
        }
    }

    @OptIn(InternalComposeUiApi::class)
    @Test
    fun asciiRunGroupingRespectsStylesAndNonAsciiOrder() {
        registerSkikoComposeImplementation()
        val session = GhosttyTerminalSession(
            GhosttyTerminalSession.Options(columns = 60, rows = 2, defaultGraphemeCluster = true),
        )
        try {
            // Row 0: "ab  cd" (same style across 2 spaces) + bold "ef" + faint "gh" + CJK "中" + "ij"
            // Row 1: "x" + invisible "secret" + "y"
            val output = buildString {
                append("\u001b[1;1Hab  cd\u001b[1mef\u001b[0;2mgh\u001b[0m中ij")
                append("\u001b[2;1Hx\u001b[8msecret\u001b[0my")
            }
            session.feedOutput(output.encodeToByteArray())
            val render = GhosttyRenderState()
            session.withTerminal { render.update(it) }

            val delegate = GlyphPainter(FontFamily.Monospace, 14f, createFontFamilyResolver())
            val recorder = RecordingGlyphPainter(delegate)
            val width = ceil(60 * delegate.cellWidth).toInt()
            val height = 2 * delegate.cellHeight
            Surface.makeRasterN32Premul(width, height).use { surface ->
                CanvasDrawScope().draw(
                    density = Density(1f),
                    layoutDirection = LayoutDirection.Ltr,
                    canvas = surface.canvas.asComposeCanvas(),
                    size = Size(width.toFloat(), height.toFloat()),
                ) {
                    drawText(render, recorder, delegate.cellWidth, delegate.cellHeight.toFloat(), linkCells = null)
                }
            }

            assertEquals(
                listOf("run:abcd", "run:ef:B", "run:gh", "draw:中", "run:ij", "run:xy"),
                recorder.events,
            )
        } finally {
            session.close()
        }
    }

    @OptIn(InternalComposeUiApi::class)
    @Test
    fun batchedAsciiDrawingMatchesPerCellPixelsExactly() {
        registerSkikoComposeImplementation()
        val columns = 72
        val rows = 6
        val session = GhosttyTerminalSession(
            GhosttyTerminalSession.Options(columns = columns, rows = rows, defaultGraphemeCluster = true),
        )
        try {
            val content = buildString {
                // Ligature-prone sequences & spaces inside runs
                append("\u001b[1;1Hfn main() -> bool { a != b && fi === <= >= ::   end }")
                // Bold, italic, bold+italic, faint, inverse
                append("\u001b[2;1H\u001b[1mBOLD\u001b[0m \u001b[3mITALIC\u001b[0m \u001b[1;3mBI\u001b[0m \u001b[2mFAINT\u001b[0m \u001b[7mINV\u001b[0m")
                // Colors + underline styles + strikethrough
                append("\u001b[3;1H\u001b[31;4msingle\u001b[0m \u001b[32;4:2mdouble\u001b[0m \u001b[33;4:3mcurly\u001b[0m \u001b[34;9mstrike\u001b[0m")
                // Mixed ASCII + CJK wide + combining + emoji + invisible
                append("\u001b[4;1Hascii 中日한글 e\u0301 👩‍💻 😀 \u001b[8mhidden\u001b[0m tail")
                // Underlined spaces & hovered link row
                append("\u001b[5;1H\u001b[4munder lined  spaces\u001b[0m https://example.com")
                // Wide char followed by ASCII with color change
                append("\u001b[6;1H\u001b[36m漢a b\u001b[35mc d\u001b[0m")
            }
            session.feedOutput(content.encodeToByteArray())
            val render = GhosttyRenderState()
            session.withTerminal { render.update(it) }

            val painter = GlyphPainter(FontFamily.Monospace, 14f, createFontFamilyResolver())
            val perCellPainter = PerCellOnlyGlyphPainter(painter)
            val width = ceil(columns * painter.cellWidth).toInt()
            val height = rows * painter.cellHeight
            val hoveredLink = (4 * columns + 20)..(4 * columns + 38)

            fun renderPixels(glyphs: GlyphPainter): ByteArray = Surface.makeRasterN32Premul(width, height).use { surface ->
                surface.canvas.clear(render.defaultBackground)
                CanvasDrawScope().draw(
                    density = Density(1f),
                    layoutDirection = LayoutDirection.Ltr,
                    canvas = surface.canvas.asComposeCanvas(),
                    size = Size(width.toFloat(), height.toFloat()),
                ) {
                    drawBackgrounds(render, glyphs.cellWidth, glyphs.cellHeight.toFloat())
                    drawText(render, glyphs, glyphs.cellWidth, glyphs.cellHeight.toFloat(), hoveredLink)
                }
                surface.makeImageSnapshot().use { image ->
                    checkNotNull(image.encodeToData()).use { it.bytes }
                }
            }

            val batched = renderPixels(painter)
            val reference = renderPixels(perCellPainter)
            assertContentEquals(reference, batched, "Batched ASCII rendering must match per-cell rendering pixel-for-pixel")
        } finally {
            session.close()
        }
    }

    private class RecordingGlyphPainter(private val delegate: GlyphPainter) : GlyphPainter by delegate {
        var singleDrawCalls = 0
        var asciiRunCalls = 0
        var asciiRunChars = 0
        val events = mutableListOf<String>()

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
            singleDrawCalls++
            events += "draw:${text.concatToString(offset, offset + length)}"
            delegate.draw(canvas, text, offset, length, x, baselineY, color, bold, italic)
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
            asciiRunCalls++
            asciiRunChars += count
            val style = buildString {
                if (bold) append('B')
                if (italic) append('I')
            }
            val suffix = if (style.isEmpty()) "" else ":$style"
            events += "run:${chars.concatToString(0, count)}$suffix"
            delegate.drawAsciiRun(canvas, chars, columns, count, cellWidth, baselineY, color, bold, italic)
        }
    }

    private class PerCellOnlyGlyphPainter(private val delegate: GlyphPainter) : GlyphPainter by delegate {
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
            for (i in 0 until count) {
                delegate.draw(canvas, chars, i, 1, columns[i] * cellWidth, baselineY, color, bold, italic)
            }
        }
    }

}
