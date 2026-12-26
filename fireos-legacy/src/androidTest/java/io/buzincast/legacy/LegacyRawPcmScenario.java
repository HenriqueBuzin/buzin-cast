package io.buzincast.legacy;

import android.app.Activity;
import android.app.Instrumentation;
import android.os.SystemClock;
import io.buzincast.fireos3probe.LegacyReceiverSession;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import static io.buzincast.legacy.LegacyApprovalScenario.read;

/** Deterministic, non-musical PCM input through the native callback, worker and actual AudioTrack. */
final class LegacyRawPcmScenario {
    private static final int SPF=352, PACKETS=12, TAIL=128, FRAMES=SPF*PACKETS+TAIL;
    private static short sample(int frame,int channel) {
        return (short)(((frame*(channel==0?257:911)+(channel==0?0x1234:0xabcd))&0xffff)-32768);
    }
    private static byte[] payload(int first,int frames) {
        byte[] result=new byte[frames*4];
        for(int i=0;i<frames;i++)for(int c=0;c<2;c++) {
            short value=sample(first+i,c);int p=i*4+c*2;
            result[p]=(byte)value;result[p+1]=(byte)(value>>8);
        }
        return result;
    }
    private static long time(long base,int frame) {return base+frame*1000000000L/44100;}
    private static void reject(Method decode,Object decoder,byte[] bytes,long pts) throws Exception {
        try {decode.invoke(decoder,bytes,pts);throw new AssertionError("Malformed PCM reached native timeline");}
        catch(InvocationTargetException error) {
            if(!(error.getCause() instanceof IOException))throw error;
        }
    }
    /** Independent direct-JNI validation of the decoder even if the Java queue filters a packet. */
    private static void invalidInput() throws Exception {
        Class<?> type=Class.forName("io.buzincast.fireos3probe.LegacyAudioDecoder");
        Constructor<?> constructor=type.getDeclaredConstructor(int.class,int.class,int.class,int.class);
        constructor.setAccessible(true);
        Object decoder=constructor.newInstance(1,SPF,1,95);
        Method decode=type.getDeclaredMethod("decode",byte[].class,long.class);decode.setAccessible(true);
        Method stats=type.getDeclaredMethod("stats");stats.setAccessible(true);
        Method pcm=type.getDeclaredMethod("read",short[].class,int.class);pcm.setAccessible(true);
        Method close=type.getDeclaredMethod("close");close.setAccessible(true);
        long pts=System.nanoTime();
        try {
            reject(decode,decoder,null,pts);reject(decode,decoder,new byte[0],pts);
            reject(decode,decoder,new byte[3],pts);reject(decode,decoder,new byte[4096*4+4],pts);
            reject(decode,decoder,payload(0,1),-1);reject(decode,decoder,payload(0,1),Long.MAX_VALUE);
            if(((long[])stats.invoke(decoder))[0]!=0)throw new AssertionError("Rejected PCM produced samples");
            decode.invoke(decoder,payload(0,SPF),pts);
            short[] output=new short[SPF*2];
            if((Integer)pcm.invoke(decoder,output,SPF)!=output.length)throw new AssertionError("Native PCM read failed");
            for(int i=0;i<output.length;i++)if(output[i]!=sample(i/2,i%2))
                throw new AssertionError("Native PCM read did not preserve sample "+i);
            if(((long[])stats.invoke(decoder))[0]!=output.length)throw new AssertionError("Native PCM sample count differs");
        } finally {close.invoke(decoder);}
    }
    private static final class Tap implements LegacyReceiverSession.Capture {
        final ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        final DataOutputStream records=new DataOutputStream(bytes);
        volatile int frames;
        volatile boolean active=true;
        Tap(long base) throws IOException {records.writeBytes("BPCM1");records.writeLong(base);}
        @Override public boolean active() {return active;}
        @Override public void video(byte[] bytes,long pts,int width,int height,boolean hevc) {}
        @Override public synchronized void audio(short[] pcm,int offset,int count,long pts) {
            if(!active)return;
            if(count<=0 || count%2!=0 || frames+count/2>FRAMES) {
                active=false;frames=-1;return;
            }
            try {
                records.writeLong(pts);records.writeInt(count/2);
                for(int i=offset;i<offset+count;i++) {records.writeByte(pcm[i]);records.writeByte(pcm[i]>>8);}
                frames+=count/2;
            } catch(IOException error) {throw new AssertionError(error);}
        }
        @Override public void ended() {active=false;}
        synchronized byte[] finish() {active=false;return bytes.toByteArray();}
    }
    static void check(Instrumentation runner,Activity activity,LegacyReceiverSession session) throws Exception {
        invalidInput();
        Method replay=session.getClass().getDeclaredMethod("replayAudio",byte[].class,int.class,int.class,long.class,float.class,boolean.class,boolean.class);
        replay.setAccessible(true);
        Object player=read(runner,session,"audioPlayer");
        int before=(Integer)read(runner,player,"playEvents");
        LegacyReceiverSession.Capture previous=(LegacyReceiverSession.Capture)read(runner,session,"capture");
        long base=System.nanoTime();Tap tap=new Tap(base);
        session.capture(tap);
        try {
            for(int i=0;i<PACKETS;i++) {
                int first=i*SPF;
                replay.invoke(session,payload(first,SPF),1,i==0?SPF:0,time(base,first),-144f,i==0,false);
            }
            // A malformed frame must be ignored; the valid short tail still plays.
            replay.invoke(session,new byte[3],1,0,time(base,PACKETS*SPF),-144f,false,false);
            replay.invoke(session,payload(PACKETS*SPF,TAIL),1,0,time(base,PACKETS*SPF),-144f,false,false);
            long until=SystemClock.elapsedRealtime()+10000;
            boolean played=false;
            while(SystemClock.elapsedRealtime()<until && tap.frames>=0) {
                played=(Integer)read(runner,player,"playEvents")>before;
                if(played && tap.frames==FRAMES && session.audioOutputActive())break;
                if(session.isClosed())throw new AssertionError("PCM closed the live receiver");
                SystemClock.sleep(10);
            }
            if(!played || tap.frames!=FRAMES || !session.audioOutputActive())
                throw new AssertionError("PCM callback/timeline/AudioTrack did not complete: "+tap.frames+" frames");
            LegacyRtspProbe.write(activity,"advertisement-pcm.bin",tap.finish());
        } finally {
            tap.active=false;
            session.capture(previous);
            if(!session.isClosed())replay.invoke(session,new byte[0],1,0,0L,-144f,true,false);
        }
    }
}
