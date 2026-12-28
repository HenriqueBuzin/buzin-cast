import React, {useState} from 'react';
import {Image, StyleSheet, Text, View} from 'react-native';
import Network from './turbo-modules/BuzinNetwork';
import TvButton from './TvButton';
import AudioLevelSlider from './AudioLevelSlider';
import {useText} from './i18n/LocaleProvider';
import {useBrandStyles} from './BrandTheme';
import type {BrandPalette} from './BrandTheme';
import type {NowPlaying} from './airPlayNowPlaying';
import type {AirPlayAudioPhase} from './airPlayMediaControls';

export type AirPlayAudioSnapshot = {
  phase: AirPlayAudioPhase;
  seconds: number;
  flushes?: number;
  playbackGain?: number;
  volumeDb?: number;
  remoteTarget?: number;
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

function AudioControls({snapshot, compact}: {snapshot: AirPlayAudioSnapshot; compact: boolean}) {
  const t = useText();
  const styles = useBrandStyles(createStyles);
  const {remoteSession: session, remoteFailed: failed, remoteTarget, volumeDb} = snapshot;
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
      {session !== undefined && volumeDb !== undefined && Number.isFinite(volumeDb) &&
        <AudioLevelSlider compact={compact} label={t('audioSenderVolume')} testID="airplay-sender-volume"
          value={remoteTarget !== undefined && remoteTarget >= 0 ? remoteTarget : (volumeDb + 30) / 0.3}
          onChange={value => {
            try {setQueueFailed(!Network.setAirPlaySenderVolume(value, session));}
            catch {setQueueFailed(true);}
          }} />}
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
  const styles = useBrandStyles(createStyles);
  const adjustable = !blocked && snapshot.phase !== 'error' && snapshot.phase !== 'stopped';
  const showGain = adjustable && snapshot.playbackGain !== undefined &&
    (snapshot.remoteReady || snapshot.musicActive || snapshot.phase === 'preparing' || snapshot.phase === 'playing');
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
            {track.progress && <>
              <View style={styles.progress} accessible role="progressbar" aria-label={t('audioPosition')}
                accessibilityValue={{min: 0, now: Math.round(track.progress.elapsed), max: Math.round(track.progress.duration)}}>
                <View style={[styles.elapsed, {width: `${100 * track.progress.elapsed / track.progress.duration}%`}]} />
              </View>
              <Text style={styles.details}>{clock(track.progress.elapsed)} / {clock(track.progress.duration)}</Text>
            </>}
          </View>
        </View>
      )}
      <Text style={[styles.status, (compact || showGain) && styles.compactStatus]} aria-live="polite">
        {snapshot.phase === 'error' ? t('audioError')
          : snapshot.phase === 'playing' ? t('audioPlaying', snapshot.seconds.toFixed(1))
          : snapshot.phase === 'preparing' ? t('audioPreparing') : t('audioWaiting')}
      </Text>
      {showGain && (
        <AudioLevelSlider compact={compact} label={t('audioReceiverVolume')} testID="airplay-playback-volume"
          value={(snapshot.playbackGain ?? 1) * 100} onChange={value => Network.setAirPlayPlaybackGain(value / 100)} />
      )}
      {snapshot.remoteReady === true && adjustable && (
        <AudioControls key={snapshot.remoteSession} snapshot={snapshot} compact={compact} />
      )}
    </>
  );
  return compact ? <View style={styles.compact}>{content}</View> : content;
}

const createStyles = (palette: BrandPalette) => StyleSheet.create({
  details: {fontSize: 20, color: palette.muted, textAlign: 'center', maxWidth: 900},
  nowPlaying: {flexDirection: 'row', alignItems: 'center', gap: 28, width: '80%', maxWidth: 760},
  artwork: {width: 144, height: 144, borderRadius: 10, backgroundColor: palette.button},
  track: {flex: 1, gap: 8, alignItems: 'center'},
  progress: {height: 5, width: '90%', borderRadius: 3, backgroundColor: palette.button, overflow: 'hidden'},
  elapsed: {height: '100%', backgroundColor: palette.accent},
  trackTitle: {fontSize: 30, color: palette.text, fontWeight: '600', textAlign: 'center'},
  status: {fontSize: 24, color: palette.text, marginVertical: 24},
  controls: {flexDirection: 'row', flexWrap: 'wrap', justifyContent: 'center', gap: 8},
  control: {paddingVertical: 10, paddingHorizontal: 14, borderWidth: 3, borderColor: 'transparent', backgroundColor: palette.button, borderRadius: 12},
  controlLabel: {fontSize: 18, color: palette.text},
  focused: {borderColor: palette.accent},
  compact: {flex: 1, width: '100%', alignItems: 'center', justifyContent: 'center', gap: 8},
  compactArtwork: {width: 116, height: 116},
  compactTrack: {gap: 3},
  compactTitle: {fontSize: 24},
  compactStatus: {fontSize: 19, marginVertical: 0},
  compactControls: {flexWrap: 'nowrap', maxWidth: '100%'},
  compactControl: {flexShrink: 1, justifyContent: 'center', paddingHorizontal: 10, paddingVertical: 8},
  compactLabel: {fontSize: 16, textAlign: 'center'},
});
