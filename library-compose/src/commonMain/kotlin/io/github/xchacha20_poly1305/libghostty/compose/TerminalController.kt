package io.github.xchacha20_poly1305.libghostty.compose

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.util.fastCoerceAtLeast
import androidx.compose.ui.util.fastCoerceIn
import io.github.xchacha20_poly1305.libghostty.GhosttyCellFlags
import io.github.xchacha20_poly1305.libghostty.GhosttyCellSize
import io.github.xchacha20_poly1305.libghostty.GhosttyClipboard
import io.github.xchacha20_poly1305.libghostty.GhosttyKey
import io.github.xchacha20_poly1305.libghostty.GhosttyKeyAction
import io.github.xchacha20_poly1305.libghostty.GhosttyMods
import io.github.xchacha20_poly1305.libghostty.GhosttyMouseAction
import io.github.xchacha20_poly1305.libghostty.GhosttyMouseButton
import io.github.xchacha20_poly1305.libghostty.GhosttyRenderState
import io.github.xchacha20_poly1305.libghostty.GhosttyScrollbar
import io.github.xchacha20_poly1305.libghostty.GhosttyTerminal
import io.github.xchacha20_poly1305.libghostty.GhosttyTerminalHost
import io.github.xchacha20_poly1305.libghostty.GhosttyTerminalSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Everything [GhosttyTerminal] does between the session and the platform: frames, input, selection and scrolling.
 * Main thread only.
 */
internal class TerminalController(
    val state: GhosttyTerminalState,
    private val scope: CoroutineScope,
) : GhosttyTerminalHost {

    lateinit var clipboard: GhosttyClipboard
    lateinit var uriHandler: UriHandler
    lateinit var haptics: HapticFeedback
    lateinit var textToolbar: TextToolbar
    var onFinishedSessionKey: () -> Unit = {}
    var onCopied: ((text: String, source: GhosttyCopySource) -> Unit)? = null

    /** Shows the software keyboard; set by the platform input modifier while it is attached. */
    var showSoftwareKeyboard: () -> Unit = {}

    var session: GhosttyTerminalSession? = null
        private set

    /**
     * The rows read from [session]. A render state only reads the rows its terminal marks dirty, so each attached
     * session gets a new one; a reused state would keep the previous session's rows.
     */
    var render = createRenderState()
        private set

    /** Changes whenever there is something new to draw. */
    var frame by mutableIntStateOf(0)
        private set

    var glyphs: GlyphPainter? by mutableStateOf(null)
        private set

    internal val asciiRunScratch = AsciiRunScratch()
    internal val rowDrawCache = RowDrawCache()

    /** The grid this controller laid out and reported to the session. */
    var columns = 0
        private set
    var rows = 0
        private set
    private var widthPx = 0
    private var heightPx = 0

    /** The content padding in pixels; see [GhosttyTerminal]'s `contentPadding`. */
    private var padding = PaddingPx.Zero
    private var paddingMode = GhosttyContentPaddingMode.SCROLL_UNDER

    /**
     * How far the grid is shifted down from the top of the view: into the top padding at the top of the scrollback,
     * or up (negative) at the bottom, so the last row with content clears the bottom padding.
     */
    private var overscroll by mutableFloatStateOf(0f)

    /** Sub-row pixel offset in `[0, cellHeight)` scrolled past `scrollbar.offset`, shifting content up. */
    var scrollOffsetPx by mutableFloatStateOf(0f)
        private set

    private var scrollSnapJob: Job? = null

    /** Whether the bottom of the scrollback is shown at rest, so new output stays in sight. */
    private var followsBottom = true

    /** The last row with content the last time the viewport was at the bottom, or -1. */
    private var lastContentRow = -1

    /** Top-left corner of the viewport clip rectangle in view coordinates. */
    val viewportClipOrigin: Offset
        get() = Offset(padding.left, overscroll)

    /** Where the grid's top left corner is drawn in the view. */
    val gridOrigin: Offset
        get() = Offset(padding.left, overscroll - scrollOffsetPx)

    var layoutCoordinates: LayoutCoordinates? by mutableStateOf(null)
    var density = 1f

    var composingText: String? by mutableStateOf(null)
        private set

    var cursorBlinkOn by mutableStateOf(true)
        private set
    private var blinkJob: Job? = null

    var focused by mutableStateOf(false)
        private set

    var selectionActive by mutableStateOf(false)
        private set

    /** Where a mouse context menu is open, or null. */
    var contextMenuAt: Offset? by mutableStateOf(null)

    var magnifierCenter by mutableStateOf(Offset.Unspecified)

    var accessibilityText: String? by mutableStateOf(null)
        private set
    private var accessibilityJob: Job? = null

    private val kittyImages = KittyImageCache()

    private val frameRequests = Channel<Unit>(Channel.CONFLATED)
    private var syncOutputSince: TimeMark? = null

    fun attach(newSession: GhosttyTerminalSession?) {
        if (newSession === session) return
        (state.dialogRequest as? GhosttyTerminalState.DialogRequest.UnsafePaste)?.let {
            it.confirmation.cancel()
            state.dialogRequest = null
        }
        if (selectionActive) clearSelection()
        session?.detach(this)
        kittyImages.clear()
        rowDrawCache.clear()
        composingText = null
        render = createRenderState()
        state.scrollbar = render.scrollbar
        overscroll = 0f
        resetScrollOffset()
        followsBottom = true
        lastContentRow = -1
        session = newSession
        newSession?.attach(this)
        if (newSession != null && newSession.clipboard == null) {
            newSession.clipboard = clipboard
        }
        relayout()
        requestFrame()
    }

    fun setFont(fontFamily: FontFamily, fontSizePx: Float, resolver: FontFamily.Resolver) {
        rowDrawCache.clear()
        glyphs = GlyphPainter(fontFamily, fontSizePx, resolver)
        if (selectionActive) clearSelection()
        relayout(force = true)
    }

    fun dispose() {
        cancelScrollSnap()
        rowDrawCache.dispose()
    }

    fun setSize(width: Int, height: Int) {
        if (width == widthPx && height == heightPx) return
        widthPx = width
        heightPx = height
        relayout()
    }

    fun setContentPadding(value: PaddingPx, mode: GhosttyContentPaddingMode) {
        if (value == padding && mode == paddingMode) return
        padding = value
        paddingMode = mode
        relayout()
        requestFrame()
    }

    val cellSize: GhosttyCellSize?
        get() = glyphs?.let { GhosttyCellSize(it.cellWidth, it.cellHeight) }

    /**
     * The grid spans the padded width. In [GhosttyContentPaddingMode.SCROLL_UNDER] it spans the whole height, since rows
     * scroll under the vertical padding; in [GhosttyContentPaddingMode.INSET] only the padded height.
     */
    private fun relayout(force: Boolean = false) {
        val session = session ?: return
        val size = cellSize ?: return
        val gridWidthPx = widthPx - (padding.left + padding.right).roundToInt()
        val gridHeightPx = when (paddingMode) {
            GhosttyContentPaddingMode.SCROLL_UNDER -> heightPx
            GhosttyContentPaddingMode.INSET -> heightPx - (padding.top + padding.bottom).roundToInt()
        }
        if (gridWidthPx <= 0 || gridHeightPx <= 0) return
        val newColumns = size.columnsFor(gridWidthPx)
        val newRows = size.rowsFor(gridHeightPx)
        if (!force && newColumns == columns && newRows == rows) return
        columns = newColumns
        rows = newRows
        resetScrollOffset()
        session.resize(columns, rows, size.widthPx.roundToInt(), size.heightPx)
        requestFrame()
    }

    // GhosttyTerminalHost

    override fun onTerminalChanged() = requestFrame()

    override fun onBell() {
        if (state.bellHapticEnabled) {
            haptics.performHapticFeedback(HapticFeedbackType.KeyboardTap)
        }
    }

    override fun requestClipboardRead(respond: (approved: Boolean) -> Unit) {
        state.dialogRequest = GhosttyTerminalState.DialogRequest.ClipboardRead(respond)
    }

    override fun onClipboardWritten(text: String) {
        onCopied?.invoke(text, GhosttyCopySource.PROGRAM)
    }

    // Frames

    fun requestFrame() {
        frameRequests.trySend(Unit)
    }

    /** Updates the render state once per display frame while the terminal changes. */
    suspend fun runFrames() {
        for (request in frameRequests) {
            withFrameNanos { }
            if (updateFrame() == FrameResult.DEFERRED) {
                delay(SYNC_OUTPUT_RETRY)
                requestFrame()
            }
        }
    }

    internal enum class FrameResult { UPDATED, UNCHANGED, DEFERRED }

    internal fun updateFrame(): FrameResult {
        val session = session ?: return FrameResult.UNCHANGED
        var isProgramScreen = false
        val deferred = session.withTerminal {
            isProgramScreen = it.isAlternateScreen || it.isMouseTracking
            deferForSyncOutput(it)
        } ?: return FrameResult.UNCHANGED
        if (deferred) {
            return FrameResult.DEFERRED
        }
        val changed = render.update(session, session.selectionBackground, session.selectionForeground)
        state.scrollbar = render.scrollbar
        if (render.scrollbar.isAtBottom || isProgramScreen) {
            resetScrollOffset()
        }
        if (changed && render.scrollbar.isAtBottom) {
            lastContentRow = findLastContentRow()
        }
        settleOverscroll(render.scrollbar)
        if (!changed) {
            return FrameResult.UNCHANGED
        }
        kittyImages.update(session, render)
        if (selectionActive && (0 until render.rows).none { render.selection(it) != null }) {
            selectionActive = false
        }
        syncBlink()
        scheduleAccessibilityText()
        frame++
        return FrameResult.UPDATED
    }

    /**
     * Whether to skip this frame because the program holds synchronized output (mode 2026), which it may do for at
     * most [SYNC_OUTPUT_TIMEOUT_MS] before frames resume.
     */
    private fun deferForSyncOutput(terminal: GhosttyTerminal): Boolean {
        if (!terminal.isSynchronizedOutput) {
            syncOutputSince = null
            return false
        }
        val since = syncOutputSince ?: TimeSource.Monotonic.markNow().also { syncOutputSince = it }
        return since.elapsedNow().inWholeMilliseconds < SYNC_OUTPUT_TIMEOUT_MS
    }

    fun kittyImage(generation: Long): ImageBitmap? = kittyImages[generation]

    private fun scheduleAccessibilityText() {
        if (accessibilityJob?.isActive == true) return
        accessibilityJob = scope.launch {
            delay(ACCESSIBILITY_TEXT_DELAY)
            accessibilityText = session?.withTerminal { it.viewportText() }
        }
    }

    // Cursor blink

    fun onFocusChanged(value: Boolean) {
        focused = value
        if (!value) {
            linkModifierPressed = false
        }
        syncBlink()
    }

    private fun syncBlink() {
        val wants = render.cursorBlinking && render.cursorVisible && focused
        if (wants && blinkJob?.isActive != true) {
            blinkJob = scope.launch {
                while (true) {
                    delay(BLINK_INTERVAL)
                    cursorBlinkOn = !cursorBlinkOn
                }
            }
        } else if (!wants && blinkJob != null) {
            blinkJob?.cancel()
            blinkJob = null
            cursorBlinkOn = true
        }
    }

    private fun holdBlinkSolid() {
        cursorBlinkOn = true
        if (blinkJob != null) {
            blinkJob?.cancel()
            blinkJob = null
            syncBlink()
        }
    }

    // Input

    private fun send(bytes: ByteArray, typed: Boolean = false) {
        val session = session ?: return
        if (bytes.isEmpty()) return
        if (session.isFinished) {
            onFinishedSessionKey()
            return
        }
        prepareForInput()
        if (typed) {
            session.sendTypedInput(bytes)
        } else {
            session.sendRawInput(bytes)
        }
    }

    private fun prepareForInput() {
        if (selectionActive) clearSelection()
        if (!render.scrollbar.isAtBottom || !followsBottom) {
            scrollToBottom()
        }
        holdBlinkSolid()
    }

    fun sendText(text: String) {
        if (text.isEmpty()) return
        val stickyMods = stickyMods()
        if (stickyMods != 0 && text.length == 1) {
            val char = text[0]
            // ghostty's ctrlSeq (src/input/key_encode.zig) maps a one-byte
            // utf8 argument to its C0 byte when the logical key has none.
            val bytes = session?.withTerminal { terminal ->
                encodeKeyTap(terminal, keyForChar(char), stickyMods, char.lowercaseChar().code, text)
            }
            if (bytes != null) {
                state.stickyModifiers?.consumeModifiers()
                send(bytes)
                return
            }
        }
        send(text.encodeToByteArray(), typed = true)
    }

    fun sendKey(key: GhosttyKey) {
        val stickyMods = stickyMods()
        val bytes = session?.withTerminal {
            encodeKeyTap(it, key, stickyMods, 0, null)
        } ?: return
        if (stickyMods != 0) {
            state.stickyModifiers?.consumeModifiers()
        }
        send(bytes)
    }

    private fun stickyMods(): Int = state.stickyModifiers?.currentMods() ?: 0

    private fun encodeKeyTap(
        terminal: GhosttyTerminal,
        key: GhosttyKey,
        mods: Int,
        unshiftedCodepoint: Int,
        text: String?,
    ): ByteArray? {
        val press = terminal.encodeKey(key, GhosttyKeyAction.PRESS, mods, text, unshiftedCodepoint) ?: return null
        val release = terminal.encodeKey(key, GhosttyKeyAction.RELEASE, mods, text, unshiftedCodepoint)
        return if (release == null) {
            press
        } else {
            press + release
        }
    }

    /**
     * A key event from a keyboard. [text] is what the key types with the layout and modifiers, [unshiftedCodepoint]
     * what it types without modifiers. Returns whether the terminal consumed the event.
     */
    fun onKey(
        key: GhosttyKey,
        action: GhosttyKeyAction,
        mods: Int,
        text: String?,
        unshiftedCodepoint: Int,
        composing: Boolean = false,
    ): Boolean {
        val session = session ?: return false
        if (session.isFinished) {
            if (action == GhosttyKeyAction.PRESS) onFinishedSessionKey()
            return true
        }
        if (action != GhosttyKeyAction.RELEASE && mods and GhosttyMods.SHIFT != 0 &&
            (key == GhosttyKey.PAGE_UP || key == GhosttyKey.PAGE_DOWN)
        ) {
            scrollViewport(
                if (key == GhosttyKey.PAGE_UP) {
                    -rows
                } else {
                    rows
                }
            )
            return true
        }
        val stickyMods = if (action == GhosttyKeyAction.PRESS && !key.isModifier) {
            stickyMods()
        } else {
            0
        }
        val bytes = session.withTerminal {
            it.encodeKey(key, action, mods or stickyMods, text, unshiftedCodepoint, composing)
        } ?: return false
        if (stickyMods != 0) {
            state.stickyModifiers?.consumeModifiers()
        }
        send(bytes)
        return true
    }

    fun setComposing(text: String?) {
        composingText = text?.takeIf { it.isNotEmpty() }
    }

    /** The cursor cell in root coordinates, where input method windows go. */
    fun cursorRectInRoot(): Rect? {
        // Input methods observe this geometry before the first layout and between terminal frames.
        frame
        val glyphs = glyphs ?: return null
        val coordinates = layoutCoordinates?.takeIf { it.isAttached } ?: return null
        if (render.cursorColumn < 0 || render.cursorRow < 0) return null
        val topLeft = Offset(render.cursorColumn * glyphs.cellWidth, render.cursorRow * glyphs.cellHeight.toFloat())
        val local = Rect(topLeft, Size(glyphs.cellWidth, glyphs.cellHeight.toFloat())).translate(gridOrigin)
        return Rect(coordinates.localToRoot(local.topLeft), coordinates.localToRoot(local.bottomRight))
    }

    fun requestKeyboard() {
        if (state.showImeOnTap) {
            showSoftwareKeyboard()
        }
    }

    fun onWindowFocusChanged(focused: Boolean) {
        if (!focused) {
            linkModifierPressed = false
        }
        session?.sendFocus(focused)
    }

    // Clipboard

    fun paste() {
        val target = session ?: return
        clipboard.readText { text ->
            if (session === target && text != null) paste(text)
        }
    }

    fun paste(text: String) {
        val target = session ?: return
        if (text.isEmpty()) return
        if (target.isFinished) {
            onFinishedSessionKey()
            return
        }
        when (val result = target.paste(text, state.pasteProtection)) {
            GhosttyTerminalSession.PasteResult.Sent -> prepareForInput()
            GhosttyTerminalSession.PasteResult.Ignored -> Unit
            is GhosttyTerminalSession.PasteResult.NeedsConfirmation -> {
                state.dialogRequest = GhosttyTerminalState.DialogRequest.UnsafePaste(result, ::prepareForInput)
            }
        }
    }

    private fun copyToClipboard(text: String, source: GhosttyCopySource) {
        clipboard.setText(text)
        onCopied?.invoke(text, source)
    }

    fun copySelection() {
        val text = session?.withTerminal { it.selectionText() } ?: return
        copyToClipboard(text, GhosttyCopySource.SELECTION)
        clearSelection()
    }

    fun copySelectionIfEnabled() {
        if (!state.copyOnSelectEnabled || !selectionActive) {
            return
        }
        val text = session?.withTerminal { it.selectionText() } ?: return
        copyToClipboard(text, GhosttyCopySource.COPY_ON_SELECT)
    }

    // Selection

    fun selectWord(column: Int, row: Int): Boolean {
        val selected = session?.withTerminal { it.selectWord(column, row) } ?: false
        selectionActive = selected
        requestFrame()
        return selected
    }

    fun selectAll() {
        if (session?.withTerminal { it.selectAll() } == true) {
            selectionActive = true
            copySelectionIfEnabled()
            requestFrame()
        }
    }

    /**
     * Extends the selection from the anchor cell to the cell under [position]. Dragging onto the first or last row
     * clear of the padding scrolls, and the anchor with it.
     */
    fun dragSelection(anchor: Cell, position: Offset, biasRows: Int = 0): Cell {
        val column = columnAt(position.x)
        val row = (rowAt(position.y) - biasRows).fastCoerceIn(0, rows - 1)
        var anchorRow = anchor.row
        session?.withTerminal { terminal ->
            val edge = when {
                row <= rowAt(padding.top) -> -1
                row >= rowAt(heightPx - padding.bottom - 1) -> 1
                else -> 0
            }
            if (edge != 0) {
                val moved = scrollScrollback(terminal, edge)
                anchorRow = (anchorRow - moved).fastCoerceIn(0, rows - 1)
            }
            selectionActive = terminal.select(anchor.column, anchorRow, column, row)
        }
        requestFrame()
        return Cell(anchor.column, anchorRow)
    }

    fun clearSelection() {
        session?.withTerminal { it.clearSelection() }
        selectionActive = false
        textToolbar.hide()
        requestFrame()
    }

    /** The first and last selected cells, from the last frame. */
    fun selectionBounds(): Pair<Cell, Cell>? {
        var first: Cell? = null
        var last: Cell? = null
        for (row in 0 until render.rows) {
            val range = render.selection(row) ?: continue
            if (first == null) {
                first = Cell(range.first, row)
            }
            last = Cell(range.last, row)
        }
        return if (first != null && last != null) {
            first to last
        } else {
            null
        }
    }

    /** Shows the text toolbar over the selection, or over [at] when there is none. */
    fun showTextToolbar(at: Cell) {
        val glyphs = glyphs ?: return
        val coordinates = layoutCoordinates ?: return
        val bounds = selectionBounds()
        val inGrid = if (bounds != null) {
            val (first, last) = bounds
            val singleRow = first.row == last.row
            Rect(
                left = if (singleRow) {
                    first.column * glyphs.cellWidth
                } else {
                    0f
                },
                top = first.row * glyphs.cellHeight.toFloat(),
                right = if (singleRow) {
                    (last.column + 1) * glyphs.cellWidth
                } else {
                    gridWidth
                },
                bottom = (last.row + 1) * glyphs.cellHeight.toFloat(),
            )
        } else {
            Rect(
                left = at.column * glyphs.cellWidth,
                top = at.row * glyphs.cellHeight.toFloat(),
                right = (at.column + 1) * glyphs.cellWidth,
                bottom = (at.row + 1) * glyphs.cellHeight.toFloat(),
            )
        }
        val local = inGrid.translate(gridOrigin)
        textToolbar.showMenu(
            rect = Rect(coordinates.localToRoot(local.topLeft), coordinates.localToRoot(local.bottomRight)),
            onCopyRequested = if (selectionActive) {
                ::copySelection
            } else {
                null
            },
            onPasteRequested = ::paste,
            onSelectAllRequested = ::selectAll,
        )
    }

    // Links

    var hoveredPosition: Offset? by mutableStateOf(null)
    var linkModifierPressed: Boolean by mutableStateOf(false)
    var linkHoverSuppressed: Boolean by mutableStateOf(false)
    var linkShiftPressed: Boolean by mutableStateOf(false)

    internal data class Link(val uri: String, val cells: IntRange)

    /** Resolve once for both activation and decoration, including the full cell range. */
    fun linkAt(cell: Cell): String? = resolveLink(cell)?.uri

    fun hoveredLink(): Link? {
        if (!state.linkHoverUnderlineEnabled
            || !linkModifierPressed
            || linkHoverSuppressed
            || (isMouseTracking && !linkShiftPressed)
        ) {
            return null
        }
        val position = hoveredPosition ?: return null
        val glyphs = glyphs ?: return null
        val local = position - viewportClipOrigin
        if (local.x < 0 || local.y < 0
            || local.x >= render.columns * glyphs.cellWidth
            || local.y >= render.rows * glyphs.cellHeight
        ) {
            return null
        }
        return resolveLink(cellAt(position))
    }

    internal fun resolveLink(cell: Cell): Link? {
        if (cell.row !in 0 until render.rows
            || cell.column !in 0 until render.columns
        ) {
            return null
        }
        val index = cell.row * render.columns + cell.column
        val osc8 = session?.withTerminal { terminal ->
            val uri = terminal.hyperlinkAt(cell.column, cell.row) ?: return@withTerminal null

            fun uriAt(index: Int): String? {
                return terminal.hyperlinkAt(index % render.columns, index / render.columns)
            }

            var start = index
            var end = index
            while (start > 0 && uriAt(start - 1) == uri) {
                start--
            }
            while (end + 1 < render.rows * render.columns && uriAt(end + 1) == uri) {
                end++
            }
            Link(uri, start..end)
        }
        return osc8 ?: if (state.urlDetectionEnabled) {
            detectUrlAt(cell)
        } else {
            null
        }
    }

    private fun detectUrlAt(cell: Cell): Link? {
        val chars = render.rowText(cell.row)
        val builder = StringBuilder(render.columns)
        val columnStart = IntArray(render.columns)
        for (column in 0 until render.columns) {
            if (render.flags(column, cell.row) and GhosttyCellFlags.SPACER != 0) {
                columnStart[column] = if (column > 0) {
                    columnStart[column - 1]
                } else {
                    builder.length
                }
                continue
            }
            columnStart[column] = builder.length
            val length = render.textLength(column, cell.row)
            val offset = render.textOffset(column, cell.row)
            if (length == 0 || offset + length > chars.size) {
                builder.append(' ')
            } else {
                builder.appendRange(chars, offset, offset + length)
            }
        }
        val pressIndex = columnStart[cell.column]
        for (match in state.urlPattern.findAll(builder)) {
            val uri = match.value.trimEnd('.', ',', ';', ':', ')', ']', '>', '"', '\'')
            val end = match.range.first + uri.length
            if (pressIndex !in match.range.first until end) {
                continue
            }
            val firstColumn = columnStart.indexOfFirst { it >= match.range.first }
            val lastColumn = columnStart.indexOfLast { it < end }
            val rowStart = cell.row * render.columns
            return Link(uri, rowStart + firstColumn..rowStart + lastColumn)
        }
        return null
    }

    fun showLinkMenu(url: String) {
        state.dialogRequest = GhosttyTerminalState.DialogRequest.LinkMenu(
            url,
            openLink = { uriHandler.openUri(url) },
            copyUrl = { copyToClipboard(url, GhosttyCopySource.LINK) },
        )
    }

    // Scrolling and mouse

    val isMouseTracking: Boolean
        get() = session?.withTerminal { it.isMouseTracking } ?: false

    /** Whether the program, rather than the scrollback, takes scroll gestures. */
    val scrollsProgram: Boolean
        get() = session?.withTerminal { it.isAlternateScreen || it.isMouseTracking } ?: false

    fun sendMouse(action: GhosttyMouseAction, button: GhosttyMouseButton?, cell: Cell, mods: Int = 0) {
        val bytes = session?.withTerminal { it.encodeMouse(action, button, cell.column, cell.row, mods) } ?: return
        session?.sendRawInput(bytes)
    }

    /**
     * Scrolls by [deltaRows]: as wheel reports when the program tracks the mouse, as arrow keys on the alternate
     * screen, and through the scrollback otherwise.
     */
    fun scrollContent(deltaRows: Int, at: Cell) {
        if (deltaRows == 0) return
        val session = session ?: return
        session.withTerminal { terminal ->
            when {
                terminal.isMouseTracking -> {
                    val button = if (deltaRows > 0) GhosttyMouseButton.WHEEL_DOWN else GhosttyMouseButton.WHEEL_UP
                    repeat(abs(deltaRows)) {
                        terminal.encodeMouse(GhosttyMouseAction.PRESS, button, at.column, at.row)
                            ?.let(session::sendRawInput)
                    }
                }

                terminal.isAlternateScreen -> {
                    val key = if (deltaRows > 0) GhosttyKey.ARROW_DOWN else GhosttyKey.ARROW_UP
                    repeat(abs(deltaRows)) {
                        encodeKeyTap(terminal, key, 0, 0, null)?.let(session::sendRawInput)
                    }
                }

                else -> scrollScrollback(terminal, deltaRows)
            }
        }
    }

    private fun scrollViewport(deltaRows: Int) {
        resetScrollOffset()
        session?.withTerminal { scrollScrollback(it, deltaRows) }
    }

    /**
     * Scrolls by [deltaPx] pixels (positive moves toward the bottom of the scrollback). Program screens
     * (alternate screen or mouse tracking) keep integer-row semantics with `scrollOffsetPx == 0f`. Scrollback
     * consumes [deltaPx] smoothly across overscroll padding and [scrollOffsetPx], coalescing multi-row jumps into
     * a single native `terminal.scroll(...)` call and avoiding native snapshots on pure sub-row deltas.
     */
    fun scrollPixels(deltaPx: Float, at: Cell) {
        if (deltaPx == 0f) return
        val cellHeight = glyphs?.cellHeight?.toFloat() ?: return
        if (cellHeight <= 0f) return
        val session = session ?: return
        cancelScrollSnap()

        var scrolledNativeRows = false
        var emitUserScroll = false
        session.withTerminal { terminal ->
            if (terminal.isMouseTracking || terminal.isAlternateScreen) {
                updateScrollOffsetPx(0f)
                val rows = (deltaPx / cellHeight).toInt()
                if (rows != 0) {
                    if (terminal.isMouseTracking) {
                        val button = if (rows > 0) GhosttyMouseButton.WHEEL_DOWN else GhosttyMouseButton.WHEEL_UP
                        repeat(abs(rows)) {
                            terminal.encodeMouse(GhosttyMouseAction.PRESS, button, at.column, at.row)
                                ?.let(session::sendRawInput)
                        }
                    } else {
                        val key = if (rows > 0) GhosttyKey.ARROW_DOWN else GhosttyKey.ARROW_UP
                        repeat(abs(rows)) {
                            encodeKeyTap(terminal, key, 0, 0, null)?.let(session::sendRawInput)
                        }
                    }
                }
                return@withTerminal
            }

            emitUserScroll = true
            val initialOffset = terminal.scrollbar.offset
            var scrollbar = terminal.scrollbar
            var range = overscrollRange(scrollbar)

            if (deltaPx > 0f) {
                var remaining = deltaPx
                val topPaddingEnd = max(0f, range.start)
                if (overscroll > topPaddingEnd) {
                    val consumed = min(remaining, overscroll - topPaddingEnd)
                    overscroll -= consumed
                    remaining -= consumed
                }
                if (remaining > 0f && (!scrollbar.isAtBottom || scrollOffsetPx > 0f)) {
                    val maxOffset = (scrollbar.total - scrollbar.length).fastCoerceAtLeast(0L)
                    val maxRowsDown = (maxOffset - scrollbar.offset).fastCoerceAtLeast(0L)
                    val totalPx = scrollOffsetPx + remaining
                    var desiredRows = floor(totalPx / cellHeight).toLong()
                    if (desiredRows < maxRowsDown && totalPx - desiredRows * cellHeight >= cellHeight) {
                        desiredRows++
                    }
                    if (desiredRows >= maxRowsDown) {
                        val rowsToScroll = maxRowsDown.toInt()
                        if (rowsToScroll > 0) {
                            terminal.scroll(rowsToScroll)
                        }
                        val distanceToBottom = maxRowsDown * cellHeight - scrollOffsetPx
                        remaining = (remaining - distanceToBottom).fastCoerceAtLeast(0f)
                        updateScrollOffsetPx(0f)
                    } else {
                        val rowsToScroll = desiredRows.toInt()
                        if (rowsToScroll > 0) {
                            terminal.scroll(rowsToScroll)
                        }
                        updateScrollOffsetPx((totalPx - rowsToScroll * cellHeight).fastCoerceAtLeast(0f))
                        remaining = 0f
                    }
                }
                if (remaining > 0f) {
                    scrollbar = terminal.scrollbar
                    range = overscrollRange(scrollbar)
                    if (scrollbar.isAtBottom && overscroll > range.start) {
                        val consumed = min(remaining, overscroll - range.start)
                        overscroll -= consumed
                    }
                }
            } else {
                var upPx = -deltaPx
                if (overscroll < 0f) {
                    val consumed = min(upPx, -overscroll)
                    overscroll += consumed
                    upPx -= consumed
                }
                if (upPx > 0f && (scrollbar.offset > 0L || scrollOffsetPx > 0f)) {
                    if (upPx <= scrollOffsetPx) {
                        updateScrollOffsetPx((scrollOffsetPx - upPx).fastCoerceAtLeast(0f))
                        upPx = 0f
                    } else {
                        val beyondCurrentRow = upPx - scrollOffsetPx
                        val rowsUp = ceil(beyondCurrentRow / cellHeight).toLong()
                        if (rowsUp > scrollbar.offset) {
                            val maxRowsUp = scrollbar.offset
                            if (maxRowsUp > 0L) {
                                terminal.scroll(-maxRowsUp.toInt())
                            }
                            val distanceToTop = maxRowsUp * cellHeight + scrollOffsetPx
                            upPx = (upPx - distanceToTop).fastCoerceAtLeast(0f)
                            updateScrollOffsetPx(0f)
                        } else {
                            val newOffsetPx = rowsUp * cellHeight - beyondCurrentRow
                            if (newOffsetPx < cellHeight) {
                                terminal.scroll(-rowsUp.toInt())
                                updateScrollOffsetPx(newOffsetPx.fastCoerceAtLeast(0f))
                            } else {
                                val actualRows = (rowsUp - 1).toInt()
                                if (actualRows > 0) {
                                    terminal.scroll(-actualRows)
                                }
                                updateScrollOffsetPx(0f)
                            }
                            upPx = 0f
                        }
                    }
                }
                if (upPx > 0f) {
                    scrollbar = terminal.scrollbar
                    range = overscrollRange(scrollbar)
                    if (scrollbar.offset == 0L && overscroll < range.endInclusive) {
                        val consumed = min(upPx, range.endInclusive - overscroll)
                        overscroll += consumed
                    }
                }
            }

            val finalScrollbar = terminal.scrollbar
            scrolledNativeRows = finalScrollbar.offset != initialOffset
            followsBottom = finalScrollbar.isAtBottom &&
                scrollOffsetPx == 0f &&
                overscroll <= overscrollRange(finalScrollbar).start
            state.scrollbar = finalScrollbar
        }

        if (emitUserScroll) {
            state.onUserScrolled()
            if (scrolledNativeRows && updateFrame() == FrameResult.DEFERRED) {
                requestFrame()
            }
        }
    }

    /**
     * Smoothly settles a non-zero [scrollOffsetPx] to the nearest row boundary after an optional [delayMs].
     * Cancelled immediately by new user scroll input or reset operations.
     */
    fun scheduleScrollSnap(delayMs: Long = 0L) {
        cancelScrollSnap()
        if (scrollOffsetPx == 0f || glyphs == null || scrollsProgram) return
        val job = scope.launch {
            runScrollSnap(delayMs)
        }
        scrollSnapJob = job
        job.invokeOnCompletion {
            if (scrollSnapJob === job) {
                scrollSnapJob = null
            }
        }
    }

    fun cancelScrollSnap() {
        scrollSnapJob?.cancel()
        scrollSnapJob = null
    }

    private suspend fun runScrollSnap(delayMs: Long) {
        if (delayMs > 0L) delay(delayMs)
        val cellHeight = glyphs?.cellHeight?.toFloat() ?: return
        if (cellHeight <= 0f || scrollsProgram) {
            updateScrollOffsetPx(0f)
            return
        }
        val start = scrollOffsetPx
        if (start <= 0f) {
            updateScrollOffsetPx(0f)
            return
        }
        val snapDown = start >= cellHeight / 2f
        val target = if (snapDown) cellHeight else 0f
        Animatable(start).animateTo(target, tween(SCROLL_SNAP_DURATION_MS)) {
            if (value < cellHeight) {
                updateScrollOffsetPx(value.fastCoerceAtLeast(0f))
            }
        }
        if (snapDown) {
            val scrolled = session?.withTerminal { terminal ->
                if (terminal.isMouseTracking || terminal.isAlternateScreen || terminal.scrollbar.isAtBottom) {
                    false
                } else {
                    terminal.scroll(1)
                    val scrollbar = terminal.scrollbar
                    state.scrollbar = scrollbar
                    followsBottom = scrollbar.isAtBottom && overscroll <= overscrollRange(scrollbar).start
                    true
                }
            } ?: false
            updateScrollOffsetPx(0f)
            if (scrolled && updateFrame() == FrameResult.DEFERRED) {
                requestFrame()
            }
        } else {
            updateScrollOffsetPx(0f)
        }
    }

    private fun updateScrollOffsetPx(value: Float) {
        scrollOffsetPx = value
        val cellHeight = glyphs?.cellHeight?.toFloat() ?: 0f
        state.scrollOffsetFraction = if (cellHeight > 0f) value / cellHeight else 0f
    }

    private fun resetScrollOffset() {
        cancelScrollSnap()
        updateScrollOffsetPx(0f)
    }

    private fun createRenderState(): GhosttyRenderState = GhosttyRenderState().apply {
        overscanAboveRequest = 1
        overscanBelowRequest = 1
    }

    /**
     * Scrolls through the scrollback by [deltaRows], a row at a time: at either end of the scrollback the grid moves
     * into the padding, and coming back it leaves the padding before the viewport moves. Returns how many rows the
     * viewport itself moved.
     */
    private fun scrollScrollback(terminal: GhosttyTerminal, deltaRows: Int): Int {
        resetScrollOffset()
        val offsetBefore = terminal.scrollbar.offset
        for (step in 0 until abs(deltaRows)) {
            val moved = if (deltaRows > 0) scrollRowDown(terminal) else scrollRowUp(terminal)
            if (!moved) break
        }
        val scrollbar = terminal.scrollbar
        followsBottom = scrollbar.isAtBottom && overscroll <= overscrollRange(scrollbar).start
        state.onUserScrolled()
        requestFrame()
        return (scrollbar.offset - offsetBefore).toInt()
    }

    /** Moves the content a row up, toward the bottom of the scrollback; returns false at the end. */
    private fun scrollRowDown(terminal: GhosttyTerminal): Boolean {
        val cellHeight = glyphs?.cellHeight?.toFloat() ?: return false
        val scrollbar = terminal.scrollbar
        val range = overscrollRange(scrollbar)
        val topPaddingEnd = max(0f, range.start)
        when {
            overscroll > topPaddingEnd -> overscroll = max(overscroll - cellHeight, topPaddingEnd)
            !scrollbar.isAtBottom -> terminal.scroll(1)
            overscroll > range.start -> overscroll = max(overscroll - cellHeight, range.start)
            else -> return false
        }
        return true
    }

    /** Moves the content a row down, toward the top of the scrollback; returns false at the end. */
    private fun scrollRowUp(terminal: GhosttyTerminal): Boolean {
        val cellHeight = glyphs?.cellHeight?.toFloat() ?: return false
        val scrollbar = terminal.scrollbar
        val range = overscrollRange(scrollbar)
        when {
            overscroll < 0f -> overscroll = min(overscroll + cellHeight, 0f)
            scrollbar.offset > 0 -> terminal.scroll(-1)
            overscroll < range.endInclusive -> overscroll = min(overscroll + cellHeight, range.endInclusive)
            else -> return false
        }
        return true
    }

    fun scrollToBottom() {
        resetScrollOffset()
        session?.withTerminal { it.scrollToBottom() }
        followsBottom = true
        requestFrame()
    }

    /**
     * Jumps the viewport to start at [row], without the row-by-row padding steps of [scrollScrollback]: the grid rests
     * below the top padding at the top of the scrollback and above the bottom padding at the bottom.
     */
    fun scrollTo(row: Long) {
        resetScrollOffset()
        val session = session ?: return
        session.withTerminal { terminal ->
            val before = terminal.scrollbar
            val upper = (before.total - before.length).fastCoerceAtLeast(0L)
            val target = row.fastCoerceIn(0L, max(0L, upper))
            terminal.scroll((target - before.offset).toInt())
            val after = terminal.scrollbar
            val range = overscrollRange(after)
            overscroll = when {
                after.isAtBottom -> range.start
                after.offset == 0L -> range.endInclusive
                else -> 0f
            }
            followsBottom = after.isAtBottom
        }
        state.onUserScrolled()
        requestFrame()
    }

    /**
     * How far [overscroll] may go: down into the top padding at the top of the scrollback, and at the bottom up until
     * the last row with content clears the bottom padding. When both ends are shown at once, the bottom wins. In
     * [GhosttyContentPaddingMode.INSET] the grid stays below the top padding.
     */
    private fun overscrollRange(scrollbar: GhosttyScrollbar): ClosedFloatingPointRange<Float> {
        if (paddingMode == GhosttyContentPaddingMode.INSET) return padding.top..padding.top
        val cellHeight = glyphs?.cellHeight ?: return 0f..0f
        val top = if (scrollbar.offset == 0L) padding.top else 0f
        val bottom = if (scrollbar.isAtBottom) {
            min(top, heightPx - padding.bottom - (lastContentRow + 1) * cellHeight)
        } else {
            0f
        }
        return bottom..top
    }

    /** Keeps [overscroll] in its range after the content, the size or the padding changed. */
    private fun settleOverscroll(scrollbar: GhosttyScrollbar) {
        val range = overscrollRange(scrollbar)
        overscroll = if (followsBottom && scrollbar.isAtBottom) range.start else overscroll.coerceIn(range)
    }

    /** The last row of [render] with text, a background, or the visible cursor; -1 when there is none. */
    private fun findLastContentRow(): Int {
        val cursorRow = if (render.cursorVisible) render.cursorRow else -1
        for (row in render.rows - 1 downTo cursorRow + 1) {
            for (column in 0 until render.columns) {
                if (render.textLength(column, row) > 0 || render.background(column, row) != render.defaultBackground) {
                    return row
                }
            }
        }
        return cursorRow
    }

    // Geometry

    /** The column under [x] in view coordinates. */
    fun columnAt(x: Float): Int =
        floor((x - gridOrigin.x) / (glyphs?.cellWidth ?: 1f)).toInt().fastCoerceIn(0, max(columns - 1, 0))

    /** The row under [y] in view coordinates. */
    fun rowAt(y: Float): Int =
        floor((y - gridOrigin.y) / (glyphs?.cellHeight ?: 1)).toInt().fastCoerceIn(0, max(rows - 1, 0))

    fun cellAt(position: Offset): Cell = Cell(columnAt(position.x), rowAt(position.y))

    val gridWidth: Float
        get() = ceil(columns * (glyphs?.cellWidth ?: 0f))

    fun changeFontSize(steps: Int) {
        state.fontSizeSteps(steps)
    }

    data class Cell(val column: Int, val row: Int)

    data class PaddingPx(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        companion object {
            val Zero = PaddingPx(0f, 0f, 0f, 0f)
        }
    }

    private companion object {
        val BLINK_INTERVAL = 600.milliseconds
        val SYNC_OUTPUT_RETRY = 32.milliseconds
        const val SYNC_OUTPUT_TIMEOUT_MS = 1000L
        val ACCESSIBILITY_TEXT_DELAY = 500.milliseconds
        const val SCROLL_SNAP_DURATION_MS = 120
    }
}

/** Kitty graphics images as bitmaps, kept by image generation up to a total pixel budget. */
private class KittyImageCache {
    private val images = LinkedHashMap<Long, ImageBitmap>()
    private var pixels = 0L

    operator fun get(generation: Long): ImageBitmap? {
        val image = images.remove(generation) ?: return null
        images[generation] = image
        return image
    }

    fun update(session: GhosttyTerminalSession, render: GhosttyRenderState) {
        for (placement in render.kittyPlacements) {
            if (placement.imageGeneration in images) continue
            val image = session.withTerminal { it.kittyImage(placement.imageId) } ?: continue
            images[placement.imageGeneration] = imageBitmapOf(image.width, image.height, image.pixels)
            pixels += image.width.toLong() * image.height
        }
        val iterator = images.entries.iterator()
        while (pixels > MAX_PIXELS && iterator.hasNext()) {
            val bitmap = iterator.next().value
            pixels -= bitmap.width.toLong() * bitmap.height
            iterator.remove()
        }
    }

    fun clear() {
        images.clear()
        pixels = 0
    }

    private companion object {
        /** 64 MiB of ARGB pixels. */
        const val MAX_PIXELS = 16L * 1024 * 1024
    }
}
