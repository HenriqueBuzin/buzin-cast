#include "AirPlayRemote.h"
#include "AirPlayVolumeDrive.h"
#include "MdnsDiscovery.h"

#include <algorithm>
#include <arpa/inet.h>
#include <atomic>
#include <cerrno>
#include <chrono>
#include <condition_variable>
#include <deque>
#include <fcntl.h>
#include <mutex>
#include <optional>
#include <poll.h>
#include <string>
#include <sys/socket.h>
#include <thread>
#include <unistd.h>

namespace {
using Clock = std::chrono::steady_clock;
using namespace std::chrono_literals;
constexpr std::string_view Actions[] = {
  "play", "pause", "playpause", "previtem", "nextitem", "volumedown", "volumeup",
};

struct Sender {
  uint32_t local, peer;
  std::string service, token;
  bool operator==(const Sender&) const = default;
};

struct Socket {
  int fd = socket(AF_INET, SOCK_STREAM, 0);
  ~Socket() {if (fd >= 0) close(fd);}
};

bool waitFor(int fd, short events, Clock::time_point deadline, const auto& cancelled) {
  while (!cancelled() && Clock::now() < deadline) {
    pollfd item{fd, events, 0};
    const auto result = poll(&item, 1, 50);
    if (item.revents & events) return !cancelled();
    if (result > 0 || (result < 0 && errno != EINTR)) return false;
  }
  return false;
}

bool sendCommand(const Sender& sender, uint16_t port, std::string_view action, const auto& cancelled) {
  char peerText[INET_ADDRSTRLEN];
  const in_addr peerAddress{sender.peer};
  if (!inet_ntop(AF_INET, &peerAddress, peerText, sizeof(peerText))) return false;
  const std::string request = "GET /ctrl-int/1/" + std::string(action) + " HTTP/1.1\r\nHost: " +
      peerText + ":" + std::to_string(port) + "\r\nActive-Remote: " + sender.token +
      "\r\nConnection: close\r\n\r\n";
  const Socket handle;
  const int fd = handle.fd;
  if (fd < 0 || fcntl(fd, F_SETFL, O_NONBLOCK) < 0 || cancelled()) return false;
  sockaddr_in local{};
  local.sin_family = AF_INET;
  local.sin_addr.s_addr = sender.local;
  if (bind(fd, reinterpret_cast<const sockaddr*>(&local), sizeof(local)) < 0) return false;
#ifdef SO_NOSIGPIPE
  const int yes = 1;
  if (setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &yes, sizeof(yes)) != 0) return false;
#endif
  sockaddr_in peer{};
  peer.sin_family = AF_INET;
  peer.sin_addr = peerAddress;
  peer.sin_port = htons(port);
  const auto deadline = Clock::now() + 2s;
  if (connect(fd, reinterpret_cast<const sockaddr*>(&peer), sizeof(peer)) < 0) {
    if (errno != EINPROGRESS || !waitFor(fd, POLLOUT, deadline, cancelled)) return false;
    int error = 0;
    socklen_t length = sizeof(error);
    if (getsockopt(fd, SOL_SOCKET, SO_ERROR, &error, &length) || error) return false;
  }

  for (size_t offset = 0; offset < request.size();) {
    if (!waitFor(fd, POLLOUT, deadline, cancelled)) return false;
#ifdef MSG_NOSIGNAL
    constexpr int flags = MSG_NOSIGNAL;
#else
    constexpr int flags = 0;
#endif
    const auto sent = send(fd, request.data() + offset, request.size() - offset, flags);
    if (sent < 0 && (errno == EINTR || errno == EAGAIN || errno == EWOULDBLOCK)) continue;
    if (sent <= 0) return false;
    offset += static_cast<size_t>(sent);
  }

  std::string response;
  while (response.size() < 1024 && waitFor(fd, POLLIN, deadline, cancelled)) {
    char buffer[256];
    const auto count = recv(fd, buffer, sizeof(buffer), 0);
    if (count < 0 && (errno == EINTR || errno == EAGAIN || errno == EWOULDBLOCK)) continue;
    if (count <= 0) break;
    response.append(buffer, static_cast<size_t>(count));
    const auto end = response.find("\r\n");
    if (end == std::string::npos) continue;
    // Read just the status line. Redirects do not forward the session header.
    return end >= 12 && (response.starts_with("HTTP/1.0 2") || response.starts_with("HTTP/1.1 2")) &&
        response[10] >= '0' && response[10] <= '9' && response[11] >= '0' && response[11] <= '9' &&
        (end == 12 || response[12] == ' ');
  }
  return false;
}
}

struct AirPlayRemote::Impl {
  mutable std::mutex mutex;
  std::condition_variable changed;
  std::atomic<uint64_t> generation{0};
  std::optional<Sender> sender;
  std::deque<std::string_view> commands;
  AirPlayVolumeDrive volume;
  uint16_t port = 0;
  bool failed = false;
  bool stopping = true;
  std::thread worker;

  void resetLocked() {
    ++generation;
    sender.reset();
    commands.clear();
    volume.cancel();
    port = 0;
    failed = false;
    changed.notify_all();
  }

  void run() {
    std::unique_lock lock(mutex);
    while (!stopping) {
      if (volume.expire(Clock::now())) failed = true;
      if (!sender || (port && commands.empty() && !volume.ready())) {
        if (volume.waiting()) changed.wait_until(lock, volume.deadline());
        else changed.wait(lock);
        continue;
      }
      const Sender target = *sender;
      const auto session = generation.load();
      const auto cancelled = [&] {return generation.load() != session;};
      const auto destination = port;
      std::string_view command;
      const bool adjusting = destination && commands.empty();
      if (adjusting) {
        command = volume.take(Clock::now()) > 0 ? "volumeup" : "volumedown";
      } else if (destination) {
        command = commands.front();
        commands.pop_front();
      }
      lock.unlock();
      uint16_t resolved = 0;
      bool sent = false;
      try {
        if (destination) sent = sendCommand(target, destination, command, cancelled);
        else resolved = MdnsDiscovery::resolveSenderPort(target.service, target.local, target.peer, cancelled);
      } catch (...) { /* An optional sender control cannot interrupt playback. */ }
      lock.lock();
      if (cancelled()) continue;
      if (destination) {
        if (adjusting && !sent) volume.cancel();
        failed = !sent;
      } else {
        port = resolved;
        if (!port) changed.wait_for(lock, 2s, cancelled);
      }
    }
  }
};

AirPlayRemote::AirPlayRemote() : impl(std::make_unique<Impl>()) {}
AirPlayRemote::~AirPlayRemote() {stop();}

void AirPlayRemote::start() {
  std::lock_guard lock(impl->mutex);
  impl->stopping = false;
}

void AirPlayRemote::update(uint32_t local, uint32_t peer, const char* id, const char* token) {
  Sender target{local, peer, "itunes_ctrl_" + std::string(id) + "._dacp._tcp.local", token};
  for (auto& letter : target.service) if (letter >= 'A' && letter <= 'Z') letter += 'a' - 'A';
  std::lock_guard lock(impl->mutex);
  if (impl->stopping || impl->sender == target) return;
  if (!impl->worker.joinable()) {
    impl->worker = std::thread([state = impl.get()] {
      try {state->run();} catch (...) {
        std::lock_guard lock(state->mutex);
        state->stopping = true;
        state->resetLocked();
      }
    });
  }
  impl->resetLocked();
  impl->sender = std::move(target);
}

void AirPlayRemote::reset() noexcept {
  std::lock_guard lock(impl->mutex);
  impl->resetLocked();
}

void AirPlayRemote::stop() noexcept {
  {
    std::lock_guard lock(impl->mutex);
    impl->stopping = true;
    impl->resetLocked();
  }
  if (impl->worker.joinable()) impl->worker.join();
}

bool AirPlayRemote::send(std::string_view action, uint64_t generation) {
  const auto* command = std::find(std::begin(Actions), std::end(Actions), action);
  if (command == std::end(Actions)) return false;
  std::lock_guard lock(impl->mutex);
  if (!impl->port || impl->commands.size() >= 8 || (generation && generation != impl->generation.load())) return false;
  if (action == "volumeup" || action == "volumedown") impl->volume.cancel();
  impl->commands.push_back(*command);
  impl->failed = false;
  impl->changed.notify_one();
  return true;
}

bool AirPlayRemote::requestVolume(int percent, uint64_t generation, double currentDb) {
  std::lock_guard lock(impl->mutex);
  if (!impl->port || !generation || generation != impl->generation.load() || percent < 0 || percent > 100) return false;
  impl->volume.request(percent, currentDb);
  impl->failed = false;
  impl->changed.notify_one();
  return true;
}

void AirPlayRemote::observeVolume(double db) {
  std::lock_guard lock(impl->mutex);
  if (impl->volume.target() < 0) return;
  if (impl->volume.expire(Clock::now())) impl->failed = true;
  else impl->volume.observe(db);
  impl->changed.notify_one();
}

void AirPlayRemote::cancelVolume() {
  std::lock_guard lock(impl->mutex);
  impl->volume.cancel();
  impl->changed.notify_one();
}

AirPlayRemote::State AirPlayRemote::state() const {
  std::lock_guard lock(impl->mutex);
  return {impl->port != 0, impl->failed, impl->generation.load(), impl->volume.target()};
}
