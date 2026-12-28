import React, {useCallback, useEffect, useRef, useState} from 'react';
import {Pressable, StyleSheet, Text, View} from 'react-native';
// eslint-disable-next-line @amazon-devices/kepler/sdl-package-version-check-imports -- Supported by both Vega React Native runtimes.
import {UserInputEventName, useAddUserInputListenerCallback} from '@amazon-devices/react-native-kepler';
import TvButton from './TvButton';
import Network from './turbo-modules/BuzinNetwork';
import {useText} from './i18n/LocaleProvider';
import {useBrandStyles} from './BrandTheme';
import type {BrandPalette} from './BrandTheme';
import {maximumVideoMargin, readVideoMargin, videoMarginStyle} from './VideoViewport';

export default function CalibrationScreen({onBack}: {onBack: () => void}) {
  const t = useText();
  const styles = useBrandStyles(createStyles);
  const [margin, setMargin] = useState(readVideoMargin);
  const draft = useRef(margin);
  const [focus, setFocus] = useState('saveMargin');
  const [failed, setFailed] = useState(false);
  const addInputListener = useAddUserInputListenerCallback();

  const save = useCallback(() => {
    try {
      Network.setVideoMargin(draft.current);
    } catch {
      setFailed(true);
      return;
    }
    onBack();
  }, [onBack]);

  const change = useCallback((delta: number) => {
    draft.current = Math.max(0, Math.min(maximumVideoMargin, draft.current + delta));
    setMargin(draft.current);
    setFailed(false);
  }, []);

  useEffect(() => {
    // Keep the draft under calibration control until OK is released.
    let selectPressed = false;
    const left = addInputListener(UserInputEventName.Left, ({phase}) => {
      if (phase === 'PRESSED') {change(-1);}
      return true;
    });
    const right = addInputListener(UserInputEventName.Right, ({phase}) => {
      if (phase === 'PRESSED') {change(1);}
      return true;
    });
    const select = addInputListener(UserInputEventName.Select, ({phase}) => {
      if (phase === 'PRESSED') {
        selectPressed = true;
      } else if (phase === 'RELEASED' && selectPressed) {
        selectPressed = false;
        save();
      }
      return true;
    });
    return () => {
      left.remove();
      right.remove();
      select.remove();
    };
  }, [addInputListener, change, save]);

  function button(label: 'decrease' | 'increase' | 'saveMargin' | 'cancel', onPress: () => void) {
    // Save keeps remote focus while adjustment and cancel buttons accept taps.
    const saves = label === 'saveMargin';
    const Button = saves ? TvButton : Pressable;
    return (
      <Button
        role="button"
        focusable={saves}
        hasTVPreferredFocus={saves}
        onFocus={() => setFocus(label)}
        onBlur={() => setFocus(current => current === label ? '' : current)}
        onPress={onPress}
        style={[styles.button, focus === label && styles.focused]}>
        <Text style={styles.label}>{t(label)}</Text>
      </Button>
    );
  }

  return (
    <View style={styles.screen}>
      <View pointerEvents="none" style={[videoMarginStyle(margin), styles.outline]}>
        <View style={[styles.corner, styles.topLeft]} />
        <View style={[styles.corner, styles.topRight]} />
        <View style={[styles.corner, styles.bottomLeft]} />
        <View style={[styles.corner, styles.bottomRight]} />
      </View>
      <Text style={styles.title}>{t('calibrate')}</Text>
      <Text style={styles.label} aria-live="polite">{t('margin', margin)}</Text>
      <Text style={styles.details}>{t('calibrationAdjustHint')}</Text>
      <Text style={styles.details}>{t('calibrationSaveHint')}</Text>
      <View style={styles.actions}>
        {button('decrease', () => change(-1))}
        {button('increase', () => change(1))}
      </View>
      <View style={styles.actions}>
        {button('saveMargin', save)}
        {button('cancel', onBack)}
      </View>
      {failed && <Text style={styles.details} role="alert">{t('marginFailed')}</Text>}
    </View>
  );
}

const createStyles = (palette: BrandPalette) => StyleSheet.create({
  screen: {flex: 1, alignItems: 'center', justifyContent: 'center', gap: 20, backgroundColor: palette.background},
  outline: {borderWidth: 1, borderColor: palette.outline},
  corner: {position: 'absolute', width: 36, height: 36, borderColor: palette.accent},
  topLeft: {top: 0, left: 0, borderTopWidth: 4, borderLeftWidth: 4},
  topRight: {top: 0, right: 0, borderTopWidth: 4, borderRightWidth: 4},
  bottomLeft: {bottom: 0, left: 0, borderBottomWidth: 4, borderLeftWidth: 4},
  bottomRight: {bottom: 0, right: 0, borderBottomWidth: 4, borderRightWidth: 4},
  title: {color: palette.text, fontSize: 36, fontWeight: '600'},
  details: {color: palette.muted, fontSize: 22, textAlign: 'center', paddingHorizontal: 24},
  label: {color: palette.text, fontSize: 24},
  actions: {flexDirection: 'row', gap: 24},
  button: {
    paddingVertical: 12, paddingHorizontal: 28, borderWidth: 3,
    borderColor: 'transparent', borderRadius: 12, backgroundColor: palette.button,
  },
  focused: {borderColor: palette.accent, backgroundColor: palette.selected},
});
