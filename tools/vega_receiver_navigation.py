"""Remote-control paths from the Vega home screen to a receiver."""

RECEIVER_PATHS = {
    'hub': (),
    'mirror': ('DOWN',),
    'audio': ('DOWN', 'RIGHT'),
    'url': ('DOWN', 'DOWN'),
    'dlna': ('DOWN', 'DOWN', 'RIGHT'),
    'fcast': ('DOWN', 'DOWN', 'DOWN'),
    'castv2': ('DOWN', 'DOWN', 'DOWN', 'RIGHT'),
    'relay': ('DOWN', 'DOWN', 'DOWN', 'DOWN'),
}


def open_receiver(shell, receiver):
    """Enter the receiver menu from its selected tile on the home screen."""
    for key in ('ENTER', *RECEIVER_PATHS[receiver], 'ENTER'):
        shell('inputd-cli', 'button_press', 'KEY_' + key)
