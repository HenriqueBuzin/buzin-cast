import React, {useState} from 'react';
import {StyleSheet, Text, View} from 'react-native';
import {airPlayFlags, defaultAdvertisement, readAdvertisement} from './airPlayAdvertisement';
import {HubProtocol, HubStatus, protocolNames} from './receiverHub';
import {useText} from './i18n/LocaleProvider';
import {useBrandStyles} from './BrandTheme';
import type {BrandPalette} from './BrandTheme';
import Network from './turbo-modules/BuzinNetwork';

export default function ReceiverWelcome({status, pin, failed, approving}: {
  status: HubStatus; pin: string; failed: boolean; approving: boolean;
}) {
  const t = useText();
  const styles = useBrandStyles(createStyles);
  const [name] = useState(() => {
    try {return Network.getReceiverName();} catch {return '';}
  });
  const [advertisement] = useState(() => readAdvertisement() ?? defaultAdvertisement);
  /* eslint-disable no-bitwise -- Use the discovery capabilities independently of the audio codecs. */
  const mirroring = Boolean(advertisement & airPlayFlags.mirroring);
  const video = Boolean(advertisement & airPlayFlags.video);
  const audio = Boolean(advertisement & airPlayFlags.audio);
  /* eslint-enable no-bitwise */
  const hidden = status.mirror === 'ready' && !mirroring && !video && !audio;
  const showHelp = status.mirror === 'ready' && !approving;
  const destination = mirroring ? 'stepMirror' : video ? 'stepVideo' : 'stepMusic';
  const protocols = Object.keys(status) as HubProtocol[];
  const ready = protocols.filter(id => status[id] === 'ready');
  const advertised = ready.filter(id => id !== 'mirror' || !hidden);
  const unavailable = protocols.filter(id => status[id] === 'failed');
  const available = ready.length > 0;
  const error = failed || (!available && unavailable.length > 0);
  return (
    <View style={styles.content}>
      <View style={styles.identity}>
        <View style={styles.indicator}>
          <View style={[styles.dot, available && styles.online, error && styles.offline]} />
          <Text style={styles.status} aria-live="polite">
            {error ? t('receiverStartFailed') : available ? t('receiverReady') : t('loading')}
          </Text>
        </View>
        <Text style={styles.eyebrow}>{t(hidden && !advertised.length ? 'receiverName' : 'receiverLabel')}</Text>
        <Text style={styles.name} numberOfLines={2} adjustsFontSizeToFit>{name}</Text>
        {advertised.length > 0 && <Text style={styles.services}>{advertised.map(id => protocolNames[id]).join('  ·  ')}</Text>}
        {showHelp && audio && <Text style={styles.audio}>{t('audioInstructions')}</Text>}
        {status.mirror === 'ready' && !!pin && <Text style={styles.pin}>PIN  {pin}</Text>}
        {available && unavailable.length > 0 &&
          <Text style={styles.warning} aria-live="polite">
            {t('receiverStartFailed')} · {unavailable.map(id => protocolNames[id]).join(', ')}
          </Text>}
      </View>
      {showHelp && hidden && (
        <View style={styles.steps}>
          <Text style={styles.heading} testID="airplay-hidden">{t('airPlayHidden')}</Text>
          <Text style={styles.help}>{t('airPlayShow')}</Text>
        </View>
      )}
      {showHelp && !hidden && (
        <View style={styles.steps}>
          <Text style={styles.heading}>{t('connectHeading')}</Text>
          {(['stepWifi', destination, 'stepChoose'] as const).map((key, index) => (
            <View key={key} style={styles.step}>
              <Text style={styles.number}>0{index + 1}</Text>
              <Text style={[styles.instruction, styles.help]}
                testID={key === 'stepVideo' ? 'airplay-step-video' : key === 'stepMusic' ? 'airplay-step-music' : undefined}>
                {t(key)}
              </Text>
            </View>
          ))}
        </View>
      )}
    </View>
  );
}

const createStyles = (palette: BrandPalette) => StyleSheet.create({
  content: {flex: 1, width: '94%', maxWidth: 1050, flexDirection: 'row', alignItems: 'center', gap: 34},
  identity: {flex: 1, alignItems: 'flex-start'},
  indicator: {flexDirection: 'row', alignItems: 'center', gap: 10, marginBottom: 26},
  dot: {height: 12, width: 12, borderRadius: 6, backgroundColor: palette.muted},
  online: {backgroundColor: palette.success},
  offline: {backgroundColor: palette.error},
  status: {color: palette.text, fontSize: 19, flexShrink: 1},
  eyebrow: {fontSize: 14, color: palette.muted, fontWeight: 'bold'},
  name: {fontSize: 38, fontWeight: 'bold', color: palette.text, marginVertical: 8, maxWidth: '100%'},
  services: {fontSize: 17, color: palette.emphasis},
  audio: {fontSize: 17, lineHeight: 22, color: palette.text, marginTop: 16},
  pin: {fontSize: 34, color: palette.text, fontWeight: 'bold', marginTop: 18},
  warning: {fontSize: 16, color: palette.error, marginTop: 14},
  steps: {flex: 1, borderRadius: 20, padding: 24, gap: 18, backgroundColor: palette.surface},
  heading: {fontWeight: 'bold', fontSize: 22, color: palette.text},
  step: {flexDirection: 'row', gap: 14},
  number: {fontSize: 19, fontWeight: 'bold', color: palette.accent},
  instruction: {flex: 1},
  help: {color: palette.text, fontSize: 17, lineHeight: 22},
});
