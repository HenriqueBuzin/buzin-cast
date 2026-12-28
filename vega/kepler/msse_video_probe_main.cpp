#include "probes/MsseVideoPlayer.h"
#include "turbo-modules/H264Fmp4Muxer.h"
#include "turbo-modules/Fmp4VideoOutput.h"
#include "turbo-modules/MirrorRecording.h"
#include "turbo-modules/RelaySender.h"
#include "turbo-modules/H264AnnexB.h"
#include "turbo-modules/AirPlayVideoCallbacks.h"
#include "turbo-modules/AirPlayAudioFormat.h"
#include "AirPlayMirrorProbe.h"
#include <algorithm>
#include <cstdio>
#include <apmf/errors.h>
#include <chrono>
#include <fstream>
#include <iostream>
#include <stdexcept>
#include <thread>

namespace {
// Observe the same worker and muxer as playback, with the bytes written to a
// fixture file for independent decoding/timestamp checks on the host.
class FileVideoOutput final : public VideoSampleSink {
public:
  explicit FileVideoOutput(bool convertAlac) : convertAlac(convertAlac) {}
  std::string start(int width, int height, const std::vector<uint8_t>& config, int audioSamples, bool hevc) override {
    stop();
    file.clear();
    file.open("/data/buzin-video-remux.mp4",std::ios::binary);
    if (!file) throw std::runtime_error("Could not open A/V probe output");
    output = {};
    output.released = false;
    output.connected = true;
    mux = std::make_unique<H264Fmp4Muxer>(width,height,config,[this](const uint8_t* bytes,size_t size) {
      file.write(reinterpret_cast<const char*>(bytes),size);
      if (!file) throw std::runtime_error("Could not write A/V probe output");
    },audioSamples,convertAlac,hevc);
    return "file-probe-output";
  }
  void append(const std::vector<uint8_t>& sample, int64_t pts, int64_t dts, int64_t duration) override {
    mux->append(sample,pts,dts,duration);
  }
  void appendAudio(const std::vector<uint8_t>& sample, int64_t pts) override {mux->appendAudio(sample,pts);}
  void finish() override {
    mux->finish();
    file.close();
    if (!file) throw std::runtime_error("Could not close A/V probe output");
    output.complete = true;
  }
  void waitFinished(std::chrono::milliseconds) override {}
  void cancel() noexcept override {}
  void stop() noexcept override {
    mux.reset();
    if (file.is_open()) file.close();
    output.released = true;
  }
  LocalVideoStreamState state() const override {return output;}
private:
  bool convertAlac;
  std::ofstream file;
  std::unique_ptr<H264Fmp4Muxer> mux;
  LocalVideoStreamState output;
};
}

int main(int argc, char** argv) {
  try {
    if (argc != 2 && argc != 3) throw std::runtime_error("Expected our bounded video fixture");
    std::ifstream input(argv[1],std::ios::binary);
    auto number = [&]() -> uint32_t {
      uint8_t bytes[4]; input.read(reinterpret_cast<char*>(bytes),4);
      if (input.gcount() != 4) throw std::runtime_error("Truncated fixture integer");
      return uint32_t(bytes[0]) | (uint32_t(bytes[1])<<8) | (uint32_t(bytes[2])<<16) | (uint32_t(bytes[3])<<24);
    };
    auto payload = [&]() {
      const auto size = number();
      if (!size || size > 2*1024*1024) throw std::runtime_error("Invalid fixture sample size");
      std::vector<uint8_t> data(size); input.read(reinterpret_cast<char*>(data.data()),size);
      if (input.gcount() != static_cast<std::streamsize>(size)) throw std::runtime_error("Truncated video fixture");
      return data;
    };
    const auto width = number(), height = number();
    const auto config = payload();
    const auto count = number();
    if (!count || count > 600) throw std::runtime_error("Invalid video frame count");
    using Frame = AirPlayVideoFixtureFrame;
    std::vector<Frame> frames;
    size_t total = 0;
    for (uint32_t i = 0; i < count; ++i) {
      const auto pts = number(), duration = number(), key = number();
      auto data = payload(); total += data.size();
      if (key > 1 || total > 16*1024*1024) throw std::runtime_error("Unbounded video fixture");
      frames.push_back({pts,duration,key != 0,std::move(data)});
    }
    std::string mode = argc == 3 ? argv[2] : "";
    const bool hevc = mode.ends_with("-hevc");
    if (hevc) {
      mode.resize(mode.size()-5);
      if (mode != "--relay-send" && mode != "--mirror-reconnect" && mode != "--mirror-mux" &&
          mode != "--av-mux" && mode != "--av-transcode" && mode != "--mirror-serve" && mode != "--av-transcode-record")
        throw std::invalid_argument("Invalid HEVC probe mode");
    }
    const bool relaySend = mode == "--relay-send";
    const bool recording = mode == "--av-transcode-record";
    const bool staticScene = mode == "--av-static-serve";
    const bool avServe = recording || staticScene || mode == "--av-transcode-serve";
    const bool convertAlac = avServe || mode == "--av-transcode";
    const bool silentStart = mode == "--silent-start";
    const bool avMux = convertAlac || mode == "--av-mux" || relaySend || silentStart;
    std::vector<std::vector<uint8_t>> audio;
    uint32_t audioOffsetUs = 0;
    int audioSamplesPerFrame = 0, audioCodec = 0;
    if (avMux) {
      audioOffsetUs = number();
      audioSamplesPerFrame = static_cast<int>(number());
      audioCodec = airPlayAudioCodec(audioSamplesPerFrame);
      const auto audioCount = number();
      if (!audioCodec || (convertAlac && audioCodec != 2) || audioOffsetUs > 1000000 ||
          (silentStart && audioOffsetUs != 1000000) ||
          !audioCount || audioCount > 1200) {
        throw std::runtime_error("Invalid audio fixture format or timing");
      }
      audio.reserve(audioCount);
      for (uint32_t i = 0; i < audioCount; ++i) {
        auto data = payload();
        total += data.size();
        if (data.size() > 65536 || total > 16*1024*1024) {
          throw std::runtime_error("Unbounded audio fixture");
        }
        audio.push_back(std::move(data));
      }
    }
    if (input.peek() != EOF) throw std::runtime_error("Unexpected fixture trailing data");
    if (mode == "--profile-cushion") {
      if (frames.size() < 3 || !frames.front().keyframe) throw std::runtime_error("Need an initial IDR fixture");
      struct Scenario {int fps, cushion, frames;};
      for (const auto policy : {Scenario{30,0,1}, Scenario{30,25,1}, Scenario{60,25,2}, Scenario{30,80,3}}) {
        AirPlayVideoWorker worker([] {return std::make_unique<FileVideoOutput>(false);});
        worker.start(false, policy.fps, policy.cushion);
        worker.format(width, height);
        for (int i = 0; i < policy.frames; ++i) {
          const auto& frame = frames[i];
          worker.sample(frame.data.data(), frame.data.size(), false,
                        1000000000 + static_cast<uint64_t>(i) * (1000000000 / policy.fps));
          const auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(2);
          while (worker.state().accepted < static_cast<unsigned>(i + 1)) {
            if (!worker.healthy() || std::chrono::steady_clock::now() >= deadline)
              throw std::runtime_error("Video profile fixture frame was not accepted");
            std::this_thread::sleep_for(std::chrono::milliseconds(5));
          }
          std::this_thread::sleep_for(std::chrono::milliseconds(35));
          AirPlayVideoCommand command;
          const bool play = worker.poll(command) && command.kind == AirPlayVideoCommand::Kind::Play;
          if (play != (i + 1 == policy.frames)) throw std::runtime_error("Profile did not gate startup by queued video");
        }
        worker.stop();
        std::cout << "{\"fps\":" << policy.fps << ",\"cushionMs\":" << policy.cushion
                  << ",\"framesBeforePlay\":" << policy.frames << "}" << std::endl;
      }
      AirPlayVideoWorker quiet([] {return std::make_unique<FileVideoOutput>(false);});
      quiet.start(false, 30, 80);
      quiet.format(width, height);
      quiet.sample(frames.front().data.data(), frames.front().data.size(), false, 1000000000);
      AirPlayVideoCommand command;
      const auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(2);
      while (!quiet.poll(command)) {
        if (!quiet.healthy() || std::chrono::steady_clock::now() >= deadline)
          throw std::runtime_error("A static mirror frame did not reach the player");
        std::this_thread::sleep_for(std::chrono::milliseconds(5));
      }
      if (command.kind != AirPlayVideoCommand::Kind::Play || quiet.state().accepted != 1)
        throw std::runtime_error("Static mirror fallback published an unexpected result");
      quiet.stop();
      std::cout << "{\"staticFrameReleased\":true}" << std::endl;
      return 0;
    }
    if (mode == "--mirror-mux") {
      for (int cycle = 0; cycle < 2; ++cycle) {
        AirPlayVideoWorker worker([] {return std::make_unique<FileVideoOutput>(false);});
        worker.start(false,30,0,0,hevc);
        AirPlayMirrorProbe probe(worker,width,height,config,frames,false,hevc);
        const auto deadline = std::chrono::steady_clock::now()+std::chrono::seconds(15);
        auto waitFor = [&](auto ready) {
          while (!ready()) {
            if (!worker.healthy() || !probe.healthy() || std::chrono::steady_clock::now() >= deadline)
              throw std::runtime_error("Failed to receive the complete mirror fixture");
            std::this_thread::sleep_for(std::chrono::milliseconds(1));
          }
        };
        for (size_t index = 0; index < count; ++index) {
          waitFor([&] {return index < worker.state().accepted + 16;});
          probe.send(index);
        }
        waitFor([&] {return probe.received() == count && worker.state().accepted == count;});
        worker.end();
        waitFor([&] {return worker.state().phase == "ended";});
        const auto state = worker.state();
        probe.stop();
        if (!state.released || !probe.socketsReleased() || state.dropped || state.queuedBytes)
          throw std::runtime_error("Incomplete mirror release");
        std::cout << "{\"cycle\":" << cycle+1 << ",\"frames\":" << state.accepted
                  << ",\"received\":" << probe.received() << ",\"timed\":" << probe.timed()
                  << ",\"hevc\":" << (hevc ? "true" : "false") << ",\"released\":true}" << std::endl;
      }
      return 0;
    }
    if (mode == "--mirror-reconnect") {
      AirPlayVideoWorker worker([] {return std::make_unique<Fmp4VideoOutput>();});
      worker.start(true,30,0,0,hevc);
      AirPlayVideoCommand previous;
      for (int cycle = 0; cycle < 2; ++cycle) {
        AirPlayMirrorProbe probe(worker,width,height,config,frames,true,hevc);
        const auto accepted = worker.state().accepted;
        auto waitFor = [&](auto ready) {
          const auto deadline = std::chrono::steady_clock::now()+std::chrono::seconds(4);
          while (!ready()) {
            if (!worker.healthy() || std::chrono::steady_clock::now() >= deadline)
              throw std::runtime_error("Mirror reconnection observation timed out");
            std::this_thread::sleep_for(std::chrono::milliseconds(5));
          }
        };
        probe.send(0);
        AirPlayVideoCommand play;
        waitFor([&] {return worker.poll(play) && play.kind == AirPlayVideoCommand::Kind::Play;});
        waitFor([&] {return probe.received() == 1 && worker.state().accepted == accepted+1;});
        if (play.generation <= previous.generation || play.url == previous.url)
          throw std::runtime_error("Mirror reconnection reused the prior output");
        probe.closeSender();
        waitFor([&] {
          const auto state = worker.state();
          return state.generation > play.generation && state.phase == "waiting" &&
                 state.released && state.width == 0 && state.queuedBytes == 0;
        });
        AirPlayVideoCommand stop;
        if (!worker.poll(stop) || stop.kind != AirPlayVideoCommand::Kind::Stop)
          throw std::runtime_error("Mirror EOF did not notify the player");
        probe.stop();
        if (!probe.socketsReleased()) throw std::runtime_error("Mirror transport sockets not released");
        previous = std::move(play);
        std::cout << "{\"cycle\":" << cycle+1 << ",\"nativeEof\":true,\"frames\":1,"
          << "\"generation\":" << previous.generation << ",\"released\":true}" << std::endl;
      }
      worker.stop();
      return 0;
    }
    constexpr uint64_t EpochNs = 1000000000;
    auto audioPts = [&](size_t index) {
      return audioOffsetUs+(uint64_t(index)*audioSamplesPerFrame*1000000+22050)/44100;
    };
    auto submitAudio = [&](AirPlayVideoWorker& worker, size_t index) {
      auto& bytes = audio[index];
      audio_decode_struct sample{};
      sample.data = bytes.data();
      sample.data_len = bytes.size();
      sample.ct = audioCodec;
      sample.ntp_time_local = EpochNs+audioPts(index)*1000;
      forwardAirPlayMirrorAudio(worker,&sample);
    };
    if (relaySend) {
      std::ifstream descriptor("/data/buzin-relay-sender-settings");
      std::string host, code;
      int port;
      if (!(descriptor >> host >> port >> code) || port < 1 || port > 65535)
        throw std::runtime_error("Relay sender probe endpoint missing");
      RelaySender sender;
      Fmp4VideoOutput output(nullptr, &sender);
      output.start(width, height, config, audioSamplesPerFrame, hevc);
      auto videoFrame = [&](size_t index) {
        const auto& frame = frames[index];
        std::vector<uint8_t> picture;
        for (const auto& nal : BuzinH264::split(frame.data,hevc)) {
          if (BuzinH264::isParameterSet(nal.type,hevc)) continue;
          picture.insert(picture.end(), {0, 0, 0, 1});
          picture.insert(picture.end(), nal.bytes, nal.bytes + nal.size);
        }
        output.append(picture, frame.pts * 1000, frame.pts * 1000, frame.duration * 1000);
      };
      videoFrame(0);
      output.appendAudio(audio.front(), audioPts(0));
      sender.start(host, static_cast<uint16_t>(port), code);
      const auto paired = std::chrono::steady_clock::now() + std::chrono::seconds(12);
      while (sender.state() == "connecting" && std::chrono::steady_clock::now() < paired)
        std::this_thread::sleep_for(std::chrono::milliseconds(10));
      if (sender.state() != "waiting") throw std::runtime_error("Relay sender did not pair");
      const auto start = std::chrono::steady_clock::now();
      size_t videoIndex = 1, audioIndex = 1;
      while (videoIndex < frames.size() && audioIndex < audio.size()) {
        const auto videoTime = uint64_t(frames[videoIndex].pts) * 1000;
        const auto audioTime = audioPts(audioIndex);
        const auto next = std::min(videoTime, audioTime);
        if (next > 3000000) break;
        std::this_thread::sleep_until(start + std::chrono::microseconds(next));
        if (sender.state() == "error") throw std::runtime_error("Relay sender media failed");
        if (videoTime <= audioTime) videoFrame(videoIndex++);
        else {
          output.appendAudio(audio[audioIndex], audioTime);
          ++audioIndex;
        }
      }
      output.finish();
      const auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(8);
      while (sender.state() == "ending" && std::chrono::steady_clock::now() < deadline)
        std::this_thread::sleep_for(std::chrono::milliseconds(10));
      if (sender.state() != "ended") throw std::runtime_error("Relay sender did not finalize");
      std::cout << "{\"passed\":true,\"samplesPerFrame\":" << audioSamplesPerFrame << "}" << std::endl;
      return 0;
    }
    if (avServe || mode == "--serve" || mode == "--mirror-serve") {
      if (avServe && frames.size() < 2) throw std::runtime_error("A/V stream needs two initial video frames");
      MirrorRecording capture("/data/recordings");
      const auto initialRecordings = recording ? capture.list() : std::vector<MirrorRecording::Entry>{};
      AirPlayVideoWorker worker([&] {return std::make_unique<Fmp4VideoOutput>(recording ? &capture : nullptr);});
      worker.start(false,30,0,0,hevc);
      if (avServe) worker.audioFormat(audioCodec,audioSamplesPerFrame);
      const bool encryptedMirror = mode == "--mirror-serve";
      std::unique_ptr<AirPlayMirrorProbe> mirror;
      if (encryptedMirror) mirror = std::make_unique<AirPlayMirrorProbe>(worker,width,height,config,frames,false,hevc);
      const float reportedWidth = width, reportedHeight = height;
      if (!mirror) forwardAirPlayVideoSize(worker,&reportedWidth,&reportedHeight);
      auto submit = [&](size_t index) {
        if (mirror) {mirror->send(index); return;}
        const auto& frame = frames[index];
        video_decode_struct sample{};
        sample.data = const_cast<uint8_t*>(frame.data.data()); sample.data_len = frame.data.size();
        sample.is_h265 = hevc;
        sample.ntp_time_local = uint64_t(1000000000)+uint64_t(frame.pts)*1000000;
        forwardAirPlayVideo(worker,&sample);
      };
      auto report = [&] {
        const auto workerState = worker.state();
        const auto& state = workerState.output;
        std::ofstream output("/data/local-video-state.json.tmp");
        output << "{\"framesFed\":" << workerState.accepted << ",\"sentBytes\":" << state.sentBytes
          << ",\"workerOwned\":true,\"callbackQueuedBytes\":" << workerState.queuedBytes
          << ",\"dropped\":" << workerState.dropped << ",\"generation\":" << workerState.generation
          << ",\"audioAccepted\":" << workerState.audioAccepted << ",\"audioDropped\":" << workerState.audioDropped
          << ",\"alacConversion\":" << (avServe ? "true" : "false")
          << ",\"mirrorEncrypted\":" << (mirror ? "true" : "false")
          << ",\"mirrorReceived\":" << (mirror ? mirror->received() : 0)
          << ",\"mirrorTimed\":" << (mirror ? mirror->timed() : 0)
          << ",\"mirrorWrites\":" << (mirror ? mirror->fragmentedWrites() : 0)
          << ",\"mirrorReleased\":" << (mirror && mirror->socketsReleased() ? "true" : "false")
          << ",\"queuedBytes\":" << state.queuedBytes << ",\"connected\":" << (state.connected ? "true" : "false")
          << ",\"complete\":" << (state.complete ? "true" : "false") << ",\"released\":" << (workerState.released ? "true" : "false")
          << ",\"error\":\"" << workerState.error << "\"}" << std::endl;
        output.close();
        if (!output || std::rename("/data/local-video-state.json.tmp","/data/local-video-state.json"))
          throw std::runtime_error("Could not save native stream observation");
      };
      auto check = [&] {
        if (!worker.healthy()) throw std::runtime_error("Native video worker failed");
        if (mirror && !mirror->healthy()) throw std::runtime_error("Decrypted mirror transport or fixture mismatch");
      };
      try {
        submit(0);
        size_t videoIndex = 1, audioIndex = 0;
        if (avServe) {
          if (!staticScene) submit(videoIndex++);
          const auto initialAudio = staticScene ? std::min<size_t>(16,audio.size()) : 1;
          while (audioIndex < initialAudio) submitAudio(worker,audioIndex++);
        }
        AirPlayVideoCommand command;
        auto deadline = std::chrono::steady_clock::now()+std::chrono::seconds(15);
        for (;;) {
          check();
          if (worker.poll(command) && command.kind == AirPlayVideoCommand::Kind::Play) break;
          if (std::chrono::steady_clock::now() >= deadline) throw std::runtime_error("Video worker did not publish a URL");
          std::this_thread::sleep_for(std::chrono::milliseconds(10));
        }
        {
          std::ofstream descriptor("/data/local-video-url.json"); descriptor << "{\"url\":\"" << command.url << "\"}" << std::endl;
          if (!descriptor) throw std::runtime_error("Could not publish local stream URL");
        }
        report();
        while (!worker.state().output.connected) {
          check(); report();
          if (std::chrono::steady_clock::now() >= deadline) throw std::runtime_error("Video player did not connect");
          std::this_thread::sleep_for(std::chrono::milliseconds(10));
        }
        if (recording) {
          // Recording starts after the live output has consumed its initial IDR.
          capture.arm();
          if (capture.state() != "waiting") throw std::runtime_error("Recording was not armed");
        }
        const auto start = std::chrono::steady_clock::now();
        auto lastReport = start;
        while (videoIndex < frames.size() || audioIndex < audio.size()) {
          const bool videoNext = videoIndex < frames.size() &&
            (audioIndex == audio.size() || uint64_t(frames[videoIndex].pts)*1000 <= audioPts(audioIndex));
          const auto pts = videoNext ? uint64_t(frames[videoIndex].pts)*1000 : audioPts(audioIndex);
          std::this_thread::sleep_until(start+std::chrono::microseconds(pts));
          check();
          if (videoNext) submit(videoIndex++);
          else submitAudio(worker,audioIndex++);
          const auto now = std::chrono::steady_clock::now();
          if (videoNext || audioIndex == audio.size() ||
              (staticScene && now-lastReport >= std::chrono::milliseconds(250))) {
            report();
            lastReport = now;
          }
        }
        if (mirror) {
          deadline = std::chrono::steady_clock::now()+std::chrono::seconds(3);
          while (mirror->received() != count) {
            check();
            if (std::chrono::steady_clock::now() >= deadline) throw std::runtime_error("Native mirror did not receive every frame");
            std::this_thread::sleep_for(std::chrono::milliseconds(10));
          }
          mirror->stop();
        }
        worker.end();
        deadline = std::chrono::steady_clock::now()+std::chrono::seconds(20);
        while (worker.state().phase != "ended") {
          check(); report();
          if (std::chrono::steady_clock::now() >= deadline) throw std::runtime_error("Video output did not finish");
          std::this_thread::sleep_for(std::chrono::milliseconds(10));
        }
      } catch (...) {
        const auto error = worker.state().error;
        if (mirror) mirror->stop();
        worker.stop(); report();
        if (error != "clientClosed") throw;
      }
      if (mirror) {mirror->stop(); mirror->stop();}
      worker.stop(); worker.stop(); report();
      if (recording) {
        capture.stop();
        const auto end = std::chrono::steady_clock::now() + std::chrono::seconds(4);
        while (capture.state() == "saving" && std::chrono::steady_clock::now() < end)
          std::this_thread::sleep_for(std::chrono::milliseconds(10));
        if (capture.state() != "saved") throw std::runtime_error("Recording not finalized: " + capture.state());
        std::ofstream output("/data/local-recording-name");
        int files = 0;
        for (const auto& entry : capture.list()) {
          if (std::none_of(initialRecordings.begin(), initialRecordings.end(), [&](const auto& previous) {
            return previous.name == entry.name;
          })) {
            output << entry.name << '\n';
            ++files;
          }
        }
        output.close();
        if (!output || files != 1) throw std::runtime_error("Expected one newly saved recording");
      }
      return 0;
    }
    if (avMux) {
      for (int cycle = 0; cycle < 2; ++cycle) {
        AirPlayVideoWorker worker([convertAlac] {return std::make_unique<FileVideoOutput>(convertAlac);});
        worker.start(false,30,0,95,hevc);
        worker.audioFormat(audioCodec,audioSamplesPerFrame);
        const float reportedWidth = width, reportedHeight = height;
        forwardAirPlayVideoSize(worker,&reportedWidth,&reportedHeight);
        size_t nextVideo = 0, nextAudio = 0;
        AirPlayVideoCommand opening;
        int64_t playAtMs = -1;
        const auto start = std::chrono::steady_clock::now();
        const auto deadline = start+std::chrono::seconds(10);
        auto check = [&] {
          const auto state = worker.state();
          if (!state.error.empty()) throw std::runtime_error(state.error);
          if (std::chrono::steady_clock::now() >= deadline) throw std::runtime_error("A/V worker deadline");
          return state;
        };
        while (nextVideo < frames.size() || nextAudio < audio.size()) {
          const auto state = check();
          const auto pending = nextVideo+nextAudio-state.accepted-state.audioAccepted;
          if (pending >= 32) {
            std::this_thread::sleep_for(std::chrono::milliseconds(1));
            continue;
          }
          const bool videoNext = nextVideo < frames.size() && (nextAudio == audio.size() ||
              uint64_t(frames[nextVideo].pts)*1000 <= audioPts(nextAudio));
          if (silentStart && !nextAudio) {
            // Pace the first second so the worker must open on silence, even
            // with fewer queued pictures than its emergency startup limit.
            const auto pts = videoNext ? uint64_t(frames[nextVideo].pts)*1000 : audioPts(0);
            std::this_thread::sleep_until(start+std::chrono::microseconds(pts));
            if (playAtMs < 0 && worker.poll(opening)) {
              const auto current = check();
              playAtMs = std::chrono::duration_cast<std::chrono::milliseconds>(
                  std::chrono::steady_clock::now()-start).count();
              if (opening.kind != AirPlayVideoCommand::Kind::Play || opening.url.empty() ||
                  !current.accepted || current.audioAccepted || playAtMs >= 1000)
                throw std::runtime_error("Video did not start before source audio");
            }
            if (!videoNext && playAtMs < 0) throw std::runtime_error("Missing silent video startup");
          }
          if (videoNext) {
            auto& frame = frames[nextVideo++];
            video_decode_struct sample{};
            sample.data = frame.data.data();
            sample.data_len = frame.data.size();
            sample.is_h265 = hevc;
            sample.ntp_time_local = EpochNs+uint64_t(frame.pts)*1000000;
            forwardAirPlayVideo(worker,&sample);
          } else {
            submitAudio(worker,nextAudio++);
          }
        }
        worker.end();
        while (check().phase != "ended") std::this_thread::sleep_for(std::chrono::milliseconds(1));
        const auto state = check();
        AirPlayVideoCommand replacement;
        if (silentStart && (state.generation != opening.generation || worker.poll(replacement) || state.audioStartupTargetMs))
          throw std::runtime_error("Late audio restarted the output or changed the startup estimator");
        if (!state.released || (!silentStart && !state.audioStartupTargetMs) || state.accepted != count || state.audioAccepted != audio.size() ||
            state.dropped || state.audioDropped || state.queuedBytes) {
          throw std::runtime_error("A/V worker lost a fixture packet or failed to release");
        }
        std::cout << "{\"cycle\":" << cycle+1 << ",\"frames\":" << state.accepted;
        if (silentStart) std::cout << ",\"playAtMs\":" << playAtMs << ",\"generation\":" << opening.generation;
        std::cout << ",\"audioPackets\":" << state.audioAccepted << ",\"audioStartupTargetMs\":" << state.audioStartupTargetMs
          << ",\"workerOwned\":true,\"released\":true}" << std::endl;
      }
      return 0;
    }
    if (argc == 3 && std::string(argv[2]) == "--mux") {
      for (int cycle = 0; cycle < 2; ++cycle) {
        std::ofstream output("/data/buzin-video-remux.mp4",std::ios::binary);
        H264Fmp4Muxer mux(width,height,config,[&](const uint8_t* bytes, size_t size) {
          output.write(reinterpret_cast<const char*>(bytes),size);
          if (!output) throw std::runtime_error("Could not write remuxed fixture");
        });
        for (const auto& frame : frames) {
          mux.append(frame.data, int64_t(frame.pts)*1000, int64_t(frame.pts)*1000, int64_t(frame.duration)*1000);
        }
        mux.finish(); mux.finish(); output.close();
        if (!output) throw std::runtime_error("Could not close remuxed fixture");
        std::cout << "{\"cycle\":" << cycle+1 << ",\"frames\":" << count
          << ",\"audioPackets\":" << audio.size() << ",\"released\":true}" << std::endl;
      }
      return 0;
    }
    MsseVideoPlayer player;
    for (int cycle = 0; cycle < 2; ++cycle) {
      player.start(width,height,config,argc == 3 ? argv[2] : "video/avc");
      const auto deadline = std::chrono::steady_clock::now()+std::chrono::seconds(20);
      for (const auto& frame : frames) {
        while (!player.append(frame.data,frame.pts,frame.duration,frame.keyframe)) {
          if (std::chrono::steady_clock::now() >= deadline) throw std::runtime_error("Video queue timed out");
          std::this_thread::sleep_for(std::chrono::milliseconds(10));
        }
      }
      player.end();
      double seconds = 0;
      while ((seconds = player.position()) < 7.8) {
        if (std::chrono::steady_clock::now() >= deadline) throw std::runtime_error("Native video clock did not advance");
        std::this_thread::sleep_for(std::chrono::milliseconds(20));
      }
      const auto presented = player.totalFrames();
      player.stop(); player.stop();
      std::cout << "{\"cycle\":" << cycle+1 << ",\"frames\":" << count
        << ",\"totalFrames\":" << presented << ",\"seconds\":" << seconds << ",\"released\":true}" << std::endl;
    }
    return 0;
  } catch (const std::exception& error) {std::cerr << error.what() << std::endl;}
    catch (const apmf::BaseError& error) {std::cerr << error.what() << std::endl;}
  return 1;
}
