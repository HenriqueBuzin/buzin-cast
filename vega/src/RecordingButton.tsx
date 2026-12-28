import React, {useEffect, useState} from 'react';
import {StyleSheet, Text, View} from 'react-native';
import Network from './turbo-modules/BuzinNetwork';
import TvButton from './TvButton';
import {useText} from './i18n/LocaleProvider';
import {useBrandStyles} from './BrandTheme';
import type {BrandPalette} from './BrandTheme';
import type {Message} from './i18n/locale';

const notices: Record<string, Message | undefined> = {
  waiting: 'recordWait',
  recording: 'recording',
  saving: 'recordSaving',
  saved: 'recordSaved',
  empty: 'recordEmpty',
  space: 'recordSpace',
  limited: 'recordLimit',
  error: 'recordError',
};

export default function RecordingButton({disabled}: {disabled: boolean}) {
  const t = useText();
  const styles = useBrandStyles(createStyles);
  const [phase, setPhase] = useState('idle');
  const [focused, setFocused] = useState(false);
  const [failed, setFailed] = useState(false);
  useEffect(() => {
    const timer = setInterval(() => {
      try {setPhase(Network.getMirrorRecordingState());}
      catch {setFailed(true);}
    }, 300);
    return () => clearInterval(timer);
  }, []);

  const notice = notices[phase];
  const active = phase === 'waiting' || phase === 'recording';
  return (
    <View style={styles.panel}>
      <TvButton role="button" disabled={disabled || phase === 'saving'} onFocus={() => setFocused(true)}
        onBlur={() => setFocused(false)} style={[styles.button, focused && styles.focused]}
        onPress={() => {
          try {
            if (active) {Network.stopMirrorRecording();}
            else {Network.startMirrorRecording();}
            setPhase(Network.getMirrorRecordingState());
            setFailed(false);
          } catch {setFailed(true);}
        }}>
        <Text style={styles.label}>{active ? t('recordStop') : t('recordAction')}</Text>
      </TvButton>
      {(failed || !!notice) && (
        <Text style={styles.message} aria-live="polite">
          {failed ? t('recordUnavailable') : notice && t(notice)}
        </Text>
      )}
    </View>
  );
}

const createStyles = (palette: BrandPalette) => StyleSheet.create({
  panel: {alignItems: 'center'},
  button: {backgroundColor: palette.button, borderWidth: 3, borderColor: 'transparent', borderRadius: 12, paddingHorizontal: 28, paddingVertical: 10},
  focused: {backgroundColor: palette.selected, borderColor: palette.accent},
  label: {color: palette.text, fontSize: 24},
  message: {color: palette.muted, fontSize: 18, paddingTop: 4},
});
