import React from 'react';
import {fireEvent, render} from '@testing-library/react-native';
import SettingsScreen from '../src/SettingsScreen';
import Network from '../src/turbo-modules/BuzinNetwork';
jest.mock('../src/mediaCapabilities', () => ({supportsH264Mode: jest.fn()}));
jest.mock('../src/turbo-modules/BuzinNetwork', () => ({
  __esModule: true,
  default: {getReceiverName: jest.fn(() => 'Living room'), setReceiverName: jest.fn(),
    getReceiverProtocols: jest.fn(() => 0), setReceiverProtocols: jest.fn(),
    getMirrorHevcEnabled: jest.fn(() => false), setMirrorHevcEnabled: jest.fn(),
    getAirPlayPort: jest.fn(() => 0), setAirPlayPort: jest.fn(),
    getAirPlayAutoFullscreen: jest.fn(() => true), setAirPlayAutoFullscreen: jest.fn(),
    getAllowNewAirPlaySender: jest.fn(() => true), setAllowNewAirPlaySender: jest.fn(),
    getAirPlayAutoStart: jest.fn(() => false), setAirPlayAutoStart: jest.fn(),
    getAirPlayAudioBackground: jest.fn(() => false), setAirPlayAudioBackground: jest.fn(),
    getConnectionApproval: jest.fn(() => false), setConnectionApproval: jest.fn(),
    getNetworkRecovery: jest.fn(() => true), setNetworkRecovery: jest.fn(),
    getExperienceProfile: jest.fn(() => 'default'), setExperienceProfile: jest.fn()},
}));
afterEach(() => jest.clearAllMocks());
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
  fireEvent(screen.getByRole('radio', {name: 'Cinema'}), 'focus');
  expect(screen.getByRole('radio', {name: 'Padrão'}).props.accessibilityState.checked).toBe(true);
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
