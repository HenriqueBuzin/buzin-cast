package io.buzincast.legacy;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.os.SystemClock;
import android.view.View;
import io.buzincast.fireos3probe.LegacyNetwork;
import io.buzincast.fireos3probe.LegacyReceiverSession;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.util.concurrent.atomic.AtomicReference;
import static io.buzincast.legacy.LegacyApprovalScenario.*;

/** No-USB emulator: policy transitions must close actual listeners, not only hide settings. */
final class LegacyDiscoveryScenario {
    private static void toggle(Instrumentation runner,Activity activity,String tag) {
        ui(runner,()-> {
            View root=activity.findViewById(android.R.id.content);
            root.findViewWithTag("nav-settings").performClick();
            View setting=root.findViewWithTag(tag);
            if(setting==null)throw new AssertionError("Missing setting: "+tag);
            setting.performClick();
        });
    }
    private static void returnToApp(Instrumentation runner,Activity activity) throws Exception {
        ui(runner,()->activity.startActivity(new Intent(activity,LegacyActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP)));
        await(()->(Boolean)read(runner,activity,"foreground"));
    }
    private static Socket options(int port) throws IOException {
        Socket socket=new Socket("127.0.0.1",port);
        try {
            socket.setSoTimeout(3000);
            socket.getOutputStream().write("OPTIONS * RTSP/1.0\r\nCSeq: 1\r\nContent-Length: 0\r\n\r\n".getBytes("US-ASCII"));
            ByteArrayOutputStream reply=new ByteArrayOutputStream();
            while(reply.size()<16384) {
                int value=socket.getInputStream().read();
                if(value<0)break;
                reply.write(value);
                if(reply.toString("US-ASCII").endsWith("\r\n\r\n"))break;
            }
            if(!reply.toString("US-ASCII").startsWith("RTSP/1.0 200 OK"))throw new IOException("No RTSP response");
            return socket;
        } catch(IOException failure) {socket.close();throw failure;}
    }
    private static int listener(Instrumentation runner,LegacyReceiverService service,String name) {
        Object receiver=read(runner,service,name);
        if(receiver==null)return 0;
        if(name.equals("dlna")) {
            Object server=read(runner,receiver,"server");
            return server==null?0:((io.leancast.app.ControlServer)server).getBoundPort();
        }
        ServerSocket socket=(ServerSocket)read(runner,receiver,"listener");
        return socket==null || socket.isClosed()?0:socket.getLocalPort();
    }
    private static void assertClosed(InetAddress address,int port) throws Exception {
        try(Socket socket=new Socket()) {
            try {socket.connect(new InetSocketAddress(address,port),1000);}
            catch(IOException closed) {return;}
            throw new AssertionError("Old network listener still reachable: "+port);
        }
    }
    static void check(Instrumentation runner,Activity activity) throws Exception {
        try {
            LegacyNetwork.select(null,true);
            throw new AssertionError("This isolated scenario requires an emulator without USB");
        } catch(SocketException expected) { /* Wi-Fi/LAN must not substitute for USB. */ }
        AtomicReference<LegacyReceiverService> owner=new AtomicReference<>();
        await(()-> {owner.set((LegacyReceiverService)read(runner,activity,"service"));return owner.get()!=null;});
        LegacyReceiverService service=owner.get();
        LegacyPreferences prefs=new LegacyPreferences(activity);
        LegacyReceiverSession initial=(LegacyReceiverSession)read(runner,service,"session");
        int port=initial.listeningPort();
        InetAddress lan=LegacyNetwork.select().address;
        try {
            // Real RTSP connection with the app backgrounded: disabled, then enabled.
            toggle(runner,activity,"launch_on_connect");
            if(prefs.launchOnConnect())throw new AssertionError("Launch setting did not persist");
            ui(runner,()->activity.moveTaskToBack(true));
            await(()->!(Boolean)read(runner,activity,"foreground"));
            try(Socket peer=options(port)) {
                await(()->initial.connectionCount()>0);
                SystemClock.sleep(800);
                if((Boolean)read(runner,activity,"foreground"))throw new AssertionError("Disabled setting launched app");
            }
            await(()->initial.connectionCount()==0);
            returnToApp(runner,activity);
            toggle(runner,activity,"launch_on_connect");
            if(!prefs.launchOnConnect())throw new AssertionError("Launch setting did not persist");
            ui(runner,()->activity.moveTaskToBack(true));
            await(()->!(Boolean)read(runner,activity,"foreground"));
            try(Socket peer=options(port)) {
                await(()->(Boolean)read(runner,activity,"foreground") && initial.connectionCount()>0);
            }
            await(()->initial.connectionCount()==0);

            // All extra receivers enabled first, with actual sockets on the LAN.
            ui(runner,()-> {
                prefs.bool("fcast_enabled",true);prefs.bool("dlna_enabled",true);prefs.bool("castv2_enabled",true);
                prefs.bool("network_recovery",false);
                LegacyReceiverService.dispatch(activity,LegacyReceiverService.CONFIGURE);
            });
            await(()->listener(runner,service,"fcast")>0 && listener(runner,service,"dlna")>0 && listener(runner,service,"castV2")>0);
            int fcast=listener(runner,service,"fcast"),dlna=listener(runner,service,"dlna"),cast=listener(runner,service,"castV2");
            toggle(runner,activity,"usb_only");
            await(()->read(runner,service,"session")==null && read(runner,service,"selectedNetwork")==null &&
                    ((LegacyReconnect)read(runner,service,"reconnect")).initialized() && !((LegacyReconnect)read(runner,service,"reconnect")).online() &&
                    read(runner,service,"fcast")==null && read(runner,service,"dlna")==null && read(runner,service,"castV2")==null &&
                    !(Boolean)read(runner,service,"fcastClosing") && !(Boolean)read(runner,service,"dlnaClosing") &&
                    !(Boolean)read(runner,service,"castClosing"));
            if(!prefs.usbOnly() || !prefs.options().usbOnly || !(Boolean)read(runner,service,"desired") ||
                    !prefs.fcast() || !prefs.dlna() || !prefs.castV2())
                throw new AssertionError("USB mode lost user preferences or attempted network fallback");
            assertClosed(lan,port);assertClosed(lan,fcast);assertClosed(lan,dlna);assertClosed(lan,cast);
            toggle(runner,activity,"usb_only");
            await(()->(Boolean)read(runner,service,"running") && listener(runner,service,"fcast")>0 &&
                    listener(runner,service,"dlna")>0 && listener(runner,service,"castV2")>0);
            LegacyReceiverSession restored=(LegacyReceiverSession)read(runner,service,"session");
            if(prefs.usbOnly() || restored==initial)throw new AssertionError("Old receiver retained after discovery change");
            try(Socket peer=options(restored.listeningPort())) {await(()->restored.connectionCount()>0);}
        } finally {
            returnToApp(runner,activity);
            ui(runner,()-> {
                prefs.bool("usb_only",false);prefs.bool("launch_on_connect",true);prefs.bool("network_recovery",true);
                prefs.bool("fcast_enabled",false);prefs.bool("dlna_enabled",false);prefs.bool("castv2_enabled",false);
                LegacyReceiverService.dispatch(activity,LegacyReceiverService.CONFIGURE);
            });
            await(()->(Boolean)read(runner,service,"running"));
        }
    }
}
