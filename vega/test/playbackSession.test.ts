/* eslint-disable @amazon-devices/kepler/sdl-package-version-check-imports -- Native player is replaced by a controllable lifecycle double. */
/* global globalThis */
import {VideoPlayer} from '@amazon-devices/react-native-w3cmedia';
import type {IMediaControlHandlerAsync} from '@amazon-devices/kepler-media-controls';
import {createPlaybackSession} from '../src/playbackSession';
import Network from '../src/turbo-modules/BuzinNetwork';
import {createAdaptivePlayback} from '../src/adaptivePlayback';
jest.mock('../src/adaptivePlayback', () => ({createAdaptivePlayback: jest.fn()}));
const mockMediaServer = {setHandlerForComponent: jest.fn(), updateMediaSessionStates: jest.fn()};
jest.mock('@amazon-devices/kepler-media-controls', () => ({
  MediaControlServerComponentAsync: {getOrMakeServer: () => mockMediaServer},
  Action: {PLAY: 'play', PAUSE: 'pause', TOGGLE_PLAY_PAUSE: 'toggle', STOP: 'stop', FAST_FORWARD: 'forward', REWIND: 'rewind', SEEK: 'seek'},
  PlaybackStatus: {PLAYING: 'PLAYING', PAUSED: 'PAUSED', BUFFERING: 'BUFFERING'},
}));

jest.mock('@amazon-devices/react-native-w3cmedia', () => ({
  VideoPlayer: jest.fn(),
  MediaError: {MEDIA_ERR_NETWORK: 2, MEDIA_ERR_DECODE: 3},
}));
jest.mock('../src/turbo-modules/BuzinNetwork', () => ({
  __esModule: true,
  default: {recordPlaybackState: jest.fn(), recordVideoPlaybackQuality: jest.fn(), getNetworkRecovery: jest.fn(() => true)},
}));

function fakePlayer() {
  const listeners = new Map<string, () => void>();
  return {
    listeners,
    initialize: jest.fn(() => Promise.resolve()),
    deinitialize: jest.fn(() => Promise.resolve()),
    addEventListener: jest.fn((event: string, handler: () => void) =>
      listeners.set(event, handler),
    ),
    removeEventListener: jest.fn((event: string) => listeners.delete(event)),
    setSurfaceHandle: jest.fn(),
    clearSurfaceHandle: jest.fn(),
    play: jest.fn(() => Promise.resolve()),
    pause: jest.fn(),
    load: jest.fn(),
    removeAttribute: jest.fn(),
    currentTime: 1.5,
    seekable: {length: 0, start: jest.fn(() => 0), end: jest.fn(() => 30)},
    error: {code: 0, message: ''},
    paused: false,
    volume: 1,
    src: '',
  };
}

afterEach(() => {
  jest.useRealTimers();
  jest.clearAllMocks();
});

test('aguarda a superfície, controla pausa e libera o player uma única vez', async () => {
  jest.useFakeTimers();
  const player = fakePlayer();
  jest
    .mocked(VideoPlayer)
    .mockImplementation(() => player as unknown as VideoPlayer);
  let ready!: () => void;
  const opened = new Promise<void>((resolve) => {
    ready = resolve;
  });
  const changed = jest.fn();
  const session = createPlaybackSession(ready, changed);
  await opened;
  expect(player.src).toBe('/pkg/assets/raw/media/playback-sample.mp4');
  expect(player.play).not.toHaveBeenCalled();
  session.attachSurface('surface-1');
  expect(player.setSurfaceHandle).toHaveBeenCalledWith('surface-1');
  expect(player.play).toHaveBeenCalledTimes(1);
  player.listeners.get('playing')?.();
  expect(changed).toHaveBeenLastCalledWith({
    state: 'playing',
    seconds: 1.5,
  });
  session.togglePause();
  expect(player.pause).toHaveBeenCalledTimes(1);
  player.paused = true;
  player.listeners.get('pause')?.();
  session.togglePause();
  expect(player.play).toHaveBeenCalledTimes(2);
  await session.stop();
  await session.stop();
  expect(player.deinitialize).toHaveBeenCalledTimes(1);
  expect(player.listeners.size).toBe(0);
  expect(jest.getTimerCount()).toBe(0);
  expect(Network.recordPlaybackState).toHaveBeenLastCalledWith('released', 1.5);
  session.attachSurface('late-surface');
  expect(player.play).toHaveBeenCalledTimes(2);
});

test('a tecla do sistema pausa a fonte ativa e libera os controles ao parar', async () => {
  jest.useFakeTimers();
  const player = fakePlayer();
  jest.mocked(VideoPlayer).mockImplementation(() => player as unknown as VideoPlayer);
  let ready!: () => void;
  const opened = new Promise<void>(resolve => {ready = resolve;});
  const onPlayingChange = jest.fn();
  const component = {name: 'com.buzincast.tv.main', id: 'component', type: 0};
  const session = createPlaybackSession(ready, jest.fn(), null, {component, onPlayingChange});
  await opened;
  expect(mockMediaServer.setHandlerForComponent).not.toHaveBeenCalled();
  await session.load({url: 'https://example.com/sample.mp4', headers: {}, position: 0, speed: 1});
  expect(mockMediaServer.setHandlerForComponent).not.toHaveBeenCalled();
  session.attachSurface('surface-1');
  player.listeners.get('playing')?.();
  const handler: IMediaControlHandlerAsync = mockMediaServer.setHandlerForComponent.mock.calls[0][0];
  const [playing] = await handler.handleGetSessionState();
  expect(playing.playbackState.playbackStatus).toBe('PLAYING');
  await handler.handleTogglePlayPause(playing.id);
  expect(onPlayingChange).toHaveBeenLastCalledWith(false);
  expect(player.pause).toHaveBeenCalledTimes(1);
  player.paused = true;
  await handler.handleTogglePlayPause(playing.id);
  expect(onPlayingChange).toHaveBeenLastCalledWith(true);
  expect(player.play).toHaveBeenCalledTimes(2);
  session.clearSource();
  expect(mockMediaServer.updateMediaSessionStates).toHaveBeenLastCalledWith([]);
  await expect(handler.handlePlay(playing.id)).rejects.toThrow('control unavailable');
  await session.stop();
});

test('a tecla Parar libera a URL, ignora o controle antigo e reutiliza o decoder', async () => {
  jest.useFakeTimers();
  const player = fakePlayer();
  jest.mocked(VideoPlayer).mockImplementation(() => player as unknown as VideoPlayer);
  let opened!: () => void;
  const ready = new Promise<void>(resolve => {opened = resolve;});
  const component = {name: 'com.buzincast.tv.main', id: 'component', type: 0};
  const onStop = jest.fn(() => true);
  const session = createPlaybackSession(opened, jest.fn(), null, {component, onStop});
  await ready;
  const request = {url: 'https://example.invalid/one.mp4', headers: {}, position: 0, speed: 1};
  await session.load(request);
  session.attachSurface('first');
  player.listeners.get('playing')?.();
  const handler: IMediaControlHandlerAsync = mockMediaServer.setHandlerForComponent.mock.calls[0][0];
  const [first] = await handler.handleGetSessionState();
  expect(first.capabilities?.actions).toContain('stop');
  onStop.mockReturnValueOnce(false);
  await expect(handler.handleStop(first.id)).rejects.toThrow('control unavailable');
  onStop.mockImplementation(() => {session.clearSource(); return true;});
  await handler.handleStop(first.id);
  expect(player.removeAttribute).toHaveBeenCalledWith('src');
  expect(player.load).toHaveBeenCalledTimes(1);
  expect(player.deinitialize).not.toHaveBeenCalled();
  player.listeners.get('pause')?.();
  await jest.advanceTimersByTimeAsync(500);
  expect(Network.recordPlaybackState).toHaveBeenLastCalledWith('stopped', 0);
  expect(await handler.handleGetSessionState()).toEqual([]);
  await session.load({...request, url: 'https://example.invalid/two.mp4'});
  player.listeners.get('playing')?.();
  await expect(handler.handleStop(first.id)).rejects.toThrow('control unavailable');
  expect(onStop).toHaveBeenCalledTimes(2);
  const [second] = await handler.handleGetSessionState();
  expect(second.id).not.toEqual(first.id);
  await handler.handleStop(second.id);
  expect(onStop).toHaveBeenCalledTimes(3);
  await session.stop();
});

test('o player do Vega 1.1 sem removeAttribute solta a URL e não publica a mídia antiga', async () => {
  jest.useFakeTimers();
  const player = {...fakePlayer(), removeAttribute: undefined};
  jest.mocked(VideoPlayer).mockImplementation(() => player as unknown as VideoPlayer);
  let opened!: () => void;
  const ready = new Promise<void>(resolve => {opened = resolve;});
  const session = createPlaybackSession(opened, jest.fn(), null, {onStop: () => true});
  await ready;
  await session.load({url: 'https://example.invalid/one.mp4', headers: {}, position: 0, speed: 1});
  session.clearSource();
  expect(player.src).toBe('');
  expect(player.load).not.toHaveBeenCalled();
  player.listeners.get('ended')?.();
  await jest.advanceTimersByTimeAsync(1000);
  expect(Network.recordPlaybackState).toHaveBeenLastCalledWith('stopped', 0);
  await session.stop();
  expect(Network.recordPlaybackState).toHaveBeenLastCalledWith('released', 0);
});

test('as teclas de busca respeitam o intervalo da fonte e preservam a pausa', async () => {
  jest.useFakeTimers();
  const player = fakePlayer();
  jest.mocked(VideoPlayer).mockImplementation(() => player as unknown as VideoPlayer);
  let ready!: () => void;
  const opened = new Promise<void>(resolve => {ready = resolve;});
  const changed = jest.fn();
  const component = {name: 'com.buzincast.tv.main', id: 'component', type: 0};
  const session = createPlaybackSession(ready, changed, null, {component});
  await opened;
  session.attachSurface('surface-1');
  const source = {url: 'https://example.com/sample.mp4', headers: {}, position: 0, speed: 1, autoplay: false};
  await session.load(source);
  const handler: IMediaControlHandlerAsync = mockMediaServer.setHandlerForComponent.mock.calls[0][0];
  const [initial] = await handler.handleGetSessionState();
  expect(initial.capabilities?.actions).toEqual(['play', 'pause', 'toggle']);
  await expect(handler.handleFastForward(initial.id)).rejects.toThrow('not seekable');

  player.seekable.length = 1;
  jest.advanceTimersByTime(250);
  const [seekable] = await handler.handleGetSessionState();
  expect(seekable.capabilities?.actions).toEqual(['play', 'pause', 'toggle', 'forward', 'rewind', 'seek']);
  expect(seekable.mediaInfo?.seekRangeStart).toEqual({seconds: 0, nanoseconds: 0});
  expect(seekable.mediaInfo?.seekRangeEnd).toEqual({seconds: 30, nanoseconds: 0});
  await handler.handleFastForward(seekable.id);
  expect(player.currentTime).toBe(11.5);
  await handler.handleRewind(seekable.id);
  expect(player.currentTime).toBe(1.5);
  await handler.handleRewind(seekable.id);
  expect(player.currentTime).toBe(0);
  await handler.handleSeek({seconds: 24, nanoseconds: 500000000}, seekable.id);
  expect(player.currentTime).toBe(24.5);
  await handler.handleFastForward(seekable.id);
  expect(player.currentTime).toBe(30);
  await expect(handler.handleSeek({seconds: 0, nanoseconds: 1e9}, seekable.id)).rejects.toThrow('Invalid media position');
  jest.advanceTimersByTime(250);
  expect(changed).toHaveBeenLastCalledWith({state: 'paused', seconds: 30, sourceId: 1, seekRange: {start: 0, end: 30}});
  session.seekFromControls(-4, true);
  expect(player.currentTime).toBe(26);
  expect(() => session.seekFromControls(NaN)).toThrow('not seekable');
  session.setSpeed(1.5);
  jest.advanceTimersByTime(250);
  expect(changed).toHaveBeenLastCalledWith(expect.objectContaining({state: 'paused', seconds: 26, speed: 1.5}));
  expect(player.play).not.toHaveBeenCalled();

  player.seekable.length = 0;
  expect(() => session.seekFromControls(3)).toThrow('not seekable');
  await session.load({...source, url: 'https://example.com/next.mp4'});
  expect(changed).toHaveBeenLastCalledWith(expect.objectContaining({state: 'paused', sourceId: 2}));
  await expect(handler.handleSeek({seconds: 4, nanoseconds: 0}, seekable.id)).rejects.toThrow('control unavailable');
  await session.stop();
});

test('preserva o volume do AirPlay durante a troca assíncrona de fonte', async () => {
  const player = fakePlayer();
  jest.mocked(VideoPlayer).mockImplementation(() => player as unknown as VideoPlayer);
  let ready!: () => void;
  const opened = new Promise<void>(resolve => {ready = resolve;});
  const session = createPlaybackSession(ready, jest.fn(), null);
  await opened;
  session.setVolume(0.125);
  const source = {url: 'https://example.com/test.mp4', headers: {}, position: 0, speed: 1};
  const loading = session.load(source);
  session.setVolume(0);
  await loading;
  expect(player.volume).toBe(0);
  await session.load({...source, url: 'https://example.com/other.mp4'});
  expect(player.volume).toBe(0);
  player.volume = 1;
  player.listeners.get('playing')?.();
  expect(player.volume).toBe(0);
  session.setVolume(1);
  expect(player.volume).toBe(1);
  await session.stop();
});

test('o volume local acompanha somente o vídeo atual e respeita o mudo e o ganho do emissor', async () => {
  jest.useFakeTimers();
  const player = fakePlayer();
  jest.mocked(VideoPlayer).mockImplementation(() => player as unknown as VideoPlayer);
  let ready!: () => void;
  const opened = new Promise<void>(resolve => {ready = resolve;});
  const changed = jest.fn();
  const session = createPlaybackSession(ready, changed, null, {});
  await opened;
  const source = {url: 'https://example.com/test.mp4', headers: {}, position: 0, speed: 1, autoplay: false};
  await session.load(source);
  session.setVolume(0.8);
  session.setLocalVolume?.(0.5);
  expect(player.volume).toBeCloseTo(0.4);
  expect(changed).toHaveBeenLastCalledWith(expect.objectContaining({state: 'paused', sourceId: 1, localVolume: 0.5}));
  session.setVolume(0);
  session.setLocalVolume?.(0.75);
  expect(player.volume).toBe(0);
  session.setVolume(0.4);
  expect(player.volume).toBeCloseTo(0.3);
  session.attachSurface('fullscreen');
  session.detachSurface('fullscreen');
  session.attachSurface('preview');
  jest.advanceTimersByTime(250);
  expect(changed).toHaveBeenLastCalledWith(expect.objectContaining({localVolume: 0.75}));
  for (const invalid of [-0.01, 1.01, NaN, Infinity]) {
    expect(() => session.setLocalVolume?.(invalid)).toThrow('Invalid local volume');
  }
  expect(player.volume).toBeCloseTo(0.3);
  session.setLocalVolume?.(0);
  session.setVolume(0.6);
  expect(player.volume).toBe(0);
  await session.load({...source, url: 'https://example.com/next.mp4'});
  expect(player.volume).toBeCloseTo(0.6);
  expect(changed.mock.calls.at(-1)![0]).not.toHaveProperty('localVolume');
  expect(changed).toHaveBeenLastCalledWith(expect.objectContaining({sourceId: 2}));
  session.setLocalVolume?.(0.4);
  await session.load({...source, liveMirror: true});
  session.setLocalVolume?.(0);
  expect(player.volume).toBeCloseTo(0.6);
  expect(changed.mock.calls.at(-1)![0]).not.toHaveProperty('localVolume');
  await session.stop();
});

test('a recuperação preserva o volume local mesmo com mudança do emissor e reinicialização do áudio', async () => {
  jest.useFakeTimers();
  const player = fakePlayer();
  jest.mocked(VideoPlayer).mockImplementation(() => player as unknown as VideoPlayer);
  let ready!: () => void;
  const opened = new Promise<void>(resolve => {ready = resolve;});
  const changed = jest.fn();
  const session = createPlaybackSession(ready, changed, null, {});
  await opened;
  await session.load({url: 'https://example.com/test.mp4', headers: {}, position: 0, speed: 1});
  session.setLocalVolume?.(0.5);
  player.listeners.get('playing')?.();
  player.error = {code: 2, message: 'Offline'};
  player.listeners.get('error')?.();
  expect(changed).toHaveBeenLastCalledWith(expect.objectContaining({retryAttempt: 1, sourceId: 1, localVolume: 0.5}));
  session.setVolume(0.3);
  await jest.advanceTimersByTimeAsync(1500);
  expect(player.volume).toBeCloseTo(0.15);
  player.volume = 1;
  player.listeners.get('playing')?.();
  expect(player.volume).toBeCloseTo(0.15);
  expect(changed).toHaveBeenLastCalledWith(expect.objectContaining({state: 'playing', sourceId: 1, localVolume: 0.5}));
  await session.stop();
  session.setLocalVolume?.(1);
  expect(player.volume).toBeCloseTo(0.15);
});

test('a amostra de diagnóstico mantém seu limite de volume ao ajustar e restaurar o nível local', async () => {
  const player = fakePlayer();
  jest.mocked(VideoPlayer).mockImplementation(() => player as unknown as VideoPlayer);
  let ready!: () => void;
  const opened = new Promise<void>(resolve => {ready = resolve;});
  const session = createPlaybackSession(ready, jest.fn(), undefined, {});
  await opened;
  session.setLocalVolume?.(0.5);
  expect(player.volume).toBeCloseTo(0.075);
  session.setLocalVolume?.(1);
  expect(player.volume).toBeCloseTo(0.15);
  await session.stop();
});

test('Voltar durante initialize aguarda a liberação antes de uma nova sessão', async () => {
  const first = fakePlayer();
  const second = fakePlayer();
  let finishInitialization!: () => void;
  first.initialize.mockReturnValue(
    new Promise<void>((resolve) => {
      finishInitialization = resolve;
    }),
  );
  jest
    .mocked(VideoPlayer)
    .mockImplementationOnce(() => first as unknown as VideoPlayer)
    .mockImplementationOnce(() => second as unknown as VideoPlayer);
  const firstReady = jest.fn();
  const oldSession = createPlaybackSession(firstReady, jest.fn());
  await Promise.resolve();
  const closed = oldSession.stop();
  let secondReady!: () => void;
  const reopened = new Promise<void>((resolve) => {
    secondReady = resolve;
  });
  const newSession = createPlaybackSession(secondReady, jest.fn());
  await Promise.resolve();
  expect(VideoPlayer).toHaveBeenCalledTimes(1);
  finishInitialization();
  await closed;
  await reopened;
  expect(firstReady).not.toHaveBeenCalled();
  expect(first.deinitialize).toHaveBeenCalledTimes(1);
  expect(first.play).not.toHaveBeenCalled();
  expect(VideoPlayer).toHaveBeenCalledTimes(2);
  await newSession.stop();
});

test('falha de inicialização é visível e ainda libera o objeto nativo', async () => {
  const player = fakePlayer();
  player.initialize.mockRejectedValue(new Error('native init failed'));
  jest
    .mocked(VideoPlayer)
    .mockImplementation(() => player as unknown as VideoPlayer);
  let failed!: () => void;
  const failure = new Promise<void>((resolve) => {
    failed = resolve;
  });
  const ready = jest.fn();
  const session = createPlaybackSession(ready, (state) => {
    if (state.state === 'error') {
      failed();
    }
  });
  await failure;
  await session.stop();
  expect(ready).not.toHaveBeenCalled();
  expect(player.play).not.toHaveBeenCalled();
  expect(player.deinitialize).toHaveBeenCalledTimes(1);
});

test('erro de decodificação não é apagado por um evento atrasado de reprodução', async () => {
  const player = fakePlayer();
  jest
    .mocked(VideoPlayer)
    .mockImplementation(() => player as unknown as VideoPlayer);
  let ready!: () => void;
  const opened = new Promise<void>((resolve) => {
    ready = resolve;
  });
  const changed = jest.fn();
  const session = createPlaybackSession(ready, changed);
  await opened;
  player.listeners.get('playing')?.();
  player.listeners.get('error')?.();
  player.listeners.get('playing')?.();
  expect(changed).toHaveBeenLastCalledWith({state: 'error', seconds: 1.5});
  await session.stop();
});

test('Voltar cancela initialize pendente pela API do SDK sem esperar seu retorno', async () => {
  const player = fakePlayer();
  player.initialize.mockReturnValue(new Promise<void>(() => {}));
  jest.mocked(VideoPlayer).mockImplementation(() => player as unknown as VideoPlayer);
  const ready = jest.fn();
  const session = createPlaybackSession(ready, jest.fn());
  await Promise.resolve();
  await session.stop();
  expect(player.deinitialize).toHaveBeenCalledTimes(1);
  expect(ready).not.toHaveBeenCalled();
});

test('falha ao liberar uma sessão não impede a próxima inicialização', async () => {
  const first = fakePlayer();
  const second = fakePlayer();
  first.deinitialize.mockRejectedValue(new Error('native release failed'));
  jest.mocked(VideoPlayer)
    .mockImplementationOnce(() => first as unknown as VideoPlayer)
    .mockImplementationOnce(() => second as unknown as VideoPlayer);
  let opened!: () => void;
  const ready = new Promise<void>((resolve) => {opened = resolve;});
  const oldSession = createPlaybackSession(opened, jest.fn());
  await ready;
  await oldSession.stop();
  expect(Network.recordPlaybackState).toHaveBeenLastCalledWith('error', 0);
  const nextReady = new Promise<void>((resolve) => {opened = resolve;});
  const newSession = createPlaybackSession(opened, jest.fn());
  await nextReady;
  expect(second.initialize).toHaveBeenCalledTimes(1);
  await newSession.stop();
});

test('destruição atrasada da superfície antiga preserva a superfície atual', async () => {
  const player = fakePlayer();
  jest.mocked(VideoPlayer).mockImplementation(() => player as unknown as VideoPlayer);
  let opened!: () => void;
  const ready = new Promise<void>((resolve) => {opened = resolve;});
  const session = createPlaybackSession(opened, jest.fn());
  await ready;
  session.attachSurface('old');
  session.attachSurface('new');
  session.detachSurface('old');
  expect(player.clearSurfaceHandle).not.toHaveBeenCalled();
  session.detachSurface('new');
  expect(player.clearSurfaceHandle).toHaveBeenCalledWith('new');
  await session.stop();
});

test('rejeição atrasada do Play antigo não derruba a nova mídia', async () => {
  const player = {...fakePlayer(), setSrcWithCustomHeaders: jest.fn()};
  let rejectPlay!: (reason: Error) => void;
  player.play.mockReturnValueOnce(new Promise<void>((_resolve, reject) => {rejectPlay = reject;}));
  jest.mocked(VideoPlayer).mockImplementation(() => player as unknown as VideoPlayer);
  let opened!: () => void;
  const ready = new Promise<void>((resolve) => {opened = resolve;});
  const changed = jest.fn();
  const session = createPlaybackSession(opened, changed);
  await ready;
  session.attachSurface('old');
  session.load({url: 'https://example.com/new.mp4', headers: {}, position: 0, speed: 1});
  rejectPlay(new Error('previous playback cancelled'));
  await Promise.resolve();
  expect(changed).toHaveBeenLastCalledWith({state: 'loading', seconds: 0});
  await session.stop();
});

test('stop repetido numa sessão antiga preserva a liberação pendente da atual', async () => {
  const first = fakePlayer();
  const second = fakePlayer();
  const third = fakePlayer();
  let finishRelease!: () => void;
  second.deinitialize.mockReturnValue(new Promise<void>((resolve) => {finishRelease = resolve;}));
  jest.mocked(VideoPlayer)
    .mockImplementationOnce(() => first as unknown as VideoPlayer)
    .mockImplementationOnce(() => second as unknown as VideoPlayer)
    .mockImplementationOnce(() => third as unknown as VideoPlayer);
  async function open() {
    let ready!: () => void;
    const opened = new Promise<void>((resolve) => {ready = resolve;});
    const session = createPlaybackSession(ready, jest.fn());
    await opened;
    return session;
  }
  const oldSession = await open();
  await oldSession.stop();
  const current = await open();
  const releasing = current.stop();
  await oldSession.stop();
  const pending = open();
  for (let n = 0; n < 10; ++n) {await Promise.resolve();}
  expect(third.initialize).not.toHaveBeenCalled();
  finishRelease();
  await releasing;
  const next = await pending;
  expect(third.initialize).toHaveBeenCalledTimes(1);
  await next.stop();
});

test('carrega URL uma única vez pelo setter do SDK, preservando cabeçalhos', async () => {
  const player = {...fakePlayer(), setSrcWithCustomHeaders: jest.fn()};
  // The installed Vega SDK's setter invokes load internally.
  player.setSrcWithCustomHeaders.mockImplementation(() => player.load());
  jest.mocked(VideoPlayer).mockImplementation(() => player as unknown as VideoPlayer);
  let ready!: () => void;
  const opened = new Promise<void>((resolve) => {ready = resolve;});
  const session = createPlaybackSession(ready, jest.fn(), null);
  await opened;
  await session.load({url: 'https://example.com/clip.mp4', headers: {'X-Test': 'value'}, position: 0, speed: 1});
  await Promise.resolve();
  await Promise.resolve();
  expect(player.setSrcWithCustomHeaders).toHaveBeenCalledWith('https://example.com/clip.mp4', {'X-Test': 'value'});
  expect(player.load).toHaveBeenCalledTimes(1);
  await session.stop();
});

test('libera o player nativo mesmo quando a destruição do Shaka falha', async () => {
  const player = fakePlayer();
  const engine = {load: jest.fn(() => Promise.resolve()), stop: jest.fn(() => Promise.reject(new Error('adaptive cleanup')))};
  jest.mocked(createAdaptivePlayback).mockReturnValue(engine);
  jest.mocked(VideoPlayer).mockImplementation(() => player as unknown as VideoPlayer);
  let ready!: () => void;
  const opened = new Promise<void>((resolve) => {ready = resolve;});
  const session = createPlaybackSession(ready, jest.fn(), null);
  await opened;
  await session.load({url: 'https://example.com/stream.mpd', headers: {'X-Test': 'header'}, position: 3, speed: 1, mimeType: 'application/dash+xml'});
  expect(engine.load).toHaveBeenCalledWith('https://example.com/stream.mpd', 3, 'application/dash+xml', {'X-Test': 'header'});
  await session.stop();
  expect(engine.stop).toHaveBeenCalledTimes(1);
  expect(player.deinitialize).toHaveBeenCalledTimes(1);
  expect(Network.recordPlaybackState).toHaveBeenLastCalledWith('error', 3);
});

test('troca de fonte cancela um manifesto pendente antes de aguardar sua carga', async () => {
  const player = {...fakePlayer(), setSrcWithCustomHeaders: jest.fn()};
  let cancelLoad!: () => void;
  let started!: () => void;
  const loading = new Promise<void>((resolve) => {started = resolve;});
  const engine = {
    load: jest.fn(() => {started(); return new Promise<void>((_resolve, reject) => {cancelLoad = () => reject(new Error('cancelled'));});}),
    stop: jest.fn(() => {cancelLoad(); return Promise.resolve();}),
  };
  jest.mocked(createAdaptivePlayback).mockReturnValue(engine);
  jest.mocked(VideoPlayer).mockImplementation(() => player as unknown as VideoPlayer);
  let ready!: () => void;
  const opened = new Promise<void>((resolve) => {ready = resolve;});
  const session = createPlaybackSession(ready, jest.fn(), null);
  await opened;
  const previous = session.load({url: 'https://example.com/live.mpd', headers: {}, position: 0, speed: 1, mimeType: 'application/dash+xml'});
  await loading;
  await session.load({url: 'https://example.com/new.mp4', headers: {}, position: 0, speed: 1});
  await previous.catch(() => {});
  expect(engine.stop).toHaveBeenCalledTimes(1);
  expect(player.src).toBe('https://example.com/new.mp4');
  expect(player.setSrcWithCustomHeaders).not.toHaveBeenCalled();
  await session.stop();
});

test('registra frames e superfície sem interromper reprodução quando a métrica falha', async () => {
  jest.useFakeTimers();
  const quality = jest.fn(() => ({totalVideoFrames: 20, droppedVideoFrames: 2}));
  const player = {...fakePlayer(), getVideoPlaybackQuality: quality};
  jest.mocked(VideoPlayer).mockImplementation(() => player as unknown as VideoPlayer);
  let ready!: () => void;
  const opened = new Promise<void>((resolve) => {ready = resolve;});
  const changed = jest.fn();
  const session = createPlaybackSession(ready, changed);
  await opened;
  session.attachSurface('surface-1');
  player.listeners.get('playing')?.();
  expect(Network.recordVideoPlaybackQuality).toHaveBeenLastCalledWith(20, 2, true);
  session.detachSurface('stale-surface');
  jest.advanceTimersByTime(250);
  expect(Network.recordVideoPlaybackQuality).toHaveBeenLastCalledWith(20, 2, true);
  session.detachSurface('surface-1');
  jest.advanceTimersByTime(250);
  expect(Network.recordVideoPlaybackQuality).toHaveBeenLastCalledWith(20, 2, false);
  quality.mockImplementation(() => {throw new Error('Metric unavailable');});
  jest.advanceTimersByTime(250);
  expect(Network.recordVideoPlaybackQuality).toHaveBeenLastCalledWith(-1, -1, false);
  expect(changed).toHaveBeenLastCalledWith({state: 'playing', seconds: 1.5});
  await session.stop();
  expect(Network.recordVideoPlaybackQuality).toHaveBeenLastCalledWith(-1, -1, false);
});

test('recupera a URL na mesma posição e preserva os comandos durante a espera', async () => {
  jest.useFakeTimers();
  const player = {...fakePlayer(), setSrcWithCustomHeaders: jest.fn()};
  jest.mocked(VideoPlayer).mockImplementation(() => player as unknown as VideoPlayer);
  let opened!: () => void;
  const ready = new Promise<void>(resolve => {opened = resolve;});
  const changed = jest.fn();
  const session = createPlaybackSession(opened, changed, null);
  await ready;
  session.attachSurface('display');
  const request = {url: 'https://example.com/clip.mp4', headers: {'X-Media': 'fixture'}, position: 0, speed: 1};
  await session.load(request);
  player.currentTime = 5;
  player.listeners.get('playing')?.();
  player.error = {code: 3, message: 'gst_soup_http_src_parse_status:\nService Unavailable (503), URL: https://example.com/clip.mp4'};
  player.listeners.get('error')?.();
  player.listeners.get('error')?.();
  player.currentTime = 0;
  expect(changed).toHaveBeenLastCalledWith({state: 'loading', seconds: 5, retryAttempt: 1});
  await jest.advanceTimersByTimeAsync(1499);
  expect(player.setSrcWithCustomHeaders).toHaveBeenCalledTimes(1);
  expect(changed).toHaveBeenLastCalledWith({state: 'loading', seconds: 5, retryAttempt: 1});
  session.setPlaying(false);
  session.seek(6);
  session.setSpeed(1.25);
  session.setVolume(0.3);
  await jest.advanceTimersByTimeAsync(1);
  expect(player.setSrcWithCustomHeaders.mock.calls).toEqual(Array(2).fill([request.url, request.headers]));
  player.listeners.get('loadedmetadata')?.();
  expect(player.currentTime).toBe(6);
  expect(player).toMatchObject({playbackRate: 1.25, volume: 0.3});
  expect(player.play).toHaveBeenCalledTimes(1);
  expect(changed).toHaveBeenLastCalledWith({state: 'paused', seconds: 6});
  session.setPlaying(true);
  expect(player.play).toHaveBeenCalledTimes(2);
  await session.stop();
});

test('limita tentativas por mídia e cancela a próxima ao receber Stop ou Voltar', async () => {
  jest.useFakeTimers();
  const player = {...fakePlayer(), setSrcWithCustomHeaders: jest.fn()};
  jest.mocked(VideoPlayer).mockImplementation(() => player as unknown as VideoPlayer);
  let opened!: () => void;
  const ready = new Promise<void>(resolve => {opened = resolve;});
  const changed = jest.fn();
  const session = createPlaybackSession(opened, changed, null);
  await ready;
  const first = {url: 'https://example.com/clip.mp4', headers: {'X-Media': 'fixture'}, position: 0, speed: 1};
  await session.load(first);
  player.error.code = 2;
  for (const delay of [1500, 3000, 4500]) {
    player.listeners.get('error')?.();
    await jest.advanceTimersByTimeAsync(delay);
    player.listeners.get('playing')?.();
  }
  player.listeners.get('error')?.();
  expect(changed).toHaveBeenLastCalledWith({state: 'error', seconds: 1.5});
  expect(player.setSrcWithCustomHeaders).toHaveBeenCalledTimes(4);
  await session.load({...first, url: 'https://example.com/other.mp4'});
  player.listeners.get('error')?.();
  expect(changed).toHaveBeenLastCalledWith(expect.objectContaining({state: 'loading', retryAttempt: 1}));
  session.clearSource();
  await jest.advanceTimersByTimeAsync(9000);
  expect(player.setSrcWithCustomHeaders).toHaveBeenCalledTimes(5);
  await session.load(first);
  player.listeners.get('error')?.();
  await session.stop();
  await jest.advanceTimersByTimeAsync(9000);
  expect(player.setSrcWithCustomHeaders).toHaveBeenCalledTimes(6);
  expect(jest.getTimerCount()).toBe(0);
});

test('reabre o manifesto com os mesmos cabeçalhos após um erro de rede do Shaka', async () => {
  jest.useFakeTimers();
  const player = fakePlayer();
  const stop = jest.fn(() => Promise.resolve());
  const load = jest.fn(() => Promise.resolve());
  let onError!: (retryable: boolean) => void;
  jest.mocked(createAdaptivePlayback).mockImplementation((_player, callback) => {onError = callback; return {load, stop};});
  jest.mocked(VideoPlayer).mockImplementation(() => player as unknown as VideoPlayer);
  let opened!: () => void;
  const ready = new Promise<void>(resolve => {opened = resolve;});
  const changed = jest.fn();
  const session = createPlaybackSession(opened, changed, null);
  await ready;
  session.attachSurface('display');
  const request = {url: 'https://example.com/live.mpd', headers: {'X-Media': 'fixture'}, position: 0, speed: 1, mimeType: 'application/dash+xml'};
  await session.load(request);
  player.currentTime = 5;
  player.listeners.get('playing')?.();
  const staleError = onError;
  staleError(true);
  expect(changed).toHaveBeenLastCalledWith({state: 'loading', seconds: 5, retryAttempt: 1});
  await jest.advanceTimersByTimeAsync(1500);
  expect(stop).toHaveBeenCalledTimes(1);
  expect(load).toHaveBeenLastCalledWith(request.url, 5, request.mimeType, request.headers);
  player.listeners.get('playing')?.();
  staleError(false);
  expect(changed).toHaveBeenLastCalledWith({state: 'playing', seconds: 5});
  onError(false);
  expect(changed).toHaveBeenLastCalledWith({state: 'error', seconds: 5});
  await session.stop();
});

test('respeita a recuperação desligada sem reabrir uma URL com falha de rede', async () => {
  jest.useFakeTimers();
  const player = {...fakePlayer(), setSrcWithCustomHeaders: jest.fn()};
  jest.mocked(VideoPlayer).mockImplementation(() => player as unknown as VideoPlayer);
  jest.mocked(Network.getNetworkRecovery).mockReturnValueOnce(false);
  let opened!: () => void;
  const ready = new Promise<void>(resolve => {opened = resolve;});
  const changed = jest.fn();
  const session = createPlaybackSession(opened, changed, null);
  await ready;
  await session.load({url: 'https://example.com/clip.mp4', headers: {'X-Media': 'fixture'}, position: 0, speed: 1});
  player.error.code = 2;
  player.listeners.get('error')?.();
  await jest.advanceTimersByTimeAsync(9000);
  expect(changed).toHaveBeenLastCalledWith({state: 'error', seconds: 0});
  expect(player.setSrcWithCustomHeaders).toHaveBeenCalledTimes(1);
  await session.stop();
});

test.each([
  {status: 503, retries: 2, diagnostic: 'gst_base_src_loop (): GstSoupHTTPSrc:httpsrc-url'},
  {status: 200, retries: 1, diagnostic: 'gst_type_find_element_chain_do_typefinding (): empty stream'},
])(
  'confirma a falha HTTP antes de reabrir um MP4 quando o SDK perde a causa ($status)',
  async ({status, retries, diagnostic}) => {
    jest.useFakeTimers();
    const player = {...fakePlayer(), setSrcWithCustomHeaders: jest.fn()};
    jest.mocked(VideoPlayer).mockImplementation(() => player as unknown as VideoPlayer);
    const head = jest.spyOn(globalThis, 'fetch').mockResolvedValue({status} as Awaited<ReturnType<typeof fetch>>);
    let opened!: () => void;
    const ready = new Promise<void>(resolve => {opened = resolve;});
    const changed = jest.fn();
    const session = createPlaybackSession(opened, changed, null);
    try {
      await ready;
      const source = {url: 'https://example.com/clip.mp4', headers: {'X-Media': 'fixture'}, position: 0, speed: 1};
      await session.load(source);
      player.error = {code: 3, message: diagnostic};
      player.listeners.get('error')?.();
      player.listeners.get('error')?.();
      await jest.advanceTimersByTimeAsync(1500);
      expect(head).toHaveBeenCalledTimes(1);
      expect(head).toHaveBeenCalledWith(source.url, expect.objectContaining({method: 'HEAD', headers: source.headers}));
      expect(player.setSrcWithCustomHeaders).toHaveBeenCalledTimes(retries);
      expect(changed).toHaveBeenLastCalledWith(expect.objectContaining({state: status === 503 ? 'loading' : 'error'}));
    } finally {
      head.mockRestore();
      await session.stop();
    }
  },
);
