/* eslint-disable @amazon-devices/kepler/sdl-package-version-check-imports -- MSE is provided by the Vega SDK. */
import {MediaSource, VideoPlayer} from '@amazon-devices/react-native-w3cmedia';
import {decode} from 'base-64';

const READ_INTERVAL_MS = 20;
const OPEN_TIMEOUT_MS = 4000;
const RETAIN_SECONDS = 10;
const TRIM_STEP_SECONDS = 5;

export function createMirrorPlayback(player: VideoPlayer, read: () => string, onError: () => void) {
  const source = new MediaSource();
  let url: string | undefined;
  let buffer: ReturnType<MediaSource['addSourceBuffer']> | undefined;
  let timer: ReturnType<typeof setInterval> | undefined;
  let opening: ReturnType<typeof setTimeout> | undefined;
  let trimmed = 0;

  function stop() {
    if (opening !== undefined) {clearTimeout(opening);}
    if (timer !== undefined) {clearInterval(timer);}
    opening = timer = undefined;
    source.removeEventListener('sourceopen', open);
    source.removeEventListener('sourceclose', stop);
    buffer?.removeEventListener('error', fail);
    buffer = undefined;
    if (url !== undefined) {
      URL.revokeObjectURL(url);
      url = undefined;
    }
  }

  function fail() {
    stop();
    onError();
  }

  function pump() {
    if (!buffer || buffer.updating) {return;}
    try {
      const trimTo = player.currentTime - RETAIN_SECONDS;
      if (trimTo >= trimmed + TRIM_STEP_SECONDS) {
        buffer.remove(0, trimTo);
        trimmed = trimTo;
        return;
      }
      const next = read();
      if (next === 'end') {
        if (timer !== undefined) {clearInterval(timer);}
        timer = undefined;
        source.endOfStream();
      } else if (next === 'closed') {
        fail();
      } else if (next) {
        const binary = decode(next);
        buffer.appendBuffer(Uint8Array.from(binary, byte => byte.charCodeAt(0)));
      }
    } catch {
      fail();
    }
  }

  function open() {
    if (opening !== undefined) {clearTimeout(opening);}
    opening = undefined;
    source.removeEventListener('sourceopen', open);
    try {
      buffer = source.addSourceBuffer('video/mp4');
      buffer.addEventListener('error', fail);
      timer = setInterval(pump, READ_INTERVAL_MS);
      pump();
    } catch {
      fail();
    }
  }

  return {
    load() {
      source.addEventListener('sourceopen', open);
      source.addEventListener('sourceclose', stop);
      opening = setTimeout(fail, OPEN_TIMEOUT_MS);
      try {
        // The SDK MediaSource implements the native Blob URL interface.
        url = URL.createObjectURL(source as unknown as Blob);
        player.src = url;
      } catch (error) {
        stop();
        throw error;
      }
    },
    stop,
  };
}
