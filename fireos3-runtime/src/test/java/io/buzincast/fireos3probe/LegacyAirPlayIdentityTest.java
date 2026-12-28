package io.buzincast.fireos3probe;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.SocketException;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import static org.junit.Assert.*;

public class LegacyAirPlayIdentityTest {
    private static final String SAVED="aa:00:cc:dd:ee:01";
    private static final byte[] HARDWARE={0,0x12,(byte)0xab,0x34,(byte)0xff,0x56};
    private static final LegacyAirPlayIdentity.Save NO_WRITE=address->{throw new AssertionError("unexpected write");};

    private static final class Install implements AutoCloseable {
        final File root,app,preview;
        Install() throws IOException {
            root=File.createTempFile("receiver-identity-",".tmp");
            assertTrue(root.delete());assertTrue(root.mkdir());
            app=new File(root,"airplay.pem");preview=new File(root,"receiver.key");
        }
        void existing(File file) throws IOException {
            try(FileOutputStream out=new FileOutputStream(file)) {out.write(1);}
        }
        @Override public void close() {
            if(app.exists())assertTrue(app.delete());
            if(preview.exists())assertTrue(preview.delete());
            assertTrue(root.delete());
        }
    }

    @Test public void publishedInstallUsesItsOwnFileAndFirstUsableHardwareWithoutChangingFallback() throws Exception {
        try(Install files=new Install()) {
            files.existing(files.app);files.existing(files.preview);
            LegacyAirPlayIdentity selected=LegacyAirPlayIdentity.resolve(files.root,SAVED,NO_WRITE,()->HARDWARE);
            assertEquals(files.app,selected.key);assertEquals("00:12:AB:34:FF:56",selected.address);
            assertEquals(1,files.app.length());assertEquals(1,files.preview.length());
        }
    }
    @Test public void previewPairRemainsTogetherEvenWhenHardwareIsReadable() throws Exception {
        try(Install files=new Install()) {
            files.existing(files.preview);
            LegacyAirPlayIdentity identity=LegacyAirPlayIdentity.resolve(files.root,SAVED,NO_WRITE,
                ()->{throw new AssertionError("hardware lookup would change the preview identifier");});
            assertEquals(files.preview,identity.key);assertEquals("AA:00:CC:DD:EE:01",identity.address);
            assertFalse(files.app.exists());
        }
    }
    @Test public void unavailableAndPlaceholderAddressesPreserveThePublishedFallback() throws Exception {
        try(Install files=new Install()) {
            files.existing(files.app);
            for(LegacyAirPlayIdentity.Hardware source:new LegacyAirPlayIdentity.Hardware[]{
                    ()->null,()->new byte[0],()->new byte[6],()->new byte[]{2,0,0,0,0,0},
                    ()->{throw new SocketException();},()->{throw new SecurityException();},
                    ()->{throw new IllegalStateException();}}) {
                LegacyAirPlayIdentity identity=LegacyAirPlayIdentity.resolve(files.root,SAVED,NO_WRITE,source);
                assertEquals(files.app,identity.key);assertEquals("AA:00:CC:DD:EE:01",identity.address);
            }
        }
    }
    @Test public void missingOrInvalidFallbackGetsOneLocalAddressThatSurvivesRestart() throws Exception {
        try(Install files=new Install()) {
            for(String bad:new String[]{null,"00:00:00:00:00:00","02:00:00:00:00:00","unknown","FF:00:01:02:03"}) {
                AtomicReference<String> saved=new AtomicReference<>();
                LegacyAirPlayIdentity first=LegacyAirPlayIdentity.resolve(files.root,bad,saved::set,()->null);
                assertEquals(files.app,first.key);
                assertTrue(saved.get().matches("[a-f0-9]a(:[0-9a-f]{2}){5}"));
                assertEquals(saved.get().toUpperCase(Locale.US),first.address);
                assertEquals(first.address,LegacyAirPlayIdentity.resolve(files.root,saved.get(),NO_WRITE,()->null).address);
            }
        }
    }
    @Test public void unusablePublishedFileNeverSilentlySelectsAnotherPair() throws Exception {
        try(Install files=new Install()) {
            assertTrue(files.app.createNewFile());files.existing(files.preview);
            assertThrows(IOException.class,()->LegacyAirPlayIdentity.resolve(files.root,SAVED,NO_WRITE,()->HARDWARE));
            assertEquals(0,files.app.length());assertEquals(1,files.preview.length());
        }
    }
    @Test public void interfaceNamesAndAddressesFollowTheAppPolicy() {
        assertTrue(LegacyAirPlayIdentity.eligible("eth0"));assertTrue(LegacyAirPlayIdentity.eligible("wlan1"));
        for(String name:new String[]{null,"usb0","rndis0","rmnet0","tun0","lo","p2p-wlan0"})
            assertFalse(LegacyAirPlayIdentity.eligible(name));
        assertTrue(LegacyAirPlayIdentity.usable(new byte[]{2,0,0,0,0,1}));
        assertTrue(LegacyAirPlayIdentity.usable(new byte[]{0,0,0,0,0,1}));
        assertFalse(LegacyAirPlayIdentity.usable(new byte[8]));
    }
}
