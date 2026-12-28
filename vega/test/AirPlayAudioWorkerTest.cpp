#include "../kepler/turbo-modules/AirPlayAudioWorker.h"
#include "../kepler/turbo-modules/AirPlayAudioRoute.h"
#include <atomic>
#include <cassert>
#include <chrono>
#include <cmath>
#include <latch>
#include <limits>
#include <mutex>
#include <thread>

struct Trace {
  std::mutex mutex;
  int starts = 0, stops = 0, attempts = 0;
  double seconds = 0, gain = 0;
  std::vector<int64_t> pts;
  std::vector<std::vector<uint8_t>> configs, packets;
  std::atomic<bool> blocked{false};
  std::atomic<bool> releaseFails{false};
};
struct Sink : AudioSampleSink {
  std::shared_ptr<Trace> trace;
  const std::thread::id owner = std::this_thread::get_id();
  bool active = false;
  explicit Sink(std::shared_ptr<Trace> value) : trace(std::move(value)) {}
  void startAac(int rate, int channels, const std::vector<uint8_t>& config) override {
    assert(rate == 44100 && channels == 2);
    assert(config == std::vector<uint8_t>({0x12, 0x10}) || config == std::vector<uint8_t>({0x12, 0x14}) ||
      config == std::vector<uint8_t>({0xf8, 0xe8, 0x50, 0}) || config == std::vector<uint8_t>({0xf8, 0xe8, 0x40, 0}));
    std::lock_guard lock(trace->mutex); ++trace->starts; trace->configs.push_back(config);
    trace->seconds = 0; trace->gain = 1; active = true;
  }
  void startAlac() override {
    std::lock_guard lock(trace->mutex); ++trace->starts; trace->configs.push_back({2});
    trace->seconds = 0; trace->gain = 1; active = true;
  }
  bool append(const std::vector<uint8_t>& bytes, int64_t pts, int64_t duration) override {
    assert(active && !bytes.empty() && duration >= 7 && duration <= 24);
    std::lock_guard lock(trace->mutex); ++trace->attempts;
    if (trace->blocked) return false;
    trace->packets.push_back(bytes);
    trace->pts.push_back(pts); trace->seconds = (pts + duration) / 1000.0; return true;
  }
  double position() override {std::lock_guard lock(trace->mutex); return trace->seconds;}
  void setVolume(double value) override {
    assert(active && owner == std::this_thread::get_id());
    std::lock_guard lock(trace->mutex); trace->gain = value;
  }
  void stop() override {
    std::lock_guard lock(trace->mutex);
    if (active && trace->releaseFails) throw std::runtime_error("release failed");
    if (active) ++trace->stops; active = false;
  }
};
template<class Predicate> void waitFor(Predicate predicate) {
  const auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(3);
  while (!predicate()) {
    assert(std::chrono::steady_clock::now() < deadline);
    std::this_thread::sleep_for(std::chrono::milliseconds(2));
  }
}

void testRoutedPlayback() {
  using namespace std::chrono_literals;
  // FFmpeg anullsrc, 44.1 kHz stereo. One raw AAC-LC access unit without
  // ADTS headers and one 352-frame ALAC packet encoded from s16p.
  const std::vector<uint8_t> aac{0x21,0x10,0,0,0,0x1c};
  const std::vector<uint8_t> alac{0x20,0,0x10,0,0,2,0xc0,0,0,0x0f,8,1,0,0,0,0,0,0,
                               0,0x0f,8,1,0,0,0,0,0,0,0,0xff,0x80,0xaf,0xbf,0xe0,0x2b,0xfc};
  struct Mirror {
    const std::vector<uint8_t>& expected;
    bool configured = false;
    uint64_t last = 0;
    void audioFormat(int codec, int spf) {assert(codec == 4 && spf == 1024); configured = true;}
    void audioSample(const uint8_t* data, size_t size, int codec, uint64_t ntp) {
      assert(configured && codec == 4 && ntp > last);
      assert(std::vector<uint8_t>(data,data+size) == expected);
      last = ntp;
    }
    void disconnect() {assert(configured); configured = false;}
    void flush() {}
  } mirror{aac};
  auto trace = std::make_shared<Trace>();
  AirPlayAudioWorker worker([=] {return std::make_unique<Sink>(trace);});
  AirPlayAudioRoute route(worker, mirror);
  worker.start();
  const auto start = std::chrono::steady_clock::time_point{} + 1s;
  auto send = [&](uint32_t index) {
    route.sample(aac.data(),aac.size(),4,1000000000ULL+index*23219954ULL,index*1024,start+index*23ms);
  };
  route.format(4,1024,false,false,start);
  send(0); send(1);
  assert(!route.musicActive(start+199ms) && !worker.state().accepted);
  assert(route.musicActive(start+200ms));
  waitFor([&] {return worker.state().accepted == 2;});

  // While the music sink is backpressured, race an RTP burst against the
  // mirror starting. Neither in-flight nor queued packets may resume on music.
  trace->blocked = true;
  send(10);
  waitFor([&] {std::lock_guard lock(trace->mutex); return trace->attempts > 2;});
  std::latch race(2);
  std::thread receiver([&] {
    race.arrive_and_wait();
    for (uint32_t i = 11; i < 40; ++i) send(i);
  });
  race.arrive_and_wait();
  route.mirrorRunning(true);
  receiver.join();
  send(40);
  waitFor([&] {return worker.state().flushes == 1;});
  trace->blocked = false;
  assert(worker.state().released && worker.state().accepted == 2);
  assert(mirror.last == 1000000000ULL+40*23219954ULL);

  route.mirrorRunning(false);
  send(41);
  route.metadata();
  worker.volume(-18);
  waitFor([&] {return worker.state().volumeDb == -18;});
  assert(!mirror.configured && !route.musicActive(start+1s) && worker.state().released);
  // A new music source starts a fresh clock, including RTP rollover. Late
  // AAC packets cannot enter the ALAC decoder or restart it after teardown.
  route.format(2,352,false,true,start+1s);
  send(44);
  for (uint32_t i = 0; i < 3; ++i)
    route.sample(alac.data(),alac.size(),2,0,0xffffff00U+i*352,start+2s);
  waitFor([&] {return worker.state().accepted == 5;});
  route.endAudio();
  waitFor([&] {return worker.state().flushes == 2;});
  // Wait for the worker to process a later command before stopping it. A
  // shutdown that discarded late packets would mask a routing regression.
  route.sample(alac.data(),alac.size(),2,0,1000,start+3s);
  worker.volume(-12);
  waitFor([&] {return worker.state().volumeDb == -12;});
  assert(!route.musicActive(start+3s) && worker.state().released);
  worker.stop();
  assert(worker.healthy() && trace->starts == 2 && trace->stops == 2);
  assert(trace->configs == std::vector<std::vector<uint8_t>>({{0x12,0x10},{2}}));
  assert(trace->packets == std::vector<std::vector<uint8_t>>({aac,aac,alac,alac,alac}));
  assert(trace->pts == std::vector<int64_t>({0,23,0,7,15}));
}

void testPlaybackGain() {
  auto trace = std::make_shared<Trace>();
  AirPlayAudioWorker worker([=] {return std::make_unique<Sink>(trace);});
  const uint8_t aac[] = {0x21,0x10,0,0,0,0x1c};
  auto send = [&](uint32_t index) {worker.sample(aac,sizeof(aac),4,0,index*1024);};
  auto expectGain = [&](double expected) {
    waitFor([&] {std::lock_guard lock(trace->mutex); return std::abs(trace->gain - expected) < 1e-9;});
  };
  worker.setPlaybackGain(0.25);
  assert(worker.state().phase == "stopped" && worker.state().playbackGain == 1);
  worker.start();
  worker.setPlaybackGain(0.5);
  worker.volume(-20);
  worker.format(4,1024);
  send(0);
  waitFor([&] {return worker.state().phase == "playing";});
  expectGain(0.05);
  assert(worker.state().volumeDb == -20 && worker.state().playbackGain == 0.5);
  for (double invalid : {-0.01, 1.01, std::numeric_limits<double>::quiet_NaN(), std::numeric_limits<double>::infinity()})
    worker.setPlaybackGain(invalid);
  assert(worker.healthy() && worker.state().playbackGain == 0.5);

  // Either control can independently mute the same active sink without
  // waiting for another packet or changing the other control's value.
  worker.volume(-144); expectGain(0);
  worker.setPlaybackGain(0.75);
  assert(worker.state().volumeDb == -144 && worker.state().playbackGain == 0.75);
  worker.volume(-20); expectGain(0.075);
  worker.setPlaybackGain(0); expectGain(0);
  worker.volume(0);
  waitFor([&] {return worker.state().volumeDb == 0;});
  assert(worker.state().playbackGain == 0);
  worker.setPlaybackGain(1); expectGain(1);

  // The next append cannot complete yet. Repeated adjustments must reach
  // the sink without filling, flushing or reordering the audio queue.
  trace->blocked = true;
  send(1);
  waitFor([&] {std::lock_guard lock(trace->mutex); return trace->attempts >= 2;});
  std::latch begin(2);
  std::thread controls([&] {
    begin.arrive_and_wait();
    for (int i = 0; i < 1024; ++i) worker.setPlaybackGain((i % 101) / 100.0);
    worker.setPlaybackGain(0.25);
  });
  begin.arrive_and_wait();
  for (uint32_t index = 2; index < 10; ++index) send(index);
  controls.join();
  expectGain(0.25);
  assert(worker.healthy() && worker.state().queuedBytes == 8 * sizeof(aac));
  trace->blocked = false;
  waitFor([&] {return worker.state().accepted == 10;});
  assert(worker.state().dropped == 0 && worker.state().flushes == 0);
  {std::lock_guard lock(trace->mutex);
    assert(trace->starts == 1 && trace->stops == 0);
    for (int i = 0; i < 10; ++i) assert(trace->pts.at(i) == i*1024*1000/44100);
  }
  worker.volume(-20);
  worker.flush(); send(0);
  waitFor([&] {return worker.state().accepted == 11;});
  expectGain(0.025);
  worker.format(4,960); send(0);
  waitFor([&] {return worker.state().accepted == 12;});
  expectGain(0.025);
  assert(worker.state().flushes == 1 && worker.state().playbackGain == 0.25);
  worker.stop();
  assert(worker.state().playbackGain == 1 && worker.state().released);
  worker.setPlaybackGain(0);
  assert(worker.state().playbackGain == 1);
  worker.start(); worker.format(4,1024); send(0);
  waitFor([&] {return worker.state().accepted == 1;});
  expectGain(1);
  assert(worker.state().playbackGain == 1 && worker.state().volumeDb == 0);
  worker.stop();
}

int main() {
  testPlaybackGain();
  testRoutedPlayback();
  const uint8_t data[] = {1,2,3};
  // Hold sink creation so SETUP and FLUSH are guaranteed to be queued together.
  // Keep the newest format, including invalid values that must fail validation.
  for (const auto& [codec, spf] : {std::pair{8,480}, std::pair{4,480}, std::pair{0,0}}) {
    std::latch ready(1);
    auto trace = std::make_shared<Trace>();
    AirPlayAudioWorker worker([&] {ready.wait(); return std::make_unique<Sink>(trace);});
    worker.start();
    worker.format(2,352);
    worker.format(codec,spf);
    worker.sample(data,3,codec,100,0);
    worker.volume(-144);
    worker.flush(); worker.flush();
    assert(worker.state().queuedBytes == 0);
    worker.sample(data,3,codec,200,480);
    ready.count_down();
    waitFor([&] {return !worker.healthy() || worker.state().accepted == 1;});
    worker.stop();
    const auto state = worker.state();
    if (codec == 8) {
      assert(state.error.empty() && state.accepted == 1 && state.flushes == 1);
      assert(trace->gain == 0 && trace->pts == std::vector<int64_t>{0});
      assert(trace->configs == std::vector<std::vector<uint8_t>>({{0xf8,0xe8,0x50,0}}));
      worker.start(); worker.flush(); worker.sample(data,3,codec,300,960);
      waitFor([&] {return !worker.healthy();});
      assert(worker.state().error == "audioBeforeFormat");
      worker.stop();
    } else {
      assert(state.error == "unsupportedAudioFormat" && !state.accepted && !trace->starts);
    }
  }
  auto trace = std::make_shared<Trace>();
  AirPlayAudioWorker worker([=] {return std::make_unique<Sink>(trace);});
  worker.start(); worker.format(4,1024); worker.volume(-18);
  worker.sample(data,3,4,1000000000000ULL,0xfffffe00);
  worker.sample(data,3,4,1000023219954ULL,0x200);
  waitFor([&] {return worker.state().accepted == 2;});
  {std::lock_guard lock(trace->mutex);
    assert(trace->pts == std::vector<int64_t>({0,23}));
    assert(std::abs(trace->gain - std::pow(10., -18./20.)) < 0.0001);
  }
  // A backward packet is not allowed to rewind the active native timeline.
  worker.sample(data,3,4,999000000000ULL,0x100);
  waitFor([&] {return worker.state().dropped == 1;});
  trace->blocked = true;
  worker.sample(data,3,4,1000046439909ULL,0x600);
  waitFor([&] {std::lock_guard lock(trace->mutex); return trace->attempts > 3;});
  worker.flush();
  waitFor([&] {return worker.state().flushes == 1;});
  trace->blocked = false;
  worker.sample(data,3,4,2000000000000ULL,100);
  waitFor([&] {return worker.state().accepted == 3;});
  worker.stop(); worker.stop();
  assert(worker.state().released && worker.state().phase == "stopped");
  {std::lock_guard lock(trace->mutex); assert(trace->starts == 2 && trace->stops == 2 && trace->pts.back() == 0);}
  worker.start(); worker.format(2,4096);
  waitFor([&] {return !worker.healthy();});
  assert(worker.state().error == "unsupportedAudioFormat"); worker.stop();
  // The negotiated frame size selects the real AAC configuration and RTP clock.
  for (const auto [codec, spf] : {std::pair{4,960}, std::pair{8,480}, std::pair{8,512}, std::pair{2,352}}) {
    worker.start(); worker.format(codec,spf);
    size_t before;
    {std::lock_guard lock(trace->mutex); before = trace->pts.size();}
    for (int i = 0; i < 3; ++i)
      worker.sample(data,3,codec,0,static_cast<uint32_t>(0xffffff00ULL+i*spf));
    waitFor([&] {return worker.state().accepted == 3;});
    {std::lock_guard lock(trace->mutex);
      const std::vector<int64_t> expected = spf == 960 ? std::vector<int64_t>{0,21,43}
        : spf == 480 ? std::vector<int64_t>{0,10,21} : spf == 512 ? std::vector<int64_t>{0,11,23}
        : std::vector<int64_t>{0,7,15};
      assert(std::vector<int64_t>(trace->pts.begin()+before, trace->pts.end()) == expected);
      const std::vector<uint8_t> config = spf == 960 ? std::vector<uint8_t>{0x12,0x14}
        : spf == 480 ? std::vector<uint8_t>{0xf8,0xe8,0x50,0} : spf == 512 ? std::vector<uint8_t>{0xf8,0xe8,0x40,0}
        : std::vector<uint8_t>{2};
      assert(trace->configs.back() == config);
    }
    worker.stop(); assert(worker.state().released);
  }
  // A new codec releases the previous sink, retains mute and starts a fresh epoch.
  worker.start(); worker.format(4,1024); worker.volume(-144);
  worker.sample(data,3,4,1,0);
  waitFor([&] {return worker.state().accepted == 1;});
  worker.format(8,480); worker.sample(data,3,8,2000000000000ULL,100);
  waitFor([&] {return worker.state().accepted == 2;});
  {std::lock_guard lock(trace->mutex); assert(trace->gain == 0 && trace->pts.back() == 0);}
  worker.flush(); waitFor([&] {return worker.state().flushes == 1;});
  worker.sample(data,3,8,3000000000000ULL,1000);
  waitFor([&] {return worker.state().accepted == 3;});
  worker.format(2,352); worker.sample(data,3,2,4000000000000ULL,2000);
  waitFor([&] {return worker.state().accepted == 4;});
  {std::lock_guard lock(trace->mutex); assert(trace->gain == 0 && trace->pts.back() == 0 && trace->configs.back() == std::vector<uint8_t>{2});}
  worker.flush(); waitFor([&] {return worker.state().flushes == 2;});
  worker.sample(data,3,2,5000000000000ULL,3000);
  waitFor([&] {return worker.state().accepted == 5;});
  worker.stop(); assert(worker.state().released);
  // A packet from another codec must never enter the configured decoder.
  worker.start(); worker.format(8,512); worker.sample(data,3,4,1,0);
  waitFor([&] {return !worker.healthy();});
  assert(worker.state().accepted == 0); worker.stop();
  worker.start(); worker.format(8,960);
  waitFor([&] {return !worker.healthy();});
  assert(worker.state().error == "unsupportedAudioFormat"); worker.stop();
  // Missing NTP observations use an unwrapped RTP sample clock.
  worker.start(); worker.format(4,1024);
  worker.sample(data,3,4,0,0xfffffe00); worker.sample(data,3,4,0,0x200);
  waitFor([&] {return worker.state().accepted == 2;});
  worker.volume(-144);
  waitFor([&] {std::lock_guard lock(trace->mutex); return trace->gain == 0;});
  worker.stop();
  worker.start(); worker.format(4,1024); worker.sample(nullptr,0,4,0,0);
  assert(!worker.healthy()); worker.stop();
  worker.start(); worker.format(4,1024); worker.volume(1);
  assert(!worker.healthy()); worker.stop();
  // Mute received before a format change survives queue invalidation.
  worker.start(); worker.volume(-144); worker.format(4,1024);
  worker.sample(data,3,4,1,0);
  waitFor([&] {return worker.state().accepted == 1;});
  {std::lock_guard lock(trace->mutex); assert(trace->gain == 0);}
  worker.stop();
  // Backpressure cannot grow the queue indefinitely or hang shutdown.
  worker.start(); worker.format(4,1024); trace->blocked = true;
  worker.sample(data,3,4,1,0);
  waitFor([&] {return worker.state().phase == "preparing";});
  for (int i=0; i<300; ++i) worker.sample(data,3,4,1ULL+i*23219954ULL,i*1024);
  assert(worker.state().error == "queueOverflow"); worker.stop();
  trace->blocked = false;
  worker.start(); worker.format(4,1024); worker.sample(data,3,4,1,0);
  waitFor([&] {return worker.state().accepted == 1;});
  trace->releaseFails = true; worker.stop();
  assert(!worker.state().released && worker.state().error == "nativeReleaseFailure");
  bool refused = false;
  try {worker.start();} catch (const std::runtime_error&) {refused = true;}
  assert(refused);
}
