"""Check visible motion of the bundled colour-bar fixture on an isolated VVD."""
import struct
import subprocess


def _distance(left, right):
    return sum(abs(a - b) for a, b in zip(left, right)) / len(left)


def match_frames(reference: list[bytes], observed: list[bytes]) -> list[int]:
    """Match two RGB sample grids against the decoded fixture in presentation order."""
    if len(observed) != 2 or not reference or not reference[0]:
        raise ValueError('Expected two observations and a reference sequence')
    size = len(reference[0])
    if size % 3 or any(len(grid) != size for grid in (*reference, *observed)):
        raise ValueError('Inconsistent RGB grids')
    indices = []
    for grid in observed:
        error, index = min((_distance(grid, frame), i) for i, frame in enumerate(reference))
        # Allow for colour conversion and resampling by the platform player.
        if error > 15:
            raise ValueError('The visible image does not match the video fixture')
        indices.append(index)
    if indices[1] - indices[0] < 4 or _distance(*observed) < 5:
        raise ValueError('The video fixture did not visibly advance')
    return indices


def _grid(rgb, stride, left, top, width, height):
    # Sample the centres of a 64 x 36 grid, independently of display resolution.
    samples = bytearray()
    for row in range(36):
        y = top + (2 * row + 1) * height // 72
        for column in range(64):
            x = left + (2 * column + 1) * width // 128
            offset = (y * stride + x) * 3
            samples.extend(rgb[offset:offset + 3])
    return bytes(samples)


def fixture_grids(media, frame_count):
    # The repository fixture is 320 x 180. Decode the actual H.264 or H.265
    # encoded for this run, using the same presentation order as the player.
    rgb = subprocess.check_output(['ffmpeg', '-v', 'error', '-xerror', '-i', str(media),
                                   '-map', '0:v:0', '-fps_mode', 'passthrough', '-pix_fmt', 'rgb24',
                                   '-f', 'rawvideo', '-'], timeout=20)
    size = 320 * 180 * 3
    if len(rgb) != size * frame_count:
        raise ValueError('Unexpected reference video dimensions or frame count')
    return [_grid(rgb[start:start + size], 320, 0, 0, 320, 180) for start in range(0, len(rgb), size)]


def screen_grid(png):
    """Locate the saturated bars without matching the player clock or controls."""
    if len(png) < 24 or not png.startswith(b'\x89PNG\r\n\x1a\n'):
        raise ValueError('Expected a PNG from the virtual device')
    width, height = struct.unpack_from('>II', png, 16)
    if not (320 <= width <= 4096 and 180 <= height <= 2160):
        raise ValueError('Unexpected virtual display resolution')
    rgb = subprocess.check_output(['ffmpeg', '-v', 'error', '-xerror', '-i', 'pipe:0',
                                   '-frames:v', '1', '-pix_fmt', 'rgb24', '-f', 'rawvideo', '-'],
                                  input=png, timeout=10)
    if len(rgb) != width * height * 3:
        raise ValueError('Incomplete virtual display capture')

    def saturated(x, y):
        offset = 3 * (y * width + x)
        pixel = rgb[offset:offset + 3]
        return max(pixel) - min(pixel) > 120

    columns = range(0, width, max(1, width // 96))
    rows = [y for y in range(height) if sum(saturated(x, y) for x in columns) > len(columns) * 0.32]
    if len(rows) < height * 0.3:
        raise ValueError('Could not locate the video colour bars')
    sample_rows = rows[::max(1, len(rows) // 12)]
    edges = [x for x in range(width) if any(saturated(x, y) for y in sample_rows)]
    w, h = edges[-1] - edges[0] + 1, rows[-1] - rows[0] + 1
    if abs(w / h - 16 / 9) > 0.06:
        raise ValueError('Unexpected video viewport aspect ratio')
    return _grid(rgb, width, edges[0], rows[0], w, h)
