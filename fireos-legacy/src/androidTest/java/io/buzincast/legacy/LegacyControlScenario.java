package io.buzincast.legacy;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.os.Build;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.net.Inet4Address;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.jmdns.JmDNS;
import javax.jmdns.ServiceInfo;

/** A LAN sender fixture in the test APK; no product-side testing commands. */
final class LegacyControlScenario {
    static Activity run(Instrumentation runner,boolean metadata,boolean systemMedia) throws Exception {
        if((Build.VERSION.SDK_INT!=17 && Build.VERSION.SDK_INT!=22) ||
                (Build.VERSION.SDK_INT==22 && systemMedia) ||
                !(Build.HARDWARE.contains("goldfish") || Build.HARDWARE.contains("ranchu")))
            throw new AssertionError("Controls checks require the isolated API17 or API22 emulator (system checks on API17 only)");
        Activity activity=runner.startActivitySync(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setClassName(runner.getTargetContext(),"io.buzincast.legacy.LegacyActivity")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TASK));
        Inet4Address address=null;
        for(NetworkInterface nic:Collections.list(NetworkInterface.getNetworkInterfaces()))
            if(nic.isUp() && !nic.isLoopback())for(java.net.InetAddress candidate:Collections.list(nic.getInetAddresses()))
                if(candidate instanceof Inet4Address && candidate.isSiteLocalAddress())address=(Inet4Address)candidate;
        if(address==null)throw new AssertionError("Emulator local interface unavailable");
        await(runner,()->find(activity,"receiver-status") instanceof TextView &&
            ((TextView)find(activity,"receiver-status")).getText().toString().equals(activity.getString(activity.getResources().getIdentifier("buzin_ready","string",activity.getPackageName()))));
        if(findOnUi(runner,activity,"sender-0").isShown())throw new AssertionError("Controls visible without a resolved sender");
        if(systemMedia)LegacyPlainAudioScenario.check(runner,activity);
        try(Peer first=new Peer(address,"17017");Peer second=new Peer(address,"27017")) {
            if(!metadata)volumeChecks(runner,activity,first);
            first.identify();
            try {await(runner,()->find(activity,"sender-0").isShown());}
            catch(AssertionError error) {throw new AssertionError(error.getMessage()+"; "+controlDiagnostic(runner,activity),error);}
            if(metadata)LegacyMetadataScenario.check(runner,activity);
            if(systemMedia)systemChecks(runner,activity,first);
            if(!metadata)heldScans(runner,activity,first);
            int base=first.size();
            touch(runner,activity,"sender-1");first.expect(base,"pause");await(runner,()->text(activity,"sender-1").equals("▶"));
            touch(runner,activity,"sender-1");first.expect(base+1,"play");await(runner,()->text(activity,"sender-1").equals("Ⅱ"));
            touch(runner,activity,"sender-0");first.expect(base+2,"previtem");
            touch(runner,activity,"sender-2");first.expect(base+3,"nextitem");
            runner.sendKeyDownUpSync(KeyEvent.KEYCODE_MEDIA_PAUSE);first.expect(base+4,"pause");await(runner,()->text(activity,"sender-1").equals("▶"));
            runner.sendKeyDownUpSync(KeyEvent.KEYCODE_MEDIA_PLAY);first.expect(base+5,"play");await(runner,()->text(activity,"sender-1").equals("Ⅱ"));
            runner.sendKeyDownUpSync(KeyEvent.KEYCODE_MEDIA_NEXT);first.expect(base+6,"nextitem");
            runner.sendKeyDownUpSync(KeyEvent.KEYCODE_MEDIA_PREVIOUS);first.expect(base+7,"previtem");
            runner.sendKeyDownUpSync(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD);first.expect(base+8,"beginff");first.expect(base+9,"playresume");
            runner.sendKeyDownUpSync(KeyEvent.KEYCODE_MEDIA_REWIND);first.expect(base+10,"beginrew");first.expect(base+11,"playresume");
            runner.sendKeyDownUpSync(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);first.expect(base+12,"pause");await(runner,()->text(activity,"sender-1").equals("▶"));
            // Failure cannot make the UI claim that playback resumed.
            first.code=500;touch(runner,activity,"sender-1");first.expect(base+13,"play");SystemClock.sleep(200);
            if(!textOnUi(runner,activity,"sender-1").equals("▶"))throw new AssertionError("Failed command changed the playback state");
            first.code=204;
            long scanDown=SystemClock.uptimeMillis();
            try {
                if(!metadata) {
                    runner.sendKeySync(new KeyEvent(scanDown,scanDown,KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,0));
                    first.expect(base+14,"beginff");
                }
                second.identify();await(runner,()->find(activity,"sender-0").isShown() && text(activity,"sender-1").equals("Ⅱ"));
            } finally {
                if(!metadata)runner.sendKeySync(new KeyEvent(scanDown,SystemClock.uptimeMillis(),KeyEvent.ACTION_UP,KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,0));
            }
            if(metadata)LegacyMetadataScenario.cleared(runner,activity);
            // The replacement did not start the scan. Its first request must
            // be the explicit next-item action, never the previous key-up.
            touch(runner,activity,"sender-2");second.expect(0,"nextitem");
            if(first.size()!=base+(metadata?14:15))throw new AssertionError("Replacement command reached the old sender");
            touch(runner,activity,"receiver-toggle");
            await(runner,()->!find(activity,"sender-0").isShown());
            if(systemMedia)LegacySystemMediaScenario.stopped(runner,activity);
        }
        return activity;
    }
    private static void heldScans(Instrumentation runner,Activity activity,Peer peer) throws Exception {
        int base=peer.size();
        for(boolean cancel:new boolean[]{false,true}) {
            String tag=cancel?"sender-rewind":"sender-forward";
            int[] point=point(runner,activity,tag);
            long down=SystemClock.uptimeMillis();
            pointer(runner,down,point,MotionEvent.ACTION_DOWN);
            try {
                peer.expect(base++,cancel?"beginrew":"beginff");
                await(runner,()->find(activity,tag).isPressed() && find(activity,tag).hasFocus());
                if(peer.size()!=base)throw new AssertionError("Scan ended before touch release");
            } finally {
                pointer(runner,down,point,cancel?MotionEvent.ACTION_CANCEL:MotionEvent.ACTION_UP);
            }
            peer.expect(base++,"playresume");
            await(runner,()->!find(activity,tag).isPressed());
        }
        // Reach the control using TV navigation, then hold OK through a repeat.
        boolean nextOnRight=point(runner,activity,"sender-0")[0]>point(runner,activity,"sender-rewind")[0];
        runner.sendKeyDownUpSync(nextOnRight?KeyEvent.KEYCODE_DPAD_RIGHT:KeyEvent.KEYCODE_DPAD_LEFT);
        await(runner,()->find(activity,"sender-0").hasFocus());
        runner.sendKeyDownUpSync(nextOnRight?KeyEvent.KEYCODE_DPAD_LEFT:KeyEvent.KEYCODE_DPAD_RIGHT);
        await(runner,()->find(activity,"sender-rewind").hasFocus());
        long down=SystemClock.uptimeMillis();
        int key=KeyEvent.KEYCODE_DPAD_CENTER;
        runner.sendKeySync(new KeyEvent(down,down,KeyEvent.ACTION_DOWN,key,0));
        try {
            peer.expect(base++,"beginrew");
            runner.sendKeySync(new KeyEvent(down,SystemClock.uptimeMillis(),KeyEvent.ACTION_DOWN,key,1));
            await(runner,()->find(activity,"sender-rewind").isPressed());
        } finally {
            runner.sendKeySync(new KeyEvent(down,SystemClock.uptimeMillis(),KeyEvent.ACTION_UP,key,0));
        }
        peer.expect(base++,"playresume");
        await(runner,()->!find(activity,"sender-rewind").isPressed());
        if(peer.size()!=base)throw new AssertionError("Duplicate DACP scan request");
    }
    /** A held RTSP connection, real Android music-stream indices and a DNS-SD-resolved DACP peer. */
    private static void volumeChecks(Instrumentation runner,Activity activity,Peer peer) throws Exception {
        android.media.AudioManager audio=(android.media.AudioManager)activity.getSystemService(Activity.AUDIO_SERVICE);
        int stream=android.media.AudioManager.STREAM_MUSIC,max=audio.getStreamMaxVolume(stream),original=audio.getStreamVolume(stream);
        if(max<3)throw new AssertionError("Music stream has insufficient volume steps");
        LegacyReceiverService service=(LegacyReceiverService)LegacyApprovalScenario.read(runner,activity,"service");
        io.buzincast.fireos3probe.LegacyReceiverSession live=(io.buzincast.fireos3probe.LegacyReceiverSession)LegacyApprovalScenario.read(runner,service,"session");
        LegacyPreferences prefs=new LegacyPreferences(activity);
        if(!prefs.syncClientVolume())throw new AssertionError("Sync sender volume must be enabled by default");
        int half=max/2,next=half+1;
        float halfDb=LegacyVolumePolicy.db((float)half/max),nextDb=LegacyVolumePolicy.db((float)next/max);
        try {
            try(Socket connection=new Socket("127.0.0.1",live.listeningPort())) {
                connection.setSoTimeout(5000);
                exchange(connection,"OPTIONS * RTSP/1.0",1,"DACP-ID: "+peer.id+"\r\nActive-Remote: "+peer.token+"\r\n","");
                LegacyApprovalScenario.await(()->live.connectionCount()>0 && live.controls().ready);
                Object player=LegacyApprovalScenario.read(runner,live,"audioPlayer");
                exchange(connection,"SET_PARAMETER * RTSP/1.0",2,"","volume: "+halfDb+"\r\n");
                LegacyApprovalScenario.await(()->audio.getStreamVolume(stream)==half && (Float)LegacyApprovalScenario.read(runner,player,"clientGain")==1f);
                expectVolume(connection,3,halfDb);
                // A system change outside the app must also drive the sender.
                int base=peer.size();
                audio.setStreamVolume(stream,next,0);
                peer.expect(base,"volumeup");
                exchange(connection,"SET_PARAMETER * RTSP/1.0",4,"","volume: "+nextDb+"\r\n");
                SystemClock.sleep(1000);
                if(peer.size()!=base+1 || audio.getStreamVolume(stream)!=next)throw new AssertionError("Local volume caused an echo or changed after acknowledgement");
                expectVolume(connection,5,nextDb);
                ui(runner,()-> {
                    LegacyRecordingScenario.click(activity,"nav-settings");
                    LegacyRecordingScenario.click(activity,"sync_client_volume");
                });
                LegacyApprovalScenario.await(()->!prefs.syncClientVolume() && Math.abs((Float)LegacyApprovalScenario.read(runner,player,"clientGain")-LegacyVolumePolicy.gain((float)next/max))<.001f);
                exchange(connection,"SET_PARAMETER * RTSP/1.0",6,"","volume: -12.0\r\n");
                LegacyApprovalScenario.await(()->Math.abs((Float)LegacyApprovalScenario.read(runner,player,"clientGain")-(float)Math.pow(10,-12.0/20))<.001f);
                if(audio.getStreamVolume(stream)!=next)throw new AssertionError("Unsynced sender changed system volume");
                expectVolume(connection,7,-12);
                ui(runner,()->LegacyRecordingScenario.click(activity,"nav-overview"));
                Object controls=LegacyApprovalScenario.read(runner,live,"controls");
                ExecutorService commands=(ExecutorService)LegacyApprovalScenario.read(runner,controls,"worker");
                independentSliders(runner,activity,peer,connection,audio,next,commands);
                ui(runner,()->LegacyRecordingScenario.click(activity,"nav-settings"));
                exchange(connection,"SET_PARAMETER * RTSP/1.0",18,"","volume: -30.0\r\n");
                LegacyApprovalScenario.await(()->(Float)LegacyApprovalScenario.read(runner,player,"clientGain")==0f);
                expectVolume(connection,19,-144);
                ui(runner,()->LegacyRecordingScenario.click(activity,"sync_client_volume"));
                LegacyApprovalScenario.await(()->prefs.syncClientVolume() && audio.getStreamVolume(stream)==0 &&
                    (Float)LegacyApprovalScenario.read(runner,player,"clientGain")==1f);
                if(LegacyApprovalScenario.read(runner,service,"session")!=live)throw new AssertionError("Volume toggle restarted receiver");
                expectVolume(connection,20,-144);
            }
            LegacyApprovalScenario.await(()->live.connectionCount()==0 && audio.getStreamVolume(stream)==next);
        } finally {
            ui(runner,()-> {
                prefs.bool("sync_client_volume",true);LegacyReceiverService.dispatch(activity,LegacyReceiverService.CONFIGURE);
                LegacyRecordingScenario.click(activity,"nav-overview");
            });
            audio.setStreamVolume(stream,original,0);
        }
    }
    private static void focusBar(Instrumentation runner,Activity activity,String tag) throws Exception {
        await(runner,()-> {
            View bar=find(activity,tag);
            if(!bar.isEnabled() || !bar.isShown() || bar.getWidth()==0)return false;
            bar.requestFocus();
            bar.requestRectangleOnScreen(new android.graphics.Rect(0,0,bar.getWidth(),bar.getHeight()),true);
            android.graphics.Rect visible=new android.graphics.Rect();
            return bar.hasFocus() && bar.getLocalVisibleRect(visible) && visible.height()==bar.getHeight();
        });
        runner.waitForIdleSync();
    }
    private static int level(Activity activity,String tag) {
        return ((android.widget.SeekBar)find(activity,tag)).getProgress();
    }
    private static void independentSliders(Instrumentation runner,Activity activity,Peer peer,Socket connection,
            android.media.AudioManager audio,int index,ExecutorService commands) throws Exception {
        int stream=android.media.AudioManager.STREAM_MUSIC;
        focusBar(runner,activity,"volume-sender");
        int base=peer.size();
        await(runner,()->level(activity,"volume-sender")==60);
        runner.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT);
        peer.expect(base,"volumedown");
        // Display the confirmed gain until the sender reports the new value.
        await(runner,()->level(activity,"volume-sender")==60);
        exchange(connection,"SET_PARAMETER * RTSP/1.0",8,"","volume: -13.875\r\n");
        await(runner,()->level(activity,"volume-sender")==54);
        expectVolume(connection,9,-13.875f);
        runner.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
        peer.expect(base+1,"volumeup");
        exchange(connection,"SET_PARAMETER * RTSP/1.0",10,"","volume: -12.0\r\n");
        await(runner,()->level(activity,"volume-sender")==60);
        expectVolume(connection,11,-12);
        peer.expectCount(commands,base+2,"sender keys and RTSP feedback");
        int[] location=point(runner,activity,"volume-sender");
        long down=SystemClock.uptimeMillis();
        pointer(runner,down,location,MotionEvent.ACTION_DOWN);
        pointer(runner,down,location,MotionEvent.ACTION_CANCEL);
        peer.expectCount(commands,base+2,"cancelled touch");
        int[] center=point(runner,activity,"volume-sender");
        int[] near=center.clone();
        StringBuilder samples=new StringBuilder();
        ui(runner,()-> {
            View bar=find(activity,"volume-sender");
            int width=bar.getWidth()-bar.getPaddingLeft()-bar.getPaddingRight();
            int direction=bar.getLayoutDirection()==View.LAYOUT_DIRECTION_RTL?-1:1;
            location[0]=center[0]+direction*Math.round(width*.2f);
            location[1]=center[1];
            near[0]+=direction;
            bar.setOnTouchListener((view,event)-> {
                if(event.getActionMasked()==MotionEvent.ACTION_MOVE) {
                    samples.append(" x=").append(event.getX()).append(" raw=").append(event.getRawX())
                        .append(" width=").append(view.getWidth()).append(" padding=")
                        .append(view.getPaddingLeft()).append('/').append(view.getPaddingRight());
                }
                return false;
            });
        });
        down=SystemClock.uptimeMillis();
        try {
            pointer(runner,down,location,MotionEvent.ACTION_DOWN);
            // The emulator can resample a single long move past its endpoint.
            // Decelerate to one pixel for the last move, still holding the same contact.
            SystemClock.sleep(80);
            pointer(runner,down,near,MotionEvent.ACTION_MOVE);
            runner.waitForIdleSync();
            SystemClock.sleep(60);
            pointer(runner,down,center,MotionEvent.ACTION_MOVE);
            runner.waitForIdleSync();
            ui(runner,()-> {
                View bar=find(activity,"volume-sender");
                int preview=level(activity,"volume-sender");
                if(!bar.isPressed() || preview!=50)
                    throw new AssertionError("Expected a held 50% drag, got "+preview+"%, pressed="+bar.isPressed()
                        +", injected x="+location[0]+"->"+near[0]+"->"+center[0]+", delivered"+samples);
            });
        } finally {
            try {pointer(runner,down,center,MotionEvent.ACTION_UP);}
            finally {ui(runner,()->find(activity,"volume-sender").setOnTouchListener(null));}
        }
        peer.expect(base+2,"volumedown");
        peer.expectCount(commands,base+3,"released sender drag");
        exchange(connection,"SET_PARAMETER * RTSP/1.0",12,"","volume: -15.0\r\n");
        await(runner,()->level(activity,"volume-sender")==50);
        expectVolume(connection,13,-15);
        peer.expectCount(commands,base+3,"confirmed 50% sender volume");
        if(audio.getStreamVolume(stream)!=index)throw new AssertionError("Sender gesture altered the unsynced receiver");
        focusBar(runner,activity,"volume-receiver");
        runner.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT);
        await(runner,()->audio.getStreamVolume(stream)==index-1);
        peer.expectCount(commands,base+3,"independent TV volume down");
        runner.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
        await(runner,()->audio.getStreamVolume(stream)==index);
        expectVolume(connection,14,-15);
        peer.expectCount(commands,base+3,"independent TV volume up");
    }
    private static String exchange(Socket socket,String first,int seq,String extra,String body) throws Exception {
        socket.getOutputStream().write((first+"\r\nCSeq: "+seq+"\r\n"+extra+
            "Content-Type: text/parameters\r\nContent-Length: "+body.length()+"\r\n\r\n"+body).getBytes("US-ASCII"));
        java.io.InputStream in=socket.getInputStream();
        ByteArrayOutputStream header=new ByteArrayOutputStream();
        while(!header.toString("US-ASCII").endsWith("\r\n\r\n")) {
            int value=in.read();if(value<0 || header.size()>8192)throw new AssertionError("Truncated RTSP response");
            header.write(value);
        }
        String response=header.toString("US-ASCII");
        if(!response.startsWith("RTSP/1.0 200 OK"))throw new AssertionError(response);
        int length=0;
        for(String line:response.split("\r\n"))
            if(line.toLowerCase(java.util.Locale.US).startsWith("content-length:"))length=Integer.parseInt(line.substring(15).trim());
        if(length<0 || length>8192)throw new AssertionError("Invalid RTSP response length");
        byte[] bytes=new byte[length];new java.io.DataInputStream(in).readFully(bytes);
        return new String(bytes,"US-ASCII");
    }
    private static void expectVolume(Socket socket,int seq,float expected) throws Exception {
        String response=exchange(socket,"GET_PARAMETER * RTSP/1.0",seq,"","volume\r\n").trim();
        if(!response.startsWith("volume:") || Math.abs(Double.parseDouble(response.substring(7).trim())-expected)>.02)
            throw new AssertionError("Wrong RTSP volume: "+response+" expected "+expected);
    }
    private static void systemChecks(Instrumentation runner,Activity activity,Peer peer) throws Exception {
        LegacySystemMediaScenario.metadata(runner,activity);
        int focusIndex=peer.size();
        try {
            LegacySystemMediaScenario.requestFocus(runner,activity,android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK);
            await(runner,()->Math.abs(LegacySystemMediaScenario.gain(activity)-.2f)<.01f);
            LegacySystemMediaScenario.releaseFocus(runner);await(runner,()->LegacySystemMediaScenario.gain(activity)==1);
            if(peer.size()!=focusIndex)throw new AssertionError("Ducking should not pause the sender");
            for(int hint:new int[]{android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT,android.media.AudioManager.AUDIOFOCUS_GAIN}) {
                LegacySystemMediaScenario.requestFocus(runner,activity,hint);peer.expect(focusIndex++,"pause");
                await(runner,()->LegacySystemMediaScenario.gain(activity)==0 && text(activity,"sender-1").equals("▶"));
                LegacySystemMediaScenario.releaseFocus(runner);
                if(hint==android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)await(runner,()->LegacySystemMediaScenario.gain(activity)==1);
                touch(runner,activity,"sender-1");peer.expect(focusIndex++,"play");
                await(runner,()->LegacySystemMediaScenario.gain(activity)==1 && text(activity,"sender-1").equals("Ⅱ"));
            }
        } finally {LegacySystemMediaScenario.releaseFocus(runner);}
        ui(runner,()->activity.moveTaskToBack(true));
        await(runner,()->!activity.hasWindowFocus());
        LegacySystemMediaScenario.host(activity,"state");
        String[] stages={"pause","play","next","previous","toggle","fast_forward","rewind","play_final"};
        String[][] paths={{"pause"},{"play"},{"nextitem"},{"previtem"},{"pause"},{"beginff","playresume"},{"beginrew","playresume"},{"play"}};
        int index=peer.size();
        for(int i=0;i<stages.length;i++) {
            LegacySystemMediaScenario.host(activity,stages[i]);
            for(String path:paths[i])peer.expect(index++,path);
        }
        int mirrorBase=peer.size();LegacyMirrorScenario.check(runner,activity);
        if(peer.size()!=mirrorBase)throw new AssertionError("Mirror audio focus dispatched a music control to the sender");
        if(LegacySystemMediaScenario.gain(activity)!=0)throw new AssertionError("Mode switching resumed sound after permanent audio focus loss");
        LegacySystemMediaScenario.host(activity,"recover_audio");peer.expect(mirrorBase,"play");
        await(runner,()->LegacySystemMediaScenario.gain(activity)==1);
        LegacySystemMediaScenario.host(activity,"background_done");
        try {await(runner,()->activity.hasWindowFocus() && text(activity,"sender-1").equals("Ⅱ"));}
        catch(AssertionError error) {throw new AssertionError(error.getMessage()+"; focus="+activity.hasWindowFocus()+
            "; destroyed="+activity.isDestroyed()+"; playing="+textOnUi(runner,activity,"sender-1")+"; "+controlDiagnostic(runner,activity),error);}
    }
    private interface Check {boolean done();}
    private static String controlDiagnostic(Instrumentation runner,Activity activity) {
        AtomicReference<String> result=new AtomicReference<>("No control diagnostic");
        ui(runner,()-> {
            try {
                java.lang.reflect.Field binding=activity.getClass().getDeclaredField("service");binding.setAccessible(true);
                Object service=binding.get(activity);java.lang.reflect.Field sessionField=service.getClass().getDeclaredField("session");sessionField.setAccessible(true);
                Object session=sessionField.get(service);Object state=session.getClass().getMethod("controls").invoke(session);
                StringBuilder text=new StringBuilder();
                for(String name:new String[]{"ready","identified","resolving","failure"}) {
                    Object value=state.getClass().getField(name).get(state);text.append(name).append('=').append(value).append(';');
                }
                result.set(text.toString());
            } catch(Exception error) {result.set("Control diagnostic failed: "+error);}
        });return result.get();
    }
    private static void await(Instrumentation runner,Check condition) throws Exception {
        long until=SystemClock.elapsedRealtime()+20000;
        while(SystemClock.elapsedRealtime()<until) {
            AtomicReference<Boolean> result=new AtomicReference<>(false);
            ui(runner,()->result.set(condition.done()));if(result.get())return;SystemClock.sleep(20);
        }
        throw new AssertionError("Controls did not reach their expected UI state at "+new Throwable().getStackTrace()[1]);
    }
    private static View find(Activity activity,String tag) {
        View view=activity.findViewById(android.R.id.content).findViewWithTag(tag);
        if(view==null)throw new AssertionError("Missing view "+tag);return view;
    }
    private static String text(Activity activity,String tag) {return ((TextView)find(activity,tag)).getText().toString();}
    private static View findOnUi(Instrumentation runner,Activity activity,String tag) {
        AtomicReference<View> view=new AtomicReference<>();ui(runner,()->view.set(find(activity,tag)));return view.get();
    }
    private static String textOnUi(Instrumentation runner,Activity activity,String tag) {
        AtomicReference<String> value=new AtomicReference<>();ui(runner,()->value.set(text(activity,tag)));return value.get();
    }
    private static void ui(Instrumentation runner,Runnable action) {
        AtomicReference<Throwable> failure=new AtomicReference<>();
        runner.runOnMainSync(()->{try {action.run();}catch(Throwable error) {failure.set(error);}});
        if(failure.get()!=null)throw new AssertionError(failure.get());
    }
    private static int[] point(Instrumentation runner,Activity activity,String tag) throws Exception {
        int[] point=new int[2];await(runner,()-> {
            View view=find(activity,tag);
            if(!activity.hasWindowFocus() || !view.isShown() || view.getWidth()==0 || view.getHeight()==0)return false;
            view.getLocationOnScreen(point);point[0]+=view.getWidth()/2;point[1]+=view.getHeight()/2;
            return true;
        });
        return point;
    }
    private static void pointer(Instrumentation runner,long down,int[] point,int action) {
        MotionEvent event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,point[0],point[1],0);
        try {runner.sendPointerSync(event);}finally {event.recycle();}
    }
    private static void touch(Instrumentation runner,Activity activity,String tag) throws Exception {
        int[] point=point(runner,activity,tag);
        long down=SystemClock.uptimeMillis();
        pointer(runner,down,point,MotionEvent.ACTION_DOWN);
        pointer(runner,down,point,MotionEvent.ACTION_UP);
        runner.waitForIdleSync();ui(runner,()-> {if(!find(activity,tag).hasFocus())throw new AssertionError("Touch did not focus "+tag);});
    }
    private static final class Peer implements java.io.Closeable {
        final String id="Buzin"+Long.toHexString(System.nanoTime()),token;
        final ServerSocket server;
        final JmDNS dns;
        final Thread worker;
        final List<String> requests=Collections.synchronizedList(new ArrayList<>());
        final AtomicReference<Throwable> failure=new AtomicReference<>();
        volatile int code=204;
        Peer(Inet4Address address,String token) throws Exception {
            this.token=token;server=new ServerSocket(0,8,address);
            worker=new Thread(()-> {
                while(!server.isClosed())try(Socket socket=server.accept()) {
                    socket.setSoTimeout(3000);ByteArrayOutputStream bytes=new ByteArrayOutputStream();String request;
                    do {int value=socket.getInputStream().read();if(value<0)throw new java.io.IOException("Truncated request");
                        bytes.write(value);request=bytes.toString("US-ASCII");
                    } while(!request.endsWith("\r\n\r\n") && bytes.size()<8192);
                    if(!request.contains("\r\nActive-Remote: "+token+"\r\n"))throw new AssertionError("Wrong sender token");
                    requests.add(request.split(" ")[1]);
                    socket.getOutputStream().write(("HTTP/1.1 "+code+" Result\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").getBytes("US-ASCII"));
                } catch(Throwable error) {if(!server.isClosed())failure.set(error);}
            },"test-sender-http");worker.start();
            dns=JmDNS.create(address,"test-sender-"+id);
            dns.registerService(ServiceInfo.create("_dacp._tcp.local.","iTunes_Ctrl_"+id,server.getLocalPort(),""));
        }
        void identify() throws Exception {
            try(Socket connection=new Socket("127.0.0.1",7000)) {
                connection.setSoTimeout(3000);
                connection.getOutputStream().write(("OPTIONS * RTSP/1.0\r\nCSeq: 1\r\nDACP-ID: "+id+"\r\nActive-Remote: "+token+"\r\n\r\n").getBytes("US-ASCII"));
                ByteArrayOutputStream result=new ByteArrayOutputStream();
                do {int value=connection.getInputStream().read();if(value<0)throw new AssertionError("RTSP closed");result.write(value);}
                while(!result.toString("US-ASCII").endsWith("\r\n\r\n") && result.size()<8192);
                if(!result.toString("US-ASCII").startsWith("RTSP/1.0 200 OK"))throw new AssertionError("Native identity request failed");
            }
        }
        int size() {return requests.size();}
        void expectCount(ExecutorService commands,int expected,String stage) throws Exception {
            // Wait behind the serialized HTTP sends before asserting absence.
            commands.submit(()->{}).get(5,TimeUnit.SECONDS);
            if(failure.get()!=null)throw new AssertionError(failure.get());
            if(size()!=expected)throw new AssertionError(stage+": expected "+expected+" requests, got "+requests);
        }
        void expect(int index,String command) throws Exception {
            long until=SystemClock.elapsedRealtime()+10000;
            while(requests.size()<=index && failure.get()==null && SystemClock.elapsedRealtime()<until)SystemClock.sleep(10);
            if(failure.get()!=null)throw new AssertionError(failure.get());
            if(requests.size()<=index || !requests.get(index).equals("/ctrl-int/1/"+command))
                throw new AssertionError("Expected sender command "+index+": "+command+"; got "+requests);
        }
        @Override public void close() throws java.io.IOException {
            try {dns.close();}finally {server.close();try {worker.join(4000);}catch(InterruptedException error) {Thread.currentThread().interrupt();}}
            if(worker.isAlive())throw new java.io.IOException("Sender fixture worker did not stop");
        }
    }
}
