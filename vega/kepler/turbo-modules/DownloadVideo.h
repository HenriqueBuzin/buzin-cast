#pragma once

#include <functional>
#include <memory>

struct AVFormatContext;
struct AVPacket;
struct AVStream;

// Converts a download video track to H.264 on the source timeline.
class DownloadVideo {
public:
  DownloadVideo(const AVStream& source, AVFormatContext& output, std::function<bool()> interrupted);
  ~DownloadVideo();
  void append(const AVPacket& packet);
  void finish();

private:
  struct Impl;
  std::unique_ptr<Impl> impl;
};
