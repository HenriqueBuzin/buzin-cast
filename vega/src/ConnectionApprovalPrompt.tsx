import React, {useState} from 'react';
import {StyleSheet, Text, View} from 'react-native';
import TvButton from './TvButton';
import {useText} from './i18n/LocaleProvider';
import {useBrandStyles} from './BrandTheme';
import type {BrandPalette} from './BrandTheme';
import type {ConnectionApprovalRequest} from './connectionApproval';

export default function ConnectionApprovalPrompt({request, protocol, onAnswer}: {
  request: ConnectionApprovalRequest;
  protocol: 'DLNA' | 'FCast' | 'AirPlay' | 'Cast V2';
  onAnswer: (id: number, allow: boolean) => void;
}) {
  const t = useText();
  const styles = useBrandStyles(createStyles);
  const [focus, setFocus] = useState<boolean | null>(false);
  return (
    <View style={styles.panel}>
      <Text style={styles.details} aria-live="polite">
        {protocol === 'DLNA'
          ? t('permitDlna', request.peer)
          : t('permitConnection', protocol, request.peer)}
      </Text>
      <View style={styles.actions}>
        {[false, true].map(allow => (
          <TvButton
            key={String(allow)}
            role="button"
            hasTVPreferredFocus={!allow}
            onFocus={() => setFocus(allow)}
            onBlur={() => setFocus(current => current === allow ? null : current)}
            style={[styles.button, focus === allow && styles.focused]}
            onPress={() => onAnswer(request.id, allow)}>
            <Text style={styles.label}>{allow ? t('allow') : t('decline')}</Text>
          </TvButton>
        ))}
      </View>
    </View>
  );
}

const createStyles = (palette: BrandPalette) => StyleSheet.create({
  panel: {alignItems: 'center', gap: 12, marginBottom: 16},
  details: {color: palette.muted, fontSize: 20, textAlign: 'center'},
  actions: {flexDirection: 'row', gap: 24},
  button: {paddingVertical: 10, paddingHorizontal: 28, borderWidth: 3, borderColor: 'transparent', borderRadius: 12, backgroundColor: palette.button},
  focused: {borderColor: palette.accent, backgroundColor: palette.selected},
  label: {fontSize: 24, color: palette.text},
});
