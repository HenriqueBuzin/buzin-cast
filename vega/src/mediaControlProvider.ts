/* eslint-disable @amazon-devices/kepler/sdl-package-version-check-imports -- The documented Media Controls API is available in both Vega React Native runtimes. */
import {MediaControlServerComponentAsync} from '@amazon-devices/kepler-media-controls';
import type {
  IMediaControlHandlerAsync, IMediaControlServerAsync, IMediaMetadata, IMediaSessionId, MediaSessionState,
} from '@amazon-devices/kepler-media-controls';
import type {IComponentInstance} from '@amazon-devices/react-native-kepler';

type MediaCommands = Partial<Record<'play' | 'pause' | 'toggle' | 'next' | 'previous', (session: number) => void>>;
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

  const send = (command: keyof MediaCommands) => async (id?: IMediaSessionId) => {
    const active = state?.id.id;
    const perform = commands[command];
    if (active === undefined || (id && id.id !== active) || !perform) {
      throw new Error('Media control unavailable');
    }
    perform(active);
  };
  const unsupported = async () => {throw new Error('Media control unsupported');};
  const handler: IMediaControlHandlerAsync = {
    handlePlay: send('play'),
    handlePause: send('pause'),
    handleTogglePlayPause: send('toggle'),
    handleNext: send('next'),
    handlePrevious: send('previous'),
    handleStop: unsupported,
    handleStartOver: unsupported,
    handleFastForward: unsupported,
    handleRewind: unsupported,
    handleSetPlaybackSpeed: unsupported,
    handleSkipForward: unsupported,
    handleSkipBackward: unsupported,
    handleSeek: unsupported,
    handleSetAudioVolume: unsupported,
    handleSetAudioTrack: unsupported,
    handleEnableTextTrack: unsupported,
    handleDisableTextTrack: unsupported,
    handleEnableShuffle: unsupported,
    handleSetRepeatMode: unsupported,
    handleSetRating: unsupported,
    handleCustomAction: unsupported,
    async handleGetSessionState(id) {
      return state && (!id || state.id.id === id.id) ? [state] : [];
    },
    async handleGetMetadataInfo(id) {
      const active = state?.mediaInfo?.id;
      if (!metadata || !active || active.contentId !== id.contentId || active.catalogName !== id.catalogName) {
        throw new Error('Media metadata unavailable');
      }
      return metadata;
    },
  };

  function clear() {
    if (!state) {return;}
    state = undefined;
    metadata = undefined;
    try {server?.updateMediaSessionStates([]);} catch { /* The OS can release the endpoint first. */ }
  }

  return {
    publish(next: MediaSessionState, info?: IMediaMetadata) {
      try {
        if (!server) {
          const endpoint = MediaControlServerComponentAsync.getOrMakeServer();
          endpoint.setHandlerForComponent(handler, component);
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
