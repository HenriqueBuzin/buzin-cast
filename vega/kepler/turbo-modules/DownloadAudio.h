#pragma once

#include <functional>
#include <memory>

struct AVFormatContext;
struct AVPacket;
struct AVStream;

// Converts one download track to AAC-LC without changing the video stream.
class DownloadAudio {
public:
  DownloadAudio(const AVStream& source, AVFormatContext& output, std::function<bool()> interrupted);
  ~DownloadAudio();
  void append(const AVPacket& packet);
  void finish();

private:
  struct Impl;
  std::unique_ptr<Impl> impl;
};
