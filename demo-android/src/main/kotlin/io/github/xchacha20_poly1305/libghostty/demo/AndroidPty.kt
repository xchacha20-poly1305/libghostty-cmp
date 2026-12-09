package io.github.xchacha20_poly1305.libghostty.demo

import java.io.IOException

internal object AndroidPty {
    init {
        System.loadLibrary("demo_pty_jni")
    }

    data class Handle(
        val masterFd: Int,
        val wakeupFd: Int,
        val childPid: Int,
    )

    @Throws(IOException::class)
    fun open(
        shellPath: String,
        cwd: String,
        env: Map<String, String>,
        cols: Int,
        rows: Int,
        widthPx: Int,
        heightPx: Int,
    ): Handle {
        val envp = env.entries.map { (key, value) -> "$key=$value" }.toTypedArray()
        val result = nativeOpen(shellPath, cwd, envp, cols, rows, widthPx, heightPx)
        return Handle(
            masterFd = result[0].toInt(),
            wakeupFd = result[1].toInt(),
            childPid = result[2].toInt(),
        )
    }

    fun resize(masterFd: Int, cols: Int, rows: Int, widthPx: Int, heightPx: Int) {
        nativeResize(masterFd, cols, rows, widthPx, heightPx)
    }

    fun read(masterFd: Int, wakeupFd: Int, buf: ByteArray, offset: Int, len: Int): Int =
        nativeRead(masterFd, wakeupFd, buf, offset, len)

    fun write(masterFd: Int, buf: ByteArray, offset: Int, len: Int): Int =
        nativeWrite(masterFd, buf, offset, len)

    fun wakeup(wakeupFd: Int) {
        nativeWakeup(wakeupFd)
    }

    fun close(masterFd: Int, wakeupFd: Int, childPid: Int): Int =
        nativeClose(masterFd, wakeupFd, childPid)

    fun waitPid(childPid: Int): Int = nativeWaitPid(childPid)

    @JvmStatic
    @Throws(IOException::class)
    private external fun nativeOpen(
        shellPath: String,
        cwd: String,
        envp: Array<String>,
        cols: Int,
        rows: Int,
        widthPx: Int,
        heightPx: Int,
    ): LongArray

    @JvmStatic
    private external fun nativeResize(masterFd: Int, cols: Int, rows: Int, widthPx: Int, heightPx: Int)

    @JvmStatic
    private external fun nativeRead(masterFd: Int, wakeupFd: Int, buf: ByteArray, offset: Int, len: Int): Int

    @JvmStatic
    private external fun nativeWrite(masterFd: Int, buf: ByteArray, offset: Int, len: Int): Int

    @JvmStatic
    private external fun nativeWakeup(wakeupFd: Int)

    @JvmStatic
    private external fun nativeClose(masterFd: Int, wakeupFd: Int, childPid: Int): Int

    @JvmStatic
    private external fun nativeWaitPid(childPid: Int): Int
}
