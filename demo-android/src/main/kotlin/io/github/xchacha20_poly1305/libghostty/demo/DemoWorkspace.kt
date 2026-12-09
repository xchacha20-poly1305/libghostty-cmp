package io.github.xchacha20_poly1305.libghostty.demo

import android.content.Context
import android.system.ErrnoException
import android.system.Os
import java.io.File
import java.util.zip.ZipInputStream

internal object DemoWorkspace {
    private const val DEMO_FS_ZIP = "demo-fs.zip"
    private const val VIM_RUNTIME_ZIP = "vim-runtime.zip"
    private const val VIM_RUNTIME_STAMP = "vim-runtime.stamp"
    private const val MKSHRC_CONTENT = """alias vi=vim
alias ls='ls --color=auto'
printf '\033[1;36mlibghostty-cmp\033[0m · Android sh + Vim\n'
printf 'Try: \033[33mls\033[0m  |  \033[33mvim examples/hello.kt\033[0m  |  \033[33msh scripts/showcase.sh\033[0m\n\n'
"""

    fun prepare(context: Context) {
        val homeDir = context.filesDir
        seedDemoFilesIfMissing(context, homeDir)
        installVimRuntimeIfUpdated(context, homeDir)
        installVimSymlinks(context, homeDir)
        installMkshrc(homeDir)
    }

    private fun seedDemoFilesIfMissing(context: Context, homeDir: File) {
        val canonicalRoot = homeDir.canonicalFile
        ZipInputStream(context.assets.open(DEMO_FS_ZIP).buffered()).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (!entry.isDirectory) {
                    val target = File(homeDir, entry.name)
                    if (isInside(canonicalRoot, target) && !target.exists()) {
                        target.parentFile?.mkdirs()
                        target.outputStream().buffered().use { out ->
                            zis.copyTo(out)
                        }
                    }
                }
                zis.closeEntry()
            }
        }
    }

    private fun installVimRuntimeIfUpdated(context: Context, homeDir: File) {
        val expectedStamp = context.assets.open(VIM_RUNTIME_STAMP).bufferedReader().use {
            it.readText().trim()
        }
        val vimDir = File(homeDir, "vim")
        val runtimeDir = File(vimDir, "runtime")
        val stampFile = File(vimDir, ".runtime-stamp")
        if (stampFile.isFile && runtimeDir.isDirectory && stampFile.readText().trim() == expectedStamp) {
            return
        }

        val stagingDir = File(vimDir, "runtime.tmp")
        stagingDir.deleteRecursively()
        stagingDir.mkdirs()
        val canonicalStaging = stagingDir.canonicalFile

        ZipInputStream(context.assets.open(VIM_RUNTIME_ZIP).buffered()).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (!entry.isDirectory) {
                    val target = File(stagingDir, entry.name)
                    if (isInside(canonicalStaging, target)) {
                        target.parentFile?.mkdirs()
                        target.outputStream().buffered().use { out ->
                            zis.copyTo(out)
                        }
                    }
                }
                zis.closeEntry()
            }
        }

        runtimeDir.deleteRecursively()
        if (!stagingDir.renameTo(runtimeDir)) {
            stagingDir.copyRecursively(runtimeDir, overwrite = true)
            stagingDir.deleteRecursively()
        }
        stampFile.writeText(expectedStamp)
    }

    private fun installVimSymlinks(context: Context, homeDir: File) {
        val nativeLibDir = context.applicationInfo.nativeLibraryDir ?: return
        val vimBinary = File(nativeLibDir, "libvim.so")
        if (!vimBinary.exists()) return

        val binDir = File(homeDir, "bin").apply { mkdirs() }
        for (name in listOf("vim", "vi")) {
            val link = File(binDir, name)
            val currentTarget = try {
                Os.readlink(link.absolutePath)
            } catch (_: ErrnoException) {
                null
            }
            if (currentTarget == vimBinary.absolutePath) {
                continue
            }
            link.delete()
            Os.symlink(vimBinary.absolutePath, link.absolutePath)
        }
    }

    private fun installMkshrc(homeDir: File) {
        val mkshrc = File(homeDir, ".mkshrc")
        if (!mkshrc.isFile || mkshrc.readText() != MKSHRC_CONTENT) {
            mkshrc.writeText(MKSHRC_CONTENT)
        }
    }

    private fun isInside(canonicalRoot: File, target: File): Boolean {
        val rootPath = canonicalRoot.path + File.separator
        return target.canonicalFile.path.startsWith(rootPath)
    }
}
