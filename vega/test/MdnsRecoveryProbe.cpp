// Development-only test. The publisher uses real sockets and the probe changes
// only which of the device's existing interfaces the publisher can see.
#include <algorithm>
#include <iostream>
#include "../kepler/turbo-modules/MdnsDiscovery.cpp"

namespace {
enum class Network {Unavailable, Lan, Loopback};
std::atomic<Network> visibleNetwork{Network::Unavailable};
const std::string testHost = "buzincast-recovery-probe.local";

void check(bool condition, const char* failure) {
  if (!condition) throw std::runtime_error(failure);
}

struct Socket {
  int fd;
  ~Socket() { if (fd >= 0) close(fd); }
};

bool observe(int socket, uint32_t address, uint32_t ttl,
             std::chrono::milliseconds timeout = std::chrono::seconds(5)) {
  const std::vector<uint8_t> data(reinterpret_cast<const uint8_t*>(&address),
                                 reinterpret_cast<const uint8_t*>(&address) + sizeof(address));
  std::vector<uint8_t> expected;
  record(expected, testHost, 1, 0x8001, ttl, data);
  const auto deadline = Clock::now() + timeout;
  while (Clock::now() < deadline) {
    pollfd ready{socket, POLLIN, 0};
    if (poll(&ready, 1, 200) <= 0) continue;
    uint8_t packet[1500];
    const auto length = recv(socket, packet, sizeof(packet), MSG_DONTWAIT);
    if (length > 12 && (packet[2] & 0x80) &&
        std::search(packet, packet + length, expected.begin(), expected.end()) != packet + length) {
      return true;
    }
  }
  return false;
}
}

extern "C" int __real_getifaddrs(ifaddrs** interfaces);
extern "C" int __wrap_getifaddrs(ifaddrs** interfaces) {
  const auto result = __real_getifaddrs(interfaces);
  if (result != 0) return result;
  const auto network = visibleNetwork.load();
  for (auto* item = *interfaces; item; item = item->ifa_next) {
    const bool loopback = item->ifa_flags & IFF_LOOPBACK;
    if (network == Network::Loopback && loopback) {
      item->ifa_flags &= ~IFF_LOOPBACK;
      item->ifa_flags |= IFF_MULTICAST;
    } else if (network != Network::Lan || loopback) {
      item->ifa_flags &= ~IFF_UP;
    }
  }
  return result;
}

int main() {
  try {
    visibleNetwork = Network::Lan;
    const auto lan = lanInterface({});
    visibleNetwork = Network::Loopback;
    const auto loopback = lanInterface({});
    check(lan.address && loopback.address && lan != loopback, "Two test interfaces are required");
    const Socket watchLan{openMulticast(lan)}, watchLoopback{openMulticast(loopback)};
    check(watchLan.fd >= 0 && watchLoopback.fd >= 0, "Could not join test multicast groups");

    MdnsDiscovery discovery;
    const std::vector<MdnsDiscovery::Service> services{
      {"Buzin-recovery-probe", "_buzin-recovery._tcp.local", 41555, {3, 'v', '=', '1'}},
    };
    visibleNetwork = Network::Unavailable;
    discovery.start(testHost, services);
    check(!discovery.running(), "Published before the network became available");

    visibleNetwork = Network::Lan;
    check(observe(watchLan.fd, lan.address, RecordTtl), "Initial LAN announcement missing");

    visibleNetwork = Network::Loopback;
    check(observe(watchLan.fd, lan.address, 0), "Old LAN records were not withdrawn");
    check(observe(watchLoopback.fd, loopback.address, RecordTtl), "New interface did not publish its address");

    visibleNetwork = Network::Unavailable;
    check(observe(watchLoopback.fd, loopback.address, 0) && !discovery.running(),
          "Losing the network did not withdraw discovery");

    visibleNetwork = Network::Lan;
    check(observe(watchLan.fd, lan.address, RecordTtl), "Reconnection did not publish again");
    discovery.stop();
    check(observe(watchLan.fd, lan.address, 0) && !discovery.running(),
          "Stopping did not withdraw the recovered announcement");

    discovery.start(testHost, services, false);
    check(observe(watchLan.fd, lan.address, RecordTtl), "Recovery off suppressed initial discovery");
    visibleNetwork = Network::Loopback;
    check(observe(watchLan.fd, lan.address, 0), "Recovery off left stale records advertised");
    check(!observe(watchLoopback.fd, loopback.address, RecordTtl, 2 * InterfaceInterval) && !discovery.running(),
          "Discovery moved interfaces with recovery off");
    visibleNetwork = Network::Lan;
    check(!observe(watchLan.fd, lan.address, RecordTtl, 2 * InterfaceInterval),
          "Discovery returned without reopening the receiver");
    discovery.stop();
    discovery.start(testHost, services, false);
    check(observe(watchLan.fd, lan.address, RecordTtl), "Reopening did not restore initial discovery");
    discovery.stop();
    std::cout << "mDNS published and withdrew with recovery on and off\n";
  } catch (const std::exception& error) {
    std::cerr << error.what() << '\n';
    return 1;
  }
}
