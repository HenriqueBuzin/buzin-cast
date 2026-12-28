package io.buzincast.legacy;

import android.app.Activity;
import android.app.Instrumentation;
import android.os.SystemClock;
import io.buzincast.fireos3probe.LegacyReceiverSession;
import io.buzincast.fireos3probe.LegacyHevcDecodeScenario;
import io.buzincast.fireos3probe.ReceiverOptions;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.net.DatagramPacket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import javax.jmdns.impl.DNSIncoming;
import javax.jmdns.impl.DNSRecord;
import static io.buzincast.legacy.LegacyApprovalScenario.*;

/** Compare sender-facing DNS-SD and native server-info after actual settings changes. */
final class LegacyAdvertisementScenario {
    private static final long URL=1L|(1L<<4), MIRROR=1L<<7, AUDIO=1L<<9, MASK=URL|MIRROR|AUDIO;
    private static final long HEVC=1L<<42, CHECKED=MASK|HEVC;
    private static final long PCM=1L<<18,ALAC=1L<<19,AAC=(1L<<20)|(1L<<21),CODECS=PCM|ALAC|AAC;
    private static void click(Instrumentation runner,Activity activity,String tag) {
        ui(runner,()->LegacyRecordingScenario.click(activity,tag));
    }
    private static LegacyReceiverSession session(Instrumentation runner,LegacyReceiverService service) {
        return (LegacyReceiverSession)read(runner,service,"session");
    }
    private static LegacyReceiverSession change(Instrumentation runner,Activity activity,LegacyReceiverService service,String tag) throws Exception {
        LegacyReceiverSession old=session(runner,service);
        click(runner,activity,tag);
        long deadline=SystemClock.elapsedRealtime()+30000;
        while(SystemClock.elapsedRealtime()<deadline) {
            LegacyReceiverSession live=session(runner,service);
            if(live!=null && live!=old && (Boolean)read(runner,service,"running") && old.isClosed())return live;
            SystemClock.sleep(25);
        }
        throw new AssertionError("Receiver was not replaced after "+tag);
    }
    private static ReceiverOptions options(Instrumentation runner,LegacyReceiverSession session) {
        return (ReceiverOptions)read(runner,session,"options");
    }
    private static void discover(LegacyReceiverSession session,long expected,boolean audio) throws Exception {
        discover(session,expected,audio,null,null,null,0);
    }
    private static long featureBits(String text) {
        if(text==null || !text.matches("0x[0-9a-fA-F]{1,8},0x[0-9a-fA-F]{1,8}"))
            throw new AssertionError("Malformed sender feature flags: "+text);
        String[] words=text.split(",");
        return Long.parseLong(words[0].substring(2),16) | (Long.parseLong(words[1].substring(2),16)<<32);
    }
    private static void discover(LegacyReceiverSession session,long expected,boolean audio,Activity activity,
                                 String evidence,String cn,long codecs) throws Exception {
        InetAddress ip=InetAddress.getByName(session.localAddress());
        int port=session.listeningPort(),id=0xB018;
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        DataOutputStream query=new DataOutputStream(bytes);
        query.writeShort(id);query.writeShort(0);query.writeShort(2);query.writeShort(0);query.writeShort(0);query.writeShort(0);
        for(String type:new String[]{"_airplay._tcp.local","_raop._tcp.local"}) {
            for(String label:type.split("\\.")) {byte[] value=label.getBytes("US-ASCII");query.writeByte(value.length);query.write(value);}
            query.writeByte(0);query.writeShort(12);query.writeShort(1);
        }
        byte[] payload=bytes.toByteArray();
        boolean airplaySrv=false,airplayTxt=false,airplayPtr=false,raopSrv=false,raopPtr=false,raopTxt=false;
        boolean captureAirplay=evidence!=null && (!audio || evidence.startsWith("advertisement-hevc-"));
        byte[] captured=null;
        try(MulticastSocket client=new MulticastSocket(new InetSocketAddress(ip,0))) {
            client.setNetworkInterface(NetworkInterface.getByInetAddress(ip));
            client.setTimeToLive(255);client.setLoopbackMode(false);client.setSoTimeout(1000);
            long deadline=SystemClock.elapsedRealtime()+8000;
            while(SystemClock.elapsedRealtime()<deadline) {
                client.send(new DatagramPacket(payload,payload.length,InetAddress.getByName("224.0.0.251"),5353));
                byte[] buffer=new byte[9000];DatagramPacket packet=new DatagramPacket(buffer,buffer.length);
                try {client.receive(packet);}catch(SocketTimeoutException retry){continue;}
                if(packet.getLength()<12 || (buffer[0]&255)!=(id>>8) || (buffer[1]&255)!=(id&255))continue;
                DNSIncoming incoming=new DNSIncoming(packet);
                if(!incoming.isResponse())continue;
                for(DNSRecord record:incoming.getAllAnswers()) {
                    if(record instanceof DNSRecord.Service) {
                        boolean samePort=((DNSRecord.Service)record).getPort()==port;
                        airplaySrv|=samePort && record.getName().endsWith("._airplay._tcp.local.");
                        raopSrv|=samePort && record.getName().endsWith("._raop._tcp.local.");
                    } else if(record instanceof DNSRecord.Pointer) {
                        String alias=((DNSRecord.Pointer)record).getAlias();
                        airplayPtr|=alias.endsWith("._airplay._tcp.local.");
                        raopPtr|=alias.endsWith("._raop._tcp.local.");
                    } else if(record instanceof DNSRecord.Text && record.getName().endsWith("._airplay._tcp.local.")) {
                        String features=record.getServiceInfo(false).getPropertyString("features");
                        if(features!=null) {
                            long bits=featureBits(features);
                            if((bits&CHECKED)!=expected || evidence!=null && (bits&CODECS)!=codecs)
                                throw new AssertionError("Wrong AirPlay TXT features: "+Long.toHexString(bits));
                            airplayTxt=true;
                            if(captureAirplay)captured=java.util.Arrays.copyOf(buffer,packet.getLength());
                        }
                    } else if(record instanceof DNSRecord.Text && record.getName().endsWith("._raop._tcp.local.")) {
                        raopTxt=true;
                        if(evidence!=null) {
                            javax.jmdns.ServiceInfo info=record.getServiceInfo(false);
                            if(!cn.equals(info.getPropertyString("cn")) || !"0,1,2".equals(info.getPropertyString("md")) ||
                                !"44100".equals(info.getPropertyString("sr")) || !"16".equals(info.getPropertyString("ss")) ||
                                !"2".equals(info.getPropertyString("ch")) ||
                                (featureBits(info.getPropertyString("ft"))&(CHECKED|CODECS))!=(expected|codecs))
                                throw new AssertionError("Wrong audio codec/metadata TXT: "+info);
                            if(!captureAirplay)captured=java.util.Arrays.copyOf(buffer,packet.getLength());
                        }
                    }
                }
                if(!audio && (raopSrv || raopPtr || raopTxt))throw new AssertionError("Hidden RAOP service still answers on the wire");
                if(audio && airplaySrv && airplayTxt && airplayPtr && raopSrv && raopPtr && raopTxt) {
                    if(evidence!=null) {
                        if(captured==null)throw new AssertionError("Missing codec wire capture");
                        LegacyRtspProbe.write(activity,evidence,captured);
                    }
                    return;
                }
                // For absence, spend the entire bounded query window checking
                // for stale or accidentally registered RAOP announcements.
            }
        }
        if(!airplaySrv || !airplayTxt || !airplayPtr || audio && !(raopSrv && raopPtr && raopTxt))
            throw new AssertionError("Incomplete DNS-SD response: AirPlay "+airplaySrv+"/"+airplayTxt+"/"+airplayPtr+" RAOP "+raopSrv+"/"+raopPtr+"/"+raopTxt);
        if(evidence!=null) {
            if(captured==null)throw new AssertionError("Missing codec wire capture");
            LegacyRtspProbe.write(activity,evidence,captured);
        }
    }
    private static void codecCase(Activity activity,LegacyReceiverSession session,String name,String cn,long codecs) throws Exception {
        boolean audio=!cn.isEmpty();long features=URL|MIRROR|(audio?AUDIO:0);
        String file="advertisement-codecs-"+name;
        discover(session,features,audio,activity,file+".dns",cn,codecs);
        long actual=LegacyNativeUrlScenario.serverInfoFeatures(session.listeningPort()).longValue()&(CHECKED|CODECS);
        if(actual!=(features|codecs))throw new AssertionError("Native /server-info codec features differ: "+Long.toHexString(actual));
        LegacyRtspProbe.info(activity,session.listeningPort(),file+".plist");
    }
    private static void serverInfo(LegacyReceiverSession session,long expected) throws Exception {
        long actual=LegacyNativeUrlScenario.serverInfoFeatures(session.listeningPort()).longValue()&CHECKED;
        if(actual!=expected)throw new AssertionError("Native /server-info flags differ from DNS-SD");
    }
    private static void hevcCase(Instrumentation runner,Activity activity,LegacyReceiverSession live,String name,
                                 String mode,boolean mirroring,boolean enabled) throws Exception {
        ReceiverOptions config=options(runner,live);
        if(!mode.equals(config.hevcMode) || !mode.equals(new LegacyPreferences(activity).hevcMode()) ||
                config.advertiseMirroring!=mirroring || live.hevcEnabled()!=enabled)
            throw new AssertionError("HEVC setting was not preserved through receiver replacement: "+name);
        long features=URL|AUDIO|(mirroring?MIRROR:0)|(enabled?HEVC:0);
        String file="advertisement-hevc-"+name;
        discover(live,features,true,activity,file+".dns","0,2,3",PCM|AAC);
        serverInfo(live,features);
        LegacyRtspProbe.info(activity,live.listeningPort(),file+".plist");
    }
    static LegacyReceiverSession selectHevc(Instrumentation runner,Activity activity,LegacyReceiverService service,String mode) throws Exception {
        click(runner,activity,"h265");
        return change(runner,activity,service,"h265-"+mode);
    }
    private static String hevcSettings(Instrumentation runner,Activity activity,LegacyReceiverService service) throws Exception {
        if(!"off".equals(new LegacyPreferences(activity).hevcMode()) || session(runner,service).hevcEnabled())
            throw new AssertionError("Expected default AVC receiver");
        if(new LegacyPreferences(activity).autoFullscreen())click(runner,activity,"auto_fullscreen");
        LegacyReceiverSession live=selectHevc(runner,activity,service,"auto");
        boolean automatic=live.hevcEnabled();
        hevcCase(runner,activity,live,"auto","auto",true,automatic);
        live=selectHevc(runner,activity,service,"on");
        boolean enabled=live.hevcEnabled();
        if(automatic && !enabled || android.os.Build.VERSION.SDK_INT<21 && enabled)
            throw new AssertionError("Inconsistent HEVC decoder policy");
        ReceiverOptions mode=options(runner,live);
        if(android.os.Build.VERSION.SDK_INT>=21 && EmulatedHevc.supported(mode) && (!enabled || !automatic))
            throw new AssertionError("An eligible emulator HEVC Main decoder was ignored");
        if(enabled && live.updateDisplaySize(3840,2160,60))
            throw new AssertionError("Receiver advertised unsupported HEVC dimensions");
        hevcCase(runner,activity,live,"on","on",true,enabled);
        if(enabled) {
            LegacyReceiverSession active=live;
            await(()->active.connectionCount()==0);
            LegacyHevcDecodeScenario.verifyAvcRecovery(active,LegacyRecordingScenario.frame(runner));
            if(session(runner,service)!=active)throw new AssertionError("Decoder recovery restarted the receiver");
        }
        live=change(runner,activity,service,"advertise_mirroring");
        hevcCase(runner,activity,live,"hidden","on",false,false);
        LegacyHevcDecodeScenario.replaySession(live,LegacyHevcDecodeScenario.captureFixture(),System.nanoTime(),false);
        live=change(runner,activity,service,"advertise_mirroring");
        hevcCase(runner,activity,live,"restored","on",true,enabled);
        live=selectHevc(runner,activity,service,"off");
        hevcCase(runner,activity,live,"off","off",true,false);
        return android.os.Build.VERSION.SDK_INT<21?"unsupported_api":!enabled?"unsupported_mode":automatic?"automatic":"manual_only";
    }
    // Independent check for the emulator used by CI. Missing support for the
    // configured mode is legitimate, silently disabling a usable decoder is not.
    @android.annotation.TargetApi(21)
    private static final class EmulatedHevc {
        static boolean supported(ReceiverOptions mode) {
            if(!"ranchu".equals(android.os.Build.HARDWARE) && !"goldfish".equals(android.os.Build.HARDWARE))return false;
            for(android.media.MediaCodecInfo info:new android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
                if(info.isEncoder() || !"OMX.google.hevc.decoder".equalsIgnoreCase(info.getName()))continue;
                android.media.MediaCodecInfo.CodecCapabilities caps=info.getCapabilitiesForType("video/hevc");
                for(android.media.MediaCodecInfo.CodecProfileLevel profile:caps.profileLevels)
                    if(profile.profile==android.media.MediaCodecInfo.CodecProfileLevel.HEVCProfileMain &&
                            caps.getVideoCapabilities().areSizeAndRateSupported(mode.width,mode.height,mode.fps))return true;
            }
            return false;
        }
    }
    static String check(Instrumentation runner,Activity activity) throws Exception {
        LegacyReceiverService service=(LegacyReceiverService)read(runner,activity,"service");
        LegacyPreferences prefs=new LegacyPreferences(activity);
        LegacyReceiverSession live=session(runner,service);
        if(prefs.alacEnabled() || !prefs.aacEnabled())throw new AssertionError("Codec defaults differ from current app");
        codecCase(activity,live,"aac","0,2,3",PCM|AAC);
        LegacyRtspProbe.info(activity,live.listeningPort(),"advertisement-default.plist");
        LegacyRtspProbe.latency(activity,live.listeningPort(),"advertisement-default.rtsp");
        click(runner,activity,"nav-settings");click(runner,activity,"developer_options");
        String hevc=hevcSettings(runner,activity,service);
        live=change(runner,activity,service,"alac_enabled");
        if(!prefs.alacEnabled() || !options(runner,live).alacEnabled)throw new AssertionError("ALAC preference not applied");
        codecCase(activity,live,"both","0,1,2,3",PCM|ALAC|AAC);
        live=change(runner,activity,service,"aac_enabled");
        if(prefs.aacEnabled() || options(runner,live).aacEnabled)throw new AssertionError("AAC preference not applied");
        codecCase(activity,live,"alac","0,1",PCM|ALAC);
        live=change(runner,activity,service,"alac_enabled");
        if(prefs.alacEnabled() || !prefs.advertiseAudio())throw new AssertionError("Disabling last codec overwrote audio preference");
        codecCase(activity,live,"pcm","0",PCM);
        LegacyRawPcmScenario.check(runner,activity,live);
        live=change(runner,activity,service,"aac_enabled");
        if(!prefs.aacEnabled() || prefs.alacEnabled() || !options(runner,live).aacEnabled)throw new AssertionError("Codec settings not restored independently");
        codecCase(activity,live,"restored","0,2,3",PCM|AAC);
        live=change(runner,activity,service,"advertise_audio");
        if(prefs.advertiseAudio() || options(runner,live).advertiseAudio)throw new AssertionError("Audio setting not persisted/applied");
        codecCase(activity,live,"hidden","",PCM|AAC);
        live=change(runner,activity,service,"advertise_mirroring");
        if(prefs.advertiseMirroring() || options(runner,live).advertiseMirroring)throw new AssertionError("Mirror setting not persisted/applied");
        discover(live,URL,false);serverInfo(live,URL);
        live=change(runner,activity,service,"advertise_video");
        if(prefs.advertiseVideo() || options(runner,live).advertiseVideo)throw new AssertionError("Video setting not persisted/applied");
        discover(live,0,false);
        live=change(runner,activity,service,"overscanned");
        if(!prefs.overscanned() || !options(runner,live).overscanned)throw new AssertionError("Overscan setting not persisted/applied");
        LegacyRtspProbe.info(activity,live.listeningPort(),"advertisement-overscan.plist");
        live=change(runner,activity,service,"audio_latency_ms");
        if(prefs.audioLatencyMs()!=250 || options(runner,live).audioLatencyMs!=250)throw new AssertionError("Reported latency default not applied");
        click(runner,activity,"audio-latency-value");
        live=change(runner,activity,service,"audio-delay-0");
        if(options(runner,live).audioLatencyMs!=0)throw new AssertionError("Zero reported delay was not applied");
        LegacyRtspProbe.latency(activity,live.listeningPort(),"advertisement-zero.rtsp");
        click(runner,activity,"audio-latency-value");
        live=change(runner,activity,service,"audio-delay-500");
        if(prefs.audioLatencyMs()!=500 || options(runner,live).audioLatencyMs!=500)throw new AssertionError("Reported latency override not applied");
        LegacyRtspProbe.latency(activity,live.listeningPort(),"advertisement-500.rtsp");
        live=change(runner,activity,service,"audio_latency_ms");
        if(prefs.audioLatencyMs()!=-1 || options(runner,live).audioLatencyMs!=-1)throw new AssertionError("Native latency default not restored");
        LegacyRtspProbe.latency(activity,live.listeningPort(),"advertisement-restored.rtsp");
        live=change(runner,activity,service,"advertise_audio");
        discover(live,AUDIO,true);
        live=change(runner,activity,service,"advertise_mirroring");
        live=change(runner,activity,service,"advertise_video");
        discover(live,MASK,true);serverInfo(live,MASK);
        if(!options(runner,live).overscanned || options(runner,live).audioLatencyMs!=-1)throw new AssertionError("Independent preferences were overwritten");
        return hevc;
    }
}
