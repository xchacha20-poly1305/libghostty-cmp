package io.github.xchacha20_poly1305.libghostty

import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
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

    @Test
    fun clipboardReadAskPromptsAndApprovalSwitchesToAllow() {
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
        val promptCount = AtomicInteger(0)
        var pendingRespond: ((Boolean) -> Unit)? = null
        val prompted = CountDownLatch(1)
        var changedLatch = CountDownLatch(1)
        session.attach(object : GhosttyTerminalHost {
            override fun requestClipboardRead(respond: (approved: Boolean) -> Unit) {
                promptCount.incrementAndGet()
                pendingRespond = respond
                prompted.countDown()
            }

            override fun onTerminalChanged() {
                changedLatch.countDown()
            }
        })
        try {
            assertEquals(GhosttyTerminalSession.ClipboardReadPolicy.ASK, session.clipboardReadPolicy)
            session.feedOutput("\u001b]52;c;?\u001b\\".toByteArray(Charsets.UTF_8))
            assertEquals("\u001b]52;c;\u001b\\", sent.toString(Charsets.UTF_8.name()))
            assertTrue(prompted.await(5, TimeUnit.SECONDS))
            assertEquals(1, promptCount.get())

            // A second read while a prompt is still pending must not trigger another prompt.
            sent.reset()
            changedLatch = CountDownLatch(1)
            session.feedOutput("\u001b]52;c;?\u001b\\".toByteArray(Charsets.UTF_8))
            assertEquals("\u001b]52;c;\u001b\\", sent.toString(Charsets.UTF_8.name()))
            assertTrue(changedLatch.await(5, TimeUnit.SECONDS))
            assertEquals(1, promptCount.get())

            // Approving switches policy to ALLOW and allows subsequent reads.
            assertNotNull(pendingRespond).invoke(true)
            assertEquals(GhosttyTerminalSession.ClipboardReadPolicy.ALLOW, session.clipboardReadPolicy)
            sent.reset()
            session.feedOutput("\u001b]52;c;?\u001b\\".toByteArray(Charsets.UTF_8))
            val expected = Base64.getEncoder().encodeToString("secret".toByteArray(Charsets.UTF_8))
            assertEquals("\u001b]52;c;$expected\u001b\\", sent.toString(Charsets.UTF_8.name()))

            // Changing policy back to DENY immediately blocks further reads.
            session.clipboardReadPolicy = GhosttyTerminalSession.ClipboardReadPolicy.DENY
            sent.reset()
            session.feedOutput("\u001b]52;c;?\u001b\\".toByteArray(Charsets.UTF_8))
            assertEquals("\u001b]52;c;\u001b\\", sent.toString(Charsets.UTF_8.name()))
        } finally {
            session.close()
        }
    }

    @Test
    fun clipboardReadDenyDoesNotPrompt() {
        val session = GhosttyTerminalSession()
        session.clipboardReadPolicy = GhosttyTerminalSession.ClipboardReadPolicy.DENY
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
        val promptCount = AtomicInteger(0)
        val changed = CountDownLatch(1)
        session.attach(object : GhosttyTerminalHost {
            override fun requestClipboardRead(respond: (approved: Boolean) -> Unit) {
                promptCount.incrementAndGet()
                respond(true)
            }

            override fun onTerminalChanged() {
                changed.countDown()
            }
        })
        try {
            session.feedOutput("\u001b]52;c;?\u001b\\".toByteArray(Charsets.UTF_8))
            assertTrue(changed.await(5, TimeUnit.SECONDS))
            assertEquals("\u001b]52;c;\u001b\\", sent.toString(Charsets.UTF_8.name()))
            assertEquals(0, promptCount.get())
        } finally {
            session.close()
        }
    }

    @Test
    fun clipboardReadAllowReadsWithoutPrompting() {
        val session = GhosttyTerminalSession()
        session.clipboardReadPolicy = GhosttyTerminalSession.ClipboardReadPolicy.ALLOW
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
        val promptCount = AtomicInteger(0)
        val changed = CountDownLatch(1)
        session.attach(object : GhosttyTerminalHost {
            override fun requestClipboardRead(respond: (approved: Boolean) -> Unit) {
                promptCount.incrementAndGet()
                respond(false)
            }

            override fun onTerminalChanged() {
                changed.countDown()
            }
        })
        try {
            session.feedOutput("\u001b]52;c;?\u001b\\".toByteArray(Charsets.UTF_8))
            assertTrue(changed.await(5, TimeUnit.SECONDS))
            val expected = Base64.getEncoder().encodeToString("secret".toByteArray(Charsets.UTF_8))
            assertEquals("\u001b]52;c;$expected\u001b\\", sent.toString(Charsets.UTF_8.name()))
            assertEquals(0, promptCount.get())
        } finally {
            session.close()
        }
    }

    @Test
    fun clipboardReadPromptCancelledOnDetach() {
        val session = GhosttyTerminalSession()
        var pendingRespond: ((Boolean) -> Unit)? = null
        var prompted = CountDownLatch(1)
        val promptCount = AtomicInteger(0)
        val host = object : GhosttyTerminalHost {
            override fun requestClipboardRead(respond: (approved: Boolean) -> Unit) {
                promptCount.incrementAndGet()
                pendingRespond = respond
                prompted.countDown()
            }
        }
        session.attach(host)
        try {
            session.feedOutput("\u001b]52;c;?\u001b\\".toByteArray(Charsets.UTF_8))
            assertTrue(prompted.await(5, TimeUnit.SECONDS))
            session.detach(host)

            // Late approval from the detached prompt must be ignored.
            assertNotNull(pendingRespond).invoke(true)
            assertEquals(GhosttyTerminalSession.ClipboardReadPolicy.ASK, session.clipboardReadPolicy)

            // Re-attaching allows a fresh prompt.
            prompted = CountDownLatch(1)
            session.attach(host)
            session.feedOutput("\u001b]52;c;?\u001b\\".toByteArray(Charsets.UTF_8))
            assertTrue(prompted.await(5, TimeUnit.SECONDS))
            assertEquals(2, promptCount.get())
        } finally {
            session.close()
        }
    }

    @Test
    fun clipboardReadPromptCancelledOnPolicyChange() {
        val session = GhosttyTerminalSession()
        var pendingRespond: ((Boolean) -> Unit)? = null
        val prompted = CountDownLatch(1)
        session.attach(object : GhosttyTerminalHost {
            override fun requestClipboardRead(respond: (approved: Boolean) -> Unit) {
                pendingRespond = respond
                prompted.countDown()
            }
        })
        try {
            session.feedOutput("\u001b]52;c;?\u001b\\".toByteArray(Charsets.UTF_8))
            assertTrue(prompted.await(5, TimeUnit.SECONDS))
            session.clipboardReadPolicy = GhosttyTerminalSession.ClipboardReadPolicy.DENY

            // Late approval from the cancelled prompt must not override DENY.
            assertNotNull(pendingRespond).invoke(true)
            assertEquals(GhosttyTerminalSession.ClipboardReadPolicy.DENY, session.clipboardReadPolicy)
        } finally {
            session.close()
        }
    }

    @Test
    fun clipboardReadPromptCancelledOnClose() {
        val session = GhosttyTerminalSession()
        var pendingRespond: ((Boolean) -> Unit)? = null
        val prompted = CountDownLatch(1)
        session.attach(object : GhosttyTerminalHost {
            override fun requestClipboardRead(respond: (approved: Boolean) -> Unit) {
                pendingRespond = respond
                prompted.countDown()
            }
        })
        session.feedOutput("\u001b]52;c;?\u001b\\".toByteArray(Charsets.UTF_8))
        assertTrue(prompted.await(5, TimeUnit.SECONDS))
        session.close()

        assertNotNull(pendingRespond).invoke(true)
        assertEquals(GhosttyTerminalSession.ClipboardReadPolicy.ASK, session.clipboardReadPolicy)
    }
}
