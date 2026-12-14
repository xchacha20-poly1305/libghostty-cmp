package io.github.xchacha20_poly1305.libghostty.compose

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.platform.registerSkikoComposeImplementation
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import io.github.xchacha20_poly1305.libghostty.GhosttyClipboard
import io.github.xchacha20_poly1305.libghostty.GhosttyRenderState
import io.github.xchacha20_poly1305.libghostty.GhosttyTerminalSession
import io.github.xchacha20_poly1305.libghostty.GhosttyTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.jetbrains.skia.Surface
import kotlin.math.ceil
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(InternalComposeUiApi::class)
class RowDrawCacheTest {

    private fun drawFrame(
        render: GhosttyRenderState,
        glyphs: GlyphPainter,
        cache: RowDrawCache?,
        linkCells: IntRange? = null,
        density: Float = 1f,
    ): ByteArray {
        val width = ceil(render.columns * glyphs.cellWidth).toInt().coerceAtLeast(1)
        val height = (render.rows * glyphs.cellHeight).coerceAtLeast(1)
        return Surface.makeRasterN32Premul(width, height).use { surface ->
            surface.canvas.clear(render.defaultBackground)
            CanvasDrawScope().draw(
                density = Density(density),
                layoutDirection = LayoutDirection.Ltr,
                canvas = surface.canvas.asComposeCanvas(),
                size = Size(width.toFloat(), height.toFloat()),
            ) {
                drawBackgrounds(render, glyphs.cellWidth, glyphs.cellHeight.toFloat())
                drawText(
                    render = render,
                    glyphs = glyphs,
                    cellWidth = glyphs.cellWidth,
                    cellHeight = glyphs.cellHeight.toFloat(),
                    linkCells = linkCells,
                    rowCache = cache,
                )
            }
            surface.makeImageSnapshot().use { image ->
                checkNotNull(image.encodeToData()).use { it.bytes }
            }
        }
    }

    @Test
    fun singleRowUpdateRebuildsExactlyOneRow() {
        registerSkikoComposeImplementation()
        val cols = 60
        val rows = 12
        val session = GhosttyTerminalSession(GhosttyTerminalSession.Options(cols, rows))
        val cache = RowDrawCache()
        try {
            val glyphs = GlyphPainter(FontFamily.Monospace, 14f, createFontFamilyResolver())
            val render = GhosttyRenderState()
            session.feedOutput(buildString {
                repeat(rows) { r -> append("\u001b[${r + 1};1Hline $r initial content") }
                append("\u001b[4;1H")
            }.encodeToByteArray())
            session.withTerminal { render.update(it) }

            // Initial render populates all rows.
            drawFrame(render, glyphs, cache)
            assertEquals(0, cache.hits)
            assertEquals(rows, cache.misses)

            // Edit a single cell on row 3 (where the cursor already sits).
            session.feedOutput("\u001b[4;1HX".encodeToByteArray())
            session.withTerminal { render.update(it) }

            cache.resetStats()
            val cached = drawFrame(render, glyphs, cache)
            assertEquals(1, cache.misses, "single-row edit should rebuild exactly 1 row")
            assertEquals(rows - 1, cache.hits, "single-row edit should reuse rows - 1 rows")

            val uncached = drawFrame(render, glyphs, cache = null)
            assertContentEquals(uncached, cached)
        } finally {
            cache.dispose()
            session.close()
        }
    }

    @Test
    fun oneRowScrollReusesVisibleRowsAndRebuildsOnlyNewRow() {
        registerSkikoComposeImplementation()
        val cols = 60
        val rows = 10
        val session = GhosttyTerminalSession(
            GhosttyTerminalSession.Options(cols, rows, maxScrollbackLines = 200),
        )
        val cache = RowDrawCache()
        try {
            val glyphs = GlyphPainter(FontFamily.Monospace, 14f, createFontFamilyResolver())
            val render = GhosttyRenderState()
            session.feedOutput(buildString {
                repeat(40) { i -> append("scrollback row $i abcdefghijklmnop\r\n") }
            }.encodeToByteArray())
            session.withTerminal {
                it.scroll(-10)
                render.update(it)
            }

            drawFrame(render, glyphs, cache)
            assertEquals(rows, cache.misses)

            // Scroll down by 1 row: rows 0..8 were rows 1..9, only row 9 is new.
            session.withTerminal {
                it.scroll(1)
                render.update(it)
            }
            cache.resetStats()
            val cached = drawFrame(render, glyphs, cache)
            assertEquals(1, cache.misses, "1-row scroll should rebuild only 1 new row")
            assertEquals(rows - 1, cache.hits, "1-row scroll should reuse rows - 1 rows")

            val uncached = drawFrame(render, glyphs, cache = null)
            assertContentEquals(uncached, cached)
        } finally {
            cache.dispose()
            session.close()
        }
    }

    @Test
    fun longScrollKeepsCacheBounded() {
        registerSkikoComposeImplementation()
        val cols = 40
        val rows = 10
        val session = GhosttyTerminalSession(
            GhosttyTerminalSession.Options(cols, rows, maxScrollbackLines = 2_000),
        )
        val cache = RowDrawCache()
        try {
            val glyphs = GlyphPainter(FontFamily.Monospace, 14f, createFontFamilyResolver())
            val render = GhosttyRenderState()
            repeat(1_100) { i ->
                session.feedOutput("line $i payload\r\n".encodeToByteArray())
                if (i % 10 == 0) {
                    session.withTerminal { render.update(it) }
                    drawFrame(render, glyphs, cache)
                    assertTrue(
                        cache.size <= cache.maxEntries,
                        "cache size ${cache.size} exceeded bound ${cache.maxEntries}",
                    )
                }
            }
            assertEquals(128, cache.maxEntries)
            assertTrue(cache.size <= cache.maxEntries)
        } finally {
            cache.dispose()
            session.close()
        }
    }

    @Test
    fun invalidatesOnThemeSelectionFontHoverResizeAltScreenAndSessionSwitch() {
        registerSkikoComposeImplementation()
        val cols = 50
        val rows = 8
        val session = GhosttyTerminalSession(
            GhosttyTerminalSession.Options(cols, rows, defaultGraphemeCluster = true),
        )
        val cache = RowDrawCache()
        try {
            val resolver = createFontFamilyResolver()
            val glyphs14 = GlyphPainter(FontFamily.Monospace, 14f, resolver)
            val glyphs18 = GlyphPainter(FontFamily.Monospace, 18f, resolver)
            val render = GhosttyRenderState()

            session.feedOutput(buildString {
                repeat(rows) { r ->
                    append("\u001b[${r + 1};1Hrow $r https://example.com \u001b[31mcolor\u001b[0m")
                }
            }.encodeToByteArray())
            session.withTerminal { render.update(it) }
            drawFrame(render, glyphs14, cache)

            // 1. Theme / palette change invalidates cached rows.
            session.setTheme(
                GhosttyTheme(
                    foreground = 0xFF112233.toInt(),
                    background = 0xFFEEEEEE.toInt(),
                    cursorColor = null,
                    selectionBackground = null,
                    selectionForeground = null,
                    palette = List(256) { null },
                ),
            )
            session.withTerminal { render.update(it) }
            cache.resetStats()
            val afterTheme = drawFrame(render, glyphs14, cache)
            assertEquals(rows, cache.misses, "theme change must rebuild all rows")
            assertContentEquals(drawFrame(render, glyphs14, cache = null), afterTheme)

            // 2. Selection change invalidates affected rows.
            session.withTerminal {
                assertTrue(it.selectWord(0, 1))
                render.update(it)
            }
            cache.resetStats()
            val afterSelect = drawFrame(render, glyphs14, cache)
            assertTrue(cache.misses >= 1, "selection change must rebuild selected row")
            assertContentEquals(drawFrame(render, glyphs14, cache = null), afterSelect)

            // 3. Hovered link bypasses cache on the hovered row without evicting other rows.
            val linkRange = (2 * cols + 6)..(2 * cols + 24)
            cache.resetStats()
            val withHover = drawFrame(render, glyphs14, cache, linkCells = linkRange)
            assertEquals(1, cache.misses, "hovered link row must bypass cache")
            assertEquals(rows - 1, cache.hits, "non-hovered rows must remain cached")
            assertContentEquals(drawFrame(render, glyphs14, cache = null, linkCells = linkRange), withHover)

            // Unhovering immediately reuses the cached row.
            cache.resetStats()
            val afterUnhover = drawFrame(render, glyphs14, cache, linkCells = null)
            assertEquals(0, cache.misses)
            assertEquals(rows, cache.hits)
            assertContentEquals(drawFrame(render, glyphs14, cache = null), afterUnhover)

            // 4. Font size change clears cache and rebuilds all rows.
            cache.resetStats()
            val afterFont = drawFrame(render, glyphs18, cache)
            assertEquals(rows, cache.misses, "font change must rebuild all rows")
            assertContentEquals(drawFrame(render, glyphs18, cache = null), afterFont)

            // 5. Density change clears cache and rebuilds all rows.
            cache.resetStats()
            val afterDensity = drawFrame(render, glyphs18, cache, density = 2f)
            assertEquals(rows, cache.misses, "density change must rebuild all rows")
            assertContentEquals(drawFrame(render, glyphs18, cache = null, density = 2f), afterDensity)

            // 6. Alt-screen switch invalidates and renders cleanly.
            session.feedOutput("\u001b[?1049h\u001b[1;1HALT SCREEN".encodeToByteArray())
            session.withTerminal { render.update(it) }
            cache.resetStats()
            val altPixels = drawFrame(render, glyphs18, cache, density = 2f)
            assertTrue(cache.misses >= 1)
            assertContentEquals(drawFrame(render, glyphs18, cache = null, density = 2f), altPixels)
            session.feedOutput("\u001b[?1049l".encodeToByteArray())
            session.withTerminal { render.update(it) }
            val restoredPixels = drawFrame(render, glyphs18, cache, density = 2f)
            assertContentEquals(drawFrame(render, glyphs18, cache = null, density = 2f), restoredPixels)

            // 7. Resize (columns change) clears cache and rebuilds.
            session.resize(cols + 10, rows, glyphs18.cellWidth.toInt(), glyphs18.cellHeight)
            session.withTerminal { render.update(it) }
            cache.resetStats()
            val afterResize = drawFrame(render, glyphs18, cache, density = 2f)
            assertEquals(rows, cache.misses, "column resize must rebuild all rows")
            assertContentEquals(drawFrame(render, glyphs18, cache = null, density = 2f), afterResize)

            // 8. Session switch via TerminalController clears cache.
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val otherSession = GhosttyTerminalSession(GhosttyTerminalSession.Options(cols, rows))
            try {
                val controller = TerminalController(GhosttyTerminalState(), scope)
                controller.clipboard = object : GhosttyClipboard {
                    override fun hasText(): Boolean = false
                    override fun getText(): String? = null
                    override fun setText(text: String) = Unit
                }
                controller.setFont(FontFamily.Monospace, 14f, resolver)
                controller.attach(session)
                session.withTerminal { controller.render.update(it) }
                drawFrame(controller.render, controller.glyphs!!, controller.rowDrawCache)
                assertTrue(controller.rowDrawCache.size > 0)

                controller.attach(otherSession)
                assertEquals(0, controller.rowDrawCache.size, "attaching a new session must clear row draw cache")
                controller.dispose()
            } finally {
                otherSession.close()
                scope.cancel()
            }
        } finally {
            cache.dispose()
            session.close()
        }
    }

    @Test
    fun cachedRenderingMatchesUncachedPixelsAcrossAllStylesAndDecorations() {
        registerSkikoComposeImplementation()
        val cols = 72
        val rows = 6
        val session = GhosttyTerminalSession(
            GhosttyTerminalSession.Options(cols, rows, defaultGraphemeCluster = true),
        )
        val cache = RowDrawCache()
        try {
            val content = buildString {
                append("\u001b[1;1Hfn main() -> bool { a != b && fi === <= >= ::   end }")
                append("\u001b[2;1H\u001b[1mBOLD\u001b[0m \u001b[3mITALIC\u001b[0m \u001b[1;3mBI\u001b[0m \u001b[2mFAINT\u001b[0m \u001b[7mINV\u001b[0m")
                append("\u001b[3;1H\u001b[31;4msingle\u001b[0m \u001b[32;4:2mdouble\u001b[0m \u001b[33;4:3mcurly\u001b[0m \u001b[34;4:4mdot\u001b[0m \u001b[35;4:5mdash\u001b[0m \u001b[36;9mstrike\u001b[0m")
                append("\u001b[4;1Hascii 中日한글 e\u0301 👩‍💻 😀 \u001b[8mhidden\u001b[0m tail")
                append("\u001b[5;1H\u001b[4munder lined  spaces\u001b[0m https://example.com")
                append("\u001b[6;1H\u001b[36m漢a b\u001b[35mc d\u001b[0m")
            }
            session.feedOutput(content.encodeToByteArray())
            val render = GhosttyRenderState()
            session.withTerminal { render.update(it) }

            val glyphs = GlyphPainter(FontFamily.Monospace, 14f, createFontFamilyResolver())
            val hoveredLink = (4 * cols + 20)..(4 * cols + 38)

            val uncached = drawFrame(render, glyphs, cache = null, linkCells = hoveredLink)
            val cachedMiss = drawFrame(render, glyphs, cache = cache, linkCells = hoveredLink)
            val cachedHit = drawFrame(render, glyphs, cache = cache, linkCells = hoveredLink)

            assertContentEquals(uncached, cachedMiss, "cached miss frame must match uncached pixel-for-pixel")
            assertContentEquals(uncached, cachedHit, "cached hit frame must match uncached pixel-for-pixel")
        } finally {
            cache.dispose()
            session.close()
        }
    }
}
