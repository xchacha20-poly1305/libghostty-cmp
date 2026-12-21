package io.github.xchacha20_poly1305.libghostty.compose

import androidx.compose.ui.platform.UriHandler
import io.github.xchacha20_poly1305.libghostty.GhosttyClipboard
import io.github.xchacha20_poly1305.libghostty.GhosttyTerminalSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class TerminalDialogLifecycleTest {
    @Test
    fun clipboardReadRespondsFalseImmediatelyWhenDialogsNotAttached() = withController { controller, _, _ ->
        assertFalse(controller.state.dialogsAttached)

        val responses = mutableListOf<Boolean>()
        controller.requestClipboardRead { responses += it }

        assertEquals(listOf(false), responses)
        assertNull(controller.state.dialogRequest)

        controller.showLinkMenu("https://example.com")
        val linkMenu = assertIs<GhosttyTerminalState.DialogRequest.LinkMenu>(controller.state.dialogRequest)

        controller.requestClipboardRead { responses += it }
        assertEquals(listOf(false, false), responses)
        assertSame(linkMenu, controller.state.dialogRequest)
    }

    @Test
    fun showingNewDialogDismissesPreviousUnsafePasteAndClipboardRead() = withController { controller, _, sent ->
        controller.state.dialogsAttached = true

        controller.paste("echo one\necho two")
        val unsafePaste = assertIs<GhosttyTerminalState.DialogRequest.UnsafePaste>(controller.state.dialogRequest)

        val clipboardResponses = mutableListOf<Boolean>()
        controller.requestClipboardRead { clipboardResponses += it }
        val clipboardRead = assertIs<GhosttyTerminalState.DialogRequest.ClipboardRead>(controller.state.dialogRequest)
        assertFalse(unsafePaste.confirmation.confirm())
        assertTrue(sent.isEmpty())
        assertTrue(clipboardResponses.isEmpty())

        controller.showLinkMenu("https://example.com")
        assertIs<GhosttyTerminalState.DialogRequest.LinkMenu>(controller.state.dialogRequest)
        assertEquals(listOf(false), clipboardResponses)

        // Stale callbacks for replaced requests are ignored.
        controller.state.confirmUnsafePaste(unsafePaste)
        controller.state.confirmClipboardRead(clipboardRead, approved = true)
        assertEquals(listOf(false), clipboardResponses)
        assertIs<GhosttyTerminalState.DialogRequest.LinkMenu>(controller.state.dialogRequest)
    }

    @Test
    fun sessionSwitchDismissesAllDialogTypes() = withController { controller, _, sent ->
        controller.state.dialogsAttached = true
        val secondSession = createSessionWithTransport(mutableListOf())
        val thirdSession = createSessionWithTransport(mutableListOf())
        val fourthSession = createSessionWithTransport(mutableListOf())
        try {
            controller.paste("rm -rf /\n")
            val unsafePaste = assertIs<GhosttyTerminalState.DialogRequest.UnsafePaste>(controller.state.dialogRequest)
            controller.attach(secondSession)
            assertNull(controller.state.dialogRequest)
            assertFalse(unsafePaste.confirmation.confirm())
            assertTrue(sent.isEmpty())

            val clipboardResponses = mutableListOf<Boolean>()
            controller.requestClipboardRead { clipboardResponses += it }
            assertIs<GhosttyTerminalState.DialogRequest.ClipboardRead>(controller.state.dialogRequest)
            controller.attach(thirdSession)
            assertNull(controller.state.dialogRequest)
            assertEquals(listOf(false), clipboardResponses)

            controller.showLinkMenu("https://example.com")
            assertIs<GhosttyTerminalState.DialogRequest.LinkMenu>(controller.state.dialogRequest)
            controller.attach(fourthSession)
            assertNull(controller.state.dialogRequest)
        } finally {
            controller.attach(null)
            secondSession.close()
            thirdSession.close()
            fourthSession.close()
        }
    }

    @Test
    fun disposeDismissesAllDialogTypesEvenWithoutSession() = withController { controller, _, sent ->
        controller.state.dialogsAttached = true

        controller.paste("line1\nline2")
        val unsafePaste = assertIs<GhosttyTerminalState.DialogRequest.UnsafePaste>(controller.state.dialogRequest)
        controller.dispose()
        assertNull(controller.state.dialogRequest)
        assertFalse(unsafePaste.confirmation.confirm())
        assertTrue(sent.isEmpty())

        // Also when session is already detached (null).
        controller.attach(null)
        val clipboardResponses = mutableListOf<Boolean>()
        controller.requestClipboardRead { clipboardResponses += it }
        assertIs<GhosttyTerminalState.DialogRequest.ClipboardRead>(controller.state.dialogRequest)
        controller.dispose()
        assertNull(controller.state.dialogRequest)
        assertEquals(listOf(false), clipboardResponses)

        controller.showLinkMenu("https://example.com")
        assertIs<GhosttyTerminalState.DialogRequest.LinkMenu>(controller.state.dialogRequest)
        controller.dispose()
        assertNull(controller.state.dialogRequest)
    }

    @Test
    fun confirmAndActionHelpersClearDialogAndRunOnce() = withController { controller, openedUrls, sent ->
        controller.state.dialogsAttached = true

        controller.paste("hello\nworld")
        val unsafePaste = assertIs<GhosttyTerminalState.DialogRequest.UnsafePaste>(controller.state.dialogRequest)
        controller.state.confirmUnsafePaste(unsafePaste)
        assertNull(controller.state.dialogRequest)
        assertEquals(1, sent.size)
        controller.state.confirmUnsafePaste(unsafePaste)
        assertEquals(1, sent.size)

        val clipboardResponses = mutableListOf<Boolean>()
        controller.requestClipboardRead { clipboardResponses += it }
        val clipboardRead = assertIs<GhosttyTerminalState.DialogRequest.ClipboardRead>(controller.state.dialogRequest)
        controller.state.confirmClipboardRead(clipboardRead, approved = true)
        assertNull(controller.state.dialogRequest)
        assertEquals(listOf(true), clipboardResponses)
        controller.state.confirmClipboardRead(clipboardRead, approved = false)
        assertEquals(listOf(true), clipboardResponses)

        controller.showLinkMenu("https://example.com/open")
        val openRequest = assertIs<GhosttyTerminalState.DialogRequest.LinkMenu>(controller.state.dialogRequest)
        controller.state.openLink(openRequest)
        assertNull(controller.state.dialogRequest)
        assertEquals(listOf("https://example.com/open"), openedUrls)
        controller.state.openLink(openRequest)
        assertEquals(listOf("https://example.com/open"), openedUrls)
    }

    private fun createSessionWithTransport(sent: MutableList<ByteArray>): GhosttyTerminalSession {
        val session = GhosttyTerminalSession(GhosttyTerminalSession.Options(columns = 60, rows = 3))
        session.transport = object : GhosttyTerminalSession.Transport {
            override fun sendInput(data: ByteArray) {
                sent += data
            }

            override fun sendResize(columns: Int, rows: Int, widthPixels: Int, heightPixels: Int) {}

            override fun close() {}
        }
        return session
    }

    private fun withController(
        block: (TerminalController, MutableList<String>, MutableList<ByteArray>) -> Unit,
    ) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val sent = mutableListOf<ByteArray>()
        val openedUrls = mutableListOf<String>()
        val copied = mutableListOf<String>()
        val session = createSessionWithTransport(sent)
        val controller = TerminalController(GhosttyTerminalState(), scope)
        controller.clipboard = object : GhosttyClipboard {
            override fun hasText(): Boolean = copied.isNotEmpty()
            override fun getText(): String? = copied.lastOrNull()
            override fun setText(text: String) {
                copied += text
            }
        }
        controller.uriHandler = object : UriHandler {
            override fun openUri(uri: String) {
                openedUrls += uri
            }
        }
        try {
            controller.attach(session)
            block(controller, openedUrls, sent)
        } finally {
            controller.attach(null)
            controller.dispose()
            scope.cancel()
            session.close()
        }
    }
}
