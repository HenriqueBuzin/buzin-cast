import React from 'react';
import {render} from '@testing-library/react-native';
import FCastScreen from '../src/FCastScreen';
import Network from '../src/turbo-modules/BuzinNetwork';

jest.mock('@amazon-devices/react-native-w3cmedia', () => ({KeplerVideoSurfaceView: () => null}));
jest.mock('@amazon-devices/react-native-kepler', () => ({useComponentInstance: () => undefined}));
jest.mock('../src/playbackSession', () => ({MAX_NETWORK_RETRIES: 3}));
jest.mock('../src/turbo-modules/BuzinNetwork', () => ({__esModule: true, default: {
  supportsMediaSaving: jest.fn(),
}}));
jest.mock('../src/airplayReceiver', () => ({
  createAirPlayReceiver: (_token: unknown, _state: unknown, _error: unknown, listening: (port: number) => void) => {
    listening(7000);
    return {stop: jest.fn()};
  },
}));
jest.mock('../src/RecordingButton', () => () => {
  const {Text} = jest.requireActual('react-native');
  return <Text>Iniciar gravação</Text>;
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
