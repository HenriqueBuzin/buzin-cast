import TvButton from './TvButton';
import React, {useCallback, useEffect, useLayoutEffect, useRef, useState} from 'react';
// eslint-disable-next-line @amazon-devices/kepler/sdl-package-version-check-imports -- Supported by both Vega React Native runtimes.
import {UserInputEventName, useAddUserInputListenerCallback} from '@amazon-devices/react-native-kepler';
import Network from './turbo-modules/BuzinNetwork';
import {getMediaReport} from './mediaCapabilities';
import PlaybackScreen from './PlaybackScreen';
import RecordingLibrary from './RecordingLibrary';
import FCastScreen from './FCastScreen';
import SettingsScreen from './SettingsScreen';
import MirrorVideoSettings from './MirrorVideoSettings';
import CalibrationScreen from './CalibrationScreen';
import AirPlayAudioScreen from './AirPlayAudioScreen';
import {LocaleProvider, useText} from './i18n/LocaleProvider';
import {
  Image,
  StyleSheet,
  Text,
  View,
} from 'react-native';

const receiverRows = [
  ['hub'],
  ['airplayVideo', 'airplayAudio'],
  ['airplay', 'dlna'],
  ['fcast', 'castv2'],
  ['relay'],
] as const;
type Receiver = typeof receiverRows[number][number];
type Page = 'home' | 'receivers' | 'status' | 'about' | 'media' | 'playback' | 'settings' | 'calibration' | 'mirrorSettings' | 'recordings' | 'recording' | 'downloads' | 'download' | Receiver;
const receivers = receiverRows.flat();
const menuItems = ['receivers', 'media', 'about', 'status', 'settings'];
const codecFields = [
  ['H.264', 'h264Decoders'], ['HEVC', 'hevcDecoders'], ['AAC', 'aacDecoders'],
] as const;
const networkFields = [
  'tcpLoopback', 'udpLoopback', 'wildcardBind', 'multicastMembership',
  'rtspParser', 'malformedRtspRejected', 'aesCtrVector',
] as const;

export default function App() {
  return <LocaleProvider><AppNavigation /></LocaleProvider>;
}

function AppNavigation() {
  const t = useText();
  const receiverLabels: Record<Receiver, string> = {
    hub: t('startReceiver') + ' · Buzin Cast',
    airplayVideo: t('mirror'), airplayAudio: t('airplayAudio'), airplay: t('airplayUrl'),
    dlna: 'DLNA', fcast: 'FCast', castv2: 'Cast V2', relay: t('relay'),
  };
  const [page, setPage] = useState<Page>(() => {
    try {
      if (Network.shouldRestoreAirPlayAudio()) {return 'airplayAudio';}
    } catch { /* Fall back to the configured startup page. */ }
    try {
      return Network.getAirPlayAutoStart() ? 'hub' : 'home';
    } catch {return 'home';}
  });
  const goHome = useCallback(() => setPage('home'), []);
  const goLibrary = useCallback(() => setPage('recordings'), []);
  const goDownloads = useCallback(() => setPage('downloads'), []);
  const goMedia = useCallback(() => setPage('media'), []);
  const [settingsFocus, setSettingsFocus] = useState<'save' | 'calibration' | 'mirrorSettings'>('save');
  const goSettings = useCallback(() => {
    setSettingsFocus('save');
    setPage('settings');
  }, []);
  const finishCalibration = useCallback(() => {
    setSettingsFocus('calibration');
    setPage('settings');
  }, []);
  const finishMirrorSettings = useCallback(() => {
    setSettingsFocus('mirrorSettings');
    setPage('settings');
  }, []);
  const goReceivers = useCallback(() => setPage('receivers'), []);
  const [savedVideo, setSavedVideo] = useState<{title: string; url: string}>();
  const [selected, setSelected] = useState('receivers');
  const [selectedReceiver, setSelectedReceiver] = useState<Receiver>(page === 'airplayAudio' ? page : 'hub');
  const [focused, setFocused] = useState('receivers');
  const [report, setReport] = useState<Record<typeof networkFields[number], boolean> | 'error' | null>(null);
  const [mediaReport, setMediaReport] = useState<Record<typeof codecFields[number][1], number> | 'error' | null>(null);
  const [mediaSaving] = useState(() => Network.supportsMediaSaving());
  const osVersion = page === 'about' ? Network.getVegaOsVersion() : '';
  const addInputListener = useAddUserInputListenerCallback();
  const currentPage = useRef(page);
  const exitVideoFullscreen = useRef<(() => void) | null>(null);
  const hubBack = useRef<(() => void) | null>(null);
  const pressedHubBack = useRef<(() => void) | null>(null);
  const closeMirrorValueEditor = useRef<(() => void) | null>(null);
  useLayoutEffect(() => {
    currentPage.current = page;
  }, [page]);

  useEffect(() => {
    // Share the root Back subscription across routes and calibration.
    const subscription = addInputListener(UserInputEventName.Back, ({phase}) => {
      const activePage = currentPage.current;
      // A video can end or be replaced while Back is held. Only release
      // the action that owned the key down, including the fullscreen editor.
      const hubAction = activePage === 'hub' ? exitVideoFullscreen.current ?? hubBack.current : null;
      if (phase === 'PRESSED' && !pressedHubBack.current) {pressedHubBack.current = hubAction;}
      if (phase === 'RELEASED' && (pressedHubBack.current || hubAction)) {
        const pressed = pressedHubBack.current;
        pressedHubBack.current = null;
        if (pressed && pressed === hubAction) {pressed();}
        return true;
      }
      if (activePage === 'home') {return false;}
      if (phase !== 'RELEASED') {return true;}
      if (exitVideoFullscreen.current) {
        exitVideoFullscreen.current();
        return true;
      }
      if (activePage === 'calibration') {
        finishCalibration();
      } else if (activePage === 'mirrorSettings') {
        const closeEditor = closeMirrorValueEditor.current;
        if (closeEditor) {closeEditor();}
        else {finishMirrorSettings();}
      } else if (receivers.some(id => id === activePage)) {
        goReceivers();
      } else if (activePage === 'download') {
        goDownloads();
      } else if (activePage === 'recording') {
        goLibrary();
      } else if (activePage === 'downloads' || activePage === 'recordings') {
        goMedia();
      } else {
        goHome();
      }
      return true;
    });
    return () => subscription.remove();
  }, [addInputListener, finishCalibration, finishMirrorSettings, goDownloads, goHome, goLibrary, goMedia, goReceivers]);

  if (page === 'calibration') {
    return <CalibrationScreen onBack={finishCalibration} />;
  }
  if (page === 'mirrorSettings') {
    return <MirrorVideoSettings onBack={finishMirrorSettings} closeEditorRef={closeMirrorValueEditor} />;
  }

  if (page === 'airplayAudio') {
    return <AirPlayAudioScreen onBack={goReceivers} />;
  }

  if (page === 'airplay') {
    return <FCastScreen exitFullscreenRef={exitVideoFullscreen} onBack={goReceivers} protocol="airplay" />;
  }
  if (page === 'hub') {
    return <FCastScreen exitFullscreenRef={exitVideoFullscreen} hubBackRef={hubBack} onBack={goReceivers} protocol="hub" />;
  }
  if (page === 'airplayVideo') {
    return <FCastScreen exitFullscreenRef={exitVideoFullscreen} onBack={goReceivers} protocol="mirror" />;
  }

  if (page === 'fcast') {
    return <FCastScreen exitFullscreenRef={exitVideoFullscreen} onBack={goReceivers} />;
  }
  if (page === 'relay') {
    return <FCastScreen exitFullscreenRef={exitVideoFullscreen} onBack={goReceivers} protocol="relay" />;
  }
  if (page === 'castv2') {
    return <FCastScreen exitFullscreenRef={exitVideoFullscreen} onBack={goReceivers} protocol="castv2" />;
  }
  if (page === 'dlna') {
    return <FCastScreen exitFullscreenRef={exitVideoFullscreen} onBack={goReceivers} protocol="dlna" />;
  }

  if (page === 'recordings' || page === 'downloads') {
    return <RecordingLibrary downloads={page === 'downloads'} onBack={goMedia} onPlay={(title, url) => {
      setSavedVideo({title, url});
      setPage(page === 'downloads' ? 'download' : 'recording');
    }} />;
  }
  if (page === 'recording' || page === 'download') {
    return <PlaybackScreen exitFullscreenRef={exitVideoFullscreen} onBack={page === 'download' ? goDownloads : goLibrary} recording={savedVideo} />;
  }
  if (page === 'playback') {
    return <PlaybackScreen exitFullscreenRef={exitVideoFullscreen} onBack={goHome} />;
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
        id === 'back' ? t('returnHome') : t('openPanel', label)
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
        <Text style={styles.title}>{t('receivers')}</Text>
        <Text style={styles.details}>{t('sameNetwork')}</Text>
        <View style={styles.receiverGrid}>
          {receiverRows.map((row, index) => (
            <View key={row[0]} style={styles.receiverRow}>
              {row.map(id => action(id, receiverLabels[id], () => {
                setSelectedReceiver(id);
                setPage(id);
              }, selectedReceiver === id))}
              {index === receiverRows.length - 1 && action('back', t('back'), goHome, false)}
            </View>
          ))}
        </View>
      </View>
    );
  }

  return (
    <View style={[styles.screen, page !== 'home' && styles.compactScreen]}>
      {page !== 'settings' && <Image
        accessible
        aria-label="Buzin Cast"
        source={require('./assets/buzin_banner.png')}
        resizeMode="contain"
        style={page === 'home' ? styles.logo : styles.compactLogo}
      />}
      {page === 'home' && (
        <>
          <Text style={styles.description}>{t('homeDescription')}</Text>
        </>
      )}
      <View key={page === 'home' ? 'home-menu' : 'page-menu'} style={styles.actions} aria-label={t('mainMenu')}>
          {action('receivers', t('receive'), goReceivers, false)}
          {action(
            'media',
            t('media'),
            () => {
              setPage('media');
              try {
                const result = JSON.parse(getMediaReport()) as Record<
                  string,
                  unknown
                >;
                if (
                  codecFields.some(
                    ([, key]) =>
                      !Number.isInteger(result[key]) || Number(result[key]) < 0,
                  )
                ) {
                  throw new Error('Invalid media capabilities');
                }
                setMediaReport(result as Record<typeof codecFields[number][1], number>);
              } catch {
                setMediaReport('error');
              }
            },
            false,
          )}
          {action('about', t('about'), () => setPage('about'), false)}
          {action('status', t('diagnostics'), () => setPage('status'), false)}
          {action('settings', t('settings'), goSettings, false)}
      </View>
      {page === 'settings' ? (
        <View style={styles.settings}>
          <SettingsScreen onBack={goHome} onCalibration={() => setPage('calibration')}
            onMirrorSettings={() => setPage('mirrorSettings')} preferredAction={settingsFocus} />
        </View>
      ) : page !== 'home' && (
        <View style={styles.panel}>
          <Text style={styles.panelTitle}>
            {page === 'status'
              ? t('networkDiagnostics')
              : page === 'media'
              ? t('mediaCapabilities')
              : t('about')}
          </Text>
          <Text style={styles.details}>
            {page === 'status'
              ? t('networkDiagnosticsHelp')
              : page === 'media'
              ? t('mediaCapabilitiesHelp')
              : t('aboutDetails', osVersion ? `Vega OS ${osVersion}` : 'Vega OS')}
          </Text>
          {page === 'status' &&
            action(
              'network',
              t('testNetwork'),
              () => {
                try {
                  const result = JSON.parse(Network.getReport()) as Record<
                    string,
                    unknown
                  >;
                  if (networkFields.some(key => typeof result[key] !== 'boolean')) {
                    throw new Error('Invalid network diagnostic');
                  }
                  setReport(result as Record<typeof networkFields[number], boolean>);
                } catch {
                  setReport('error');
                }
              },
              true,
            )}
          {page === 'status' && report && <Text style={styles.details}>
            {report === 'error' ? t('networkDiagnosticFailed') : [
              `${t('localTcp')}: ${report.tcpLoopback ? 'OK' : t('failed')} • ${t('localUdp')}: ${report.udpLoopback ? 'OK' : t('failed')}`,
              `${t('networkBind')}: ${report.wildcardBind ? 'OK' : t('failed')} • Multicast: ${report.multicastMembership ? 'OK' : t('failed')}`,
              `${t('rtspParser')}: ${report.rtspParser && report.malformedRtspRejected ? 'OK' : t('failed')} • AES-CTR: ${report.aesCtrVector ? 'OK' : t('failed')}`,
            ].join('\n')}
          </Text>}
          {page === 'media' && (
            <Text style={styles.details}>{mediaReport === 'error' ? t('mediaCapabilitiesFailed') :
              mediaReport && codecFields.map(([name, key]) => t('mediaCapabilitiesCount', name, mediaReport[key])).join('\n')}</Text>
          )}
          {page === 'media' &&
            action(
              'playback',
              t('testPlayback'),
              () => setPage('playback'),
              true,
            )}
          {page === 'media' && mediaSaving && action('recordings', t('recordings'), goLibrary, false)}
          {page === 'media' && mediaSaving && action('downloads', t('downloads'), goDownloads, false)}
          {action('back', t('back'), goHome, page === 'about')}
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
  receiverGrid: {width: '90%', maxWidth: 720, gap: 8, marginTop: 16},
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
