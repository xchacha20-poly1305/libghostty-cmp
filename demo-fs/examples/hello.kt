package demo

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import io.github.xchacha20_poly1305.libghostty.GhosttyTerminalSession
import io.github.xchacha20_poly1305.libghostty.compose.GhosttyTerminal
import io.github.xchacha20_poly1305.libghostty.compose.rememberGhosttyTerminalState

/**
 * Minimal Compose Multiplatform terminal host using libghostty-cmp.
 */
@Composable
fun TerminalScreen(session: GhosttyTerminalSession) {
    val state = rememberGhosttyTerminalState(session)
    GhosttyTerminal(
        state = state,
        modifier = Modifier.fillMaxSize(),
    )
}

fun main() {
    val features = listOf(
        "Truecolor RGB",
        "Grapheme clusters & Emoji",
        "SGR mouse tracking",
        "Alternate screen (Vim / less / top)",
    )
    println("libghostty-cmp features:")
    for ((index, feature) in features.withIndex()) {
        println("  ${index + 1}. $feature")
    }
}
