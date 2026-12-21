package io.github.xchacha20_poly1305.libghostty

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.Volatile
import kotlin.time.Duration.Companion.milliseconds

/**
 * Threading: [feedOutput] and [finish] may be called from any thread. All other methods and
 * property writes must happen on the main thread. State flows, [EventListener] and [GhosttyTerminalHost] methods
 * are called on the main thread, except [exitStatus], which is updated on the thread that calls [finish].
 * [Transport] methods may be called from any thread that calls [feedOutput], and from the main thread;
 * implementations must be thread safe and must not block.
 *
 * Lifecycle: [close] is idempotent; after it, every method is a no-op.
 */
@OptIn(ExperimentalAtomicApi::class)
public class GhosttyTerminalSession(
    options: Options = Options(),
) {

    public class Options(
        public val columns: Int = 80,
        public val rows: Int = 24,
        public val maxScrollbackLines: Long = 10_000,
        public val reportedVersion: String = "libghostty",
        public val terminfoName: String? = "xterm-256color",
        public val defaultCursorStyle: GhosttyCursorStyle = GhosttyCursorStyle.BLOCK,
        public val defaultCursorBlink: Boolean = true,
        /**
         * Whether grapheme clustering (DEC mode 2027) is set initially and after a reset, so multi-codepoint
         * emoji and combining sequences take their Unicode width. Programs can still toggle the mode.
         */
        public val defaultGraphemeCluster: Boolean = false,
    ) {
        init {
            require(columns >= 1) { "columns must be >= 1" }
            require(rows >= 1) { "rows must be >= 1" }
            require(maxScrollbackLines >= 0) { "maxScrollbackLines must be >= 0" }
        }
    }

    public interface EventListener {
        public fun onBell(session: GhosttyTerminalSession) {}

        public fun onNotification(session: GhosttyTerminalSession, title: String, body: String) {}
    }

    public interface Transport {
        public fun sendInput(data: ByteArray)

        public fun sendResize(columns: Int, rows: Int, widthPixels: Int, heightPixels: Int)

        public fun close()
    }

    /**
     * Controls how this session handles program requests to read the clipboard (OSC 52).
     *
     * @since 0.6.1
     */
    public enum class ClipboardReadPolicy(internal val nativeValue: Int) {
        /**
         * Denies program clipboard reads without prompting the user.
         *
         * @since 0.6.1
         */
        DENY(GhosttyVt.CLIPBOARD_READ_DENY),

        /**
         * Denies the initial read and prompts the user through the attached [GhosttyTerminalHost].
         * Approving the prompt switches the policy to [ALLOW].
         *
         * @since 0.6.1
         */
        ASK(GhosttyVt.CLIPBOARD_READ_ASK),

        /**
         * Allows program clipboard reads without prompting.
         *
         * @since 0.6.1
         */
        ALLOW(GhosttyVt.CLIPBOARD_READ_ALLOW),
    }

    /**
     * Controls when [paste] requires confirmation.
     *
     * @since 0.6.0
     */
    public enum class PasteProtection {
        /**
         * Like the Ghostty GUI by default, trusts bracketed paste unless the text contains its end marker.
         *
         * @since 0.6.0
         */
        STANDARD,

        /**
         * Requires confirmation for line breaks and the bracketed paste end marker in every terminal mode.
         *
         * @since 0.6.0
         */
        STRICT,

        /**
         * Skips confirmation. The normal paste encoder still processes the text.
         *
         * @since 0.6.0
         */
        DISABLED,
    }

    /**
     * The result of a [paste] request.
     *
     * @since 0.6.0
     */
    public sealed interface PasteResult {
        /**
         * The paste was sent to the transport.
         *
         * @since 0.6.0
         */
        public data object Sent : PasteResult

        /**
         * The session sent no paste input.
         *
         * @since 0.6.0
         */
        public data object Ignored : PasteResult

        /**
         * Pending confirmation for this exact [text]. Resolve on the main thread.
         *
         * @since 0.6.0
         */
        public class NeedsConfirmation internal constructor(
            /**
             * The original text to preview before confirmation.
             *
             * @since 0.6.0
             */
            public val text: String,
            private var send: (() -> Boolean)?,
        ) : PasteResult {
            /**
             * Attempts to send once to the original session and transport, using its current terminal mode.
             *
             * @since 0.6.0
             */
            public fun confirm(): Boolean {
                val send = send ?: return false
                this.send = null
                return send()
            }

            /**
             * Dismisses the pending paste.
             *
             * @since 0.6.0
             */
            public fun cancel() {
                send = null
            }
        }
    }

    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val terminalAccess = SessionLock()
    private val outputDispatchPending = AtomicBoolean(false)
    private val outputDispatchScheduled = AtomicBoolean(false)

    private var handle = GhosttyVt.nativeCreate(
        options.columns,
        options.rows,
        options.maxScrollbackLines,
        options.reportedVersion,
        options.terminfoName,
        options.defaultCursorStyle.nativeValue,
        options.defaultCursorBlink,
        options.defaultGraphemeCluster,
        GhosttyVtCallbacks(this),
    )

    private val terminal = GhosttyTerminal().also { it.handle = handle }

    /**
     * Runs [block] with the terminal, holding it against concurrent [feedOutput]; returns null once the session
     * is closed. Main thread only.
     */
    public fun <T> withTerminal(block: (GhosttyTerminal) -> T): T? = terminalAccess.withLock {
        if (handle == 0L) {
            null
        } else {
            block(terminal)
        }
    }

    internal class RenderCapture(val handle: Long, val scrollbar: GhosttyScrollbar)

    internal fun beginRenderUpdate(
        full: Boolean,
        overscanAbove: Int = 0,
        overscanBelow: Int = 0,
    ): RenderCapture? = withHandle { h ->
        if (!GhosttyVt.nativeBeginSnapshot(h, full, overscanAbove, overscanBelow)) return@withHandle null
        RenderCapture(h, terminal.scrollbar)
    }

    private fun <T> withHandle(block: (Long) -> T): T? = terminalAccess.withLock {
        if (handle == 0L) {
            null
        } else {
            block(handle)
        }
    }

    public var eventListener: EventListener? = null

    /**
     * The clipboard programs write with OSC 52 and, once the user approves through the [GhosttyTerminalHost], read.
     * Without one, clipboard writes are dropped and reads answer an empty clipboard.
     */
    @Volatile
    public var clipboard: GhosttyClipboard? = null

    public var transport: Transport? = null
        set(value) {
            field = value
            if (value != null && columns > 0 && rows > 0) {
                sentColumns = 0
                sentRows = 0
                sentCellWidthPixels = 0
                sentCellHeightPixels = 0
                sendTransportResize()
            }
        }

    public val title: StateFlow<String?>
        field = MutableStateFlow<String?>(null)

    public val workingDirectory: StateFlow<String?>
        field = MutableStateFlow<String?>(null)

    public val progress: StateFlow<GhosttyProgress?>
        field = MutableStateFlow<GhosttyProgress?>(null)

    public val backgroundColor: StateFlow<Int?>
        field = MutableStateFlow<Int?>(null)

    public val exitStatus: StateFlow<Int?>
        field = MutableStateFlow<Int?>(null)

    public val isFinished: Boolean
        get() = exitStatus.value != null

    public var selectionBackground: Int? = null
        private set

    public var selectionForeground: Int? = null
        private set

    public var columns: Int = 0
        private set

    public var rows: Int = 0
        private set

    /** The UI showing this session, if any. */
    public var host: GhosttyTerminalHost? = null
        private set

    /**
     * Controls whether terminal programs may read [clipboard] via OSC 52.
     *
     * Must be written on the main thread.
     *
     * @since 0.6.1
     */
    @Volatile
    public var clipboardReadPolicy: ClipboardReadPolicy = ClipboardReadPolicy.ASK
        set(value) {
            if (field == value) return
            field = value
            if (value != ClipboardReadPolicy.ASK) cancelClipboardPrompt()
            withHandle { GhosttyVt.nativeSetClipboardReadPolicy(it, value.nativeValue) }
        }

    private var pendingClipboardPrompt: ClipboardPrompt? = null

    private inner class ClipboardPrompt {
        fun complete(approved: Boolean) {
            if (pendingClipboardPrompt !== this) return
            pendingClipboardPrompt = null
            if (approved) clipboardReadPolicy = ClipboardReadPolicy.ALLOW
        }
    }

    private fun cancelClipboardPrompt() {
        pendingClipboardPrompt = null
    }

    private fun requestClipboardRead() {
        val host = host ?: return
        if (pendingClipboardPrompt != null || clipboardReadPolicy != ClipboardReadPolicy.ASK) return
        val prompt = ClipboardPrompt()
        pendingClipboardPrompt = prompt
        host.requestClipboardRead(prompt::complete)
    }

    private var cellWidthPixels = 0
    private var cellHeightPixels = 0

    private var sentColumns = 0
    private var sentRows = 0
    private var sentCellWidthPixels = 0
    private var sentCellHeightPixels = 0
    private var resizeSend: Job? = null

    init {
        backgroundColor.value = withHandle { GhosttyVt.nativeGetBackgroundColor(it) }
            ?.takeIf { it != 0 }
    }

    /** Shows this session in [host]. A session is shown by at most one host at a time. */
    public fun attach(host: GhosttyTerminalHost) {
        check(this.host == null || this.host === host) { "session is already attached to another host" }
        this.host = host
    }

    public fun detach(host: GhosttyTerminalHost) {
        if (this.host === host) {
            cancelClipboardPrompt()
            this.host = null
        }
    }

    public fun feedOutput(data: ByteArray, offset: Int = 0, length: Int = data.size - offset) {
        require(offset >= 0 && length >= 0 && offset <= data.size - length) {
            "Invalid slice: offset=$offset, length=$length, size=${data.size}"
        }
        if (length == 0) return
        val response = withHandle { GhosttyVt.nativeWrite(it, data, offset, length) }
        if (response != null && response.isNotEmpty()) {
            // timg abandons its kitty graphics probe when the DA1 reply does not
            // arrive within a small time budget.
            sendRawInput(response)
        }
        scheduleOutputDispatch()
    }

    private fun scheduleOutputDispatch() {
        outputDispatchPending.store(true)
        if (!outputDispatchScheduled.compareAndSet(expectedValue = false, newValue = true)) {
            return
        }
        mainScope.launch {
            try {
                do {
                    outputDispatchPending.store(false)
                    withHandle { drainEvents(it) }
                    host?.onTerminalChanged()
                } while (outputDispatchPending.load())
            } finally {
                outputDispatchScheduled.store(false)
                if (outputDispatchPending.load()) scheduleOutputDispatch()
            }
        }
    }

    private fun drainEvents(handle: Long) {
        val flags = GhosttyVt.nativeTakeEventFlags(handle)
        if (flags == 0) return
        if (flags and GhosttyVt.EVENT_TITLE != 0) {
            title.value = GhosttyVt.nativeGetTitle(handle)?.decodeToString()
        }
        if (flags and GhosttyVt.EVENT_BELL != 0) {
            host?.onBell()
            eventListener?.onBell(this)
        }
        if (flags and GhosttyVt.EVENT_CLIPBOARD != 0) {
            val text = GhosttyVt.nativeTakeClipboard(handle)?.decodeToString()
            val target = clipboard
            if (!text.isNullOrEmpty() && target != null) {
                try {
                    if (target.writeTextForProgram(text)) {
                        host?.onClipboardWritten(text)
                    }
                } catch (e: Exception) {
                    logError(TAG, "clipboard write failed", e)
                }
            }
        }
        if (flags and GhosttyVt.EVENT_PWD != 0) {
            workingDirectory.value = GhosttyVt.nativeGetPwd(handle)
                ?.decodeToString()
                ?.let(::pwdToPath)
        }
        if (flags and GhosttyVt.EVENT_NOTIFICATION != 0) {
            while (true) {
                val packed = GhosttyVt.nativeTakeNotification(handle) ?: break
                val titleLength = (0..3).fold(0) { value, i -> value or ((packed[i].toInt() and 255) shl (8 * i)) }
                eventListener?.onNotification(
                    this,
                    packed.decodeToString(4, 4 + titleLength),
                    packed.decodeToString(4 + titleLength),
                )
            }
        }
        if (flags and GhosttyVt.EVENT_PROGRESS != 0) {
            val report = GhosttyVt.nativeGetProgress(handle)
            if (report != null) {
                progress.value = when (report[0]) {
                    GhosttyVt.PROGRESS_STATE_SET -> GhosttyProgressState.SET
                    GhosttyVt.PROGRESS_STATE_ERROR -> GhosttyProgressState.ERROR
                    GhosttyVt.PROGRESS_STATE_INDETERMINATE -> GhosttyProgressState.INDETERMINATE
                    GhosttyVt.PROGRESS_STATE_PAUSE -> GhosttyProgressState.PAUSE
                    else -> null
                }?.let { GhosttyProgress(it, report[1].takeIf { percent -> percent >= 0 }) }
            }
        }
        if (flags and GhosttyVt.EVENT_COLORS != 0) {
            backgroundColor.value = GhosttyVt.nativeGetBackgroundColor(handle).takeIf { it != 0 }
        }
        if (flags and GhosttyVt.EVENT_CLIPBOARD_READ_PROMPT != 0) {
            requestClipboardRead()
        }
    }

    public fun setColorScheme(dark: Boolean) {
        val report = withHandle { GhosttyVt.nativeSetColorScheme(it, dark) }
        if (report != null && report.isNotEmpty()) sendRawInput(report)
    }

    internal fun clipboardHasText(): Boolean = try {
        clipboard?.hasText() ?: false
    } catch (e: Exception) {
        logError(TAG, "clipboard query failed", e)
        false
    }

    internal fun readClipboardForProgram(): ByteArray? {
        val clipboard = clipboard ?: return null
        return try {
            clipboard.getText().orEmpty().encodeToByteArray()
        } catch (e: Exception) {
            logError(TAG, "clipboard read failed", e)
            null
        }
    }

    public fun sendFocus(gained: Boolean) {
        if (isFinished) return
        val report = withHandle { GhosttyVt.nativeEncodeFocus(it, gained) }
        if (report != null && report.isNotEmpty()) sendRawInput(report)
    }

    public fun sendTypedInput(data: ByteArray) {
        sendRawInput(sanitizeInput(data))
    }

    /**
     * Pastes [text] using this terminal's current modes, and scrolls to the bottom on paste.
     * If [protection] requires confirmation, returns [PasteResult.NeedsConfirmation] without writing input.
     *
     * @since 0.6.0
     */
    public fun paste(text: String, protection: PasteProtection = PasteProtection.STANDARD): PasteResult {
        val target = transport ?: return PasteResult.Ignored
        if (text.isEmpty() || isFinished) {
            return PasteResult.Ignored
        }

        val data = text.encodeToByteArray()
        var needsConfirmation = false
        val encoded = withHandle { handle ->
            needsConfirmation = when (protection) {
                PasteProtection.STANDARD -> !GhosttyVt.nativeIsPasteSafeWithMode(handle, data)
                PasteProtection.STRICT -> !GhosttyVt.nativeIsPasteSafe(data)
                PasteProtection.DISABLED -> false
            }
            if (needsConfirmation) {
                return@withHandle null
            }
            GhosttyVt.nativeEncodePaste(handle, data)?.takeIf { it.isNotEmpty() }?.apply {
                terminal.scrollToBottom()
            }
        }
        if (needsConfirmation) {
            return PasteResult.NeedsConfirmation(text) {
                transport === target && paste(text, PasteProtection.DISABLED) == PasteResult.Sent
            }
        }
        if (encoded == null || isFinished || transport !== target) {
            return PasteResult.Ignored
        }
        val sent = writeInput(target, encoded)
        host?.onTerminalChanged()
        return if (sent) {
            PasteResult.Sent
        } else {
            PasteResult.Ignored
        }
    }

    public fun sendRawInput(data: ByteArray) {
        val currentTransport = transport ?: return
        writeInput(currentTransport, data)
    }

    private fun writeInput(currentTransport: Transport, data: ByteArray): Boolean =
        try {
            currentTransport.sendInput(data)
            true
        } catch (e: Exception) {
            logError(TAG, "transport send input failed", e)
            if (!isFinished) {
                finish(-1)
            }
            false
        }

    public fun screenText(): String? = withHandle { GhosttyVt.nativeViewportText(it) }
        ?.decodeToString()

    public fun selectionText(): String? = withHandle { GhosttyVt.nativeSelectionText(it) }
        ?.decodeToString()

    public fun transcriptText(): String? = withHandle { GhosttyVt.nativeTranscriptText(it) }
        ?.decodeToString()

    public fun resize(columns: Int, rows: Int, cellWidthPixels: Int, cellHeightPixels: Int) {
        resizeTerminal(columns, rows, cellWidthPixels, cellHeightPixels)
        scheduleTransportResize()
    }

    // Resizing to a size the terminal is only going to hold for the length of a
    // keyboard animation must not reach the transport: a remote shell redrawing
    // for a size that is already gone leaves its prompt mid-line.
    private fun resizeTerminal(columns: Int, rows: Int, cellWidthPixels: Int, cellHeightPixels: Int) {
        if (columns == this.columns && rows == this.rows &&
            cellWidthPixels == this.cellWidthPixels && cellHeightPixels == this.cellHeightPixels
        ) {
            return
        }
        this.columns = columns
        this.rows = rows
        this.cellWidthPixels = cellWidthPixels
        this.cellHeightPixels = cellHeightPixels
        val response = withHandle { GhosttyVt.nativeResize(it, columns, rows, cellWidthPixels, cellHeightPixels) }
        if (response != null && response.isNotEmpty()) {
            sendRawInput(response)
        }
    }

    private fun scheduleTransportResize() {
        if (transport == null) return
        resizeSend?.cancel()
        resizeSend = null
        // zsh erases its end-of-line mark by printing COLUMNS-1 spaces and a
        // carriage return, so a prompt printed before the shell learns the
        // real width leaves the mark on screen.
        if (columns != sentColumns) {
            sendTransportResize()
            return
        }
        resizeSend = mainScope.launch {
            delay(RESIZE_SEND_DEBOUNCE)
            resizeSend = null
            sendTransportResize()
        }
    }

    private fun sendTransportResize() {
        val currentTransport = transport ?: return
        if (columns == sentColumns
            && rows == sentRows
            && cellWidthPixels == sentCellWidthPixels
            && cellHeightPixels == sentCellHeightPixels
        ) {
            return
        }
        sentColumns = columns
        sentRows = rows
        sentCellWidthPixels = cellWidthPixels
        sentCellHeightPixels = cellHeightPixels
        try {
            currentTransport.sendResize(columns, rows, columns * cellWidthPixels, rows * cellHeightPixels)
        } catch (e: Exception) {
            logError(TAG, "transport send resize failed", e)
            if (!isFinished) finish(-1)
        }
    }

    public fun setTheme(theme: GhosttyTheme) {
        selectionBackground = theme.selectionBackground
        selectionForeground = theme.selectionForeground
        withHandle {
            GhosttyVt.nativeSetTheme(
                it,
                theme.foreground?.toUInt()?.toLong() ?: -1L,
                theme.background?.toUInt()?.toLong() ?: -1L,
                theme.cursorColor?.toUInt()?.toLong() ?: -1L,
                LongArray(theme.palette.size) { index ->
                    theme.palette[index]?.toUInt()?.toLong() ?: -1L
                },
            )
            backgroundColor.value = GhosttyVt.nativeGetBackgroundColor(it).takeIf { color -> color != 0 }
        }
        host?.onTerminalChanged()
    }

    public fun finish(exitCode: Int = 0) {
        exitStatus.value = exitCode
    }

    public fun close() {
        cancelClipboardPrompt()
        try {
            transport?.close()
        } catch (e: Exception) {
            logError(TAG, "transport close failed", e)
        }
        transport = null
        mainScope.launch {
            withHandle {
                GhosttyVt.nativeFree(it)
                handle = 0
                terminal.handle = 0
            }
            mainScope.cancel()
        }
    }

    private fun sanitizeInput(data: ByteArray): ByteArray {
        var i = 0
        while (i < data.size) {
            val byte = data[i].toInt()
            if (byte == 0x0A || (byte == 0x1B && isBracketedPasteMarker(data, i))) {
                break
            }
            i++
        }
        if (i == data.size) return data
        val result = ByteArray(data.size)
        data.copyInto(result, endIndex = i)
        var writePosition = i
        while (i < data.size) {
            val byte = data[i]
            if (byte.toInt() == 0x1B && isBracketedPasteMarker(data, i)) {
                i += 6
                continue
            }
            result[writePosition++] = if (byte.toInt() == 0x0A) {
                0x0D
            } else {
                byte
            }
            i++
        }
        return if (writePosition == result.size) {
            result
        } else {
            result.copyOf(writePosition)
        }
    }

    private fun isBracketedPasteMarker(data: ByteArray, i: Int): Boolean = i + 5 < data.size
            && data[i + 1] == '['.code.toByte()
            && data[i + 2] == '2'.code.toByte()
            && data[i + 3] == '0'.code.toByte()
            && (data[i + 4] == '0'.code.toByte() || data[i + 4] == '1'.code.toByte())
            && data[i + 5] == '~'.code.toByte()

    private companion object {
        const val TAG = "GhosttyTerminalSession"
        val RESIZE_SEND_DEBOUNCE = 100.milliseconds

        /** OSC 7 reports a `file://host/path` URL; anything else is shown as is. */
        fun pwdToPath(raw: String): String? {
            if (raw.isEmpty()) return null
            if (!raw.startsWith("file://")) {
                return raw
            }
            val path = fileUriPath(raw)
            return path?.takeIf { it.isNotEmpty() }
        }
    }
}
