#pragma once

// One snapshot per combined listener. These flags describe discovery, not
// which workers own playback or whether the sender needs to pair.
struct AirPlayAdvertisement {
  bool video = true, mirror = true, audio = true, alac = false, aac = true;

  enum Flag { Video = 1, Mirror = 2, Audio = 4, Alac = 8, Aac = 16 };
  static constexpr int All = Video | Mirror | Audio | Alac | Aac;
  constexpr int mask() const {
    return (video ? Video : 0) | (mirror ? Mirror : 0) | (audio ? Audio : 0) |
           (alac ? Alac : 0) | (aac ? Aac : 0);
  }
};
