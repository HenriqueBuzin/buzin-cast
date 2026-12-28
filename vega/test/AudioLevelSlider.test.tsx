import React, {useState} from 'react';
import {act, fireEvent, render} from '@testing-library/react-native';
import AudioLevelSlider from '../src/AudioLevelSlider';
import {BrandThemeProvider, lightPalette} from '../src/BrandTheme';

jest.mock('../src/turbo-modules/BuzinNetwork', () => ({
  __esModule: true,
  default: {getAppearanceTheme: () => 'light'},
}));

type Input = (event: {phase: 'PRESSED' | 'RELEASED'}) => boolean;
const mockKeys = new Map<string, Input>();
const mockListen = (key: string, handler: Input) => {
  mockKeys.set(key, handler);
  return {remove: () => mockKeys.delete(key)};
};
jest.mock('@amazon-devices/react-native-kepler', () => ({
  TVFocusGuideView: jest.requireActual('react-native').View,
  UserInputEventName: {Left: 'Left', Right: 'Right'},
  useAddUserInputListenerCallback: () => mockListen,
}));

const point = (locationX: number, locationY = 20) => ({nativeEvent: {locationX, locationY}});
const layout = (width = 200) => ({nativeEvent: {layout: {width, height: 42}}});
const key = (name: string) => {
  act(() => {expect(mockKeys.get(name)?.({phase: 'PRESSED'})).toBe(true);});
  act(() => {expect(mockKeys.get(name)?.({phase: 'RELEASED'})).toBe(true);});
};

test('o volume mantém leitura e comandos do controle no tema claro', () => {
  const change = jest.fn();
  const screen = render(
    <BrandThemeProvider>
      <AudioLevelSlider label="TV" value={40} onChange={change} />
    </BrandThemeProvider>,
  );
  expect(screen.getByText('TV')).toHaveStyle({color: lightPalette.text});
  expect(screen.getByText('40%')).toHaveStyle({color: lightPalette.text});
  const track = screen.getByRole('slider');
  act(() => track.props.onFocus());
  key('Right');
  expect(change.mock.calls).toEqual([[45]]);
});

test('um toque usa a largura real da faixa e confirma uma única vez ao soltar', () => {
  const change = jest.fn();
  const screen = render(<AudioLevelSlider label="Emissor" value={40} compact onChange={change} testID="sender" />);
  const track = screen.getByTestId('sender');
  expect(screen.getByRole('slider', {name: 'Emissor'})).toBe(track);
  expect(track.props.accessibilityValue).toEqual({min: 0, max: 100, now: 40, text: '40%'});
  expect(track.props.onPress).toBeUndefined();
  expect(track.props.onStartShouldSetResponder()).toBe(false);
  act(() => track.props.onLayout(layout()));
  expect(track.props.onStartShouldSetResponder()).toBe(true);
  fireEvent(track, 'responderGrant', point(131));
  expect(screen.getByText('66%')).toBeTruthy();
  expect(change).not.toHaveBeenCalled();
  fireEvent(track, 'responderRelease', point(131));
  fireEvent(track, 'responderRelease', point(131));
  expect(change.mock.calls).toEqual([[66]]);
});

test('soltar na posição atual pede foco para o controle remoto sem reenviar o volume', () => {
  const change = jest.fn();
  const screen = render(<AudioLevelSlider label="TV" value={40} onChange={change} />);
  const track = screen.getByRole('slider');
  const focus = jest.spyOn(track.parent?.instance, 'focus').mockClear();
  act(() => track.props.onLayout(layout()));
  fireEvent(track, 'responderGrant', point(80));
  fireEvent(track, 'responderRelease', point(80));
  expect(focus).toHaveBeenCalledTimes(1);
  fireEvent(track, 'focus');
  fireEvent(track, 'responderGrant', point(130));
  fireEvent(track, 'blur');
  fireEvent(track, 'responderRelease', point(130));
  expect(focus).toHaveBeenCalledTimes(1);
  expect(change).not.toHaveBeenCalled();
  expect(mockKeys.size).toBe(0);
});

test('o arrasto preserva a prévia durante atualizações externas e limita as extremidades', () => {
  const change = jest.fn();
  const panel = (value: number) => <AudioLevelSlider label="TV" value={value} onChange={change} />;
  const screen = render(panel(52));
  const track = screen.getByRole('slider');
  act(() => track.props.onLayout(layout()));
  fireEvent(track, 'responderGrant', point(20));
  fireEvent(track, 'responderMove', point(110));
  screen.rerender(panel(53));
  expect(screen.getByText('55%')).toBeTruthy();
  expect(track.props.accessibilityValue.now).toBe(55);
  fireEvent(track, 'responderMove', point(260));
  expect(screen.getByText('100%')).toBeTruthy();
  expect(change).not.toHaveBeenCalled();
  fireEvent(track, 'responderRelease', point(250));
  fireEvent(track, 'responderGrant', point(6));
  fireEvent(track, 'responderRelease', point(-25));
  expect(change.mock.calls).toEqual([[100], [0]]);
});

test('cancelamento, rolagem vertical e perda da geometria descartam o toque', () => {
  const change = jest.fn();
  const screen = render(<AudioLevelSlider label="TV" value={20} onChange={change} />);
  const track = screen.getByRole('slider');
  act(() => track.props.onLayout(layout()));
  fireEvent(track, 'responderGrant', point(70));
  fireEvent(track, 'responderMove', point(120));
  fireEvent(track, 'responderTerminate');
  expect(screen.getByText('20%')).toBeTruthy();
  fireEvent(track, 'responderRelease', point(130));
  fireEvent(track, 'responderGrant', point(60));
  fireEvent(track, 'responderMove', point(62, 70));
  fireEvent(track, 'responderRelease', point(130));
  fireEvent(track, 'responderGrant', point(60));
  act(() => track.props.onLayout(layout(300)));
  fireEvent(track, 'responderRelease', point(200));
  fireEvent(track, 'responderGrant', point(60));
  fireEvent(track, 'responderRelease', point(NaN));
  expect(change).not.toHaveBeenCalled();
  expect(screen.getByText('20%')).toBeTruthy();
});

test('somente o controle com foco responde a esquerda e direita, uma vez por tecla', () => {
  function Pair() {
    const [volume, setVolume] = useState(97);
    return <>
      <AudioLevelSlider label="TV" value={volume} onChange={setVolume} />
      <AudioLevelSlider label="Emissor" value={volume} onChange={setVolume} />
    </>;
  }
  const screen = render(<Pair />);
  const tv = screen.getByRole('slider', {name: 'TV'});
  const sender = screen.getByRole('slider', {name: 'Emissor'});
  expect(mockKeys.size).toBe(0);
  act(() => tv.props.onFocus());
  expect([...mockKeys.keys()]).toEqual(['Left', 'Right']);
  const left = mockKeys.get('Left');
  key('Right');
  expect(tv.props.accessibilityValue.now).toBe(100);
  expect(mockKeys.get('Left')).toBe(left);
  key('Left');
  expect(tv.props.accessibilityValue.now).toBe(95);
  act(() => tv.props.onBlur());
  expect(mockKeys.size).toBe(0);
  act(() => sender.props.onFocus());
  key('Left');
  expect(sender.props.accessibilityValue.now).toBe(90);
  screen.unmount();
  expect(mockKeys.size).toBe(0);
});

test('desativar cancela o gesto e bloqueia foco, comandos remotos e ajustes por acessibilidade', () => {
  const change = jest.fn();
  const panel = (disabled = false) => <AudioLevelSlider label="TV" value={3} disabled={disabled} onChange={change} />;
  const screen = render(panel());
  const track = screen.getByRole('slider');
  const adjust = (actionName: string) => act(() => track.props.onAccessibilityAction({nativeEvent: {actionName}}));
  adjust('decrement');
  adjust('increment');
  expect(change.mock.calls).toEqual([[0], [8]]);
  change.mockClear();
  act(() => track.props.onLayout(layout()));
  fireEvent(track, 'focus');
  fireEvent(track, 'responderGrant', point(131));
  key('Left');
  screen.rerender(panel(true));
  expect(track.props.accessibilityState.disabled).toBe(true);
  expect(track.props.focusable).toBe(false);
  expect(track.props.onStartShouldSetResponder()).toBe(false);
  expect(mockKeys.size).toBe(0);
  expect(screen.getByText('3%')).toBeTruthy();
  adjust('increment');
  screen.rerender(panel());
  fireEvent(track, 'responderRelease', point(150));
  expect(change).not.toHaveBeenCalled();
});
