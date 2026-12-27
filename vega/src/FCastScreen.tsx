/* eslint-disable @amazon-devices/kepler/sdl-package-version-check-imports -- OS 2.0 system video surface. */
import TvButton from './TvButton';
import RecordingButton from './RecordingButton';
import RelaySenderControls from './RelaySenderControls';
import ConnectionApprovalPrompt from './ConnectionApprovalPrompt';
import React, {useCallback, useEffect, useLayoutEffect, useRef, useState} from 'react';
import {AppState, StyleSheet, Text, View} from 'react-native';
import {KeplerVideoSurfaceView} from '@amazon-devices/react-native-w3cmedia';
import {useComponentInstance} from '@amazon-devices/react-native-kepler';
import {createCastV2Receiver} from './castV2Receiver';
import {createFCastReceiver} from './fcastReceiver';
import {createAirPlayReceiver, RelayView} from './airplayReceiver';
import {createDlnaReceiver, DlnaPhotoView} from './dlnaReceiver';
import type {ConnectionApprovalRequest} from './connectionApproval';
import {SubtitleButton, SubtitleCaption, SubtitleNotice, usePlaybackSubtitles} from './PlaybackSubtitles';
import type {PlaybackSnapshot} from './playbackSession';
import VideoViewport from './VideoViewport';
import {MAX_NETWORK_RETRIES} from './playbackSession';
import DlnaPhotoViewer from './DlnaPhotoViewer';
import DownloadButton from './DownloadButton';
import Network from './turbo-modules/BuzinNetwork';
import {useText} from './i18n/LocaleProvider';
import type {MirrorVideoMode} from './experienceProfiles';

type Protocol = 'fcast' | 'castv2' | 'airplay' | 'mirror' | 'relay' | 'dlna';

export default function FCastScreen({onBack, protocol = 'fcast', exitFullscreenRef}: {
  onBack: () => void;
  protocol?: Protocol;
  exitFullscreenRef?: React.MutableRefObject<(() => void) | null>;
}) {
  const t = useText();
  const component = useRef(useComponentInstance()).current;
  const titles: Record<Protocol, string> = {
    fcast: t('experimental', 'FCast v2'),
    castv2: t('experimental', 'Cast V2'),
    airplay: t('experimental', t('airplayUrl')),
    mirror: t('experimental', t('mirror')),
    relay: t('relayReceive'),
    dlna: t('experimental', 'DLNA'),
  };
  const receiver = useRef<(Pick<ReturnType<typeof createFCastReceiver>, 'attachSurface' | 'detachSurface' | 'togglePause' | 'stop'> &
    Partial<Pick<ReturnType<typeof createDlnaReceiver>, 'photoDisplayed' | 'navigatePhoto' | 'closePhoto' | 'answerApproval'>> &
    Partial<Pick<ReturnType<typeof createAirPlayReceiver>, 'getDownloadUrl'>>) | null>(null);
  const [port, setPort] = useState(46899);
  const [mirrorMode, setMirrorMode] = useState<MirrorVideoMode>();
  const [token, setToken] = useState<number | null>(null);
  const [snapshot, setSnapshot] = useState<PlaybackSnapshot | null>(null);
  const [photo, setPhoto] = useState<DlnaPhotoView | null>(null);
  const [approval, setApproval] = useState<ConnectionApprovalRequest | null>(null);
  const [listening, setListening] = useState(false);
  const [failed, setFailed] = useState(false);
  const [pin, setPin] = useState('');
  const [relay, setRelay] = useState<RelayView | null>(null);
  const [focus, setFocus] = useState('back');
  const [mediaSaving] = useState(() => Network.supportsMediaSaving());
  const [autoFullscreen] = useState(() => {
    if (protocol !== 'mirror') {return false;}
    try {return Network.getAirPlayAutoFullscreen();} catch {return true;}
  });
  const [allowNewSender] = useState(() => {
    if (protocol !== 'mirror') {return false;}
    try {return Network.getAllowNewAirPlaySender();} catch {return false;}
  });
  const [visiblePinToken, setVisiblePinToken] = useState<number | null>(null);
  const [fullscreenToken, setFullscreenToken] = useState<number | null>(null);
  const lastMirroringToken = useRef<number | null>(null);
  const mirrorPlaying = protocol === 'mirror' && token !== null && !failed &&
    (snapshot?.state === 'playing' || snapshot?.state === 'paused');
  const fullscreen = mirrorPlaying && !approval && token === fullscreenToken;
  const showPinControl = mirrorPlaying && allowNewSender && pin !== '' && !approval;
  const showActivePin = showPinControl && token === visiblePinToken;
  const exitFullscreen = useCallback(() => setFullscreenToken(null), []);
  useEffect(() => {
    if (!mirrorPlaying || approval) {
      exitFullscreen();
    } else if (snapshot?.state === 'playing' && lastMirroringToken.current !== token) {
      lastMirroringToken.current = token;
      if (autoFullscreen) {setFullscreenToken(token);}
    }
  }, [approval, autoFullscreen, exitFullscreen, mirrorPlaying, snapshot?.state, token]);
  useLayoutEffect(() => {
    if (!fullscreen || !exitFullscreenRef) {return;}
    exitFullscreenRef.current = exitFullscreen;
    return () => {exitFullscreenRef.current = null;};
  }, [exitFullscreen, exitFullscreenRef, fullscreen]);
  const movePhoto = useCallback((delta: -1 | 1) => receiver.current?.navigatePhoto?.(delta), []);
  const subtitleMedia = protocol !== 'mirror' && protocol !== 'relay' && !photo && snapshot && ['playing', 'paused'].includes(snapshot.state) ? token : null;
  const subtitles = usePlaybackSubtitles(subtitleMedia);
  useEffect(() => {
    try {
      const onFailure = () => setFailed(true);
      const onListening = (activePort?: number, mode?: MirrorVideoMode) => {
        setPort(activePort || 46899);
        setMirrorMode(mode);
        setListening(true);
      };
      receiver.current = protocol === 'fcast'
        ? createFCastReceiver(setToken, setSnapshot, onFailure, onListening, setApproval, component)
        : protocol === 'castv2'
        ? createCastV2Receiver(setToken, setSnapshot, onFailure, onListening, setApproval, component)
        : protocol === 'dlna'
        ? createDlnaReceiver(setToken, setSnapshot, onFailure, onListening, setPhoto, setApproval, component)
        : createAirPlayReceiver(setToken, setSnapshot, onFailure, onListening, protocol === 'relay' || protocol === 'mirror' ? protocol : 'url', setPin, setApproval, setRelay, component);
    } catch {
      setFailed(true);
    }
    const subscription = AppState.addEventListener('change', (state) => {
      if (state !== 'active') {
        onBack();
      }
    });
    return () => {
      subscription.remove();
      receiver.current?.stop();
      receiver.current = null;
    };
  }, [component, onBack, protocol]);
  return (
    <View style={[styles.screen, fullscreen && styles.fullscreenScreen]}>
      {!fullscreen && <Text style={styles.title}>{titles[protocol]}</Text>}
      {photo ? (
        <DlnaPhotoViewer
          photo={photo}
          state={snapshot?.state}
          blocked={!!approval}
          viewportStyle={styles.video}
          onMove={movePhoto}
          onClose={() => receiver.current?.closePhoto?.()}
          onDisplayed={(current, success) => receiver.current?.photoDisplayed?.(current, success)}
        />
      ) : token === null ? (
        <View style={styles.waiting}>
          {(protocol !== 'relay' || !listening || failed) && (
            <Text style={styles.details}>
              {failed
                ? t('receiverStartFailed')
                : listening
                ? t('waitingForMedia', port)
                : t('loading')}
            </Text>
          )}
          {protocol === 'relay' && relay ? (
            relay.phase === 'waiting' ? <>
              <Text style={styles.details}>{t('relayHelp')}</Text>
              <Text style={styles.pin}>{relay.address}</Text>
              <Text style={styles.pin}>{relay.code.match(/.{1,4}/g)?.join('-')}</Text>
            </> : (
              <Text style={styles.details}>
                {relay.phase === 'expired' ? t('relayExpired')
                  : relay.phase === 'error' ? t('relayInterrupted')
                  : relay.phase === 'ended' ? t('relayEnded')
                  : t('relayWaiting')}
              </Text>
            )
          ) : protocol !== 'relay' && <Text style={styles.details}>
            {protocol === 'fcast'
              ? t('fcastHelp')
              : protocol === 'castv2'
              ? t('castHelp')
              : protocol === 'mirror'
              ? t('mirrorHelp')
              : protocol === 'dlna'
              ? t('dlnaHelp')
              : t('airplayUrlHelp')}
          </Text>}
          {protocol === 'mirror' && listening && !failed && pin !== '' && (
            <Text style={styles.pin}>PIN {pin}</Text>
          )}
          {mirrorMode && listening && !failed && (
            <Text style={styles.details}>{t('mirrorAdvertisedMode', mirrorMode.width, mirrorMode.height, mirrorMode.fps)}</Text>
          )}
          <Text style={styles.details}>{t('receiverBackHelp')}</Text>
        </View>
      ) : (
        <VideoViewport style={fullscreen ? styles.fullscreenVideo : styles.video}>
          <KeplerVideoSurfaceView
            key={token}
            style={StyleSheet.absoluteFill}
            scalingmode="fit"
            onSurfaceViewCreated={(handle: string) =>
              receiver.current?.attachSurface(token, handle)
            }
            onSurfaceViewDestroyed={(handle: string) =>
              receiver.current?.detachSurface(token, handle)
            }
          />
          {subtitleMedia !== null && <SubtitleCaption text={subtitles.caption(snapshot?.seconds ?? 0)} />}
        </VideoViewport>
      )}
      {!photo && !fullscreen && <Text style={styles.details}>
        {snapshot
          ? `${
              snapshot.retryAttempt
                ? t('reconnecting', snapshot.retryAttempt, MAX_NETWORK_RETRIES)
                : snapshot.state === 'error'
                ? t('playbackFailed')
                : snapshot.state === 'loading'
                ? t('loading')
                : snapshot.state === 'paused'
                ? t('paused')
                : snapshot.state === 'ended'
                ? t('ended')
                : t('playing')
            } • ${snapshot.seconds.toFixed(1)} s`
          : ''}
      </Text>}
      {approval && (
        <ConnectionApprovalPrompt
          key={approval.id}
          request={approval}
          protocol={protocol === 'fcast' ? 'FCast' : protocol === 'castv2' ? 'Cast V2' : protocol === 'dlna' ? 'DLNA' : 'AirPlay'}
          onAnswer={(id, allow) => receiver.current?.answerApproval?.(id, allow)}
        />
      )}
      {protocol === 'mirror' && listening && !failed && (
        <View style={fullscreen && styles.hidden}>
          {showActivePin && <Text style={styles.activePin}>PIN {pin}</Text>}
          <View style={[styles.actions, styles.mirrorActions]}>
            <RelaySenderControls disabled={!!approval} />
            {showPinControl && (
              <TvButton role="button" onPress={() => setVisiblePinToken(showActivePin ? null : token)}
                onFocus={() => setFocus('showPin')} onBlur={() => setFocus('')}
                style={[styles.button, focus === 'showPin' && styles.focused]}>
                <Text style={styles.label}>{t(showActivePin ? 'hideAirPlayPin' : 'showAirPlayPin')}</Text>
              </TvButton>
            )}
          </View>
        </View>
      )}
      {subtitleMedia !== null && <SubtitleNotice link={subtitles.link} message={subtitles.message} />}
      <View style={[styles.actions, fullscreen && styles.hidden]}>
        {mediaSaving && protocol === 'mirror' && listening && !failed && <RecordingButton disabled={!!approval} />}
        {mediaSaving && protocol === 'airplay' && listening && !failed && (
          <DownloadButton
            blocked={!!approval}
            url={snapshot && ['playing', 'paused'].includes(snapshot.state) ? receiver.current?.getDownloadUrl?.() : undefined}
          />
        )}
        {subtitleMedia !== null && <SubtitleButton label={subtitles.label} onPress={subtitles.select} />}
        {mirrorPlaying && !approval && !fullscreen && (
          <TvButton role="button" onPress={() => setFullscreenToken(token)}
            onFocus={() => setFocus('fullscreen')} onBlur={() => setFocus('')}
            style={[styles.button, focus === 'fullscreen' && styles.focused]}>
            <Text style={styles.label}>{t('fullscreen')}</Text>
          </TvButton>
        )}
        {(token === null || protocol === 'mirror' || protocol === 'relay' ? ['back'] : ['pause', 'back']).map((id) => (
          <TvButton
            key={id}
            role="button"
            accessibilityHint={
              id === 'back'
                ? t('disableReceiver')
                : t('playPause')
            }
            hasTVPreferredFocus={id === 'back' && !approval}
            onFocus={() => setFocus(id)}
            onBlur={() => setFocus('')}
            onPress={
              id === 'back' ? onBack : () => receiver.current?.togglePause()
            }
            style={[styles.button, focus === id && styles.focused]}>
            <Text style={styles.label}>
              {id === 'back'
                ? t('audioDisable')
                : snapshot?.state === 'paused'
                ? t('resume')
                : t('pause')}
            </Text>
          </TvButton>
        ))}
      </View>
      {fullscreen && (
        <TvButton role="button" onPress={exitFullscreen} hasTVPreferredFocus
          onFocus={() => setFocus('exitFullscreen')} onBlur={() => setFocus('')}
          style={[styles.button, styles.exitFullscreen, focus === 'exitFullscreen' && styles.focused]}>
          <Text style={styles.label}>{t('exitFullscreen')}</Text>
        </TvButton>
      )}
    </View>
  );
}
const styles = StyleSheet.create({
  screen: {
    flex: 1,
    backgroundColor: '#081323',
    padding: 24,
    alignItems: 'center',
  },
  title: {color: 'white', fontSize: 26, marginBottom: 12},
  pin: {color: 'white', fontSize: 36, fontWeight: 'bold'},
  activePin: {color: 'white', fontSize: 28, fontWeight: 'bold', textAlign: 'center'},
  waiting: {flex: 1, maxWidth: 820, justifyContent: 'center', gap: 20},
  video: {width: '80%', flex: 1, backgroundColor: 'black'},
  fullscreenScreen: {backgroundColor: 'black', padding: 0},
  fullscreenVideo: {...StyleSheet.absoluteFillObject, backgroundColor: 'black'},
  hidden: {display: 'none'},
  details: {
    color: '#B7C9DD',
    fontSize: 20,
    textAlign: 'center',
    marginVertical: 10,
  },
  actions: {flexDirection: 'row', gap: 24},
  mirrorActions: {alignItems: 'center', flexWrap: 'wrap', justifyContent: 'center'},
  button: {
    paddingVertical: 10,
    paddingHorizontal: 28,
    borderWidth: 3,
    borderColor: 'transparent',
    borderRadius: 12,
    backgroundColor: '#18334F',
  },
  focused: {borderColor: '#69D8FF', backgroundColor: '#245578'},
  exitFullscreen: {position: 'absolute', right: 24, bottom: 24, zIndex: 2},
  label: {color: 'white', fontSize: 24},
});
