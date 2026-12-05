package com.nuvio.app.features.player.desktop

import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import co.touchlab.kermit.Logger
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.awt.KeyEventDispatcher
import java.awt.KeyboardFocusManager
import java.awt.Window
import java.awt.event.KeyEvent
import java.util.IdentityHashMap
import javax.swing.SwingUtilities
import javax.swing.Timer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private object DesktopAppFullscreen {
    private var toggleHandler: ((Window?) -> Unit)? = null
    private var fullscreenStateProvider: ((Window?) -> Boolean)? = null
    private val _changes = MutableStateFlow(0)
    val changes: StateFlow<Int> = _changes.asStateFlow()

    fun setToggleHandler(
        handler: ((Window?) -> Unit)?,
        isFullscreen: (Window?) -> Boolean,
    ): () -> Unit {
        toggleHandler = handler
        fullscreenStateProvider = isFullscreen
        notifyChanged()
        return {
            if (toggleHandler === handler) {
                toggleHandler = null
                fullscreenStateProvider = null
                notifyChanged()
            }
        }
    }

    fun toggle(window: Window? = null) {
        val handler = toggleHandler ?: return
        if (SwingUtilities.isEventDispatchThread()) {
            handler(window)
            notifyChanged()
        } else {
            SwingUtilities.invokeLater {
                handler(window)
                notifyChanged()
            }
        }
    }

    fun isFullscreen(window: Window? = null): Boolean =
        fullscreenStateProvider?.invoke(window) == true

    private fun notifyChanged() {
        _changes.value += 1
    }
}

internal fun registerDesktopAppFullscreenToggle(
    handler: (Window?) -> Unit,
    isFullscreen: (Window?) -> Boolean,
): () -> Unit =
    DesktopAppFullscreen.setToggleHandler(handler, isFullscreen)

internal fun toggleDesktopAppFullscreen(window: Window? = null) {
    DesktopAppFullscreen.toggle(window)
}

internal fun isDesktopAppFullscreen(window: Window? = null): Boolean =
    DesktopAppFullscreen.isFullscreen(window)

internal val desktopFullscreenChanges: StateFlow<Int>
    get() = DesktopAppFullscreen.changes

internal class DesktopAppFullscreenController {
    private val log = Logger.withTag("DesktopAppFullscreen")
    private var restoreWindowPlacement = WindowPlacement.Floating
    private var windowsFullscreenState: WindowsFullscreenState? = null
    private val waylandFrameStates = WaylandFullscreenFrameStates()

    fun toggle(window: Window, windowState: WindowState) {
        if (DesktopHostOs.current == DesktopHostOs.WINDOWS) {
            toggleWindowsFullscreen(window, windowState)
        } else {
            toggleComposeFullscreen(window, windowState)
            if (DesktopHostOs.current == DesktopHostOs.LINUX) {
                enforceLinuxFullscreen(window, windowState)
            }
        }
    }

    /**
     * Compose applies [WindowState.placement] through updaters memoized on the
     * last value it applied, with a write-back listener that re-reads window
     * state on AWT window events. Some window managers (mutter) emit extra
     * state events that convince Compose the window is already windowed while
     * the X11 window still carries _NET_WM_STATE_FULLSCREEN — the exit write is
     * then skipped and the window stays fullscreen. Verify the AWT device state
     * against the intended placement and correct it; a no-op when Compose
     * applied the change itself.
     */
    private fun enforceLinuxFullscreen(window: Window, windowState: WindowState) {
        if (usesNiriWaylandFullscreenWorkaround()) {
            applyWaylandFullscreenExtendedState(window, windowState.placement == WindowPlacement.Fullscreen)
            SwingUtilities.invokeLater {
                window.revalidate()
                window.repaint()
            }
            return
        }
        fun enforce(stage: String) {
            val device = window.graphicsConfiguration?.device ?: return
            val wantFullscreen = windowState.placement == WindowPlacement.Fullscreen
            val awtFullscreen = device.fullScreenWindow === window
            if (wantFullscreen == awtFullscreen) return
            device.fullScreenWindow = if (wantFullscreen) window else null
        }
        SwingUtilities.invokeLater { enforce("immediate") }
        Timer(250) { enforce("delayed") }.apply { isRepeats = false }.start()
    }

    /**
     * Niri via XWayland can report phantom window decoration insets for an
     * exclusive AWT fullscreen window. Temporarily maximize the frame to
     * compensate, restoring the prior state on exit. Other compositors retain
     * the original enforcement path: mutter needs it to exit fullscreen.
     */
    private fun applyWaylandFullscreenExtendedState(window: Window, entering: Boolean) {
        val frame = window as? Frame ?: return
        val apply: () -> Unit = {
            runCatching {
                val nextState = waylandFrameStates.nextExtendedState(frame, frame.extendedState, entering)
                if (nextState != null) {
                    frame.extendedState = nextState
                }
            }
            Unit
        }
        if (SwingUtilities.isEventDispatchThread()) apply() else SwingUtilities.invokeLater { apply() }
    }

    fun dispose(window: Window) {
        if (DesktopHostOs.current == DesktopHostOs.LINUX &&
            usesNiriWaylandFullscreenWorkaround()
        ) {
            applyWaylandFullscreenExtendedState(window, false)
        }
        exitWindowsFullscreen(window)
    }

    /**
     * Applies a fullscreen state restored from a previous session, before the
     * window has been interacted with. Only acts when [fullscreen] is true;
     * windowed is already the default state for a freshly created window.
     */
    fun applyRestoredFullscreenState(window: Window, windowState: WindowState, fullscreen: Boolean) {
        if (!fullscreen) return
        if (DesktopHostOs.current == DesktopHostOs.WINDOWS) {
            SwingUtilities.invokeLater {
                enterWindowsFullscreen(window, windowState)
            }
        } else {
            restoreWindowPlacement = windowState.placement
                .takeUnless { it == WindowPlacement.Fullscreen }
                ?: WindowPlacement.Floating
            windowState.placement = WindowPlacement.Fullscreen
            if (DesktopHostOs.current == DesktopHostOs.LINUX &&
                usesNiriWaylandFullscreenWorkaround()
            ) {
                applyWaylandFullscreenExtendedState(window, true)
            }
        }
    }

    fun isFullscreen(window: Window, windowState: WindowState): Boolean =
        if (DesktopHostOs.current == DesktopHostOs.WINDOWS) {
            windowsFullscreenState?.window === window
        } else {
            windowState.placement == WindowPlacement.Fullscreen
        }

    private fun toggleComposeFullscreen(window: Window, windowState: WindowState) {
        if (isFullscreen(window, windowState)) {
            if (DesktopHostOs.current == DesktopHostOs.MACOS) {
                applyMacosComposeFullscreenExit(
                    restorePlacement = restoreWindowPlacement,
                    requestNativeFullscreenExit = { requestNativeComposeFullscreenExit(window) },
                    clearComposeFullscreen = {
                        (window as? ComposeWindow)?.placement = WindowPlacement.Floating
                    },
                    setStatePlacement = { placement ->
                        windowState.placement = placement
                    },
                )
            } else {
                windowState.placement = restoreWindowPlacement
            }
        } else {
            restoreWindowPlacement = windowState.placement
                .takeUnless { it == WindowPlacement.Fullscreen }
                ?: WindowPlacement.Floating
            windowState.placement = WindowPlacement.Fullscreen
        }
    }

    private fun requestNativeComposeFullscreenExit(window: Window): Boolean {
        if (DesktopHostOs.current != DesktopHostOs.MACOS) return false
        return runCatching {
            NativePlayerBridge.setMacosWindowFullscreen(
                windowViewPtr = AwtNativeViewResolver.resolveNativeViewPointer(window),
                fullscreen = false,
            )
        }.isSuccess
    }

    private fun toggleWindowsFullscreen(window: Window, windowState: WindowState) {
        if (windowsFullscreenState?.window === window) {
            exitWindowsFullscreen(window, windowState)
        } else {
            enterWindowsFullscreen(window, windowState)
        }
    }

    private fun enterWindowsFullscreen(window: Window, windowState: WindowState) {
        val gc = window.graphicsConfiguration
            ?: GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration
        val screenBounds = gc.bounds
        val transform = gc.defaultTransform
        val scaleX = transform.scaleX
        val scaleY = transform.scaleY

        val wasMaximized = (window as? Frame)?.extendedState == Frame.MAXIMIZED_BOTH ||
            windowState.placement == WindowPlacement.Maximized

        val hwnd = runCatching {
            AwtNativeViewResolver.resolveNativeViewPointer(window).also { pointer ->
                NativePlayerBridge.setWindowBorderlessFullscreen(
                    windowHwnd = pointer,
                    fullscreen = true,
                    x = (screenBounds.x * scaleX).toInt(),
                    y = (screenBounds.y * scaleY).toInt(),
                    width = (screenBounds.width * scaleX).toInt(),
                    height = (screenBounds.height * scaleY).toInt(),
                )
            }
        }.getOrElse { failure ->
            log.w(failure) { "Borderless fullscreen unavailable" }
            return
        }
        windowsFullscreenState = WindowsFullscreenState(
            window = window,
            windowHwnd = hwnd,
            wasMaximized = wasMaximized,
        )
        window.toFront()
        window.requestFocus()
    }

    private fun exitWindowsFullscreen(window: Window, windowState: WindowState? = null) {
        val fullscreenState = windowsFullscreenState?.takeIf { it.window === window } ?: return
        runCatching {
            NativePlayerBridge.setWindowBorderlessFullscreen(
                windowHwnd = fullscreenState.windowHwnd,
                fullscreen = false,
                x = 0,
                y = 0,
                width = 0,
                height = 0,
            )
        }.getOrElse { failure ->
            log.w(failure) { "Unable to exit borderless fullscreen" }
            return
        }
        val wasMaximized = fullscreenState.wasMaximized
        windowsFullscreenState = null

        if (window is Frame) {
            if (wasMaximized) {
                window.extendedState = Frame.NORMAL
                window.extendedState = Frame.MAXIMIZED_BOTH
                windowState?.placement = WindowPlacement.Maximized
            } else {
                window.extendedState = Frame.NORMAL
                windowState?.placement = WindowPlacement.Floating
            }
            window.revalidate()
            window.repaint()
        }
    }

    private data class WindowsFullscreenState(
        val window: Window,
        val windowHwnd: Long,
        val wasMaximized: Boolean,
    )
}

/** Tracks the pre-fullscreen state per frame, not per controller invocation. */
internal class WaylandFullscreenFrameStates {
    private val restoreStates = IdentityHashMap<Any, Int>()

    fun nextExtendedState(frame: Any, currentState: Int, entering: Boolean): Int? {
        if (entering) {
            if (!restoreStates.containsKey(frame)) {
                restoreStates[frame] = currentState
            }
            return Frame.MAXIMIZED_BOTH.takeUnless { it == currentState }
        }
        return restoreStates.remove(frame)?.takeUnless { it == currentState }
    }
}

/**
 * ComposeWindow does not clear its fullscreen flag when placement is changed directly from
 * Fullscreen to Maximized on macOS. Let AppKit complete its asynchronous fullscreen exit and let
 * Compose's native window listener restore WindowState; writing Maximized during that transition
 * can alter the frame AppKit is restoring. The Compose fallback is only used if the native macOS
 * request cannot be made.
 */
internal fun applyMacosComposeFullscreenExit(
    restorePlacement: WindowPlacement,
    requestNativeFullscreenExit: () -> Boolean,
    clearComposeFullscreen: () -> Unit,
    setStatePlacement: (WindowPlacement) -> Unit,
) {
    if (requestNativeFullscreenExit()) return

    val targetPlacement = restorePlacement
        .takeUnless { it == WindowPlacement.Fullscreen }
        ?: WindowPlacement.Floating
    clearComposeFullscreen()
    setStatePlacement(targetPlacement)
}

internal fun installDesktopAppFullscreenShortcuts(window: Window): () -> Unit {
    val dispatcher = KeyEventDispatcher { event ->
        if (!event.isDesktopAppFullscreenShortcut()) return@KeyEventDispatcher false
        toggleDesktopAppFullscreen(window)
        true
    }
    KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(dispatcher)
    return {
        KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(dispatcher)
    }
}

private fun KeyEvent.isDesktopAppFullscreenShortcut(): Boolean {
    if (id != KeyEvent.KEY_PRESSED) return false
    if (keyCode == KeyEvent.VK_F11) return true
    if (keyCode != KeyEvent.VK_F) return false
    val modifiers = modifiersEx
    val hasMacFullscreenModifiers =
        modifiers and KeyEvent.META_DOWN_MASK != 0 &&
            modifiers and KeyEvent.CTRL_DOWN_MASK != 0 &&
            modifiers and KeyEvent.ALT_DOWN_MASK == 0
    return hasMacFullscreenModifiers
}

internal fun isWaylandDesktopSession(waylandDisplay: String?, sessionType: String?): Boolean =
    !waylandDisplay.isNullOrBlank() || sessionType?.equals("wayland", ignoreCase = true) == true

private fun usesNiriWaylandFullscreenWorkaround(): Boolean =
    isNiriWaylandFullscreenSession(
        waylandDisplay = System.getenv("WAYLAND_DISPLAY"),
        sessionType = System.getenv("XDG_SESSION_TYPE"),
        currentDesktop = System.getenv("XDG_CURRENT_DESKTOP"),
        sessionDesktop = System.getenv("XDG_SESSION_DESKTOP"),
    )

/** Keep mutter/KWin and unknown compositors on the existing AWT exit-enforcement path. */
internal fun isNiriWaylandFullscreenSession(
    waylandDisplay: String?,
    sessionType: String?,
    currentDesktop: String?,
    sessionDesktop: String?,
): Boolean =
    isWaylandDesktopSession(waylandDisplay, sessionType) &&
        listOfNotNull(currentDesktop, sessionDesktop)
            .flatMap { it.split(':') }
            .any { it.trim().equals("niri", ignoreCase = true) }
