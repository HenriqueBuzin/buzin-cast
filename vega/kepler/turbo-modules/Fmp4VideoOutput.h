#pragma once
#include "VideoSampleSink.h"
#include <memory>

class MirrorRecording;
class RelaySender;

// Owns both the muxer and its bounded loopback stream for one output session.
// Legacy players can read buffered media without owning the muxer.
class Fmp4VideoOutput final : public VideoSampleSink {
public:
  explicit Fmp4VideoOutput(MirrorRecording* recording = nullptr, RelaySender* relay = nullptr);
  ~Fmp4VideoOutput() override;
  Fmp4VideoOutput(const Fmp4VideoOutput&) = delete;
  Fmp4VideoOutput& operator=(const Fmp4VideoOutput&) = delete;
  std::string start(int width, int height, const std::vector<uint8_t>& parameterSets,
                    int audioSamplesPerFrame = 0, bool hevc = false) override;
  void append(const std::vector<uint8_t>& sample, int64_t ptsUs, int64_t dtsUs, int64_t durationUs) override;
  void appendAudio(const std::vector<uint8_t>& sample, int64_t ptsUs) override;
  void appendInitialStill(const std::vector<uint8_t>& sample, int64_t ptsUs) override;
  void appendTimedOutPicture(const std::vector<uint8_t>& sample, int64_t ptsUs) override;
  void consumerConnected() override;
  void finish() override;
  void waitFinished(std::chrono::milliseconds timeout = std::chrono::seconds(15)) override;
  void cancel() noexcept override;
  void stop() noexcept override;
  LocalVideoStreamState state() const override;
  LocalVideoRead read(const std::string& url) override;
private:
  void appendVideo(const std::vector<uint8_t>& sample, int64_t ptsUs, int64_t dtsUs, int64_t durationUs, bool timedOut);
  struct Impl;
  std::unique_ptr<Impl> impl;
};
