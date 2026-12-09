@file:OptIn(ExperimentalWasmJsInterop::class)

import kotlinx.coroutines.await
import org.khronos.webgl.Int8Array
import org.khronos.webgl.toByteArray
import org.khronos.webgl.toInt8Array
import kotlin.js.JsAny
import kotlin.js.Promise

internal data class UnkernelSupport(
    val ok: Boolean,
    val summary: String,
)

internal interface UnkernelHandle {
    fun write(data: ByteArray)
    fun resize(cols: Int, rows: Int, widthPixels: Int, heightPixels: Int)
    fun close()
}

@JsModule("./unkernel-bridge.mjs")
private external object JsUnkernelBridge : JsAny {
    fun checkUnkernelSupport(): Promise<JsSupportReport>
    fun startUnkernelSession(
        cols: Int,
        rows: Int,
        onOutput: (Int8Array) -> Unit,
        onExit: (Int) -> Unit,
        onProgress: (String) -> Unit,
    ): Promise<JsUnkernelHandle>
}

private external interface JsSupportReport : JsAny {
    val ok: Boolean
    val summary: String
}

private external interface JsUnkernelHandle : JsAny {
    fun write(data: Int8Array)
    fun resize(cols: Int, rows: Int, widthPx: Int, heightPx: Int)
    fun close()
}

internal suspend fun checkUnkernelSupport(): UnkernelSupport {
    val report = JsUnkernelBridge.checkUnkernelSupport().await()
    return UnkernelSupport(ok = report.ok, summary = report.summary)
}

internal suspend fun startUnkernelSession(
    cols: Int,
    rows: Int,
    onOutput: (ByteArray) -> Unit,
    onExit: (Int) -> Unit,
    onProgress: (String) -> Unit,
): UnkernelHandle {
    val handle = JsUnkernelBridge.startUnkernelSession(
        cols = cols,
        rows = rows,
        onOutput = { chunk -> onOutput(chunk.toByteArray()) },
        onExit = onExit,
        onProgress = onProgress,
    ).await()
    return object : UnkernelHandle {
        override fun write(data: ByteArray) {
            handle.write(data.toInt8Array())
        }

        override fun resize(cols: Int, rows: Int, widthPixels: Int, heightPixels: Int) {
            handle.resize(cols, rows, widthPixels, heightPixels)
        }

        override fun close() {
            handle.close()
        }
    }
}
