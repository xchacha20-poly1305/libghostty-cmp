package io.github.xchacha20_poly1305.libghostty.demo

import android.content.Context
import io.github.xchacha20_poly1305.libghostty.GhosttyTerminalSession
import io.github.xchacha20_poly1305.libghostty.extras.GhosttyTerminfo
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

internal class AndroidShellSession private constructor(
    val session: GhosttyTerminalSession,
    private val sendInputFn: (ByteArray) -> Unit,
) {
    fun clear() {
        sendCommand("printf '\\033[2J\\033[3J\\033[H'")
    }

    fun sendCommand(command: String) {
        sendInputFn("$command\n".encodeToByteArray())
    }

    fun close() {
        session.close()
    }

    companion object {
        const val SHELL_PATH: String = "/system/bin/sh"

        fun start(context: Context): AndroidShellSession {
            val terminfoDir = File(context.filesDir, "terminfo")
            GhosttyTerminfo.install(terminfoDir)
            DemoWorkspace.prepare(context)

            val binDir = File(context.filesDir, "bin").absolutePath
            val existingPath = System.getenv("PATH").orEmpty()
            val pathValue = if (existingPath.isEmpty()) {
                binDir
            } else {
                "$binDir:$existingPath"
            }

            val env = LinkedHashMap<String, String>(System.getenv()).apply {
                put("PATH", pathValue)
                put("TERMINFO", terminfoDir.absolutePath)
                put("TERM", GhosttyTerminfo.TERM)
                put("COLORTERM", "truecolor")
                put("HOME", context.filesDir.absolutePath)
                put("TMPDIR", context.cacheDir.absolutePath)
                put("VIMRUNTIME", File(context.filesDir, "vim/runtime").absolutePath)
                put("ENV", File(context.filesDir, ".mkshrc").absolutePath)
                put("EDITOR", "vim")
                put("LANG", "en_US.UTF-8")
            }

            val session = GhosttyTerminalSession(
                GhosttyTerminalSession.Options(
                    terminfoName = GhosttyTerminfo.TERM,
                    defaultGraphemeCluster = true,
                ),
            )

            val cols = session.columns.coerceAtLeast(80)
            val rows = session.rows.coerceAtLeast(24)
            (val masterFd, val wakeupFd, val childPid) = try {
                AndroidPty.open(
                    shellPath = SHELL_PATH,
                    cwd = context.filesDir.absolutePath,
                    env = env,
                    cols = cols,
                    rows = rows,
                    widthPx = 0,
                    heightPx = 0,
                )
            } catch (t: Throwable) {
                session.close()
                throw t
            }

            val closed = AtomicBoolean(false)
            val reaped = AtomicBoolean(false)
            val writer: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "android-pty-writer").apply {
                    isDaemon = true
                }
            }
            val readerThread = AtomicReference<Thread?>(null)

            val transport = object : GhosttyTerminalSession.Transport {
                override fun sendInput(data: ByteArray) {
                    if (closed.get() || data.isEmpty()) return
                    val payload = data.copyOf()
                    try {
                        writer.execute {
                            if (!closed.get()) {
                                AndroidPty.write(masterFd, payload, 0, payload.size)
                            }
                        }
                    } catch (_: RejectedExecutionException) {
                        // Writer already shut down.
                    }
                }

                override fun sendResize(columns: Int, rows: Int, widthPixels: Int, heightPixels: Int) {
                    if (!closed.get()) {
                        AndroidPty.resize(masterFd, columns, rows, widthPixels, heightPixels)
                    }
                }

                override fun close() {
                    if (!closed.compareAndSet(false, true)) {
                        return
                    }
                    writer.shutdownNow()
                    try {
                        writer.awaitTermination(500, TimeUnit.MILLISECONDS)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                    AndroidPty.wakeup(wakeupFd)
                    val reader = readerThread.get()
                    if (reader != null && Thread.currentThread() !== reader) {
                        try {
                            reader.join(2000)
                        } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                        }
                    }
                    val pidToReap = if (reaped.compareAndSet(false, true)) {
                        childPid
                    } else {
                        -1
                    }
                    AndroidPty.close(masterFd, wakeupFd, pidToReap)
                }
            }
            session.transport = transport

            readerThread.set(thread(name = "android-pty-reader", isDaemon = true) {
                val buffer = ByteArray(64 * 1024)
                while (!closed.get()) {
                    val n = AndroidPty.read(masterFd, wakeupFd, buffer, 0, buffer.size)
                    if (n < 0) break
                    if (n > 0) {
                        session.feedOutput(buffer, 0, n)
                    }
                }
                if (!closed.get() && reaped.compareAndSet(false, true)) {
                    val exitStatus = AndroidPty.waitPid(childPid)
                    session.finish(exitStatus)
                }
            })

            return AndroidShellSession(session) { bytes ->
                transport.sendInput(bytes)
            }
        }
    }
}
