import TvButton from './TvButton';
import React, {useCallback, useEffect, useState} from 'react';
import Network from './turbo-modules/BuzinNetwork';
import {getMediaReport} from './mediaCapabilities';
import PlaybackScreen from './PlaybackScreen';
import RecordingLibrary from './RecordingLibrary';
import FCastScreen from './FCastScreen';
import SettingsScreen from './SettingsScreen';
import CalibrationScreen from './CalibrationScreen';
import AirPlayAudioScreen from './AirPlayAudioScreen';
import {
  BackHandler,
  Image,
  StyleSheet,
  Text,
  View,
} from 'react-native';

const receiverRows = [
  [['airplayVideo', 'Espelhamento AirPlay'], ['airplayAudio', 'Áudio AirPlay']],
  [['airplay', 'AirPlay por URL'], ['dlna', 'DLNA']],
  [['fcast', 'FCast'], ['castv2', 'Cast V2']],
  [['relay', 'Retransmissão Buzin']],
] as const;
type Receiver = typeof receiverRows[number][number][0];
const receivers = receiverRows.flat();
const menuItems = ['receivers', 'media', 'about', 'status', 'settings'];

export default function App() {
  const [page, setPage] = useState<
    'home' | 'receivers' | 'status' | 'about' | 'media' | 'playback' | 'settings' | 'calibration' | 'recordings' | 'recording' | 'downloads' | 'download' | Receiver
  >('home');
  const goHome = useCallback(() => setPage('home'), []);
  const goLibrary = useCallback(() => setPage('recordings'), []);
  const goDownloads = useCallback(() => setPage('downloads'), []);
  const goMedia = useCallback(() => setPage('media'), []);
  const goSettings = useCallback(() => setPage('settings'), []);
  const goReceivers = useCallback(() => setPage('receivers'), []);
  const [savedVideo, setSavedVideo] = useState<{title: string; url: string}>();
  const [selected, setSelected] = useState('receivers');
  const [selectedReceiver, setSelectedReceiver] = useState<Receiver>('airplayVideo');
  const [focused, setFocused] = useState('receivers');
  const [report, setReport] = useState('');
  const [mediaReport, setMediaReport] = useState('');
  const [mediaSaving] = useState(() => Network.supportsMediaSaving());

  useEffect(() => {
    const subscription = BackHandler.addEventListener(
      'hardwareBackPress',
      () => {
        if (page === 'home') {
          return false;
        }
        if (page === 'calibration') {
          goSettings();
        } else if (receivers.some(([id]) => id === page)) {
          goReceivers();
        } else if (page === 'download') {
          goDownloads();
        } else if (page === 'recording') {
          goLibrary();
        } else if (page === 'downloads' || page === 'recordings') {
          goMedia();
        } else {
          goHome();
        }
        return true;
      },
    );
    return () => subscription.remove();
  }, [goDownloads, goHome, goLibrary, goMedia, goReceivers, goSettings, page]);

  if (page === 'calibration') {
    return <CalibrationScreen onBack={goSettings} />;
  }

  if (page === 'airplayAudio') {
    return <AirPlayAudioScreen onBack={goReceivers} />;
  }

  if (page === 'airplay') {
    return <FCastScreen onBack={goReceivers} protocol="airplay" />;
  }
  if (page === 'airplayVideo') {
    return <FCastScreen onBack={goReceivers} protocol="mirror" />;
  }

  if (page === 'fcast') {
    return <FCastScreen onBack={goReceivers} />;
  }
  if (page === 'relay') {
    return <FCastScreen onBack={goReceivers} protocol="relay" />;
  }
  if (page === 'castv2') {
    return <FCastScreen onBack={goReceivers} protocol="castv2" />;
  }
  if (page === 'dlna') {
    return <FCastScreen onBack={goReceivers} protocol="dlna" />;
  }

  if (page === 'recordings' || page === 'downloads') {
    return <RecordingLibrary downloads={page === 'downloads'} onBack={goMedia} onPlay={(title, url) => {
      setSavedVideo({title, url});
      setPage(page === 'downloads' ? 'download' : 'recording');
    }} />;
  }
  if (page === 'recording' || page === 'download') {
    return <PlaybackScreen onBack={page === 'download' ? goDownloads : goLibrary} recording={savedVideo} />;
  }
  if (page === 'playback') {
    return <PlaybackScreen onBack={goHome} />;
  }

  const action = (
    id: string,
    label: string,
    onPress: () => void,
    preferred: boolean,
  ) => (
    <TvButton
      key={id}
      role="button"
      accessibilityHint={
        id === 'back' ? 'Retorna à tela inicial' : `Abre ${label}`
      }
      accessibilityState={menuItems.includes(id) ? {selected: selected === id} :
        page === 'receivers' && id !== 'back' ? {selected: selectedReceiver === id} : undefined}
      hasTVPreferredFocus={page === 'home' ? selected === id : preferred}
      onFocus={() => setFocused(id)}
      onBlur={() => setFocused((current) => current === id ? '' : current)}
      onPress={() => {
        if (menuItems.includes(id)) {setSelected(id);}
        onPress();
      }}
      style={[
        styles.button,
        page !== 'home' && styles.compactButton,
        menuItems.includes(id) && styles.menuButton,
        page === 'receivers' && styles.receiverButton,
        (selected === id || (page === 'receivers' && selectedReceiver === id)) && styles.selected,
        focused === id && styles.focused,
      ]}>
      <Text style={[styles.buttonLabel, menuItems.includes(id) && styles.menuLabel]}>{label}</Text>
    </TvButton>
  );

  if (page === 'receivers') {
    return (
      <View style={[styles.screen, styles.compactScreen]}>
        <Text style={styles.title}>Receber transmissão</Text>
        <Text style={styles.details}>Conecte os dois dispositivos à mesma rede.</Text>
        <View style={styles.receiverGrid}>
          {receiverRows.map((row, index) => (
            <View key={row[0][0]} style={styles.receiverRow}>
              {row.map(([id, label]) => action(id, label, () => {
                setSelectedReceiver(id);
                setPage(id);
              }, selectedReceiver === id))}
              {index === receiverRows.length - 1 && action('back', 'Voltar', goHome, false)}
            </View>
          ))}
        </View>
      </View>
    );
  }

  return (
    <View style={[styles.screen, page !== 'home' && styles.compactScreen]}>
      <Image
        accessible
        aria-label="Buzin Cast"
        source={require('./assets/buzin_banner.png')}
        resizeMode="contain"
        style={page === 'home' ? styles.logo : styles.compactLogo}
      />
      {page === 'home' && (
        <>
          <Text style={styles.description}>Receba mídia de outro dispositivo na mesma rede.</Text>
        </>
      )}
      <View key={page === 'home' ? 'home-menu' : 'page-menu'} style={styles.actions} aria-label="Menu principal">
          {action('receivers', 'Receber', goReceivers, false)}
          {action(
            'media',
            'Mídia',
            () => {
              setPage('media');
              try {
                const result = JSON.parse(getMediaReport()) as Record<
                  string,
                  unknown
                >;
                const fields = [
                  ['H.264', 'h264Decoders'],
                  ['HEVC', 'hevcDecoders'],
                  ['AAC', 'aacDecoders'],
                ];
                if (
                  fields.some(
                    ([, key]) =>
                      !Number.isInteger(result[key]) || Number(result[key]) < 0,
                  )
                ) {
                  throw new Error('Invalid media capabilities');
                }
                setMediaReport(
                  fields
                    .map(
                      ([name, key]) =>
                        `${name}: ${result[key]} resultado(s) informado(s)`,
                    )
                    .join('\n'),
                );
              } catch {
                setMediaReport(
                  'Não foi possível consultar os codecs neste dispositivo.',
                );
              }
            },
            false,
          )}
          {action('about', 'Sobre', () => setPage('about'), false)}
          {action('status', 'Diagnóstico', () => setPage('status'), false)}
          {action('settings', 'Configurações', goSettings, false)}
      </View>
      {page === 'settings' ? (
        <View style={styles.settings}>
          <SettingsScreen onBack={goHome} onCalibration={() => setPage('calibration')} />
        </View>
      ) : page !== 'home' && (
        <View style={styles.panel}>
          <Text style={styles.panelTitle}>
            {page === 'status'
              ? 'Diagnóstico de rede'
              : page === 'media'
              ? 'Capacidades de mídia'
              : 'Sobre'}
          </Text>
          <Text style={styles.details}>
            {page === 'status'
              ? 'Verifique os sockets locais, o multicast e o transporte AirPlay.'
              : page === 'media'
              ? 'Resultados da consulta ao Vega. Zero pode indicar ausência de suporte ou falha da consulta. Use a amostra para testar a reprodução.'
              : 'Buzin Cast 0.6.0 • Vega OS 2.0 • Henrique Buzin. Validação de recepção em aparelho físico pendente.'}
          </Text>
          {page === 'status' &&
            action(
              'network',
              'Testar rede local',
              () => {
                try {
                  const result = JSON.parse(Network.getReport()) as Record<
                    string,
                    unknown
                  >;
                  const keys = [
                    'tcpLoopback',
                    'udpLoopback',
                    'wildcardBind',
                    'multicastMembership',
                    'rtspParser',
                    'malformedRtspRejected',
                    'aesCtrVector',
                  ];
                  if (keys.some((key) => typeof result[key] !== 'boolean')) {
                    throw new Error('Invalid network diagnostic');
                  }
                  const state = (key: string) =>
                    result[key] ? 'OK' : 'Falhou';
                  setReport(
                    `TCP local: ${state('tcpLoopback')} • UDP local: ${state(
                      'udpLoopback',
                    )}\nBind de rede: ${state(
                      'wildcardBind',
                    )} • Multicast: ${state(
                      'multicastMembership',
                    )}\nParser RTSP: ${
                      result.rtspParser && result.malformedRtspRejected
                        ? 'OK'
                        : 'Falhou'
                    } • AES-CTR: ${state('aesCtrVector')}`,
                  );
                } catch {
                  setReport('Falha no diagnóstico nativo. Tente novamente.');
                }
              },
              true,
            )}
          {page === 'status' && <Text style={styles.details}>{report}</Text>}
          {page === 'media' && (
            <Text style={styles.details}>{mediaReport}</Text>
          )}
          {page === 'media' &&
            action(
              'playback',
              'Testar reprodução',
              () => setPage('playback'),
              true,
            )}
          {page === 'media' && mediaSaving && action('recordings', 'Biblioteca de gravações', goLibrary, false)}
          {page === 'media' && mediaSaving && action('downloads', 'Biblioteca de downloads', goDownloads, false)}
          {action('back', 'Voltar', goHome, page === 'about')}
        </View>
      )}
    </View>
  );
}

const styles = StyleSheet.create({
  screen: {
    flex: 1,
    alignItems: 'center',
    justifyContent: 'center',
    backgroundColor: '#081323',
    padding: 48,
  },
  compactScreen: {padding: 24},
  settings: {flex: 1, width: '100%'},
  compactLogo: {width: 160, height: 90, marginBottom: 12},
  compactButton: {paddingVertical: 10},
  actions: {flexDirection: 'row', flexWrap: 'wrap', justifyContent: 'center', marginTop: 24, gap: 12},
  button: {
    backgroundColor: '#18334F',
    borderColor: 'transparent',
    borderWidth: 3,
    borderRadius: 12,
    paddingHorizontal: 28,
    paddingVertical: 16,
  },
  selected: {borderColor: '#69D8FF'},
  focused: {borderColor: '#69D8FF', backgroundColor: '#245578'},
  buttonLabel: {color: '#FFFFFF', fontSize: 24},
  menuButton: {paddingHorizontal: 16},
  menuLabel: {fontSize: 20},
  receiverGrid: {width: '90%', maxWidth: 720, gap: 10, marginTop: 28},
  receiverRow: {flexDirection: 'row', gap: 12},
  receiverButton: {flex: 1, alignItems: 'center', justifyContent: 'center', paddingHorizontal: 12, minHeight: 52},
  panel: {marginTop: 16, maxWidth: 820, alignItems: 'center', gap: 12},
  panelTitle: {color: '#FFFFFF', fontSize: 28},
  details: {
    color: '#B7C9DD',
    fontSize: 20,
    lineHeight: 26,
    textAlign: 'center',
  },
  logo: {width: 320, height: 180, marginBottom: 24},
  title: {color: '#FFFFFF', fontSize: 32, fontWeight: '600'},
  description: {color: '#B7C9DD', fontSize: 22, marginTop: 12},
});
