import {useCallback, useEffect, useLayoutEffect, useRef, useState} from 'react';
import {GestureResponderEvent, LayoutChangeEvent, PixelRatio} from 'react-native';
import {MEDIA_SEEK_STEP_SECONDS, PlaybackSnapshot, VideoControls} from './playbackSession';
import type {VideoScrub} from './useVideoScrub';

type Level = {kind: 'brightness' | 'volume'; value: number};
type Swipe = {
  x: number; y: number; left: boolean;
  axis?: 'seek' | 'ignore' | Level['kind'];
  initial: number;
};
type Step = {touch: boolean; amount: number; target: number};
type Options = {
  snapshot: PlaybackSnapshot;
  controls?: VideoControls;
  scrub: VideoScrub;
  locked: boolean;
  zoom: number;
  maxZoom: number;
  onZoom: (zoom: number) => void;
  onStep: (delta: number) => boolean;
  onTap: () => void;
  onTogglePause: () => void;
  onActivity: () => void;
  onError: () => void;
};

function distance({nativeEvent: {touches}}: GestureResponderEvent) {
  if (touches.length !== 2) {return 0;}
  const [a, b] = touches;
  const span = Math.hypot(a.pageX - b.pageX, a.pageY - b.pageY);
  return Number.isFinite(span) ? span : 0;
}

export function useVideoGestures({snapshot, controls, scrub, locked, zoom, maxZoom,
  onZoom, onStep, onTap, onTogglePause, onActivity, onError}: Options) {
  const width = useRef(0);
  const swipe = useRef<Swipe | undefined>(undefined);
  const pinch = useRef<{span: number; initial: number} | undefined>(undefined);
  const suppressTap = useRef(false);
  const singleTap = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);
  const [zooming, setZooming] = useState(false);
  const [step, setStep] = useState<Step>();
  const [brightness, setBrightness] = useState(100);
  const [level, setLevel] = useState<Level>();
  const [adjusting, setAdjusting] = useState(false);
  const {duration, seekRange: range, seconds} = snapshot;
  const timed = Number.isFinite(duration) && (duration ?? 0) > 0;

  const cancelTap = useCallback(() => {
    if (singleTap.current !== undefined) {clearTimeout(singleTap.current);}
    singleTap.current = undefined;
  }, []);
  useEffect(() => cancelTap, [cancelTap, locked, timed]);
  useEffect(() => {
    if (!step) {return;}
    const clear = setTimeout(() => setStep(undefined), step.touch ? 750 : 1000);
    return () => clearTimeout(clear);
  }, [step]);
  useEffect(() => {
    if (!level || adjusting) {return;}
    const clear = setTimeout(() => setLevel(undefined), 1000);
    return () => clearTimeout(clear);
  }, [adjusting, level]);

  // Keep the remote's listener registered while the clock advances.
  const playback = useRef({range, seconds, onStep});
  useLayoutEffect(() => {playback.current = {range, seconds, onStep};}, [range, seconds, onStep]);
  const skip = useCallback((delta: number, touch: boolean) => {
    const {range: window, seconds: now, onStep: seek} = playback.current;
    if (locked || !window || !seek(delta)) {return;}
    setStep(previous => {
      const last = previous?.touch === touch ? previous : undefined;
      const restart = touch && last && Math.sign(delta) !== Math.sign(last.amount);
      return {
        touch, amount: (restart ? 0 : last?.amount ?? 0) + delta,
        target: Math.max(window.start, Math.min(window.end, (last?.target ?? now) + delta)),
      };
    });
  }, [locked]);

  function press(event: GestureResponderEvent) {
    if (suppressTap.current) {return;}
    const x = event?.nativeEvent?.locationX;
    if (!width.current || !Number.isFinite(x) || (!locked && (!controls || !timed))) {
      onTap();
      return;
    }
    onActivity();
    if (singleTap.current === undefined) {
      singleTap.current = setTimeout(() => {
        singleTap.current = undefined;
        if (!step?.touch) {onTap();}
      }, 300);
      return;
    }
    cancelTap();
    if (locked) {return;}
    const fraction = x / width.current;
    if (fraction < 0.35) {skip(-MEDIA_SEEK_STEP_SECONDS, true);}
    else if (fraction > 0.65) {skip(MEDIA_SEEK_STEP_SECONDS, true);}
    else {onTogglePause();}
  }

  function start(event: GestureResponderEvent) {
    const {touches} = event.nativeEvent;
    if (touches.length === 1) {
      suppressTap.current = false;
      const {pageX: x, pageY: y, locationX} = touches[0];
      swipe.current = {x, y, left: (locationX ?? x) < width.current / 2, initial: 0};
      return;
    }
    cancelTap();
    suppressTap.current = true;
    // A second finger must never turn a seek into an accidental pinch.
    if (swipe.current?.axis || scrub.preview) {end(); return;}
    swipe.current = undefined;
    const span = distance(event);
    if (locked || !maxZoom || !span || !timed) {pinch.current = undefined; return;}
    pinch.current = {span, initial: zoom};
    setStep(undefined);
    onActivity();
  }

  function drag(event: GestureResponderEvent, finish = false) {
    const finger = swipe.current;
    if (!finger) {return;}
    const {touches, changedTouches} = event.nativeEvent;
    const point = finish ? changedTouches?.[0] : touches[0];
    if (!point || (!finish && touches.length !== 1)) {return;}
    const dx = point.pageX - finger.x;
    const dy = finger.y - point.pageY;
    if (!Number.isFinite(dx) || !Number.isFinite(dy)) {return;}
    if (!finger.axis) {
      if (Math.max(Math.abs(dx), Math.abs(dy)) < 8) {return;}
      suppressTap.current = true;
      cancelTap();
      finger.axis = 'ignore';
      if (locked || !controls || !timed || scrub.preview) {return;}
      onActivity();
      setStep(undefined);
      setLevel(undefined);
      if (Math.abs(dx) > Math.abs(dy)) {
        if (!range) {return;}
        finger.axis = 'seek';
        scrub.begin();
      } else {
        if (!finger.left && !controls.setLocalVolume) {return;}
        finger.axis = finger.left ? 'brightness' : 'volume';
        finger.initial = finger.left ? brightness : Math.round((snapshot.localVolume ?? 1) * 100);
        setAdjusting(true);
      }
    }
    if (locked || !timed || finger.axis === 'ignore') {return;}
    // React Native reports layout points. The Fire OS sensitivities use pixels.
    if (finger.axis === 'seek') {
      scrub.drag(dx * PixelRatio.get() * 0.05, finish);
      return;
    }
    const value = Math.max(0, Math.min(100, finger.initial + Math.trunc(dy * PixelRatio.get() * 0.05)));
    if (finger.axis === 'brightness') {setBrightness(value);}
    else {
      try {controls?.setLocalVolume?.(value / 100);}
      catch {onError(); return;}
    }
    setLevel({kind: finger.axis, value});
  }

  function move(event: GestureResponderEvent) {
    const initial = pinch.current;
    if (!initial) {drag(event); return;}
    const span = distance(event);
    if (!span || locked || !timed || !maxZoom) {return;}
    setZooming(true);
    onZoom(Math.max(0.25, Math.min(maxZoom, initial.initial * span / initial.span)));
  }

  function end(event?: GestureResponderEvent) {
    if (event) {
      if (swipe.current?.axis === 'seek' && !event.nativeEvent.changedTouches?.length) {scrub.finish();}
      else {drag(event, true);}
    }
    if (swipe.current?.axis === 'seek') {scrub.cancel();}
    swipe.current = undefined;
    pinch.current = undefined;
    setAdjusting(false);
    setZooming(false);
  }
  function reset() {
    cancelTap();
    end();
    setStep(undefined);
    setLevel(undefined);
  }
  return {
    brightness, level, step, zooming, adjusting, skip, cancelTap, reset,
    handlers: {
      onLayout: (event: LayoutChangeEvent) => {width.current = event.nativeEvent.layout.width;},
      onTouchStart: start, onTouchMove: move, onTouchEnd: end,
      onTouchCancel: () => {suppressTap.current = true; cancelTap(); end();},
      onPress: press,
    },
  };
}
