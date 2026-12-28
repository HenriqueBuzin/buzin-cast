package io.github.jqssun.airplay

import android.content.Context
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Actual platform display inventory and the absent-display resource fallback. */
@RunWith(AndroidJUnit4::class)
class DisplayContractTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Suppress("DEPRECATION")
    @Test fun physicalPanelUsesTheActualDisplayAndMissingDisplayUsesResourceMetrics() {
        val manager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val primary = requireNotNull(manager.getDisplay(Display.DEFAULT_DISPLAY))
        val expected = if (Build.VERSION.SDK_INT >= 23) {
            val mode = primary.mode
            mode.physicalWidth to mode.physicalHeight
        } else {
            val point = Point().also(primary::getRealSize)
            point.x to point.y
        }
        assertTrue(expected.first > 0 && expected.second > 0)
        assertEquals(expected, context.realDisplaySize())
        // Query an actual absent display ID; do not invent a fake Display.
        val absent = manager.getDisplay(Int.MAX_VALUE)
        assertNull(absent)
        val metrics = context.resources.displayMetrics
        assertTrue(metrics.widthPixels > 0 && metrics.heightPixels > 0)
        assertEquals(metrics.widthPixels to metrics.heightPixels, context.realDisplaySize(absent))
    }

    @After fun checkpoint() {
        if (runCatching { Class.forName("org.jacoco.agent.rt.RT") }.isSuccess) DebugCoverage.dump(context)
    }
}
