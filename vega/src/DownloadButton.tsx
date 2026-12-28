import React, {useCallback, useEffect, useState} from 'react';
import {StyleSheet, Text, View} from 'react-native';
import Network from './turbo-modules/BuzinNetwork';
import TvButton from './TvButton';
import {useText} from './i18n/LocaleProvider';
import type {Message} from './i18n/locale';

const notices: Record<string, Message | undefined> = {
  cancelling: 'downloadCancelling',
  cancelled: 'downloadCancelled',
  saved: 'downloadSaved',
  error: 'downloadFailed',
};

export default function DownloadButton({url, blocked = false, onSaved}: {
  url?: string;
  blocked?: boolean;
  onSaved?: () => void;
}) {
  const t = useText();
  const [status, setStatus] = useState({phase: 'idle', percent: -1});
  const [focused, setFocused] = useState(false);
  const [failed, setFailed] = useState(false);
  const refresh = useCallback(() => {
    try {setStatus(JSON.parse(Network.getMediaDownloadState()));}
    catch {setFailed(true);}
  }, []);

  useEffect(() => {
    refresh();
    const timer = setInterval(refresh, 300);
    return () => clearInterval(timer);
  }, [refresh]);
  useEffect(() => {
    if (status.phase === 'saved') {onSaved?.();}
  }, [status.phase, onSaved]);

  const working = status.phase === 'downloading';
  const notice = notices[status.phase];
  const message = failed ? t('downloadUnavailable') : working
    ? status.percent < 0 ? t('downloadPreparing') : t('downloadProgress', status.percent)
    : notice ? t(notice) : '';
  if (!working && !url && !message) {return null;}
  return (
    <View style={styles.panel}>
      {(working || !!url) && (
        <TvButton role="button" disabled={!working && (blocked || status.phase === 'cancelling')}
          onFocus={() => setFocused(true)} onBlur={() => setFocused(false)}
          style={[styles.button, focused && styles.focused]}
          onPress={() => {
            try {
              if (working) {Network.cancelMediaDownload();}
              else if (url) {Network.startMediaDownload(url);}
              setFailed(false);
              refresh();
            } catch {setFailed(true);}
          }}>
          <Text style={styles.label}>{working ? t('downloadCancel') : t('downloadAction')}</Text>
        </TvButton>
      )}
      {!!message && <Text style={styles.message} aria-live="polite">{message}</Text>}
    </View>
  );
}

const styles = StyleSheet.create({
  panel: {alignItems: 'center', flexShrink: 1},
  button: {backgroundColor: '#18334F', borderWidth: 3, borderColor: 'transparent', borderRadius: 12, paddingHorizontal: 12, paddingVertical: 10},
  focused: {backgroundColor: '#245578', borderColor: '#69D8FF'},
  label: {color: 'white', fontSize: 20, textAlign: 'center'},
  message: {color: '#B7C9DD', fontSize: 18, paddingTop: 4},
});
