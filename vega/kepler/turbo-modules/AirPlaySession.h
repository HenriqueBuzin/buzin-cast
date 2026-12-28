#pragma once

#include "AirPlayAdvertisement.h"
#include "AirPlayRemote.h"
#include <cstdint>
#include <memory>
#include <string>
#include <vector>

class AirPlayAudioWorker;
class AirPlayVideoWorker;

struct AirPlayMirrorOptions {
  int width = 1920, height = 1080, fps = 30, startupCushionMs = 0, audioBufferPercentile = 0;
  bool hevc = false;
};

struct AirPlayEvent {
  enum class Kind {Audio, Video, PlayUrl, MirrorUrl, Seek, Rate, Volume, Pin, Stop, UrlStop, FlushAudio, FlushVideo, Reset, Feedback, Ready};
  Kind kind = Kind::Stop;
  int codec = 0;
  uint64_t localTime = 0;
  uint64_t remoteTime = 0;
  double value = 0;
  std::string url;
  std::vector<uint8_t> bytes;
};

// Owns UxPlay, bounded callback queues, and DNS-SD for LAN media sessions.
class AirPlaySession {
public:
  AirPlaySession();
  ~AirPlaySession();
  AirPlaySession(const AirPlaySession&) = delete;
  AirPlaySession& operator=(const AirPlaySession&) = delete;
  uint16_t start(const std::string& keyPath, const std::string& name,
                 const std::string& identity, bool loopbackOnly = true,
                 AirPlayAudioWorker* audio = nullptr, AirPlayVideoWorker* video = nullptr,
                 bool requireApproval = false, AirPlayMirrorOptions options = {}, bool recoverNetwork = true,
                 uint16_t requestedPort = 0, bool allowNewSender = true,
                 AirPlayAdvertisement advertisement = {});
  void stop() noexcept;
  void setApprovalPromptAvailable(bool available);
  std::string pollApproval();
  std::string pollNowPlaying();
  AirPlayRemote::State remoteState() const;
  bool sendAudioCommand(std::string_view action, uint64_t generation = 0);
  bool setSenderVolume(int percent, uint64_t generation);
  void answerApproval(double requestId, bool allow);
  bool poll(AirPlayEvent& event);
  double volumeDb() const;
  bool musicActive() const;
  bool healthy() const;
  bool advertising() const noexcept;
  // Release the URL delivered to the combined receiver, leaving pairing active.
  void stopUrlPlayback();
  void updatePlayback(double position, double duration, double rate, bool ready);
private:
  struct Impl;
  std::unique_ptr<Impl> impl;
};
