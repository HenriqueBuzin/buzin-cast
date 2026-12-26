#include "DownloadVideo.h"

#include <algorithm>
#include <cstring>
#include <stdexcept>
#include <utility>

extern "C" {
#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/imgutils.h>
#include <libavutil/intreadwrite.h>
#include <libavutil/pixdesc.h>
}

namespace {
// OpenH264 2.7.0 supports up to 36,864 macroblocks per frame.
constexpr int64_t MaxPixels = 36864LL * 16 * 16;
constexpr AVRational MaxEncoderRate{60, 1};

void checked(int result) {
  if (result < 0) throw std::runtime_error("Could not convert download video to H.264");
}

AVRational sourceRate(const AVStream& source) {
  if (source.avg_frame_rate.num > 0 && source.avg_frame_rate.den > 0) return source.avg_frame_rate;
  if (source.r_frame_rate.num > 0 && source.r_frame_rate.den > 0) return source.r_frame_rate;
  return {30, 1};
}

void copyDisplayMatrix(const AVCodecParameters& source, AVCodecParameters& target) {
  const auto* matrix = av_packet_side_data_get(source.coded_side_data, source.nb_coded_side_data,
                                               AV_PKT_DATA_DISPLAYMATRIX);
  if (!matrix || matrix->size != sizeof(int32_t) * 9) return;
  auto* copy = av_packet_side_data_new(&target.coded_side_data, &target.nb_coded_side_data,
                                       AV_PKT_DATA_DISPLAYMATRIX, matrix->size, 0);
  if (!copy) throw std::bad_alloc();
  std::memcpy(copy->data, matrix->data, copy->size);
}
}

struct DownloadVideo::Impl {
  Impl(const AVStream& source, AVFormatContext& context, std::function<bool()> checkInterrupted)
      : output(context), interrupted(std::move(checkInterrupted)), width(source.codecpar->width),
        height(source.codecpar->height), sourceTime(source.time_base),
        sourceStart(source.start_time == AV_NOPTS_VALUE ? 0 : source.start_time) {}

  AVFormatContext& output;
  const std::function<bool()> interrupted;
  const int width, height;
  const AVRational sourceTime;
  const int64_t sourceStart;
  AVCodecContext* decoder = nullptr;
  AVCodecContext* encoder = nullptr;
  AVStream* stream = nullptr;
  AVFrame* decoded = nullptr;
  AVFrame* padded = nullptr;
  AVPacket* packet = nullptr;
  int64_t nominalDuration = 0;
  int64_t nextPts = 0;
  int64_t lastPts = AV_NOPTS_VALUE;
  uint64_t frames = 0, packets = 0;

  ~Impl() {
    av_packet_free(&packet);
    av_frame_free(&padded);
    av_frame_free(&decoded);
    avcodec_free_context(&encoder);
    avcodec_free_context(&decoder);
  }

  void checkCancellation() const {
    if (interrupted()) throw std::runtime_error("Download interrupted");
  }

  void receivePackets() {
    for (;;) {
      checkCancellation();
      const int status = avcodec_receive_packet(encoder, packet);
      if (status == AVERROR(EAGAIN) || status == AVERROR_EOF) return;
      checked(status);
      // This baseline encoder emits in presentation order, without B frames.
      if (packet->dts == AV_NOPTS_VALUE) packet->dts = packet->pts;
      packet->stream_index = stream->index;
      av_packet_rescale_ts(packet, encoder->time_base, stream->time_base);
      checked(av_interleaved_write_frame(&output, packet));
      ++packets;
    }
  }

  AVFrame& picture() {
    if (!padded) return *decoded;
    checked(av_frame_make_writable(padded));
    const uint8_t* planes[] = {decoded->data[0], decoded->data[1], decoded->data[2], nullptr};
    av_image_copy(padded->data, padded->linesize, planes, decoded->linesize,
                  AV_PIX_FMT_YUV420P, width, height);
    // Round odd I420 dimensions up by repeating the last luma column/row.
    // Chroma planes already use ceiling division. MP4 records the aperture.
    if (width & 1) {
      for (int row = 0; row < height; ++row) {
        auto* luma = padded->data[0] + row * padded->linesize[0];
        luma[width] = luma[width - 1];
      }
    }
    if (height & 1) {
      auto* bottom = padded->data[0] + height * padded->linesize[0];
      std::memcpy(bottom, bottom - padded->linesize[0], padded->width);
    }
    return *padded;
  }

  void receiveFrames() {
    for (;;) {
      checkCancellation();
      const int status = avcodec_receive_frame(decoder, decoded);
      if (status == AVERROR(EAGAIN) || status == AVERROR_EOF) return;
      checked(status);
      if (decoded->width != width || decoded->height != height ||
          (decoded->format != AV_PIX_FMT_YUV420P && decoded->format != AV_PIX_FMT_YUVJ420P) ||
          (decoded->flags & AV_FRAME_FLAG_CORRUPT))
        throw std::runtime_error("Unsupported decoded video format");
      auto& frame = picture();
      const auto pts = decoded->best_effort_timestamp;
      frame.pts = pts == AV_NOPTS_VALUE ? nextPts : pts;
      if (lastPts != AV_NOPTS_VALUE && frame.pts <= lastPts)
        throw std::runtime_error("Invalid download video timestamps");
      frame.duration = decoded->duration > 0 ? decoded->duration : nominalDuration;
      lastPts = frame.pts;
      nextPts = av_sat_add64(frame.pts, frame.duration);
      frame.pict_type = AV_PICTURE_TYPE_NONE;
      frame.format = encoder->pix_fmt;
      checked(avcodec_send_frame(encoder, &frame));
      ++frames;
      receivePackets();
      av_frame_unref(decoded);
    }
  }
};

DownloadVideo::DownloadVideo(const AVStream& source, AVFormatContext& output, std::function<bool()> interrupted)
    : impl(std::make_unique<Impl>(source, output, std::move(interrupted))) {
  const auto* decoder = avcodec_find_decoder(source.codecpar->codec_id);
  const auto* encoder = avcodec_find_encoder_by_name("libopenh264");
  if (!decoder || !encoder) throw std::runtime_error("Download video codec is unavailable");
  if (impl->width <= 0 || impl->height <= 0 || impl->sourceTime.num <= 0 || impl->sourceTime.den <= 0)
    throw std::runtime_error("Invalid download video parameters");
  checked(av_image_check_size2(impl->width, impl->height, MaxPixels, AV_PIX_FMT_YUV420P, 0, nullptr));
  impl->decoder = avcodec_alloc_context3(decoder);
  impl->encoder = avcodec_alloc_context3(encoder);
  impl->decoded = av_frame_alloc();
  impl->packet = av_packet_alloc();
  if (!impl->decoder || !impl->encoder || !impl->decoded || !impl->packet) throw std::bad_alloc();
  checked(avcodec_parameters_to_context(impl->decoder, source.codecpar));
  impl->decoder->pkt_timebase = impl->sourceTime;
  impl->decoder->max_pixels = MaxPixels;
  impl->decoder->thread_count = 1;
  checked(avcodec_open2(impl->decoder, decoder, nullptr));

  auto& target = *impl->encoder;
  const auto rate = sourceRate(source);
  target.width = impl->width + (impl->width & 1);
  target.height = impl->height + (impl->height & 1);
  checked(av_image_check_size2(target.width, target.height, MaxPixels, AV_PIX_FMT_YUV420P, 0, nullptr));
  target.time_base = impl->sourceTime;
  target.framerate = av_cmp_q(rate, MaxEncoderRate) > 0 ? MaxEncoderRate : rate;
  target.sample_aspect_ratio = source.sample_aspect_ratio.num > 0 ? source.sample_aspect_ratio : source.codecpar->sample_aspect_ratio;
  target.color_range = source.codecpar->color_range;
  target.color_primaries = source.codecpar->color_primaries;
  target.color_trc = source.codecpar->color_trc;
  target.colorspace = source.codecpar->color_space;
  target.pix_fmt = target.color_range == AVCOL_RANGE_JPEG ? AV_PIX_FMT_YUVJ420P : AV_PIX_FMT_YUV420P;
  target.profile = AV_PROFILE_H264_CONSTRAINED_BASELINE;
  target.gop_size = std::max(1, static_cast<int>(2 * av_q2d(target.framerate)));
  target.bit_rate = std::max<int64_t>(250'000, av_rescale(target.width * target.height, target.framerate.num,
                                                       8LL * target.framerate.den));
  target.thread_count = 1;
  target.flags |= AV_CODEC_FLAG_GLOBAL_HEADER | AV_CODEC_FLAG_FRAME_DURATION;
  checked(avcodec_open2(&target, encoder, nullptr));
  impl->nominalDuration = std::max<int64_t>(1, av_rescale_q(1, av_inv_q(rate), impl->sourceTime));
  impl->nextPts = impl->sourceStart;

  impl->stream = avformat_new_stream(&output, nullptr);
  if (!impl->stream) throw std::bad_alloc();
  checked(avcodec_parameters_from_context(impl->stream->codecpar, &target));
  impl->stream->time_base = target.time_base;
  impl->stream->avg_frame_rate = rate;
  impl->stream->disposition = source.disposition;
  checked(av_dict_copy(&impl->stream->metadata, source.metadata, 0));
  checked(av_dict_set(&impl->stream->metadata, "encoder", nullptr, 0));
  copyDisplayMatrix(*source.codecpar, *impl->stream->codecpar);

  if (target.width != impl->width || target.height != impl->height) {
    auto& parameters = *impl->stream->codecpar;
    auto* crop = av_packet_side_data_new(&parameters.coded_side_data, &parameters.nb_coded_side_data,
                                         AV_PKT_DATA_FRAME_CROPPING, sizeof(uint32_t) * 4, 0);
    impl->padded = av_frame_alloc();
    if (!crop || !impl->padded) throw std::bad_alloc();
    AV_WL32(crop->data, 0);
    AV_WL32(crop->data + 4, target.height - impl->height);
    AV_WL32(crop->data + 8, 0);
    AV_WL32(crop->data + 12, target.width - impl->width);
    impl->padded->format = target.pix_fmt;
    impl->padded->width = target.width;
    impl->padded->height = target.height;
    checked(av_frame_get_buffer(impl->padded, 0));
  }
}

DownloadVideo::~DownloadVideo() = default;

void DownloadVideo::append(const AVPacket& packet) {
  checked(avcodec_send_packet(impl->decoder, &packet));
  impl->receiveFrames();
}

void DownloadVideo::finish() {
  checked(avcodec_send_packet(impl->decoder, nullptr));
  impl->receiveFrames();
  if (impl->packets != impl->frames || !impl->packets)
    throw std::runtime_error("Video encoder did not preserve every frame");
}
