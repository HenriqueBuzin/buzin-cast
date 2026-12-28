#pragma once
#include "AirPlayAudioFormat.h"
#include <chrono>
#include <cstddef>
#include <cstdint>
#include <mutex>
#include <vector>

// One RAOP transport feeds either the music decoder or the mirrored movie.
// UxPlay invokes setup, audio and mirror callbacks on different threads.
template<class MusicSink, class Mirror>
class AirPlayAudioRoute {
public:
  using Clock = std::chrono::steady_clock;
  AirPlayAudioRoute(MusicSink& music, Mirror& mirror) : music(music), mirror(mirror) {}

  void format(int codec, int spf, bool usingScreen, bool isMedia, Clock::time_point now = Clock::now()) {
    std::lock_guard lock(mutex);
    clearAudio();
    if (!codec || airPlayAudioCodec(spf) != codec) return;
    encoding = codec;
    samples = spf;
    if (running) {
      startMirror();
    } else if (usingScreen) {
      route = Route::Screen;
    } else if (isMedia) {
      startMusic();
    } else {
      // When both attributes are absent UxPlay passes false for both. Allow
      // the matching video SETUP to arrive before choosing a music decoder.
      route = Route::Pending;
      deadline = now + std::chrono::milliseconds(200);
    }
  }

  void mirrorRunning(bool active) {
    std::lock_guard lock(mutex);
    if (running == active) return;
    running = active;
    if (!active) {
      clearAudio();
      mirror.disconnect();
    } else if (encoding) {
      if (route == Route::Music) music.flush();
      startMirror();
    }
  }

  void sample(const uint8_t* data, size_t size, int codec, uint64_t ntp, uint32_t rtp,
              Clock::time_point now = Clock::now()) noexcept {
    if (!data || !size || size > 2 * 1024 * 1024) return;
    std::lock_guard lock(mutex);
    if (codec != encoding || !encoding) return;
    resolve(now);
    if (route == Route::Pending) {
      // A 352-sample ALAC stream at 44.1 kHz needs 26 packets in 200 ms.
      if (held.size() >= 40 || size > 256 * 1024 - heldBytes) return;
      try {
        held.push_back({{data, data + size}, ntp, rtp});
        heldBytes += size;
      } catch (...) { /* Never propagate a buffer allocation failure into the RTP thread. */ }
    } else if (route == Route::Music) {
      music.sample(data, size, encoding, ntp, rtp);
      received = true;
    } else if (running && route == Route::Screen) {
      mirror.audioSample(data, size, encoding, ntp);
    }
  }

  void metadata() {
    std::lock_guard lock(mutex);
    if (route == Route::Pending || route == Route::Music) received = true;
  }

  bool musicActive(Clock::time_point now = Clock::now()) {
    std::lock_guard lock(mutex);
    resolve(now);
    return route == Route::Music && received;
  }

  void flush() {
    std::lock_guard lock(mutex);
    discard();
    if (route == Route::Music) music.flush();
    else if (route == Route::Screen && running) mirror.flush();
  }

  void endAudio() {
    std::lock_guard lock(mutex);
    clearAudio();
  }

  void reset() {
    std::lock_guard lock(mutex);
    clearAudio();
    if (running) mirror.disconnect();
    running = false;
  }

private:
  enum class Route {Idle, Pending, Music, Screen};
  struct Packet {
    std::vector<uint8_t> bytes;
    uint64_t ntp;
    uint32_t rtp;
  };
  MusicSink& music;
  Mirror& mirror;
  std::mutex mutex;
  Route route = Route::Idle;
  bool running = false, received = false;
  int encoding = 0, samples = 0;
  Clock::time_point deadline{};
  std::vector<Packet> held;
  size_t heldBytes = 0;

  void discard() {
    held.clear();
    heldBytes = 0;
  }
  void clearAudio() {
    if (route == Route::Music) music.flush();
    discard();
    encoding = samples = 0;
    received = false;
    route = Route::Idle;
  }
  void resolve(Clock::time_point now) {
    if (route == Route::Pending && now >= deadline) startMusic();
  }
  void startMirror() {
    route = Route::Screen;
    received = false;
    mirror.audioFormat(encoding, samples);
    for (const auto& frame : held) {
      mirror.audioSample(frame.bytes.data(), frame.bytes.size(), encoding, frame.ntp);
    }
    discard();
  }
  void startMusic() {
    route = Route::Music;
    music.format(encoding, samples);
    for (const auto& frame : held) {
      music.sample(frame.bytes.data(), frame.bytes.size(), encoding, frame.ntp, frame.rtp);
      received = true;
    }
    discard();
  }
};
