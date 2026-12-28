#include "../kepler/turbo-modules/AirPlayAudioRoute.h"
#include <cassert>
#include <chrono>
#include <cstdint>
#include <utility>
#include <vector>

namespace {
struct Packet {
  std::vector<uint8_t> bytes;
  uint64_t ntp;
  uint32_t rtp;
  bool operator==(const Packet&) const = default;
};
struct Music {
  int codec = 0, spf = 0, flushes = 0;
  std::vector<Packet> packets;
  void format(int value, int samples) {codec = value; spf = samples;}
  void sample(const uint8_t* data, size_t size, int value, uint64_t ntp, uint32_t rtp) {
    assert(codec && value == codec && data && size && size <= 2 * 1024 * 1024);
    packets.push_back({{data, data + size}, ntp, rtp});
  }
  void flush() {++flushes;}
};
struct Mirror {
  int codec = 0, spf = 0, flushes = 0, disconnects = 0;
  std::vector<Packet> packets;
  void audioFormat(int value, int samples) {codec = value; spf = samples;}
  void audioSample(const uint8_t* data, size_t size, int value, uint64_t ntp) {
    assert(codec && value == codec && data && size && size <= 65536);
    packets.push_back({{data, data + size}, ntp, 0});
  }
  void disconnect() {++disconnects; codec = spf = 0;}
  void flush() {++flushes;}
};
}

int main() {
  using namespace std::chrono_literals;
  const auto start = std::chrono::steady_clock::time_point{} + 1s;
  const uint8_t data[] = {1,2,3};
  // A format alone is not evidence of playback. Media can claim the receiver
  // immediately on metadata, even before its first compressed packet arrives.
  {
    Music music; Mirror mirror;
    AirPlayAudioRoute route(music, mirror);
    route.metadata();
    route.sample(data,3,2,100,7,start);
    assert(!route.musicActive(start) && music.packets.empty() && mirror.packets.empty());
    route.format(2,352,false,true,start);
    assert(!route.musicActive(start));
    route.metadata();
    assert(route.musicActive(start) && music.packets.empty());
    route.sample(data,3,2,0,0xfffffff0,start);
    assert(music.codec == 2 && music.spf == 352);
    assert((music.packets == std::vector<Packet>{{{1,2,3},0,0xfffffff0}}));
    route.flush();
    assert(music.flushes && !mirror.flushes);
    route.sample(data,3,2,0,336,start);
    assert(route.musicActive(start) && music.packets.size() == 2);
    route.endAudio();
    route.metadata();
    route.sample(data,3,2,100,7,start);
    assert(!route.musicActive(start) && music.packets.size() == 2 && mirror.packets.empty());
  }
  // Missing flags are ambiguous. UxPlay reuses packet memory on every callback.
  // The timer must work even if no more samples arrive after the guard period.
  {
    Music music; Mirror mirror;
    AirPlayAudioRoute route(music, mirror);
    route.format(4,1024,false,false,start);
    uint8_t packet[] = {4,5};
    route.sample(packet,2,4,500,0xfffffe00,start);
    packet[0] = 6;
    route.sample(packet,2,4,600,0x200,start+100ms);
    packet[0] = 9;
    assert(!route.musicActive(start+199ms) && music.packets.empty() && mirror.packets.empty());
    assert(route.musicActive(start+200ms));
    assert(music.codec == 4 && music.spf == 1024);
    assert((music.packets == std::vector<Packet>{{{4,5},500,0xfffffe00},{{6,5},600,0x200}}));
    assert(route.musicActive(start+1s) && music.packets.size() == 2);
  }
  // Metadata can arrive during the same guard. A format without packets or
  // metadata must not claim the screen simply because its timer expired.
  {
    Music music; Mirror mirror;
    AirPlayAudioRoute route(music, mirror);
    route.format(2,352,false,false,start);
    assert(!route.musicActive(start+200ms));
    route.format(2,352,false,false,start+1s);
    route.metadata();
    assert(!route.musicActive(start+1199ms));
    assert(route.musicActive(start+1200ms) && music.packets.empty());
  }
  // Bound both the packet count and the total bytes while the target is
  // unknown. A packet on the deadline itself drains the backlog first.
  for (const auto& [size, limit] : {std::pair<size_t,size_t>{1,40}, {65536,4}}) {
    Music music; Mirror mirror;
    AirPlayAudioRoute route(music, mirror);
    route.format(2,352,false,false,start);
    std::vector<uint8_t> packet(size, 7);
    for (size_t i = 0; i < limit+5; ++i)
      route.sample(packet.data(),size,2,100+i,static_cast<uint32_t>(352*i),start);
    assert(music.packets.empty() && mirror.packets.empty());
    route.sample(data,3,2,300,40000,start+200ms);
    assert(music.packets.size() == limit+1);
    for (size_t i = 0; i < limit; ++i)
      assert(music.packets[i].ntp == 100+i && music.packets[i].bytes == packet);
    assert(music.packets.back().ntp == 300 && music.packets.back().rtp == 40000);
  }
  // A type 110 SETUP can follow an ambiguous type 96. Never leak its audio
  // into the native music sink, even when the original timer expires.
  {
    Music music; Mirror mirror;
    AirPlayAudioRoute route(music, mirror);
    route.format(4,960,false,false,start);
    route.sample(data,3,4,100,1,start);
    assert(!route.musicActive(start+199ms));
    route.mirrorRunning(true);
    assert(mirror.codec == 4 && mirror.spf == 960);
    route.sample(data,3,4,200,2,start+201ms);
    assert(!route.musicActive(start+1s) && music.packets.empty());
    assert((mirror.packets == std::vector<Packet>{{{1,2,3},100,0},{{1,2,3},200,0}}));
    route.flush();
    assert(mirror.flushes && !mirror.disconnects);
    route.endAudio();
    assert(!mirror.disconnects);
    const auto received = mirror.packets.size();
    route.sample(data,3,4,300,3,start+2s);
    assert(mirror.packets.size() == received);
    // The mirror is still running. A subsequent audio SETUP cannot steal it.
    route.format(8,480,false,true,start+3s);
    route.metadata();
    route.sample(data,3,8,400,4,start+3s);
    assert(!route.musicActive(start+3s) && music.packets.empty());
    assert(mirror.codec == 8 && mirror.spf == 480 && mirror.packets.size() == received+1);
  }
  // Video can start first. Neither missing flags nor a bad packet can select
  // music until the previous sender's mirror has been released.
  {
    Music music; Mirror mirror;
    AirPlayAudioRoute route(music, mirror);
    route.mirrorRunning(true);
    route.format(4,1024,false,false,start);
    route.sample(data,3,8,100,1,start);
    route.sample(nullptr,3,4,100,1,start);
    route.sample(data,3,4,200,2,start);
    assert((mirror.packets == std::vector<Packet>{{{1,2,3},200,0}}));
    assert(!route.musicActive(start+1s) && music.packets.empty());
    route.reset();
    route.reset();
    assert(mirror.disconnects == 1);
    route.format(2,352,false,true,start+1s);
    route.sample(data,3,2,300,3,start+1s);
    assert(route.musicActive(start+1s) && music.packets.size() == 1);
  }
  // Explicit screen audio waits for video, even with a conflicting media flag.
  {
    Music music; Mirror mirror;
    AirPlayAudioRoute route(music, mirror);
    route.format(8,512,true,true,start);
    route.metadata();
    route.sample(data,3,8,100,1,start+1s);
    assert(!route.musicActive(start+1s) && music.packets.empty() && mirror.packets.empty());
    route.mirrorRunning(true);
    route.sample(data,3,8,200,2,start+2s);
    assert((mirror.packets == std::vector<Packet>{{{1,2,3},200,0}}));
    route.mirrorRunning(false);
    assert(mirror.disconnects == 1);
    route.metadata();
    route.sample(data,3,8,300,3,start+3s);
    route.mirrorRunning(true);
    route.sample(data,3,8,400,4,start+4s);
    assert(!route.musicActive(start+4s) && music.packets.empty() && mirror.packets.size() == 1);
  }
  // Live music yields to mirroring. Returning to music requires a fresh format.
  {
    Music music; Mirror mirror;
    AirPlayAudioRoute route(music, mirror);
    route.format(2,352,false,true,start);
    route.sample(data,3,2,100,1,start);
    assert(route.musicActive(start) && music.packets.size() == 1);
    const int flushes = music.flushes;
    route.mirrorRunning(true);
    assert(!route.musicActive(start) && music.flushes > flushes);
    route.sample(data,3,2,200,2,start);
    assert(music.packets.size() == 1 && mirror.packets.size() == 1);
    route.mirrorRunning(false);
    route.sample(data,3,2,300,3,start+1s);
    assert(!route.musicActive(start+1s) && music.packets.size() == 1);
    route.format(4,1024,false,true,start+1s);
    route.sample(data,3,4,400,4,start+1s);
    assert(route.musicActive(start+1s) && music.packets.size() == 2 && mirror.packets.size() == 1);
    route.reset();
    route.sample(data,3,4,500,5,start+2s);
    assert(!route.musicActive(start+2s) && music.packets.size() == 2);
  }
  // A stale pending sample must not survive a seek, teardown or sender handoff.
  using Route = AirPlayAudioRoute<Music, Mirror>;
  for (auto action : {&Route::flush, &Route::endAudio, &Route::reset}) {
    Music music; Mirror mirror;
    AirPlayAudioRoute route(music, mirror);
    route.format(4,1024,false,false,start);
    route.sample(data,3,4,100,1,start);
    (route.*action)();
    assert(!route.musicActive(start+1s) && music.packets.empty() && mirror.packets.empty());
  }
  // Invalid negotiation or packets must never poison the worker queues.
  for (const auto& [codec, spf] : {std::pair{0,0}, std::pair{4,480}, std::pair{2,4096}, std::pair{8,960}}) {
    Music music; Mirror mirror;
    AirPlayAudioRoute route(music, mirror);
    route.format(codec,spf,false,true,start);
    route.metadata();
    route.sample(data,3,codec,100,1,start);
    assert(!route.musicActive(start) && !music.codec && music.packets.empty() && mirror.packets.empty());
  }
  {
    Music music; Mirror mirror;
    AirPlayAudioRoute route(music, mirror);
    route.format(4,1024,false,true,start);
    const std::vector<uint8_t> oversized(2 * 1024 * 1024 + 1);
    route.sample(nullptr,3,4,100,1,start);
    route.sample(data,0,4,100,1,start);
    route.sample(oversized.data(),oversized.size(),4,100,1,start);
    route.sample(data,3,2,100,1,start);
    assert(!route.musicActive(start) && music.packets.empty());
    route.sample(data,3,4,200,2,start);
    assert(route.musicActive(start) && music.packets.size() == 1);
    route.format(8,1024,false,true,start);
    route.sample(data,3,4,300,3,start);
    assert(!route.musicActive(start) && music.packets.size() == 1);
  }
}
