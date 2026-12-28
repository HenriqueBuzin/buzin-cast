import {decode} from 'base-64';
import {photoSource} from './dlnaPhoto';

type Track = {title?: string; artist?: string; album?: string};
export type NowPlaying = Track & {
  artwork?: ReturnType<typeof photoSource>;
  progress?: {elapsed: number; duration: number};
  positionClock?: {seconds: number; flushes: number};
};
const metadataLimit = 4 * Math.ceil(64 * 1024 / 3);
const artworkLimit = 4 * Math.ceil(512 * 1024 / 3);

function parseTrack(value: string): Track {
  const data = decode(value);
  const bytes = Uint8Array.from(data, character => character.charCodeAt(0));
  const view = new DataView(bytes.buffer);
  const tags: Record<string, keyof Track | undefined> = {minm: 'title', asar: 'artist', asal: 'album'};
  const track: Track = {};
  function read(start: number, end: number, depth: number) {
    for (let offset = start; offset < end;) {
      if (end - offset < 8) {throw new Error('Truncated DMAP header');}
      const tag = data.slice(offset, offset + 4);
      const length = view.getUint32(offset + 4);
      const payload = offset + 8;
      offset = payload + length;
      if (offset > end) {throw new Error('Truncated DMAP payload');}
      if (['mlit', 'mcon', 'mlcl'].includes(tag) && depth < 8) {
        read(payload, offset, depth + 1);
      } else {
        const field = tags[tag];
        if (field && length <= 2048) {
          const encoded = Array.from(bytes.subarray(payload, offset), byte => '%' + byte.toString(16).padStart(2, '0'));
          track[field] = Array.from(decodeURIComponent(encoded.join('')), character => {
            const code = character.charCodeAt(0);
            return code < 32 || code === 127 ? ' ' : character;
          }).join('').trim();
        }
      }
    }
  }
  read(0, bytes.length, 0);
  return track;
}

export function updateNowPlaying(current: NowPlaying, packet: string): NowPlaying {
  let update;
  try {update = JSON.parse(packet);}
  catch {return current;}
  if (!update || typeof update !== 'object') {return current;}
  const next: NowPlaying = update.reset === true ? {} : {...current};
  if (typeof update.metadata === 'string' && update.metadata.length <= metadataLimit) {
    try {
      const track = parseTrack(update.metadata);
      if (track.title !== next.title || track.artist !== next.artist || track.album !== next.album) {
        next.progress = undefined;
      }
      next.title = track.title;
      next.artist = track.artist;
      next.album = track.album;
    } catch { /* Leave the current title and artist visible. */ }
  }
  if (typeof update.artwork === 'string' && update.artwork.length <= artworkLimit) {
    try {
      const bytes = Uint8Array.from(decode(update.artwork), character => character.charCodeAt(0));
      next.artwork = bytes.length ? photoSource(bytes.buffer, 4 * 1024 * 1024) : undefined;
    } catch { /* An unsupported image does not affect the track. */ }
  }
  if (Array.isArray(update.progress) && update.progress.length === 2) {
    const [position, duration] = update.progress;
    if (Number.isSafeInteger(position) && Number.isSafeInteger(duration) &&
        duration > 0 && position >= 0 && position <= duration) {
      next.progress = {elapsed: position / 44100, duration: duration / 44100};
    }
  }
  return next;
}

// Progress updates are sparse. Use the actual decoder clock between updates
// so pauses, underruns and time spent waiting for a sender don't add time.
export function followNowPlaying(current: NowPlaying, packet: string, state: {
  phase: string; seconds: number; flushes?: number;
}): NowPlaying {
  const next = packet ? updateNowPlaying(current, packet) : current;
  const progress = next.progress;
  if (!progress) {return next;}
  const previous = current.positionClock;
  const flushes = state.flushes ?? 0;
  const seconds = Number.isFinite(state.seconds) && state.seconds >= 0 ? state.seconds : 0;
  const playing = state.phase === 'playing';
  const delta = playing && progress === current.progress && previous?.flushes === flushes
    ? Math.max(0, seconds - previous.seconds) : 0;
  if (previous?.seconds === seconds && previous.flushes === flushes && next === current) {return current;}
  return {
    ...next,
    positionClock: {seconds, flushes},
    progress: {...progress, elapsed: Math.min(progress.duration, progress.elapsed + delta)},
  };
}
