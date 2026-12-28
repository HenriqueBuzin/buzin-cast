#include "../kepler/turbo-modules/AirPlaySessionDiscovery.h"
#include <cassert>
#include <initializer_list>
#include <memory>
#include <string_view>

namespace {
constexpr uint64_t bits(std::initializer_list<int> indices) {
  uint64_t value = 0;
  for (int bit : indices) value |= uint64_t{1} << bit;
  return value;
}

std::string_view field(const char* txt, int length, std::string_view key) {
  assert(txt && length > 0);
  std::string_view wire(txt, length);
  while (!wire.empty()) {
    const auto size = static_cast<unsigned char>(wire.front());
    assert(size && size < wire.size());
    const auto record = wire.substr(1, size);
    if (record.starts_with(key)) return record.substr(key.size());
    wire.remove_prefix(size + 1);
  }
  return {};
}

void check(AirPlaySessionDiscovery config, uint64_t expected, bool hls, bool pin,
           bool publishRaop, std::string_view codecs) {
  assert(config.hls() == hls && config.paired() == pin);
  constexpr char address[] = {2, 0, 0, 0, 0, 1};
  int error = 0;
  std::unique_ptr<dnssd_t, decltype(&dnssd_destroy)> owner(
    dnssd_init("Test", 4, address, sizeof(address), &error, config.paired()), dnssd_destroy);
  auto* dns = owner.get();
  assert(dns && !error);
  config.configure(dns);
  assert(dnssd_get_airplay_features(dns) == expected);
  assert(dnssd_register_airplay(dns, 7000) == 0 && dnssd_register_raop(dns, 7000) == 0);

  // RTSP /info uses these records even when a sender cannot discover RAOP.
  int audioSize = 0, videoSize = 0;
  const char* audio = dnssd_get_raop_txt(dns, &audioSize);
  const char* video = dnssd_get_airplay_txt(dns, &videoSize);
  assert(field(audio, audioSize, "cn=") == codecs);
  assert(field(audio, audioSize, "pw=") == (pin ? "true" : "false"));
  assert(field(video, videoSize, "pw=") == (pin ? "true" : "false"));
  assert(field(audio, audioSize, "ft=") == field(video, videoSize, "features="));
  if (config.audio) assert(field(audio, audioSize, "md=") == "0,1,2");

  const auto services = config.services(dns, "Test", 7000);
  assert(services.size() == static_cast<size_t>(publishRaop + pin));
  if (publishRaop) {
    assert(services.front().type == "_raop._tcp.local");
    assert(services.front().txt == std::vector<uint8_t>(audio, audio + audioSize));
  }
  if (pin) {
    assert(services.back().type == "_airplay._tcp.local");
    assert(services.back().txt == std::vector<uint8_t>(video, video + videoSize));
  }
}
} // namespace

int main() {
  constexpr auto paired = bits({12, 14, 18, 22, 27, 30});
  constexpr auto sound = bits({19, 20, 21});
  constexpr auto metadata = bits({15, 16, 17});
  check({true, true, false, false, {}}, paired | sound | metadata | bits({0, 4, 7, 9}),
        true, true, true, "2,3");
  for (int mask = 8; mask <= AirPlayAdvertisement::All; ++mask) {
    const AirPlayAdvertisement ad{bool(mask & 1), bool(mask & 2), bool(mask & 4),
                                  bool(mask & 8), bool(mask & 16)};
    for (bool hevc : {false, true}) {
      uint64_t expected = paired | sound | metadata;
      if (ad.video) expected |= bits({0, 4});
      if (ad.audio) expected |= bits({9});
      if (ad.mirror) expected |= hevc ? bits({7, 42}) : bits({7});
      check({true, true, false, hevc, ad}, expected, ad.video, true, ad.audio,
            ad.alac ? (ad.aac ? "1,2,3" : "1") : "2,3");
    }
  }

  // Standalone receivers ignore every combined-listener preference.
  const AirPlayAdvertisement hidden{false, false, false, false, true};
  check({false, true, false, true, hidden}, paired | sound | bits({7, 9, 42}), false, true, true, "1,2,3");
  check({true, false, false, false, hidden}, sound | metadata | bits({9}), false, false, true, "1,2,3");
  check({false, false, false, false, hidden}, 0, true, false, false, "0,1,2,3");
  check({false, false, true, false, hidden}, 0, true, false, false, "0,1,2,3");
}
