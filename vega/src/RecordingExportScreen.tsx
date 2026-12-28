import React, {useEffect, useState} from 'react';
import {AppState, StyleSheet, Text, View} from 'react-native';
import TvButton from './TvButton';
import {useText} from './i18n/LocaleProvider';
import {useBrandStyles} from './BrandTheme';
import type {BrandPalette} from './BrandTheme';
import type {Message} from './i18n/locale';
import Network from './turbo-modules/BuzinNetwork';

const status: Record<string, Message | undefined> = {
  ready: 'exportInstructions',
  sending: 'exportSending',
  sent: 'exportSent',
  expired: 'exportExpired',
  error: 'exportFailed',
  closed: 'exportClosed',
};

export default function RecordingExportScreen({name, onBack, download = false}: {name: string; onBack: () => void; download?: boolean}) {
  const t = useText();
  const styles = useBrandStyles(createStyles);
  const [link, setLink] = useState('');
  const [phase, setPhase] = useState('ready');
  useEffect(() => {
    let timer: ReturnType<typeof setInterval> | undefined;
    let opened = false;
    function close() {
      if (timer !== undefined) {
        clearInterval(timer);
        timer = undefined;
      }
      if (opened) {
        opened = false;
        Network.stopRecordingExport();
      }
    }
    try {
      setLink(download ? Network.startDownloadExport(name) : Network.startRecordingExport(name));
      opened = true;
      timer = setInterval(() => {
        try {
          const snapshot = Network.getRecordingExportState();
          setPhase(snapshot);
          if (snapshot !== 'ready' && snapshot !== 'sending') {close();}
        } catch {
          close();
          setPhase('error');
        }
      }, 200);
    } catch {setPhase('error');}
    const listener = AppState.addEventListener('change', state => {
      if (state !== 'active' && opened) {
        close();
        setPhase('closed');
      }
    });
    return () => {listener.remove(); close();};
  }, [download, name]);
  const notice = status[phase];

  return (
    <View style={styles.screen}>
      <Text style={styles.title}>{download ? t('exportDownloadTitle') : t('exportRecordingTitle')}</Text>
      <Text style={styles.details}>{name}</Text>
      <Text aria-live="polite" style={styles.details}>{notice && t(notice)}</Text>
      {phase === 'ready' && !!link && <Text selectable style={styles.link}>{link}</Text>}
      <TvButton role="button" hasTVPreferredFocus onPress={onBack} style={styles.button}>
        <Text style={styles.label}>{phase === 'ready' || phase === 'sending' ? t('exportCancel') : t('libraryBack')}</Text>
      </TvButton>
    </View>
  );
}

const createStyles = (palette: BrandPalette) => StyleSheet.create({
  screen: {flex: 1, padding: 24, alignItems: 'center', justifyContent: 'center', gap: 16, backgroundColor: palette.background},
  title: {color: palette.text, fontSize: 28},
  details: {color: palette.muted, fontSize: 20, textAlign: 'center'},
  link: {color: palette.text, fontSize: 26},
  button: {backgroundColor: palette.selected, borderRadius: 12, borderWidth: 3, borderColor: palette.accent, paddingHorizontal: 24, paddingVertical: 10},
  label: {color: palette.text, fontSize: 22},
});
