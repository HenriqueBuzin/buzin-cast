#include "AirPlayVideoWorker.h"
#include "AirPlayAudioFormat.h"
#include "H264AnnexB.h"
#include "timeline_buffer.h"
#include <algorithm>
#include <array>
#include <chrono>
#include <condition_variable>
#include <deque>
#include <limits>
#include <mutex>
#include <optional>
#include <stdexcept>
#include <thread>

struct AirPlayVideoWorker::Impl {
  static constexpr int AudioRate = 44100;
  // Leave room before the static-frame deadline and the bounded mux queue.
  static constexpr size_t MaxAdaptivePrerollFrames = AudioRate * 200 / 1000;
  static constexpr int64_t VideoLookaheadNs = 125000000;
  static constexpr int64_t AudioStartupGraceNs = 250000000;
  static constexpr int64_t MaxSilenceBatchTicks = AudioRate / 2;
  static int64_t audioTicks(int64_t us) {
    return us/1000000*AudioRate + (us%1000000*AudioRate+500000)/1000000;
  }
  static int64_t audioTimeUs(int64_t ticks) {
    return ticks/AudioRate*1000000 + (ticks%AudioRate*1000000+AudioRate/2)/AudioRate;
  }
  static std::vector<uint8_t> silentPacket(int samples) {
    // One 44.1 kHz stereo access unit. LC and ALAC were encoded from
    // anullsrc (s16p, 352 samples for ALAC). ELD has zero spectral bands
    // and no stereo or TNS tools. The AAC config selects the frame length.
    switch (airPlayAudioCodec(samples)) {
      case 2: return {0x20,0,0x10,0,0,2,0xc0,0,0,0x0f,8,1,0,0,0,0,0,0,
                      0,0x0f,8,1,0,0,0,0,0,0,0,0xff,0x80,0xaf,0xbf,0xe0,0x2b,0xfc};
      case 4: return {0x21,0x10,0,0,0,0x1c};
      case 8: return {0,0,0,0};
      default: throw std::invalid_argument("Unsupported mirror silence format");
    }
  }
  enum class Kind {Sample, Audio, Reset, End};
  struct Event {
    Kind kind = Kind::Reset;
    uint64_t generation = 0, ntp = 0;
    std::vector<uint8_t> bytes;
    int64_t arrivalNs = 0;
    bool hevc = false;
  };
  std::function<std::unique_ptr<VideoSampleSink>()> factory;
  std::function<int64_t()> audioArrivalClock;
  mutable std::mutex mutex;
  std::condition_variable changed;
  std::deque<Event> queue;
  std::optional<AirPlayVideoCommand> command;
  std::shared_ptr<VideoSampleSink> active;
  std::thread worker;
  AirPlayVideoState observation;
  bool closing = true, processing = false, inputEnded = false;
  bool acceptReconnects = false, allowHevc = false;
  bool clearParametersPending = false;
  size_t inFlightBytes = 0, heldBytes = 0, heldCount = 0;
  int audioSamples = 0;
  int maxFps = 30, startupCushionMs = 0, audioBufferPercentile = 0;

  // Called with mutex held; cancel never joins the media worker. Keep this
  // ordering so a late cancellation cannot stop the next generation's output.
  void cancelLocked() noexcept {if (active) active->cancel();}
  void clearLocked() {queue.clear(); observation.queuedBytes = inFlightBytes + heldBytes;}
  bool fullLocked(size_t bytes) const {
    return queue.size() + heldCount + (processing ? 1 : 0) >= 256 ||
      observation.queuedBytes + bytes > 8 * 1024 * 1024;
  }
  void enqueueSampleLocked(Kind kind, const uint8_t* bytes, size_t size, uint64_t ntp, int64_t arrivalNs = 0,
                           bool hevc = false) {
    if (fullLocked(size)) {errorLocked("videoQueueOverflow"); return;}
    Event event{kind,observation.generation,ntp,{},arrivalNs,hevc};
    event.bytes.assign(bytes,bytes+size);
    queue.push_back(std::move(event));
    observation.queuedBytes += size;
    changed.notify_one();
  }
  void stopCommandLocked() {command = AirPlayVideoCommand{AirPlayVideoCommand::Kind::Stop,observation.generation,{}};}
  bool recoverableLocked() const {
    const auto& error = observation.error;
    return acceptReconnects && (error == "clientClosed" || error == "videoConsumerTimeout" ||
           error == "consumerTimeout" || error == "outputBackpressure");
  }
  void errorLocked(const char* reason) {
    if (observation.error.empty()) observation.error = reason;
    observation.phase = "error"; clearLocked(); cancelLocked(); stopCommandLocked(); changed.notify_all();
  }
  bool cancelled(uint64_t generation) const {
    std::lock_guard lock(mutex);
    return closing || !observation.error.empty() || generation != observation.generation;
  }
  void resetLocked(bool clearParameters) {
    ++observation.generation; ++observation.flushes; inputEnded = false;
    observation.audioStartupTargetMs = 0;
    clearParametersPending = clearParametersPending || clearParameters;
    clearLocked(); cancelLocked(); stopCommandLocked();
    queue.push_back({Kind::Reset,observation.generation,0,{}}); changed.notify_all();
  }
  void run() noexcept {
    std::shared_ptr<VideoSampleSink> sink;
    uint64_t outputGeneration = 0, epoch = 0;
    int64_t lastPts = -1, firstVideoPts = -1, lastVideoEnd = -1;
    std::string pendingUrl;
    const auto defaultDuration = int64_t(1000000 / maxFps);
    int outputAudioSamples = 0;
    int64_t lastAudioTicks = -1;
    int64_t firstPictureArrivalNs = 0;
    std::vector<uint8_t> startupSilence;
    size_t bufferedAudioFrames = 0;
    const size_t fixedAudioFrames = (startupCushionMs * AudioRate + 999) / 1000;
    size_t minAudioFrames = fixedAudioFrames;
    std::optional<DelayTracker> audioDelay;
    bool prepared = false, draining = false, consumerConnected = false;
    // Index 0 is the HEVC VPS. Both codecs use indices 1 and 2 for SPS/PPS.
    using ParameterSets = std::array<std::vector<uint8_t>,3>;
    ParameterSets sets;
    bool hevc = false;
    std::deque<Event> pendingVideo, pendingAudio;
    auto connectionDeadline = std::chrono::steady_clock::now();
    auto avDeadline = connectionDeadline;
    auto bufferDeadline = connectionDeadline;
    auto clearPending = [&] {
      pendingVideo.clear();
      pendingAudio.clear();
      std::lock_guard lock(mutex);
      observation.queuedBytes -= heldBytes;
      heldBytes = heldCount = 0;
    };
    auto release = [&] {
      clearPending();
      if (sink) {
        sink->stop();
        const auto state = sink->state();
        std::lock_guard lock(mutex); observation.output = state; observation.released = state.released;
        if (!state.released) throw std::runtime_error("Video output release was not confirmed");
      }
      prepared = draining = consumerConnected = false; epoch = 0;
      pendingUrl.clear();
      lastPts = firstVideoPts = lastVideoEnd = -1;
      outputAudioSamples = 0;
      lastAudioTicks = -1;
      startupSilence.clear();
      bufferedAudioFrames = 0;
      audioDelay.reset();
    };
    auto stage = [&](std::deque<Event>& pending, Event& event) {
      const auto size = event.bytes.size();
      if (pendingAudio.empty() && pendingVideo.empty()) {
        avDeadline = std::chrono::steady_clock::now()+std::chrono::seconds(3);
      }
      pending.push_back(std::move(event));
      std::lock_guard lock(mutex);
      heldBytes += size;
      ++heldCount;
      inFlightBytes = 0;
      processing = false;
    };
    auto discardFront = [&](std::deque<Event>& pending) {
      const auto bytes = pending.front().bytes.size();
      pending.pop_front();
      std::lock_guard lock(mutex);
      heldBytes -= bytes;
      --heldCount;
      observation.queuedBytes -= bytes;
    };
    auto prepare = [&](uint64_t generation, uint64_t firstNtp, int samples) {
      int width, height;
      {
        std::lock_guard lock(mutex);
        if (closing || generation != observation.generation || samples != audioSamples ||
            !observation.error.empty()) return std::string{};
        width = observation.width;
        height = observation.height;
        observation.phase = "preparing";
        observation.released = false;
        observation.audioStartupTargetMs = 0;
      }
      std::vector<uint8_t> parameters;
      for (const auto& set : sets) {
        if (set.empty()) continue;
        parameters.insert(parameters.end(),{0,0,0,1});
        parameters.insert(parameters.end(),set.begin(),set.end());
      }
      auto url = sink->start(width,height,parameters,samples,hevc);
      prepared = true;
      outputAudioSamples = samples;
      minAudioFrames = fixedAudioFrames;
      if (samples && audioBufferPercentile) audioDelay.emplace(AudioRate, 1, 0, audioBufferPercentile);
      epoch = firstNtp;
      outputGeneration = generation;
      const auto now = std::chrono::steady_clock::now();
      connectionDeadline = now + std::chrono::seconds(15);
      bufferDeadline = now + std::chrono::milliseconds(250);
      return url;
    };
    auto failOutput = [&](uint64_t generation) {
      if (cancelled(generation)) return;
      const auto outputError = sink->state().error;
      std::lock_guard lock(mutex);
      if (!closing && generation == observation.generation)
        errorLocked(outputError.empty() ? "nativeVideoFailure" : outputError.c_str());
    };
    auto publish = [&](uint64_t generation, std::string url) {
      std::lock_guard lock(mutex);
      if (closing || generation != observation.generation || !observation.error.empty()) sink->cancel();
      else command = AirPlayVideoCommand{AirPlayVideoCommand::Kind::Play,generation,std::move(url)};
    };
    auto publishBuffered = [&](uint64_t generation, bool force = false) {
      if (pendingUrl.empty() || firstVideoPts < 0 || (outputAudioSamples && !bufferedAudioFrames)) return;
      const auto bufferedVideo = lastVideoEnd - firstVideoPts;
      const bool enough = bufferedVideo >= startupCushionMs * 1000 &&
          (!outputAudioSamples || bufferedAudioFrames >= minAudioFrames);
      if (force || enough || sink->state().queuedBytes >= 4 * 1024 * 1024) {
        publish(generation, std::move(pendingUrl));
        pendingUrl.clear();
      }
    };
    auto ptsUs = [&](const Event& sample) {
      return static_cast<int64_t>((sample.ntp-epoch)/1000);
    };
    auto fillStartupSilence = [&](int64_t untilTicks) {
      // Keep both MP4 tracks on the same epoch so real audio can join
      // without an output restart or another keyframe. Limit catch-up even
      // if a sender jumps forward. Only source packets train the estimator.
      auto next = lastAudioTicks < 0 ? 0 : lastAudioTicks + outputAudioSamples;
      const auto limit = std::min(untilTicks, next + MaxSilenceBatchTicks);
      while (next + outputAudioSamples <= limit && !cancelled(outputGeneration)) {
        sink->appendAudio(startupSilence, audioTimeUs(next));
        if (!pendingUrl.empty()) bufferedAudioFrames += outputAudioSamples;
        lastAudioTicks = next;
        next += outputAudioSamples;
      }
    };
    auto writeVideo = [&](const Event& frame, int64_t pts, int64_t duration, bool timedOut = false) {
      if (timedOut && lastPts < 0) sink->appendInitialStill(frame.bytes,pts);
      else if (timedOut) sink->appendTimedOutPicture(frame.bytes,pts);
      else sink->append(frame.bytes,pts,pts,duration);
      lastPts = pts;
      if (firstVideoPts < 0) firstVideoPts = pts;
      lastVideoEnd = pts + duration;
      std::lock_guard lock(mutex);
      ++observation.accepted;
    };
    auto writeAudio = [&](const Event& sample) {
      if (sample.ntp >= epoch) {
        // Quantize to the audio track's 44.1 kHz timescale. Allow a one-tick
        // rounding discrepancy, but preserve real gaps and discard overlap.
        auto ticks = audioTicks(ptsUs(sample));
        if (!startupSilence.empty()) {
          fillStartupSilence(ticks);
          // Stop advancing the synthetic clock even if this first packet
          // overlaps silence. A delayed sender must be able to catch up.
          startupSilence.clear();
        }
        const auto expected = lastAudioTicks+outputAudioSamples;
        if (lastAudioTicks < 0 || (ticks > lastAudioTicks && ticks >= expected-1)) {
          if (lastAudioTicks >= 0) ticks = std::max(ticks,expected);
          const auto timeUs = audioTimeUs(ticks);
          sink->appendAudio(sample.bytes,timeUs);
          const bool buffering = !pendingUrl.empty();
          if (buffering) {
            bufferedAudioFrames += outputAudioSamples;
            if (audioDelay && timeUs <= std::numeric_limits<int64_t>::max() / 1000) {
              if (lastAudioTicks >= 0 && ticks - lastAudioTicks > AudioRate) audioDelay->reanchor();
              const auto durationNs = outputAudioSamples * NS_PER_SEC / AudioRate;
              audioDelay->observe(timeUs * 1000, sample.arrivalNs, durationNs);
              minAudioFrames = std::min(audioDelay->target(), MaxAdaptivePrerollFrames);
            }
          }
          lastAudioTicks = ticks;
          std::lock_guard lock(mutex);
          if (buffering && sample.generation == observation.generation)
            observation.audioStartupTargetMs = static_cast<int>((minAudioFrames * 1000 + AudioRate / 2) / AudioRate);
          ++observation.audioAccepted;
          return;
        }
      }
      std::lock_guard lock(mutex);
      ++observation.audioDropped;
    };
    auto videoReady = [&](bool final) {
      return !pendingVideo.empty() && (final || pendingVideo.size() >= 2 ||
        monoNs() - pendingVideo.front().arrivalNs >= VideoLookaheadNs);
    };
    auto drainAv = [&](uint64_t generation, int samples, bool final) {
      if (!prepared) {
        if (!videoReady(final)) return;
        auto firstNtp = pendingVideo.front().ntp;
        if (pendingAudio.empty()) {
          firstPictureArrivalNs = pendingVideo.front().arrivalNs;
          if (!final && monoNs() - firstPictureArrivalNs < AudioStartupGraceNs &&
              pendingVideo.size() < 24 && heldBytes < 4 * 1024 * 1024) return;
          startupSilence = silentPacket(samples);
        } else {
          firstNtp = std::min(firstNtp, pendingAudio.front().ntp);
        }
        pendingUrl = prepare(generation,firstNtp,samples);
        if (pendingUrl.empty()) return;
      }
      while (!cancelled(generation)) {
        const bool ready = videoReady(final);
        if (!ready && pendingAudio.empty()) break;
        if (ready && (lastPts < 0 || pendingAudio.empty() ||
                      (lastAudioTicks >= 0 && pendingVideo.front().ntp <= pendingAudio.front().ntp))) {
          const auto pts = ptsUs(pendingVideo.front());
          // Use the minimum sample duration once lookahead expires, so a
          // delayed picture can keep its original timestamp without overlap.
          const auto duration = pendingVideo.size() >= 2
            ? std::min<int64_t>(ptsUs(pendingVideo[1])-pts,1000000) : (final ? defaultDuration : 1);
          writeVideo(pendingVideo.front(),pts,duration,!final && pendingVideo.size() == 1);
          if (!startupSilence.empty()) {
            // Prime the mux immediately after the first IDR. ALAC needs
            // multiple input packets before its AAC encoder produces data.
            const auto prime = samples == 352 ? 9 * samples : samples;
            fillStartupSilence(std::max<int64_t>(audioTicks(lastVideoEnd), prime));
          }
          discardFront(pendingVideo);
        } else {
          writeAudio(pendingAudio.front());
          discardFront(pendingAudio);
        }
        publishBuffered(generation);
      }
    };
    try {
      sink = factory();
      if (!sink) throw std::runtime_error("Missing native video output");
      {std::lock_guard lock(mutex); active = sink;}
      for (;;) {
        Event event;
        bool haveEvent = false;
        int samples = 0;
        {
          std::unique_lock lock(mutex);
          changed.wait_for(lock,std::chrono::milliseconds(25),[&] {return closing || !observation.error.empty() || !queue.empty();});
          if (closing) break;
          if (!observation.error.empty()) {
            if (!recoverableLocked()) break;
            lock.unlock();
            try {release();}
            catch (...) {
              lock.lock();
              observation.error = "nativeReleaseFailure";
              errorLocked("nativeReleaseFailure");
              break;
            }
            lock.lock();
            if (recoverableLocked() && !closing) {
              observation.phase = "awaitingSender";
              changed.wait(lock,[&] {return closing || !recoverableLocked();});
            }
            continue;
          }
          samples = audioSamples;
          if (!queue.empty()) {
            event = std::move(queue.front()); queue.pop_front();
            processing = haveEvent = true; inFlightBytes = event.bytes.size();
          }
        }
        if (haveEvent) {
          try {
            if (!cancelled(event.generation)) {
              if (event.kind == Kind::Reset) {
                release();
                std::lock_guard lock(mutex);
                if (clearParametersPending) {
                  sets = {};
                  hevc = false;
                  clearParametersPending = false;
                }
                if (event.generation == observation.generation && !closing) observation.phase = "waiting";
              } else if (event.kind == Kind::End) {
                if (samples) drainAv(event.generation,samples,true);
                if (!cancelled(event.generation)) {
                  if (prepared) {
                    sink->finish();
                    publishBuffered(event.generation, true);
                    draining = true;
                  }
                  else {
                    clearPending();
                    std::lock_guard lock(mutex);
                    observation.phase = "ended";
                  }
                }
              } else if (event.kind == Kind::Audio) {
                if (samples) {
                  stage(pendingAudio,event);
                  drainAv(event.generation,samples,false);
                }
              } else {
                const auto units = BuzinH264::split(event.bytes, event.hevc);
                bool keyframe = false, vcl = false, changedParameters = event.hevc != hevc;
                auto nextSets = changedParameters ? ParameterSets{} : sets;
                for (const auto& nal : units) {
                  if (BuzinH264::isParameterSet(nal.type, event.hevc)) {
                    if (nal.size > 65536) throw std::invalid_argument("Unbounded mirror parameters");
                    auto& next = nextSets.at(nal.type - (event.hevc ? 32 : 6));
                    const std::vector<uint8_t> value(nal.bytes,nal.bytes+nal.size);
                    if (!next.empty() && next != value) changedParameters = true;
                    next = value;
                  }
                  keyframe |= BuzinH264::isKeyframe(nal.type, event.hevc);
                  vcl |= BuzinH264::isVcl(nal.type, event.hevc);
                }
                if (nextSets[0].size()+nextSets[1].size()+nextSets[2].size()+(event.hevc ? 12 : 8) > 65536)
                  throw std::invalid_argument("Unbounded mirror configuration");
                if (changedParameters && (prepared || !pendingVideo.empty())) {
                  release();
                  std::lock_guard lock(mutex);
                  if (event.generation == observation.generation) {observation.phase = "waiting"; stopCommandLocked();}
                }
                hevc = event.hevc;
                sets = std::move(nextSets);
                if (vcl) {
                  int width, height;
                  {std::lock_guard lock(mutex); width = observation.width; height = observation.height;}
                  const bool configured = (!hevc || !sets[0].empty()) && !sets[1].empty() && !sets[2].empty();
                  if (!prepared && pendingVideo.empty() && (!keyframe || !configured || !width || !height)) {
                    std::lock_guard lock(mutex); ++observation.dropped;
                  } else if (samples) {
                    if (!event.ntp || (prepared && (event.ntp < epoch || ptsUs(event) < lastVideoEnd)) ||
                        (!pendingVideo.empty() && event.ntp/1000 <= pendingVideo.back().ntp/1000+1)) {
                      std::lock_guard lock(mutex);
                      ++observation.dropped;
                    } else {
                      stage(pendingVideo,event);
                      drainAv(event.generation,samples,false);
                    }
                  } else {
                    if (!event.ntp) throw std::invalid_argument("Missing local video timestamp");
                    if (!prepared) {
                      pendingUrl = prepare(event.generation,event.ntp,0);
                    }
                    if (prepared && !cancelled(event.generation)) {
                      const auto delta = event.ntp >= epoch ? (event.ntp-epoch)/1000 : std::numeric_limits<uint64_t>::max();
                      if (delta > static_cast<uint64_t>(std::numeric_limits<int64_t>::max()) || static_cast<int64_t>(delta) <= lastPts) {
                        std::lock_guard lock(mutex); ++observation.dropped;
                      } else {
                        const auto pts = static_cast<int64_t>(delta);
                        // UxPlay supplies PTS, not decode timestamps/durations.
                        // Low-delay frames use DTS=PTS and observed cadence; the
                        // initial frame uses the advertised cadence.
                        const auto duration = lastPts < 0 ? defaultDuration : std::min<int64_t>(pts-lastPts,1000000);
                        writeVideo(event,pts,duration);
                        publishBuffered(event.generation);
                      }
                    }
                  }
                }
              }
            }
          } catch (...) {
            failOutput(event.generation);
          }
          // Free the completed callback copy before making its budget available
          // to the next transport callback, including while output state waits.
          std::vector<uint8_t>().swap(event.bytes);
          {std::lock_guard lock(mutex); observation.queuedBytes -= inFlightBytes; inFlightBytes = 0; processing = false;}
        }
        if (samples && videoReady(false)) {
          const auto generation = pendingVideo.front().generation;
          try {drainAv(generation,samples,false);}
          catch (...) {failOutput(generation);}
        }
        if (!prepared && (!pendingVideo.empty() || !pendingAudio.empty()) &&
            std::chrono::steady_clock::now() >= avDeadline) {
          std::lock_guard lock(mutex);
          const auto generation = pendingVideo.empty() ? pendingAudio.front().generation : pendingVideo.front().generation;
          if (!closing && generation == observation.generation) errorLocked("mirrorTrackTimeout");
        }
        if (prepared && !cancelled(outputGeneration)) {
          // Some senders stop emitting frames when the mirrored screen is static.
          if (!draining && !startupSilence.empty()) {
            const auto elapsed = monoNs() - firstPictureArrivalNs - AudioStartupGraceNs;
            try {fillStartupSilence(audioTicks(elapsed / 1000));}
            catch (...) {failOutput(outputGeneration);}
          }
          publishBuffered(outputGeneration, std::chrono::steady_clock::now() >= bufferDeadline);
          const auto state = sink->state();
          if (state.connected && !consumerConnected) {
            consumerConnected = true;
            try {sink->consumerConnected();}
            catch (...) {failOutput(outputGeneration);}
          }
          {
            std::lock_guard lock(mutex); observation.output = state; observation.released = state.released;
            if (outputGeneration == observation.generation) {
              if (!state.error.empty()) errorLocked(state.error.c_str());
              else if (!state.connected && std::chrono::steady_clock::now() >= connectionDeadline) errorLocked("videoConsumerTimeout");
              else observation.phase = draining ? "draining" : state.connected ? "streaming" : "preparing";
            }
          }
          if (draining && state.complete) {
            release();
            std::lock_guard lock(mutex);
            if (outputGeneration == observation.generation && observation.error.empty()) observation.phase = "ended";
          }
        }
      }
    } catch (...) {std::lock_guard lock(mutex); errorLocked("nativeVideoFailure");}
    try {release();}
    catch (...) {
      std::lock_guard lock(mutex);
      observation.released = false;
      observation.error = "nativeReleaseFailure";
      errorLocked("nativeReleaseFailure");
    }
    std::lock_guard lock(mutex);
    active.reset(); inFlightBytes = 0; processing = false; clearLocked();
    if (observation.error.empty()) observation.phase = "stopped";
  }
};

AirPlayVideoWorker::AirPlayVideoWorker(std::function<std::unique_ptr<VideoSampleSink>()> factory,
                                       std::function<int64_t()> audioArrivalClock)
  : impl(std::make_unique<Impl>()) {
  impl->factory = std::move(factory);
  impl->audioArrivalClock = audioArrivalClock ? std::move(audioArrivalClock) : monoNs;
}
AirPlayVideoWorker::~AirPlayVideoWorker() {stop();}
void AirPlayVideoWorker::start(bool acceptReconnects, int maxFps, int startupCushionMs, int audioBufferPercentile,
                               bool allowHevc) {
  if (maxFps < 1 || maxFps > 60 || startupCushionMs < 0 || startupCushionMs > 200 ||
      audioBufferPercentile < 0 || audioBufferPercentile > 100)
    throw std::invalid_argument("Invalid video startup policy");
  stop();
  std::lock_guard lock(impl->mutex);
  if (!impl->observation.released) throw std::runtime_error("Previous native video release was not confirmed");
  const auto generation = impl->observation.generation+1;
  impl->observation = {}; impl->observation.generation = generation; impl->observation.phase = "waiting";
  impl->command.reset(); impl->inputEnded = false; impl->closing = false; impl->audioSamples = 0;
  impl->acceptReconnects = acceptReconnects;
  impl->allowHevc = allowHevc;
  impl->maxFps = maxFps;
  impl->startupCushionMs = startupCushionMs;
  impl->audioBufferPercentile = audioBufferPercentile;
  impl->clearParametersPending = false;
  try {impl->worker = std::thread([this] {impl->run();});}
  catch (...) {impl->closing = true; impl->observation.phase = "error"; impl->observation.error = "videoWorkerStartFailure"; throw;}
}
void AirPlayVideoWorker::stop() noexcept {
  {
    std::lock_guard lock(impl->mutex); impl->closing = true; ++impl->observation.generation;
    impl->clearLocked(); impl->cancelLocked(); impl->stopCommandLocked(); impl->changed.notify_all();
  }
  if (impl->worker.joinable()) impl->worker.join();
}
void AirPlayVideoWorker::format(int width, int height) noexcept {
  try {
    std::lock_guard lock(impl->mutex);
    if (impl->closing || !impl->observation.error.empty()) return;
    if (width < 16 || width > 3840 || height < 16 || height > 2160) {impl->errorLocked("invalidVideoSize"); return;}
    if (width == impl->observation.width && height == impl->observation.height) return;
    const bool resizing = impl->observation.width != 0;
    impl->observation.width = width;
    impl->observation.height = height;
    if (resizing) impl->resetLocked(true);
  } catch (...) {std::lock_guard lock(impl->mutex); impl->errorLocked("videoQueueFailure");}
}
void AirPlayVideoWorker::sample(const uint8_t* bytes, size_t size, bool h265, uint64_t ntp) noexcept {
  try {
    const auto arrivalNs = monoNs();
    std::lock_guard lock(impl->mutex);
    if (impl->closing || !impl->observation.error.empty()) return;
    if (h265 && !impl->allowHevc) {impl->errorLocked("unsupportedVideoCodec"); return;}
    if (!bytes || !size || size > 2*1024*1024) {impl->errorLocked("invalidVideoSample"); return;}
    if (impl->inputEnded) {++impl->observation.dropped; return;}
    impl->enqueueSampleLocked(Impl::Kind::Sample,bytes,size,ntp,arrivalNs,h265);
  } catch (...) {std::lock_guard lock(impl->mutex); impl->errorLocked("videoQueueFailure");}
}
void AirPlayVideoWorker::audioFormat(int codec, int samplesPerFrame) noexcept {
  try {
    std::lock_guard lock(impl->mutex);
    if (impl->closing || !impl->observation.error.empty()) return;
    const int samples = codec && airPlayAudioCodec(samplesPerFrame) == codec ? samplesPerFrame : 0;
    if (samples == impl->audioSamples) return;
    // The RTSP audio and video setups can arrive in either order. Keep
    // already queued H.264 configuration when audio is negotiated before
    // the first output opens. Reconfiguration of a running output resets it.
    const bool initial = impl->audioSamples == 0 && impl->observation.phase == "waiting" && !impl->heldCount;
    impl->audioSamples = samples;
    if (!initial) impl->resetLocked(false);
  } catch (...) {std::lock_guard lock(impl->mutex); impl->errorLocked("videoQueueFailure");}
}
void AirPlayVideoWorker::audioSample(const uint8_t* bytes, size_t size, int codec, uint64_t ntp) noexcept {
  try {
    // The estimator measures packet arrival, before waiting on the worker queue.
    const auto arrivalNs = impl->audioArrivalClock();
    std::lock_guard lock(impl->mutex);
    if (impl->closing || !impl->observation.error.empty() || !codec ||
        airPlayAudioCodec(impl->audioSamples) != codec) return;
    if (impl->inputEnded || !ntp || !bytes || !size || size > 65536) {
      ++impl->observation.audioDropped;
      return;
    }
    impl->enqueueSampleLocked(Impl::Kind::Audio,bytes,size,ntp,arrivalNs);
  } catch (...) {std::lock_guard lock(impl->mutex); impl->errorLocked("videoQueueFailure");}
}
void AirPlayVideoWorker::flush() noexcept {
  try {std::lock_guard lock(impl->mutex); if (!impl->closing && impl->observation.error.empty()) impl->resetLocked(false);}
  catch (...) {std::lock_guard lock(impl->mutex); impl->errorLocked("videoQueueFailure");}
}
void AirPlayVideoWorker::disconnect() noexcept {
  try {
    std::lock_guard lock(impl->mutex);
    if (impl->closing || (!impl->observation.error.empty() && !impl->recoverableLocked())) return;
    impl->observation.error.clear();
    impl->observation.width = 0;
    impl->observation.height = 0;
    impl->audioSamples = 0;
    impl->resetLocked(true);
  } catch (...) {std::lock_guard lock(impl->mutex); impl->errorLocked("videoQueueFailure");}
}
void AirPlayVideoWorker::end() noexcept {
  try {
    std::lock_guard lock(impl->mutex);
    if (impl->closing || impl->inputEnded || !impl->observation.error.empty()) return;
    if (impl->fullLocked(0)) {impl->errorLocked("videoQueueOverflow"); return;}
    impl->queue.push_back({Impl::Kind::End,impl->observation.generation,0,{}});
    impl->inputEnded = true; impl->changed.notify_all();
  } catch (...) {std::lock_guard lock(impl->mutex); impl->errorLocked("videoQueueFailure");}
}
bool AirPlayVideoWorker::poll(AirPlayVideoCommand& command) {
  std::lock_guard lock(impl->mutex);
  if (!impl->command) return false;
  command = std::move(*impl->command); impl->command.reset(); return true;
}
LocalVideoRead AirPlayVideoWorker::read(const std::string& url) {
  std::shared_ptr<VideoSampleSink> sink;
  {
    std::lock_guard lock(impl->mutex);
    sink = impl->active;
  }
  return sink ? sink->read(url) : LocalVideoRead{};
}
AirPlayVideoState AirPlayVideoWorker::state() const {std::lock_guard lock(impl->mutex); return impl->observation;}
bool AirPlayVideoWorker::healthy() const {
  std::lock_guard lock(impl->mutex);
  return impl->observation.error.empty() || impl->recoverableLocked();
}
