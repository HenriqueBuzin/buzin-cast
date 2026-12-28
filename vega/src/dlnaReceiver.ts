/* eslint-disable @amazon-devices/kepler/sdl-package-version-check-imports -- OS 2.0 system player. */
import type {VideoPlayer} from '@amazon-devices/react-native-w3cmedia';
import type {IComponentInstance} from '@amazon-devices/react-native-kepler';
import Network from './turbo-modules/BuzinNetwork';
import {createPlaybackSession, PlaybackRequest, PlaybackSnapshot} from './playbackSession';
import {dlnaConnectionInfo, DlnaFault, DlnaRequest, DlnaService, formatDlnaTime, isDlnaPhoto, parseDlnaTime, routeDlna} from './dlnaProtocol';
import {dlnaConnectionEvent, dlnaRenderingEvent, dlnaTransportEvent} from './dlnaProtocol';
import {loadDlnaPhoto, photoSource} from './dlnaPhoto';
import {playRequest} from './fcastProtocol';
import type {ReceiverSlot} from './receiverHub';
import type {ConnectionApprovalRequest} from './connectionApproval';

type PhotoMedia = {kind: 'photo'; url: string; metadata: string};
type Media = PhotoMedia | ({kind: 'player'; metadata: string} & PlaybackRequest);
export type DlnaPhotoView = {token: number; index: number; count: number; source?: ReturnType<typeof photoSource>};
const photoHistoryLimit = 20;

export function createDlnaReceiver(
  onReady: (token: number | null) => void,
  onChange: (snapshot: PlaybackSnapshot | null) => void,
  onFailure: () => void,
  onListening: (port: number) => void,
  onPhoto: (photo: DlnaPhotoView | null) => void,
  onApproval: (request: ConnectionApprovalRequest | null) => void,
  component?: IComponentInstance,
  slot?: ReceiverSlot,
) {
  let player: VideoPlayer | undefined;
  let session: ReturnType<typeof createPlaybackSession> | undefined;
  let active = false;
  let closed = false;
  let serving = false;
  let token = 0;
  let surface: string | undefined;
  let uri: Media | null = null;
  let cancelPhoto: (() => void) | undefined;
  let photoTimeout: ReturnType<typeof setTimeout> | undefined;
  const photoHistory: PhotoMedia[] = [];
  let photoIndex = 0;
  let snapshot: PlaybackSnapshot | null = null;
  let volume = 100;
  let muted = false;
  let uuid = '';
  let name = '';
  let lastLoad = -Infinity;
  let lastTransportEvent = '';
  let lastRenderingEvent = '';

  function clearPhotoTimeout() {
    if (photoTimeout !== undefined) {
      clearTimeout(photoTimeout);
      photoTimeout = undefined;
    }
  }

  function endMedia(keepPhotoViewer = false) {
    const wasPlaying = active && uri?.kind === 'player';
    active = false;
    snapshot = null;
    ++token;
    cancelPhoto?.();
    cancelPhoto = undefined;
    clearPhotoTimeout();
    if (surface) {
      session?.detachSurface(surface);
      surface = undefined;
    }
    if (wasPlaying) {
      session?.clearSource();
      player?.pause();
    }
    if (!keepPhotoViewer) {
      photoHistory.length = 0;
      photoIndex = 0;
      if (!closed) {onPhoto(null);}
    }
    if (!closed) {onReady(null); onChange(null);}
  }

  function showPhoto(source?: DlnaPhotoView['source']) {
    onPhoto({token, index: photoIndex, count: photoHistory.length, source});
  }

  function photoDisplayed(current: number, success: boolean) {
    if (closed || !active || current !== token || uri?.kind !== 'photo' ||
        snapshot?.state !== 'loading') {return;}
    clearPhotoTimeout();
    if (!success) {showPhoto();}
    snapshot = {seconds: 0, state: success ? 'playing' : 'error'};
    onChange(snapshot);
    publishEvents();
  }

  function startMedia(request: Media) {
    if (Date.now() - lastLoad < 500) {throw new DlnaFault(705, 'Transport busy');}
    endMedia(request.kind === 'photo');
    if (slot && !slot.claim()) {throw new DlnaFault(705, 'Transport busy');}
    lastLoad = Date.now();
    if (request.kind === 'photo') {
      if (photoHistory.at(-1)?.url === request.url) {
        photoHistory[photoHistory.length - 1] = request;
      } else {
        photoHistory.push(request);
        if (photoHistory.length > photoHistoryLimit) {photoHistory.shift();}
      }
      photoIndex = photoHistory.length - 1;
    }
    loadMedia(request);
  }

  function loadMedia(request: Media) {
    uri = request;
    active = true;
    snapshot = {seconds: 0, state: 'loading'};
    if (request.kind === 'photo') {
      const current = token;
      onChange(snapshot);
      showPhoto();
      try {
        cancelPhoto = loadDlnaPhoto(request.url, source => {
          if (closed || current !== token) {return;}
          cancelPhoto = undefined;
          photoTimeout = setTimeout(() => photoDisplayed(current, false), 8000);
          showPhoto(source);
        }, () => {
          if (closed || current !== token) {return;}
          cancelPhoto = undefined;
          photoDisplayed(current, false);
        });
      } catch {photoDisplayed(current, false);}
    } else {
      session?.load(request);
      onReady(token);
    }
  }

  function navigatePhoto(delta: -1 | 1) {
    if (closed || !active || uri?.kind !== 'photo' || photoHistory.length < 2) {return;}
    photoIndex = (photoIndex + delta + photoHistory.length) % photoHistory.length;
    endMedia(true);
    slot?.claim();
    loadMedia(photoHistory[photoIndex]);
    publishEvents();
  }

  function closePhoto() {
    if (closed || !active || uri?.kind !== 'photo') {return;}
    endMedia();
    publishEvents();
  }

  function stop() {
    if (closed) {return;}
    closed = true;
    clearInterval(poll);
    clearTimeout(deadline);
    try {
      if (serving) {Network.stopDlna();}
    } finally {
      serving = false;
      active = false;
      cancelPhoto?.();
      clearPhotoTimeout();
      session?.stop();
      player = undefined;
    }
  }

  function fail() {
    if (closed) {return;}
    try {stop();} finally {onApproval(null); onPhoto(null); onReady(null); onChange(null); onFailure();}
  }

  function transportState() {
    if (!uri) {return 'NO_MEDIA_PRESENT';}
    if (!active || !snapshot || ['ended', 'error'].includes(snapshot.state)) {return 'STOPPED';}
    if (snapshot.state === 'loading') {return 'TRANSITIONING';}
    return snapshot.state === 'paused' ? 'PAUSED_PLAYBACK' : 'PLAYING';
  }

  function duration() {
    return formatDlnaTime(active && snapshot?.state !== 'loading' && uri?.kind === 'player' ? player?.duration ?? 0 : 0);
  }

  function transportActions(state: string, time: string) {
    if (uri?.kind === 'photo') {return state === 'STOPPED' ? 'Play' : 'Stop';}
    const seek = time !== '00:00:00' ? ',Seek' : '';
    return state === 'PLAYING' ? 'Pause,Stop' + seek :
      state === 'PAUSED_PLAYBACK' ? 'Play,Stop' + seek :
      state === 'TRANSITIONING' ? 'Stop' : uri ? 'Play' : '';
  }

  function publishEvents() {
    if (!serving || closed) {return;}
    const state = transportState();
    const time = duration();
    const transport = dlnaTransportEvent(state, snapshot?.state === 'error' ? 'ERROR_OCCURRED' : 'OK',
      uri?.url || '', time, transportActions(state, time));
    const rendering = dlnaRenderingEvent(volume, muted);
    if (transport !== lastTransportEvent || rendering !== lastRenderingEvent) {
      Network.publishDlnaEvents(transport, rendering, dlnaConnectionEvent);
      lastTransportEvent = transport;
      lastRenderingEvent = rendering;
    }
  }

  function setOutputVolume() {
    session?.setVolume(muted ? 0 : volume / 100);
  }

  function dispatch(service: DlnaService, action: string, args: Record<string, string>): Record<string, string> {
    if (service === 'cmn') {return dlnaConnectionInfo(action, args);}
    if (service === 'rcs') {
      switch (action) {
        case 'GetVolume': return {CurrentVolume: String(volume)};
        case 'GetMute': return {CurrentMute: muted ? '1' : '0'};
        case 'ListPresets': return {CurrentPresetNameList: 'FactoryDefaults'};
        case 'SelectPreset':
          if (args.PresetName !== 'FactoryDefaults') {throw new DlnaFault(701, 'Invalid PresetName');}
          volume = 100;
          muted = false;
          break;
        case 'SetVolume':
          if (!/^(100|\d{1,2})$/.test(args.DesiredVolume)) {throw new DlnaFault(601, 'Argument Value Out of Range');}
          volume = Number(args.DesiredVolume);
          break;
        case 'SetMute':
          if (!['0', '1', 'true', 'false'].includes(args.DesiredMute)) {throw new DlnaFault(600, 'Argument Value Invalid');}
          muted = args.DesiredMute === '1' || args.DesiredMute === 'true';
          break;
      }
      setOutputVolume();
      return {};
    }

    const state = transportState();
    const time = duration();
    const position = formatDlnaTime(snapshot?.seconds ?? 0);
    switch (action) {
      case 'SetAVTransportURI': {
        if (!args.CurrentURI) {
          endMedia();
          uri = null;
          return {};
        }
        let request;
        try {request = playRequest({url: args.CurrentURI.trim(), container: 'video/mp4'});}
        catch {throw new DlnaFault(714, 'Illegal MIME-type or URI');}
        // Match senders that only set the URI and poll the transport.
        const metadata = args.CurrentURIMetaData || '';
        startMedia(isDlnaPhoto(request.url, metadata)
          ? {kind: 'photo', url: request.url, metadata}
          : {kind: 'player', ...request, metadata});
        break;
      }
      case 'Play':
        if (args.Speed !== '1') {throw new DlnaFault(717, 'Play speed not supported');}
        if (!uri) {throw new DlnaFault(702, 'No Contents');}
        if (state === 'STOPPED') {startMedia(uri);}
        else if (state === 'PAUSED_PLAYBACK' || state === 'TRANSITIONING') {session?.setPlaying(true);}
        break;
      case 'Pause':
        if (uri?.kind !== 'player' || !['PLAYING', 'PAUSED_PLAYBACK', 'TRANSITIONING'].includes(state)) {throw new DlnaFault(701, 'Transition not available');}
        session?.setPlaying(false);
        break;
      case 'Stop':
        endMedia();
        break;
      case 'Seek':
        if (uri?.kind !== 'player' || !active || !player || !Number.isFinite(player.duration) || player.duration <= 0) {
          throw new DlnaFault(701, 'Transition not available');
        }
        if (!['REL_TIME', 'ABS_TIME'].includes(args.Unit)) {throw new DlnaFault(710, 'Seek mode not supported');}
        session?.seek(Math.min(player.duration, parseDlnaTime(args.Target)));
        break;
      case 'GetPositionInfo':
        return {Track: uri ? '1' : '0', TrackDuration: time, TrackMetaData: uri?.metadata || '',
          TrackURI: uri?.url || '', RelTime: position, AbsTime: position, RelCount: '2147483647', AbsCount: '2147483647'};
      case 'GetMediaInfo':
        return {NrTracks: uri ? '1' : '0', MediaDuration: time, CurrentURI: uri?.url || '', CurrentURIMetaData: uri?.metadata || '',
          NextURI: '', NextURIMetaData: '', PlayMedium: uri ? 'NETWORK' : 'NONE', RecordMedium: 'NOT_IMPLEMENTED', WriteStatus: 'NOT_IMPLEMENTED'};
      case 'GetTransportInfo':
        return {CurrentTransportState: state, CurrentTransportStatus: snapshot?.state === 'error' ? 'ERROR_OCCURRED' : 'OK',
          CurrentSpeed: '1'};
      case 'GetCurrentTransportActions':
        return {Actions: transportActions(state, time)};
    }
    return {};
  }

  const deadline = setTimeout(fail, 20000);
  const poll = setInterval(() => {
    if (!serving) {return;}
    try {
      const packet = Network.pollDlnaRequest();
      if (!packet) {return;}
      const request = JSON.parse(packet) as (DlnaRequest & {id: number}) | {approval: ConnectionApprovalRequest | null};
      if ('approval' in request) {onApproval(request.approval); return;}
      const result = routeDlna(request, uuid, name, dispatch);
      Network.respondDlna(request.id, result.status, result.body);
      publishEvents();
    } catch {fail();}
  }, 40);
  session = (slot?.createSession ?? createPlaybackSession)(ready => {
    if (closed) {return;}
    player = ready;
    try {
      const encoded = Network.startDlna();
      serving = true;
      const info = JSON.parse(encoded) as {port: number; uuid: string; name: string};
      uuid = info.uuid;
      name = info.name;
      publishEvents();
      clearTimeout(deadline);
      onListening(info.port);
    } catch {fail();}
  }, state => {
    if (closed) {return;}
    if (!serving && state.state === 'error') {fail(); return;}
    if (active && uri?.kind === 'player') {snapshot = state; onChange(state); publishEvents();}
  }, null, {component});

  return {
    get playbackControls() {return active && uri?.kind === 'player' ? session : undefined;},
    attachSurface(current: number, handle: string) {
      if (current !== token || !active) {return;}
      surface = handle;
      session?.attachSurface(handle);
    },
    detachSurface(current: number, handle: string) {
      if (current !== token || handle !== surface) {return;}
      surface = undefined;
      session?.detachSurface(handle);
    },
    togglePause() {if (active && uri?.kind === 'player') {session?.togglePause();}},
    photoDisplayed,
    navigatePhoto,
    closePhoto,
    answerApproval(id: number, allow: boolean) {
      if (!serving || closed) {return;}
      try {Network.answerDlnaApproval(id, allow);} catch {fail();}
    },
    relinquish() {endMedia(); uri = null; publishEvents();},
    stop,
  };
}
