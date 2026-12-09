@file:OptIn(ExperimentalWasmJsInterop::class)

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.platform.Font as platformFont
import androidx.compose.ui.window.ComposeViewport
import io.github.xchacha20_poly1305.libghostty.GhosttyWebAssembly
import io.github.xchacha20_poly1305.libghostty.compose.GhosttyTerminalState
import kotlinx.browser.document
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.await
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.khronos.webgl.Int8Array
import org.khronos.webgl.toByteArray
import org.w3c.fetch.Response
import kotlin.js.Promise

internal class DemoRuntime(
    val terminal: UnkernelTerminal?,
    val state: GhosttyTerminalState,
    fontFamily: FontFamily,
    val fontResolver: FontFamily.Resolver? = null,
    val latinFont: Font? = null,
    val error: String? = null,
    val unsupported: String? = null,
) {
    val session get() = terminal?.session
    var columns by mutableIntStateOf(80)
    var rows by mutableIntStateOf(24)
    var fontFamily by mutableStateOf(fontFamily)

    fun clear() {
        terminal?.clear()
        state.showKeyboard()
    }

    fun paste() {
        state.paste()
        state.showKeyboard()
    }
}

private class LoadedFonts(
    val latin: Font,
    val resolver: FontFamily.Resolver,
    var family: FontFamily,
    var fallbacksLoaded: Boolean = false,
)

public fun main() {
    val preferences = DemoPreferences.load()
    ComposeViewport {
        var generation by remember { mutableIntStateOf(0) }
        var loadedFonts by remember { mutableStateOf<LoadedFonts?>(null) }
        var runtime by remember { mutableStateOf<DemoRuntime?>(null) }

        LaunchedEffect(generation) {
            runtime = null
            val [loaded, fonts] = loadRuntime(preferences.copyOnSelect, loadedFonts)
            if (fonts != null) {
                loadedFonts = fonts
            }
            runtime = loaded
            markReady()
            if (loaded.error == null && loaded.unsupported == null && fonts != null && !fonts.fallbacksLoaded) {
                try {
                    val fullFamily = loadFallbackFonts(fonts.latin, fonts.resolver)
                    fonts.family = fullFamily
                    fonts.fallbacksLoaded = true
                    loaded.fontFamily = fullFamily
                } catch (error: Throwable) {
                    if (error is CancellationException) {
                        currentCoroutineContext().ensureActive()
                    }
                    consoleWarn(error.message ?: error.toString())
                }
            }
        }
        DisposableEffect(runtime) {
            val terminal = runtime?.terminal
            onDispose {
                terminal?.close()
            }
        }
        DemoRoot(
            preferences = preferences,
            runtime = runtime,
            onRestart = { generation++ },
        )
    }
}

private suspend fun loadRuntime(
    copyOnSelect: Boolean,
    existingFonts: LoadedFonts?,
): Pair<DemoRuntime, LoadedFonts?> {
    fun newState() = GhosttyTerminalState().apply {
        linkHoverUnderlineEnabled = true
        copyOnSelectEnabled = copyOnSelect
    }

    return try {
        (val ok, val summary) = checkUnkernelSupport()
        if (!ok) {
            return DemoRuntime(
                terminal = null,
                state = newState(),
                fontFamily = existingFonts?.family ?: FontFamily.Monospace,
                fontResolver = existingFonts?.resolver,
                latinFont = existingFonts?.latin,
                unsupported = summary,
            ) to existingFonts
        }

        var pendingKernel: UnkernelTerminal.Pending? = null
        val [fonts, booted] = try {
            coroutineScope {
                val kernelDeferred = async {
                    UnkernelTerminal.boot().also { pendingKernel = it }
                }
                val fontsDeferred = async {
                    if (existingFonts != null) {
                        GhosttyWebAssembly.load()
                        existingFonts
                    } else {
                        val latin = coroutineScope {
                            val wasm = async {
                                GhosttyWebAssembly.load()
                            }
                            val latinBytes = async {
                                fetchBytes("fonts/DejaVuSansMono.woff2")
                            }
                            wasm.await()
                            platformFont("DejaVuSansMono", latinBytes.await())
                        }
                        val family = FontFamily(latin)
                        val resolver = createFontFamilyResolver()
                        resolver.preload(family)
                        LoadedFonts(latin = latin, resolver = resolver, family = family)
                    }
                }
                fontsDeferred.await() to kernelDeferred.await()
            }
        } catch (error: Throwable) {
            pendingKernel?.close()
            throw error
        }

        var runtime: DemoRuntime? = null
        val terminal = booted.attach { columns, rows ->
            runtime?.columns = columns
            runtime?.rows = rows
        }
        runtime = DemoRuntime(
            terminal = terminal,
            state = newState(),
            fontFamily = fonts.family,
            fontResolver = fonts.resolver,
            latinFont = fonts.latin,
        )
        runtime to fonts
    } catch (error: Throwable) {
        if (error is CancellationException) {
            currentCoroutineContext().ensureActive()
        }
        consoleError(error.message ?: error.toString())
        DemoRuntime(
            terminal = null,
            state = newState(),
            fontFamily = existingFonts?.family ?: FontFamily.Monospace,
            fontResolver = existingFonts?.resolver,
            latinFont = existingFonts?.latin,
            error = error.message ?: error.toString(),
        ) to existingFonts
    }
}

private val fallbackFontUrls = listOf(
    "https://cdn.jsdelivr.net/fontsource/fonts/noto-sans-sc@5.2.5/chinese-simplified-400-normal.woff2" to "NotoSansSC",
    "https://cdn.jsdelivr.net/fontsource/fonts/noto-sans-jp@5.2.5/japanese-400-normal.woff2" to "NotoSansJP",
    "https://cdn.jsdelivr.net/fontsource/fonts/noto-sans-kr@5.2.5/korean-400-normal.woff2" to "NotoSansKR",
)

private val fontSrc = Regex("""url\(["']?(https://fonts\.gstatic\.com/[^)"']+)["']?\)""")

private suspend fun loadFallbackFonts(latin: Font, resolver: FontFamily.Resolver): FontFamily {
    val extras = mutableListOf<Font>()
    coroutineScope {
        val cjk = fallbackFontUrls.map { [url, name] ->
            async {
                loadOptionalFont(name, url)
            }
        }
        val emojiUrls = async {
            try {
                googleFontUrls("Noto+Color+Emoji")
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                consoleWarn(error.message ?: "Noto Color Emoji")
                emptyList()
            }
        }
        extras += cjk.mapNotNull { it.await() }
        extras += coroutineScope {
            emojiUrls.await().mapIndexed { index, url ->
                async {
                    loadOptionalFont("NotoColorEmoji-$index", url)
                }
            }.mapNotNull {
                it.await()
            }
        }
    }
    if (extras.isEmpty()) {
        return FontFamily(latin)
    }
    val family = FontFamily(listOf(latin) + extras)
    resolver.preload(family)
    return family
}

private suspend fun loadOptionalFont(name: String, url: String): Font? {
    return try {
        platformFont(name, fetchBytes(url))
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        consoleWarn(error.message ?: url)
        null
    }
}

private suspend fun googleFontUrls(family: String): List<String> {
    val css = fetchText("https://fonts.googleapis.com/css2?family=$family&display=swap")
    return fontSrc.findAll(css).map { it.groupValues[1] }.distinct().toList()
}

// The pinned Kotlin/JS Window.fetch binding requires RequestInit, whose defaults become null fields.
private external fun fetch(url: String): Promise<Response>

internal suspend fun fetchBytes(url: String): ByteArray {
    val response = fetch(url).await()
    check(response.ok) { "Missing asset: $url (HTTP ${response.status})" }
    return Int8Array(response.arrayBuffer().await()).toByteArray()
}

internal suspend fun fetchText(url: String): String {
    val response = fetch(url).await()
    check(response.ok) { "HTTP ${response.status} $url" }
    return response.text().await().toString()
}

internal fun markReady() {
    document.body?.setAttribute("data-ready", "true")
}

internal fun consoleError(message: String): Unit = js("console.error(message)")
internal fun consoleWarn(message: String): Unit = js("console.warn(message)")
