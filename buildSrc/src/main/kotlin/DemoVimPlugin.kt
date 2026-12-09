import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileSystemOperations
import org.gradle.api.file.RegularFile
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.TaskProvider
import org.gradle.kotlin.dsl.register
import org.gradle.process.ExecOperations
import org.gradle.work.NormalizeLineEndings
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject

abstract class DemoVimSourceTask @Inject constructor(
    private val execOperations: ExecOperations,
) : DefaultTask() {
    @get:Internal
    abstract val repository: Property<String>

    @get:Input
    abstract val commit: Property<String>

    @get:Internal
    abstract val sourceDir: DirectoryProperty

    init {
        outputs.upToDateWhen { (it as DemoVimSourceTask).isCurrent() }
    }

    private fun isCurrent(): Boolean {
        val source = sourceDir.get().asFile
        if (!File(source, "src/main.c").isFile) {
            return false
        }
        val head = ByteArrayOutputStream()
        val result = execOperations.exec {
            workingDir = source
            commandLine("git", "rev-parse", "HEAD")
            standardOutput = head
            errorOutput = ByteArrayOutputStream()
            isIgnoreExitValue = true
        }
        return result.exitValue == 0 && head.toString().trim() == commit.get()
    }

    @TaskAction
    fun run() {
        val source = sourceDir.get().asFile
        if (!File(source, ".git").exists()) {
            source.deleteRecursively()
            source.mkdirs()
            git(source, "init", "-q")
        }
        git(source, "fetch", "--depth", "1", repository.get(), commit.get())
        git(source, "checkout", "-qf", commit.get())
        git(source, "clean", "-qfd")
    }

    private fun git(dir: File, vararg args: String) {
        execOperations.exec {
            workingDir = dir
            commandLine("git", *args)
        }
    }
}

/** Copies a curated Vim runtime subset (syntax, colors, indent, ftplugin) and `LICENSE-vim`. */
@CacheableTask
abstract class DemoVimRuntimeTask @Inject constructor(
    private val fileSystemOperations: FileSystemOperations,
) : GhosttyOutputTask() {
    @get:Input
    abstract val commit: Property<String>

    @get:Internal
    abstract val sourceDir: DirectoryProperty

    @TaskAction
    fun run() {
        val source = sourceDir.get().asFile
        val runtimeSrc = File(source, "runtime")
        val license = File(source, "LICENSE")
        if (!runtimeSrc.isDirectory || !license.isFile) {
            throw GradleException("Vim runtime or LICENSE not found under $source")
        }
        val output = outputDir.get().asFile
        fileSystemOperations.delete {
            delete(output)
        }

        fileSystemOperations.copy {
            from(runtimeSrc) {
                include(
                    "defaults.vim",
                    "filetype.vim",
                    "ftoff.vim",
                    "scripts.vim",
                    "ftplugin.vim",
                    "indent.vim",
                    "indoff.vim",
                    "autoload/**",
                    "colors/**",
                    "ftplugin/**",
                    "indent/**",
                    "syntax/**",
                )
            }
            into(File(output, "runtime"))
        }
        fileSystemOperations.copy {
            from(license) {
                rename { "LICENSE-vim" }
            }
            into(output)
        }
    }
}

/** Builds static `vim` for `unkernel` (`aarch64-linux-musl`) into `outputDir/vim`. */
@CacheableTask
abstract class DemoVimWebTask @Inject constructor(
    private val execOperations: ExecOperations,
    private val fileSystemOperations: FileSystemOperations,
) : GhosttyOutputTask() {
    @get:Input
    abstract val zigVersion: Property<String>

    @get:Input
    abstract val vimCommit: Property<String>

    @get:Input
    abstract val target: Property<String>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    @get:NormalizeLineEndings
    abstract val buildSources: ConfigurableFileCollection

    @get:Internal
    abstract val projectDir: DirectoryProperty

    @get:Internal
    abstract val vimSourceDir: DirectoryProperty

    @get:Internal
    abstract val cacheDir: DirectoryProperty

    @TaskAction
    fun run() {
        val output = outputDir.get().asFile
        fileSystemOperations.delete { delete(output) }
        val prefix = File(temporaryDir, "web")
        fileSystemOperations.delete { delete(prefix) }
        val cache = cacheDir.get().asFile.absolutePath
        val vimSrc = File(vimSourceDir.get().asFile, "src").absolutePath
        execOperations.exec {
            workingDir = projectDir.get().asFile
            environment("ZIG_GLOBAL_CACHE_DIR", cache)
            commandLine(
                "zig",
                "build",
                "-Dtarget=${target.get()}",
                "-Doptimize=ReleaseSmall",
                "-Dvim-source=$vimSrc",
                "--cache-dir",
                cache,
                "--prefix",
                prefix.absolutePath,
            )
        }
        fileSystemOperations.copy {
            from(File(prefix, "bin/vim"))
            into(output)
        }
    }
}

/** Builds PIE `libvim.so` for Android ABIs into `outputDir/<abi>/libvim.so`. */
@CacheableTask
abstract class DemoVimAndroidTask @Inject constructor(
    private val execOperations: ExecOperations,
    private val fileSystemOperations: FileSystemOperations,
) : GhosttyOutputTask() {
    @get:Input
    abstract val zigVersion: Property<String>

    @get:Input
    abstract val vimCommit: Property<String>

    @get:Input
    abstract val targets: MapProperty<String, String>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    @get:NormalizeLineEndings
    abstract val buildSources: ConfigurableFileCollection

    @get:Internal
    abstract val projectDir: DirectoryProperty

    @get:Internal
    abstract val vimSourceDir: DirectoryProperty

    @get:Internal
    abstract val cacheDir: DirectoryProperty

    @get:Internal
    abstract val ndkHome: DirectoryProperty

    @get:Optional
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    val ndkProperties: Provider<RegularFile>
        get() = ndkHome.file("source.properties")

    @TaskAction
    fun run() {
        val output = outputDir.get().asFile
        fileSystemOperations.delete { delete(output) }
        val cache = cacheDir.get().asFile.absolutePath
        val vimSrc = File(vimSourceDir.get().asFile, "src").absolutePath
        val environment = ndkHome.orNull?.let {
            mapOf("ANDROID_NDK_HOME" to it.asFile.absolutePath)
        }.orEmpty()
        for ((abi, target) in targets.get()) {
            val prefix = File(temporaryDir, abi)
            fileSystemOperations.delete { delete(prefix) }
            execOperations.exec {
                workingDir = projectDir.get().asFile
                environment(environment)
                environment("ZIG_GLOBAL_CACHE_DIR", cache)
                commandLine(
                    "zig",
                    "build",
                    "-Dtarget=$target",
                    "-Doptimize=ReleaseSmall",
                    "-Dvim-source=$vimSrc",
                    "--cache-dir",
                    cache,
                    "--prefix",
                    prefix.absolutePath,
                )
            }
            fileSystemOperations.copy {
                from(File(prefix, "bin/vim")) {
                    rename { "libvim.so" }
                }
                into(File(output, abi))
            }
        }
    }
}

private fun vimCommit(project: Project): String = project.providers.gradleProperty("VIM_COMMIT").get().also {
    if (!it.matches(Regex("[0-9a-f]{40}"))) {
        throw GradleException("VIM_COMMIT must be a full 40-character Git commit hash")
    }
}

private fun ensureVimSource(project: Project): TaskProvider<DemoVimSourceTask> {
    val root = project.rootProject
    val name = "demoVimSource"
    if (!root.tasks.names.contains(name)) {
        val commit = vimCommit(root)
        val sourceDir = root.layout.buildDirectory.dir("vim/source")
        root.tasks.register<DemoVimSourceTask>(name) {
            repository.set("https://github.com/vim/vim.git")
            this.commit.set(commit)
            this.sourceDir.set(sourceDir)
        }
    }
    return root.tasks.named(name, DemoVimSourceTask::class.java)
}

private fun ensureVimRuntime(project: Project): TaskProvider<GhosttyOutputTask> {
    val root = project.rootProject
    val name = "demoVimRuntime"
    if (!root.tasks.names.contains(name)) {
        val env = GhosttyEnv(root)
        val sourceTask = ensureVimSource(root)
        val commit = vimCommit(root)
        env.register(
            name = name,
            type = DemoVimRuntimeTask::class.java,
            outputDir = root.layout.buildDirectory.dir("vim/runtime"),
            requiresSource = false,
        ) {
            dependsOn(sourceTask)
            this.commit.set(commit)
            sourceDir.set(sourceTask.flatMap { it.sourceDir })
        }
    }
    return root.tasks.named(name, GhosttyOutputTask::class.java)
}

class DemoVimWebPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val env = GhosttyEnv(project)
        val sourceTask = ensureVimSource(project)
        val runtimeTask = ensureVimRuntime(project)
        val nativeVimDir = project.rootProject.layout.projectDirectory.dir("native-vim")
        val nativeVimSources = nativeVimDir.asFileTree.matching {
            exclude(".zig-cache/**", "zig-out/**")
        }
        val commit = vimCommit(project)

        val webBinary = env.register(
            name = "demoVimWeb",
            type = DemoVimWebTask::class.java,
            outputDir = project.layout.buildDirectory.dir("vim-web"),
            requiresSource = false,
        ) {
            dependsOn(sourceTask)
            zigVersion.set(env.zigVersion)
            vimCommit.set(commit)
            target.set("aarch64-linux-musl")
            buildSources.from(nativeVimSources)
            projectDir.set(nativeVimDir)
            vimSourceDir.set(sourceTask.flatMap { it.sourceDir })
            cacheDir.set(env.buildDir.map { it.dir("zig-cache") })
        }

        project.extensions.add("demoVimWeb", DemoVimWebExtension(webBinary, runtimeTask))
    }
}

class DemoVimWebExtension(
    val binary: TaskProvider<GhosttyOutputTask>,
    val runtime: TaskProvider<GhosttyOutputTask>,
)

class DemoVimAndroidPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val env = GhosttyEnv(project)
        val sourceTask = ensureVimSource(project)
        val runtimeTask = ensureVimRuntime(project)
        val nativeVimDir = project.rootProject.layout.projectDirectory.dir("native-vim")
        val nativeVimSources = nativeVimDir.asFileTree.matching {
            exclude(".zig-cache/**", "zig-out/**")
        }
        val commit = vimCommit(project)
        val ndk = project.objects.directoryProperty()

        val androidBinary = env.register(
            name = "demoVimAndroid",
            type = DemoVimAndroidTask::class.java,
            outputDir = project.layout.buildDirectory.dir("vim-android/jniLibs"),
            requiresSource = false,
        ) {
            dependsOn(sourceTask)
            zigVersion.set(env.zigVersion)
            vimCommit.set(commit)
            buildSources.from(nativeVimSources)
            projectDir.set(nativeVimDir)
            vimSourceDir.set(sourceTask.flatMap { it.sourceDir })
            cacheDir.set(env.buildDir.map { it.dir("zig-cache") })
            ndkHome.set(ndk)
            targets.set(
                mapOf(
                    "arm64-v8a" to "aarch64-linux-android.24",
                    "armeabi-v7a" to "arm-linux-androideabi.24",
                    "x86_64" to "x86_64-linux-android.24",
                    "x86" to "x86-linux-android.24",
                ),
            )
        }

        project.extensions.add("demoVimAndroid", DemoVimAndroidExtension(ndk, androidBinary, runtimeTask))
    }
}

class DemoVimAndroidExtension(
    val ndkHome: DirectoryProperty,
    val androidJniLibs: TaskProvider<GhosttyOutputTask>,
    val runtime: TaskProvider<GhosttyOutputTask>,
)

/** Prepares `assets/demo-fs.zip`, `assets/vim-runtime.zip`, and `assets/vim-runtime.stamp` for `:demo-android`. */
@CacheableTask
abstract class PrepareDemoAndroidAssetsTask @Inject constructor(
    private val fileSystemOperations: FileSystemOperations,
) : GhosttyOutputTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    @get:NormalizeLineEndings
    abstract val demoFsDir: DirectoryProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    @get:NormalizeLineEndings
    abstract val vimRuntimeDir: DirectoryProperty

    @TaskAction
    fun run() {
        val output = outputDir.get().asFile
        fileSystemOperations.delete { delete(output) }
        output.mkdirs()

        writeDeterministicZip(demoFsDir.get().asFile, File(output, "demo-fs.zip"))
        val stamp = writeDeterministicZip(
            vimRuntimeDir.get().asFile.resolve("runtime"),
            File(output, "vim-runtime.zip"),
        )
        File(output, "vim-runtime.stamp").writeText(stamp)
    }

    private fun writeDeterministicZip(root: File, zipFile: File): String {
        val files = if (root.isDirectory) {
            root.walkTopDown()
                .filter { it.isFile }
                .map { it.relativeTo(root).invariantSeparatorsPath to it }
                .sortedBy { it.first }
                .toList()
        } else {
            emptyList()
        }
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        ZipOutputStream(zipFile.outputStream().buffered()).use { zos ->
            for ((rel, file) in files) {
                val bytes = file.readBytes()
                digest.update(rel.toByteArray())
                digest.update(0)
                digest.update(bytes)
                val entry = ZipEntry(rel).apply {
                    time = 0L
                }
                zos.putNextEntry(entry)
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return digest.digest().toHexString()
    }
}
