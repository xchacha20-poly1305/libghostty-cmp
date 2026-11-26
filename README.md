# libghostty-cmp

Kotlin Multiplatform bindings for [libghostty-vt](https://github.com/ghostty-org/ghostty/tree/main/src/lib) on
Android, the desktop JVM (Linux, macOS and Windows on x86_64 and aarch64), and browser WebAssembly:
terminal sessions, a Compose
Multiplatform terminal, a theme catalog, and font handling.

**The API is unstable and may change in future releases.** See the [API reference and quick start](https://xchacha20-poly1305.github.io/libghostty-cmp/).

```kotlin
dependencies {
    implementation("io.github.xchacha20-poly1305:libghostty:0.5.0")

    // optional
    implementation("io.github.xchacha20-poly1305:libghostty-extras:0.5.0")
    implementation("io.github.xchacha20-poly1305:libghostty-compose:0.5.0")
}
```

```kotlin
val session = GhosttyTerminalSession()
session.transport = myPty            // sends input and window size to the program
// on the thread that reads the program's output:
session.feedOutput(bytes, 0, count)

// in Compose
val state = rememberGhosttyTerminalState()
Box(Modifier.fillMaxSize()) {
    GhosttyTerminal(session, Modifier.fillMaxSize(), state = state)
    // optional widgets; each uses only the public state, so any of them can be replaced by your own
    GhosttyScrollIndicator(state, Modifier.align(Alignment.CenterEnd))
    GhosttyJumpToBottomButton(state, Modifier.align(Alignment.BottomEnd).padding(16.dp))
}
GhosttyExtraKeysBar(state)          // keys a software keyboard lacks, with sticky Ctrl and Alt
GhosttyDialogs(state)
```

Paste protection follows the current terminal mode. By default, line breaks require confirmation
outside bracketed paste, and the bracketed paste end marker always requires confirmation.
Set `state.pasteProtection` to `GhosttyTerminalSession.PasteProtection.STRICT` to confirm line
breaks in either mode, or to `DISABLED` to skip confirmation.

To supply your own paste confirmation dialog, pass a composable to `GhosttyDialogs`:

```kotlin
GhosttyDialogs(state) { text, confirm, dismiss ->
    MyPasteDialog(text = text, onConfirm = confirm, onDismissRequest = dismiss)
}
```

Without Compose, call `session.paste(text)`. If it returns `PasteResult.NeedsConfirmation`,
show its `text` and call `confirm()` or `cancel()` on that result. Confirmation encodes the original
text using the terminal mode in effect when the user confirms.

Set `state.linkHoverUnderlineEnabled = true` to underline the link under the mouse while Ctrl or Command is held
(default: `false`). This applies to OSC 8 hyperlinks and detected URLs; `urlDetectionEnabled` controls plain-text
URL detection independently. Link clicks keep their existing behavior.

## Platforms

| Platform | Architectures | Notes |
| --- | --- | --- |
| Android | `arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86` | API 21+ for `libghostty` and `libghostty-extras`; API 23+ for `libghostty-compose` and the Android demo |
| Desktop JVM | x86_64 and aarch64 on Linux, macOS, and Windows | Java 17+. Linux needs glibc 2.17 or newer. macOS 11 or newer |
| Browser (Kotlin/Wasm) | `wasmJs` | `libghostty` and `libghostty-compose`. WebGL 2 and WasmGC: Chrome 119+, Firefox 120+, or Safari 18.2+ |
| Browser (Kotlin/JS) | `js` | `libghostty` and `libghostty-compose`. WebGL 2 and WebAssembly for Ghostty/Skiko; the Kotlin application compiles to JavaScript |

`libghostty-extras` (themes, terminfo, fonts) is Android and desktop JVM only.

GitHub Releases attach runnable demos: an Android APK, separate Kotlin/JS and Kotlin/Wasm offline web ZIPs, and desktop uber jars for the three CI hosts (`linux-x64`, `macos-arm64`, `windows-x64`). The published JNI library includes natives for every desktop OS and architecture in the table.

## Desktop demo

Download a demo uber jar from [GitHub Releases](https://github.com/xchacha20-poly1305/libghostty-cmp/releases).
Choose the jar matching your operating system and CPU architecture (for example, `linux-x64`,
`macos-arm64`, or `windows-x64` in the filename). Each release includes builds for the three CI runner platforms.

Install Java 17 or newer with desktop support, then run the downloaded jar from a terminal:

```sh
java -jar demo-desktop-linux-x64-<version>.jar
```

Replace the filename with the jar you downloaded. The jar includes the application dependencies and
native libraries; Java must be installed separately. It opens a terminal window running your `$SHELL`,
falling back to `/bin/sh` on Linux/macOS or `cmd.exe` on Windows.

To run from source:

```sh
./gradlew :demo-desktop:run
```

Every push to `cmp` publishes the `-SNAPSHOT` version to
`https://central.sonatype.com/repository/maven-snapshots/`.

## Browser / Kotlin JS and Wasm

`libghostty` and `libghostty-compose` publish `js` and `wasmJs` artifacts. The extras module's
filesystem, terminfo installation and JVM resource APIs remain Android/JVM-only.

Try the [Kotlin/JS demo](https://xchacha20-poly1305.github.io/libghostty-cmp/demo/js/) or
[Kotlin/Wasm demo](https://xchacha20-poly1305.github.io/libghostty-cmp/demo/wasm/).
The two offline ZIPs are available from [GitHub Releases](https://github.com/xchacha20-poly1305/libghostty-cmp/releases).
Unzip the entire directory and open `index.html` directly. No local server, Python or Java
is needed. The terminal runs without a network connection; CJK and emoji fonts download
from Google Fonts and jsDelivr when the browser is online. The chrome is Compose Multiplatform. Language defaults
to the browser's locale (Chinese or English) and falls back to English; appearance defaults
to the system color scheme and can be set to light or dark. The terminal uses Ghostty's
bundled **Adwaita** / **Adwaita Dark** palettes. The example button displays text, Unicode, emoji,
ANSI styles, indexed/true colors, control characters and an OSC 8 hyperlink together.

The shell is simulated and keeps its filesystem/history in memory. `help`, `clear`, `echo`,
`pwd`, `ls`, `cd`, `cat`, `history`, and `showcase` are available. Tab completes commands and
paths; arrow keys edit the current command and browse history. Refresh resets the environment.
`echo` preserves backslashes by default. `echo -e` interprets `\e`, `\xHH`, `\n`, `\r`, `\t`,
`\b`, and `\\`; `-n` suppresses its final newline. For example:

```sh
echo -e "\e[31mRed text\e[0m"
echo -e "12345\rABC"
cat 你好.txt
```

The browser backend shares the Zig session and packed snapshot format with JNI. Rendering uses
the existing Compose terminal component and Skia glyph shaping. Call the asynchronous loader
before constructing any terminal session:

```kotlin
GhosttyWebAssembly.load("ghostty-vt.wasm")
val session = GhosttyTerminalSession()
// Supply your own Transport (for example, a WebSocket transport or an in-memory shell).
```

Alternatively, `GhosttyWebAssembly.initialize(bytes)` accepts cached/embedded binary bytes.
The JS and Wasm variants are published in a Kotlin Archive (`.kar.xz`). Use Kotlin `2.5.0-RC2` or newer
for browser builds. Both variants share one downloadable engine at
`io.github.xchacha20-poly1305:libghostty:<version>:ghostty-vt@wasm`. Bundle it with the matching library
version as `ghostty-vt.wasm`, or pass its URL to `load()`. The demo uses the project's
`ghosttyWasmBinary` Gradle configuration to access the same engine.

Browser sessions run on the browser event loop. Keyboard encoding, text/IME input, ANSI colors,
scrollback, selection, clipboard actions, resizing and OSC 8 links are supported. Kitty graphics,
system notifications, local file access, Node and WASI are not supported by this browser target.
`GhosttyBrowserClipboard` denies program reads and asks before OSC 52 writes; its constructor
allows applications to supply a write-approval policy. User copy actions and ordinary browser
paste events are separate from program clipboard access. Clipboard APIs may require permission;
browser paste events work without an asynchronous clipboard read. `GhosttyClipboard.readText(callback)`
also lets hosts complete explicit paste requests asynchronously; synchronous hosts keep their existing behavior.

Both demos require WebGL 2 and WebAssembly for Ghostty and Skiko. The Kotlin/Wasm application additionally requires WasmGC (Chrome 119+, Firefox 120+, or Safari 18.2+). Automated browser checks cover
Chromium, Firefox and WebKit; real mobile keyboards and Safari on Apple hardware need manual
validation. The demo bundles a Latin subset of Noto Sans Mono CJK SC (OFL). CJK and emoji faces
are fetched at runtime from Google Fonts and jsDelivr; chrome text also uses Compose Multiplatform's
on-demand Noto fallback. Without a network the terminal keeps the bundled Latin face. Other scripts
may still need extra fonts; a library consumer controls its font family. The offline package serves
its own Wasm and Latin face locally and allows font CDN requests.

Build from source (Node.js 26 and Python 3 are build tools only):

```sh
./gradlew :demo-web:jsBrowserDevelopmentRun          # Kotlin/JS development server
./gradlew :demo-web:wasmJsBrowserDevelopmentRun      # Kotlin/Wasm development server
make demo-web                                       # both ZIPs and Pages
./gradlew :demo-shared:desktopTest                   # simulated shell tests
cd demo-web/browser-tests
npm ci
npx playwright install --with-deps chromium firefox webkit
npm test                                            # tests file:// ZIPs and the HTTP Pages site
```

The ZIPs are written to `demo-web/build/distributions/` as `demo-web-js-<version>.zip` and
`demo-web-wasm-<version>.zip`. Their unpacked contents are in `demo-web/build/offline/js/`
and `demo-web/build/offline/wasm/`. Each ZIP opens independently through `file://`.

## Documentation and GitHub Pages

- `make docs` generates the aggregated English API reference in `build/dokka/html/`.
- `make pages` assembles the documentation and the two online demos in `demo-web/build/pages/`.

To preview the documentation with its sidebar and search, serve the generated files over HTTP
and open [http://127.0.0.1:8000/](http://127.0.0.1:8000/).

```sh
python3 -m http.server 8000 --bind 127.0.0.1 --directory build/dokka/html
```

To try the demo links locally, run `make pages` and serve `demo-web/build/pages/`.

The Pages workflow verifies the site and both demos in Chromium, Firefox and WebKit. For `cmp`
builds it mirrors the tested site to the `gh-pages` branch and deploys the same artifact through
GitHub Actions. Tagged releases attach the standalone web ZIPs alongside the desktop demos.

Local browser checks save reports, screenshots and failure traces under `demo-web/browser-tests/`.
Each run extracts the actual ZIPs into `demo-web/build/browser-test-packages/` and records their SHA-256 hashes.
For packages built with a version override, set `GHOSTTY_DEMO_VERSION` to the same version.
Playwright serves the Pages site at `http://127.0.0.1:4173/pages/` by default. To test an
already hosted site, set `GHOSTTY_PAGES_URL` to its homepage URL.

## License

MIT. The bundled Latin face is distributed under the SIL Open Font License; see `fonts/OFL.txt`.
