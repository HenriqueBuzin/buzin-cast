package io.buzincast.fireos3probe;

import android.content.Context;
import android.net.wifi.WifiManager;

/** A wired TV may expose multicast-capable interfaces without a Wi-Fi service. */
public final class LegacyMulticast {
    private LegacyMulticast() {}

    public static WifiManager.MulticastLock acquire(Context context,String tag) {
        WifiManager wifi=(WifiManager)context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if(wifi==null)return null;
        WifiManager.MulticastLock lock=wifi.createMulticastLock(tag);
        lock.setReferenceCounted(false);
        lock.acquire();
        return lock;
    }
}
