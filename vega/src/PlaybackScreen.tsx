/* eslint-disable @amazon-devices/kepler/sdl-package-version-check-imports -- OS 2.0 system surface selected by the SDK resolver. */
import TvButton from './TvButton';
import React, {useEffect, useRef, useState} from 'react';
import {AppState, StyleSheet, Text, View} from 'react-native';
import {KeplerVideoSurfaceView} from '@amazon-devices/react-native-w3cmedia';
import {useComponentInstance} from '@amazon-devices/react-native-kepler';
import {SubtitleButton, SubtitleCaption, SubtitleNotice, usePlaybackSubtitles} from './PlaybackSubtitles';
import {createPlaybackSession, PlaybackSnapshot} from './playbackSession';
import VideoViewport from './VideoViewport';
import {useText} from './i18n/LocaleProvider';

export default function PlaybackScreen({onBack, recording}: {
  onBack: () => void;
  recording?: {title: string; url: string};
}) {
  const t = useText();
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
    <View style={styles.screen}>
      <Text style={styles.title}>{recording?.title ?? t('playbackTitle')}</Text>
      <VideoViewport style={styles.video}>
        {ready && (
          <KeplerVideoSurfaceView
            style={StyleSheet.absoluteFill}
            scalingmode="fit"
            onSurfaceViewCreated={(handle: string) =>
              session.current?.attachSurface(handle)
            }
            onSurfaceViewDestroyed={(handle: string) =>
              session.current?.detachSurface(handle)
            }
          />
        )}
        {activeMedia && <SubtitleCaption text={subtitles.caption(snapshot.seconds)} />}
      </VideoViewport>
      <Text style={styles.status}>
        {labels[snapshot.state]} • {snapshot.seconds.toFixed(1)} s
      </Text>
      {activeMedia && <SubtitleNotice link={subtitles.link} message={subtitles.message} />}
      <View style={styles.actions}>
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
      </View>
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
  video: {width: '80%', flex: 1, backgroundColor: 'black'},
  status: {color: '#B7C9DD', fontSize: 20, marginVertical: 12},
  actions: {flexDirection: 'row', gap: 24},
  button: {
    paddingVertical: 10,
    paddingHorizontal: 28,
    borderWidth: 3,
    borderColor: 'transparent',
    borderRadius: 12,
    backgroundColor: '#18334F',
  },
  focused: {borderColor: '#69D8FF', backgroundColor: '#245578'},
  label: {color: 'white', fontSize: 24},
});
