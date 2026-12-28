import React, {useEffect, useState} from 'react';
import {StyleSheet, Text, TextInput, View} from 'react-native';
import TvButton from './TvButton';
import {useText} from './i18n/LocaleProvider';
import {useBrandStyles, useBrandTheme} from './BrandTheme';
import type {BrandPalette} from './BrandTheme';
import type {Message} from './i18n/locale';
import Network from './turbo-modules/BuzinNetwork';

const messages: Record<string, Message | undefined> = {
  connecting: 'relayWaitingConnect',
  waiting: 'relayPaired',
  sending: 'relaySending',
  ending: 'relayEnding',
  ended: 'relayEnded',
  error: 'relayFailed',
};

export default function RelaySenderControls({disabled}: {disabled: boolean}) {
  const t = useText();
  const styles = useBrandStyles(createStyles);
  const {palette} = useBrandTheme();
  const [editing, setEditing] = useState(false);
  const [phase, setPhase] = useState('idle');
  const [host, setHost] = useState('');
  const [port, setPort] = useState('');
  const [code, setCode] = useState('');
  const [error, setError] = useState<Message | null>(null);

  useEffect(() => {
    const timer = setInterval(() => {
      try {setPhase(Network.getRelaySenderState());}
      catch {setPhase('error');}
    }, 300);
    return () => clearInterval(timer);
  }, []);

  function connect() {
    const portNumber = Number(port);
    if (!host.trim() || !/^\d{1,5}$/.test(port) || portNumber < 1 || portNumber > 65535 ||
        !/^[A-Z0-9]{12}$/i.test(code.replace(/[ -]/g, ''))) {
      setError('relayInputRequired');
      return;
    }
    try {
      Network.startRelaySender(host.trim(), portNumber, code);
      setPhase('connecting');
      setError(null);
      setCode('');
      setEditing(false);
    } catch {
      setError('relayIpError');
    }
  }

  const notice = error ?? (!editing ? messages[phase] : undefined);
  const active = ['connecting', 'waiting', 'sending', 'ending'].includes(phase);
  return (
    <View style={styles.panel}>
      {editing && (
        <View style={styles.row}>
          <TextInput aria-label={t('relayIp')} accessibilityHint={t('relayIpHint')} placeholder={t('relayIp')} placeholderTextColor={palette.muted}
            value={host} onChangeText={setHost} maxLength={15} autoCapitalize="none" autoCorrect={false}
            style={[styles.input, styles.host]} />
          <TextInput aria-label={t('relayPort')} accessibilityHint={t('relayPortHint')} placeholder={t('relayPort')} placeholderTextColor={palette.muted}
            value={port} onChangeText={setPort} maxLength={5} keyboardType="numeric" style={styles.input} />
          <TextInput aria-label={t('relayCode')} accessibilityHint={t('relayCodeHint')} placeholder={t('relayCodePlaceholder')} placeholderTextColor={palette.muted}
            value={code} onChangeText={setCode} maxLength={16} autoCapitalize="characters" autoCorrect={false}
            style={[styles.input, styles.host]} />
        </View>
      )}
      <View style={styles.row}>
        {editing ? (
          <>
            <RelayButton label={t('relayConnect')} disabled={disabled} onPress={connect} />
            <RelayButton label={t('cancel')} onPress={() => {setEditing(false); setError(null); setCode('');}} />
          </>
        ) : (
          <RelayButton label={active ? t('relayStop') : t('relayStart')} disabled={disabled || phase === 'ending'}
            onPress={() => {
              if (active) {
                try {Network.stopRelaySender(); setPhase(Network.getRelaySenderState());} catch {setPhase('error');}
              } else {
                setEditing(true);
              }
            }} />
        )}
      </View>
      {notice && (
        <Text style={styles.message} aria-live="polite">{t(notice)}</Text>
      )}
    </View>
  );
}

function RelayButton({label, disabled, onPress}: {label: string; disabled?: boolean; onPress: () => void}) {
  const styles = useBrandStyles(createStyles);
  const [focused, setFocused] = useState(false);
  return (
    <TvButton role="button" disabled={disabled} onFocus={() => setFocused(true)} onBlur={() => setFocused(false)}
      style={[styles.button, focused && styles.focused]} onPress={onPress}>
      <Text style={styles.label}>{label}</Text>
    </TvButton>
  );
}

const createStyles = (palette: BrandPalette) => StyleSheet.create({
  panel: {alignItems: 'center', gap: 6},
  row: {flexDirection: 'row', gap: 8, flexWrap: 'wrap', justifyContent: 'center'},
  input: {color: palette.text, borderRadius: 8, borderWidth: 2, borderColor: palette.outline, padding: 8, minWidth: 90, fontSize: 19},
  host: {minWidth: 175},
  button: {backgroundColor: palette.button, borderRadius: 12, borderWidth: 3, borderColor: 'transparent', paddingHorizontal: 24, paddingVertical: 10},
  focused: {backgroundColor: palette.selected, borderColor: palette.accent},
  label: {color: palette.text, fontSize: 22},
  message: {color: palette.muted, fontSize: 18, textAlign: 'center'},
});
