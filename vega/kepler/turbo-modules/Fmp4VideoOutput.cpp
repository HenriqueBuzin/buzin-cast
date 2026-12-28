#include "Fmp4VideoOutput.h"
#include "AirPlayAudioFormat.h"
#include "H264Fmp4Muxer.h"
#include "H264StillCycle.h"
#if BUZIN_MEDIA_SAVING
#include "MirrorRecording.h"
#endif
#include "RelaySender.h"
#include <algorithm>
#include <limits>
#include <mutex>
#include <stdexcept>

struct Fmp4VideoOutput::Impl {
  static constexpr int StillRepeats = 4;
  static constexpr int64_t StillRepeatStepUs = 1000;
  static constexpr int64_t StillBufferStepUs = 120000;
  static constexpr int64_t StillAudioLeadUs = 100000;
  static constexpr int64_t MaxFrameDurationUs = 1000000;
  Impl(MirrorRecording* capture, RelaySender* sender) : recording(capture), relay(sender) {}
  MirrorRecording* const recording;
  RelaySender* const relay;
  struct Run {
    LocalVideoStream stream;
    std::string url;
    int width = 0, height = 0, audioSamples = 0;
    std::vector<uint8_t> parameters;
    std::vector<uint8_t> openingStill;
    int64_t stillPts = 0, playbackOffset = 0;
    int64_t stillEnd = 0, previewStillEnd = 0, audioPts = 0;
    bool consumerConnected = false, directPlayback = false;
    bool canRepeat = false, hevc = false;
    H264StillCycle pictures;
    H264StillCycle::Cycle cycle;
    size_t nextPicture = 0;
    int64_t heldEnd = 0;
    // Declared after stream: muxer is destroyed first, including on exceptions.
    std::unique_ptr<H264Fmp4Muxer> mux;
    void extendHold(int64_t end, bool resume) {
      if (!heldEnd || !directPlayback) return;
      // Finish the entire frame_num cycle before forwarding a new source
      // picture. Only the preview mux sees these copies. Bound catch-up to
      // one cycle even after a large timestamp jump or a late source frame.
      const auto count = resume ? cycle.size() - nextPicture : size_t{1};
      const auto start = heldEnd;
      const auto slots = static_cast<int64_t>(count);
      if (resume && !nextPicture && end <= start) return;
      const auto span = std::clamp(end - start, slots, slots * MaxFrameDurationUs);
      if (start > std::numeric_limits<int64_t>::max() - span) throw std::invalid_argument("Invalid still timestamp");
      for (int64_t i = 1; i <= slots; ++i) {
        const auto next = start + span * i / slots;
        mux->append(cycle[nextPicture], heldEnd, heldEnd, next - heldEnd);
        nextPicture = (nextPicture + 1) % cycle.size();
        heldEnd = next;
      }
      previewStillEnd = heldEnd;
    }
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
  static void extendOpeningStill(Run& run, int64_t end) {
    const auto duration = end - run.stillEnd;
    if (duration <= 0 || duration > MaxFrameDurationUs) return;
    run.mux->append(run.openingStill, run.stillEnd, run.stillEnd, duration);
    run.stillEnd = run.previewStillEnd = end;
  }
  static void repeatOpeningStill(Run& run) {
    // Wait for the player to connect and for a valid audio/video fragment.
    // This bounds the output queue and lets ALAC finish AAC startup.
    if (run.openingStill.empty() || !run.consumerConnected || !run.mux->hasFragments()) return;
    if (run.directPlayback) {
      // MSE needs overlapping buffered audio and video ranges. Extend the
      // opening picture only as audio arrives, with room for late video.
      const auto duration = std::min(MaxFrameDurationUs, run.audioPts - StillAudioLeadUs - run.stillEnd);
      if (duration >= StillBufferStepUs) extendOpeningStill(run, run.stillEnd + duration);
      return;
    }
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
                                 int audioSamplesPerFrame, bool hevc) {
  stop();
  auto next = std::make_shared<Impl::Run>();
  next->hevc = hevc;
  // The skip-picture generator understands only AVC frame numbers.
  next->canRepeat = !hevc && audioSamplesPerFrame && next->pictures.configure(parameters, width, height);
  if (impl->recording || impl->relay) {
    next->width = width;
    next->height = height;
    next->audioSamples = audioSamplesPerFrame;
    next->parameters = parameters;
  }
  {
    // Publish only after start has reset the stream's cancellation predicate.
    // A concurrent cancel then cannot be overwritten by that reset.
    std::lock_guard lock(impl->mutex);
    next->url = next->stream.start();
    impl->run = next;
  }
  try {
    next->mux = std::make_unique<H264Fmp4Muxer>(width,height,parameters,
      [run = next.get()](const uint8_t* data, size_t size) {run->stream.write(data,size);},
      audioSamplesPerFrame, airPlayAudioCodec(audioSamplesPerFrame) == 2, hevc);
    return next->url;
  } catch (...) {stop(); throw;}
}
void Fmp4VideoOutput::appendAudio(const std::vector<uint8_t>& sample, int64_t ptsUs) {
  const auto run = impl->active();
  run->audioPts = run->playbackTimestamp(ptsUs);
  run->mux->appendAudio(sample, run->audioPts);
  Impl::repeatOpeningStill(*run);
  if (run->heldEnd && run->directPlayback &&
      run->audioPts - run->heldEnd >= Impl::StillAudioLeadUs + Impl::StillBufferStepUs) {
    run->extendHold(run->heldEnd + Impl::StillBufferStepUs, false);
  }
#if BUZIN_MEDIA_SAVING
  if (impl->recording) impl->recording->audio(sample, ptsUs);
#endif
  if (impl->relay) impl->relay->audio(run->audioSamples, sample, ptsUs);
}
void Fmp4VideoOutput::append(const std::vector<uint8_t>& sample, int64_t pts, int64_t dts, int64_t duration) {
  appendVideo(sample,pts,dts,duration,false);
}
void Fmp4VideoOutput::appendTimedOutPicture(const std::vector<uint8_t>& sample, int64_t pts) {
  appendVideo(sample,pts,pts,1,true);
}
void Fmp4VideoOutput::appendVideo(const std::vector<uint8_t>& sample, int64_t pts, int64_t dts,
                                 int64_t duration, bool timedOut) {
  const auto run = impl->active();
  const auto playbackDts = run->playbackTimestamp(dts);
  if (run->heldEnd) {
    run->extendHold(playbackDts, true);
    run->heldEnd = 0;
  }
  if (!run->openingStill.empty()) {
    // Close the range up to the incoming picture so MSE does not stall at
    // the gap between the last synthetic sample and returning video.
    if (run->previewStillEnd) Impl::extendOpeningStill(*run, playbackDts);
    std::vector<uint8_t>().swap(run->openingStill);
  }
  const auto adjustedDts = run->previewStillEnd ? std::max(playbackDts, run->previewStillEnd) : playbackDts;
  const auto delay = adjustedDts - playbackDts;
  const auto playbackPts = run->playbackTimestamp(pts);
  if (playbackPts > std::numeric_limits<int64_t>::max() - delay)
    throw std::invalid_argument("Invalid playback timestamp");
  // A late sender frame can overlap the synthetic picture. Preserve its
  // decode order and converge back to source timestamps without changing audio.
  const auto adjustedDuration = delay ? std::max<int64_t>(1, duration - delay) : duration;
  run->mux->append(sample, playbackPts + delay, adjustedDts, adjustedDuration);
  run->previewStillEnd = delay ? adjustedDts + adjustedDuration : 0;
  if (run->canRepeat && run->pictures.observe(sample) && timedOut) {
    run->cycle = run->pictures.frames();
    run->nextPicture = 0;
    run->heldEnd = adjustedDts + adjustedDuration;
  }
#if BUZIN_MEDIA_SAVING
  if (impl->recording) {
    impl->recording->video(run->width, run->height, run->parameters, run->audioSamples,
                          sample, pts, dts, duration, run->hevc);
  }
#endif
  if (impl->relay) impl->relay->video(run->width, run->height, run->parameters, sample, pts, run->hevc);
}
void Fmp4VideoOutput::appendInitialStill(const std::vector<uint8_t>& sample, int64_t ptsUs) {
  const auto run = impl->active();
  if (ptsUs > std::numeric_limits<int64_t>::max() - Impl::StillRepeats * Impl::StillRepeatStepUs)
    throw std::invalid_argument("Invalid opening picture timestamp");
  append(sample, ptsUs, ptsUs, 1);
  run->openingStill = sample;
  run->stillPts = ptsUs;
  run->stillEnd = ptsUs + 1;
  // Reserve playback timestamps for decoder preroll while keeping the
  // sender's relative A/V timing. Recordings and relay use the source PTS.
  run->playbackOffset = Impl::StillRepeats * Impl::StillRepeatStepUs;
}
void Fmp4VideoOutput::consumerConnected() {
  const auto run = impl->active();
  run->consumerConnected = true;
  run->directPlayback = run->stream.state().direct;
  if (!run->directPlayback) run->canRepeat = false;
  Impl::repeatOpeningStill(*run);
}
void Fmp4VideoOutput::finish() {
  const auto run = impl->active();
  if (!run->openingStill.empty()) {
    if (run->previewStillEnd) Impl::extendOpeningStill(*run, run->audioPts);
    std::vector<uint8_t>().swap(run->openingStill);
  }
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
LocalVideoRead Fmp4VideoOutput::read(const std::string& url) {
  const auto run = impl->current();
  return run && run->url == url ? run->stream.read() : LocalVideoRead{};
}
