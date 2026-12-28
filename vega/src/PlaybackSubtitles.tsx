import React, {useEffect, useRef, useState} from 'react';
import {StyleSheet, Text, View} from 'react-native';
import TvButton from './TvButton';
import {useText} from './i18n/LocaleProvider';
import {useBrandStyles} from './BrandTheme';
import type {BrandPalette} from './BrandTheme';
import type {Message} from './i18n/locale';
import Network from './turbo-modules/BuzinNetwork';
import {captionAt, parseSubtitle} from './subtitles';

export function usePlaybackSubtitles(media: number | null) {
  const t = useText();
  const [cues, setCues] = useState<ReturnType<typeof parseSubtitle>>([]);
  const [link, setLink] = useState('');
  const [message, setMessage] = useState<Message | null>(null);
  const timer = useRef<ReturnType<typeof setInterval> | null>(null);

  function stop() {
    if (timer.current !== null) {
      clearInterval(timer.current);
      timer.current = null;
      Network.stopSubtitleUpload();
    }
  }

  useEffect(() => {
    setCues([]);
    setLink('');
    setMessage(null);
    return stop;
  }, [media]);

  function select() {
    if (media === null) {return;}
    setMessage(null);
    if (link || cues.length) {
      stop();
      setLink('');
      setCues([]);
      return;
    }
    try {
      setLink(Network.startSubtitleUpload());
      timer.current = setInterval(() => {
        try {
          const received = Network.pollSubtitleUpload();
          if (!received) {return;}
          stop();
          setLink('');
          if (received === 'expired') {
            setMessage('captionExpired');
          } else {
            setCues(parseSubtitle(received));
            setMessage('captionLoaded');
          }
        } catch {
          stop();
          setLink('');
          setMessage('captionInvalid');
        }
      }, 200);
    } catch {
      setMessage('captionUploadFailed');
    }
  }

  return {
    caption: (seconds: number) => captionAt(cues, seconds),
    label: link ? t('captionCancel') : cues.length ? t('captionDisable') : t('captionImport'),
    select,
    link,
    message: message ? t(message) : '',
  };
}

export function SubtitleCaption({text}: {text: string}) {
  const styles = useBrandStyles(createStyles);
  if (!text) {return null;}
  return (
    <View pointerEvents="none" style={styles.overlay}>
      <Text style={styles.caption}>{text}</Text>
    </View>
  );
}

export function SubtitleNotice({link, message}: {link: string; message: string}) {
  const t = useText();
  const styles = useBrandStyles(createStyles);
  if (!link && !message) {return null;}
  return (
    <View style={styles.notice}>
      {!!link && <Text style={styles.note}>{t('captionInstructions')}</Text>}
      <Text aria-live="polite" style={styles.note}>{link || message}</Text>
    </View>
  );
}

export function SubtitleButton({label, onPress}: {label: string; onPress: () => void}) {
  const styles = useBrandStyles(createStyles);
  const [focused, setFocused] = useState(false);
  return (
    <TvButton role="button" onPress={onPress} onFocus={() => setFocused(true)}
      onBlur={() => setFocused(false)} style={[styles.button, focused && styles.focused]}>
      <Text style={styles.label}>{label}</Text>
    </TvButton>
  );
}

const createStyles = (palette: BrandPalette) => StyleSheet.create({
  overlay: {position: 'absolute', left: '8%', right: '8%', bottom: '8%', alignItems: 'center'},
  caption: {backgroundColor: '#000D', color: 'white', fontSize: 26, textAlign: 'center', paddingHorizontal: 12, paddingVertical: 4},
  notice: {alignItems: 'center', paddingVertical: 4},
  note: {color: palette.muted, fontSize: 18, textAlign: 'center'},
  button: {flexShrink: 1,backgroundColor: palette.button, borderWidth: 3, borderColor: 'transparent', borderRadius: 12, paddingHorizontal: 12, paddingVertical: 10},
  focused: {backgroundColor: palette.selected, borderColor: palette.accent},
  label: {color: palette.text, fontSize: 20, textAlign: 'center'},
});
