package io.github.xchacha20_poly1305.libghostty.compose

import androidx.compose.ui.graphics.asComposeCanvas
import java.lang.management.ManagementFactory
import kotlin.test.Test
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.Surface
import org.jetbrains.skia.FontStyle as SkFontStyle

/** Opt-in desktop drawing benchmark; run with GHOSTTY_PERF=1 and :library-compose:desktopTest. */
class GhosttyDrawingPerformanceTest {

    @Test
    fun reportAsciiCellDrawCost() {
        if (System.getenv("GHOSTTY_PERF") != "1") return

        val fontMgr = FontMgr.default
        val typeface = fontMgr.matchFamilyStyle("monospace", SkFontStyle.NORMAL)
            ?: fontMgr.matchFamilyStyle(fontMgr.getFamilyName(0), SkFontStyle.NORMAL)!!
        val painter = SkiaGlyphPainter(typeface, null, null, null, 16f)
        val surface = Surface.makeRasterN32Premul(800, 480)
        val canvas = surface.canvas.asComposeCanvas()
        val row = "echo terminal throughput 0123456789".repeat(3).take(108).toCharArray()
        val runChars = CharArray(row.size)
        val runCols = IntArray(row.size)
        var runCount = 0
        for (i in row.indices) {
            if (row[i] != ' ') {
                runChars[runCount] = row[i]
                runCols[runCount] = i
                runCount++
            }
        }
        val bean = ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean
        surface.use {
            fun measureSamples(draw: () -> Unit): List<Sample> = List(5) {
                repeat(20) { draw() }
                val allocatedBefore = bean?.takeIf { it.isThreadAllocatedMemorySupported }
                    ?.currentThreadAllocatedBytes
                val started = System.nanoTime()
                repeat(100) { draw() }
                val elapsed = System.nanoTime() - started
                val allocatedAfter = bean?.takeIf { it.isThreadAllocatedMemorySupported }
                    ?.currentThreadAllocatedBytes
                Sample(
                    nanosPerGrid = elapsed / 100,
                    bytesPerGrid = if (allocatedBefore != null && allocatedAfter != null) {
                        (allocatedAfter - allocatedBefore) / 100
                    } else {
                        -1
                    },
                )
            }
            val perCellSamples = measureSamples { drawGrid(painter, canvas, row) }
            val batchedSamples = measureSamples { drawBatchedGrid(painter, canvas, runChars, runCols, runCount) }
            println("Ghostty desktop drawing: grid=108x24; perCell=$perCellSamples; batched=$batchedSamples")
        }
    }

    private fun drawBatchedGrid(
        painter: GlyphPainter,
        canvas: androidx.compose.ui.graphics.Canvas,
        runChars: CharArray,
        runCols: IntArray,
        runCount: Int,
    ) {
        repeat(24) { y ->
            painter.drawAsciiRun(
                canvas = canvas,
                chars = runChars,
                columns = runCols,
                count = runCount,
                cellWidth = 8f,
                baselineY = y * 18f + 14f,
                color = 0xFFFFFFFF.toInt(),
                bold = false,
                italic = false,
            )
        }
    }

    private fun drawGrid(painter: GlyphPainter, canvas: androidx.compose.ui.graphics.Canvas, row: CharArray) {
        repeat(24) { y ->
            repeat(row.size) { x ->
                painter.draw(
                    canvas = canvas,
                    text = row,
                    offset = x,
                    length = 1,
                    x = x * 8f,
                    baselineY = y * 18f + 14f,
                    color = 0xFFFFFFFF.toInt(),
                    bold = false,
                    italic = false
                )
            }
        }
    }

    private data class Sample(val nanosPerGrid: Long, val bytesPerGrid: Long)
}
