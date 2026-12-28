import React, {useCallback, useEffect, useState} from 'react';
import {ScrollView, StyleSheet, Text, View} from 'react-native';
import TvButton from './TvButton';
import {useText} from './i18n/LocaleProvider';
import {useBrandStyles} from './BrandTheme';
import type {BrandPalette} from './BrandTheme';
import type {Message} from './i18n/locale';
import RecordingExportScreen from './RecordingExportScreen';
import Network from './turbo-modules/BuzinNetwork';
import DownloadButton from './DownloadButton';

type Entry = {name: string; bytes: number};

export default function RecordingLibrary({onBack, onPlay, downloads = false}: {
  onBack: () => void;
  onPlay: (title: string, url: string) => void;
  downloads?: boolean;
}) {
  const t = useText();
  const styles = useBrandStyles(createStyles);
  const [entries, setEntries] = useState<Entry[]>([]);
  const [message, setMessage] = useState<Message | null>(null);
  const [focused, setFocused] = useState('back');
  const [confirm, setConfirm] = useState('');
  const [exportName, setExportName] = useState('');
  const refresh = useCallback(() => {
    try {
      const parsed: Entry[] = JSON.parse(downloads ? Network.listMediaDownloads() : Network.listMirrorRecordings());
      if (!Array.isArray(parsed)) {throw new Error('Invalid recording library');}
      setEntries(parsed);
      setMessage(null);
    } catch {setMessage('libraryError');}
  }, [downloads]);
  useEffect(() => {refresh();}, [refresh]);

  function button(id: string, label: string, action: () => void, primary = false) {
    return (
      <TvButton key={id} role="button" hasTVPreferredFocus={primary}
        onFocus={() => setFocused(id)} onBlur={() => setFocused(value => value === id ? '' : value)}
        onPress={action} style={[styles.button, focused === id && styles.focused]}>
        <Text style={styles.label}>{label}</Text>
      </TvButton>
    );
  }
  if (exportName) {
    return <RecordingExportScreen name={exportName} download={downloads} onBack={() => setExportName('')} />;
  }
  return (
    <View style={styles.screen}>
      <Text style={styles.title}>{downloads ? t('downloads') : t('recordings')}</Text>
      {downloads && <DownloadButton onSaved={refresh} />}
      {!!message && <Text style={styles.details} aria-live="polite">{message && t(message)}</Text>}
      {!entries.length && !message && <Text style={styles.details}>{downloads ? t('downloadsEmpty') : t('recordingsEmpty')}</Text>}
      <ScrollView style={styles.list} contentContainerStyle={styles.rows}>
        {entries.map(({name, bytes}) => (
          <View key={name} style={styles.row}>
            <Text style={styles.details}>{name} · {(bytes / 1024 / 1024).toFixed(1)} MiB</Text>
            <View style={styles.actions}>
              {confirm === name ? (
                <>
                  {button(name + 'cancel', t('cancel'), () => setConfirm(''), true)}
                  {button(name + 'delete', t('confirmDelete'), () => {
                    setConfirm('');
                    try {
                      if (downloads) {Network.removeMediaDownload(name);}
                      else {Network.removeMirrorRecording(name);}
                      refresh();
                    } catch {setMessage(downloads ? 'deleteDownloadFailed' : 'deleteRecordingFailed');}
                  })}
                </>
              ) : (
                <>
                  {button(name + 'play', t('play'), () => {
                    try {onPlay(name, downloads ? Network.getMediaDownloadUrl(name) : Network.getMirrorRecordingUrl(name));}
                    catch {setMessage(downloads ? 'openDownloadFailed' : 'openRecordingFailed');}
                  }, !confirm && name === entries[0].name)}
                  {button(name + 'export', t('exportFile'), () => setExportName(name))}
                  {button(name + 'remove', t('deleteFile'), () => setConfirm(name))}
                </>
              )}
            </View>
          </View>
        ))}
      </ScrollView>
      <View style={styles.actions}>
        {button('refresh', t('refreshLibrary'), refresh)}
        {button('back', t('back'), onBack, !entries.length)}
      </View>
    </View>
  );
}

const createStyles = (palette: BrandPalette) => StyleSheet.create({
  screen: {flex: 1, padding: 24, alignItems: 'center', backgroundColor: palette.background},
  title: {color: palette.text, fontSize: 28, marginBottom: 12},
  details: {color: palette.muted, fontSize: 20},
  list: {width: '90%', flex: 1},
  rows: {gap: 12},
  row: {padding: 12, gap: 8, backgroundColor: palette.panel, borderRadius: 8},
  actions: {flexDirection: 'row', gap: 12, flexWrap: 'wrap'},
  button: {backgroundColor: palette.button, borderRadius: 12, borderWidth: 3, borderColor: 'transparent', paddingHorizontal: 24, paddingVertical: 10},
  focused: {backgroundColor: palette.selected, borderColor: palette.accent},
  label: {color: palette.text, fontSize: 22},
});
