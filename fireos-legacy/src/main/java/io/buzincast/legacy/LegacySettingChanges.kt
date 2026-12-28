package io.buzincast.legacy

import android.content.SharedPreferences

/** Main-thread notifications for writes from the DUMP-protected SettingsReceiver.
 * A broadcast to a stopped app must only persist the setting. Neither the service
 * nor the activity is started by this bridge. In-app controls already issue their
 * own commands through LegacyPreferences and don't notify this bridge.
 */
object LegacySettingChanges {
    fun interface Listener {
        fun changed(key: String, restart: Boolean)
    }

    private val listeners = mutableSetOf<Listener>()

    @JvmStatic fun register(listener: Listener) { listeners.add(listener) }
    @JvmStatic fun unregister(listener: Listener) { listeners.remove(listener) }

    fun write(prefs: SharedPreferences, key: String, value: Any, restart: Boolean,
              store: SharedPreferences.Editor.() -> Unit) {
        if (prefs.all[key] == value) return
        val editor = prefs.edit()
        editor.store()
        editor.apply()
        listeners.toList().forEach { it.changed(key, restart) }
    }
}
