/* eslint-disable @amazon-devices/kepler/sdl-package-version-check-imports -- OS-distributed API resolved by vega project install for OS 2.0; doctor and VVD verify compatibility. */
import {
  AudioDecoderConfig,
  CodecMimeType,
  KeplerMediaDescriptor,
  MediaFormat,
  VideoDecoderConfig,
  VideoFormat,
} from '@amazon-devices/keplermediadescriptor';
import type {MirrorVideoMode} from './experienceProfiles';
import Network from './turbo-modules/BuzinNetwork';

function supportsVideoMode(mimeType: CodecMimeType, {width, height, fps}: MirrorVideoMode) {
  const config = new VideoDecoderConfig();
  config.mediaFormat = new MediaFormat(mimeType);
  const format = new VideoFormat();
  format.resolution = {width, height};
  format.frameRate = fps;
  config.videoFormat = format;
  return KeplerMediaDescriptor.queryMediaCapabilitiesSync(config).length > 0;
}

export function supportsH264Mode(mode: MirrorVideoMode) {
  return supportsVideoMode(CodecMimeType.MIME_H264, mode);
}

export function supportsHevcMode(mode: MirrorVideoMode) {
  return supportsVideoMode(CodecMimeType.MIME_HEVC, mode);
}

// A capability match does not prove successful playback or hardware decoding.
// The SDK may also return an empty array on a platform query error.
export function getMediaReport(): string {
  const h264 = new VideoDecoderConfig();
  h264.mediaFormat = new MediaFormat(CodecMimeType.MIME_H264);
  const hevc = new VideoDecoderConfig();
  hevc.mediaFormat = new MediaFormat(CodecMimeType.MIME_HEVC);
  const aac = new AudioDecoderConfig();
  aac.mediaFormat = new MediaFormat(CodecMimeType.MIME_AAC);
  return Network.recordMediaCapabilities(
    KeplerMediaDescriptor.queryMediaCapabilitiesSync(h264).length,
    KeplerMediaDescriptor.queryMediaCapabilitiesSync(hevc).length,
    KeplerMediaDescriptor.queryMediaCapabilitiesSync(aac).length,
  );
}
