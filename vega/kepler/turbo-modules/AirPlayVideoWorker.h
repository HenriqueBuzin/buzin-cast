#pragma once
#include "VideoSampleSink.h"
#include <functional>
#include <memory>

struct AirPlayVideoState {
  std::string phase = "stopped", error;
  uint64_t generation = 0, accepted = 0, dropped = 0, flushes = 0;
  uint64_t audioAccepted = 0, audioDropped = 0;
  size_t queuedBytes = 0;
  int width = 0, height = 0, audioStartupTargetMs = 0;
  bool released = true;
  LocalVideoStreamState output;
};
struct AirPlayVideoCommand {
  enum class Kind {Play, Stop};
  Kind kind = Kind::Stop;
  uint64_t generation = 0;
  std::string url;
};

// Copies bounded transport callbacks. All mux/player ownership belongs to its
// native worker. Legacy players can consume bounded chunks by output URL.
// Mirror timestamps require low-delay AVC or HEVC without reordered pictures.
class AirPlayVideoWorker {
public:
  explicit AirPlayVideoWorker(std::function<std::unique_ptr<VideoSampleSink>()> factory,
                              std::function<int64_t()> audioArrivalClock = {});
  ~AirPlayVideoWorker();
  AirPlayVideoWorker(const AirPlayVideoWorker&) = delete;
  AirPlayVideoWorker& operator=(const AirPlayVideoWorker&) = delete;
  void start(bool acceptReconnects = false, int maxFps = 30, int startupCushionMs = 0,
             int audioBufferPercentile = 0, bool allowHevc = false);
  void stop() noexcept;
  void format(int width, int height) noexcept;
  void sample(const uint8_t* bytes, size_t length, bool h265, uint64_t localNtpNs) noexcept;
  void audioFormat(int codec, int samplesPerFrame) noexcept;
  void audioSample(const uint8_t* bytes, size_t length, int codec, uint64_t localNtpNs) noexcept;
  void flush() noexcept;
  void disconnect() noexcept;
  void end() noexcept;
  bool poll(AirPlayVideoCommand& command);
  LocalVideoRead read(const std::string& url);
  AirPlayVideoState state() const;
  bool healthy() const;
private:
  struct Impl;
  std::unique_ptr<Impl> impl;
};
