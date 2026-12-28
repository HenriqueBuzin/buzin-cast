#include "../kepler/turbo-modules/Fmp4VideoOutput.h"
#include "../kepler/turbo-modules/H264AnnexB.h"
#include "../kepler/turbo-modules/LocalTransfer.h"
#include "../kepler/turbo-modules/MirrorRecording.h"
#include "../kepler/turbo-modules/RelayReceiver.h"
#include "../kepler/turbo-modules/RelaySender.h"
#include <arpa/inet.h>
#include <fcntl.h>
#include <sys/socket.h>
#include <algorithm>
#include <cassert>
#include <chrono>
#include <filesystem>
#include <fstream>
#include <iterator>
#include <stdexcept>
#include <thread>
#include <utility>
extern "C" {
#include <libavformat/avformat.h>
#include <libavutil/intreadwrite.h>
}

namespace {
namespace fs = std::filesystem;
using namespace std::chrono_literals;
using Bytes = std::vector<uint8_t>;

// Keep the host test independent of LAN interfaces. Only the listener is
// supplied by the test. Both ends still use the production relay channel.
int loopback(std::string& host) {
  LocalTransfer::Socket listener{socket(AF_INET, SOCK_STREAM, 0)};
  sockaddr_in address{};
  address.sin_family = AF_INET;
  address.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
  socklen_t size = sizeof(address);
  if (listener.fd < 0 || fcntl(listener.fd, F_SETFL, O_NONBLOCK) < 0 ||
      bind(listener.fd, reinterpret_cast<sockaddr*>(&address), size) ||
      listen(listener.fd, 1) || getsockname(listener.fd, reinterpret_cast<sockaddr*>(&address), &size))
    throw std::runtime_error("Could not start loopback relay test");
  host = "127.0.0.1:" + std::to_string(ntohs(address.sin_port));
  return std::exchange(listener.fd, -1);
}

Bytes load(const fs::path& path) {
  std::ifstream file(path, std::ios::binary);
  if (!file) throw std::runtime_error("Missing relay fixture");
  return {std::istreambuf_iterator<char>(file), {}};
}

template<class Predicate> void await(Predicate ready) {
  const auto deadline = std::chrono::steady_clock::now() + 10s;
  while (!ready()) {
    if (std::chrono::steady_clock::now() >= deadline) throw std::runtime_error("Relay media timeout");
    std::this_thread::sleep_for(2ms);
  }
}

// The host CI build contains the MP4 demuxer, but no H.264 or AAC decoder.
// Compare the encoded pictures directly to the source in both codec modes.
void verifyPackets(const fs::path& path, const std::vector<Bytes>& frames, bool hevc, bool late) {
  AVFormatContext* input = nullptr;
  assert(avformat_open_input(&input, path.c_str(), nullptr, nullptr) == 0);
  assert(input->nb_streams == 2);
  const auto* video = input->streams[0];
  const auto* audio = input->streams[1]->codecpar;
  assert(video->codecpar->codec_id == (hevc ? AV_CODEC_ID_HEVC : AV_CODEC_ID_H264));
  if (hevc) assert(video->codecpar->codec_tag == MKTAG('h', 'v', 'c', '1'));
  assert(audio->codec_id == AV_CODEC_ID_AAC && audio->sample_rate == 44100 && audio->ch_layout.nb_channels == 2);
  AVPacket* packet = av_packet_alloc();
  assert(packet);
  const size_t first = late ? 5 : 0;
  size_t current = first;
  int audioPackets = 0, result = 0;
  while ((result = av_read_frame(input, packet)) == 0) {
    if (packet->stream_index == 0) {
      assert(current < frames.size());
      assert(bool(packet->flags & AV_PKT_FLAG_KEY) == (current % 5 == 0));
      assert(av_rescale_q(packet->pts, video->time_base, {1, 1000000}) == static_cast<int64_t>(current - first) * 100000);
      const auto picture = BuzinH264::split(frames[current++], hevc).back();
      assert(BuzinH264::isVcl(picture.type, hevc));
      // Each fixture frame ends in a single VCL NAL. The MP4 may strip
      // parameter sets, but it must retain every byte of the picture.
      assert(static_cast<size_t>(packet->size) >= picture.size + 4);
      const auto* payload = packet->data + packet->size - picture.size;
      assert(AV_RB32(payload - 4) == picture.size);
      assert(std::equal(picture.bytes, picture.bytes + picture.size, payload));
    } else {
      assert(packet->stream_index == 1 && packet->size > 0);
      ++audioPackets;
    }
    av_packet_unref(packet);
  }
  assert(result == AVERROR_EOF && current == frames.size() && audioPackets > 10);
  av_packet_free(&packet);
  avformat_close_input(&input);
}

void check(const fs::path& assets, const fs::path& directory, bool hevc, bool late) {
  fs::create_directories(directory);
  const auto source = load(assets / (hevc ? "sample.h265" : "sample.h264"));
  const auto audio = load(directory.parent_path() / "alac.bin");
  Bytes config;
  std::vector<Bytes> frames;
  for (const auto& nal : BuzinH264::split(source, hevc)) {
    if (nal.type == (hevc ? 35 : 9)) frames.emplace_back();
    assert(!frames.empty());
    const auto append = [&](Bytes& bytes) {
      bytes.insert(bytes.end(), {0, 0, 0, 1});
      bytes.insert(bytes.end(), nal.bytes, nal.bytes + nal.size);
    };
    if (BuzinH264::isParameterSet(nal.type, hevc)) {
      if (frames.size() == 1) append(config);
      // Join mid-stream with only the original out-of-band parameter sets.
      if (late) continue;
    }
    append(frames.back());
  }
  assert(frames.size() == 10 && !config.empty());

  RelayReceiver receiver;
  RelaySender sender;
  MirrorRecording capture((directory / "recordings").string());
  Fmp4VideoOutput output(&capture, &sender);
  output.start(64, 48, config, 352, hevc);
  const auto endpoint = receiver.start(loopback);
  const auto port = static_cast<uint16_t>(std::stoi(endpoint.address.substr(endpoint.address.find(':') + 1)));
  int64_t audioSamples = 0;
  const auto audioPts = [&] {return (audioSamples * 1000000 + 22050) / 44100;};
  constexpr int64_t step = 100000;
  for (size_t i = 0; i < frames.size(); ++i) {
    if (i == (late ? 1u : 0u)) {
      capture.arm();
      sender.start("127.0.0.1", port, endpoint.code);
      await([&] {return sender.state() != "connecting";});
      assert(sender.state() == "waiting" && capture.state() == "waiting");
    }
    const auto pts = static_cast<int64_t>(i) * step;
    output.append(frames[i], pts, pts, step);
    while (audioPts() < pts + step) {
      output.appendAudio(audio, audioPts());
      audioSamples += 352;
    }
    if (late && i > 0 && i < 5) {
      assert(sender.state() == "waiting" && capture.state() == "waiting");
    } else if (!late || i >= 5) {
      assert(sender.state() == "sending" && capture.state() == "recording");
    }
  }
  output.finish();
  await([&] {return sender.state() != "ending" && capture.state() != "saving";});
  assert(sender.state() == "ended" && capture.state() == "saved");
  const auto entries = capture.list();
  assert(entries.size() == 1);
  fs::rename(capture.path(entries.front().name), directory / "recorded.mp4");

  AirPlayVideoCommand command;
  await([&] {
    assert(receiver.state() != "error");
    return receiver.poll(command);
  });
  assert(command.kind == AirPlayVideoCommand::Kind::Play);
  std::ofstream media(directory / "relayed.mp4", std::ios::binary);
  await([&] {
    const auto batch = receiver.read(command.url);
    assert(batch.status != LocalVideoRead::Status::Closed);
    if (batch.status == LocalVideoRead::Status::Data)
      media.write(reinterpret_cast<const char*>(batch.bytes.data()), batch.bytes.size());
    return batch.status == LocalVideoRead::Status::End;
  });
  media.close();
  assert(media && fs::file_size(directory / "relayed.mp4") > 0);
  await([&] {return receiver.state() == "ended";});
  receiver.stop();
  assert(receiver.state() == "idle");
  for (const auto* name : {"recorded.mp4", "relayed.mp4"})
    verifyPackets(directory / name, frames, hevc, late);
}
}

int main(int argc, char** argv) {
  assert(argc == 3);
  for (const bool hevc : {false, true}) {
    for (const bool late : {false, true}) {
      const auto name = std::string(hevc ? "hevc" : "h264") + (late ? "-late" : "");
      check(argv[1], fs::path(argv[2]) / name, hevc, late);
    }
  }
}
