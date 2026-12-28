package io.buzincast.fireos3probe;

import java.nio.ByteBuffer;
import java.nio.charset.Charset;

/** JNI entry points shared by the app and its separate debug-only test frontend. */
final class NativeReceiver {
    static native boolean checkNativeParser();
    static native byte[][] createTlsIdentity();
    static native long startReceiver(String keyPath, VideoFrameQueue callback);
    static long startNetworkReceiver(String keyPath, VideoFrameQueue callback, String identity,
                                    String address, int prefix, String name, int port, int width,int height,int fps) {
        return startNetworkReceiver(keyPath,callback,identity,address,prefix,name,port,width,height,fps,false);
    }
    static long startNetworkReceiver(String keyPath, VideoFrameQueue callback, String identity,
                                    String address, int prefix, String name, int port, int width,int height,int fps,boolean requirePin) {
        return startNetworkReceiver(keyPath,callback,identity,address,prefix,name,port,width,height,fps,requirePin,true);
    }
    static long startNetworkReceiver(String keyPath, VideoFrameQueue callback, String identity,
                                    String address, int prefix, String name, int port, int width,int height,int fps,boolean requirePin,boolean allowNewConnections) {
        return startNetworkReceiver(keyPath,callback,identity,address,prefix,name,port,width,height,fps,requirePin,allowNewConnections,true,true,true,false,-1,true,true);
    }
    static long startNetworkReceiver(String keyPath,VideoFrameQueue callback,String identity,String address,int prefix,
                                    String name,int port,int width,int height,int fps,boolean requirePin,boolean allowNewConnections,
                                    boolean advertiseVideo,boolean advertiseMirroring,boolean advertiseAudio,boolean overscanned,int audioLatencyMs,
                                    boolean alacEnabled,boolean aacEnabled) {
        return startNetworkReceiver(keyPath,callback,identity,address,prefix,name,port,width,height,fps,requirePin,allowNewConnections,
            advertiseVideo,advertiseMirroring,advertiseAudio,overscanned,audioLatencyMs,alacEnabled,aacEnabled,false);
    }
    static long startNetworkReceiver(String keyPath,VideoFrameQueue callback,String identity,String address,int prefix,
                                    String name,int port,int width,int height,int fps,boolean requirePin,boolean allowNewConnections,
                                    boolean advertiseVideo,boolean advertiseMirroring,boolean advertiseAudio,boolean overscanned,int audioLatencyMs,
                                    boolean alacEnabled,boolean aacEnabled,boolean hevcEnabled) {
        boolean hevc=hevcEnabled && android.os.Build.VERSION.SDK_INT>=21 && advertiseMirroring && callback!=null && callback.allowsHevc();
        return createNetworkReceiver(keyPath,callback,identity,address,prefix,
                name == null ? null : name.getBytes(Charset.forName("UTF-8")),port,width,height,fps,requirePin,allowNewConnections,advertiseVideo,advertiseMirroring,advertiseAudio,overscanned,audioLatencyMs,alacEnabled,aacEnabled,hevc);
    }
    private static native long createNetworkReceiver(String keyPath, VideoFrameQueue callback, String identity,
                                                     String address, int prefix, byte[] utf8Name, int port,int width,int height,int fps,boolean requirePin,boolean allowNewConnections,
                                                     boolean advertiseVideo,boolean advertiseMirroring,boolean advertiseAudio,boolean overscanned,int audioLatencyMs,
                                    boolean alacEnabled,boolean aacEnabled,boolean hevcEnabled);
    static native boolean setDisplaySize(long handle,int width,int height,int fps);
    static native String[] receiverTxt(long handle, boolean airplay);
    static native int receiverPort(long handle);
    static native void stopReceiver(long handle);
    static native boolean replayVideoFrame(Object callback, ByteBuffer input, int length, long timeNs);
    static native boolean replayReceiverVideo(long handle, ByteBuffer input, int length, long timeNs);
    /** Synthetic fixture only: invoke the real codec admission callback before the native video worker. */
    static native boolean replayReceiverVideoCodec(long handle, ByteBuffer input, int length, long timeNs,boolean hevc);
    static native boolean replayReceiverAudio(long handle, ByteBuffer input, int length, int codec, int spf,
                                              long timeNs, float volume, boolean flush,boolean nativeThread);
    static native boolean replayReceiverMedia(long handle,ByteBuffer input,int length,int kind,long start,long current,long end);
}
