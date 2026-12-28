"""Pixel contract for the corporate UI focus outline (not the product mark)."""

DARK_FOCUS = (255, 144, 109)   # #FF906D, dark-theme primary
LIGHT_FOCUS = (181, 46, 6)     # #B52E06, light-theme primary
ARCHIVED_FOCUS = (124, 244, 205)  # Older published mint UI, capture-only.

# The respective About scrims transmit these fractions of the active sidebar
# behind them: Compose's platform Dialog and the native API17 0x66 black layer.
COMPOSE_ABOUT_TRANSMISSION = 0.40
NATIVE_ABOUT_TRANSMISSION = 0.60


def is_focus_pixel(pixel, *, transmission=1.0, theme=None, archived=False):
    """Match the opaque stroke's RGB, allowing only small rounding/AA variation.

    A caller that knows which theme is selected can require that exact role.
    Dimming is explicit; we do not accept arbitrary shades of orange, the
    original logo's orange dot, a muted panel, or the mint launcher artwork.
    """
    if archived:
        colors = (ARCHIVED_FOCUS,)
    elif theme == "dark":
        colors = (DARK_FOCUS,)
    elif theme == "light":
        colors = (LIGHT_FOCUS,)
    elif theme is None:
        colors = (DARK_FOCUS, LIGHT_FOCUS)
    else:
        raise ValueError("Expected resolved light/dark theme")
    if not 0 < transmission <= 1:
        raise ValueError("Expected a positive scrim transmission no greater than one")
    return any(max(abs(channel-round(target*transmission)) for channel, target in zip(pixel[:3], color)) <= 8
               for color in colors)
