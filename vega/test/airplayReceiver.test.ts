/* eslint-disable @amazon-devices/kepler/sdl-package-version-check-imports -- Type for the native player test double. */
/* global globalThis */
import type {VideoPlayer} from '@amazon-devices/react-native-w3cmedia';
import {createAirPlayReceiver} from '../src/airplayReceiver';
import {supportsH264Mode, supportsHevcMode} from '../src/mediaCapabilities';
import {createPlaybackSession, type PlaybackRequest} from '../src/playbackSession';
import Network from '../src/turbo-modules/BuzinNetwork';
const {URL: StandardURL} = jest.requireActual<{URL: typeof URL}>('url');
jest.mock('../src/mediaCapabilities', () => ({supportsH264Mode: jest.fn(), supportsHevcMode: jest.fn()}));
jest.mock('../src/playbackSession', () => ({createPlaybackSession: jest.fn()}));
jest.mock('../src/turbo-modules/BuzinNetwork', () => ({__esModule: true, default: {
  getVegaOsVersion: jest.fn(() => '2.0'),
  getMirrorVideoOverride: jest.fn(() => '{"width":0,"height":0,"fps":0}'),
  getMirrorHevcEnabled: jest.fn(() => false),
  readMirrorPlayback: jest.fn(),
  startAirPlayUrl: jest.fn(() => 7001), stopAirPlayUrl: jest.fn(),
  startAirPlayVideo: jest.fn(() => 7002), getExperienceProfile: jest.fn(() => 'default'),
  pollAirPlayCommand: jest.fn(), updateAirPlayState: jest.fn(),
  startRelayReceiver: jest.fn(() => '{"address":"192.0.2.10:7003","code":"ABCDEFGH2345"}'),
  getRelayReceiverState: jest.fn(() => 'waiting'), pollRelayCommand: jest.fn(), stopRelayReceiver: jest.fn(),
}}));
const originalURL = globalThis.URL;
beforeEach(() => {jest.useFakeTimers(); globalThis.URL = StandardURL as unknown as typeof URL;});
afterEach(() => {jest.useRealTimers(); jest.clearAllMocks(); globalThis.URL = originalURL;});

function setup(mode: 'url' | 'mirror' | 'relay' = 'url') {
  const packets: string[] = [];
  const player = {duration: 8, playbackRate: 1, currentTime: 0, pause: jest.fn(), play: jest.fn(() => Promise.resolve())};
  const media = {load: jest.fn((_request: PlaybackRequest) => Promise.resolve()), clearSource: jest.fn(),
    setVolume: jest.fn(), setLocalVolume: jest.fn(), attachSurface: jest.fn(), detachSurface: jest.fn(),
    setPlaying: jest.fn(), seek: jest.fn(), seekFromControls: jest.fn(), setSpeed: jest.fn(),
    togglePause: jest.fn(), stop: jest.fn(() => Promise.resolve())};
  let ready!: Parameters<typeof createPlaybackSession>[0];
  let change!: Parameters<typeof createPlaybackSession>[1];
  jest.mocked(createPlaybackSession).mockImplementation((onReady, onChange) => {ready = onReady; change = onChange; return media;});
  jest.mocked(Network.pollAirPlayCommand).mockImplementation(() => packets.shift() || '');
  jest.mocked(Network.pollRelayCommand).mockImplementation(() => packets.shift() || '');
  const failed = jest.fn();
  const active = jest.fn();
  const onPin = jest.fn();
  const onRelay = jest.fn();
  const starts = jest.mocked(Network.startAirPlayUrl).mock.calls.length;
  const receiver = createAirPlayReceiver(active, jest.fn(), failed, undefined, mode, onPin, undefined, onRelay);
  expect(Network.startAirPlayUrl).toHaveBeenCalledTimes(starts);
  ready(player as unknown as VideoPlayer);
  const send = (kind: string, value = 0, url = '') => {packets.push(JSON.stringify({kind, value, url})); jest.advanceTimersByTime(50);};
  return {receiver, send, change, failed, active, player, media, onPin, onRelay};
}

test('encaminha URL e controles ao player e devolve observação real', () => {
  const {receiver, send, change, media} = setup();
  send('play', 1.5, 'https://example.com/clip.mp4');
  expect(Network.getMirrorHevcEnabled).not.toHaveBeenCalled();
  expect(media.load).toHaveBeenCalledWith({url: 'https://example.com/clip.mp4', headers: {}, position: 1.5, speed: 1});
  receiver.attachSurface(1, 'current'); receiver.attachSurface(0, 'old');
  expect(media.attachSurface).toHaveBeenCalledTimes(1);
  change({state: 'playing', seconds: 2});
  expect(Network.updateAirPlayState).toHaveBeenLastCalledWith(2, 8, 1, true);
  send('rate', 0); expect(media.setPlaying).toHaveBeenLastCalledWith(false);
  send('seek', 3); expect(media.seek).toHaveBeenCalledWith(3);
  send('rate', 1); expect(media.setPlaying).toHaveBeenLastCalledWith(true);
  send('stop');
  expect(media.clearSource).toHaveBeenCalledTimes(1);
  expect(Network.updateAirPlayState).toHaveBeenLastCalledWith(0, 0, 0, false);
  receiver.stop(); receiver.stop();
  expect(Network.stopAirPlayUrl).toHaveBeenCalledTimes(1);
  expect(media.stop).toHaveBeenCalledTimes(1);
  expect(jest.getTimerCount()).toBe(0);
});

test('URL inválida encerra o receptor sem entregar arquivos locais ao player', () => {
  const {receiver, send, failed, media} = setup();
  send('play', 0, 'file:///data/private.mp4');
  expect(media.load).not.toHaveBeenCalled();
  expect(failed).toHaveBeenCalledTimes(1);
  expect(Network.stopAirPlayUrl).toHaveBeenCalledTimes(1);
  expect(jest.getTimerCount()).toBe(0);
  receiver.stop();
});

test('vídeo nativo troca URLs locais sem bloquear mudanças rápidas de formato', () => {
  const {receiver, send, media, failed, onPin} = setup('mirror');
  expect(Network.startAirPlayVideo).toHaveBeenCalledWith(1920, 1080, 30, false);
  expect(supportsHevcMode).not.toHaveBeenCalled();
  expect(Network.startAirPlayUrl).not.toHaveBeenCalled();
  const url = `http://127.0.0.1:43210/${'a'.repeat(64)}.mp4`;
  send('pin', 42);
  expect(onPin).toHaveBeenCalledWith('0042');
  send('volume', 0.125);
  expect(media.setVolume).toHaveBeenLastCalledWith(0.125);
  send('mirror', 0, url);
  expect(media.load).toHaveBeenCalledWith(expect.objectContaining({recoverNetwork: false}));
  receiver.attachSurface(1, 'first');
  send('mirror', 0, url.replace('a'.repeat(64), 'b'.repeat(64)));
  receiver.attachSurface(1, 'stale'); receiver.attachSurface(2, 'next');
  expect(media.load).toHaveBeenCalledTimes(2);
  send('urlStop');
  send('seek', 40);
  send('rate', 0.5);
  expect(media.seek).not.toHaveBeenCalled();
  expect(media.setSpeed).not.toHaveBeenCalled();
  expect(media.setPlaying).not.toHaveBeenCalled();
  expect(media.clearSource).toHaveBeenCalledTimes(1);
  send('volume', 0);
  expect(media.setVolume).toHaveBeenLastCalledWith(0);
  expect(media.attachSurface.mock.calls).toEqual([['first'], ['next']]);
  receiver.togglePause(); expect(media.togglePause).not.toHaveBeenCalled();
  expect(failed).not.toHaveBeenCalled();
  receiver.stop(); expect(Network.stopAirPlayUrl).toHaveBeenCalledTimes(1);
});

test.each(['mirror', 'relay'] as const)('Vega 1.x lê apenas a saída local de %s', mode => {
  jest.mocked(Network.getVegaOsVersion).mockReturnValueOnce('1.2');
  const {receiver, send, media} = setup(mode);
  const url = `http://127.0.0.1:43210/${'a'.repeat(64)}.mp4`;
  send('mirror', 0, url);
  const request = media.load.mock.calls[0][0];
  expect(request.recoverNetwork).toBe(false);
  expect(request.readMirrorPlayback).toBeDefined();
  request.readMirrorPlayback?.();
  expect(Network.readMirrorPlayback).toHaveBeenCalledWith(url, mode === 'relay');
  receiver.stop();
});

test.each(['https://example.com/video.mp4', 'http://127.0.0.1:1234/guessable.mp4', 'file:///data/private.mp4'])(
  'vídeo nativo recusa URL fora do endpoint efêmero: %s', (url) => {
    const {send, media, failed} = setup('mirror');
    send('mirror', 0, url);
    expect(media.load).not.toHaveBeenCalled(); expect(failed).toHaveBeenCalledTimes(1);
    expect(Network.stopAirPlayUrl).toHaveBeenCalledTimes(1);
  },
);

test('modos de URL e vídeo recusam comandos de carga do outro modo', () => {
  const url = `http://127.0.0.1:1234/${'a'.repeat(64)}.mp4`;
  const plain = setup(); plain.send('mirror', 0, url);
  expect(plain.failed).toHaveBeenCalledTimes(1);
  const native = setup('mirror'); native.send('play', 0, 'https://example.com/clip.mp4');
  expect(native.failed).toHaveBeenCalledTimes(1);
});

test('retransmissão apresenta o pareamento e toca apenas o fluxo local nativo', () => {
  const {receiver, send, media, onRelay} = setup('relay');
  expect(onRelay).toHaveBeenCalledWith({address: '192.0.2.10:7003', code: 'ABCDEFGH2345', phase: 'waiting'});
  expect(Network.startAirPlayUrl).not.toHaveBeenCalled();
  expect(Network.startAirPlayVideo).not.toHaveBeenCalled();
  expect(Network.getMirrorHevcEnabled).not.toHaveBeenCalled();
  jest.mocked(Network.getRelayReceiverState).mockReturnValueOnce('receiving');
  const url = `http://127.0.0.1:43210/${'b'.repeat(64)}.mp4`;
  send('mirror', 0, url);
  expect(onRelay).toHaveBeenLastCalledWith(expect.objectContaining({phase: 'receiving'}));
  expect(media.load).toHaveBeenCalledWith(expect.objectContaining({url}));
  expect(Network.updateAirPlayState).not.toHaveBeenCalled();
  receiver.stop();
  expect(Network.stopRelayReceiver).toHaveBeenCalledTimes(1);
  expect(media.stop).toHaveBeenCalledTimes(1);
});


test('o atalho de URL aceita HLS e urlStop e não mantém controles ou download depois de parar', () => {
  const {receiver, send, change, player, media} = setup();
  const url = 'https://example.invalid/stream.m3u8?source=playlist';
  send('play', 3, url);
  expect(media.load).toHaveBeenCalledWith({url, mimeType: 'application/x-mpegURL', position: 3, speed: 1, headers: {}});
  change({state: 'paused', seconds: 3});
  expect(Network.updateAirPlayState).toHaveBeenLastCalledWith(3, 8, 0, true);
  expect(receiver.getDownloadUrl()).toBe(url);
  player.duration = Infinity;
  expect(receiver.getDownloadUrl()).toBe('');
  const controls = receiver.playbackControls;
  controls?.seekFromControls(5, true);
  expect(media.seekFromControls).toHaveBeenCalledWith(5, true);
  controls?.setLocalVolume?.(0.6);
  expect(media.setLocalVolume).toHaveBeenCalledWith(0.6);
  expect(media.setVolume).not.toHaveBeenCalled();
  send('urlStop');
  player.duration = 8;
  expect(receiver.getDownloadUrl()).toBe('');
  expect(receiver.playbackControls).toBeUndefined();
  controls?.setSpeed(2);
  controls?.setLocalVolume?.(0);
  expect(media.setLocalVolume).toHaveBeenCalledTimes(1);
  expect(media.setSpeed).not.toHaveBeenCalled();
  expect(Network.updateAirPlayState).toHaveBeenLastCalledWith(0, 0, 0, false);
  receiver.stop();
});

test('o atalho de espelhamento só anuncia HEVC para o modo final compatível com H.264', () => {
  jest.mocked(Network.getMirrorHevcEnabled).mockReturnValueOnce(true);
  jest.mocked(Network.getMirrorVideoOverride).mockReturnValueOnce('{"width":3840,"height":2160,"fps":60}');
  jest.mocked(supportsH264Mode).mockReturnValueOnce(false).mockReturnValueOnce(true);
  jest.mocked(supportsHevcMode).mockReturnValueOnce(true);
  const {receiver} = setup('mirror');
  expect(supportsHevcMode).toHaveBeenCalledTimes(1);
  expect(supportsHevcMode).toHaveBeenCalledWith({width: 3840, height: 2160, fps: 30});
  expect(Network.startAirPlayVideo).toHaveBeenCalledWith(3840, 2160, 30, true);
  receiver.stop();
});

test.each(['sem HEVC', 'falha na consulta', 'falha na preferência'])('mantém H.264 no espelhamento em caso de %s', reason => {
  const unavailable = () => {throw new Error('unavailable');};
  if (reason === 'falha na preferência') {
    jest.mocked(Network.getMirrorHevcEnabled).mockImplementationOnce(unavailable);
  } else {
    jest.mocked(Network.getMirrorHevcEnabled).mockReturnValueOnce(true);
    if (reason === 'falha na consulta') {jest.mocked(supportsHevcMode).mockImplementationOnce(unavailable);}
    else {jest.mocked(supportsHevcMode).mockReturnValueOnce(false);}
  }
  const {receiver, failed} = setup('mirror');
  expect(Network.startAirPlayVideo).toHaveBeenCalledWith(1920, 1080, 30, false);
  expect(supportsHevcMode).toHaveBeenCalledTimes(reason === 'falha na preferência' ? 0 : 1);
  expect(failed).not.toHaveBeenCalled();
  receiver.stop();
});
