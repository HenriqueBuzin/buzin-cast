package io.github.jqssun.airplay

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jqssun.airplay.ui.BuzinAbout
import io.github.jqssun.airplay.ui.theme.AirPlayTheme
import io.github.jqssun.airplay.ui.theme.LocalBuzinDark
import io.github.jqssun.airplay.ui.theme.usesDarkAppearance
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Calendar
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Actual preference/Compose/dialog contracts, without binding a receiver. */
@RunWith(AndroidJUnit4::class)
class AppearanceThemeContractTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val setting get() = Prefs.APPEARANCE_THEME
    private lateinit var prefs: SharedPreferences
    private var original: Any? = null
    private var originalPresent = false
    private var previousAccessibilityFlags: Int? = null

    private data class Palette(val dark: Boolean, val primary: Color, val background: Color, val onSurface: Color)
    private val darkPalette = Palette(true, Color(0xFFFF906D), Color(0xFF1A1A1A), Color(0xFFF2F2F2))
    private val lightPalette = Palette(false, Color(0xFFB52E06), Color(0xFFF2F2F2), Color(0xFF1A1A1A))

    @Before fun setup() {
        // AirPlayTheme intentionally obtains the application preferences, so
        // keep its real store and restore only the setting this test owns.
        prefs = context.applicationContext.getSharedPreferences(Prefs.NAME, Context.MODE_PRIVATE)
        originalPresent = prefs.contains(setting.key)
        original = prefs.all[setting.key]
    }

    @Suppress("UNCHECKED_CAST")
    @After fun cleanup() {
        try {
            previousAccessibilityFlags?.let { instrumentation.uiAutomation.restoreContractWindowInspection(it) }
        } finally {
            try {
                if (::prefs.isInitialized) {
                    val edit = prefs.edit()
                    val value = original
                    if (!originalPresent) edit.remove(setting.key) else when (value) {
                        is String -> edit.putString(setting.key, value)
                        is Boolean -> edit.putBoolean(setting.key, value)
                        is Int -> edit.putInt(setting.key, value)
                        is Long -> edit.putLong(setting.key, value)
                        is Float -> edit.putFloat(setting.key, value)
                        is Set<*> -> edit.putStringSet(setting.key, value as Set<String>)
                        else -> error("Unexpected original appearance preference type")
                    }
                    assertTrue("Could not restore appearance preference", edit.commit())
                }
            } finally {
                if (runCatching { Class.forName("org.jacoco.agent.rt.RT") }.isSuccess) DebugCoverage.dump(context)
            }
        }
    }

    private fun await(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            Thread.sleep(30)
        }
        fail("$message; theme=${prefs.all[setting.key]}; ${instrumentation.uiAutomation.failureWindowEvidence()}")
    }

    private fun host(block: (ActivityScenario<DebugTvPreviewActivity>) -> Unit) {
        ActivityScenario.launch<DebugTvPreviewActivity>(Intent(context, DebugTvPreviewActivity::class.java)
            .putExtra("screen", "contract_host")).use(block)
    }

    private fun select(value: String) {
        assertTrue("Rejected a supported theme: $value", setting.write(prefs, value))
        assertTrue("Could not flush theme preference", prefs.edit().commit())
        assertEquals(value, prefs.getString(setting.key, null))
        assertEquals(value, prefs[setting])
    }

    @Composable private fun ObservePalette(sink: AtomicReference<Palette>) {
        val colors = MaterialTheme.colorScheme
        val current = Palette(LocalBuzinDark.current, colors.primary, colors.background, colors.onSurface)
        SideEffect { sink.set(current) }
    }

    @Test fun explicitAndSystemResolutionCoversDayNightUndefinedAndUnknownModes() {
        for (type in listOf(Configuration.UI_MODE_TYPE_NORMAL, Configuration.UI_MODE_TYPE_TELEVISION)) {
            for (night in listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES,
                Configuration.UI_MODE_NIGHT_UNDEFINED, Configuration.UI_MODE_NIGHT_MASK)) {
                val mode = type or night
                assertFalse(usesDarkAppearance(Prefs.THEME_LIGHT, mode))
                assertTrue(usesDarkAppearance(Prefs.THEME_DARK, mode))
                assertEquals(night != Configuration.UI_MODE_NIGHT_NO, usesDarkAppearance(Prefs.THEME_SYSTEM, mode))
                for (invalid in listOf("", "sepia", "Dark")) assertTrue(usesDarkAppearance(invalid, mode))
            }
        }
    }

    @Test fun preferencePersistsOnlySupportedModesAndDoesNotRequireReceiverRestart() {
        assertSame(setting, Prefs.all["appearance_theme"])
        assertFalse("A display preference must not restart the receiver", setting.restart)
        assertTrue(prefs.edit().remove(setting.key).commit())
        assertEquals(Prefs.THEME_DARK, prefs[setting])
        for (value in listOf(Prefs.THEME_LIGHT, Prefs.THEME_DARK, Prefs.THEME_SYSTEM)) {
            assertTrue(setting.valid(value))
            select(value)
            for (invalid in listOf("", "auto", "sepia", "LIGHT")) {
                assertFalse(setting.valid(invalid))
                assertFalse(setting.write(prefs, invalid))
                assertEquals(value, prefs.getString(setting.key, null))
                assertEquals(value, prefs[setting])
            }
        }
        // Old/corrupt string values are interpreted safely without mutating
        // the raw store until the user actually chooses a valid mode.
        assertTrue(prefs.edit().putString(setting.key, "unknown-appearance").commit())
        assertEquals(Prefs.THEME_DARK, prefs[setting])
        assertEquals("unknown-appearance", prefs.getString(setting.key, null))
    }

    @Test fun realMaterialThemeRecomposesLiveWithoutRecreatingActivityOrContent() {
        select(Prefs.THEME_DARK)
        val palette = AtomicReference<Palette>()
        val appearances = AtomicInteger()
        val disposals = AtomicInteger()
        host { scenario ->
            lateinit var initialHost: DebugTvPreviewActivity
            lateinit var configuration: androidx.compose.runtime.MutableState<Configuration>
            scenario.onActivity { activity ->
                initialHost = activity
                // Change only the configuration presented to the actual
                // theme; never modify the emulator's global night setting.
                configuration = mutableStateOf(Configuration(activity.resources.configuration).apply {
                    uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_NO
                })
                activity.setContent {
                    CompositionLocalProvider(LocalConfiguration provides configuration.value) {
                        AirPlayTheme {
                            ObservePalette(palette)
                            DisposableEffect(Unit) {
                                appearances.incrementAndGet()
                                onDispose { disposals.incrementAndGet() }
                            }
                            Surface(Modifier.fillMaxSize()) { Text("Appearance contract") }
                        }
                    }
                }
            }
            fun expect(expected: Palette) {
                await("Material palette did not become $expected (last=${palette.get()})") { palette.get() == expected }
                instrumentation.waitForIdleSync()
                scenario.onActivity { assertSame("Setting recreated the activity", initialHost, it) }
                assertEquals(1, appearances.get())
                assertEquals(0, disposals.get())
            }
            fun night(mode: Int) {
                instrumentation.runOnMainSync {
                    configuration.value = Configuration(configuration.value).apply {
                        uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
                    }
                }
            }
            expect(darkPalette)
            select(Prefs.THEME_LIGHT)
            expect(lightPalette)
            night(Configuration.UI_MODE_NIGHT_YES) // explicit light ignores system night
            expect(lightPalette)
            select(Prefs.THEME_SYSTEM)
            expect(darkPalette)
            night(Configuration.UI_MODE_NIGHT_NO)
            expect(lightPalette)
            night(Configuration.UI_MODE_NIGHT_UNDEFINED)
            expect(darkPalette)
            night(Configuration.UI_MODE_NIGHT_NO)
            expect(lightPalette)
            assertTrue(prefs.edit().putString(setting.key, "invalid-appearance").commit())
            expect(darkPalette)
        }
    }

    private data class Node(val text: String, val desc: String, val bounds: Rect)

    @Suppress("DEPRECATION")
    private fun visibleNodes(): List<Node>? {
        val root = instrumentation.uiAutomation.foregroundContractRoot(context.packageName) ?: return null
        try {
            val nodes = mutableListOf<Node>()
            fun visit(node: AccessibilityNodeInfo) {
                if (Build.VERSION.SDK_INT in 28..33 && !node.refresh()) return
                if (node.isVisibleToUser) nodes += Node(node.text?.toString().orEmpty(),
                    node.contentDescription?.toString().orEmpty(), Rect().also(node::getBoundsInScreen))
                repeat(node.childCount) { index -> node.getChild(index)?.let { child ->
                    try { visit(child) } finally { child.recycle() }
                } }
            }
            visit(root)
            return nodes.takeIf { it.isNotEmpty() }
        } finally { root.recycle() }
    }

    private fun contrastingLogo(bounds: Rect, darkSurface: Boolean): Boolean {
        val bitmap = instrumentation.uiAutomation.takeScreenshot() ?: return false
        try {
            if (bounds.isEmpty || bounds.left < 0 || bounds.top < 0 || bounds.right > bitmap.width || bounds.bottom > bitmap.height) return false
            val pixels = IntArray(bounds.width() * bounds.height())
            bitmap.getPixels(pixels, 0, bounds.width(), bounds.left, bounds.top, bounds.width(), bounds.height())
            var bright = 0; var dark = 0; var orange = 0
            for (pixel in pixels) {
                val r = android.graphics.Color.red(pixel)
                val g = android.graphics.Color.green(pixel)
                val b = android.graphics.Color.blue(pixel)
                val maximum = maxOf(r, g, b); val minimum = minOf(r, g, b)
                if (minimum >= 170 && maximum - minimum <= 32) bright++
                if (maximum <= 105 && maximum - minimum <= 32) dark++
                if (r >= 150 && r - g >= 60 && g - b >= 15) orange++
            }
            val background = if (darkSurface) dark else bright
            val ink = if (darkSurface) bright else dark
            // Transparent official artwork covers a minority of the group.
            // This catches the wrong (near-invisible) variant without tying
            // the test to a particular device's renderer or font hinting.
            return background > pixels.size / 2 && ink > pixels.size / 10 && orange >= 3
        } finally { bitmap.recycle() }
    }

    @Test fun realAboutShowsOneRegisteredLogoWithContrastInBothThemes() {
        select(Prefs.THEME_DARK)
        previousAccessibilityFlags = instrumentation.uiAutomation.enableContractWindowInspection()
        val palette = AtomicReference<Palette>()
        host { scenario ->
            scenario.onActivity { activity -> activity.setContent {
                AirPlayTheme {
                    ObservePalette(palette)
                    BuzinAbout(onDismiss = {})
                }
            } }
            val registered = "Buzin Solutions®"
            val footer = "© ${Calendar.getInstance().get(Calendar.YEAR)} Buzin Solutions LTDA"
            for ((theme, expected) in listOf(Prefs.THEME_DARK to darkPalette, Prefs.THEME_LIGHT to lightPalette)) {
                select(theme)
                await("About did not show one accessible, contrasting registered company lockup in $theme") {
                    if (palette.get() != expected) return@await false
                    val nodes = visibleNodes() ?: return@await false
                    val brand = nodes.filter { it.desc == registered }
                    if (brand.size != 1 || nodes.none { it.text == context.getString(R.string.buzin_maintained_by) }) return@await false
                    if (nodes.any { (it.text.contains("Buzin Solutions") && it.text != footer) || it.text == "®" || it.desc == "®" }) return@await false
                    contrastingLogo(brand.single().bounds, expected.dark)
                }
                instrumentation.waitForIdleSync()
            }
        }
    }
}
