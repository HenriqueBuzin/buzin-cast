import React from 'react';
import {act, fireEvent, render} from '@testing-library/react-native';
import {AppState, AppStateStatus, PixelRatio} from 'react-native';
import PlaybackScreen from '../src/PlaybackScreen';
import VideoPlayerView from '../src/VideoPlayerView';
import {createPlaybackSession, PlaybackSnapshot} from '../src/playbackSession';
import Network from '../src/turbo-modules/BuzinNetwork';
import {encode} from 'base-64';
// eslint-disable-next-line @amazon-devices/kepler/sdl-package-version-check-imports -- The SDK hook is replaced by a component test double.
import {useComponentInstance} from '@amazon-devices/react-native-kepler';

jest.mock('@amazon-devices/react-native-w3cmedia', () => ({
  KeplerVideoSurfaceView: () => null,
}));
type Input = (event: {phase: string}) => boolean;
const mockKeys = new Map<string, Input>();
const mockListen = (key: string, input: Input) => {
  mockKeys.set(key, input);
  return {remove: () => mockKeys.delete(key)};
};
jest.mock('@amazon-devices/react-native-kepler', () => ({
  UserInputEventName: {Left: 'Left', Right: 'Right', Select: 'Select', Up: 'Up', Down: 'Down'},
  useAddUserInputListenerCallback: () => mockListen,
  useComponentInstance: jest.fn()}));
jest.mock('../src/playbackSession', () => ({MEDIA_SEEK_STEP_SECONDS: 10, createPlaybackSession: jest.fn()}));

jest.mock('../src/turbo-modules/BuzinNetwork', () => ({
  getVegaOsVersion: jest.fn(() => '2.0'),
  startSubtitleUpload: jest.fn(),
  pollSubtitleUpload: jest.fn(),
  stopSubtitleUpload: jest.fn(),
}));

test.each([
  ['amostra', undefined],
  ['gravação', '/data/recordings/Buzin-0000000000000-ABC123.mp4'],
  ['download', '/data/downloads/Download-0000000000000-ABC123.mp4'],
])('controle pausa %s e segundo plano libera a sessão', (title, path) => {
  const session = {
    load: jest.fn(),
    clearSource: jest.fn(),
    setVolume: jest.fn(),
    attachSurface: jest.fn(),
    detachSurface: jest.fn(),
    setPlaying: jest.fn(),
    seek: jest.fn(),
    seekFromControls: jest.fn(),
    setSpeed: jest.fn(),
    togglePause: jest.fn(),
    stop: jest.fn(() => Promise.resolve()),
  };
  jest.mocked(createPlaybackSession).mockImplementation((_ready, changed) => {
    changed({state: 'playing', seconds: 1.5});
    return session;
  });
  let onState: ((state: AppStateStatus) => void) | undefined;
  const remove = jest.fn();
  const subscription = jest
    .spyOn(AppState, 'addEventListener')
    .mockImplementation((_event, listener) => {
      onState = listener;
      return {remove};
    });
  const back = jest.fn();
  const recording = path ? {title, url: `file://${path}`} : undefined;
  const component = {id: 'test', name: 'com.buzincast.tv.main', type: 0};
  jest.mocked(useComponentInstance).mockImplementation(() => ({...component}));
  const callsBefore = jest.mocked(createPlaybackSession).mock.calls.length;
  const exitFullscreenRef = {current: null as (() => void) | null};
  const screen = render(<PlaybackScreen onBack={back} recording={recording} exitFullscreenRef={exitFullscreenRef} />);
  expect(jest.mocked(createPlaybackSession).mock.calls.length).toBe(callsBefore + 1);
  expect(createPlaybackSession).toHaveBeenLastCalledWith(
    expect.any(Function), expect.any(Function),
    path ? {url: path, headers: {}, position: 0, speed: 1, recoverNetwork: false} : undefined,
    {component, title: path ? title : undefined},
  );
  fireEvent.press(screen.getByRole('button', {name: 'Pausar'}));
  expect(session.togglePause).toHaveBeenCalledTimes(1);
  fireEvent.press(screen.getByText('Tela cheia'));
  fireEvent.press(screen.getByText('Pausar'));
  expect(session.togglePause).toHaveBeenCalledTimes(2);
  expect(screen.queryByTestId('fullscreen-seek')?.props.role).toBe('progressbar');
  expect(screen.queryByText('+10s')).toBeNull();
  act(() => exitFullscreenRef.current?.());
  expect(jest.mocked(createPlaybackSession).mock.calls.length).toBe(callsBefore + 1);
  expect(mockKeys.size).toBe(0);
  expect(back).not.toHaveBeenCalled();
  expect(session.stop).not.toHaveBeenCalled();
  act(() => onState?.('background'));
  expect(back).toHaveBeenCalledTimes(1);
  screen.unmount();
  expect(session.stop).toHaveBeenCalledTimes(1);
  expect(remove).toHaveBeenCalledTimes(1);
  subscription.mockRestore();
});

test('a tela cheia usa a janela de busca, mantém os atalhos e sai ao terminar', () => {
  jest.useFakeTimers();
  const subscription = jest.spyOn(AppState, 'addEventListener').mockReturnValue({remove: jest.fn()});
  const exitFullscreenRef = {current: null as (() => void) | null};
  const seek = jest.fn();
  const setSpeed = jest.fn();
  const togglePause = jest.fn();
  let update: (state: PlaybackSnapshot) => void = () => {};
  jest.mocked(createPlaybackSession).mockImplementation((_ready, changed) => {
    update = changed;
    changed({state: 'playing', seconds: 32, duration: 90, seekRange: {start: 10, end: 90}});
    return {
      load: jest.fn(), clearSource: jest.fn(), setVolume: jest.fn(), attachSurface: jest.fn(), detachSurface: jest.fn(),
      setPlaying: jest.fn(), seek: jest.fn(), seekFromControls: seek, setSpeed, togglePause,
      stop: jest.fn(() => Promise.resolve()),
    };
  });
  const screen = render(<PlaybackScreen onBack={jest.fn()} exitFullscreenRef={exitFullscreenRef} />);
  try {
    fireEvent.press(screen.getByText('Tela cheia'));
    fireEvent.press(screen.getByText('01:30'));
    expect(screen.getByText('−00:58')).toBeTruthy();
    const bar = screen.getByTestId('fullscreen-seek');
    // Layout is delivered before the slider is ready to accept gestures.
    act(() => bar.props.onLayout({nativeEvent: {layout: {width: 200}}}));
    fireEvent(bar, 'responderGrant', {nativeEvent: {locationX: 12}});
    fireEvent(bar, 'responderMove', {nativeEvent: {locationX: 100}});
    act(() => jest.advanceTimersByTime(4500));
    expect(screen.getByText('00:50')).toBeTruthy();
    expect(screen.getByTestId('fullscreen-scrub-indicator')).toHaveTextContent('+00:18 [00:50]');
    expect(seek.mock.calls).toEqual([[50, false]]);
    fireEvent(bar, 'responderRelease', {nativeEvent: {locationX: 100}});
    expect(seek.mock.calls).toEqual([[50, false]]);
    expect(screen.queryByTestId('fullscreen-scrub-indicator')).toBeNull();
    // The HLS clock may still be reporting 32s while the new segment loads.
    expect(screen.getByText('00:50')).toBeTruthy();
    act(() => jest.advanceTimersByTime(3000));
    expect(screen.getByText('00:32')).toBeTruthy();
    fireEvent(bar, 'responderRelease', {nativeEvent: {locationX: -2}});
    expect(seek).toHaveBeenLastCalledWith(10, false);
    fireEvent(bar, 'responderRelease', {nativeEvent: {locationX: 250}});
    expect(seek).toHaveBeenLastCalledWith(90, false);
    fireEvent.press(screen.getByText('1×'));
    fireEvent.press(screen.getByText('+0.1'));
    expect(setSpeed).toHaveBeenCalledWith(1.1);
    act(() => exitFullscreenRef.current?.());
    const scale = () => screen.getByTestId('fullscreen-scale');
    expect(scale()).toHaveAccessibleName('Ajustar');
    for (const label of ['Esticar', 'Preencher', '100%', 'Ajustar']) {
      fireEvent.press(scale());
      expect(scale()).toHaveAccessibleName(label);
      act(() => jest.advanceTimersByTime(999));
      expect(screen.getByTestId('fullscreen-scale-indicator')).toHaveTextContent(label);
    }
    act(() => jest.advanceTimersByTime(1));
    expect(screen.queryByTestId('fullscreen-scale-indicator')).toBeNull();
    act(() => jest.advanceTimersByTime(3100));
    expect(screen.queryByText('Pausar')).toBeNull();
    for (const key of ['Right', 'Left', 'Select']) {
      act(() => {
        expect(mockKeys.get(key)?.({phase: 'PRESSED'})).toBe(true);
        expect(mockKeys.get(key)?.({phase: 'RELEASED'})).toBe(true);
      });
    }
    expect(seek.mock.calls.slice(-2)).toEqual([[10, true], [-10, true]]);
    expect(togglePause).not.toHaveBeenCalled();
    expect(screen.getByText('Pausar')).toBeTruthy();
    act(() => update({state: 'ended', seconds: 90}));
    expect(exitFullscreenRef.current).toBeNull();
    expect(mockKeys.size).toBe(0);
  } finally {
    screen.unmount();
    subscription.mockRestore();
    jest.useRealTimers();
  }
});

test('a pinça exige duração, limita o zoom e não aciona o toque simples ao soltar', () => {
  const onTogglePause = jest.fn();
  const player = (duration?: number, sourceId = 1) => (
    <VideoPlayerView ready onCreated={jest.fn()} onDestroyed={jest.fn()} caption="Legenda"
      fullscreen={{snapshot: {state: 'playing', seconds: 1, duration, sourceId}, onTogglePause, onExit: jest.fn()}} />
  );
  const screen = render(player());
  const video = () => screen.getByTestId('fullscreen-video');
  const indicator = () => screen.queryByTestId('fullscreen-scale-indicator');
  const touch = (event: string, ...positions: number[]) =>
    fireEvent(video(), event, {nativeEvent: {touches: positions.map(pageX => ({pageX, pageY: 120}))}});
  const pinch = (distance: number) => {
    touch('touchStart', 200);
    touch('touchStart', 200, 300);
    touch('touchMove', 200, 200 + distance);
  };

  pinch(200);
  expect(indicator()).toBeNull();
  touch('touchEnd');
  screen.rerender(player(90));
  pinch(200);
  expect(indicator()).toHaveTextContent('200%');
  touch('touchEnd', 200);
  expect(indicator()).toBeNull();
  touch('touchEnd');
  fireEvent.press(video());
  expect(screen.getByTestId('fullscreen-scale')).toHaveAccessibleName('Ajustar');
  expect(screen.getByText('Legenda')).toBeTruthy();

  pinch(150);
  expect(indicator()).toHaveTextContent('300%');
  touch('touchMove', 200, 700);
  expect(indicator()).toHaveTextContent('400%');
  touch('touchCancel');
  expect(indicator()).toBeNull();
  fireEvent.press(screen.getByTestId('fullscreen-scale'));
  pinch(150);
  expect(indicator()).toHaveTextContent('150%');
  touch('touchMove', 200, 210);
  expect(indicator()).toHaveTextContent('25%');
  touch('touchEnd');
  fireEvent.press(screen.getByTestId('fullscreen-scale'));
  fireEvent.press(screen.getByTestId('fullscreen-scale'));
  expect(screen.getByTestId('fullscreen-scale')).toHaveAccessibleName('100%');
  pinch(150);
  expect(indicator()).toHaveTextContent('100%');
  touch('touchEnd');
  screen.rerender(player(90, 2));
  expect(screen.getByTestId('fullscreen-scale')).toHaveAccessibleName('Ajustar');
  pinch(150);
  expect(indicator()).toHaveTextContent('150%');
  touch('touchEnd');
  touch('touchStart', 200);
  touch('touchEnd');
  fireEvent.press(video());
  expect(screen.queryByTestId('fullscreen-scale')).toBeNull();
  expect(onTogglePause).not.toHaveBeenCalled();
});

test('o Vega 1.1 usa os três modos disponíveis e limita a pinça à área visível', () => {
  jest.mocked(Network.getVegaOsVersion).mockReturnValueOnce('1.1');
  const screen = render(<VideoPlayerView ready onCreated={jest.fn()} onDestroyed={jest.fn()}
    fullscreen={{snapshot: {state: 'paused', seconds: 3, duration: 30}, onTogglePause: jest.fn(), onExit: jest.fn()}} />);
  const video = screen.getByTestId('fullscreen-video');
  const touch = (event: string, distance: number) => fireEvent(video, event, {
    nativeEvent: {touches: [{pageX: 0, pageY: 10}, {pageX: distance, pageY: 10}]},
  });
  touch('touchStart', 200);
  touch('touchMove', 100);
  expect(screen.getByTestId('fullscreen-scale-indicator')).toHaveTextContent('50%');
  touch('touchMove', 400);
  expect(screen.getByTestId('fullscreen-scale-indicator')).toHaveTextContent('100%');
  fireEvent(video, 'touchEnd', {nativeEvent: {touches: []}});
  const button = screen.getByTestId('fullscreen-scale');
  for (const label of ['Preencher', '100%', 'Ajustar']) {
    fireEvent.press(button);
    expect(button).toHaveAccessibleName(label);
  }
});

test('importa legenda, acompanha a posição do player e fecha o envio ao sair', () => {
  jest.useFakeTimers();
  const subscription = jest.spyOn(AppState, 'addEventListener').mockReturnValue({remove: jest.fn()});
  let update: (snapshot: PlaybackSnapshot) => void = () => {};
  jest.mocked(createPlaybackSession).mockImplementation((_ready, changed) => {
    update = changed;
    changed({state: 'playing', seconds: 1.5});
    return {
      load: jest.fn(), clearSource: jest.fn(), setVolume: jest.fn(), attachSurface: jest.fn(), detachSurface: jest.fn(),
      setPlaying: jest.fn(), seek: jest.fn(), seekFromControls: jest.fn(), setSpeed: jest.fn(),
      togglePause: jest.fn(), stop: jest.fn(() => Promise.resolve()),
    };
  });
  const fixtureUrl = 'http://fixture.invalid/oneshot';
  jest.mocked(Network.startSubtitleUpload).mockReturnValue(fixtureUrl);
  jest.mocked(Network.pollSubtitleUpload).mockReturnValueOnce(
    encode('WEBVTT\n\n00:01.000 --> 00:02.000\nSample caption'),
  );
  const screen = render(<PlaybackScreen onBack={jest.fn()} />);
  try {
    fireEvent.press(screen.getByRole('button', {name: 'Importar legenda'}));
    expect(screen.getByText(fixtureUrl)).toBeTruthy();
    act(() => jest.advanceTimersByTime(200));
    expect(screen.getByText('Sample caption')).toBeTruthy();
    expect(screen.queryByText(fixtureUrl)).toBeNull();
    fireEvent.press(screen.getByText('Tela cheia'));
    act(() => jest.advanceTimersByTime(4100));
    expect(screen.queryByText('Sair da tela cheia')).toBeNull();
    expect(screen.getByText('Sample caption')).toBeTruthy();
    act(() => update({state: 'playing', seconds: 3}));
    expect(screen.queryByText('Sample caption')).toBeNull();
    act(() => update({state: 'paused', seconds: 1.5}));
    expect(screen.getByText('Sample caption')).toBeTruthy();
    fireEvent.press(screen.getByText('Sair da tela cheia'));
    fireEvent.press(screen.getByRole('button', {name: 'Desligar legenda'}));
    expect(screen.queryByText('Sample caption')).toBeNull();
    fireEvent.press(screen.getByRole('button', {name: 'Importar legenda'}));
    screen.unmount();
    expect(Network.stopSubtitleUpload).toHaveBeenCalledTimes(2);
  } finally {
    subscription.mockRestore();
    jest.useRealTimers();
  }
});

describe('gestos sobre o vídeo em tela cheia', () => {
  beforeEach(() => {
    jest.useFakeTimers();
    jest.spyOn(PixelRatio, 'get').mockReturnValue(2);
  });
  afterEach(() => {
    jest.restoreAllMocks();
    jest.useRealTimers();
  });

  function setup(initial: Partial<PlaybackSnapshot> = {}) {
    const pause = jest.fn();
    const seek = jest.fn();
    const volume = jest.fn();
    const exit = jest.fn();
    const controls = {seekFromControls: seek, setSpeed: jest.fn(), setLocalVolume: volume};
    const renderVideo = (values: Partial<PlaybackSnapshot>) => {
      const snapshot: PlaybackSnapshot = {sourceId: 1, state: 'paused', duration: 70, seconds: 30,
        seekRange: {start: 10, end: 65}, ...initial, ...values};
      return <VideoPlayerView ready onCreated={jest.fn()} onDestroyed={jest.fn()} caption="Legenda"
        fullscreen={{snapshot, controls, onTogglePause: pause, onExit: exit}} />;
    };
    const screen = render(renderVideo({}));
    const video = () => screen.getByTestId('fullscreen-video');
    const layout = () => act(() => video().props.onLayout({nativeEvent: {layout: {width: 1000}}}));
    layout();
    const point = (x: number, y: number) => ({locationX: x, pageX: x + 30, pageY: y});
    const touch = (name: string, x: number, y = 200) => {
      const finger = point(x, y);
      const touches = name === 'touchEnd' ? [] : [finger];
      fireEvent(video(), name, {nativeEvent: {touches, changedTouches: [finger]}});
    };
    const tap = (x: number) => {
      touch('touchStart', x);
      touch('touchEnd', x);
      fireEvent.press(video(), {nativeEvent: point(x, 200)});
    };
    const double = (x: number) => {tap(x); tap(x);};
    const wait = (ms: number) => act(() => jest.advanceTimersByTime(ms));
    const update = (values: Partial<PlaybackSnapshot>) => {screen.rerender(renderVideo(values)); layout();};
    const key = (name: string) => act(() => {
      expect(mockKeys.get(name)?.({phase: 'PRESSED'})).toBe(true);
      expect(mockKeys.get(name)?.({phase: 'RELEASED'})).toBe(true);
    });
    return {screen, pause, seek, volume, tap, double, touch, wait, update, video, key};
  }

  test('um toque alterna os controles e dois usam as zonas de 35%, 30% e 35%', () => {
    const {screen, double, tap, wait, pause, seek} = setup();
    const step = () => screen.queryByTestId('fullscreen-step-indicator');
    const panel = () => screen.queryByTestId('fullscreen-pause');
    tap(400);
    wait(299);
    expect(panel()).toBeTruthy();
    wait(1);
    expect(panel()).toBeNull();
    double(651);
    expect(step()).toHaveTextContent('+10s');
    wait(200);
    double(900);
    expect(step()).toHaveTextContent('+20s');
    double(349);
    expect(step()).toHaveTextContent('−10s');
    expect(seek.mock.calls).toEqual([[10, true], [10, true], [-10, true]]);
    tap(500);
    wait(749);
    expect(step()).toBeTruthy();
    expect(panel()).toBeNull();
    wait(1);
    expect(step()).toBeNull();
    double(350);
    double(650);
    expect(pause).toHaveBeenCalledTimes(2);
    expect(seek).toHaveBeenCalledTimes(3);
    expect(panel()).toBeNull();
  });

  test('arrastar a imagem procura durante o movimento e entrega o último destino dentro da janela', () => {
    const {screen, touch, seek, video, update} = setup();
    touch('touchStart', 500);
    touch('touchMove', 505);
    expect(seek).not.toHaveBeenCalled();
    touch('touchMove', 580);
    expect(seek.mock.calls).toEqual([[38, false]]);
    expect(screen.getByTestId('fullscreen-scrub-indicator')).toHaveTextContent('+00:08 [00:38]');
    touch('touchMove', 900);
    expect(screen.getByTestId('fullscreen-seek').props.accessibilityValue.text).toBe('01:05');
    expect(seek).toHaveBeenCalledTimes(1);
    touch('touchEnd', 880);
    expect(seek).toHaveBeenLastCalledWith(65, false);
    fireEvent.press(video());
    expect(screen.getByTestId('fullscreen-seek').props.accessibilityValue.text).toBe('01:05');
    update({seconds: 64});
    expect(screen.getByText('01:04')).toBeTruthy();
    touch('touchStart', 800);
    touch('touchMove', 100);
    expect(seek).toHaveBeenLastCalledWith(10, false);
    touch('touchCancel', 100);
    expect(screen.queryByTestId('fullscreen-scrub-indicator')).toBeNull();
    expect(screen.getByText('01:04')).toBeTruthy();
  });

  test('um segundo dedo não transfere um arrasto para a pinça nem muda o ponto de busca', () => {
    const {screen, touch, video, seek, pause} = setup();
    touch('touchStart', 100);
    touch('touchMove', 180);
    expect(seek.mock.calls).toEqual([[38, false]]);
    const fingers = (second: number) => ({nativeEvent: {touches: [
      {pageX: 210, pageY: 200}, {pageX: second, pageY: 200},
    ]}});
    fireEvent(video(), 'touchStart', fingers(600));
    fireEvent(video(), 'touchMove', fingers(700));
    touch('touchEnd', 670);
    touch('touchEnd', 180);
    fireEvent.press(video());
    expect(screen.queryByTestId('fullscreen-scale-indicator')).toBeNull();
    expect(screen.queryByTestId('fullscreen-scrub-indicator')).toBeNull();
    expect(screen.getByTestId('fullscreen-scale')).toBeTruthy();
    expect(seek.mock.calls).toEqual([[38, false]]);
    expect(pause).not.toHaveBeenCalled();
  });

  test('a soltura sem coordenadas entrega a última posição e a perda de sinal cancela o arrasto', () => {
    const {screen, touch, video, seek, update} = setup();
    touch('touchStart', 100);
    touch('touchMove', 120);
    touch('touchMove', 180);
    fireEvent(video(), 'touchEnd', {nativeEvent: {touches: []}});
    expect(seek.mock.calls).toEqual([[32, false], [38, false]]);
    touch('touchStart', 150);
    touch('touchMove', 200);
    expect(seek).toHaveBeenLastCalledWith(43, false);
    update({state: 'loading', seekRange: undefined, duration: undefined});
    touch('touchEnd', 400);
    expect(screen.queryByTestId('fullscreen-scrub-indicator')).toBeNull();
    expect(seek).toHaveBeenCalledTimes(3);
  });

  test('gesto vertical conserva o lado inicial, não busca e deixa a legenda acima do filtro', () => {
    const {screen, touch, wait, volume, seek, update} = setup({localVolume: 0.4});
    touch('touchStart', 490);
    touch('touchMove', 510, 300);
    touch('touchEnd', 510, 300);
    expect(screen.getByTestId('fullscreen-dimmer')).toHaveStyle({opacity: expect.closeTo(0.1)});
    expect(screen.getByTestId('fullscreen-brightness-indicator')).toHaveTextContent('90%');
    expect(screen.getByText('Legenda')).toBeTruthy();
    expect(volume).not.toHaveBeenCalled();
    wait(1000);
    expect(screen.queryByTestId('fullscreen-brightness-indicator')).toBeNull();
    touch('touchStart', 500);
    touch('touchMove', 480, 100);
    expect(volume).toHaveBeenLastCalledWith(0.5);
    touch('touchEnd', 480, 650);
    expect(volume).toHaveBeenLastCalledWith(0);
    expect(screen.getByTestId('fullscreen-volume-indicator')).toHaveTextContent('0%');
    expect(seek).not.toHaveBeenCalled();
    update({sourceId: 2});
    expect(screen.queryByTestId('fullscreen-dimmer')).toBeNull();
    expect(screen.queryByTestId('fullscreen-volume-indicator')).toBeNull();
  });

  test('bloqueio protege os gestos, o controle remoto revela Desbloquear e OK libera sem pausar', () => {
    const {screen, tap, double, pause, seek, volume, key, wait, touch, video} = setup({state: 'playing'});
    tap(700);
    fireEvent.press(screen.getByTestId('fullscreen-lock'));
    double(850);
    double(450);
    touch('touchStart', 700);
    touch('touchMove', 710, 350);
    touch('touchEnd', 710, 350);
    const pinch = (span: number) => ({nativeEvent: {touches: [{pageX: 200, pageY: 50}, {pageX: 200 + span, pageY: 50}]}});
    fireEvent(video(), 'touchStart', pinch(100));
    fireEvent(video(), 'touchMove', pinch(150));
    expect(screen.queryByTestId('fullscreen-scale-indicator')).toBeNull();
    expect(screen.getByTestId('fullscreen-unlock')).toBeTruthy();
    expect(screen.queryByTestId('fullscreen-seek')).toBeNull();
    wait(4000);
    expect(screen.queryByTestId('fullscreen-unlock')).toBeNull();
    key('Right');
    expect(screen.getByTestId('fullscreen-unlock')).toBeTruthy();
    key('Select');
    expect(screen.getByTestId('fullscreen-pause')).toBeTruthy();
    expect(pause).not.toHaveBeenCalled();
    expect(seek).not.toHaveBeenCalled();
    expect(volume).not.toHaveBeenCalled();
  });

  test('cancelamento, troca de fonte e transmissão sem duração não disparam gestos atrasados', () => {
    const {screen, tap, double, touch, wait, update, seek, pause} = setup();
    tap(500);
    touch('touchCancel', 500);
    wait(500);
    expect(screen.getByTestId('fullscreen-scale')).toBeTruthy();
    tap(500);
    update({sourceId: 2, duration: undefined});
    wait(500);
    double(900);
    touch('touchStart', 200);
    touch('touchMove', 300);
    touch('touchEnd', 300);
    expect(screen.getByTestId('fullscreen-scale')).toBeTruthy();
    expect(seek).not.toHaveBeenCalled();
    expect(pause).not.toHaveBeenCalled();
    update({sourceId: 2, seekRange: undefined});
    double(100);
    expect(seek).not.toHaveBeenCalled();
    double(500);
    expect(pause).toHaveBeenCalledTimes(1);
  });

  test('setas com painel oculto acumulam o tempo e delimitam o destino', () => {
    const {screen, wait, key} = setup({state: 'playing', seconds: 52});
    wait(4000);
    key('Right');
    key('Right');
    const step = () => screen.queryByTestId('fullscreen-step-indicator');
    expect(step()).toHaveTextContent('+20s 01:05');
    key('Left');
    expect(step()).toHaveTextContent('+10s 00:55');
    wait(1000);
    expect(step()).toBeNull();
  });
});
