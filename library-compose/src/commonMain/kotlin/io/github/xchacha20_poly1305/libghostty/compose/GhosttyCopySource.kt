package io.github.xchacha20_poly1305.libghostty.compose

/**
 * Why text was written to the clipboard from a [GhosttyTerminal].
 *
 * @since 0.6.0
 */
public enum class GhosttyCopySource {
    /**
     * Explicit user copy from the selection toolbar, context menu, or keyboard shortcut.
     */
    SELECTION,

    /**
     * Automatic copy when a selection gesture finishes or all text is selected while
     * [GhosttyTerminalState.copyOnSelectEnabled] is enabled.
     */
    COPY_ON_SELECT,

    /**
     * Copying a URL from the link menu.
     */
    LINK,

    /**
     * A terminal program wrote to the clipboard via OSC 52.
     */
    PROGRAM,
}
