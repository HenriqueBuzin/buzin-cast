#include "ReceiverSettings.h"
#include <filesystem>
#include <fstream>
#include <iostream>
#include <limits>
#include <stdexcept>
#include <unistd.h>
void check(bool value) {if (!value) throw std::runtime_error("Receiver settings assertion failed");}
int main() {
  char folder[] = "/tmp/buzin-settings-XXXXXX";
  check(mkdtemp(folder) != nullptr);
  const auto path = std::string(folder) + "/name";
  try {
    check(readReceiverName(path) == "Buzin Cast");
    writeReceiverName(path, "Sala – televisão");
    check(readReceiverName(path) == "Sala – televisão");
    const std::string invalid[] = {"", " leading", "trailing ", "with.dot", "with\\slash", std::string(49, 'x'), "line\nbreak", std::string("\xc0\xaf", 2), std::string("\xed\xa0\x80", 3)};
    for (const auto& name : invalid) {
      bool rejected = false;
      try {writeReceiverName(path, name);} catch (const std::invalid_argument&) {rejected = true;}
      check(rejected);
      check(readReceiverName(path) == "Sala – televisão");
    }
    bool failed = false;
    try {writeReceiverName(path + "/missing", "New name");} catch (const std::runtime_error&) {failed = true;}
    check(failed);
    check(readReceiverName(path) == "Sala – televisão");
    {std::ofstream corrupt(path); corrupt << std::string(10000, 'x');}
    bool corruptRejected = false;
    try {readReceiverName(path);} catch (const std::invalid_argument&) {corruptRejected = true;}
    check(corruptRejected);
    writeReceiverName(path, "Restored");
    check(readReceiverName(path) == "Restored");
    const auto protocols = std::string(folder) + "/receiver-protocols";
    check(readReceiverProtocols(protocols) == 0);
    for (int mask = 0; mask <= 7; ++mask) {
      writeReceiverProtocols(protocols, mask);
      check(readReceiverProtocols(protocols) == mask);
    }
    for (double mask : {-1.0, 8.0, 2.5, std::numeric_limits<double>::quiet_NaN(),
                        std::numeric_limits<double>::infinity()}) {
      bool rejected = false;
      try {writeReceiverProtocols(protocols, mask);} catch (const std::invalid_argument&) {rejected = true;}
      check(rejected && readReceiverProtocols(protocols) == 7);
    }
    for (auto invalidMask : {"", "8", "09", "-1", "1.0", "7\n", "7x"}) {
      {std::ofstream corrupt(protocols); corrupt << invalidMask;}
      check(readReceiverProtocols(protocols) == 0);
    }
    writeReceiverProtocols(protocols, 5);
    check(readReceiverProtocols(protocols) == 5);
    const auto port = std::string(folder) + "/airplay-port";
    check(readReceiverPort(port) == 0);
    writeReceiverPort(port, 65535);
    check(readReceiverPort(port) == 65535);
    for (double value : {-1.0, 65536.0, 7000.5, std::numeric_limits<double>::quiet_NaN()}) {
      bool rejected = false;
      try {writeReceiverPort(port, value);} catch (const std::invalid_argument&) {rejected = true;}
      check(rejected && readReceiverPort(port) == 65535);
    }
    {std::ofstream corrupt(port); corrupt << "7000x";}
    check(readReceiverPort(port) == 0);
    writeReceiverPort(port, 0);
    check(readReceiverPort(port) == 0);
    const auto approval = std::string(folder) + "/approval";
    check(!readBooleanSetting(approval, false));
    writeBooleanSetting(approval, true);
    check(readBooleanSetting(approval, false));
    writeBooleanSetting(approval, false);
    check(!readBooleanSetting(approval, false));
    {std::ofstream corrupt(approval); corrupt << "10";}
    bool approvalRejected = false;
    try {readBooleanSetting(approval, false);} catch (const std::runtime_error&) {approvalRejected = true;}
    check(approvalRejected);
    const auto recovery = std::string(folder) + "/network-recovery";
    check(readBooleanSetting(recovery, true));
    writeBooleanSetting(recovery, false);
    check(!readBooleanSetting(recovery, true));
    writeBooleanSetting(recovery, true);
    check(readBooleanSetting(recovery, false));
    const auto margin = std::string(folder) + "/video-margin";
    check(readVideoMargin(margin) == 2);
    writeVideoMargin(margin, 0);
    check(readVideoMargin(margin) == 0);
    writeVideoMargin(margin, 10);
    check(readVideoMargin(margin) == 10);
    for (double value : {-1.0, 11.0, 2.5, std::numeric_limits<double>::quiet_NaN()}) {
      bool rejected = false;
      try {writeVideoMargin(margin, value);} catch (const std::invalid_argument&) {rejected = true;}
      check(rejected && readVideoMargin(margin) == 10);
    }
    {std::ofstream corrupt(margin); corrupt << "10x";}
    check(readVideoMargin(margin) == 2);
    const auto experience = std::string(folder) + "/experience-profile";
    check(readExperienceSettings(experience).profile == "default");
    writeExperienceProfile(experience, "cinema");
    auto settings = readExperienceSettings(experience);
    check(settings.profile == "cinema" && !settings.width && !settings.height && !settings.fps);
    writeMirrorVideoOverride(experience, 3840, 2160, 48);
    settings = readExperienceSettings(experience);
    check(settings.profile == "cinema" && settings.width == 3840 && settings.height == 2160 && settings.fps == 48);
    check(!validMirrorVideoOverride(0, 720, 60) && !validMirrorVideoOverride(1920, 1080, 61));
    {std::ofstream corrupt(experience); corrupt << "cinema 1920 9999 60";}
    settings = readExperienceSettings(experience);
    check(settings.profile == "cinema" && !settings.width && !settings.fps);
    writeMirrorVideoOverride(experience, 0, 0, 24);
    check(readExperienceSettings(experience).fps == 24);
    writeExperienceProfile(experience, "games");
    settings = readExperienceSettings(experience);
    check(settings.profile == "games" && !settings.width && !settings.height && !settings.fps);
    std::filesystem::remove_all(folder);
  } catch (...) {std::filesystem::remove_all(folder); throw;}
  std::cout << "Receiver settings: defaults, persistence, validation and recovery passed\n";
}
