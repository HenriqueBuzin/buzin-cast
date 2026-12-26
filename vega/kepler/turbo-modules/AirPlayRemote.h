#pragma once

#include <cstdint>
#include <memory>
#include <string_view>

class AirPlayRemote {
public:
  struct State {bool ready; bool failed;};

  AirPlayRemote();
  ~AirPlayRemote();
  void start();
  void update(uint32_t local, uint32_t peer, const char* id, const char* token);
  void reset() noexcept;
  void stop() noexcept;
  bool send(std::string_view action);
  State state() const;

private:
  struct Impl;
  std::unique_ptr<Impl> impl;
};
