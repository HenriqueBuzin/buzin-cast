// Synthetic IPv4 sender for the VVD-only AirPlay control test.
#include <arpa/inet.h>
#include <cstdio>
#include <cstring>
#include <poll.h>
#include <stdexcept>
#include <string>
#include <string_view>
#include <sys/socket.h>
#include <unistd.h>
#include <vector>

namespace {
struct Socket {
  int fd;
  ~Socket() {if (fd >= 0) close(fd);}
};

uint16_t bindLoopback(int fd, uint16_t port) {
  sockaddr_in address{};
  address.sin_family = AF_INET;
  address.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
  address.sin_port = htons(port);
  socklen_t length = sizeof(address);
  if (fd < 0 || bind(fd, reinterpret_cast<const sockaddr*>(&address), length) ||
      getsockname(fd, reinterpret_cast<sockaddr*>(&address), &length))
    throw std::runtime_error("Could not bind synthetic DACP sender");
  return ntohs(address.sin_port);
}

void answerDns(int fd, uint16_t port) {
  uint8_t packet[512];
  sockaddr_in peer{};
  socklen_t length = sizeof(peer);
  const auto count = recvfrom(fd, packet, sizeof(packet), 0, reinterpret_cast<sockaddr*>(&peer), &length);
  const unsigned char question[] = "\x1c" "itunes_ctrl_aabbccddeeff0011" "\x05" "_dacp"
      "\x04" "_tcp" "\x05" "local" "\0\0\x21\0\1";
  if (count != 12 + sizeof(question) - 1 ||
      std::memcmp(packet + 12, question, sizeof(question) - 1)) return;
  std::vector<uint8_t> reply(packet, packet + count);
  reply[2] = 0x84;
  reply[7] = 1;
  // Compressed answer owner, SRV, IN, TTL 10 s, 20 data bytes.
  const uint8_t record[] = {
    0xc0, 0x0c, 0, 33, 0, 1, 0, 0, 0, 10, 0, 20,
    0, 0, 0, 0, static_cast<uint8_t>(port >> 8), static_cast<uint8_t>(port),
    6, 's', 'e', 'n', 'd', 'e', 'r', 5, 'l', 'o', 'c', 'a', 'l', 0,
  };
  reply.insert(reply.end(), std::begin(record), std::end(record));
  // A conflicting port from a different transaction must be ignored.
  reply[1] ^= 1;
  reply[count + 17] ^= 1;
  sendto(fd, reply.data(), reply.size(), 0, reinterpret_cast<sockaddr*>(&peer), length);
  reply[1] ^= 1;
  reply[count + 17] ^= 1;
  sendto(fd, reply.data(), reply.size(), 0, reinterpret_cast<sockaddr*>(&peer), length);
}

void answerHttp(int listener) {
  const Socket client{accept(listener, nullptr, nullptr)};
  if (client.fd < 0) return;
  std::string request;
  while (request.size() < 1024 && !request.ends_with("\r\n\r\n")) {
    pollfd item{client.fd, POLLIN, 0};
    if (poll(&item, 1, 200) <= 0 || !(item.revents & POLLIN)) return;
    char line[256];
    const auto bytes = recv(client.fd, line, sizeof(line), 0);
    if (bytes <= 0) return;
    request.append(line, static_cast<size_t>(bytes));
  }
  constexpr std::string_view prefix = "GET /ctrl-int/1/";
  constexpr std::string_view key = "\r\nActive-Remote: ";
  const auto commandEnd = request.find(" HTTP/1.1\r\n");
  const auto tokenStart = request.find(key);
  if (!request.starts_with(prefix) || commandEnd == std::string::npos || tokenStart == std::string::npos)
    throw std::runtime_error("Invalid DACP request");
  const auto tokenEnd = request.find("\r\n", tokenStart + key.size());
  if (tokenEnd == std::string::npos) throw std::runtime_error("Missing DACP token");
  const auto action = request.substr(prefix.size(), commandEnd - prefix.size());
  const auto token = request.substr(tokenStart + key.size(), tokenEnd - tokenStart - key.size());
  const std::string_view response = action == "volumedown"
      ? "HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n"
      : "HTTP/1.1 204 No Content\r\n\r\n";
  send(client.fd, response.data(), response.size(), MSG_NOSIGNAL);
  std::printf("%s %s\n", action.c_str(), token.c_str());
  std::fflush(stdout);
}
}

int main() {
  try {
    const Socket udp{socket(AF_INET, SOCK_DGRAM, 0)};
    const Socket tcp{socket(AF_INET, SOCK_STREAM, 0)};
    const int yes = 1;
    if (setsockopt(udp.fd, SOL_SOCKET, SO_REUSEADDR, &yes, sizeof(yes)) ||
        setsockopt(udp.fd, SOL_SOCKET, SO_REUSEPORT, &yes, sizeof(yes)))
      throw std::runtime_error("Could not share the mDNS socket");
    bindLoopback(udp.fd, 5353);
    const auto port = bindLoopback(tcp.fd, 0);
    if (listen(tcp.fd, 4)) throw std::runtime_error("Could not listen for DACP commands");
    std::puts("ready");
    std::fflush(stdout);
    for (;;) {
      pollfd items[] = {{udp.fd, POLLIN, 0}, {tcp.fd, POLLIN, 0}, {STDIN_FILENO, POLLIN, 0}};
      const auto result = poll(items, 3, 30000);
      if (result <= 0 || items[2].revents) break;
      if (items[0].revents & POLLIN) answerDns(udp.fd, port);
      if (items[1].revents & POLLIN) answerHttp(tcp.fd);
    }
  } catch (const std::exception& error) {
    std::fprintf(stderr, "%s\n", error.what());
    return 1;
  }
}
