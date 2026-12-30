package io.github.jqssun.airplay

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect as PixelRect
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.Settings
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.SilenceMediaSource
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jqssun.airplay.ui.AudioDurationText
import io.github.jqssun.airplay.ui.AudioMiniRow
import io.github.jqssun.airplay.ui.AudioPositionText
import io.github.jqssun.airplay.ui.AudioProgressSlider
import io.github.jqssun.airplay.ui.DpadSeekIndicator
import io.github.jqssun.airplay.ui.PlaybackSpeedSelector
import io.github.jqssun.airplay.ui.PlayerButton
import io.github.jqssun.airplay.ui.VideoControlsBottom
import io.github.jqssun.airplay.ui.VideoControlsTop
import io.github.jqssun.airplay.ui.formatVideoTime
import io.github.jqssun.airplay.ui.gestures.DoubleTapIndicator
import io.github.jqssun.airplay.ui.gestures.GestureInfoText
import io.github.jqssun.airplay.ui.gestures.TapGestureState
import io.github.jqssun.airplay.ui.gestures.VerticalProgressIndicator
import io.github.jqssun.airplay.ui.gestures.VideoContentScale
import io.github.jqssun.airplay.ui.theme.AirPlayTheme
import io.github.jqssun.airplay.viewmodel.MainViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/** Actual Compose pixels and accessibility, not a second implementation of the UI. */
@RunWith(AndroidJUnit4::class)
class GestureIndicatorContractTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private var lastTexts = emptyList<String>()
    private var originalScale = 1f
    private var originalAccessibilityFlags: Int? = null
    private var store: ViewModelStore? = null
    private var scope: CoroutineScope? = null
    private var files: File? = null
    private var preferences: String? = null

    @Before fun setup() {
        val automation = instrumentation.uiAutomation
        val serviceInfo = requireNotNull(automation.serviceInfo)
        originalAccessibilityFlags = serviceInfo.flags
        serviceInfo.flags = serviceInfo.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
            AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        automation.serviceInfo = serviceInfo
        originalScale = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        scale(1f)
    }
    private fun scale(value: Float) {
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(
            "settings put global animator_duration_scale $value")).use { it.readBytes() }
        await("Animator scale not applied") {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, -1f) == value
        }
    }
    @After fun cleanup() {
        instrumentation.runOnMainSync { scope?.cancel(); store?.clear() }
        preferences?.let { context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit() }
        files?.deleteRecursively()
        scale(originalScale)
        originalAccessibilityFlags?.let { flags ->
            val automation = instrumentation.uiAutomation
            automation.serviceInfo = requireNotNull(automation.serviceInfo).apply { this.flags = flags }
        }
        if (runCatching { Class.forName("org.jacoco.agent.rt.RT") }.isSuccess) DebugCoverage.dump(context)
    }
    private fun await(message: String, condition: () -> Boolean) = await({ message }, condition)

    private fun await(message: () -> String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            Thread.sleep(25)
        }
        fail("${message()}; last accessible texts=$lastTexts; ${instrumentation.uiAutomation.failureWindowEvidence()}")
    }
    private fun activity(block: (ActivityScenario<DebugTvPreviewActivity>) -> Unit) {
        ActivityScenario.launch<DebugTvPreviewActivity>(Intent(context, DebugTvPreviewActivity::class.java).putExtra("screen", "contract_host")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use(block)
    }
    @Suppress("DEPRECATION")
    private fun accessibleRoot(): AccessibilityNodeInfo? {
        val automation = instrumentation.uiAutomation
        // A disappearing animated panel can leave descendants in the accessibility cache.
        automation.invalidateContractCache()
        fun isAppRoot(root: AccessibilityNodeInfo): Boolean =
            root.refresh() && root.packageName?.toString() == context.packageName && root.childCount > 0

        // During rotation, the active-window query can return the system's transition window.
        val windows = automation.windows
        try {
            for (window in windows.sortedByDescending { it.isFocused }) {
                if (!window.isFocused && !window.isActive) continue
                val root = window.root ?: continue
                if (isAppRoot(root)) return root
                root.recycle()
            }
        } finally {
            windows.forEach { it.recycle() }
        }
        val root = automation.rootInActiveWindow ?: return null
        if (isAppRoot(root)) return root
        root.recycle()
        return null
    }
    @Suppress("DEPRECATION")
    private fun texts(): List<String>? {
        val root = accessibleRoot() ?: return null
        try {
            if (root.packageName?.toString() != context.packageName || root.childCount == 0) return null
            val result = mutableListOf<String>()
            fun visit(node: android.view.accessibility.AccessibilityNodeInfo) {
                if (node.isVisibleToUser) node.text?.toString()?.let { result += it }
                repeat(node.childCount) { index -> node.getChild(index)?.let { child ->
                    try { visit(child) } finally { child.recycle() }
                } }
            }
            visit(root)
            lastTexts = result
            return result.takeIf { it.isNotEmpty() }
        } finally { root.recycle() }
    }
    private fun textVisible(value: String) = texts()?.contains(value) == true

    @Suppress("DEPRECATION")
    private fun <T> withNode(matches: (AccessibilityNodeInfo) -> Boolean, action: (AccessibilityNodeInfo) -> T): T? {
        val root = accessibleRoot() ?: return null
        fun visit(node: AccessibilityNodeInfo): T? {
            if (node.isVisibleToUser && matches(node)) return action(node)
            repeat(node.childCount) { index ->
                node.getChild(index)?.let { child ->
                    try { visit(child)?.let { return it } } finally { child.recycle() }
                }
            }
            return null
        }
        return try {
            if (root.packageName?.toString() == context.packageName) visit(root) else null
        } finally { root.recycle() }
    }

    private fun controlLabel(node: AccessibilityNodeInfo, label: String): Boolean =
        node.text?.toString()?.lines()?.contains(label) == true || node.contentDescription?.toString() == label

    @Suppress("DEPRECATION")
    private fun activateControl(label: String) {
        await("Could not activate player control $label") {
            withNode({ controlLabel(it, label) }) { leaf ->
                var owner = AccessibilityNodeInfo.obtain(leaf)
                try {
                    while (!owner.isClickable) {
                        val parent = owner.parent ?: return@withNode false
                        owner.recycle()
                        owner = parent
                    }
                    owner.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                } finally { owner.recycle() }
            } == true
        }
    }

    private fun tapPlayerControl(scenario: ActivityScenario<DebugTvPreviewActivity>, label: String) {
        tapPlayerNode(scenario, label, matches = { controlLabel(it, label) })
    }

    private fun tapPlayerNode(
        scenario: ActivityScenario<DebugTvPreviewActivity>,
        label: String,
        horizontalFraction: Float = 0.5f,
        requireConsumed: Boolean = true,
        beforeRelease: (() -> Unit)? = null,
        matches: (AccessibilityNodeInfo) -> Boolean,
    ) {
        val bounds = PixelRect()
        await("Could not locate player control $label") {
            withNode(matches) {
                it.getBoundsInScreen(bounds)
                !bounds.isEmpty
            } == true
        }
        scenario.onActivity { activity ->
            val origin = IntArray(2)
            val decor = activity.window.decorView
            decor.getLocationOnScreen(origin)
            val down = SystemClock.uptimeMillis()
            val x = bounds.left + bounds.width() * horizontalFraction - origin[0]
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                if (action == MotionEvent.ACTION_UP) beforeRelease?.invoke()
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                    x, bounds.exactCenterY() - origin[1], 0)
                try {
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    val consumed = decor.dispatchTouchEvent(event)
                    // An explicitly retired gesture may no longer own its UP,
                    // but must still have delivered DOWN to the live control.
                    if (requireConsumed && (action == MotionEvent.ACTION_DOWN || beforeRelease == null))
                        assertTrue("Playback window did not consume touch for $label", consumed)
                } finally { event.recycle() }
            }
        }
    }
    private fun shot(bounds: Rect): Bitmap {
        val screen = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        var crop: Bitmap? = null
        return try {
            crop = Bitmap.createBitmap(screen, bounds.left.toInt(), bounds.top.toInt(), bounds.width.toInt(), bounds.height.toInt())
            requireNotNull(crop.copy(Bitmap.Config.ARGB_8888, false))
        } finally { if (crop !== screen) crop?.recycle(); screen.recycle() }
    }
    private fun Bitmap.point(x: Float, y: Float) = getPixel((width * x).toInt(), (height * y).toInt())
    private fun near(actual: Int, red: Int, green: Int, blue: Int) =
        abs(android.graphics.Color.red(actual) - red) <= 5 && abs(android.graphics.Color.green(actual) - green) <= 5 &&
            abs(android.graphics.Color.blue(actual) - blue) <= 5

    @Test fun verticalProgressClampsFillAndPreservesTheDisplayedValue() = activity { scenario ->
        val value = mutableStateOf(100)
        val bounds = AtomicReference<Rect>()
        data class TrackColors(val filled: Int, val unfilled: Int)
        val palette = AtomicReference<TrackColors>()
        scenario.onActivity { target -> target.setContent {
            AirPlayTheme {
                val colors = MaterialTheme.colorScheme
                SideEffect { palette.set(TrackColors(colors.primary.toArgb(), colors.surfaceVariant.toArgb())) }
                Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                    VerticalProgressIndicator(value.value, Icons.Rounded.PlayArrow,
                        Modifier.width(64.dp).height(250.dp).onGloballyPositioned { bounds.set(it.boundsInWindow()) })
                }
            }
        } }
        await("Progress indicator missing") { bounds.get() != null && palette.get() != null && textVisible("100") }
        data class TrackPixels(
            val filled: Int,
            val unfilled: Int,
            val firstFilled: Int,
            val lastUnfilled: Int,
        )
        fun matches(pixel: Int, color: Int) = near(pixel, android.graphics.Color.red(color),
            android.graphics.Color.green(color), android.graphics.Color.blue(color))
        fun trackPixels(): TrackPixels {
            // Match the active theme, including a persisted light or automatic selection.
            val colors = palette.get()
            val bitmap = shot(bounds.get())
            return try {
                var filled = 0
                var unfilled = 0
                var firstFilled = bitmap.height
                var lastUnfilled = -1
                for (row in 0 until bitmap.height) {
                    val pixel = bitmap.getPixel(bitmap.width / 2, row)
                    when {
                        matches(pixel, colors.filled) -> {
                            if (filled == 0) firstFilled = row
                            filled++
                        }
                        matches(pixel, colors.unfilled) -> {
                            lastUnfilled = row
                            unfilled++
                        }
                    }
                }
                TrackPixels(filled, unfilled, firstFilled, lastUnfilled)
            } finally { bitmap.recycle() }
        }
        for ((input, fraction) in listOf(100 to 1f, 0 to 0f, 25 to .25f, 50 to .5f, 100 to 1f, -20 to 0f, 120 to 1f)) {
            instrumentation.runOnMainSync { value.value = input }
            await("Displayed progress did not update to $input") { textVisible(input.toString()) }
            var measured: TrackPixels? = null
            await({ "Progress fill did not match $input: $measured" }) {
                val pixels = trackPixels().also { measured = it }
                // A layout can still be settling between captures. Compare the
                // filled and unfilled parts of the same rendered frame.
                val track = pixels.filled + pixels.unfilled
                track > 30 && pixels.firstFilled > pixels.lastUnfilled &&
                    abs(pixels.filled - track * fraction) <= 3f
            }
        }
    }

    @Test fun gestureInformationUpdatesAndStaysCentered() = activity { scenario ->
        val info = mutableStateOf("Gesture contract alpha")
        val bounds = AtomicReference<Rect>()
        scenario.onActivity { target -> target.setContent {
            AirPlayTheme {
                Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                    GestureInfoText(info.value, Modifier.onGloballyPositioned { bounds.set(it.boundsInWindow()) })
                }
            }
        } }
        for (text in listOf("Gesture contract alpha", "Zoom 125%")) {
            instrumentation.runOnMainSync { info.value = text }
            await("Gesture information missing: $text") { bounds.get() != null && textVisible(text) }
            await("Gesture information was not centered") {
                val bitmap = shot(bounds.get())
                try {
                    var left = bitmap.width; var right = -1
                    for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) {
                        if (near(bitmap.getPixel(x, y), 255, 255, 255)) { left = minOf(left, x); right = maxOf(right, x) }
                    }
                    right > left && abs((left + right) / 2f - bitmap.width / 2f) < bitmap.width * .08f
                } finally { bitmap.recycle() }
            }
        }
        await("Old gesture information remained accessible") {
            texts()?.let { "Zoom 125%" in it && "Gesture contract alpha" !in it } == true
        }
    }

    @Test fun remoteSeekFeedbackShowsSignedOffsetsAndTheRunningTarget() = activity { scenario ->
        val visible = mutableStateOf(false)
        val offset = mutableStateOf(10_000L)
        val position = mutableStateOf(3_590_000L)
        val ready = "Remote seek test ready"
        val forward = "+" + context.getString(R.string.seconds_short, 10L)
        val backward = "-" + context.getString(R.string.seconds_short, 20L)
        val zero = "+" + context.getString(R.string.seconds_short, 0L)
        scenario.onActivity { target -> target.setContent {
            AirPlayTheme {
                Box(Modifier.fillMaxSize()) {
                    Text(ready, Modifier.align(Alignment.TopStart))
                    DpadSeekIndicator(visible.value, offset.value, position.value)
                }
            }
        } }
        await("Hidden indicator exposed the forward offset") { texts()?.let { ready in it && forward !in it } == true }
        scenario.onActivity { visible.value = true }
        await("Forward seek offset and target were not displayed") {
            texts()?.let { forward in it && formatVideoTime(3_590_000L) in it } == true
        }
        scenario.onActivity {
            offset.value = -20_000L
            position.value = 3_570_000L
        }
        await("Backward seek retained the old offset or target") {
            texts()?.let { backward in it && formatVideoTime(3_570_000L) in it && forward !in it } == true
        }
        scenario.onActivity {
            offset.value = 0L
            position.value = 3_600_000L
        }
        await("Zero offset and hour-long target were not displayed") {
            texts()?.let { zero in it && formatVideoTime(3_600_000L) in it && backward !in it } == true
        }
        scenario.onActivity { visible.value = false }
        await("Seek feedback remained accessible after closing") {
            texts()?.let { ready in it && zero !in it && formatVideoTime(3_600_000L) !in it } == true
        }
    }

    @Test fun playerButtonActivatesOnceByTouchRemoteAndAccessibility() = activity { scenario ->
        val label = "Playback command"
        val focus = FocusRequester()
        val focused = AtomicBoolean()
        val presses = AtomicInteger()
        scenario.onActivity { target -> target.setContent {
            AirPlayTheme {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    PlayerButton(
                        modifier = Modifier.width(180.dp).focusRequester(focus).onFocusChanged { focused.set(it.isFocused) },
                        onClick = { presses.incrementAndGet() },
                    ) { Text(label) }
                }
            }
        } }
        activateControl(label)
        await("Accessibility click did not activate the button") { presses.get() == 1 }
        tapPlayerControl(scenario, label)
        await("Touch did not activate the button exactly once") { presses.get() == 2 }
        scenario.onActivity { focus.requestFocus() }
        await("Remote button did not receive keyboard focus") { focused.get() }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        await("Remote OK did not activate the button exactly once") { presses.get() == 3 }
        instrumentation.waitForIdleSync()
        assertEquals(3, presses.get())
    }

    @Suppress("DEPRECATION")
    @Test fun playerToolbarShowsCopyAndDownloadOnlyWhenAvailable() = activity { scenario ->
        val url = mutableStateOf<String?>(null)
        val showDownload = mutableStateOf(false)
        val progress = mutableStateOf<Int?>(null)
        val copied = AtomicReference<AnnotatedString>()
        val download = AtomicInteger()
        val back = AtomicInteger()
        val speed = AtomicInteger()
        val subtitles = AtomicInteger()
        val clipboard = object : ClipboardManager {
            override fun getText() = copied.get()
            override fun setText(annotatedString: AnnotatedString) { copied.set(annotatedString) }
        }
        val title = "Playback toolbar"
        val copyLabel = context.getString(R.string.cd_copy_url)
        val downloadLabel = context.getString(R.string.cd_download)
        val cancelLabel = context.getString(R.string.cd_cancel_download)
        fun hasControl(label: String) = withNode({ controlLabel(it, label) }) { true } == true
        fun hasProgress() = withNode({ it.className == "android.widget.ProgressBar" }) { true } == true
        scenario.onActivity { target -> target.setContent {
            AirPlayTheme {
                CompositionLocalProvider(LocalClipboardManager provides clipboard) {
                    VideoControlsTop(title, url.value, progress.value, showDownload.value,
                        onBackClick = { back.incrementAndGet() }, onSpeedClick = { speed.incrementAndGet() },
                        onDownloadClick = { download.incrementAndGet() }, onSubtitlesClick = { subtitles.incrementAndGet() },
                        modifier = Modifier.fillMaxSize())
                }
            }
        } }
        await("Toolbar exposed unavailable actions") {
            textVisible(title) && !hasControl(copyLabel) && !hasControl(downloadLabel) && !hasControl(cancelLabel)
        }
        activateControl(context.getString(R.string.cd_back))
        activateControl(context.getString(R.string.select_playback_speed))
        activateControl("CC")
        assertEquals(listOf(1, 1, 1), listOf(back.get(), speed.get(), subtitles.get()))

        val mediaUrl = "https://example.invalid/movie.m3u8"
        scenario.onActivity {
            url.value = mediaUrl
            showDownload.value = true
        }
        activateControl(copyLabel)
        activateControl(downloadLabel)
        assertEquals(mediaUrl, copied.get()?.text)
        assertEquals(1, download.get())
        instrumentation.runOnMainSync { progress.value = -1 }
        await("Indeterminate download progress was not shown") {
            hasProgress() && !hasControl(downloadLabel) && hasControl(cancelLabel)
        }
        activateControl(cancelLabel)
        assertEquals("Indeterminate export could not be cancelled through the toolbar", 2, download.get())
        instrumentation.runOnMainSync { progress.value = 60 }
        await("Determinate download progress was not shown") {
            hasControl(cancelLabel) && !hasControl(downloadLabel) &&
                withNode({ it.className == "android.widget.ProgressBar" }) { node ->
                    android.os.Build.VERSION.SDK_INT == 22 || node.rangeInfo?.current == 0.6f
                } == true
        }
        activateControl(cancelLabel)
        assertEquals("Determinate export could not be cancelled through the toolbar", 3, download.get())
        instrumentation.runOnMainSync { progress.value = null }
        await("Completed cancel did not restore the idle download action") {
            hasControl(downloadLabel) && !hasControl(cancelLabel) && !hasProgress()
        }
        activateControl(downloadLabel)
        assertEquals("The restored download action could not be activated", 4, download.get())
        instrumentation.runOnMainSync { showDownload.value = false }
        await("Hidden download still exposed progress") {
            hasControl(copyLabel) && !hasProgress() && !hasControl(cancelLabel) && !hasControl(downloadLabel)
        }
    }

    @Test fun speedSelectorAppliesPresetsAndDismissesInBothOrientations() = activity { scenario ->
        val visible = mutableStateOf(true)
        val speed = mutableStateOf(1f)
        val portrait = mutableStateOf(false)
        val changes = java.util.concurrent.CopyOnWriteArrayList<Float>()
        val dismissals = AtomicInteger()
        val ready = "Speed selector test ready"
        val title = context.getString(R.string.select_playback_speed)
        scenario.onActivity { target -> target.setContent {
            AirPlayTheme {
                val configuration = Configuration(LocalConfiguration.current).apply {
                    orientation = if (portrait.value) Configuration.ORIENTATION_PORTRAIT
                        else Configuration.ORIENTATION_LANDSCAPE
                }
                CompositionLocalProvider(LocalConfiguration provides configuration) {
                    Box(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
                        Text(ready, Modifier.align(Alignment.TopStart))
                        PlaybackSpeedSelector(
                            show = visible.value, speed = speed.value, skipSilence = false,
                            onSpeedChange = { value -> speed.value = value; changes += value },
                            onSkipSilenceChange = {},
                            onDismiss = { dismissals.incrementAndGet(); visible.value = false }
                        )
                    }
                }
            }
        } }
        await("Landscape speed selector did not open") { textVisible(title) }
        activateControl("2.5")
        await("Playback preset did not reach the player") { changes.toList() == listOf(2.5f) }
        activateControl(context.getString(R.string.cd_reset_speed))
        await("Reset did not restore normal speed") { changes.toList() == listOf(2.5f, 1f) }
        val slider: (AccessibilityNodeInfo) -> Boolean = { it.className == "android.widget.SeekBar" }
        tapPlayerNode(scenario, "playback speed slider", horizontalFraction = 0.99f, matches = slider)
        await("Touch at the end of the slider did not select maximum speed") {
            changes.lastOrNull()?.let { kotlin.math.abs(it - 4f) < 0.001f } == true
        }
        fun activateSpeedStep(increase: Boolean, currentSpeed: Float, expectedSpeed: Float) {
            val changesBeforeTap = changes.size
            val button = if (increase) "increase-playback-speed" else "decrease-playback-speed"
            await("The selector did not render $currentSpeed before activating $button") {
                withNode({ it.viewIdResourceName == "current-playback-speed" }) { node ->
                    node.text?.toString() == currentSpeed.toString()
                } == true
            }
            await("Could not activate $button") {
                withNode({ it.viewIdResourceName == button && it.isVisibleToUser && it.isClickable }) { node ->
                    node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                } == true
            }
            await("The speed step did not select $expectedSpeed") {
                changes.size > changesBeforeTap &&
                    changes.lastOrNull()?.let { kotlin.math.abs(it - expectedSpeed) < 0.001f } == true
            }
        }
        activateSpeedStep(increase = true, currentSpeed = 4f, expectedSpeed = 4f)
        activateControl("0.2")
        await("Minimum speed preset did not reach the player") {
            changes.lastOrNull() == 0.2f
        }
        activateSpeedStep(increase = false, currentSpeed = 0.2f, expectedSpeed = 0.2f)
        activateSpeedStep(increase = true, currentSpeed = 0.2f, expectedSpeed = 0.3f)
        activateSpeedStep(increase = false, currentSpeed = 0.3f, expectedSpeed = 0.2f)
        val speedsBeforeDismiss = changes.toList()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        await("Back did not reach the landscape selector") { dismissals.get() > 0 }
        await("The landscape selector remained visible after Back") {
            texts()?.let { ready in it && title !in it } == true
        }
        assertEquals("Back must dismiss the landscape selector once", 1, dismissals.get())

        scenario.onActivity { portrait.value = true; visible.value = true }
        await("Portrait speed selector did not open") { textVisible(title) }
        tapPlayerControl(scenario, ready)
        await("Touch outside did not dismiss the portrait selector exactly once") {
            dismissals.get() == 2 && texts()?.let { ready in it && title !in it } == true
        }
        assertEquals(speedsBeforeDismiss, changes.toList())
    }

    @Test fun repeatedBackDispatchBeforeRecompositionClosesTheSpeedSelectorOnce() = activity { scenario ->
        val dismissals = AtomicInteger()
        val visible = mutableStateOf(true)
        val title = context.getString(R.string.select_playback_speed)
        scenario.onActivity { activity ->
            activity.setContent {
                AirPlayTheme {
                    Box(Modifier.fillMaxSize()) {
                        Text("Player ready")
                        PlaybackSpeedSelector(visible.value, 1f, false, {}, {}, onDismiss = {
                            dismissals.incrementAndGet()
                            visible.value = false
                        })
                    }
                }
            }
        }
        await("Speed selector did not open") { textVisible(title) }
        scenario.onActivity { activity ->
            repeat(2) { activity.onBackPressedDispatcher.onBackPressed() }
            assertEquals("Both dispatches reached the same opening of the selector", 1, dismissals.get())
        }
        await("The selector remained visible after both Back callbacks") {
            texts()?.let { "Player ready" in it && title !in it } == true
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun audioProgressUpdatesThePlayerOnlyWhenThereIsSeekableMedia() = activity { scenario ->
        lateinit var player: ExoPlayer
        val slider: (AccessibilityNodeInfo) -> Boolean = { it.className == "android.widget.SeekBar" }
        scenario.onActivity { target ->
            player = ExoPlayer.Builder(target).build()
            target.setContent {
                AirPlayTheme {
                    Column {
                        AudioPositionText(player)
                        AudioProgressSlider(player)
                        AudioDurationText(player)
                    }
                }
            }
        }
        try {
            await("Audio progress was enabled without a known duration") {
                textVisible("--:--") && withNode(slider) { !it.isEnabled } == true
            }
            scenario.onActivity {
                player.setMediaSource(SilenceMediaSource.Factory().setDurationUs(120_000_000L).createMediaSource())
                player.prepare()
            }
            await("Audio progress did not enable for seekable media") {
                textVisible("02:00") && withNode(slider) { it.isEnabled } == true
            }
            tapPlayerNode(scenario, "audio progress slider", matches = slider)
            await("The selected audio position was not rendered") {
                texts()?.any { text -> text == "01:00" || text == "00:59" } == true
            }
            scenario.onActivity {
                assertTrue(player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
                assertTrue("Unexpected position ${player.currentPosition}",
                    player.currentPosition in 59_000L..61_000L)
            }
            // Clear the real timeline between the physical DOWN and UP,
            // before the next frame is able to recompose the disabled slider.
            // Do not inject another enabled click or recreate the composition.
            var clearedPosition = -1L
            tapPlayerNode(scenario, "audio gesture interrupted by media removal",
                horizontalFraction = 0.9f, beforeRelease = {
                    player.clearMediaItems()
                    assertEquals(0, player.mediaItemCount)
                    assertFalse(player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
                    clearedPosition = player.currentPosition
                }, matches = slider)
            await("Removing the playlist did not disable the actual progress control") {
                textVisible("--:--") && withNode(slider) { !it.isEnabled } == true
            }
            tapPlayerNode(scenario, "disabled audio progress slider", horizontalFraction = 0.75f,
                requireConsumed = false, matches = slider)
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                assertEquals("An unavailable seek changed the empty player's position",
                    clearedPosition, player.currentPosition)
                player.setMediaSource(SilenceMediaSource.Factory().setDurationUs(40_000_000L).createMediaSource())
                player.prepare()
            }
            await("The replacement duration did not restore the same seek control") {
                textVisible("00:40") && textVisible("00:00") && withNode(slider) { it.isEnabled } == true
            }
            tapPlayerNode(scenario, "replacement audio progress slider", matches = slider)
            await("The replacement slider used the previous media's duration") {
                textVisible("00:20") || textVisible("00:19")
            }
            scenario.onActivity {
                assertEquals(40_000L, player.duration)
                assertTrue("Unexpected replacement position ${player.currentPosition}",
                    player.currentPosition in 19_000L..21_000L)
            }
        } finally {
            scenario.onActivity {
                it.setContent { }
                player.release()
            }
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun audioMiniPlayerControlsNavigateTheRealPlaylistWithoutOpeningTheRow() = activity { scenario ->
        lateinit var player: ExoPlayer
        val openings = AtomicInteger()
        val title = "Playlist controls"
        val previous = context.getString(R.string.media_previous)
        val next = context.getString(R.string.media_next)
        val playPause = context.getString(R.string.cd_play_pause)
        fun playerMatches(predicate: (ExoPlayer) -> Boolean): Boolean {
            var matched = false
            scenario.onActivity { matched = predicate(player) }
            return matched
        }
        fun exposed(label: String) = withNode({ controlLabel(it, label) }) { true } == true

        scenario.onActivity { target ->
            player = ExoPlayer.Builder(target).build()
            player.setMediaSources(List(3) {
                SilenceMediaSource.Factory().setDurationUs(120_000_000L).createMediaSource()
            })
            player.seekTo(1, 0)
            player.prepare()
            target.setContent {
                AirPlayTheme { AudioMiniRow(player, title) { openings.incrementAndGet() } }
            }
        }
        try {
            await("The middle playlist item and its controls were not ready") {
                textVisible(title) && exposed(previous) && exposed(next) && exposed(playPause) &&
                    playerMatches {
                        it.playbackState == Player.STATE_READY && it.currentMediaItemIndex == 1 &&
                            it.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS) &&
                            it.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT) &&
                            it.isCommandAvailable(Player.COMMAND_PLAY_PAUSE)
                    }
            }
            activateControl(next)
            await("Next did not select the third real media item") {
                playerMatches { it.currentMediaItemIndex == 2 && it.playbackState == Player.STATE_READY }
            }
            activateControl(previous)
            await("Previous did not restore the second media item") {
                playerMatches { it.currentMediaItemIndex == 1 && it.playbackState == Player.STATE_READY }
            }
            activateControl(playPause)
            await("Play did not start the real player") {
                playerMatches { it.playWhenReady && it.isPlaying }
            }
            instrumentation.waitForIdleSync()
            activateControl(playPause)
            await("Pause did not stop playback") {
                playerMatches { !it.playWhenReady && !it.isPlaying }
            }
            assertEquals("Nested transport controls opened the row", 0, openings.get())

            activateControl(title)
            await("The mini player row itself did not open") { openings.get() == 1 }
            scenario.onActivity { player.clearMediaItems() }
            await("Real playlist commands did not reset after removing the items") {
                playerMatches {
                    it.mediaItemCount == 0 &&
                        !it.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT) &&
                        !it.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS)
                }
            }
            // The merged label may be on the icon while the actual disabled
            // semantics live on its owning IconButton. Do not infer disabled
            // from a missing node or from a non-clickable leaf alone.
            fun disabledTransport(label: String) = withNode({ controlLabel(it, label) }) { leaf ->
                var owner = AccessibilityNodeInfo.obtain(leaf)
                try {
                    while (true) {
                        if (!owner.isEnabled) return@withNode true
                        if (owner.className == "android.widget.Button" || owner.isClickable) return@withNode false
                        val parent = owner.parent ?: return@withNode false
                        owner.recycle()
                        owner = parent
                    }
                    @Suppress("UNREACHABLE_CODE")
                    false
                } finally { owner.recycle() }
            } == true
            await("Previous and Next did not render disabled after the playlist was removed") {
                disabledTransport(next) && disabledTransport(previous)
            }
            assertEquals("Removing the media opened the row", 1, openings.get())
        } finally {
            scenario.onActivity {
                it.setContent { }
                player.release()
            }
        }
    }

    @Test fun playbackBottomControlsToggleTimeAndExposePictureInPictureWhenSupported() = activity { scenario ->
        val pictureInPicture = mutableStateOf(false)
        val rotate = AtomicInteger()
        val lock = AtomicInteger()
        val scale = AtomicInteger()
        val picture = AtomicInteger()
        val elapsed = formatVideoTime(20_000L)
        val remaining = "-" + formatVideoTime(100_000L)
        val duration = formatVideoTime(120_000L)
        val pipLabel = context.getString(R.string.cd_pip)
        fun hasControl(label: String) = withNode({ controlLabel(it, label) }) { true } == true
        scenario.onActivity { target -> target.setContent {
            AirPlayTheme {
                VideoControlsBottom(
                    positionMs = 20_000, durationMs = 120_000, contentScale = VideoContentScale.CROP,
                    isPipSupported = pictureInPicture.value,
                    onRotateClick = { rotate.incrementAndGet() },
                    onLockClick = { lock.incrementAndGet() },
                    onContentScaleClick = { scale.incrementAndGet() },
                    onPipClick = { picture.incrementAndGet() },
                    onSeek = {}, onSeekEnd = {},
                )
            }
        } }
        await("Elapsed time and duration were not rendered") { hasControl(elapsed) && hasControl(duration) }
        assertFalse("PiP action appeared on a device without support", hasControl(pipLabel))
        activateControl(elapsed)
        await("Remaining time was not rendered") { hasControl(remaining) && !hasControl(elapsed) && hasControl(duration) }
        activateControl(remaining)
        await("Elapsed time was not restored") { hasControl(elapsed) && !hasControl(remaining) }

        activateControl(context.getString(R.string.cd_rotate))
        activateControl(context.getString(R.string.cd_lock_controls))
        activateControl(context.getString(R.string.scale_crop))
        assertEquals(listOf(1, 1, 1), listOf(rotate.get(), lock.get(), scale.get()))
        scenario.onActivity { pictureInPicture.value = true }
        activateControl(pipLabel)
        assertEquals(1, picture.get())
    }

    @Test fun playbackSeekBarSupportsRemoteAndTouchInAnRtlLayout() = activity { scenario ->
        val label = "Playback position"
        val duration = mutableStateOf(0L)
        val position = mutableStateOf(0L)
        val focused = AtomicBoolean()
        val completed = AtomicInteger()
        val requester = FocusRequester()
        scenario.onActivity { target -> target.setContent {
            AirPlayTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    VideoControlsBottom(
                        positionMs = position.value, durationMs = duration.value,
                        contentScale = VideoContentScale.BEST_FIT, isPipSupported = false,
                        onRotateClick = {}, onLockClick = {}, onContentScaleClick = {}, onPipClick = {},
                        onSeek = { position.value = it },
                        onSeekEnd = { completed.incrementAndGet() },
                        seekBarModifier = Modifier.focusRequester(requester)
                            .onFocusChanged { focused.set(it.isFocused) }
                            .semantics { contentDescription = label },
                    )
                }
            }
        } }
        await("The seek bar was missing before the duration was known") {
            withNode({ controlLabel(it, label) }) { true } == true
        }
        assertEquals(0, completed.get())
        scenario.onActivity {
            duration.value = 120_000
            position.value = 30_000
            requester.requestFocus()
        }
        await("Seek bar did not receive remote focus") { focused.get() }
        fun press(direction: Int) {
            scenario.onActivity { activity ->
                activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, direction))
                activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, direction))
            }
        }
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        var advanced = 0L
        await("Right did not advance playback in the RTL layout") {
            instrumentation.runOnMainSync { advanced = position.value }
            advanced in 30_001L..120_000L && completed.get() == 1
        }
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        await("Left did not rewind playback in the RTL layout") {
            var rewound = 0L
            instrumentation.runOnMainSync { rewound = position.value }
            rewound in 0L until advanced && completed.get() == 2
        }
        tapPlayerNode(scenario, label, horizontalFraction = 0.75f) { controlLabel(it, label) }
        await("Touch did not seek to the right-hand quarter of the duration") {
            var touched = 0L
            instrumentation.runOnMainSync { touched = position.value }
            touched in 87_000L..93_000L && completed.get() == 3
        }
    }

    private class TestApplication(base: Context) : Application() { init { attachBaseContext(base) } }
    @Suppress("UNCHECKED_CAST")
    private fun playbackState(model: MainViewModel) {
        (MainViewModel::class.java.getDeclaredField("_videoDurationMs").apply { isAccessible = true }.get(model) as MutableStateFlow<Long>).value = 100_000L
        (MainViewModel::class.java.getDeclaredField("_videoPlaybackActive").apply { isAccessible = true }.get(model) as MutableStateFlow<Boolean>).value = true
    }
    private fun tapState(create: (MainViewModel, CoroutineScope) -> TapGestureState): TapGestureState {
        val name = "gesture-indicator-${System.nanoTime()}"
        val directory = File(context.cacheDir, name).apply { mkdirs() }; files = directory; preferences = name
        val isolated = object : ContextWrapper(context) {
            override fun getFilesDir() = directory
            override fun getCacheDir() = directory
            override fun getSharedPreferences(key: String, mode: Int) = super.getSharedPreferences(name, mode)
        }
        lateinit var tap: TapGestureState
        instrumentation.runOnMainSync {
            val model = MainViewModel(TestApplication(isolated))
            store = ViewModelStore().also { it.put("indicator", model) }
            playbackState(model)
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            tap = create(model, requireNotNull(scope))
        }
        return tap
    }

    @Test fun constrainedDoubleTapIndicatorLeavesDefaultGestureInfoVisibleAfterExpiry() = activity { scenario ->
        val expire = CompletableDeferred<Unit>()
        val tap = tapState { model, owner -> TapGestureState(model, owner) { expire.await() } }
        val host = AtomicReference<Rect>()
        val indicator = AtomicReference<Rect>()
        val info = "Zoom 125%"
        lateinit var seconds: String
        scenario.onActivity { target ->
            seconds = target.getString(R.string.gesture_seek_seconds, TapGestureState.SEEK_INCREMENT_MS / 1000)
            target.setContent {
                AirPlayTheme {
                    Box(Modifier.fillMaxSize().background(Color.Black).onGloballyPositioned {
                        host.set(it.boundsInWindow())
                    }, contentAlignment = Alignment.Center) {
                        DoubleTapIndicator(tap, Modifier.fillMaxWidth(.6f).onGloballyPositioned {
                            indicator.set(it.boundsInWindow())
                        })
                        Box(Modifier.align(Alignment.TopCenter)) { GestureInfoText(info) }
                    }
                }
            }
        }
        await("Idle surface did not expose only the zoom label") {
            host.get() != null && texts()?.let { info in it && seconds !in it } == true
        }
        assertNull("An inactive seek occupied part of the surface", indicator.get())
        instrumentation.runOnMainSync {
            tap.handleDoubleTap(Offset(900f, 100f), IntSize(1000, 1000))
        }
        await("The constrained seek and zoom labels were not both visible") {
            indicator.get() != null && texts()?.let { info in it && seconds in it } == true
        }
        val parent = requireNotNull(host.get())
        val child = requireNotNull(indicator.get())
        assertEquals(parent.width * .6f, child.width, 1f)
        assertEquals(parent.height, child.height, 1f)
        assertEquals(parent.center.x, child.center.x, 1f)
        expire.complete(Unit)
        await("Expiring the seek did not leave the independent zoom label intact") {
            texts()?.let { info in it && seconds !in it } == true
        }
    }

    @Test fun doubleTapPaintsOnlyItsDirectionAndDisappearsAfterTimeout() = activity { scenario ->
        val tap = tapState { model, owner -> TapGestureState(model, owner) }
        val bounds = AtomicReference<Rect>()
        scenario.onActivity { target -> target.setContent {
            AirPlayTheme {
                Box(Modifier.fillMaxSize().background(Color.Black).onGloballyPositioned { bounds.set(it.boundsInWindow()) }) {
                    DoubleTapIndicator(tap)
                }
            }
        } }
        await("Indicator surface missing") { bounds.get() != null }
        fun pixels(predicate: (Bitmap) -> Boolean): Boolean {
            val bitmap = shot(bounds.get())
            return try { predicate(bitmap) } finally { bitmap.recycle() }
        }
        await("Inactive double-tap indicator was visible") { pixels { near(it.point(.1f, .2f), 0, 0, 0) && near(it.point(.9f, .2f), 0, 0, 0) } }
        for (forward in listOf(true, false)) {
            await("Double-tap indicator did not paint its direction: $forward") {
                instrumentation.runOnMainSync {
                    if (tap.seekMillis == 0L || (tap.seekMillis > 0) != forward) {
                        tap.handleDoubleTap(Offset(if (forward) 900f else 100f, 100f), IntSize(1000, 1000))
                    }
                }
                pixels {
                    val selected = it.point(if (forward) .9f else .1f, .2f)
                    val unselected = it.point(if (forward) .1f else .9f, .2f)
                    android.graphics.Color.red(selected) in 40..110 && near(unselected, 0, 0, 0) && near(it.point(.5f, .2f), 0, 0, 0)
                }
            }
        }
        await("Seek accumulator did not expire") {
            var expired = false; instrumentation.runOnMainSync { expired = tap.seekMillis == 0L }; expired
        }
        await("Expired double-tap indicator remained painted") { pixels { near(it.point(.1f, .2f), 0, 0, 0) && near(it.point(.9f, .2f), 0, 0, 0) } }
    }
}
