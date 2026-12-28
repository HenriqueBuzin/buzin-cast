import React, {useCallback, useLayoutEffect, useRef, useState} from 'react';
import {GestureResponderEvent, StyleSheet, Text, View} from 'react-native';
// eslint-disable-next-line @amazon-devices/kepler/sdl-package-version-check-imports -- Supported by both Vega React Native runtimes.
import {TVFocusGuideView, UserInputEventName, useAddUserInputListenerCallback} from '@amazon-devices/react-native-kepler';
import {useText} from './i18n/LocaleProvider';
import {useBrandStyles} from './BrandTheme';
import type {BrandPalette} from './BrandTheme';

function percent(value: number) {
  return Number.isFinite(value) ? Math.max(0, Math.min(100, Math.round(value))) : 0;
}

export default function AudioLevelSlider({label, value, onChange, compact = false, disabled = false, testID}: {
  label: string;
  value: number;
  onChange: (value: number) => void;
  compact?: boolean;
  disabled?: boolean;
  testID?: string;
}) {
  const t = useText();
  const styles = useBrandStyles(createStyles);
  const addInputListener = useAddUserInputListenerCallback();
  const track = useRef<View>(null);
  const width = useRef(0);
  const gesture = useRef<{x: number; y: number; horizontal: boolean} | null>(null);
  const [preview, setPreview] = useState<number>();
  const [focused, setFocused] = useState(false);
  const current = percent(value);
  const level = preview ?? current;

  const cancel = useCallback(() => {
    gesture.current = null;
    setPreview(undefined);
  }, []);
  const step = useCallback((delta: number) => {
    if (disabled || gesture.current) {return;}
    const next = percent(current + delta);
    if (next !== current) {onChange(next);}
  }, [current, disabled, onChange]);
  // A native status update can land between key down and key up.
  const applyStep = useRef(step);
  useLayoutEffect(() => {applyStep.current = step;}, [step]);

  useLayoutEffect(() => {
    if (disabled) {cancel(); setFocused(false);}
    return () => {gesture.current = null;};
  }, [cancel, disabled]);

  useLayoutEffect(() => {
    if (!focused || disabled) {return;}
    const bind = (key: UserInputEventName, delta: number) => addInputListener(key, ({phase}) => {
      if (phase === 'PRESSED') {applyStep.current(delta);}
      return true;
    });
    const left = bind(UserInputEventName.Left, -5);
    const right = bind(UserInputEventName.Right, 5);
    return () => {left.remove(); right.remove();};
  }, [addInputListener, disabled, focused]);

  // A tap and a drag use the same responder. Only release sends a change.
  function touchLevel({nativeEvent}: GestureResponderEvent) {
    const start = gesture.current;
    const {locationX: x, locationY: y, touches} = nativeEvent;
    if (!start || disabled || !Number.isFinite(x) || width.current <= 0 || touches?.length > 1) {return;}
    if (!start.horizontal) {
      const dx = Math.abs(x - start.x);
      const dy = Math.abs(y - start.y);
      if (dy > 8 && dy >= dx) {return;}
      start.horizontal = dx > 8;
    }
    return percent(100 * x / width.current);
  }

  return (
    <TVFocusGuideView trapFocusLeft trapFocusRight
      style={[styles.row, compact && styles.compact, (focused || preview !== undefined) && styles.focused, disabled && styles.disabled]}>
      <Text numberOfLines={1} accessible={false} style={[styles.text, styles.label, compact && styles.small]}>{label}</Text>
      <View ref={track} testID={testID} accessible role="slider" aria-label={label}
        accessibilityHint={disabled ? undefined : `← ${t('volumeDown')} 5%, → ${t('volumeUp')} 5%`}
        accessibilityState={{disabled}} accessibilityValue={{min: 0, max: 100, now: level, text: `${level}%`}}
        accessibilityActions={disabled ? [] : [{name: 'increment'}, {name: 'decrement'}]}
        onAccessibilityAction={({nativeEvent: {actionName}}) => {
          if (actionName === 'increment') {step(5);}
          if (actionName === 'decrement') {step(-5);}
        }}
        focusable={!disabled}
        onFocus={() => {if (!disabled) {setFocused(true);}}}
        onBlur={() => {setFocused(false); cancel();}}
        style={styles.touchArea}
        onLayout={event => {
          const measured = event.nativeEvent.layout.width;
          if (width.current !== measured) {cancel();}
          width.current = Number.isFinite(measured) ? measured : 0;
        }}
        onStartShouldSetResponder={() => !disabled && width.current > 0}
        onResponderGrant={event => {
          gesture.current = {x: event.nativeEvent.locationX, y: event.nativeEvent.locationY, horizontal: false};
          const initial = touchLevel(event);
          if (initial === undefined) {cancel();} else {setPreview(initial);}
        }}
        onResponderMove={event => {
          const next = touchLevel(event);
          if (next === undefined) {cancel();} else {setPreview(next);}
        }}
        onResponderTerminate={cancel}
        onResponderRelease={event => {
          const next = touchLevel(event);
          cancel();
          if (next === undefined) {return;}
          track.current?.focus();
          if (next !== current) {onChange(next);}
        }}>
        <View style={styles.track} pointerEvents="none">
          <View style={[styles.fill, {width: `${level}%`}]}>
            <View style={styles.thumb} />
          </View>
        </View>
      </View>
      <Text accessible={false} style={[styles.text, styles.reading, compact && styles.small]}>{level}%</Text>
    </TVFocusGuideView>
  );
}

const createStyles = (palette: BrandPalette) => StyleSheet.create({
  row: {
    width: '100%', maxWidth: 760, height: 52, flexDirection: 'row', alignItems: 'center',
    paddingHorizontal: 14, borderRadius: 12, borderWidth: 3, borderColor: 'transparent', backgroundColor: palette.button,
  },
  compact: {height: 48},
  focused: {borderColor: palette.accent, backgroundColor: palette.selected},
  disabled: {opacity: 0.55},
  text: {color: palette.text, fontSize: 19},
  label: {maxWidth: '40%'},
  small: {fontSize: 16},
  reading: {width: 58, textAlign: 'right'},
  touchArea: {flex: 1, height: '100%', justifyContent: 'center', marginHorizontal: 18, direction: 'ltr'},
  track: {height: 8, borderRadius: 4, borderWidth: 1, borderColor: palette.track, backgroundColor: palette.button},
  fill: {height: 6, borderRadius: 3, backgroundColor: palette.accent},
  thumb: {position: 'absolute', right: -9, top: -6, width: 18, height: 18, borderRadius: 9, backgroundColor: palette.text,
    borderWidth: 2, borderColor: palette.button},
});
