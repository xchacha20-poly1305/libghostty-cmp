package io.github.xchacha20_poly1305.libghostty.compose

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import io.github.xchacha20_poly1305.libghostty.GhosttyClipboard
import io.github.xchacha20_poly1305.libghostty.GhosttyTerminalSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TerminalCopyOnSelectTest {
    @Test
    fun copyOnSelectDefaultsToDisabled() {
        assertFalse(GhosttyTerminalState().copyOnSelectEnabled)
    }

    @Test
    fun selectAllCopiesOnlyWhenEnabledAndKeepsSelectionActive() = withController("hello world") { controller, copied ->
        controller.selectAll()
        assertTrue(controller.selectionActive)
        assertEquals(emptyList(), copied)

        controller.clearSelection()
        controller.state.copyOnSelectEnabled = true
        controller.selectAll()
        assertTrue(controller.selectionActive)
        assertEquals(listOf("hello world"), copied)
    }

    @Test
    fun copySelectionIfEnabledCopiesAndPreservesSelectionWhileExplicitCopyClears() = withController(
        "hello world",
    ) { controller, copied ->
        assertTrue(controller.selectWord(1, 0))
        controller.copySelectionIfEnabled()
        assertEquals(emptyList(), copied)
        assertTrue(controller.selectionActive)

        controller.state.copyOnSelectEnabled = true
        controller.copySelectionIfEnabled()
        assertEquals(listOf("hello"), copied)
        assertTrue(controller.selectionActive)

        controller.copySelection()
        assertEquals(listOf("hello", "hello"), copied)
        assertFalse(controller.selectionActive)
    }

    @Test
    fun onCopiedFiresForAllCopySourcesWhenSet() = withController("hello world") { controller, copied ->
        val notified = mutableListOf<Pair<String, GhosttyCopySource>>()
        controller.onCopied = { text, source -> notified += text to source }

        assertTrue(controller.selectWord(1, 0))
        controller.copySelectionIfEnabled()
        assertEquals(emptyList(), notified)

        controller.state.copyOnSelectEnabled = true
        controller.copySelectionIfEnabled()
        assertEquals(listOf("hello" to GhosttyCopySource.COPY_ON_SELECT), notified)

        controller.selectAll()
        assertEquals(
            listOf(
                "hello" to GhosttyCopySource.COPY_ON_SELECT,
                "hello world" to GhosttyCopySource.COPY_ON_SELECT,
            ),
            notified,
        )

        controller.copySelection()
        assertEquals(
            listOf(
                "hello" to GhosttyCopySource.COPY_ON_SELECT,
                "hello world" to GhosttyCopySource.COPY_ON_SELECT,
                "hello world" to GhosttyCopySource.SELECTION,
            ),
            notified,
        )

        controller.showLinkMenu("https://example.com")
        val linkMenu = controller.state.dialogRequest as GhosttyTerminalState.DialogRequest.LinkMenu
        linkMenu.copyUrl()
        assertEquals(
            listOf(
                "hello" to GhosttyCopySource.COPY_ON_SELECT,
                "hello world" to GhosttyCopySource.COPY_ON_SELECT,
                "hello world" to GhosttyCopySource.SELECTION,
                "https://example.com" to GhosttyCopySource.LINK,
            ),
            notified,
        )

        controller.onClipboardWritten("from osc52")
        assertEquals(
            listOf(
                "hello" to GhosttyCopySource.COPY_ON_SELECT,
                "hello world" to GhosttyCopySource.COPY_ON_SELECT,
                "hello world" to GhosttyCopySource.SELECTION,
                "https://example.com" to GhosttyCopySource.LINK,
                "from osc52" to GhosttyCopySource.PROGRAM,
            ),
            notified,
        )
        assertEquals(
            listOf("hello", "hello world", "hello world", "https://example.com"),
            copied,
        )
    }

    @Test
    fun copyingWithoutOnCopiedCallbackStillWritesClipboard() = withController("hello world") { controller, copied ->
        controller.onCopied = null
        assertTrue(controller.selectWord(1, 0))
        controller.copySelection()
        assertEquals(listOf("hello"), copied)
    }

    private fun withController(
        output: String,
        block: (TerminalController, MutableList<String>) -> Unit,
    ) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val session = GhosttyTerminalSession(GhosttyTerminalSession.Options(columns = 60, rows = 3))
        val copied = mutableListOf<String>()
        val controller = TerminalController(GhosttyTerminalState(), scope)
        controller.clipboard = object : GhosttyClipboard {
            override fun hasText(): Boolean = copied.isNotEmpty()
            override fun getText(): String? = copied.lastOrNull()
            override fun setText(text: String) {
                copied += text
            }
        }
        controller.textToolbar = object : TextToolbar {
            override val status: TextToolbarStatus = TextToolbarStatus.Hidden
            override fun showMenu(
                rect: Rect,
                onCopyRequested: (() -> Unit)?,
                onPasteRequested: (() -> Unit)?,
                onCutRequested: (() -> Unit)?,
                onSelectAllRequested: (() -> Unit)?,
            ) {}

            override fun hide() {}
        }
        try {
            controller.attach(session)
            session.feedOutput(output.encodeToByteArray())
            session.withTerminal { controller.render.update(it) }
            block(controller, copied)
        } finally {
            controller.attach(null)
            scope.cancel()
            session.close()
        }
    }
}
