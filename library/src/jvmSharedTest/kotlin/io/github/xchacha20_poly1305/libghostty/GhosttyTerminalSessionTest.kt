package io.github.xchacha20_poly1305.libghostty

import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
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

    @Test
    fun resizeForwardsInBandSizeReportWhenMode2048Enabled() {
        val session = GhosttyTerminalSession()
        val sent = ByteArrayOutputStream()
        session.transport = object : GhosttyTerminalSession.Transport {
            override fun sendInput(data: ByteArray) {
                sent.write(data)
            }

            override fun sendResize(columns: Int, rows: Int, widthPixels: Int, heightPixels: Int) {}

            override fun close() {}
        }
        try {
            session.resize(100, 30, 9, 18)
            assertEquals("", sent.toString(Charsets.UTF_8.name()))

            session.feedOutput("\u001b[?2048h".toByteArray(Charsets.UTF_8))
            sent.reset()

            session.resize(120, 40, 10, 20)
            assertEquals("\u001b[48;40;120;800;1200t", sent.toString(Charsets.UTF_8.name()))

            sent.reset()
            session.feedOutput("\u001b[?2048l".toByteArray(Charsets.UTF_8))
            session.resize(80, 24, 9, 18)
            assertEquals("", sent.toString(Charsets.UTF_8.name()))
        } finally {
            session.close()
        }
    }

    @Test
    fun feedOutputUsesRemainingLengthWhenOffsetIsNonZero() {
        val session = GhosttyTerminalSession()
        try {
            val data = "prefixhello".toByteArray(Charsets.UTF_8)
            session.feedOutput(data, offset = 6)
            assertEquals("hello", session.screenText()?.trim())
        } finally {
            session.close()
        }
    }

    @Test
    fun feedOutputZeroLengthDoesNotDispatch() {
        val session = GhosttyTerminalSession()
        val changed = CountDownLatch(1)
        session.attach(object : GhosttyTerminalHost {
            override fun onTerminalChanged() {
                changed.countDown()
            }
        })
        try {
            val data = "hello".toByteArray(Charsets.UTF_8)
            session.feedOutput(data, offset = 2, length = 0)
            session.feedOutput(data, offset = data.size, length = 0)
            session.feedOutput(ByteArray(0))
            assertFalse(changed.await(200, TimeUnit.MILLISECONDS))
            assertEquals("", session.screenText()?.trim())
        } finally {
            session.close()
        }
    }

    @Test
    fun feedOutputRejectsInvalidBounds() {
        val session = GhosttyTerminalSession()
        try {
            val data = "hello".toByteArray(Charsets.UTF_8)
            assertFailsWith<IllegalArgumentException> { session.feedOutput(data, offset = -1, length = 1) }
            assertFailsWith<IllegalArgumentException> { session.feedOutput(data, offset = 0, length = -1) }
            assertFailsWith<IllegalArgumentException> { session.feedOutput(data, offset = 6, length = 0) }
            assertFailsWith<IllegalArgumentException> { session.feedOutput(data, offset = 3, length = 3) }
            assertFailsWith<IllegalArgumentException> { session.feedOutput(data, offset = 1, length = Int.MAX_VALUE) }
            assertFailsWith<IllegalArgumentException> { session.feedOutput(data, offset = 6) }
        } finally {
            session.close()
        }
    }
}
