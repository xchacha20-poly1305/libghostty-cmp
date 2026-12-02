import org.jetbrains.kotlin.gradle.ExperimentalJsTestDsl

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
}

kotlin {
    android { namespace = "io.github.xchacha20_poly1305.libghostty.demo.shared" }
    jvm("desktop")
    js {
        browser {
            @OptIn(ExperimentalJsTestDsl::class)
            test {
                chromium()
                firefox()
                webkit()
            }
        }
    }
    wasmJs {
        browser {
            @OptIn(ExperimentalJsTestDsl::class)
            test {
                chromium()
                firefox()
                webkit()
            }
        }
    }
    sourceSets {
        commonMain.dependencies {
            api(project(":library"))
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
        }
    }
}
