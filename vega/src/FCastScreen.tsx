/* eslint-disable @amazon-devices/kepler/sdl-package-version-check-imports -- OS 2.0 system video surface. */
import {createReceiverHub, HubApproval, HubMedia, HubStatus, protocolNames} from './receiverHub';
import AirPlayHubMusic from './AirPlayHubMusic';
import ReceiverWelcome from './ReceiverWelcome';
import TvButton from './TvButton';
import RecordingButton from './RecordingButton';
import RelaySenderControls from './RelaySenderControls';
import ConnectionApprovalPrompt from './ConnectionApprovalPrompt';
import React, {useCallback, useEffect, useLayoutEffect, useRef, useState} from 'react';
import {AppState, StyleSheet, Text, View} from 'react-native';
import {useComponentInstance} from '@amazon-devices/react-native-kepler';
import {createCastV2Receiver} from './castV2Receiver';
import {createFCastReceiver} from './fcastReceiver';
import {createAirPlayReceiver, RelayView} from './airplayReceiver';
import {createDlnaReceiver, DlnaPhotoView} from './dlnaReceiver';
import type {ConnectionApprovalRequest} from './connectionApproval';
import {SubtitleButton, SubtitleNotice, usePlaybackSubtitles} from './PlaybackSubtitles';
import type {PlaybackSnapshot, VideoControls} from './playbackSession';
import VideoPlayerView from './VideoPlayerView';
import {MAX_NETWORK_RETRIES} from './playbackSession';
import DlnaPhotoViewer from './DlnaPhotoViewer';
import DownloadButton from './DownloadButton';
import Network from './turbo-modules/BuzinNetwork';
import {useText} from './i18n/LocaleProvider';
import {useBrandStyles} from './BrandTheme';
import type {BrandPalette} from './BrandTheme';
import type {MirrorVideoMode} from './experienceProfiles';

type Protocol = 'fcast' | 'castv2' | 'airplay' | 'mirror' | 'relay' | 'dlna';

export default function FCastScreen({onBack, protocol: requested = 'fcast', exitFullscreenRef, hubBackRef}: {
  onBack: () => void;
  protocol?: Protocol | 'hub';
  exitFullscreenRef?: React.MutableRefObject<(() => void) | null>;
  hubBackRef?: React.MutableRefObject<(() => void) | null>;
}) {
  const t = useText();
  const styles = useBrandStyles(createStyles);
  const [music, setMusic] = useState<number | null>(null);
  const [active, setActive] = useState<HubMedia | null>(null);
  const [status, setStatus] = useState<HubStatus>({});
  const [pending, setPending] = useState<HubApproval | null>(null);
  const combined = requested === 'hub';
  const protocol: Protocol = requested === 'hub' ? active ?? 'mirror' : requested;
  const component = useRef(useComponentInstance()).current;
  const titles: Record<Protocol, string> = {
    fcast: t('experimental', 'FCast v2'),
    castv2: t('experimental', 'Cast V2'),
    airplay: t('experimental', t('airplayUrl')),
    mirror: t('experimental', t('mirror')),
    relay: t('relayReceive'),
    dlna: t('experimental', 'DLNA'),
  };
  const receiver = useRef<({playbackControls?: VideoControls} &
    Pick<ReturnType<typeof createFCastReceiver>, 'attachSurface' | 'detachSurface' | 'togglePause' | 'stop'> &
    Partial<Pick<ReturnType<typeof createDlnaReceiver>, 'photoDisplayed' | 'navigatePhoto' | 'closePhoto' | 'answerApproval'>> &
    Partial<Pick<ReturnType<typeof createReceiverHub>, 'answerHubApproval' | 'setMusicForeground' | 'stopVideo'>> &
    Partial<Pick<ReturnType<typeof createAirPlayReceiver>, 'getDownloadUrl'>>) | null>(null);
  const [port, setPort] = useState(46899);
  const [mirrorMode, setMirrorMode] = useState<MirrorVideoMode>();
  const [token, setToken] = useState<number | null>(null);
  const [snapshot, setSnapshot] = useState<PlaybackSnapshot | null>(null);
  const [photo, setPhoto] = useState<DlnaPhotoView | null>(null);
  const [individualApproval, setApproval] = useState<ConnectionApprovalRequest | null>(null);
  const approval = pending ?? individualApproval;
  const [individualListening, setListening] = useState(false);
  const listening = combined ? status.mirror === 'ready' : individualListening;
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
  const playingVideo = token !== null && !photo && !failed &&
    (snapshot?.state === 'playing' || snapshot?.state === 'paused');
  const mirrorPlaying = protocol === 'mirror' && playingVideo;
  const fullscreen = playingVideo && !approval && token === fullscreenToken;
  const urlVideo = token !== null && protocol !== 'mirror' && protocol !== 'relay';
  const stopToken = combined && urlVideo && !approval && !fullscreen && !photo && music === null ? token : null;
  const localBack = useRef<(() => void) | null>(null);
  const hubBack = hubBackRef ?? localBack;
  const handleHubBack = useCallback(function back() {
    // A press from a removed control must never act on a replacement session.
    if (hubBack.current !== back) {return;}
    if (stopToken === null) {onBack();}
    else {receiver.current?.stopVideo?.(stopToken);}
  }, [hubBack, onBack, stopToken]);
  useLayoutEffect(() => {
    if (!combined) {return;}
    hubBack.current = handleHubBack;
    return () => {hubBack.current = null;};
  }, [combined, handleHubBack, hubBack]);
  const pinToken = photo ? -photo.token : music ?? token;
  const airPlayMedia = protocol === 'mirror' || protocol === 'airplay';
  const showPinControl = listening && pin !== '' && !approval && (airPlayMedia
    ? (playingVideo || music !== null) && allowNewSender
    : combined && pinToken !== null);
  const showActivePin = showPinControl && pinToken === visiblePinToken;
  const exitFullscreen = useCallback(() => setFullscreenToken(null), []);
  useEffect(() => {
    if (!playingVideo || approval) {
      exitFullscreen();
    } else if (mirrorPlaying && snapshot?.state === 'playing' && lastMirroringToken.current !== token) {
      lastMirroringToken.current = token;
      if (autoFullscreen) {setFullscreenToken(token);}
    }
  }, [approval, autoFullscreen, exitFullscreen, mirrorPlaying, playingVideo, snapshot?.state, token]);
  const movePhoto = useCallback((delta: -1 | 1) => receiver.current?.navigatePhoto?.(delta), []);
  const subtitleMedia = protocol !== 'mirror' && protocol !== 'relay' && !photo && snapshot && ['playing', 'paused'].includes(snapshot.state) ? token : null;
  const subtitles = usePlaybackSubtitles(subtitleMedia);
  useEffect(() => {
    let foreground = true;
    let closed = false;
    let backgroundMusic = false;
    if (requested === 'hub') {
      try {backgroundMusic = Network.getAirPlayAudioBackground();} catch { /* Default to closing on Home. */ }
    }
    const stop = () => {
      closed = true;
      const current = receiver.current;
      receiver.current = null;
      current?.stop();
    };
    const leave = () => {
      if (closed) {return;}
      try {stop();} finally {onBack();}
    };
    try {
      const onFailure = () => setFailed(true);
      const onListening = (activePort?: number, mode?: MirrorVideoMode) => {
        setPort(activePort || 46899);
        setMirrorMode(mode);
        setListening(true);
      };
      receiver.current = requested === 'hub'
        ? createReceiverHub({
          status: setStatus, active: setActive, ready: setToken, change: setSnapshot,
          photo: setPhoto, pin: setPin, approval: setPending, failure: onFailure,
          music(value) {
            if (closed) {return;}
            setMusic(value);
            if (value === null && !foreground) {leave();}
          },
        }, component)
        : requested === 'fcast'
        ? createFCastReceiver(setToken, setSnapshot, onFailure, onListening, setApproval, component)
        : requested === 'castv2'
        ? createCastV2Receiver(setToken, setSnapshot, onFailure, onListening, setApproval, component)
        : requested === 'dlna'
        ? createDlnaReceiver(setToken, setSnapshot, onFailure, onListening, setPhoto, setApproval, component)
        : createAirPlayReceiver(setToken, setSnapshot, onFailure, onListening, requested === 'relay' || requested === 'mirror' ? requested : 'url', setPin, setApproval, setRelay, component);
    } catch {
      setFailed(true);
    }
    const subscription = AppState.addEventListener('change', (state) => {
      const next = state === 'active';
      if (closed || next === foreground) {return;}
      foreground = next;
      if (backgroundMusic) {
        try {
          if (receiver.current?.setMusicForeground?.(foreground)) {return;}
        } catch { /* A failed transition must not leave a hidden receiver running. */ }
      }
      leave();
    });
    return () => {
      subscription.remove();
      if (!closed) {stop();}
    };
  }, [component, onBack, requested]);
  const welcome = combined && !photo && token === null && music === null;
  const fullscreenButton = playingVideo && !approval && !fullscreen && (
    <TvButton role="button" onPress={() => setFullscreenToken(token)}
      onFocus={() => setFocus('fullscreen')} onBlur={() => setFocus('')}
      style={[styles.button, focus === 'fullscreen' && styles.focused]}>
      <Text style={styles.label}>{t('fullscreen')}</Text>
    </TvButton>
  );
  return (
    <View style={[styles.screen, fullscreen && styles.fullscreenScreen]}>
      {!fullscreen && !welcome && <Text style={styles.title}>
        {music !== null ? t('airplayAudio') : titles[protocol]}
      </Text>}
      {music !== null ? (
        <AirPlayHubMusic key={music} component={component} blocked={!!approval} />
      ) : photo ? (
        <DlnaPhotoViewer
          photo={photo}
          state={snapshot?.state}
          blocked={!!approval}
          viewportStyle={styles.video}
          onMove={movePhoto}
          onClose={() => receiver.current?.closePhoto?.()}
          onDisplayed={(current, success) => receiver.current?.photoDisplayed?.(current, success)}
        />
      ) : welcome ? (
        <ReceiverWelcome status={status} failed={failed} pin={pin} approving={!!approval} />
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
        <VideoPlayerView
          key={token}
          ready
          onCreated={handle => receiver.current?.attachSurface(token, handle)}
          onDestroyed={handle => receiver.current?.detachSurface(token, handle)}
          caption={subtitleMedia !== null ? subtitles.caption(snapshot?.seconds ?? 0) : undefined}
          fullscreen={fullscreen ? {
            snapshot, exitFullscreenRef, controls: receiver.current?.playbackControls,
            onTogglePause: () => receiver.current?.togglePause(), onExit: exitFullscreen,
          } : undefined}
        />
      )}
      {music === null && !photo && !fullscreen && !welcome && <Text style={styles.details}>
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
      {welcome && snapshot?.state === 'error' && <Text style={styles.details}>{t('playbackFailed')}</Text>}
      {approval && (
        <ConnectionApprovalPrompt
          key={(pending?.protocol ?? protocol) + '-' + approval.id}
          request={approval}
          protocol={pending ? protocolNames[pending.protocol] : protocol === 'fcast' ? 'FCast' : protocol === 'castv2' ? 'Cast V2' : protocol === 'dlna' ? 'DLNA' : 'AirPlay'}
          onAnswer={(id, allow) => pending
            ? receiver.current?.answerHubApproval?.(pending, allow)
            : receiver.current?.answerApproval?.(id, allow)}
        />
      )}
      {(protocol === 'mirror' || showPinControl) && listening && !failed && (
        <View style={fullscreen && styles.hidden}>
          {showActivePin && <Text style={styles.activePin}>PIN {pin}</Text>}
          <View style={[styles.actions, styles.mirrorActions]}>
            {protocol === 'mirror' && music === null && !welcome && <RelaySenderControls disabled={!!approval} />}
            {showPinControl && (
              <TvButton role="button" onPress={() => setVisiblePinToken(showActivePin ? null : pinToken)}
                onFocus={() => setFocus('showPin')} onBlur={() => setFocus('')}
                style={[styles.button, focus === 'showPin' && styles.focused]}>
                <Text style={styles.label}>{t(showActivePin ? 'hideAirPlayPin' : 'showAirPlayPin')}</Text>
              </TvButton>
            )}
          </View>
        </View>
      )}
      {!fullscreen && subtitleMedia !== null && <SubtitleNotice link={subtitles.link} message={subtitles.message} />}
      <View style={[styles.actions, fullscreen && styles.hidden]}>
        {welcome && listening && !failed && !approval && <RelaySenderControls disabled={false} />}
        {music === null && mediaSaving && protocol === 'mirror' && listening && !failed && <RecordingButton disabled={!!approval} />}
        {mediaSaving && protocol === 'airplay' && listening && !failed && (
          <DownloadButton
            blocked={!!approval}
            url={snapshot && ['playing', 'paused'].includes(snapshot.state) ? receiver.current?.getDownloadUrl?.() : undefined}
          />
        )}
        {subtitleMedia !== null && <SubtitleButton label={subtitles.label} onPress={subtitles.select} />}
        {mirrorPlaying && fullscreenButton}
        {urlVideo && (
          <TvButton role="button" accessibilityHint={t('playPause')}
            onFocus={() => setFocus('pause')} onBlur={() => setFocus('')}
            onPress={() => receiver.current?.togglePause()}
            style={[styles.button, focus === 'pause' && styles.focused]}>
            <Text style={styles.label}>{t(snapshot?.state === 'paused' ? 'resume' : 'pause')}</Text>
          </TvButton>
        )}
        <TvButton key={stopToken === null ? 'back' : `stop-video-${stopToken}`} role="button"
          testID={stopToken === null ? undefined : 'hub-stop-video'}
          accessibilityHint={t(stopToken === null ? 'disableReceiver' : 'stopVideoHint')}
          hasTVPreferredFocus={!approval && !fullscreen}
          onFocus={() => setFocus('back')} onBlur={() => setFocus('')}
          onPress={combined ? handleHubBack : onBack}
          style={[styles.button, focus === 'back' && styles.focused]}>
          <Text style={styles.label}>
            {t(stopToken !== null ? 'stopVideo' : combined ? 'stopReceiver' : 'audioDisable')}
          </Text>
        </TvButton>
        {!mirrorPlaying && fullscreenButton}
      </View>
    </View>
  );
}
const createStyles = (palette: BrandPalette) => StyleSheet.create({
  screen: {
    flex: 1,
    backgroundColor: palette.background,
    padding: 24,
    alignItems: 'center',
  },
  title: {color: palette.text, fontSize: 26, marginBottom: 12},
  pin: {color: palette.text, fontSize: 36, fontWeight: 'bold'},
  activePin: {color: palette.text, fontSize: 28, fontWeight: 'bold', textAlign: 'center'},
  waiting: {flex: 1, maxWidth: 820, justifyContent: 'center', gap: 20},
  video: {width: '80%', flex: 1, backgroundColor: 'black'},
  fullscreenScreen: {backgroundColor: 'black', padding: 0},
  hidden: {display: 'none'},
  details: {
    color: palette.muted,
    fontSize: 20,
    textAlign: 'center',
    marginVertical: 10,
  },
  actions: {flexDirection: 'row', gap: 10, maxWidth: '100%', alignItems: 'center', justifyContent: 'center'},
  mirrorActions: {alignItems: 'center', flexWrap: 'wrap', justifyContent: 'center'},
  button: {
    flexShrink: 1,
    paddingVertical: 10,
    paddingHorizontal: 12,
    borderWidth: 3,
    borderColor: 'transparent',
    borderRadius: 12,
    backgroundColor: palette.button,
  },
  focused: {borderColor: palette.accent, backgroundColor: palette.selected},
  label: {color: palette.text, fontSize: 20, textAlign: 'center'},
});
