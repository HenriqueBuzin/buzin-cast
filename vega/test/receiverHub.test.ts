/* eslint-disable @amazon-devices/kepler/sdl-package-version-check-imports -- Type for the native player test double. */
/* global globalThis */
import type {VideoPlayer} from '@amazon-devices/react-native-w3cmedia';
import {createReceiverHub, HubApproval} from '../src/receiverHub';
import {supportsHevcMode} from '../src/mediaCapabilities';
import {createPlaybackSession} from '../src/playbackSession';
import Network from '../src/turbo-modules/BuzinNetwork';
import {loadDlnaPhoto} from '../src/dlnaPhoto';
import {castChannel, decodeCastMessage, defaultAppId, encodeCastMessage, receiverId} from '../src/castV2Protocol';

const {URL: StandardURL} = jest.requireActual<{URL: typeof URL}>('url');
const originalURL = globalThis.URL;
jest.mock('../src/mediaCapabilities', () => ({supportsH264Mode: jest.fn(), supportsHevcMode: jest.fn()}));
jest.mock('../src/playbackSession', () => ({createPlaybackSession: jest.fn()}));
jest.mock('../src/dlnaPhoto', () => ({...jest.requireActual('../src/dlnaPhoto'), loadDlnaPhoto: jest.fn()}));
jest.mock('../src/turbo-modules/BuzinNetwork', () => ({__esModule: true, default: {
  getReceiverProtocols: jest.fn(() => 7), getVegaOsVersion: jest.fn(() => '2.0'),
  getExperienceProfile: jest.fn(() => 'default'),
  getMirrorHevcEnabled: jest.fn(() => false),
  getAirPlayAudioState: jest.fn(() => '{"phase":"playing","musicActive":true}'),
  setAirPlayAudioForeground: jest.fn(),
  startAirPlayCombined: jest.fn(() => 7000), stopAirPlayUrl: jest.fn(), stopAirPlayUrlPlayback: jest.fn(),
  pollAirPlayCommand: jest.fn(),
  updateAirPlayState: jest.fn(), pollAirPlayApproval: jest.fn(), answerAirPlayApproval: jest.fn(),
  startFCast: jest.fn(() => 46899), stopFCast: jest.fn(), pollFCastCommand: jest.fn(),
  answerFCastApproval: jest.fn(), updateFCastState: jest.fn(), isFCastClient: jest.fn(() => true),
  fcastError: jest.fn(), startCastV2: jest.fn(() => 8009), stopCastV2: jest.fn(), pollCastV2: jest.fn(),
  sendCastV2: jest.fn(), disconnectCastV2: jest.fn(),
  startDlna: jest.fn(() => '{"name":"Receiver","port":1234,"uuid":"uuid:test"}'),
  stopDlna: jest.fn(), pollDlnaRequest: jest.fn(), respondDlna: jest.fn(), publishDlnaEvents: jest.fn(),
}}));

beforeEach(() => {
  jest.useFakeTimers();
  globalThis.URL = StandardURL as unknown as typeof URL;
});
afterEach(() => {
  jest.useRealTimers();
  jest.clearAllMocks();
  globalThis.URL = originalURL;
});

function setup() {
  const events = {status: jest.fn(), active: jest.fn(), ready: jest.fn(), change: jest.fn(),
    photo: jest.fn(), pin: jest.fn(), music: jest.fn(), approval: jest.fn(), failure: jest.fn()};
  const player = {duration: 30, playbackRate: 1, volume: 1, pause: jest.fn()};
  const session = {
    load: jest.fn(() => Promise.resolve()), clearSource: jest.fn(), setVolume: jest.fn(), setLocalVolume: jest.fn(),
    attachSurface: jest.fn(), detachSurface: jest.fn(), setPlaying: jest.fn(), seek: jest.fn(),
    seekFromControls: jest.fn(), setSpeed: jest.fn(), togglePause: jest.fn(), stop: jest.fn(() => Promise.resolve()),
  };
  jest.mocked(createPlaybackSession).mockReturnValue(session);
  const hub = createReceiverHub(events);
  const [ready, state] = jest.mocked(createPlaybackSession).mock.calls[0];
  async function connect() {
    ready(player as unknown as VideoPlayer);
    await jest.advanceTimersByTimeAsync(0);
  }
  return {events, player, session, hub, state, connect};
}

function fcast(opcode = 1) {
  jest.mocked(Network.pollFCastCommand).mockReturnValueOnce(JSON.stringify({
    opcode, client: 1, body: JSON.stringify({container: 'video/mp4', url: 'https://example.invalid/video.mp4'}),
  }));
  jest.advanceTimersByTime(50);
}

function airplay(kind: string, value = 0, url = 'http://127.0.0.1:9999/' + 'a'.repeat(64) + '.mp4') {
  jest.mocked(Network.pollAirPlayCommand).mockReturnValueOnce(JSON.stringify({kind, value, url}));
  jest.advanceTimersByTime(50);
}

function dlna(url: string) {
  const service = 'urn:schemas-upnp-org:service:AVTransport:1';
  jest.mocked(Network.pollDlnaRequest).mockReturnValueOnce(JSON.stringify({
    id: 1, path: '/ctl/avt', method: 'POST', contentType: 'text/xml; charset="utf-8"',
    soapAction: '"' + service + '#SetAVTransportURI"',
    body: '<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body>' +
      '<u:SetAVTransportURI xmlns:u="' + service + '"><InstanceID>0</InstanceID><CurrentURI>' + url +
      '</CurrentURI></u:SetAVTransportURI></s:Body></s:Envelope>',
  }));
  jest.advanceTimersByTime(40);
}

test.each([0, 1, 2, 4, 7, -1, 8, 1.5])('só abre os protocolos habilitados na máscara %s', async mask => {
  jest.mocked(Network.getReceiverProtocols).mockReturnValueOnce(mask);
  const {hub, session, connect} = setup();
  await connect();
  expect(Network.startAirPlayCombined).toHaveBeenCalledTimes(1);
  expect(Network.startDlna).toHaveBeenCalledTimes([1, 7].includes(mask) ? 1 : 0);
  expect(Network.startFCast).toHaveBeenCalledTimes([2, 7].includes(mask) ? 1 : 0);
  expect(Network.startCastV2).toHaveBeenCalledTimes([4, 7].includes(mask) ? 1 : 0);
  expect(createPlaybackSession).toHaveBeenCalledTimes(1);
  hub.stop();
  hub.stop();
  expect(session.stop).toHaveBeenCalledTimes(1);
  expect(jest.getTimerCount()).toBe(0);
});

test('a falha de um serviço opcional não derruba os outros e Voltar encerra todos', async () => {
  jest.mocked(Network.startFCast).mockImplementationOnce(() => {throw new Error('busy');});
  const {hub, events, connect} = setup();
  await connect();
  expect(events.failure).not.toHaveBeenCalled();
  expect(events.status).toHaveBeenLastCalledWith({mirror: 'ready', fcast: 'failed', dlna: 'ready', castv2: 'ready'});
  jest.mocked(Network.stopAirPlayUrl).mockImplementationOnce(() => {throw new Error('closed');});
  hub.stop();
  expect(Network.stopCastV2).toHaveBeenCalledTimes(1);
  expect(Network.stopDlna).toHaveBeenCalledTimes(1);
  expect(Network.stopFCast).not.toHaveBeenCalled();
  expect(jest.getTimerCount()).toBe(0);
});

test('a inicialização cancelada ou sem resposta não abre portas depois de sair', async () => {
  const {events, session, connect} = setup();
  jest.advanceTimersByTime(20000);
  await connect();
  expect(events.failure).toHaveBeenCalledTimes(1);
  expect(session.stop).toHaveBeenCalledTimes(1);
  expect(Network.startAirPlayCombined).not.toHaveBeenCalled();
});

test('duas permissões com o mesmo ID são respondidas na ordem certa e uma resposta atrasada é ignorada', async () => {
  const {hub, events, connect} = setup();
  await connect();
  const packet = '{"approval":{"id":1,"peer":"sender.invalid"}}';
  jest.mocked(Network.pollAirPlayApproval).mockReturnValueOnce(packet);
  jest.mocked(Network.pollFCastCommand).mockReturnValueOnce(packet);
  jest.advanceTimersByTime(50);
  const first: HubApproval = events.approval.mock.calls.at(-1)![0];
  expect(first.protocol).toBe('mirror');
  hub.answerHubApproval(first, false);
  const next: HubApproval = events.approval.mock.calls.at(-1)![0];
  expect(next.protocol).toBe('fcast');
  jest.mocked(Network.pollAirPlayApproval).mockReturnValueOnce('{"approval":null}');
  jest.advanceTimersByTime(50);
  expect(events.approval).toHaveBeenLastCalledWith(next);
  hub.answerHubApproval(first, true);
  expect(Network.answerAirPlayApproval).toHaveBeenCalledTimes(1);
  expect(Network.answerAirPlayApproval).toHaveBeenCalledWith(1, false);
  expect(Network.answerFCastApproval).not.toHaveBeenCalled();
  hub.answerHubApproval(next, true);
  expect(Network.answerFCastApproval).toHaveBeenCalledWith(1, true);
  expect(events.approval).toHaveBeenLastCalledWith(null);
  hub.stop();
});

test('só mídia espelhada assume a tela, mantendo o volume, superfícies e controles isolados', async () => {
  const {hub, events, session, connect, player} = setup();
  await connect();
  fcast();
  const first = events.ready.mock.calls.at(-1)![0];
  hub.attachSurface(first, 'old');
  const stale = hub.playbackControls;
  stale?.setLocalVolume?.(0.5);
  expect(session.setLocalVolume).toHaveBeenCalledWith(0.5);
  airplay('pin', 89);
  airplay('volume', 0.2);
  airplay('stop');
  expect(player.pause).not.toHaveBeenCalled();
  expect(events.pin).toHaveBeenCalledWith('0089');
  expect(events.active).toHaveBeenLastCalledWith('fcast');
  expect(session.setVolume).toHaveBeenLastCalledWith(1);
  airplay('mirror');
  expect(events.active).toHaveBeenLastCalledWith('mirror');
  expect(session.detachSurface).toHaveBeenCalledWith('old');
  expect(session.setVolume).toHaveBeenLastCalledWith(0.2);
  expect(hub.playbackControls).toBeUndefined();
  const second = events.ready.mock.calls.at(-1)![0];
  expect(second).not.toBe(first);
  hub.attachSurface(second, 'new');
  hub.detachSurface(first, 'old');
  hub.attachSurface(first, 'stale');
  stale?.seekFromControls(10);
  stale?.setLocalVolume?.(0);
  expect(session.setLocalVolume).toHaveBeenCalledTimes(1);
  expect(session.seekFromControls).not.toHaveBeenCalled();
  expect(session.attachSurface).toHaveBeenLastCalledWith('new');
  expect(session.detachSurface).toHaveBeenCalledTimes(1);
  jest.advanceTimersByTime(500);
  fcast();
  expect(Network.fcastError).toHaveBeenCalledWith(1, 'Receiver busy');
  dlna('https://example.invalid/image.jpg');
  expect(Network.respondDlna).toHaveBeenCalledWith(1, 500, expect.stringContaining('<errorCode>705</errorCode>'));
  expect(session.load).toHaveBeenCalledTimes(2);
  airplay('stop');
  expect(events.active).toHaveBeenLastCalledWith(null);
  fcast();
  expect(session.setVolume).toHaveBeenLastCalledWith(1);
  hub.stop();
});

test('a música libera o vídeo, ignora o fim atrasado do espelhamento e devolve a tela ao terminar', async () => {
  const {hub, events, session, connect} = setup();
  await connect();
  airplay('mirror');
  airplay('music', 1);
  const music = events.music.mock.calls.at(-1)![0];
  expect(music).toEqual(expect.any(Number));
  expect(events.ready).toHaveBeenLastCalledWith(null);
  expect(session.clearSource).toHaveBeenCalled();
  airplay('stop');
  fcast();
  expect(Network.fcastError).toHaveBeenCalledWith(1, 'Receiver busy');
  expect(events.music).toHaveBeenLastCalledWith(music);
  expect(session.load).toHaveBeenCalledTimes(1);
  airplay('music', 0);
  expect(events.music).toHaveBeenLastCalledWith(null);
  expect(events.active).toHaveBeenLastCalledWith(null);
  fcast();
  airplay('music', 0);
  expect(events.active).toHaveBeenLastCalledWith('fcast');
  expect(session.load).toHaveBeenCalledTimes(2);
  expect(createPlaybackSession).toHaveBeenCalledTimes(1);
  expect(Network.startAirPlayCombined).toHaveBeenCalledTimes(1);
  hub.stop();
});

test('o término devolve a tela ao receptor e uma foto cancela a sessão de vídeo anterior', async () => {
  const {hub, events, session, connect, state} = setup();
  await connect();
  fcast();
  state({state: 'ended', seconds: 30});
  expect(events.active).toHaveBeenLastCalledWith(null);
  const cancel = jest.fn();
  jest.mocked(loadDlnaPhoto).mockReturnValueOnce(cancel);
  dlna('https://example.invalid/image.jpg');
  expect(events.photo).toHaveBeenLastCalledWith(expect.objectContaining({count: 1}));
  state({state: 'ended', seconds: 30});
  expect(events.active).toHaveBeenLastCalledWith('dlna');
  jest.advanceTimersByTime(500);
  fcast();
  expect(cancel).toHaveBeenCalledTimes(1);
  expect(events.photo).toHaveBeenLastCalledWith(null);
  expect(events.active).toHaveBeenLastCalledWith('fcast');
  state({state: 'error', seconds: 0});
  expect(events.active).toHaveBeenLastCalledWith(null);
  expect(events.change).toHaveBeenLastCalledWith({state: 'error', seconds: 0});
  expect(session.stop).not.toHaveBeenCalled();
  hub.stop();
});

test('aguardando, FCast e espelhamento sem música não podem continuar em segundo plano', async () => {
  const {hub, connect} = setup();
  expect(hub.setMusicForeground(false)).toBe(false);
  await connect();
  expect(hub.setMusicForeground(true)).toBe(true);
  expect(hub.setMusicForeground(false)).toBe(false);
  fcast();
  expect(hub.setMusicForeground(false)).toBe(false);
  airplay('mirror');
  expect(hub.setMusicForeground(false)).toBe(false);
  expect(Network.setAirPlayAudioForeground).not.toHaveBeenCalled();
  expect(Network.getAirPlayAudioState).not.toHaveBeenCalled();
  hub.stop();
});

test.each([0, 1, 2, 4, 7])('Home mantém a música e restaura só a máscara %s ao voltar', async mask => {
  jest.mocked(Network.getReceiverProtocols).mockReturnValueOnce(mask);
  const {hub, connect, events, session} = setup();
  await connect();
  airplay('music', 1);
  jest.mocked(Network.getAirPlayAudioState).mockReturnValueOnce('{"phase":"waiting","musicActive":true}');
  expect(hub.setMusicForeground(false)).toBe(true);
  expect(hub.setMusicForeground(false)).toBe(true);
  expect(events.status).toHaveBeenLastCalledWith({mirror: 'ready'});
  expect(Network.stopDlna).toHaveBeenCalledTimes([1, 7].includes(mask) ? 1 : 0);
  expect(Network.stopFCast).toHaveBeenCalledTimes([2, 7].includes(mask) ? 1 : 0);
  expect(Network.stopCastV2).toHaveBeenCalledTimes([4, 7].includes(mask) ? 1 : 0);
  jest.advanceTimersByTime(500);
  expect(hub.setMusicForeground(true)).toBe(true);
  expect(hub.setMusicForeground(true)).toBe(true);
  await jest.advanceTimersByTimeAsync(0);
  expect(jest.mocked(Network.setAirPlayAudioForeground).mock.calls).toEqual([[false], [true]]);
  expect(Network.startDlna).toHaveBeenCalledTimes([1, 7].includes(mask) ? 2 : 0);
  expect(Network.startFCast).toHaveBeenCalledTimes([2, 7].includes(mask) ? 2 : 0);
  expect(Network.startCastV2).toHaveBeenCalledTimes([4, 7].includes(mask) ? 2 : 0);
  expect(Network.startAirPlayCombined).toHaveBeenCalledTimes(1);
  expect(Network.stopAirPlayUrl).not.toHaveBeenCalled();
  expect(events.music).toHaveBeenCalledTimes(1);
  expect(events.active).toHaveBeenLastCalledWith('mirror');
  expect(session.stop).not.toHaveBeenCalled();
  expect(createPlaybackSession).toHaveBeenCalledTimes(1);
  hub.stop();
  expect(hub.setMusicForeground(true)).toBe(false);
  expect(jest.getTimerCount()).toBe(0);
});

test('Home descarta pedidos de aprovação e respostas antigas, inclusive com ID reutilizado', async () => {
  const {hub, connect, events} = setup();
  await connect();
  airplay('music', 1);
  const packet = '{"approval":{"id":1,"peer":"sender.invalid"}}';
  jest.mocked(Network.pollAirPlayApproval).mockReturnValueOnce(packet);
  jest.mocked(Network.pollFCastCommand).mockReturnValueOnce(packet);
  jest.advanceTimersByTime(50);
  const stale: HubApproval = events.approval.mock.calls.at(-1)![0];
  expect(stale.protocol).toBe('mirror');
  expect(hub.setMusicForeground(false)).toBe(true);
  expect(events.approval).toHaveBeenLastCalledWith(null);
  jest.mocked(Network.pollAirPlayApproval).mockReturnValueOnce(packet);
  jest.advanceTimersByTime(50);
  expect(events.approval).toHaveBeenLastCalledWith(null);
  expect(hub.setMusicForeground(true)).toBe(true);
  await jest.advanceTimersByTimeAsync(0);
  jest.mocked(Network.pollAirPlayApproval).mockReturnValueOnce(packet);
  jest.advanceTimersByTime(50);
  const fresh: HubApproval = events.approval.mock.calls.at(-1)![0];
  expect(fresh).toEqual(stale);
  hub.answerHubApproval(stale, true);
  expect(Network.answerAirPlayApproval).not.toHaveBeenCalled();
  hub.answerHubApproval(fresh, false);
  expect(Network.answerAirPlayApproval).toHaveBeenCalledWith(1, false);
  expect(events.approval).toHaveBeenLastCalledWith(null);
  hub.stop();
});

test('voltar e sair antes da abertura das portas invalida inicializações e controles antigos', async () => {
  const {hub, connect, session, events} = setup();
  await connect();
  fcast();
  const stale = hub.playbackControls;
  airplay('music', 1);
  expect(hub.setMusicForeground(false)).toBe(true);
  expect(hub.setMusicForeground(true)).toBe(true);
  expect(hub.setMusicForeground(false)).toBe(true);
  await jest.advanceTimersByTimeAsync(0);
  expect(Network.startFCast).toHaveBeenCalledTimes(1);
  expect(Network.startDlna).toHaveBeenCalledTimes(1);
  expect(Network.startCastV2).toHaveBeenCalledTimes(1);
  expect(hub.setMusicForeground(true)).toBe(true);
  await jest.advanceTimersByTimeAsync(0);
  expect(events.status).toHaveBeenLastCalledWith({mirror: 'ready', fcast: 'ready', castv2: 'ready', dlna: 'ready'});
  airplay('music', 0);
  fcast();
  expect(events.active).toHaveBeenLastCalledWith('fcast');
  stale?.seekFromControls(9);
  expect(session.seekFromControls).not.toHaveBeenCalled();
  hub.playbackControls?.seekFromControls(3);
  expect(session.seekFromControls).toHaveBeenCalledTimes(1);
  hub.stop();
  expect(jest.getTimerCount()).toBe(0);
});

test.each(['mirror', 'music', 'play'])('encerrar a música com %s no Home interrompe a leitura da fila imediatamente', async kind => {
  const {hub, connect, events, session} = setup();
  await connect();
  airplay('music', 1);
  expect(hub.setMusicForeground(false)).toBe(true);
  events.music.mockImplementationOnce(() => hub.stop());
  jest.mocked(Network.pollAirPlayCommand).mockClear();
  airplay(kind, 0);
  expect(Network.pollAirPlayCommand).toHaveBeenCalledTimes(1);
  expect(Network.stopAirPlayUrl).toHaveBeenCalledTimes(1);
  expect(session.load).not.toHaveBeenCalled();
  expect(jest.getTimerCount()).toBe(0);
});

test.each(['mirror', 'music', 'play'])('comando %s que encerra a música em segundo plano não reocupa a tela', async kind => {
  const {hub, connect, events, session} = setup();
  await connect();
  airplay('music', 1);
  expect(hub.setMusicForeground(false)).toBe(true);
  airplay(kind, 0);
  airplay('music', 1);
  expect(events.music).toHaveBeenLastCalledWith(null);
  expect(events.active).toHaveBeenLastCalledWith(null);
  expect(session.load).not.toHaveBeenCalled();
  expect(hub.setMusicForeground(true)).toBe(false);
  expect(Network.startFCast).toHaveBeenCalledTimes(1);
  hub.stop();
});

test.each(['{"phase":"playing","musicActive":false}', '{"phase":"stopped","musicActive":true}',
  '{"phase":"error","musicActive":true}', 'invalid'])('Home recusa estado de áudio indisponível %s', async state => {
  const {hub, connect, session} = setup();
  await connect();
  airplay('music', 1);
  jest.mocked(Network.getAirPlayAudioState).mockReturnValueOnce(state);
  expect(hub.setMusicForeground(false)).toBe(false);
  expect(Network.setAirPlayAudioForeground).not.toHaveBeenCalled();
  expect(session.stop).toHaveBeenCalledTimes(1);
  expect(jest.getTimerCount()).toBe(0);
});

test.each(['stopFCast', 'setAirPlayAudioForeground'] as const)('falha em %s encerra os demais serviços', async api => {
  const {hub, connect} = setup();
  await connect();
  airplay('music', 1);
  jest.mocked(Network[api]).mockImplementationOnce(() => {throw new Error('unavailable');});
  expect(hub.setMusicForeground(false)).toBe(false);
  expect(Network.stopAirPlayUrl).toHaveBeenCalledTimes(1);
  expect(Network.stopDlna).toHaveBeenCalledTimes(1);
  expect(Network.stopCastV2).toHaveBeenCalledTimes(1);
  expect(hub.setMusicForeground(true)).toBe(false);
  expect(jest.getTimerCount()).toBe(0);
});


test.each(['loading', 'playing', 'paused'] as const)(
  'parar uma URL AirPlay em %s mantém o receptor pareado e aceita outro vídeo', async phase => {
    const {hub, connect, events, session, player, state} = setup();
    await connect();
    airplay('play', 0, 'https://example.invalid/first.mp4');
    const token = events.ready.mock.calls.at(-1)![0];
    hub.attachSurface(token, 'first');
    state({state: phase, seconds: 2});
    const stale = hub.playbackControls;
    expect(hub.stopVideo(token)).toBe(true);
    expect(Network.stopAirPlayUrlPlayback).toHaveBeenCalledTimes(1);
    expect(Network.updateAirPlayState).toHaveBeenLastCalledWith(0, 0, 0, false);
    expect(session.detachSurface).toHaveBeenCalledWith('first');
    expect(player.pause).toHaveBeenCalled();
    expect(events.active).toHaveBeenLastCalledWith(null);
    expect(events.ready).toHaveBeenLastCalledWith(null);
    expect(hub.getDownloadUrl()).toBe('');
    expect(hub.stopVideo(token)).toBe(false);
    airplay('rate', 1);
    airplay('seek', 11);
    expect(session.setPlaying).not.toHaveBeenCalled();
    expect(session.seek).not.toHaveBeenCalled();
    airplay('play', 0, 'https://example.invalid/second.mp4');
    const next = events.ready.mock.calls.at(-1)![0];
    expect(next).not.toBe(token);
    expect(hub.stopVideo(token)).toBe(false);
    stale?.seekFromControls(3);
    expect(session.seekFromControls).not.toHaveBeenCalled();
    expect(events.active).toHaveBeenLastCalledWith('airplay');
    expect(Network.stopAirPlayUrl).not.toHaveBeenCalled();
    expect(Network.startAirPlayCombined).toHaveBeenCalledTimes(1);
    expect(session.stop).not.toHaveBeenCalled();
    expect(session.load).toHaveBeenCalledTimes(2);
    expect(hub.stopVideo(next)).toBe(true);
    hub.stop();
    expect(hub.stopVideo(next)).toBe(false);
    expect(jest.getTimerCount()).toBe(0);
  });

test('uma aprovação pendente bloqueia a parada e um comando atrasado não interfere no FCast', async () => {
  const {hub, connect, events, session} = setup();
  await connect();
  airplay('play');
  const first = events.ready.mock.calls.at(-1)![0];
  jest.mocked(Network.pollFCastCommand).mockReturnValueOnce('{"approval":{"id":19,"address":"sender"}}');
  jest.advanceTimersByTime(50);
  const approval = events.approval.mock.calls.at(-1)![0];
  expect(hub.stopVideo(first)).toBe(false);
  expect(Network.stopAirPlayUrlPlayback).not.toHaveBeenCalled();
  hub.answerHubApproval(approval, true);
  fcast();
  expect(Network.stopAirPlayUrlPlayback).toHaveBeenCalledTimes(1);
  expect(hub.stopVideo(first)).toBe(false);
  expect(events.active).toHaveBeenLastCalledWith('fcast');
  const controls = jest.mocked(createPlaybackSession).mock.calls[0][3];
  expect(controls?.onStop?.()).toBe(true);
  expect(controls?.onStop?.()).toBe(false);
  expect(events.active).toHaveBeenLastCalledWith(null);
  expect(JSON.parse(jest.mocked(Network.updateFCastState).mock.calls.at(-1)![0])).toMatchObject({state: 0, time: 0});
  expect(Network.stopFCast).not.toHaveBeenCalled();
  expect(session.stop).not.toHaveBeenCalled();
  hub.stop();
});

test('a parada libera o vídeo DLNA e preserva o controle de fotos, música e espelhamento', async () => {
  const {hub, connect, events} = setup();
  await connect();
  dlna('https://example.invalid/clip.mp4');
  const token = events.ready.mock.calls.at(-1)![0];
  expect(hub.stopVideo(token)).toBe(true);
  expect(Network.stopDlna).not.toHaveBeenCalled();
  expect(events.active).toHaveBeenLastCalledWith(null);
  const stop = jest.mocked(createPlaybackSession).mock.calls[0][3]!.onStop!;
  jest.advanceTimersByTime(500);
  dlna('https://example.invalid/photo.jpg');
  expect(stop()).toBe(false);
  expect(events.photo).toHaveBeenLastCalledWith(expect.objectContaining({count: 1}));
  airplay('music', 1);
  expect(stop()).toBe(false);
  expect(events.music).toHaveBeenLastCalledWith(expect.any(Number));
  airplay('mirror');
  expect(stop()).toBe(false);
  expect(hub.stopVideo(events.ready.mock.calls.at(-1)![0])).toBe(false);
  expect(events.active).toHaveBeenLastCalledWith('mirror');
  expect(Network.stopAirPlayUrlPlayback).not.toHaveBeenCalled();
  hub.stop();
});

test('parar Cast V2 informa IDLE ao celular e permite novo LOAD sem encerrar o aplicativo Cast', async () => {
  const {hub, connect, events, session} = setup();
  await connect();
  function command(namespace: string, destination: string, body: object) {
    const frame = encodeCastMessage({source: 'sender-1', destination, namespace, text: JSON.stringify(body)});
    jest.mocked(Network.pollCastV2).mockReturnValueOnce(JSON.stringify({client: 1, frame}));
    jest.advanceTimersByTime(50);
  }
  function response() {
    const frame = decodeCastMessage(jest.mocked(Network.sendCastV2).mock.calls.at(-1)![1]);
    if (!('text' in frame)) {throw new Error('Expected a Cast text response');}
    return JSON.parse(frame.text);
  }
  command(castChannel.receiver, receiverId, {type: 'LAUNCH', appId: defaultAppId});
  const {transportId} = response().status.applications[0];
  const load = {type: 'LOAD', media: {contentId: 'https://example.invalid/movie.mp4', contentType: 'video/mp4'}};
  command(castChannel.media, transportId, load);
  await jest.advanceTimersByTimeAsync(0);
  const token = events.ready.mock.calls.at(-1)![0];
  expect(hub.stopVideo(token)).toBe(true);
  expect(response().status[0]).toMatchObject({mediaSessionId: 1, playerState: 'IDLE', currentTime: 0});
  expect(Network.stopCastV2).not.toHaveBeenCalled();
  expect(events.active).toHaveBeenLastCalledWith(null);
  jest.advanceTimersByTime(500);
  command(castChannel.media, transportId, load);
  await jest.advanceTimersByTimeAsync(0);
  expect(hub.stopVideo(token)).toBe(false);
  expect(events.active).toHaveBeenLastCalledWith('castv2');
  expect(session.load).toHaveBeenCalledTimes(2);
  hub.stop();
});

test('a URL AirPlay compartilha o receptor, a posição, a velocidade, o volume e os controles', async () => {
  const {hub, connect, events, session, player, state} = setup();
  await connect();
  const url = 'https://example.invalid/video.mp4';
  airplay('volume', 0.4);
  airplay('play', 1.5, url);
  expect(events.active).toHaveBeenLastCalledWith('airplay');
  expect(session.load).toHaveBeenCalledWith({url, position: 1.5, speed: 1, headers: {}});
  expect(session.setVolume).toHaveBeenLastCalledWith(0.4);
  expect(hub.getDownloadUrl()).toBe('');
  expect(hub.setMusicForeground(false)).toBe(false);
  player.playbackRate = 1.25;
  state({state: 'playing', seconds: 2});
  expect(Network.updateAirPlayState).toHaveBeenLastCalledWith(2, 30, 1.25, true);
  expect(hub.getDownloadUrl()).toBe(url);
  player.duration = Infinity;
  expect(hub.getDownloadUrl()).toBe('');
  player.duration = 30;
  airplay('pin', 57);
  expect(events.pin).toHaveBeenLastCalledWith('0057');
  airplay('stop');
  airplay('music', 0);
  expect(events.active).toHaveBeenLastCalledWith('airplay');
  expect(session.clearSource).not.toHaveBeenCalled();
  airplay('volume', 0.3);
  expect(session.setVolume).toHaveBeenLastCalledWith(0.3);
  airplay('seek', 13);
  airplay('rate', 0);
  expect(session.seek).toHaveBeenCalledWith(13);
  expect(session.setPlaying).toHaveBeenLastCalledWith(false);
  state({state: 'paused', seconds: 13});
  expect(Network.updateAirPlayState).toHaveBeenLastCalledWith(13, 30, 0, true);
  airplay('rate', 1.5);
  expect(session.setSpeed).toHaveBeenLastCalledWith(1.5);
  expect(session.setPlaying).toHaveBeenLastCalledWith(true);
  hub.togglePause();
  hub.playbackControls?.seekFromControls(-10, true);
  hub.playbackControls?.setLocalVolume?.(0.2);
  expect(session.setLocalVolume).toHaveBeenCalledWith(0.2);
  expect(session.setVolume).toHaveBeenLastCalledWith(0.3);
  expect(session.togglePause).toHaveBeenCalledTimes(1);
  expect(session.seekFromControls).toHaveBeenCalledWith(-10, true);
  airplay('urlStop');
  expect(events.active).toHaveBeenLastCalledWith(null);
  expect(hub.getDownloadUrl()).toBe('');
  expect(hub.playbackControls).toBeUndefined();
  expect(Network.updateAirPlayState).toHaveBeenLastCalledWith(0, 0, 0, false);
  expect(Network.startAirPlayCombined).toHaveBeenCalledTimes(1);
  expect(createPlaybackSession).toHaveBeenCalledTimes(1);
  hub.stop();
});

test('HLS usa o player adaptativo no Vega 1.x e os comandos de URL não controlam o próximo espelho', async () => {
  jest.mocked(Network.getVegaOsVersion).mockReturnValueOnce('1.2');
  const {hub, connect, events, state, session} = setup();
  await connect();
  const url = 'http://127.0.0.1:9111/media.m3u8?playlist=1';
  airplay('mirror');
  airplay('play', 4, url);
  expect(session.load).toHaveBeenLastCalledWith({url, mimeType: 'application/x-mpegURL', headers: {}, position: 4, speed: 1});
  state({state: 'playing', seconds: 4});
  const stale = hub.playbackControls;
  expect(stale).toBeDefined();
  const token = events.ready.mock.calls.at(-1)![0];
  hub.attachSurface(token, 'old');
  airplay('mirror');
  expect(session.load).toHaveBeenLastCalledWith(expect.objectContaining({liveMirror: true, readMirrorPlayback: expect.any(Function)}));
  expect(session.detachSurface).toHaveBeenCalledWith('old');
  hub.attachSurface(token, 'stale');
  expect(session.attachSurface).toHaveBeenCalledTimes(1);
  state({state: 'playing', seconds: 1});
  expect(Network.updateAirPlayState).toHaveBeenLastCalledWith(0, 0, 0, false);
  expect(hub.playbackControls).toBeUndefined();
  expect(hub.getDownloadUrl()).toBe('');
  stale?.seekFromControls(12);
  stale?.setLocalVolume?.(0);
  expect(session.setLocalVolume).not.toHaveBeenCalled();
  stale?.setSpeed(2);
  hub.togglePause();
  airplay('urlStop');
  airplay('seek', 5);
  airplay('rate', 1.5);
  expect(events.active).toHaveBeenLastCalledWith('mirror');
  expect(session.seekFromControls).not.toHaveBeenCalled();
  expect(session.togglePause).not.toHaveBeenCalled();
  expect(session.seek).not.toHaveBeenCalled();
  expect(session.setPlaying).not.toHaveBeenCalled();
  expect(session.setSpeed).not.toHaveBeenCalled();
  airplay('stop');
  expect(events.active).toHaveBeenLastCalledWith(null);
  hub.stop();
});

test('só uma URL válida assume a tela e devolve o controle a outro vídeo ou à música', async () => {
  const {hub, connect, events, session} = setup();
  await connect();
  const url = 'https://example.invalid/clip.mp4';
  fcast();
  airplay('play', 0, 'file:///data/local.mp4');
  expect(events.active).toHaveBeenLastCalledWith('fcast');
  expect(session.load).toHaveBeenCalledTimes(1);
  airplay('play', 0, url);
  expect(events.active).toHaveBeenLastCalledWith('airplay');
  airplay('play', 0, url);
  expect(session.load).toHaveBeenCalledTimes(2);
  const next = 'https://example.invalid/next.mp4';
  airplay('play', 2, next);
  expect(session.load).toHaveBeenCalledTimes(3);
  expect(session.load).toHaveBeenLastCalledWith(expect.objectContaining({url: next, position: 2}));
  jest.advanceTimersByTime(500);
  fcast();
  expect(events.active).toHaveBeenLastCalledWith('fcast');
  expect(hub.getDownloadUrl()).toBe('');
  airplay('urlStop');
  expect(events.active).toHaveBeenLastCalledWith('fcast');
  airplay('play', 0, url);
  airplay('music', 1);
  airplay('urlStop');
  expect(events.music).toHaveBeenLastCalledWith(expect.any(Number));
  expect(hub.getDownloadUrl()).toBe('');
  expect(hub.setMusicForeground(false)).toBe(true);
  expect(hub.setMusicForeground(true)).toBe(true);
  airplay('play', 0, url);
  expect(events.music).toHaveBeenLastCalledWith(null);
  expect(events.active).toHaveBeenLastCalledWith('airplay');
  expect(hub.setMusicForeground(false)).toBe(false);
  expect(Network.stopAirPlayUrl).not.toHaveBeenCalled();
  hub.stop();
});

test('erro na comunicação com o emissor encerra AirPlay e preserva os outros receptores', async () => {
  const {hub, connect, events, session} = setup();
  await connect();
  airplay('play', 0, 'https://example.invalid/clip.mp4');
  jest.mocked(Network.updateAirPlayState).mockImplementationOnce(() => {throw new Error('closed');});
  jest.advanceTimersByTime(250);
  expect(Network.stopAirPlayUrl).toHaveBeenCalledTimes(1);
  expect(events.status).toHaveBeenLastCalledWith(expect.objectContaining({mirror: 'failed', fcast: 'ready'}));
  expect(hub.getDownloadUrl()).toBe('');
  expect(hub.playbackControls).toBeUndefined();
  fcast();
  expect(events.active).toHaveBeenLastCalledWith('fcast');
  expect(session.stop).not.toHaveBeenCalled();
  hub.stop();
  expect(jest.getTimerCount()).toBe(0);
});

test.each([[false, true], [true, false], [true, true]])(
  'o hub oferece H.265 somente com a opção ligada (%s) e suporte no aparelho (%s)', async (enabled, supported) => {
    jest.mocked(Network.getMirrorHevcEnabled).mockReturnValueOnce(enabled);
    if (enabled) {jest.mocked(supportsHevcMode).mockReturnValueOnce(supported);}
    const {hub, connect} = setup();
    await connect();
    expect(Network.startAirPlayCombined).toHaveBeenCalledWith(1920, 1080, 30, enabled && supported);
    expect(supportsHevcMode).toHaveBeenCalledTimes(enabled ? 1 : 0);
    airplay('music', 1);
    expect(hub.setMusicForeground(false)).toBe(true);
    expect(hub.setMusicForeground(true)).toBe(true);
    expect(Network.getMirrorHevcEnabled).toHaveBeenCalledTimes(1);
    expect(Network.startAirPlayCombined).toHaveBeenCalledTimes(1);
    hub.stop();
  },
);
