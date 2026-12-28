import React from 'react';
import {act, fireEvent, render, within} from '@testing-library/react-native';
import App from '../src/App';

type KeyPhase = 'PRESSED' | 'RELEASED';
const mockInputHandlers = new Map<string, (event: {phase: KeyPhase}) => boolean>();
const mockAddInputListener = (key: string, handler: (event: {phase: KeyPhase}) => boolean) => {
  mockInputHandlers.set(key, handler);
  return {remove: () => mockInputHandlers.delete(key)};
};
const remoteKey = (name: string, phase: KeyPhase, handled = true) => {
  act(() => expect(mockInputHandlers.get(name)?.({phase})).toBe(handled));
};
jest.mock('@amazon-devices/react-native-kepler', () => ({
  UserInputEventName: {Left: 'LEFT', Right: 'RIGHT', Select: 'SELECT', Back: 'BACK'},
  useAddUserInputListenerCallback: () => mockAddInputListener,
}));

jest.mock('../src/PlaybackScreen', () => () => null);
jest.mock('../src/FCastScreen', () => ({protocol = 'fcast'}: {protocol?: string}) => {
  const {Text} = jest.requireActual('react-native');
  return <Text>{protocol}</Text>;
});
jest.mock('../src/AirPlayAudioScreen', () => () => {
  const {Text} = jest.requireActual('react-native');
  return <Text>audio</Text>;
});

jest.mock('../src/mediaCapabilities', () => ({
  getMediaReport: jest.fn(
    () => '{"h264Decoders":2,"hevcDecoders":0,"aacDecoders":1}',
  ),
}));
import {getMediaReport} from '../src/mediaCapabilities';

jest.mock('../src/turbo-modules/BuzinNetwork', () => ({
  __esModule: true,
  default: {
    supportsMediaSaving: jest.fn(() => true),
    getAirPlayAutoStart: jest.fn(() => false),
    getReceiverProtocols: jest.fn(() => 0),
    shouldRestoreAirPlayAudio: jest.fn(() => false),
    getVegaOsVersion: jest.fn(() => '1.1'),
    getAppearanceTheme: jest.fn(() => 'dark'),
    setAppearanceTheme: jest.fn(),
    getMirrorVideoOverride: jest.fn(() => '{"width":0,"height":0,"fps":0}'),
    setMirrorVideoOverride: jest.fn(),
    getVideoMargin: jest.fn(() => 2),
    setVideoMargin: jest.fn(),
    recordMediaCapabilities: jest.fn(),
    getReport: jest.fn(
      () =>
        '{"tcpLoopback":true,"udpLoopback":true,"wildcardBind":true,"multicastMembership":true,"rtspParser":true,"malformedRtspRejected":true,"aesCtrVector":true}',
    ),
  },
}));
import {I18nManager} from 'react-native';
// eslint-disable-next-line @amazon-devices/kepler/sdl-package-version-check-imports -- Type only for the locale test double.
import type {I18nManagerStatic} from '@amazon-devices/react-native-kepler';
import Network from '../src/turbo-modules/BuzinNetwork';

test('troca o idioma do menu sem perder a seleção atual', () => {
  const manager = I18nManager as typeof I18nManager & Partial<I18nManagerStatic>;
  const original = {
    getAppLocale: manager.getAppLocale,
    SettingEventName: manager.SettingEventName,
    addEventListener: manager.addEventListener,
  };
  let currentLocale = 'pt-BR';
  let update = () => {};
  const remove = jest.fn();
  Object.assign(manager, {
    getAppLocale: () => currentLocale,
    SettingEventName: {Locale: 'locale'},
    addEventListener: (_event: string, callback: () => void) => {update = callback; return {remove};},
  });
  try {
    const screen = render(<App />);
    fireEvent.press(screen.getByRole('button', {name: 'Mídia'}));
    currentLocale = 'de-AT';
    act(() => update());
    expect(screen.getByRole('button', {name: 'Medien'}).props.accessibilityState.selected).toBe(true);
    expect(screen.getByRole('button', {name: 'Empfangen'})).toBeTruthy();
    fireEvent.press(screen.getByRole('button', {name: 'Empfangen'}));
    expect(screen.getByText('Übertragung empfangen')).toBeTruthy();
    expect(screen.getByRole('button', {name: 'AirPlay-Audio'})).toBeTruthy();
    screen.unmount();
    expect(remove).toHaveBeenCalledTimes(1);
  } finally {
    Object.assign(manager, original);
  }
});

test('mantém a amostra local e oculta as bibliotecas na edição regional', () => {
  jest.mocked(Network.supportsMediaSaving).mockReturnValueOnce(false);
  const screen = render(<App />);
  fireEvent.press(screen.getByRole('button', {name: 'Mídia'}));
  expect(screen.getByRole('button', {name: 'Testar reprodução'})).toBeTruthy();
  expect(screen.queryByRole('button', {name: 'Biblioteca de gravações'})).toBeNull();
  expect(screen.queryByRole('button', {name: 'Biblioteca de downloads'})).toBeNull();
});

test('abre no menu principal com Receber como ação preferida', () => {
  const screen = render(<App />);
  expect(screen.getByLabelText('Buzin Cast')).toBeTruthy();
  expect(screen.getByRole('button', {name: 'Receber'}).props.hasTVPreferredFocus).toBe(true);
});

test('usa a marca interna simples e a assinatura registrada adequada à aparência', () => {
  const screen = render(<App />);
  expect(screen.getByLabelText('Buzin Cast')).toBeTruthy();
  fireEvent.press(screen.getByRole('button', {name: 'Sobre'}));
  expect(screen.getByLabelText('Buzin Solutions®').props.source)
    .toEqual(require('../src/assets/buzin_solutions_logo_registered.png'));
  screen.unmount();
  jest.mocked(Network.getAppearanceTheme).mockReturnValueOnce('light');
  const light = render(<App />);
  fireEvent.press(light.getByRole('button', {name: 'Sobre'}));
  expect(light.getByLabelText('Buzin Solutions®').props.source)
    .toEqual(require('../src/assets/buzin_solutions_logo_light_registered.png'));
});

test('restaura a tela de áudio em uma nova abertura e mantém sua seleção ao voltar', () => {
  const restore = jest.mocked(Network.shouldRestoreAirPlayAudio);
  const autoStart = jest.mocked(Network.getAirPlayAutoStart);
  restore.mockReturnValueOnce(true);
  autoStart.mockReturnValueOnce(true);
  const restored = render(<App />);
  expect(restored.getByText('audio')).toBeTruthy();
  remoteKey('BACK', 'RELEASED');
  expect(restored.getByRole('button', {name: 'Áudio AirPlay'}).props.hasTVPreferredFocus).toBe(true);
  restored.unmount();
  expect(render(<App />).getByText('hub')).toBeTruthy();
});

test('usa a preferência independente de espelhamento se o estado de retorno estiver inválido', () => {
  jest.mocked(Network.shouldRestoreAirPlayAudio).mockImplementationOnce(() => {throw new Error('invalid restore state');});
  jest.mocked(Network.getAirPlayAutoStart).mockReturnValueOnce(true);
  expect(render(<App />).getByText('hub')).toBeTruthy();
});

test('inicia o AirPlay quando habilitado e permite encerrar o receptor com Voltar', () => {
  jest.mocked(Network.getAirPlayAutoStart).mockReturnValueOnce(true);
  const screen = render(<App />);
  expect(screen.getByText('hub')).toBeTruthy();
  remoteKey('BACK', 'RELEASED');
  expect(screen.queryByText('hub')).toBeNull();
  expect(screen.getByRole('button', {name: 'Iniciar · Buzin Cast'}).props.hasTVPreferredFocus).toBe(true);
  remoteKey('BACK', 'RELEASED');
  expect(screen.getByRole('button', {name: 'Receber'})).toBeTruthy();
});

test('abre o menu quando não consegue ler a preferência de início', () => {
  jest.mocked(Network.getAirPlayAutoStart).mockImplementationOnce(() => {throw new Error('invalid preference');});
  expect(render(<App />).getByRole('button', {name: 'Receber'})).toBeTruthy();
});

test('separa o diagnóstico de rede e permite voltar ao menu', () => {
  const screen = render(<App />);
  fireEvent.press(screen.getByRole('button', {name: 'Diagnóstico'}));
  expect(screen.getByText('Diagnóstico de rede')).toBeTruthy();
  expect(screen.queryByRole('button', {name: 'Espelhamento AirPlay'})).toBeNull();
  fireEvent.press(screen.getByRole('button', {name: 'Voltar'}));
  fireEvent.press(screen.getByRole('button', {name: 'Sobre'}));
  expect(screen.getByText(/Buzin Cast 0\.6\.0 • Vega OS 1\.1 •/)).toBeTruthy();
});

test('salva limites manuais de espelhamento e restaura o foco em Configurações', () => {
  const screen = render(<App />);
  fireEvent.press(screen.getByRole('button', {name: 'Configurações'}));
  fireEvent.press(screen.getByRole('button', {name: 'Resolução e FPS'}));
  fireEvent.press(screen.getByRole('radio', {name: '3840 × 2160'}));
  expect(within(screen.getByRole('radio', {name: '3840 × 2160'})).getByTestId('radio-selected-dot')).toBeTruthy();
  fireEvent(screen.getByRole('radio', {name: '1920 × 1080'}), 'focus');
  expect(within(screen.getByRole('radio', {name: '1920 × 1080'})).queryByTestId('radio-selected-dot')).toBeNull();
  fireEvent.press(screen.getByRole('radio', {name: '60 fps'}));
  fireEvent.press(screen.getByRole('button', {name: 'Salvar'}));
  expect(Network.setMirrorVideoOverride).toHaveBeenLastCalledWith(3840, 2160, 60);
  remoteKey('BACK', 'RELEASED');
  expect(screen.getByRole('button', {name: 'Resolução e FPS'}).props.hasTVPreferredFocus).toBe(true);
});

test('edita dimensões e FPS pelo teclado e descarta o valor em edição ao voltar', () => {
  const screen = render(<App />);
  const press = (name: string | RegExp) => fireEvent.press(screen.getByRole('button', {name}));
  const number = (value: string) => Array.from(value).forEach(press);
  press('Configurações');
  press('Resolução e FPS');
  fireEvent.press(screen.getByRole('radio', {name: 'Personalizado'}));
  press(/^Largura,/);
  number('960');
  press('OK');
  expect(screen.getByRole('button', {name: 'Largura, 960'}).props.hasTVPreferredFocus).toBe(true);
  press(/^Altura,/);
  number('540');
  press('OK');
  press(/^Taxa máxima de quadros,/);
  number('24');
  press('OK');
  press(/^Taxa máxima de quadros,/);
  press('Limpar');
  number('9');
  remoteKey('BACK', 'RELEASED');
  press('Salvar');
  expect(Network.setMirrorVideoOverride).toHaveBeenLastCalledWith(960, 540, 24);
});

test('Voltar fecha a página interna e permite sair a partir do início', () => {
  const screen = render(<App />);
  remoteKey('BACK', 'RELEASED', false);
  fireEvent.press(screen.getByRole('button', {name: 'Sobre'}));
  remoteKey('BACK', 'PRESSED');
  expect(screen.getByText(/Vega OS 1\.1/)).toBeTruthy();
  remoteKey('BACK', 'RELEASED');
  expect(screen.getByRole('button', {name: 'Receber'})).toBeTruthy();
  screen.unmount();
  expect(mockInputHandlers.size).toBe(0);
});

test('abre os receptores pelo menu principal e restaura a opção usada ao voltar', () => {
  const screen = render(<App />);
  const option = (name: string) => screen.getByRole('button', {name});
  fireEvent.press(option('Receber'));
  expect(option('Iniciar · Buzin Cast').props.hasTVPreferredFocus).toBe(true);
  for (const [name, protocol] of [
    ['Iniciar · Buzin Cast', 'hub'],
    ['Espelhamento AirPlay', 'mirror'],
    ['Áudio AirPlay', 'audio'],
    ['AirPlay por URL', 'airplay'],
    ['DLNA', 'dlna'],
    ['FCast', 'fcast'],
    ['Cast V2', 'castv2'],
    ['Retransmissão Buzin', 'relay'],
  ]) {
    fireEvent.press(option(name));
    expect(screen.getByText(protocol)).toBeTruthy();
    remoteKey('BACK', 'RELEASED');
    expect(option(name).props.hasTVPreferredFocus).toBe(true);
    expect(option(name).props.accessibilityState.selected).toBe(true);
  }
  remoteKey('BACK', 'RELEASED');
  expect(option('Receber').props.hasTVPreferredFocus).toBe(true);
});

test('calibra com controle e toque, descarta com Voltar e salva ao soltar OK', () => {
  const screen = render(<App />);
  const press = (name: string) => fireEvent.press(screen.getByRole('button', {name}));
  press('Configurações');
  press('Calibrar bordas');
  remoteKey('RIGHT', 'PRESSED');
  remoteKey('RIGHT', 'RELEASED');
  expect(screen.getByText('Margem de 3% em cada borda')).toBeTruthy();
  press('Aumentar');
  remoteKey('BACK', 'PRESSED');
  expect(screen.getByText('Margem de 4% em cada borda')).toBeTruthy();
  remoteKey('BACK', 'RELEASED');
  expect(Network.setVideoMargin).not.toHaveBeenCalled();
  expect([...mockInputHandlers.keys()]).toEqual(['BACK']);
  expect(screen.getByRole('button', {name: 'Calibrar bordas'}).props.hasTVPreferredFocus).toBe(true);
  press('Calibrar bordas');
  expect(screen.getByText('Margem de 2% em cada borda')).toBeTruthy();
  remoteKey('LEFT', 'PRESSED');
  remoteKey('LEFT', 'RELEASED');
  remoteKey('SELECT', 'RELEASED');
  remoteKey('SELECT', 'PRESSED');
  expect(Network.setVideoMargin).not.toHaveBeenCalled();
  jest.mocked(Network.setVideoMargin).mockImplementationOnce(() => {throw new Error('disk full');});
  remoteKey('SELECT', 'RELEASED');
  expect(screen.getByRole('alert')).toBeTruthy();
  press('Salvar margem');
  expect(Network.setVideoMargin).toHaveBeenLastCalledWith(1);
  expect(screen.getByRole('button', {name: 'Calibrar bordas'}).props.hasTVPreferredFocus).toBe(true);
  expect([...mockInputHandlers.keys()]).toEqual(['BACK']);
  remoteKey('BACK', 'RELEASED');
  expect(screen.getByRole('button', {name: 'Configurações'}).props.hasTVPreferredFocus).toBe(true);
});

test('exibe o resultado do módulo e informa uma falha nativa ao usuário', () => {
  const screen = render(<App />);
  fireEvent.press(screen.getByRole('button', {name: 'Diagnóstico'}));
  fireEvent.press(screen.getByRole('button', {name: 'Testar rede local'}));
  expect(screen.getByText(/TCP local: OK/)).toBeTruthy();
  jest.mocked(Network.getReport).mockImplementationOnce(() => {
    throw new Error('socket failure');
  });
  fireEvent.press(screen.getByRole('button', {name: 'Testar rede local'}));
  expect(
    screen.getByText('Falha no diagnóstico nativo. Tente novamente.'),
  ).toBeTruthy();
});

test('consulta capacidades reais pelo adaptador e informa falhas sem inventar suporte', () => {
  const screen = render(<App />);
  fireEvent.press(screen.getByRole('button', {name: 'Mídia'}));
  expect(getMediaReport).toHaveBeenCalled();
  expect(screen.getByText(/H.264: 2 resultado/)).toBeTruthy();
  expect(screen.getByText(/HEVC: 0 resultado/)).toBeTruthy();
  fireEvent.press(screen.getByRole('button', {name: 'Voltar'}));
  jest
    .mocked(getMediaReport)
    .mockImplementationOnce(() => '{"h264Decoders":-1}');
  fireEvent.press(screen.getByRole('button', {name: 'Mídia'}));
  expect(
    screen.getByText('Não foi possível consultar os codecs neste dispositivo.'),
  ).toBeTruthy();
});

test('mantém a seleção da página quando o foco sai do menu e ao voltar ao início', () => {
  const screen = render(<App />);
  const menu = (name: string) => screen.getByRole('button', {name});
  fireEvent.press(menu('Mídia'));
  expect(menu('Mídia').props.accessibilityState.selected).toBe(true);
  expect(menu('Receber').props.accessibilityState.selected).toBe(false);
  fireEvent(menu('Mídia'), 'blur');
  fireEvent(menu('Testar reprodução'), 'focus');
  expect(menu('Mídia').props.accessibilityState.selected).toBe(true);
  fireEvent.press(menu('Sobre'));
  expect(menu('Sobre').props.accessibilityState.selected).toBe(true);
  expect(menu('Mídia').props.accessibilityState.selected).toBe(false);
  fireEvent.press(menu('Voltar'));
  expect(menu('Sobre').props.hasTVPreferredFocus).toBe(true);
  expect(menu('Mídia').props.hasTVPreferredFocus).toBe(false);
});
