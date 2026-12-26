#pragma once

#include <atomic>
#include <cstdint>
#include <functional>
#include <string>
#include <thread>
#include <vector>

class MdnsDiscovery {
public:
  MdnsDiscovery() = default;
  ~MdnsDiscovery();
  MdnsDiscovery(const MdnsDiscovery&) = delete;
  MdnsDiscovery& operator=(const MdnsDiscovery&) = delete;

  struct Service {
    std::string instance;
    std::string type;
    uint16_t port;
    std::vector<uint8_t> txt;
  };

  void startFCast(uint16_t tcpPort, const std::string& receiverName, bool recoverNetwork = true);
  void start(const std::string& host, std::vector<Service> definitions, bool recoverNetwork = true);
  void stop() noexcept;
  bool running() const noexcept { return published.load(); }
  // Resolve the SRV port offered by the current RTSP peer. IPv4 addresses are in network order.
  static uint16_t resolveSenderPort(const std::string& service, uint32_t local, uint32_t peer,
                                    const std::function<bool()>& cancelled);

private:
  void run(bool recoverNetwork) noexcept;
  std::atomic<bool> active{false};
  std::atomic<bool> published{false};
  std::vector<Service> services;
  std::string hostName;
  std::thread worker;
};
