#pragma once

#include <cstdint>
#include <memory>
#include <string_view>

class AirPlayRemote {
public:
  struct State {bool ready; bool failed; uint64_t generation; int target;};

  AirPlayRemote();
  ~AirPlayRemote();
  void start();
  void update(uint32_t local, uint32_t peer, const char* id, const char* token);
  void reset() noexcept;
  void stop() noexcept;
  bool send(std::string_view action, uint64_t generation = 0);
  bool requestVolume(int percent, uint64_t generation, double currentDb);
  void observeVolume(double db);
  void cancelVolume();
  State state() const;

private:
  struct Impl;
  std::unique_ptr<Impl> impl;
};
