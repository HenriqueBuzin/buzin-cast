/* eslint-disable @amazon-devices/kepler/sdl-package-version-check-imports -- OS 2.0 system player selected by the SDK resolver; validated with doctor and VVD. */
import {MediaError, VideoPlayer} from '@amazon-devices/react-native-w3cmedia';
import {Action, PlaybackStatus} from '@amazon-devices/kepler-media-controls';
import {MediaId} from '@amazon-devices/kepler-media-types';
import type {IComponentInstance} from '@amazon-devices/react-native-kepler';
import Network from './turbo-modules/BuzinNetwork';
import {createAdaptivePlayback} from './adaptivePlayback';
import {createMirrorPlayback} from './mirrorPlayback';
import {allocateMediaControlId, createMediaControlProvider, mediaTime} from './mediaControlProvider';

export type PlaybackState =
  | 'loading'
  | 'playing'
  | 'paused'
  | 'ended'
  | 'error';
export type PlaybackSnapshot = {
  state: PlaybackState;
  seconds: number;
  sourceId?: number;
  retryAttempt?: number;
  duration?: number;
  seekRange?: {start: number; end: number};
  speed?: number;
  localVolume?: number;
};
export type VideoControls = {
  seekFromControls(seconds: number, relative?: boolean): void;
  setSpeed(speed: number): void;
  setLocalVolume?(level: number): void;
};
export type PlaybackRequest = {
  url: string;
  headers: Record<string, string>;
  position: number;
  speed: number;
  mimeType?: string;
  autoplay?: boolean;
  recoverNetwork?: boolean;
  liveMirror?: boolean;
  readMirrorPlayback?: () => string;
};

type PlaybackControls = {
  component?: IComponentInstance;
  title?: string;
  onPlayingChange?: (playing: boolean) => void;
  onStop?: () => boolean;
};

// A quick Back/reopen must wait for the previous native decoder to be released.
let releaseBarrier: Promise<void> = Promise.resolve();
const SAMPLE = '/pkg/assets/raw/media/playback-sample.mp4';
export const MAX_NETWORK_RETRIES = 3;
const RETRY_INTERVAL_MS = 1500;
const HTTP_CHECK_TIMEOUT_MS = 2000;
export const MEDIA_SEEK_STEP_SECONDS = 10;

function isNativeNetworkError(error: MediaError | null | undefined): boolean {
  if (!error) {return false;}
  if (error.code === MediaError.MEDIA_ERR_NETWORK) {return true;}
  // The Vega HTTP source can report a server response as MEDIA_ERR_DECODE.
  // Only accept transient statuses from its HTTP status parser.
  return error.message.includes('gst_soup_http_src_parse_status') &&
    /\n[^\r\n]* \((?:408|5\d\d)\), URL:/.test(error.message);
}

function networkRecoveryEnabled(): boolean {
  try {return Network.getNetworkRecovery();} catch {return true;}
}

export function createPlaybackSession(
  onReady: (player: VideoPlayer) => void,
  onChange: (snapshot: PlaybackSnapshot) => void,
  request?: PlaybackRequest | null,
  controls?: PlaybackControls,
) {
  const previousRelease = releaseBarrier;
  let player: VideoPlayer | undefined;
  let initialized = false;
  let surface: string | undefined;
  let sourceGeneration = 0;
  // Network retries keep the presentation of the current video.
  let sourceId = 0;
  let sourceStarted = false;
  let sourceReady = false;
  let adaptive: ReturnType<typeof createAdaptivePlayback> | undefined;
  let mirror: ReturnType<typeof createMirrorPlayback> | undefined;
  let sourceBarrier: Promise<void> = Promise.resolve();
  let failed = false;
  let closed = false;
  let closing: Promise<void> | undefined;
  let timer: ReturnType<typeof setInterval> | undefined;
  let snapshot: PlaybackSnapshot = {state: 'loading', seconds: 0};
  const listeners: Array<[string, () => void]> = [];
  let position: number | undefined;
  let speed = 1;
  let senderVolume = 1;
  let localVolume = 1;
  let volumeOverride = false;
  let volumeOnPlaying = false;
  let hasSource = request !== null;
  let autoplay = true;
  let currentSource: PlaybackRequest | undefined;
  let retryAttempt = 0;
  let retryTimer: ReturnType<typeof setTimeout> | undefined;
  let cancelHttpCheck: (() => void) | undefined;
  let recovering = false;
  let mediaSessionId = 0;
  let mediaObservation = '';
  const component = controls?.component;
  const mediaControls = component && createMediaControlProvider(component, {
    play: () => setPlaying(true), pause: () => setPlaying(false), toggle: togglePause,
    stop: controls?.onStop ? id => {
      if (closed || !hasSource || id !== mediaSessionId || !controls.onStop?.()) {
        throw new Error('Media control unavailable');
      }
    } : undefined,
    fastForward: () => seekFromControls(MEDIA_SEEK_STEP_SECONDS, true),
    rewind: () => seekFromControls(-MEDIA_SEEK_STEP_SECONDS, true),
    seek: seconds => seekFromControls(seconds),
  });
  function observe() {
    if (!timer) {
      timer = setInterval(() => {
        if (!hasSource) {return;}
        try {
          publish();
        } catch {
          fail();
        }
      }, 250);
    }
  }
  function load(source: PlaybackRequest) {
    if (!player || !initialized || closed) {
      throw new Error('Player is not ready');
    }
    cancelRetry();
    retryAttempt = 0;
    currentSource = source;
    localVolume = 1;
    ++sourceId;
    mediaSessionId = mediaControls && !source.liveMirror ? allocateMediaControlId() : 0;
    position = source.position || undefined;
    speed = source.speed;
    autoplay = source.autoplay !== false;
    return configure(source);
  }

  // Keep the sender's level (including mute) separate from this video's
  // attenuation. The bundled diagnostic sample always has a 15% ceiling.
  function outputVolume(level = localVolume) {
    return senderVolume * level * (currentSource ? 1 : 0.15);
  }

  function configure(source: PlaybackRequest) {
    ++sourceGeneration;
    failed = false;
    hasSource = true;
    sourceStarted = false;
    sourceReady = false;
    volumeOnPlaying = true;
    const generation = sourceGeneration;
    publish('loading');
    // Interrupt an in-flight manifest request before waiting on its load.
    const interrupted = adaptive?.stop();
    interrupted?.catch(() => {});
    mirror?.stop();
    mirror = undefined;
    sourceBarrier = sourceBarrier.catch(() => {}).then(async () => {
      await interrupted;
      adaptive = undefined;
      if (closed || generation !== sourceGeneration || !player) {return;}
      const volumeAtLoad = outputVolume();
      player.volume = volumeAtLoad;
      sourceStarted = true;
      if (source.readMirrorPlayback) {
        mirror = createMirrorPlayback(player, source.readMirrorPlayback, () => {
          if (generation === sourceGeneration) {handleError(false);}
        });
        mirror.load();
      } else if (source.mimeType) {
        const initialPosition = position ?? 0;
        adaptive = createAdaptivePlayback(player, (retryable) => {
          if (generation === sourceGeneration) {handleError(retryable);}
        });
        await adaptive.load(source.url, initialPosition, source.mimeType, source.headers);
        if (closed || generation !== sourceGeneration) {return;}
        if (position !== undefined && position !== initialPosition) {
          player.currentTime = position;
        }
        position = undefined;
        if (!autoplay) {recovering = false;}
      } else if (Object.keys(source.headers).length) {
        player.setSrcWithCustomHeaders(source.url, source.headers);
      } else {
        // The native custom-header setter rejects an empty header list.
        player.src = source.url;
      }
      if (closed || generation !== sourceGeneration || retryTimer !== undefined || failed) {return;}
      const volumeAtReady = outputVolume();
      if (volumeAtReady !== volumeAtLoad) {player.volume = volumeAtReady;}
      // Both URL loads and MSE attachment reset the native playback rate.
      player.playbackRate = speed;
      sourceReady = true;
      if (!autoplay && !recovering) {publish('paused');}
      else if (autoplay && surface) {play();}
    });
    sourceBarrier.catch(() => {
      if (generation === sourceGeneration && retryTimer === undefined) {fail();}
    });
    observe();
    return sourceBarrier;
  }

  function recordQuality() {
    let total = -1;
    let dropped = -1;
    try {
      if (initialized && player && !failed) {
        const quality = player.getVideoPlaybackQuality();
        if (Number.isInteger(quality.totalVideoFrames) && quality.totalVideoFrames >= 0 && quality.totalVideoFrames <= 4294967295 &&
            Number.isInteger(quality.droppedVideoFrames) && quality.droppedVideoFrames >= 0 && quality.droppedVideoFrames <= quality.totalVideoFrames) {
          total = quality.totalVideoFrames;
          dropped = quality.droppedVideoFrames;
        }
      }
    } catch { /* Some platform players do not expose video counters. */ }
    try {Network.recordVideoPlaybackQuality(total, dropped, !!surface);} catch { /* Diagnostics must not interrupt playback. */ }
  }

  function clearMediaControls() {
    mediaObservation = '';
    mediaControls?.clear();
  }

  function seekableRange(seconds: number) {
    if (!player || !sourceReady || recovering) {return undefined;}
    try {
      const ranges = player.seekable;
      for (let index = 0; index < ranges.length; ++index) {
        const start = ranges.start(index);
        const end = ranges.end(index);
        if (Number.isFinite(start) && Number.isFinite(end) && start >= 0 && end > start &&
            (ranges.length === 1 || (seconds >= start && seconds <= end))) {
          return {start, end};
        }
      }
    } catch { /* A player without an available range can still play and pause. */ }
  }

  function seekFromControls(seconds: number, relative = false) {
    if (closed || !hasSource || failed || !Number.isFinite(seconds)) {
      throw new Error('Playback is not seekable');
    }
    const current = player?.currentTime ?? snapshot.seconds;
    const range = seekableRange(current);
    if (!range || !Number.isFinite(current)) {throw new Error('Playback is not seekable');}
    const target = relative ? current + seconds : seconds;
    seek(Math.max(range.start, Math.min(range.end, target)));
  }

  function publishMediaControls() {
    if (!mediaControls || !component) {return;}
    if (!surface || !hasSource || !mediaSessionId || snapshot.state === 'ended' || snapshot.state === 'error') {
      clearMediaControls();
      return;
    }
    const status = snapshot.state === 'playing' ? PlaybackStatus.PLAYING :
      snapshot.state === 'paused' || !autoplay ? PlaybackStatus.PAUSED : PlaybackStatus.BUFFERING;
    try {
      const duration = snapshot.duration;
      const hasVideo = (player?.videoWidth ?? 0) > 0;
      const playbackSpeed = status === PlaybackStatus.PLAYING ? speed : 0;
      const range = snapshot.seekRange;
      const observation = `${mediaSessionId}:${status}:${Math.floor(snapshot.seconds)}:${duration}:${hasVideo}:${playbackSpeed}:${range?.start}:${range?.end}`;
      if (observation === mediaObservation) {return;}
      mediaObservation = observation;
      const mediaId = new MediaId(String(mediaSessionId), component.name);
      mediaControls.publish({
        id: {id: mediaSessionId},
        playbackState: {
          playbackStatus: status, playbackSpeed,
          position: {position: mediaTime(snapshot.seconds), updatedAtTime: mediaTime(Date.now() / 1000)},
        },
        mediaInfo: {
          id: mediaId, hasVideo, availableAudioTracks: [], availableTextTracks: [],
          duration: duration !== undefined && Number.isFinite(duration) && duration > 0 ? mediaTime(duration) : undefined,
          seekRangeStart: range && mediaTime(range.start),
          seekRangeEnd: range && mediaTime(range.end),
        },
        capabilities: {
          actions: [Action.PLAY, Action.PAUSE, Action.TOGGLE_PLAY_PAUSE,
            ...(controls?.onStop ? [Action.STOP] : []),
            ...(range ? [Action.FAST_FORWARD, Action.REWIND, Action.SEEK] : [])],
          speeds: [], ratings: [], forwardSkipSteps: [], backwardSkipSteps: [],
        },
        controls: [],
      }, {mediaId, title: controls?.title, artwork: []});
    } catch {clearMediaControls();}
  }

  function publish(state = snapshot.state) {
    if (closed || (failed && state !== 'error')) {
      return;
    }
    if (recovering && state === 'loading') {
      snapshot = {state, seconds: position ?? snapshot.seconds, retryAttempt};
    } else if (state === 'loading' && currentSource) {
      // The decoder may still expose the previous sender's clock until metadata arrives.
      snapshot = {state, seconds: position ?? currentSource.position};
    } else if (initialized && player && !failed) {
      const seconds = player.currentTime;
      snapshot = {
        state,
        seconds: Number.isFinite(seconds) && seconds >= 0 ? seconds : 0,
      };
      if (controls && !currentSource?.liveMirror && hasSource && sourceReady) {
        snapshot.seekRange = seekableRange(snapshot.seconds);
        try {
          const duration = player.duration;
          if (Number.isFinite(duration) && duration > 0) {snapshot.duration = duration;}
        } catch { /* A live source may not expose a duration. */ }
        if (speed !== 1) {snapshot.speed = speed;}
      }
    } else {
      snapshot = {state, seconds: snapshot.seconds};
    }
    if (controls && hasSource && sourceId) {snapshot.sourceId = sourceId;}
    if (hasSource && localVolume !== 1) {snapshot.localVolume = localVolume;}
    try {
      Network.recordPlaybackState(state, snapshot.seconds);
    } catch {
      snapshot = {...snapshot, state: 'error'};
    }
    recordQuality();
    publishMediaControls();
    onChange(snapshot);
  }

  function fail() {
    if (closed || failed) {
      return;
    }
    failed = true;
    cancelRetry();
    mirror?.stop();
    if (timer) {
      clearInterval(timer);
      timer = undefined;
    }
    // Preserve the last observation if a native getter is no longer available.
    publish('error');
  }

  function cancelRetry() {
    cancelHttpCheck?.();
    cancelHttpCheck = undefined;
    if (retryTimer !== undefined) {
      clearTimeout(retryTimer);
      retryTimer = undefined;
    }
    recovering = false;
  }

  function canRetry(source: PlaybackRequest | undefined): source is PlaybackRequest {
    return !!source && source.recoverNetwork !== false && /^https?:\/\//i.test(source.url) &&
      retryAttempt < MAX_NETWORK_RETRIES && networkRecoveryEnabled();
  }

  function handleError(retryable: boolean) {
    if (closed || failed || retryTimer !== undefined || snapshot.state === 'ended') {return;}
    const source = currentSource;
    if (!retryable || !canRetry(source)) {
      fail();
      return;
    }
    position ??= snapshot.seconds;
    recovering = true;
    sourceStarted = false;
    sourceReady = false;
    const generation = ++sourceGeneration;
    retryTimer = setTimeout(() => {
      retryTimer = undefined;
      if (!closed && generation === sourceGeneration) {configure(source);}
    }, ++retryAttempt * RETRY_INTERVAL_MS);
    publish('loading');
  }

  function handleNativeError() {
    if (closed || failed || cancelHttpCheck || retryTimer !== undefined || snapshot.state === 'ended') {return;}
    const error = player?.error;
    if (isNativeNetworkError(error)) {handleError(true); return;}
    const source = currentSource;
    const diagnostic = error?.message ?? '';
    const incompleteHttpSource = diagnostic.includes('gst_type_find_element_chain_do_typefinding') ||
      (diagnostic.includes('gst_base_src_loop') && diagnostic.includes('GstSoupHTTPSrc:'));
    if (adaptive || error?.code !== MediaError.MEDIA_ERR_DECODE || !incompleteHttpSource || !canRetry(source)) {
      handleError(false);
      return;
    }
    // The native type finder may see an empty stream when the HTTP error
    // is lost. Check the same URL without downloading or decoding the media.
    const controller = new AbortController();
    const timeout = setTimeout(() => controller.abort(), HTTP_CHECK_TIMEOUT_MS);
    const cancel = () => {clearTimeout(timeout); controller.abort();};
    cancelHttpCheck = cancel;
    const finish = (retryable: boolean) => {
      clearTimeout(timeout);
      if (cancelHttpCheck !== cancel) {return;}
      cancelHttpCheck = undefined;
      handleError(retryable);
    };
    fetch(source.url, {method: 'HEAD', headers: source.headers, signal: controller.signal})
      .then(response => finish(response.status === 408 || (response.status >= 500 && response.status < 600)),
        () => finish(true));
  }

  function play() {
    const generation = sourceGeneration;
    player?.play().catch(() => {
      if (generation === sourceGeneration) {
        handleNativeError();
      }
    });
  }

  function setPlaying(value: boolean) {
    if (closed) {return;}
    autoplay = value;
    controls?.onPlayingChange?.(value);
    if (sourceReady && surface && player) {
      try {
        if (value) {play();}
        else {
          player.pause();
          if (!recovering) {publish('paused');}
        }
      } catch {fail();}
    }
  }

  function togglePause() {
    if (!closed && initialized && player) {
      setPlaying(recovering || !sourceReady ? !autoplay : player.paused);
    }
  }

  function seek(seconds: number) {
    if (!closed && hasSource && player) {
      if (sourceReady && (!recovering || player.readyState > 0)) {player.currentTime = seconds;}
      else {position = seconds;}
    }
  }

  const starting = previousRelease.then(async () => {
    if (closed) {
      return;
    }
    publish('loading');
    player = new VideoPlayer();
    for (const state of ['playing', 'paused', 'ended', 'error'] as const) {
      const event = state === 'paused' ? 'pause' : state;
      const handler = () => {
        try {
          if (!sourceStarted) {return;}
          if (state === 'error') {
            handleNativeError();
          } else {
            if (recovering && state === 'paused') {return;}
            recovering = false;
            if (state === 'playing' && volumeOnPlaying && volumeOverride && !closed && player) {
              // Vega may acknowledge volume before the native pipeline can
              // apply it. Reapply the combined level when playback starts.
              player.volume = outputVolume();
              volumeOnPlaying = false;
            }
            publish(state);
          }
        } catch {
          fail();
        }
      };
      listeners.push([event, handler]);
      player.addEventListener(event, handler);
    }
    await player.initialize();
    initialized = true;
    if (closed) {
      return;
    }
    const applyInitialPosition = () => {
      if (!closed && !failed && sourceStarted && !adaptive && player) {
        try {
          const target = position;
          position = undefined;
          if (target !== undefined) {player.currentTime = target;}
          if (recovering && !autoplay) {
            recovering = false;
            publish('paused');
          }
        } catch {
          fail();
        }
      }
    };
    listeners.push(['loadedmetadata', applyInitialPosition]);
    player.addEventListener('loadedmetadata', applyInitialPosition);
    if (request) {
      load(request);
    } else if (request === undefined) {
      if (mediaControls) {mediaSessionId = allocateMediaControlId();}
      player.volume = outputVolume();
      volumeOnPlaying = true;
      sourceStarted = true;
      player.src = SAMPLE;
      sourceReady = true;
    }
    onReady(player);
    observe();
  });
  // Attach rejection handling immediately, including cancellation during init.
  starting.catch(fail);

  const videoControls: VideoControls = {
    seekFromControls,
    setSpeed(value) {
      if (!closed && sourceReady && player) {player.playbackRate = value;}
      speed = value;
    },
    setLocalVolume(level) {
      if (closed || failed || !hasSource || currentSource?.liveMirror || level === localVolume) {return;}
      if (!Number.isFinite(level) || level < 0 || level > 1) {
        throw new Error('Invalid local volume');
      }
      if (sourceReady && player) {player.volume = outputVolume(level);}
      localVolume = level;
      volumeOverride = true;
      // Update the gesture immediately without polling the player or logging a
      // new playback position for every step.
      snapshot = {...snapshot, localVolume};
      onChange(snapshot);
    },
  };
  return {
    ...videoControls,
    load,
    clearSource() {
      if (closed || !hasSource) {return;}
      const hubVideo = !!controls?.onStop && !currentSource?.liveMirror;
      const direct = hubVideo && sourceStarted && !adaptive;
      cancelRetry();
      ++sourceGeneration;
      hasSource = false;
      sourceStarted = false;
      sourceReady = false;
      currentSource = undefined;
      position = undefined;
      mediaSessionId = 0;
      clearMediaControls();
      adaptive?.stop().catch(() => {});
      mirror?.stop();
      mirror = undefined;
      if (direct && player) {
        // Disconnect progressive HTTP without deinitializing the shared player.
        // The 1.1 runtime has only the native setter. Newer runtimes emit an
        // error on empty src assignment and support the DOM unload sequence.
        try {
          if (typeof player.removeAttribute === 'function') {
            player.removeAttribute('src');
            player.load();
          } else {player.src = '';}
        } catch { /* Receiver also pauses on release. */ }
      }
      if (hubVideo) {
        snapshot = {state: 'loading', seconds: 0};
        try {Network.recordPlaybackState('stopped', 0);} catch { /* Diagnostic only. */ }
      }
    },
    setVolume(value: number) {
      if (!Number.isFinite(value) || value < 0 || value > 1) {
        throw new Error('Invalid playback volume');
      }
      if (closed) {return;}
      senderVolume = value;
      volumeOverride = true;
      if (sourceReady && player) {player.volume = outputVolume();}
    },
    attachSurface(handle: string) {
      if (!closed && initialized && player) {
        try {
          player.setSurfaceHandle(handle);
          surface = handle;
          if (hasSource && sourceReady && autoplay) {play();}
        } catch {
          fail();
        }
      }
    },
    detachSurface(handle: string) {
      if (!closed && initialized && player && surface === handle) {
        player.clearSurfaceHandle(handle);
        surface = undefined;
        recordQuality();
        clearMediaControls();
      }
    },
    setPlaying,
    seek,
    togglePause,
    stop(): Promise<void> {
      if (closing) {
        return closing;
      }
      closed = true;
      clearMediaControls();
      cancelRetry();
      mirror?.stop();
      if (timer) {
        clearInterval(timer);
      }
      const pending = player && !initialized ? player : undefined;
      if (pending) {
        for (const [event, handler] of listeners) {
          pending.removeEventListener(event, handler);
        }
        player = undefined;
      }
      const releasing = (
        pending
          ? Promise.resolve().then(() => pending.deinitialize())
          : starting.catch(() => {})
      ).then(async () => {
        // Cancel adaptive downloads before releasing the native player.
        let adaptiveReleaseError: unknown;
        try {await adaptive?.stop();} catch (error) {adaptiveReleaseError = error;}
        await sourceBarrier.catch(() => {});
        if (player) {
          for (const [event, handler] of listeners) {
            player.removeEventListener(event, handler);
          }
          try {
            if (initialized) {
              player.pause();
            }
          } finally {
            await player.deinitialize();
          }
          player = undefined;
        }
        if (adaptiveReleaseError) {throw adaptiveReleaseError;}
        initialized = false; surface = undefined;
        recordQuality();
        Network.recordPlaybackState('released', snapshot.seconds);
      });
      // A failed release is reported, but does not leave an unhandled rejection.
      closing = releasing.catch(() => {
        try {
          Network.recordPlaybackState('error', snapshot.seconds);
        } catch {
          // No further writes are possible if the sandbox storage failed.
        }
      });
      // Cleanup failure is reported above. The next session must still be
      // allowed to initialize once this attempt has finished.
      releaseBarrier = closing;
      return closing;
    },
  };
}
