package io.buzincast.fireos3probe;

import java.io.File;
import java.io.IOException;
import java.net.NetworkInterface;
import java.security.SecureRandom;
import java.util.Enumeration;
import java.util.Locale;

/** Select one stable identity for both native RTSP and mDNS, on the session worker. */
public final class LegacyAirPlayIdentity {
    public interface Source { LegacyAirPlayIdentity resolve() throws IOException; }
    public interface Save { void fallback(String address); }
    interface Hardware { byte[] first() throws IOException; }
    final File key;
    final String address;

    LegacyAirPlayIdentity(File key,String address) {
        this.key=key;
        this.address=address;
    }

    public static LegacyAirPlayIdentity resolve(File directory,String saved,Save store) throws IOException {
        return resolve(directory,saved,store,LegacyAirPlayIdentity::firstHardware);
    }

    static LegacyAirPlayIdentity resolve(File directory,String saved,Save store,Hardware hardware) throws IOException {
        File published=new File(directory,"airplay.pem");
        File earlierPreview=new File(directory,"receiver.key");
        // Earlier preview installs used only a private per-install address. Keep
        // that pair together. A published install always owns airplay.pem.
        boolean preview=!published.exists() && earlierPreview.exists();
        File key=preview?earlierPreview:published;
        if(key.exists() && (!key.isFile() || !key.canRead() || key.length()==0))
            throw new IOException("Existing AirPlay identity is unavailable");
        if(!preview) {
            byte[] hardwareAddress=null;
            try {
                hardwareAddress=hardware.first();
            } catch(IOException | RuntimeException unavailable) {
                // Interface enumeration can also fail inside a vendor network provider.
            }
            if(usable(hardwareAddress))return new LegacyAirPlayIdentity(key,format(hardwareAddress));
        }
        if(saved!=null && saved.matches("[0-9A-Fa-f]{2}(:[0-9A-Fa-f]{2}){5}") &&
                !"00:00:00:00:00:00".equals(saved) && !"02:00:00:00:00:00".equals(saved))
            return new LegacyAirPlayIdentity(key,saved.toUpperCase(Locale.US));
        byte[] mac=new byte[6];
        new SecureRandom().nextBytes(mac);
        mac[0]=(byte)((mac[0]&0xf0)|0x0a);
        String value=format(mac);
        store.fallback(value.toLowerCase(Locale.US));
        return new LegacyAirPlayIdentity(key,value);
    }

    private static byte[] firstHardware() throws IOException {
        Enumeration<NetworkInterface> interfaces=NetworkInterface.getNetworkInterfaces();
        while(interfaces!=null && interfaces.hasMoreElements()) {
            NetworkInterface iface=interfaces.nextElement();
            if(!eligible(iface.getName()))continue;
            byte[] mac=iface.getHardwareAddress();
            if(usable(mac))return mac;
        }
        return null;
    }
    static boolean eligible(String name) {
        return name!=null && (name.startsWith("wlan") || name.startsWith("eth"));
    }
    static boolean usable(byte[] mac) {
        if(mac==null || mac.length!=6)return false;
        if(mac[0]!=0 && mac[0]!=2)return true;
        for(int i=1;i<mac.length;i++)if(mac[i]!=0)return true;
        return false;
    }
    private static String format(byte[] mac) {
        return String.format(Locale.US,"%02X:%02X:%02X:%02X:%02X:%02X",mac[0]&255,mac[1]&255,
            mac[2]&255,mac[3]&255,mac[4]&255,mac[5]&255);
    }
}
