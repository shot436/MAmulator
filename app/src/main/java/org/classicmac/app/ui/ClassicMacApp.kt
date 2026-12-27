package org.classicmac.app.ui

import android.os.Build
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.classicmac.app.ClassicMacViewModel
import org.classicmac.app.MainActivity
import org.classicmac.app.R
import org.classicmac.app.data.ThemeChoice

private enum class HomeTab(val title: String, val icon: ImageVector) {
    MACHINES("내 머신", Icons.Filled.Computer),
    CATALOG("카탈로그", Icons.Filled.Download),
    SETTINGS("설정", Icons.Filled.Settings),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ClassicMacApp(activity: MainActivity, model: ClassicMacViewModel, rotate: () -> Unit) {
    val profiles by model.profiles.collectAsStateWithLifecycle()
    val settings by model.settings.collectAsStateWithLifecycle()
    val dark = when (settings.theme) {
        ThemeChoice.DARK -> true
        ThemeChoice.LIGHT -> false
        ThemeChoice.SYSTEM -> isSystemInDarkTheme()
    }
    val colors = when {
        Build.VERSION.SDK_INT >= 31 && settings.dynamicColor && dark -> dynamicDarkColorScheme(activity)
        Build.VERSION.SDK_INT >= 31 && settings.dynamicColor -> dynamicLightColorScheme(activity)
        dark -> darkColorScheme(primary = Color(0xffbec6ff), secondary = Color(0xffc3c5e0))
        else -> lightColorScheme(primary = Color(0xff515cb0), secondary = Color(0xff585d75))
    }
    SideEffect {
        val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        controller.isAppearanceLightStatusBars = !dark
        controller.isAppearanceLightNavigationBars = !dark
    }
    MaterialTheme(colorScheme = colors) {
        var tab by rememberSaveable { mutableStateOf(HomeTab.MACHINES) }
        val snackbar = remember { SnackbarHostState() }
        val message = model.message
        LaunchedEffect(message) {
            if (message != null) {
                snackbar.showSnackbar(message, withDismissAction = true)
                model.clearMessage()
            }
        }
        val editor = model.editor
        val running = model.running
        val showMac = running != null && model.showMachine

        // Полноэкранный режим: в эмуляторе прячем статус-бар, навигацию и заходим под вырез.
        DisposableEffect(showMac) {
            val window = activity.window
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            if (showMac) {
                controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsetsCompat.Type.systemBars())
                if (Build.VERSION.SDK_INT >= 28) {
                    window.attributes = window.attributes.also {
                        it.layoutInDisplayCutoutMode =
                            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    }
                }
            } else {
                controller.show(WindowInsetsCompat.Type.systemBars())
                if (Build.VERSION.SDK_INT >= 28) {
                    window.attributes = window.attributes.also {
                        it.layoutInDisplayCutoutMode =
                            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
                    }
                }
            }
            onDispose {
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        }

        BackHandler(enabled = editor != null || (running != null && !showMac)) {
            if (editor != null) model.closeEditor() else model.returnToMachine()
        }
        Scaffold(
            topBar = {
                when {
                    editor != null -> TopAppBar(
                        title = { Text(if (profiles.any { it.id == editor.id }) "머신 편집" else "새 머신") },
                        navigationIcon = { TextButton(model::closeEditor, enabled = !model.busy) { Text("뒤로") } },
                        actions = {
                            TextButton(
                                onClick = model::saveDraft,
                                enabled = !model.busy && editor.name.isNotBlank() && editor.disks.size <= editor.model.drives,
                            ) { Text("저장") }
                        },
                    )
                    !showMac && running != null -> TopAppBar(
                        title = { Text(tab.title) },
                        actions = { TextButton(model::returnToMachine) { Text("머신으로") } },
                    )
                }
            },
            bottomBar = {
                if (model.ready && editor == null && !showMac) {
                    NavigationBar {
                        HomeTab.entries.forEach { item ->
                            NavigationBarItem(
                                selected = item == tab,
                                onClick = { tab = item },
                                icon = { Icon(item.icon, contentDescription = item.title) },
                                label = { Text(item.title) },
                            )
                        }
                    }
                }
            },
            floatingActionButton = {
                if (model.ready && editor == null && !showMac && tab == HomeTab.MACHINES) {
                    ExtendedFloatingActionButton(
                        onClick = { model.edit() },
                        icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                        text = { Text("새 머신") },
                    )
                }
            },
            snackbarHost = { SnackbarHost(snackbar) },
        ) { insets ->
            val contentModifier = if (showMac) {
                Modifier.fillMaxSize()
            } else {
                Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets)
            }
            Box(contentModifier) {
                when {
                    !model.ready -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                    editor != null -> MachineEditor(editor, model)
                    running != null && showMac -> EmulatorScreen(activity, running, settings, model, rotate) {
                        tab = HomeTab.CATALOG
                        model.showOverview()
                    }
                    else -> when (tab) {
                        HomeTab.MACHINES -> MachinesScreen(profiles, model)
                        HomeTab.CATALOG -> CatalogScreen(settings.manifestUrl, profiles, model)
                        HomeTab.SETTINGS -> SettingsScreen(settings, model)
                    }
                }
            }
        }
        if (model.ready && !settings.onboarded && editor == null && running == null) {
            AlertDialog(
                onDismissRequest = { model.changeSettings { it.copy(onboarded = true) } },
                title = { Text("ROM이 필요합니다") },
                text = { Text("Macintosh ROM을 가져오고 머신 프로필에 부팅 디스크 이미지를 추가하세요.") },
                confirmButton = {
                    Button(onClick = {
                        model.changeSettings { it.copy(onboarded = true) }
                        tab = HomeTab.MACHINES
                        model.edit()
                    }) { Text("머신 만들기") }
                },
                dismissButton = {
                    TextButton(onClick = { model.changeSettings { it.copy(onboarded = true) } }) { Text("나중에") }
                },
            )
        }
    }
}
