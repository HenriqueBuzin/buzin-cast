import React, {createContext, useCallback, useContext, useEffect, useState} from 'react';
import {AppState, I18nManager, StyleSheet, View} from 'react-native';
// eslint-disable-next-line @amazon-devices/kepler/sdl-package-version-check-imports -- Type only for the Vega React Native locale API.
import type {I18nManagerStatic} from '@amazon-devices/react-native-kepler';
import {resolveLocale, translate} from './locale';
import type {AppLocale, Message} from './locale';

const LocaleContext = createContext<AppLocale>('pt-BR');
const localeManager = I18nManager as Partial<I18nManagerStatic>;

function currentLocale() {
  try {
    return resolveLocale(localeManager.getAppLocale?.() || localeManager.getSystemLocale?.());
  } catch {
    return resolveLocale(undefined);
  }
}

export function LocaleProvider({children}: React.PropsWithChildren) {
  const [locale, setLocale] = useState(currentLocale);
  useEffect(() => {
    const refresh = () => setLocale(currentLocale());
    const settings = localeManager.SettingEventName?.Locale;
    let device: ReturnType<I18nManagerStatic['addEventListener']> | undefined;
    try {
      device = settings ? localeManager.addEventListener?.(settings, refresh) : undefined;
    } catch { /* Foreground refresh still follows the device locale. */ }
    const lifecycle = AppState.addEventListener('change', state => {
      if (state === 'active') {refresh();}
    });
    refresh();
    return () => {
      device?.remove();
      lifecycle.remove();
    };
  }, []);
  return (
    <LocaleContext.Provider value={locale}>
      <View style={[styles.root, (locale === 'ar' || locale === 'he') && styles.rtl]}>{children}</View>
    </LocaleContext.Provider>
  );
}

export function useText() {
  const locale = useContext(LocaleContext);
  return useCallback((key: Message, ...values: (string | number)[]) => translate(locale, key, ...values), [locale]);
}

const styles = StyleSheet.create({
  root: {flex: 1, direction: 'ltr'},
  rtl: {direction: 'rtl'},
});
