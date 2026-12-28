/* eslint-disable @amazon-devices/kepler/sdl-package-version-check-imports -- Exercise the actual OS 2.0 SDK configuration classes, mocking only native queries. */
import {
  AudioDecoderConfig,
  CodecMimeType,
  KeplerMediaDescriptor,
  VideoDecoderConfig,
} from '@amazon-devices/keplermediadescriptor';
import {getMediaReport, supportsHevcMode} from '../src/mediaCapabilities';
import {chooseMirrorVideoMode} from '../src/experienceProfiles';
import Network from '../src/turbo-modules/BuzinNetwork';

jest.mock(
  '@amazon-devices/keplermediadescriptor/dist/turbo-modules/KeplerMediaDescriptorTurboModule',
  () => ({__esModule: true, default: {}}),
);
jest.mock('../src/turbo-modules/BuzinNetwork', () => ({
  __esModule: true,
  default: {recordMediaCapabilities: jest.fn(() => 'saved report')},
}));

afterEach(() => {
  jest.restoreAllMocks();
  jest.clearAllMocks();
});

test('consulta os três MIME nos tipos corretos do SDK e preserva zero resultados', () => {
  const query = jest
    .spyOn(KeplerMediaDescriptor, 'queryMediaCapabilitiesSync')
    .mockReturnValueOnce(new Array(2))
    .mockReturnValueOnce([])
    .mockReturnValueOnce(new Array(1));
  expect(getMediaReport()).toBe('saved report');
  const configs = query.mock.calls.map(([config]) => config);
  expect(configs[0]).toBeInstanceOf(VideoDecoderConfig);
  expect(configs[1]).toBeInstanceOf(VideoDecoderConfig);
  expect(configs[2]).toBeInstanceOf(AudioDecoderConfig);
  expect(configs.map((config) => config.mediaFormat.mimeType)).toEqual([
    CodecMimeType.MIME_H264,
    CodecMimeType.MIME_HEVC,
    CodecMimeType.MIME_AAC,
  ]);
  expect(Network.recordMediaCapabilities).toHaveBeenCalledWith(2, 0, 1);
});

test('uma consulta interrompida não grava um relatório parcial de suporte', () => {
  jest
    .spyOn(KeplerMediaDescriptor, 'queryMediaCapabilitiesSync')
    .mockReturnValueOnce([])
    .mockImplementationOnce(() => {
      throw new Error('media service unavailable');
    });
  expect(getMediaReport).toThrow('media service unavailable');
  expect(Network.recordMediaCapabilities).not.toHaveBeenCalled();
});

test('consulta H.264 na ordem do perfil e recua quando o SDK não confirma o primeiro modo', () => {
  const query = jest.spyOn(KeplerMediaDescriptor, 'queryMediaCapabilitiesSync')
    .mockReturnValueOnce([]).mockReturnValueOnce(new Array(1));
  expect(chooseMirrorVideoMode('presentation')).toEqual({width: 1920, height: 1080, fps: 30});
  const configs = query.mock.calls.map(([config]) => config as VideoDecoderConfig);
  expect(configs.map(config => config.videoFormat.frameRate)).toEqual([60, 30]);
  expect(configs.map(config => config.videoFormat.resolution)).toEqual([
    {width: 1920, height: 1080}, {width: 1920, height: 1080},
  ]);
  expect(configs.every(config => config.mediaFormat.mimeType === CodecMimeType.MIME_H264)).toBe(true);
});

test('mantém o modo existente no Padrão e usa HD 30 sem resposta do SDK', () => {
  const query = jest.spyOn(KeplerMediaDescriptor, 'queryMediaCapabilitiesSync')
    .mockImplementation(() => {throw new Error('Media service unavailable');});
  expect(chooseMirrorVideoMode('default')).toEqual({width: 1920, height: 1080, fps: 30});
  expect(query).not.toHaveBeenCalled();
  expect(chooseMirrorVideoMode('games')).toEqual({width: 1280, height: 720, fps: 30});
});

test('só anuncia UHD quando a consulta H.264 confirma o modo e respeita o teto de FPS', () => {
  const requested = {width: 3840, height: 2160, fps: 48};
  const query = jest.spyOn(KeplerMediaDescriptor, 'queryMediaCapabilitiesSync').mockReturnValueOnce(new Array(1));
  expect(chooseMirrorVideoMode('default', requested)).toEqual(requested);
  query.mockReturnValue([]);
  expect(chooseMirrorVideoMode('default', requested)).toEqual({width: 1920, height: 1080, fps: 30});
  expect(chooseMirrorVideoMode('default', {width: 640, height: 360, fps: 24})).toEqual({width: 640, height: 360, fps: 24});
});

test('verifica HEVC com a resolução e a taxa do modo de espelhamento, sem usar apenas a lista de codecs', () => {
  const query = jest.spyOn(KeplerMediaDescriptor, 'queryMediaCapabilitiesSync')
    .mockReturnValueOnce([]).mockReturnValueOnce(new Array(1));
  expect(supportsHevcMode({width: 3840, height: 2160, fps: 60})).toBe(false);
  expect(supportsHevcMode({width: 1920, height: 1080, fps: 30})).toBe(true);
  const configs = query.mock.calls.map(([config]) => config as VideoDecoderConfig);
  expect(configs.every(config => config instanceof VideoDecoderConfig &&
    config.mediaFormat.mimeType === CodecMimeType.MIME_HEVC)).toBe(true);
  expect(configs.map(config => config.videoFormat.frameRate)).toEqual([60, 30]);
  expect(configs.map(config => config.videoFormat.resolution)).toEqual([
    {width: 3840, height: 2160}, {width: 1920, height: 1080},
  ]);
});
