#pragma once

#include <chrono>
#include <cmath>

// DACP exposes steps rather than an absolute level. An HTTP success confirms
// receipt only. Wait for the new AirPlay level before taking another step.
class AirPlayVolumeDrive {
public:
  using Clock = std::chrono::steady_clock;
  int target() const {return goal;}
  bool waiting() const {return outstanding;}
  bool ready() const {return goal >= 0 && !outstanding;}
  Clock::time_point deadline() const {return until;}

  void cancel() {
    goal = -1;
    direction = steps = 0;
    outstanding = false;
  }

  void request(int percent, double db) {
    if (percent < 0 || percent > 100 || !std::isfinite(db) || (db != -144 && (db < -30 || db > 0))) return;
    goal = percent;
    direction = steps = 0;
    // Coalesce another drag or key repeat into the pending adjustment.
    if (!outstanding) observe(db);
  }

  void observe(double db) {
    if (goal < 0 || !std::isfinite(db) || (db != -144 && (db < -30 || db > 0))) return;
    const double level = db == -144 ? 0 : (db + 30) / 30;
    if (outstanding && db == previous) return;
    outstanding = false;
    const auto delta = goal / 100.0 - level;
    const int next = delta > 0 ? 1 : -1;
    // Match Fire OS tolerance, stop at the first crossing and never chase
    // another user's volume changes on the source device.
    if (std::abs(delta) <= 0.033 || steps >= 32 ||
        (direction && (direction != next || (db - previous) * direction < 0))) {
      cancel();
      return;
    }
    previous = db;
    direction = next;
  }

  int take(Clock::time_point now) {
    if (!ready()) return 0;
    ++steps;
    outstanding = true;
    until = now + std::chrono::milliseconds(800);
    return direction;
  }

  bool expire(Clock::time_point now) {
    if (!outstanding || now < until) return false;
    cancel();
    return true;
  }

private:
  int goal = -1, direction = 0, steps = 0;
  double previous = 0;
  bool outstanding = false;
  Clock::time_point until{};
};
