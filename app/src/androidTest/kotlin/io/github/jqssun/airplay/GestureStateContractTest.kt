package io.github.jqssun.airplay

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.unit.IntSize
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jqssun.airplay.audio.VolumeBroadcast
import io.github.jqssun.airplay.ui.gestures.*
import io.github.jqssun.airplay.viewmodel.MainViewModel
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
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** State contracts exercise production gesture logic without binding a receiver. */
@RunWith(AndroidJUnit4::class)
class GestureStateContractTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private lateinit var root: File
    private lateinit var model: MainViewModel
    private lateinit var store: ViewModelStore
    private lateinit var scope: CoroutineScope

    private class IsolatedApplication(base: Context) : Application() {
        init { attachBaseContext(base) }
    }

    @Before fun setup() {
        root = File(context.cacheDir, "gesture-contract-${System.nanoTime()}").apply { mkdirs() }
        val isolated = object : ContextWrapper(context) {
            override fun getFilesDir() = root
            override fun getCacheDir() = root
            override fun getSharedPreferences(name: String, mode: Int) =
                super.getSharedPreferences("gesture-contract", mode)
        }
        instrumentation.runOnMainSync {
            store = ViewModelStore()
            model = MainViewModel(IsolatedApplication(isolated))
            store.put("gesture", model)
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        }
    }

    @After fun cleanup() {
        instrumentation.runOnMainSync { scope.cancel(); store.clear() }
        context.getSharedPreferences("gesture-contract", Context.MODE_PRIVATE).edit().clear().commit()
        root.deleteRecursively()
        if (runCatching { Class.forName("org.jacoco.agent.rt.RT") }.isSuccess) DebugCoverage.dump(context)
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> state(name: String, value: T) {
        val flow = MainViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }.get(model)
        (flow as MutableStateFlow<T>).value = value
    }

    private fun change(x: Float, y: Float = 0f) = PointerInputChange(
        id = PointerId(1), uptimeMillis = 1, position = Offset(x, y), pressed = true,
        previousUptimeMillis = 0, previousPosition = Offset.Zero, previousPressed = true,
        isInitiallyConsumed = false,
    )

    private fun await(message: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            var satisfied = false
            instrumentation.runOnMainSync { satisfied = condition() }
            if (satisfied) return
            Thread.sleep(20)
        }
        fail(message)
    }

    @Test fun systemVolumePanelRecognizesHeadsetsAndIgnoresOtherOutputs() {
        for (type in listOf(
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_USB_HEADSET,
        )) {
            assertTrue("Headset output type $type was ignored", isHeadsetOutput(type))
        }
        for (type in listOf(
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_HDMI,
            AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_UNKNOWN,
        )) {
            assertFalse("Non-headset output type $type opened the system panel", isHeadsetOutput(type))
        }
    }

    @Test fun legacyHeadsetRoutingStopsAtTheFirstConnectedOutput() {
        val routes = listOf("wired", "A2DP", "SCO")
        for (connected in routes + listOf(null)) {
            val queried = mutableListOf<String>()
            fun read(route: String): Boolean {
                queried += route
                return route == connected
            }
            assertEquals(connected != null, isLegacyHeadsetConnected(
                wired = { read("wired") }, a2dp = { read("A2DP") }, sco = { read("SCO") },
            ))
            val expected = if (connected == null) routes else routes.take(routes.indexOf(connected) + 1)
            assertEquals(expected, queried)
        }
    }

    @Test fun unavailableTimelineRejectsTapSeekDragAndZoom() {
        instrumentation.runOnMainSync {
            val tap = TapGestureState(model, scope)
            val seek = SeekGestureState(model)
            val zoom = ZoomState(model, scope)
            for (duration in listOf(0L, -1L)) {
                state("_videoDurationMs", duration)
                tap.handleDoubleTap(Offset.Zero, IntSize(1000, 1000))
                seek.onDragStart(Offset.Zero)
                seek.onDrag(change(100f), 100f)
                seek.onSeek(5000)
                seek.onSeekEnd()
                zoom.onZoom(2f)
                assertEquals(0L, tap.seekMillis)
                assertNull(seek.startPositionMs)
                assertNull(seek.targetPositionMs)
                assertNull(seek.seekAmountMs)
                assertEquals(1f, zoom.zoom, 0f)
                assertFalse(zoom.isZooming)
            }
        }
    }

    @Test fun doubleTapAccumulatesOneDirectionAndRestartsAfterDirectionChange() {
        lateinit var tap: TapGestureState
        instrumentation.runOnMainSync {
            state("_videoDurationMs", 100_000L)
            state("_videoPlaybackActive", true)
            tap = TapGestureState(model, scope)
            val size = IntSize(1000, 1000)
            for ((x, expected) in listOf(100f to -10_000L, 349f to -20_000L,
                651f to 10_000L, 900f to 20_000L, 0f to -10_000L)) {
                tap.handleDoubleTap(Offset(x, 0f), size)
                assertEquals(expected, tap.seekMillis)
            }
            assertTrue(model.videoPlaying.value)
            tap.handleDoubleTap(Offset(350f, 0f), size)
            assertFalse(model.videoPlaying.value)
            tap.handleDoubleTap(Offset(650f, 0f), size)
            assertTrue(model.videoPlaying.value)
            assertEquals("Center tap changed the seek indicator", -10_000L, tap.seekMillis)
            assertEquals("Gesture unexpectedly opened transport controls", 0L, model.videoOverlayTick.value)
        }
        await("Seek indicator did not expire") { tap.seekMillis == 0L }
    }

    @Test fun seekbarClampsTargetsAndResumesAnExistingScrub() {
        instrumentation.runOnMainSync {
            state("_videoDurationMs", 100_000L)
            state("_videoPositionMs", 20_000L)
            val seek = SeekGestureState(model)
            assertNull(seek.seekAmountMs)
            seek.onSeek(-100)
            assertEquals(20_000L, seek.startPositionMs)
            assertEquals(0L, seek.targetPositionMs)
            assertEquals(-20_000L, seek.seekAmountMs)
            assertEquals(0L, model.videoScrubPositionMs.value)
            seek.onSeek(200_000)
            assertEquals(100_000L, seek.targetPositionMs)
            assertEquals(80_000L, seek.seekAmountMs)
            seek.onSeekEnd()
            assertNull(seek.startPositionMs)
            assertNull(seek.targetPositionMs)
            assertNull(seek.seekAmountMs)
            seek.onDragStart(Offset(100f, 0f))
            assertEquals("New drag ignored the pending scrub target", 100_000L, seek.startPositionMs)
            seek.onSeekEnd()
            seek.onSeekEnd()
        }
    }

    @Test fun dragSeeksRelativeToItsStartAndRejectsMotionBeyondTimelineEnds() {
        instrumentation.runOnMainSync {
            state("_videoDurationMs", 100_000L)
            state("_videoPositionMs", 20_000L)
            val seek = SeekGestureState(model)
            seek.onDrag(change(500f), 500f)
            assertNull(seek.targetPositionMs)
            seek.onDragStart(Offset(100f, 0f))
            assertNull(seek.seekAmountMs)
            seek.onDrag(change(300f), 200f)
            assertEquals(30_000L, seek.targetPositionMs)
            seek.onDrag(change(-1000f), -1300f)
            assertEquals(0L, seek.targetPositionMs)
            state("_videoPositionMs", 0L)
            seek.onDrag(change(1000f), -1f)
            assertEquals(0L, seek.targetPositionMs)
            seek.onDrag(change(1000f), 1f)
            assertEquals(65_000L, seek.targetPositionMs)
            state("_videoPositionMs", 100_000L)
            seek.onDrag(change(-1000f), 1f)
            assertEquals(65_000L, seek.targetPositionMs)
            seek.onDrag(change(-100f), -1f)
            assertEquals(10_000L, seek.targetPositionMs)
            state("_videoDurationMs", 0L)
            seek.onDrag(change(1000f), 1f)
            assertEquals(10_000L, seek.targetPositionMs)
            seek.onSeekEnd()
        }
    }

    @Test fun zoomClampsCyclesAllScalesResetsAndExpiresItsIndicator() {
        lateinit var zoom: ZoomState
        instrumentation.runOnMainSync {
            state("_videoDurationMs", 100_000L)
            zoom = ZoomState(model, scope)
            zoom.onZoom(2f)
            assertTrue(zoom.isZooming)
            assertEquals(2f, zoom.zoom, 0f)
            zoom.onZoom(100f)
            assertEquals(4f, zoom.zoom, 0f)
            zoom.onZoom(0.001f)
            assertEquals(0.25f, zoom.zoom, 0f)
            zoom.onZoomEnd()
            assertFalse(zoom.isZooming)
            for (expected in listOf(VideoContentScale.STRETCH, VideoContentScale.CROP,
                VideoContentScale.HUNDRED_PERCENT, VideoContentScale.BEST_FIT)) {
                zoom.switchToNextContentScale()
                assertEquals(expected, zoom.contentScale)
                assertEquals(1f, zoom.zoom, 0f)
                assertTrue(zoom.showContentScaleIndicator)
            }
            zoom.onZoom(3f)
            zoom.switchToNextContentScale()
            zoom.reset()
            assertEquals(VideoContentScale.BEST_FIT, zoom.contentScale)
            assertEquals(1f, zoom.zoom, 0f)
            assertFalse(zoom.isZooming)
            assertFalse("A new session must clear the previous scale indicator immediately", zoom.showContentScaleIndicator)
            zoom.switchToNextContentScale()
            assertEquals(VideoContentScale.STRETCH, zoom.contentScale)
            assertTrue(zoom.showContentScaleIndicator)
        }
        await("Content scale indicator did not expire") { !zoom.showContentScaleIndicator }
    }

    @Test fun systemVolumeBroadcastUpdatesOnlyWhileTheGestureControlIsMounted() {
        val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val stream = AudioManager.STREAM_MUSIC
        val max = manager.getStreamMaxVolume(stream)
        val original = manager.getStreamVolume(stream)
        assertTrue("Expected an adjustable media stream", max > 2 && !manager.isVolumeFixed)
        val events = LinkedBlockingQueue<Int>()
        val observer = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == VolumeBroadcast.ACTION &&
                    intent.getIntExtra(VolumeBroadcast.EXTRA_STREAM_TYPE, -1) == stream) {
                    events.offer(intent.getIntExtra(VolumeBroadcast.EXTRA_VALUE, -1))
                }
            }
        }
        val unregisters = AtomicInteger()
        val retiredReceiver = AtomicReference<BroadcastReceiver>()
        val owner = object : ContextWrapper(context) {
            override fun unregisterReceiver(receiver: BroadcastReceiver) {
                super.unregisterReceiver(receiver)
                retiredReceiver.set(receiver)
                unregisters.incrementAndGet()
            }
        }
        val mounted = mutableStateOf(true)
        val compositionCount = AtomicInteger()
        fun changeVolume(index: Int) {
            assertNotEquals("The requested volume must generate a fresh broadcast",
                index, manager.getStreamVolume(stream))
            events.clear()
            instrumentation.runOnMainSync { manager.setStreamVolume(stream, index, 0) }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (System.nanoTime() < deadline) {
                if (events.poll(100, TimeUnit.MILLISECONDS) == index) {
                    assertEquals(index, manager.getStreamVolume(stream))
                    instrumentation.waitForIdleSync()
                    return
                }
            }
            fail("Android did not broadcast media volume index $index")
        }
        ContextCompat.registerReceiver(context, observer, IntentFilter(VolumeBroadcast.ACTION),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            if (original != 1) changeVolume(1)
            lateinit var volume: ServerVolumeState
            val intent = Intent(context, DebugTvPreviewActivity::class.java)
                .putExtra("screen", "contract_host").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ActivityScenario.launch<DebugTvPreviewActivity>(intent).use { scenario ->
                scenario.onActivity { activity ->
                    volume = ServerVolumeState(owner)
                    assertEquals(100 / max, volume.percentage)
                    activity.setContent {
                        if (mounted.value) {
                            DisposableEffect(volume) {
                                val registration = volume.handleLifecycle(this)
                                compositionCount.incrementAndGet()
                                onDispose { registration.dispose() }
                            }
                        }
                    }
                }
                await("Volume receiver did not mount") { compositionCount.get() == 1 }
                changeVolume(2)
                await("Mounted volume state missed an actual Android broadcast") {
                    volume.percentage == 200 / max
                }
                scenario.onActivity { mounted.value = false }
                await("Removing the control did not unregister its receiver") { unregisters.get() == 1 }
                changeVolume(1)
                instrumentation.runOnMainSync {
                    assertEquals("Unmounted state still reacted to Android volume changes",
                        200 / max, volume.percentage)
                    // The real stream and cached volume now differ. Exercise the
                    // receiver's own guard independently of Android's intent filter.
                    requireNotNull(retiredReceiver.get()).onReceive(owner, Intent(Intent.ACTION_TIME_CHANGED))
                    assertEquals("An unrelated event synchronized the cached volume",
                        200 / max, volume.percentage)
                    volume.sync()
                    assertEquals(100 / max, volume.percentage)
                }
                scenario.onActivity { mounted.value = true }
                await("Volume receiver did not remount") { compositionCount.get() == 2 }
                changeVolume(2)
                await("Remounted volume state missed the next real broadcast") {
                    volume.percentage == 200 / max
                }
            }
            await("Activity destruction left the remounted volume receiver registered") { unregisters.get() == 2 }
        } finally {
            try { context.unregisterReceiver(observer) }
            finally { instrumentation.runOnMainSync { manager.setStreamVolume(stream, original, 0) } }
        }
    }

    @Test fun windowBrightnessAcceptsBothLimitsAndFallsBackForOutOfRangeOverrides() {
        val intent = Intent(context, DebugTvPreviewActivity::class.java)
            .putExtra("screen", "contract_host").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<DebugTvPreviewActivity>(intent).use { scenario ->
            scenario.onActivity { activity ->
                val window = activity.window
                val attributes = window.attributes
                val original = attributes.screenBrightness
                try {
                    // Read the live LayoutParams without submitting invalid values
                    // to WindowManager or changing the device's brightness setting.
                    attributes.screenBrightness = 0f
                    assertEquals(0, BrightnessState(window).percentage)
                    attributes.screenBrightness = 1f
                    assertEquals(100, BrightnessState(window).percentage)
                    for (overrideValue in listOf(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE, 1.25f)) {
                        attributes.screenBrightness = overrideValue
                        val system = Settings.System.getFloat(activity.contentResolver,
                            Settings.System.SCREEN_BRIGHTNESS, 127.5f)
                        assertEquals("Invalid override $overrideValue replaced the system brightness",
                            (system / 255f * 100).toInt(), BrightnessState(window).percentage)
                    }
                } finally { attributes.screenBrightness = original }
            }
        }
    }

    @Test fun verticalGesturesClampBrightnessAndVolumeAndExpireTheirIndicator() {
        val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val original = manager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val intent = Intent(context, DebugTvPreviewActivity::class.java).putExtra("screen", "contract_host").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            ActivityScenario.launch<DebugTvPreviewActivity>(intent).use { activity ->
                lateinit var gesture: VolumeAndBrightnessGestureState
                activity.onActivity { target ->
                    val brightness = BrightnessState(target.window)
                    brightness.update(50)
                    assertEquals(0.5f, target.window.attributes.screenBrightness, 0f)
                    assertEquals(50, BrightnessState(target.window).percentage)
                    brightness.clearOverride()
                    assertEquals(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE, target.window.attributes.screenBrightness, 0f)
                    assertTrue(BrightnessState(target.window).percentage in 0..100)
                    brightness.update(50)
                    val volume = ServerVolumeState(context)
                    volume.update(-10)
                    assertEquals(0, volume.percentage)
                    volume.update(110)
                    assertEquals(100, volume.percentage)
                    volume.adjust(false)
                    volume.adjust(true)
                    volume.sync()
                    assertEquals(manager.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 /
                        manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC), volume.percentage)
                    gesture = VolumeAndBrightnessGestureState(volume, brightness, scope)
                    gesture.onDrag(change(0f, 10f), 10f)
                    assertNull(gesture.activeGesture)
                    gesture.onDragStart(Offset(100f, 1000f), IntSize(1000, 1000))
                    assertEquals(VerticalGesture.BRIGHTNESS, gesture.activeGesture)
                    gesture.onDrag(change(100f, -2000f), -3000f)
                    assertEquals(100, brightness.percentage)
                    gesture.onDrag(change(100f, 4000f), 3000f)
                    assertEquals(0, brightness.percentage)
                    gesture.onDragEnd()
                    gesture.onDragStart(Offset(500f, 1000f), IntSize(1000, 1000))
                    assertEquals(VerticalGesture.VOLUME, gesture.activeGesture)
                    gesture.onDrag(change(500f, -2000f), -3000f)
                    assertEquals(100, volume.percentage)
                    gesture.onDrag(change(500f, 4000f), 3000f)
                    assertEquals(0, volume.percentage)
                    gesture.onDragEnd()
                    gesture.onDragEnd()
                    val withoutBrightness = VolumeAndBrightnessGestureState(volume, null, scope)
                    withoutBrightness.onDragStart(Offset.Zero, IntSize(1000, 1000))
                    withoutBrightness.onDrag(change(0f, 1000f), 1000f)
                    assertNull(withoutBrightness.activeGesture)
                }
                await("Vertical gesture indicator did not expire") { gesture.activeGesture == null }
            }
        } finally { manager.setStreamVolume(AudioManager.STREAM_MUSIC, original, 0) }
    }
}
