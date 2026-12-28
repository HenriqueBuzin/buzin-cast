#pragma once
#include <cstdint>
#include <stdexcept>
#include <vector>
namespace BuzinH264 {
struct Nal {const uint8_t* bytes; size_t size; int type;};
inline constexpr bool isKeyframe(int type, bool hevc = false) noexcept {
  // HEVC random access pictures include BLA, IDR and CRA.
  return hevc ? type >= 16 && type <= 21 : type == 5;
}
inline constexpr bool isVcl(int type, bool hevc = false) noexcept {
  return isKeyframe(type,hevc) || (hevc ? type >= 0 && type <= 9 : type == 1);
}
inline constexpr bool isParameterSet(int type, bool hevc = false) noexcept {
  return hevc ? type >= 32 && type <= 34 : type == 7 || type == 8;
}
inline std::vector<Nal> split(const std::vector<uint8_t>& bytes, bool hevc = false) {
  if (bytes.empty() || bytes.size() > 2*1024*1024) throw std::invalid_argument("Invalid Annex B access unit size");
  auto prefix = [&](size_t i) -> size_t {
    if (i+3 <= bytes.size() && bytes[i] == 0 && bytes[i+1] == 0) {
      if (bytes[i+2] == 1) return 3;
      if (i+4 <= bytes.size() && bytes[i+2] == 0 && bytes[i+3] == 1) return 4;
    }
    return 0;
  };
  std::vector<Nal> units;
  size_t offset = 0;
  while (offset < bytes.size()) {
    const auto start = prefix(offset);
    if (!start || units.size() >= 128) throw std::invalid_argument("Invalid bounded Annex B packet");
    const auto first = offset+start;
    size_t end = first;
    while (end < bytes.size() && !prefix(end)) ++end;
    size_t last = end;
    while (last > first && bytes[last-1] == 0) --last;
    if (last == first || (bytes[first]&0x80)) throw std::invalid_argument("Invalid Annex B NAL header");
    const int type = hevc ? (bytes[first] >> 1) & 63 : bytes[first] & 31;
    if (hevc) {
      // A single HEVC layer, a nonzero temporal_id_plus1 and some RBSP data.
      if (last-first < 3 || (bytes[first]&1) || (bytes[first+1]&0xf8) || !(bytes[first+1]&7))
        throw std::invalid_argument("Invalid HEVC NAL header");
      if (!isVcl(type,true) && (type < 32 || type > 40))
        throw std::invalid_argument("Unsupported HEVC NAL type");
    } else if (type == 0 || type > 12 || (type >= 2 && type <= 4)) {
      throw std::invalid_argument("Unsupported H.264 NAL type");
    }
    units.push_back({bytes.data()+first,last-first,type}); offset = end;
  }
  return units;
}

}
