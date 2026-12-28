package io.buzincast.legacy

import android.content.SharedPreferences
import io.github.jqssun.airplay.Prefs
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test

class LegacySettingChangesTest {
    private val stored = mutableMapOf<String, Any>()
    private val pending = mutableMapOf<String, Any>()
    private val prefs = Proxy.newProxyInstance(
        javaClass.classLoader, arrayOf(SharedPreferences::class.java, SharedPreferences.Editor::class.java)
    ) { proxy, method, args ->
        when (method.name) {
            "getAll" -> stored.toMap()
            "edit" -> proxy
            "putString", "putBoolean", "putInt" -> {
                val values = requireNotNull(args)
                pending[values[0] as String] = requireNotNull(values[1])
                proxy
            }
            "apply" -> { stored.putAll(pending); pending.clear(); null }
            else -> error("Unexpected preference call ${method.name}")
        }
    } as SharedPreferences

    @Test fun sharedWriterNotifiesOnlyActiveListenersAfterAValidatedChange() {
        val events = mutableListOf<Triple<String, Any?, Boolean>>()
        val listener = LegacySettingChanges.Listener { key, restart ->
            events.add(Triple(key, stored[key], restart))
        }
        // A broadcast with no running UI or service still persists its value.
        assertTrue(Prefs.SERVER_NAME.write(prefs, "Receiver"))
        LegacySettingChanges.register(listener)
        try {
            assertTrue(Prefs.SERVER_NAME.write(prefs, "Receiver"))
            assertFalse(Prefs.MAX_FPS.write(prefs, 0))
            assertFalse(Prefs.SERVER_NAME.write(prefs, " "))
            assertTrue(events.isEmpty())
            assertTrue(Prefs.MAX_FPS.write(prefs, 24))
            assertTrue(Prefs.SYNC_CLIENT_VOLUME.write(prefs, false))
            assertTrue(Prefs.SERVER_NAME.write(prefs, "Receiver2"))
        } finally {
            LegacySettingChanges.unregister(listener)
        }
        assertTrue(Prefs.MAX_FPS.write(prefs, 30))
        assertEquals(30, stored["max_fps"])
        assertEquals(listOf(
            Triple("max_fps", 24, true),
            Triple("sync_client_volume", false, false),
            Triple("server_name", "Receiver2", true)
        ), events)
    }
}
