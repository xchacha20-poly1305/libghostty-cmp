package io.github.xchacha20_poly1305.libghostty


/**
 * What a renderer draws: the viewport grid, cursor and images of a terminal. [update] applies the rows the
 * terminal changed since the last update, so the state is meant to live as long as the renderer.
 *
 * Cell colors are final ARGB values: defaults, inverse video and the selection are already applied.
 */
public class GhosttyRenderState {

    public var columns: Int = 0
        private set

    public var rows: Int = 0
        private set

    /**
     * The number of extra rows captured above the viewport by the last [update].
     * Valid row indices start at `-overscanAbove`.
     *
     * @since 0.6.1
     */
    public var overscanAbove: Int = 0
        private set

    /**
     * The number of extra rows captured below the viewport by the last [update].
     * Valid row indices end at `rows + overscanBelow - 1`.
     *
     * @since 0.6.1
     */
    public var overscanBelow: Int = 0
        private set

    /**
     * The number of extra rows to capture above the viewport on subsequent [update] calls,
     * for smooth scrolling. Clamped to available scrollback; the actual count captured is [overscanAbove].
     *
     * @since 0.6.1
     */
    public var overscanAboveRequest: Int = 0
        set(value) {
            require(value >= 0) { "overscanAboveRequest must be >= 0" }
            field = value
        }

    /**
     * The number of extra rows to capture below the viewport on subsequent [update] calls,
     * for smooth scrolling. Clamped to rows below the viewport; the actual count captured is [overscanBelow].
     *
     * @since 0.6.1
     */
    public var overscanBelowRequest: Int = 0
        set(value) {
            require(value >= 0) { "overscanBelowRequest must be >= 0" }
            field = value
        }

    public var defaultForeground: Int = 0xFFFFFFFF.toInt()
        private set

    public var defaultBackground: Int = 0xFF000000.toInt()
        private set

    /** Cursor column, or -1 when the cursor is outside the viewport. */
    public var cursorColumn: Int = -1
        private set

    public var cursorRow: Int = -1
        private set

    public var cursorStyle: GhosttyCursorStyle = GhosttyCursorStyle.BLOCK
        private set

    public var cursorVisible: Boolean = false
        private set

    public var cursorBlinking: Boolean = false
        private set

    /** The cursor color the program or theme set, or null to use the cell's foreground. */
    public var cursorColor: Int? = null
        private set

    /** Whether the program reads a password: the terminal disabled echo at the cursor. */
    public var passwordInput: Boolean = false
        private set

    public var scrollbar: GhosttyScrollbar = GhosttyScrollbar(0, 0, 0)
        private set

    /** Visible Kitty graphics placements, ordered by layer, z-index, and image ID. */
    public var kittyPlacements: List<GhosttyKittyPlacement> = emptyList()
        private set

    private var buffer = SnapshotBuffer(0)

    /** A new state has seen no rows yet, whatever the terminal already reported to an earlier renderer. */
    private var needsFullSnapshot = true
    private var kittyPlacementsGeneration: Long? = null
    private var foreground = IntArray(0)
    private var background = IntArray(0)
    private var textOffset = IntArray(0)
    private var textLength = IntArray(0)
    private var flags = IntArray(0)
    private var rowChars = emptyArray<CharArray>()
    private var rowSelectionStart = IntArray(0)
    private var rowSelectionEnd = IntArray(0)
    private var rowIdSerial = LongArray(0)
    private var rowIdY = IntArray(0)
    private var rowVersion = LongArray(0)
    private var rowContentHash = LongArray(0)
    private var nextRowVersion = 0L

    private fun slot(row: Int): Int = row + overscanAbove

    private fun cellIndex(column: Int, row: Int): Int = (row + overscanAbove) * columns + column

    public fun foreground(column: Int, row: Int): Int = foreground[cellIndex(column, row)]

    public fun background(column: Int, row: Int): Int = background[cellIndex(column, row)]

    /**
     * Whether the cell paints a background over images in [GhosttyImageLayer.BELOW_BACKGROUND].
     *
     * @since 0.5.0
     */
    public fun hasBackground(column: Int, row: Int): Boolean {
        val slot = slot(row)
        return flags(column, row) and GhosttyCellFlags.BG_NONE == 0 ||
                flags(column, row) and GhosttyCellFlags.INVERSE != 0 ||
                (rowSelectionStart[slot] >= 0 && column in rowSelectionStart[slot]..rowSelectionEnd[slot])
    }

    /** [GhosttyCellFlags] bits of a cell. */
    public fun flags(column: Int, row: Int): Int = flags[cellIndex(column, row)] and FLAGS_MASK

    /** The underline style of a cell, one of the `GhosttyCellFlags.UNDERLINE_*` values. */
    public fun underline(column: Int, row: Int): Int = flags[cellIndex(column, row)] ushr UNDERLINE_SHIFT

    /** The UTF-16 text of a row; each cell's text is at [textOffset] with [textLength] chars. */
    public fun rowText(row: Int): CharArray = rowChars[slot(row)]

    public fun textOffset(column: Int, row: Int): Int = textOffset[cellIndex(column, row)]

    public fun textLength(column: Int, row: Int): Int = textLength[cellIndex(column, row)]

    /** The selected columns of a row, both included. */
    public fun selection(row: Int): IntRange? {
        val slot = slot(row)
        val start = rowSelectionStart[slot]
        return if (start < 0) null else start..rowSelectionEnd[slot]
    }

    /**
     * The page generation part of a row's stable identity across updates, or 0 before the row is populated.
     * Together with [rowIdY], identifies the same logical terminal row even when it moves to another viewport row
     * on scroll.
     *
     * @since 0.6.1
     */
    public fun rowIdSerial(row: Int): Long = rowIdSerial[slot(row)]

    /**
     * The within-page row index part of a row's stable identity across updates.
     * Together with [rowIdSerial], identifies the same logical terminal row even when it moves to another viewport row
     * on scroll.
     *
     * @since 0.6.1
     */
    public fun rowIdY(row: Int): Int = rowIdY[slot(row)]

    /**
     * A monotonically increasing version for viewport [row], bumped whenever that row is rewritten by [update].
     * Clean rows skipped by partial updates keep their version.
     *
     * @since 0.6.1
     */
    public fun rowVersion(row: Int): Long = rowVersion[slot(row)]

    /**
     * A 64-bit hash of the resolved cells, text, and selection of [row]. Matches identically when an unchanged
     * row moves to another viewport position on scroll, and changes when its text, colors, attributes, or selection
     * change.
     *
     * @since 0.6.1
     */
    public fun rowContentHash(row: Int): Long = rowContentHash[slot(row)]

    /**
     * Reads the terminal's changes. [selectionBackground] and [selectionForeground] color selected cells; without
     * them selection inverts the cell colors. Returns false when nothing changed.
     */
    public fun update(
        terminal: GhosttyTerminal,
        selectionBackground: Int? = null,
        selectionForeground: Int? = null,
    ): Boolean {
        var changed = false
        while (true) {
            if (buffer.capacity() < HEADER_BYTES) {
                buffer = allocate(HEADER_BYTES)
            }
            val rowCount = terminal.snapshot(
                buffer,
                full = needsFullSnapshot,
                overscanAbove = overscanAboveRequest,
                overscanBelow = overscanBelowRequest,
            )
            if (rowCount < 0) return false
            needsFullSnapshot = false
            changed = applyRows(rowCount, selectionBackground, selectionForeground) || changed
            if (buffer.getInt(TRUNCATED_OFFSET) == 0) break
            // The rows that did not fit stay dirty in the terminal; read them into a larger buffer.
            buffer = allocate(maxOf(buffer.capacity() * 2, requiredCapacity()))
        }
        return applyScrollbarAndImages(terminal.handle, terminal.scrollbar, changed)
    }

    /**
     * Reads changes from [session], holding its terminal lock only while capturing the terminal state.
     * Must be called on the main thread.
     *
     * [selectionBackground] and [selectionForeground] color selected cells; without them selection inverts the cell
     * colors. Returns false when nothing changed or the session is closed.
     *
     * @since 0.6.1
     */
    public fun update(
        session: GhosttyTerminalSession,
        selectionBackground: Int? = session.selectionBackground,
        selectionForeground: Int? = session.selectionForeground,
    ): Boolean {
        val capture = session.beginRenderUpdate(
            full = needsFullSnapshot,
            overscanAbove = overscanAboveRequest,
            overscanBelow = overscanBelowRequest,
        ) ?: return false
        var changed = false
        while (true) {
            if (buffer.capacity() < HEADER_BYTES) {
                buffer = allocate(HEADER_BYTES)
            }
            val rowCount = GhosttyVt.nativeFinishSnapshot(capture.handle, buffer)
            if (rowCount < 0) return false
            needsFullSnapshot = false
            changed = applyRows(rowCount, selectionBackground, selectionForeground) || changed
            if (buffer.getInt(TRUNCATED_OFFSET) == 0) break
            // The rows that did not fit stay dirty in the render state; read them into a larger buffer.
            buffer = allocate(maxOf(buffer.capacity() * 2, requiredCapacity()))
        }
        return applyScrollbarAndImages(capture.handle, capture.scrollbar, changed)
    }

    private fun applyScrollbarAndImages(handle: Long, newScrollbar: GhosttyScrollbar, changed: Boolean): Boolean {
        val scrolled = newScrollbar != scrollbar
        scrollbar = newScrollbar
        val generation = buffer.getLong(IMAGES_GENERATION_OFFSET)
        val imagesChanged = if (generation != kittyPlacementsGeneration) {
            val placements = readKittyPlacements(handle)
            val placementsChanged = placements != kittyPlacements
            kittyPlacements = placements
            kittyPlacementsGeneration = generation
            placementsChanged
        } else {
            false
        }
        return changed || scrolled || imagesChanged
    }

    private fun allocate(capacity: Int): SnapshotBuffer = SnapshotBuffer(capacity)

    private fun requiredCapacity(): Int {
        val cols = buffer.getInt(COLUMNS_OFFSET).coerceAtLeast(columns)
        val rows = buffer.getInt(ROWS_OFFSET).coerceAtLeast(rows)
        val above = buffer.getInt(OVERSCAN_ABOVE_OFFSET).coerceAtLeast(overscanAbove)
        val below = buffer.getInt(OVERSCAN_BELOW_OFFSET).coerceAtLeast(overscanBelow)
        val totalRows = rows + above + below
        return HEADER_BYTES + totalRows * (ROW_HEADER_BYTES + cols * (CELL_RECORD_BYTES + TEXT_UNITS_PER_CELL * 2) + 4)
    }

    /** Applies the header and [rowCount] rows of the snapshot in [buffer]. */
    private fun applyRows(rowCount: Int, selectionBackground: Int?, selectionForeground: Int?): Boolean {
        val buffer = buffer
        buffer.position(0)
        check(buffer.int == SNAPSHOT_VERSION) { "snapshot version mismatch" }
        val dirty = buffer.int
        val snapshotColumns = buffer.int
        val snapshotRows = buffer.int
        val newBackground = buffer.int
        val newForeground = buffer.int
        val newCursorColumn = buffer.int
        val newCursorRow = buffer.int
        val cursorStyleValue = buffer.int
        val newCursorStyle = GhosttyCursorStyle.entries.firstOrNull {
            it.nativeValue == cursorStyleValue
        } ?: GhosttyCursorStyle.BLOCK
        val newCursorVisible = buffer.int != 0
        buffer.int
        val newCursorBlinking = buffer.int != 0
        val newCursorColor = buffer.int.takeIf { it != 0 }
        buffer.int
        val newPasswordInput = buffer.int != 0

        buffer.long // Image list generation is read after all rows have been applied.
        val newOverscanAbove = buffer.int
        val newOverscanBelow = buffer.int

        val changed = dirty != DIRTY_FALSE
                || newOverscanAbove != overscanAbove
                || newOverscanBelow != overscanBelow
                || newCursorColumn != cursorColumn
                || newCursorRow != cursorRow
                || newCursorStyle != cursorStyle
                || newCursorVisible != cursorVisible
                || newCursorBlinking != cursorBlinking
                || newCursorColor != cursorColor
                || newPasswordInput != passwordInput
        resize(snapshotColumns, snapshotRows, newOverscanAbove, newOverscanBelow)
        defaultBackground = newBackground
        defaultForeground = newForeground
        cursorColumn = newCursorColumn
        cursorRow = newCursorRow
        cursorStyle = newCursorStyle
        cursorVisible = newCursorVisible
        cursorBlinking = newCursorBlinking
        cursorColor = newCursorColor
        passwordInput = newPasswordInput
        repeat(rowCount) { readRow(buffer, selectionBackground, selectionForeground) }
        return changed
    }

    private fun resize(newColumns: Int, newRows: Int, newOverscanAbove: Int, newOverscanBelow: Int) {
        if (newColumns == columns &&
            newRows == rows &&
            newOverscanAbove == overscanAbove &&
            newOverscanBelow == overscanBelow
        ) {
            return
        }
        columns = newColumns
        rows = newRows
        overscanAbove = newOverscanAbove
        overscanBelow = newOverscanBelow
        val totalRows = newOverscanAbove + newRows + newOverscanBelow
        val cells = newColumns * totalRows
        foreground = IntArray(cells)
        background = IntArray(cells)
        textOffset = IntArray(cells)
        textLength = IntArray(cells)
        flags = IntArray(cells)
        rowChars = Array(totalRows) { CharArray(0) }
        rowSelectionStart = IntArray(totalRows) { -1 }
        rowSelectionEnd = IntArray(totalRows) { -1 }
        rowIdSerial = LongArray(totalRows)
        rowIdY = IntArray(totalRows)
        rowVersion = LongArray(totalRows)
        rowContentHash = LongArray(totalRows)
    }

    private fun readRow(buffer: SnapshotBuffer, selectionBackground: Int?, selectionForeground: Int?) {
        val row = buffer.int
        val selectionStart = buffer.int
        var selectionEnd = buffer.int
        val textUnits = buffer.int
        val serial = buffer.long
        val idY = buffer.int
        val cellsPosition = buffer.position()
        val textPosition = cellsPosition + columns * CELL_RECORD_BYTES
        val next = textPosition + textUnits * 2 + if (textUnits % 2 != 0) 2 else 0
        if (row !in -overscanAbove until rows + overscanBelow) {
            buffer.position(next)
            return
        }
        val slot = slot(row)

        buffer.position(textPosition)
        if (rowChars[slot].size < textUnits) rowChars[slot] = CharArray(textUnits)
        val chars = rowChars[slot]
        for (i in 0 until textUnits) chars[i] = buffer.char

        buffer.position(cellsPosition)
        val base = slot * columns
        var hash = FNV_OFFSET_BASIS
        hash = (hash xor columns.toLong()) * FNV_PRIME
        hash = (hash xor selectionStart.toLong()) * FNV_PRIME
        for (col in 0 until columns) {
            var fg = buffer.int
            var bg = buffer.int
            val offset = buffer.short.toInt() and 0xFFFF
            val length = buffer.short.toInt() and 0xFFFF
            val cellFlags = buffer.short.toInt() and 0xFFFF
            val underline = buffer.short.toInt() and UNDERLINE_MASK
            // A selection ending on a wide character covers its spacer too.
            if (col == selectionEnd && cellFlags and GhosttyCellFlags.WIDE != 0) selectionEnd++
            if (cellFlags and GhosttyCellFlags.FG_DEFAULT != 0) fg = defaultForeground
            if (cellFlags and GhosttyCellFlags.BG_NONE != 0) bg = defaultBackground
            if (cellFlags and GhosttyCellFlags.INVERSE != 0) fg = bg.also { bg = fg }
            if (selectionStart >= 0 && col in selectionStart..selectionEnd) {
                if (selectionBackground != null) {
                    bg = selectionBackground
                    if (selectionForeground != null) {
                        fg = selectionForeground
                    }
                } else {
                    fg = bg.also { bg = fg }
                }
            }
            val packedFlags = cellFlags or (underline shl UNDERLINE_SHIFT)
            foreground[base + col] = fg
            background[base + col] = bg
            textOffset[base + col] = offset
            textLength[base + col] = length
            flags[base + col] = packedFlags

            hash = (hash xor fg.toLong()) * FNV_PRIME
            hash = (hash xor bg.toLong()) * FNV_PRIME
            hash = (hash xor packedFlags.toLong()) * FNV_PRIME
            hash = (hash xor length.toLong()) * FNV_PRIME
            for (i in 0 until length) {
                hash = (hash xor chars[offset + i].code.toLong()) * FNV_PRIME
            }
        }
        val clampedSelectionEnd = selectionEnd.coerceAtMost(columns - 1)
        hash = (hash xor clampedSelectionEnd.toLong()) * FNV_PRIME
        rowSelectionStart[slot] = selectionStart
        rowSelectionEnd[slot] = clampedSelectionEnd
        rowIdSerial[slot] = serial
        rowIdY[slot] = idY
        rowContentHash[slot] = hash
        rowVersion[slot] = ++nextRowVersion
        buffer.position(next)
    }

    private fun readKittyPlacements(handle: Long): List<GhosttyKittyPlacement> {
        val data = GhosttyVt.nativeKittyPlacements(handle) ?: return emptyList()
        return (0 until data.size / GhosttyVt.KITTY_PLACEMENT_LONGS).map { index ->
            val i = index * GhosttyVt.KITTY_PLACEMENT_LONGS
            GhosttyKittyPlacement(
                imageId = data[i].toInt(),
                imageGeneration = data[i + 1],
                column = data[i + 2].toInt(),
                row = data[i + 3].toInt(),
                offsetX = data[i + 4].toInt(),
                offsetY = data[i + 5].toInt(),
                width = data[i + 6].toInt(),
                height = data[i + 7].toInt(),
                sourceX = data[i + 8].toInt(),
                sourceY = data[i + 9].toInt(),
                sourceWidth = data[i + 10].toInt(),
                sourceHeight = data[i + 11].toInt(),
                z = data[i + 12].toInt(),
                layer = GhosttyImageLayer.entries[data[i + 13].toInt()],
            )
        }
    }

    private companion object {
        const val SNAPSHOT_VERSION = 5
        const val HEADER_BYTES = 76
        const val ROW_HEADER_BYTES = 28
        const val CELL_RECORD_BYTES = 16
        const val TEXT_UNITS_PER_CELL = 4
        const val COLUMNS_OFFSET = 8
        const val ROWS_OFFSET = 12
        const val TRUNCATED_OFFSET = 52
        const val DIRTY_FALSE = 0
        const val IMAGES_GENERATION_OFFSET = 60
        const val OVERSCAN_ABOVE_OFFSET = 68
        const val OVERSCAN_BELOW_OFFSET = 72
        const val UNDERLINE_MASK = 0x7
        const val UNDERLINE_SHIFT = 16
        const val FLAGS_MASK = (1 shl UNDERLINE_SHIFT) - 1
        const val FNV_OFFSET_BASIS = -3750763034362895579L // 0xcbf29ce484222325
        const val FNV_PRIME = 1099511628211L // 0x100000001b3
    }
}

/** Cell attribute bits of [GhosttyRenderState.flags]. */
public object GhosttyCellFlags {
    public const val BOLD: Int = 1 shl 0
    public const val ITALIC: Int = 1 shl 1
    public const val FAINT: Int = 1 shl 2
    public const val UNDERLINE: Int = 1 shl 3
    public const val STRIKETHROUGH: Int = 1 shl 4
    public const val INVERSE: Int = 1 shl 5
    public const val INVISIBLE: Int = 1 shl 6

    /** The first cell of a two-cell character. */
    public const val WIDE: Int = 1 shl 7

    /** The second cell of a two-cell character, which has nothing to draw. */
    public const val SPACER: Int = 1 shl 8
    public const val FG_DEFAULT: Int = 1 shl 9
    public const val BG_NONE: Int = 1 shl 10

    public const val UNDERLINE_SINGLE: Int = 1
    public const val UNDERLINE_DOUBLE: Int = 2
    public const val UNDERLINE_CURLY: Int = 3
    public const val UNDERLINE_DOTTED: Int = 4
    public const val UNDERLINE_DASHED: Int = 5
}

/**
 * Where to draw part of a Kitty graphics image: the source rectangle of the image, in pixels, onto a
 * [width] x [height] pixel rectangle that starts [offsetX], [offsetY] pixels into the viewport cell at [column],
 * [row]. The row is negative when the image starts above the viewport. Draw in [layer] order, then by [z].
 */
public data class GhosttyKittyPlacement(
    val imageId: Int,
    /** Changes whenever the image pixels do. */
    val imageGeneration: Long,
    val column: Int,
    val row: Int,
    val offsetX: Int,
    val offsetY: Int,
    val width: Int,
    val height: Int,
    val sourceX: Int,
    val sourceY: Int,
    val sourceWidth: Int,
    val sourceHeight: Int,
    val z: Int,
    /**
     * The drawing order relative to cell backgrounds and text.
     *
     * @since 0.5.0
     */
    val layer: GhosttyImageLayer = when {
        z < Int.MIN_VALUE / 2 -> GhosttyImageLayer.BELOW_BACKGROUND
        z < 0 -> GhosttyImageLayer.BELOW_TEXT
        else -> GhosttyImageLayer.ABOVE_TEXT
    },
)

/**
 * Image drawing order relative to cell backgrounds and text.
 *
 * @since 0.5.0
 */
public enum class GhosttyImageLayer {
    /**
     * Draw before painting cell backgrounds.
     *
     * @since 0.5.0
     */
    BELOW_BACKGROUND,

    /**
     * Draw after cell backgrounds and before text.
     *
     * @since 0.5.0
     */
    BELOW_TEXT,

    /**
     * Draw over text.
     *
     * @since 0.5.0
     */
    ABOVE_TEXT,
}
