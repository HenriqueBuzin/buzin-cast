import {supportsH264Mode} from './mediaCapabilities';
import Network from './turbo-modules/BuzinNetwork';

export const experienceProfiles = {
  default: 'profileDefault',
  cinema: 'profileCinema',
  presentation: 'profilePresentation',
  games: 'profileGames',
} as const;

export type ExperienceProfile = keyof typeof experienceProfiles;
export type MirrorVideoMode = {width: number; height: number; fps: number};

export function isExperienceProfile(value: string): value is ExperienceProfile {
  return Object.prototype.hasOwnProperty.call(experienceProfiles, value);
}

const hd30: MirrorVideoMode = {width: 1280, height: 720, fps: 30};
const hd60: MirrorVideoMode = {...hd30, fps: 60};
const full30: MirrorVideoMode = {width: 1920, height: 1080, fps: 30};
const full60: MirrorVideoMode = {...full30, fps: 60};
const modes = {
  cinema: [full30, hd30],
  presentation: [full60, full30, hd60, hd30],
  games: [hd60, hd30],
};

function profileVideoMode(profile: ExperienceProfile): MirrorVideoMode {
  if (profile === 'default') {return full30;}
  try {
    return modes[profile].find(supportsH264Mode) ?? hd30;
  } catch {
    // The VVD and unavailable media services can report no usable capabilities.
    return hd30;
  }
}

const profileLimits: MirrorVideoMode = {width: 0, height: 0, fps: 0};

export function validMirrorVideoOverride({width, height, fps}: MirrorVideoMode): boolean {
  const profileSize = width === 0 && height === 0;
  const customSize = Number.isInteger(width) && Number.isInteger(height) &&
    width >= 16 && width <= 3840 && height >= 16 && height <= 2160;
  return (profileSize || customSize) && Number.isInteger(fps) && fps >= 0 && fps <= 60;
}

export function readMirrorVideoOverride(): MirrorVideoMode {
  try {
    const value = JSON.parse(Network.getMirrorVideoOverride()) as MirrorVideoMode;
    if (value && validMirrorVideoOverride(value)) {return value;}
  } catch { /* An unavailable preference leaves the existing profile in effect. */ }
  return profileLimits;
}

function fitMode(mode: MirrorVideoMode, limit: MirrorVideoMode): MirrorVideoMode {
  const scale = Math.min(1, limit.width / mode.width, limit.height / mode.height);
  const fps = Math.min(mode.fps, limit.fps);
  if (scale === 1) {return {...mode, fps};}
  const even = (value: number) => Math.max(16, 2 * Math.floor(value * scale / 2));
  return {width: even(mode.width), height: even(mode.height), fps};
}

export function chooseMirrorVideoMode(profile: ExperienceProfile, override = profileLimits): MirrorVideoMode {
  if (!override.width && !override.fps) {return profileVideoMode(profile);}
  const base = override.width && override.fps ? override : profileVideoMode(profile);
  const target = {width: override.width || base.width, height: override.height || base.height, fps: override.fps || base.fps};
  const fallback = fitMode(target, full30);
  const candidates = [target, {...target, fps: Math.min(30, target.fps)}, fitMode(target, full60),
    fallback, fitMode(target, hd60), fitMode(target, hd30)];
  const tested = new Set<string>();
  try {
    for (const mode of candidates) {
      const key = `${mode.width}x${mode.height}@${mode.fps}`;
      if (tested.has(key)) {continue;}
      tested.add(key);
      if (supportsH264Mode(mode)) {return mode;}
    }
  } catch { /* Fall back to the app's existing 1080p/30 budget. */ }
  return fallback;
}
