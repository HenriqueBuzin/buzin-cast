import React, {useState} from 'react';
import {Image, StyleSheet, Text, View} from 'react-native';
import Network from './turbo-modules/BuzinNetwork';
import TvButton from './TvButton';
import {useText} from './i18n/LocaleProvider';
import type {NowPlaying} from './airPlayNowPlaying';
import type {AirPlayAudioPhase} from './airPlayMediaControls';

export type AirPlayAudioSnapshot = {
  phase: AirPlayAudioPhase;
  seconds: number;
  advertising?: boolean;
  musicActive?: boolean;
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

function AudioControls({session, failed, compact}: {session?: number; failed?: boolean; compact: boolean}) {
  const t = useText();
  const [remoteFocus, setRemoteFocus] = useState<string | null>(null);
  const [queueFailed, setQueueFailed] = useState(false);
  function send(action: string) {
    try {
      // Keep stale button presses scoped to the sender that exposed them.
      const accepted = session === undefined
        ? Network.sendAirPlayAudioCommand(action)
        : Network.sendAirPlayMediaCommand(action, session);
      setQueueFailed(!accepted);
    } catch {setQueueFailed(true);}
  }
  return (
    <>
      <View style={[styles.controls, compact && styles.compactControls]}>
        {controls.map(control => (
          <TvButton key={control.action} role="button"
            accessibilityLabel={t(control.label)}
            onFocus={() => setRemoteFocus(control.action)}
            onBlur={() => setRemoteFocus(current => current === control.action ? null : current)}
            onPress={() => send(control.action)}
            style={[styles.control, compact && styles.compactControl, remoteFocus === control.action && styles.focused]}>
            <Text style={[styles.controlLabel, compact && styles.compactLabel]}>{'symbol' in control ? `${t('volume')} ${control.symbol}` : t(control.label)}</Text>
          </TvButton>
        ))}
      </View>
      {(failed || queueFailed) && (
        <Text style={styles.details} aria-live="polite">{t('audioControlFailed')}</Text>
      )}
    </>
  );
}

export default function AirPlayAudioPanel({snapshot, track, blocked, compact = false}: {
  snapshot: AirPlayAudioSnapshot;
  track: NowPlaying;
  blocked: boolean;
  compact?: boolean;
}) {
  const t = useText();
  const trackVisible = snapshot.phase !== 'error' && !!(track.title || track.artist || track.album || track.artwork || track.progress);
  const content = (
    <>
      {!trackVisible && <Text style={styles.details}>{t('audioCodecs')}</Text>}
      {trackVisible && (
        <View style={styles.nowPlaying}>
          {track.artwork && <Image source={track.artwork} style={[styles.artwork, compact && styles.compactArtwork]} resizeMode="contain" aria-label={t('audioCover')} />}
          <View style={[styles.track, compact && styles.compactTrack]}>
            <Text style={[styles.trackTitle, compact && styles.compactTitle]} numberOfLines={2}>{track.title || t('audioUnknown')}</Text>
            {!!track.artist && <Text style={styles.details} numberOfLines={1}>{track.artist}</Text>}
            {!!track.album && <Text style={styles.details} numberOfLines={1}>{track.album}</Text>}
            {track.progress && <Text style={styles.details}>{clock(track.progress.elapsed)} / {clock(track.progress.duration)}</Text>}
          </View>
        </View>
      )}
      <Text style={[styles.status, compact && styles.compactStatus]} aria-live="polite">
        {snapshot.phase === 'error' ? t('audioError')
          : snapshot.phase === 'playing' ? t('audioPlaying', snapshot.seconds.toFixed(1))
          : snapshot.phase === 'preparing' ? t('audioPreparing') : t('audioWaiting')}
      </Text>
      {snapshot.remoteReady === true && !blocked && snapshot.phase !== 'error' && (
        <AudioControls key={snapshot.remoteSession} session={snapshot.remoteSession} failed={snapshot.remoteFailed} compact={compact} />
      )}
    </>
  );
  return compact ? <View style={styles.compact}>{content}</View> : content;
}

const styles = StyleSheet.create({
  details: {fontSize: 20, color: '#B7C9DD', textAlign: 'center', maxWidth: 900},
  nowPlaying: {flexDirection: 'row', alignItems: 'center', gap: 28, width: '80%', maxWidth: 760},
  artwork: {width: 144, height: 144, borderRadius: 10, backgroundColor: '#18334F'},
  track: {flex: 1, gap: 8, alignItems: 'center'},
  trackTitle: {fontSize: 30, color: 'white', fontWeight: '600', textAlign: 'center'},
  status: {fontSize: 24, color: 'white', marginVertical: 24},
  controls: {flexDirection: 'row', flexWrap: 'wrap', justifyContent: 'center', gap: 8},
  control: {paddingVertical: 10, paddingHorizontal: 14, borderWidth: 3, borderColor: 'transparent', backgroundColor: '#18334F', borderRadius: 12},
  controlLabel: {fontSize: 18, color: 'white'},
  focused: {borderColor: '#69D8FF'},
  compact: {flex: 1, width: '100%', alignItems: 'center', justifyContent: 'center', gap: 8},
  compactArtwork: {width: 116, height: 116},
  compactTrack: {gap: 3},
  compactTitle: {fontSize: 24},
  compactStatus: {fontSize: 19, marginVertical: 0},
  compactControls: {flexWrap: 'nowrap', maxWidth: '100%'},
  compactControl: {flexShrink: 1, justifyContent: 'center', paddingHorizontal: 10, paddingVertical: 8},
  compactLabel: {fontSize: 16, textAlign: 'center'},
});
