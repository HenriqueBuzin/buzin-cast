import TvButton from './TvButton';
import React, {useState} from 'react';
import {ScrollView, StyleSheet, Text, TextInput, View} from 'react-native';
import {airPlayFlags, audioCodecs, readAdvertisement} from './airPlayAdvertisement';
import {protocolFlags, readReceiverProtocols} from './receiverProtocols';
import Network from './turbo-modules/BuzinNetwork';
import {useText} from './i18n/LocaleProvider';
import {appearanceThemes, useBrandStyles, useBrandTheme} from './BrandTheme';
import type {BrandPalette} from './BrandTheme';
import type {Message} from './i18n/locale';
import {experienceProfiles, isExperienceProfile} from './experienceProfiles';
import type {ExperienceProfile} from './experienceProfiles';

type SettingSwitch = {
  id: string;
  testID?: string;
  label: string;
  hint: string;
  value: boolean | null;
  save: (enabled: boolean) => Message | void;
};

export default function SettingsScreen({onBack, onCalibration, onMirrorSettings, preferredAction = 'save'}: {
  onBack: () => void;
  onCalibration: () => void;
  onMirrorSettings?: () => void;
  preferredAction?: 'save' | 'calibration' | 'mirrorSettings';
}) {
  const t = useText();
  const styles = useBrandStyles(createStyles);
  const {palette, selection, setTheme} = useBrandTheme();
  const [name, setName] = useState(() => {
    try {return Network.getReceiverName();} catch {return '';}
  });
  const [port, setPort] = useState(() => {
    try {
      const saved = Network.getAirPlayPort();
      return saved ? String(saved) : '';
    } catch {return '';}
  });
  const [message, setMessage] = useState<Message | null>(null);
  const [autoStart, setAutoStart] = useState<boolean | null>(() => {
    try {return Network.getAirPlayAutoStart();} catch {return null;}
  });
  const [audioBackground, setAudioBackground] = useState<boolean | null>(() => {
    try {return Network.getAirPlayAudioBackground();} catch {return null;}
  });
  const [approval, setApproval] = useState<boolean | null>(() => {
    try {return Network.getConnectionApproval();} catch {return null;}
  });
  const [recovery, setRecovery] = useState<boolean | null>(() => {
    try {return Network.getNetworkRecovery();} catch {return null;}
  });
  const [autoFullscreen, setAutoFullscreen] = useState<boolean | null>(() => {
    try {return Network.getAirPlayAutoFullscreen();} catch {return null;}
  });
  const [allowNewSender, setAllowNewSender] = useState<boolean | null>(() => {
    try {return Network.getAllowNewAirPlaySender();} catch {return null;}
  });
  const [mirrorHevc, setMirrorHevc] = useState<boolean | null>(() => {
    try {return Network.getMirrorHevcEnabled();} catch {return null;}
  });
  const [advertisement, setAdvertisement] = useState(readAdvertisement);
  const [protocols, setProtocols] = useState(readReceiverProtocols);
  const [profile, setProfile] = useState<ExperienceProfile | null>(() => {
    try {
      const saved = Network.getExperienceProfile();
      return isExperienceProfile(saved) ? saved : 'default';
    } catch {return null;}
  });
  const [focus, setFocus] = useState(preferredAction === 'save' ? 'name' : preferredAction);
  const actions = [
    {id: 'save', label: t('save'), hint: t('saveReceiverName'), onPress: saveName},
    {id: 'calibration', label: t('calibrate'), hint: t('calibrateHint'), onPress: onCalibration},
    ...(onMirrorSettings ? [{id: 'mirrorSettings', label: t('mirrorVideoSettings'),
      hint: t('mirrorVideoSettingsHelp'), onPress: onMirrorSettings}] : []),
    {id: 'back', label: t('back'), hint: t('returnHome'), onPress: onBack},
  ];
  const switches = [
    {
      id: 'autoStart', label: t('autoStart'), value: autoStart,
      hint: t('autoStartHelp'),
      save: (enabled: boolean) => {Network.setAirPlayAutoStart(enabled); setAutoStart(enabled);},
    },
    {
      id: 'audioBackground', label: t('audioBackground'), value: audioBackground,
      hint: t('audioBackgroundHelp'),
      save: (enabled: boolean) => {Network.setAirPlayAudioBackground(enabled); setAudioBackground(enabled);},
    },
    {
      id: 'approval', label: t('approval'), value: approval,
      hint: t('approvalHelp'),
      save: (enabled: boolean) => {Network.setConnectionApproval(enabled); setApproval(enabled);},
    },
    {
      id: 'recovery', label: t('networkRecovery'), value: recovery,
      hint: t('networkRecoveryHelp'),
      save: (enabled: boolean) => {Network.setNetworkRecovery(enabled); setRecovery(enabled);},
    },
    {
      id: 'autoFullscreen', label: t('autoFullscreen'), value: autoFullscreen,
      hint: t('autoFullscreenHelp'),
      save: (enabled: boolean) => {Network.setAirPlayAutoFullscreen(enabled); setAutoFullscreen(enabled);},
    },
    {
      id: 'allowNewSender', label: t('allowNewAirPlaySender'), value: allowNewSender,
      hint: t('allowNewAirPlaySenderHelp'),
      save: (enabled: boolean) => {Network.setAllowNewAirPlaySender(enabled); setAllowNewSender(enabled);},
    },
    {
      id: 'mirrorHevc', label: t('mirrorHevc'), value: mirrorHevc,
      hint: t('mirrorHevcHelp'),
      save: (enabled: boolean) => {Network.setMirrorHevcEnabled(enabled); setMirrorHevc(enabled);},
    },
  ];

  /* eslint-disable no-bitwise -- Each switch owns one bit in its saved mask. */
  const advertisementSwitches = [
    {id: 'video', flag: airPlayFlags.video, label: t('advertiseVideo'), hint: t('advertiseVideoHelp')},
    {id: 'mirroring', flag: airPlayFlags.mirroring, label: t('advertiseMirroring'), hint: t('advertiseMirroringHelp')},
    {id: 'audio', flag: airPlayFlags.audio, label: t('advertiseAudio'), hint: t('advertiseAudioHelp')},
    {id: 'alac', flag: airPlayFlags.alac, label: t('advertiseAlac'), hint: t('advertiseAlacHelp')},
    {id: 'aac', flag: airPlayFlags.aac, label: t('advertiseAac'), hint: t('advertiseAacHelp')},
  ].map(({flag, ...item}) => ({
    ...item,
    testID: `airplay-advertise-${item.id}`,
    value: advertisement === null ? null : Boolean(advertisement & flag),
    save: (enabled: boolean): Message | void => {
      if (advertisement === null) {return;}
      const next = enabled ? advertisement | flag : advertisement & ~flag;
      if (!(next & audioCodecs)) {return 'advertiseCodecRequired';}
      Network.setAirPlayAdvertisement(next);
      setAdvertisement(next);
    },
  }));

  const protocolSwitches = [
    {id: 'dlna', flag: protocolFlags.dlna, label: t('settingDlna'), hint: t('settingDlnaHelp')},
    {id: 'fcast', flag: protocolFlags.fcast, label: t('settingFcast'), hint: t('settingFcastHelp')},
    {id: 'castv2', flag: protocolFlags.castv2, label: t('settingCastV2'), hint: t('settingCastV2Help')},
  ].map(({flag, ...item}) => ({
    ...item,
    value: protocols === null ? null : Boolean(protocols & flag),
    save: (enabled: boolean) => {
      if (protocols === null) {return;}
      const next = enabled ? protocols | flag : protocols & ~flag;
      Network.setReceiverProtocols(next);
      setProtocols(next);
    },
  }));
  /* eslint-enable no-bitwise */

  const focusHint = focus === 'mirrorHevc' ? t('mirrorHevcHelp')
    : [...advertisementSwitches, ...protocolSwitches].find(item => item.id === focus)?.hint;

  function renderSwitch({id, testID, label, hint, value, save}: SettingSwitch) {
    return (
      <TvButton key={id} testID={testID} role="switch" aria-label={label} accessibilityHint={hint}
        accessibilityState={{checked: value === true, disabled: value === null}}
        disabled={value === null}
        onFocus={() => {if (focus !== id) {setMessage(null);} setFocus(id);}}
        onBlur={() => setFocus(current => current === id ? '' : current)}
        style={[styles.button, focus === id && styles.focused]}
        onPress={() => {
          setFocus(id);
          try {setMessage(save(!value) ?? 'preferenceSaved');}
          catch {setMessage('preferenceFailed');}
        }}>
        <Text style={styles.switchLabel}>{label} {`· ${t(value === null ? 'unavailable' : value ? 'on' : 'off')}`}</Text>
      </TvButton>
    );
  }

  function saveName() {
    try {
      const value = name.trim();
      Network.setReceiverName(value);
      setName(value);
      setMessage('receiverNameSaved');
    } catch {
      setMessage('receiverNameFailed');
    }
  }

  function savePort(input: string) {
    const label = input.trim();
    const value = Number(label);
    if (label && (!/^\d{1,5}$/.test(label) || value > 65535)) {
      setMessage('receiverPortInvalid');
      return;
    }
    try {
      Network.setAirPlayPort(value);
      setPort(value ? String(value) : '');
      setMessage('receiverPortSaved');
    } catch {setMessage('preferenceFailed');}
  }

  return (
    <View style={styles.screen}>
      <ScrollView style={styles.list} contentContainerStyle={styles.content} keyboardShouldPersistTaps="handled">
        <Text style={styles.text}>{t('appearanceTheme')}</Text>
        <View style={styles.actions} aria-label={t('appearanceTheme')}>
          {appearanceThemes.map(theme => {
            const id = `appearance-${theme}`;
            const label = t(theme === 'light' ? 'appearanceLight' : theme === 'dark' ? 'appearanceDark' : 'appearanceSystem');
            return (
              <TvButton key={id} role="radio" aria-label={label}
                accessibilityState={{checked: selection === theme}}
                onFocus={() => {setFocus(id); setMessage(null);}}
                onBlur={() => setFocus(current => current === id ? '' : current)}
                style={[styles.button, selection === theme && styles.selected, focus === id && styles.focused]}
                onPress={() => {
                  try {setTheme(theme); setMessage('preferenceSaved');}
                  catch {setMessage('preferenceFailed');}
                }}>
                <View style={styles.radioContent}>
                  <View accessible={false} pointerEvents="none" style={[styles.radioRing, selection === theme && styles.checkedRing]}>
                    {selection === theme && <View testID="radio-selected-dot" style={styles.checkedDot} />}
                  </View>
                  <Text style={styles.label}>{label}</Text>
                </View>
              </TvButton>
            );
          })}
        </View>
        <Text style={styles.text}>{t('receiverNameShown')}</Text>
        <TextInput
          aria-label={t('receiverName')}
          accessibilityHint={t('editReceiverName')}
          value={name}
          onChangeText={setName}
          onFocus={() => setFocus('name')}
          onBlur={() => setFocus('')}
          style={[styles.input, focus === 'name' && styles.focused]}
          maxLength={48}
          autoCorrect={false}
          autoCapitalize="sentences"
        />
        <Text style={styles.text}>{t('receiverNameHelp')}</Text>
        <View style={[styles.actions, styles.portRow]}>
          <Text style={styles.text}>{t('receiverPortHelp')}</Text>
          <TextInput
            aria-label={t('receiverPort')}
            accessibilityHint={t('receiverPortHelp')}
            placeholder="0"
            placeholderTextColor={palette.muted}
            value={port}
            onChangeText={setPort}
            onSubmitEditing={({nativeEvent}) => savePort(nativeEvent.text ?? port)}
            onFocus={() => setFocus('port')}
            onBlur={() => setFocus(current => current === 'port' ? '' : current)}
            style={[styles.input, styles.portInput, focus === 'port' && styles.focused]}
            keyboardType="number-pad"
            returnKeyType="done"
            selectTextOnFocus
            autoCorrect={false}
          />
          <TvButton role="button" accessibilityHint={t('receiverPortHelp')}
            onFocus={() => setFocus('savePort')}
            onBlur={() => setFocus(current => current === 'savePort' ? '' : current)}
            style={[styles.button, focus === 'savePort' && styles.focused]} onPress={() => savePort(port)}>
            <Text style={styles.label}>{t('saveReceiverPort')}</Text>
          </TvButton>
        </View>
        <View style={styles.actions}>{switches.map(renderSwitch)}</View>
        <Text style={styles.text}>{t('airPlayAdvertisement')}</Text>
        <View style={styles.actions}>{advertisementSwitches.map(renderSwitch)}</View>
        <Text style={styles.text}>{t('profiles')}</Text>
        <View style={styles.actions} aria-label={t('profiles')}>
          {(Object.entries(experienceProfiles) as [ExperienceProfile, typeof experienceProfiles[ExperienceProfile]][]).map(([key, label]) => (
            <TvButton key={key} role="radio" aria-label={t(label)}
              accessibilityHint={t('profileHint')}
              accessibilityState={{checked: profile === key, disabled: profile === null}}
              disabled={profile === null}
              onFocus={() => setFocus(key)}
              onBlur={() => setFocus(current => current === key ? '' : current)}
              style={[styles.button, profile === key && styles.selected, focus === key && styles.focused]}
              onPress={() => {
                try {
                  Network.setExperienceProfile(key);
                  setProfile(key);
                  setMessage('profileSaved');
                } catch {setMessage('profileFailed');}
              }}>
              <View style={styles.radioContent}>
                <View accessible={false} pointerEvents="none" style={[styles.radioRing, profile === key && styles.checkedRing]}>
                  {profile === key && <View testID="radio-selected-dot" style={styles.checkedDot} />}
                </View>
                <Text style={styles.label}>{t(label)}</Text>
              </View>
            </TvButton>
          ))}
        </View>
        <Text style={styles.text}>{t('receivers')}</Text>
        <View style={styles.actions}>{protocolSwitches.map(renderSwitch)}</View>
      </ScrollView>
      <Text style={styles.text} aria-live="polite"
        testID={message === 'advertiseCodecRequired' ? 'airplay-advertise-codec-required' : undefined}>
        {message ? t(message) : focusHint}
      </Text>
      <View style={styles.actions}>
        {actions.map(({id, label, hint, onPress}) => (
          <TvButton
            key={id}
            role="button"
            accessibilityHint={hint}
            hasTVPreferredFocus={id === preferredAction}
            onFocus={() => setFocus(id)}
            onBlur={() => setFocus('')}
            style={[styles.button, focus === id && styles.focused]}
            onPress={onPress}>
            <Text style={styles.label}>{label}</Text>
          </TvButton>
        ))}
      </View>
    </View>
  );
}
const createStyles = (palette: BrandPalette) => StyleSheet.create({
  screen: {flex: 1, alignItems: 'center', paddingBottom: 8, backgroundColor: palette.background},
  list: {flex: 1, width: '100%'},
  content: {flexGrow: 1, paddingHorizontal: 24, paddingVertical: 8, justifyContent: 'center', alignItems: 'center'},
  text: {fontSize: 18, color: palette.muted, marginVertical: 5},
  input: {width: 600, maxWidth: '90%', color: palette.text, fontSize: 22, padding: 9, borderWidth: 3, borderColor: palette.outline, borderRadius: 12},
  portRow: {alignItems: 'center', marginBottom: 8},
  portInput: {width: 112},
  actions: {flexDirection: 'row', justifyContent: 'center', flexWrap: 'wrap', gap: 14},
  button: {minHeight: 44, justifyContent: 'center', paddingVertical: 7, paddingHorizontal: 22, borderWidth: 3, borderColor: 'transparent', backgroundColor: palette.button, borderRadius: 12},
  selected: {backgroundColor: palette.selected},
  focused: {borderColor: palette.accent},
  radioContent: {flexDirection: 'row', alignItems: 'center', gap: 8},
  radioRing: {width: 20, height: 20, borderRadius: 10, borderWidth: 2, borderColor: palette.muted,
    alignItems: 'center', justifyContent: 'center'},
  checkedRing: {borderColor: palette.accent},
  checkedDot: {width: 10, height: 10, borderRadius: 5, backgroundColor: palette.accent},
  label: {fontSize: 22, color: palette.text},
  switchLabel: {fontSize: 18, color: palette.text},
});
