/* eslint-disable @amazon-devices/kepler/sdl-package-version-check-imports -- The documented Media Controls API is available in both Vega React Native runtimes. */
import {MediaControlServerComponentAsync} from '@amazon-devices/kepler-media-controls';
import type {
  IMediaControlHandlerAsync, IMediaControlServerAsync, IMediaMetadata, IMediaSessionId, MediaSessionState,
} from '@amazon-devices/kepler-media-controls';
import type {IComponentInstance} from '@amazon-devices/react-native-kepler';

type MediaCommand = 'play' | 'pause' | 'toggle' | 'next' | 'previous' | 'fastForward' | 'rewind' | 'stop';
type MediaCommands = Partial<Record<MediaCommand, (session: number) => void>> & {
  seek?: (seconds: number) => void;
};
// Music and video share a component. A later publish must restore its own
// handler, and an old view must never clear the replacement's media session.
const owners = new WeakMap<IComponentInstance, IMediaControlHandlerAsync>();
let nextSessionId = 0;

export function allocateMediaControlId() {
  return ++nextSessionId;
}

export function mediaTime(seconds: number) {
  const whole = Math.floor(seconds);
  return {seconds: whole, nanoseconds: Math.floor((seconds - whole) * 1e9)};
}

export function createMediaControlProvider(component: IComponentInstance, commands: MediaCommands) {
  let server: IMediaControlServerAsync | undefined;
  let state: MediaSessionState | undefined;
  let metadata: IMediaMetadata | undefined;

  function activeSession(id?: IMediaSessionId) {
    const active = state?.id.id;
    if (owners.get(component) !== handler || active === undefined || (id && id.id !== active)) {
      throw new Error('Media control unavailable');
    }
    return active;
  }

  const send = (command: MediaCommand) => async (id?: IMediaSessionId) => {
    const perform = commands[command];
    if (!perform) {throw new Error('Media control unavailable');}
    perform(activeSession(id));
  };
  const unsupported = async () => {throw new Error('Media control unsupported');};
  const handler: IMediaControlHandlerAsync = {
    handlePlay: send('play'),
    handlePause: send('pause'),
    handleTogglePlayPause: send('toggle'),
    handleNext: send('next'),
    handlePrevious: send('previous'),
    handleStop: commands.stop ? send('stop') : unsupported,
    handleStartOver: unsupported,
    handleFastForward: send('fastForward'),
    handleRewind: send('rewind'),
    handleSetPlaybackSpeed: unsupported,
    handleSkipForward: unsupported,
    handleSkipBackward: unsupported,
    async handleSeek({seconds, nanoseconds}, id) {
      if (!commands.seek) {return unsupported();}
      activeSession(id);
      if (!Number.isSafeInteger(seconds) || seconds < 0 ||
          !Number.isInteger(nanoseconds) || nanoseconds < 0 || nanoseconds >= 1e9) {
        throw new Error('Invalid media position');
      }
      commands.seek(seconds + nanoseconds / 1e9);
    },
    handleSetAudioVolume: unsupported,
    handleSetAudioTrack: unsupported,
    handleEnableTextTrack: unsupported,
    handleDisableTextTrack: unsupported,
    handleEnableShuffle: unsupported,
    handleSetRepeatMode: unsupported,
    handleSetRating: unsupported,
    handleCustomAction: unsupported,
    async handleGetSessionState(id) {
      return owners.get(component) === handler && state && (!id || state.id.id === id.id) ? [state] : [];
    },
    async handleGetMetadataInfo(id) {
      const active = state?.mediaInfo?.id;
      if (owners.get(component) !== handler || !metadata || !active || active.contentId !== id.contentId || active.catalogName !== id.catalogName) {
        throw new Error('Media metadata unavailable');
      }
      return metadata;
    },
  };

  function clear() {
    if (!state) {return;}
    state = undefined;
    metadata = undefined;
    if (owners.get(component) !== handler) {return;}
    owners.delete(component);
    try {server?.updateMediaSessionStates([]);} catch { /* The OS can release the endpoint first. */ }
  }

  return {
    publish(next: MediaSessionState, info?: IMediaMetadata) {
      try {
        if (!server || owners.get(component) !== handler) {
          const endpoint = MediaControlServerComponentAsync.getOrMakeServer();
          endpoint.setHandlerForComponent(handler, component);
          owners.set(component, handler);
          server = endpoint;
        }
        state = next;
        metadata = info;
        server.updateMediaSessionStates([next]);
      } catch {clear();}
    },
    clear,
  };
}
