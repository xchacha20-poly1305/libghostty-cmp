package io.github.xchacha20_poly1305.libghostty.compose

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.platform.registerSkikoComposeImplementation
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import io.github.xchacha20_poly1305.libghostty.GhosttyClipboard
import io.github.xchacha20_poly1305.libghostty.GhosttyTerminalSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Surface
import kotlin.math.ceil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(InternalComposeUiApi::class)
class SmoothScrollTest {

    private class ManualFrameClock : MonotonicFrameClock {
        private var timeNanos = 0L

        override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
            timeNanos += 16_000_000L // 16ms per frame
            return onFrame(timeNanos)
        }
    }

    private fun withController(
        cols: Int = 20,
        rows: Int = 5,
        output: String = buildString {
            for (i in 0 until 25) {
                append("line-$i\r\n")
            }
        },
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + ManualFrameClock()),
        block: (TerminalController, GhosttyTerminalSession, Float) -> Unit,
    ) {
        registerSkikoComposeImplementation()
        val state = GhosttyTerminalState()
        val controller = TerminalController(state, scope)
        controller.clipboard = object : GhosttyClipboard {
            override fun setText(text: String) {}
            override fun readText(onResult: (String?) -> Unit) = onResult(null)
            override fun getText(): String? = null
            override fun hasText(): Boolean = false
        }
        controller.textToolbar = object : TextToolbar {
            override val status: TextToolbarStatus = TextToolbarStatus.Hidden
            override fun showMenu(
                rect: androidx.compose.ui.geometry.Rect,
                onCopyRequested: (() -> Unit)?,
                onPasteRequested: (() -> Unit)?,
                onCutRequested: (() -> Unit)?,
                onSelectAllRequested: (() -> Unit)?,
            ) {}
            override fun hide() {}
        }
        val session = GhosttyTerminalSession(
            GhosttyTerminalSession.Options(columns = cols, rows = rows, maxScrollbackLines = 200),
        )
        try {
            val glyphs = GlyphPainter(FontFamily.Monospace, 14f, createFontFamilyResolver())
            val widthPx = ceil(cols * glyphs.cellWidth).toInt()
            val heightPx = rows * glyphs.cellHeight
            controller.setFont(FontFamily.Monospace, 14f, createFontFamilyResolver())
            controller.setSize(widthPx, heightPx)
            controller.attach(session)
            session.feedOutput(output.encodeToByteArray())
            controller.updateFrame()
            block(controller, session, controller.glyphs!!.cellHeight.toFloat())
        } finally {
            controller.attach(null)
            controller.dispose()
            session.close()
            scope.cancel()
        }
    }

    @Test
    fun subRowScrollDoesNotTriggerNativeSnapshotAndCoalescesMultiRowScroll() {
        withController { controller, _, cellHeight ->
            val state = controller.state
            assertEquals(1, controller.render.overscanAboveRequest)
            assertEquals(1, controller.render.overscanBelowRequest)
            assertTrue(state.scrollbar.isAtBottom)
            assertEquals(0f, controller.scrollOffsetPx)

            val bottomOffset = state.scrollbar.offset

            // Scrolling up 1px from bottom immediately decrements offset by 1 (so JumpToBottom appears).
            controller.scrollPixels(-1f, TerminalController.Cell(0, 0))
            assertFalse(state.scrollbar.isAtBottom)
            assertEquals(bottomOffset - 1, state.scrollbar.offset)
            assertEquals(cellHeight - 1f, controller.scrollOffsetPx, 0.01f)
            assertEquals((cellHeight - 1f) / cellHeight, state.scrollOffsetFraction, 0.001f)

            // Pure sub-row scroll does NOT trigger a native snapshot (frame does not advance).
            val frameBefore = controller.frame
            controller.scrollPixels(-3f, TerminalController.Cell(0, 0))
            assertEquals(frameBefore, controller.frame, "pure sub-row scroll must not trigger native snapshot")
            assertEquals(bottomOffset - 1, state.scrollbar.offset)
            assertEquals(cellHeight - 4f, controller.scrollOffsetPx, 0.01f)
            assertEquals((cellHeight - 4f) / cellHeight, state.scrollOffsetFraction, 0.001f)

            // Multi-row delta coalesces into a single native scroll and single frame update.
            val frameBeforeMulti = controller.frame
            val virtualBefore = state.scrollbar.offset * cellHeight + controller.scrollOffsetPx
            val delta = -3.5f * cellHeight
            controller.scrollPixels(delta, TerminalController.Cell(0, 0))
            val virtualAfter = state.scrollbar.offset * cellHeight + controller.scrollOffsetPx
            assertEquals(virtualBefore + delta, virtualAfter, 0.05f)
            assertTrue(controller.scrollOffsetPx in 0f..<cellHeight)
            assertEquals(frameBeforeMulti + 1, controller.frame, "multi-row scroll should coalesce into 1 frame update")

            // Sub-ULP overshoot past scrollOffsetPx must settle to 0f rather than leaving scrollOffsetPx stuck.
            controller.scrollPixels(5f - controller.scrollOffsetPx, TerminalController.Cell(0, 0))
            assertEquals(5f, controller.scrollOffsetPx, 0.01f)
            val offsetBeforeUlp = state.scrollbar.offset
            controller.scrollPixels(-(5f + 1e-7f), TerminalController.Cell(0, 0))
            assertEquals(0f, controller.scrollOffsetPx, "sub-ULP upward overshoot must settle to 0f")
            assertEquals(offsetBeforeUlp, state.scrollbar.offset)
        }
    }

    @Test
    fun snapToRowSettlesToNearestBoundaryAndCancelsOnNewScroll() = runBlocking {
        val clock = ManualFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + clock)
        withController(scope = scope) { controller, _, cellHeight ->
            // Move into middle of scrollback.
            controller.scrollPixels(-5f * cellHeight, TerminalController.Cell(0, 0))
            val baseOffset = controller.state.scrollbar.offset

            // Offset < cellHeight / 2 snaps back to 0 without changing row offset.
            controller.scrollPixels(cellHeight * 0.25f, TerminalController.Cell(0, 0))
            assertTrue(controller.scrollOffsetPx > 0f && controller.scrollOffsetPx < cellHeight / 2f)
            controller.scheduleScrollSnap()
            assertEquals(0f, controller.scrollOffsetPx, 0.01f)
            assertEquals(0f, controller.state.scrollOffsetFraction, 0.001f)
            assertEquals(baseOffset, controller.state.scrollbar.offset)

            // Offset >= cellHeight / 2 snaps down to next row (offset + 1) and settles at 0f.
            controller.scrollPixels(cellHeight * 0.75f, TerminalController.Cell(0, 0))
            assertTrue(controller.scrollOffsetPx >= cellHeight / 2f)
            controller.scheduleScrollSnap()
            assertEquals(0f, controller.scrollOffsetPx, 0.01f)
            assertEquals(0f, controller.state.scrollOffsetFraction, 0.001f)
            assertEquals(baseOffset + 1, controller.state.scrollbar.offset)

            // Delayed snap is canceled immediately by a new scrollPixels call.
            controller.scrollPixels(cellHeight * 0.3f, TerminalController.Cell(0, 0))
            val offsetBefore = controller.scrollOffsetPx
            controller.scheduleScrollSnap(delayMs = 5_000L)
            controller.scrollPixels(2f, TerminalController.Cell(0, 0))
            assertEquals(offsetBefore + 2f, controller.scrollOffsetPx, 0.01f)
            controller.cancelScrollSnap()
        }
    }

    @Test
    fun programScreensPreserveIntegerRowSemanticsWithZeroScrollOffset() {
        withController { controller, session, cellHeight ->
            val sent = mutableListOf<String>()
            session.transport = object : GhosttyTerminalSession.Transport {
                override fun sendInput(data: ByteArray) {
                    sent.add(data.decodeToString())
                }
                override fun sendResize(columns: Int, rows: Int, widthPixels: Int, heightPixels: Int) {}
                override fun close() {}
            }

            // Enter alternate screen.
            session.feedOutput("\u001b[?1049hALT".encodeToByteArray())
            controller.updateFrame()
            assertTrue(controller.scrollsProgram)

            controller.scrollPixels(cellHeight * 1.5f, TerminalController.Cell(2, 2))
            assertEquals(0f, controller.scrollOffsetPx)
            assertEquals(0f, controller.state.scrollOffsetFraction)
            assertTrue(sent.isNotEmpty(), "alt screen scroll should encode arrow key")
            sent.clear()

            // Enable mouse tracking on primary screen.
            session.feedOutput("\u001b[?1049l\u001b[?1000h".encodeToByteArray())
            controller.updateFrame()
            assertTrue(controller.isMouseTracking)

            controller.scrollPixels(-cellHeight * 2f, TerminalController.Cell(1, 1))
            assertEquals(0f, controller.scrollOffsetPx)
            assertEquals(2, sent.size, "mouse tracking should send 2 wheel reports")
        }
    }

    @Test
    fun coordinatesAndPixelRenderingSyncWithScrollOffsetAndOverscan() {
        // Color lines distinctly: lines 0..4 green, line 5 red, lines 6..9 green, line 10 blue, lines 11..14 green.
        val redBg = "\u001b[48;2;255;0;0m"
        val greenBg = "\u001b[48;2;0;255;0m"
        val blueBg = "\u001b[48;2;0;0;255m"
        val reset = "\u001b[0m"
        val output = buildString {
            for (i in 0 until 15) {
                val bg = when (i) {
                    5 -> redBg
                    10 -> blueBg
                    else -> greenBg
                }
                append(bg)
                append("L${i.toString().padStart(2, '0')} https://a.co/x  ")
                append(reset)
                if (i < 14) append("\r\n")
            }
        }

        withController(cols = 20, rows = 5, output = output) { controller, _, cellHeight ->
            // Scroll so viewport shows lines 5..9 (row 0 is red line 5, overscanBelow row 5 is blue line 10).
            controller.scrollPixels(-5f * cellHeight, TerminalController.Cell(0, 0))
            assertEquals(0f, controller.scrollOffsetPx, 0.01f)
            assertEquals(1, controller.render.overscanBelow)

            val glyphs = controller.glyphs!!
            val width = ceil(controller.render.columns * glyphs.cellWidth).toInt()
            val height = controller.render.rows * glyphs.cellHeight

            fun withRenderedPixels(block: (org.jetbrains.skia.Pixmap) -> Unit) {
                Surface.makeRasterN32Premul(width, height).use { surface ->
                    surface.canvas.clear(0xFF000000.toInt())
                    CanvasDrawScope().draw(
                        density = Density(1f),
                        layoutDirection = LayoutDirection.Ltr,
                        canvas = surface.canvas.asComposeCanvas(),
                        size = Size(width.toFloat(), height.toFloat()),
                    ) {
                        drawTerminalContent(controller)
                    }
                    surface.makeImageSnapshot().use { image ->
                        image.peekPixels()!!.use(block)
                    }
                }
            }

            // At scrollOffsetPx == 0: top row is red, bottom row is green (no blue visible).
            withRenderedPixels { atZero ->
                assertEquals(0xFFFF0000.toInt(), atZero.getColor(width - 2, 1), "row 0 should be red")
                assertEquals(0xFF00FF00.toInt(), atZero.getColor(width - 2, height - 2), "row 4 should be green")
            }

            // Shift down by half a row: pure sub-row scroll reveals blue overscan row 5 at the bottom!
            val halfRow = cellHeight / 2f
            controller.rowDrawCache.resetStats()
            controller.scrollPixels(halfRow, TerminalController.Cell(0, 0))
            assertEquals(halfRow, controller.scrollOffsetPx, 0.01f)

            withRenderedPixels { atHalf ->
                assertEquals(0xFFFF0000.toInt(), atHalf.getColor(width - 2, 1), "bottom half of red row 0 still visible at top")
                assertEquals(0xFF0000FF.toInt(), atHalf.getColor(width - 2, height - 2), "blue overscan row 5 revealed at bottom")
            }
            assertEquals(0, controller.rowDrawCache.misses, "sub-row scroll should have 100% RowDrawCache hit rate")

            // Coordinate synchronization checks:
            assertEquals(-halfRow, controller.gridOrigin.y - controller.viewportClipOrigin.y, 0.01f)
            assertEquals(0, controller.cellAt(Offset(1f, 1f)).row)
            assertEquals(1, controller.cellAt(Offset(1f, cellHeight - halfRow + 1f)).row)

            // Selection handles shift up by scrollOffsetPx.
            assertTrue(controller.selectWord(0, 1))
            controller.updateFrame()
            val anchors = assertNotNull(SelectionHandles.anchors(controller))
            assertEquals(
                controller.viewportClipOrigin.y - halfRow + 2f * cellHeight,
                anchors.first.y,
                0.01f,
            )

            // hoveredLink checks viewport clip bounds against viewportClipOrigin, not shifted gridOrigin.
            controller.state.linkHoverUnderlineEnabled = true
            controller.linkModifierPressed = true
            controller.hoveredPosition = Offset(5f * glyphs.cellWidth, -2f)
            assertNull(controller.hoveredLink(), "position above viewport clip must not resolve a link")
            controller.hoveredPosition = Offset(5f * glyphs.cellWidth, cellHeight - halfRow + 2f)
            val hovered = assertNotNull(controller.hoveredLink(), "position inside viewport should resolve shifted row link")
            assertTrue(hovered.uri.startsWith("https://a.co/x"))
        }
    }
}
