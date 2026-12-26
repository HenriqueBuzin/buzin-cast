import React, {useEffect, useMemo, useRef, useState} from 'react';
import {AppState, Image, StyleSheet, Text, View} from 'react-native';
// eslint-disable-next-line @amazon-devices/kepler/sdl-package-version-check-imports -- Available in both Vega React Native runtimes.
import {useComponentInstance} from '@amazon-devices/react-native-kepler';
import Network from './turbo-modules/BuzinNetwork';
import TvButton from './TvButton';
import {useText} from './i18n/LocaleProvider';
import ConnectionApprovalPrompt from './ConnectionApprovalPrompt';
import type {ConnectionApprovalRequest} from './connectionApproval';
import {updateNowPlaying} from './airPlayNowPlaying';
import type {NowPlaying} from './airPlayNowPlaying';
import {createAirPlayMediaControls} from './airPlayMediaControls';
import type {AirPlayAudioPhase} from './airPlayMediaControls';

type Snapshot = {
  phase: AirPlayAudioPhase;
  seconds: number;
  advertising?: boolean;
  remoteReady?: boolean;
  remoteSession?: number;
  remoteFailed?: boolean;
};

const controls = [
  {action: 'previtem', label: 'audioPrevious'},
  {action: 'play', label: 'play'},
  {action: 'pause', label: 'pause'},
  {action: 'nextitem', label: 'audioNext'},
  {action: 'volumedown', symbol: '−', label: 'volumeDown'},
  {action: 'volumeup', symbol: '+', label: 'volumeUp'},
] as const;

function clock(value: number) {
  const seconds = Math.floor(value);
  return `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, '0')}`;
}

export default function AirPlayAudioScreen({onBack}: {onBack: () => void}) {
  const t = useText();
  const [port, setPort] = useState(0);
  const [focus, setFocus] = useState(true);
  const [approval, setApproval] = useState<ConnectionApprovalRequest | null>(null);
  const [backgroundEnabled] = useState(() => {
    try {return Network.getAirPlayAudioBackground();} catch {return false;}
  });
  const [snapshot, setSnapshot] = useState<Snapshot>({phase: 'waiting', seconds: 0});
  const [track, setTrack] = useState<NowPlaying>({});
  const [remoteFocus, setRemoteFocus] = useState<string | null>(null);
  const [queueFailed, setQueueFailed] = useState(false);
  const component = useRef(useComponentInstance()).current;
  const mediaControls = useMemo(() => createAirPlayMediaControls(component), [component]);
  useEffect(() => {
    let stopped = false;
    let started = false;
    let poll: ReturnType<typeof setInterval> | undefined;
    const stop = () => {
      if (stopped) {return;}
      stopped = true;
      if (poll) {clearInterval(poll);}
      if (started) {Network.stopAirPlayAudio();}
    };
    try {
      setTrack({});
      const listeningPort = Network.startAirPlayAudio();
      started = true;
      setPort(listeningPort);
      poll = setInterval(() => {
        try {
          const inbox = Network.pollAirPlayApproval();
          if (inbox) {setApproval(JSON.parse(inbox).approval as ConnectionApprovalRequest | null);}
          const state = JSON.parse(Network.getAirPlayAudioState()) as Snapshot;
          if (!['waiting', 'preparing', 'playing', 'stopped', 'error'].includes(state.phase) ||
              !Number.isFinite(state.seconds) || state.seconds < 0) {throw new Error('Invalid audio observation');}
          setSnapshot(state);
          if (!state.remoteReady) {setQueueFailed(false); setRemoteFocus(null);}
          if (state.phase === 'error') {setApproval(null); stop(); return;}
          const update = Network.pollAirPlayNowPlaying();
          if (update) {setTrack(current => updateNowPlaying(current, update));}
        } catch {
          setApproval(null);
          setSnapshot({phase: 'error', seconds: 0});
          try {stop();} catch { /* the error remains visible */ }
        }
      }, 250);
    } catch {
      setSnapshot({phase: 'error', seconds: 0});
      try {stop();} catch { /* the error remains visible */ }
    }
    const subscription = AppState.addEventListener('change', (state) => {
      if (stopped) {return;}
      if (!backgroundEnabled) {
        if (state !== 'active') {onBack();}
        return;
      }
      const foreground = state === 'active';
      if (!foreground) {setApproval(null);}
      try {Network.setAirPlayAudioForeground(foreground);}
      catch {onBack();}
    });
    return () => {
      subscription.remove();
      try {stop();} catch { /* native error is observable in the sandbox report */ }
    };
  }, [backgroundEnabled, onBack]);
  const trackVisible = snapshot.phase !== 'error' && !!(track.title || track.artist || track.album || track.artwork || track.progress);
  const remoteVisible = snapshot.remoteReady === true && !approval && snapshot.phase !== 'error';
  const mediaSession = remoteVisible ? snapshot.remoteSession : undefined;
  useEffect(() => () => mediaControls.clear(), [mediaControls]);
  useEffect(() => {
    mediaControls.update(mediaSession, snapshot.phase, track);
  }, [mediaControls, mediaSession, snapshot.phase, track]);
  return (
    <View style={[styles.screen, remoteVisible && styles.withControls]}>
      <Text style={styles.title}>{t('experimental', t('airplayAudio'))}</Text>
      {port > 0 && snapshot.phase !== 'error' && (
        <Text style={styles.details}>
          {snapshot.advertising
            ? t('audioInstructions')
            : t('audioManual', port)}
        </Text>
      )}
      {!trackVisible && <Text style={styles.details}>{t('audioCodecs')}</Text>}
      {trackVisible && (
        <View style={styles.nowPlaying}>
          {track.artwork && <Image source={track.artwork} style={styles.artwork} resizeMode="contain" aria-label={t('audioCover')} />}
          <View style={styles.track}>
            <Text style={styles.trackTitle} numberOfLines={2}>{track.title || t('audioUnknown')}</Text>
            {!!track.artist && <Text style={styles.details} numberOfLines={1}>{track.artist}</Text>}
            {!!track.album && <Text style={styles.details} numberOfLines={1}>{track.album}</Text>}
            {track.progress && <Text style={styles.details}>{clock(track.progress.elapsed)} / {clock(track.progress.duration)}</Text>}
          </View>
        </View>
      )}
      <Text style={styles.status} aria-live="polite">
        {snapshot.phase === 'error' ? t('audioError')
          : snapshot.phase === 'playing' ? t('audioPlaying', snapshot.seconds.toFixed(1))
          : snapshot.phase === 'preparing' ? t('audioPreparing') : t('audioWaiting')}
      </Text>
      {remoteVisible && (
        <View style={styles.controls}>
          {controls.map(control => (
            <TvButton key={control.action} role="button"
              accessibilityLabel={t(control.label)}
              onFocus={() => setRemoteFocus(control.action)}
              onBlur={() => setRemoteFocus(current => current === control.action ? null : current)}
              onPress={() => {
                try {setQueueFailed(!Network.sendAirPlayAudioCommand(control.action));}
                catch {setQueueFailed(true);}
              }}
              style={[styles.control, remoteFocus === control.action && styles.focused]}>
              <Text style={styles.controlLabel}>{'symbol' in control ? `${t('volume')} ${control.symbol}` : t(control.label)}</Text>
            </TvButton>
          ))}
        </View>
      )}
      {remoteVisible && (snapshot.remoteFailed || queueFailed) && (
        <Text style={styles.details} aria-live="polite">{t('audioControlFailed')}</Text>
      )}
      {approval && (
        <ConnectionApprovalPrompt key={approval.id} request={approval} protocol="AirPlay"
          onAnswer={(id, allow) => Network.answerAirPlayApproval(id, allow)} />
      )}
      <TvButton role="button" hasTVPreferredFocus={!approval && !remoteVisible} accessibilityHint={t('disableReceiver')}
        onPress={onBack} onFocus={() => setFocus(true)} onBlur={() => setFocus(false)}
        style={[styles.button, focus && styles.focused]}>
        <Text style={styles.label}>{t('audioDisable')}</Text>
      </TvButton>
    </View>
  );
}
const styles = StyleSheet.create({
  screen: {flex: 1, padding: 48, justifyContent: 'center', alignItems: 'center', backgroundColor: '#081323', gap: 24},
  withControls: {gap: 10},
  title: {fontSize: 28, color: 'white'},
  details: {fontSize: 20, color: '#B7C9DD', textAlign: 'center', maxWidth: 900},
  nowPlaying: {flexDirection: 'row', alignItems: 'center', gap: 28, width: '80%', maxWidth: 760},
  artwork: {width: 144, height: 144, borderRadius: 10, backgroundColor: '#18334F'},
  track: {flex: 1, gap: 8, alignItems: 'center'},
  trackTitle: {fontSize: 30, color: 'white', fontWeight: '600', textAlign: 'center'},
  status: {fontSize: 24, color: 'white', marginVertical: 24},
  controls: {flexDirection: 'row', flexWrap: 'wrap', justifyContent: 'center', gap: 8},
  control: {paddingVertical: 10, paddingHorizontal: 14, borderWidth: 3, borderColor: 'transparent', backgroundColor: '#18334F', borderRadius: 12},
  controlLabel: {fontSize: 18, color: 'white'},
  button: {paddingVertical: 12, paddingHorizontal: 28, borderWidth: 3, borderColor: 'transparent', backgroundColor: '#18334F', borderRadius: 12},
  focused: {borderColor: '#69D8FF'}, label: {fontSize: 24, color: 'white'},
});
