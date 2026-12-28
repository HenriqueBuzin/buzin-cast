package io.buzincast.fireos3probe;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.SocketException;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class LegacyNetworkTest {
    private static LegacyNetwork network(String name,String address,int prefix) throws Exception {
        return new LegacyNetwork((Inet4Address)InetAddress.getByName(address),prefix,name);
    }
    @Test public void wiredLanRemainsAvailableWithoutWifiButNeverSubstitutesForUsb() throws Exception {
        LegacyNetwork wired=network("eth0","10.0.0.11",24);
        LegacyNetwork wifi=network("wlan0","192.168.1.20",24);
        assertEquals(wired,LegacyNetwork.choose(Arrays.asList(wired),null,false));
        assertEquals(wired,LegacyNetwork.choose(Arrays.asList(wired),wifi,false));
        assertEquals(wired,LegacyNetwork.choose(Arrays.asList(wifi,wired),wired,false));
        assertThrows(SocketException.class,()->LegacyNetwork.choose(Arrays.asList(wired),wired,true));
    }
    @Test public void usbUsesCurrentInterfaceNamesAndNeverRetainsWifi() throws Exception {
        LegacyNetwork wifi=network("wlan0","192.168.1.20",24);
        LegacyNetwork tether=network("usb0","192.168.42.1",24);
        LegacyNetwork rndis=network("rndis1","192.168.43.1",24);
        LegacyNetwork ncm=network("ncm2","169.254.2.3",16);
        List<LegacyNetwork> candidates=Arrays.asList(wifi,tether,rndis,ncm);
        assertEquals(wifi,LegacyNetwork.choose(candidates,wifi,false));
        assertEquals(ncm,LegacyNetwork.choose(candidates,wifi,true));
        assertEquals(tether,LegacyNetwork.choose(candidates,tether,true));
        assertEquals(rndis,LegacyNetwork.choose(candidates,rndis,true));
        assertThrows(SocketException.class,()->LegacyNetwork.choose(Arrays.asList(wifi),wifi,true));
        assertThrows(SocketException.class,()->LegacyNetwork.choose(Arrays.asList(ncm),null,false));
    }
    @Test public void usbCannotUseLoopbackOrLookalikeNamesAndInvalidPrefix() throws Exception {
        assertTrue(LegacyNetwork.usbInterface("usb12"));
        assertTrue(LegacyNetwork.usbInterface("rndis0"));
        assertTrue(LegacyNetwork.usbInterface("ncm3"));
        assertFalse(LegacyNetwork.usbInterface("usb"));
        assertFalse(LegacyNetwork.usbInterface("wlan0"));
        assertFalse(LegacyNetwork.usbInterface("usb0evil"));
        assertFalse(LegacyNetwork.usbInterface(null));
        List<LegacyNetwork> invalid=Arrays.asList(network("usb0","127.0.0.1",8),
            network("usb1","0.0.0.0",24),network("rndis0","224.0.0.251",24),
            network("ncm0","192.168.42.1",0),network("usb0evil","192.168.42.2",24));
        assertThrows(SocketException.class,()->LegacyNetwork.choose(invalid,null,true));
    }
}
