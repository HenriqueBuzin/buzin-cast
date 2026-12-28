import React from 'react';
import {act, fireEvent, render} from '@testing-library/react-native';
import FCastScreen from '../src/FCastScreen';
import Network from '../src/turbo-modules/BuzinNetwork';
import type {PlaybackSnapshot} from '../src/playbackSession';
import type {ConnectionApprovalRequest} from '../src/connectionApproval';

const mockSurfaceMount = jest.fn();
const mockSurfaceUnmount = jest.fn();
let mockSendToken: (token: number | null) => void;
let mockSendPlayback: (snapshot: PlaybackSnapshot | null) => void;
let mockSendPin: (pin: string) => void;
let mockApproval: (request: ConnectionApprovalRequest | null) => void;
const mockSeek = jest.fn();

jest.mock('@amazon-devices/react-native-w3cmedia', () => ({KeplerVideoSurfaceView: () => {
  const {useEffect} = jest.requireActual('react');
  useEffect(() => {mockSurfaceMount(); return () => mockSurfaceUnmount();}, []);
  return null;
}}));
jest.mock('@amazon-devices/react-native-kepler', () => ({
  UserInputEventName: {Left: 'Left', Right: 'Right', Select: 'Select', Up: 'Up', Down: 'Down'},
  useAddUserInputListenerCallback: () => () => ({remove: jest.fn()}),
  useComponentInstance: () => undefined}));
jest.mock('../src/playbackSession', () => ({MEDIA_SEEK_STEP_SECONDS: 10, MAX_NETWORK_RETRIES: 3}));
jest.mock('../src/airPlayMediaControls', () => ({
  createAirPlayMediaControls: () => ({update: jest.fn(), clear: jest.fn()}),
}));
jest.mock('../src/turbo-modules/BuzinNetwork', () => ({__esModule: true, default: {
  getAirPlayAudioState: jest.fn(), pollAirPlayNowPlaying: jest.fn(), sendAirPlayMediaCommand: jest.fn(() => true),
  supportsMediaSaving: jest.fn(),
  getAirPlayAutoFullscreen: jest.fn(() => true),
  getAllowNewAirPlaySender: jest.fn(() => true),
}}));
jest.mock('../src/airplayReceiver', () => ({
  createAirPlayReceiver: (token: typeof mockSendToken, state: typeof mockSendPlayback, _error: unknown,
    listening: (port: number) => void, mode: string, pin: typeof mockSendPin, approval: typeof mockApproval) => {
    mockSendToken = token;
    mockSendPlayback = state;
    mockSendPin = pin;
    mockApproval = approval;
    listening(7000);
    return {stop: jest.fn(), playbackControls: mode === 'url' ? {seekFromControls: mockSeek} : undefined};
  },
}));
jest.mock('../src/RecordingButton', () => () => {
  const {Text} = jest.requireActual('react-native');
  return <Text>Iniciar gravação</Text>;
});

test('a URL mantém a superfície, cede a tela à aprovação e não expande o vídeo seguinte', () => {
  mockSurfaceMount.mockClear();
  mockSurfaceUnmount.mockClear();
  const exitFullscreenRef = {current: null as (() => void) | null};
  const screen = render(<FCastScreen onBack={jest.fn()} protocol="airplay" exitFullscreenRef={exitFullscreenRef} />);
  act(() => {
    mockSendToken(1);
    mockSendPlayback({state: 'paused', seconds: 3, duration: 32, seekRange: {start: 0, end: 32}});
  });
  fireEvent.press(screen.getByText('Tela cheia'));
  fireEvent.press(screen.getByText('+10s'));
  expect(mockSeek).toHaveBeenCalledWith(10, true);
  act(() => mockApproval({id: 1, peer: 'sender.invalid'}));
  expect(exitFullscreenRef.current).toBeNull();
  expect(screen.getByText(/sender\.invalid/)).toBeTruthy();
  expect(screen.queryByText('Tela cheia')).toBeNull();
  act(() => mockApproval(null));
  fireEvent.press(screen.getByText('Tela cheia'));
  expect(mockSurfaceMount).toHaveBeenCalledTimes(1);
  expect(mockSurfaceUnmount).not.toHaveBeenCalled();
  act(() => mockSendToken(2));
  expect(exitFullscreenRef.current).toBeNull();
  expect(screen.getByText('Tela cheia')).toBeTruthy();
});

test('Voltar restaura a prévia sem recriar a superfície nem repetir a entrada automática', () => {
  mockSurfaceMount.mockClear();
  mockSurfaceUnmount.mockClear();
  const exitFullscreenRef = {current: null as (() => void) | null};
  const onBack = jest.fn();
  const screen = render(<FCastScreen onBack={onBack} protocol="mirror" exitFullscreenRef={exitFullscreenRef} />);
  act(() => {
    mockSendToken(1);
    mockSendPlayback({state: 'loading', seconds: 0});
  });
  expect(screen.queryByRole('button', {name: 'Sair da tela cheia'})).toBeNull();
  act(() => mockSendPlayback({state: 'playing', seconds: 0.5}));
  expect(screen.getByRole('button', {name: 'Sair da tela cheia'})).toBeTruthy();
  expect(screen.queryByTestId('fullscreen-seek')).toBeNull();
  expect(exitFullscreenRef.current).not.toBeNull();
  act(() => exitFullscreenRef.current?.());
  expect(onBack).not.toHaveBeenCalled();
  act(() => mockSendPlayback({state: 'playing', seconds: 1}));
  expect(screen.queryByRole('button', {name: 'Sair da tela cheia'})).toBeNull();
  fireEvent.press(screen.getByRole('button', {name: 'Tela cheia'}));
  expect(screen.getByRole('button', {name: 'Sair da tela cheia'})).toBeTruthy();
  expect(mockSurfaceMount).toHaveBeenCalledTimes(1);
  expect(mockSurfaceUnmount).not.toHaveBeenCalled();
  act(() => {
    mockSendToken(null);
    mockSendPlayback(null);
  });
  expect(exitFullscreenRef.current).toBeNull();
  act(() => {
    mockSendToken(2);
    mockSendPlayback({state: 'playing', seconds: 0.5});
  });
  expect(screen.getByRole('button', {name: 'Sair da tela cheia'})).toBeTruthy();
});

test('espelhamento mantém a prévia quando a entrada automática está desligada', () => {
  jest.mocked(Network.getAirPlayAutoFullscreen).mockReturnValueOnce(false);
  const screen = render(<FCastScreen onBack={jest.fn()} protocol="mirror" />);
  act(() => {
    mockSendToken(1);
    mockSendPin('0123');
    mockSendPlayback({state: 'playing', seconds: 1});
  });
  expect(screen.queryByRole('button', {name: 'Sair da tela cheia'})).toBeNull();
  expect(screen.getByRole('button', {name: 'Tela cheia'})).toBeTruthy();
  expect(screen.queryByText('PIN 0123')).toBeNull();
  fireEvent.press(screen.getByRole('button', {name: 'Mostrar PIN'}));
  expect(screen.getByText('PIN 0123')).toBeTruthy();
  act(() => {
    mockSendToken(2);
    mockSendPlayback({state: 'playing', seconds: 0.5});
  });
  expect(screen.queryByText('PIN 0123')).toBeNull();
});
jest.mock('../src/DownloadButton', () => () => {
  const {Text} = jest.requireActual('react-native');
  return <Text>Baixar vídeo</Text>;
});
jest.mock('../src/RelaySenderControls', () => () => {
  const {Text} = jest.requireActual('react-native');
  return <Text>Retransmitir</Text>;
});

test.each([
  ['airplay', 'Baixar vídeo'],
  ['mirror', 'Iniciar gravação'],
] as const)('o receptor %s só exibe a ação de salvamento da edição geral', (protocol, action) => {
  jest.mocked(Network.supportsMediaSaving).mockReturnValueOnce(false).mockReturnValueOnce(true);
  const edition = render(<FCastScreen onBack={jest.fn()} protocol={protocol} />);
  expect(edition.getByText(/Aguardando mídia na porta TCP 7000/)).toBeTruthy();
  expect(edition.queryByText(action)).toBeNull();
  if (protocol === 'mirror') {
    expect(edition.getByText('Retransmitir')).toBeTruthy();
  }
  edition.unmount();
  const general = render(<FCastScreen onBack={jest.fn()} protocol={protocol} />);
  expect(general.getByText(action)).toBeTruthy();
});

jest.mock('../src/receiverHub', () => ({
  ...jest.requireActual('../src/receiverHub'),
  createReceiverHub: jest.fn(),
}));

test('a sessão conjunta mantém o PIN acessível e identifica quem pediu autorização durante um vídeo', () => {
  const {createReceiverHub} = jest.requireMock('../src/receiverHub') as {
    createReceiverHub: jest.MockedFunction<typeof import('../src/receiverHub').createReceiverHub>;
  };
  const stop = jest.fn();
  const answerHubApproval = jest.fn();
  createReceiverHub.mockReturnValue({
    stop, answerHubApproval, playbackControls: undefined, attachSurface: jest.fn(), detachSurface: jest.fn(),
    togglePause: jest.fn(), photoDisplayed: jest.fn(), navigatePhoto: jest.fn(), closePhoto: jest.fn(),
  });
  const onBack = jest.fn();
  jest.mocked(Network.supportsMediaSaving).mockReturnValueOnce(false);
  const screen = render(<FCastScreen onBack={onBack} protocol="hub" />);
  const [events] = createReceiverHub.mock.calls[0];
  act(() => {
    events.status({mirror: 'ready', fcast: 'ready', dlna: 'failed'});
    events.pin('0025');
  });
  expect(screen.getByText('Pronto para conectar')).toBeTruthy();
  expect(screen.getByText('AirPlay  ·  FCast')).toBeTruthy();
  expect(screen.getByText(/· DLNA/)).toBeTruthy();
  expect(screen.queryByText('Iniciar gravação')).toBeNull();
  act(() => {
    events.active('fcast');
    events.ready(1);
    events.change({state: 'playing', seconds: 1});
  });
  expect(screen.queryByText(/0025/)).toBeNull();
  fireEvent.press(screen.getByRole('button', {name: 'Mostrar PIN'}));
  expect(screen.getByText('PIN 0025')).toBeTruthy();
  const request = {id: 1, peer: 'sender.invalid', protocol: 'castv2'} as const;
  act(() => events.approval(request));
  expect(screen.getByText(/Cast V2.*sender\.invalid|sender\.invalid.*Cast V2/)).toBeTruthy();
  expect(screen.queryByText(/0025/)).toBeNull();
  fireEvent.press(screen.getByRole('button', {name: 'Permitir'}));
  expect(answerHubApproval).toHaveBeenCalledWith(request, true);
  act(() => {
    events.approval(null);
    events.ready(null);
    events.active(null);
    events.change(null);
  });
  jest.mocked(Network.getAirPlayAudioState).mockReturnValue(JSON.stringify({
    musicActive: true, phase: 'playing', seconds: 1, remoteReady: true, remoteSession: 23,
  }));
  jest.mocked(Network.pollAirPlayNowPlaying).mockReturnValueOnce('{"progress":[44100,88200]}');
  act(() => {
    events.active('mirror');
    events.music(2);
  });
  expect(screen.getByText('0:01 / 0:02')).toBeTruthy();
  expect(screen.queryByText('Retransmitir')).toBeNull();
  expect(screen.queryByText('Iniciar gravação')).toBeNull();
  fireEvent.press(screen.getByRole('button', {name: 'Próxima'}));
  expect(Network.sendAirPlayMediaCommand).toHaveBeenCalledWith('nextitem', 23);
  act(() => events.approval(request));
  expect(screen.queryByRole('button', {name: 'Próxima'})).toBeNull();
  act(() => {
    events.approval(null);
    events.music(null);
    events.active(null);
  });
  expect(screen.getByText('Pronto para conectar')).toBeTruthy();
  expect(screen.queryByText('0:01 / 0:02')).toBeNull();
  expect(createReceiverHub).toHaveBeenCalledTimes(1);
  fireEvent.press(screen.getByRole('button', {name: 'Parar'}));
  expect(onBack).toHaveBeenCalledTimes(1);
  screen.unmount();
  expect(stop).toHaveBeenCalledTimes(1);
});
