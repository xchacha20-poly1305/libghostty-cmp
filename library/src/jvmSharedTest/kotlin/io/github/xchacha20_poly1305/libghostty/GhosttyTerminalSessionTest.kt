package io.github.xchacha20_poly1305.libghostty

import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GhosttyTerminalSessionTest {

    @Test
    fun clipboardReadWithoutApprovalAnswersEmptyClipboard() {
        val session = GhosttyTerminalSession()
        session.clipboard = object : GhosttyClipboard {
            override fun hasText() = true

            override fun getText() = "secret"

            override fun setText(text: String) {}
        }
        val sent = ByteArrayOutputStream()
        session.transport = object : GhosttyTerminalSession.Transport {
            override fun sendInput(data: ByteArray) {
                sent.write(data)
            }

            override fun sendResize(columns: Int, rows: Int, widthPixels: Int, heightPixels: Int) {}

            override fun close() {}
        }
        try {
            session.feedOutput("\u001b]52;c;?\u001b\\".toByteArray(Charsets.UTF_8))
            assertEquals("\u001b]52;c;\u001b\\", sent.toString(Charsets.UTF_8.name()))
        } finally {
            session.close()
        }
    }

    @Test
    fun osc52WriteNotifiesHostWhenClipboardIsSet() {
        val session = GhosttyTerminalSession()
        var writtenToClipboard: String? = null
        var notifiedToHost: String? = null
        val done = CountDownLatch(1)
        session.clipboard = object : GhosttyClipboard {
            override fun hasText() = false
            override fun getText(): String? = null
            override fun setText(text: String) {
                writtenToClipboard = text
            }
        }
        session.attach(object : GhosttyTerminalHost {
            override fun onClipboardWritten(text: String) {
                notifiedToHost = text
            }

            override fun onTerminalChanged() {
                done.countDown()
            }
        })
        try {
            session.feedOutput("\u001b]52;c;aGVsbG8=\u001b\\".toByteArray(Charsets.UTF_8))
            assertTrue(done.await(5, TimeUnit.SECONDS))
            assertEquals("hello", writtenToClipboard)
            assertEquals("hello", notifiedToHost)
        } finally {
            session.close()
        }
    }

    @Test
    fun osc52WriteDoesNotNotifyHostWithoutClipboard() {
        val session = GhosttyTerminalSession()
        var notifiedToHost: String? = null
        val done = CountDownLatch(1)
        session.attach(object : GhosttyTerminalHost {
            override fun onClipboardWritten(text: String) {
                notifiedToHost = text
            }

            override fun onTerminalChanged() {
                done.countDown()
            }
        })
        try {
            session.feedOutput("\u001b]52;c;aGVsbG8=\u001b\\".toByteArray(Charsets.UTF_8))
            assertTrue(done.await(5, TimeUnit.SECONDS))
            assertNull(notifiedToHost)
        } finally {
            session.close()
        }
    }
}
