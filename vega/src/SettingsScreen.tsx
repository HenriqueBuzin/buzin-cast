import TvButton from './TvButton';
import React, {useState} from 'react';
import {StyleSheet, Text, TextInput, View} from 'react-native';
import Network from './turbo-modules/BuzinNetwork';
import {experienceProfiles, isExperienceProfile} from './experienceProfiles';
import type {ExperienceProfile} from './experienceProfiles';

export default function SettingsScreen({onBack, onCalibration}: {
  onBack: () => void;
  onCalibration: () => void;
}) {
  const [name, setName] = useState(() => {
    try {return Network.getReceiverName();} catch {return '';}
  });
  const [message, setMessage] = useState('');
  const [approval, setApproval] = useState<boolean | null>(() => {
    try {return Network.getConnectionApproval();} catch {return null;}
  });
  const [recovery, setRecovery] = useState<boolean | null>(() => {
    try {return Network.getNetworkRecovery();} catch {return null;}
  });
  const [profile, setProfile] = useState<ExperienceProfile | null>(() => {
    try {
      const saved = Network.getExperienceProfile();
      return isExperienceProfile(saved) ? saved : 'default';
    } catch {return null;}
  });
  const [focus, setFocus] = useState('name');
  const actions = [
    {id: 'save', label: 'Salvar', hint: 'Salva o nome do receptor', onPress: saveName},
    {id: 'calibration', label: 'Calibrar bordas', hint: 'Ajusta a margem da imagem', onPress: onCalibration},
    {id: 'back', label: 'Voltar', hint: 'Retorna à tela inicial', onPress: onBack},
  ];
  const switches = [
    {
      id: 'approval', label: 'Aprovar conexões dos receptores', value: approval,
      hint: 'Pede confirmação na TV antes de aceitar uma conexão',
      save: (enabled: boolean) => {Network.setConnectionApproval(enabled); setApproval(enabled);},
    },
    {
      id: 'recovery', label: 'Recuperar após queda de rede', value: recovery,
      hint: 'Volta a anunciar receptores compatíveis e tenta retomar vídeos por URL quando a rede volta',
      save: (enabled: boolean) => {Network.setNetworkRecovery(enabled); setRecovery(enabled);},
    },
  ];

  function saveName() {
    try {
      const value = name.trim();
      Network.setReceiverName(value);
      setName(value);
      setMessage('Nome salvo. Será usado na próxima ativação.');
    } catch {
      setMessage('Não foi possível salvar. Confira o nome e tente novamente.');
    }
  }

  return (
    <View style={styles.screen}>
      <Text style={styles.text}>Nome mostrado aos emissores</Text>
      <TextInput
        aria-label="Nome do receptor"
        accessibilityHint="Edita o nome exibido aos emissores"
        value={name}
        onChangeText={setName}
        onFocus={() => setFocus('name')}
        onBlur={() => setFocus('')}
        style={[styles.input, focus === 'name' && styles.focused]}
        maxLength={48}
        autoCorrect={false}
        autoCapitalize="sentences"
      />
      <Text style={styles.text}>Use um nome curto, sem ponto ou barra invertida.</Text>
      <View style={styles.actions}>
        {switches.map(({id, label, hint, value, save}) => (
          <TvButton key={id} role="switch" aria-label={label} accessibilityHint={hint}
            accessibilityState={{checked: value === true, disabled: value === null}}
            disabled={value === null}
            onFocus={() => setFocus(id)}
            onBlur={() => setFocus(current => current === id ? '' : current)}
            style={[styles.button, focus === id && styles.focused]}
            onPress={() => {
              try {save(!value); setMessage('Preferência salva.');}
              catch {setMessage('Não foi possível salvar a preferência.');}
            }}>
            <Text style={styles.switchLabel}>{label} {value === null ? '· indisponível' : value ? '· ativado' : '· desativado'}</Text>
          </TvButton>
        ))}
      </View>
      <Text style={styles.text}>Perfil de espelhamento AirPlay</Text>
      <View style={styles.actions} aria-label="Perfil de espelhamento AirPlay">
        {(Object.entries(experienceProfiles) as [ExperienceProfile, string][]).map(([key, label]) => (
          <TvButton key={key} role="radio" aria-label={label}
            accessibilityHint="Aplica o perfil ao próximo espelhamento AirPlay"
            accessibilityState={{checked: profile === key, disabled: profile === null}}
            disabled={profile === null}
            onFocus={() => setFocus(key)}
            onBlur={() => setFocus(current => current === key ? '' : current)}
            style={[styles.button, profile === key && styles.selected, focus === key && styles.focused]}
            onPress={() => {
              try {
                Network.setExperienceProfile(key);
                setProfile(key);
                setMessage('Perfil salvo para o próximo espelhamento.');
              } catch {setMessage('Não foi possível salvar o perfil.');}
            }}>
            <Text style={styles.label}>{label}</Text>
          </TvButton>
        ))}
      </View>
      <Text style={styles.text} aria-live="polite">{message}</Text>
      <View style={styles.actions}>
        {actions.map(({id, label, hint, onPress}) => (
          <TvButton
            key={id}
            role="button"
            accessibilityHint={hint}
            hasTVPreferredFocus={id === 'save'}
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
const styles = StyleSheet.create({
  screen: {flex: 1, paddingHorizontal: 24, paddingVertical: 8, justifyContent: 'center', alignItems: 'center', backgroundColor: '#081323'},
  text: {fontSize: 18, color: '#B7C9DD', marginVertical: 5},
  input: {width: 600, maxWidth: '90%', color: 'white', fontSize: 22, padding: 9, borderWidth: 3, borderColor: '#B7C9DD', borderRadius: 12},
  actions: {flexDirection: 'row', justifyContent: 'center', flexWrap: 'wrap', gap: 14},
  button: {minHeight: 44, justifyContent: 'center', paddingVertical: 7, paddingHorizontal: 22, borderWidth: 3, borderColor: 'transparent', backgroundColor: '#18334F', borderRadius: 12},
  selected: {backgroundColor: '#245578'},
  focused: {borderColor: '#69D8FF'},
  label: {fontSize: 22, color: 'white'},
  switchLabel: {fontSize: 18, color: 'white'},
});
