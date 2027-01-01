package io.github.xchacha20_poly1305.libghostty.compose

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.test.filters.SdkSuppress
import io.github.xchacha20_poly1305.libghostty.GhosttyTerminalSession
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@SdkSuppress(minSdkVersion = 29)
class TerminalScrollTest {
    @Test
    fun logRowsReappearWhenScrolledBackIntoView() = runComposeUiTest {
        val state = GhosttyTerminalState()
        setContent {
            val session = remember { GhosttyTerminalSession() }
            DisposableEffect(session) {
                val logs = buildString {
                    append("\u001b[?25l")
                    repeat(100) {
                        append("\u001b[36mINFO\u001b[0m log row $it\r\n")
                    }
                }
                session.feedOutput(logs.encodeToByteArray())
                onDispose {
                    session.close()
                }
            }
            GhosttyTerminal(
                session = session,
                state = state,
                modifier = Modifier
                    .size(280.dp, 200.dp)
                    .testTag("terminal"),
                contentPadding = PaddingValues(vertical = 24.dp),
                focusOnAttach = false,
            )
        }
        val terminal = onNodeWithTag("terminal")
        fun capture() = terminal.captureToImage().asAndroidBitmap()

        waitUntil { state.scrollbar.offset > 0 }
        val bottom = capture()
        // Keep the rows in the cache but off the screen for a rendered frame.
        runOnIdle {
            state.scrollTo(state.scrollbar.offset - state.scrollbar.length - 2)
        }
        val history = capture()
        assertFalse("Scrolling should change the visible rows", bottom.sameAs(history))

        runOnIdle { state.scrollToBottom() }
        assertTrue("All log rows should be redrawn on return", bottom.sameAs(capture()))
    }
}
