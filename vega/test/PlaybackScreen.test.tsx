import React from 'react';
import {act, fireEvent, render} from '@testing-library/react-native';
import {AppState, AppStateStatus} from 'react-native';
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
    expect(seek).not.toHaveBeenCalled();
    fireEvent(bar, 'responderRelease', {nativeEvent: {locationX: 100}});
    expect(seek).toHaveBeenLastCalledWith(50, false);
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
