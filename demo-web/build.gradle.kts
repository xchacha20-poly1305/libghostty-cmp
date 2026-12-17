import org.jetbrains.dokka.gradle.tasks.DokkaGeneratePublicationTask
import org.jetbrains.kotlin.gradle.ExperimentalJsTestDsl

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
    id("demo.vim.web")
}

val demoVim = the<DemoVimWebExtension>()

val ghosttyWasm = configurations.create("ghosttyWasm") { isCanBeConsumed = false }
val ghosttyTerminfo = configurations.create("ghosttyTerminfo") { isCanBeConsumed = false }
dependencies {
    add(ghosttyWasm.name, project(mapOf("path" to ":library", "configuration" to "ghosttyWasmBinary")))
    add(ghosttyTerminfo.name, project(mapOf("path" to ":library-extras", "configuration" to "ghosttyTerminfoBinary")))
}
val copyGhosttyWasm = tasks.register<Sync>("copyGhosttyWasm") {
    from(ghosttyWasm)
    into(layout.buildDirectory.dir("ghostty-wasm"))
}

val packageDemoRootfs = tasks.register<Tar>("packageDemoRootfs") {
    archiveFileName.set("demo-rootfs.tar.gz")
    destinationDirectory.set(layout.buildDirectory.dir("demo-rootfs"))
    compression = Compression.GZIP
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true

    from(demoVim.binary.flatMap { it.outputDir }) {
        include("vim")
        into("usr/local/bin")
        filePermissions { unix("0755") }
    }
    from(ghosttyTerminfo) {
        include("xterm-ghostty")
        into("usr/share/terminfo/x")
    }
    from(demoVim.runtime.flatMap { it.outputDir.map { dir -> dir.dir("runtime") } }) {
        into("usr/local/share/vim")
    }
    from(rootProject.layout.projectDirectory.dir("demo-fs")) {
        into("root")
        filesMatching("scripts/*.sh") {
            permissions { unix("0755") }
        }
    }
    from(layout.projectDirectory.file("rootfs/profile")) {
        rename { ".profile" }
        into("root")
    }
}

kotlin {
    wasmJs {
        browser {
            @OptIn(ExperimentalJsTestDsl::class)
            test {
                chromium()
                firefox()
                webkit()
            }
        }
        binaries.executable()
    }
    sourceSets {
        commonMain.dependencies {
            implementation(libs.compose.runtime)
            implementation(libs.compose.components.resources)
        }
        named("wasmJsMain") {
            resources.srcDir(copyGhosttyWasm)
            resources.srcDir(packageDemoRootfs.map { it.destinationDirectory })
            dependencies {
                implementation(libs.kotlinx.browser)
                npm("unkernel", "v0.3.0-261211-8c60aa6")
                implementation(project(":library-compose"))
                implementation(libs.compose.foundation)
                implementation(libs.compose.material3)
                implementation(libs.compose.ui)
            }
        }
    }
}

compose.resources {
    packageOfResClass = "io.github.xchacha20_poly1305.libghostty.demo.resources"
}

val dokkaHtml = rootProject.tasks.named<DokkaGeneratePublicationTask>("dokkaGeneratePublicationHtml")
val wasmDist = tasks.named("wasmJsBrowserDistribution")
tasks.register<Sync>("preparePages") {
    group = "distribution"
    description = "Assemble the API documentation and browser demo for GitHub Pages."
    dependsOn(wasmDist)
    from(dokkaHtml.flatMap { it.outputDirectory })
    from(wasmDist) {
        into("demo/wasm")
        filesMatching("index.html") {
            filter { line ->
                line.replace(
                    "<html lang=\"en\">",
                    "<html lang=\"en\" data-kotlin-target=\"wasm\" data-pages-docs=\"../../index.html\">",
                )
            }
        }
    }
    from(rootProject.layout.buildDirectory.dir("wasm/node_modules/unkernel")) {
        include("LICENSE", "LICENSE-MIT", "THIRD-PARTY.md")
        into("demo/wasm/licenses")
    }
    from(demoVim.runtime.flatMap { it.outputDir }) {
        include("LICENSE-vim")
        into("demo/wasm/licenses")
    }
    into(layout.buildDirectory.dir("pages"))
}
