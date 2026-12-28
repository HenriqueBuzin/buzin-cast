/* eslint-disable @amazon-devices/kepler/sdl-package-version-check-imports -- System APIs shared by both Vega runtimes. */
import React, {useCallback, useEffect, useLayoutEffect, useRef, useState} from 'react';
import {findNodeHandle, GestureResponderEvent, PixelRatio, Pressable, StyleSheet, Text, View, ViewStyle} from 'react-native';
import {KeplerVideoSurfaceView} from '@amazon-devices/react-native-w3cmedia';
import {UserInputEventName, useAddUserInputListenerCallback} from '@amazon-devices/react-native-kepler';
import {SubtitleCaption} from './PlaybackSubtitles';
import {MEDIA_SEEK_STEP_SECONDS, PlaybackSnapshot, VideoControls} from './playbackSession';
import {useVideoGestures} from './useVideoGestures';
import {useVideoScrub, VideoScrub} from './useVideoScrub';
import TvButton from './TvButton';
import Network from './turbo-modules/BuzinNetwork';
import VideoViewport from './VideoViewport';
import {useText} from './i18n/LocaleProvider';
import {darkPalette} from './BrandTheme';

const modes = ['fit', 'stretch', 'fill', 'none'] as const;
type Mode = typeof modes[number];
const modeLabels = {fit: 'photoFit', stretch: 'scaleStretch', fill: 'photoFill', none: 'scaleOriginal'} as const;
type Framing = {mode: Mode; zoom: number; sourceId?: number};
const defaultFraming: Framing = {mode: 'fit', zoom: 1};
type FullscreenProps = {
  snapshot: PlaybackSnapshot;
  controls?: VideoControls;
  onTogglePause: () => void;
  onExit: () => void;
  exitFullscreenRef?: React.MutableRefObject<(() => void) | null>;
};

// Zoom reuses the same surface. Vega retains a previous source viewport even
// in PRESERVE mode, so only the original-size mode needs a separate surface.
export default function VideoPlayerView({ready, onCreated, onDestroyed, caption, fullscreen}: {
  ready: boolean;
  onCreated: (handle: string) => void;
  onDestroyed: (handle: string) => void;
  caption?: string;
  fullscreen?: FullscreenProps;
}) {
  const [framing, setFraming] = useState(defaultFraming);
  const [extended, setExtended] = useState(() => {
    try {return !/^1\.1(?:\.|$)/.test(Network.getVegaOsVersion());} catch {return true;}
  });
  const surface = useRef<KeplerVideoSurfaceView>(null);
  const sourceId = fullscreen?.snapshot.sourceId;
  const {mode, zoom} = fullscreen && framing.sourceId === sourceId ? framing : defaultFraming;
  const extent = `${Math.min(zoom, 1) * 100}%` as const;
  const frame: ViewStyle = {width: extent, height: extent};
  const full = !!fullscreen;
  const [bounds, setBounds] = useState({width: 0, height: 0});
  const applied = useRef(false);
  const width = PixelRatio.getPixelSizeForLayoutSize(bounds.width * Math.min(1, zoom));
  const height = PixelRatio.getPixelSizeForLayoutSize(bounds.height * Math.min(1, zoom));
  const magnification = Math.max(zoom, 1);
  useEffect(() => {
    if (mode === 'none') {applied.current = false; return;}
    if (!extended || !ready || !width || !height || !surface.current) {return;}
    if (!applied.current && mode !== 'stretch' && magnification === 1) {return;}
    const id = requestAnimationFrame(() => {
      if (!surface.current) {return;}
      try {
        const tag = findNodeHandle(surface.current);
        if (tag && Network.setVideoScaling(tag, mode, magnification, width, height)) {
          applied.current = full;
          return;
        }
      } catch { /* Older surfaces only expose the standard player modes. */ }
      setExtended(false);
      if (mode === 'stretch' || magnification > 1) {
        setFraming({mode: mode === 'stretch' ? 'fill' : mode, zoom: 1, sourceId});
      }
    });
    return () => cancelAnimationFrame(id);
  }, [extended, full, mode, ready, magnification, width, height, sourceId]);
  const nativeMode = mode === 'stretch' ? 'fit' : mode;
  return (
    <VideoViewport style={fullscreen ? styles.fullscreen : styles.preview}>
      {ready && <View pointerEvents="none" style={styles.clip} onLayout={event => setBounds(event.nativeEvent.layout)}>
        <KeplerVideoSurfaceView key={extended && mode === 'none' ? 'original' : 'window'}
          ref={surface} style={[styles.surface, frame]} scalingmode={nativeMode}
          onSurfaceViewCreated={onCreated} onSurfaceViewDestroyed={onDestroyed} />
      </View>}
      {fullscreen
        ? <FullscreenControls key={sourceId} {...fullscreen} mode={mode} zoom={zoom} extended={extended} caption={caption}
            onFrame={(next, factor) => setFraming({sourceId, mode: next, zoom: factor})} />
        : !!caption && <SubtitleCaption text={caption} />}
    </VideoViewport>
  );
}

function clock(value: number) {
  const time = Math.max(0, Math.floor(value));
  const hours = Math.floor(time / 3600);
  const minutes = String(Math.floor(time / 60) % 60).padStart(2, '0');
  return (hours ? `${hours}:` : '') + minutes + ':' + String(time % 60).padStart(2, '0');
}

function Timeline({snapshot, scrub, onStart}: {
  snapshot: PlaybackSnapshot;
  scrub: VideoScrub;
  onStart: () => void;
}) {
  const t = useText();
  const [remaining, setRemaining] = useState(false);
  const width = useRef(0);
  const {duration, seekRange: range} = snapshot;
  const {seconds} = scrub;
  const end = range?.end ?? duration;
  const start = range?.start ?? 0;
  const fraction = end ? Math.max(0, Math.min(1, (seconds - start) / (end - start))) : 0;
  const position = ({nativeEvent}: GestureResponderEvent) => {
    if (!range || !width.current) {return;}
    const ratio = Math.max(0, Math.min(1, nativeEvent.locationX / width.current));
    if (Number.isFinite(ratio)) {return range.start + ratio * (range.end - range.start);}
  };
  return (
    <View style={styles.row}>
      <Text style={styles.time}>{clock(seconds)}</Text>
      <View style={styles.trackArea} testID="fullscreen-seek"
        role={range ? 'slider' : 'progressbar'} aria-label={t('videoPosition')}
        accessibilityHint={range ? t('seekHint') : undefined}
        accessibilityValue={{text: clock(seconds)}}
        onLayout={event => {width.current = event.nativeEvent.layout.width;}}
        onStartShouldSetResponder={() => !!range && width.current > 0}
        onResponderGrant={event => {onStart(); scrub.begin(position(event));}}
        onResponderMove={event => {
          const next = position(event);
          if (next !== undefined) {scrub.move(next);}
        }}
        onResponderTerminate={scrub.cancel}
        onResponderRelease={event => {
          const next = position(event);
          if (next !== undefined) {scrub.move(next, true);}
          else {scrub.cancel();}
        }}>
        <View pointerEvents="none" style={styles.track}>
          <View style={[styles.progress, {width: `${fraction * 100}%`}]}>
            {range && <View style={styles.thumb} />}
          </View>
        </View>
      </View>
      {end && <Pressable role="button" accessibilityHint={t('timeHint')} focusable={false} onPress={() => setRemaining(!remaining)}>
        <Text style={styles.time}>{remaining ? '−' + clock(end - seconds) : clock(end)}</Text>
      </Pressable>}
    </View>
  );
}

function offset(seconds: number) {
  return (seconds < 0 ? '−' : '+') + clock(Math.abs(seconds));
}

function FullscreenControls({snapshot, controls, onTogglePause, onExit, exitFullscreenRef, caption, mode, zoom, extended, onFrame}:
  FullscreenProps & {caption?: string; mode: Mode; zoom: number; extended: boolean; onFrame: (mode: Mode, zoom: number) => void}) {
  const t = useText();
  const addInputListener = useAddUserInputListenerCallback();
  const [visible, setVisible] = useState(true);
  const [focused, setFocused] = useState('');
  const [editingSpeed, setEditingSpeed] = useState(false);
  const [locked, setLocked] = useState(false);
  const [hint, setHint] = useState('');
  const [showMode, setShowMode] = useState(false);
  const [activity, setActivity] = useState(0);
  const paused = snapshot.state === 'paused';
  const seekable = !!controls && !!snapshot.seekRange;
  const speed = snapshot.speed ?? 1;
  const interact = useCallback(() => setActivity(count => count + 1), []);
  const seek = useCallback((seconds: number, relative = false) => {
    if (locked || !controls) {return false;}
    try {
      controls.seekFromControls(seconds, relative);
      return true;
    } catch {setHint(t('playbackFailed')); return false;}
  }, [controls, locked, t]);
  const scrub = useVideoScrub(snapshot, seek, seekable && !locked);
  const gestures = useVideoGestures({
    snapshot, controls, scrub, locked, zoom, maxZoom: mode === 'none' ? 0 : extended ? 4 : 1,
    onZoom: factor => {setShowMode(false); onFrame(mode, factor);},
    onStep: delta => {scrub.clearPending(); return seek(delta, true);},
    onTap: () => {setEditingSpeed(false); setVisible(current => !current);},
    onTogglePause, onActivity: interact, onError: () => setHint(t('playbackFailed')),
  });
  const {zooming, brightness, level, step, skip, cancelTap} = gestures;
  const dragging = !!scrub.preview || gestures.adjusting;
  useLayoutEffect(() => {
    if (!exitFullscreenRef) {return;}
    exitFullscreenRef.current = editingSpeed ? () => setEditingSpeed(false) : onExit;
    return () => {exitFullscreenRef.current = null;};
  }, [editingSpeed, exitFullscreenRef, onExit]);
  useEffect(() => {
    if (!visible || paused || dragging || editingSpeed || zooming) {return;}
    const hide = setTimeout(() => setVisible(false), 4000);
    return () => clearTimeout(hide);
  }, [activity, dragging, editingSpeed, paused, visible, zooming]);
  useEffect(() => {
    if (!showMode) {return;}
    const clear = setTimeout(() => setShowMode(false), 1000);
    return () => clearTimeout(clear);
  }, [mode, showMode]);
  useEffect(() => {
    if (paused) {setVisible(true);}
  }, [paused]);
  useEffect(() => {
    if (!hint) {return;}
    const clear = setTimeout(() => setHint(''), 1200);
    return () => clearTimeout(clear);
  }, [activity, hint]);

  useEffect(() => {
    // When hidden, consume the complete key press before mounting buttons so
    // the release that reveals the controls cannot also pause the video.
    const keys = [UserInputEventName.Select, UserInputEventName.Up, UserInputEventName.Down,
      UserInputEventName.Left, UserInputEventName.Right];
    const listeners = keys.map(key => {
      const listener = addInputListener(key, ({phase}) => {
        if (phase === 'PRESSED') {cancelTap(); interact();}
        if (locked) {
          if (phase === 'RELEASED') {
            if (visible && key === UserInputEventName.Select) {setLocked(false);}
            else {setVisible(true);}
          }
          return true;
        }
        if (visible) {return false;}
        if (phase === 'RELEASED') {
          if (seekable && (key === UserInputEventName.Left || key === UserInputEventName.Right)) {
            skip(key === UserInputEventName.Left ? -MEDIA_SEEK_STEP_SECONDS : MEDIA_SEEK_STEP_SECONDS, false);
          } else {setVisible(true);}
        }
        return true;
      });
      return listener;
    });
    return () => listeners.forEach(listener => listener.remove());
  }, [addInputListener, cancelTap, interact, locked, seekable, skip, visible]);

  function changeMode() {
    setShowMode(true);
    const next = modes[(modes.indexOf(mode) + 1) % modes.length];
    onFrame(!extended && next === 'stretch' ? 'fill' : next, 1);
  }
  function skipButton(delta: number) {
    if (seek(delta, true)) {setHint(t('secondsShort', (delta > 0 ? '+' : '−') + Math.abs(delta)));}
  }
  function changeSpeed(value: number) {
    try {controls?.setSpeed(Math.min(4, Math.max(0.2, Math.round(value * 100) / 100)));}
    catch {setHint(t('playbackFailed'));}
  }
  function button(id: string, label: string, press: () => void, preferred = false, description?: string) {
    return (
      <TvButton key={id} testID={`fullscreen-${id}`} role="button" aria-label={description ?? label}
        hasTVPreferredFocus={preferred} onPress={() => {gestures.reset(); scrub.clearPending(); interact(); press();}}
        onFocus={() => {interact(); setFocused(id);}} onBlur={() => setFocused('')}
        style={[styles.button, focused === id && styles.focused]}>
        <Text numberOfLines={1} style={styles.label}>{label}</Text>
      </TvButton>
    );
  }
  return (
    <View style={StyleSheet.absoluteFill}>
      {brightness < 100 && <View testID="fullscreen-dimmer" pointerEvents="none"
        style={[StyleSheet.absoluteFill, styles.dimmer, {opacity: 1 - brightness / 100}]} />}
      <Pressable style={StyleSheet.absoluteFill} testID="fullscreen-video" focusable={false}
        role="button" aria-label={t('videoControls')} accessibilityHint={t('controlsHint')}
        {...gestures.handlers} />
      <View style={styles.space} pointerEvents="none">
        {!!caption && <SubtitleCaption text={caption} />}
        {scrub.preview ? (
          <Text testID="fullscreen-scrub-indicator" style={styles.hint}>
            {offset(scrub.preview.target - scrub.preview.start) + '\n[' + clock(scrub.preview.target) + ']'}
          </Text>
        ) : zooming || showMode ? (
          <Text testID="fullscreen-scale-indicator" style={styles.hint}>
            {zooming ? `${Math.round(zoom * 100)}%` : t(modeLabels[mode])}
          </Text>
        ) : !!hint && <Text style={styles.hint}>{hint}</Text>}
        {!!step?.amount && <Text testID="fullscreen-step-indicator"
          style={[styles.hint, styles.step, step.touch && (step.amount < 0 ? styles.left : styles.right)]}>
          {t('secondsShort', (step.amount > 0 ? '+' : '−') + Math.abs(step.amount))}
          {!step.touch && '\n' + clock(step.target)}
        </Text>}
        {level && <View style={[styles.meter, level.kind === 'volume' ? styles.left : styles.right]}>
          <Text style={styles.label}>{t(level.kind === 'volume' ? 'audioReceiverVolume' : 'videoBrightness')}</Text>
          <View style={styles.meterTrack}>
            <View style={[styles.meterFill, {height: `${level.value}%`}]} />
          </View>
          <Text testID={`fullscreen-${level.kind}-indicator`} style={styles.label}>{level.value}%</Text>
        </View>}
      </View>
      {visible && locked && <View style={styles.unlock}>
        {button('unlock', t('unlockControls'), () => setLocked(false), true)}
      </View>}
      {visible && !locked && <View style={styles.panel}>
        {controls && <Timeline snapshot={snapshot} scrub={scrub}
          onStart={() => {gestures.reset(); interact();}} />}
        {editingSpeed ? (
          <View style={styles.row}>
            <Text style={styles.label}>{speed}×</Text>
            {button('slower', '−0.1', () => changeSpeed(speed - 0.1))}
            {button('faster', '+0.1', () => changeSpeed(speed + 0.1), true)}
            {[0.5, 1, 1.5, 2].map(rate => button(String(rate), rate + '×', () => changeSpeed(rate),
              false, rate === 1 ? t('resetSpeed') : undefined))}
            {button('close', t('back'), () => setEditingSpeed(false))}
          </View>
        ) : (
          <View style={styles.row}>
            {seekable && button('rewind', t('secondsShort', '−' + MEDIA_SEEK_STEP_SECONDS),
              () => skipButton(-MEDIA_SEEK_STEP_SECONDS), false, t('rewind'))}
            {controls && button('pause', t(paused ? 'resume' : 'pause'), onTogglePause, true)}
            {seekable && button('forward', t('secondsShort', '+' + MEDIA_SEEK_STEP_SECONDS),
              () => skipButton(MEDIA_SEEK_STEP_SECONDS), false, t('fastForward'))}
            {controls && !!snapshot.duration && button('speed', speed + '×', () => setEditingSpeed(true), false, t('playbackSpeed'))}
            {button('scale', t(modeLabels[mode]), changeMode)}
            {button('lock', t('lockControls'), () => {setShowMode(false); setLocked(true);})}
            {button('exit', t('exitFullscreen'), onExit, !controls)}
          </View>
        )}
      </View>}
    </View>
  );
}

const palette = darkPalette;
const styles = StyleSheet.create({
  preview: {width: '80%', flex: 1, backgroundColor: 'black'},
  fullscreen: {...StyleSheet.absoluteFillObject, backgroundColor: 'black'},
  clip: {...StyleSheet.absoluteFillObject, overflow: 'hidden', alignItems: 'center', justifyContent: 'center'},
  surface: {position: 'absolute'},
  space: {flex: 1, justifyContent: 'center', alignItems: 'center'},
  dimmer: {backgroundColor: 'black'},
  step: {position: 'absolute'},
  left: {left: '8%'},
  right: {right: '8%'},
  unlock: {position: 'absolute', top: 24, left: 24},
  meter: {position: 'absolute', alignItems: 'center', padding: 12, gap: 8, borderRadius: 16, backgroundColor: '#1A1A1AEA'},
  meterTrack: {width: 16, height: 120, borderWidth: 1, borderColor: palette.track, justifyContent: 'flex-end', borderRadius: 8, backgroundColor: palette.button},
  meterFill: {borderRadius: 8, backgroundColor: palette.accent},
  hint: {textAlign: 'center', fontSize: 32, color: palette.text, backgroundColor: '#1A1A1AEA', padding: 18, borderRadius: 12},
  panel: {backgroundColor: '#1A1A1AEE', paddingHorizontal: 24, paddingBottom: 16, paddingTop: 8, gap: 8},
  row: {flexDirection: 'row', alignItems: 'center', justifyContent: 'center', gap: 12},
  trackArea: {flex: 1, height: 44, justifyContent: 'center'},
  track: {height: 8, borderRadius: 4, borderWidth: 1, borderColor: palette.track, backgroundColor: palette.button},
  progress: {height: 6, backgroundColor: palette.accent, borderRadius: 3},
  thumb: {position: 'absolute', right: -9, top: -6, width: 18, height: 18, borderRadius: 9,
    backgroundColor: 'white', borderWidth: 2, borderColor: palette.background},
  time: {color: palette.text, fontSize: 20, padding: 8},
  label: {color: palette.text, fontSize: 21},
  button: {flexShrink: 1, paddingHorizontal: 16, paddingVertical: 10, borderRadius: 12,
    borderWidth: 3, borderColor: 'transparent', backgroundColor: palette.button},
  focused: {borderColor: palette.accent, backgroundColor: palette.selected},
});
