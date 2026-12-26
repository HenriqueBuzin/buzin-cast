#include "audio_decoder.h"
#include "pcm_timeline_clock.h"
#include "legacy_airplay_pcm.h"
#include <new>

#ifndef BUZIN_SOFTWARE_AUDIO_ONLY
#error "Legacy audio must not depend on the platform NDK codec factory"
#endif

// Raw AirPlay PCM uses the same production timeline and tap as compressed audio.
// LegacyAudio remains its single, serialized owner.
class LegacyRawPcmDecoder final : public Decoder {
public:
    LegacyRawPcmDecoder(TimelineBuffer &timeline, LatencyReporter &latency)
        : timeline(timeline), latency(latency) {}
    bool decode(const uint8_t *data, size_t len, int64_t pts) override {
        const int64_t start = monoNs();
        if (!legacy_airplay_pcm::unpack(data, len, pts, pcm)) return false;
        timeline.write(pcm.data(), pcm.size(), pts);
        latency.record(monoNs() - start);
        latency.setHeld(0);
        return true;
    }
private:
    TimelineBuffer &timeline;
    LatencyReporter &latency;
    std::vector<int16_t> pcm;
};

// Owned by LegacyAudioDecoder. Java serializes every access, including close.
// Reuse the production codecs and jitter buffer; no libmediandk or Oboe on API17.
struct LegacyAudio {
    LogSink log;
    LatencyReporter latency{"legacy", log};
    TimelineBuffer timeline;
    std::unique_ptr<Decoder> decoder;
    std::vector<uint8_t> packet;
    std::vector<int16_t> pcm;
    int64_t decodedSamples = 0;
    int peak = 0;
    int decoderBackend = 0; // 1 = raw PCM, 2 = bundled FFmpeg
    PcmTimelineClock clock{44100, 2};
    std::vector<int64_t> timing;

    LegacyAudio(int cushionMs,int percentile) : timeline(44100,2,cushionMs,percentile) {
        timeline.enqueuedPcm = [this](uint64_t first, size_t count, int64_t pts) { clock.enqueued(first, count, pts); };
        timeline.capturePcm = [this](const int16_t *data, size_t count, int64_t) {
            decodedSamples += count;
            for (size_t i = 0; i < count; ++i) peak = std::max(peak, std::abs((int)data[i]));
        };
    }
};

extern "C" JNIEXPORT jlong JNICALL
Java_io_buzincast_fireos3probe_LegacyAudioDecoder_create(JNIEnv *, jclass, jint ct, jint spf,jint cushionMs,jint percentile,jboolean software) {
    if(cushionMs<0 || cushionMs>1000 || percentile<1 || percentile>100)return 0;
    if ((ct == legacy_airplay_pcm::codec && !legacy_airplay_pcm::valid_format(spf)) ||
        (ct == CT_ALAC && spf != 352) ||
        (ct == CT_AAC_LC && spf != 960 && spf != 1024) ||
        (ct == CT_AAC_ELD && spf != 480 && spf != 512)) return 0;
    auto audio = std::make_unique<LegacyAudio>(cushionMs,percentile);
    if (ct == legacy_airplay_pcm::codec) {
        audio->decoder = std::make_unique<LegacyRawPcmDecoder>(audio->timeline, audio->latency);
        audio->decoderBackend = 1;
    } else {
        // The Java policy must keep the effective mode software-only. Reject
        // inconsistent callers instead of silently changing the selected backend.
        if (!software) return 0;
        audio->decoder = makeDecoder(ct, spf, 44100, 2, audio->timeline, audio->latency,
                                     audio->log, software, false, false);
        if (audio->decoder) audio->decoderBackend = 2;
    }
    return audio->decoder ? reinterpret_cast<jlong>(audio.release()) : 0;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_buzincast_fireos3probe_LegacyAudioDecoder_decodePacket(JNIEnv *env, jclass, jlong handle,
                                                            jbyteArray bytes, jlong pts) {
    auto *audio = reinterpret_cast<LegacyAudio *>(handle);
    if (!audio || !bytes) return JNI_FALSE;
    const jsize count = env->GetArrayLength(bytes);
    if (count <= 0 || count > 64 * 1024 || pts < 0) return JNI_FALSE;
    // FFmpeg bit readers require zero padding beyond the encoded payload.
    audio->packet.assign(count + AV_INPUT_BUFFER_PADDING_SIZE, 0);
    env->GetByteArrayRegion(bytes, 0, count, reinterpret_cast<jbyte *>(audio->packet.data()));
    if (env->ExceptionCheck()) return JNI_FALSE;
    return audio->decoder->decode(audio->packet.data(), count, pts);
}

extern "C" JNIEXPORT jint JNICALL
Java_io_buzincast_fireos3probe_LegacyAudioDecoder_readPcm(JNIEnv *env, jclass, jlong handle,
                                                       jshortArray output, jint frames) {
    auto *audio = reinterpret_cast<LegacyAudio *>(handle);
    if (!audio || !output || frames <= 0 || frames > 4096 || env->GetArrayLength(output) < frames * 2)
        return -1;
    audio->pcm.resize(frames * 2);
    const auto read = audio->timeline.read(audio->pcm.data(), frames);
    audio->timing = audio->clock.read(read.firstSample, read.samples);
    env->SetShortArrayRegion(output, 0, frames * 2, audio->pcm.data());
    return env->ExceptionCheck() ? -1 : frames * 2;
}

extern "C" JNIEXPORT jlongArray JNICALL
Java_io_buzincast_fireos3probe_LegacyAudioDecoder_readTiming(JNIEnv *env, jclass, jlong handle) {
    auto *audio = reinterpret_cast<LegacyAudio *>(handle);
    if (!audio) return nullptr;
    jlongArray result = env->NewLongArray((jsize)audio->timing.size());
    if (result && !audio->timing.empty()) env->SetLongArrayRegion(result, 0, (jsize)audio->timing.size(), audio->timing.data());
    return result;
}

extern "C" JNIEXPORT jlongArray JNICALL
Java_io_buzincast_fireos3probe_LegacyAudioDecoder_statistics(JNIEnv *env, jclass, jlong handle) {
    auto *audio = reinterpret_cast<LegacyAudio *>(handle);
    if (!audio) return nullptr;
    const auto buffer = audio->timeline.debugInfo();
    const auto decode = audio->latency.debugInfo();
    const jlong values[] = {audio->decodedSamples, audio->peak,buffer.tunedCushionMs,
        buffer.backlogMs,buffer.metrics.trims,buffer.metrics.drops,buffer.metrics.silences,
        buffer.metrics.underruns,decode.meanUs,decode.maxUs,decode.held,audio->decoderBackend};
    constexpr jsize count = sizeof(values) / sizeof(values[0]);
    jlongArray result = env->NewLongArray(count);
    if (result) env->SetLongArrayRegion(result, 0, count, values);
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_io_buzincast_fireos3probe_LegacyAudioDecoder_destroy(JNIEnv *, jclass, jlong handle) {
    delete reinterpret_cast<LegacyAudio *>(handle);
}
