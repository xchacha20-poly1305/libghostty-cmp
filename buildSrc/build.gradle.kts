plugins {
    `kotlin-dsl`
}

repositories {
    mavenCentral()
}

gradlePlugin {
    plugins {
        register("ghosttyAssets") {
            id = "ghostty.assets"
            implementationClass = "GhosttyAssetsPlugin"
        }
        register("ghosttyNative") {
            id = "ghostty.native"
            implementationClass = "GhosttyNativePlugin"
        }
        register("demoAndroidNative") {
            id = "demo.android.native"
            implementationClass = "DemoAndroidNativePlugin"
        }
        register("demoVimWeb") {
            id = "demo.vim.web"
            implementationClass = "DemoVimWebPlugin"
        }
        register("demoVimAndroid") {
            id = "demo.vim.android"
            implementationClass = "DemoVimAndroidPlugin"
        }
    }
}
