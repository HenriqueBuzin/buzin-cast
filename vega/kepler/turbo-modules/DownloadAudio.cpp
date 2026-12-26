#include "DownloadAudio.h"

#include <algorithm>
#include <array>
#include <cstdlib>
#include <stdexcept>
#include <utility>

extern "C" {
#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/audio_fifo.h>
#include <libavutil/opt.h>
#include <libswresample/swresample.h>
}

namespace {
constexpr int MaxChannels = 8;
constexpr std::array AacRates{8000, 11025, 12000, 16000, 22050, 24000, 32000, 44100, 48000};

void checked(int result) {
  if (result < 0) throw std::runtime_error("Could not convert download audio to AAC");
}

int aacRate(int inputRate) {
  const auto desired = std::clamp(inputRate, AacRates.front(), AacRates.back());
  return *std::min_element(AacRates.begin(), AacRates.end(), [desired](int lhs, int rhs) {
    return std::abs(lhs - desired) < std::abs(rhs - desired);
  });
}
}

struct DownloadAudio::Impl {
  Impl(const AVStream& source, AVFormatContext& context, std::function<bool()> checkInterrupted)
      : output(context), interrupted(std::move(checkInterrupted)), sourceTime(source.time_base),
        sourceStart(source.start_time) {}

  AVFormatContext& output;
  const std::function<bool()> interrupted;
  const AVRational sourceTime;
  const int64_t sourceStart;
  AVStream* stream = nullptr;
  AVCodecContext* decoder = nullptr;
  AVCodecContext* encoder = nullptr;
  AVFrame* decoded = nullptr;
  AVFrame* encoded = nullptr;
  AVFrame* converted = nullptr;
  AVPacket* encodedPacket = nullptr;
  AVAudioFifo* fifo = nullptr;
  SwrContext* resampler = nullptr;
  AVChannelLayout inputLayout{};
  AVSampleFormat inputFormat = AV_SAMPLE_FMT_NONE;
  int inputRate = 0;
  int64_t segmentStart = 0;
  int64_t segmentSamples = 0;
  int64_t firstPts = 0;
  int64_t nextPts = 0;
  bool receivedAudio = false;
  bool firstPacket = true;

  ~Impl() {
    swr_free(&resampler);
    av_channel_layout_uninit(&inputLayout);
    av_audio_fifo_free(fifo);
    av_packet_free(&encodedPacket);
    av_frame_free(&converted);
    av_frame_free(&encoded);
    av_frame_free(&decoded);
    avcodec_free_context(&encoder);
    avcodec_free_context(&decoder);
  }

  void checkCancellation() const {
    if (interrupted()) throw std::runtime_error("Download interrupted");
  }

  void allocateAudio(AVFrame& frame, int samples) const {
    av_frame_unref(&frame);
    frame.format = encoder->sample_fmt;
    frame.nb_samples = samples;
    frame.sample_rate = encoder->sample_rate;
    checked(av_channel_layout_copy(&frame.ch_layout, &encoder->ch_layout));
    checked(av_frame_get_buffer(&frame, 0));
  }

  void receivePackets() {
    for (;;) {
      checkCancellation();
      const int status = avcodec_receive_packet(encoder, encodedPacket);
      if (status == AVERROR(EAGAIN) || status == AVERROR_EOF) return;
      checked(status);
      if (firstPacket && firstPts > 0 && encodedPacket->pts < firstPts) {
        // Express priming as composition delay so the MP4 muxer's positive
        // offset edit starts at the source timestamp and skips the priming AU.
        encodedPacket->pts = firstPts;
      }
      firstPacket = false;
      encodedPacket->stream_index = stream->index;
      av_packet_rescale_ts(encodedPacket, encoder->time_base, stream->time_base);
      checked(av_interleaved_write_frame(&output, encodedPacket));
    }
  }

  void encodeSamples(int count) {
    allocateAudio(*encoded, count);
    if (av_audio_fifo_read(fifo, reinterpret_cast<void**>(encoded->extended_data), count) != count)
      throw std::runtime_error("Incomplete AAC input frame");
    encoded->pts = nextPts;
    nextPts = av_sat_add64(nextPts, count);
    checked(avcodec_send_frame(encoder, encoded));
    receivePackets();
  }

  void enqueue(AVFrame& frame, int count) {
    if (av_audio_fifo_write(fifo, reinterpret_cast<void**>(frame.extended_data), count) != count)
      throw std::runtime_error("Could not buffer the converted audio");
    while (av_audio_fifo_size(fifo) >= encoder->frame_size) encodeSamples(encoder->frame_size);
  }

  int convertSamples(const uint8_t** data, int count) {
    const int capacity = swr_get_out_samples(resampler, count);
    checked(capacity);
    if (capacity == 0) return 0;
    allocateAudio(*converted, capacity);
    const int produced = swr_convert(resampler, converted->extended_data, capacity, data, count);
    checked(produced);
    if (produced) enqueue(*converted, produced);
    return produced;
  }

  void drainResampler() {
    while (convertSamples(nullptr, 0) > 0) checkCancellation();
  }

  void fillGap(int64_t samples) {
    if (samples <= 0) return;
    allocateAudio(*converted, encoder->frame_size);
    checked(av_samples_set_silence(converted->extended_data, 0, encoder->frame_size,
                                   encoder->ch_layout.nb_channels, encoder->sample_fmt));
    while (samples > 0) {
      checkCancellation();
      const int count = static_cast<int>(std::min<int64_t>(samples, encoder->frame_size));
      enqueue(*converted, count);
      samples -= count;
    }
  }

  void handleFrame() {
    const auto& frame = *decoded;
    const int channels = frame.ch_layout.nb_channels;
    if (channels < 1 || channels > MaxChannels || frame.sample_rate < 1000 || frame.sample_rate > 384000 ||
        frame.nb_samples <= 0 || frame.nb_samples > 2 * frame.sample_rate || frame.flags & AV_FRAME_FLAG_CORRUPT)
      throw std::runtime_error("Invalid decoded audio");
    const auto format = static_cast<AVSampleFormat>(frame.format);
    const AVRational outputTime = encoder->time_base;
    AVChannelLayout layout{};
    if (frame.ch_layout.order == AV_CHANNEL_ORDER_UNSPEC) av_channel_layout_default(&layout, channels);
    else layout = frame.ch_layout; // Borrow any custom map until swr and inputLayout copy it.

    const auto timestamp = receivedAudio ? frame.best_effort_timestamp :
      frame.best_effort_timestamp == AV_NOPTS_VALUE ? sourceStart : frame.best_effort_timestamp;
    if (!receivedAudio) {
      inputFormat = format;
      inputRate = frame.sample_rate;
      checked(av_channel_layout_copy(&inputLayout, &layout));
      checked(swr_alloc_set_opts2(&resampler, &encoder->ch_layout, encoder->sample_fmt, encoder->sample_rate,
                                  &inputLayout, inputFormat, inputRate, 0, nullptr));
      checked(av_opt_set_double(resampler, "lfe_mix_level", 0.5, 0));
      checked(av_opt_set_double(resampler, "rematrix_maxval", 1.0, 0));
      checked(av_opt_set_int(resampler, "filter_size", 64, 0));
      checked(swr_init(resampler));
      nextPts = timestamp == AV_NOPTS_VALUE ? 0 : av_rescale_q(timestamp, sourceTime, outputTime);
      firstPts = nextPts;
      segmentStart = nextPts;
      receivedAudio = true;
    } else if (inputFormat != format || inputRate != frame.sample_rate || av_channel_layout_compare(&inputLayout, &layout) != 0) {
      throw std::runtime_error("Audio format changed during the download");
    } else if (timestamp != AV_NOPTS_VALUE) {
      const auto position = av_rescale_q(timestamp, sourceTime, outputTime);
      const auto expected = av_sat_add64(segmentStart, av_rescale_q(segmentSamples, {1, inputRate}, outputTime));
      const auto gap = av_sat_sub64(position, expected);
      // Matroska commonly rounds timestamps to milliseconds. Track the
      // decoded sample count so that rounding doesn't add/drop samples.
      const auto tolerance = std::max<int64_t>(2, av_rescale_q(2, sourceTime, outputTime));
      if (gap < -tolerance) throw std::runtime_error("Overlapping download audio timestamps");
      if (gap > tolerance) {
        drainResampler();
        fillGap(av_sat_sub64(position, av_sat_add64(nextPts, av_audio_fifo_size(fifo))));
        swr_close(resampler);
        checked(swr_init(resampler));
        segmentStart = position;
        segmentSamples = 0;
      }
    }
    std::array<const uint8_t*, MaxChannels> planes{};
    std::copy_n(frame.extended_data, av_sample_fmt_is_planar(format) ? channels : 1, planes.begin());
    convertSamples(planes.data(), frame.nb_samples);
    segmentSamples = av_sat_add64(segmentSamples, frame.nb_samples);
  }

  void receiveFrames() {
    for (;;) {
      checkCancellation();
      const int status = avcodec_receive_frame(decoder, decoded);
      if (status == AVERROR(EAGAIN) || status == AVERROR_EOF) return;
      checked(status);
      handleFrame();
      av_frame_unref(decoded);
    }
  }
};

DownloadAudio::DownloadAudio(const AVStream& source, AVFormatContext& output, std::function<bool()> interrupted)
    : impl(std::make_unique<Impl>(source, output, std::move(interrupted))) {
  const auto* decoder = avcodec_find_decoder(source.codecpar->codec_id);
  const auto* encoder = avcodec_find_encoder(AV_CODEC_ID_AAC);
  if (!decoder || !encoder) throw std::runtime_error("Download audio codec is unavailable");
  impl->decoder = avcodec_alloc_context3(decoder);
  impl->encoder = avcodec_alloc_context3(encoder);
  impl->decoded = av_frame_alloc();
  impl->encoded = av_frame_alloc();
  impl->converted = av_frame_alloc();
  impl->encodedPacket = av_packet_alloc();
  if (!impl->decoder || !impl->encoder || !impl->decoded || !impl->encoded || !impl->converted || !impl->encodedPacket)
    throw std::bad_alloc();
  checked(avcodec_parameters_to_context(impl->decoder, source.codecpar));
  impl->decoder->pkt_timebase = source.time_base;
  impl->decoder->thread_count = 1;
  impl->decoder->max_samples = 1 << 20;
  checked(avcodec_open2(impl->decoder, decoder, nullptr));

  auto& target = *impl->encoder;
  const int channels = source.codecpar->ch_layout.nb_channels == 1 ? 1 : 2;
  target.sample_rate = aacRate(impl->decoder->sample_rate > 0 ? impl->decoder->sample_rate : 48000);
  target.time_base = {1, target.sample_rate};
  target.sample_fmt = AV_SAMPLE_FMT_FLTP;
  target.profile = AV_PROFILE_AAC_LOW;
  target.bit_rate = channels == 1 ? 96000 : 128000;
  target.thread_count = 1;
  target.flags |= AV_CODEC_FLAG_GLOBAL_HEADER;
  av_channel_layout_default(&target.ch_layout, channels);
  checked(avcodec_open2(&target, encoder, nullptr));
  impl->fifo = av_audio_fifo_alloc(target.sample_fmt, channels, target.frame_size);
  impl->stream = avformat_new_stream(&output, nullptr);
  if (!impl->fifo || !impl->stream) throw std::bad_alloc();
  checked(avcodec_parameters_from_context(impl->stream->codecpar, &target));
  impl->stream->time_base = target.time_base;
  impl->stream->disposition = source.disposition;
  checked(av_dict_copy(&impl->stream->metadata, source.metadata, 0));
}

DownloadAudio::~DownloadAudio() = default;

void DownloadAudio::append(const AVPacket& packet) {
  checked(avcodec_send_packet(impl->decoder, &packet));
  impl->receiveFrames();
}

void DownloadAudio::finish() {
  checked(avcodec_send_packet(impl->decoder, nullptr));
  impl->receiveFrames();
  if (!impl->receivedAudio) throw std::runtime_error("Source did not contain audio samples");
  impl->drainResampler();
  const auto remaining = av_audio_fifo_size(impl->fifo);
  if (remaining > 0) impl->encodeSamples(remaining);
  checked(avcodec_send_frame(impl->encoder, nullptr));
  impl->receivePackets();
}
