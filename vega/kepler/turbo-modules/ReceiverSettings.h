#pragma once
#include "AirPlayAdvertisement.h"
#include <cstdint>
#include <string>

// The path is supplied by the caller so storage can be verified off-device.
std::string readReceiverName(const std::string& path);
void writeReceiverName(const std::string& path, const std::string& name);
void validateReceiverName(const std::string& name);
// Optional listeners alongside AirPlay: DLNA = 1, FCast = 2, Cast V2 = 4.
int readReceiverProtocols(const std::string& path);
void writeReceiverProtocols(const std::string& path, double mask);
AirPlayAdvertisement readAirPlayAdvertisement(const std::string& path);
void writeAirPlayAdvertisement(const std::string& path, double mask);
uint16_t readReceiverPort(const std::string& path);
void writeReceiverPort(const std::string& path, double port);
std::string readExperienceProfile(const std::string& path);
void writeExperienceProfile(const std::string& path, const std::string& profile);
struct ExperienceSettings {
  std::string profile = "default";
  int width = 0, height = 0, fps = 0;
};
ExperienceSettings readExperienceSettings(const std::string& path);
bool validMirrorVideoOverride(double width, double height, double fps);
void writeMirrorVideoOverride(const std::string& path, double width, double height, double fps);
int readVideoMargin(const std::string& path);
void writeVideoMargin(const std::string& path, double percent);
// Visual preference only; it must never change receiver or media state.
std::string readAppearanceTheme(const std::string& path);
void writeAppearanceTheme(const std::string& path, const std::string& theme);
bool readBooleanSetting(const std::string& path, bool defaultValue);
void writeBooleanSetting(const std::string& path, bool enabled);
