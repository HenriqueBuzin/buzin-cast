/* eslint-disable @amazon-devices/kepler/sdl-package-version-check-imports -- System APIs shared by both Vega runtimes. */
import React, {useCallback, useEffect, useLayoutEffect, useRef, useState} from 'react';
import {findNodeHandle, GestureResponderEvent, PixelRatio, Pressable, StyleSheet, Text, View, ViewStyle} from 'react-native';
import {KeplerVideoSurfaceView} from '@amazon-devices/react-native-w3cmedia';
import {UserInputEventName, useAddUserInputListenerCallback} from '@amazon-devices/react-native-kepler';
import {SubtitleCaption} from './PlaybackSubtitles';
import {MEDIA_SEEK_STEP_SECONDS, PlaybackSnapshot, VideoControls} from './playbackSession';
import TvButton from './TvButton';
import Network from './turbo-modules/BuzinNetwork';
import VideoViewport from './VideoViewport';
import {useText} from './i18n/LocaleProvider';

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

function Timeline({snapshot, onSeek, onDrag}: {
  snapshot: PlaybackSnapshot;
  onSeek: (seconds: number) => void;
  onDrag: (dragging: boolean) => void;
}) {
  const t = useText();
  const [remaining, setRemaining] = useState(false);
  const [target, setTarget] = useState<number>();
  const width = useRef(0);
  const {duration, seekRange: range} = snapshot;
  const seconds = target ?? snapshot.seconds;
  const end = range?.end ?? duration;
  const start = range?.start ?? 0;
  const fraction = end ? Math.max(0, Math.min(1, (seconds - start) / (end - start))) : 0;
  const position = ({nativeEvent}: GestureResponderEvent) => {
    if (!range || !width.current) {return;}
    const ratio = Math.max(0, Math.min(1, nativeEvent.locationX / width.current));
    if (Number.isFinite(ratio)) {return range.start + ratio * (range.end - range.start);}
  };
  const cancel = () => {setTarget(undefined); onDrag(false);};
  return (
    <View style={styles.row}>
      <Text style={styles.time}>{clock(seconds)}</Text>
      <View style={styles.trackArea} testID="fullscreen-seek"
        role={range ? 'slider' : 'progressbar'} aria-label={t('videoPosition')}
        accessibilityHint={range ? t('seekHint') : undefined}
        accessibilityValue={{text: clock(seconds)}}
        onLayout={event => {width.current = event.nativeEvent.layout.width;}}
        onStartShouldSetResponder={() => !!range && width.current > 0}
        onResponderGrant={event => {onDrag(true); setTarget(position(event));}}
        onResponderMove={event => setTarget(position(event))}
        onResponderTerminate={cancel}
        onResponderRelease={event => {
          const next = position(event);
          cancel();
          if (next !== undefined) {onSeek(next);}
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

function distance({nativeEvent: {touches}}: GestureResponderEvent) {
  if (touches.length !== 2) {return 0;}
  const [a, b] = touches;
  const span = Math.hypot(a.pageX - b.pageX, a.pageY - b.pageY);
  return Number.isFinite(span) ? span : 0;
}

function FullscreenControls({snapshot, controls, onTogglePause, onExit, exitFullscreenRef, caption, mode, zoom, extended, onFrame}:
  FullscreenProps & {caption?: string; mode: Mode; zoom: number; extended: boolean; onFrame: (mode: Mode, zoom: number) => void}) {
  const t = useText();
  const addInputListener = useAddUserInputListenerCallback();
  const [visible, setVisible] = useState(true);
  const [focused, setFocused] = useState('');
  const [editingSpeed, setEditingSpeed] = useState(false);
  const [dragging, setDragging] = useState(false);
  const [hint, setHint] = useState('');
  const [showMode, setShowMode] = useState(false);
  const [zooming, setZooming] = useState(false);
  const pinch = useRef<{span: number; initial: number} | undefined>(undefined);
  const ignoreTap = useRef(false);
  const [activity, setActivity] = useState(0);
  const paused = snapshot.state === 'paused';
  const seekable = !!controls && !!snapshot.seekRange;
  const speed = snapshot.speed ?? 1;
  const interact = useCallback(() => setActivity(count => count + 1), []);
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

  const seek = useCallback((seconds: number, relative = false) => {
    try {
      controls?.seekFromControls(seconds, relative);
      if (relative) {setHint(t('secondsShort', (seconds > 0 ? '+' : '−') + Math.abs(seconds)));}
    } catch {setHint(t('playbackFailed'));}
  }, [controls, t]);
  useEffect(() => {
    // When hidden, consume the complete key press before mounting buttons so
    // the release that reveals the controls cannot also pause the video.
    const keys = [UserInputEventName.Select, UserInputEventName.Up, UserInputEventName.Down,
      UserInputEventName.Left, UserInputEventName.Right];
    const listeners = keys.map(key => {
      const listener = addInputListener(key, ({phase}) => {
        if (phase === 'PRESSED') {interact();}
        if (visible) {return false;}
        if (phase === 'RELEASED') {
          if (seekable && (key === UserInputEventName.Left || key === UserInputEventName.Right)) {
            seek(key === UserInputEventName.Left ? -MEDIA_SEEK_STEP_SECONDS : MEDIA_SEEK_STEP_SECONDS, true);
          } else {setVisible(true);}
        }
        return true;
      });
      return listener;
    });
    return () => listeners.forEach(listener => listener.remove());
  }, [addInputListener, interact, seek, seekable, visible]);

  function endPinch() {
    pinch.current = undefined;
    setZooming(false);
  }
  function startPinch(event: GestureResponderEvent) {
    const count = event.nativeEvent.touches.length;
    if (count === 1) {ignoreTap.current = false; return;}
    ignoreTap.current = true;
    const span = distance(event);
    if (mode === 'none' || dragging || !span || !Number.isFinite(snapshot.duration) || (snapshot.duration ?? 0) <= 0) {
      endPinch();
      return;
    }
    pinch.current = {span, initial: zoom};
    setShowMode(false);
    interact();
  }
  function movePinch(event: GestureResponderEvent) {
    const start = pinch.current;
    if (!start) {return;}
    const span = distance(event);
    if (!span) {endPinch(); return;}
    setZooming(true);
    onFrame(mode, Math.max(0.25, Math.min(extended ? 4 : 1, start.initial * span / start.span)));
  }
  function changeMode() {
    endPinch();
    setShowMode(true);
    const next = modes[(modes.indexOf(mode) + 1) % modes.length];
    onFrame(!extended && next === 'stretch' ? 'fill' : next, 1);
  }
  function changeSpeed(value: number) {
    try {controls?.setSpeed(Math.min(4, Math.max(0.2, Math.round(value * 100) / 100)));}
    catch {setHint(t('playbackFailed'));}
  }
  function button(id: string, label: string, press: () => void, preferred = false, description?: string) {
    return (
      <TvButton key={id} testID={`fullscreen-${id}`} role="button" aria-label={description ?? label}
        hasTVPreferredFocus={preferred} onPress={() => {interact(); press();}}
        onFocus={() => {interact(); setFocused(id);}} onBlur={() => setFocused('')}
        style={[styles.button, focused === id && styles.focused]}>
        <Text numberOfLines={1} style={styles.label}>{label}</Text>
      </TvButton>
    );
  }
  return (
    <View style={StyleSheet.absoluteFill}>
      <Pressable style={StyleSheet.absoluteFill} testID="fullscreen-video" focusable={false}
        role="button" aria-label={t('videoControls')} accessibilityHint={t('controlsHint')}
        onTouchStart={startPinch} onTouchMove={movePinch} onTouchEnd={endPinch} onTouchCancel={endPinch}
        onPress={() => {
          if (!ignoreTap.current) {setEditingSpeed(false); setVisible(!visible);}
        }} />
      <View style={styles.space} pointerEvents="none">
        {!!caption && <SubtitleCaption text={caption} />}
        {zooming || showMode
          ? <Text testID="fullscreen-scale-indicator" style={styles.hint}>
              {zooming ? `${Math.round(zoom * 100)}%` : t(modeLabels[mode])}
            </Text>
          : !!hint && <Text style={styles.hint}>{hint}</Text>}
      </View>
      {visible && <View style={styles.panel}>
        {controls && <Timeline snapshot={snapshot} onSeek={seek} onDrag={setDragging} />}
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
              () => seek(-MEDIA_SEEK_STEP_SECONDS, true), false, t('rewind'))}
            {controls && button('pause', t(paused ? 'resume' : 'pause'), onTogglePause, true)}
            {seekable && button('forward', t('secondsShort', '+' + MEDIA_SEEK_STEP_SECONDS),
              () => seek(MEDIA_SEEK_STEP_SECONDS, true), false, t('fastForward'))}
            {controls && !!snapshot.duration && button('speed', speed + '×', () => setEditingSpeed(true), false, t('playbackSpeed'))}
            {button('scale', t(modeLabels[mode]), changeMode)}
            {button('exit', t('exitFullscreen'), onExit, !controls)}
          </View>
        )}
      </View>}
    </View>
  );
}

const styles = StyleSheet.create({
  preview: {width: '80%', flex: 1, backgroundColor: 'black'},
  fullscreen: {...StyleSheet.absoluteFillObject, backgroundColor: 'black'},
  clip: {...StyleSheet.absoluteFillObject, overflow: 'hidden', alignItems: 'center', justifyContent: 'center'},
  surface: {position: 'absolute'},
  space: {flex: 1, justifyContent: 'center', alignItems: 'center'},
  hint: {fontSize: 32, color: 'white', backgroundColor: '#081323EA', padding: 18, borderRadius: 12},
  panel: {backgroundColor: '#081323EE', paddingHorizontal: 24, paddingBottom: 16, paddingTop: 8, gap: 8},
  row: {flexDirection: 'row', alignItems: 'center', justifyContent: 'center', gap: 12},
  trackArea: {flex: 1, height: 44, justifyContent: 'center'},
  track: {height: 6, borderRadius: 3, backgroundColor: '#677C94'},
  progress: {height: 6, backgroundColor: '#69D8FF', borderRadius: 3},
  thumb: {position: 'absolute', right: -9, top: -6, width: 18, height: 18, borderRadius: 9, backgroundColor: 'white'},
  time: {color: 'white', fontSize: 20, padding: 8},
  label: {color: 'white', fontSize: 21},
  button: {flexShrink: 1, paddingHorizontal: 16, paddingVertical: 10, borderRadius: 12,
    borderWidth: 3, borderColor: 'transparent', backgroundColor: '#18334F'},
  focused: {borderColor: '#69D8FF', backgroundColor: '#245578'},
});
