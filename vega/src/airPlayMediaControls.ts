/* eslint-disable @amazon-devices/kepler/sdl-package-version-check-imports -- The documented Media Controls API is available in both Vega React Native runtimes. */
import {Action, PlaybackStatus} from '@amazon-devices/kepler-media-controls';
import {MediaId} from '@amazon-devices/kepler-media-types';
import type {IComponentInstance} from '@amazon-devices/react-native-kepler';
import type {NowPlaying} from './airPlayNowPlaying';
import {allocateMediaControlId, createMediaControlProvider, mediaTime} from './mediaControlProvider';
import Network from './turbo-modules/BuzinNetwork';

export type AirPlayAudioPhase = 'waiting' | 'preparing' | 'playing' | 'stopped' | 'error';

export function createAirPlayMediaControls(component: IComponentInstance | undefined) {
  let sender = 0;
  let sessionId = 0;
  const send = (action: string) => () => {
    if (!Network.sendAirPlayMediaCommand(action, sender)) {
      throw new Error('AirPlay audio sender unavailable');
    }
  };
  const endpoint = component && createMediaControlProvider(component, {
    play: send('play'), pause: send('pause'), toggle: send('playpause'),
    next: send('nextitem'), previous: send('previtem'),
  });
  const clear = () => {
    sender = 0;
    endpoint?.clear();
  };
  function update(id: number | undefined, phase: AirPlayAudioPhase, track: NowPlaying) {
    if (!component || !endpoint || id === undefined || !Number.isSafeInteger(id) || id < 1 || phase === 'error' || phase === 'stopped') {
      clear();
      return;
    }
    if (id !== sender) {
      sender = id;
      sessionId = allocateMediaControlId();
    }
    const mediaId = new MediaId(String(sessionId), component.name);
    endpoint.publish({
      id: {id: sessionId},
      playbackState: {
        playbackStatus: phase === 'playing' ? PlaybackStatus.PLAYING :
          phase === 'preparing' ? PlaybackStatus.BUFFERING : PlaybackStatus.PAUSED,
        playbackSpeed: phase === 'playing' ? 1 : 0,
        position: track.progress && {
          position: mediaTime(track.progress.elapsed), updatedAtTime: mediaTime(Date.now() / 1000),
        },
      },
      mediaInfo: {
        id: mediaId, hasVideo: false,
        availableAudioTracks: [], availableTextTracks: [],
        duration: track.progress && mediaTime(track.progress.duration),
      },
      capabilities: {
        actions: [Action.PLAY, Action.PAUSE, Action.TOGGLE_PLAY_PAUSE, Action.NEXT, Action.PREVIOUS],
        speeds: [], ratings: [], forwardSkipSteps: [], backwardSkipSteps: [],
      },
      controls: [],
    }, {
      mediaId, title: track.title, album: track.album,
      artists: track.artist ? [{name: track.artist, id: track.artist}] : [],
      artwork: [],
    });
  }

  return {update, clear};
}
