#include "../kepler/turbo-modules/AirPlayVideoCallbacks.h"
#include "../kepler/turbo-modules/AirPlayAudioFormat.h"
#include "vega_mirror_config.h"
#include <atomic>
#include <cassert>
#include <chrono>
#include <condition_variable>
#include <limits>
#include <mutex>
#include <thread>
#include <utility>

namespace {
const std::vector<uint8_t> config{0,0,0,1,0x67,0x42,0xc0,0x0c,0xda,0x05,0x06,0x7e,0x7c,0x04,0x40,0,0,3,0,0x40,0,0,7,0x83,0xc5,0x0a,0xa8,0,0,0,1,0x68,0xce,0x0f,0xc8};
const std::vector<uint8_t> idr{0,0,0,1,0x65,0x88,0x84}, delta{0,0,1,0x41,0x9a,0x20};
std::vector<uint8_t> initial() {auto bytes = config; bytes.insert(bytes.end(),idr.begin(),idr.end()); return bytes;}
template<class Function> void await(Function ready) {
  const auto deadline = std::chrono::steady_clock::now()+std::chrono::seconds(5);
  while (!ready()) {assert(std::chrono::steady_clock::now() < deadline); std::this_thread::sleep_for(std::chrono::milliseconds(1));}
}
struct Trace {
  std::mutex mutex;
  std::condition_variable changed;
  LocalVideoStreamState state;
  bool holdStart = false, holdAppend = false, enteredStart = false, enteredAppend = false, cancelled = false, failRelease = false;
  unsigned starts = 0, stops = 0;
  int audioSamples = 0;
  bool hevc = false;
  std::vector<uint8_t> parameters;
  std::thread::id owner;
  struct Sample {std::vector<uint8_t> bytes; int64_t pts, duration;};
  std::vector<Sample> samples, audio;
};
class Sink final : public VideoSampleSink {
  std::shared_ptr<Trace> trace;
  void owner() {assert(trace->owner == std::this_thread::get_id());}
public:
  explicit Sink(std::shared_ptr<Trace> value) : trace(std::move(value)) {trace->owner = std::this_thread::get_id();}
  std::string start(int width, int height, const std::vector<uint8_t>& parameters, int audioSamples, bool hevc) override {
    owner(); assert(width >= 16 && height >= 16 && !parameters.empty());
    std::unique_lock lock(trace->mutex);
    trace->state = {}; trace->state.released = false; trace->state.connected = true;
    trace->audioSamples = audioSamples;
    trace->hevc = hevc;
    trace->parameters = parameters;
    ++trace->starts; trace->cancelled = false; trace->enteredStart = true; trace->changed.notify_all();
    trace->changed.wait(lock,[&] {return !trace->holdStart || trace->cancelled;});
    if (trace->cancelled) throw std::runtime_error("Cancelled mock start");
    return "http://127.0.0.1:1234/"+std::to_string(trace->starts)+".mp4";
  }
  void appendAudio(const std::vector<uint8_t>& bytes, int64_t pts) override {
    owner();
    std::lock_guard lock(trace->mutex);
    assert(airPlayAudioCodec(trace->audioSamples) != 0);
    trace->audio.push_back({bytes,pts,trace->audioSamples});
  }
  void append(const std::vector<uint8_t>& bytes, int64_t pts, int64_t dts, int64_t duration) override {
    owner(); assert(dts == pts && duration > 0 && duration <= 1000000);
    std::unique_lock lock(trace->mutex); trace->enteredAppend = true; trace->changed.notify_all();
    trace->changed.wait(lock,[&] {return !trace->holdAppend || trace->cancelled;});
    if (trace->cancelled) throw std::runtime_error("Cancelled mock write");
    trace->samples.push_back({bytes,pts,duration});
  }
  void finish() override {owner(); std::lock_guard lock(trace->mutex); trace->state.complete = true;}
  void waitFinished(std::chrono::milliseconds) override {owner();}
  void cancel() noexcept override {std::lock_guard lock(trace->mutex); trace->cancelled = true; trace->changed.notify_all();}
  void stop() noexcept override {
    owner(); std::lock_guard lock(trace->mutex); ++trace->stops;
    trace->state.released = !trace->failRelease; trace->state.queuedBytes = 0;
  }
  LocalVideoStreamState state() const override {std::lock_guard lock(trace->mutex); return trace->state;}
};
struct Test {
  std::shared_ptr<Trace> trace = std::make_shared<Trace>();
  int64_t arrivalNs = 10000000000;
  AirPlayVideoWorker worker{[this] {return std::make_unique<Sink>(trace);}, [this] {return arrivalNs;}};
  explicit Test(bool reconnects = false, int cushionMs = 0, int percentile = 0, bool hevc = false) {
    worker.start(reconnects,30,cushionMs,percentile,hevc);
    worker.format(320,180);
  }
  template<class Function> auto inspect(Function function) {std::lock_guard lock(trace->mutex); return function(*trace);}
  void submit(const std::vector<uint8_t>& bytes, uint64_t pts = 1000000000, bool hevc = false) {
    video_decode_struct frame{}; frame.data = const_cast<uint8_t*>(bytes.data()); frame.data_len = bytes.size(); frame.ntp_time_local = pts;
    frame.is_h265 = hevc;
    forwardAirPlayVideo(worker,&frame);
  }
  void submitAudio(std::vector<uint8_t> bytes, uint64_t pts, int codec = 4) {
    audio_decode_struct frame{};
    frame.data = bytes.data();
    frame.data_len = bytes.size();
    frame.ct = codec;
    frame.ntp_time_local = pts;
    forwardAirPlayMirrorAudio(worker,&frame);
  }
  AirPlayVideoCommand play() {
    AirPlayVideoCommand command;
    await([&] {return worker.poll(command) && command.kind == AirPlayVideoCommand::Kind::Play;});
    return command;
  }
};
}
int main() {
  {
    // Lengths are big endian. A large SPS must not shift the following PPS.
    std::vector<uint8_t> entry(117);
    for (int i = 0; i < 3; ++i) {
      const uint8_t kind = 32+i;
      const uint8_t high = i == 1;
      entry.insert(entry.end(), {static_cast<uint8_t>(0x80 | kind),0,1,high,3,
                                 static_cast<uint8_t>(kind << 1),1,0x80});
      if (high) entry.insert(entry.end(),256,0x81);
    }
    const uint8_t* parameters[3]{};
    size_t lengths[3]{};
    for (size_t n = 0; n < entry.size(); ++n)
      assert(!vega_hevc_parameters(entry.data(), n, parameters, lengths));
    assert(vega_hevc_parameters(entry.data(), entry.size(), parameters, lengths));
    assert(lengths[0] == 3 && lengths[1] == 259 && lengths[2] == 3 && parameters[2][0] == 0x44);
    for (const auto index : {117,119,120,121,122,123}) {
      auto invalid = entry;
      invalid[index] = 0;
      if (index == 120) invalid[index] = 0xff;
      assert(!vega_hevc_parameters(invalid.data(), invalid.size(), parameters, lengths));
    }
  }
  {
    Test test(true,0,0,true);
    const std::vector<uint8_t> sets{0,0,0,1,0x40,1,0x80,0,0,0,1,0x42,1,0x81,0,0,0,1,0x44,1,0x82};
    const std::vector<uint8_t> key{0,0,1,0x26,1,0x83}, predicted{0,0,1,0x02,1,0x80};
    test.submit({sets.begin()+7,sets.end()},1000000000,true);
    test.submit(key,1010000000,true);
    await([&] {return test.worker.state().dropped == 1;});
    test.submit({sets.begin(),sets.begin()+7},1020000000,true);
    test.submit(predicted,1030000000,true);
    await([&] {return test.worker.state().dropped == 2;});
    test.submit(key,1040000000,true);
    auto first = test.play();
    test.submit(predicted,1080000000,true);
    await([&] {return test.worker.state().accepted == 2;});
    test.inspect([&](Trace& trace) {
      assert(trace.starts == 1 && trace.hevc && trace.parameters == sets);
      assert(trace.samples[0].bytes == key && trace.samples[1].pts == 40000);
    });
    // A normal flush retains the negotiated codec and configuration.
    test.worker.flush();
    test.submit({0,0,1,0x2a,1,0x84},1100000000,true);
    auto resumed = test.play();
    assert(resumed.generation > first.generation);
    // A reconnect must negotiate parameter sets again, and may select AVC.
    test.worker.disconnect();
    test.worker.format(320,180);
    test.submit(key,2000000000,true);
    await([&] {return test.worker.state().dropped == 3;});
    test.submit(initial(),2030000000);
    assert(test.play().generation > resumed.generation);
    test.inspect([](Trace& trace) {assert(trace.starts == 3 && !trace.hevc && trace.parameters == config);});
  }
  {
    Test test(false,0,0,true);
    test.submit({0,0,0,1,0x40,0,0x80},1000000000,true);
    await([&] {return !test.worker.healthy() && test.worker.state().released;});
  }
  {
    Test test(false,80,95);
    constexpr uint64_t start = 1000000000;
    test.worker.audioFormat(4,1024);
    test.submit(initial(),start);
    test.submitAudio({0x21},start);
    test.submitAudio({0x22},start+23219954);
    const auto first = test.play();
    assert(test.worker.state().audioAccepted == 2);
    test.inspect([](const Trace& trace) {
      assert(trace.samples.size() == 1 && trace.samples[0].pts == 0);
      assert(trace.audio.size() == 2 && trace.audio[1].pts == 23220);
    });

    // A delayed picture can have a timestamp less than one nominal frame after the IDR.
    test.submit(delta,start+20000000);
    await([&] {return test.worker.state().accepted == 2;});
    test.submit(delta,start+10000000);
    await([&] {return test.worker.state().dropped == 1;});
    test.submit(delta,start+83000000);
    test.worker.end();
    await([&] {return test.worker.state().phase == "ended";});
    assert(test.worker.state().generation == first.generation && test.worker.healthy());
    test.inspect([](const Trace& trace) {
      assert(trace.samples.size() == 3 && trace.samples[1].pts == 20000 && trace.samples[2].pts == 83000);
    });
  }
  struct BufferScenario {int percentile, delayMs, targetMs, packetsBeforePlay;};
  for (const auto scenario : {BufferScenario{0,95,25,2}, BufferScenario{99,95,118,6}, BufferScenario{99,450,200,9}}) {
    const auto percentile = scenario.percentile;
    const int videoCushion = percentile ? 80 : 25;
    Test test(false, videoCushion, percentile);
    const auto mediaStart = uint64_t{1000000000};
    const auto arrivalStart = test.arrivalNs;
    const auto packetNs = uint64_t{1000000000} * 1024 / 44100;
    test.worker.audioFormat(4,1024);
    test.submit(initial(),mediaStart);
    test.submit(delta,mediaStart+90000000);
    test.submitAudio({0x21},mediaStart);
    await([&] {return test.worker.state().audioAccepted == 1;});
    AirPlayVideoCommand command;
    assert(!test.worker.poll(command));
    assert(test.worker.state().audioStartupTargetMs == (percentile ? 28 : 25));

    // A duplicate packet must not skew the startup estimate.
    test.arrivalNs = arrivalStart + 30000000;
    test.submitAudio({0xaa},mediaStart);
    await([&] {return test.worker.state().audioDropped == 1;});
    assert(test.worker.state().audioStartupTargetMs == (percentile ? 28 : 25));

    // Delay arrival without changing the media timestamp.
    const auto delayNs = int64_t(scenario.delayMs) * 1000000;
    test.arrivalNs = arrivalStart + packetNs + delayNs;
    test.submitAudio({0x22},mediaStart+packetNs);
    await([&] {return test.worker.state().audioAccepted == 2;});
    assert(test.worker.state().audioStartupTargetMs == scenario.targetMs);
    if (percentile) {
      assert(!test.worker.poll(command));
      for (int packet = 2; packet < scenario.packetsBeforePlay; ++packet) {
        test.arrivalNs = arrivalStart + packet * packetNs + delayNs;
        test.submitAudio({0x22},mediaStart+packet*packetNs);
        await([&] {return test.worker.state().audioAccepted == static_cast<unsigned>(packet + 1);});
        if (packet + 1 < scenario.packetsBeforePlay) assert(!test.worker.poll(command));
      }
    }
    const auto first = test.play();
    test.inspect([](Trace& trace) {assert(trace.audio[1].pts == 23220);});
    test.worker.flush();
    assert(test.worker.state().audioStartupTargetMs == 0);
    assert(test.worker.poll(command) && command.kind == AirPlayVideoCommand::Kind::Stop);
    test.submit(idr,mediaStart+1000000000);
    test.submit(delta,mediaStart+1090000000);
    const auto previous = test.worker.state().audioAccepted;
    test.arrivalNs = arrivalStart + 1000000000;
    test.submitAudio({0x23},mediaStart+1000000000);
    await([&] {return test.worker.state().audioAccepted == previous + 1;});
    assert(test.worker.state().audioStartupTargetMs == (percentile ? 28 : 25));
    test.arrivalNs += packetNs;
    test.submitAudio({0x24},mediaStart+1000000000+packetNs);
    assert(test.play().generation > first.generation);
  }
  {
    Test test(true);
    test.worker.audioFormat(4,1024);
    test.submitAudio({0x21},1000000000);
    test.submit(initial());
    test.submit(delta,1066667000);
    const auto first = test.play();
    await([&] {return test.worker.state().accepted == 1;});
    test.inspect([](Trace& trace) {trace.state.error = "clientClosed";});
    await([&] {
      const auto state = test.worker.state();
      return state.phase == "awaitingSender" && state.released;
    });
    assert(test.worker.healthy());
    AirPlayVideoCommand stop;
    assert(test.worker.poll(stop) && stop.kind == AirPlayVideoCommand::Kind::Stop);
    test.submit(initial(),1100000000);
    assert(test.worker.state().queuedBytes == 0);
    test.worker.disconnect();
    test.worker.format(640,360);
    test.submit(idr,2000000000);
    await([&] {return test.worker.state().dropped == 1;});
    test.submit(initial(),2030000000);
    const auto second = test.play();
    assert(second.generation > first.generation && second.url != first.url);
    await([&] {return test.worker.state().accepted == 2;});
    test.inspect([](Trace& trace) {
      assert(trace.audioSamples == 0);
      assert(trace.samples.back().pts == 0);
    });
    test.worker.disconnect();
    await([&] {
      const auto state = test.worker.state();
      return state.phase == "waiting" && state.released;
    });
    assert(test.worker.state().error.empty());
  }
  for (const bool audioFirst : {true,false}) {
    Test test;
    const auto base = uint64_t{1000000000};
    const auto audioStart = base+(audioFirst ? 0 : 80000000);
    const auto videoStart = base+(audioFirst ? 80000000 : 0);
    test.worker.audioFormat(4,1024);
    if (audioFirst) {
      test.submitAudio({0x21},audioStart);
      test.submitAudio({0x22},audioStart+23219954);
    }
    test.submit(initial(),videoStart);
    test.submit(delta,videoStart+20000000);
    test.submit(delta,videoStart+60000000);
    if (!audioFirst) test.submitAudio({0x21},audioStart);
    const auto first = test.play();
    await([&] {return test.worker.state().accepted == 2;});
    test.inspect([&](Trace& trace) {
      assert(trace.audioSamples == 1024);
      assert(trace.samples[0].pts == (audioFirst ? 80000 : 0));
      assert(trace.samples[0].duration == 20000 && trace.samples[1].duration == 40000);
      assert(trace.audio[0].pts == (audioFirst ? 0 : 80000));
      assert(trace.audio[0].bytes == std::vector<uint8_t>{0x21});
    });
    test.submitAudio({0xaa},audioStart);
    await([&] {return test.worker.state().audioDropped == 1;});
    test.worker.flush();
    test.submitAudio({0x23},base+200000000);
    test.submit(idr,base+240000000);
    test.submit(delta,base+260000000);
    const auto second = test.play();
    assert(second.generation > first.generation && second.url != first.url);
    test.worker.end();
    await([&] {return test.worker.state().phase == "ended";});
    test.inspect([&](Trace& trace) {
      assert(trace.samples.size() == 4);
      assert(trace.samples[2].pts == 40000 && trace.samples[3].pts == 60000);
      assert(trace.audio.back().pts == 0 && trace.audio.back().bytes == std::vector<uint8_t>{0x23});
    });
    assert(test.worker.state().queuedBytes == 0);
  }
  for (const auto [codec, samples] : {std::pair{8,1024}, {4,352}, {4,0}, {2,128}, {0,512}}) {
    Test test;
    test.worker.audioFormat(codec,samples);
    test.submitAudio({0x21},1000000000,codec);
    test.submit(initial());
    test.play();
    test.inspect([](Trace& trace) {assert(trace.audioSamples == 0 && trace.audio.empty());});
  }
  for (const int samples : {352,480,512}) {
    Test test;
    const auto codec = airPlayAudioCodec(samples);
    test.worker.audioFormat(codec,samples);
    test.submit(initial());
    test.submit(delta,1066667000);
    test.submitAudio({0x21},1080000000,4);
    test.submitAudio({0x22},1080000000,codec);
    test.play();
    test.inspect([&](Trace& trace) {
      assert(trace.audioSamples == samples && trace.audio.size() == 1);
      assert(trace.audio[0].pts == 80000 && trace.audio[0].bytes == std::vector<uint8_t>{0x22});
    });
  }
  for (int samples : {352,480,512,960,1024}) {
    Test test;
    const auto codec = airPlayAudioCodec(samples);
    test.worker.audioFormat(codec,samples);
    test.submit(initial());
    test.submit(delta,1066667000);
    const auto first = test.play();
    await([&] {return test.worker.state().accepted == 2;});
    assert(test.worker.state().audioAccepted == 0 && test.worker.state().audioDropped == 0);
    test.inspect([&](const Trace& trace) {
      assert(trace.audioSamples == samples && !trace.audio.empty());
      for (size_t n = 0; n < trace.audio.size(); ++n) {
        assert(trace.audio[n].pts == (int64_t(n)*samples*1000000+22050)/44100);
        assert(!trace.audio[n].bytes.empty() && trace.audio[n].bytes.size() <= 36);
      }
    });
    // Real audio joins a running stream without another IDR or a clock reset.
    test.submitAudio({0x22},1400000000,codec);
    test.submit(delta,1400000000);
    test.worker.end();
    await([&] {return test.worker.state().phase == "ended";});
    const auto state = test.worker.state();
    assert(state.generation == first.generation && state.audioAccepted == 1 && state.audioDropped == 0);
    assert(state.queuedBytes == 0 && state.released);
    test.inspect([&](const Trace& trace) {
      assert(trace.starts == 1 && trace.samples.size() == 3 && trace.samples.back().pts == 400000);
      assert(trace.audio.back().bytes == std::vector<uint8_t>{0x22} && trace.audio.back().pts == 400000);
      assert(trace.audio.size() == 1 + 17640u / samples);
    });
  }
  {
    Test test(true,80,95);
    test.worker.audioFormat(4,1024);
    test.submit(initial());
    test.play();
    assert(test.worker.state().audioStartupTargetMs == 0);
    test.submitAudio({0x21},1000000000);
    await([&] {return test.worker.state().audioDropped == 1;});
    test.submitAudio({0x22},1500000000);
    await([&] {return test.worker.state().audioAccepted == 1;});
    test.worker.disconnect();
    test.worker.format(320,180);
    test.submit(initial(),2000000000);
    test.play();
    test.inspect([](const Trace& trace) {
      assert(trace.starts == 2 && trace.audioSamples == 0);
      assert(trace.audio.back().bytes == std::vector<uint8_t>{0x22});
    });
    test.worker.stop();
    assert(test.worker.state().queuedBytes == 0 && test.worker.state().released);
  }
  {
    Test test;
    test.worker.audioFormat(4,960);
    test.submit(initial());
    test.worker.end();
    test.play();
    await([&] {return test.worker.state().phase == "ended";});
    assert(test.worker.state().accepted == 1 && test.worker.state().audioAccepted == 0);
  }
  {
    Test test;
    test.worker.audioFormat(4,1024);
    test.submit(initial());
    for (uint64_t frame = 1; frame <= 30; ++frame)
      test.submit(delta,1000000000 + frame*33333333);
    test.play();
    await([&] {return test.worker.state().accepted >= 30;});
    // A jump in sender time must not allocate a minute of filler packets.
    test.submitAudio({0x21},61000000000);
    test.worker.end();
    await([&] {return test.worker.state().phase == "ended";});
    test.inspect([](const Trace& trace) {
      assert(trace.samples.size() == 31 && trace.audio.size() < 80);
      assert(trace.audio.back().pts == 60000000 && trace.audio.back().bytes == std::vector<uint8_t>{0x21});
    });
    assert(test.worker.state().queuedBytes == 0);
  }
  {
    Test test;
    test.worker.audioFormat(4,960);
    test.submitAudio({0x21},1000000000);
    await([&] {return test.worker.state().error == "mirrorTrackTimeout";});
    test.worker.stop();
    assert(test.worker.state().queuedBytes == 0 && test.worker.state().released);
  }
  {
    Test test;
    test.submit(delta); await([&] {return test.worker.state().dropped == 1;});
    test.submit(config); test.submit(delta); await([&] {return test.worker.state().dropped == 2;});
    test.submit(idr); const auto first = test.play();
    await([&] {return test.worker.state().accepted == 1;});
    auto bytes = delta; test.submit(bytes,1066667000); bytes.assign(bytes.size(),0xff);
    await([&] {return test.worker.state().accepted == 2;});
    test.inspect([&](Trace& trace) {assert(trace.samples[0].pts == 0 && trace.samples[0].duration == 33333);
      assert(trace.samples[1].bytes == delta && trace.samples[1].pts == 66667 && trace.samples[1].duration == 66667);});
    test.submit(delta,1066667000); test.submit(delta,999999999);
    await([&] {return test.worker.state().dropped == 4;});
    const auto generation = test.worker.state().generation;
    test.worker.format(320,180); assert(test.worker.state().generation == generation);
    test.worker.flush();
    AirPlayVideoCommand command; assert(test.worker.poll(command) && command.kind == AirPlayVideoCommand::Kind::Stop);
    test.submit(delta,2000000000); await([&] {return test.worker.state().dropped == 5;});
    // Flush preserves the negotiated parameter sets, but still requires IDR.
    test.submit(idr,2000000000); const auto second = test.play();
    assert(second.generation > first.generation && second.url != first.url);
    await([&] {return test.worker.state().accepted == 3;});
    test.inspect([&](Trace& trace) {assert(trace.samples.back().pts == 0);});
    test.worker.format(640,360); test.submit(idr,3000000000);
    await([&] {return test.worker.state().dropped == 6;});
    test.submit(initial(),3000000000); test.play();
    await([&] {return test.worker.state().accepted == 4;});
    auto replacement = initial(); replacement[7] ^= 1; test.submit(replacement,4000000000); const auto changed = test.play();
    assert(changed.url != second.url);
    await([&] {return test.worker.state().accepted == 5;});
    test.inspect([&](Trace& trace) {assert(trace.samples.back().pts == 0);});
    auto configOnly = config; configOnly[7] ^= 2;
    test.submit(configOnly,4500000000);
    await([&] {const auto state = test.worker.state(); return state.phase == "waiting" && state.released;});
    test.submit(idr,4500000000); test.play();
    await([&] {return test.worker.state().accepted == 6;});
    test.worker.end(); test.worker.end();
    await([&] {return test.worker.state().phase == "ended";});
    assert(test.worker.state().released && test.worker.state().output.complete);
    test.submit(idr); await([&] {return test.worker.state().dropped == 7;});
    test.worker.stop(); test.worker.stop(); assert(test.worker.healthy());
  }
  {
    Test test;
    test.inspect([](Trace& trace) {trace.holdStart = true;});
    test.submit(initial()); await([&] {return test.inspect([](Trace& trace) {return trace.enteredStart;});});
    test.worker.format(640,360); // Cancels the old startup, without publishing its URL.
    test.inspect([](Trace& trace) {trace.holdStart = false; trace.changed.notify_all();});
    test.submit(initial(),2000000000); const auto current = test.play();
    assert(current.generation == test.worker.state().generation && current.url.ends_with("2.mp4"));
    await([&] {return test.worker.state().accepted == 1;});
    assert(test.worker.healthy());
  }
  {
    Test test;
    test.inspect([](Trace& trace) {trace.holdAppend = true;});
    test.submit(initial()); await([&] {return test.inspect([](Trace& trace) {return trace.enteredAppend;});});
    const auto before = std::chrono::steady_clock::now(); test.worker.stop();
    assert(std::chrono::steady_clock::now()-before < std::chrono::seconds(1));
    assert(test.worker.state().released && test.worker.state().queuedBytes == 0 && test.worker.healthy());
    AirPlayVideoCommand command; assert(test.worker.poll(command) && command.kind == AirPlayVideoCommand::Kind::Stop);
  }
  for (bool byteLimit : {true,false}) {
    Test test;
    test.inspect([](Trace& trace) {trace.holdAppend = true;});
    test.submit(initial()); await([&] {return test.inspect([](Trace& trace) {return trace.enteredAppend;});});
    std::vector<uint8_t> bytes = byteLimit ? std::vector<uint8_t>(2*1024*1024,42) : delta;
    for (int i = 0; i < 260 && test.worker.healthy(); ++i) {
      test.submit(bytes,2000000000+uint64_t(i)*1000000);
      assert(test.worker.state().queuedBytes <= 8*1024*1024);
    }
    await([&] {return !test.worker.healthy() && test.worker.state().released;});
    assert(test.worker.state().error == "videoQueueOverflow");
    test.worker.stop(); assert(test.worker.state().queuedBytes == 0);
  }
  {
    Test test; test.submit(initial()); test.play();
    await([&] {return test.worker.state().accepted == 1;});
    test.inspect([](Trace& trace) {trace.state.error = "clientClosed";});
    await([&] {return test.worker.state().error == "clientClosed" && test.worker.state().released;});
  }
  {
    Test test; test.submit(initial()); test.play();
    test.inspect([](Trace& trace) {trace.failRelease = true;});
    test.worker.stop(); assert(!test.worker.state().released && !test.worker.healthy());
    bool refused = false; try {test.worker.start();} catch (...) {refused = true;} assert(refused);
  }
  for (int invalid = 0; invalid < 6; ++invalid) {
    Test test;
    if (invalid == 0) {const float width = std::numeric_limits<float>::quiet_NaN(), height = 180; forwardAirPlayVideoSize(test.worker,&width,&height);}
    if (invalid == 1) test.worker.sample(idr.data(),idr.size(),true,1000000000);
    if (invalid == 2) test.worker.sample(nullptr,1,false,1000000000);
    if (invalid == 3) test.submit({0,0,1,0xe5});
    if (invalid == 4) test.submit(std::vector<uint8_t>(2*1024*1024+1));
    if (invalid == 5) test.submit(initial(),0);
    await([&] {return !test.worker.healthy() && test.worker.state().released;});
  }
  {
    Test test; test.worker.end(); await([&] {return test.worker.state().phase == "ended";});
    assert(test.worker.state().released);
  }
}
