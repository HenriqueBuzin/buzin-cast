package io.buzincast.fireos3probe;

import java.util.ArrayList;
import java.util.List;

/** Coordinates output ownership without ever moving AudioTrack operations off their worker.
 * A completed park means there is no native track, not merely that its gain is zero. */
final class AudioOutputHandoff {
    private boolean worker,releaseFailed;
    private volatile boolean parked;
    private final List<Runnable> waiting=new ArrayList<>();

    synchronized void start() {worker=true;}
    boolean parked() {return parked;}
    void park(Runnable released) {
        boolean immediate;
        synchronized(this) {
            parked=true;
            immediate=!worker && !releaseFailed;
            if(worker)waiting.add(released);
        }
        if(immediate)released.run();
    }
    /** Called only by the worker, after release() has returned or when no track exists. */
    void released() {
        List<Runnable> callbacks;
        synchronized(this) {
            if(!parked || releaseFailed || waiting.isEmpty())return;
            callbacks=new ArrayList<>(waiting);waiting.clear();
        }
        for(Runnable callback:callbacks)callback.run();
    }
    /** Service invalidates the previous output epoch when cancelling a handoff. */
    synchronized void resume() {parked=false;waiting.clear();}
    void stopped(boolean retired) {
        List<Runnable> callbacks;
        synchronized(this) {
            worker=false;releaseFailed=!retired;
            callbacks=retired?new ArrayList<>(waiting):new ArrayList<>();waiting.clear();
        }
        for(Runnable callback:callbacks)callback.run();
    }
}
