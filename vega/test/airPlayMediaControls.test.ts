/* eslint-disable @amazon-devices/kepler/sdl-package-version-check-imports -- Vega SDK types for the test double. */
import type {IMediaControlHandlerAsync} from '@amazon-devices/kepler-media-controls';
import type {IComponentInstance} from '@amazon-devices/react-native-kepler';
import {createAirPlayMediaControls} from '../src/airPlayMediaControls';
import Network from '../src/turbo-modules/BuzinNetwork';

const mockServer = {setHandlerForComponent: jest.fn(), updateMediaSessionStates: jest.fn()};
jest.mock('@amazon-devices/kepler-media-controls', () => ({
  MediaControlServerComponentAsync: {getOrMakeServer: () => mockServer},
  Action: {PLAY: 'play', PAUSE: 'pause', TOGGLE_PLAY_PAUSE: 'toggle', NEXT: 'next', PREVIOUS: 'previous'},
  PlaybackStatus: {PLAYING: 'PLAYING', BUFFERING: 'BUFFERING', PAUSED: 'PAUSED'},
}));
jest.mock('../src/turbo-modules/BuzinNetwork', () => ({__esModule: true, default: {
  sendAirPlayMediaCommand: jest.fn(() => true),
}}));

const component = {name: 'com.buzincast.tv.main', id: 'component', type: 0} as IComponentInstance;
afterEach(() => jest.clearAllMocks());

test('publica a sessão apenas quando há emissor e revoga os controles ao fechar', async () => {
  const controls = createAirPlayMediaControls(component);
  controls.update(undefined, 'waiting', {});
  expect(mockServer.setHandlerForComponent).not.toHaveBeenCalled();
  controls.update(2, 'playing', {title: 'Faixa de teste', artist: 'Artista', album: 'Álbum'});
  const handler: IMediaControlHandlerAsync = mockServer.setHandlerForComponent.mock.calls[0][0];
  const [state] = await handler.handleGetSessionState();
  expect(state.playbackState.playbackStatus).toBe('PLAYING');
  expect(await handler.handleGetMetadataInfo(state.mediaInfo!.id)).toMatchObject({title: 'Faixa de teste', album: 'Álbum'});
  await handler.handleTogglePlayPause();
  expect(Network.sendAirPlayMediaCommand).toHaveBeenCalledWith('playpause', 2);
  controls.clear();
  expect(mockServer.updateMediaSessionStates).toHaveBeenLastCalledWith([]);
  expect(await handler.handleGetSessionState()).toEqual([]);
  await expect(handler.handlePause(state.id)).rejects.toThrow('control unavailable');
});

test('a troca de controles no mesmo componente impede comandos e limpezas da sessão anterior', async () => {
  const first = createAirPlayMediaControls(component);
  const second = createAirPlayMediaControls(component);
  first.update(4, 'playing', {title: 'A'});
  const previous: IMediaControlHandlerAsync = mockServer.setHandlerForComponent.mock.calls[0][0];
  const [old] = await previous.handleGetSessionState();
  second.update(8, 'playing', {title: 'B'});
  const current: IMediaControlHandlerAsync = mockServer.setHandlerForComponent.mock.calls[1][0];
  expect(await previous.handleGetSessionState()).toEqual([]);
  await expect(previous.handleGetMetadataInfo(old.mediaInfo!.id)).rejects.toThrow('metadata unavailable');
  await expect(previous.handleTogglePlayPause()).rejects.toThrow('control unavailable');
  first.clear();
  expect(mockServer.updateMediaSessionStates).toHaveBeenCalledTimes(2);
  await current.handleTogglePlayPause();
  expect(Network.sendAirPlayMediaCommand).toHaveBeenCalledWith('playpause', 8);
  second.clear();
  first.update(9, 'playing', {});
  expect(mockServer.setHandlerForComponent).toHaveBeenLastCalledWith(previous, component);
  await expect(previous.handlePause(old.id)).rejects.toThrow('control unavailable');
  await previous.handleTogglePlayPause();
  expect(Network.sendAirPlayMediaCommand).toHaveBeenLastCalledWith('playpause', 9);
  first.clear();
});

test('associa os comandos ao emissor atual e recusa ações sem suporte', async () => {
  const controls = createAirPlayMediaControls(component);
  controls.update(2, 'waiting', {});
  const handler: IMediaControlHandlerAsync = mockServer.setHandlerForComponent.mock.calls[0][0];
  const [first] = await handler.handleGetSessionState();
  controls.update(3, 'playing', {});
  const [current] = await handler.handleGetSessionState();
  await expect(handler.handleNext(first.id)).rejects.toThrow('control unavailable');
  await expect(handler.handleSeek({seconds: 3, nanoseconds: 0}, current.id)).rejects.toThrow('control unsupported');
  expect(Network.sendAirPlayMediaCommand).not.toHaveBeenCalled();
  await handler.handleNext(current.id);
  await handler.handlePrevious(current.id);
  expect(jest.mocked(Network.sendAirPlayMediaCommand).mock.calls).toEqual([['nextitem', 3], ['previtem', 3]]);
  jest.mocked(Network.sendAirPlayMediaCommand).mockReturnValueOnce(false);
  await expect(handler.handlePause(current.id)).rejects.toThrow('sender unavailable');
});
