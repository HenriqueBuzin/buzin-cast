package io.buzincast.legacy;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.media.MediaMetadataRetriever;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.SeekBar;
import android.widget.TextView;
import io.buzincast.fireos3probe.LegacyNetwork;
import io.buzincast.fireos3probe.LegacyReceiverSession;
import io.buzincast.fireos3probe.LegacyUrlPlayer;
import io.buzincast.media.FCastFrame;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.net.ServerSocket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicReference;
import javax.jmdns.JmDNS;
import javax.jmdns.ServiceInfo;
import kotlin.Unit;
import org.json.JSONObject;

/** The shared production FCast v2 transport, through real TCP/DNS-SD and platform playback. */
final class LegacyFcastScenario {
    private static Object field(Object object,String name) throws Exception {
        java.lang.reflect.Field field=object.getClass().getDeclaredField(name);field.setAccessible(true);return field.get(object);
    }
    private interface Check {boolean ready() throws Exception;}
    private static void await(Check check) throws Exception {
        long until=SystemClock.elapsedRealtime()+20000;
        while(SystemClock.elapsedRealtime()<until) {if(check.ready())return;SystemClock.sleep(20);}
        throw new AssertionError("FCast did not settle at "+new Throwable().getStackTrace()[1]);
    }
    private static void ui(Instrumentation runner,Runnable action) {
        AtomicReference<Throwable> failure=new AtomicReference<>();runner.runOnMainSync(()-> {try {action.run();}catch(Throwable error) {failure.set(error);}});
        if(failure.get()!=null)throw new AssertionError(failure.get());
    }
    private static Object read(Instrumentation runner,Object object,String name) {
        AtomicReference<Object> result=new AtomicReference<>();ui(runner,()-> {try {result.set(field(object,name));}catch(Exception error) {throw new AssertionError(error);}});return result.get();
    }
    private static LegacyUrlPlayer.State state(Instrumentation runner,LegacyReceiverService service) {
        AtomicReference<LegacyUrlPlayer.State> result=new AtomicReference<>();ui(runner,()->result.set(service.urlState()));return result.get();
    }
    private static void frame(Socket socket,int opcode,String body) throws Exception {new FCastFrame(opcode,body).writeTo(socket.getOutputStream());}
    private static FCastFrame receive(Socket socket,int opcode) throws Exception {
        long until=SystemClock.elapsedRealtime()+10000;
        while(SystemClock.elapsedRealtime()<until) {
            FCastFrame frame=FCastFrame.Companion.readFrom(socket.getInputStream(),()->Unit.INSTANCE);
            if(frame==null)throw new AssertionError("FCast disconnected before opcode "+opcode);
            if(frame.getOpcode()==opcode)return frame;
        }
        throw new AssertionError("FCast did not send opcode "+opcode);
    }
    private static Socket connect(InetAddress address) throws Exception {Socket socket=new Socket(address,46899);socket.setSoTimeout(10000);return socket;}
    private interface JsonCheck {boolean matches(JSONObject value) throws Exception;}
    private static JSONObject receiveMatching(Socket socket,int opcode,JsonCheck check) throws Exception {
        long until=SystemClock.elapsedRealtime()+10000;
        while(SystemClock.elapsedRealtime()<until) {
            JSONObject body=new JSONObject(receive(socket,opcode).getBody());if(check.matches(body))return body;
        }
        throw new AssertionError("FCast reported unexpected state for opcode "+opcode);
    }
    private static void configure(Instrumentation runner,Activity activity,boolean enabled) {
        ui(runner,()-> {
            new LegacyPreferences(activity).bool("fcast_enabled",enabled);
            activity.startService(new Intent(activity,LegacyReceiverService.class).setAction(LegacyReceiverService.CONFIGURE));
        });
    }
    private static void disabled(Instrumentation runner,LegacyReceiverService service) throws Exception {
        await(()->read(runner,service,"fcast")==null && !(Boolean)read(runner,service,"fcastClosing"));
    }
    private static final String TITLE="Vídeo teste";
    private static byte[] titled(byte[] sample) throws Exception {
        // Convert the fixture's MP4 encoder tag (©too) to an equal-length
        // title tag (©nam). Keep the actual tracks, duration and offsets.
        byte[] copy=sample.clone();
        String atoms=new String(copy,"ISO-8859-1");
        int tag=atoms.indexOf("©too");
        byte[] title=TITLE.getBytes("UTF-8");
        if(tag<4 || !atoms.startsWith("data",tag+8) || java.nio.ByteBuffer.wrap(copy).getInt(tag-4)!=24+title.length)
            throw new AssertionError("Review the test MP4 metadata layout");
        copy[tag+1]='n';copy[tag+2]='a';copy[tag+3]='m';
        System.arraycopy(title,0,copy,tag+20,title.length);
        return copy;
    }
    private static void expectTitle(Instrumentation runner,Activity activity,LegacyReceiverService service,String expected) throws Exception {
        await(()-> {
            LegacyUrlPlayer.State media=state(runner,service);
            if(media==null || media.phase!=LegacyUrlPlayer.Phase.READY || !expected.equals(media.title))return false;
            AtomicReference<Boolean> shown=new AtomicReference<>(false);
            ui(runner,()-> {
                TextView label=activity.findViewById(android.R.id.content).findViewWithTag("url-title");
                shown.set(label!=null && expected.contentEquals(label.getText()) &&
                    (expected.isEmpty()?label.getVisibility()==View.GONE:label.isShown() && label.getWidth()>0));
            });
            if(!shown.get())return false;
            Object client=read(runner,read(runner,service,"systemMedia"),"client");
            if(client==null)return false;
            Bundle metadata=(Bundle)read(runner,client,"mMetadata");
            String title=expected.isEmpty()?activity.getString(R.string.app_name):expected;
            return metadata!=null && title.equals(metadata.getString(Integer.toString(MediaMetadataRetriever.METADATA_KEY_TITLE)));
        });
    }
    private static int[] point(Instrumentation runner,Activity activity,String tag,float fraction) throws Exception {
        int[] xy=new int[2];
        await(()-> {
            AtomicReference<Boolean> ready=new AtomicReference<>(false);
            ui(runner,()-> {
                View target=activity.findViewById(android.R.id.content).findViewWithTag(tag);
                if(!activity.hasWindowFocus() || target==null || !target.isShown() || !target.isEnabled())return;
                int width=target.getWidth()-target.getPaddingLeft()-target.getPaddingRight();
                if(width<=0 || target.getHeight()<=0)return;
                target.getLocationOnScreen(xy);
                xy[0]+=target.getPaddingLeft()+Math.round(width*fraction);xy[1]+=target.getHeight()/2;
                ready.set(true);
            });
            return ready.get();
        });
        return xy;
    }
    private static void pointer(Instrumentation runner,long down,int[] xy,int action) {
        MotionEvent event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,xy[0],xy[1],0);
        try {runner.sendPointerSync(event);}finally {event.recycle();}
    }
    private static boolean pausedAt(LegacyUrlPlayer.State value,long expected) {
        return value!=null && value.phase==LegacyUrlPlayer.Phase.READY && !value.playing &&
            !value.buffering && Math.abs(value.positionMs-expected)<=250;
    }
    private static void unchanged(Instrumentation runner,LegacyReceiverService service,long expected) throws Exception {
        // Wait for a fresh player snapshot, not just the UI input queue.
        runner.waitForIdleSync();
        LegacyUrlPlayer.State previous=state(runner,service);
        await(()->state(runner,service)!=previous);
        if(!pausedAt(state(runner,service),expected))throw new AssertionError("Cancelled or stale touch moved paused media");
    }
    private static void toggleTime(Instrumentation runner,Activity activity,boolean remaining) throws Exception {
        int[] xy=point(runner,activity,"url-time",.5f);
        long down=SystemClock.uptimeMillis();
        pointer(runner,down,xy,MotionEvent.ACTION_DOWN);pointer(runner,down,xy,MotionEvent.ACTION_UP);
        runner.waitForIdleSync();
        ui(runner,()-> {
            TextView clock=activity.findViewById(android.R.id.content).findViewWithTag("url-time");
            String time=clock.getText().toString().replaceAll("\\p{Cf}","");
            int split=time.indexOf(" / ");
            if(split<=0 || time.startsWith("-")!=remaining)
                throw new AssertionError("URL elapsed/remaining time toggle failed: "+time);
        });
    }
    private static void checkSeek(Instrumentation runner,Activity activity,LegacyReceiverService service,Socket client) throws Exception {
        await(()->pausedAt(state(runner,service),1000));
        long half=state(runner,service).durationMs/2;
        int[] start=point(runner,activity,"url-seek",.8f);
        long down=SystemClock.uptimeMillis();
        pointer(runner,down,start,MotionEvent.ACTION_DOWN);pointer(runner,down,start,MotionEvent.ACTION_CANCEL);
        unchanged(runner,service,1000);
        LegacyGestureChecks.dragToMiddle(runner,activity,"url-seek",.8f);
        try {await(()->pausedAt(state(runner,service),half));}
        catch(AssertionError timeout) {
            LegacyUrlPlayer.State last=state(runner,service);
            throw new AssertionError("FCast midpoint expected "+half+" ms, got "+(last==null?"no media":
                last.positionMs+"/"+last.durationMs+" ms, "+last.phase+", playing="+last.playing+", buffering="+last.buffering),timeout);
        }
        receiveMatching(client,6,body->body.getInt("state")==2 && Math.abs(body.getDouble("time")*1000-half)<=250);
        ui(runner,()-> {
            SeekBar bar=activity.findViewById(android.R.id.content).findViewWithTag("url-seek");
            if(bar.getMax()!=10000 || Math.abs(bar.getProgress()-5000)>350 ||
                    bar.getLayoutDirection()!=View.LAYOUT_DIRECTION_LTR || !bar.requestFocusFromTouch())
                throw new AssertionError("Paused URL seek bar does not reflect the midpoint or accept remote focus");
        });
        runner.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT);
        await(()->pausedAt(state(runner,service),0));
        receiveMatching(client,6,body->body.getInt("state")==2 && body.getDouble("time")<=.25);
        toggleTime(runner,activity,true);toggleTime(runner,activity,false);
    }
    private static void speedKey(Instrumentation runner,Activity activity,String tag,int key) throws Exception {
        AtomicReference<Boolean> focused=new AtomicReference<>(false);
        await(()-> {
            ui(runner,()-> {
                View target=activity.findViewById(android.R.id.content).findViewWithTag(tag);
                if(!activity.hasWindowFocus() || target==null || !target.isShown() || target.getWidth()==0)return;
                if(!target.isEnabled() || !target.requestFocusFromTouch())throw new AssertionError("Cannot focus "+tag);
                focused.set(true);
            });
            return focused.get();
        });
        runner.sendKeyDownUpSync(key);
        runner.waitForIdleSync();
    }
    private static void expectSpeed(Instrumentation runner,LegacyReceiverService service,LegacyUrlPlayer.State paused,float speed,boolean skip) throws Exception {
        await(()-> {
            LegacyUrlPlayer.State value=state(runner,service);
            return pausedAt(value,paused.positionMs) && value.itemId==paused.itemId &&
                Math.abs(value.speed-speed)<.001f && value.skipSilence==skip;
        });
    }
    private static LegacyUrlPlayer.State checkSpeed(Instrumentation runner,Activity activity,LegacyReceiverService service,Socket client) throws Exception {
        LegacyUrlPlayer.State paused=state(runner,service);
        speedKey(runner,activity,"url-speed",KeyEvent.KEYCODE_DPAD_CENTER);
        for(float rate:new float[]{.2f,2.5f,3.5f}) {
            speedKey(runner,activity,"url-speed-"+rate,KeyEvent.KEYCODE_DPAD_CENTER);
            expectSpeed(runner,service,paused,rate,false);
            ui(runner,()-> {
                View root=activity.findViewById(android.R.id.content);
                View choice=root.findViewWithTag("url-speed-"+rate);
                if(choice==null || !choice.hasFocus() || !choice.isSelected())
                    throw new AssertionError("Speed preset lost selection or focus at "+rate);
            });
        }
        speedKey(runner,activity,"url-speed-decrease",KeyEvent.KEYCODE_DPAD_CENTER);
        expectSpeed(runner,service,paused,3.4f,false);
        speedKey(runner,activity,"url-speed-increase",KeyEvent.KEYCODE_DPAD_CENTER);
        expectSpeed(runner,service,paused,3.5f,false);
        speedKey(runner,activity,"url-speed-slider",KeyEvent.KEYCODE_DPAD_RIGHT);
        expectSpeed(runner,service,paused,3.6f,false);
        receiveMatching(client,6,body->body.getInt("state")==2 && Math.abs(body.getDouble("speed")-3.6)<.001 &&
            Math.abs(body.getDouble("time")*1000-paused.positionMs)<=250);
        int[] middle=point(runner,activity,"url-speed-slider",.5f);
        long down=SystemClock.uptimeMillis();
        pointer(runner,down,middle,MotionEvent.ACTION_DOWN);
        pointer(runner,down,middle,MotionEvent.ACTION_UP);
        expectSpeed(runner,service,paused,2.1f,false);
        speedKey(runner,activity,"url-speed-reset",KeyEvent.KEYCODE_DPAD_CENTER);
        expectSpeed(runner,service,paused,1,false);
        speedKey(runner,activity,"url-skip-silence",KeyEvent.KEYCODE_DPAD_CENTER);
        expectSpeed(runner,service,paused,1,true);
        receiveMatching(client,6,body->body.getInt("state")==2 && Math.abs(body.getDouble("speed")-1)<.001 &&
            Math.abs(body.getDouble("time")*1000-paused.positionMs)<=250);
        ui(runner,()-> {
            if(activity.findViewById(android.R.id.content).findViewWithTag("url-skip-silence")==null)
                throw new AssertionError("Speed dialog closed before FCast replaced the item");
        });
        Object network=read(runner,service,"networkState");
        if(!((io.buzincast.core.PlaybackInfo)read(runner,network,"info")).getSkipSilence())
            throw new AssertionError("Playback port lost the skip silence setting");
        LegacyUrlPlayer.State prior=state(runner,service);
        if(!pausedAt(prior,paused.positionMs) || prior.itemId!=paused.itemId || !prior.skipSilence || prior.speed!=1)
            throw new AssertionError("Paused settings changed before FCast replaced the item");
        return prior;
    }
    static void check(Instrumentation runner,Activity activity) throws Exception {
        AtomicReference<LegacyReceiverService> owner=new AtomicReference<>();
        await(()-> {owner.set((LegacyReceiverService)read(runner,activity,"service"));return owner.get()!=null;});
        LegacyReceiverService service=owner.get();
        if(new LegacyPreferences(activity).fcast())throw new AssertionError("FCast must start disabled");
        InetAddress address=LegacyNetwork.select().address;
        byte[] sample;
        try(InputStream input=runner.getContext().getAssets().open("download_formats/movie.mp4");ByteArrayOutputStream bytes=new ByteArrayOutputStream()) {
            byte[] chunk=new byte[4096];int count;while((count=input.read(chunk))!=-1)bytes.write(chunk,0,count);sample=bytes.toByteArray();
        }
        try(JmDNS observer=JmDNS.create(address,"legacy-fcast-test-"+UUID.randomUUID().toString().substring(0,8));
            LegacyUrlScenario.Fixture fixture=new LegacyUrlScenario.Fixture(sample);
            LegacyUrlScenario.Fixture named=new LegacyUrlScenario.Fixture(titled(sample))) {
            // Enable through the actual settings callback used by touch/remote.
            ui(runner,()-> {
                View root=activity.findViewById(android.R.id.content);root.findViewWithTag("nav-settings").performClick();
                View toggle=root.findViewWithTag("fcast_enabled");if(toggle==null)throw new AssertionError("Missing translated FCast setting");toggle.performClick();
            });
            await(()->read(runner,service,"fcast")!=null);
            String name=new LegacyPreferences(activity).name();
            // A sender browses PTR records before resolving the discovered instance.
            // Resolving a name before its asynchronous registration can miss the
            // initial announcement without ever starting a service-type browse.
            ServiceInfo[] visible=observer.list("_fcast._tcp.local.",10000);
            ServiceInfo discovered=null;
            for(ServiceInfo info:visible)if(name.equals(info.getName())) {discovered=info;break;}
            if(discovered==null || discovered.getPort()!=46899 || !"2".equals(discovered.getPropertyString("v")) || !"Buzin Cast".equals(discovered.getPropertyString("appName")))
                throw new AssertionError("FCast discovery: expected name="+name+", result="+description(discovered)+", visible="+descriptions(visible));
            Object advertisement=field(read(runner,service,"fcast"),"discovery");
            try(Socket client=connect(address)) {
                if(new JSONObject(receive(client,11).getBody()).getInt("version")!=2)throw new AssertionError("Wrong FCast version");
                frame(client,12,"");receive(client,13);
                frame(client,1,new JSONObject().put("url","file:///private.mp4").put("container","video/mp4").toString());
                receive(client,9);
                if(state(runner,service)!=null)throw new AssertionError("Invalid source disturbed playback");
                JSONObject request=new JSONObject().put("url","http://127.0.0.1:"+fixture.socket.getLocalPort()+"/sample.mp4")
                    .put("container","video/mp4").put("time",0).put("speed",1).put("headers",new JSONObject().put("X-Legacy-Fixture","fixture"));
                LegacyReceiverSession nativeReceiver=(LegacyReceiverSession)read(runner,service,"session");
                try(Socket idleNative=new Socket(address,nativeReceiver.listeningPort())) {
                    idleNative.getOutputStream().write("OPTIONS * RTSP/1.0\r\nCSeq: 1\r\nContent-Length: 0\r\n\r\n".getBytes("US-ASCII"));
                    await(()->nativeReceiver.connectionCount()>0);
                    frame(client,1,request.toString());receive(client,9);
                    if(state(runner,service)!=null || read(runner,service,"session")!=nativeReceiver)throw new AssertionError("FCast interrupted an idle native peer");
                }
                await(()->nativeReceiver.connectionCount()==0);
                frame(client,1,request.toString());
                await(()->state(runner,service)!=null && state(runner,service).phase==LegacyUrlPlayer.Phase.READY && state(runner,service).playing);
                frame(client,2,"");await(()->!state(runner,service).playing);
                if(read(runner,service,"session")!=nativeReceiver || nativeReceiver.isClosed())throw new AssertionError("FCast restarted the native receiver");
                Object nativeVideo=field(nativeReceiver,"videoPlayer");
                if(field(nativeVideo,"codec")!=null || field(field(nativeVideo,"targets"),"active")!=null)throw new AssertionError("FCast shared the native output");
                frame(client,5,"{\"time\":1}");await(()->Math.abs(state(runner,service).positionMs-1000)<100);
                frame(client,8,"{\"volume\":0.35}");
                receiveMatching(client,7,body->Math.abs(body.getDouble("volume")-.35)<.001);
                JSONObject update=receiveMatching(client,6,body->body.getInt("state")==2);
                if(update.getDouble("duration")<3)throw new AssertionError("FCast did not report media duration");
                LegacyOverlayScenario.reveal(runner,activity,KeyEvent.KEYCODE_DPAD_CENTER);
                checkSeek(runner,activity,service,client);
                frame(client,3,"");await(()->state(runner,service).playing);
                frame(client,2,"");await(()->!state(runner,service).playing);
                frame(client,4,"");
                await(()-> {LegacyReceiverSession session=(LegacyReceiverSession)read(runner,service,"session");return state(runner,service)==null && session!=null && session.listeningPort()>0;});
                SystemClock.sleep(550); // Respect FCast's 500 ms new-item rate limit.
                String plainUrl=request.getString("url");
                String namedUrl="http://127.0.0.1:"+named.socket.getLocalPort()+"/sample.mp4";
                request.put("url",namedUrl);
                request.put("speed",1.25);frame(client,1,request.toString());
                await(()->state(runner,service)!=null && state(runner,service).playing && state(runner,service).speed==1.25f);
                receiveMatching(client,6,body->Math.abs(body.getDouble("speed")-1.25)<.001);
                frame(client,10,"{\"speed\":0.5}");await(()->state(runner,service).speed==.5f);
                receiveMatching(client,6,body->Math.abs(body.getDouble("speed")-.5)<.001);
                frame(client,2,"");await(()->!state(runner,service).playing);
                LegacyOverlayScenario.reveal(runner,activity,KeyEvent.KEYCODE_DPAD_CENTER);
                expectTitle(runner,activity,service,TITLE);
                request.put("url",plainUrl);
                // Consecutive wire commands also have to survive an in-flight
                // Stop/Play replacement; do not wait for a new native listener.
                SystemClock.sleep(550); // Respect FCast's 500 ms new-item rate limit.
                int[] held=point(runner,activity,"url-seek",.8f);
                LegacyUrlPlayer.State outgoing=state(runner,service);
                long down=SystemClock.uptimeMillis();
                pointer(runner,down,held,MotionEvent.ACTION_DOWN);
                try {
                    frame(client,4,"");frame(client,1,request.toString());frame(client,2,"");
                    frame(client,5,"{\"time\":2}");frame(client,8,"{\"volume\":0.4}");frame(client,10,"{\"speed\":0.75}");
                    await(()-> {
                        LegacyUrlPlayer.State value=state(runner,service);
                        return pausedAt(value,2000) && value.speed==.75f && Math.abs(value.positionMs-2000)<100 &&
                            value.seekable && value.itemId!=outgoing.itemId && value.durationMs==outgoing.durationMs;
                    });
                    receiveMatching(client,7,body->Math.abs(body.getDouble("volume")-.4)<.001);
                    expectTitle(runner,activity,service,"");
                } finally {pointer(runner,down,held,MotionEvent.ACTION_UP);}
                unchanged(runner,service,2000);
                LegacyOverlayScenario.reveal(runner,activity,KeyEvent.KEYCODE_DPAD_CENTER);
                LegacyUrlPlayer.State previous=checkSpeed(runner,activity,service,client);
                // Direct Play must retire the open dialog and its per-item settings even without Stop.
                frame(client,1,request.put("url",namedUrl).put("speed",1.25).toString());
                frame(client,2,"");frame(client,5,"{\"time\":1}");
                await(()-> {
                    LegacyUrlPlayer.State value=state(runner,service);
                    return pausedAt(value,1000) && value.itemId!=previous.itemId && value.speed==1.25f && !value.skipSilence;
                });
                LegacyOverlayScenario.reveal(runner,activity,KeyEvent.KEYCODE_DPAD_CENTER);
                expectTitle(runner,activity,service,TITLE);
                receiveMatching(client,6,body->body.getInt("state")==2 && Math.abs(body.getDouble("speed")-1.25)<.001 &&
                    Math.abs(body.getDouble("time")-1)<=.25);
                ui(runner,()-> {
                    if(activity.findViewById(android.R.id.content).findViewWithTag("url-skip-silence")!=null)
                        throw new AssertionError("Previous item's speed dialog survived FCast replacement");
                });
                frame(client,4,"");
                await(()-> {LegacyReceiverSession session=(LegacyReceiverSession)read(runner,service,"session");return state(runner,service)==null && session!=null && session.listeningPort()>0;});
                configure(runner,activity,false);disabled(runner,service);
                if(field(advertisement,"multicast")!=null || !((ExecutorService)field(advertisement,"worker")).isTerminated())throw new AssertionError("FCast discovery retained workers or multicast lock");
            }
            configure(runner,activity,true);
            await(()-> {
                Object receiver=read(runner,service,"fcast");
                ServerSocket listener=receiver==null?null:(ServerSocket)field(receiver,"listener");
                return listener!=null && listener.isBound() && !listener.isClosed();
            });
            // Incomplete frames time out without retiring the listening service.
            try(Socket partial=connect(address)) {
                receive(partial,11);partial.getOutputStream().write(new byte[]{2});partial.getOutputStream().flush();
                long deadline=SystemClock.elapsedRealtime()+9000;boolean ended=false;
                // The periodic state writer may be interrupted in the middle
                // of an outbound frame during the intentional timeout. Prove
                // transport EOF/reset, rather than requiring an additional complete
                // FCast frame from a socket that is expected to be closed.
                InputStream input=partial.getInputStream();byte[] drain=new byte[4096];
                while(SystemClock.elapsedRealtime()<deadline) {
                    try {
                        partial.setSoTimeout((int)Math.max(1,deadline-SystemClock.elapsedRealtime()));
                        if(input.read(drain)<0) {ended=true;break;}
                    } catch(SocketTimeoutException open) {break;}
                    catch(SocketException reset) {ended=true;break;}
                }
                if(!ended)throw new AssertionError("Partial FCast frame remained open");
            }
            await(()-> {Object receiver=read(runner,service,"fcast");return receiver!=null && field(receiver,"client")==null;});
            try(Socket client=connect(address)) {receive(client,11);frame(client,12,"");receive(client,13);}
        }finally {configure(runner,activity,false);disabled(runner,service);}
    }
    private static String description(ServiceInfo info) {return info==null?"missing":info.getName()+":"+info.getPort()+",v="+info.getPropertyString("v")+",appName="+info.getPropertyString("appName");}
    private static String descriptions(ServiceInfo[] infos) {StringBuilder value=new StringBuilder();for(ServiceInfo info:infos)value.append("[").append(description(info)).append("]");return value.toString();}
}
