import io.github.xchacha20_poly1305.libghostty.GhosttyTerminalSession

internal class UnkernelTerminal private constructor(
    val session: GhosttyTerminalSession,
    private val handle: UnkernelHandle,
) {
    fun sendText(text: String) {
        if (session.exitStatus.value != null) return
        handle.write(text.encodeToByteArray())
    }

    fun clear() {
        sendText(CLEAR_COMMAND)
    }

    fun close() {
        session.close()
    }

    internal class EarlyBuffer {
        private val chunks = ArrayDeque<ByteArray>()
        private var exitCode: Int? = null
        private var session: GhosttyTerminalSession? = null

        fun onOutput(chunk: ByteArray) {
            val target = session
            if (target != null) {
                target.feedOutput(chunk)
            } else {
                chunks.addLast(chunk)
            }
        }

        fun onExit(code: Int) {
            val target = session
            if (target != null) {
                target.finish(code)
            } else {
                exitCode = code
            }
        }

        fun attach(target: GhosttyTerminalSession) {
            session = target
            while (chunks.isNotEmpty()) {
                target.feedOutput(chunks.removeFirst())
            }
            exitCode?.let { target.finish(it) }
        }
    }

    internal class Pending internal constructor(
        private val handle: UnkernelHandle,
        private val buffer: EarlyBuffer,
    ) {
        fun attach(onResize: (Int, Int) -> Unit): UnkernelTerminal {
            val session = GhosttyTerminalSession(
                GhosttyTerminalSession.Options(defaultGraphemeCluster = true),
            )
            try {
                session.transport = object : GhosttyTerminalSession.Transport {
                    override fun sendInput(data: ByteArray) {
                        handle.write(data)
                    }

                    override fun sendResize(
                        columns: Int,
                        rows: Int,
                        widthPixels: Int,
                        heightPixels: Int,
                    ) {
                        handle.resize(columns, rows, widthPixels, heightPixels)
                        onResize(columns, rows)
                    }

                    override fun close() {
                        handle.close()
                    }
                }
                buffer.attach(session)
                return UnkernelTerminal(session, handle)
            } catch (error: Throwable) {
                handle.close()
                session.close()
                throw error
            }
        }

        fun close() {
            handle.close()
        }
    }

    companion object {
        private const val CLEAR_COMMAND: String = "printf '\\033[2J\\033[3J\\033[H'\n"

        suspend fun boot(
            onProgress: (String) -> Unit = {},
        ): Pending {
            val buffer = EarlyBuffer()
            val handle = startUnkernelSession(
                cols = 80,
                rows = 24,
                onOutput = buffer::onOutput,
                onExit = buffer::onExit,
                onProgress = onProgress,
            )
            return Pending(handle, buffer)
        }

        suspend fun start(
            onResize: (Int, Int) -> Unit,
            onProgress: (String) -> Unit = {},
        ): UnkernelTerminal {
            val pending = boot(onProgress)
            return pending.attach(onResize)
        }
    }
}
