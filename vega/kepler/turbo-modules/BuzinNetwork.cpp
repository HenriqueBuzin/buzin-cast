#include "BuzinNetwork.h"
#include "AirPlayAudioPlayer.h"
#include "Fmp4VideoOutput.h"
#include "NetworkProbe.h"
#include "ReceiverSettings.h"
#include "ProtocolProbe.h"
#include <algorithm>
#include <cerrno>
#include <cmath>
#include <cstdio>
#include <sstream>
#include <locale>
#include <limits>
#include <fstream>
#include <iomanip>
#include <regex>
#include <stdexcept>
#include <random>
#include <openssl/evp.h>
#if __has_include(<apmf/iface/com/amazon/kepler/uitoolkit/react/IReactModule.h>)
#include <apmf/process.h>
#include <apmf/ptr.h>
#include <apmf/iface/com/amazon/kepler/graphics/IMediaSurface2.h>
#include <apmf/iface/com/amazon/kepler/graphics/IWindow.h>
#include <apmf/iface/com/amazon/kepler/uitoolkit/view/IKeplerWindowProvider.h>
#include <apmf/iface/com/amazon/kepler/graphics/ScalingMode.h>
#include <apmf/iface/com/amazon/kepler/uitoolkit/react/IReactModule.h>
#include <apmf/iface/com/amazon/kepler/uitoolkit/react/IUIManager.h>
#include <apmf/iface/com/amazon/kepler/uitoolkit/view/IKeplerMediaSurfaceProvider.h>
#include <apmf/iface/com/amazon/kepler/uitoolkit/view/IView.h>
#endif

namespace BuzinNetworkTurboModule {
namespace {
constexpr auto ExperienceProfilePath = "/data/experience-profile";
constexpr auto MirrorHevcPath = "/data/airplay-mirror-hevc";
constexpr auto AppearanceThemePath = "/data/appearance-theme";
constexpr auto ReceiverProtocolsPath = "/data/receiver-protocols";
constexpr auto AirPlayAdvertisementPath = "/data/airplay-advertisement";
constexpr auto AirPlayPortPath = "/data/airplay-port";
constexpr auto AirPlayAutoFullscreenPath = "/data/airplay-auto-fullscreen";
constexpr auto AllowNewAirPlaySenderPath = "/data/airplay-allow-new-sender";
constexpr auto NetworkRecoveryPath = "/data/network-recovery";
constexpr auto AirPlayAutoStartPath = "/data/airplay-auto-start";
constexpr auto AirPlayAudioBackgroundPath = "/data/airplay-audio-background";
constexpr auto AirPlayAudioRestorePath = "/data/airplay-audio-restore";

void clearAirPlayAudioRestore() {
  if (std::remove(AirPlayAudioRestorePath) != 0 && errno != ENOENT)
    std::fprintf(stderr, "Could not clear the AirPlay audio restore state\n");
}
}

BuzinNetwork::BuzinNetwork() : audio([] {return std::make_unique<AirPlayAudioPlayer>();}),
  video([this] {
#if BUZIN_MEDIA_SAVING
    return std::make_unique<Fmp4VideoOutput>(&recording, &relaySender);
#else
    return std::make_unique<Fmp4VideoOutput>(nullptr, &relaySender);
#endif
  }) {}
BuzinNetwork::~BuzinNetwork() noexcept = default;
std::string BuzinNetwork::getVegaOsVersion() {
  static const std::regex versionLine(R"vega(^OS_VERSION=(?:"([0-9]+\.[0-9]+(?:\.[0-9]+)?)"|([0-9]+\.[0-9]+(?:\.[0-9]+)?))$)vega");
  std::ifstream release("/etc/os-release");
  for (std::string line; std::getline(release, line);) {
    std::smatch match;
    if (std::regex_match(line, match, versionLine)) return match[1].matched ? match[1].str() : match[2].str();
  }
  return {};
}
std::string BuzinNetwork::readMirrorPlayback(std::string url, bool relay) {
  auto result = relay ? relayReceiver.read(url) : video.read(url);
  switch (result.status) {
    case LocalVideoRead::Status::Closed: return "closed";
    case LocalVideoRead::Status::Pending: return {};
    case LocalVideoRead::Status::End: return "end";
    case LocalVideoRead::Status::Data: {
      std::string encoded(4 * ((result.bytes.size() + 2) / 3) + 1, '\0');
      encoded.resize(EVP_EncodeBlock(reinterpret_cast<unsigned char*>(encoded.data()),
                                     result.bytes.data(), static_cast<int>(result.bytes.size())));
      return encoded;
    }
  }
  return "closed";
}
std::string BuzinNetwork::getReceiverName() { return readReceiverName("/data/receiver-name"); }
void BuzinNetwork::setReceiverName(std::string name) { writeReceiverName("/data/receiver-name", name); }
double BuzinNetwork::getReceiverProtocols() {return readReceiverProtocols(ReceiverProtocolsPath);}
void BuzinNetwork::setReceiverProtocols(double mask) {writeReceiverProtocols(ReceiverProtocolsPath, mask);}
double BuzinNetwork::getAirPlayAdvertisement() {return readAirPlayAdvertisement(AirPlayAdvertisementPath).mask();}
void BuzinNetwork::setAirPlayAdvertisement(double mask) {writeAirPlayAdvertisement(AirPlayAdvertisementPath, mask);}
double BuzinNetwork::getAirPlayPort() {return readReceiverPort(AirPlayPortPath);}
void BuzinNetwork::setAirPlayPort(double port) {writeReceiverPort(AirPlayPortPath, port);}
bool BuzinNetwork::getAirPlayAutoFullscreen() {return readBooleanSetting(AirPlayAutoFullscreenPath, true);}
void BuzinNetwork::setAirPlayAutoFullscreen(bool enabled) {writeBooleanSetting(AirPlayAutoFullscreenPath, enabled);}
bool BuzinNetwork::getAllowNewAirPlaySender() {return readBooleanSetting(AllowNewAirPlaySenderPath, true);}
void BuzinNetwork::setAllowNewAirPlaySender(bool enabled) {writeBooleanSetting(AllowNewAirPlaySenderPath, enabled);}
double BuzinNetwork::startAirPlayUrl() {return startAirPlayReceiver(false);}
double BuzinNetwork::startAirPlayAudio() {
  clearAirPlayAudioRestore();
  const auto port = startAirPlayReceiver(true);
  try {
    if (getAirPlayAudioBackground()) writeBooleanSetting(AirPlayAudioRestorePath, true);
  } catch (const std::runtime_error& error) {
    std::fprintf(stderr, "Could not save the AirPlay audio restore state: %s\n", error.what());
  }
  return port;
}
std::string BuzinNetwork::getExperienceProfile() {return readExperienceProfile(ExperienceProfilePath);}
void BuzinNetwork::setExperienceProfile(std::string profile) {writeExperienceProfile(ExperienceProfilePath, profile);}
std::string BuzinNetwork::getMirrorVideoOverride() {
  const auto settings = readExperienceSettings(ExperienceProfilePath);
  return "{\"width\":" + std::to_string(settings.width) + ",\"height\":" + std::to_string(settings.height) +
      ",\"fps\":" + std::to_string(settings.fps) + '}';
}
void BuzinNetwork::setMirrorVideoOverride(double width, double height, double fps) {
  writeMirrorVideoOverride(ExperienceProfilePath, width, height, fps);
}
bool BuzinNetwork::getMirrorHevcEnabled() {return readBooleanSetting(MirrorHevcPath, false);}
void BuzinNetwork::setMirrorHevcEnabled(bool enabled) {writeBooleanSetting(MirrorHevcPath, enabled);}
double BuzinNetwork::getVideoMargin() {return readVideoMargin("/data/video-margin");}
void BuzinNetwork::setVideoMargin(double percent) {writeVideoMargin("/data/video-margin", percent);}
std::string BuzinNetwork::getAppearanceTheme() {return readAppearanceTheme(AppearanceThemePath);}
void BuzinNetwork::setAppearanceTheme(std::string theme) {writeAppearanceTheme(AppearanceThemePath, theme);}
bool BuzinNetwork::setVideoScaling(double tag, std::string mode, double zoom, double dstWidth, double dstHeight) {
#if __has_include(<apmf/iface/com/amazon/kepler/uitoolkit/react/IReactModule.h>)
  namespace ui = apmf::iface::com::amazon::kepler::uitoolkit;
  using namespace apmf::iface::com::amazon::kepler::graphics;
  if (!(dstWidth > 0 && dstHeight > 0 && dstWidth <= 16384 && dstHeight <= 16384)) return false;
  if (!std::isfinite(zoom) || zoom < 1 || zoom > 4) return false;
  if (!std::isfinite(tag) || tag <= 0 || tag > std::numeric_limits<uint32_t>::max() || std::floor(tag) != tag)
    return false;
  // The JS "strech" mode keeps the aspect ratio on Vega. FIT_TO_DST_RECT
  // instead scales both axes independently, as the player requests.
  auto scaling = ScalingMode::FIT_TO_DST_RECT_ASPECT_RATIO;
  if (mode == "stretch") scaling = ScalingMode::FIT_TO_DST_RECT;
  else if (mode == "fill") scaling = ScalingMode::BEST_FILL;
  else if (mode != "fit") return false;
  try {
    // Look up each mounted view by React tag. Never retain a handle across
    // surface destruction or a playback session change.
    auto component = apmf::GetProcessObject()->tryGetComponent("/com.amazon.kepler.uitoolkit.react");
    if (!component) return false;
    auto react = component.TryQueryInterface<ui::react::IReactModule>();
    if (!react) return false;
    auto manager = react->getUIManager();
    if (!manager) return false;
    auto view = manager->tryGetViewFromTag(static_cast<uint32_t>(tag));
    if (!view) return false;
    auto provider = view.TryQueryInterface<ui::view::IKeplerMediaSurfaceProvider>();
    if (!provider) return false;
    auto surface = provider->getMediaSurface();
    if (!surface) return false;
    auto scalable = surface.TryQueryInterface<IMediaSurface2>();
    if (!scalable) return false;
    scalable->setScalingMode(scaling);
    // Magnify a centred region of the video child window. Resizing its
    // layout beyond the display would clamp the decoder to the screen.
    auto windows = view.TryQueryInterface<ui::view::IKeplerWindowProvider>();
    if (!windows) return false;
    auto window = windows->getWindow();
    if (!window) return false;
    window->setSize(static_cast<int>(dstWidth), static_cast<int>(dstHeight));
    const auto width = window->getWidth();
    const auto height = window->getHeight();
    if (width < 2 || height < 2) return false;
    const auto w = std::max(1, static_cast<int>(std::round(width / zoom)));
    const auto h = std::max(1, static_cast<int>(std::round(height / zoom)));
    return window->setViewportSource((width - w) / 2, (height - h) / 2, w, h);
  } catch (...) {return false;}
#else
  // The Vega 1.1 SDK has no React view lookup API.
  (void)tag;
  (void)mode;
  (void)zoom;
  (void)dstWidth;
  (void)dstHeight;
  return false;
#endif
}
double BuzinNetwork::startAirPlayVideo(double width, double height, double fps, bool hevc) {
  return startMirror(width, height, fps, false, hevc);
}
double BuzinNetwork::startAirPlayCombined(double width, double height, double fps, bool hevc) {
  return startMirror(width, height, fps, true, hevc);
}
double BuzinNetwork::startMirror(double width, double height, double fps, bool music, bool hevc) {
  if (!width || !height || !fps || !validMirrorVideoOverride(width, height, fps))
    throw std::invalid_argument("Invalid AirPlay mirror mode");
  const auto profile = getExperienceProfile();
  const int cushion = profile == "games" ? 25 : profile == "default" ? 0 : 80;
  // Match the Fire OS defaults and the percentiles selected by its profiles.
  const int percentile = profile == "games" ? 0 : profile == "cinema" ? 99 : profile == "presentation" ? 90 : 95;
  return startAirPlayReceiver(music, true, {
    static_cast<int>(width), static_cast<int>(height), static_cast<int>(fps), cushion, percentile,
    hevc && getMirrorHevcEnabled(),
  });
}
bool BuzinNetwork::supportsMediaSaving() {return BUZIN_MEDIA_SAVING;}
bool BuzinNetwork::getAirPlayAutoStart() {return readBooleanSetting(AirPlayAutoStartPath, false);}
void BuzinNetwork::setAirPlayAutoStart(bool enabled) {writeBooleanSetting(AirPlayAutoStartPath, enabled);}
bool BuzinNetwork::getAirPlayAudioBackground() {return readBooleanSetting(AirPlayAudioBackgroundPath, false);}
void BuzinNetwork::setAirPlayAudioBackground(bool enabled) {
  writeBooleanSetting(AirPlayAudioBackgroundPath, enabled);
  if (!enabled) clearAirPlayAudioRestore();
}
bool BuzinNetwork::shouldRestoreAirPlayAudio() {
  return getAirPlayAudioBackground() && readBooleanSetting(AirPlayAudioRestorePath, false);
}
void BuzinNetwork::setAirPlayAudioForeground(bool foreground) {airplay.setApprovalPromptAvailable(foreground);}
#if BUZIN_MEDIA_SAVING
std::string BuzinNetwork::getMirrorRecordingState() {return recording.state();}
void BuzinNetwork::startMirrorRecording() {
  if (!videoModeActive) throw std::runtime_error("Open AirPlay mirroring before recording");
  recording.arm();
}
void BuzinNetwork::stopMirrorRecording() {recording.stop();}
namespace {
std::string formatMediaEntries(const auto& entries) {
  std::ostringstream output;
  output << '[';
  for (size_t i = 0; i < entries.size(); ++i) {
    if (i) output << ',';
    output << "{\"name\":\"" << entries[i].name << "\",\"bytes\":" << entries[i].bytes << '}';
  }
  output << ']';
  return output.str();
}
}
std::string BuzinNetwork::listMirrorRecordings() {return formatMediaEntries(recording.list());}
std::string BuzinNetwork::getMirrorRecordingUrl(std::string name) {return recording.url(name);}
void BuzinNetwork::removeMirrorRecording(std::string name) {recording.remove(name);}
std::string BuzinNetwork::startRecordingExport(std::string name) {
  return recordingExport.start(name, recording.path(name));
}
std::string BuzinNetwork::getRecordingExportState() {return recordingExport.state();}
void BuzinNetwork::stopRecordingExport() {recordingExport.stop();}
void BuzinNetwork::startMediaDownload(std::string url) {downloads.start(url);}
void BuzinNetwork::cancelMediaDownload() {downloads.cancel();}
std::string BuzinNetwork::getMediaDownloadState() {
  const auto state = downloads.status();
  return "{\"phase\":\"" + state.phase + "\",\"percent\":" + std::to_string(state.percent) + '}';
}
std::string BuzinNetwork::listMediaDownloads() {return formatMediaEntries(downloads.list());}
std::string BuzinNetwork::getMediaDownloadUrl(std::string name) {return "file://" + downloads.path(name);}
void BuzinNetwork::removeMediaDownload(std::string name) {downloads.remove(name);}
std::string BuzinNetwork::startDownloadExport(std::string name) {
  return recordingExport.start(name, downloads.path(name));
}
#else
namespace {
[[noreturn]] void savingUnavailable() {throw std::logic_error("Media saving is unavailable in this edition");}
}
std::string BuzinNetwork::getMirrorRecordingState() {savingUnavailable();}
void BuzinNetwork::startMirrorRecording() {savingUnavailable();}
void BuzinNetwork::stopMirrorRecording() {savingUnavailable();}
std::string BuzinNetwork::listMirrorRecordings() {savingUnavailable();}
std::string BuzinNetwork::getMirrorRecordingUrl(std::string) {savingUnavailable();}
void BuzinNetwork::removeMirrorRecording(std::string) {savingUnavailable();}
std::string BuzinNetwork::startRecordingExport(std::string) {savingUnavailable();}
std::string BuzinNetwork::getRecordingExportState() {savingUnavailable();}
void BuzinNetwork::stopRecordingExport() {savingUnavailable();}
void BuzinNetwork::startMediaDownload(std::string) {savingUnavailable();}
void BuzinNetwork::cancelMediaDownload() {savingUnavailable();}
std::string BuzinNetwork::getMediaDownloadState() {savingUnavailable();}
std::string BuzinNetwork::listMediaDownloads() {savingUnavailable();}
std::string BuzinNetwork::getMediaDownloadUrl(std::string) {savingUnavailable();}
void BuzinNetwork::removeMediaDownload(std::string) {savingUnavailable();}
std::string BuzinNetwork::startDownloadExport(std::string) {savingUnavailable();}
#endif

std::string BuzinNetwork::startRelayReceiver() {
  const auto endpoint = relayReceiver.start();
  return "{\"address\":\"" + endpoint.address + "\",\"code\":\"" + endpoint.code + "\"}";
}
std::string BuzinNetwork::getRelayReceiverState() {return relayReceiver.state();}
std::string BuzinNetwork::pollRelayCommand() {
  AirPlayVideoCommand command;
  if (!relayReceiver.poll(command)) return {};
  if (command.kind == AirPlayVideoCommand::Kind::Stop) return "{\"kind\":\"stop\"}";
  return "{\"kind\":\"mirror\",\"value\":0,\"url\":\"" + command.url + "\"}";
}
void BuzinNetwork::stopRelayReceiver() {relayReceiver.stop();}
void BuzinNetwork::startRelaySender(std::string host, double port, std::string code) {
  if (!videoModeActive || !std::isfinite(port) || port < 1 || port > 65535 || std::floor(port) != port)
    throw std::invalid_argument("Open AirPlay mirroring and enter a valid relay port");
  relaySender.start(host, static_cast<uint16_t>(port), code);
}
std::string BuzinNetwork::getRelaySenderState() {return relaySender.state();}
void BuzinNetwork::stopRelaySender() {relaySender.finish();}

std::string BuzinNetwork::getAirPlayVideoState() {
  const auto state = video.state();
  std::ostringstream output; output.imbue(std::locale::classic());
  output << "{\"phase\":\"" << state.phase << "\",\"generation\":" << state.generation
    << ",\"accepted\":" << state.accepted << ",\"dropped\":" << state.dropped << ",\"flushes\":" << state.flushes
    << ",\"audioAccepted\":" << state.audioAccepted << ",\"audioDropped\":" << state.audioDropped
    << ",\"audioStartupTargetMs\":" << state.audioStartupTargetMs
    << ",\"volumeDb\":" << airplay.volumeDb()
    << ",\"advertising\":" << (airplay.advertising() ? "true" : "false")
    << ",\"queuedBytes\":" << state.queuedBytes << ",\"released\":" << (state.released ? "true" : "false")
    << ",\"error\":\"" << state.error << "\"}";
  const auto json = output.str();
  std::ofstream report("/data/airplay-video-state.json.tmp",std::ios::trunc);
  report << json; report.close();
  if (!report || std::rename("/data/airplay-video-state.json.tmp","/data/airplay-video-state.json"))
    throw std::runtime_error("Could not record native video observation");
  return json;
}
void BuzinNetwork::stopAirPlayAudio() {
  clearAirPlayAudioRestore();
  stopAirPlayUrl();
  getAirPlayAudioState();
}
std::string BuzinNetwork::pollAirPlayNowPlaying() {return airplay.pollNowPlaying();}
bool BuzinNetwork::sendAirPlayAudioCommand(std::string action) {return airplay.sendAudioCommand(action);}
bool BuzinNetwork::sendAirPlayMediaCommand(std::string action, double session) {
  constexpr double maxSafeInteger = 9007199254740991;
  if (!(session >= 1 && session <= maxSafeInteger && session == std::floor(session))) return false;
  return airplay.sendAudioCommand(action, static_cast<uint64_t>(session));
}
void BuzinNetwork::setAirPlayPlaybackGain(double gain) {
  if (!(gain >= 0 && gain <= 1)) throw std::invalid_argument("Invalid playback gain");
  audio.setPlaybackGain(gain);
}
bool BuzinNetwork::setAirPlaySenderVolume(double percent, double session) {
  if (!(percent >= 0 && percent <= 100 && percent == std::floor(percent) &&
        session >= 1 && session <= 9007199254740991 && session == std::floor(session))) return false;
  return airplay.setSenderVolume(static_cast<int>(percent), static_cast<uint64_t>(session));
}
std::string BuzinNetwork::getAirPlayAudioState() {
  const bool music = combinedMode && airplay.musicActive();
  const auto state = audio.state();
  const auto remote = airplay.remoteState();
  std::ostringstream output; output.imbue(std::locale::classic());
  output << "{\"phase\":\"" << (airplay.healthy() ? state.phase : "error")
    << "\",\"seconds\":" << state.seconds << ",\"accepted\":" << state.accepted
    << ",\"volumeDb\":" << state.volumeDb << ",\"dropped\":" << state.dropped << ",\"flushes\":" << state.flushes
    << ",\"playbackGain\":" << state.playbackGain << ",\"remoteTarget\":" << remote.target
    << ",\"released\":" << (state.released ? "true" : "false")
    << ",\"musicActive\":" << (music ? "true" : "false")
    << ",\"remoteReady\":" << (remote.ready ? "true" : "false")
    << ",\"remoteSession\":" << (remote.ready ? remote.generation : 0)
    << ",\"remoteFailed\":" << (remote.failed ? "true" : "false")
    << ",\"advertising\":" << (airplay.advertising() ? "true" : "false") << "}";
  // The combined listener has one consumer for PIN, mirror and stop events.
  if (!videoModeActive) {
    AirPlayEvent ignored;
    for (int count = 0; count < 16 && airplay.poll(ignored); ++count) {}
  }
  const auto json = output.str();
  std::ofstream report("/data/airplay-audio-state.json.tmp", std::ios::trunc);
  report << json; report.close();
  if (!report || std::rename("/data/airplay-audio-state.json.tmp", "/data/airplay-audio-state.json"))
    throw std::runtime_error("Could not record native audio observation");
  return json;
}
double BuzinNetwork::startAirPlayReceiver(bool audioMode, bool videoMode, AirPlayMirrorOptions options) {
  std::string identity;
  std::ifstream saved("/data/airplay-identity");
  if (saved) std::getline(saved, identity);
  if (identity.empty()) {
    std::random_device random;
    unsigned char bytes[6];
    for (auto& byte : bytes) byte = static_cast<unsigned char>(random());
    bytes[0] = (bytes[0] | 2) & 0xfe;
    char encoded[18];
    std::snprintf(encoded, sizeof(encoded), "%02x:%02x:%02x:%02x:%02x:%02x", bytes[0], bytes[1], bytes[2], bytes[3], bytes[4], bytes[5]);
    identity = encoded;
    std::ofstream output("/data/airplay-identity.tmp", std::ios::trunc);
    output << identity; output.close();
    if (!output || std::rename("/data/airplay-identity.tmp", "/data/airplay-identity") != 0)
      throw std::runtime_error("Could not save local AirPlay identity");
  }
  const auto advertisement = audioMode && videoMode
      ? readAirPlayAdvertisement(AirPlayAdvertisementPath) : AirPlayAdvertisement{};
  const auto port = airplay.start("/data/airplay.key", getReceiverName(), identity, false,
    audioMode ? &audio : nullptr, videoMode ? &video : nullptr, getConnectionApproval(), options,
    getNetworkRecovery(), readReceiverPort(AirPlayPortPath),
    (!audioMode && !videoMode) || getAllowNewAirPlaySender(), advertisement);
  videoModeActive = videoMode;
  combinedMode = audioMode && videoMode;
  musicVisible = false;
  std::ofstream report(videoMode ? "/data/airplay-video-port.json" : audioMode ? "/data/airplay-audio-port.json" : "/data/airplay-port.json", std::ios::trunc);
  report << "{\"port\":" << port;
  if (videoMode) {
    report << ",\"width\":" << options.width << ",\"height\":" << options.height
           << ",\"fps\":" << options.fps << ",\"startupCushionMs\":" << options.startupCushionMs
           << ",\"audioBufferPercentile\":" << options.audioBufferPercentile
           << ",\"hevc\":" << (options.hevc ? "true" : "false");
  }
  report << '}';
  report.close();
  if (!report) {airplay.stop(); throw std::runtime_error("Could not record AirPlay listener state");}
  return port;
}
void BuzinNetwork::stopAirPlayUrl() {
  airplay.stop();
  std::remove("/data/airplay-port.json");
  std::remove("/data/airplay-audio-port.json");
  std::remove("/data/airplay-video-port.json");
  const bool wasCombined = combinedMode;
  combinedMode = musicVisible = false;
  if (videoModeActive) {
    videoModeActive = false;
#if BUZIN_MEDIA_SAVING
    recording.stop();
#endif
    relaySender.stop();
    getAirPlayVideoState();
  }
  if (wasCombined) getAirPlayAudioState();
}
void BuzinNetwork::stopAirPlayUrlPlayback() {
  if (combinedMode) airplay.stopUrlPlayback();
}
void BuzinNetwork::updateAirPlayState(double position, double duration, double rate, bool ready) {
  airplay.updatePlayback(position, duration, rate, ready);
}
std::string BuzinNetwork::pollAirPlayApproval() {return airplay.pollApproval();}
void BuzinNetwork::answerAirPlayApproval(double requestId, bool allow) {airplay.answerApproval(requestId, allow);}
std::string BuzinNetwork::pollAirPlayCommand() {
  if (videoModeActive) getAirPlayVideoState();
  if (combinedMode && airplay.musicActive() != musicVisible) {
    musicVisible = !musicVisible;
    getAirPlayAudioState();
    return musicVisible ? "{\"kind\":\"music\",\"value\":1}" : "{\"kind\":\"music\",\"value\":0}";
  }
  if (!airplay.healthy()) throw std::runtime_error("AirPlay callback queue failed");
  AirPlayEvent event;
  for (int n = 0; n < 16 && airplay.poll(event); ++n) {
    const char* kind = nullptr;
    switch (event.kind) {
      case AirPlayEvent::Kind::PlayUrl: kind = "play"; break;
      case AirPlayEvent::Kind::UrlStop: kind = "urlStop"; break;
      case AirPlayEvent::Kind::MirrorUrl: kind = "mirror"; break;
      case AirPlayEvent::Kind::Seek: kind = "seek"; break;
      case AirPlayEvent::Kind::Rate: kind = "rate"; break;
      case AirPlayEvent::Kind::Volume: kind = "volume"; break;
      case AirPlayEvent::Kind::Pin: kind = "pin"; break;
      case AirPlayEvent::Kind::Stop: case AirPlayEvent::Kind::Reset: kind = "stop"; break;
      case AirPlayEvent::Kind::Audio: case AirPlayEvent::Kind::Video:
        throw std::runtime_error("AirPlay mirroring output is not available");
      default: continue;
    }
    std::string quoted = "\"";
    constexpr char hex[] = "0123456789abcdef";
    for (unsigned char c : event.url) {
      if (c == '"' || c == '\\') {quoted += '\\'; quoted += c;}
      else if (c < 32) {quoted += "\\u00"; quoted += hex[c >> 4]; quoted += hex[c & 15];}
      else quoted += c;
    }
    quoted += '"';
    std::ostringstream output; output.imbue(std::locale::classic());
    output << "{\"kind\":\"" << kind << "\",\"value\":" << event.value << ",\"url\":" << quoted << "}";
    return output.str();
  }
  return "";
}
std::string BuzinNetwork::startSubtitleUpload() {return subtitles.start();}
std::string BuzinNetwork::pollSubtitleUpload() {return subtitles.poll();}
void BuzinNetwork::stopSubtitleUpload() {subtitles.stop();}
double BuzinNetwork::startCastV2() {
  const auto port = castV2.start(getReceiverName(), "/data/cast-v2.pem", getConnectionApproval(), getNetworkRecovery());
  std::ofstream report("/data/cast-v2-port.json.tmp", std::ios::trunc);
  report << "{\"port\":" << port << '}';
  report.close();
  if (!report || std::rename("/data/cast-v2-port.json.tmp", "/data/cast-v2-port.json")) {
    std::remove("/data/cast-v2-port.json.tmp");
    stopCastV2();
    throw std::runtime_error("Could not record the Cast V2 listener");
  }
  return port;
}
void BuzinNetwork::stopCastV2() {
  castV2.stop();
  std::remove("/data/cast-v2-port.json");
}
std::string BuzinNetwork::pollCastV2() {return castV2.poll();}
void BuzinNetwork::sendCastV2(double client, std::string frame) {castV2.send(client, frame);}
void BuzinNetwork::disconnectCastV2(double client) {castV2.disconnect(client);}
void BuzinNetwork::answerCastV2Approval(double requestId, bool allow) {castV2.answerApproval(requestId, allow);}
double BuzinNetwork::startFCast() {
  const auto listeningPort = fcast.start(46899, false, getConnectionApproval());
  try {
    discovery.startFCast(static_cast<uint16_t>(listeningPort), getReceiverName(), getNetworkRecovery());
    return listeningPort;
  } catch (...) {
    fcast.stop();
    throw;
  }
}
void BuzinNetwork::stopFCast() {discovery.stop(); fcast.stop();}
std::string BuzinNetwork::pollFCastCommand() {return fcast.pollCommand();}
void BuzinNetwork::answerFCastApproval(double requestId, bool allow) {fcast.answerApproval(requestId, allow);}
bool BuzinNetwork::isFCastClient(double client) {return fcast.isClient(client);}
void BuzinNetwork::disconnectFCastClient(double client) {fcast.disconnect(client);}
void BuzinNetwork::fcastError(double client, std::string message) {fcast.error(client, message);}
void BuzinNetwork::updateFCastState(std::string playback, std::string volume) {fcast.update(playback, volume);}
// Retain the original path so an existing DLNA preference also applies to the other receivers.
bool BuzinNetwork::getConnectionApproval() {return readBooleanSetting("/data/dlna-approval", false);}
void BuzinNetwork::setConnectionApproval(bool enabled) {writeBooleanSetting("/data/dlna-approval", enabled);}
bool BuzinNetwork::getNetworkRecovery() {
  try {return readBooleanSetting(NetworkRecoveryPath, true);}
  catch (const std::runtime_error&) {return true;}
}
void BuzinNetwork::setNetworkRecovery(bool enabled) {writeBooleanSetting(NetworkRecoveryPath, enabled);}
void BuzinNetwork::answerDlnaApproval(double requestId, bool allow) {dlna.answerApproval(requestId, allow);}
std::string BuzinNetwork::startDlna() {
  const auto name = getReceiverName();
  const auto requireApproval = getConnectionApproval();
  const std::string path = "/data/dlna-uuid";
  std::ifstream input(path);
  std::string uuid;
  if (input) std::getline(input, uuid);
  static const std::regex identity("uuid:[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
  if (!std::regex_match(uuid, identity)) {
    std::random_device random;
    unsigned char bytes[16];
    for (auto& byte : bytes) byte = static_cast<unsigned char>(random());
    bytes[6] = (bytes[6] & 15) | 0x40;
    bytes[8] = (bytes[8] & 63) | 0x80;
    std::ostringstream generated;
    generated << "uuid:" << std::hex << std::setfill('0');
    for (size_t i = 0; i < sizeof(bytes); ++i) {
      if (i == 4 || i == 6 || i == 8 || i == 10) generated << '-';
      generated << std::setw(2) << static_cast<unsigned>(bytes[i]);
    }
    uuid = generated.str();
    const auto temporary = path + ".tmp";
    std::ofstream output(temporary, std::ios::trunc);
    output << uuid;
    output.close();
    if (!output || std::rename(temporary.c_str(), path.c_str()) != 0) {
      std::remove(temporary.c_str());
      throw std::runtime_error("Could not save DLNA identity");
    }
  }
  const auto port = dlna.start(uuid, false, requireApproval);
  try {
    std::ofstream report("/data/dlna-port.json", std::ios::trunc);
    report << "{\"port\":" << port << '}';
    report.close();
    if (!report) throw std::runtime_error("Could not record DLNA listener state");
    std::ostringstream info;
    info << "{\"port\":" << port << ",\"uuid\":" << std::quoted(uuid) << ",\"name\":" << std::quoted(name) << '}';
    return info.str();
  } catch (...) {
    stopDlna();
    throw;
  }
}
void BuzinNetwork::stopDlna() {
  dlna.stop();
  std::remove("/data/dlna-port.json");
}
std::string BuzinNetwork::pollDlnaRequest() {return dlna.poll();}
void BuzinNetwork::respondDlna(double requestId, double status, std::string body) {
  dlna.respond(requestId, status, std::move(body));
}
void BuzinNetwork::publishDlnaEvents(std::string transport, std::string rendering, std::string connection) {
  dlna.publish(std::move(transport), std::move(rendering), std::move(connection));
}
std::string BuzinNetwork::getReport() {
  auto report = runNetworkProbe();
  report.pop_back();
  report += "," + runAirPlayCoreProbe().substr(1);
  // Only boolean diagnostic outcomes; no addresses or user content are saved.
  std::ofstream output("/data/network-probe.json", std::ios::trunc);
  output << report << '\n';
  output.close();
  if (!output) throw std::runtime_error("Could not save network diagnostic");
  return report;
}
std::string BuzinNetwork::recordMediaCapabilities(double h264, double hevc, double aac) {
  // Counts come from the public system media descriptor; persist no content.
  for (const double count : {h264, hevc, aac}) {
    if (!std::isfinite(count) || count < 0 || std::floor(count) != count ||
        count > std::numeric_limits<int>::max()) {
      throw std::invalid_argument("Invalid media capability count");
    }
  }
  const auto report = "{\"h264Decoders\":" + std::to_string(static_cast<int>(h264)) +
      ",\"hevcDecoders\":" + std::to_string(static_cast<int>(hevc)) +
      ",\"aacDecoders\":" + std::to_string(static_cast<int>(aac)) + "}";
  std::ofstream output("/data/media-capabilities.json", std::ios::trunc);
  output << report << '\n';
  output.close();
  if (!output) throw std::runtime_error("Could not save media diagnostic");
  return report;
}
void BuzinNetwork::recordVideoPlaybackQuality(double total, double dropped, bool attached) {
  const bool available = total != -1 || dropped != -1;
  if (available && (!std::isfinite(total) || !std::isfinite(dropped) || total < 0 || total > 4294967295.0 ||
      dropped < 0 || dropped > total || total != std::floor(total) || dropped != std::floor(dropped)))
    throw std::invalid_argument("Invalid video quality observation");
  std::ofstream output("/data/video-quality.json.tmp",std::ios::trunc);
  output.imbue(std::locale::classic());
  output << "{\"available\":" << (available ? "true" : "false") << ",\"attached\":" << (attached ? "true" : "false")
    << ",\"total\":" << total << ",\"dropped\":" << dropped << "}\n";
  output.close();
  if (!output || std::rename("/data/video-quality.json.tmp","/data/video-quality.json"))
    throw std::runtime_error("Could not save video quality observation");
}
void BuzinNetwork::recordPlaybackState(std::string state, double seconds) {
  if (state != "loading" && state != "playing" && state != "paused" &&
      state != "ended" && state != "error" && state != "stopped" && state != "released") {
    throw std::invalid_argument("Invalid playback state");
  }
  if (!std::isfinite(seconds) || seconds < 0) {
    throw std::invalid_argument("Invalid playback observation");
  }
  std::ofstream output("/data/playback-state.json.tmp", std::ios::trunc);
  output.imbue(std::locale::classic());
  output << "{\"state\":\"" << state << "\",\"seconds\":" << seconds
         << "}\n";
  output.close();
  if (!output || std::rename("/data/playback-state.json.tmp", "/data/playback-state.json") != 0) {
    throw std::runtime_error("Could not save playback observation");
  }
}

}
