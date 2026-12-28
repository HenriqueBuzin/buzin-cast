#pragma once

#include "AirPlayAdvertisement.h"
#include "MdnsDiscovery.h"
#include "android_dnssd_shim.h"

// Listener mode determines pairing and transport ownership. Only the combined
// receiver uses the user's announcement preferences.
struct AirPlaySessionDiscovery {
  bool audio, video, loopbackOnly, hevc;
  AirPlayAdvertisement advertisement;

  bool paired() const {return video && !loopbackOnly;}
  bool combined() const {return paired() && audio;}
  bool hls() const {return (!audio && !video) || (combined() && advertisement.video);}
  bool advertisesAudio() const {return (audio || paired()) && (!combined() || advertisement.audio);}

  void configure(dnssd_t* dns) const {
    for (int bit = 0; bit < 64; ++bit) dnssd_set_airplay_features(dns, bit, 0);
    if (combined() && advertisement.video) {
      dnssd_set_airplay_features(dns, 0, 1);
      dnssd_set_airplay_features(dns, 4, 1);
    }
    if (paired()) {
      if (!combined() || advertisement.mirror) {
        dnssd_set_airplay_features(dns, 7, 1);
        if (hevc) dnssd_set_airplay_features(dns, 42, 1);
      }
      for (int bit : {12, 14, 18, 22, 27, 30}) dnssd_set_airplay_features(dns, bit, 1);
    }
    if (advertisesAudio()) dnssd_set_airplay_features(dns, 9, 1);
    if (audio || paired()) {
      // Keep the compressed audio capabilities for screen mirroring even
      // when music players should not discover a separate RAOP destination.
      for (int bit : {19, 20, 21}) dnssd_set_airplay_features(dns, bit, 1);
      if (combined()) android_dnssd_set_compressed_codecs(dns, advertisement.alac, advertisement.aac);
      else android_dnssd_set_compressed_audio_only(dns);
    }
    if (audio) android_dnssd_enable_metadata(dns);
  }

  // Both TXT records remain available to RTSP /info regardless of which
  // service names are published on the network.
  std::vector<MdnsDiscovery::Service> services(dnssd_t* dns, const std::string& name, uint16_t port) const {
    std::vector<MdnsDiscovery::Service> result;
    int length = 0;
    if (!loopbackOnly && advertisesAudio()) {
      const char* txt = dnssd_get_raop_txt(dns, &length);
      result.push_back({android_dnssd_get_raop_servname(dns), "_raop._tcp.local", port, {txt, txt + length}});
    }
    if (paired()) {
      const char* txt = dnssd_get_airplay_txt(dns, &length);
      result.push_back({name, "_airplay._tcp.local", port, {txt, txt + length}});
    }
    return result;
  }
};
