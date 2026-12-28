import {resolveLocale, translate} from '../src/i18n/locale';
import type {AppLocale} from '../src/i18n/locale';
import navigation from '../src/i18n/navigation.json';
import fireosStrings from '../src/i18n/fireosStrings.json';
import {localizedCopy} from '../src/i18n/copy';
import {germanCopy} from '../src/i18n/de';

test('follows the device language, including Fire OS aliases and regional tags', () => {
  expect(resolveLocale('de-AT')).toBe('de');
  expect(resolveLocale('ES_mx')).toBe('es');
  expect(resolveLocale('pt-PT')).toBe('pt-BR');
  expect(resolveLocale('zh-Hans-CN')).toBe('zh-CN');
  expect(resolveLocale('zh-Hant-TW')).toBe('en');
  expect(resolveLocale('fil-PH')).toBe('tl');
  expect(resolveLocale('iw-IL')).toBe('he');
  expect(resolveLocale('fi-FI')).toBe('en');
  expect(resolveLocale('')).toBe('pt-BR');
});

test('exposes shared controls and navigation for all 22 Fire OS languages', () => {
  const languages = Object.keys(fireosStrings).sort() as AppLocale[];
  const placeholders = (value: string) => (value.match(/\{\d+\}/g) ?? []).sort();
  const shared = Object.keys(fireosStrings.en).sort() as (keyof typeof fireosStrings.en)[];
  expect(languages).toHaveLength(22);
  expect(Object.keys(navigation).sort()).toEqual(languages);
  for (const language of languages) {
    expect(Object.keys(fireosStrings[language]).sort()).toEqual(shared);
    for (const key of shared) {
      expect(placeholders(fireosStrings[language][key])).toEqual(placeholders(fireosStrings.en[key]));
    }
    expect(translate(language, 'receive')).toBe(navigation[language].receive);
    expect(translate(language, 'about')).toBe(navigation[language].about);
    expect(translate(language, 'settings')).toBe(fireosStrings[language].settings);
  }
  for (const [key, [english, portuguese]] of Object.entries(localizedCopy)) {
    expect(placeholders(portuguese)).toEqual(placeholders(english));
    expect(placeholders(germanCopy[key as keyof typeof germanCopy])).toEqual(placeholders(english));
  }
  expect(translate('de', 'receive')).toBe('Empfangen');
  expect(translate('ja', 'mirrorHevc')).toBe('H.265（HEVC）');
  expect(translate('de', 'mirrorHevcHelp')).toContain('Bildschirmspiegelung');
  expect(translate('de', 'permitConnection', 'AirPlay', '127.0.0.1')).toBe('AirPlay-Verbindung von 127.0.0.1 zulassen?');
  expect(translate('fr', 'permitConnection', 'AirPlay', '127.0.0.1')).toBe('Allow the AirPlay connection from 127.0.0.1?');
  expect(translate('pt-BR', 'photoPosition', 2, 3)).toBe('Foto 2 de 3');
  expect(translate('en', 'photoPosition', 2, 3)).toMatch(/2 of 3/);
});

test('uses the same localized appearance choices and company credit as Fire OS', () => {
  const keys = ['appearanceTheme', 'appearanceLight', 'appearanceDark', 'appearanceSystem', 'developedBy'] as const;
  for (const language of Object.keys(fireosStrings) as AppLocale[]) {
    for (const key of keys) {
      expect(fireosStrings[language][key]).toBeTruthy();
      expect(translate(language, key)).toBe(fireosStrings[language][key]);
    }
  }
  expect(keys.map(key => translate('pt-BR', key))).toEqual([
    'Tema', 'Claro', 'Escuro', 'Automático (sistema)', 'Desenvolvido e mantido por',
  ]);
});
