package io.github.jqssun.airplay

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.os.Build

/**
 * Request fresh accessibility data before polling a rendered contract.
 *
 * Android 10–13 do not expose UiAutomation.clearCache(). AOSP's public
 * setServiceInfo() invalidates the interaction cache, including descendants;
 * reapply the existing settings without changing flags or assertions.
 */
internal fun UiAutomation.invalidateContractCache() {
    if (Build.VERSION.SDK_INT >= 34) {
        check(clearCache()) { "Could not invalidate the accessibility cache" }
    } else if (Build.VERSION.SDK_INT in 29..33) {
        serviceInfo = requireNotNull(serviceInfo)
    }
}


/** Preserve the foreground window identity before ActivityScenario tears down a failed UI test. */
@Suppress("DEPRECATION")
internal fun UiAutomation.failureWindowEvidence(): String = runCatching {
    val info = requireNotNull(serviceInfo)
    val flags = info.flags
    try {
        info.flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        serviceInfo = info
        val active = rootInActiveWindow?.let { root ->
            try { "${root.packageName}/${root.className} children=${root.childCount}" }
            finally { root.recycle() }
        }
        val interactive = windows
        try {
            val descriptions = interactive.map { window ->
                val owner = window.root?.let { root ->
                    try { "${root.packageName}/${root.className} children=${root.childCount}" }
                    finally { root.recycle() }
                }
                val title = if (Build.VERSION.SDK_INT >= 24) window.title else null
                "type=${window.type}, focused=${window.isFocused}, active=${window.isActive}, title=$title, owner=$owner"
            }
            "activeRoot=$active; interactiveWindows=$descriptions"
        } finally { interactive.forEach { it.recycle() } }
    } finally {
        info.flags = flags
        serviceInfo = info
    }
}.getOrElse { "window evidence unavailable: ${it.javaClass.simpleName}: ${it.message}" }
