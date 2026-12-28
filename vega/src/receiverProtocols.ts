import Network from './turbo-modules/BuzinNetwork';

export const protocolFlags = {dlna: 1, fcast: 2, castv2: 4} as const;

export function readReceiverProtocols(): number | null {
  try {
    const mask = Network.getReceiverProtocols();
    return Number.isInteger(mask) && mask >= 0 && mask <= 7 ? mask : null;
  } catch {return null;}
}
