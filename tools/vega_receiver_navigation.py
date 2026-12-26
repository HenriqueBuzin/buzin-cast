"""Remote-control paths from the Vega home screen to a receiver."""

RECEIVER_PATHS = {
    'mirror': (),
    'audio': ('RIGHT',),
    'url': ('DOWN',),
    'dlna': ('DOWN', 'RIGHT'),
    'fcast': ('DOWN', 'DOWN'),
    'castv2': ('DOWN', 'DOWN', 'RIGHT'),
    'relay': ('DOWN', 'DOWN', 'DOWN'),
}


def open_receiver(shell, receiver):
    """Enter the receiver menu from its selected tile on the home screen."""
    for key in ('ENTER', *RECEIVER_PATHS[receiver], 'ENTER'):
        shell('inputd-cli', 'button_press', 'KEY_' + key)
