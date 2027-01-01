package io.github.xchacha20_poly1305.libghostty.compose

import androidx.compose.ui.graphics.Canvas
import io.github.xchacha20_poly1305.libghostty.GhosttyRenderState
import kotlin.math.max

/**
 * Platform-recorded display list for a single terminal row (text + underlines + strikethroughs) recorded at local
 * `y = 0` and replayed at any viewport row's `top` offset.
 */
internal expect class RowPicture {
    /** Whether the platform still holds the recorded drawing commands. */
    val isValid: Boolean

    fun draw(canvas: Canvas, top: Float)
    fun close()
}

/**
 * Platform recorder creating [RowPicture] instances. Owned by [RowDrawCache] and closed on dispose.
 */
internal expect class RowPictureRecorder() {
    fun canRecord(canvas: Canvas): Boolean
    fun record(width: Float, height: Float, draw: (Canvas) -> Unit): RowPicture?
    fun close()
}

/**
 * Bounded LRU cache of recorded terminal rows keyed by each row's stable `(rowIdSerial, rowIdY)` identity and
 * verified against its `rowContentHash`. A per-slot fast path avoids map lookups when a viewport row's `rowVersion`
 * has not changed.
 */
internal class RowDrawCache {
    private val recorder = RowPictureRecorder()
    private val entries = LinkedHashMap<RowKey, Entry>()
    private var slotVersions = LongArray(0)
    private var slotEntries = arrayOfNulls<Entry>(0)

    private var cachedGlyphs: GlyphPainter? = null
    private var cachedColumns = 0
    private var cachedRows = 0
    private var cachedCellWidth = 0f
    private var cachedCellHeight = 0f
    private var cachedThickness = 0f

    var maxEntries: Int = MIN_CAPACITY
        private set

    var hits: Int = 0
        private set
    var misses: Int = 0
        private set

    val size: Int
        get() = entries.size

    fun resetStats() {
        hits = 0
        misses = 0
    }

    fun prepare(
        glyphs: GlyphPainter,
        columns: Int,
        rows: Int,
        cellWidth: Float,
        cellHeight: Float,
        thickness: Float,
    ) {
        if (cachedGlyphs !== glyphs ||
            cachedColumns != columns ||
            cachedCellWidth != cellWidth ||
            cachedCellHeight != cellHeight ||
            cachedThickness != thickness
        ) {
            clear()
            cachedGlyphs = glyphs
            cachedColumns = columns
            cachedCellWidth = cellWidth
            cachedCellHeight = cellHeight
            cachedThickness = thickness
        }
        if (cachedRows != rows) {
            cachedRows = rows
            slotVersions = LongArray(rows)
            slotEntries = arrayOfNulls(rows)
            for (entry in entries.values) {
                entry.slotIndex = -1
            }
            maxEntries = max(rows * 2, MIN_CAPACITY)
            evictOverflow()
        }
    }

    fun drawRow(
        canvas: Canvas,
        render: GhosttyRenderState,
        row: Int,
        top: Float,
        rowWidth: Float,
        cellHeight: Float,
        bypassCache: Boolean,
        draw: (Canvas, Float) -> Unit,
    ) {
        if (bypassCache || !recorder.canRecord(canvas)) {
            misses++
            draw(canvas, top)
            return
        }

        val slot = row + render.overscanAbove
        val version = render.rowVersion(row)
        if (version != 0L && slot in slotVersions.indices && slotVersions[slot] == version) {
            val slotEntry = slotEntries[slot]
            if (slotEntry != null && slotEntry.picture.isValid) {
                // Keep active visible rows at the MRU end so scrolling other regions cannot evict them.
                entries.remove(slotEntry.key)
                entries[slotEntry.key] = slotEntry
                hits++
                slotEntry.picture.draw(canvas, top)
                return
            }
        }

        val serial = render.rowIdSerial(row)
        val idY = render.rowIdY(row)
        val contentHash = render.rowContentHash(row)
        val key = RowKey(serial, idY)

        val existing = entries.remove(key)
        if (existing != null) {
            if (existing.contentHash == contentHash && existing.picture.isValid) {
                entries[key] = existing
                bindSlot(slot, version, existing)
                hits++
                existing.picture.draw(canvas, top)
                return
            }
            unbindSlot(existing)
            existing.picture.close()
        }

        misses++
        val picture = recorder.record(rowWidth, cellHeight) { recCanvas ->
            draw(recCanvas, 0f)
        }
        if (picture == null) {
            draw(canvas, top)
            return
        }
        val entry = Entry(key, contentHash, picture)
        entries[key] = entry
        bindSlot(slot, version, entry)
        evictOverflow()
        picture.draw(canvas, top)
    }

    fun clear() {
        for (entry in entries.values) {
            entry.slotIndex = -1
            entry.picture.close()
        }
        entries.clear()
        slotVersions.fill(0L)
        slotEntries.fill(null)
    }

    fun dispose() {
        clear()
        recorder.close()
        cachedGlyphs = null
        cachedColumns = 0
        cachedRows = 0
        cachedCellWidth = 0f
        cachedCellHeight = 0f
        cachedThickness = 0f
    }

    private fun bindSlot(slot: Int, version: Long, entry: Entry) {
        if (slot !in slotEntries.indices) return
        val oldSlot = entry.slotIndex
        if (oldSlot in slotEntries.indices && slotEntries[oldSlot] === entry) {
            slotEntries[oldSlot] = null
            slotVersions[oldSlot] = 0L
        }
        val displaced = slotEntries[slot]
        if (displaced != null && displaced !== entry) {
            displaced.slotIndex = -1
        }
        slotEntries[slot] = entry
        slotVersions[slot] = version
        entry.slotIndex = slot
    }

    private fun unbindSlot(entry: Entry) {
        val slot = entry.slotIndex
        if (slot in slotEntries.indices && slotEntries[slot] === entry) {
            slotEntries[slot] = null
            slotVersions[slot] = 0L
        }
        entry.slotIndex = -1
    }

    private fun evictOverflow() {
        if (entries.size <= maxEntries) return
        val iterator = entries.entries.iterator()
        while (entries.size > maxEntries && iterator.hasNext()) {
            val eldest = iterator.next().value
            iterator.remove()
            unbindSlot(eldest)
            eldest.picture.close()
        }
    }

    private data class RowKey(val serial: Long, val idY: Int)

    private class Entry(
        val key: RowKey,
        val contentHash: Long,
        val picture: RowPicture,
        var slotIndex: Int = -1,
    )

    private companion object {
        const val MIN_CAPACITY = 128
    }
}
