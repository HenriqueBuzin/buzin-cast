#include "../kepler/turbo-modules/AirPlayVolumeDrive.h"
#include <cassert>
#include <limits>

int main() {
  using namespace std::chrono_literals;
  using Clock = AirPlayVolumeDrive::Clock;
  const Clock::time_point start{};
  AirPlayVolumeDrive drive;
  assert(!drive.ready() && !drive.waiting() && drive.target() == -1);
  drive.request(60, -18);
  assert(drive.target() == 60 && drive.take(start) == 1);
  assert(drive.waiting() && drive.take(start) == 0);
  drive.observe(-18);
  assert(!drive.ready() && !drive.expire(start + 799ms));
  drive.observe(-15);
  assert(drive.take(start + 500ms) == 1);
  assert(!drive.expire(start + 800ms));
  drive.observe(-12);
  assert(drive.target() == -1 && !drive.waiting());

  // One request at a time even while the user changes the desired level.
  drive.request(20, -12);
  assert(drive.take(start) == -1);
  drive.request(35, -12);
  drive.request(70, -12);
  assert(drive.take(start + 50ms) == 0);
  drive.observe(-15);
  assert(drive.take(start + 100ms) == 1);
  drive.observe(-6);
  assert(drive.target() == -1);

  // Do not reverse direction at the target or fight another controller.
  drive.request(50, -18);
  assert(drive.take(start) == 1);
  drive.observe(-21);
  assert(drive.target() == -1);
  drive.request(50, -15.9);
  assert(!drive.ready());
  drive.request(0, -12);
  assert(drive.take(start) == -1);
  drive.observe(-144);
  assert(!drive.ready());
  drive.request(100, -144);
  assert(drive.take(start) == 1);
  drive.observe(-31);
  drive.observe(std::numeric_limits<double>::quiet_NaN());
  assert(drive.waiting() && drive.expire(start + 800ms));
  drive.observe(-18);
  assert(drive.target() == -1 && drive.take(start + 900ms) == 0);
  drive.request(-1, 0);
  drive.request(101, -18);
  drive.request(50, 1);
  assert(!drive.ready());

  drive.request(100, -30);
  for (int n = 0; n < 32; ++n) {
    assert(drive.take(start + n * 10ms) == 1);
    drive.observe(-30 + (n + 1) * 0.1);
  }
  assert(!drive.ready() && !drive.waiting());
  drive.request(10, -3);
  assert(drive.take(start) == -1);
  drive.cancel();
  drive.observe(-9);
  assert(!drive.ready() && !drive.waiting() && drive.target() == -1);
}
