import {brandGraphite, brandOrange, darkPalette, lightPalette} from '../src/BrandTheme';

jest.mock('../src/turbo-modules/BuzinNetwork', () => ({__esModule: true, default: {}}));

type Rgb = [number, number, number];

function rgb(color: string): Rgb {
  if (!/^#[0-9a-f]{6}$/i.test(color)) {throw new Error(`Expected a solid RGB color: ${color}`);}
  return [1, 3, 5].map(index => Number.parseInt(color.slice(index, index + 2), 16) / 255) as Rgb;
}

function luminance(color: Rgb): number {
  const [r, g, b] = color.map(channel => channel <= 0.04045
    ? channel / 12.92 : ((channel + 0.055) / 1.055) ** 2.4);
  return 0.2126 * r + 0.7152 * g + 0.0722 * b;
}

function contrast(first: Rgb, second: Rgb): number {
  const [low, high] = [luminance(first), luminance(second)].sort((a, b) => a - b);
  return (high + 0.05) / (low + 0.05);
}

function contrastOf(first: string, second: string): number {
  return contrast(rgb(first), rgb(second));
}

function composite(foreground: Rgb, background: Rgb, alpha: number): Rgb {
  return foreground.map((channel, index) =>
    channel * alpha + background[index] * (1 - alpha)) as Rgb;
}

test('contrast calculation and fixed product colors', () => {
  expect(contrastOf('#000000', '#FFFFFF')).toBeCloseTo(21);
  expect(contrastOf('#FFFFFF', '#FFFFFF')).toBeCloseTo(1);
  expect(brandOrange).toBe('#FC4914');
  expect(brandGraphite).toBe('#1A1A1A');
  expect(contrastOf(brandOrange, brandGraphite)).toBeGreaterThanOrEqual(4.5);
});

const surfaces = ['background', 'surface', 'panel', 'button', 'selected'] as const;
const textRoles = ['text', 'muted', 'accent', 'emphasis', 'error'] as const;

describe.each([
  ['dark', darkPalette],
  ['light', lightPalette],
] as const)('%s brand palette', (_mode, palette) => {
  test.each(surfaces.flatMap(surface => textRoles.map(role => [role, surface] as const)))(
    '%s text on %s has at least 4.5:1 contrast',
    (role, surface) => {
      expect(contrastOf(palette[role], palette[surface])).toBeGreaterThanOrEqual(4.5);
    },
  );

  test.each(surfaces)('focus accent on %s has at least 3:1 contrast', surface => {
    expect(contrastOf(palette.accent, palette[surface])).toBeGreaterThanOrEqual(3);
  });

  test.each(['background', 'surface', 'panel'] as const)(
    'input outline on %s has at least 3:1 contrast',
    surface => {
      expect(contrastOf(palette.outline, palette[surface])).toBeGreaterThanOrEqual(3);
    },
  );

  test('selected option marker and receiver status dots have visible contrast', () => {
    expect(contrastOf(palette.accent, palette.selected)).toBeGreaterThanOrEqual(3);
    expect(contrastOf(palette.muted, palette.button)).toBeGreaterThanOrEqual(3);
    for (const status of [palette.success, palette.error, palette.muted]) {
      expect(contrastOf(status, palette.background)).toBeGreaterThanOrEqual(3);
    }
  });
});

// Fullscreen controls use the dark palette even when the surrounding shell is
// light. Model the worst case of dark overlay ink on pure white/black video.
// The actual controls panel and seek hint use opacity above 90%.
test.each(['#000000', '#FFFFFF'])('dark fullscreen controls over %s video remain legible', video => {
  const panel = composite(rgb(darkPalette.background), rgb(video), 0.9);
  expect(contrast(rgb(darkPalette.text), panel)).toBeGreaterThanOrEqual(4.5);
  expect(contrast(rgb(darkPalette.track), panel)).toBeGreaterThanOrEqual(3);
  expect(contrastOf(darkPalette.accent, darkPalette.button)).toBeGreaterThanOrEqual(3);
  expect(contrastOf(darkPalette.track, darkPalette.button)).toBeGreaterThanOrEqual(3);
  expect(contrastOf('#FFFFFF', darkPalette.background)).toBeGreaterThanOrEqual(3);
  expect(contrastOf(darkPalette.accent, darkPalette.background)).toBeGreaterThanOrEqual(3);
});
