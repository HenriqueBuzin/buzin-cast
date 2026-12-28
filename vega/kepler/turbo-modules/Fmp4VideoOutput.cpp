#include "Fmp4VideoOutput.h"
#include "AirPlayAudioFormat.h"
#include "H264Fmp4Muxer.h"
#if BUZIN_MEDIA_SAVING
#include "MirrorRecording.h"
#endif
#include "RelaySender.h"
#include <limits>
#include <mutex>
#include <stdexcept>

struct Fmp4VideoOutput::Impl {
  static constexpr int StillRepeats = 4;
  static constexpr int64_t StillRepeatStepUs = 1000;
  Impl(MirrorRecording* capture, RelaySender* sender) : recording(capture), relay(sender) {}
  MirrorRecording* const recording;
  RelaySender* const relay;
  struct Run {
    LocalVideoStream stream;
    int width = 0, height = 0, audioSamples = 0;
    std::vector<uint8_t> parameters;
    std::vector<uint8_t> openingStill;
    int64_t stillPts = 0, playbackOffset = 0;
    bool consumerConnected = false;
    // Declared after stream: muxer is destroyed first, including on exceptions.
    std::unique_ptr<H264Fmp4Muxer> mux;
    int64_t playbackTimestamp(int64_t sourceTimestamp) const {
      if (sourceTimestamp > std::numeric_limits<int64_t>::max() - playbackOffset)
        throw std::invalid_argument("Invalid playback timestamp");
      return sourceTimestamp + playbackOffset;
    }
  };
  mutable std::mutex mutex;
  std::shared_ptr<Run> run;
  std::shared_ptr<Run> current() const {
    std::lock_guard lock(mutex);
    return run;
  }
  std::shared_ptr<Run> active() const {
    auto value = current();
    if (!value || !value->mux) throw std::runtime_error("Native video output is closed");
    return value;
  }
  static void repeatOpeningStill(Run& run) {
    // Wait for the player to connect and for a valid audio/video fragment.
    // This bounds the output queue and lets ALAC finish AAC startup.
    if (run.openingStill.empty() || !run.consumerConnected || !run.mux->hasFragments()) return;
    for (int index = 1; index <= StillRepeats; ++index) {
      const auto pts = run.stillPts + index * StillRepeatStepUs;
      const auto duration = index == StillRepeats ? 1 : StillRepeatStepUs;
      run.mux->append(run.openingStill, pts, pts, duration);
    }
    std::vector<uint8_t>().swap(run.openingStill);
  }
};
Fmp4VideoOutput::Fmp4VideoOutput(MirrorRecording* recording, RelaySender* relay)
  : impl(std::make_unique<Impl>(recording, relay)) {}
Fmp4VideoOutput::~Fmp4VideoOutput() {stop();}
std::string Fmp4VideoOutput::start(int width, int height, const std::vector<uint8_t>& parameters,
                                 int audioSamplesPerFrame) {
  stop();
  auto next = std::make_shared<Impl::Run>();
  if (impl->recording || impl->relay) {
    next->width = width;
    next->height = height;
    next->audioSamples = audioSamplesPerFrame;
    next->parameters = parameters;
  }
  std::string url;
  {
    // Publish only after start has reset the stream's cancellation predicate.
    // A concurrent cancel then cannot be overwritten by that reset.
    std::lock_guard lock(impl->mutex);
    url = next->stream.start();
    impl->run = next;
  }
  try {
    next->mux = std::make_unique<H264Fmp4Muxer>(width,height,parameters,
      [run = next.get()](const uint8_t* data, size_t size) {run->stream.write(data,size);},
      audioSamplesPerFrame, airPlayAudioCodec(audioSamplesPerFrame) == 2);
    return url;
  } catch (...) {stop(); throw;}
}
void Fmp4VideoOutput::appendAudio(const std::vector<uint8_t>& sample, int64_t ptsUs) {
  const auto run = impl->active();
  run->mux->appendAudio(sample, run->playbackTimestamp(ptsUs));
  Impl::repeatOpeningStill(*run);
#if BUZIN_MEDIA_SAVING
  if (impl->recording) impl->recording->audio(sample, ptsUs);
#endif
  if (impl->relay) impl->relay->audio(run->audioSamples, sample, ptsUs);
}
void Fmp4VideoOutput::append(const std::vector<uint8_t>& sample, int64_t pts, int64_t dts, int64_t duration) {
  const auto run = impl->active();
  if (!run->openingStill.empty()) std::vector<uint8_t>().swap(run->openingStill);
  run->mux->append(sample,run->playbackTimestamp(pts),run->playbackTimestamp(dts),duration);
#if BUZIN_MEDIA_SAVING
  if (impl->recording) {
    impl->recording->video(run->width, run->height, run->parameters, run->audioSamples,
                          sample, pts, dts, duration);
  }
#endif
  if (impl->relay) impl->relay->video(run->width, run->height, run->parameters, sample, pts);
}
void Fmp4VideoOutput::appendInitialStill(const std::vector<uint8_t>& sample, int64_t ptsUs) {
  const auto run = impl->active();
  if (ptsUs > std::numeric_limits<int64_t>::max() - Impl::StillRepeats * Impl::StillRepeatStepUs)
    throw std::invalid_argument("Invalid opening picture timestamp");
  append(sample, ptsUs, ptsUs, 1);
  run->openingStill = sample;
  run->stillPts = ptsUs;
  // Reserve playback timestamps for decoder preroll while keeping the
  // sender's relative A/V timing. Recordings and relay use the source PTS.
  run->playbackOffset = Impl::StillRepeats * Impl::StillRepeatStepUs;
}
void Fmp4VideoOutput::consumerConnected() {
  const auto run = impl->active();
  run->consumerConnected = true;
  Impl::repeatOpeningStill(*run);
}
void Fmp4VideoOutput::finish() {
  const auto run = impl->active();
  if (!run->openingStill.empty()) std::vector<uint8_t>().swap(run->openingStill);
  run->mux->finish();
#if BUZIN_MEDIA_SAVING
  if (impl->recording) impl->recording->endSource();
#endif
  if (impl->relay) impl->relay->endSource();
  run->stream.finish();
}
void Fmp4VideoOutput::waitFinished(std::chrono::milliseconds timeout) {
  impl->active()->stream.waitFinished(timeout);
}
void Fmp4VideoOutput::cancel() noexcept {
  if (const auto run = impl->current()) run->stream.cancel();
}
void Fmp4VideoOutput::stop() noexcept {
  if (const auto run = impl->current()) {
    run->stream.cancel();
    // Cancellation wakes any output callback before the owner destroys its mux.
    run->mux.reset();
#if BUZIN_MEDIA_SAVING
    if (impl->recording) impl->recording->endSource();
#endif
    if (impl->relay) impl->relay->endSource();
    run->stream.stop();
  }
}
LocalVideoStreamState Fmp4VideoOutput::state() const {
  const auto run = impl->current();
  return run ? run->stream.state() : LocalVideoStreamState{};
}
