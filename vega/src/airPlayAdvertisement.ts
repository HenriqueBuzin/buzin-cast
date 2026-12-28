import Network from './turbo-modules/BuzinNetwork';

/* eslint-disable no-bitwise -- The native preference contains three capabilities and two codecs. */
export const airPlayFlags = {video: 1, mirroring: 2, audio: 4, alac: 8, aac: 16};
export const audioCodecs = airPlayFlags.alac | airPlayFlags.aac;

export const defaultAdvertisement = airPlayFlags.video | airPlayFlags.mirroring | airPlayFlags.audio | airPlayFlags.aac;

export function readAdvertisement(): number | null {
  try {
    const mask = Network.getAirPlayAdvertisement();
    return Number.isInteger(mask) && mask >= 0 && mask <= 31 && (mask & audioCodecs) !== 0 ? mask : null;
  } catch {return null;}
}
/* eslint-enable no-bitwise */
