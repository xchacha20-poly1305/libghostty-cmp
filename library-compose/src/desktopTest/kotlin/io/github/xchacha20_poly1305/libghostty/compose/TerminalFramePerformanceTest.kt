@file:OptIn(ExperimentalStdlibApi::class)

package io.github.xchacha20_poly1305.libghostty.compose

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.registerSkikoComposeImplementation
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.sp
import androidx.compose.ui.use
import io.github.xchacha20_poly1305.libghostty.GhosttyTerminalSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.jetbrains.skia.Image
import java.io.File
import kotlin.math.ceil
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.measureTime

/**
 * Run with GHOSTTY_PERF=1 ./gradlew :library-compose:desktopTest --tests '*TerminalFramePerformanceTest' --rerun
 * Compare frames.csv and PNGs in library-compose/build/reports/terminal-frames on the same host and fonts.
 * Timings include input, terminal updates and Compose software rasterization, excluding PNG encoding and display.
 */
@OptIn(InternalComposeUiApi::class, ExperimentalCoroutinesApi::class)
class TerminalFramePerformanceTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val output = File("build/reports/terminal-frames")
    private val csv = StringBuilder("grid,scenario,round,frame,ns\n")

    @Test
    fun renderTerminalFrames() {
        if (System.getenv("GHOSTTY_PERF") != "1") return
        output.mkdirs()
        Dispatchers.setMain(dispatcher)
        try {
            registerSkikoComposeImplementation()
            val glyphs = GlyphPainter(FontFamily.Monospace, 14f, createFontFamilyResolver())
            for ([cols, rows] in listOf(80 to 24, 120 to 40, 240 to 80)) {
                val width = ceil(cols * glyphs.cellWidth).toInt()
                val height = rows * glyphs.cellHeight
                val options = GhosttyTerminalSession.Options(cols, rows, defaultGraphemeCluster = true)
                val session = GhosttyTerminalSession(options)
                val state = GhosttyTerminalState()
                try {
                    ImageComposeScene(width, height, coroutineContext = dispatcher) {
                        GhosttyTerminal(session, Modifier.fillMaxSize(), state, fontSize = 14.sp, focusOnAttach = false)
                    }.use { scene ->
                        repeat(4) {
                            scene.render().close()
                        }
                        exercise(scene, session, checkNotNull(state.controller), cols, rows)
                    }
                } finally {
                    session.close()
                }
            }
            output.resolve("frames.csv").writeText(csv.toString())
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun exercise(
        scene: ImageComposeScene,
        session: GhosttyTerminalSession,
        controller: TerminalController,
        cols: Int,
        rows: Int,
    ) {
        val grid = "${cols}x$rows"
        assertEquals(cols, controller.render.columns)
        assertEquals(rows, controller.render.rows)
        var time = 0L

        fun render(): Image {
            dispatcher.scheduler.runCurrent()
            time += 16_666_667
            return scene.render(time)
        }

        // Each workload alternates between two visibly different states. Verify both directions
        // before timing so a stale frame, dropped update or broken invalidation cannot look faster.
        fun measure(name: String, change: (Int) -> Unit) {
            fun capture(index: Int): ByteArray {
                change(index)
                return render().use { image ->
                    checkNotNull(image.encodeToData()).use {
                        it.bytes
                    }
                }
            }

            val first = capture(0)
            val second = capture(1)
            output.resolve("$grid-$name-0.png").writeBytes(first)
            output.resolve("$grid-$name-1.png").writeBytes(second)
            assertFalse(first.contentEquals(second), "$grid $name did not change")
            assertContentEquals(first, capture(0), "$grid $name did not restore the first frame")
            capture(1)
            repeat(20) {
                change(it % 2)
                render().close()
            }
            val samples = List(5) { round ->
                LongArray(20) { frame ->
                    measureTime {
                        change(frame % 2)
                        render().close()
                    }.inWholeNanoseconds
                }.also { values ->
                    values.forEachIndexed { frame, ns ->
                        csv.appendLine("$grid,$name,$round,$frame,$ns")
                    }
                }.sorted()
            }
            val all = samples.flatten().sorted()
            println("$grid $name ns/frame medians=${samples.map { it[10] }} p50=${all[49]} p95=${all[94]} p99=${all[98]}")
        }

        val ascii = "echo terminal throughput 0123456789 | ".repeat(cols / 30 + 1).take(cols - 6)
        val mixed =
            "\u001b[1;34m中日한글 e\u0301 👩‍💻 😀\u001b[0m \u001b[4mline\u001b[0m \u001b[9mstrike\u001b[0m \u001b[8mhidden\u001b[0m "

        fun screen(line: String, variant: Int) = buildString {
            repeat(rows) { append("\u001b[${it + 1};1H\u001b[2K$variant $it $line") }
            append("\u001b[3;2H")
        }.encodeToByteArray()

        val full = List(2) { screen(ascii, it) }
        session.feedOutput(full[0])
        render().close()
        controller.onFocusChanged(true)
        measure("blink") { dispatcher.scheduler.advanceTimeBy(600) }
        controller.onFocusChanged(false)
        measure("ime") {
            controller.setComposing(ifOrNull(it == 0) { "中文" })
        }
        val edits = List(2) {
            "\u001b[3;2H$it".encodeToByteArray()
        }
        measure("single-cell") { session.feedOutput(edits[it]) }
        measure("ascii") { session.feedOutput(full[it]) }
        val unicode = List(2) { screen(mixed.repeat(cols / 50), it) }
        measure("unicode") { session.feedOutput(unicode[it]) }

        session.feedOutput(buildString {
            repeat(rows * 3) {
                append("\r\n$it $ascii")
            }
        }.encodeToByteArray())
        render().close()
        measure("scroll") { controller.scrollTo(rows.toLong() + it) }
    }
}
