package io.buzincast.fireos3probe;

/** Bounded, per-stream counters. No frame data, peer identity or wall-clock time is retained. */
public final class LegacyVideoStats {
    public static final class Snapshot {
        public final long frames,rendered,drops,bitrateBps,jitterUs;
        public final int fps;
        public final boolean hevc;
        Snapshot(long frames,long rendered,long drops,int fps,long bitrateBps,long jitterUs,boolean hevc) {
            this.frames=frames;this.rendered=rendered;this.drops=drops;this.fps=fps;
            this.bitrateBps=bitrateBps;this.jitterUs=jitterUs;this.hevc=hevc;
        }
    }
    private static final long SECOND=1_000_000_000L;
    private final long[] intervals=new long[60];
    private int generation,fps,at,intervalCount;
    private long frames,rendered,drops,bitrate,windowStart,windowFrames,windowBytes,lastOutput;
    private boolean windowStarted,outputStarted,hevc;

    synchronized void reset(int nextGeneration) {
        generation=nextGeneration;fps=at=intervalCount=0;
        frames=rendered=drops=bitrate=windowStart=windowFrames=windowBytes=lastOutput=0;
        windowStarted=outputStarted=hevc=false;
    }
    private void advance(long now) {
        if(!windowStarted) {windowStarted=true;windowStart=now;return;}
        long elapsed=now-windowStart;
        if(elapsed<SECOND)return;
        fps=(int)Math.round(windowFrames*(double)SECOND/elapsed);
        bitrate=Math.round(windowBytes*8.0*SECOND/elapsed);
        windowStart=now;windowFrames=windowBytes=0;
    }
    synchronized void input(int epoch,int bytes,long now,boolean hevc) {
        if(epoch!=generation)return;
        this.hevc=hevc;advance(now);frames++;windowFrames++;windowBytes+=bytes;
    }
    synchronized void discarded(int epoch,int count) {
        if(epoch==generation && count>0)drops+=count;
    }
    synchronized void output(int epoch,boolean shown,long now) {
        if(epoch!=generation)return;
        if(!shown) {drops++;return;}
        rendered++;
        if(outputStarted && now>=lastOutput) {
            long interval=now-lastOutput;
            // A paused stream or a newly attached display is not a pacing sample.
            if(interval<=SECOND) {
                intervals[at]=interval;at=(at+1)%intervals.length;
                intervalCount=Math.min(intervals.length,intervalCount+1);
            } else {at=intervalCount=0;}
        }
        outputStarted=true;lastOutput=now;
    }
    synchronized Snapshot snapshot(long now) {
        advance(now);
        double sum=0,squares=0;
        for(int i=0;i<intervalCount;i++) {double value=intervals[i];sum+=value;squares+=value*value;}
        double mean=intervalCount==0?0:sum/intervalCount;
        long jitter=intervalCount<2?0:(long)(Math.sqrt(Math.max(0,squares/intervalCount-mean*mean))/1000);
        return new Snapshot(frames,rendered,drops,fps,bitrate,jitter,hevc);
    }
}
