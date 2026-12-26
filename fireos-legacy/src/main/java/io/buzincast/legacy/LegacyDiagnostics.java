package io.buzincast.legacy;

import android.content.Context;
import io.buzincast.fireos3probe.LegacyVideoStats;
import io.buzincast.fireos3probe.LegacyAudioStats;
import java.util.Locale;

/** One real, anonymous sample feeds both on-screen diagnostics and benchmark logging. */
final class LegacyDiagnostics {
    final LegacyVideoStats.Snapshot video;
    final LegacyAudioStats audio;
    final int width,height,connections,receiverVolume,senderVolume;
    LegacyDiagnostics(LegacyVideoStats.Snapshot video,LegacyAudioStats audio,int width,int height,int connections,
                      int receiverVolume,int senderVolume) {
        this.video=video;this.audio=audio;this.width=width;this.height=height;this.connections=connections;
        this.receiverVolume=receiverVolume;this.senderVolume=senderVolume;
    }
    boolean hasMedia() {return video!=null && video.frames>0 || audio!=null;}
    boolean visible() {return connections>0 || hasMedia();}
    String benchmark() {
        StringBuilder line=new StringBuilder("BENCHMARK ");
        if(video!=null && video.frames>0)line.append("fps=").append(video.fps).append(" bitrate=").append(video.bitrateBps/1000)
            .append("kbps jitter=").append(video.jitterUs).append("us frames=").append(video.frames)
            .append(" rendered=").append(video.rendered).append(" dropped=").append(video.drops).append(" codec=").append(video.hevc?"H.265":"H.264").append(" res=").append(width).append('x').append(height);
        if(audio!=null)line.append(" audio=").append(audio.codec).append(" backlog=").append(audio.backlogMs)
            .append("ms decoder=").append(audio.decoderBackend).append(" cushion=").append(audio.cushionMs).append("ms trim=").append(audio.trims)
            .append(" drop=").append(audio.drops).append(" sil=").append(audio.silences)
            .append(" ur=").append(audio.underruns).append(" decodeMeanUs=").append(audio.decodeMeanUs)
            .append(" decodeMaxUs=").append(audio.decodeMaxUs).append(" held=").append(audio.decodeHeld);
        return line.toString();
    }
    String text(Context context) {
        StringBuilder value=new StringBuilder();
        if(video!=null && video.frames>0) {
            value.append(context.getString(R.string.debug_section_video).toUpperCase(Locale.getDefault())).append('\n')
                .append(context.getString(R.string.debug_video,video.hevc?"H.265":"H.264",width>0 && height>0?width+"x"+height:"")).append('\n')
                .append(context.getString(R.string.debug_fps_bitrate,video.fps,video.bitrateBps>=1_000_000
                    ?String.format(Locale.getDefault(),"%.1f Mbps",video.bitrateBps/1_000_000.0):video.bitrateBps/1000+" Kbps")).append('\n')
                .append(context.getString(R.string.debug_frames_drops,video.frames,video.drops)).append('\n')
                .append(context.getString(R.string.debug_jitter,video.jitterUs>=1000
                    ?String.format(Locale.getDefault(),"%.1f ms",video.jitterUs/1000.0):video.jitterUs+" us")).append("\n\n");
        }
        if(audio!=null) {
            value.append(context.getString(R.string.debug_section_audio).toUpperCase(Locale.getDefault())).append('\n')
                .append(context.getString(R.string.debug_audio,audio.codec+(audio.decoderBackend.isEmpty()?"":" · "+audio.decoderBackend),receiverVolume,senderVolume)).append('\n')
                .append(context.getString(R.string.debug_audio_buffer,audio.backlogMs,audio.cushionMs)).append('\n')
                // API17 has no hardware xrun metric; do not substitute an invented count.
                .append("trim=").append(audio.trims).append(" drop=").append(audio.drops).append(" sil=").append(audio.silences)
                .append(" ur=").append(audio.underruns).append('\n')
                .append(context.getString(R.string.debug_audio_decode,String.format(Locale.getDefault(),"%.1f/%.1f ms held=%d",
                    audio.decodeMeanUs/1000.0,audio.decodeMaxUs/1000.0,audio.decodeHeld))).append("\n\n");
        }
        value.append(context.getString(R.string.debug_section_network).toUpperCase(Locale.getDefault())).append('\n')
            .append(context.getString(R.string.debug_clients,connections));
        return value.toString();
    }
}
