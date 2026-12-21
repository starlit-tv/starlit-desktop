package com.nuvio.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.awt.SwingWindow
import androidx.compose.ui.configureSwingGlobalsForCompose
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import org.jetbrains.compose.resources.painterResource
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.concurrent.boostDesktopUiThreadPriority
import com.nuvio.app.core.deeplink.handleAppUrl
import com.nuvio.app.core.diagnostics.SentryInitializer
import com.nuvio.app.core.windows.runElevatedHelperTask
import com.nuvio.app.core.ui.LocalScreenActive
import com.nuvio.app.core.ui.LocalWindowFocused
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.core.ui.ProvideDesktopWindowInsets
import com.nuvio.app.features.discordrpc.DiscordPresenceManager
import com.nuvio.app.features.p2p.P2pStreamingEngine
import com.nuvio.app.features.player.PlatformPlayerSurface
import com.nuvio.app.features.player.desktop.DesktopAppFullscreenController
import com.nuvio.app.features.player.desktop.DesktopHostOs
import com.nuvio.app.features.player.desktop.DesktopWindowGeometry
import com.nuvio.app.features.player.desktop.DesktopWindowModeStorage
import com.nuvio.app.features.player.desktop.NativePlayerBridge
import com.nuvio.app.features.player.desktop.LinuxMprisService
import com.nuvio.app.features.player.desktop.applyNativeDesktopWindowChrome
import com.nuvio.app.features.player.desktop.configureMacosWindowBeforePeer
import com.nuvio.app.features.player.desktop.installDesktopAppFullscreenShortcuts
import com.nuvio.app.features.player.desktop.preloadNativePlayerBridgeAsync
import com.nuvio.app.features.player.desktop.registerDesktopAppFullscreenToggle
import com.nuvio.app.features.player.desktop.toggleDesktopAppFullscreen
import com.nuvio.app.features.remote.DesktopRemote
import com.nuvio.app.features.remote.RemoteFullscreenActions
import com.nuvio.app.features.player.desktop.trackMaximizedBoundsForCurrentScreen
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.settings.AppIconRepository
import com.nuvio.app.features.settings.applyDesktopRendererPreference
import com.nuvio.app.features.settings.transparentPreviewResource
import com.nuvio.app.features.updater.AppUpdaterPlatform
import java.awt.Desktop
import javax.imageio.ImageIO
import kotlin.system.exitProcess
import java.awt.Color as AwtColor
import javax.swing.JComponent

private val NuvioDesktopNativeBackground = AwtColor(0x0D, 0x0D, 0x0D)
private const val MacosDarkAquaAppearance = "NSAppearanceNameDarkAqua"
private const val WindowPersistenceDebounceMs = 300L

private class PendingWindowPersistence {
    @Volatile var maximized: Boolean? = null
    @Volatile var geometry: DesktopWindowGeometry? = null
}

fun main(args: Array<String>) {
    // An elevated one-shot helper (for example adding firewall rules after the user
    // approved UAC) does its task and exits before any app startup.
    runElevatedHelperTask(args)?.let { exitProcess(it) }

    // Smoke-player harnesses are isolated diagnostic windows, not a second normal app.
    val smokePlayerUrl = (System.getProperty("nuvio.desktop.smokePlayerUrl")
        ?: System.getenv("NUVIO_DESKTOP_SMOKE_PLAYER_URL"))?.takeIf(String::isNotBlank)
    if (smokePlayerUrl != null) {
        runDesktopApplication(args, null)
        return
    }

    val singleInstance = try {
        DesktopSingleInstance.tryStart(args)
    } catch (error: Exception) {
        System.err.println("Unable to safely start Starlit: " + error.message)
        return
    } ?: return
    singleInstance.use { runDesktopApplication(args, it) }
}

@OptIn(ExperimentalComposeUiApi::class)
private fun runDesktopApplication(args: Array<String>, singleInstance: DesktopSingleInstance?) {
    // On Linux, initialize GTK BEFORE AWT/Compose/Skia to prevent GdkDisplayManager
    // type registration conflict (Skiko partially loads GDK without full GTK init).
    if (System.getProperty("os.name", "").lowercase().contains("linux")) {
        runCatching { NativePlayerBridge.initGtkEarly() }
    }
    applyDesktopRendererPreference()
    configureDesktopChrome()
    boostDesktopUiThreadPriority()
    configureLinuxSwingGlobalsBeforeAwt()
    installDesktopOpenUriHandler()
    handleDesktopLaunchArgs(args)
    preloadNativePlayerBridgeAsync()
    // Load cached profile data synchronously so the profile color is available
    // on the very first Compose frame (matching Android's SharedPreferences behavior).
    ProfileRepository.loadCachedProfiles()
    AppIconRepository.ensureLoaded()

    application {
        val appIconState by AppIconRepository.state.collectAsState()
        val smokePlayerUrl = (
            System.getProperty("nuvio.desktop.smokePlayerUrl")
                ?: System.getenv("NUVIO_DESKTOP_SMOKE_PLAYER_URL")
            )
            ?.takeIf { it.isNotBlank() }
        val wasFullscreenOnLastExit = remember { DesktopWindowModeStorage.loadWasFullscreen() }
        val wasMaximizedOnLastExit = remember { DesktopWindowModeStorage.loadWasMaximized() }
        val savedGeometry = remember {
            val screens = runCatching {
                java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices
                    .map { it.defaultConfiguration.bounds }
            }.getOrNull()
            DesktopWindowModeStorage.loadWindowedGeometry()
                ?.takeIf { screens == null || it.isVisibleOn(screens) }
        }
        val restoresMaximizedWindowPlacement = DesktopHostOs.current != DesktopHostOs.MACOS
        val initialPlacement = when {
            wasFullscreenOnLastExit && DesktopHostOs.current != DesktopHostOs.WINDOWS -> {
                WindowPlacement.Fullscreen
            }
            wasMaximizedOnLastExit == false && savedGeometry != null -> {
                WindowPlacement.Floating
            }
            restoresMaximizedWindowPlacement -> {
                WindowPlacement.Maximized
            }
            else -> WindowPlacement.Floating
        }
        val isStartingMaximizedOrFullscreen =
            initialPlacement == WindowPlacement.Maximized || initialPlacement == WindowPlacement.Fullscreen
        val maxScreenBounds = remember {
            runCatching {
                java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
            }.getOrNull()
        }
        val initialWidth = when {
            isStartingMaximizedOrFullscreen && maxScreenBounds != null -> maxScreenBounds.width.dp
            savedGeometry != null -> savedGeometry.width.dp
            else -> 1280.dp
        }
        val initialHeight = when {
            isStartingMaximizedOrFullscreen && maxScreenBounds != null -> maxScreenBounds.height.dp
            savedGeometry != null -> savedGeometry.height.dp
            else -> 820.dp
        }
        val windowState = rememberWindowState(
            width = initialWidth,
            height = initialHeight,
            position = savedGeometry?.let { WindowPosition.Absolute(x = it.x.dp, y = it.y.dp) }
                ?: WindowPosition.PlatformDefault,
            // Windows fullscreen is emulated natively (see DesktopAppFullscreenController)
            // rather than driven by WindowPlacement, so it's restored separately below.
            placement = initialPlacement,
        )
        val fullscreenController = remember { DesktopAppFullscreenController() }
        val pendingWindowPersistence = remember { PendingWindowPersistence() }

        SwingWindow(
            onCloseRequest = {
                pendingWindowPersistence.maximized?.let(DesktopWindowModeStorage::saveWasMaximized)
                pendingWindowPersistence.geometry?.let(DesktopWindowModeStorage::saveWindowedGeometry)
                if (DesktopHostOs.current == DesktopHostOs.LINUX) LinuxMprisService.shutdown()
                com.nuvio.app.features.myanimelist.clearMyAnimeListState()
                P2pStreamingEngine.shutdown()
                DiscordPresenceManager.shutdown()
                SentryInitializer.close()
                exitApplication()
            },
            title = if (smokePlayerUrl == null) "Starlit" else "Starlit Player Smoke",
            state = windowState,
            icon = painterResource(appIconState.selected.transparentPreviewResource),
            init = ::configureMacosWindowBeforePeer,
        ) {
            DisposableEffect(window, singleInstance) {
                singleInstance?.setActivationHandler { urls ->
                    javax.swing.SwingUtilities.invokeLater {
                        if (window.isDisplayable) {
                            windowState.isMinimized = false
                            window.isVisible = true
                            if (window is java.awt.Frame) {
                                window.extendedState = window.extendedState and java.awt.Frame.ICONIFIED.inv()
                            }
                            window.toFront()
                            window.requestFocus()
                        }
                        urls.forEach(::handleAppUrl)
                    }
                }
                onDispose { singleInstance?.setActivationHandler(null) }
            }
            DisposableEffect(window) {
                if (DesktopHostOs.current == DesktopHostOs.LINUX) {
                    LinuxMprisService.setWindowRaiseHandler {
                        if (window.isDisplayable) {
                            windowState.isMinimized = false
                            window.isVisible = true
                            window.toFront()
                            window.requestFocus()
                        }
                    }
                }
                onDispose {
                    if (DesktopHostOs.current == DesktopHostOs.LINUX) {
                        LinuxMprisService.shutdown()
                    }
                }
            }
            SideEffect {
                window.background = NuvioDesktopNativeBackground
                window.rootPane.background = NuvioDesktopNativeBackground
                window.contentPane.background = NuvioDesktopNativeBackground
                (window.contentPane as? JComponent)?.isOpaque = true
            }
            LaunchedEffect(window, appIconState.selected) {
                val backgroundSuffix = "-transparent"
                val iconPath = "icons/app-icon-${appIconState.selected.key}$backgroundSuffix.png"
                val image = withContext(Dispatchers.IO) {
                    runCatching {
                        Thread.currentThread().contextClassLoader.getResourceAsStream(iconPath)?.use { stream ->
                            ImageIO.read(stream)
                        }
                    }.getOrNull()
                }
                if (image != null) {
                    window.iconImages = listOf(image)
                }
            }

            LaunchedEffect(window) {
                // Optional services and their class initializers must not delay the first frame.
                withFrameNanos { }
                launch(Dispatchers.IO) { SentryInitializer.start() }
                launch(Dispatchers.IO) { P2pStreamingEngine.watchSettings() }
                launch(Dispatchers.IO) { DiscordPresenceManager.start() }
                if (DesktopHostOs.current == DesktopHostOs.LINUX) {
                    launch(Dispatchers.IO) { LinuxMprisService.start() }
                }
                launch { AppUpdaterPlatform.removeLeftoverUpdateInstallers() }
                withContext(Dispatchers.IO) { runCatching { NativePlayerBridge.ensureLoaded() } }
                applyNativeDesktopWindowChrome(window)
                installLinuxExtendedMouseButtons()
                // Windows fullscreen is emulated natively and isn't reflected by
                // WindowPlacement, so it must be re-applied once the window peer exists.
                fullscreenController.applyRestoredFullscreenState(window, windowState, wasFullscreenOnLastExit)
            }
            LaunchedEffect(windowState) {
                // Covers OS-driven placement changes too (e.g. the native macOS
                // green-button fullscreen toggle), not just our own shortcuts.
                if (DesktopHostOs.current != DesktopHostOs.WINDOWS) {
                    snapshotFlow { windowState.placement }
                        .distinctUntilChanged()
                        .collectLatest { placement ->
                            withContext(Dispatchers.IO) {
                                DesktopWindowModeStorage.saveWasFullscreen(placement == WindowPlacement.Fullscreen)
                            }
                        }
                }
            }
            LaunchedEffect(windowState) {
                // Only persist geometry while windowed: fullscreen/native-Windows-fullscreen
                // coordinates aren't a meaningful "windowed position" to restore later.
                snapshotFlow { Triple(windowState.placement, windowState.position, windowState.size) }
                    .distinctUntilChanged()
                    .collectLatest { (placement, position, size) ->
                        val isFullscreen = fullscreenController.isFullscreen(window, windowState)
                        val maximizedToSave = if (!isFullscreen && restoresMaximizedWindowPlacement) {
                            (placement == WindowPlacement.Maximized).also {
                                pendingWindowPersistence.maximized = it
                            }
                        } else {
                            null
                        }
                        val isWindowed = placement == WindowPlacement.Floating && !isFullscreen
                        val geometryToSave = if (isWindowed && position.isSpecified) {
                            DesktopWindowGeometry(
                                x = position.x.value,
                                y = position.y.value,
                                width = size.width.value,
                                height = size.height.value,
                            ).takeIf { it.hasUsableSize }?.also {
                                pendingWindowPersistence.geometry = it
                            }
                        } else {
                            null
                        }
                        if (maximizedToSave == null && geometryToSave == null) return@collectLatest
                        delay(WindowPersistenceDebounceMs)
                        withContext(Dispatchers.IO) {
                            maximizedToSave?.let {
                                DesktopWindowModeStorage.saveWasMaximized(it)
                                if (pendingWindowPersistence.maximized == it) {
                                    pendingWindowPersistence.maximized = null
                                }
                            }
                            geometryToSave?.let {
                                DesktopWindowModeStorage.saveWindowedGeometry(it)
                                if (pendingWindowPersistence.geometry == it) {
                                    pendingWindowPersistence.geometry = null
                                }
                            }
                        }
                    }
            }
            DisposableEffect(window, windowState) {
                val unregisterFullscreenToggle = registerDesktopAppFullscreenToggle(
                    handler = { targetWindow ->
                        if (targetWindow == null || targetWindow === window) {
                            fullscreenController.toggle(window, windowState)
                            DesktopWindowModeStorage.saveWasFullscreen(
                                fullscreenController.isFullscreen(window, windowState),
                            )
                        }
                    },
                    isFullscreen = { targetWindow ->
                        (targetWindow == null || targetWindow === window) &&
                            fullscreenController.isFullscreen(window, windowState)
                    },
                )
                val remoteFullscreenActions = object : RemoteFullscreenActions {
                    override fun isFullscreen(): Boolean = fullscreenController.isFullscreen(window, windowState)
                    override fun toggle() = toggleDesktopAppFullscreen(window)
                }
                DesktopRemote.fullscreenActions = remoteFullscreenActions
                val uninstallFullscreenShortcuts = installDesktopAppFullscreenShortcuts(window)
                val untrackMaximizedBounds = window.trackMaximizedBoundsForCurrentScreen()
                onDispose {
                    if (DesktopRemote.fullscreenActions === remoteFullscreenActions) {
                        DesktopRemote.fullscreenActions = null
                    }
                    fullscreenController.dispose(window)
                    uninstallFullscreenShortcuts()
                    untrackMaximizedBounds()
                    unregisterFullscreenToggle()
                }
            }

            if (smokePlayerUrl == null) {
                var isWindowFocused by remember(window) { mutableStateOf(window.isFocused) }
                DisposableEffect(window) {
                    val listener = object : java.awt.event.WindowFocusListener {
                        override fun windowGainedFocus(e: java.awt.event.WindowEvent?) {
                            isWindowFocused = true
                        }
                        override fun windowLostFocus(e: java.awt.event.WindowEvent?) {
                            isWindowFocused = false
                        }
                    }
                    isWindowFocused = window.isFocused
                    window.addWindowFocusListener(listener)
                    onDispose { window.removeWindowFocusListener(listener) }
                }
                CompositionLocalProvider(
                    LocalScreenActive provides !windowState.isMinimized,
                    LocalWindowFocused provides isWindowFocused,
                ) {
                    ProvideDesktopWindowInsets(isFullscreen = windowState.placement == WindowPlacement.Fullscreen) {
                        App()
                    }
                }
            } else {
                // The player surface reads LocalNuvioPlatformDensity, which only
                // NuvioTheme provides — the bare smoke harness must supply it too.
                NuvioTheme {
                    PlatformPlayerSurface(
                        sourceUrl = smokePlayerUrl,
                        modifier = Modifier.fillMaxSize(),
                        onControllerReady = {},
                        onSnapshot = {},
                        onError = {},
                    )
                }
            }
        }
    }
}

private fun configureDesktopChrome() {
    if (System.getProperty("os.name").contains("mac", ignoreCase = true)) {
        System.setProperty("apple.awt.application.appearance", MacosDarkAquaAppearance)
    }
}

// application {} applies Compose's Swing globals, which on Linux include Skiko's
// display-scale detection (it sets sun.java2d.uiScale). AWT reads that property
// once, when its graphics environment starts, and installDesktopOpenUriHandler()
// starts it before application {} runs, which left the UI at 1x on HiDPI Linux
// desktops (#514). Apply the globals before anything touches AWT.
@OptIn(ExperimentalComposeUiApi::class)
private fun configureLinuxSwingGlobalsBeforeAwt() {
    if (DesktopHostOs.current != DesktopHostOs.LINUX) return
    if (System.getProperty("compose.application.configure.swing.globals") != "true") return
    // Skiko's detection overwrites sun.java2d.uiScale, so keep an explicitly
    // set scale (the documented #514 workaround) working by skipping it.
    configureSwingGlobalsForCompose(
        useAutoDpiOnLinux = System.getProperty("sun.java2d.uiScale") == null &&
            System.getProperty("skiko.linux.autodpi", "true") == "true",
    )
}

private fun installDesktopOpenUriHandler() {
    if (!Desktop.isDesktopSupported()) return
    val desktop = runCatching { Desktop.getDesktop() }.getOrNull() ?: return
    if (!desktop.isSupported(Desktop.Action.APP_OPEN_URI)) return

    runCatching {
        desktop.setOpenURIHandler { event ->
            event.uri
                ?.toString()
                ?.trim()
                ?.takeIf(::isDesktopAppUrl)
                ?.let(::handleAppUrl)
        }
    }
}

private fun handleDesktopLaunchArgs(args: Array<String>) {
    args.asSequence()
        .map(String::trim)
        .filter(::isDesktopAppUrl)
        .forEach(::handleAppUrl)
}

internal fun isDesktopAppUrl(value: String): Boolean =
    value.startsWith("nuvio://", ignoreCase = true) ||
        value.startsWith("stremio://", ignoreCase = true)
