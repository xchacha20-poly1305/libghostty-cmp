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
import org.gradle.process.ExecOperations
import org.gradle.work.NormalizeLineEndings
import java.io.File
import javax.inject.Inject

/** Builds `libdemo_pty_jni.so` for Android ABIs into `outputDir/<abi>/`. */
@CacheableTask
abstract class DemoAndroidPtyJniTask @Inject constructor(
    private val execOperations: ExecOperations,
    private val fileSystemOperations: FileSystemOperations,
) : GhosttyOutputTask() {
    @get:Input
    abstract val zigVersion: Property<String>

    @get:Input
    abstract val targets: MapProperty<String, String>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    @get:NormalizeLineEndings
    abstract val sources: ConfigurableFileCollection

    @get:Internal
    abstract val projectDir: DirectoryProperty

    @get:Internal
    abstract val cacheDir: DirectoryProperty

    /** The NDK providing bionic for Android targets. */
    @get:Internal
    abstract val ndkHome: DirectoryProperty

    /** Identifies the NDK release for the build cache, where [ndkHome]'s path would differ between machines. */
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
        val environment = ndkHome.orNull?.let { mapOf("ANDROID_NDK_HOME" to it.asFile.absolutePath) }.orEmpty()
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
                    "--cache-dir",
                    cache,
                    "--prefix",
                    prefix.absolutePath,
                )
            }
            fileSystemOperations.copy {
                from(File(prefix, "lib"))
                include("*.so")
                into(File(output, abi))
            }
        }
    }
}

/**
 * Registers `demoAndroidPtyJni` (building `:demo-android`'s Linux PTY JNI library) and exposes it as the
 * `demoAndroidNative` extension ([DemoAndroidNative]). Participates in `ghosttyPrebuilt` / `-PGHOSTTY_PREBUILT`
 * without depending on Ghostty's source tree.
 */
class DemoAndroidNativePlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val env = GhosttyEnv(project)
        val nativeDir = project.layout.projectDirectory.dir("native")
        val nativeSources = nativeDir.asFileTree.matching {
            exclude(".zig-cache/**", "zig-out/**", "zig-pkg/**")
        }
        val ndk = project.objects.directoryProperty()

        val ptyJni = env.register(
            name = "demoAndroidPtyJni",
            type = DemoAndroidPtyJniTask::class.java,
            outputDir = project.layout.buildDirectory.dir("demo-pty-jni/android"),
            requiresSource = false,
        ) {
            zigVersion.set(env.zigVersion)
            sources.from(nativeSources)
            projectDir.set(nativeDir)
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

        project.extensions.add("demoAndroidNative", DemoAndroidNative(ndk, ptyJni))
    }
}

class DemoAndroidNative(
    /** The NDK whose bionic sysroot the Android PTY JNI library links against; set by the module. */
    val ndkHome: DirectoryProperty,
    /** JNI libraries laid out as `jniLibs`. */
    val ptyJni: TaskProvider<GhosttyOutputTask>,
)
