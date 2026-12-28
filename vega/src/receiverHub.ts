// eslint-disable-next-line @amazon-devices/kepler/sdl-package-version-check-imports -- Shared by both Vega runtimes.
import type {IComponentInstance} from '@amazon-devices/react-native-kepler';
import {createAirPlayReceiver} from './airplayReceiver';
import {createCastV2Receiver} from './castV2Receiver';
import type {ConnectionApprovalRequest} from './connectionApproval';
import {createDlnaReceiver, DlnaPhotoView} from './dlnaReceiver';
import {createFCastReceiver} from './fcastReceiver';
import {createPlaybackSession, PlaybackSnapshot} from './playbackSession';
import {protocolFlags, readReceiverProtocols} from './receiverProtocols';
import Network from './turbo-modules/BuzinNetwork';

export const protocolNames = {mirror: 'AirPlay', dlna: 'DLNA', fcast: 'FCast', castv2: 'Cast V2'} as const;
export type HubProtocol = keyof typeof protocolNames;
// One AirPlay listener serves mirroring, music and remote video URLs.
export type HubMedia = HubProtocol | 'airplay';
export type HubStatus = Partial<Record<HubProtocol, 'ready' | 'failed'>>;
export type HubApproval = ConnectionApprovalRequest & {protocol: HubProtocol};
export type ReceiverSlot = {
  claim: (media?: 'url') => boolean;
  createSession: typeof createPlaybackSession;
};
type Receiver = ReturnType<typeof createAirPlayReceiver | typeof createCastV2Receiver |
  typeof createDlnaReceiver | typeof createFCastReceiver>;

type HubEvents = {
  status: (value: HubStatus) => void;
  active: (media: HubMedia | null) => void;
  ready: (token: number | null) => void;
  change: (snapshot: PlaybackSnapshot | null) => void;
  photo: (value: DlnaPhotoView | null) => void;
  pin: (value: string) => void;
  music: (token: number | null) => void;
  approval: (request: HubApproval | null) => void;
  failure: () => void;
};

export function createReceiverHub(events: HubEvents, component?: IComponentInstance) {
  const mask = readReceiverProtocols() ?? 0;
  const listeners = new Map<HubProtocol, Receiver>();
  const pending = new Map<HubProtocol, HubApproval>();
  const status: HubStatus = {};
  let closed = false;
  let initialized = false;
  let foreground = true;
  let music = false;
  let urlPlayback = false;
  let optionalGeneration = 0;
  let startOptional: (() => void) | undefined;
  let generation = 0;
  let surface: string | undefined;
  let owner: HubProtocol | undefined;
  let source: HubProtocol | undefined;
  let photoReceiver: ReturnType<typeof createDlnaReceiver> | undefined;
  type Channel = {state: (value: PlaybackSnapshot) => void; playing?: (value: boolean) => void};
  const channels = new Map<HubProtocol, Channel>();

  function approval(protocol: HubProtocol, request: ConnectionApprovalRequest | null) {
    if (closed || !foreground) {return;}
    if (request) {pending.set(protocol, {...request, protocol});}
    else {pending.delete(protocol);}
    events.approval(pending.values().next().value ?? null);
  }

  function release(protocol: HubProtocol) {
    if (owner !== protocol) {return;}
    owner = undefined;
    music = false;
    urlPlayback = false;
    source = undefined;
    ++generation;
    session.clearSource();
    if (surface) {
      session.detachSurface(surface);
      surface = undefined;
    }
    if (!closed) {
      if (protocol === 'mirror') {events.music(null);}
      events.ready(null);
      events.photo(null);
      events.change(null);
      events.active(null);
    }
  }

  function failed(protocol: HubProtocol) {
    if (closed) {return;}
    release(protocol);
    listeners.delete(protocol);
    channels.delete(protocol);
    if (protocol === 'dlna') {photoReceiver = undefined;}
    approval(protocol, null);
    status[protocol] = 'failed';
    events.status({...status});
    if (protocol === 'mirror' && !initialized) {failStart();}
  }

  function relinquish(protocol: HubProtocol) {
    const receiver = listeners.get(protocol);
    try {receiver?.relinquish();} catch {
      try {receiver?.stop();} finally {failed(protocol);}
    }
    release(protocol);
  }

  function stopVideo(token: number): boolean {
    // A delayed Back or touch for an old surface must never stop its replacement.
    // Photos and music claim the hub without loading the shared video player.
    if (closed || !foreground || pending.size || token !== generation ||
        !source || source !== owner || (source === 'mirror' && !urlPlayback)) {
      return false;
    }
    relinquish(source);
    return true;
  }

  function claim(protocol: HubProtocol, media?: 'url') {
    if (closed || !foreground || (owner === 'mirror' && !urlPlayback && protocol !== 'mirror')) {return false;}
    if (owner && owner !== protocol) {relinquish(owner);}
    owner = protocol;
    urlPlayback = protocol === 'mirror' && media === 'url';
    events.change(null);
    events.active(urlPlayback ? 'airplay' : protocol);
    return true;
  }

  function stop() {
    if (closed) {return;}
    closed = true;
    clearTimeout(deadline);
    pending.clear();
    for (const receiver of listeners.values()) {
      try {receiver.stop();} catch { /* Always close the remaining sockets and player. */ }
    }
    listeners.clear();
    channels.clear();
    session.stop();
  }

  function setMusicForeground(next: boolean): boolean {
    if (closed) {return false;}
    if (foreground && next) {return true;}
    if (!music || owner !== 'mirror' || !startOptional) {return false;}
    if (foreground === next) {return true;}
    try {
      // The route can end between two command polls. A paused sender can
      // still own the music route while the audio worker waits for packets.
      const state = JSON.parse(Network.getAirPlayAudioState());
      if (state?.musicActive !== true || !['waiting', 'preparing', 'playing'].includes(state.phase)) {
        stop();
        return false;
      }
      Network.setAirPlayAudioForeground(next);
      foreground = next;
      if (foreground) {
        startOptional();
      } else {
        // Invalidate callbacks before closing sockets, even on a rapid return.
        ++optionalGeneration;
        pending.clear();
        photoReceiver = undefined;
        let failedToStop = false;
        for (const protocol of ['fcast', 'castv2', 'dlna'] as const) {
          const listener = listeners.get(protocol);
          listeners.delete(protocol);
          channels.delete(protocol);
          delete status[protocol];
          try {listener?.stop();} catch {failedToStop = true;}
        }
        events.approval(null);
        events.status({...status});
        if (failedToStop) {stop(); return false;}
      }
      return !closed;
    } catch {
      stop();
      return false;
    }
  }

  function failStart() {
    if (!closed) {stop(); events.failure();}
  }

  // Only the hub owns a native player and a media-controls registration. Each
  // listener retains its own settings even while another one owns the screen.
  const deadline = setTimeout(failStart, 20000);
  const session = createPlaybackSession(player => {
    if (closed) {return;}
    clearTimeout(deadline);
    startOptional = () => {
      const cycle = optionalGeneration;
      // Reserve fixed ports before ephemeral ones. Cast may create its
      // identity on first run, before DLNA starts timing SOAP requests.
      /* eslint-disable no-bitwise -- Native preference stores one bit per listener. */
      if (mask & protocolFlags.fcast) {start('fcast');}
      Promise.resolve().then(() => {
        if (closed || !foreground || cycle !== optionalGeneration) {return;}
        if (mask & protocolFlags.castv2) {start('castv2');}
        if (mask & protocolFlags.dlna) {start('dlna');}
      });
      /* eslint-enable no-bitwise */
    };
    function start(protocol: HubProtocol) {
      if (closed || !foreground || listeners.has(protocol)) {return;}
      const cycle = optionalGeneration;
      const live = () => !closed && (protocol === 'mirror' || (foreground && cycle === optionalGeneration));
      const failure = () => {if (live()) {failed(protocol);}};
      const listening = () => {
        if (!live()) {return;}
        status[protocol] = 'ready';
        events.status({...status});
        if (protocol === 'mirror') {
          initialized = true;
          startOptional?.();
        }
      };
      const authorize = (value: ConnectionApprovalRequest | null) => {
        if (live()) {approval(protocol, value);}
      };
      const ready = (token: number | null) => {
        if (!live() || owner !== protocol) {return;}
        if (token === null) {release(protocol);}
        else if (foreground) {events.ready(++generation);}
      };
      const change = (value: PlaybackSnapshot | null) => {
        if (live() && foreground && owner === protocol) {events.change(value);}
      };
      let volume = 1;
      const slot: ReceiverSlot = {
        claim: media => live() && claim(protocol, media),
        createSession(onReady, state, _request, controls) {
          const channel = {state, playing: controls?.onPlayingChange};
          if (live()) {channels.set(protocol, channel);}
          const current = () => live() && channels.get(protocol) === channel;
          const active = () => current() && foreground && owner === protocol;
          // Cast can replace a pending LOAD before its ready callback runs.
          Promise.resolve().then(() => {
            if (!current()) {return;}
            try {onReady(player);} catch {
              try {listeners.get(protocol)?.stop();} finally {failure();}
            }
          });
          return {
            load(request) {
              if (!active()) {return Promise.resolve();}
              source = protocol;
              session.setVolume(volume);
              return session.load(request);
            },
            setVolume(value) {
              volume = value;
              if (active()) {session.setVolume(value);}
            },
            clearSource() {if (active()) {session.clearSource();}},
            attachSurface(handle) {if (active()) {session.attachSurface(handle);}},
            detachSurface(handle) {if (active()) {session.detachSurface(handle);}},
            setPlaying(value) {if (active()) {session.setPlaying(value);}},
            seek(value) {if (active()) {session.seek(value);}},
            seekFromControls(seconds, relative) {if (active()) {session.seekFromControls(seconds, relative);}},
            setLocalVolume(level) {if (active()) {session.setLocalVolume?.(level);}},
            setSpeed(speed) {if (active()) {session.setSpeed(speed);}},
            togglePause() {if (active()) {session.togglePause();}},
            async stop() {
              if (active()) {
                release(protocol);
                try {player.pause();} catch { /* The hub still owns the decoder. */ }
              }
              if (current()) {channels.delete(protocol);}
            },
          };
        },
      };
      try {
        let receiver: Receiver;
        if (protocol === 'mirror') {
          receiver = createAirPlayReceiver(ready, change, failure, listening, 'mirror', events.pin, authorize,
            undefined, component, slot, () => {
              if (!closed && foreground && owner === 'mirror') {
                music = true;
                events.music(++generation);
              }
            });
        } else if (protocol === 'fcast') {
          receiver = createFCastReceiver(ready, change, failure, listening, authorize, component, slot);
        } else if (protocol === 'castv2') {
          receiver = createCastV2Receiver(ready, change, failure, listening, authorize, component, slot);
        } else {
          photoReceiver = createDlnaReceiver(ready, change, failure, listening, photo => {
            if (live() && owner === 'dlna') {events.photo(photo);}
          }, authorize, component, slot);
          receiver = photoReceiver;
        }
        if (live()) {listeners.set(protocol, receiver);}
        else {receiver.stop();}
      } catch {failure();}
    }
    start('mirror');
  }, snapshot => {
    if (closed) {return;}
    const current = source;
    if (current) {
      channels.get(current)?.state(snapshot);
      if (snapshot.state === 'ended' || snapshot.state === 'error') {
        if (current === owner) {relinquish(current);}
        if (snapshot.state === 'error') {events.change(snapshot);}
      }
    } else if (!initialized && snapshot.state === 'error') {failStart();}
  }, null, {component, onStop: () => stopVideo(generation), onPlayingChange: value => {
    if (source) {channels.get(source)?.playing?.(value);}
  }});

  return {
    get playbackControls() {return owner ? listeners.get(owner)?.playbackControls : undefined;},
    getDownloadUrl() {
      const receiver = urlPlayback && listeners.get('mirror');
      return receiver && 'getDownloadUrl' in receiver ? receiver.getDownloadUrl() : '';
    },
    attachSurface(token: number, handle: string) {
      if (!closed && owner && token === generation) {
        surface = handle;
        session.attachSurface(handle);
      }
    },
    detachSurface(token: number, handle: string) {
      if (!closed && token === generation && surface === handle) {
        surface = undefined;
        session.detachSurface(handle);
      }
    },
    togglePause() {if (owner) {listeners.get(owner)?.togglePause();}},
    photoDisplayed(token: number, success: boolean) {photoReceiver?.photoDisplayed(token, success);},
    navigatePhoto(delta: -1 | 1) {photoReceiver?.navigatePhoto(delta);},
    closePhoto() {photoReceiver?.closePhoto();},
    answerHubApproval(request: HubApproval, allow: boolean) {
      if (closed || pending.values().next().value !== request) {return;}
      listeners.get(request.protocol)?.answerApproval(request.id, allow);
      approval(request.protocol, null);
    },
    setMusicForeground,
    stopVideo,
    stop,
  };
}
