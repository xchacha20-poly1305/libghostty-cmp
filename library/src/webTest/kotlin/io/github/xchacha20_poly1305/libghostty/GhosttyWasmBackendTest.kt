package io.github.xchacha20_poly1305.libghostty

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GhosttyWasmBackendTest {

    private class RecordingTransport : GhosttyTerminalSession.Transport {
        val inputs = mutableListOf<ByteArray>()
        val resizes = mutableListOf<List<Int>>()
        var closed = false

        override fun sendInput(data: ByteArray) {
            inputs.add(data.copyOf())
        }

        override fun sendResize(columns: Int, rows: Int, widthPixels: Int, heightPixels: Int) {
            resizes.add(listOf(columns, rows, widthPixels, heightPixels))
        }

        override fun close() {
            closed = true
        }
    }

    private class RecordingHost : GhosttyTerminalHost {
        var changed = CompletableDeferred<Unit>()
        var clipboardWrittenText: String? = null

        fun resetChanged() {
            changed = CompletableDeferred()
        }

        override fun onTerminalChanged() {
            changed.complete(Unit)
        }

        override fun onClipboardWritten(text: String) {
            clipboardWrittenText = text
        }
    }

    private suspend fun ensureWasmLoaded() {
        if (!wasmLoaded) {
            GhosttyWebAssembly.load("ghostty-vt.wasm")
            wasmLoaded = true
        }
    }

    private fun GhosttyRenderState.cellText(column: Int, row: Int): String {
        val length = textLength(column, row)
        if (length == 0) return ""
        return rowText(row).concatToString(textOffset(column, row), textOffset(column, row) + length)
    }

    private fun GhosttyRenderState.rowString(row: Int): String = buildString {
        for (col in 0 until columns) {
            val text = cellText(col, row)
            append(text.ifEmpty { " " })
        }
    }.trimEnd()

    @Test
    fun wasmLoadsAndSessionLifecycle() = runTest {
        ensureWasmLoaded()
        val session = GhosttyTerminalSession()
        try {
            assertFalse(session.isFinished)
            assertNull(session.exitStatus.value)
            assertNotNull(session.backgroundColor.value)
            session.feedOutput("ready".encodeToByteArray())
            assertTrue("ready" in assertNotNull(session.screenText()))
            session.finish(42)
            assertTrue(session.isFinished)
            assertEquals(42, session.exitStatus.value)
        } finally {
            session.close()
        }
    }

    @Test
    fun outputAnsiUnicodeScrollbackAndRenderStateSnapshot() = runTest {
        ensureWasmLoaded()
        val session = GhosttyTerminalSession(
            GhosttyTerminalSession.Options(
                columns = 20,
                rows = 6,
                maxScrollbackLines = 50,
                defaultGraphemeCluster = true,
            ),
        )
        try {
            session.feedOutput("\u001b[38;2;255;0;0mred\u001b[0m plain\r\n中文 👨‍👩‍👧".encodeToByteArray())
            val state = GhosttyRenderState()
            assertTrue(session.withTerminal { state.update(it) } == true)
            assertEquals(20, state.columns)
            assertEquals(6, state.rows)
            assertEquals("red plain", state.rowString(0))
            assertEquals(0xFFFF0000.toInt(), state.foreground(0, 0))
            assertEquals(0, state.flags(0, 0) and GhosttyCellFlags.FG_DEFAULT)
            assertEquals(state.defaultForeground, state.foreground(4, 0))
            assertEquals(GhosttyCellFlags.FG_DEFAULT, state.flags(4, 0) and GhosttyCellFlags.FG_DEFAULT)

            assertEquals("中", state.cellText(0, 1))
            assertEquals(GhosttyCellFlags.WIDE, state.flags(0, 1) and GhosttyCellFlags.WIDE)
            assertEquals(GhosttyCellFlags.SPACER, state.flags(1, 1) and GhosttyCellFlags.SPACER)
            assertEquals("👨‍👩‍👧", state.cellText(5, 1))
            assertEquals(GhosttyCellFlags.WIDE, state.flags(5, 1) and GhosttyCellFlags.WIDE)
            assertFalse(session.withTerminal { state.update(it) } == true)

            val screenBeforeScroll = assertNotNull(session.screenText())
            assertTrue("red plain" in screenBeforeScroll)
            assertTrue("中文" in screenBeforeScroll)

            for (i in 1..10) {
                session.feedOutput("\r\nline-$i".encodeToByteArray())
            }
            val screenAfterScroll = assertNotNull(session.screenText())
            assertFalse("red plain" in screenAfterScroll)
            assertTrue("line-10" in screenAfterScroll)

            val transcript = assertNotNull(session.transcriptText())
            assertTrue("red plain" in transcript)
            assertTrue("line-10" in transcript)
        } finally {
            session.close()
        }
    }

    @Test
    fun resizeUpdatesDimensionsAndNotifiesTransport() = runTest {
        ensureWasmLoaded()
        val session = GhosttyTerminalSession()
        val transport = RecordingTransport()
        session.transport = transport
        try {
            session.resize(100, 30, 9, 18)
            assertEquals(100, session.columns)
            assertEquals(30, session.rows)
            assertEquals(listOf(100, 30, 900, 540), transport.resizes.last())

            val state = GhosttyRenderState()
            assertTrue(session.withTerminal { state.update(it) } == true)
            assertEquals(100, state.columns)
            assertEquals(30, state.rows)
        } finally {
            session.close()
        }
        assertTrue(transport.closed)
    }

    @Test
    fun resizeForwardsInBandSizeReportWhenMode2048Enabled() = runTest {
        ensureWasmLoaded()
        val session = GhosttyTerminalSession()
        val transport = RecordingTransport()
        session.transport = transport
        try {
            session.resize(100, 30, 9, 18)
            assertTrue(transport.inputs.isEmpty())

            session.feedOutput("\u001b[?2048h".encodeToByteArray())
            transport.inputs.clear()

            session.resize(120, 40, 10, 20)
            assertEquals(
                listOf("\u001b[48;40;120;800;1200t"),
                transport.inputs.map { it.decodeToString() },
            )

            transport.inputs.clear()
            session.feedOutput("\u001b[?2048l".encodeToByteArray())
            session.resize(80, 24, 9, 18)
            assertTrue(transport.inputs.isEmpty())
        } finally {
            session.close()
        }
    }

    @Test
    fun keyEncodingAndPasteProtection() = runTest {
        ensureWasmLoaded()
        val session = GhosttyTerminalSession()
        val transport = RecordingTransport()
        session.transport = transport
        try {
            session.withTerminal { terminal ->
                assertEquals(
                    "a",
                    terminal.encodeKey(GhosttyKey.KEY_A, GhosttyKeyAction.PRESS, text = "a")?.decodeToString(),
                )
                assertEquals(
                    "\u0001",
                    terminal.encodeKey(GhosttyKey.KEY_A, GhosttyKeyAction.PRESS, GhosttyMods.CTRL)?.decodeToString(),
                )
                assertEquals(
                    "\u001b[A",
                    terminal.encodeKey(GhosttyKey.ARROW_UP, GhosttyKeyAction.PRESS)?.decodeToString(),
                )
                assertNull(terminal.encodeKey(GhosttyKey.KEY_A, GhosttyKeyAction.RELEASE))
            }

            session.feedOutput("\u001b[?1h".encodeToByteArray())
            session.withTerminal { terminal ->
                assertEquals(
                    "\u001bOA",
                    terminal.encodeKey(GhosttyKey.ARROW_UP, GhosttyKeyAction.PRESS)?.decodeToString(),
                )
            }

            assertTrue(GhosttyTerminal.isPasteSafe("hello"))
            assertFalse(GhosttyTerminal.isPasteSafe("a\nb"))

            assertEquals(
                GhosttyTerminalSession.PasteResult.Sent,
                session.paste("hello", GhosttyTerminalSession.PasteProtection.STANDARD),
            )
            assertContentEquals("hello".encodeToByteArray(), transport.inputs.last())

            val standardMultiline = assertIs<GhosttyTerminalSession.PasteResult.NeedsConfirmation>(
                session.paste("a\nb", GhosttyTerminalSession.PasteProtection.STANDARD),
            )
            assertEquals("a\nb", standardMultiline.text)
            assertTrue(standardMultiline.confirm())
            assertFalse(standardMultiline.confirm())
            assertContentEquals("a\rb".encodeToByteArray(), transport.inputs.last())

            session.feedOutput("\u001b[?2004h".encodeToByteArray())
            assertEquals(
                GhosttyTerminalSession.PasteResult.Sent,
                session.paste("a\nb", GhosttyTerminalSession.PasteProtection.STANDARD),
            )
            assertContentEquals("\u001b[200~a\nb\u001b[201~".encodeToByteArray(), transport.inputs.last())

            val strictResult = assertIs<GhosttyTerminalSession.PasteResult.NeedsConfirmation>(
                session.paste("a\nb", GhosttyTerminalSession.PasteProtection.STRICT),
            )
            strictResult.cancel()
            assertFalse(strictResult.confirm())

            assertEquals(
                GhosttyTerminalSession.PasteResult.Sent,
                session.paste("x\ny", GhosttyTerminalSession.PasteProtection.DISABLED),
            )
            assertContentEquals("\u001b[200~x\ny\u001b[201~".encodeToByteArray(), transport.inputs.last())
        } finally {
            session.close()
        }
    }

    @Test
    fun selectionOperations() = runTest {
        ensureWasmLoaded()
        val session = GhosttyTerminalSession()
        try {
            session.feedOutput("hello world\r\nsecond line".encodeToByteArray())
            session.withTerminal { terminal ->
                assertNull(terminal.selectionText())
                assertTrue(terminal.selectWord(7, 0))
                assertEquals("world", terminal.selectionText())
                assertTrue(terminal.select(6, 0, 5, 1))
                assertEquals("world\nsecond", terminal.selectionText())
                assertTrue(terminal.selectAll())
                assertEquals("hello world\nsecond line", terminal.selectionText())
                terminal.clearSelection()
                assertNull(terminal.selectionText())
            }
        } finally {
            session.close()
        }
    }

    @Test
    fun oscEventsTitleBackgroundHyperlinkAndClipboard() = runTest {
        ensureWasmLoaded()
        val session = GhosttyTerminalSession()
        val host = RecordingHost()
        val written = mutableListOf<String>()
        session.attach(host)
        session.clipboard = object : GhosttyClipboard {
            override fun hasText(): Boolean = false
            override fun getText(): String? = null
            override fun setText(text: String) {
                written.add(text)
            }
        }
        try {
            session.feedOutput(
                "\u001b]2;My Terminal\u0007\u001b]11;#204060\u0007\u001b]8;;https://example.com\u001b\\link\u001b]8;;\u001b\\ \u001b]52;c;aGVsbG8=\u001b\\"
                    .encodeToByteArray(),
            )
            host.changed.await()

            assertEquals("My Terminal", session.title.value)
            assertEquals(0xFF204060.toInt(), session.backgroundColor.value)
            assertEquals("https://example.com", session.withTerminal { it.hyperlinkAt(2, 0) })
            assertNull(session.withTerminal { it.hyperlinkAt(5, 0) })
            assertEquals(listOf("hello"), written)
            assertEquals("hello", host.clipboardWrittenText)
        } finally {
            session.close()
        }
    }

    @Test
    fun browserClipboardPolicyHonorsApprovalCallback() = runTest {
        ensureWasmLoaded()
        val deniedClipboard = GhosttyBrowserClipboard(approveProgramWrite = { false })
        assertFalse(deniedClipboard.hasText())
        assertNull(deniedClipboard.getText())
        assertFalse(deniedClipboard.trySetTextForProgram("denied"))

        val approvedTexts = mutableListOf<String>()
        val conditionalClipboard = GhosttyBrowserClipboard(approveProgramWrite = { text ->
            approvedTexts.add(text)
            text == "hello"
        })
        assertFalse(conditionalClipboard.trySetTextForProgram("other"))
        assertTrue(conditionalClipboard.trySetTextForProgram("hello"))
        assertEquals(listOf("other", "hello"), approvedTexts)

        val session = GhosttyTerminalSession()
        val host = RecordingHost()
        session.attach(host)
        session.clipboard = deniedClipboard
        try {
            session.feedOutput("\u001b]52;c;aGVsbG8=\u001b\\".encodeToByteArray())
            host.changed.await()
            assertNull(host.clipboardWrittenText)

            host.resetChanged()
            session.clipboard = GhosttyBrowserClipboard(approveProgramWrite = { true })
            session.feedOutput("\u001b]52;c;aGVsbG8=\u001b\\".encodeToByteArray())
            host.changed.await()
            assertEquals("hello", host.clipboardWrittenText)
        } finally {
            session.close()
        }
    }

    private companion object {
        var wasmLoaded = false
    }
}
