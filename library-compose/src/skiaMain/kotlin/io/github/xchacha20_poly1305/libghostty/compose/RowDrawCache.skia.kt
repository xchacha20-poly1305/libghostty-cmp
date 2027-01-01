package io.github.xchacha20_poly1305.libghostty.compose

import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.skiaCanvas
import org.jetbrains.skia.Picture
import org.jetbrains.skia.PictureRecorder

internal actual class RowPicture(private val picture: Picture) {
    actual val isValid: Boolean
        get() = !picture.isClosed

    actual fun draw(canvas: Canvas, top: Float) {
        val skia = canvas.skiaCanvas
        skia.save()
        skia.translate(0f, top)
        skia.drawPicture(picture)
        skia.restore()
    }

    actual fun close() {
        picture.close()
    }
}

internal actual class RowPictureRecorder actual constructor() {
    private var recorder: PictureRecorder? = PictureRecorder()

    actual fun canRecord(canvas: Canvas): Boolean = recorder != null

    actual fun record(width: Float, height: Float, draw: (Canvas) -> Unit): RowPicture? {
        val rec = recorder ?: return null
        val skiaCanvas = rec.beginRecording(0f, 0f, width, height)
        draw(skiaCanvas.asComposeCanvas())
        return RowPicture(rec.finishRecordingAsPicture())
    }

    actual fun close() {
        recorder?.close()
        recorder = null
    }
}
