import fireosStrings from './fireosStrings.json';
import navigation from './navigation.json';
import {localizedCopy, portugueseShared} from './copy';
import {germanCopy} from './de';

export type AppLocale = keyof typeof navigation;
export type Message = keyof typeof navigation.en | keyof typeof fireosStrings.en | keyof typeof localizedCopy;

const localesByLanguage: Record<string, AppLocale> = {
  ar: 'ar', cs: 'cs', de: 'de', el: 'el', en: 'en', es: 'es', fr: 'fr',
  he: 'he', iw: 'he', hi: 'hi', it: 'it', ja: 'ja', kk: 'kk', ko: 'ko', kw: 'kw',
  nl: 'nl', pl: 'pl', pt: 'pt-BR', ru: 'ru', sv: 'sv', fil: 'tl', tl: 'tl',
  vi: 'vi', zh: 'zh-CN',
};

export function resolveLocale(tag: string | null | undefined): AppLocale {
  if (!tag?.trim()) {return 'pt-BR';}
  const [language, ...subtags] = tag.trim().toLowerCase().split(/[-_]/);
  if (language === 'zh' && subtags.some(part => ['hant', 'tw', 'hk', 'mo'].includes(part))) {
    return 'en';
  }
  return Object.prototype.hasOwnProperty.call(localesByLanguage, language) ? localesByLanguage[language] : 'en';
}

export function translate(locale: AppLocale, key: Message, ...values: (string | number)[]): string {
  const shared: Readonly<Partial<Record<Message, string>>> = fireosStrings[locale];
  const nav: Readonly<Partial<Record<Message, string>>> = navigation[locale];
  const pt: Readonly<Partial<Record<Message, string>>> = portugueseShared;
  const de: Readonly<Partial<Record<Message, string>>> = germanCopy;
  const custom: Readonly<Partial<Record<Message, readonly [string, string]>>> = localizedCopy;
  const value = nav[key] ?? (locale === 'pt-BR' ? pt[key] : undefined) ?? shared[key] ??
    (locale === 'de' ? de[key] : undefined) ?? custom[key]?.[locale === 'pt-BR' ? 1 : 0] ?? key;
  return value.replace(/\{(\d+)\}/g, (token, index: string) => String(values[Number(index)] ?? token));
}
