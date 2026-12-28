/* eslint-disable @amazon-devices/kepler/sdl-package-version-check-imports -- OS 2.0 system surface selected by the SDK resolver. */
import TvButton from './TvButton';
import React, {useEffect, useRef, useState} from 'react';
import {AppState, StyleSheet, Text, View} from 'react-native';
import {useComponentInstance} from '@amazon-devices/react-native-kepler';
import {SubtitleButton, SubtitleNotice, usePlaybackSubtitles} from './PlaybackSubtitles';
import {createPlaybackSession, PlaybackSnapshot} from './playbackSession';
import VideoPlayerView from './VideoPlayerView';
import {useText} from './i18n/LocaleProvider';
import {useBrandStyles} from './BrandTheme';
import type {BrandPalette} from './BrandTheme';

export default function PlaybackScreen({onBack, recording, exitFullscreenRef}: {
  onBack: () => void;
  exitFullscreenRef?: React.MutableRefObject<(() => void) | null>;
  recording?: {title: string; url: string};
}) {
  const t = useText();
  const styles = useBrandStyles(createStyles);
  // The SDK can return a fresh object on each render for the same component.
  const component = useRef(useComponentInstance()).current;
  const session = useRef<ReturnType<typeof createPlaybackSession> | null>(null);
  const [ready, setReady] = useState(false);
  const [focused, setFocused] = useState('pause');
  const [snapshot, setSnapshot] = useState<PlaybackSnapshot>({
    state: 'loading',
    seconds: 0,
  });
  const activeMedia = ['playing', 'paused'].includes(snapshot.state);
  const [expanded, setExpanded] = useState(false);
  const fullscreen = expanded && activeMedia;
  useEffect(() => {
    if (!activeMedia) {setExpanded(false);}
  }, [activeMedia]);
  const subtitles = usePlaybackSubtitles(activeMedia ? 1 : null);
  useEffect(() => {
    // The Vega 1.2 player opens local files by absolute path.
    const request = recording
      ? {url: recording.url.replace(/^file:\/\/(?=\/)/, ''), headers: {}, position: 0, speed: 1, recoverNetwork: false}
      : undefined;
    const active = createPlaybackSession(() => setReady(true), setSnapshot, request, {component, title: recording?.title});
    session.current = active;
    const listener = AppState.addEventListener('change', (state) => {
      if (state !== 'active') {
        onBack();
      }
    });
    return () => {
      listener.remove();
      session.current = null;
      active.stop();
    };
  }, [component, onBack, recording]);
  const labels = {
    loading: recording ? t('loadingRecording') : t('loadingSample'),
    playing: t('playing'),
    paused: t('paused'),
    ended: recording ? t('recordingEnded') : t('sampleEnded'),
    error: t('videoFailed'),
  };
  return (
    <View style={[styles.screen, fullscreen && styles.fullscreenScreen]}>
      {!fullscreen && <Text style={styles.title}>{recording?.title ?? t('playbackTitle')}</Text>}
      <VideoPlayerView
        ready={ready}
        onCreated={handle => session.current?.attachSurface(handle)}
        onDestroyed={handle => session.current?.detachSurface(handle)}
        caption={activeMedia ? subtitles.caption(snapshot.seconds) : undefined}
        fullscreen={fullscreen ? {
          snapshot, exitFullscreenRef, controls: session.current ?? undefined,
          onTogglePause: () => session.current?.togglePause(), onExit: () => setExpanded(false),
        } : undefined}
      />
      {!fullscreen && <Text style={styles.status}>
        {labels[snapshot.state]} • {snapshot.seconds.toFixed(1)} s
      </Text>}
      {!fullscreen && activeMedia && <SubtitleNotice link={subtitles.link} message={subtitles.message} />}
      {!fullscreen && <View style={styles.actions}>
        {activeMedia && <SubtitleButton label={subtitles.label} onPress={subtitles.select} />}
        {['pause', 'back'].map((id) => (
          <TvButton
            key={id}
            role="button"
            accessibilityHint={
              id === 'back'
                ? t('stopPlayback')
                : t('playPause')
            }
            hasTVPreferredFocus={id === 'pause'}
            onFocus={() => setFocused(id)}
            onBlur={() => setFocused('')}
            onPress={
              id === 'back' ? onBack : () => session.current?.togglePause()
            }
            style={[styles.button, focused === id && styles.focused]}>
            <Text style={styles.label}>
              {id === 'back'
                ? t('back')
                : snapshot.state === 'paused'
                ? t('resume')
                : t('pause')}
            </Text>
          </TvButton>
        ))}
        {activeMedia && <TvButton role="button" onPress={() => setExpanded(true)}
          onFocus={() => setFocused('fullscreen')} onBlur={() => setFocused('')}
          style={[styles.button, focused === 'fullscreen' && styles.focused]}>
          <Text style={styles.label}>{t('fullscreen')}</Text>
        </TvButton>}
      </View>}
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
  fullscreenScreen: {backgroundColor: 'black', padding: 0},
  status: {color: palette.muted, fontSize: 20, marginVertical: 12},
  actions: {flexDirection: 'row', gap: 10, maxWidth: '100%', alignItems: 'center', justifyContent: 'center'},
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
