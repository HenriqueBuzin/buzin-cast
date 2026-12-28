import React from 'react';
import {fireEvent, render, within} from '@testing-library/react-native';
import {Text} from 'react-native';
import SettingsScreen from '../src/SettingsScreen';
import Network from '../src/turbo-modules/BuzinNetwork';
import {BrandThemeProvider, resolveDarkAppearance, useBrandTheme} from '../src/BrandTheme';
jest.mock('../src/mediaCapabilities', () => ({supportsH264Mode: jest.fn()}));
jest.mock('../src/turbo-modules/BuzinNetwork', () => ({
  __esModule: true,
  default: {getReceiverName: jest.fn(() => 'Living room'), setReceiverName: jest.fn(),
    getReceiverProtocols: jest.fn(() => 0), setReceiverProtocols: jest.fn(),
    getAirPlayAdvertisement: jest.fn(() => 23), setAirPlayAdvertisement: jest.fn(),
    getMirrorHevcEnabled: jest.fn(() => false), setMirrorHevcEnabled: jest.fn(),
    getAirPlayPort: jest.fn(() => 0), setAirPlayPort: jest.fn(),
    getAirPlayAutoFullscreen: jest.fn(() => true), setAirPlayAutoFullscreen: jest.fn(),
    getAllowNewAirPlaySender: jest.fn(() => true), setAllowNewAirPlaySender: jest.fn(),
    getAirPlayAutoStart: jest.fn(() => false), setAirPlayAutoStart: jest.fn(),
    getAirPlayAudioBackground: jest.fn(() => false), setAirPlayAudioBackground: jest.fn(),
    getConnectionApproval: jest.fn(() => false), setConnectionApproval: jest.fn(),
    getAppearanceTheme: jest.fn(() => 'dark'), setAppearanceTheme: jest.fn(),
    getNetworkRecovery: jest.fn(() => true), setNetworkRecovery: jest.fn(),
    getExperienceProfile: jest.fn(() => 'default'), setExperienceProfile: jest.fn()},
}));
afterEach(() => jest.clearAllMocks());

function PaletteProbe() {
  const {palette} = useBrandTheme();
  return <Text testID="theme-background">{palette.background}</Text>;
}

test('salva aparência, atualiza o tema e preserva a seleção se a escrita falhar', () => {
  const settings = () => render(
    <BrandThemeProvider>
      <SettingsScreen onBack={jest.fn()} onCalibration={jest.fn()} />
      <PaletteProbe />
    </BrandThemeProvider>,
  );
  const screen = settings();
  const option = (name: string) => screen.getByRole('radio', {name});
  expect(option('Escuro').props.accessibilityState.checked).toBe(true);
  expect(within(option('Escuro')).getByTestId('radio-selected-dot')).toBeTruthy();
  fireEvent(option('Claro'), 'focus');
  expect(within(option('Claro')).queryByTestId('radio-selected-dot')).toBeNull();
  expect(within(option('Escuro')).getByTestId('radio-selected-dot')).toBeTruthy();
  expect(screen.getByText('#1A1A1A')).toBeTruthy();
  fireEvent.press(option('Claro'));
  expect(Network.setAppearanceTheme).toHaveBeenLastCalledWith('light');
  expect(option('Claro').props.accessibilityState.checked).toBe(true);
  expect(within(option('Claro')).getByTestId('radio-selected-dot')).toBeTruthy();
  expect(within(option('Escuro')).queryByTestId('radio-selected-dot')).toBeNull();
  expect(screen.getByText('#F2F2F2')).toBeTruthy();
  jest.mocked(Network.setAppearanceTheme).mockImplementationOnce(() => {throw new Error('storage');});
  fireEvent.press(option('Escuro'));
  expect(option('Claro').props.accessibilityState.checked).toBe(true);
  expect(screen.getByText('Não foi possível salvar a preferência.')).toBeTruthy();
  screen.unmount();
  jest.mocked(Network.getAppearanceTheme).mockReturnValueOnce('light');
  const reopened = settings();
  expect(reopened.getByRole('radio', {name: 'Claro'}).props.accessibilityState.checked).toBe(true);
  fireEvent.press(reopened.getByRole('radio', {name: 'Automático (sistema)'}));
  expect(Network.setAppearanceTheme).toHaveBeenLastCalledWith('system');
  expect(reopened.getByRole('radio', {name: 'Automático (sistema)'}).props.accessibilityState.checked).toBe(true);
});

test('resolve aparência automática e usa escuro quando o sistema não informa um tema', () => {
  expect(resolveDarkAppearance('light', 'dark')).toBe(false);
  expect(resolveDarkAppearance('dark', 'light')).toBe(true);
  expect(resolveDarkAppearance('system', 'light')).toBe(false);
  expect(resolveDarkAppearance('system', 'dark')).toBe(true);
  expect(resolveDarkAppearance('system', null)).toBe(true);
});
test('ativa cada receptor opcional sem alterar os demais e reabre com os valores salvos', () => {
  const settings = () => render(<SettingsScreen onBack={jest.fn()} onCalibration={jest.fn()} />);
  const screen = settings();
  const protocols = [/DLNA/, /FCast/, /Cast V2/];
  const option = (name: RegExp) => screen.getByRole('switch', {name});
  for (const name of protocols) {
    expect(option(name).props.accessibilityState.checked).toBe(false);
    expect(option(name).props.accessibilityHint).toMatch(/PIN/);
    fireEvent.press(option(name));
    expect(option(name).props.accessibilityState.checked).toBe(true);
  }
  fireEvent.press(option(/FCast/));
  expect(jest.mocked(Network.setReceiverProtocols).mock.calls).toEqual([[1], [3], [7], [5]]);
  jest.mocked(Network.setReceiverProtocols).mockImplementationOnce(() => {throw new Error('disk full');});
  fireEvent.press(option(/DLNA/));
  expect(screen.getByText('Não foi possível salvar a preferência.')).toBeTruthy();
  expect(option(/DLNA/).props.accessibilityState.checked).toBe(true);
  screen.unmount();
  jest.mocked(Network.getReceiverProtocols).mockReturnValueOnce(5);
  const reopened = settings();
  expect(protocols.map(name => reopened.getByRole('switch', {name}).props.accessibilityState.checked))
    .toEqual([true, false, true]);
});

test('desabilita apenas receptores opcionais quando não consegue ler a preferência', () => {
  jest.mocked(Network.getReceiverProtocols).mockImplementationOnce(() => {throw new Error('storage');});
  const screen = render(<SettingsScreen onBack={jest.fn()} onCalibration={jest.fn()} />);
  for (const name of [/DLNA/, /FCast/, /Cast V2/]) {
    const option = screen.getByRole('switch', {name});
    expect(option.props.accessibilityState.disabled).toBe(true);
    fireEvent.press(option);
  }
  expect(Network.setReceiverProtocols).not.toHaveBeenCalled();
  expect(screen.getByRole('switch', {name: 'Iniciar ao abrir o app'}).props.accessibilityState.disabled).toBe(false);
});

test('permite manter o áudio AirPlay em segundo plano', () => {
  const screen = render(<SettingsScreen onBack={jest.fn()} onCalibration={jest.fn()} />);
  const background = () => screen.getByRole('switch', {name: 'Áudio AirPlay em segundo plano'});
  expect(background().props.accessibilityState.checked).toBe(false);
  fireEvent.press(background());
  expect(Network.setAirPlayAudioBackground).toHaveBeenCalledWith(true);
  expect(background().props.accessibilityState.checked).toBe(true);
});

test('salva a preferência de iniciar o AirPlay e mantém o valor se a escrita falhar', () => {
  const screen = render(<SettingsScreen onBack={jest.fn()} onCalibration={jest.fn()} />);
  const autoStart = () => screen.getByRole('switch', {name: 'Iniciar ao abrir o app'});
  expect(autoStart().props.accessibilityState.checked).toBe(false);
  fireEvent.press(autoStart());
  expect(Network.setAirPlayAutoStart).toHaveBeenCalledWith(true);
  expect(autoStart().props.accessibilityState.checked).toBe(true);
  jest.mocked(Network.setAirPlayAutoStart).mockImplementationOnce(() => {throw new Error('disk full');});
  fireEvent.press(autoStart());
  expect(screen.getByText('Não foi possível salvar a preferência.')).toBeTruthy();
  expect(autoStart().props.accessibilityState.checked).toBe(true);
});

test('edita e salva o nome, preservando a tela em falha de armazenamento', () => {
  const back = jest.fn();
  const screen = render(<SettingsScreen onBack={back} onCalibration={jest.fn()} />);
  const input = screen.getByLabelText('Nome do receptor');
  expect(input.props.value).toBe('Living room');
  fireEvent.changeText(input, '  Sala  ');
  fireEvent.press(screen.getByRole('button', {name: 'Salvar'}));
  expect(Network.setReceiverName).toHaveBeenCalledWith('Sala');
  expect(screen.getByText(/Nome salvo/)).toBeTruthy();
  jest.mocked(Network.setReceiverName).mockImplementationOnce(() => {throw new Error('disk full');});
  fireEvent.changeText(input, 'Quarto');
  fireEvent.press(screen.getByRole('button', {name: 'Salvar'}));
  expect(screen.getByText(/Não foi possível salvar/)).toBeTruthy();
  expect(back).not.toHaveBeenCalled();
  fireEvent.press(screen.getByRole('button', {name: 'Voltar'}));
  expect(back).toHaveBeenCalledTimes(1);
});

test('salva a porta do AirPlay, rejeita valores inválidos e volta ao modo automático', () => {
  const settings = () => render(<SettingsScreen onBack={jest.fn()} onCalibration={jest.fn()} />);
  const screen = settings();
  const port = screen.getByLabelText('Porta do receptor');
  const save = screen.getByRole('button', {name: 'Salvar porta'});
  expect(port.props.value).toBe('');
  expect(port.props.placeholder).toBe('0');
  fireEvent.changeText(port, '65536');
  fireEvent.press(save);
  expect(Network.setAirPlayPort).not.toHaveBeenCalled();
  expect(screen.getByText(/Digite uma porta/)).toBeTruthy();
  fireEvent.changeText(port, '19000');
  fireEvent.press(save);
  expect(Network.setAirPlayPort).toHaveBeenCalledWith(19000);
  expect(Network.setReceiverName).not.toHaveBeenCalled();
  expect(screen.getByText(/Porta salva/)).toBeTruthy();
  screen.unmount();
  jest.mocked(Network.getAirPlayPort).mockReturnValueOnce(19000);
  const reopened = settings();
  const persisted = reopened.getByLabelText('Porta do receptor');
  expect(persisted.props.value).toBe('19000');
  fireEvent(persisted, 'submitEditing', {nativeEvent: {text: '0'}});
  expect(Network.setAirPlayPort).toHaveBeenLastCalledWith(0);
});

test('salva a aprovação DLNA e mantém o estado se a escrita falhar', () => {
  const screen = render(<SettingsScreen onBack={jest.fn()} onCalibration={jest.fn()} />);
  const approval = () => screen.getByRole('switch', {name: 'Aprovar conexões dos receptores'});
  expect(approval().props.accessibilityState.checked).toBe(false);
  fireEvent.press(approval());
  expect(Network.setConnectionApproval).toHaveBeenCalledWith(true);
  expect(approval().props.accessibilityState.checked).toBe(true);
  jest.mocked(Network.setConnectionApproval).mockImplementationOnce(() => {throw new Error('disk full');});
  fireEvent.press(approval());
  expect(approval().props.accessibilityState.checked).toBe(true);
});

test('preserva o perfil marcado entre foco, mudança, falha na escrita e reabertura', () => {
  const screen = render(<SettingsScreen onBack={jest.fn()} onCalibration={jest.fn()} />);
  expect(screen.getByRole('radio', {name: 'Padrão'}).props.accessibilityState.checked).toBe(true);
  expect(within(screen.getByRole('radio', {name: 'Padrão'})).getByTestId('radio-selected-dot')).toBeTruthy();
  fireEvent(screen.getByRole('radio', {name: 'Cinema'}), 'focus');
  expect(screen.getByRole('radio', {name: 'Padrão'}).props.accessibilityState.checked).toBe(true);
  expect(within(screen.getByRole('radio', {name: 'Cinema'})).queryByTestId('radio-selected-dot')).toBeNull();
  fireEvent.press(screen.getByRole('radio', {name: 'Jogos'}));
  expect(Network.setExperienceProfile).toHaveBeenCalledWith('games');
  expect(screen.getByRole('radio', {name: 'Jogos'}).props.accessibilityState.checked).toBe(true);
  jest.mocked(Network.setExperienceProfile).mockImplementationOnce(() => {throw new Error('disk full');});
  fireEvent.press(screen.getByRole('radio', {name: 'Apresentação'}));
  expect(screen.getByRole('radio', {name: 'Jogos'}).props.accessibilityState.checked).toBe(true);
  screen.unmount();
  jest.mocked(Network.getExperienceProfile).mockReturnValueOnce('games');
  const reopened = render(<SettingsScreen onBack={jest.fn()} onCalibration={jest.fn()} />);
  expect(reopened.getByRole('radio', {name: 'Jogos'}).props.accessibilityState.checked).toBe(true);
});

test('salva a recuperação de rede e restaura seu valor ao abrir Configurações', () => {
  const settings = () => render(<SettingsScreen onBack={jest.fn()} onCalibration={jest.fn()} />);
  const name = 'Recuperar após queda de rede';
  const screen = settings();
  const recovery = () => screen.getByRole('switch', {name});
  expect(recovery().props.accessibilityState.checked).toBe(true);
  fireEvent.press(recovery());
  expect(Network.setNetworkRecovery).toHaveBeenCalledWith(false);
  expect(recovery().props.accessibilityState.checked).toBe(false);
  jest.mocked(Network.setNetworkRecovery).mockImplementationOnce(() => {throw new Error('disk full');});
  fireEvent.press(recovery());
  expect(screen.getByText('Não foi possível salvar a preferência.')).toBeTruthy();
  expect(recovery().props.accessibilityState.checked).toBe(false);
  screen.unmount();
  jest.mocked(Network.getNetworkRecovery).mockReturnValueOnce(false);
  const reopened = settings();
  expect(reopened.getByRole('switch', {name}).props.accessibilityState.checked).toBe(false);
  fireEvent.press(reopened.getByRole('switch', {name}));
  expect(Network.setNetworkRecovery).toHaveBeenLastCalledWith(true);
});

test('H.265 começa desligado, explica o uso no próximo espelhamento e preserva a escolha entre sessões', () => {
  const settings = () => render(<SettingsScreen onBack={jest.fn()} onCalibration={jest.fn()} />);
  const screen = settings();
  const name = 'H.265 (HEVC)';
  const hevc = () => screen.getByRole('switch', {name});
  expect(hevc().props.accessibilityState.checked).toBe(false);
  expect(hevc().props.accessibilityHint).toContain('H.264');
  fireEvent(hevc(), 'focus');
  expect(screen.getByText(/próximo espelhamento AirPlay/)).toBeTruthy();
  fireEvent.press(hevc());
  expect(Network.setMirrorHevcEnabled).toHaveBeenCalledWith(true);
  expect(hevc().props.accessibilityState.checked).toBe(true);
  jest.mocked(Network.setMirrorHevcEnabled).mockImplementationOnce(() => {throw new Error('disk full');});
  fireEvent.press(hevc());
  expect(screen.getByText('Não foi possível salvar a preferência.')).toBeTruthy();
  expect(hevc().props.accessibilityState.checked).toBe(true);
  screen.unmount();
  jest.mocked(Network.getMirrorHevcEnabled).mockReturnValueOnce(true);
  const reopened = settings();
  expect(reopened.getByRole('switch', {name}).props.accessibilityState.checked).toBe(true);
  fireEvent.press(reopened.getByRole('switch', {name}));
  expect(Network.setMirrorHevcEnabled).toHaveBeenLastCalledWith(false);
  expect(reopened.getByRole('switch', {name}).props.accessibilityState.checked).toBe(false);
});

test('erro ao ler a preferência de H.265 desativa apenas essa opção', () => {
  jest.mocked(Network.getMirrorHevcEnabled).mockImplementationOnce(() => {throw new Error('unavailable');});
  const screen = render(<SettingsScreen onBack={jest.fn()} onCalibration={jest.fn()} />);
  const option = screen.getByRole('switch', {name: 'H.265 (HEVC)'});
  expect(option.props.accessibilityState).toMatchObject({disabled: true, checked: false});
  fireEvent.press(option);
  expect(Network.setMirrorHevcEnabled).not.toHaveBeenCalled();
  expect(screen.getByRole('switch', {name: 'Iniciar ao abrir o app'}).props.accessibilityState.disabled).toBe(false);
});

test('anuncia as modalidades AirPlay e AAC por padrão e permite ocultar todas as modalidades', () => {
  const screen = render(<SettingsScreen onBack={jest.fn()} onCalibration={jest.fn()} />);
  expect(screen.getByText('AirPlay na próxima sessão do receptor principal')).toBeTruthy();
  const options = [
    ['video', 'Disponibilizar vídeo AirPlay', 'HLS', true],
    ['mirroring', 'Disponibilizar espelhamento AirPlay', 'espelhar a tela', true],
    ['audio', 'Disponibilizar áudio AirPlay', 'apps de música', true],
    ['alac', 'Disponibilizar codec ALAC', 'ALAC', false],
    ['aac', 'Disponibilizar codec AAC', 'AAC-ELD', true],
  ] as const;
  for (const [id, name, hint, checked] of options) {
    const option = screen.getByRole('switch', {name});
    expect(option.props.testID).toBe(`airplay-advertise-${id}`);
    expect(option.props.accessibilityState).toMatchObject({checked, disabled: false});
    expect(option.props.accessibilityHint).toContain(hint);
    fireEvent(option, 'focus');
    expect(screen.getByText(option.props.accessibilityHint)).toBeTruthy();
  }
  expect(screen.queryByRole('switch', {name: /PCM/})).toBeNull();
  expect(Network.setAirPlayAdvertisement).not.toHaveBeenCalled();
  for (const id of ['video', 'mirroring', 'audio']) {
    fireEvent.press(screen.getByTestId(`airplay-advertise-${id}`));
    expect(screen.getByTestId(`airplay-advertise-${id}`).props.accessibilityState.checked).toBe(false);
  }
  expect(jest.mocked(Network.setAirPlayAdvertisement).mock.calls).toEqual([[22], [20], [16]]);
  expect(Network.setReceiverProtocols).not.toHaveBeenCalled();
  expect(Network.setMirrorHevcEnabled).not.toHaveBeenCalled();
});

test('preserva o último codec, avisa no toque e no controle e restaura ALAC sem modalidades', () => {
  const settings = () => render(<SettingsScreen onBack={jest.fn()} onCalibration={jest.fn()} />);
  const screen = settings();
  const aac = () => screen.getByTestId('airplay-advertise-aac');
  const alac = () => screen.getByTestId('airplay-advertise-alac');
  const warning = 'airplay-advertise-codec-required';
  const text = 'Mantenha pelo menos um codec de áudio ativo, ALAC ou AAC.';
  fireEvent.press(aac());
  fireEvent(aac(), 'focus');
  expect(screen.getByTestId(warning).props.children).toBe(text);
  expect(aac().props.accessibilityState.checked).toBe(true);
  expect(Network.setAirPlayAdvertisement).not.toHaveBeenCalled();
  fireEvent(alac(), 'focus');
  expect(screen.queryByTestId(warning)).toBeNull();
  fireEvent.press(alac());
  fireEvent.press(aac());
  expect(alac().props.accessibilityState.checked).toBe(true);
  expect(aac().props.accessibilityState.checked).toBe(false);
  fireEvent(alac(), 'focus');
  fireEvent.press(alac());
  expect(screen.getByText(text)).toBeTruthy();
  expect(jest.mocked(Network.setAirPlayAdvertisement).mock.calls).toEqual([[31], [15]]);
  for (const id of ['video', 'mirroring', 'audio']) {
    fireEvent.press(screen.getByTestId(`airplay-advertise-${id}`));
  }
  expect(Network.setAirPlayAdvertisement).toHaveBeenLastCalledWith(8);
  screen.unmount();

  jest.mocked(Network.getAirPlayAdvertisement).mockReturnValueOnce(8);
  const reopened = settings();
  expect(reopened.getByText('Disponibilizar codec ALAC · ativado')).toBeTruthy();
  expect(reopened.getByText('Disponibilizar codec AAC · desativado')).toBeTruthy();
  const video = () => reopened.getByTestId('airplay-advertise-video');
  expect(video().props.accessibilityState.checked).toBe(false);
  jest.mocked(Network.setAirPlayAdvertisement).mockImplementationOnce(() => {throw new Error('disk full');});
  fireEvent.press(video());
  expect(reopened.getByText('Não foi possível salvar a preferência.')).toBeTruthy();
  expect(video().props.accessibilityState.checked).toBe(false);
  fireEvent.press(video());
  expect(Network.setAirPlayAdvertisement).toHaveBeenLastCalledWith(9);
  expect(video().props.accessibilityState.checked).toBe(true);
});

test.each([null, 0, 7, 23.5, 48])('desativa apenas os anúncios se não puder ler uma configuração válida (%s)', mask => {
  jest.mocked(Network.getAirPlayAdvertisement).mockImplementationOnce(() => {
    if (mask === null) {throw new Error('storage');}
    return mask;
  });
  const screen = render(<SettingsScreen onBack={jest.fn()} onCalibration={jest.fn()} />);
  const switches = screen.getAllByRole('switch', {name: /Disponibilizar/});
  expect(switches).toHaveLength(5);
  for (const option of switches) {
    expect(option.props.accessibilityState.disabled).toBe(true);
    fireEvent.press(option);
  }
  expect(Network.setAirPlayAdvertisement).not.toHaveBeenCalled();
  expect(screen.getByRole('switch', {name: /H.265/}).props.accessibilityState.disabled).toBe(false);
  expect(screen.getByRole('switch', {name: /DLNA/}).props.accessibilityState.disabled).toBe(false);
});
