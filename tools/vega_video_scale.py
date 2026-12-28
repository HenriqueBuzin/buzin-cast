"""Synthetic 4:3 video and in-memory image checks for the VVD fullscreen player."""
from pathlib import Path
import struct
import subprocess
from tempfile import TemporaryDirectory


def scale_fixture(hls):
    # A centred green rectangle covers half each dimension, so it stays
    # visible even when the native video surface crops the top and bottom.
    with TemporaryDirectory() as folder:
        path = Path(folder) / 'scale.mp4'
        subprocess.run([
            'ffmpeg', '-nostdin', '-v', 'error', '-f', 'lavfi', '-i',
            'color=c=red:s=480x360:r=24,drawbox=x=120:y=90:w=240:h=180:color=lime:t=fill',
            '-an', '-t', '30',
            '-c:v', 'libx264', '-pix_fmt', 'yuv420p', '-profile:v', 'baseline', '-g', '24',
            '-movflags', '+faststart', str(path),
        ], check=True, timeout=30)
        if not hls:
            return {'scale.mp4': path.read_bytes()}
        # On the 1.x VVD, direct MP4 playback requires HTTPS. The adaptive
        # player can use a local playlist without contacting a public host.
        subprocess.run([
            'ffmpeg', '-nostdin', '-v', 'error', '-i', str(path), '-c', 'copy',
            '-f', 'hls', '-hls_time', '2', '-hls_playlist_type', 'vod', 'scale.m3u8',
        ], cwd=folder, check=True, timeout=20)
        return {part.name: part.read_bytes() for part in Path(folder).glob('scale*')
                if part.suffix in ('.m3u8', '.ts')}


def decode_frame(png):
    """Read a virtual display capture in memory and never save it to disk."""
    if len(png) < 24 or not png.startswith(b'\x89PNG\r\n\x1a\n'):
        raise ValueError('Expected a PNG from the virtual device')
    width, height = struct.unpack_from('>II', png, 16)
    if not (640 <= width <= 4096 and 360 <= height <= 2160):
        raise ValueError('Unexpected virtual display size')
    rgb = subprocess.check_output([
        'ffmpeg', '-nostdin', '-v', 'error', '-xerror', '-i', 'pipe:0',
        '-frames:v', '1', '-pix_fmt', 'rgb24', '-f', 'rawvideo', '-',
    ], input=png, timeout=10)
    return rgb, width, height


def measure_video(png, bounds):
    """Infer the uncropped frame size in layout units."""
    return measure_marker(*decode_frame(png), bounds)


def marker_levels(rgb, width, height):
    """Sample the red field and green marker in fit mode away from the controls."""
    if len(rgb) != width * height * 3:
        raise ValueError('Incomplete virtual display capture')
    levels = []
    for y, channel in ((height // 6, 0), (height // 2, 1)):
        index = (y * width + width // 2) * 3
        pixel = rgb[index:index + 3]
        level = pixel[channel]
        if level < max(pixel[1 - channel], pixel[2]) + 100:
            raise ValueError('Expected a red background and green marker in fit mode')
        levels.append(level)
    return levels


def measure_marker(rgb, width, height, bounds):
    if len(rgb) != width * height * 3:
        raise ValueError('Incomplete virtual display capture')

    def pixel(x, y):
        index = 3 * (y * width + x)
        return rgb[index:index + 3]

    def green(x, y):
        red, lime, blue = pixel(x, y)
        return lime > max(red, blue) + 100

    # Use the upper half so playback controls cannot obscure the measurement.
    cx, cy = width // 2, height // 2
    cols = [x for x in range(width) if green(x, cy)]
    rows = [y for y in range(cy) if green(cx, y)]
    if not rows or not cols or abs(cols[0] + cols[-1] - width) > width * 0.02:
        raise ValueError('Missing or off-centre video marker')
    top = cy - rows[0]
    red, lime, blue = pixel(cx, max(0, rows[0] - top // 3))
    if red < max(lime, blue) + 100:
        raise ValueError('Missing red video background above the marker')
    # The video margin is symmetric. Account for any difference between
    # Appium layout coordinates and the pixel resolution of its screenshot.
    sx = (bounds['width'] + 2 * bounds['x']) / width
    sy = (bounds['height'] + 2 * bounds['y']) / height
    return round(2 * (cols[-1] + 1 - cols[0]) * sx), round(4 * top * sy)


def expected_sizes(bounds):
    width, height = bounds['width'], bounds['height']
    def scale(factor):
        return round(480 * factor), round(360 * factor)
    return {'fit': scale(min(width / 480, height / 360)), 'stretch': (width, height),
            'crop': scale(max(width / 480, height / 360)), 'original': (480, 360)}
