package io.buzincast.fireos3probe;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.Collections;
import java.util.List;
import java.util.ArrayList;

/** A single local IPv4 interface; no guessed addresses or host identifiers. */
public final class LegacyNetwork {
    public final Inet4Address address;
    public final int prefix;
    public final String interfaceName;
    LegacyNetwork(Inet4Address address,int prefix,String interfaceName) {this.address=address;this.prefix=prefix;this.interfaceName=interfaceName;}

    public static LegacyNetwork select() throws IOException {return select(null);}
    public static LegacyNetwork select(LegacyNetwork preferred) throws IOException {
        return select(preferred,false);
    }
    public static LegacyNetwork select(LegacyNetwork preferred,boolean usbOnly) throws IOException {
        List<LegacyNetwork> candidates=new ArrayList<>();
        java.util.Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
        if (interfaces != null) for (NetworkInterface network : Collections.list(interfaces)) {
            if (!network.isUp() || network.isLoopback() || !network.supportsMulticast() || usbOnly && !usbInterface(network.getName())) continue;
            for (InterfaceAddress candidate : network.getInterfaceAddresses()) {
                if (candidate.getAddress() instanceof Inet4Address && candidate.getNetworkPrefixLength() > 0 && candidate.getNetworkPrefixLength() <= 32) {
                    LegacyNetwork value=new LegacyNetwork((Inet4Address)candidate.getAddress(),candidate.getNetworkPrefixLength(),network.getName());
                    candidates.add(value);
                }
            }
        }
        return choose(candidates,preferred,usbOnly);
    }
    /** Same interface names as the current app's USB mDNS responder. */
    static boolean usbInterface(String name) {return name!=null && name.matches("(usb|rndis|ncm)[0-9]+");}
    static LegacyNetwork choose(List<LegacyNetwork> candidates,LegacyNetwork preferred,boolean usbOnly) throws IOException {
        List<LegacyNetwork> eligible=new ArrayList<>();
        for(LegacyNetwork candidate:candidates) {
            if(candidate.prefix<1 || candidate.prefix>32 || candidate.address.isAnyLocalAddress() ||
                    candidate.address.isLoopbackAddress() || candidate.address.isMulticastAddress())continue;
            if(usbOnly?!usbInterface(candidate.interfaceName):!candidate.address.isSiteLocalAddress())continue;
            if(candidate.equals(preferred))return candidate;
            eligible.add(candidate);
        }
        if(eligible.isEmpty())throw new SocketException(usbOnly?"No multicast-capable USB IPv4 interface is available":"No multicast-capable local IPv4 interface is available");
        Collections.sort(eligible,(a,b)->a.fingerprint().compareTo(b.fingerprint()));
        return eligible.get(0);
    }
    public String fingerprint() {return interfaceName+":"+address.getHostAddress()+"/"+prefix;}
    @Override public boolean equals(Object other) {return other instanceof LegacyNetwork && fingerprint().equals(((LegacyNetwork)other).fingerprint());}
    @Override public int hashCode() {return fingerprint().hashCode();}
}
