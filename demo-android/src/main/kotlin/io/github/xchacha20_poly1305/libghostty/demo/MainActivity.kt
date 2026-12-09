package io.github.xchacha20_poly1305.libghostty.demo

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.core.view.WindowCompat
import io.github.xchacha20_poly1305.libghostty.GhosttyTerminalSession
import io.github.xchacha20_poly1305.libghostty.compose.GhosttyDialogs
import io.github.xchacha20_poly1305.libghostty.compose.GhosttyExtraKeysBar
import io.github.xchacha20_poly1305.libghostty.compose.GhosttyJumpToBottomButton
import io.github.xchacha20_poly1305.libghostty.compose.GhosttyScrollIndicator
import io.github.xchacha20_poly1305.libghostty.compose.GhosttyTerminal
import io.github.xchacha20_poly1305.libghostty.compose.GhosttyTerminalState
import io.github.xchacha20_poly1305.libghostty.extras.GhosttyThemeStore
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            DemoApp { dark ->
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
        }
    }
}

private enum class Appearance(val label: Int, val icon: Int) {
    System(R.string.theme_system, R.drawable.ic_brightness_auto),
    Light(R.string.theme_light, R.drawable.ic_light_mode),
    Dark(R.string.theme_dark, R.drawable.ic_dark_mode),
}

@Composable
private fun DemoApp(onThemeChanged: (Boolean) -> Unit) {
    val context = LocalContext.current
    val preferences = remember {
        context.getSharedPreferences("demo", 0)
    }
    var appearance by remember {
        mutableStateOf(Appearance.entries.firstOrNull {
            it.name == preferences.getString("appearance", null)
        } ?: Appearance.System)
    }
    val dark = when (appearance) {
        Appearance.System -> isSystemInDarkTheme()
        Appearance.Light -> false
        Appearance.Dark -> true
    }
    SideEffect {
        onThemeChanged(dark)
    }
    var generation by remember { mutableIntStateOf(0) }
    val shell = remember(generation) {
        AndroidShellSession.start(context)
    }
    DisposableEffect(shell) {
        onDispose {
            shell.close()
        }
    }
    val theme = remember(dark) {
        GhosttyThemeStore.loadTheme(
            if (dark) {
                GhosttyThemeStore.DEFAULT_DARK_THEME
            } else {
                GhosttyThemeStore.DEFAULT_LIGHT_THEME
            },
        )
    }
    MaterialTheme(
        colorScheme = if (dark) {
            darkColorScheme()
        } else {
            lightColorScheme()
        },
    ) {
        key(shell) {
            val state = remember {
                GhosttyTerminalState().apply {
                    linkHoverUnderlineEnabled = true
                    copyOnSelectEnabled = preferences.getBoolean("copy_on_select", false)
                }
            }
            val snackbarHostState = remember { SnackbarHostState() }
            val scope = rememberCoroutineScope()
            var snackbarJob by remember { mutableStateOf<Job?>(null) }
            val copiedMessage = stringResource(R.string.copied)
            Scaffold(
                modifier = Modifier
                    .fillMaxSize()
                    .imePadding(),
                snackbarHost = { SnackbarHost(snackbarHostState) },
                topBar = {
                    TopAppBar(
                        title = { Text(stringResource(R.string.app_name)) },
                        actions = {
                            var expanded by remember { mutableStateOf(false) }
                            Box {
                                TextButton(
                                    onClick = { expanded = true },
                                ) {
                                    Icon(
                                        painter = painterResource(appearance.icon),
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(stringResource(appearance.label))
                                }
                                DropdownMenu(
                                    expanded = expanded,
                                    onDismissRequest = { expanded = false },
                                ) {
                                    Appearance.entries.forEach { option ->
                                        DropdownMenuItem(
                                            text = { Text(stringResource(option.label)) },
                                            leadingIcon = {
                                                Icon(
                                                    painter = painterResource(option.icon),
                                                    contentDescription = null,
                                                )
                                            },
                                            onClick = {
                                                appearance = option
                                                preferences.edit {
                                                    putString("appearance", option.name)
                                                }
                                                expanded = false
                                            },
                                        )
                                    }
                                }
                            }
                        },
                    )
                },
            ) { padding ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .consumeWindowInsets(padding),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(
                            onClick = { state.paste(); state.showKeyboard() },
                        ) {
                            Text(stringResource(R.string.paste))
                        }
                        TextButton(
                            onClick = {
                                shell.clear()
                                state.showKeyboard()
                            },
                        ) {
                            Text(stringResource(R.string.clear))
                        }
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .toggleable(
                                    value = state.copyOnSelectEnabled,
                                    role = Role.Switch,
                                    onValueChange = { enabled ->
                                        state.copyOnSelectEnabled = enabled
                                        preferences.edit {
                                            putBoolean("copy_on_select", enabled)
                                        }
                                    },
                                )
                                .padding(
                                    horizontal = 8.dp,
                                    vertical = 4.dp,
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.copy_on_select),
                                style = MaterialTheme.typography.labelLarge,
                            )
                            Switch(
                                checked = state.copyOnSelectEnabled,
                                onCheckedChange = null,
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    ) {
                        GhosttyTerminal(
                            shell.session,
                            modifier = Modifier.fillMaxSize(),
                            state = state,
                            theme = theme,
                            darkColorScheme = dark,
                            onCopied = { _, _ ->
                                snackbarJob?.cancel()
                                snackbarJob = scope.launch {
                                    snackbarHostState.currentSnackbarData?.dismiss()
                                    val autoDismiss = launch {
                                        delay(2000.milliseconds)
                                        snackbarHostState.currentSnackbarData?.dismiss()
                                    }
                                    try {
                                        snackbarHostState.showSnackbar(
                                            message = copiedMessage,
                                            withDismissAction = true,
                                            duration = SnackbarDuration.Indefinite,
                                        )
                                    } finally {
                                        autoDismiss.cancel()
                                    }
                                }
                            },
                        )
                        GhosttyScrollIndicator(
                            state,
                            modifier = Modifier
                                .align(Alignment.CenterEnd)
                                .padding(end = 2.dp),
                        )
                        GhosttyJumpToBottomButton(
                            state,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(16.dp),
                        )
                        ExitNotification(
                            shell.session,
                            onRestart = { generation++ },
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(16.dp),
                        )
                    }
                    GhosttyExtraKeysBar(state)
                }
            }
            GhosttyDialogs(state)
        }
    }
}

@Composable
private fun ExitNotification(
    session: GhosttyTerminalSession,
    onRestart: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val exitStatus = session.exitStatus.collectAsState().value ?: return
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        tonalElevation = 6.dp,
        shadowElevation = 6.dp,
    ) {
        Row(
            Modifier.padding(
                start = 16.dp,
                end = 8.dp,
                top = 4.dp,
                bottom = 4.dp,
            ),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.shell_exited, exitStatus))
            TextButton(onClick = onRestart) {
                Text(stringResource(R.string.restart))
            }
        }
    }
}
