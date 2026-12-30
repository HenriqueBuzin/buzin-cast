package io.github.jqssun.airplay

import android.app.Activity
import android.app.Application
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.buzincast.core.AsyncLogStore
import io.github.jqssun.airplay.audio.TrackInfo
import io.github.jqssun.airplay.service.AirPlayService
import io.github.jqssun.airplay.service.AirPlayService.ServerState
import io.github.jqssun.airplay.ui.MainScreen
import io.github.jqssun.airplay.ui.VolumeSlider
import io.github.jqssun.airplay.ui.BuzinAbout
import io.github.jqssun.airplay.ui.BuzinWelcome
import io.github.jqssun.airplay.ui.formatVideoTime
import io.github.jqssun.airplay.ui.isTvDevice
import io.github.jqssun.airplay.ui.theme.AirPlayTheme
import io.github.jqssun.airplay.viewmodel.AudioDebug
import io.github.jqssun.airplay.viewmodel.DebugInfo
import io.github.jqssun.airplay.media.MirrorCapture
import io.github.jqssun.airplay.viewmodel.LocalNetworkAccess
import io.github.jqssun.airplay.viewmodel.MainViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Real main-screen dialogs/navigation and rendering, with an unbound ViewModel. */
@RunWith(AndroidJUnit4::class)
class MainScreenStateContractTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private lateinit var root: File
    private lateinit var preferenceName: String
    private lateinit var model: MainViewModel
    private lateinit var store: ViewModelStore
    private lateinit var logs: AsyncLogStore
    private val networkRequests = AtomicInteger()
    private val surfaces = AtomicInteger()
    private val bitmaps = mutableListOf<Bitmap>()
    private var lastNodes = emptyList<Node>()
    private var originalLocale: Locale = Locale.ROOT
    private var originalAccessibilityFlags: Int? = null
    private class TestApplication(base: Context) : Application() { init { attachBaseContext(base) } }
    private data class Node(val text: String, val description: String, val bounds: Rect, val selected: Boolean,
        val clickable: Boolean, val enabled: Boolean, val range: String? = null,
        val adjustmentActions: Set<Int> = emptySet())

    @Before fun setup() {
        val serviceInfo = requireNotNull(instrumentation.uiAutomation.serviceInfo)
        originalAccessibilityFlags = serviceInfo.flags
        serviceInfo.flags = serviceInfo.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        instrumentation.uiAutomation.serviceInfo = serviceInfo
        originalLocale = Locale.getDefault()
        Locale.setDefault(Locale.US)
        preferenceName = "main-screen-${System.nanoTime()}"
        root = File(context.cacheDir, preferenceName).apply { mkdirs() }
        val isolated = object : ContextWrapper(context) {
            override fun getFilesDir() = root
            override fun getCacheDir() = root
            override fun getSharedPreferences(name: String, mode: Int) = super.getSharedPreferences(preferenceName, mode)
        }
        instrumentation.runOnMainSync {
            model = MainViewModel(TestApplication(isolated))
            store = ViewModelStore().also { it.put("main-screen", model) }
            logs = field("logStore")
        }
    }
    @After fun cleanup() {
        originalAccessibilityFlags?.let { flags ->
            val serviceInfo = requireNotNull(instrumentation.uiAutomation.serviceInfo)
            serviceInfo.flags = flags
            instrumentation.uiAutomation.serviceInfo = serviceInfo
        }
        Locale.setDefault(originalLocale)
        assertTrue(logs.flush())
        instrumentation.runOnMainSync { store.clear() }
        assertTrue("ViewModel log worker survived clearing", logs.awaitClosed())
        bitmaps.forEach { it.recycle() }
        context.getSharedPreferences(preferenceName, Context.MODE_PRIVATE).edit().clear().commit()
        root.deleteRecursively()
        if (runCatching { Class.forName("org.jacoco.agent.rt.RT") }.isSuccess) DebugCoverage.dump(context)
    }
    @Suppress("UNCHECKED_CAST")
    private fun <T> field(name: String): T = MainViewModel::class.java.getDeclaredField(name)
        .apply { isAccessible = true }.get(model) as T
    private fun <T> state(name: String, value: T) { field<MutableStateFlow<T>>(name).value = value }
    private fun main(block: () -> Unit) = instrumentation.runOnMainSync(block)
    private fun text(id: Int, vararg values: Any) = context.getString(id, *values)
    private fun await(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            Thread.sleep(30)
        }
        snapshot()
        instrumentation.uiAutomation.takeScreenshot()?.let { bitmap ->
            try {
                File(context.filesDir, "main-contract-failure.png").outputStream().use {
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally { bitmap.recycle() }
        }
        val current = instrumentation.uiAutomation.rootInActiveWindow
        try {
            Log.d("MainContractTrace", "failure pin=${model.pinCode.value} rootPackage=${current?.packageName} window=${current?.windowId} children=${current?.childCount}")
        } finally { current?.recycle() }
        fail("$message; visible nodes=$lastNodes")
    }
    @Suppress("DEPRECATION")
    private fun appRoot(): AccessibilityNodeInfo? {
        // API34+ can retain old descendant nodes even after refreshing the root.
        // Read the current window after invalidating that instrumentation cache.
        if (Build.VERSION.SDK_INT >= 34) check(instrumentation.uiAutomation.clearCache()) {
            "Could not invalidate the accessibility cache"
        }
        // API28 can briefly keep no active window after a dialog is removed.
        // Use an actual focused application window, never an empty/old tree.
        val windows = instrumentation.uiAutomation.windows
        try {
            for (window in windows.sortedByDescending { it.isFocused }) {
                if (!window.isFocused && !window.isActive) continue
                val root = window.root ?: continue
                if (root.refresh() && root.packageName?.toString() == context.packageName && root.childCount > 0) return root
                root.recycle()
            }
        } finally { windows.forEach { it.recycle() } }
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return null
        if (root.refresh() && root.packageName?.toString() == context.packageName && root.childCount > 0) return root
        root.recycle()
        return null
    }

    // Legacy accessibility caches can retain stale descendants after the root refreshes.
    // Refresh individual nodes where clearCache is unavailable and this was observed.
    private fun readCurrent(node: AccessibilityNodeInfo): Boolean =
        Build.VERSION.SDK_INT !in 28..33 || node.refresh()
    @Suppress("DEPRECATION")
    private fun snapshot(requireText: Boolean = true): List<Node>? {
        val tree = appRoot() ?: return null
        try {
            if (!tree.refresh()) return null
            if (tree.packageName?.toString() != context.packageName || tree.childCount == 0) return null
            val result = mutableListOf<Node>()
            fun visit(node: AccessibilityNodeInfo) {
                if (!readCurrent(node)) return
                if (node.isVisibleToUser) {
                    val bounds = Rect(); node.getBoundsInScreen(bounds)
                    result += Node(node.text?.toString().orEmpty(), node.contentDescription?.toString().orEmpty(), bounds,
                        node.isSelected, node.isClickable, node.isEnabled,
                        node.rangeInfo?.let { "${it.current}/${it.min}..${it.max}" }, adjustmentActions(node))
                }
                repeat(node.childCount) { index -> node.getChild(index)?.let { child ->
                    try { visit(child) } finally { child.recycle() }
                } }
            }
            visit(tree)
            lastNodes = result
            return result.takeIf { nodes ->
                nodes.isNotEmpty() && (!requireText || nodes.any { it.text.isNotEmpty() || it.description.isNotEmpty() })
            }
        } finally { tree.recycle() }
    }
    private fun has(value: String) = snapshot()?.any { it.text == value || it.description == value } == true
    @Suppress("DEPRECATION")
    private fun control(label: String, selected: Boolean = false, click: Boolean = false,
        checked: Boolean? = null): Boolean {
        val tree = appRoot() ?: return false
        try {
            if (!tree.refresh()) return false
            if (tree.packageName?.toString() != context.packageName || tree.childCount == 0) return false
            fun visit(node: AccessibilityNodeInfo): Boolean {
                if (!readCurrent(node)) return false
                if (node.isVisibleToUser && (node.text?.toString() == label || node.contentDescription?.toString() == label)) {
                    var parent: AccessibilityNodeInfo? = AccessibilityNodeInfo.obtain(node)
                    try {
                        var depth = 0
                        while (parent != null && parent.packageName?.toString() == context.packageName) {
                            check(depth++ < 64) { "Accessibility parent chain exceeded its bound for $label" }
                            if (!readCurrent(parent)) return false
                            // Selected tabs expose selection on a non-clickable ancestor.
                            if (selected && parent.isSelected) return true
                            if (!selected && parent.isClickable && parent.isEnabled &&
                                (checked == null || (parent.isCheckable && parent.isChecked == checked)) &&
                                parent.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }) {
                                if (!click) return true
                                val before = model.pinCode.value
                                val result = parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                                Log.d("MainContractTrace", "click=$label result=$result window=${tree.windowId} pinBefore=$before pinAfter=${model.pinCode.value}")
                                return result
                            }
                            val next = parent.parent; parent.recycle(); parent = next
                        }
                    } finally { parent?.recycle() }
                }
                repeat(node.childCount) { index -> node.getChild(index)?.let { child ->
                    try { if (visit(child)) return true } finally { child.recycle() }
                } }
                return false
            }
            return visit(tree)
        } finally { tree.recycle() }
    }
    private fun click(label: String) { await("No actionable control: $label") { control(label, click = true) } }

    /**
     * Compose may expose a content description as a separate, non-actionable
     * child of a merged slider. Resolve that label to its actual range control,
     * not to an arbitrary disabled node or to the decorative label itself.
     */
    @Suppress("DEPRECATION")
    private fun <T> withLabeledSlider(label: String, action: (AccessibilityNodeInfo) -> T): T? {
        val tree = appRoot() ?: return null
        try {
            fun visit(node: AccessibilityNodeInfo): T? {
                if (!readCurrent(node)) return null
                if (node.isVisibleToUser && node.contentDescription?.toString() == label) {
                    val labelBounds = Rect().also(node::getBoundsInScreen)
                    var owner: AccessibilityNodeInfo? = AccessibilityNodeInfo.obtain(node)
                    try {
                        var depth = 0
                        while (owner != null && owner.packageName?.toString() == context.packageName) {
                            check(depth++ < 64) { "Slider label parent chain exceeded its bound" }
                            if (!readCurrent(owner)) return null
                            val bounds = Rect().also(owner::getBoundsInScreen)
                            if (owner.isVisibleToUser && owner.rangeInfo != null && !bounds.isEmpty &&
                                !labelBounds.isEmpty && bounds.contains(labelBounds)) {
                                // API22 may report a degenerate range, but still
                                // exposes the real range node and enabled state.
                                if (owner != node && node.rangeInfo == null) {
                                    assertFalse("The slider label is an independent clickable control", node.isClickable)
                                    assertTrue("The slider label advertises an independent adjustment action",
                                        adjustmentActions(node).isEmpty())
                                }
                                return action(owner)
                            }
                            val parent = owner.parent
                            owner.recycle()
                            owner = parent
                        }
                    } finally { owner?.recycle() }
                }
                repeat(node.childCount) { index ->
                    node.getChild(index)?.let { child ->
                        try { visit(child)?.let { return it } } finally { child.recycle() }
                    }
                }
                return null
            }
            return visit(tree)
        } finally { tree.recycle() }
    }

    private fun adjustmentActions(node: AccessibilityNodeInfo): Set<Int> {
        val actions = setOf(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) +
            if (Build.VERSION.SDK_INT >= 24) setOf(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id)
            else emptySet()
        return node.actionList.map { it.id }.filter { it in actions }.toSet()
    }
    private fun screen(
        resultOwner: ActivityResultRegistryOwner? = null,
        allowVideo: Boolean = false,
        ordinaryScreen: Boolean = false,
        inPip: () -> Boolean = { false },
        onPip: () -> Unit = {},
        block: (ActivityScenario<DebugTvPreviewActivity>) -> Unit,
    ) {
        ActivityScenario.launch<DebugTvPreviewActivity>(Intent(context, DebugTvPreviewActivity::class.java).putExtra("screen", "contract_host")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use { scenario ->
            scenario.onActivity { target ->
                val ordinary = if (ordinaryScreen) ordinaryUiContext(target) else null
                target.setContent {
                    AirPlayTheme {
                        CompositionLocalProvider(
                            LocalContext provides (ordinary ?: LocalContext.current),
                            LocalActivityResultRegistryOwner provides (resultOwner ?: target),
                        ) {
                            MainScreen(model, isInPip = inPip(),
                                onSurfaceAvailable = { surfaces.incrementAndGet() }, onSurfaceDestroyed = {},
                                onPip = onPip, onLocalNetwork = { networkRequests.incrementAndGet() })
                        }
                    }
                }
            }
            await("Main screen did not expose content") { snapshot() != null }
            block(scenario)
        }
        if (!allowVideo) assertEquals("Idle/audio/dialog states unexpectedly created a video surface", 0, surfaces.get())
    }

    private fun ordinaryUiContext(activity: Context): Context {
        val normalMode = Configuration(activity.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_TYPE_MASK.inv()) or Configuration.UI_MODE_TYPE_NORMAL
        }
        val normalResources = activity.createConfigurationContext(normalMode).resources
        return object : ContextWrapper(activity) {
            override fun getResources(): Resources = normalResources
        }.also { assertFalse("This contract requires the ordinary Android emulator mode", it.isTvDevice()) }
    }

    private fun withBoundReceiver(block: (AirPlayService) -> Unit) {
        val ready = CountDownLatch(1)
        var receiver: AirPlayService? = null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                receiver = (binder as AirPlayService.LocalBinder).service
                ready.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        assertTrue(context.bindService(Intent(context, AirPlayService::class.java), connection, Context.BIND_AUTO_CREATE))
        try {
            assertTrue("Receiver service did not bind", ready.await(15, TimeUnit.SECONDS))
            val service = requireNotNull(receiver)
            main { model.bindService(service) }
            block(service)
        } finally {
            main { model.unbindService() }
            context.unbindService(connection)
        }
    }

    @Test fun captionsStayAboveVisiblePlaybackControlsAndClearWithStatusMessages() = screen(allowVideo = true) {
        val caption = "External caption during playback"
        val status = text(R.string.network_waiting)
        main {
            state("_videoPlaybackActive", true)
            state("_videoDurationMs", 120_000L)
            state("_videoPlaying", false)
            model.subtitleText.value = caption
            model.playbackMessage.value = status
        }
        var captionBottomWithoutControls = 0
        await("Playback did not display the caption and network status with controls hidden") {
            val nodes = snapshot() ?: return@await false
            val captionNode = nodes.firstOrNull { it.text == caption } ?: return@await false
            val statusNode = nodes.firstOrNull { it.text == status } ?: return@await false
            if (nodes.any { it.text == "CC" || it.description == "CC" }) return@await false
            captionBottomWithoutControls = captionNode.bounds.bottom
            !captionNode.bounds.isEmpty && !statusNode.bounds.isEmpty &&
                statusNode.bounds.bottom < captionNode.bounds.top
        }
        main { model.showVideoOverlay() }
        await("The caption did not move up to make room for playback controls") {
            val nodes = snapshot() ?: return@await false
            nodes.any { it.text == "CC" || it.description == "CC" } &&
                nodes.any { it.text == caption && it.bounds.bottom < captionBottomWithoutControls }
        }
        main {
            model.subtitleText.value = ""
            model.playbackMessage.value = ""
        }
        await("Clearing the caption and status did not remove them from playback") {
            val nodes = snapshot() ?: return@await false
            nodes.any { it.text == "CC" || it.description == "CC" } &&
                nodes.none { it.text == caption || it.text == status }
        }
        assertTrue(model.videoPlaybackActive.value)
    }

    @Test fun playbackSpeedPanelUpdatesAndResetsPlaybackPreferences() = screen {
        val speedTitle = text(R.string.select_playback_speed)
        val skipSilence = text(R.string.skip_silence)
        main {
            state("_videoPlaybackActive", true)
            model.setVideoPlaying(false)
        }
        click(speedTitle)
        await("The speed panel did not open") { has(skipSilence) }
        click("2.0")
        await("The speed preset did not reach playback") { model.videoSpeed.value == 2f }
        await("The disabled silence switch was not actionable") { control(skipSilence, click = true, checked = false) }
        await("Playback did not enable silence skipping") {
            model.videoSkipSilence.value && control(skipSilence, checked = true)
        }
        await("The enabled silence switch was not actionable") { control(skipSilence, click = true, checked = true) }
        await("Playback did not disable silence skipping") {
            !model.videoSkipSilence.value && control(skipSilence, checked = false)
        }
        click(text(R.string.cd_reset_speed))
        await("Reset did not restore normal speed") { model.videoSpeed.value == 1f }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        await("The speed panel did not close while preserving playback") {
            snapshot(requireText = false)?.none { it.text == skipSilence } == true && model.videoPlaybackActive.value
        }
        main { model.showVideoOverlay() }
        await("Playback controls did not return after closing the speed panel") { has("CC") }
    }

    @Test fun pictureInPictureKeepsOnlyTheSurfaceAndRestoresPlaybackAndMirrorControls() {
        val pip = mutableStateOf(false)
        val caption = "Caption visible before PiP"
        val overview = text(R.string.tab_overview)
        val connected = text(R.string.connected_count, 1)

        screen(allowVideo = true, inPip = { pip.value }) { scenario ->
            main {
                state("_videoPlaybackActive", true)
                state("_videoDurationMs", 120_000L)
                model.subtitleText.value = caption
                model.showVideoOverlay()
            }
            await("Playback did not display the surface, caption and controls") {
                previewMounted(scenario) && has(caption) && has("CC")
            }
            main { pip.value = true }
            await("Playback kept its controls or lost the surface in PiP") {
                previewMounted(scenario) && snapshot(requireText = false)?.none {
                    it.text == caption || it.text == "CC" || it.description == "CC"
                } == true
            }
            main { pip.value = false }
            await("Leaving PiP did not restore the playback controls and caption") {
                previewMounted(scenario) && has(caption) && has("CC")
            }

            main {
                state("_videoPlaybackActive", false)
                model.set(Prefs.AUTO_FULLSCREEN, false)
                state("_serverState", ServerState.RUNNING)
                state("_connectionCount", 1)
                state("_mirroringActive", true)
            }
            await("The mirroring overview did not display the surface") {
                previewMounted(scenario) && has(overview) && has(connected)
            }
            main { pip.value = true }
            await("Mirroring kept its overview or lost the surface in PiP") {
                previewMounted(scenario) && snapshot(requireText = false)?.none {
                    it.text == overview || it.text == connected || it.description == overview
                } == true
            }
            main { pip.value = false }
            await("Leaving PiP did not restore the mirroring overview") {
                previewMounted(scenario) && has(overview) && has(connected)
            }
        }
    }

    @Test fun horizontalScrubbingDisplaysSignedOffsetAndRemovesItOnRelease() = screen(allowVideo = true) { scenario ->
        val status = text(R.string.network_waiting)
        main {
            state("_videoPlaybackActive", true)
            state("_videoDurationMs", 120_000L)
            state("_videoPositionMs", 60_000L)
            state("_videoPlaying", false)
            model.playbackMessage.value = status
        }
        await("Playback did not open before scrubbing") { has(status) }
        for ((direction, sign) in listOf(1 to "+", -1 to "-")) {
            val initialPosition = model.videoPositionMs.value
            val down = SystemClock.uptimeMillis()
            fun dispatch(action: Int, horizontalOffset: Float) {
                scenario.onActivity { activity ->
                    val view = activity.window.decorView
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                        view.width * (0.5f + horizontalOffset * direction), view.height * 0.45f, 0)
                    try {
                        event.source = InputDevice.SOURCE_TOUCHSCREEN
                        assertTrue("The video surface did not consume the gesture", view.dispatchTouchEvent(event))
                    } finally {
                        event.recycle()
                    }
                }
            }
            dispatch(MotionEvent.ACTION_DOWN, 0f)
            dispatch(MotionEvent.ACTION_MOVE, 0.12f)
            dispatch(MotionEvent.ACTION_MOVE, 0.24f)
            var indicator = ""
            await("Scrubbing did not show the signed offset and target time") {
                val target = model.videoScrubPositionMs.value ?: return@await false
                val offset = (target - initialPosition) * direction
                if (offset < 1_000L) return@await false
                indicator = "$sign${formatVideoTime(offset)}\n[${formatVideoTime(target)}]"
                has(indicator)
            }
            dispatch(MotionEvent.ACTION_UP, 0.24f)
            val target = requireNotNull(model.videoScrubPositionMs.value)
            main { state("_videoPositionMs", target) }
            await("Releasing the gesture left a stale scrub indicator or target") {
                val nodes = snapshot() ?: return@await false
                nodes.any { it.text == status } && nodes.none { it.text == indicator } &&
                    model.videoScrubPositionMs.value == null
            }
        }
    }

    @Test fun pinchZoomShowsTheCurrentPercentageUntilThePointersLift() = screen(allowVideo = true) { scenario ->
        val status = text(R.string.network_waiting)
        main {
            state("_videoPlaybackActive", true)
            state("_videoDurationMs", 120_000L)
            state("_videoPlaying", false)
            model.playbackMessage.value = status
        }
        await("Playback did not open before zooming") { has(status) }
        val down = SystemClock.uptimeMillis()
        fun dispatch(action: Int, first: Offset, second: Offset? = null) {
            scenario.onActivity { activity ->
                val view = activity.window.decorView
                val points = listOfNotNull(first, second)
                val properties = Array(points.size) { index ->
                    MotionEvent.PointerProperties().apply {
                        id = index
                        toolType = MotionEvent.TOOL_TYPE_FINGER
                    }
                }
                val coordinates = Array(points.size) { index ->
                    MotionEvent.PointerCoords().apply {
                        x = view.width * points[index].x
                        y = view.height * points[index].y
                        pressure = 1f
                        size = 1f
                    }
                }
                val event = MotionEvent.obtain(
                    down, SystemClock.uptimeMillis(), action, points.size, properties, coordinates,
                    0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
                )
                try {
                    assertTrue("The video surface did not consume the pinch", view.dispatchTouchEvent(event))
                } finally {
                    event.recycle()
                }
            }
        }
        val left = Offset(0.4f, 0.45f)
        val right = Offset(0.6f, 0.45f)
        val expandedLeft = Offset(0.3f, 0.45f)
        val expandedRight = Offset(0.7f, 0.45f)
        val secondPointer = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        dispatch(MotionEvent.ACTION_DOWN, left)
        dispatch(MotionEvent.ACTION_POINTER_DOWN or secondPointer, left, right)
        dispatch(MotionEvent.ACTION_MOVE, expandedLeft, expandedRight)
        val zoomLabel = Regex("""(\d+)%""")
        await("A pinch that doubles the finger spacing did not render approximately 200% zoom") {
            snapshot()?.any { node ->
                val percent = zoomLabel.matchEntire(node.text)?.groupValues?.get(1)?.toInt()
                percent != null && percent in 198..201
            } == true
        }
        dispatch(MotionEvent.ACTION_POINTER_UP or secondPointer, expandedLeft, expandedRight)
        dispatch(MotionEvent.ACTION_UP, expandedLeft)
        await("The zoom indicator survived the end of the pinch") {
            val nodes = snapshot() ?: return@await false
            nodes.any { it.text == status } && nodes.none { zoomLabel.matches(it.text) }
        }
        assertTrue(model.videoPlaybackActive.value)
    }

    @Test fun newPlaybackClearsThePreviousPictureScaleIndicator() = screen(allowVideo = true) {
        val bestFit = text(R.string.scale_best_fit)
        val stretch = text(R.string.scale_stretch)
        val status = text(R.string.network_waiting)
        main {
            state("_videoPlaybackActive", true)
            state("_videoDurationMs", 120_000L)
            state("_videoPlaying", false)
            model.playbackMessage.value = status
            model.showVideoOverlay()
        }
        click(bestFit)
        await("The new picture scale did not appear as an indicator and a control") {
            val nodes = snapshot() ?: return@await false
            nodes.any { it.text == stretch } && nodes.any { it.description == stretch }
        }

        // The ViewModel resets this tick when a new playback sequence arrives.
        main { state("_videoOverlayTick", 0L) }
        await("The next playback sequence kept the old scale indicator or controls") {
            val nodes = snapshot() ?: return@await false
            nodes.any { it.text == status } && nodes.none {
                it.text == stretch || it.text == bestFit || it.description == stretch || it.description == bestFit
            }
        }
        main { model.showVideoOverlay() }
        await("The next video did not return to the default scale") {
            snapshot()?.any { it.description == bestFit } == true
        }
    }

    @Test fun externalSubtitleMenuRecoversWhenTheDocumentPickerIsUnavailable() {
        val unavailable = AtomicBoolean(true)
        val requests = CopyOnWriteArrayList<Intent>()
        val selectedDocument = AtomicReference<Uri?>()
        val picker = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?,
            ) {
                requests += contract.createIntent(context, input)
                if (unavailable.get()) throw ActivityNotFoundException("Document picker unavailable in this fixture")
                val uri = selectedDocument.get()
                if (uri == null) dispatchResult(requestCode, Activity.RESULT_CANCELED, null)
                else dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(uri))
            }
        }
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = picker
        }
        val title = text(R.string.subtitle_external)
        val warning = text(R.string.subtitle_picker_unavailable)
        val choose = text(R.string.subtitle_choose_file)
        screen(resultOwner = owner) {
            main {
                state("_videoPlaybackActive", true)
                model.setVideoPlaying(false)
            }
            click("CC")
            await("Subtitle dialog did not open") { has(title) }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            await("Back did not close the subtitle dialog and return to playback") {
                snapshot()?.let { nodes ->
                    nodes.any { it.text == "CC" || it.description == "CC" } && nodes.none { it.text == title }
                } == true && model.videoPlaybackActive.value
            }
            assertTrue("Back opened a document picker", requests.isEmpty())

            click("CC")
            await("The subtitle dialog did not reopen after Back") { has(title) }
            click(choose)
            await("Missing document picker did not leave a recoverable dialog") {
                requests.size == 1 && has(title) && has(warning)
            }

            unavailable.set(false)
            click(choose)
            await("The recovered document picker did not close the subtitle dialog") {
                requests.size == 2 && has("CC") && !has(title)
            }
            requests.forEach { request ->
                assertEquals(Intent.ACTION_OPEN_DOCUMENT, request.action)
                assertArrayEquals(arrayOf("*/*"), request.getStringArrayExtra(Intent.EXTRA_MIME_TYPES))
            }

            click("CC")
            await("The previous picker warning survived a successful launch") { has(title) && !has(warning) }
            val content = "WEBVTT\n\n00:00:00.000 --> 00:00:03.000\nSelected in the subtitle picker\n"
            val input = File(root, "picked.vtt").apply { writeText("\uFEFF$content") }
            val imported = File(root, "external-subtitle.vtt")
            selectedDocument.set(FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", input))

            withBoundReceiver {
                main {
                    state("_videoPlaybackActive", true)
                    model.setVideoPlaying(false)
                }
                click(choose)
                await("The selected document did not reach the subtitle importer") {
                    requests.size == 3 && imported.isFile && imported.readText() == content
                }
                click("CC")
                await("Subtitle dialog did not reopen after selecting a document") { has(title) }
                click(text(R.string.subtitle_disable))
                await("Disabling subtitles did not close the dialog") { has("CC") && !has(title) }
            }
        }
    }

    // The revised About dialog has a real bounded scrolling body and a
    // pinned Close button. Discover its exact visible labels via the platform
    // scroll action, not by accepting offscreen nodes or assuming one layout.
    @Suppress("DEPRECATION")
    private fun revealAboutLabel(label: String) {
        var direction = AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        fun scroll(node: AccessibilityNodeInfo): Boolean {
            if (!readCurrent(node)) return false
            if (node.isVisibleToUser && node.isScrollable && node.performAction(direction)) return true
            repeat(node.childCount) { index ->
                val child = node.getChild(index) ?: return@repeat
                try { if (scroll(child)) return true } finally { child.recycle() }
            }
            return false
        }
        await("About did not expose $label in its scrollable content") {
            if (has(label)) return@await true
            val root = appRoot() ?: return@await false
            try {
                if (scroll(root)) SystemClock.sleep(250)
                else direction = if (direction == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                    AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                false
            } finally { root.recycle() }
        }
        assertTrue("About label was not actually visible: $label", has(label))
    }

    @Test fun aboutOpensLocalLicensesAndKeepsTheDialogWhenNoBrowserIsInstalled() {
        val shown = mutableStateOf(true)
        val dismissals = AtomicInteger()
        val links = CopyOnWriteArrayList<Intent>()
        val intent = Intent(context, DebugTvPreviewActivity::class.java).putExtra("screen", "contract_host")
        ActivityScenario.launch<DebugTvPreviewActivity>(intent).use { scenario ->
            scenario.onActivity { activity ->
                val browser = object : ContextWrapper(activity) {
                    override fun startActivity(intent: Intent) {
                        links.add(Intent(intent))
                        if (intent.data?.host == "github.com") throw ActivityNotFoundException()
                    }
                }
                activity.setContent {
                    AirPlayTheme {
                        CompositionLocalProvider(LocalContext provides browser) {
                            if (shown.value) BuzinAbout {
                                shown.value = false
                                dismissals.incrementAndGet()
                            }
                        }
                    }
                }
            }
            @Suppress("DEPRECATION")
            val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
            val aboutVersion = text(R.string.buzin_version, version)
            await("The About dialog did not show the installed version") { has(aboutVersion) }
            revealAboutLabel("© ${Calendar.getInstance().get(Calendar.YEAR)} Buzin Solutions LTDA")

            revealAboutLabel(text(R.string.buzin_website))
            click(text(R.string.buzin_website))
            await("The website intent was not requested") { links.size == 1 }
            revealAboutLabel(text(R.string.buzin_source))
            click(text(R.string.buzin_source))
            await("The source intent was not requested") { links.size == 2 }
            assertEquals(listOf(Intent.ACTION_VIEW, Intent.ACTION_VIEW), links.map { it.action })
            assertEquals(listOf("https://buzin.solutions", "https://github.com/HenriqueBuzin/buzin-cast"),
                links.map { it.dataString })
            revealAboutLabel(aboutVersion)
            assertEquals("A missing browser dismissed About", 0, dismissals.get())

            repeat(2) { index ->
                revealAboutLabel(text(R.string.buzin_licenses))
                click(text(R.string.buzin_licenses))
                await("The license dialog did not open") { has(text(R.string.buzin_back_about)) }
                if (index == 0) click(text(R.string.buzin_back_about))
                else instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                revealAboutLabel(aboutVersion)
            }
            click(text(R.string.buzin_close))
            await("Close did not dismiss About") { dismissals.get() == 1 }
        }
    }

    @Test fun aboutOnAnOrdinaryScreenShowsTheBuildVersionAndDismissesWithBack() {
        val shown = mutableStateOf(true)
        val intent = Intent(context, DebugTvPreviewActivity::class.java).putExtra("screen", "contract_host")
        ActivityScenario.launch<DebugTvPreviewActivity>(intent).use { scenario ->
            scenario.onActivity { activity ->
                val ordinary = ordinaryUiContext(activity)
                activity.setContent {
                    AirPlayTheme {
                        CompositionLocalProvider(LocalContext provides ordinary) {
                            if (shown.value) BuzinAbout { shown.value = false }
                        }
                    }
                }
            }
            await("About is missing on an ordinary Android screen") { has(text(R.string.buzin_version, BuildConfig.VERSION_NAME)) }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            await("Back did not dismiss About") { !shown.value }
        }
    }

    @Test fun networkActionsFollowAskAndSettingsThenShowGrantedServerErrors() {
        main { model.setLocalNetwork(LocalNetworkAccess.ASK) }
        screen {
            await("Network permission explanation missing") { has(text(R.string.local_network_desc)) && has(text(R.string.local_network_label)) }
            click(text(R.string.btn_allow))
            assertEquals(1, networkRequests.get())
            main { model.setLocalNetwork(LocalNetworkAccess.SETTINGS) }
            click(text(R.string.btn_open_settings))
            assertEquals(2, networkRequests.get())
            main { model.setLocalNetwork(LocalNetworkAccess.GRANTED); state("_serverState", ServerState.ERROR) }
            await("Granted access did not reveal the server error") {
                val nodes = snapshot() ?: return@await false
                nodes.any { it.text == text(R.string.error_starting_server) } &&
                    nodes.any { it.text == text(R.string.error_label) } &&
                    nodes.none { it.text == text(R.string.local_network_label) || it.text == text(R.string.btn_open_settings) }
            }
        }
    }

    @Test fun ordinaryOverviewUpdatesWhenTheReceiverStartsConnectsAndStops() = screen(ordinaryScreen = true) {
        main {
            model.setLocalNetwork(LocalNetworkAccess.GRANTED)
            state("_serverState", ServerState.STOPPED)
        }
        val start = text(R.string.btn_start)
        val stop = text(R.string.btn_stop)
        val stopped = text(R.string.stopped_label)
        val waiting = text(R.string.waiting_for_playback)
        val ready = text(R.string.buzin_ready)
        val welcome = text(R.string.app_name)
        await("A stopped receiver did not expose its Start action") { has(welcome) && has(stopped) && control(start) }

        main { state("_serverState", ServerState.RUNNING) }
        await("A running receiver did not display its ready state") { has(ready) && control(stop) }

        main { state("_connectionCount", 1) }
        await("The connected sender did not show the playback prompt") {
            has(waiting) && has(text(R.string.connected_count, 1)) && control(stop)
        }

        // The service state can reach the screen before its sender count is cleared.
        main { state("_serverState", ServerState.STOPPED) }
        await("Stopping did not replace the previous sender's playback prompt") {
            has(stopped) && has(text(R.string.server_stopped)) && control(start) && !has(waiting) && !has(welcome)
        }
        main { state("_connectionCount", 0) }
        await("Clearing the sender count did not restore the welcome screen") {
            has(welcome) && has(stopped) && control(start)
        }
    }

    @Test fun compactWelcomeHeaderStacksThenRealignsWithTheRunningReceiver() = withBoundReceiver { receiver ->
        val width = mutableStateOf(360.dp)
        val brand = text(R.string.app_name)
        val stopped = text(R.string.stopped_label)
        val ready = text(R.string.buzin_ready)
        fun headerBounds(status: String, compact: Boolean): Boolean {
            val nodes = snapshot() ?: return false
            val identity = nodes.firstOrNull { it.text == brand }?.bounds ?: return false
            val indicator = nodes.firstOrNull { it.text == status }?.bounds ?: return false
            if (identity.isEmpty || indicator.isEmpty || Rect.intersects(identity, indicator)) return false
            return if (compact) indicator.top >= identity.bottom
                else identity.right <= indicator.left && kotlin.math.abs(identity.centerY() - indicator.centerY()) <=
                    maxOf(identity.height(), indicator.height()) / 2
        }
        assertEquals(ServerState.STOPPED, receiver.serverState.value)
        try {
            ActivityScenario.launch<DebugTvPreviewActivity>(Intent(context, DebugTvPreviewActivity::class.java)
                .putExtra("screen", "contract_host").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent {
                        AirPlayTheme {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                                Box(Modifier.width(width.value).fillMaxHeight()) {
                                    val running = receiver.serverState.collectAsState().value == ServerState.RUNNING
                                    BuzinWelcome("Compact contract receiver", running)
                                }
                            }
                        }
                    }
                }
                await("Compact stopped welcome did not stack its brand above the status") {
                    headerBounds(stopped, compact = true) && !has(ready)
                }
                main { receiver.startServer() }
                await("The compact welcome did not reflect the real running receiver") {
                    receiver.serverState.value == ServerState.RUNNING &&
                        headerBounds(ready, compact = true) && !has(stopped)
                }
                main { width.value = 720.dp }
                await("Wide welcome did not realign the running status next to the brand") {
                    headerBounds(ready, compact = false)
                }
                main { receiver.stopServer() }
                await("Wide welcome did not show the stopped receiver") {
                    receiver.serverState.value == ServerState.STOPPED &&
                        headerBounds(stopped, compact = false) && !has(ready)
                }
            }
        } finally {
            main { if (receiver.serverState.value != ServerState.STOPPED) receiver.stopServer() }
        }
    }

    @Test fun televisionWelcomeStartsAndStopsTheBoundReceiver() = withBoundReceiver { receiver ->
        val start = text(R.string.btn_start)
        val stop = text(R.string.btn_stop)
        assertEquals(ServerState.STOPPED, receiver.serverState.value)
        try {
            screen {
                click(start)
                await("The welcome action did not start the receiver") {
                    receiver.serverState.value == ServerState.RUNNING
                }
                main { model.updateFromService() }
                await("The TV welcome did not show the ready receiver and its Stop action") {
                    has(text(R.string.buzin_ready)) && control(stop) && !control(start)
                }

                click(stop)
                await("The welcome action did not stop the receiver") {
                    receiver.serverState.value == ServerState.STOPPED
                }
                main { model.updateFromService() }
                await("The TV welcome did not restore its Start action") {
                    has(text(R.string.stopped_label)) && control(start) && !control(stop)
                }
            }
        } finally {
            main { if (receiver.serverState.value != ServerState.STOPPED) receiver.stopServer() }
        }
    }

    @Test fun pinConfirmationAndBackClearBothStateAndDialog() = screen {
        for ((pin, back) in listOf("1234" to false, "9876" to true)) {
            main { model.showPin(pin) }
            await("PIN dialog missing") { has(pin) && has(text(R.string.dialog_pin_title)) }
            if (back) instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK) else click(text(R.string.btn_ok))
            await("Dismissed PIN remained in state or accessibility") {
                val nodes = snapshot() ?: return@await false
                model.pinCode.value == null && nodes.none { it.text == pin || it.text == text(R.string.dialog_pin_title) } &&
                    control(text(R.string.tab_overview), selected = true)
            }
        }
    }

    private fun previewMounted(scenario: ActivityScenario<DebugTvPreviewActivity>): Boolean {
        fun hasPreview(view: View): Boolean = when (view) {
            is SurfaceView -> view.isAttachedToWindow && view.width > 0 && view.height > 0
            is ViewGroup -> (0 until view.childCount).any { hasPreview(view.getChildAt(it)) }
            else -> false
        }
        var mounted = false
        scenario.onActivity { mounted = hasPreview(it.window.decorView) }
        return mounted
    }

    @Test fun mirroringEntersFullscreenOnlyOnAFreshStartWithoutAPin() = screen(allowVideo = true) { scenario ->
        val overview = text(R.string.tab_overview)
        val waiting = text(R.string.waiting_for_playback)
        val connected = text(R.string.connected_count, 1)
        fun overviewSelected() = control(overview, selected = true)
        fun startMirroring() {
            main { state("_mirroringActive", true) }
            await("Mirroring did not mount its preview") { previewMounted(scenario) }
        }
        fun resetMirroring() {
            main { state("_mirroringActive", false) }
            await("Overview did not return to waiting") {
                has(waiting) && overviewSelected() && !previewMounted(scenario)
            }
        }

        main {
            model.set(Prefs.AUTO_FULLSCREEN, false)
            state("_serverState", ServerState.RUNNING)
            state("_connectionCount", 1)
        }
        await("The receiver did not show the pending connection") { has(waiting) && overviewSelected() }
        startMirroring()
        await("Mirroring left the overview with automatic fullscreen disabled") { has(connected) && overviewSelected() }

        main { model.set(Prefs.AUTO_FULLSCREEN, true) }
        resetMirroring()
        main { model.showPin("3141") }
        await("The active PIN did not appear") { has("3141") }
        startMirroring()
        click(text(R.string.btn_ok))
        await("Dismissing the PIN incorrectly started fullscreen") {
            model.pinCode.value == null && has(connected) && overviewSelected()
        }

        resetMirroring()
        startMirroring()
        await("A fresh mirror did not enter fullscreen") {
            snapshot(requireText = false)?.none { it.text == overview || it.text == connected } == true
        }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        await("Back did not return to the mirrored overview") { has(connected) && overviewSelected() }
    }

    @Test fun ordinaryMirrorControlsRoutePipAndFullscreenWithoutChangingTheReceiver() {
        val pipRequests = AtomicInteger()
        val pip = text(R.string.cd_pip)
        val enter = text(R.string.cd_fullscreen)
        val exit = text(R.string.cd_exit_fullscreen)
        val overview = text(R.string.tab_overview)
        val connected = text(R.string.connected_count, 1)
        val waiting = text(R.string.waiting_for_playback)
        screen(allowVideo = true, ordinaryScreen = true, onPip = { pipRequests.incrementAndGet() }) { scenario ->
            main {
                model.setLocalNetwork(LocalNetworkAccess.GRANTED)
                model.set(Prefs.AUTO_FULLSCREEN, false)
                model.set(Prefs.IDLE_PREVIEW, false)
                state("_serverState", ServerState.RUNNING)
                state("_connectionCount", 1)
            }
            await("An unstarted mirror exposed video actions") {
                has(waiting) && control(overview, selected = true) &&
                    !has(enter) && !has(pip) && !previewMounted(scenario)
            }
            main { state("_mirroringActive", true) }
            await("The preview did not expose both ordinary-screen controls") {
                control(enter) && control(pip) && has(connected) && previewMounted(scenario)
            }
            click(pip)
            await("The overview PiP button did not forward exactly one request") { pipRequests.get() == 1 }
            assertTrue("Requesting PiP changed the overview", control(overview, selected = true))

            click(enter)
            await("Manual fullscreen did not replace the overview controls") {
                control(exit) && control(pip) && !has(overview) && !has(enter) && previewMounted(scenario)
            }
            click(pip)
            await("The fullscreen PiP button did not forward exactly one further request") { pipRequests.get() == 2 }
            click(exit)
            await("The exit action did not restore the same mirrored overview") {
                control(overview, selected = true) && has(connected) && control(enter) &&
                    control(pip) && !has(exit) && previewMounted(scenario)
            }
            assertEquals(ServerState.RUNNING, model.serverState.value)
            assertEquals(1, model.connectionCount.value)
            assertTrue(model.mirroringActive.value)
            assertEquals(2, pipRequests.get())

            main { state("_mirroringActive", false) }
            await("Stopping the mirror did not withdraw both video actions") {
                has(waiting) && control(overview, selected = true) &&
                    !has(enter) && !has(pip) && !has(exit) && !previewMounted(scenario)
            }
            assertEquals(2, pipRequests.get())
        }
    }

    @Test fun touchingTheFullscreenMirrorRevealsItsDismissedControls() = screen(allowVideo = true, ordinaryScreen = true) { scenario ->
        main {
            model.set(Prefs.AUTO_FULLSCREEN, true)
            state("_serverState", ServerState.RUNNING)
            state("_connectionCount", 1)
            state("_mirroringActive", true)
        }
        val exit = text(R.string.cd_exit_fullscreen)
        await("Mirroring did not open the fullscreen controls") { has(exit) && surfaces.get() > 0 }
        await("Fullscreen controls did not hide") {
            snapshot(requireText = false)?.none { it.description == exit } == true
        }

        val center = FloatArray(2)
        scenario.onActivity { activity ->
            val view = activity.window.decorView
            val location = IntArray(2).also(view::getLocationOnScreen)
            center[0] = location[0] + view.width / 2f
            center[1] = location[1] + view.height / 2f
        }
        val started = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(started, SystemClock.uptimeMillis(), action, center[0], center[1], 0)
            try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
        }
        await("A tap did not restore fullscreen controls") { has(exit) }
        click(exit)
        await("Exit control did not return to the overview") {
            control(text(R.string.tab_overview), selected = true) && has(text(R.string.connected_count, 1))
        }
    }

    @Test fun fullscreenMirrorShowsResolutionAndFollowsRecordingState() = screen(allowVideo = true) {
        val resolution = "1920×1080"
        val overview = text(R.string.tab_overview)
        val waiting = "● ${text(R.string.record_waiting)}"
        val recording = "● REC"
        main {
            model.set(Prefs.AUTO_FULLSCREEN, true)
            state("_serverState", ServerState.RUNNING)
            state("_connectionCount", 1)
            state("_videoResolution", resolution)
            state("_mirroringActive", true)
        }
        await("Fullscreen did not show the mirroring resolution") {
            surfaces.get() > 0 && has(resolution) && !has(overview)
        }
        assertFalse(has(waiting) || has(recording))
        if (BuildConfig.RECORDING_ENABLED) {
            main { state("_captureState", MirrorCapture.State(armed = true)) }
            await("Fullscreen did not show the pending recording") { has(waiting) && !has(recording) }
            main { state("_captureState", MirrorCapture.State(armed = true, recording = true)) }
            await("Fullscreen did not show the active recording") { has(recording) && !has(waiting) }
            main { state("_captureState", MirrorCapture.State()) }
            await("The recording indicator remained after stopping") {
                snapshot(requireText = false)?.none { it.text == waiting || it.text == recording } == true
            }
        }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        await("Back did not restore the overview") { control(overview, selected = true) }
    }

    @Test fun fullscreenMirrorShowsLiveDebugMeasurementsOnlyWhileEnabled() = screen(allowVideo = true) { scenario ->
        val codec = "H264 fullscreen contract"
        val resolution = "640x360"
        val video = text(R.string.debug_video, codec, resolution)
        val clients = text(R.string.debug_clients, 1)
        val overview = text(R.string.tab_overview)
        main {
            model.set(Prefs.AUTO_FULLSCREEN, true)
            model.set(Prefs.DEBUG_ENABLED, true)
            state("_serverState", ServerState.RUNNING)
            state("_connectionCount", 1)
            state("_videoResolution", resolution)
            state("_debugInfo", DebugInfo(videoCodec = codec, videoRes = resolution,
                videoFps = 30, videoBitrate = 1_500_000, connections = 1))
            state("_mirroringActive", true)
        }
        val initial = text(R.string.debug_fps_bitrate, 30, "1.5 Mbps")
        await("Mirroring fullscreen did not expose the current debug measurements") {
            val labels = snapshot()?.map { it.text } ?: return@await false
            surfaces.get() > 0 && previewMounted(scenario) && overview !in labels &&
                video in labels && clients in labels && initial in labels
        }
        main { state("_debugInfo", DebugInfo(videoCodec = codec, videoRes = resolution,
            videoFps = 24, videoBitrate = 750_000, connections = 2)) }
        val updated = text(R.string.debug_fps_bitrate, 24, "750 Kbps")
        val newClients = text(R.string.debug_clients, 2)
        await("Fullscreen debug overlay did not observe new receiver statistics") {
            val labels = snapshot()?.map { it.text } ?: return@await false
            previewMounted(scenario) && video in labels && updated in labels && newClients in labels &&
                initial !in labels && clients !in labels && overview !in labels
        }
        main { model.set(Prefs.DEBUG_ENABLED, false) }
        await("Disabling diagnostics did not remove fullscreen measurements") {
            val nodes = snapshot(requireText = false) ?: return@await false
            val hidden = setOf(video, initial, updated, clients, newClients, overview)
            previewMounted(scenario) && nodes.none { it.text in hidden || it.description in hidden }
        }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        await("Back did not restore the overview after disabling debug") { control(overview, selected = true) }
    }

    @Test fun remoteCenterRevealsHiddenLockedControlsBeforeUnlocking() = screen(allowVideo = true) {
        main {
            state("_videoPlaybackActive", true)
            state("_videoDurationMs", 120_000L)
            state("_videoPlaying", false)
            model.showVideoOverlay()
        }
        val lock = text(R.string.cd_lock_controls)
        val unlock = text(R.string.cd_unlock_controls)
        click(lock)
        await("Lock did not replace the regular video controls") { has(unlock) && !has(lock) }
        main { state("_videoPlaying", true) }
        await("The locked controls did not hide during playback") {
            snapshot(requireText = false)?.none { it.description == lock || it.description == unlock } == true
        }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        await("The first press did not reveal the controls while keeping them locked") {
            has(unlock) && !has(lock)
        }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        await("The second press did not unlock the video controls") { has(lock) && !has(unlock) }
        assertTrue(model.videoPlaying.value)
    }

    @Test fun diagnosticsNavigationReturnsToOverviewWhenDeveloperOptionsAreDisabled() = screen {
        main { model.set(Prefs.DEVELOPER_OPTIONS, true) }
        await("Developer logs tab missing") { control(text(R.string.tab_logs)) }
        model.addLog("main-screen-contract-row"); assertTrue(logs.flush())
        click(text(R.string.tab_tools))
        await("Tools did not become selected") { control(text(R.string.tab_tools), selected = true) }
        click(text(R.string.tab_settings))
        await("Settings did not become selected") { control(text(R.string.tab_settings), selected = true) }
        click(text(R.string.tab_logs))
        await("Logs tab did not display its real log entry") {
            control(text(R.string.tab_logs), selected = true) && snapshot()?.any { "main-screen-contract-row" in it.text } == true
        }
        main { model.set(Prefs.DEVELOPER_OPTIONS, false) }
        await("Disabling developer options did not reset active diagnostics") {
            val nodes = snapshot() ?: return@await false
            control(text(R.string.tab_overview), selected = true) &&
                nodes.none { it.text == text(R.string.tab_logs) || "main-screen-contract-row" in it.text }
        }
    }

    @Test fun debugOverlayUpdatesMeasurementsAndRemovesEmptySections() {
        val audio = AudioDebug(12, 34, 1, 2, 3, 4, 5, 1400, 2500, 2, 3)
        val measurements = DebugInfo(videoCodec = "H264 contract", videoRes = "640x360", videoFps = 30,
            videoBitrate = 1_500_000, videoFrames = 9, droppedFrames = 1, framePacingJitterUs = 1500,
            audioCodec = "PCM contract", serverVolume = 42, clientVolume = 63, audio = audio, connections = 1)
        main {
            state("_serverState", ServerState.RUNNING); state("_connectionCount", 1)
            model.set(Prefs.DEBUG_ENABLED, true)
            state("_debugInfo", measurements)
        }
        screen {
            for (value in listOf(text(R.string.debug_video, "H264 contract", "640x360"),
                text(R.string.debug_fps_bitrate, 30, "1.5 Mbps"),
                text(R.string.debug_jitter, "1.5 ms"),
                text(R.string.debug_audio, "PCM contract", 42, 63),
                text(R.string.debug_audio_decode, "1.4/2.5 ms held=2 errs=3"),
                text(R.string.debug_clients, 1))) await("Debug measurement missing: $value") { has(value) }
            main { state("_debugInfo", measurements.copy(videoBitrate = 999_999, framePacingJitterUs = 999)) }
            await("Video units did not update below the display thresholds") {
                has(text(R.string.debug_fps_bitrate, 30, "999 Kbps")) &&
                    has(text(R.string.debug_jitter, "999 us"))
            }
            main { state("_debugInfo", DebugInfo(audio = audio.copy(decodeMeanUs = 0, decodeHeld = 0, decodeErrors = 0), connections = 1)) }
            await("Empty video section or initial decode window was not updated") {
                val nodes = snapshot() ?: return@await false
                nodes.any { it.text == text(R.string.debug_audio_decode, "held=0 errs=0") } &&
                    nodes.none { it.text == text(R.string.debug_section_video).uppercase() || "H264 contract" in it.text }
            }
            main { state("_debugInfo", DebugInfo(connections = 1)) }
            await("Empty audio section remained") {
                val nodes = snapshot() ?: return@await false
                nodes.any { it.text == text(R.string.debug_clients, 1) } &&
                    nodes.none { it.text == text(R.string.debug_section_audio).uppercase() }
            }
            main { model.set(Prefs.DEBUG_ENABLED, false) }
            await("Disabled debug overlay remained visible") {
                val nodes = snapshot() ?: return@await false
                nodes.any { it.text == text(R.string.waiting_for_playback) } && nodes.none { it.text == text(R.string.debug_clients, 1) }
            }
        }
    }

    @Test fun receiverVolumeFollowsHorizontalTouchInRightToLeftLayout() {
        val requested = AtomicReference(0.5f)
        val volume = mutableStateOf(0.5f)
        val label = text(R.string.volume_server)
        ActivityScenario.launch<DebugTvPreviewActivity>(Intent(context, DebugTvPreviewActivity::class.java)
            .putExtra("screen", "contract_host")).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    AirPlayTheme {
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                VolumeSlider(painterResource(R.drawable.ic_download), label, volume.value, onValueChange = {
                                    volume.value = it
                                    requested.set(it)
                                }, onStep = {})
                            }
                        }
                    }
                }
            }
            var bounds: Rect? = null
            await("The receiver volume slider did not appear") {
                bounds = snapshot()?.firstOrNull { it.description == label && !it.bounds.isEmpty }?.bounds
                bounds != null
            }
            val slider = requireNotNull(bounds)
            val origin = IntArray(2)
            scenario.onActivity { it.window.decorView.getLocationOnScreen(origin) }
            slider.offset(-origin[0], -origin[1])
            val finger = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
            val coordinates = MotionEvent.PointerCoords().apply { y = slider.exactCenterY(); pressure = 1f; size = 1f }
            fun drag(startFraction: Float, horizontalFraction: Float, verticalPixels: Float) {
                val down = SystemClock.uptimeMillis()
                for (step in 0..6) {
                    val progress = step / 6f
                    coordinates.x = slider.left + slider.width() * (startFraction + horizontalFraction * progress)
                    coordinates.y = slider.exactCenterY() + verticalPixels * progress
                    val action = when (step) {
                        0 -> MotionEvent.ACTION_DOWN
                        6 -> MotionEvent.ACTION_UP
                        else -> MotionEvent.ACTION_MOVE
                    }
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 1, arrayOf(finger),
                        arrayOf(coordinates), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
                    try {
                        scenario.onActivity { activity -> activity.window.decorView.dispatchTouchEvent(event) }
                    } finally {
                        event.recycle()
                    }
                }
            }
            var touchSlop = 0
            scenario.onActivity { touchSlop = android.view.ViewConfiguration.get(it).scaledTouchSlop }
            drag(startFraction = 0.68f, horizontalFraction = 0f, verticalPixels = 6f * touchSlop)
            instrumentation.waitForIdleSync()
            assertEquals("Vertical scrolling changed receiver volume", 0.5f, requested.get(), 0.001f)

            drag(startFraction = 0.5f, horizontalFraction = 0.32f, verticalPixels = 0f)
            await("Dragging right in a right-to-left layout did not reduce receiver volume") {
                requested.get() in 0.1f..0.3f
            }
        }
    }

    @Test fun senderVolumeFinishesCancelledGestureAndRejectsDisabledInput() {
        val volume = mutableStateOf(0.5f)
        val enabled = mutableStateOf(true)
        val requested = AtomicReference(0.5f)
        val changes = AtomicInteger()
        val finishes = AtomicInteger()
        val steps = CopyOnWriteArrayList<Int>()
        val label = text(R.string.volume_client)
        ActivityScenario.launch<DebugTvPreviewActivity>(Intent(context, DebugTvPreviewActivity::class.java)
            .putExtra("screen", "contract_host")).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    AirPlayTheme {
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                VolumeSlider(painterResource(R.drawable.ic_upload), label, volume.value,
                                    enabled = enabled.value,
                                    onValueChange = {
                                        volume.value = it
                                        requested.set(it)
                                        changes.incrementAndGet()
                                    },
                                    onStep = { steps.add(it) },
                                    onValueChangeFinished = { finishes.incrementAndGet() })
                            }
                        }
                    }
                }
            }
            var bounds: Rect? = null
            await("The enabled, labeled sender range did not appear") {
                withLabeledSlider(label) { node ->
                    if (!node.isEnabled) return@withLabeledSlider false
                    if (Build.VERSION.SDK_INT >= 24 && adjustmentActions(node).isEmpty()) return@withLabeledSlider false
                    bounds = Rect().also(node::getBoundsInScreen)
                    true
                } == true
            }
            val slider = requireNotNull(bounds)
            val origin = IntArray(2)
            scenario.onActivity { it.window.decorView.getLocationOnScreen(origin) }
            slider.offset(-origin[0], -origin[1])
            val finger = MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }
            val coordinates = MotionEvent.PointerCoords().apply {
                y = slider.exactCenterY()
                pressure = 1f
                size = 1f
            }
            fun drag(from: Float, to: Float, endAction: Int, beforeEnd: () -> Unit = {}) {
                val down = SystemClock.uptimeMillis()
                fun dispatch(action: Int, fraction: Float) {
                    coordinates.x = slider.left + slider.width() * fraction
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 1,
                        arrayOf(finger), arrayOf(coordinates), 0, 0, 1f, 1f, 0, 0,
                        InputDevice.SOURCE_TOUCHSCREEN, 0)
                    try {
                        scenario.onActivity { it.window.decorView.dispatchTouchEvent(event) }
                    } finally { event.recycle() }
                }
                dispatch(MotionEvent.ACTION_DOWN, from)
                for (index in 1..5) dispatch(MotionEvent.ACTION_MOVE, from + (to - from) * index / 5f)
                try { beforeEnd() }
                finally {
                    dispatch(endAction, to)
                    instrumentation.waitForIdleSync()
                }
            }

            // A real cancelled touch must release the transient drag state.
            drag(0.5f, 0.82f, MotionEvent.ACTION_CANCEL) {
                await("The sender did not receive the active drag") { requested.get() in 0.72f..0.94f }
                assertEquals("Drag finished before cancel", 0, finishes.get())
            }
            await("Cancellation did not finish the sender drag") { finishes.get() == 1 }

            // The next gesture must work normally and deliver a new completion.
            drag(0.82f, 0.18f, MotionEvent.ACTION_UP) {
                await("The sender did not receive the second drag") { requested.get() in 0.06f..0.3f }
                assertEquals("Second drag finished before release", 1, finishes.get())
            }
            await("Release did not finish the second sender drag") { finishes.get() == 2 }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT)
            await("The focused sender slider did not deliver both remote steps") {
                steps.toList() == listOf(1, -1)
            }

            // Sender adjustability may disappear while the same UI remains mounted.
            val priorChanges = changes.get()
            val priorVolume = requested.get()
            main { enabled.value = false }
            await("The labeled sender range did not become disabled and non-adjustable") {
                withLabeledSlider(label) { node ->
                    !node.isEnabled && adjustmentActions(node).isEmpty()
                } == true
            }
            val rejected = withLabeledSlider(label) { node ->
                assertFalse("A disabled range accepted accessibility increase",
                    node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD))
                assertFalse("A disabled range accepted accessibility decrease",
                    node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD))
                if (Build.VERSION.SDK_INT >= 24) {
                    val arguments = Bundle().apply {
                        putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, 0.95f)
                    }
                    assertFalse("A disabled range accepted accessibility set progress",
                        node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id, arguments))
                }
                true
            }
            assertEquals("The disabled labeled range vanished", true, rejected)
            drag(0.18f, 0.85f, MotionEvent.ACTION_UP)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT)
            instrumentation.waitForIdleSync()
            assertEquals("Disabled sender was changed by touch", priorChanges, changes.get())
            assertEquals("Disabled sender received a completion", 2, finishes.get())
            assertEquals("Disabled sender received remote steps", listOf(1, -1), steps.toList())
            assertEquals(priorVolume, requested.get(), 0.001f)

            main { enabled.value = true }
            await("The labeled sender range did not become adjustable again") {
                withLabeledSlider(label) { node ->
                    node.isEnabled && (Build.VERSION.SDK_INT < 24 || adjustmentActions(node).isNotEmpty())
                } == true
            }
            drag(0.18f, 0.66f, MotionEvent.ACTION_UP)
            await("Re-enabled sender did not receive a fresh drag and completion") {
                requested.get() in 0.54f..0.78f && finishes.get() == 3
            }
        }
    }

    @Test fun audioMetadataAndCoverArtUpdateThenReturnToUnknownTrack() {
        main { state("_serverState", ServerState.RUNNING); state("_connectionCount", 1); state("_audioOnly", true)
            state("_trackInfo", TrackInfo(title = "Contract song", artist = "Contract artist", album = "Contract album")) }
        screen {
            await("Audio metadata missing") { has("Contract song") && has("Contract artist") && has("Contract album") }
            val art = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.BLUE) }
            bitmaps += art
            main { state("_trackInfo", TrackInfo(title = "Contract song", coverArt = art)) }
            await("Cover art was not painted") {
                val nodes = snapshot() ?: return@await false
                val bounds = nodes.firstOrNull { it.description == text(R.string.cd_cover_art) }?.bounds ?: return@await false
                if (bounds.isEmpty) return@await false
                val image = instrumentation.uiAutomation.takeScreenshot() ?: return@await false
                try { image.getPixel(bounds.centerX(), bounds.centerY()) == android.graphics.Color.BLUE }
                finally { image.recycle() }
            }
            main { state("_trackInfo", TrackInfo()) }
            await("Cleared metadata remained visible") {
                val nodes = snapshot() ?: return@await false
                nodes.any { it.text == text(R.string.unknown_track) } &&
                    nodes.none { it.text in listOf("Contract song", "Contract artist", "Contract album") || it.description == text(R.string.cd_cover_art) }
            }
        }
    }
}
