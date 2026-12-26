#ifndef BUZIN_LEGACY_AIRPLAY_PCM_H
#define BUZIN_LEGACY_AIRPLAY_PCM_H

#include <cstddef>
#include <cstdint>
#include <limits>
#include <vector>

namespace legacy_airplay_pcm {
// UxPlay ct=1 payload: signed PCM16 LE, interleaved stereo, 44.1 kHz.
// No reinterpret_cast: the decrypted payload need not be aligned.
constexpr int codec = 1;
constexpr int max_frames = 4096;
constexpr size_t max_bytes = max_frames * 4;

inline bool valid_format(int spf) { return spf > 0 && spf <= max_frames; }

inline bool unpack(const uint8_t *data, size_t len, int64_t pts,
                   std::vector<int16_t> &output) {
    if (!data || len == 0 || len > max_bytes || len % 4 != 0 || pts < 0 ||
        pts > std::numeric_limits<int64_t>::max() - max_frames * 1000000000LL / 44100)
        return false;
    output.resize(len / 2);
    for (size_t i = 0; i < output.size(); ++i) {
        const int32_t bits = data[2*i] | (static_cast<int32_t>(data[2*i+1]) << 8);
        output[i] = static_cast<int16_t>(bits >= 32768 ? bits - 65536 : bits);
    }
    return true;
}
}
#endif
