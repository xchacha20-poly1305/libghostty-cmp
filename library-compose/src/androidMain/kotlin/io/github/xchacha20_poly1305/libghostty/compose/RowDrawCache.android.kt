package io.github.xchacha20_poly1305.libghostty.compose

import android.graphics.RenderNode
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.nativeCanvas
import kotlin.math.ceil

internal actual class RowPicture(private val node: Any) {
    // Android can discard a RenderNode's display list while its row is off-screen.
    actual val isValid: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && AndroidRenderNodeApi.hasDisplayList(node)

    actual fun draw(canvas: Canvas, top: Float) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            AndroidRenderNodeApi.draw(canvas, node, top)
        }
    }

    actual fun close() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            AndroidRenderNodeApi.discard(node)
        }
    }
}

internal actual class RowPictureRecorder actual constructor() {
    actual fun canRecord(canvas: Canvas): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && canvas.nativeCanvas.isHardwareAccelerated

    actual fun record(width: Float, height: Float, draw: (Canvas) -> Unit): RowPicture? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        return AndroidRenderNodeApi.record(width, height, draw)
    }

    actual fun close() = Unit
}

@RequiresApi(Build.VERSION_CODES.Q)
private object AndroidRenderNodeApi {
    fun hasDisplayList(node: Any): Boolean = (node as RenderNode).hasDisplayList()

    fun record(width: Float, height: Float, draw: (Canvas) -> Unit): RowPicture {
        val node = RenderNode("GhosttyRow")
        val w = ceil(width).toInt().coerceAtLeast(1)
        val h = ceil(height).toInt().coerceAtLeast(1)
        node.setPosition(0, 0, w, h)
        val recordingCanvas = node.beginRecording(w, h)
        try {
            draw(Canvas(recordingCanvas))
        } finally {
            node.endRecording()
        }
        return RowPicture(node)
    }

    fun draw(canvas: Canvas, node: Any, top: Float) {
        val native = canvas.nativeCanvas
        native.save()
        native.translate(0f, top)
        native.drawRenderNode(node as RenderNode)
        native.restore()
    }

    fun discard(node: Any) {
        (node as RenderNode).discardDisplayList()
    }
}
