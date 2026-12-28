#include "AirPlaySession.h"
#include "ConnectionApproval.h"
#include "AirPlayAudioWorker.h"
#include "AirPlayAudioCallbacks.h"
#include "AirPlayAudioRoute.h"
#include "AirPlayVideoCallbacks.h"
#include "MdnsDiscovery.h"
#include "ReceiverSettings.h"
#include <arpa/inet.h>
#include <atomic>
#include <chrono>
#include <cmath>
#include <condition_variable>
#include <cstdio>
#include <cstring>
#include <deque>
#include <mutex>
#include <optional>
#include <stdexcept>
#include <utility>
#include <openssl/evp.h>
extern "C" {
#include "raop.h"
#include "android_dnssd_shim.h"
#include "pairing.h"
}

struct AirPlaySession::Impl {
  struct NowPlaying {
    bool reset = false;
    std::optional<std::vector<uint8_t>> metadata;
    std::optional<std::vector<uint8_t>> artwork;
    std::optional<std::pair<uint32_t, uint32_t>> progress;
  };
  ConnectionApproval approval;
  std::mutex mutex;
  NowPlaying nowPlaying;
  std::deque<AirPlayEvent> events;
  size_t queuedBytes = 0;
  playback_info_t playback{};
  std::condition_variable playbackChanged;
  uint64_t urlGeneration = 0, pendingUrlStop = 0;
  bool urlDelivered = false, closing = false;
  bool allowHevc = false;
  double requestedVolumeDb = 0;
  bool volumePending = false;
  std::atomic<bool> failed{false};
  bool loopbackOnly = true;
  AirPlayAudioWorker* audio = nullptr;
  AirPlayVideoWorker* video = nullptr;
  std::optional<AirPlayAudioRoute<AirPlayAudioWorker, AirPlayVideoWorker>> route;
  raop_t* receiver = nullptr;
  dnssd_t* discovery = nullptr;
  MdnsDiscovery mdns;
  AirPlayRemote remote;

  void pushLocked(AirPlayEvent event) noexcept {
    try {
      if (events.size() >= 128 || event.bytes.size() + queuedBytes > 8 * 1024 * 1024) {
        failed = true;
        return;
      }
      const auto bytes = event.bytes.size();
      events.push_back(std::move(event));
      queuedBytes += bytes;
    } catch (...) {failed = true;}
  }
  void push(AirPlayEvent event) noexcept {
    std::lock_guard lock(mutex);
    pushLocked(std::move(event));
  }

  // Only the URL controller owns these commands. A handoff must not let a
  // queued play or scrub replace the next song or the next mirror.
  void clearUrlCommands() {
    std::erase_if(events, [](const AirPlayEvent& item) {
      using Kind = AirPlayEvent::Kind;
      return item.kind == Kind::PlayUrl || item.kind == Kind::Seek || item.kind == Kind::Rate;
    });
  }
  void clearUrlLocked() {
    urlGeneration = 0;
    urlDelivered = false;
    clearUrlCommands();
    playback = {};
    playbackChanged.notify_all();
  }
  void endUrl(bool onlyIfPaused = false) {
    std::lock_guard lock(mutex);
    if (!urlGeneration || (onlyIfPaused && (!playback.ready_to_play || playback.rate > 0))) return;
    clearUrlLocked();
    AirPlayEvent event;
    event.kind = AirPlayEvent::Kind::UrlStop;
    pushLocked(std::move(event));
  }
  void urlControl(AirPlayEvent::Kind kind, double value, double limit) {
    if (!std::isfinite(value) || value < 0 || value > limit) return;
    std::lock_guard lock(mutex);
    if (route && !urlGeneration) return;
    AirPlayEvent event;
    event.kind = kind;
    event.value = value;
    pushLocked(std::move(event));
  }
  void simple(AirPlayEvent::Kind kind, double value = 0) noexcept {
    if (!std::isfinite(value)) {failed = true; return;}
    AirPlayEvent event; event.kind = kind; event.value = value; push(std::move(event));
  }
  void setVolume(double value) {
    // A burst from the sender replaces the pending gain without occupying
    // the playback command queue. Ignore invalid updates to keep playing.
    if (!std::isfinite(value) || (value != -144 && (value < -30 || value > 0))) return;
    std::lock_guard lock(mutex);
    requestedVolumeDb = value;
    volumePending = true;
  }
  void sample(AirPlayEvent::Kind kind, const unsigned char* data, int length,
              int codec, uint64_t local, uint64_t remote) noexcept {
    if (!data || length <= 0 || length > 2 * 1024 * 1024) {failed = true; return;}
    try {
      AirPlayEvent event; event.kind = kind; event.codec = codec;
      event.localTime = local; event.remoteTime = remote;
      event.bytes.assign(data, data + length); push(std::move(event));
    } catch (...) {failed = true;}
  }
  static Impl& self(void* cls) {return *static_cast<Impl*>(cls);}

  void updateTrack(std::optional<std::vector<uint8_t>> NowPlaying::*field,
                   const void* data, int size, int limit) noexcept {
    if (!audio || size < 0 || size > limit || (size && !data)) return;
    try {
      std::vector<uint8_t> bytes;
      if (size) {
        const auto* start = static_cast<const uint8_t*>(data);
        bytes.assign(start, start + size);
      }
      if (route && size) route->metadata();
      std::lock_guard lock(mutex);
      nowPlaying.*field = std::move(bytes);
    } catch (...) { /* Metadata is optional and must not interrupt audio. */ }
  }

  void resetTrack() {
    std::lock_guard lock(mutex);
    nowPlaying = {};
    nowPlaying.reset = true;
  }
};

AirPlaySession::AirPlaySession() : impl(std::make_unique<Impl>()) {}
AirPlaySession::~AirPlaySession() {stop();}
uint16_t AirPlaySession::start(const std::string& keyPath, const std::string& name,
                             const std::string& identity, bool loopbackOnly, AirPlayAudioWorker* audio,
                             AirPlayVideoWorker* video, bool requireApproval, AirPlayMirrorOptions options,
                             bool recoverNetwork, uint16_t requestedPort, bool allowNewSender) {
  if (impl->receiver) throw std::runtime_error("AirPlay session already running");
  validateReceiverName(name);
  unsigned int octets[6]; char trailing;
  if (std::sscanf(identity.c_str(), "%2x:%2x:%2x:%2x:%2x:%2x%c", &octets[0], &octets[1], &octets[2], &octets[3], &octets[4], &octets[5], &trailing) != 6)
    throw std::invalid_argument("Invalid local AirPlay identity");
  char address[6];
  for (int i = 0; i < 6; ++i) {
    if (octets[i] > 255) throw std::invalid_argument("Invalid local AirPlay identity");
    address[i] = static_cast<char>(octets[i]);
  }
  impl->failed = false;
  impl->closing = false;
  impl->loopbackOnly = loopbackOnly;
  impl->audio = audio;
  impl->video = video;
  impl->allowHevc = video && options.hevc;
  raop_callbacks_t callbacks{};
  callbacks.cls = impl.get();
  callbacks.mirror_end_on_eof = video != nullptr;
  const bool advertiseMirror = video && !loopbackOnly;
  const bool advertiseAudio = audio && !loopbackOnly;
  callbacks.require_verified_pin = advertiseMirror;
  callbacks.discovery_does_not_claim_session = advertiseAudio;
  callbacks.conn_admit_socket = [](void* cls, const char* peer, int fd) {
    auto& state = Impl::self(cls);
    in_addr ip{};
    if (!peer || inet_pton(AF_INET, peer, &ip) != 1) return 0;
    const auto value = ntohl(ip.s_addr);
    const bool loopback = (value >> 24) == 127;
    const bool allowed = loopback || (!state.loopbackOnly &&
        ((value >> 24) == 10 || (value >> 20) == 0xac1 || (value >> 16) == 0xc0a8));
    if (!allowed || fd < 0) return 0;
    try {return state.approval.authorize(fd, ip.s_addr).has_value() ? 1 : 0;}
    catch (...) {return 0;}
  };
  callbacks.audio_process = [](void* cls, raop_ntp_t*, audio_decode_struct* data) {
    auto& state = Impl::self(cls);
    if (data && state.route) forwardAirPlayAudio(*state.route, data);
    else if (data && state.audio) forwardAirPlayAudio(*state.audio, data);
    else if (data && state.video) forwardAirPlayMirrorAudio(*state.video, data);
    else if (data) state.sample(AirPlayEvent::Kind::Audio, data->data, data->data_len, data->ct, data->ntp_time_local, data->ntp_time_remote);
  };
  callbacks.video_process = [](void* cls, raop_ntp_t*, video_decode_struct* data) {
    auto& state = Impl::self(cls);
    if (state.video) {forwardAirPlayVideo(*state.video,data); return;}
    if (state.audio) {state.failed = true; return;}
    if (data) state.sample(AirPlayEvent::Kind::Video, data->data, data->data_len, data->is_h265 ? 265 : 264, data->ntp_time_local, data->ntp_time_remote);
  };
  callbacks.video_set_codec = [](void* cls, video_codec_t codec) {
    const auto& state = Impl::self(cls);
    if (codec == VIDEO_CODEC_H265) return state.allowHevc ? 0 : -1;
    return (state.video || !state.audio) && codec == VIDEO_CODEC_H264 ? 0 : -1;
  };
  callbacks.video_report_size = [](void* cls, float*, float*, float* width, float* height) {
    if (auto* video = Impl::self(cls).video) forwardAirPlayVideoSize(*video,width,height);
  };
  callbacks.video_pause = [](void* cls) {
    if (auto& state = Impl::self(cls); !state.route) state.simple(AirPlayEvent::Kind::Rate, 0);
  };
  callbacks.video_resume = [](void* cls) {
    if (auto& state = Impl::self(cls); !state.route) state.simple(AirPlayEvent::Kind::Rate, 1);
  };
  callbacks.video_flush = [](void* cls) {
    auto& state = Impl::self(cls);
    // UxPlay emits this notification on every control socket close, even
    // for rejected or auxiliary requests with no mirror transport.
    if (!state.video) state.simple(AirPlayEvent::Kind::FlushVideo);
  };
  callbacks.mirror_video_running = [](void* cls, bool running) {
    auto& state = Impl::self(cls);
    if (state.route) {
      if (running) state.endUrl();
      state.route->mirrorRunning(running);
      if (running) {
        state.remote.cancelVolume();
        state.resetTrack();
      }
    } else if (state.video && !running) state.video->disconnect();
  };
  callbacks.audio_flush = [](void* cls) {
    auto& state = Impl::self(cls);
    if (state.route) state.route->flush();
    else if (state.audio) state.audio->flush();
    else if (state.video) state.video->flush();
    else state.simple(AirPlayEvent::Kind::FlushAudio);
  };
  callbacks.audio_get_format = [](void* cls, unsigned char* codec, unsigned short* spf, bool* usingScreen, bool* isMedia, uint64_t*) {
    auto& state = Impl::self(cls);
    if (state.audio) {
      state.resetTrack();
      if (state.route) {
        state.endUrl();
        state.route->format(codec ? *codec : 0, spf ? *spf : 0, usingScreen && *usingScreen, isMedia && *isMedia);
      } else state.audio->format(codec ? *codec : 0, spf ? *spf : 0);
    }
    else if (state.video) state.video->audioFormat(codec ? *codec : 0, spf ? *spf : 0);
  };
  callbacks.audio_set_metadata = [](void* cls, const void* data, int size) {
    Impl::self(cls).updateTrack(&Impl::NowPlaying::metadata, data, size, 64 * 1024);
  };
  callbacks.audio_set_coverart = [](void* cls, const void* data, int size) {
    Impl::self(cls).updateTrack(&Impl::NowPlaying::artwork, data, size, 512 * 1024);
  };
  callbacks.audio_stop_coverart_rendering = [](void* cls) {
    auto& state = Impl::self(cls);
    if (state.audio) {
      state.remote.reset();
      state.resetTrack();
      if (state.route) state.route->endAudio();
      else state.audio->flush();
    }
  };
  if (audio) callbacks.audio_dacp = [](void* cls, const unsigned char* local, const unsigned char* peer,
                                       const char* id, const char* token) {
    auto& state = Impl::self(cls);
    uint32_t localAddress, peerAddress;
    std::memcpy(&localAddress, local, sizeof(localAddress));
    std::memcpy(&peerAddress, peer, sizeof(peerAddress));
    try {state.remote.update(localAddress, peerAddress, id, token);} catch (...) {
      // Optional sender controls must never interrupt audio.
    }
  };
  callbacks.audio_set_progress = [](void* cls, uint32_t* start, uint32_t* current, uint32_t* end) {
    auto& state = Impl::self(cls);
    if (!state.audio || !start || !current || !end) return;
    // Differences are unsigned because RTP timestamps wrap at 32 bits.
    const uint32_t duration = *end - *start;
    const uint32_t elapsed = *current - *start;
    if (!duration || elapsed > duration || duration > 86400u * 44100u) return;
    if (state.route) state.route->metadata();
    std::lock_guard lock(state.mutex);
    state.nowPlaying.progress = {elapsed, duration};
  };
  callbacks.audio_set_volume = [](void* cls, float value) {
    auto& state = Impl::self(cls);
    if (state.route && (!std::isfinite(value) || (value != -144 && (value < -30 || value > 0)))) return;
    // A sender can set gain before announcing whether it is mirroring.
    if (state.audio) {
      state.audio->volume(value);
      state.remote.observeVolume(value);
    }
    if (!state.audio || state.route) state.setVolume(value);
  };
  callbacks.video_reset = [](void* cls, reset_type_t reason) {
    auto& state = Impl::self(cls);
    if (state.route && (reason == RESET_TYPE_HLS_CONN_CLOSED || reason == RESET_TYPE_HLS_EOS ||
                        reason == RESET_TYPE_HLS_SHUTDOWN)) {
      state.endUrl(reason == RESET_TYPE_HLS_CONN_CLOSED);
      return;
    }
    if (reason == RESET_TYPE_NOHOLD) {
      if (state.audio) {
        state.remote.reset();
        state.resetTrack();
        if (state.route) {
          state.route->reset();
          state.setVolume(0);
        } else state.audio->flush();
        state.audio->volume(0);
        return;
      }
      if (state.video) {state.setVolume(0);}
    }
    // In mirror mode the actual media thread reports its end above.
    if (!state.video) state.simple(AirPlayEvent::Kind::Reset, reason);
  };
  callbacks.conn_feedback = [](void* cls) {Impl::self(cls).simple(AirPlayEvent::Kind::Feedback);};
  callbacks.audio_set_client_volume = [](void* cls) {
    auto& state = Impl::self(cls);
    if (state.audio && !state.route) return state.audio->state().volumeDb;
    std::lock_guard lock(state.mutex);
    return state.requestedVolumeDb;
  };
  callbacks.on_video_play = [](void* cls, const char* url, float position, uint64_t generation) {
    auto& state = Impl::self(cls);
    if (!state.route && (state.audio || state.video)) return;
    if (!url || strnlen(url, 8193) > 8192 || !std::isfinite(position) || position < 0 || position > 31536000) return;
    try {
      AirPlayEvent event;
      event.kind = AirPlayEvent::Kind::PlayUrl;
      event.url = url;
      event.value = position;
      if (state.route) {
        state.route->reset();
        state.remote.reset();
        state.resetTrack();
      }
      std::lock_guard lock(state.mutex);
      if (state.closing) return;
      if (state.route) {
        state.clearUrlCommands();
        state.urlGeneration = generation;
        state.urlDelivered = false;
        state.playback = {};
        state.playback.position = position;
      }
      state.pushLocked(std::move(event));
    } catch (...) {state.failed = true;}
  };
  callbacks.on_video_scrub = [](void* cls, float position) {Impl::self(cls).urlControl(AirPlayEvent::Kind::Seek, position, 31536000);};
  callbacks.on_video_rate = [](void* cls, float rate) {Impl::self(cls).urlControl(AirPlayEvent::Kind::Rate, rate, 4);};
  callbacks.on_video_stop = [](void* cls) {
    auto& state = Impl::self(cls);
    if (state.route) state.endUrl();
    else if (state.video) state.video->flush();
    else state.simple(AirPlayEvent::Kind::Stop);
  };
  callbacks.on_video_local_stop = [](void* cls) {
    auto& state = Impl::self(cls);
    std::lock_guard lock(state.mutex);
    return std::exchange(state.pendingUrlStop, 0);
  };
  callbacks.on_video_wait_ready = [](void* cls) {
    auto& state = Impl::self(cls);
    if (!state.route) {state.simple(AirPlayEvent::Kind::Ready); return;}
    // Direct URL senders may sample the duration as soon as /play returns.
    // Reverse HLS needs the HTTP thread to serve local playlists first.
    std::unique_lock lock(state.mutex);
    state.playbackChanged.wait_for(lock, std::chrono::seconds(2), [&] {
      return state.closing || !state.urlGeneration || state.playback.ready_to_play;
    });
  };
  callbacks.on_video_playlist_remove = [](void* cls) {
    auto& state = Impl::self(cls);
    std::lock_guard lock(state.mutex);
    return static_cast<float>(state.playback.position);
  };
  callbacks.on_video_acquire_playback_info = [](void* cls, playback_info_t* info) {
    if (info) {auto& state = Impl::self(cls); std::lock_guard lock(state.mutex); *info = state.playback;}
  };
  try {
    // Startup of either worker is covered by the same rollback as transport.
    if (audio && video) impl->route.emplace(*audio, *video);
    if (audio) audio->start();
    if (video) video->start(true, options.fps, options.startupCushionMs, options.audioBufferPercentile, impl->allowHevc);
    impl->receiver = raop_init(&callbacks);
    if (!impl->receiver || raop_init2(impl->receiver, allowNewSender ? 1 : 0, identity.c_str(), keyPath.c_str()) != 0)
      throw std::runtime_error("Could not initialize AirPlay session");
    raop_set_log_level(impl->receiver, 0);
    if (video &&
        (raop_set_plist(impl->receiver, "width", options.width) ||
         raop_set_plist(impl->receiver, "height", options.height) ||
         raop_set_plist(impl->receiver, "maxFPS", options.fps)))
      throw std::runtime_error("Could not configure AirPlay mirror mode");
    if (advertiseMirror) {
      const int pin = random_pin();
      if (pin < 0 || pin > 9999) throw std::runtime_error("Could not generate AirPlay PIN");
      raop_set_plist(impl->receiver, "pin", 10000 + pin);
      impl->simple(AirPlayEvent::Kind::Pin, pin);
    }
    int error = 0;
    impl->discovery = dnssd_init(name.c_str(), static_cast<int>(name.size()),
        address, sizeof(address), &error, advertiseMirror ? 1 : 0);
    if (!impl->discovery) throw std::runtime_error("Could not initialize AirPlay identity");
    for (int bit = 0; bit < 64; ++bit) dnssd_set_airplay_features(impl->discovery, bit, 0);
    if (advertiseMirror && advertiseAudio) {
      dnssd_set_airplay_features(impl->discovery, 0, 1);
      dnssd_set_airplay_features(impl->discovery, 4, 1);
    }
    if (advertiseMirror) {
      // SupportsScreenMultiCodec. Senders may still select H.264.
      if (impl->allowHevc) dnssd_set_airplay_features(impl->discovery, 42, 1);
      // H.264 mirroring, audio, FairPlay, and legacy pairing.
      for (int bit : {7, 9, 12, 14, 18, 19, 20, 21, 22, 27, 30})
        dnssd_set_airplay_features(impl->discovery, bit, 1);
    }
    if (audio) {
      // Match the compressed audio capabilities used by the Fire OS receiver.
      for (int bit : {9, 19, 20, 21})
        dnssd_set_airplay_features(impl->discovery, bit, 1);
      android_dnssd_enable_metadata(impl->discovery);
    }
    if (audio || advertiseMirror) android_dnssd_set_compressed_audio_only(impl->discovery);
    raop_set_dnssd(impl->receiver, impl->discovery);
    raop_set_plist(impl->receiver, "hls", (!audio && !video) || (advertiseMirror && advertiseAudio) ? 1 : 0);
    unsigned short port = requestedPort;
    if (dnssd_register_airplay(impl->discovery, port) != 0 ||
        dnssd_register_raop(impl->discovery, port) != 0)
      throw std::runtime_error("Could not prepare AirPlay identity records");
    impl->approval.start(requireApproval);
    if (audio) impl->remote.start();
    if (raop_start_httpd(impl->receiver, &port) < 0 || !port)
      throw std::runtime_error("Could not start AirPlay transport");
    raop_set_port(impl->receiver, port);
    if (advertiseMirror || advertiseAudio) {
      int raopLength = 0;
      const char* raopTxt = dnssd_get_raop_txt(impl->discovery, &raopLength);
      const std::string raopName = android_dnssd_get_raop_servname(impl->discovery);
      std::vector<MdnsDiscovery::Service> services{
        {raopName, "_raop._tcp.local", port, {raopTxt, raopTxt + raopLength}}
      };
      if (advertiseMirror) {
        int airplayLength = 0;
        const char* airplayTxt = dnssd_get_airplay_txt(impl->discovery, &airplayLength);
        services.push_back({name, "_airplay._tcp.local", port, {airplayTxt, airplayTxt + airplayLength}});
      }
      std::string host = "buzincast-";
      for (const char c : identity) if (c != ':') host += c;
      try {
        impl->mdns.start(host + ".local", std::move(services), recoverNetwork);
      } catch (const std::runtime_error& error) {
        std::fprintf(stderr, "AirPlay discovery unavailable: %s\n", error.what());
      }
    }
    return port;
  } catch (...) {stop(); throw;}
}
void AirPlaySession::stop() noexcept {
  {
    std::lock_guard lock(impl->mutex);
    impl->closing = true;
    impl->urlGeneration = impl->pendingUrlStop = 0;
    impl->urlDelivered = false;
    impl->playbackChanged.notify_all();
  }
  impl->remote.stop();
  impl->approval.stop();
  impl->mdns.stop();
  if (impl->receiver) {raop_destroy(impl->receiver); impl->receiver = nullptr;}
  if (impl->discovery) {dnssd_destroy(impl->discovery); impl->discovery = nullptr;}
  impl->route.reset();
  if (impl->audio) {impl->audio->stop(); impl->audio = nullptr;}
  if (impl->video) {impl->video->stop(); impl->video = nullptr;}
  std::lock_guard lock(impl->mutex);
  impl->events.clear(); impl->queuedBytes = 0; impl->playback = {};
  impl->nowPlaying = {};
  impl->requestedVolumeDb = 0; impl->volumePending = false;
}
void AirPlaySession::setApprovalPromptAvailable(bool available) {impl->approval.setPromptAvailable(available);}
std::string AirPlaySession::pollApproval() {return impl->approval.poll();}
AirPlayRemote::State AirPlaySession::remoteState() const {return impl->remote.state();}
bool AirPlaySession::sendAudioCommand(std::string_view action, uint64_t generation) {return impl->remote.send(action, generation);}
bool AirPlaySession::setSenderVolume(int percent, uint64_t generation) {
  if (!impl->audio || (impl->route && !musicActive())) return false;
  return impl->remote.requestVolume(percent, generation, impl->audio->state().volumeDb);
}
std::string AirPlaySession::pollNowPlaying() {
  Impl::NowPlaying update;
  {
    std::lock_guard lock(impl->mutex);
    update = std::exchange(impl->nowPlaying, {});
  }
  if (!update.reset && !update.metadata && !update.artwork && !update.progress) return {};
  std::string packet = update.reset ? "{\"reset\":true" : "{\"reset\":false";
  auto append = [&packet](const char* field, const std::optional<std::vector<uint8_t>>& bytes) {
    if (!bytes) return;
    packet += field;
    if (!bytes->empty()) {
      std::string encoded(4 * ((bytes->size() + 2) / 3) + 1, '\0');
      encoded.resize(EVP_EncodeBlock(reinterpret_cast<unsigned char*>(encoded.data()), bytes->data(), bytes->size()));
      packet += encoded;
    }
    packet += '"';
  };
  append(",\"metadata\":\"", update.metadata);
  append(",\"artwork\":\"", update.artwork);
  if (update.progress) {
    packet += ",\"progress\":[" + std::to_string(update.progress->first) + ',' +
      std::to_string(update.progress->second) + ']';
  }
  return packet + '}';
}
void AirPlaySession::answerApproval(double requestId, bool allow) {impl->approval.respond(requestId, allow);}
bool AirPlaySession::poll(AirPlayEvent& event) {
  if (impl->video) {
    AirPlayVideoCommand command;
    if (impl->video->poll(command)) {
      std::lock_guard lock(impl->mutex);
      if (!impl->urlGeneration) {
        event = {};
        event.kind = command.kind == AirPlayVideoCommand::Kind::Play ? AirPlayEvent::Kind::MirrorUrl : AirPlayEvent::Kind::Stop;
        event.url = std::move(command.url);
        return true;
      }
    }
  }
  std::lock_guard lock(impl->mutex);
  if (impl->volumePending) {
    impl->volumePending = false;
    event = {};
    event.kind = AirPlayEvent::Kind::Volume;
    event.value = impl->requestedVolumeDb == -144 ? 0 : std::pow(10.0, impl->requestedVolumeDb / 20.0);
    return true;
  }
  if (impl->events.empty()) return false;
  event = std::move(impl->events.front()); impl->events.pop_front();
  if (event.kind == AirPlayEvent::Kind::PlayUrl && impl->route) impl->urlDelivered = true;
  impl->queuedBytes -= event.bytes.size(); return true;
}
bool AirPlaySession::musicActive() const {
  return impl->route && impl->route->musicActive();
}
double AirPlaySession::volumeDb() const {
  std::lock_guard lock(impl->mutex);
  return impl->requestedVolumeDb;
}
bool AirPlaySession::healthy() const {
  std::lock_guard lock(impl->mutex);
  return !impl->failed && (!impl->audio || impl->audio->healthy()) && (!impl->video || impl->video->healthy());
}

bool AirPlaySession::advertising() const noexcept { return impl->mdns.running(); }

void AirPlaySession::stopUrlPlayback() {
  std::lock_guard lock(impl->mutex);
  // A replacement can be waiting in the queue while the UI releases the
  // previous source. Its PlayUrl and subsequent controls belong to the next poll.
  if (!impl->urlDelivered || !impl->urlGeneration) return;
  impl->pendingUrlStop = impl->urlGeneration;
  impl->clearUrlLocked();
}

void AirPlaySession::updatePlayback(double position, double duration, double rate, bool ready) {
  if (!std::isfinite(position) || !std::isfinite(duration) || !std::isfinite(rate) ||
      position < 0 || duration < 0 || rate < 0 || rate > 4)
    throw std::invalid_argument("Invalid AirPlay playback observation");
  std::lock_guard lock(impl->mutex);
  if (impl->route && !impl->urlDelivered) return;
  impl->playback.position = position;
  impl->playback.duration = duration;
  impl->playback.seek_duration = duration;
  impl->playback.rate = static_cast<float>(rate);
  impl->playback.ready_to_play = ready;
  impl->playback.playback_buffer_empty = !ready;
  impl->playback.playback_likely_to_keep_up = ready;
  if (ready) impl->playbackChanged.notify_all();
}
