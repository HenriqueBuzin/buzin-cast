package io.github.jqssun.airplay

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
