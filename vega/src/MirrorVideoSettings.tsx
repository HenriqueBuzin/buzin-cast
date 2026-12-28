import React, {useLayoutEffect, useState} from 'react';
import {ScrollView, StyleSheet, Text, View} from 'react-native';
import TvButton from './TvButton';
import {readMirrorVideoOverride, validMirrorVideoOverride} from './experienceProfiles';
import {useText} from './i18n/LocaleProvider';
import {useBrandStyles} from './BrandTheme';
import type {BrandPalette} from './BrandTheme';
import type {Message} from './i18n/locale';
import Network from './turbo-modules/BuzinNetwork';

const sizes = {
  profile: [0, 0],
  hd: [1280, 720],
  fullHd: [1920, 1080],
  uhd: [3840, 2160],
} as const;
const presets = Object.keys(sizes) as (keyof typeof sizes)[];
type Preset = keyof typeof sizes | 'custom';
type Field = 'width' | 'height' | 'fps';
const fieldLabels = {width: 'mirrorWidth', height: 'mirrorHeight', fps: 'mirrorMaxFps'} as const;
const fieldPlaceholders = {width: '—', height: '—', fps: '1–60'};

export default function MirrorVideoSettings({onBack, closeEditorRef}: {
  onBack: () => void;
  closeEditorRef: React.MutableRefObject<(() => void) | null>;
}) {
  const t = useText();
  const styles = useBrandStyles(createStyles);
  const [initial] = useState(readMirrorVideoOverride);
  const [preset, setPreset] = useState<Preset>(() => presets.find(key =>
    sizes[key][0] === initial.width && sizes[key][1] === initial.height) ?? 'custom');
  const [values, setValues] = useState(() => ({
    width: preset === 'custom' ? String(initial.width) : '',
    height: preset === 'custom' ? String(initial.height) : '',
    fps: initial.fps ? String(initial.fps) : '',
  }));
  const {width, height, fps} = values;
  const [editing, setEditing] = useState<Field | null>(null);
  const [draft, setDraft] = useState('');
  const [preferredFocus, setPreferredFocus] = useState<string>(preset);
  const [focus, setFocus] = useState<string>(preset);
  const [message, setMessage] = useState<Message | null>(null);

  useLayoutEffect(() => {
    if (!editing) {return;}
    closeEditorRef.current = () => setEditing(null);
    return () => {closeEditorRef.current = null;};
  }, [closeEditorRef, editing]);

  function save() {
    const size = preset === 'custom' ? [Number(width), Number(height)] : sizes[preset];
    const value = {width: size[0], height: size[1], fps: Number(fps)};
    if ((preset === 'custom' && (!value.width || !value.height)) || !validMirrorVideoOverride(value)) {
      setMessage('mirrorVideoSettingsInvalid');
      return;
    }
    try {
      Network.setMirrorVideoOverride(value.width, value.height, value.fps);
      setValues(current => ({...current, fps: value.fps ? String(value.fps) : ''}));
      setMessage('preferenceSaved');
    } catch {setMessage('preferenceFailed');}
  }

  function button(id: string, label: string, onPress: () => void, selected?: boolean, accessibleLabel?: string) {
    return (
      <TvButton key={id} role={selected === undefined ? 'button' : 'radio'}
        aria-label={accessibleLabel}
        accessibilityState={selected === undefined ? undefined : {checked: selected}}
        hasTVPreferredFocus={id === (editing ? 'digit-1' : preferredFocus)}
        onFocus={() => setFocus(id)} onBlur={() => setFocus(current => current === id ? '' : current)}
        onPress={onPress} style={[styles.button, selected && styles.selected, focus === id && styles.focused]}>
        {selected === undefined ? <Text style={styles.label}>{label}</Text> : (
          <View style={styles.radioContent}>
            <View accessible={false} pointerEvents="none" style={[styles.radioRing, selected && styles.checkedRing]}>
              {selected && <View testID="radio-selected-dot" style={styles.checkedDot} />}
            </View>
            <Text style={styles.label}>{label}</Text>
          </View>
        )}
      </TvButton>
    );
  }

  function field(id: Field) {
    const label = t(fieldLabels[id]);
    const value = values[id] || fieldPlaceholders[id];
    return (
      <View style={styles.field}>
        {id !== 'fps' && <Text style={styles.details}>{label}</Text>}
        {button(id, value, () => {
          setPreferredFocus(id);
          setDraft(values[id]);
          setEditing(id);
        }, undefined, `${label}, ${values[id] || (id === 'fps' ? t('mirrorProfileValue') : '—')}`)}
      </View>
    );
  }

  if (editing) {
    const limit = editing === 'fps' ? 2 : 4;
    return (
      <View style={[styles.screen, styles.editor]}>
        <Text style={styles.title}>{t(fieldLabels[editing])}</Text>
        <Text style={styles.value} aria-live="polite">{draft || '—'}</Text>
        <View style={styles.row}>
          {Array.from('1234567890', digit => button(`digit-${digit}`, digit,
            () => setDraft(current => current.length < limit ? current + digit : current)))}
        </View>
        <View style={styles.row}>
          {button('clear', t('clear'), () => setDraft(''))}
          {button('confirm', t('confirm'), () => {
            setValues(current => ({...current, [editing]: draft}));
            setMessage(null);
            setEditing(null);
          })}
          {button('cancel', t('cancel'), () => setEditing(null))}
        </View>
      </View>
    );
  }

  return (
    <View style={styles.screen}>
      <Text style={styles.title}>{t('mirrorVideoSettings')}</Text>
      <Text style={styles.details}>{t('mirrorVideoSettingsHelp')}</Text>
      <ScrollView style={styles.list} contentContainerStyle={styles.content} keyboardShouldPersistTaps="handled">
        <Text style={styles.heading}>{t('mirrorResolution')}</Text>
        <View style={styles.row}>
          {presets.map(key => button(key, key === 'profile' ? t('mirrorProfileValue') : sizes[key].join(' × '),
            () => {setPreset(key); setPreferredFocus(key); setMessage(null);}, preset === key))}
          {button('custom', t('mirrorCustomSize'), () => {
            setPreset('custom'); setPreferredFocus('custom'); setMessage(null);
          }, preset === 'custom')}
        </View>
        {preset === 'custom' && <View style={styles.row}>
          {field('width')}
          {field('height')}
        </View>}
        <Text style={styles.heading}>{t('mirrorMaxFps')}</Text>
        <View style={styles.row}>
          {['', '30', '60'].map(value => button(`rate-${value}`, value ? `${value} fps` : t('mirrorProfileValue'),
            () => {setValues(current => ({...current, fps: value})); setMessage(null);}, fps === value))}
          {field('fps')}
        </View>
      </ScrollView>
      {message && <Text style={styles.details} aria-live="polite">{t(message)}</Text>}
      <View style={styles.row}>
        {button('save', t('save'), save)}
        {button('back', t('back'), onBack)}
      </View>
    </View>
  );
}

const createStyles = (palette: BrandPalette) => StyleSheet.create({
  screen: {flex: 1, padding: 32, alignItems: 'center', backgroundColor: palette.background, gap: 10},
  editor: {justifyContent: 'center', gap: 20},
  title: {fontSize: 30, color: palette.text},
  value: {fontSize: 34, color: palette.text},
  list: {flex: 1, width: '100%'},
  content: {flexGrow: 1, justifyContent: 'center', gap: 14, paddingVertical: 8},
  heading: {fontSize: 21, color: palette.text, textAlign: 'center'},
  details: {fontSize: 18, color: palette.muted, textAlign: 'center'},
  row: {flexDirection: 'row', flexWrap: 'wrap', justifyContent: 'center', alignItems: 'center', gap: 12},
  field: {alignItems: 'center', gap: 4},
  button: {backgroundColor: palette.button, borderRadius: 12, paddingHorizontal: 18, paddingVertical: 10,
    borderWidth: 3, borderColor: 'transparent', minHeight: 44, justifyContent: 'center'},
  selected: {backgroundColor: palette.selected},
  focused: {borderColor: palette.accent},
  radioContent: {flexDirection: 'row', alignItems: 'center', gap: 8},
  radioRing: {width: 20, height: 20, borderRadius: 10, borderWidth: 2, borderColor: palette.muted,
    alignItems: 'center', justifyContent: 'center'},
  checkedRing: {borderColor: palette.accent},
  checkedDot: {width: 10, height: 10, borderRadius: 5, backgroundColor: palette.accent},
  label: {fontSize: 21, color: palette.text},
});
