package io.github.jqssun.airplay

import android.content.Intent
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jqssun.airplay.ui.TvFormTextField
import io.github.jqssun.airplay.ui.dpadAdjust
import io.github.jqssun.airplay.ui.focusRing
import io.github.jqssun.airplay.ui.requestFocusUntilLanded
import io.github.jqssun.airplay.ui.smoothFocusOutline
import io.github.jqssun.airplay.ui.theme.AirPlayTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class TvFocusContractTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private class TestFrameClock(private val advance: () -> Unit = {}) : MonotonicFrameClock {
        var frames = 0
            private set

        override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
            frames++
            advance()
            return onFrame(frames * 16_666_667L)
        }
    }

    @After fun checkpointCoverage() {
        if (runCatching { Class.forName("org.jacoco.agent.rt.RT") }.isSuccess) DebugCoverage.dump(context)
    }

    @Test fun unattachedRequesterStopsAtItsAttemptBudget() {
        val requester = FocusRequester()
        val frameClock = TestFrameClock()
        runBlocking(frameClock) {
            assertFalse(requester.requestFocusUntilLanded(attempts = 0))
            assertEquals(0, frameClock.frames)
            assertFalse(requester.requestFocusUntilLanded(attempts = 3))
            assertEquals(3, frameClock.frames)
            var observations = 0
            assertFalse(requester.requestFocusUntilLanded(attempts = 2) {
                observations++
                false
            })
            assertEquals(5, frameClock.frames)
            assertEquals(4, observations)
        }
    }

    @Test fun observedFocusCanLandBeforeOrAfterTheNextFrame() {
        val requester = FocusRequester()
        var observedFocus = false
        val frameClock = TestFrameClock { observedFocus = true }
        runBlocking(frameClock) {
            assertTrue(requester.requestFocusUntilLanded(attempts = 1) { true })
            assertEquals(0, frameClock.frames)
            assertTrue(requester.requestFocusUntilLanded(attempts = 1) { observedFocus })
            assertEquals(1, frameClock.frames)
        }
    }

    @Test fun attachedRequesterMovesFocusBetweenRealTargets() {
        val result = CompletableDeferred<List<Boolean>>()
        val intent = Intent(context, DebugTvPreviewActivity::class.java).putExtra("screen", "contract_host")
        ActivityScenario.launch<DebugTvPreviewActivity>(intent).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    AirPlayTheme {
                        val first = remember { FocusRequester() }
                        val second = remember { FocusRequester() }
                        val focused = remember { BooleanArray(2) }
                        var rejectNextRequest = false
                        var rejectedRequests = 0
                        Row {
                            Box(Modifier.size(40.dp).focusRequester(first).onFocusChanged { focused[0] = it.isFocused }
                                .focusRing().focusable())
                            Box(Modifier.size(40.dp).focusRequester(second).onFocusChanged { focused[1] = it.isFocused }
                                .focusProperties {
                                    if (rejectNextRequest) {
                                        rejectNextRequest = false
                                        rejectedRequests++
                                        error("Transient focus-target failure")
                                    }
                                }
                                .focusRing(RoundedCornerShape(4.dp), Color.White, 2.dp).focusable())
                        }
                        LaunchedEffect(first, second) {
                            val acceptedFirst = first.requestFocusUntilLanded()
                            val landedFirst = focused[0] && !focused[1]
                            rejectNextRequest = true
                            val acceptedSecond = second.requestFocusUntilLanded { focused[1] }
                            result.complete(listOf(acceptedFirst, landedFirst, rejectedRequests == 1,
                                acceptedSecond, focused[1] && !focused[0]))
                        }
                    }
                }
            }
            assertEquals(listOf(true, true, true, true, true), runBlocking { withTimeout(10_000) { result.await() } })
        }
    }

    @Test fun customFocusOutlineFollowsTheShapeWithoutBleedingPastItsSide() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val bounds = CompletableDeferred<Rect>()
        val triangle = GenericShape { size, _ ->
            moveTo(0f, 0f)
            lineTo(size.width, 0f)
            lineTo(0f, size.height)
            close()
        }
        val intent = Intent(context, DebugTvPreviewActivity::class.java).putExtra("screen", "contract_host")
        ActivityScenario.launch<DebugTvPreviewActivity>(intent).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    Box(Modifier.fillMaxSize().background(Color.Black)) {
                        Box(Modifier.offset(40.dp, 40.dp).size(80.dp)
                            .onGloballyPositioned { bounds.complete(it.boundsInWindow()) }
                            .smoothFocusOutline(triangle, Color.Green, 4.dp))
                    }
                }
            }
            val region = runBlocking { withTimeout(10_000) { bounds.await() } }
            val expected = listOf(Color.Green, Color.Green, Color.Black, Color.Black).map { it.toArgb() }
            val deadline = SystemClock.elapsedRealtime() + 10_000
            var observed: List<Int>? = null
            while (SystemClock.elapsedRealtime() < deadline && observed != expected) {
                instrumentation.uiAutomation.takeScreenshot()?.let { screen ->
                    try {
                        fun pixel(x: Float, y: Float) = screen.getPixel(
                            (region.left + region.width * x).roundToInt(),
                            (region.top + region.height * y).roundToInt(),
                        )
                        observed = listOf(pixel(.025f, .5f), pixel(.5f, .5f), pixel(-.025f, .5f), pixel(.75f, .75f))
                    } finally {
                        screen.recycle()
                    }
                }
                if (observed != expected) SystemClock.sleep(25)
            }
            assertEquals("Focus stroke pixels on the side, diagonal and outside of the shape", expected, observed)
        }
    }

    @Test fun directionalSliderKeysNavigateAndCommitEachAdjustmentOnce() {
        val slider = FocusRequester()
        val ready = CompletableDeferred<Unit>()
        val adjustments = mutableListOf<Int>()
        val forwardedActions = mutableListOf<Int>()
        var selected = ""
        val intent = Intent(context, DebugTvPreviewActivity::class.java).putExtra("screen", "contract_host")
        ActivityScenario.launch<DebugTvPreviewActivity>(intent).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    AirPlayTheme {
                        Column {
                            Box(Modifier.size(48.dp).onFocusChanged {
                                if (it.isFocused) selected = "above"
                            }.focusable())
                            Box(Modifier.size(48.dp).focusRequester(slider).onFocusChanged {
                                if (it.isFocused) selected = "slider"
                            }.dpadAdjust(onLeft = { adjustments += -1 }, onRight = { adjustments += 1 })
                                .onKeyEvent { event ->
                                    val key = event.nativeKeyEvent
                                    if (key.keyCode != KeyEvent.KEYCODE_BUTTON_X) false
                                    else {
                                        forwardedActions += key.action
                                        true
                                    }
                                }.focusable())
                            Box(Modifier.size(48.dp).onFocusChanged {
                                if (it.isFocused) selected = "below"
                            }.focusable())
                        }
                        LaunchedEffect(slider) {
                            check(slider.requestFocusUntilLanded { selected == "slider" })
                            ready.complete(Unit)
                        }
                    }
                }
            }
            runBlocking { withTimeout(10_000) { ready.await() } }
            scenario.onActivity { activity ->
                fun send(action: Int, code: Int) {
                    assertTrue(activity.dispatchKeyEvent(KeyEvent(action, code)))
                }
                fun press(code: Int) {
                    send(KeyEvent.ACTION_DOWN, code)
                    send(KeyEvent.ACTION_UP, code)
                }
                assertEquals("slider", selected)
                press(KeyEvent.KEYCODE_DPAD_LEFT)
                press(KeyEvent.KEYCODE_DPAD_RIGHT)
                assertEquals(listOf(-1, 1), adjustments)
                press(KeyEvent.KEYCODE_BUTTON_X)
                assertEquals(listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP), forwardedActions)

                send(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP)
                assertEquals("above", selected)
                slider.requestFocus()
                send(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_UP)
                assertEquals("slider", selected)

                send(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)
                assertEquals("below", selected)
                slider.requestFocus()
                send(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_DOWN)
                assertEquals("slider", selected)
                assertEquals(listOf(-1, 1), adjustments)
            }
        }
    }

    @Test fun tvFormKeyboardNextMovesFocusAndDoneSubmits() = verifyTvFormEditorActions(useSoftwareKeyboard = true)

    @Test fun tvFormAcceptsPhysicalEnterWithoutASoftwareKeyboardController() =
        verifyTvFormEditorActions(useSoftwareKeyboard = false)

    private fun verifyTvFormEditorActions(useSoftwareKeyboard: Boolean) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val firstFocused = CompletableDeferred<Unit>()
        val secondFocused = CompletableDeferred<Unit>()
        val submitted = CompletableDeferred<Unit>()
        val intent = Intent(context, DebugTvPreviewActivity::class.java).putExtra("screen", "contract_host")
        ActivityScenario.launch<DebugTvPreviewActivity>(intent).use { scenario ->
            lateinit var editorHost: View
            scenario.onActivity { activity ->
                activity.setContent {
                    AirPlayTheme {
                        val keyboard = LocalSoftwareKeyboardController.current.takeIf { useSoftwareKeyboard }
                        CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboard) {
                            editorHost = LocalView.current
                            val first = remember { FocusRequester() }
                            val second = remember { FocusRequester() }
                            Column {
                                TvFormTextField("Address", "receiver.local", {},
                                    modifier = Modifier.focusRequester(first).onFocusChanged {
                                        if (it.isFocused) firstFocused.complete(Unit)
                                    }, onNext = { second.requestFocus() })
                                TvFormTextField("Code", "ABCD-EFGH-IJKL", {},
                                    modifier = Modifier.focusRequester(second).onFocusChanged {
                                        if (it.isFocused) secondFocused.complete(Unit)
                                    }, imeAction = ImeAction.Done, onDone = { submitted.complete(Unit) })
                            }
                            LaunchedEffect(first) { first.requestFocusUntilLanded() }
                        }
                    }
                }
            }
            fun openFocusedEditor(keyCode: Int) {
                scenario.onActivity {
                    // The previous IME can still own input while its hide animation runs.
                    // Deliver the key to the focused Compose host, then verify the real editor.
                    editorHost.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
                    editorHost.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
                }
            }
            runBlocking { withTimeout(10_000) { firstFocused.await() } }
            instrumentation.waitForIdleSync()
            if (!useSoftwareKeyboard) {
                scenario.onActivity {
                    val time = SystemClock.uptimeMillis()
                    editorHost.dispatchKeyEvent(KeyEvent(time, time, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 1))
                    editorHost.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
                }
                instrumentation.waitForIdleSync()
                scenario.onActivity {
                    assertFalse("A repeated press must leave the field read-only", editorHost.onCheckIsTextEditor())
                }
            }
            openFocusedEditor(if (useSoftwareKeyboard) KeyEvent.KEYCODE_DPAD_CENTER else KeyEvent.KEYCODE_ENTER)
            deliverEditorAction(scenario, editorHost, EditorInfo.IME_ACTION_NEXT)
            runBlocking { withTimeout(10_000) { secondFocused.await() } }
            assertFalse(submitted.isCompleted)
            instrumentation.waitForIdleSync()
            openFocusedEditor(if (useSoftwareKeyboard) KeyEvent.KEYCODE_DPAD_CENTER else KeyEvent.KEYCODE_NUMPAD_ENTER)
            deliverEditorAction(scenario, editorHost, EditorInfo.IME_ACTION_DONE)
            runBlocking { withTimeout(10_000) { submitted.await() } }
        }
    }

    private fun deliverEditorAction(scenario: ActivityScenario<DebugTvPreviewActivity>, host: View, action: Int) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        var windowFocused = false
        var hasTextEditor = false
        var reportedAction: Int? = null
        while (SystemClock.elapsedRealtime() < deadline) {
            var delivered = false
            scenario.onActivity {
                windowFocused = host.hasWindowFocus()
                hasTextEditor = host.onCheckIsTextEditor()
                if (!windowFocused || !hasTextEditor) return@onActivity
                val info = EditorInfo()
                val connection = host.onCreateInputConnection(info) ?: return@onActivity
                reportedAction = info.imeOptions and EditorInfo.IME_MASK_ACTION
                if (reportedAction == action) {
                    delivered = connection.performEditorAction(action)
                }
            }
            if (delivered) return
            SystemClock.sleep(25)
        }
        fail("TV editor did not accept IME action $action: windowFocused=$windowFocused, " +
            "hasTextEditor=$hasTextEditor, reportedAction=$reportedAction")
    }
}
