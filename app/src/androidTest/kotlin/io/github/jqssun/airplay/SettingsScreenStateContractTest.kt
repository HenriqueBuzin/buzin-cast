package io.github.jqssun.airplay

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.KeyEvent
import android.view.Window
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.buzincast.core.AsyncLogStore
import io.github.jqssun.airplay.ui.SettingsScreen
import io.github.jqssun.airplay.ui.theme.AirPlayTheme
import io.github.jqssun.airplay.viewmodel.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlin.math.roundToInt

/** Real touch settings, persisted through an isolated unbound MainViewModel. */
@RunWith(AndroidJUnit4::class)
class SettingsScreenStateContractTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private lateinit var isolated: Context
    private lateinit var prefs: SharedPreferences
    private lateinit var root: File
    private lateinit var preferenceName: String
    private lateinit var model: MainViewModel
    private lateinit var store: ViewModelStore
    private lateinit var logs: AsyncLogStore
    private lateinit var scrollState: ScrollState
    // Access exclusively on the host activity's main thread. Layout
    // coordinates follow actual Compose placement, including scroll changes.
    private val audioSliderLayouts = mutableMapOf<Float, LayoutCoordinates>()
    private var activity: DebugTvPreviewActivity? = null
    private var previousAccessibilityFlags: Int? = null
    private class TestApplication(base: Context) : Application() { init { attachBaseContext(base) } }

    @Before fun setup() {
        previousAccessibilityFlags = instrumentation.uiAutomation.enableContractWindowInspection()
        preferenceName = "settings-contract-${System.nanoTime()}"
        root = File(context.cacheDir, preferenceName).apply { check(mkdirs()) }
        val config = Configuration(context.resources.configuration).apply {
            setLocale(Locale.US)
            uiMode = (uiMode and Configuration.UI_MODE_TYPE_MASK.inv()) or Configuration.UI_MODE_TYPE_NORMAL
        }
        isolated = object : ContextWrapper(context.createConfigurationContext(config)) {
            override fun getFilesDir() = root
            override fun getCacheDir() = root
            override fun getSharedPreferences(name: String, mode: Int) = context.getSharedPreferences(preferenceName, mode)
        }
        prefs = isolated.getSharedPreferences(Prefs.NAME, Context.MODE_PRIVATE)
        instrumentation.runOnMainSync {
            model = MainViewModel(TestApplication(isolated))
            store = ViewModelStore().also { it.put("settings", model) }
            logs = MainViewModel::class.java.getDeclaredField("logStore").apply { isAccessible = true }.get(model) as AsyncLogStore
        }
    }

    @After fun cleanup() {
        previousAccessibilityFlags?.let { instrumentation.uiAutomation.restoreContractWindowInspection(it) }
        if (::logs.isInitialized) assertTrue(logs.flush())
        if (::store.isInitialized) instrumentation.runOnMainSync { store.clear() }
        if (::logs.isInitialized) assertTrue("Settings log worker survived clearing", logs.awaitClosed())
        if (::prefs.isInitialized) assertTrue(prefs.edit().clear().commit())
        if (::root.isInitialized) {
            check(root.canonicalPath.startsWith(context.cacheDir.canonicalPath + File.separator))
            assertTrue(root.deleteRecursively())
        }
        if (runCatching { Class.forName("org.jacoco.agent.rt.RT") }.isSuccess) DebugCoverage.dump(context)
    }

    private fun label(id: Int) = isolated.getString(id)
    private fun await(message: String, timeoutMs: Long = 15_000, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            Thread.sleep(30)
        }
        val viewport = if (::scrollState.isInitialized)
            "${scrollState.value}/${scrollState.maxValue} (height=${scrollState.viewportSize})" else "not measured"
        fail("$message; scroll=$viewport; nodes=${texts()}; ${instrumentation.uiAutomation.failureWindowEvidence()}")
    }

    @Suppress("DEPRECATION")
    private fun <T> tree(block: (AccessibilityNodeInfo) -> T): T? {
        val root = instrumentation.uiAutomation.foregroundContractRoot(context.packageName) ?: return null
        try { return block(root) } finally { root.recycle() }
    }
    private data class SettingsViewport(val bounds: Rect, val imeVisible: Boolean)

    private fun settingsViewport(): SettingsViewport? {
        val bounds = tree { root -> Rect().also(root::getBoundsInScreen) } ?: return null
        if (bounds.isEmpty) return null
        var imeVisible = false
        instrumentation.runOnMainSync {
            val decor = requireNotNull(activity).window.decorView
            imeVisible = ViewCompat.getRootWindowInsets(decor)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        }
        return SettingsViewport(bounds, imeVisible)
    }

    private fun matches(node: AccessibilityNodeInfo, value: String): Boolean =
        node.text?.toString()?.lines()?.contains(value) == true || node.contentDescription?.toString() == value ||
            (Build.VERSION.SDK_INT >= 26 && node.hintText?.toString() == value)

    // On Android 9 a freshly queried root can retain descendants from the
    // preceding scroll position (even when ScrollState is back at zero).
    private fun readCurrent(node: AccessibilityNodeInfo): Boolean =
        Build.VERSION.SDK_INT != 28 || node.refresh()

    @Suppress("DEPRECATION")
    private fun find(root: AccessibilityNodeInfo, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (!readCurrent(root)) return null
        if (predicate(root)) return AccessibilityNodeInfo.obtain(root)
        repeat(root.childCount) { index -> root.getChild(index)?.let { child ->
            try { find(child, predicate)?.let { return it } } finally { child.recycle() }
        } }
        return null
    }

    @Suppress("DEPRECATION")
    private fun texts(): List<String>? = tree { root ->
        val result = mutableListOf<String>()
        fun visit(node: AccessibilityNodeInfo) {
            if (!readCurrent(node)) return
            if (node.isVisibleToUser) {
                val range = node.rangeInfo?.let { " range=${it.current}/${it.min}..${it.max}" }.orEmpty()
                val focused = if (node.isFocused) " focused" else ""
                result += "${node.className}:${node.text}:${node.contentDescription}$range$focused"
            }
            repeat(node.childCount) { i -> node.getChild(i)?.let { try { visit(it) } finally { it.recycle() } } }
        }
        visit(root)
        result.take(100)
    }

    @Suppress("DEPRECATION")
    private fun settingNode(root: AccessibilityNodeInfo, value: String, within: String?): AccessibilityNodeInfo? {
        if (within == null) return find(root) { it.isVisibleToUser && matches(it, value) }
        var row = find(root) { matches(it, within) } ?: return null
        try {
            while (!row.isScrollable) {
                find(row) { it.isVisibleToUser && matches(it, value) }?.let { return it }
                val parent = row.parent ?: return null
                row.recycle()
                row = parent
            }
            return null
        } finally { row.recycle() }
    }

    @Suppress("DEPRECATION")
    private fun reveal(value: String, within: String? = null) {
        var direction = 1
        // This searches a multi-viewport settings list, not a time-critical
        // UI response. Under the shared API32 runner, a half-page scroll and
        // complete accessibility refresh can take seconds; allow a bounded
        // full traversal while still requiring the exact rendered setting.
        await("Setting not reachable: ${within?.let { "$it / " }.orEmpty()}$value", timeoutMs = 30_000) {
            val visible = tree { root ->
                settingNode(root, value, within)?.let { it.recycle(); true } == true
            } == true
            if (visible) return@await true
            // The preference can persist before its new text has been composed.
            // Keep looking until the accessibility tree reflects the settled row.
            direction = scrollForSetting(direction)
            false
        }
    }

    private fun scrollForSetting(direction: Int): Int = try {
        val started = SystemClock.elapsedRealtime()
        var previous = 0
        var requested = 0
        val nextDirection = runBlocking(Dispatchers.Main) {
            val position = scrollState.value
            // Leave an overlapping quarter-page so a row at the edge of one
            // accessibility snapshot is fully visible in the next one.
            val step = (scrollState.viewportSize * 3 / 4).coerceAtLeast(1)
            val next = (position + direction * step).coerceIn(0, scrollState.maxValue)
            previous = position
            requested = next
            if (next == position) -direction else {
                scrollState.scrollTo(next)
                direction
            }
        }
        instrumentation.waitForIdleSync()
        Log.i("SettingsScroll", "from=$previous requested=$requested settled=${scrollState.value}/${scrollState.maxValue} " +
            "elapsedMs=${SystemClock.elapsedRealtime() - started} nextDirection=$nextDirection")
        nextDirection
    } catch (_: kotlinx.coroutines.CancellationException) {
        // TV focus/IME may interrupt a scroll mutation. The caller must still
        // find the exact rendered row within its existing bounded deadline.
        direction
    }

    @Suppress("DEPRECATION")
    private fun checked(value: String): Boolean? = tree { root ->
        var node = find(root) { it.isVisibleToUser && matches(it, value) } ?: return@tree null
        try {
            repeat(8) {
                if (!readCurrent(node)) return@tree null
                if (node.isCheckable) return@tree node.isChecked
                val parent = node.parent ?: return@tree null
                node.recycle(); node = parent
            }
            null
        } finally { node.recycle() }
    }

    private fun switch(id: Int, pref: BoolPref, wanted: Boolean) {
        val value = label(id)
        reveal(value)
        await("Switch state was not rendered: $value") { checked(value) == pref.read(prefs) }
        if (pref.read(prefs) != wanted) click(value)
        await("Switch did not persist and render: $value=$wanted") { pref.read(prefs) == wanted && checked(value) == wanted }
    }

    @Suppress("DEPRECATION")
    private fun <T> withSlider(maximum: Float, displayedValue: String, action: (AccessibilityNodeInfo) -> T): T? = tree { root ->
        val byRange = find(root) { it.isVisibleToUser && it.rangeInfo?.max == maximum }
        if (byRange != null) {
            try { return@tree action(byRange) } finally { byRange.recycle() }
        }
        // API22 reports this Compose SeekBar with a zero-width accessibility range.
        // Locate the actual widget beside its rendered value in that case.
        if (Build.VERSION.SDK_INT != 22) return@tree null
        var row = find(root) { it.isVisibleToUser && matches(it, displayedValue) } ?: return@tree null
        try {
            while (row.className != "android.widget.ScrollView") {
                val slider = find(row) {
                    it.isVisibleToUser && it.className == "android.widget.SeekBar" &&
                        it.rangeInfo?.let { range -> range.min == range.max } == true
                }
                if (slider != null) {
                    try { return@tree action(slider) } finally { slider.recycle() }
                }
                val parent = row.parent ?: break
                row.recycle()
                row = parent
            }
            null
        } finally { row.recycle() }
    }

    private fun sliderShows(maximum: Float, expected: Int, displayedValue: String): Boolean =
        withSlider(maximum, displayedValue) { node ->
            val range = node.rangeInfo
            range?.current == expected.toFloat() ||
                (Build.VERSION.SDK_INT == 22 && range != null && range.min == range.max)
        } == true

    private fun adjustSlider(maximum: Float, displayedValue: String, key: Int) {
        await("Slider was not focusable: max=$maximum") {
            withSlider(maximum, displayedValue) { it.isFocused || it.performAction(AccessibilityNodeInfo.ACTION_FOCUS) } == true
        }
        await("Slider did not receive keyboard focus: max=$maximum") {
            withSlider(maximum, displayedValue) { it.isFocused } == true
        }
        instrumentation.sendKeyDownUpSync(key)
    }

    private fun dragSliderToMidpoint(
        maximum: Float, initialLabel: String, midpoint: Int, midpointLabel: String,
        stillInitial: () -> Boolean,
    ) {
        reveal(initialLabel)
        var direction = 1
        await("Slider $initialLabel did not become fully visible", timeoutMs = 30_000) {
            var placed = false
            instrumentation.runOnMainSync {
                val layout = audioSliderLayouts[maximum]?.takeIf { it.isAttached }
                if (layout != null) {
                    val bounds = layout.boundsInWindow()
                    val decor = requireNotNull(activity).window.decorView
                    // A virtual accessibility node can expose clipped/stale
                    // bounds on older images. Confirm the *actual* slider
                    // layout has its entire gesture area in this window.
                    placed = layout.size.width > 0 && layout.size.height > 0 &&
                        bounds.width >= layout.size.width - 1f &&
                        bounds.height >= layout.size.height - 1f &&
                        bounds.top >= 0f && bounds.bottom <= decor.height
                }
            }
            val reachable = withSlider(maximum, initialLabel) { true } == true
            if (placed && reachable) true else {
                direction = scrollForSetting(direction)
                false
            }
        }
        // A complete slider near the viewport edge is not necessarily an
        // actionable hit target on older TV images. The adaptive drag passed
        // at y=528, while the delay drag was consumed without a draft at
        // y=928. Bring the placed control into the middle of the actual
        // settings viewport without changing its value or simulating a commit.
        runBlocking(Dispatchers.Main) {
            val layout = requireNotNull(audioSliderLayouts[maximum]?.takeIf { it.isAttached })
            val decor = requireNotNull(activity).window.decorView
            val center = layout.localToWindow(Offset(layout.size.width / 2f, layout.size.height / 2f))
            val offset = (center.y - decor.height / 2f).roundToInt()
            scrollState.scrollTo((scrollState.value + offset).coerceIn(0, scrollState.maxValue))
        }
        instrumentation.waitForIdleSync()
        await("Slider $initialLabel did not settle in the settings viewport") {
            var centered = false
            instrumentation.runOnMainSync {
                val layout = audioSliderLayouts[maximum]?.takeIf { it.isAttached }
                if (layout != null) {
                    val decor = requireNotNull(activity).window.decorView
                    val bounds = layout.boundsInWindow()
                    val center = layout.localToWindow(Offset(layout.size.width / 2f, layout.size.height / 2f))
                    val delta = (center.y - decor.height / 2f).roundToInt()
                    centered = bounds.height >= layout.size.height - 1f &&
                        bounds.width >= layout.size.width - 1f &&
                        (abs(delta) <= 24 ||
                            (scrollState.value + delta).coerceIn(0, scrollState.maxValue) == scrollState.value)
                }
            }
            centered && withSlider(maximum, initialLabel) { true } == true
        }
        val down = SystemClock.uptimeMillis()
        val finger = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
        val coordinates = MotionEvent.PointerCoords().apply { pressure = 1f; size = 1f }
        fun dispatch(action: Int, fraction: Float) {
            instrumentation.runOnMainSync {
                val decor = requireNotNull(activity).window.decorView
                val layout = requireNotNull(audioSliderLayouts[maximum]?.takeIf { it.isAttached }) {
                    "Slider layout detached during the touch gesture"
                }
                val point = layout.localToWindow(Offset(layout.size.width * fraction, layout.size.height / 2f))
                coordinates.x = point.x
                coordinates.y = point.y
                Log.d("SettingsSliderTouch", "max=$maximum action=$action fraction=$fraction " +
                    "point=$point layout=${layout.boundsInWindow()} size=${layout.size}")
                assertTrue("Range drag is outside its own window", coordinates.x in 0f..decor.width.toFloat() &&
                    coordinates.y in 0f..decor.height.toFloat())
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 1,
                    arrayOf(finger), arrayOf(coordinates), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
                try { assertTrue("Settings window did not consume range gesture $action", decor.dispatchTouchEvent(event)) }
                finally { event.recycle() }
            }
        }
        // A zero-duration tap on older TV images can be consumed by focus
        // change without the slider updating. Exercise a genuine horizontal
        // finger drag instead, and verify the draft before releasing it.
        dispatch(MotionEvent.ACTION_DOWN, 0.25f)
        try {
            for (index in 1..5) {
                SystemClock.sleep(30)
                dispatch(MotionEvent.ACTION_MOVE, 0.25f + 0.25f * index / 5f)
            }
            await("The held slider did not render $midpointLabel before release") {
                val labelVisible = tree { root ->
                    settingNode(root, midpointLabel, null)?.let { it.recycle(); true } == true
                } == true
                labelVisible && sliderShows(maximum, midpoint, midpointLabel)
            }
            assertTrue("Dragging the slider committed its draft before release", stillInitial())
        } finally {
            dispatch(MotionEvent.ACTION_UP, 0.5f)
        }
    }

    // The hosted activity can be under a system input consumer while its
    // accessibility tree is already available. Deliver real pointer events
    // only to this fixture's window, never globally to another application.
    private fun tapOnSettingsWindow(bounds: Rect) {
        assertFalse("The settings control has no visible touch bounds", bounds.isEmpty)
        instrumentation.runOnMainSync {
            val decor = requireNotNull(activity).window.decorView
            val origin = IntArray(2).also(decor::getLocationOnScreen)
            val x = bounds.exactCenterX() - origin[0]
            val y = bounds.exactCenterY() - origin[1]
            assertTrue("The selected control is outside its own settings window",
                x >= 0f && x < decor.width && y >= 0f && y < decor.height)
            val down = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(
                    down, SystemClock.uptimeMillis(), action,
                    x, y, 0,
                )
                try {
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    assertTrue("The settings window did not consume the touch", decor.dispatchTouchEvent(event))
                } finally {
                    event.recycle()
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun withEditor(value: String, action: (AccessibilityNodeInfo) -> Boolean): Boolean =
        tree { root ->
            var node = find(root) { it.isVisibleToUser && matches(it, value) } ?: return@tree false
            try {
                repeat(5) {
                    val editor = find(node) { it.isVisibleToUser && it.isEditable }
                    if (editor != null) {
                        try { return@tree editor.refresh() && action(editor) } finally { editor.recycle() }
                    }
                    val parent = node.parent ?: return@tree false
                    node.recycle(); node = parent
                }
                false
            } finally { node.recycle() }
        } == true

    @Suppress("DEPRECATION")
    private fun edit(value: String, input: String, expectedText: String = input, touch: Boolean = false) {
        reveal(value)
        if (touch) {
            // Exercise the phone-style editor via its actual pointer handler
            // even though the hosted device is a TV emulator.
            var bounds: Rect? = null
            var direction = -1
            await("Touch editor has no visible bounds: $value", timeoutMs = 30_000) {
                val found = withEditor(value) { editor ->
                    bounds = Rect().apply { editor.getBoundsInScreen(this) }
                    editor.isVisibleToUser && !requireNotNull(bounds).isEmpty
                }
                if (found) true else {
                    // The value may have been exposed by a stale virtual row
                    // during a model rebind. Search for the visible editable
                    // descendant itself, not only the matching value label.
                    direction = scrollForSetting(direction)
                    false
                }
            }
            tapOnSettingsWindow(requireNotNull(bounds))
            await("Touch did not focus the actual receiver editor: $value") {
                withEditor(value) { it.isFocused }
            }
        }
        var target: AccessibilityNodeInfo? = null
        var direction = 1
        fun currentEditor() = target?.takeIf { it.refresh() && it.isEditable && it.isVisibleToUser }
        fun focusedEditor() = currentEditor()?.takeIf { it.isFocused }
        try {
            await("Editor did not receive focus: $value") {
                val known = currentEditor()
                when {
                    known?.isFocused == true -> true
                    known?.performAction(AccessibilityNodeInfo.ACTION_FOCUS) == true -> false
                    else -> {
                        var found = false
                        val focused = withEditor(value) { editor ->
                            found = true
                            target?.recycle()
                            target = AccessibilityNodeInfo.obtain(editor)
                            if (editor.isFocused) true else {
                                editor.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                                false
                            }
                        }
                        if (!found) direction = scrollForSetting(direction)
                        focused
                    }
                }
            }
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, input)
            }
            // The keyboard can move the label out of the viewport. Keep the
            // editor identified by that label and check its current node state.
            await("Editor did not accept the text: $value") {
                focusedEditor()?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) == true
            }
            await("Editor did not show the new text: $value") {
                focusedEditor()?.let { it.text?.toString().orEmpty() == expectedText } == true
            }
        } finally {
            target?.recycle()
        }
    }

    private fun done() {
        var delivered = false
        instrumentation.runOnMainSync {
            fun visit(view: View): Boolean {
                if (view.hasFocus() && view.onCheckIsTextEditor()) {
                    val connection = view.onCreateInputConnection(EditorInfo())
                    if (connection != null) return connection.performEditorAction(EditorInfo.IME_ACTION_DONE)
                }
                if (view is ViewGroup) repeat(view.childCount) { if (visit(view.getChildAt(it))) return true }
                return false
            }
            delivered = visit(requireNotNull(activity).window.decorView)
        }
        assertTrue("Focused real editor rejected IME Done", delivered)
        instrumentation.waitForIdleSync()
    }

    @Suppress("DEPRECATION")
    private fun click(value: String, within: String? = null) {
        var direction = 1
        await("No clickable setting: $value") {
            var targetMissing = false
            val clicked = tree { root ->
                var node = settingNode(root, value, within) ?: run {
                    targetMissing = true
                    return@tree false
                }
                try {
                    repeat(8) {
                        if (!readCurrent(node)) return@tree false
                        if (node.isClickable && node.isEnabled) return@tree node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                        val parent = node.parent ?: return@tree false
                        node.recycle(); node = parent
                    }
                    false
                } finally { node.recycle() }
            } == true
            // The IME can finish hiding between discovery and click on older
            // Android versions. Resume searching if it moved the setting away.
            if (targetMissing) direction = scrollForSetting(direction)
            clicked
        }
    }

    @Suppress("DEPRECATION")
    private fun <T> withTvButton(
        value: String, action: (AccessibilityNodeInfo, AccessibilityNodeInfo) -> T,
    ): T? = tree { root ->
        var row = find(root) { it.isVisibleToUser && matches(it, value) } ?: return@tree null
        try {
            repeat(4) {
                val button = find(row) { it.isVisibleToUser && it.className == "android.widget.Button" }
                if (button != null) {
                    try { return@tree action(button, row) } finally { button.recycle() }
                }
                val parent = row.parent ?: return@tree null
                row.recycle()
                row = parent
            }
            null
        } finally { row.recycle() }
    }

    @Suppress("DEPRECATION")
    private fun tvControlHasFocus(value: String): Boolean {
        withTvButton(value) { button, row -> button.isFocused || row.isFocused }?.let { return it }
        return tree { root ->
            val focused = find(root) { node ->
                node.isVisibleToUser && node.isFocused && !node.isEditable &&
                    (find(node) { matches(it, value) }?.let { it.recycle(); true } == true)
            }
            focused?.let { it.recycle(); true } ?: false
        } == true
    }

    @Suppress("DEPRECATION")
    private fun revealTvDialogAction(value: String) {
        var backSent = false
        await("Dialog action not visible: $value") {
            if (withTvButton(value) { _, _ -> true } == true) return@await true
            if (!backSent) {
                val windows = instrumentation.uiAutomation.windows
                val keyboardVisible = try {
                    windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
                } finally {
                    windows.forEach { it.recycle() }
                }
                if (keyboardVisible) {
                    // The landscape keyboard can leave the dialog's action row outside the viewport.
                    instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                    backSent = true
                }
            }
            false
        }
    }

    private fun focusTvControl(value: String, dialogAction: Boolean = false) {
        if (dialogAction) {
            revealTvDialogAction(value)
        } else {
            reveal(value)
            // Position the remote before testing directional navigation within
            // the section. Tabbing through the whole list can scroll past it.
            withTvButton(value) { button, row ->
                button.performAction(AccessibilityNodeInfo.ACTION_FOCUS) ||
                    row.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            }
        }
        repeat(45) {
            if (tvControlHasFocus(value)) return
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_TAB)
            instrumentation.waitForIdleSync()
        }
        if (!dialogAction) reveal(value)
        await("Remote could not focus $value") {
            tvControlHasFocus(value) ||
                withTvButton(value) { button, row ->
                    button.performAction(AccessibilityNodeInfo.ACTION_FOCUS) ||
                        row.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                } == true
        }
        await("Focus did not land on $value") { tvControlHasFocus(value) }
    }

    private fun pressTvDialogAction(value: String) {
        focusTvControl(value, dialogAction = true)
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
    }

    private fun openTvEditor(value: String, focus: () -> Unit = { focusTvControl(value) }) {
        focus()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        await("Remote OK did not open the editor for $value") { withEditor(value) { it.isFocused } }
    }

    private fun screen(
        tv: Boolean = false,
        wrapContext: (Context) -> Context = { it },
        viewModel: () -> MainViewModel = { model },
        currentScroll: State<ScrollState>? = null,
        block: () -> Unit,
    ) {
        val baseContext = if (tv) isolated.createConfigurationContext(Configuration(isolated.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_TYPE_MASK.inv()) or Configuration.UI_MODE_TYPE_TELEVISION
        }) else isolated
        val uiContext = wrapContext(baseContext)
        ActivityScenario.launch<DebugTvPreviewActivity>(Intent(context, DebugTvPreviewActivity::class.java)
            .putExtra("screen", "contract_host").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use { scenario ->
            scenario.onActivity { target ->
                activity = target
                audioSliderLayouts.clear()
                scrollState = ScrollState(0)
                val original = requireNotNull(target.window.callback)
                target.window.callback = object : Window.Callback by original {
                    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                        val before = Prefs.AUDIO_LATENCY_MS.read(prefs) to Prefs.AUDIO_ADAPTIVE_STEP.read(prefs)
                        val consumed = original.dispatchKeyEvent(event)
                        if (event.keyCode in listOf(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT)) {
                            Log.d("SettingsWindowKey", "action=${event.action} key=${event.keyCode} before=$before after=${Prefs.AUDIO_LATENCY_MS.read(prefs) to Prefs.AUDIO_ADAPTIVE_STEP.read(prefs)} consumed=$consumed")
                        }
                        return consumed
                    }
                }
                target.setContent { CompositionLocalProvider(LocalContext provides uiContext) {
                    AirPlayTheme {
                        if (currentScroll == null) SettingsScreen(viewModel(), scrollState,
                            audioDelayModifier = sliderProbe(1000f),
                            audioAdaptiveModifier = sliderProbe(Prefs.AUDIO_ADAPTIVE_STEP.range.last.toFloat()))
                        else SettingsWithScroll(viewModel(), currentScroll.value)
                    }
                } }
            }
            try {
                await("Settings screen not rendered") { texts()?.any { it.contains(label(R.string.setting_server_name)) } == true }
                block()
            } finally {
                scenario.onActivity {
                    it.window.callback = it
                    audioSliderLayouts.clear()
                }
                activity = null
            }
        }
    }

    private fun sliderProbe(maximum: Float): Modifier = Modifier
        .onGloballyPositioned { audioSliderLayouts[maximum] = it }
        .pointerInput(maximum) {
            // Observe the real gesture after the slider/scroll recognizers.
            // Never consume, change or substitute any of the pointer events.
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Final)
                    Log.d("SettingsSliderInput", "max=$maximum type=${event.type} " +
                        event.changes.joinToString { change ->
                            "position=${change.position} pressed=${change.pressed} consumed=${change.isConsumed}"
                        })
                }
            }
        }

    @Composable
    private fun SettingsWithScroll(viewModel: MainViewModel, scroll: ScrollState) {
        SettingsScreen(viewModel, scroll)
    }

    @Test fun replacingTheScrollStateRestoresItsPositionAndKeepsSettingsEditable() {
        assertTrue(Prefs.DEVELOPER_OPTIONS.write(prefs, true))
        assertTrue(Prefs.BENCHMARK_LOG.write(prefs, false))
        val overview = ScrollState(0)
        val current = mutableStateOf(overview)
        screen(currentScroll = current) {
            val server = label(R.string.setting_server_name)
            val benchmark = label(R.string.setting_benchmark_log)
            await("The initial settings viewport was not measured") {
                overview.maxValue in 1 until Int.MAX_VALUE
            }

            val diagnostics = ScrollState(overview.maxValue)
            instrumentation.runOnMainSync { current.value = diagnostics }
            await("The replacement viewport did not show the final setting") {
                checked(benchmark) == false
            }
            click(benchmark)
            await("The benchmark toggle did not save from the replacement viewport") {
                Prefs.BENCHMARK_LOG.read(prefs) && checked(benchmark) == true
            }
            assertEquals("Editing in the replacement viewport moved the initial scroll state", 0, overview.value)

            instrumentation.runOnMainSync { current.value = overview }
            await("Returning to the initial viewport did not show the server settings") {
                texts()?.any { it.contains(server) } == true && checked(benchmark) == null
            }
        }
    }

    @Test fun rebindingSettingsUpdatesDisplayedValuesAndRoutesEditsToTheCurrentModel() {
        val replacementRoot = File(root, "replacement").apply { check(mkdir()) }
        val replacementPrefs = context.getSharedPreferences("$preferenceName-replacement", Context.MODE_PRIVATE)
        val replacementContext = object : ContextWrapper(isolated) {
            override fun getFilesDir() = replacementRoot
            override fun getCacheDir() = replacementRoot
            override fun getSharedPreferences(name: String, mode: Int) = replacementPrefs
        }
        assertTrue(Prefs.SERVER_NAME.write(prefs, "First receiver"))
        assertTrue(Prefs.SERVER_NAME.write(replacementPrefs, "Second receiver"))
        assertTrue(Prefs.DEVELOPER_OPTIONS.write(prefs, false))
        assertTrue(Prefs.DEVELOPER_OPTIONS.write(replacementPrefs, false))
        assertTrue(Prefs.AUTO_START.write(prefs, false))
        assertTrue(Prefs.AUTO_START.write(replacementPrefs, true))
        val current = mutableStateOf(model)
        val replacements = ViewModelStore()
        lateinit var replacement: MainViewModel
        lateinit var replacementLogs: AsyncLogStore
        instrumentation.runOnMainSync {
            replacement = MainViewModel(TestApplication(replacementContext))
            replacements.put("rebound-settings", replacement)
            replacementLogs = MainViewModel::class.java.getDeclaredField("logStore")
                .apply { isAccessible = true }.get(replacement) as AsyncLogStore
        }
        try {
            screen(viewModel = { current.value }) {
                reveal("First receiver")
                instrumentation.runOnMainSync { current.value = replacement }
                reveal("Second receiver")
                var beforeEditor: SettingsViewport? = null
                await("Settings window did not settle before editing") {
                    beforeEditor = settingsViewport()
                    beforeEditor?.imeVisible == false
                }
                val originalViewport = requireNotNull(beforeEditor)
                val bootBefore = Prefs.BOOT_AUTO_START.read(replacementPrefs)
                edit("Second receiver", "Renamed receiver", touch = true)
                Log.i("SettingsViewport", "before=$originalViewport editing=${settingsViewport()}")
                done()
                await("The receiver edit did not reach the replacement model") {
                    Prefs.SERVER_NAME.read(replacementPrefs) == "Renamed receiver"
                }
                val boot = label(R.string.setting_boot_auto_start)
                await("IME Done did not hand focus to the existing non-editor row") {
                    tree { root ->
                        find(root) { node ->
                            node.isVisibleToUser && node.isFocused && !node.isEditable &&
                                find(node) { matches(it, boot) }?.let { it.recycle(); true } == true
                        }?.let { it.recycle(); true } == true
                    } == true
                }
                assertEquals("Focus transfer changed the boot setting", bootBefore, Prefs.BOOT_AUTO_START.read(replacementPrefs))
                // A non-editor focus is not proof the platform keyboard hid.
                // On API31 the real root had stayed panned 202px above its
                // original bounds even at max scroll. Require the original
                // unpanned viewport and hidden IME before inspecting the
                // bottom developer controls; never dismiss it from the test.
                var restoredSince = 0L
                val settleMs = if (Build.VERSION.SDK_INT in 31..32) 2_000L else 300L
                await("IME Done left the keyboard open or the settings window panned") {
                    val now = SystemClock.elapsedRealtime()
                    if (settingsViewport() != originalViewport) {
                        restoredSince = 0L
                        false
                    } else {
                        if (restoredSince == 0L) restoredSince = now
                        now - restoredSince >= settleMs
                    }
                }
                Log.i("SettingsViewport", "restored=${settingsViewport()}")
                reveal("Renamed receiver")
                await("IME Done retained focus on the receiver editor") {
                    withEditor("Renamed receiver") { !it.isFocused }
                }
                val developerOptions = label(R.string.setting_developer_options)
                reveal(developerOptions)
                click(developerOptions)
                await("The switch did not update the replacement model") {
                    Prefs.DEVELOPER_OPTIONS.read(replacementPrefs) && checked(developerOptions) == true
                }
                assertEquals("First receiver", Prefs.SERVER_NAME.read(prefs))
                assertFalse(Prefs.DEVELOPER_OPTIONS.read(prefs))

                instrumentation.runOnMainSync { current.value = model }
                reveal("First receiver")
                reveal(developerOptions)
                await("Rebinding did not restore the original switch state") { checked(developerOptions) == false }

                click(developerOptions)
                val autoStart = label(R.string.setting_auto_start)
                fun awaitAutoStart(expected: Boolean, message: String) {
                    var direction = 1
                    await(message) {
                        // Restoring the focused name field can scroll during recomposition.
                        when (val actual = checked(autoStart)) {
                            null -> { direction = scrollForSetting(direction); false }
                            else -> actual == expected
                        }
                    }
                }
                awaitAutoStart(false, "The original advanced settings did not show auto-start off")
                instrumentation.runOnMainSync { current.value = replacement }
                awaitAutoStart(true, "The advanced switch kept its old value after rebinding")
                click(autoStart)
                awaitAutoStart(false, "The advanced switch did not turn off in the replacement model")
                assertFalse(Prefs.AUTO_START.read(replacementPrefs))

                assertTrue(Prefs.AUTO_START.write(prefs, true))
                instrumentation.runOnMainSync { current.value = model }
                awaitAutoStart(true, "The advanced switch did not restore the original model's new value")
                click(autoStart)
                awaitAutoStart(false, "The advanced switch did not turn off in the original model")
                assertFalse(Prefs.AUTO_START.read(prefs))
                assertFalse(Prefs.AUTO_START.read(replacementPrefs))
            }
        } finally {
            instrumentation.runOnMainSync { replacements.clear() }
            assertTrue("The replacement settings log worker survived clearing", replacementLogs.awaitClosed())
            assertTrue(replacementPrefs.edit().clear().commit())
        }
    }

    @Test fun numericPortRejectsInvalidValuesThenNormalizesAndCommitsValidDigits() = screen {
        val port = label(R.string.setting_server_port)
        for (invalid in listOf("", "0", "9999999")) {
            edit(port, invalid, expectedText = invalid.take(6))
            done()
            assertEquals(7000, Prefs.SERVER_PORT.read(prefs))
            assertFalse("Invalid port was persisted", prefs.contains(Prefs.SERVER_PORT.key))
        }
        edit(port, "A70?01b", expectedText = "7001")
        done()
        await("Normalized valid port did not persist") { Prefs.SERVER_PORT.read(prefs) == 7001 }
    }

    @Test fun unchangedPortIsNotWrittenAndReceiverNameIsTrimmed() = screen {
        edit(label(R.string.setting_server_port), "7000")
        done()
        assertFalse("Unchanged default port was rewritten", prefs.contains(Prefs.SERVER_PORT.key))
        edit(label(R.string.setting_server_name), "  Studio Receiver  ")
        done()
        await("Receiver name was not trimmed and persisted") { Prefs.SERVER_NAME.read(prefs) == "Studio Receiver" }
    }

    @Test fun leavingThePortEditorCommitsOnlyAValidDraft() = screen {
        val port = label(R.string.setting_server_port)
        val name = label(R.string.setting_server_name)
        val currentName = Prefs.SERVER_NAME.read(prefs)
        val currentPort = Prefs.SERVER_PORT.read(prefs)

        edit(port, "0")
        edit(name, currentName)
        assertEquals(currentPort, Prefs.SERVER_PORT.read(prefs))
        assertFalse("Leaving an invalid draft persisted the port", prefs.contains(Prefs.SERVER_PORT.key))
        // Close the name keyboard so the port can receive focus again on API 22.
        done()

        edit(port, "a70?01", expectedText = "7001")
        assertEquals("The active editor persisted an uncommitted draft", currentPort, Prefs.SERVER_PORT.read(prefs))
        edit(name, currentName)
        await("Moving to another setting did not save the normalized port") {
            Prefs.SERVER_PORT.read(prefs) == 7001
        }
    }

    @Test fun customResolutionRejectsZeroThenCommitsExactSizeAndReturnsToPreset() {
        assertTrue(Prefs.RESOLUTION.write(prefs, "1600x900"))
        screen {
            val width = label(R.string.setting_resolution_width)
            val height = label(R.string.setting_resolution_height)
            for ((w, h) in listOf("" to "1080", "0" to "1080", "1920" to "", "1920" to "0")) {
                edit(width, w)
                edit(height, h)
                done()
                assertEquals("1600x900", Prefs.RESOLUTION.read(prefs))
            }
            edit(width, "A19?20", expectedText = "1920")
            edit(height, "1x200", expectedText = "1200")
            done()
            await("Custom size did not persist") { Prefs.RESOLUTION.read(prefs) == "1920x1200" }
            click("1920x1080")
            await("Preset did not replace custom size") { Prefs.RESOLUTION.read(prefs) == "1920x1080" }
        }
    }

    @Test fun reselectingTheActivePresetDiscardsAnUnsavedCustomResolution() {
        assertTrue(Prefs.RESOLUTION.write(prefs, "1920x1080"))
        screen {
            val custom = label(R.string.chip_custom)
            val width = label(R.string.setting_resolution_width)
            val height = label(R.string.setting_resolution_height)
            click(custom)
            edit(width, "1600")
            click("1920x1080")
            await("Selecting the active preset did not close the custom editor") {
                texts() != null && !withEditor(width) { true }
            }
            assertEquals("1920x1080", Prefs.RESOLUTION.read(prefs))

            click(custom)
            edit(height, "900")
            done()
            assertEquals("The discarded width must not complete the new draft", "1920x1080", Prefs.RESOLUTION.read(prefs))
            edit(width, "1440")
            edit(height, "900")
            done()
            await("The replacement dimensions did not persist") { Prefs.RESOLUTION.read(prefs) == "1440x900" }
        }
    }

    @Test fun audioDelayTouchSavesTheReleasedValueAndDisablingClearsIt() {
        assertTrue(Prefs.DEVELOPER_OPTIONS.write(prefs, true))
        assertTrue(Prefs.AUDIO_LATENCY_MS.write(prefs, 250))
        fun delayLabel(value: Int) = isolated.getString(R.string.audio_delay_value, value)
        screen {
            dragSliderToMidpoint(1000f, delayLabel(250), 500, delayLabel(500)) {
                Prefs.AUDIO_LATENCY_MS.read(prefs) == 250
            }
            await("Releasing the slider did not save the midpoint") {
                Prefs.AUDIO_LATENCY_MS.read(prefs) == 500 && sliderShows(1000f, 500, delayLabel(500))
            }
            val delay = label(R.string.setting_audio_delay)
            click(delay)
            await("Disabling delay did not clear the saved value or remove the slider") {
                Prefs.AUDIO_LATENCY_MS.read(prefs) == -1 && checked(delay) == false &&
                    withSlider(1000f, delayLabel(500)) { true } != true
            }
            click(delay)
            reveal(delayLabel(250))
            await("Re-enabling delay did not restore its default value") {
                Prefs.AUDIO_LATENCY_MS.read(prefs) == 250 && sliderShows(1000f, 250, delayLabel(250))
            }
        }
    }

    @Test fun adaptiveAudioBufferTouchPersistsTheSelectedStep() {
        assertTrue(Prefs.DEVELOPER_OPTIONS.write(prefs, true))
        assertTrue(Prefs.AUDIO_AUTO_BUFFER.write(prefs, true))
        val range = Prefs.AUDIO_ADAPTIVE_STEP.range
        val initial = range.first
        val midpoint = initial + (range.last - initial) / 2
        assertTrue(Prefs.AUDIO_ADAPTIVE_STEP.write(prefs, initial))
        fun adaptiveLabel(step: Int) = isolated.getString(
            R.string.audio_adaptive_value,
            Prefs.ADAPTIVE_PERCENTILES[step],
            isolated.resources.getStringArray(R.array.audio_adaptive_step_names)[step],
        )
        screen {
            dragSliderToMidpoint(range.last.toFloat(), adaptiveLabel(initial), midpoint, adaptiveLabel(midpoint)) {
                Prefs.AUDIO_ADAPTIVE_STEP.read(prefs) == initial
            }
            await("Releasing the adaptive slider did not save the midpoint") {
                Prefs.AUDIO_ADAPTIVE_STEP.read(prefs) == midpoint
            }
            val selected = adaptiveLabel(midpoint)
            reveal(selected)
            await("The adaptive slider did not display the saved midpoint") {
                sliderShows(range.last.toFloat(), midpoint, selected)
            }
        }
    }

    @Test fun fixedAudioBufferAndOutputFrameFieldsEnforceTheirOwnBounds() {
        assertTrue(Prefs.DEVELOPER_OPTIONS.write(prefs, true))
        assertTrue(Prefs.AUDIO_AUTO_BUFFER.write(prefs, false))
        screen {
            val cushion = label(R.string.setting_audio_cushion_ms)
            for (invalid in listOf("0", "1001")) {
                edit(cushion, invalid); done()
                assertEquals(40, Prefs.AUDIO_CUSHION_MS.read(prefs))
                assertFalse(prefs.contains(Prefs.AUDIO_CUSHION_MS.key))
            }
            edit(cushion, "750"); done()
            await("Fixed cushion not saved") { Prefs.AUDIO_CUSHION_MS.read(prefs) == 750 }
            val frames = label(R.string.setting_oboe_buffer_frames)
            edit(frames, "8193"); done()
            assertEquals(0, Prefs.OBOE_BUFFER_FRAMES.read(prefs))
            assertFalse(prefs.contains(Prefs.OBOE_BUFFER_FRAMES.key))
            edit(frames, "8192"); done()
            await("Maximum output buffer not saved") { Prefs.OBOE_BUFFER_FRAMES.read(prefs) == 8192 }
            edit(frames, "0"); done()
            await("Automatic output buffer not restored") { Prefs.OBOE_BUFFER_FRAMES.read(prefs) == 0 }
        }
    }

    @Test fun discoveryScopeSwitchesBetweenUsbAndAllNetworks() = screen {
        val all = label(R.string.chip_all_networks)
        val usb = label(R.string.chip_usb_only)
        val allSummary = label(R.string.setting_discovery_all_desc)
        val usbSummary = label(R.string.setting_discovery_usb_desc)
        reveal(allSummary)
        assertFalse(Prefs.USB_ONLY.read(prefs))

        click(usb)
        await("USB-only discovery did not persist") { Prefs.USB_ONLY.read(prefs) }
        reveal(usbSummary)

        click(all)
        await("All-network discovery did not persist") { !Prefs.USB_ONLY.read(prefs) }
        reveal(allSummary)
    }

    @Test fun tvPortEditorValidatesDraftsAndRestoresRemoteFocus() = screen(tv = true) {
        val port = label(R.string.setting_server_port)
        val save = label(R.string.tv_edit_save)
        val cancel = label(R.string.tv_edit_cancel)
        openTvEditor(port)
        for ((input, normalized) in listOf("abc" to "", "x0?" to "0", "65536" to "65536")) {
            edit(port, input, expectedText = normalized)
            focusTvControl(cancel, dialogAction = true)
            repeat(3) {
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_TAB)
                instrumentation.waitForIdleSync()
                assertFalse("Save became focusable for invalid port '$normalized'", tvControlHasFocus(save))
            }
        }
        // The parent viewport can move while the editor and its keyboard own focus.
        runBlocking(Dispatchers.Main) { scrollState.scrollTo(scrollState.maxValue) }
        pressTvDialogAction(cancel)
        await("Cancel did not return focus to the port button") { tvControlHasFocus(port) }
        assertFalse(prefs.contains(Prefs.SERVER_PORT.key))

        openTvEditor(port)
        await("The canceled draft was kept") { withEditor(port) { it.text?.toString() == "7000" } }
        edit(port, "A65?535b", expectedText = "65535")
        pressTvDialogAction(save)
        await("The maximum valid port was not saved") { Prefs.SERVER_PORT.read(prefs) == 65535 }
        await("Save did not return focus to the port button") { tvControlHasFocus(port) }
    }

    @Test fun tvReceiverNameAcceptsTextAndSavesTrimmedValue() = screen(tv = true) {
        val name = label(R.string.setting_server_name)
        click(name)
        edit(name, "  Sala da TV 2  ")
        pressTvDialogAction(label(R.string.tv_edit_save))
        await("TV receiver name was not trimmed and persisted") {
            Prefs.SERVER_NAME.read(prefs) == "Sala da TV 2" && !withEditor(name) { true }
        }
        reveal("Sala da TV 2")
    }

    @Test fun tvCustomResolutionPersistsOnlyAfterBothDimensionsAreSaved() {
        assertTrue(Prefs.RESOLUTION.write(prefs, "1920x1080"))
        screen(tv = true) {
            val width = label(R.string.setting_resolution_width)
            val height = label(R.string.setting_resolution_height)
            val save = label(R.string.tv_edit_save)
            fun saveDimension(field: String, input: String, normalized: String) {
                edit(field, input, expectedText = normalized)
                pressTvDialogAction(save)
                await("Dimension editor stayed open: $field") { texts() != null && !withEditor(field) { true } }
                reveal(normalized)
                await("Focus did not return to $field after its editor closed") {
                    val parentFocused = runBlocking(Dispatchers.Main) { activity?.window?.decorView?.hasWindowFocus() == true }
                    parentFocused && tvControlHasFocus(field)
                }
                assertEquals("1920x1080", Prefs.RESOLUTION.read(prefs))
            }
            fun awaitDisabledSave() {
                reveal(save)
                await("Save was enabled with incomplete dimensions") {
                    withTvButton(save) { button, row -> !button.isEnabled || !row.isEnabled } == true
                }
            }
            fun awaitDimensionFocus(field: String) {
                var focusedSince = 0L
                await("The settings window did not settle on $field") {
                    val windowFocused = runBlocking(Dispatchers.Main) { activity?.window?.decorView?.hasWindowFocus() == true }
                    if (!windowFocused || !tvControlHasFocus(field)) {
                        focusedSince = 0L
                        return@await false
                    }
                    val now = SystemClock.elapsedRealtime()
                    if (focusedSince == 0L) focusedSince = now
                    now - focusedSince >= 150
                }
            }
            click(label(R.string.chip_custom))
            awaitDisabledSave()
            openTvEditor(width)
            saveDimension(width, "A01?280", "01280")
            awaitDisabledSave()
            focusTvControl(width)
            awaitDimensionFocus(width)
            openTvEditor(height) {
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
                await("Right did not focus the adjacent height field") { tvControlHasFocus(height) }
            }
            saveDimension(height, "0x0720", "00720")
            awaitDimensionFocus(height)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            await("Down from the height field did not focus Save") { tvControlHasFocus(save) }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            await("Custom dimensions were not applied together") { Prefs.RESOLUTION.read(prefs) == "1280x720" }
        }
    }

    @Test fun resolutionPresetsSaveEachDeviceOrientation() = screen {
        for ((id, value) in listOf(
            R.string.chip_device_portrait to Prefs.PORTRAIT,
            R.string.chip_device_landscape to Prefs.LANDSCAPE
        )) {
            click(label(id))
            await("Device orientation preset did not persist: $value") { Prefs.RESOLUTION.read(prefs) == value }
        }
        click("1280x720")
        await("Fixed resolution did not replace the device orientation") { Prefs.RESOLUTION.read(prefs) == "1280x720" }
    }

    @Test fun customFrameRateRejectsBlankAndOverflowThenReturnsToPreset() {
        assertTrue(Prefs.MAX_FPS.write(prefs, 48))
        screen {
            val fps = label(R.string.setting_max_fps_placeholder)
            for (invalid in listOf("", "2147483648")) {
                edit(fps, invalid)
                done()
                assertEquals(48, Prefs.MAX_FPS.read(prefs))
            }
            edit(fps, "72")
            done()
            await("Custom frame rate did not persist") { Prefs.MAX_FPS.read(prefs) == 72 }
            click("60")
            await("Preset frame rate did not replace the custom value") { Prefs.MAX_FPS.read(prefs) == 60 }
            await("Selecting a preset did not close the custom frame rate editor") {
                texts() != null && !withEditor(fps) { true }
            }
            click(label(R.string.chip_custom), within = label(R.string.setting_max_fps))
            await("Custom did not open a fresh frame rate editor") {
                withEditor(fps) { editor ->
                    val displayed = editor.text?.toString().orEmpty()
                    displayed.isBlank() || displayed == fps
                }
            }
            edit(fps, "73")
            done()
            await("Frame rate entered from the preset did not persist") { Prefs.MAX_FPS.read(prefs) == 73 }
        }
    }

    @Test fun tvCustomFrameRateDiscardsCanceledAndOverflowingDrafts() {
        assertTrue(Prefs.MAX_FPS.write(prefs, 48))
        screen(tv = true) {
            val fps = label(R.string.setting_max_fps_placeholder)
            val save = label(R.string.tv_edit_save)
            val cancel = label(R.string.tv_edit_cancel)

            click(fps)
            edit(fps, "")
            revealTvDialogAction(save)
            await("Save was enabled for an empty frame rate") {
                withTvButton(save) { button, row -> !button.isEnabled || !row.isEnabled } == true
            }
            edit(fps, "71")
            pressTvDialogAction(cancel)
            await("Cancel did not dismiss the frame rate editor") { texts() != null && !withEditor(fps) { true } }
            assertEquals(48, Prefs.MAX_FPS.read(prefs))

            click(fps)
            await("Cancel left a draft in the frame rate editor") { withEditor(fps) { it.text?.toString() == "48" } }
            edit(fps, "2147483648")
            pressTvDialogAction(save)
            await("Save did not dismiss the frame rate editor") { texts() != null && !withEditor(fps) { true } }
            assertEquals(48, Prefs.MAX_FPS.read(prefs))

            click(fps)
            edit(fps, "72")
            pressTvDialogAction(save)
            await("The valid custom frame rate was not saved") { Prefs.MAX_FPS.read(prefs) == 72 }
            click("60")
            await("The selected preset did not replace the custom frame rate") { Prefs.MAX_FPS.read(prefs) == 60 }
        }
    }

    @Test fun standardAndAdvancedSwitchesPersistBothStatesAndRenderTheirSelection() {
        assertTrue(Prefs.DEVELOPER_OPTIONS.write(prefs, true))
        val controls = listOf(
            R.string.setting_boot_auto_start to Prefs.BOOT_AUTO_START,
            R.string.setting_run_in_background to Prefs.RUN_IN_BACKGROUND,
            R.string.setting_castv2 to Prefs.CASTV2_ENABLED,
            R.string.setting_fcast to Prefs.FCAST_ENABLED,
            R.string.setting_dlna to Prefs.DLNA_ENABLED,
            R.string.setting_approve_connections to Prefs.APPROVE_CONNECTIONS,
            R.string.setting_network_recovery to Prefs.NETWORK_RECOVERY,
            R.string.setting_require_pin to Prefs.REQUIRE_PIN,
            R.string.setting_allow_new_conn to Prefs.ALLOW_NEW_CONN,
            R.string.setting_auto_fullscreen to Prefs.AUTO_FULLSCREEN,
            R.string.setting_sw_alac to Prefs.FORCE_SW_ALAC,
            R.string.setting_sw_aac to Prefs.FORCE_SW_AAC,
            R.string.setting_sync_client_volume to Prefs.SYNC_CLIENT_VOLUME,
            R.string.setting_auto_start to Prefs.AUTO_START,
            R.string.setting_keep_screen_on to Prefs.KEEP_SCREEN_ON,
            R.string.setting_idle_preview to Prefs.IDLE_PREVIEW,
            R.string.setting_advertise_video to Prefs.ADVERTISE_VIDEO,
            R.string.setting_advertise_mirroring to Prefs.ADVERTISE_MIRRORING,
            R.string.setting_advertise_audio to Prefs.ADVERTISE_AUDIO,
            R.string.setting_alac to Prefs.ALAC_ENABLED,
            R.string.setting_aac to Prefs.AAC_ENABLED,
            R.string.setting_key_allow_frame_drop to Prefs.KEY_ALLOW_FRAME_DROP,
            R.string.setting_enforce_sdr to Prefs.ENFORCE_SDR,
            R.string.setting_realtime_decoder_priority to Prefs.KEY_PRIORITY,
            R.string.setting_low_latency to Prefs.LOW_LATENCY,
            R.string.setting_scheduled_output_buffer_release to Prefs.SCHEDULED_OUTPUT_BUFFER_RELEASE,
            R.string.setting_debug_overlay to Prefs.DEBUG_ENABLED,
            R.string.setting_benchmark_log to Prefs.BENCHMARK_LOG,
        )
        screen {
            for ((id, pref) in controls) {
                val original = pref.read(prefs)
                switch(id, pref, !original)
                switch(id, pref, original)
            }
        }
    }

    @Test fun pictureFitPresetsPersistAndCornerCalibrationOpens() {
        val activities = CopyOnWriteArrayList<Intent>()
        val intercept: (Context) -> Context = { base ->
            object : ContextWrapper(base) {
                override fun startActivity(intent: Intent) { activities += Intent(intent) }
            }
        }
        screen(wrapContext = intercept) {
            for (margin in listOf(3, 5, 8, 2)) {
                click("$margin%")
                await("Picture fit did not save $margin%") { Prefs.TV_MARGIN.read(prefs) == margin }
            }

            switch(R.string.setting_overscanned, Prefs.OVERSCANNED, true)
            switch(R.string.setting_overscanned, Prefs.OVERSCANNED, false)

            click(label(R.string.setting_calibrate_corners))
            await("Corner calibration did not open") { activities.isNotEmpty() }
            assertEquals("io.github.jqssun.airplay.media.CalibrationActivity", activities.single().component?.className)
        }
    }

    @Test fun bothDecoderSettingsPersistEveryTriStateSelection() {
        assertTrue(Prefs.DEVELOPER_OPTIONS.write(prefs, true))
        val choices = listOf(Prefs.ON to R.string.chip_on, Prefs.AUTO to R.string.chip_auto, Prefs.OFF to R.string.chip_off)
        screen {
            for ((setting, pref) in listOf(R.string.setting_h265 to Prefs.H265, R.string.setting_operating_rate to Prefs.OPERATING_RATE)) {
                val title = label(setting)
                for ((value, chip) in choices) {
                    click(label(chip), within = title)
                    await("$title did not save ${label(chip)}") { pref.read(prefs) == value }
                }
            }
        }
    }

    @Test fun launchOnConnectUsesTheOverlayPermissionOrApplicationSettings() {
        val preference = Prefs.LAUNCH_ON_CONNECT
        assertTrue(prefs.edit().putBoolean(preference.key, false).commit())
        val title = label(R.string.setting_launch_on_connect)
        val operations = CopyOnWriteArrayList<Intent>()
        var fallback = false
        val intercept: (Context) -> Context = { base ->
            object : ContextWrapper(base) {
                override fun startActivity(intent: Intent) {
                    operations += Intent(intent)
                    if (fallback && intent.action == Settings.ACTION_MANAGE_OVERLAY_PERMISSION) {
                        throw ActivityNotFoundException("Overlay settings are unavailable")
                    }
                }
            }
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            screen(wrapContext = intercept) {
                switch(R.string.setting_launch_on_connect, preference, true)
                switch(R.string.setting_launch_on_connect, preference, false)
                assertTrue(operations.isEmpty())
            }
            return
        }

        fun shell(command: String): String = ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand(command)).bufferedReader().use { it.readText() }
        val packageName = context.packageName
        val output = shell("appops get $packageName SYSTEM_ALERT_WINDOW")
        val original = Regex("SYSTEM_ALERT_WINDOW: ([a-z_]+)").find(output)?.groupValues?.get(1) ?: "default"
        try {
            shell("appops set $packageName SYSTEM_ALERT_WINDOW ignore")
            assertFalse(Settings.canDrawOverlays(context))
            screen(wrapContext = intercept) {
                reveal(title)
                assertEquals(false, checked(title))
                click(title)
                val prompt = label(R.string.setting_launch_on_connect_no_permission)
                await("Overlay permission was not requested") {
                    preference.read(prefs) && operations.size == 1 &&
                        texts()?.any { prompt in it } == true && checked(title) == false
                }
                fallback = true
                click(title)
                await("Could not open application settings after missing overlay activity") { operations.size == 3 }
                assertEquals(listOf(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Settings.ACTION_APPLICATION_DETAILS_SETTINGS),
                    operations.map { it.action })
                assertTrue(operations.all {
                    it.dataString == "package:$packageName" && it.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0
                })
            }

            shell("appops set $packageName SYSTEM_ALERT_WINDOW allow")
            assertTrue(Settings.canDrawOverlays(context))
            screen(wrapContext = intercept) {
                reveal(title)
                await("Granted permission did not enable the saved setting") { checked(title) == true }
                switch(R.string.setting_launch_on_connect, preference, false)
                assertEquals(3, operations.size)
            }
        } finally {
            shell("appops set $packageName SYSTEM_ALERT_WINDOW $original")
        }
    }

    @Test fun audioModeChangesExposeTuningAndRemoteAdjustmentsRespectSliderBounds() {
        assertTrue(Prefs.DEVELOPER_OPTIONS.write(prefs, true))
        assertTrue(Prefs.AUDIO_AUTO_BUFFER.write(prefs, false))
        assertTrue(Prefs.AUDIO_ADAPTIVE_STEP.write(prefs, 0))
        fun delayLabel(value: Int) = isolated.getString(R.string.audio_delay_value, value)
        fun adaptiveLabel(step: Int) = isolated.getString(R.string.audio_adaptive_value, Prefs.ADAPTIVE_PERCENTILES[step],
            isolated.resources.getStringArray(R.array.audio_adaptive_step_names)[step])
        screen {
            click(label(R.string.setting_audio_delay))
            reveal(delayLabel(250))
            await("Enabled audio delay did not render") { Prefs.AUDIO_LATENCY_MS.read(prefs) == 250 && sliderShows(1000f, 250, delayLabel(250)) }
            adjustSlider(1000f, delayLabel(250), KeyEvent.KEYCODE_DPAD_RIGHT)
            await("Remote delay increase failed") { Prefs.AUDIO_LATENCY_MS.read(prefs) == 300 && sliderShows(1000f, 300, delayLabel(300)) }
            adjustSlider(1000f, delayLabel(300), KeyEvent.KEYCODE_DPAD_LEFT)
            await("Remote delay decrease failed") { Prefs.AUDIO_LATENCY_MS.read(prefs) == 250 && sliderShows(1000f, 250, delayLabel(250)) }
            switch(R.string.setting_audio_auto_buffer, Prefs.AUDIO_AUTO_BUFFER, true)
            reveal(adaptiveLabel(0))
            await("Adaptive slider did not render") { sliderShows(4f, 0, adaptiveLabel(0)) }
            adjustSlider(4f, adaptiveLabel(0), KeyEvent.KEYCODE_DPAD_LEFT)
            assertEquals(0, Prefs.AUDIO_ADAPTIVE_STEP.read(prefs))
            for (step in 1..4) {
                adjustSlider(4f, adaptiveLabel(step - 1), KeyEvent.KEYCODE_DPAD_RIGHT)
                await("Adaptive step $step not applied") { Prefs.AUDIO_ADAPTIVE_STEP.read(prefs) == step && sliderShows(4f, step, adaptiveLabel(step)) }
            }
            adjustSlider(4f, adaptiveLabel(4), KeyEvent.KEYCODE_DPAD_RIGHT)
            assertEquals(4, Prefs.AUDIO_ADAPTIVE_STEP.read(prefs))
            adjustSlider(4f, adaptiveLabel(4), KeyEvent.KEYCODE_DPAD_LEFT)
            await("Adaptive decrease failed") { Prefs.AUDIO_ADAPTIVE_STEP.read(prefs) == 3 && sliderShows(4f, 3, adaptiveLabel(3)) }
            switch(R.string.setting_audio_auto_buffer, Prefs.AUDIO_AUTO_BUFFER, false)
            reveal(label(R.string.setting_audio_cushion_ms))
            assertEquals(40, Prefs.AUDIO_CUSHION_MS.read(prefs))
        }
    }
}
