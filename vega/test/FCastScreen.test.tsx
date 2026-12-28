import React from 'react';
import {act, fireEvent, render} from '@testing-library/react-native';
import {AppState, AppStateStatus} from 'react-native';
import App from '../src/App';
import FCastScreen from '../src/FCastScreen';
import TvButton from '../src/TvButton';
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
const mockDownload = jest.fn();
type BackPhase = 'PRESSED' | 'RELEASED';
let mockBack: (event: {phase: BackPhase}) => boolean;
const mockListen = (name: string, handler: typeof mockBack) => {
  if (name === 'Back') {mockBack = handler;}
  return {remove: jest.fn()};
};
const backKey = (phase: BackPhase) => act(() => {expect(mockBack({phase})).toBe(true);});
const pressBack = () => {backKey('PRESSED'); backKey('RELEASED');};

jest.mock('@amazon-devices/react-native-w3cmedia', () => ({KeplerVideoSurfaceView: () => {
  const {useEffect} = jest.requireActual('react');
  useEffect(() => {mockSurfaceMount(); return () => mockSurfaceUnmount();}, []);
  return null;
}}));
jest.mock('@amazon-devices/react-native-kepler', () => ({
  UserInputEventName: {Left: 'Left', Right: 'Right', Select: 'Select', Up: 'Up', Down: 'Down', Back: 'Back'},
  useAddUserInputListenerCallback: () => mockListen,
  useComponentInstance: () => undefined}));
jest.mock('../src/mediaCapabilities', () => ({getMediaReport: jest.fn()}));
jest.mock('../src/playbackSession', () => ({MEDIA_SEEK_STEP_SECONDS: 10, MAX_NETWORK_RETRIES: 3}));
jest.mock('../src/fcastReceiver', () => ({createFCastReceiver: () => ({stop: jest.fn()})}));
jest.mock('../src/castV2Receiver', () => ({createCastV2Receiver: () => ({stop: jest.fn()})}));
jest.mock('../src/dlnaReceiver', () => ({createDlnaReceiver: () => ({stop: jest.fn()})}));
jest.mock('../src/airPlayMediaControls', () => ({
  createAirPlayMediaControls: () => ({update: jest.fn(), clear: jest.fn()}),
}));
jest.mock('../src/turbo-modules/BuzinNetwork', () => ({__esModule: true, default: {
  getAirPlayAudioState: jest.fn(), pollAirPlayNowPlaying: jest.fn(), sendAirPlayMediaCommand: jest.fn(() => true),
  supportsMediaSaving: jest.fn(),
  shouldRestoreAirPlayAudio: jest.fn(() => false), getAirPlayAutoStart: jest.fn(() => false),
  getAirPlayAudioBackground: jest.fn(() => false),
  getAirPlayAdvertisement: jest.fn(() => 23),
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
  expect(screen.queryByTestId('hub-stop-video')).toBeNull();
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
jest.mock('../src/DownloadButton', () => (props: {url?: string; blocked?: boolean}) => {
  mockDownload(props);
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

function renderHub(url?: string, inApp = false) {
  const {createReceiverHub} = jest.requireMock('../src/receiverHub') as {
    createReceiverHub: jest.MockedFunction<typeof import('../src/receiverHub').createReceiverHub>;
  };
  const stop = jest.fn();
  const stopVideo = jest.fn((_token: number) => true);
  const answerHubApproval = jest.fn();
  const setMusicForeground = jest.fn((_foreground: boolean) => true);
  const togglePause = jest.fn();
  const getDownloadUrl = jest.fn(() => url ?? '');
  const playbackControls = url ? {seekFromControls: jest.fn(), setSpeed: jest.fn()} : undefined;
  createReceiverHub.mockClear().mockReturnValue({
    stop, stopVideo, answerHubApproval, setMusicForeground, playbackControls, attachSurface: jest.fn(), detachSurface: jest.fn(),
    getDownloadUrl, togglePause, photoDisplayed: jest.fn(), navigatePhoto: jest.fn(), closePhoto: jest.fn(),
  });
  const onBack = jest.fn();
  const screen = render(inApp ? <App /> : <FCastScreen onBack={onBack} protocol="hub" />);
  if (inApp) {
    fireEvent.press(screen.getByRole('button', {name: 'Receber'}));
    fireEvent.press(screen.getByRole('button', {name: 'Iniciar · Buzin Cast'}));
  }
  const [events] = createReceiverHub.mock.calls[0];
  return {screen, events, createReceiverHub, stop, stopVideo, onBack, answerHubApproval, setMusicForeground,
    getDownloadUrl, togglePause, playbackControls};
}

test.each([
  [23, 'mirror', true],
  [22, 'mirror', true],
  [19, 'mirror', false],
  [18, 'mirror', false],
  [21, 'video', true],
  [17, 'video', false],
  [12, 'music', true],
  [16, 'hidden', false],
] as const)('a espera orienta apenas sobre as modalidades AirPlay anunciadas (%i)', (mask, mode, audio) => {
  jest.mocked(Network.getAirPlayAdvertisement).mockReturnValueOnce(mask);
  const {screen, events} = renderHub();
  act(() => {
    events.status({mirror: 'ready'});
    events.pin('0025');
  });
  expect(screen.getByText('Pronto para conectar')).toBeTruthy();
  expect(screen.getByText(/PIN +0025/)).toBeTruthy();
  expect(!!screen.queryByText('AirPlay')).toBe(mode !== 'hidden');
  expect(!!screen.queryByText('Conecte em três passos')).toBe(mode !== 'hidden');
  expect(!!screen.queryByText(/Espelhar a Tela/)).toBe(mode === 'mirror');
  expect(!!screen.queryByText(/Abra o link do vídeo/)).toBe(mode === 'video');
  expect(!!screen.queryByText(/Abra o app de música/)).toBe(mode === 'music');
  expect(!!screen.queryByText(/saída de áudio AirPlay/)).toBe(audio);
  expect(!!screen.queryByText('O AirPlay está oculto.')).toBe(mode === 'hidden');
  expect(!!screen.queryByText(/Em Configurações, ative vídeo/)).toBe(mode === 'hidden');
});

test('ocultar o AirPlay preserva o estado dos outros protocolos e o PIN durante a aprovação', () => {
  jest.mocked(Network.getAirPlayAdvertisement).mockReturnValueOnce(8);
  const {screen, events} = renderHub();
  act(() => {
    events.status({mirror: 'ready', fcast: 'ready', dlna: 'failed'});
    events.pin('0123');
  });
  expect(screen.getByText('FCast')).toBeTruthy();
  expect(screen.getByText(/· DLNA/)).toBeTruthy();
  expect(screen.getByText('Pronto para conectar')).toBeTruthy();
  expect(screen.getByTestId('airplay-hidden')).toBeTruthy();
  act(() => events.approval({id: 1, peer: 'sender.invalid', protocol: 'fcast'}));
  expect(screen.getByText(/PIN +0123/)).toBeTruthy();
  expect(screen.queryByTestId('airplay-hidden')).toBeNull();
  act(() => events.approval(null));
  expect(screen.getByTestId('airplay-hidden')).toBeTruthy();
  act(() => events.status({mirror: 'failed', fcast: 'ready'}));
  expect(screen.getByText('FCast')).toBeTruthy();
  expect(screen.getByText(/· AirPlay/)).toBeTruthy();
  expect(screen.queryByTestId('airplay-hidden')).toBeNull();
  expect(screen.queryByText(/PIN +0123/)).toBeNull();
});

test('a espera usa as instruções padrão quando não consegue consultar os anúncios', () => {
  jest.mocked(Network.getAirPlayAdvertisement).mockImplementationOnce(() => {throw new Error('storage');});
  const {screen, events} = renderHub();
  act(() => events.status({mirror: 'ready'}));
  expect(screen.getByText(/Espelhar a Tela/)).toBeTruthy();
  expect(screen.getByText(/saída de áudio AirPlay/)).toBeTruthy();
});

test('a sessão conjunta mantém o PIN acessível e identifica quem pediu autorização durante um vídeo', () => {
  jest.mocked(Network.supportsMediaSaving).mockReturnValueOnce(false);
  const {screen, events, createReceiverHub, stop, onBack, answerHubApproval} = renderHub();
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
  expect(screen.queryByTestId('hub-stop-video')).toBeNull();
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

test('o vídeo por URL no receptor principal usa os controles de vídeo e não entra em tela cheia sozinho', () => {
  const url = 'https://example.invalid/video.mp4';
  jest.mocked(Network.supportsMediaSaving).mockReturnValueOnce(true);
  const {screen, events, togglePause, playbackControls} = renderHub(url);
  act(() => {
    events.status({mirror: 'ready'});
    events.pin('0055');
    events.active('airplay');
    events.ready(4);
    events.change({state: 'playing', seconds: 1, duration: 20, seekRange: {start: 0, end: 20}});
  });
  expect(screen.queryByText('Retransmitir')).toBeNull();
  expect(screen.queryByText('Iniciar gravação')).toBeNull();
  expect(screen.getByText('Baixar vídeo')).toBeTruthy();
  expect(mockDownload).toHaveBeenLastCalledWith({url, blocked: false});
  expect(screen.getByText(/legenda/i)).toBeTruthy();
  fireEvent.press(screen.getByText('Pausar'));
  expect(togglePause).toHaveBeenCalledTimes(1);
  fireEvent.press(screen.getByText('Mostrar PIN'));
  expect(screen.getByText('PIN 0055')).toBeTruthy();
  fireEvent.press(screen.getByText('Tela cheia'));
  expect(screen.getByTestId('fullscreen-seek')).toBeTruthy();
  fireEvent.press(screen.getByText('+10s'));
  expect(playbackControls?.seekFromControls).toHaveBeenCalledWith(10, true);
  act(() => events.approval({protocol: 'mirror', id: 1, peer: 'sender.invalid'}));
  expect(screen.queryByTestId('fullscreen-seek')).toBeNull();
  expect(mockDownload).toHaveBeenLastCalledWith({url, blocked: true});
  act(() => {
    events.approval(null);
    events.active('mirror');
    events.ready(5);
    events.change({state: 'paused', seconds: 0});
  });
  expect(screen.queryByText('PIN 0055')).toBeNull();
  expect(screen.queryByText('Baixar vídeo')).toBeNull();
  expect(screen.queryByText(/legenda/i)).toBeNull();
  expect(screen.getByText('Iniciar gravação')).toBeTruthy();
  expect(screen.getByText('Retransmitir')).toBeTruthy();
  expect(screen.queryByTestId('hub-stop-video')).toBeNull();
});

test('o vídeo AirPlay no hub respeita as restrições de salvamento e de troca de emissor', () => {
  jest.mocked(Network.supportsMediaSaving).mockReturnValueOnce(false);
  jest.mocked(Network.getAllowNewAirPlaySender).mockReturnValueOnce(false);
  const {events, screen, getDownloadUrl} = renderHub('https://example.invalid/video.m3u8');
  act(() => {
    events.status({mirror: 'ready'});
    events.pin('0005');
    events.active('airplay');
    events.ready(7);
    events.change({state: 'paused', seconds: 5});
  });
  expect(screen.getByText('Retomar')).toBeTruthy();
  expect(screen.queryByText('Mostrar PIN')).toBeNull();
  expect(screen.queryByText('Baixar vídeo')).toBeNull();
  expect(getDownloadUrl).not.toHaveBeenCalled();
});

test.each(['airplay', 'fcast', 'dlna', 'castv2'] as const)(
  'Parar vídeo por toque libera %s e restaura o foco sem encerrar o receptor', protocol => {
    const {events, screen, stopVideo, stop, onBack} = renderHub();
    act(() => {
      events.status({mirror: 'ready'});
      events.active(protocol);
      events.ready(42);
      events.change({state: 'loading', seconds: 0});
    });
    const button = () => screen.getByTestId('hub-stop-video');
    expect(button().props.hasTVPreferredFocus).toBe(true);
    expect(button().props.accessibilityHint).toContain('mantém o receptor pronto');
    expect(screen.queryByText('Parar')).toBeNull();
    act(() => events.change({state: 'paused', seconds: 3}));
    stopVideo.mockImplementationOnce(() => {
      events.ready(null);
      events.active(null);
      events.change(null);
      return true;
    });
    fireEvent.press(screen.getByRole('button', {name: 'Parar vídeo'}));
    expect(stopVideo.mock.calls).toEqual([[42]]);
    expect(screen.getByText('Pronto para conectar')).toBeTruthy();
    expect(screen.getByRole('button', {name: 'Parar'}).props.hasTVPreferredFocus).toBe(true);
    expect(onBack).not.toHaveBeenCalled();
    expect(stop).not.toHaveBeenCalled();
  },
);

test('Voltar fecha velocidade, tela cheia e vídeo, depois sai da espera', () => {
  const {events, screen, stopVideo, stop} = renderHub('https://example.invalid/video.mp4', true);
  act(() => {
    events.status({mirror: 'ready'});
    events.active('airplay');
    events.ready(1);
    events.change({state: 'playing', duration: 32, seconds: 1, seekRange: {start: 0, end: 32}});
  });
  fireEvent.press(screen.getByText('Tela cheia'));
  fireEvent.press(screen.getByText('1×'));
  expect(screen.getByText('+0.1')).toBeTruthy();
  pressBack();
  expect(screen.queryByText('+0.1')).toBeNull();
  expect(screen.getByTestId('fullscreen-seek')).toBeTruthy();
  pressBack();
  expect(screen.getByText('Parar vídeo')).toBeTruthy();
  expect(stopVideo).not.toHaveBeenCalled();
  stopVideo.mockImplementationOnce(() => {
    events.ready(null);
    events.active(null);
    events.change(null);
    return true;
  });
  pressBack();
  expect(stopVideo.mock.calls).toEqual([[1]]);
  expect(screen.getByText('Pronto para conectar')).toBeTruthy();
  backKey('RELEASED');
  expect(stop).not.toHaveBeenCalled();
  pressBack();
  expect(stop).toHaveBeenCalledTimes(1);
  expect(screen.getByRole('button', {name: 'Iniciar · Buzin Cast'}).props.hasTVPreferredFocus).toBe(true);
});

test('toque ou Voltar atrasado não encerra o hub nem atua sobre outro vídeo', () => {
  const {events, screen, stopVideo, stop} = renderHub(undefined, true);
  act(() => {
    events.status({mirror: 'ready'});
    events.active('fcast');
    events.ready(1);
    events.change({state: 'loading', seconds: 0});
  });
  const stale = screen.UNSAFE_getAllByType(TvButton).find(item => item.props.testID === 'hub-stop-video')!.props.onPress;
  backKey('PRESSED');
  act(() => events.ready(2));
  backKey('PRESSED'); // Auto-repeat still belongs to the first video.
  backKey('RELEASED');
  act(() => stale());
  expect(stopVideo).not.toHaveBeenCalled();
  stopVideo.mockReturnValueOnce(false);
  pressBack();
  expect(stopVideo.mock.calls).toEqual([[2]]);
  expect(screen.getByText('Parar vídeo')).toBeTruthy();
  backKey('PRESSED');
  act(() => {
    events.ready(null);
    events.active(null);
    events.change(null);
  });
  backKey('RELEASED');
  expect(screen.getByText('Pronto para conectar')).toBeTruthy();
  backKey('PRESSED');
  act(() => {
    events.active('castv2');
    events.ready(3);
  });
  backKey('RELEASED');
  expect(stopVideo).toHaveBeenCalledTimes(1);
  expect(stop).not.toHaveBeenCalled();
});

test('a aprovação de uma conexão e as fotos DLNA não oferecem a parada de vídeo', () => {
  const {events, screen, stopVideo} = renderHub();
  act(() => {
    events.status({mirror: 'ready'});
    events.active('dlna');
    events.ready(1);
    events.approval({protocol: 'dlna', peer: 'sender.invalid', id: 1});
  });
  expect(screen.queryByTestId('hub-stop-video')).toBeNull();
  expect(screen.getByRole('button', {name: 'Parar'}).props.hasTVPreferredFocus).toBe(false);
  act(() => {
    events.approval(null);
    events.photo({token: 1, count: 1, index: 0});
  });
  expect(screen.queryByTestId('hub-stop-video')).toBeNull();
  expect(stopVideo).not.toHaveBeenCalled();
});

describe('Home no receptor', () => {
  let change: (state: AppStateStatus) => void;
  const remove = jest.fn();
  beforeEach(() => {
    jest.clearAllMocks();
    jest.spyOn(AppState, 'addEventListener').mockImplementation((_event, callback) => {
      change = callback;
      return {remove};
    });
    jest.mocked(Network.getAirPlayAudioState).mockReturnValue('{"musicActive":true,"phase":"playing","seconds":1}');
    jest.mocked(Network.pollAirPlayNowPlaying).mockReturnValue('');
  });
  afterEach(() => {jest.restoreAllMocks();});

  test('mantém a mesma música e o receptor ao sair e voltar várias vezes', () => {
    jest.mocked(Network.getAirPlayAudioBackground).mockReturnValueOnce(true);
    const {screen, events, createReceiverHub, setMusicForeground, stop, onBack} = renderHub();
    act(() => {
      events.status({mirror: 'ready'});
      events.active('mirror');
      events.music(1);
    });
    act(() => {
      change('active');
      change('inactive');
      change('background');
      change('background');
      change('active');
      change('active');
      change('background');
      change('active');
    });
    expect(setMusicForeground.mock.calls).toEqual([[false], [true], [false], [true]]);
    expect(Network.getAirPlayAudioBackground).toHaveBeenCalledTimes(1);
    expect(createReceiverHub).toHaveBeenCalledTimes(1);
    expect(screen.queryByText('Pronto para conectar')).toBeNull();
    act(() => events.music(null));
    expect(screen.getByText('Pronto para conectar')).toBeTruthy();
    expect(onBack).not.toHaveBeenCalled();
    expect(stop).not.toHaveBeenCalled();
    screen.unmount();
    expect(remove).toHaveBeenCalledTimes(1);
    expect(stop).toHaveBeenCalledTimes(1);
  });

  test('encerra imediatamente uma única vez quando a música acaba em segundo plano', () => {
    jest.mocked(Network.getAirPlayAudioBackground).mockReturnValueOnce(true);
    const {screen, events, setMusicForeground, stop, onBack} = renderHub();
    act(() => events.music(1));
    act(() => change('background'));
    expect(stop).not.toHaveBeenCalled();
    act(() => {
      events.music(null);
      events.music(null);
      change('active');
    });
    expect(onBack).toHaveBeenCalledTimes(1);
    expect(stop).toHaveBeenCalledTimes(1);
    expect(setMusicForeground.mock.calls).toEqual([[false]]);
    screen.unmount();
    expect(stop).toHaveBeenCalledTimes(1);
  });

  test.each(['desativada', 'indisponível'])('fecha a música se a opção estiver %s', option => {
    if (option === 'indisponível') {
      jest.mocked(Network.getAirPlayAudioBackground).mockImplementationOnce(() => {throw new Error('unavailable');});
    }
    const {events, setMusicForeground, stop, onBack} = renderHub();
    act(() => {
      events.music(1);
      change('inactive');
      change('background');
      change('active');
    });
    expect(setMusicForeground).not.toHaveBeenCalled();
    expect(onBack).toHaveBeenCalledTimes(1);
    expect(stop).toHaveBeenCalledTimes(1);
  });

  test.each(['aguardando', 'com vídeo', 'com URL'])('sai quando o receptor está %s e não há música', mode => {
    jest.mocked(Network.getAirPlayAudioBackground).mockReturnValueOnce(true);
    const {events, setMusicForeground, onBack, stop} = renderHub();
    setMusicForeground.mockReturnValue(false);
    act(() => {
      if (mode !== 'aguardando') {
        events.active(mode === 'com URL' ? 'airplay' : 'mirror');
        events.ready(1);
        events.change({state: 'playing', seconds: 1});
      }
      change('background');
      change('active');
    });
    expect(setMusicForeground.mock.calls).toEqual([[false]]);
    expect(onBack).toHaveBeenCalledTimes(1);
    expect(stop).toHaveBeenCalledTimes(1);
  });

  test.each(['erro ao sair', 'erro ao voltar', 'recusa ao voltar'])('fecha uma única vez em caso de %s', failure => {
    jest.mocked(Network.getAirPlayAudioBackground).mockReturnValueOnce(true);
    const {events, setMusicForeground, onBack, stop} = renderHub();
    setMusicForeground.mockImplementation(foreground => {
      if (!foreground && failure !== 'erro ao sair') {return true;}
      if (failure === 'recusa ao voltar') {return false;}
      throw new Error('unavailable');
    });
    act(() => {
      events.music(1);
      change('background');
      change('active');
      change('background');
    });
    expect(setMusicForeground.mock.calls).toEqual(failure === 'erro ao sair' ? [[false]] : [[false], [true]]);
    expect(onBack).toHaveBeenCalledTimes(1);
    expect(stop).toHaveBeenCalledTimes(1);
  });

  test.each(['mirror', 'airplay', 'relay', 'dlna', 'castv2', 'fcast'] as const)('o atalho %s sai sem consultar a opção de música', protocol => {
    const onBack = jest.fn();
    render(<FCastScreen onBack={onBack} protocol={protocol} />);
    act(() => {
      change('inactive');
      change('background');
    });
    expect(Network.getAirPlayAudioBackground).not.toHaveBeenCalled();
    expect(onBack).toHaveBeenCalledTimes(1);
  });
});
