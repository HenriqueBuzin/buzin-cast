/* eslint-disable @amazon-devices/kepler/sdl-package-version-check-imports -- Native OS 2.0 player. */
import type {VideoPlayer} from '@amazon-devices/react-native-w3cmedia';
import type {IComponentInstance} from '@amazon-devices/react-native-kepler';
import Network from './turbo-modules/BuzinNetwork';
import {createPlaybackSession, PlaybackSnapshot, VideoControls} from './playbackSession';
import {number, object, playRequest} from './fcastProtocol';
import {chooseMirrorVideoMode, isExperienceProfile, readMirrorVideoOverride} from './experienceProfiles';
import type {MirrorVideoMode} from './experienceProfiles';
import {supportsHevcMode} from './mediaCapabilities';
import type {ReceiverSlot} from './receiverHub';
import type {ConnectionApprovalRequest} from './connectionApproval';

type AirPlayMedia = 'mirror' | 'url' | 'music';
export type RelayView = {address: string; code: string; phase: string};

export function createAirPlayReceiver(
  onReady: (token: number | null) => void,
  onChange: (snapshot: PlaybackSnapshot | null) => void,
  onFailure: () => void,
  onListening?: (port: number, mirrorMode?: MirrorVideoMode) => void,
  mode: 'url' | 'mirror' | 'relay' = 'url',
  onPin?: (pin: string) => void,
  onApproval?: (request: ConnectionApprovalRequest | null) => void,
  onRelay?: (status: RelayView) => void,
  component?: IComponentInstance,
  slot?: ReceiverSlot,
  onMusic?: () => void,
) {
  let player: VideoPlayer | undefined;
  let session: ReturnType<typeof createPlaybackSession> | undefined;
  let token = 0;
  let port = 0;
  let closed = false;
  let legacyMirrorPlayback = false;
  const combined = mode === 'mirror' && !!onMusic;
  let media: AirPlayMedia | undefined;
  let urlControls: VideoControls | undefined;
  let downloadUrl = '';
  let snapshot: PlaybackSnapshot | null = null;
  let lastPlay = -Infinity;
  let relay: RelayView | undefined;
  let poll: ReturnType<typeof setInterval> | undefined;
  let tick: ReturnType<typeof setInterval> | undefined;
  const deadline = setTimeout(fail, 20000);
  function endMedia() {
    ++token;
    const hadMedia = media === 'mirror' || media === 'url';
    media = undefined;
    urlControls = undefined;
    downloadUrl = '';
    snapshot = null;
    if (hadMedia) {session?.clearSource();}
    try {if (hadMedia) {player?.pause();}} catch { /* native release still follows on stop */ }
    if (!closed) {onReady(null); onChange(null);}
  }
  function startMedia(next: AirPlayMedia) {
    const resetUrl = combined && media === 'url';
    endMedia();
    if (closed || (slot && !slot.claim(next === 'url' ? 'url' : undefined))) {return false;}
    media = next;
    if (resetUrl) {publish();}
    return true;
  }
  function publish() {
    if (mode === 'relay') {return;}
    const active = (!combined || media === 'url') && snapshot && !['error', 'ended'].includes(snapshot.state);
    const duration = active && snapshot!.state !== 'loading' && player ? player.duration : 0;
    Network.updateAirPlayState(
      active ? snapshot!.seconds : 0,
      Number.isFinite(duration) && duration >= 0 ? duration : 0,
      active && snapshot!.state === 'playing' && player ? player.playbackRate : 0,
      !!active && snapshot!.state !== 'loading',
    );
  }
  function stop() {
    if (closed) {return;}
    closed = true;
    clearTimeout(deadline);
    if (poll) {clearInterval(poll);}
    if (tick) {clearInterval(tick);}
    try {
      if (port) {
        if (mode === 'relay') {Network.stopRelayReceiver();}
        else {Network.stopAirPlayUrl();}
      }
    } finally {
      port = 0;
      endMedia();
      session?.stop();
      player = undefined;
    }
  }
  function fail() {
    if (closed) {return;}
    endMedia();
    try {stop();} finally {onApproval?.(null); onFailure();}
  }
  session = (slot?.createSession ?? createPlaybackSession)((ready) => {
    if (closed) {return;}
    player = ready;
    try {
      legacyMirrorPlayback = mode !== 'url' && /^1\./.test(Network.getVegaOsVersion());
      let mirrorMode: MirrorVideoMode | undefined;
      if (mode === 'relay') {
        const endpoint = object(JSON.parse(Network.startRelayReceiver()));
        const address = String(endpoint.address);
        const code = String(endpoint.code);
        port = Number(address.split(':')[1]);
        if (!/^\d{1,3}(?:\.\d{1,3}){3}:\d{1,5}$/.test(address) ||
            !/^[A-HJ-NP-Z2-9]{12}$/.test(code) || port < 1 || port > 65535) {
          Network.stopRelayReceiver();
          port = 0;
          throw new Error('Invalid relay listener');
        }
        relay = {address, code, phase: 'waiting'};
        onRelay?.(relay);
      } else if (mode === 'mirror') {
        const selected = Network.getExperienceProfile();
        mirrorMode = chooseMirrorVideoMode(isExperienceProfile(selected) ? selected : 'default', readMirrorVideoOverride());
        const {width, height, fps} = mirrorMode;
        // Keep H.264 available at the negotiated size even if HEVC is requested.
        let hevc = false;
        try {
          hevc = Network.getMirrorHevcEnabled() === true && supportsHevcMode(mirrorMode);
        } catch { /* An unavailable preference or decoder query leaves H.264 only. */ }
        port = combined ? Network.startAirPlayCombined(width, height, fps, hevc)
          : Network.startAirPlayVideo(width, height, fps, hevc);
      } else {
        port = Network.startAirPlayUrl();
      }
      clearTimeout(deadline);
      publish();
      onListening?.(port, mirrorMode);
    } catch {fail();}
  }, (state) => {
    if (closed) {return;}
    if (!port && state.state === 'error') {fail(); return;}
    if (media === 'url' || media === 'mirror') {snapshot = state; onChange(state); publish();}
  }, null, mode === 'url' ? {component} : undefined);
  poll = setInterval(() => {
    if (!port) {return;}
    try {
      if (mode === 'relay' && relay) {
        const phase = Network.getRelayReceiverState();
        if (phase !== relay.phase) {
          relay = {...relay, phase};
          onRelay?.(relay);
        }
      } else if (onApproval) {
        const approval = Network.pollAirPlayApproval();
        if (approval) {onApproval(JSON.parse(approval).approval as ConnectionApprovalRequest | null);}
      }
      // Ending music in the background may synchronously close the hub.
      for (let n = 0; !closed && n < 8; ++n) {
        const packet = mode === 'relay' ? Network.pollRelayCommand() : Network.pollAirPlayCommand();
        if (!packet) {break;}
        const event = object(JSON.parse(packet));
        if (event.kind === 'play' || event.kind === 'mirror') {
          const isUrl = event.kind === 'play';
          const url = event.url;
          if (isUrl) {
            if (!combined && mode !== 'url') {throw new Error('URL mode is disabled');}
            if (Date.now() - lastPlay < 500) {
              if (!combined) {throw new Error('Play rate exceeded');}
              if (media === 'url' && url === downloadUrl) {continue;}
            }
          } else if (mode === 'url' || typeof url !== 'string' || !/^http:\/\/127\.0\.0\.1:\d{1,5}\/[0-9a-f]{64}\.mp4$/.test(url)) {
            throw new Error('Invalid native mirror output');
          }
          let request;
          try {
            // playRequest validates HTTP(S) and detects adaptive manifests from the URL path.
            request = playRequest({url, container: 'video/mp4', time: number(event, 'value', 0, 31536000)});
          } catch (error) {
            // A bad sender URL must not take down the combined AirPlay listener.
            if (combined && isUrl) {continue;}
            throw error;
          }
          if (!session || !player) {throw new Error('Player is not ready');}
          if (!startMedia(isUrl ? 'url' : 'mirror')) {return;}
          if (isUrl) {
            lastPlay = Date.now();
            downloadUrl = request.url;
            // The combined listener reuses this session for the next mirror or URL.
            const current = token;
            urlControls = {
              seekFromControls(seconds, relative) {if (current === token) {session?.seekFromControls(seconds, relative);}},
              setLocalVolume(level) {if (current === token) {session?.setLocalVolume?.(level);}},
              setSpeed(speed) {if (current === token) {session?.setSpeed(speed);}},
            };
            session.load(request);
          } else {
            session.load({...request, liveMirror: true, recoverNetwork: false, ...(legacyMirrorPlayback && {
              readMirrorPlayback: () => Network.readMirrorPlayback(request.url, mode === 'relay'),
            })});
          }
          onReady(token);
        } else if (event.kind === 'music' && onMusic) {
          const started = number(event, 'value', 0, 1) === 1;
          if (started && media !== 'music') {
            if (!startMedia('music')) {return;}
            onMusic();
          } else if (!started && media === 'music') {
            endMedia();
          }
        } else if ((event.kind === 'urlStop' && media === 'url') ||
            (event.kind === 'stop' && media !== 'music' && (!combined || media !== 'url'))) {
          endMedia();
          if (!closed) {publish();}
        } else if (event.kind === 'volume') {
          session?.setVolume(number(event, 'value', 0, 1));
        } else if (event.kind === 'pin' && mode === 'mirror') {
          const pin = number(event, 'value', 0, 9999);
          if (!Number.isInteger(pin)) {throw new Error('Invalid native PIN');}
          onPin?.(String(pin).padStart(4, '0'));
        } else if (media === 'url') {
          if (event.kind === 'seek') {session?.seek(number(event, 'value', 0, 31536000));}
          else if (event.kind === 'rate') {
            const rate = number(event, 'value', 0, 4);
            if (rate > 0) {session?.setSpeed(rate);}
            session?.setPlaying(rate > 0);
          }
        }
      }
    } catch {fail();}
  }, 50);
  tick = setInterval(() => {if (port) {try {publish();} catch {fail();}}}, 250);
  return {
    get port() {return port;},
    get playbackControls() {return urlControls;},
    getDownloadUrl() {
      if (media !== 'url' || (snapshot?.state !== 'playing' && snapshot?.state !== 'paused')) {return '';}
      const duration = player?.duration ?? 0;
      return Number.isFinite(duration) && duration > 0 ? downloadUrl : '';
    },
    attachSurface(current: number, handle: string) {if (current === token && (media === 'url' || media === 'mirror')) {session?.attachSurface(handle);}},
    detachSurface(current: number, handle: string) {if (current === token) {session?.detachSurface(handle);}},
    togglePause() {if (media === 'url') {session?.togglePause();}},
    answerApproval(requestId: number, allow: boolean) {
      if (!port || closed || mode === 'relay') {return;}
      try {Network.answerAirPlayApproval(requestId, allow);} catch {fail();}
    },
    relinquish() {
      // Release the URL controller and its reverse channel before another
      // protocol claims the player. Keep the paired AirPlay listener open.
      if (combined && media === 'url') {Network.stopAirPlayUrlPlayback();}
      endMedia();
      publish();
    },
    stop,
  };
}
