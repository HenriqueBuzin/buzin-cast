package io.github.jqssun.airplay

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.os.Build
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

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


/** Inspect the same foreground windows used by the successful settings/gesture contracts. */
internal fun UiAutomation.enableContractWindowInspection(): Int {
    val info = requireNotNull(serviceInfo)
    val original = info.flags
    info.flags = original or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
        AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
    serviceInfo = info
    return original
}

internal fun UiAutomation.restoreContractWindowInspection(flags: Int) {
    serviceInfo = requireNotNull(serviceInfo).apply { this.flags = flags }
}

/** Return a freshly queried root owned by this app's active/focused foreground window.
 * The caller owns the returned node. Never inspect arbitrary background windows.
 */
@Suppress("DEPRECATION")
internal fun UiAutomation.foregroundContractRoot(
    packageName: String,
    requireActiveAndFocused: Boolean = false,
): AccessibilityNodeInfo? {
    invalidateContractCache()
    fun valid(root: AccessibilityNodeInfo) =
        root.refresh() && root.packageName?.toString() == packageName && root.childCount > 0

    val currentWindows = windows
    try {
        for (window in currentWindows.sortedByDescending { it.isFocused }) {
            if (!window.isActive && !window.isFocused) continue
            if (requireActiveAndFocused && (!window.isActive || !window.isFocused)) continue
            val root = window.root ?: continue
            if (valid(root)) return root
            root.recycle()
        }
    } finally { currentWindows.forEach { it.recycle() } }
    if (requireActiveAndFocused) return null
    // Older releases can briefly omit their active window from getWindows.
    val root = rootInActiveWindow ?: return null
    if (valid(root)) return root
    root.recycle()
    return null
}

@Suppress("DEPRECATION")
private fun AccessibilityNodeInfo.contractTreeEvidence(): String {
    val nodes = mutableListOf<String>()
    fun visit(node: AccessibilityNodeInfo, depth: Int) {
        if (nodes.size >= 24 || depth >= 10) return
        val bounds = Rect().also(node::getBoundsInScreen)
        nodes += "depth=$depth ${node.className} visible=${node.isVisibleToUser} bounds=$bounds " +
            "children=${node.childCount} text=${!node.text.isNullOrEmpty()} desc=${!node.contentDescription.isNullOrEmpty()}"
        for (index in 0 until node.childCount) {
            if (nodes.size >= 24) break
            node.getChild(index)?.let { child -> try { visit(child, depth + 1) } finally { child.recycle() } }
        }
    }
    visit(this, 0)
    return nodes.joinToString("; ")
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
            try { "${root.packageName}/${root.className} children=${root.childCount}; tree=[${root.contractTreeEvidence()}]" }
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
