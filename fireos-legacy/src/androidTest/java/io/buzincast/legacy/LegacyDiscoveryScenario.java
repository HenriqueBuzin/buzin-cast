package io.buzincast.legacy;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.pm.FeatureInfo;
import android.content.pm.PackageManager;
import io.buzincast.fireos3probe.LegacyMulticast;
import io.github.jqssun.airplay.discovery.NsdServiceManager;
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
import java.util.concurrent.atomic.AtomicBoolean;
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
    private static boolean focused(Instrumentation runner,Activity activity,LegacyReceiverService service) {
        AtomicBoolean focus=new AtomicBoolean();
        ui(runner,()->focus.set(!activity.isFinishing() && activity.hasWindowFocus() &&
            activity.getWindow().getDecorView().isShown()));
        return focus.get() && (Boolean)read(runner,activity,"foreground") && read(runner,activity,"service")==service &&
            (Boolean)read(runner,service,"visible") && read(runner,service,"client")==read(runner,activity,"serviceOwner");
    }
    private static void background(Instrumentation runner,Activity activity,LegacyReceiverService service,String phase) throws Exception {
        // A second moveTaskToBack on API17 may leave the receiver resumed.
        // Put the launcher in front, then require onStop and actual owner detachment.
        await(()->focused(runner,activity,service));
        ui(runner,()->activity.startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)));
        long deadline=SystemClock.elapsedRealtime()+15000;
        AtomicBoolean windowFocused=new AtomicBoolean();
        do {
            ui(runner,()->windowFocused.set(activity.hasWindowFocus()));
            if(!windowFocused.get() && !(Boolean)read(runner,activity,"foreground") &&
                    !(Boolean)read(runner,service,"visible") && read(runner,service,"client")==null)return;
            SystemClock.sleep(25);
        } while(SystemClock.elapsedRealtime()<deadline);
        throw new AssertionError("Home did not detach receiver for "+phase+": windowFocus="+windowFocused.get()+
            ", foreground="+read(runner,activity,"foreground")+", serviceVisible="+read(runner,service,"visible")+
            ", attached="+(read(runner,service,"client")!=null));
    }
    private static void returnToApp(Instrumentation runner,AtomicReference<Activity> current) throws Exception {
        // On API17 the activity-context CLEAR_TOP/SINGLE_TOP path can deliver
        // an intent without foregrounding the task. Use the launcher path.
        if(!(Boolean)read(runner,current.get(),"foreground"))
            current.set(LegacyRelayAppScenario.launch(runner,current.get()));
    }
    private static boolean foreground(Instrumentation runner,AtomicReference<Activity> current,
            Instrumentation.ActivityMonitor monitor,LegacyReceiverService owner) {
        Activity newActivity=monitor.getLastActivity();
        if(newActivity!=null && newActivity!=current.get() && (Boolean)read(runner,newActivity,"foreground")) {
            current.set(newActivity);((LegacyGestureChecks)runner).activeActivity(newActivity);
        }
        return focused(runner,current.get(),owner);
    }
    static Socket options(int port) throws IOException {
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
    private static void checkOptionalWifi(Activity activity) throws Exception {
        FeatureInfo[] features=activity.getPackageManager().getPackageInfo(
            activity.getPackageName(),PackageManager.GET_CONFIGURATIONS).reqFeatures;
        boolean found=false;
        if(features!=null)for(FeatureInfo feature:features)if(PackageManager.FEATURE_WIFI.equals(feature.name)) {
            if((feature.flags & FeatureInfo.FLAG_REQUIRED)!=0)throw new AssertionError("Installed TV APK requires Wi-Fi");
            found=true;
        }
        if(!found)throw new AssertionError("Installed TV APK must explicitly mark Wi-Fi optional");
        Context wired=new ContextWrapper(activity) {
            @Override public Context getApplicationContext() {return this;}
            @Override public Object getSystemService(String name) {
                return Context.WIFI_SERVICE.equals(name)?null:super.getSystemService(name);
            }
        };
        if(LegacyMulticast.acquire(wired,"wired-discovery-test")!=null)
            throw new AssertionError("Unexpected lock without a Wi-Fi service");
        NsdServiceManager manager=new NsdServiceManager(wired);
        try {manager.acquireMulticastLock();manager.acquireMulticastLock();}
        finally {manager.release();}
    }
    static void check(Instrumentation runner,Activity activity) throws Exception {
        android.content.pm.ActivityInfo settings=activity.getPackageManager().getReceiverInfo(
            new android.content.ComponentName(activity.getPackageName(),"io.github.jqssun.airplay.SettingsReceiver"),0);
        if(!settings.enabled || !settings.exported || !"android.permission.DUMP".equals(settings.permission))
            throw new AssertionError("Installed settings receiver lacks the protected settings contract");
        checkOptionalWifi(activity);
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
        AtomicReference<Activity> current=new AtomicReference<>(activity);
        boolean completed=false;
        try {
            // Real RTSP connection with the app backgrounded: disabled, then enabled.
            toggle(runner,current.get(),"launch_on_connect");
            if(prefs.launchOnConnect())throw new AssertionError("Launch setting did not persist");
            background(runner,current.get(),service,"launch disabled");
            Instrumentation.ActivityMonitor disabledMonitor=runner.addMonitor(LegacyActivity.class.getName(),null,false);
            try(Socket peer=options(port)) {
                await(()->initial.connectionCount()>0);
                SystemClock.sleep(800);
                Activity shown=disabledMonitor.getLastActivity();
                if((Boolean)read(runner,service,"visible") || read(runner,service,"client")!=null ||
                    (Boolean)read(runner,current.get(),"foreground") ||
                    shown!=null && (Boolean)read(runner,shown,"foreground"))throw new AssertionError("Disabled setting launched app");
            } finally {runner.removeMonitor(disabledMonitor);}
            await(()->initial.connectionCount()==0);
            returnToApp(runner,current);
            await(()->focused(runner,current.get(),service));
            toggle(runner,current.get(),"launch_on_connect");
            if(!prefs.launchOnConnect())throw new AssertionError("Launch setting did not persist");
            background(runner,current.get(),service,"launch enabled");
            Instrumentation.ActivityMonitor monitor=runner.addMonitor(LegacyActivity.class.getName(),null,false);
            try(Socket peer=options(port)) {
                await(()->foreground(runner,current,monitor,service) && initial.connectionCount()>0);
            } finally {runner.removeMonitor(monitor);}
            await(()->initial.connectionCount()==0);

            // All extra receivers enabled first, with actual sockets on the LAN.
            ui(runner,()-> {
                prefs.bool("fcast_enabled",true);prefs.bool("dlna_enabled",true);prefs.bool("castv2_enabled",true);
                prefs.bool("network_recovery",false);
                LegacyReceiverService.dispatch(current.get(),LegacyReceiverService.CONFIGURE);
            });
            await(()->listener(runner,service,"fcast")>0 && listener(runner,service,"dlna")>0 && listener(runner,service,"castV2")>0);
            int fcast=listener(runner,service,"fcast"),dlna=listener(runner,service,"dlna"),cast=listener(runner,service,"castV2");
            toggle(runner,current.get(),"usb_only");
            await(()->read(runner,service,"session")==null && read(runner,service,"selectedNetwork")==null &&
                    ((LegacyReconnect)read(runner,service,"reconnect")).initialized() && !((LegacyReconnect)read(runner,service,"reconnect")).online() &&
                    read(runner,service,"fcast")==null && read(runner,service,"dlna")==null && read(runner,service,"castV2")==null &&
                    !(Boolean)read(runner,service,"fcastClosing") && !(Boolean)read(runner,service,"dlnaClosing") &&
                    !(Boolean)read(runner,service,"castClosing"));
            if(!prefs.usbOnly() || !prefs.options().usbOnly || !(Boolean)read(runner,service,"desired") ||
                    !prefs.fcast() || !prefs.dlna() || !prefs.castV2())
                throw new AssertionError("USB mode lost user preferences or attempted network fallback");
            assertClosed(lan,port);assertClosed(lan,fcast);assertClosed(lan,dlna);assertClosed(lan,cast);
            toggle(runner,current.get(),"usb_only");
            await(()->(Boolean)read(runner,service,"running") && listener(runner,service,"fcast")>0 &&
                    listener(runner,service,"dlna")>0 && listener(runner,service,"castV2")>0);
            LegacyReceiverSession restored=(LegacyReceiverSession)read(runner,service,"session");
            if(prefs.usbOnly() || restored==initial)throw new AssertionError("Old receiver retained after discovery change");
            try(Socket peer=options(restored.listeningPort())) {await(()->restored.connectionCount()>0);}
            completed=true;
        } finally {
            // Do not mask a scenario failure with a second foregrounding error.
            try {
                returnToApp(runner,current);
                ui(runner,()-> {
                    prefs.bool("usb_only",false);prefs.bool("launch_on_connect",true);prefs.bool("network_recovery",true);
                    prefs.bool("fcast_enabled",false);prefs.bool("dlna_enabled",false);prefs.bool("castv2_enabled",false);
                    LegacyReceiverService.dispatch(current.get(),LegacyReceiverService.CONFIGURE);
                });
                await(()->(Boolean)read(runner,service,"running"));
            } catch(Exception | AssertionError cleanup) {
                if(completed)throw cleanup;
                android.util.Log.e("LegacyDiscoveryScenario","Cleanup after failed discovery scenario",cleanup);
            }
        }
    }
}
