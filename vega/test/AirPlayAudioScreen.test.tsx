import React from 'react';
import {act, fireEvent, render} from '@testing-library/react-native';
import {AppState, AppStateStatus} from 'react-native';
import {encode} from 'base-64';
import AirPlayAudioScreen from '../src/AirPlayAudioScreen';
import AirPlayAudioPanel from '../src/AirPlayAudioPanel';
import {followNowPlaying} from '../src/airPlayNowPlaying';
import Network from '../src/turbo-modules/BuzinNetwork';
jest.mock('@amazon-devices/react-native-kepler', () => ({
  TVFocusGuideView: jest.requireActual('react-native').View,
  useComponentInstance: () => undefined,
  UserInputEventName: {Left: 'Left', Right: 'Right'},
  useAddUserInputListenerCallback: () => () => ({remove: jest.fn()}),
}));
jest.mock('../src/airPlayMediaControls', () => ({
  createAirPlayMediaControls: () => ({update: jest.fn(), clear: jest.fn()}),
}));
jest.mock('../src/turbo-modules/BuzinNetwork', () => ({__esModule: true, default: {
  startAirPlayAudio: jest.fn(() => 7001), stopAirPlayAudio: jest.fn(),
  getAirPlayAudioBackground: jest.fn(() => false), setAirPlayAudioForeground: jest.fn(),
  getAirPlayAudioState: jest.fn(() => '{"phase":"waiting","seconds":0}'),
  sendAirPlayAudioCommand: jest.fn(() => true),
  sendAirPlayMediaCommand: jest.fn(() => true),
  setAirPlayPlaybackGain: jest.fn(), setAirPlaySenderVolume: jest.fn(() => true),
  pollAirPlayNowPlaying: jest.fn(() => ''),
  pollAirPlayApproval: jest.fn(() => ''), answerAirPlayApproval: jest.fn(),
}}));
beforeEach(() => jest.useFakeTimers());
beforeEach(() => jest.spyOn(AppState, 'addEventListener').mockReturnValue({remove: jest.fn()}));
afterEach(() => {jest.useRealTimers(); jest.restoreAllMocks(); jest.clearAllMocks();});
test('mostra observação nativa, encerra uma vez e libera os timers', () => {
  const back = jest.fn();
  const screen = render(<AirPlayAudioScreen onBack={back} />);
  expect(screen.getByText(/TCP 7001/)).toBeTruthy();
  jest.mocked(Network.getAirPlayAudioState).mockReturnValueOnce('{"phase":"playing","seconds":1.5}');
  act(() => jest.advanceTimersByTime(250));
  expect(screen.getByText(/Reproduzindo áudio • 1.5 s/)).toBeTruthy();
  fireEvent.press(screen.getByRole('button', {name: 'Desativar e voltar'}));
  expect(back).toHaveBeenCalledTimes(1);
  screen.unmount();
  expect(Network.stopAirPlayAudio).toHaveBeenCalledTimes(1);
  expect(jest.getTimerCount()).toBe(0);
});
test('mostra descoberta de saída AirPlay e volta à porta manual se o anúncio cair', () => {
  const screen = render(<AirPlayAudioScreen onBack={jest.fn()} />);
  jest.mocked(Network.getAirPlayAudioState)
    .mockReturnValueOnce('{"phase":"waiting","seconds":0,"advertising":true}')
    .mockReturnValueOnce('{"phase":"waiting","seconds":0,"advertising":false}');
  act(() => jest.advanceTimersByTime(250));
  expect(screen.getByText(/saída de áudio AirPlay/)).toBeTruthy();
  act(() => jest.advanceTimersByTime(250));
  expect(screen.getByText(/TCP 7001/)).toBeTruthy();
});
test('erro nativo ou observação inválida desativa o receptor', () => {
  const screen = render(<AirPlayAudioScreen onBack={jest.fn()} />);
  jest.mocked(Network.getAirPlayAudioState).mockReturnValueOnce('{"phase":"error","seconds":0}');
  act(() => jest.advanceTimersByTime(250));
  expect(screen.getByText(/Não foi possível receber/)).toBeTruthy();
  expect(Network.stopAirPlayAudio).toHaveBeenCalledTimes(1);
  screen.unmount();
  expect(Network.stopAirPlayAudio).toHaveBeenCalledTimes(1);
  const again = render(<AirPlayAudioScreen onBack={jest.fn()} />);
  jest.mocked(Network.getAirPlayAudioState).mockReturnValueOnce('{"phase":"playing","seconds":-1}');
  act(() => jest.advanceTimersByTime(250));
  expect(again.getByText(/Não foi possível receber/)).toBeTruthy();
  again.unmount();
});
test('encaminha a decisão do controle ao pedido AirPlay correto', () => {
  const screen = render(<AirPlayAudioScreen onBack={jest.fn()} />);
  jest.mocked(Network.pollAirPlayApproval).mockReturnValueOnce('{"approval":{"id":4,"peer":"127.0.0.1"}}');
  act(() => jest.advanceTimersByTime(250));
  fireEvent.press(screen.getByRole('button', {name: 'Permitir'}));
  expect(Network.answerAirPlayApproval).toHaveBeenCalledWith(4, true);
  jest.mocked(Network.pollAirPlayApproval).mockReturnValueOnce('{"approval":null}');
  act(() => jest.advanceTimersByTime(250));
  expect(screen.queryByRole('button', {name: 'Permitir'})).toBeNull();
});
test('sair para segundo plano solicita o encerramento', () => {
  let state!: (value: AppStateStatus) => void;
  const subscription = jest.spyOn(AppState, 'addEventListener').mockImplementation((_event, callback) => {
    state = callback; return {remove: jest.fn()};
  });
  const back = jest.fn();
  const screen = render(<AirPlayAudioScreen onBack={back} />);
  act(() => state('background'));
  expect(back).toHaveBeenCalledTimes(1);
  screen.unmount(); subscription.mockRestore();
});

test('mantém o receptor em segundo plano quando habilitado e restaura a aprovação ao retornar', () => {
  let state!: (value: AppStateStatus) => void;
  jest.spyOn(AppState, 'addEventListener').mockImplementation((_event, callback) => {
    state = callback; return {remove: jest.fn()};
  });
  jest.mocked(Network.getAirPlayAudioBackground).mockReturnValueOnce(true);
  const back = jest.fn();
  const screen = render(<AirPlayAudioScreen onBack={back} />);
  jest.mocked(Network.pollAirPlayApproval).mockReturnValueOnce('{"approval":{"id":4,"peer":"127.0.0.1"}}');
  act(() => jest.advanceTimersByTime(250));
  expect(screen.getByRole('button', {name: 'Permitir'})).toBeTruthy();
  act(() => state('background'));
  expect(Network.setAirPlayAudioForeground).toHaveBeenLastCalledWith(false);
  expect(screen.queryByRole('button', {name: 'Permitir'})).toBeNull();
  expect(back).not.toHaveBeenCalled();
  act(() => state('active'));
  expect(Network.setAirPlayAudioForeground).toHaveBeenLastCalledWith(true);
  expect(Network.startAirPlayAudio).toHaveBeenCalledTimes(1);
  expect(Network.stopAirPlayAudio).not.toHaveBeenCalled();
  screen.unmount();
  expect(Network.stopAirPlayAudio).toHaveBeenCalledTimes(1);
});

test('envia comandos apenas com um emissor disponível e informa falhas sem encerrar o áudio', () => {
  const screen = render(<AirPlayAudioScreen onBack={jest.fn()} />);
  const button = (name: string) => screen.queryByRole('button', {name});
  expect(button('Reproduzir')).toBeNull();
  jest.mocked(Network.getAirPlayAudioState)
    .mockReturnValueOnce('{"phase":"playing","seconds":1,"remoteReady":true}')
    .mockReturnValueOnce('{"phase":"playing","seconds":1,"remoteReady":true,"remoteFailed":true}');
  act(() => jest.advanceTimersByTime(250));
  for (const [label, action] of [
    ['Anterior', 'previtem'], ['Reproduzir', 'play'], ['Pausar', 'pause'], ['Próxima', 'nextitem'],
    ['Diminuir volume', 'volumedown'], ['Aumentar volume', 'volumeup'],
  ]) {
    fireEvent.press(screen.getByRole('button', {name: label}));
    expect(Network.sendAirPlayAudioCommand).toHaveBeenLastCalledWith(action);
  }
  act(() => jest.advanceTimersByTime(250));
  expect(screen.getByText('O comando não foi confirmado pelo emissor.')).toBeTruthy();
  expect(Network.stopAirPlayAudio).not.toHaveBeenCalled();
  act(() => jest.advanceTimersByTime(250));
  expect(button('Reproduzir')).toBeNull();
});

test('mostra dados da faixa e limpa a apresentação ao encerrar a sessão de áudio', () => {
  const tag = (name: string, data: string) => name + String.fromCharCode(0, 0, 0, data.length) + data;
  const screen = render(<AirPlayAudioScreen onBack={jest.fn()} />);
  const poll = jest.mocked(Network.pollAirPlayNowPlaying);
  const artwork = 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/l2kAAAAASUVORK5CYII=';
  poll.mockReturnValueOnce(JSON.stringify({
    reset: true,
    metadata: encode(tag('mlit', tag('minm', 'Can\xc3\xa7\xc3\xa3o') + tag('asar', 'Artista') + tag('asal', 'Disco'))),
    artwork,
    progress: [44100 * 63, 44100 * 120],
  }));
  act(() => jest.advanceTimersByTime(250));
  expect(screen.getByText('Canção')).toBeTruthy();
  expect(screen.getByText('Artista')).toBeTruthy();
  expect(screen.getByText('Disco')).toBeTruthy();
  expect(screen.getByLabelText('Capa do álbum')).toBeTruthy();
  expect(screen.getByText('1:03 / 2:00')).toBeTruthy();

  poll.mockReturnValueOnce(JSON.stringify({metadata: encode('mlit'), artwork: 'AA=='}));
  act(() => jest.advanceTimersByTime(250));
  expect(screen.getByText('Canção')).toBeTruthy();
  expect(screen.getByLabelText('Capa do álbum')).toBeTruthy();

  poll.mockReturnValueOnce('{"reset":true}');
  act(() => jest.advanceTimersByTime(250));
  expect(screen.queryByText('Canção')).toBeNull();
  expect(screen.queryByLabelText('Capa do álbum')).toBeNull();
  expect(screen.queryByText('1:03 / 2:00')).toBeNull();
});

test('o painel compacto cede os controles à aprovação sem abrir ou fechar um receptor', () => {
  const snapshot = {phase: 'playing', seconds: 2.1, musicActive: true, remoteReady: true, remoteSession: 11} as const;
  const track = {title: 'Faixa', artist: 'Artista', progress: {elapsed: 3, duration: 75}};
  const panel = (blocked: boolean) => <AirPlayAudioPanel compact track={track} snapshot={snapshot} blocked={blocked} />;
  const screen = render(panel(false));
  expect(screen.getByText('Faixa')).toBeTruthy();
  expect(screen.getByText('Artista')).toBeTruthy();
  expect(screen.getByText('0:03 / 1:15')).toBeTruthy();
  expect(screen.getByText('Reproduzindo áudio • 2.1 s')).toBeTruthy();
  const controls = screen.getAllByRole('button');
  expect(controls).toHaveLength(6);
  expect(controls.every(item => !item.props.hasTVPreferredFocus)).toBe(true);
  screen.rerender(panel(true));
  expect(screen.queryAllByRole('button')).toHaveLength(0);
  expect(screen.getByText('Faixa')).toBeTruthy();
  screen.rerender(panel(false));
  expect(screen.getAllByRole('button')).toHaveLength(6);
  act(() => jest.advanceTimersByTime(500));
  screen.unmount();
  expect(Network.startAirPlayAudio).not.toHaveBeenCalled();
  expect(Network.getAirPlayAudioState).not.toHaveBeenCalled();
  expect(Network.pollAirPlayNowPlaying).not.toHaveBeenCalled();
  expect(Network.stopAirPlayAudio).not.toHaveBeenCalled();
});

test('comandos do painel levam a geração do emissor e uma recusa não afeta o próximo', () => {
  const panel = (remoteSession: number) => (
    <AirPlayAudioPanel compact blocked={false} track={{}}
      snapshot={{phase: 'playing', seconds: 1, musicActive: true, remoteReady: true, remoteSession}} />
  );
  const screen = render(panel(7));
  const failure = 'O comando não foi confirmado pelo emissor.';
  jest.mocked(Network.sendAirPlayMediaCommand).mockReturnValueOnce(false);
  fireEvent.press(screen.getByRole('button', {name: 'Pausar'}));
  expect(Network.sendAirPlayMediaCommand).toHaveBeenCalledWith('pause', 7);
  expect(screen.getByText(failure)).toBeTruthy();
  screen.rerender(panel(8));
  expect(screen.queryByText(failure)).toBeNull();
  fireEvent.press(screen.getByRole('button', {name: 'Aumentar volume'}));
  expect(Network.sendAirPlayMediaCommand).toHaveBeenCalledWith('volumeup', 8);
  expect(Network.sendAirPlayAudioCommand).not.toHaveBeenCalled();
});

test('o progresso acompanha o relógio do decodificador e respeita pausas, limpeza e troca de faixa', () => {
  const packet = '{"progress":[441000,882000]}';
  const tick = (seconds: number, flushes = 1) => ({phase: 'playing', seconds, flushes});
  const first = followNowPlaying({}, packet, tick(145));
  expect(first.progress).toEqual({elapsed: 10, duration: 20});
  const next = followNowPlaying(first, '', tick(147.5));
  expect(next.progress?.elapsed).toBe(12.5);
  expect(followNowPlaying(next, '', tick(147.5))).toBe(next);
  const paused = followNowPlaying(next, '', {phase: 'waiting', seconds: 149, flushes: 1});
  expect(paused.progress?.elapsed).toBe(12.5);
  const afterFlush = followNowPlaying(paused, '', tick(1, 2));
  expect(afterFlush.progress?.elapsed).toBe(12.5);
  expect(followNowPlaying(afterFlush, '', tick(22, 2)).progress?.elapsed).toBe(20);
  const rewind = followNowPlaying(afterFlush, '{"progress":[44100,882000]}', tick(3, 2));
  expect(rewind.progress?.elapsed).toBe(1);
  expect(followNowPlaying(rewind, '{"reset":true}', tick(4, 2))).toEqual({});
});

test('separa ganho local e volume do emissor, mostra o alvo temporário e bloqueia durante autorização', () => {
  const panel = (remoteSession: number, db: number, target = -1, blocked = false) => (
    <AirPlayAudioPanel compact blocked={blocked} track={{progress: {elapsed: 3, duration: 60}}}
      snapshot={{phase: 'playing', seconds: 15, playbackGain: 0.75, remoteReady: true, remoteSession,
        volumeDb: db, remoteTarget: target}} />
  );
  const screen = render(panel(7, -18));
  const slider = (name: string) => screen.getByRole('slider', {name});
  const adjust = (name: string) => act(() => {
    slider(name).props.onAccessibilityAction({nativeEvent: {actionName: 'increment'}});
  });
  expect(screen.getByRole('progressbar', {name: 'Posição da faixa'}).props.accessibilityValue.now).toBe(3);
  expect(slider('Volume do app').props.accessibilityValue.now).toBe(75);
  expect(slider('Volume de origem').props.accessibilityValue.now).toBe(40);
  adjust('Volume do app');
  expect(Network.setAirPlayPlaybackGain).toHaveBeenCalledWith(0.8);
  expect(Network.setAirPlaySenderVolume).not.toHaveBeenCalled();
  adjust('Volume de origem');
  expect(Network.setAirPlaySenderVolume).toHaveBeenCalledWith(45, 7);
  screen.rerender(panel(7, -18, 45));
  expect(slider('Volume de origem').props.accessibilityValue.now).toBe(45);
  screen.rerender(panel(7, -12));
  expect(slider('Volume de origem').props.accessibilityValue.now).toBe(60);
  screen.rerender(panel(7, -12, -1, true));
  expect(screen.queryAllByRole('slider')).toHaveLength(0);
  screen.rerender(panel(8, -144));
  expect(slider('Volume de origem').props.accessibilityValue.now).toBe(0);
  jest.mocked(Network.setAirPlaySenderVolume).mockReturnValueOnce(false);
  adjust('Volume de origem');
  expect(Network.setAirPlaySenderVolume).toHaveBeenLastCalledWith(5, 8);
  expect(screen.getByText('O comando não foi confirmado pelo emissor.')).toBeTruthy();
  expect(Network.setAirPlayPlaybackGain).toHaveBeenCalledTimes(1);
});

test('o volume do app continua disponível sem controle do emissor durante a reprodução', () => {
  const screen = render(<AirPlayAudioPanel track={{}} blocked={false}
    snapshot={{phase: 'playing', seconds: 10, playbackGain: 0, remoteReady: false}} />);
  expect(screen.getByRole('slider', {name: 'Volume do app'}).props.accessibilityValue.now).toBe(0);
  expect(screen.queryByRole('slider', {name: 'Volume de origem'})).toBeNull();
});
