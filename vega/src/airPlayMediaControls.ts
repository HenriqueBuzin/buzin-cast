/* eslint-disable @amazon-devices/kepler/sdl-package-version-check-imports -- The documented Media Controls API is available in both Vega React Native runtimes. */
import {
  Action, MediaControlServerComponentAsync, PlaybackStatus,
} from '@amazon-devices/kepler-media-controls';
import type {
  IMediaControlHandlerAsync, IMediaControlServerAsync, IMediaSessionId, MediaSessionState,
} from '@amazon-devices/kepler-media-controls';
import {MediaId} from '@amazon-devices/kepler-media-types';
import type {IComponentInstance} from '@amazon-devices/react-native-kepler';
import type {NowPlaying} from './airPlayNowPlaying';
import Network from './turbo-modules/BuzinNetwork';

export type AirPlayAudioPhase = 'waiting' | 'preparing' | 'playing' | 'stopped' | 'error';

function mediaTime(seconds: number) {
  const whole = Math.floor(seconds);
  return {seconds: whole, nanoseconds: Math.floor((seconds - whole) * 1e9)};
}

export function createAirPlayMediaControls(component: IComponentInstance | undefined) {
  let server: IMediaControlServerAsync | undefined;
  let session: MediaSessionState | undefined;
  let track: NowPlaying = {};

  const send = (action: string) => async (id?: IMediaSessionId) => {
    const active = session?.id.id;
    if (active === undefined || (id && id.id !== active) || !Network.sendAirPlayMediaCommand(action, active)) {
      throw new Error('AirPlay audio sender unavailable');
    }
  };
  const unsupported = async () => {throw new Error('AirPlay audio does not support this action');};
  const handler: IMediaControlHandlerAsync = {
    handlePlay: send('play'),
    handlePause: send('pause'),
    handleTogglePlayPause: send('playpause'),
    handleNext: send('nextitem'),
    handlePrevious: send('previtem'),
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
      return session && (!id || session.id.id === id.id) ? [session] : [];
    },
    async handleGetMetadataInfo(id) {
      const active = session?.mediaInfo?.id;
      if (!active || active.contentId !== id.contentId || active.catalogName !== id.catalogName) {
        throw new Error('AirPlay audio track unavailable');
      }
      return {
        mediaId: active,
        title: track.title,
        album: track.album,
        artists: track.artist ? [{name: track.artist, id: track.artist}] : [],
        artwork: [],
      };
    },
  };

  function clear() {
    if (!session) {return;}
    session = undefined;
    track = {};
    try {server?.updateMediaSessionStates([]);} catch { /* The OS can release the endpoint first. */ }
  }

  function update(id: number | undefined, phase: AirPlayAudioPhase, nowPlaying: NowPlaying) {
    if (!component || id === undefined || !Number.isSafeInteger(id) || id < 1 || phase === 'error' || phase === 'stopped') {
      clear();
      return;
    }
    if (!server) {
      try {
        const endpoint = MediaControlServerComponentAsync.getOrMakeServer();
        endpoint.setHandlerForComponent(handler, component);
        server = endpoint;
      } catch {return;}
    }
    track = nowPlaying;
    session = {
      id: {id},
      playbackState: {
        playbackStatus: phase === 'playing' ? PlaybackStatus.PLAYING :
          phase === 'preparing' ? PlaybackStatus.BUFFERING : PlaybackStatus.PAUSED,
        playbackSpeed: phase === 'playing' ? 1 : 0,
        position: track.progress && {
          position: mediaTime(track.progress.elapsed), updatedAtTime: mediaTime(Date.now() / 1000),
        },
      },
      mediaInfo: {
        id: new MediaId(String(id), component.name), hasVideo: false,
        availableAudioTracks: [], availableTextTracks: [],
        duration: track.progress && mediaTime(track.progress.duration),
      },
      capabilities: {
        actions: [Action.PLAY, Action.PAUSE, Action.TOGGLE_PLAY_PAUSE, Action.NEXT, Action.PREVIOUS],
        speeds: [], ratings: [], forwardSkipSteps: [], backwardSkipSteps: [],
      },
      controls: [],
    };
    try {server.updateMediaSessionStates([session]);} catch {clear();}
  }

  return {update, clear};
}
