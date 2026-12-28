import React, {useEffect, useMemo, useRef, useState} from 'react';
import {AppState, StyleSheet, Text, View} from 'react-native';
// eslint-disable-next-line @amazon-devices/kepler/sdl-package-version-check-imports -- Available in both Vega React Native runtimes.
import {useComponentInstance} from '@amazon-devices/react-native-kepler';
import Network from './turbo-modules/BuzinNetwork';
import TvButton from './TvButton';
import {useText} from './i18n/LocaleProvider';
import {useBrandStyles} from './BrandTheme';
import type {BrandPalette} from './BrandTheme';
import ConnectionApprovalPrompt from './ConnectionApprovalPrompt';
import type {ConnectionApprovalRequest} from './connectionApproval';
import {followNowPlaying} from './airPlayNowPlaying';
import type {NowPlaying} from './airPlayNowPlaying';
import {createAirPlayMediaControls} from './airPlayMediaControls';
import AirPlayAudioPanel from './AirPlayAudioPanel';
import type {AirPlayAudioSnapshot} from './AirPlayAudioPanel';

export default function AirPlayAudioScreen({onBack}: {onBack: () => void}) {
  const t = useText();
  const styles = useBrandStyles(createStyles);
  const [port, setPort] = useState(0);
  const [focus, setFocus] = useState(true);
  const [approval, setApproval] = useState<ConnectionApprovalRequest | null>(null);
  const [backgroundEnabled] = useState(() => {
    try {return Network.getAirPlayAudioBackground();} catch {return false;}
  });
  const [snapshot, setSnapshot] = useState<AirPlayAudioSnapshot>({phase: 'waiting', seconds: 0});
  const [track, setTrack] = useState<NowPlaying>({});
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
          const state = JSON.parse(Network.getAirPlayAudioState()) as AirPlayAudioSnapshot;
          if (!['waiting', 'preparing', 'playing', 'stopped', 'error'].includes(state.phase) ||
              !Number.isFinite(state.seconds) || state.seconds < 0) {throw new Error('Invalid audio observation');}
          setSnapshot(state);
          if (state.phase === 'error') {setApproval(null); stop(); return;}
          const update = Network.pollAirPlayNowPlaying();
          setTrack(current => followNowPlaying(current, update, state));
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
  const remoteVisible = snapshot.remoteReady === true && !approval && snapshot.phase !== 'error';
  const mediaSession = remoteVisible ? snapshot.remoteSession : undefined;
  useEffect(() => () => mediaControls.clear(), [mediaControls]);
  useEffect(() => {
    mediaControls.update(mediaSession, snapshot.phase, track);
  }, [mediaControls, mediaSession, snapshot.phase, track]);
  return (
    <View style={[styles.screen, remoteVisible && styles.withControls]}>
      <Text style={styles.title}>{t('experimental', t('airplayAudio'))}</Text>
      {port > 0 && snapshot.phase !== 'error' && !remoteVisible && !track.progress && !track.title && (
        <Text style={styles.details}>
          {snapshot.advertising
            ? t('audioInstructions')
            : t('audioManual', port)}
        </Text>
      )}
      <AirPlayAudioPanel snapshot={snapshot} track={track} blocked={!!approval} />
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
const createStyles = (palette: BrandPalette) => StyleSheet.create({
  screen: {flex: 1, padding: 48, justifyContent: 'center', alignItems: 'center', backgroundColor: palette.background, gap: 24},
  withControls: {gap: 8, paddingVertical: 18},
  title: {fontSize: 28, color: palette.text},
  details: {fontSize: 20, color: palette.muted, textAlign: 'center', maxWidth: 900},
  button: {paddingVertical: 12, paddingHorizontal: 28, borderWidth: 3, borderColor: 'transparent', backgroundColor: palette.button, borderRadius: 12},
  focused: {borderColor: palette.accent}, label: {fontSize: 24, color: palette.text},
});
