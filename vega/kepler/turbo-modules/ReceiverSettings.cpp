#include "ReceiverSettings.h"
#include <cerrno>
#include <charconv>
#include <cmath>
#include <cstdio>
#include <fstream>
#include <sstream>
#include <stdexcept>
#include <cstdint>

void validateReceiverName(const std::string& name) {
  // Leave room in the DNS label for a collision-resistant instance suffix.
  if (name.empty() || name.size() > 48 || name.front() == ' ' || name.back() == ' ')
    throw std::invalid_argument("Receiver name must contain 1 to 48 UTF-8 bytes");
  size_t i = 0;
  while (i < name.size()) {
    uint32_t c = static_cast<unsigned char>(name[i++]);
    uint32_t minimum = 0;
    int extra = 0;
    if (c >= 0xc2 && c <= 0xdf) {extra = 1; minimum = 0x80; c &= 31;}
    else if (c >= 0xe0 && c <= 0xef) {extra = 2; minimum = 0x800; c &= 15;}
    else if (c >= 0xf0 && c <= 0xf4) {extra = 3; minimum = 0x10000; c &= 7;}
    else if (c >= 0x80) throw std::invalid_argument("Invalid UTF-8 name");
    while (extra--) {
      if (i >= name.size()) throw std::invalid_argument("Truncated UTF-8 name");
      const auto next = static_cast<unsigned char>(name[i++]);
      if ((next & 0xc0) != 0x80) throw std::invalid_argument("Invalid UTF-8 name");
      c = (c << 6) | (next & 63);
    }
    if (c < minimum || c > 0x10ffff || (c >= 0xd800 && c <= 0xdfff) ||
        c < 32 || (c >= 127 && c <= 159) || c == '.' || c == '\\')
      throw std::invalid_argument("Invalid character in receiver name");
  }
}
std::string readReceiverName(const std::string& path) {
  errno = 0;
  std::ifstream input(path, std::ios::binary);
  if (!input) {
    if (errno == ENOENT) return "Buzin Cast";
    throw std::runtime_error("Could not read receiver name");
  }
  char bytes[49];
  input.read(bytes, sizeof(bytes));
  if (input.bad()) throw std::runtime_error("Could not read receiver name");
  const std::string name(bytes, static_cast<size_t>(input.gcount()));
  validateReceiverName(name);
  return name;
}
static void writeSetting(const std::string& path, const std::string& value) {
  const auto temporary = path + ".tmp";
  std::ofstream output(temporary, std::ios::binary | std::ios::trunc);
  output.write(value.data(), static_cast<std::streamsize>(value.size()));
  output.close();
  if (!output || std::rename(temporary.c_str(), path.c_str()) != 0) {
    std::remove(temporary.c_str());
    throw std::runtime_error("Could not save receiver setting");
  }
}

void writeReceiverName(const std::string& path, const std::string& name) {
  validateReceiverName(name);
  writeSetting(path, name);
}

int readReceiverProtocols(const std::string& path) {
  errno = 0;
  std::ifstream input(path, std::ios::binary);
  if (!input && errno == ENOENT) return 0;
  if (!input) throw std::runtime_error("Could not read receiver protocols");
  char bytes[2];
  input.read(bytes, sizeof(bytes));
  if (input.bad()) throw std::runtime_error("Could not read receiver protocols");
  // An absent or malformed preference must never enable a network listener.
  return input.gcount() == 1 && bytes[0] >= '0' && bytes[0] <= '7' ? bytes[0] - '0' : 0;
}

void writeReceiverProtocols(const std::string& path, double mask) {
  if (!(mask >= 0 && mask <= 7) || std::floor(mask) != mask)
    throw std::invalid_argument("Invalid receiver protocol mask");
  writeSetting(path, std::to_string(static_cast<int>(mask)));
}

static bool validAdvertisementMask(int mask) {
  // The Vega receiver supports compressed audio only, including mirroring.
  return mask >= 0 && mask <= AirPlayAdvertisement::All &&
      (mask & (AirPlayAdvertisement::Alac | AirPlayAdvertisement::Aac));
}

AirPlayAdvertisement readAirPlayAdvertisement(const std::string& path) {
  errno = 0;
  std::ifstream input(path, std::ios::binary);
  if (!input && errno == ENOENT) return {};
  if (!input) throw std::runtime_error("Could not read AirPlay advertisement");
  char bytes[3];
  input.read(bytes, sizeof(bytes));
  if (input.bad()) throw std::runtime_error("Could not read AirPlay advertisement");
  const auto end = bytes + input.gcount();
  int mask = 0;
  const auto parsed = std::from_chars(bytes, end, mask);
  using Ad = AirPlayAdvertisement;
  // Do not re-enable a hidden mode if storage is corrupt. The next setting
  // change replaces the invalid record with a valid one.
  if (parsed.ec != std::errc{} || parsed.ptr != end || end == bytes + sizeof(bytes) ||
      bytes[0] == '0' || !validAdvertisementMask(mask)) mask = Ad::Aac;
  return {bool(mask & Ad::Video), bool(mask & Ad::Mirror), bool(mask & Ad::Audio),
          bool(mask & Ad::Alac), bool(mask & Ad::Aac)};
}

void writeAirPlayAdvertisement(const std::string& path, double mask) {
  if (!(mask >= 0 && mask <= AirPlayAdvertisement::All) || std::floor(mask) != mask ||
      !validAdvertisementMask(static_cast<int>(mask)))
    throw std::invalid_argument("Invalid AirPlay advertisement mask");
  writeSetting(path, std::to_string(static_cast<int>(mask)));
}

uint16_t readReceiverPort(const std::string& path) {
  errno = 0;
  std::ifstream input(path, std::ios::binary);
  if (!input && errno == ENOENT) return 0;
  if (!input) throw std::runtime_error("Could not read receiver port");
  char bytes[6];
  input.read(bytes, sizeof(bytes));
  if (input.bad()) throw std::runtime_error("Could not read receiver port");
  const auto end = bytes + input.gcount();
  if (end == bytes + sizeof(bytes)) return 0;
  uint16_t port = 0;
  const auto parsed = std::from_chars(bytes, end, port);
  return parsed.ec == std::errc{} && parsed.ptr == end ? port : 0;
}

void writeReceiverPort(const std::string& path, double port) {
  if (!(port >= 0 && port <= 65535) || std::floor(port) != port)
    throw std::invalid_argument("Receiver port must be a whole number from 0 to 65535");
  writeSetting(path, std::to_string(static_cast<uint16_t>(port)));
}

namespace {
bool validProfile(const std::string& profile) {
  return profile == "default" || profile == "cinema" || profile == "presentation" || profile == "games";
}
}

bool validMirrorVideoOverride(double width, double height, double fps) {
  const bool usesProfileSize = width == 0 && height == 0;
  const bool validSize = width >= 16 && width <= 3840 && height >= 16 && height <= 2160 &&
      std::floor(width) == width && std::floor(height) == height;
  return (usesProfileSize || validSize) && fps >= 0 && fps <= 60 && std::floor(fps) == fps;
}

ExperienceSettings readExperienceSettings(const std::string& path) {
  errno = 0;
  std::ifstream input(path, std::ios::binary);
  if (!input && errno == ENOENT) return {};
  if (!input) throw std::runtime_error("Could not read experience profile");
  char bytes[40];
  input.read(bytes, sizeof(bytes));
  if (input.bad()) throw std::runtime_error("Could not read experience profile");
  std::istringstream record(std::string(bytes, static_cast<size_t>(input.gcount())));
  std::string profile;
  if (!(record >> profile) || !validProfile(profile)) return {};
  int width = 0, height = 0, fps = 0;
  char trailing;
  if (record.eof() || input.gcount() == static_cast<std::streamsize>(sizeof(bytes)) ||
      !(record >> width >> height >> fps) || (record >> trailing) || !validMirrorVideoOverride(width, height, fps))
    return {profile};
  return {profile, width, height, fps};
}

std::string readExperienceProfile(const std::string& path) {return readExperienceSettings(path).profile;}

void writeExperienceProfile(const std::string& path, const std::string& profile) {
  if (!validProfile(profile)) throw std::invalid_argument("Invalid experience profile");
  writeSetting(path, profile);
}

void writeMirrorVideoOverride(const std::string& path, double width, double height, double fps) {
  if (!validMirrorVideoOverride(width, height, fps)) throw std::invalid_argument("Invalid mirror video limits");
  const auto profile = readExperienceProfile(path);
  if (!width && !height && !fps) {
    writeExperienceProfile(path, profile);
    return;
  }
  writeSetting(path, profile + ' ' + std::to_string(static_cast<int>(width)) + ' ' +
      std::to_string(static_cast<int>(height)) + ' ' + std::to_string(static_cast<int>(fps)));
}

int readVideoMargin(const std::string& path) {
  constexpr int defaultMargin = 2;
  std::ifstream input(path, std::ios::binary);
  if (!input) return defaultMargin;
  char bytes[3];
  input.read(bytes, sizeof(bytes));
  if (input.bad()) return defaultMargin;
  const std::string value(bytes, static_cast<size_t>(input.gcount()));
  if (value == "10") return 10;
  if (value.size() == 1 && value[0] >= '0' && value[0] <= '9') return value[0] - '0';
  return defaultMargin;
}

void writeVideoMargin(const std::string& path, double percent) {
  if (!(percent >= 0 && percent <= 10) || std::floor(percent) != percent)
    throw std::invalid_argument("Video margin must be a whole percentage from 0 to 10");
  writeSetting(path, std::to_string(static_cast<int>(percent)));
}

namespace {
bool validAppearanceTheme(const std::string& theme) {
  return theme == "light" || theme == "dark" || theme == "system";
}
}

std::string readAppearanceTheme(const std::string& path) {
  // Old installations, unreadable or malformed appearance preferences use dark.
  std::ifstream input(path, std::ios::binary);
  if (!input) return "dark";
  char bytes[7];
  input.read(bytes, sizeof(bytes));
  if (input.bad()) return "dark";
  const std::string theme(bytes, static_cast<size_t>(input.gcount()));
  return validAppearanceTheme(theme) ? theme : "dark";
}

void writeAppearanceTheme(const std::string& path, const std::string& theme) {
  if (!validAppearanceTheme(theme)) throw std::invalid_argument("Invalid appearance theme");
  writeSetting(path, theme);
}

bool readBooleanSetting(const std::string& path, bool defaultValue) {
  errno = 0;
  std::ifstream input(path, std::ios::binary);
  if (!input && errno == ENOENT) return defaultValue;
  const auto value = input.get();
  if ((value != '1' && value != '0') || input.peek() != std::char_traits<char>::eof() || input.bad())
    throw std::runtime_error("Invalid receiver boolean setting");
  return value == '1';
}

void writeBooleanSetting(const std::string& path, bool enabled) {
  writeSetting(path, enabled ? "1" : "0");
}
