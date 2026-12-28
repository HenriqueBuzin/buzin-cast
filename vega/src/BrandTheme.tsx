import React, {createContext, useCallback, useContext, useMemo, useState} from 'react';
import {useColorScheme} from 'react-native';
import Network from './turbo-modules/BuzinNetwork';

export const brandOrange = '#FC4914';
export const brandGraphite = '#1A1A1A';

export type AppearanceTheme = 'light' | 'dark' | 'system';
export const appearanceThemes = ['light', 'dark', 'system'] as const;

// Match the Android Buzin palettes. Product ink remains the exact brand
// colors; the UI uses lighter/darker orange accents to preserve legibility.
export const darkPalette = {
  background: brandGraphite, surface: '#252525', panel: '#202020',
  button: '#2A2A2A', selected: '#50281E', accent: '#FF906D',
  emphasis: '#FFB59D', text: '#F2F2F2', muted: '#C4C4C6',
  outline: '#858585', track: '#858585', outlineVariant: '#4D4D4D',
  success: '#45DA9F', error: '#FFB4AB',
};
export type BrandPalette = typeof darkPalette;
export const lightPalette: BrandPalette = {
  background: '#F2F2F2', surface: '#FFFFFF', panel: '#F5F5F5',
  button: '#E7E7E7', selected: '#FAD8CB', accent: '#B52E06',
  emphasis: '#85412B', text: brandGraphite, muted: '#525252',
  outline: '#858585', track: '#858585', outlineVariant: '#CBCBCB',
  success: '#087443', error: '#B3261E',
};

export function resolveDarkAppearance(selection: AppearanceTheme, system: string | null | undefined) {
  return selection === 'dark' || (selection === 'system' && system !== 'light');
}

function readTheme(): AppearanceTheme {
  try {
    const value = Network.getAppearanceTheme();
    if (appearanceThemes.some(theme => theme === value)) {return value as AppearanceTheme;}
  } catch { /* Older or unavailable settings leave the dark fallback. */ }
  return 'dark';
}

type BrandThemeValue = {
  selection: AppearanceTheme;
  dark: boolean;
  palette: BrandPalette;
  setTheme: (theme: AppearanceTheme) => void;
};
const BrandThemeContext = createContext<BrandThemeValue>({
  selection: 'dark', dark: true, palette: darkPalette,
  setTheme: () => {throw new Error('Appearance settings are unavailable');},
});

export function BrandThemeProvider({children}: React.PropsWithChildren) {
  const [selection, setSelection] = useState(readTheme);
  const system = useColorScheme();
  const dark = resolveDarkAppearance(selection, system);
  const setTheme = useCallback((theme: AppearanceTheme) => {
    // Apply a new appearance only after the native setting has been saved.
    Network.setAppearanceTheme(theme);
    setSelection(theme);
  }, []);
  const value = useMemo(() => ({
    selection, dark, palette: dark ? darkPalette : lightPalette, setTheme,
  }), [selection, dark, setTheme]);
  return <BrandThemeContext.Provider value={value}>{children}</BrandThemeContext.Provider>;
}

export function useBrandTheme() {
  return useContext(BrandThemeContext);
}

export function useBrandStyles<T>(createStyles: (palette: BrandPalette) => T): T {
  const {palette} = useBrandTheme();
  return useMemo(() => createStyles(palette), [createStyles, palette]);
}
