package io.buzincast.legacy;

import android.app.Activity;
import android.app.Instrumentation;
import android.graphics.Bitmap;
import android.media.AudioManager;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.TextureView;
import io.buzincast.fireos3probe.LegacyDacp;
import io.buzincast.fireos3probe.LegacyReceiverSession;
import io.buzincast.fireos3probe.LegacyUrlPlayer;
import io.buzincast.fireos3probe.LegacyUrlRequest;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Real service arbitration, TextureView, platform media focus and UI controls on API17 and API22. */
final class LegacyUrlScenario {
    private static Object field(Object object,String name) throws Exception {
        java.lang.reflect.Field field=object.getClass().getDeclaredField(name);field.setAccessible(true);return field.get(object);
    }
    private interface Check {boolean ready() throws Exception;}
    private static void await(Check check) throws Exception {
        long until=SystemClock.elapsedRealtime()+20000;
        while(SystemClock.elapsedRealtime()<until) {if(check.ready())return;SystemClock.sleep(20);}
        throw new AssertionError("URL service did not settle at "+new Throwable().getStackTrace()[1]);
    }
    private static void ui(Instrumentation runner,Runnable action) {
        AtomicReference<Throwable> failure=new AtomicReference<>();
        runner.runOnMainSync(()-> {try {action.run();}catch(Throwable error) {failure.set(error);}});
        if(failure.get()!=null)throw new AssertionError(failure.get());
    }
    private static LegacyReceiverService service(Instrumentation runner,Activity activity) throws Exception {
        AtomicReference<LegacyReceiverService> service=new AtomicReference<>();
        await(()-> {ui(runner,()-> {try {service.set((LegacyReceiverService)field(activity,"service"));}catch(Exception error) {throw new AssertionError(error);}});return service.get()!=null;});
        return service.get();
    }
    private static LegacyUrlPlayer.State state(Instrumentation runner,LegacyReceiverService service) {
        AtomicReference<LegacyUrlPlayer.State> result=new AtomicReference<>();ui(runner,()->result.set(service.urlState()));return result.get();
    }
    private static LegacyReceiverSession nativeSession(Instrumentation runner,LegacyReceiverService service) {
        AtomicReference<LegacyReceiverSession> result=new AtomicReference<>();
        ui(runner,()-> {try {result.set((LegacyReceiverSession)field(service,"session"));}catch(Exception error) {throw new AssertionError(error);}});return result.get();
    }
    private static LegacyUrlPlayer activePlayer(Instrumentation runner,LegacyReceiverService service) {
        AtomicReference<LegacyUrlPlayer> result=new AtomicReference<>();
        ui(runner,()-> {try {result.set((LegacyUrlPlayer)field(service,"urlPlayer"));}catch(Exception error) {throw new AssertionError(error);}});
        if(result.get()==null)throw new AssertionError("No URL player to retire");
        return result.get();
    }
    private static void awaitRelease(Instrumentation runner,LegacyReceiverService service,LegacyReceiverSession initial,
            Socket peer,LegacyUrlPlayer player,boolean failed) throws Exception {
        // The RTSP listener stays up during playback and urlState() clears as soon as
        // shutdown starts. Neither proves the worker and the service released the item.
        if(!player.awaitClosed(10000) || player.state().phase!=LegacyUrlPlayer.Phase.CLOSED || player.state().failure!=null)
            throw new AssertionError("URL player did not close cleanly");
        await(()-> {
            AtomicReference<Boolean> released=new AtomicReference<>(false);
            ui(runner,()-> {try {
                if(field(service,"session")!=initial || initial.isClosed() || initial.listeningPort()!=peer.getPort())
                    throw new AssertionError("URL shutdown replaced the native receiver or its listener");
                released.set(field(service,"urlPlayer")==null && field(service,"pendingUrl")==null &&
                    !(Boolean)field(service,"urlRequested") && !(Boolean)field(service,"urlStopping") &&
                    service.urlState()==null);
            }catch(Exception error) {throw new AssertionError(error);}});
            return released.get();
        });
        ui(runner,()-> {
            if(new LegacyReceiverService.State(service).urlError!=failed)
                throw new AssertionError("Wrong URL error state after shutdown");
        });
        options(peer);
    }
    static long pausedPosition(Instrumentation runner,LegacyReceiverService service) throws Exception {
        long end=SystemClock.elapsedRealtime()+1500,last=-1,stable=SystemClock.elapsedRealtime();
        while(SystemClock.elapsedRealtime()<end) {
            LegacyUrlPlayer.State value=state(runner,service);
            if(value!=null && value.phase==LegacyUrlPlayer.Phase.READY && !value.playing && !value.buffering) {
                if(value.positionMs!=last) {android.util.Log.i("LegacyUrlPause","Paused clock settled from "+last+" to "+value.positionMs);last=value.positionMs;stable=SystemClock.elapsedRealtime();}
                else if(SystemClock.elapsedRealtime()-stable>=350)return last;
            } else {last=-1;stable=SystemClock.elapsedRealtime();}
            SystemClock.sleep(10);
        }
        throw new AssertionError("URL paused clock did not stabilize within 1.5 seconds");
    }
    static void check(Instrumentation runner,Activity activity) throws Exception {
        LegacyReceiverService service=service(runner,activity);
        await(()->nativeSession(runner,service)!=null && nativeSession(runner,service).listeningPort()>0);
        LegacyReceiverSession initial=nativeSession(runner,service);
        byte[] sample;
        try(InputStream input=runner.getContext().getAssets().open("url_sample.mp4");ByteArrayOutputStream bytes=new ByteArrayOutputStream()) {
            byte[] chunk=new byte[4096];int count;while((count=input.read(chunk))!=-1)bytes.write(chunk,0,count);sample=bytes.toByteArray();
        }
        try(Fixture fixture=new Fixture(sample);Socket nativePeer=new Socket("127.0.0.1",initial.listeningPort())) {
            options(nativePeer);
            String location="http://127.0.0.1:"+fixture.socket.getLocalPort();
            LegacyUrlRequest request=new LegacyUrlRequest(location+"/sample.mp4",0,Collections.singletonMap("X-Legacy-Fixture","fixture"));
            ui(runner,()-> {
                service.loadUrl(request);service.stopUrl();
                service.loadUrl(request);service.stopUrl();
                service.loadUrl(request);
                service.control(LegacyDacp.Command.PAUSE,null);
            });
            await(()-> {LegacyUrlPlayer.State state=state(runner,service);return state!=null && state.phase==LegacyUrlPlayer.Phase.READY && state.width==160 && !state.playing;});
            LegacyOverlayScenario.hidden(runner,activity);
            long initiallyPaused=state(runner,service).positionMs;SystemClock.sleep(200);
            if(Math.abs(state(runner,service).positionMs-initiallyPaused)>60)throw new AssertionError("Pause during output handoff was lost");
            ui(runner,()->service.control(LegacyDacp.Command.PLAY,null));await(()->state(runner,service).playing);
            if(initial.isClosed() || nativeSession(runner,service)!=initial)throw new AssertionError("URL playback restarted the native receiver");
            Object nativeVideo=field(initial,"videoPlayer");
            if(field(nativeVideo,"codec")!=null || field(field(nativeVideo,"targets"),"active")!=null)
                throw new AssertionError("Native output overlapped the URL player");
            // This connection predates URL load and remains open through all
            // subsequent URL controls, errors and native audio takeover.
            options(nativePeer);
            runner.sendKeyDownUpSync(KeyEvent.KEYCODE_MEDIA_PAUSE);
            await(()->state(runner,service)!=null && !state(runner,service).playing);
            ui(runner,()-> {
                View controls=activity.findViewById(android.R.id.content).findViewWithTag("url-controls");
                if(controls==null || controls.getVisibility()!=View.VISIBLE)throw new AssertionError("URL controls are missing");
                View toggle=controls.findViewWithTag("url-toggle");
                if(!toggle.isEnabled())throw new AssertionError("URL play control is disabled");
                // Exercise the same click callback used by touch, then pause with a real media key.
                toggle.performClick();
            });
            await(()->state(runner,service).playing && state(runner,service).positionMs>=200);
            ui(runner,()-> {
                View subtitles=activity.findViewById(android.R.id.content).findViewWithTag("url-subtitles");
                if(!subtitles.requestFocus())throw new AssertionError("Subtitle control cannot receive remote focus");
            });
            runner.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
            runner.waitForIdleSync();
            ui(runner,()-> {
                View choose=activity.findViewById(android.R.id.content).findViewWithTag("subtitle-choose");
                if(choose==null || !choose.hasFocus())throw new AssertionError("Subtitle dialog did not take remote focus");
            });
            long beforeSubtitleBack=state(runner,service).positionMs;
            runner.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            runner.waitForIdleSync();
            ui(runner,()-> {
                View root=activity.findViewById(android.R.id.content);
                if(root.findViewWithTag("subtitle-choose")!=null || !root.findViewWithTag("url-subtitles").hasFocus())
                    throw new AssertionError("Back did not close the subtitle dialog and restore remote focus");
            });
            await(()-> {LegacyUrlPlayer.State value=state(runner,service);return value!=null && value.playing && value.positionMs>beforeSubtitleBack;});
            runner.sendKeyDownUpSync(KeyEvent.KEYCODE_MEDIA_PAUSE);
            await(()->!state(runner,service).playing);
            long paused=pausedPosition(runner,service);SystemClock.sleep(350);
            if(Math.abs(state(runner,service).positionMs-paused)>60)throw new AssertionError("Service pause kept advancing: "+paused+" -> "+state(runner,service).positionMs);
            LegacySubtitleScenario.check(runner,activity,service);
            LegacyOverlayScenario.ensureVisible(runner,activity);
            ui(runner,()-> {
                View root=activity.findViewById(android.R.id.content);
                if(!root.findViewWithTag("url-speed").requestFocus())throw new AssertionError("Speed control cannot receive remote focus");
            });
            runner.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
            runner.waitForIdleSync();
            ui(runner,()-> {
                View root=activity.findViewById(android.R.id.content);
                View rate=root.findViewWithTag("url-speed-2.0");if(rate==null || !rate.requestFocus())throw new AssertionError("Speed choice cannot receive remote focus");
                if(!rate.isShown() || rate.getWidth()==0)throw new AssertionError("Speed dialog did not finish layout before remote input");
            });
            runner.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
            runner.waitForIdleSync();
            await(()->state(runner,service).speed==2);
            ui(runner,()-> {
                View choice=activity.findViewById(android.R.id.content).findViewWithTag("url-speed-2.0");
                if(choice==null || !choice.hasFocus() || !choice.isSelected())
                    throw new AssertionError("Speed choice did not keep focus and selection");
            });
            runner.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            runner.waitForIdleSync();
            ui(runner,()-> {
                View root=activity.findViewById(android.R.id.content);
                if(!root.findViewWithTag("url-speed").hasFocus())throw new AssertionError("Speed dialog did not restore control focus");
                root.findViewWithTag("url-speed").performClick();root.findViewWithTag("url-speed-1.0").performClick();
                root.findViewWithTag("url-speed-close").performClick();
                if(!root.findViewWithTag("url-speed").hasFocus())throw new AssertionError("Close did not restore speed focus");
            });
            await(()->state(runner,service).speed==1);
            if(state(runner,service).playing)throw new AssertionError("Speed selection resumed a paused player");
            ui(runner,()-> {try {
                Bitmap frame=((TextureView)field(activity,"texture")).getBitmap();
                if(frame==null)throw new AssertionError("URL output has no TextureView frame");
                int colored=0;
                for(int y=0;y<frame.getHeight();y+=8)for(int x=0;x<frame.getWidth();x+=8) {
                    int pixel=frame.getPixel(x,y);if((pixel>>16 & 255)>80 || (pixel>>8 & 255)>80 || (pixel & 255)>80)colored++;
                }
                frame.recycle();if(colored<50)throw new AssertionError("URL output stayed blank");
            }catch(Exception error) {throw new AssertionError(error);}});
            // URL playback participates in the same platform focus policy as native music.
            ui(runner,()->service.control(LegacyDacp.Command.PLAY,null));await(()->state(runner,service).playing);
            try {
                LegacySystemMediaScenario.requestFocus(runner,activity,AudioManager.AUDIOFOCUS_GAIN_TRANSIENT);
                await(()->!state(runner,service).playing);
                ui(runner,()-> {if(!new LegacyReceiverService.State(service).audioSuppressed)throw new AssertionError("URL ignored transient focus loss");});
            }finally {LegacySystemMediaScenario.releaseFocus(runner);}
            ui(runner,()->service.control(LegacyDacp.Command.PLAY,null));await(()->state(runner,service).playing);
            try {
                LegacySystemMediaScenario.requestFocus(runner,activity,AudioManager.AUDIOFOCUS_GAIN);
                await(()->!state(runner,service).playing);
            }finally {LegacySystemMediaScenario.releaseFocus(runner);}
            ui(runner,()-> {
                service.control(LegacyDacp.Command.RESUME,null);
                if(!new LegacyReceiverService.State(service).audioSuppressed)throw new AssertionError("URL seek release cleared permanent focus loss without Play");
            });
            ui(runner,()->service.control(LegacyDacp.Command.PLAY,null));await(()->state(runner,service).playing);
            ui(runner,()-> {if(new LegacyReceiverService.State(service).audioSuppressed)throw new AssertionError("URL Play did not recover focus");service.control(LegacyDacp.Command.PAUSE,null);});
            await(()->!state(runner,service).playing);
            ui(runner,()->service.control(LegacyDacp.Command.REWIND,null));
            await(()->state(runner,service).positionMs<60);
            LegacyUrlPlayer back=activePlayer(runner,service);
            ui(runner,activity::onBackPressed);
            awaitRelease(runner,service,initial,nativePeer,back,false);
            // Capture the player before the HTTP fixture is allowed to send its 404.
            ui(runner,()->service.loadUrl(new LegacyUrlRequest(location+"/missing",0,request.headers)));
            LegacyUrlPlayer missing;
            try {
                if(!fixture.missingRequested.await(10,TimeUnit.SECONDS))throw new AssertionError("Missing URL was never requested");
                missing=activePlayer(runner,service);
            } finally {fixture.sendMissing.countDown();}
            awaitRelease(runner,service,initial,nativePeer,missing,true);
            // A paused clip cannot reach EOF and falsely satisfy the Stop check.
            ui(runner,()-> {service.loadUrl(request);service.control(LegacyDacp.Command.PAUSE,null);});
            await(()-> {LegacyUrlPlayer.State value=state(runner,service);return value!=null && value.phase==LegacyUrlPlayer.Phase.READY && !value.playing;});
            ui(runner,()-> {if(new LegacyReceiverService.State(service).urlError)throw new AssertionError("Previous URL failure survived a successful replacement");});
            LegacyUrlPlayer stopped=activePlayer(runner,service);
            runner.sendKeyDownUpSync(KeyEvent.KEYCODE_MEDIA_STOP);
            awaitRelease(runner,service,initial,nativePeer,stopped,false);
            ui(runner,()->service.loadUrl(request));
            await(()-> {LegacyUrlPlayer.State value=state(runner,service);return value!=null && value.phase==LegacyUrlPlayer.Phase.READY;});
            // A real native ALAC stream must take output back from URL playback,
            // with the same listener/session and without simultaneous audible output.
            LegacyUrlPlayer retiredUrl=activePlayer(runner,service);
            LegacyPlainAudioScenario.check(runner,activity,()-> {
                if(state(runner,service)!=null || nativeSession(runner,service)!=initial || initial.isClosed())
                    throw new AssertionError("Native audio takeover did not preserve the receiver");
                try {
                    if(!retiredUrl.awaitClosed(0))throw new AssertionError("Native audio gained output before URL release");
                    options(nativePeer);
                }catch(Exception error) {throw new AssertionError(error);}
            });
            // The plain-audio suite deliberately restarts the receiver later
            // to test recovery from permanent focus loss. Identity is checked
            // above at takeover, before that explicit user restart.
        }
    }
    private static void options(Socket socket) throws Exception {
        socket.setSoTimeout(3000);socket.getOutputStream().write("OPTIONS * RTSP/1.0\r\nCSeq: 1\r\nContent-Length: 0\r\n\r\n".getBytes("US-ASCII"));
        ByteArrayOutputStream header=new ByteArrayOutputStream();String text="";
        while(header.size()<8192 && !text.endsWith("\r\n\r\n")) {int value=socket.getInputStream().read();if(value<0)break;header.write(value);text=header.toString("US-ASCII");}
        if(!text.startsWith("RTSP/1.0 200 OK"))throw new AssertionError("Native listener disappeared during URL playback");
    }
    static final class Fixture implements java.io.Closeable {
        final ServerSocket socket=new ServerSocket(0,8,InetAddress.getByName("127.0.0.1"));
        final CountDownLatch missingRequested=new CountDownLatch(1),sendMissing=new CountDownLatch(1);
        final Thread worker;volatile boolean closed;
        Fixture(byte[] sample) throws Exception {
            worker=new Thread(()-> {
                while(!closed)try(Socket client=socket.accept()) {
                    client.setSoTimeout(3000);ByteArrayOutputStream raw=new ByteArrayOutputStream();String header="";
                    while(raw.size()<8192 && !header.endsWith("\r\n\r\n")) {int value=client.getInputStream().read();if(value<0)break;raw.write(value);header=raw.toString("US-ASCII");}
                    if(header.isEmpty())continue;
                    boolean found=header.startsWith("GET /sample.mp4 ") && header.toLowerCase(java.util.Locale.US).contains("\r\nx-legacy-fixture: fixture\r\n");
                    if(header.startsWith("GET /missing ")) {
                        missingRequested.countDown();sendMissing.await(10,TimeUnit.SECONDS);
                    }
                    String response=found?"HTTP/1.1 200 OK\r\nContent-Type: video/mp4\r\nContent-Length: "+sample.length+"\r\nConnection: close\r\n\r\n":"HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
                    client.getOutputStream().write(response.getBytes("US-ASCII"));if(found)client.getOutputStream().write(sample);
                }catch(Exception error) {if(closed)break;}
            },"legacy-url-service-fixture");worker.start();
        }
        @Override public void close() throws java.io.IOException {
            closed=true;sendMissing.countDown();socket.close();try {worker.join(4000);}catch(InterruptedException error) {Thread.currentThread().interrupt();throw new java.io.IOException(error);}
            if(worker.isAlive())throw new java.io.IOException("HTTP fixture did not close");
        }
    }
}
