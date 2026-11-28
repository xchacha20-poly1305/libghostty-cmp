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
