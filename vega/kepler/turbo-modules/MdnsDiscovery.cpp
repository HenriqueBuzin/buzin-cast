#include "MdnsDiscovery.h"
#include "ReceiverSettings.h"

#include <arpa/inet.h>
#include <cerrno>
#include <chrono>
#include <cstdio>
#include <cstring>
#include <ifaddrs.h>
#include <net/if.h>
#include <netinet/in.h>
#include <poll.h>
#include <random>
#include <stdexcept>
#include <string_view>
#include <utility>
#include <sys/socket.h>
#include <unistd.h>
#include <vector>

namespace {
constexpr uint32_t MdnsGroup = 0xe00000fb; // 224.0.0.251
constexpr uint16_t MdnsPort = 5353;
constexpr uint32_t RecordTtl = 120;
constexpr auto AnnounceInterval = std::chrono::seconds(60);
constexpr auto InterfaceInterval = std::chrono::seconds(1);
using Clock = std::chrono::steady_clock;

void u16(std::vector<uint8_t>& out, uint16_t value) {
  out.push_back(static_cast<uint8_t>(value >> 8));
  out.push_back(static_cast<uint8_t>(value));
}
void u32(std::vector<uint8_t>& out, uint32_t value) {
  out.push_back(static_cast<uint8_t>(value >> 24));
  out.push_back(static_cast<uint8_t>(value >> 16));
  out.push_back(static_cast<uint8_t>(value >> 8));
  out.push_back(static_cast<uint8_t>(value));
}
void name(std::vector<uint8_t>& out, const std::string& fqdn) {
  size_t begin = 0;
  while (begin < fqdn.size()) {
    const auto end = fqdn.find('.', begin);
    const auto length = (end == std::string::npos ? fqdn.size() : end) - begin;
    if (!length || length > 63) throw std::invalid_argument("Invalid DNS label");
    out.push_back(static_cast<uint8_t>(length));
    out.insert(out.end(), fqdn.begin() + begin, fqdn.begin() + begin + length);
    if (end == std::string::npos) { begin = fqdn.size(); break; }
    begin = end + 1;
  }
  out.push_back(0);
}
void record(std::vector<uint8_t>& out, const std::string& owner, uint16_t type,
            uint16_t klass, uint32_t ttl, const std::vector<uint8_t>& data) {
  name(out, owner);
  u16(out, type);
  u16(out, klass);
  u32(out, ttl);
  if (data.size() > UINT16_MAX) throw std::invalid_argument("DNS record too large");
  u16(out, static_cast<uint16_t>(data.size()));
  out.insert(out.end(), data.begin(), data.end());
}
struct LanInterface {
  uint32_t address = 0;
  unsigned index = 0;
  bool operator==(const LanInterface&) const = default;
};

LanInterface lanInterface(LanInterface current) {
  ifaddrs* interfaces = nullptr;
  if (getifaddrs(&interfaces) != 0) return {};
  LanInterface selected;
  for (auto* item = interfaces; item; item = item->ifa_next) {
    if (!item->ifa_addr || item->ifa_addr->sa_family != AF_INET ||
        (item->ifa_flags & IFF_LOOPBACK) || !(item->ifa_flags & IFF_UP) ||
        !(item->ifa_flags & IFF_RUNNING) || !(item->ifa_flags & IFF_MULTICAST)) continue;
    const LanInterface candidate{reinterpret_cast<sockaddr_in*>(item->ifa_addr)->sin_addr.s_addr,
                                 if_nametoindex(item->ifa_name)};
    if (!candidate.address || !candidate.index) continue;
    if (candidate == current) {
      selected = candidate;
      break;
    }
    if (!selected.address) selected = candidate;
  }
  freeifaddrs(interfaces);
  return selected;
}

int openMulticast(LanInterface network) {
  const int fd = socket(AF_INET, SOCK_DGRAM, 0);
  if (fd < 0) return -1;
  const int yes = 1;
  const unsigned char ttl = 255;
  sockaddr_in local{};
  local.sin_family = AF_INET;
  local.sin_port = htons(MdnsPort);
  local.sin_addr.s_addr = htonl(INADDR_ANY);
#ifdef __linux__
  ip_mreqn outgoing{};
  outgoing.imr_address.s_addr = network.address;
  outgoing.imr_ifindex = static_cast<int>(network.index);
  auto membership = outgoing;
  membership.imr_multiaddr.s_addr = htonl(MdnsGroup);
#else
  in_addr outgoing{network.address};
  ip_mreq membership{{htonl(MdnsGroup)}, outgoing};
#endif
  if (setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &yes, sizeof(yes)) != 0 ||
      setsockopt(fd, SOL_SOCKET, SO_REUSEPORT, &yes, sizeof(yes)) != 0 ||
      bind(fd, reinterpret_cast<const sockaddr*>(&local), sizeof(local)) != 0 ||
      setsockopt(fd, IPPROTO_IP, IP_ADD_MEMBERSHIP, &membership, sizeof(membership)) != 0 ||
      setsockopt(fd, IPPROTO_IP, IP_MULTICAST_IF, &outgoing, sizeof(outgoing)) != 0 ||
      setsockopt(fd, IPPROTO_IP, IP_MULTICAST_TTL, &ttl, sizeof(ttl)) != 0) {
    close(fd);
    return -1;
  }
  return fd;
}

std::vector<uint8_t> announcement(const MdnsDiscovery::Service& service,
                                 const std::string& host, uint32_t address,
                                 uint32_t ttl) {
  std::vector<uint8_t> out(12, 0);
  out[2] = 0x84; // authoritative mDNS response
  out[3] = 0x00;
  out[7] = 4; // PTR, SRV, TXT and A answers

  std::vector<uint8_t> ptr;
  const auto instance = service.instance + "." + service.type;
  name(ptr, instance);
  record(out, service.type, 12, 1, ttl, ptr);

  std::vector<uint8_t> srv;
  u16(srv, 0); u16(srv, 0); u16(srv, service.port);
  name(srv, host);
  record(out, instance, 33, 0x8001, ttl, srv); // cache-flush SRV

  record(out, instance, 16, 0x8001, ttl, service.txt); // cache-flush TXT

  std::vector<uint8_t> ipv4(4);
  std::memcpy(ipv4.data(), &address, ipv4.size());
  record(out, host, 1, 0x8001, ttl, ipv4); // cache-flush A
  if (out.size() > 1400) throw std::runtime_error("mDNS packet too large");
  return out;
}

// Read DNS names, including compressed names. Bound pointer traversal to reject cycles.
bool dnsName(const uint8_t* packet, size_t length, size_t& cursor, std::string& result) {
  size_t position = cursor;
  bool jumped = false;
  for (size_t hops = 0; hops < 128; ++hops) {
    if (position >= length) return false;
    const auto label = packet[position++];
    if ((label & 0xc0) == 0xc0) {
      if (position >= length) return false;
      const size_t target = ((label & 0x3f) << 8) | packet[position++];
      if (!jumped) cursor = position;
      jumped = true;
      // DNS compression references prior names only.
      if (target >= position - 2) return false;
      position = target;
      continue;
    }
    if (label & 0xc0 || position + label > length) return false;
    if (!label) {
      if (!jumped) cursor = position;
      return true;
    }
    if (!result.empty()) result += '.';
    for (size_t n = 0; n < label; ++n) {
      auto c = packet[position++];
      if (c >= 'A' && c <= 'Z') c += 'a' - 'A';
      result += static_cast<char>(c);
    }
    if (result.size() > 253) return false;
  }
  return false;
}

bool asksForService(const uint8_t* packet, size_t length,
                  const MdnsDiscovery::Service& service, const std::string& host) {
  if (length < 12 || (packet[2] & 0xf8) || (packet[3] & 0x0f)) return false;
  const size_t count = (packet[4] << 8) | packet[5];
  if (count > 64) return false;
  size_t cursor = 12;
  bool matched = false;
  std::string lowerService = service.instance + "." + service.type;
  for (auto& c : lowerService) if (c >= 'A' && c <= 'Z') c += 'a' - 'A';
  for (size_t q = 0; q < count; ++q) {
    std::string question;
    if (!dnsName(packet, length, cursor, question) || cursor + 4 > length) return false;
    const auto type = (packet[cursor] << 8) | packet[cursor + 1];
    const auto klass = ((packet[cursor + 2] << 8) | packet[cursor + 3]) & 0x7fff;
    cursor += 4;
    if (klass != 1 && klass != 255) continue;
    matched |= (question == service.type && (type == 12 || type == 255)) ||
        (question == lowerService && (type == 16 || type == 33 || type == 255)) ||
        (question == host && (type == 1 || type == 255));
  }
  return matched;
}

uint16_t senderPort(const uint8_t* packet, size_t length, uint16_t id, const std::string& service) {
  if (length < 12) return 0;
  const auto word = [packet](size_t pos) {return (packet[pos] << 8) | packet[pos + 1];};
  if (word(0) != id || (word(2) & 0xfa0f) != 0x8000 || word(4) != 1) return 0;
  const size_t records = word(6) + word(8) + word(10);
  if (records > 64) return 0;
  size_t cursor = 12;
  std::string question;
  if (!dnsName(packet, length, cursor, question) || cursor + 4 > length ||
      question != service || word(cursor) != 33 || word(cursor + 2) != 1) return 0;
  cursor += 4;
  uint16_t port = 0;
  for (size_t index = 0; index < records; ++index) {
    std::string owner;
    if (!dnsName(packet, length, cursor, owner) || cursor + 10 > length) return 0;
    const auto type = word(cursor), klass = word(cursor + 2) & 0x7fff;
    const bool live = word(cursor + 4) || word(cursor + 6);
    const auto end = cursor + 10 + word(cursor + 8);
    cursor += 10;
    if (end > length) return 0;
    if (owner == service && type == 33 && klass == 1 && live) {
      if (end - cursor < 7) return 0;
      const auto value = word(cursor + 4);
      cursor += 6;
      std::string host;
      if (!dnsName(packet, length, cursor, host) || cursor != end || host.empty() ||
          !value || (port && port != value)) return 0;
      port = static_cast<uint16_t>(value);
    }
    cursor = end;
  }
  return port;
}
}

MdnsDiscovery::~MdnsDiscovery() { stop(); }

uint16_t MdnsDiscovery::resolveSenderPort(const std::string& service, uint32_t local, uint32_t peer,
                                          const std::function<bool()>& cancelled) {
  if (cancelled()) return 0;
  sockaddr_in source{};
  source.sin_family = AF_INET;
  source.sin_addr.s_addr = local;
  sockaddr_in destination{};
  destination.sin_family = AF_INET;
  destination.sin_addr.s_addr = peer;
  destination.sin_port = htons(MdnsPort);

  const auto id = static_cast<uint16_t>(std::random_device{}());
  std::vector<uint8_t> query;
  u16(query, id);
  query.resize(12);
  query[5] = 1;
  name(query, service);
  u16(query, 33);
  u16(query, 1);

  struct Socket {int fd; ~Socket() {if (fd >= 0) close(fd);}};
  const Socket socketHandle{socket(AF_INET, SOCK_DGRAM, 0)};
  const int fd = socketHandle.fd;
  if (fd < 0 || bind(fd, reinterpret_cast<const sockaddr*>(&source), sizeof(source))) return 0;
  const auto sendQuery = [&] {
    return sendto(fd, query.data(), query.size(), MSG_DONTWAIT,
                  reinterpret_cast<const sockaddr*>(&destination), sizeof(destination));
  };
  // The ephemeral source port requests a legacy unicast response (RFC 6762 §6.7).
  sendQuery();
  if ((ntohl(peer) >> 24) != 127) {
    const unsigned char ttl = 255;
    const in_addr outgoing{local};
    if (!setsockopt(fd, IPPROTO_IP, IP_MULTICAST_IF, &outgoing, sizeof(outgoing)) &&
        !setsockopt(fd, IPPROTO_IP, IP_MULTICAST_TTL, &ttl, sizeof(ttl))) {
      destination.sin_addr.s_addr = htonl(MdnsGroup);
      sendQuery();
    }
  }
  const auto deadline = Clock::now() + std::chrono::milliseconds(850);
  while (!cancelled() && Clock::now() < deadline) {
    pollfd item{fd, POLLIN, 0};
    if (poll(&item, 1, 50) < 0 && errno != EINTR) return 0;
    if (item.revents & (POLLERR | POLLHUP | POLLNVAL)) return 0;
    if (!(item.revents & POLLIN)) continue;
    uint8_t reply[1500];
    sockaddr_in sender{};
    socklen_t fromLength = sizeof(sender);
    const auto size = recvfrom(fd, reply, sizeof(reply), MSG_DONTWAIT | MSG_TRUNC,
        reinterpret_cast<sockaddr*>(&sender), &fromLength);
    if (size <= 0 || static_cast<size_t>(size) > sizeof(reply) || sender.sin_family != AF_INET ||
        sender.sin_addr.s_addr != peer || sender.sin_port != htons(MdnsPort)) continue;
    if (const auto port = senderPort(reply, static_cast<size_t>(size), id, service)) return port;
  }
  return 0;
}

void MdnsDiscovery::startFCast(uint16_t tcpPort, const std::string& receiverName, bool recoverNetwork) {
  validateReceiverName(receiverName);
  std::random_device random;
  char suffix[7];
  std::snprintf(suffix, sizeof(suffix), "%06x", random() & 0xffffff);
  std::vector<uint8_t> txt;
  for (const std::string_view value : {"v=2", "appName=Buzin Cast"}) {
    txt.push_back(static_cast<uint8_t>(value.size()));
    txt.insert(txt.end(), value.begin(), value.end());
  }
  start(std::string("buzincast-") + suffix + ".local", {{
      receiverName + "-" + suffix, "_fcast._tcp.local", tcpPort, std::move(txt),
  }}, recoverNetwork);
}

void MdnsDiscovery::start(const std::string& host, std::vector<Service> definitions, bool recoverNetwork) {
  if (worker.joinable()) throw std::runtime_error("mDNS discovery already started");
  if (definitions.empty()) throw std::invalid_argument("Missing mDNS services");
  for (const auto& service : definitions) {
    if (!service.port || service.instance.empty() || service.instance.find('.') != std::string::npos)
      throw std::invalid_argument("Invalid mDNS service");
    // Validate the service and bound the packet independently of network readiness.
    announcement(service, host, 0, RecordTtl);
  }
  hostName = host;
  services = std::move(definitions);
  active = true;
  try { worker = std::thread([this, recoverNetwork] { run(recoverNetwork); }); }
  catch (...) { stop(); throw; }
}

void MdnsDiscovery::stop() noexcept {
  active = false;
  if (worker.joinable()) worker.join();
  services.clear();
}

void MdnsDiscovery::run(bool recoverNetwork) noexcept {
  struct Packets {std::vector<uint8_t> records, goodbye;};
  std::vector<Packets> packets;
  LanInterface boundNetwork;
  int fd = -1;
  sockaddr_in multicast{};
  multicast.sin_family = AF_INET;
  multicast.sin_port = htons(MdnsPort);
  multicast.sin_addr.s_addr = htonl(MdnsGroup);
  auto sendRecords = [&](const std::vector<uint8_t>& packet) {
    return sendto(fd, packet.data(), packet.size(), 0,
        reinterpret_cast<const sockaddr*>(&multicast), sizeof(multicast)) ==
        static_cast<ssize_t>(packet.size());
  };
  auto withdraw = [&] {
    published = false;
    if (fd >= 0) {
      for (const auto& packet : packets) sendRecords(packet.goodbye);
      close(fd);
      fd = -1;
    }
    packets.clear();
    boundNetwork = {};
  };
  auto announce = [&] {
    for (const auto& packet : packets) {
      if (!sendRecords(packet.records)) return false;
    }
    return true;
  };

  auto nextInterfaceCheck = Clock::now();
  auto nextAnnouncement = Clock::time_point::max();
  bool mayBind = true;
  try {
    while (active && (mayBind || fd >= 0)) {
      const auto now = Clock::now();
      if (now >= nextInterfaceCheck) {
        nextInterfaceCheck = now + InterfaceInterval;
        const auto network = lanInterface(boundNetwork);
        if (network != boundNetwork) {
          withdraw();
          if (mayBind && network.address) {
            fd = openMulticast(network);
            if (fd >= 0) {
              for (const auto& service : services) {
                packets.push_back({announcement(service, hostName, network.address, RecordTtl),
                                   announcement(service, hostName, network.address, 0)});
              }
              if (announce()) {
                boundNetwork = network;
                published = true;
                nextAnnouncement = now + AnnounceInterval;
              } else {
                withdraw();
              }
            }
          }
        }
        // Always attempt initial discovery. With recovery disabled, keep the
        // original publication until it is lost and leave the listener open.
        mayBind = recoverNetwork;
      }

      if (fd >= 0 && now >= nextAnnouncement) {
        if (!announce()) withdraw();
        nextAnnouncement = now + AnnounceInterval;
      }
      pollfd item{fd, POLLIN, 0};
      const auto ready = poll(&item, 1, 250);
      if (!active) break;
      if (ready < 0) {
        if (errno != EINTR) withdraw();
        continue;
      }
      if (item.revents & (POLLERR | POLLHUP | POLLNVAL)) {
        withdraw();
        continue;
      }
      if (!(item.revents & POLLIN)) continue;

      uint8_t packet[1500];
      sockaddr_in peer{};
      socklen_t peerLength = sizeof(peer);
      const auto size = recvfrom(fd, packet, sizeof(packet), MSG_DONTWAIT,
          reinterpret_cast<sockaddr*>(&peer), &peerLength);
      if (size <= 0 || peer.sin_port != htons(MdnsPort)) continue;
      for (size_t i = 0; i < services.size(); ++i) {
        if (asksForService(packet, static_cast<size_t>(size), services[i], hostName) &&
            !sendRecords(packets[i].records)) {
          withdraw();
          break;
        }
      }
    }
  } catch (...) {
    // Report discovery as unavailable without terminating the media receiver.
  }
  withdraw();
}
