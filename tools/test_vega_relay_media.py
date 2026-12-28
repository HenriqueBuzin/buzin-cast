#!/usr/bin/env python3
"""Run the Vega recorder and both Buzin relay endpoints over loopback with AVC and HEVC.

Requires C++23 and development libraries for FFmpeg and OpenSSL. The optional
decoded frame and PCM checks use the ffmpeg and ffprobe tools.
"""
import argparse
import base64
import json
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / 'dlna-domain/src/test/resources/mirror'


def decode(path, audio=False):
    options = (['-map', '0:a:0', '-f', 's16le'] if audio else
               ['-map', '0:v:0', '-fps_mode', 'passthrough', '-enc_time_base', '1/1000000',
                '-pix_fmt', 'yuv420p', '-f', 'rawvideo'])
    return subprocess.check_output(['ffmpeg', '-v', 'error', '-xerror', '-i', path, *options, '-'], timeout=15)


def verify(path, codec, expected):
    result = json.loads(subprocess.check_output(
        ['ffprobe', '-v', 'error', '-show_entries',
         'stream=codec_type,codec_name,codec_tag_string,channels,sample_rate:packet=codec_type,pts_time,flags',
         '-of', 'json', path], timeout=15))
    tracks = {track['codec_type']: track for track in result['streams']}
    if tracks['video']['codec_name'] != codec or (codec == 'hevc' and tracks['video']['codec_tag_string'] != 'hvc1'):
        raise RuntimeError('The video codec changed during recording or relay')
    audio = tracks['audio']
    if audio['codec_name'] != 'aac' or audio['channels'] != 2 or audio['sample_rate'] != '44100':
        raise RuntimeError('Expected stereo AAC at 44.1 kHz')
    frames = [packet for packet in result['packets'] if packet['codec_type'] == 'video']
    if not frames or 'K' not in frames[0]['flags'] or any(
            round(float(frame['pts_time']) * 1_000_000) != index * 100_000 for index, frame in enumerate(frames)):
        raise RuntimeError('Expected a keyframe at zero and the original 100 ms video intervals')
    if decode(path) != expected or not any(decode(path, audio=True)):
        raise RuntimeError(f'Incorrect decoded video or silent audio in {path.name}')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--compiler', default='clang++')
    parser.add_argument('--prefix', type=Path, help='Root containing include/ and lib/ for FFmpeg')
    parser.add_argument('--native-only', action='store_true',
                        help='Verify encoded pictures and timestamps without the ffmpeg or ffprobe commands')
    parser.add_argument('--output', type=Path, default=ROOT / 'build/hevc-relay')
    args = parser.parse_args()
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=True)
    modules = ROOT / 'vega/kepler/turbo-modules'
    names = ['Fmp4VideoOutput', 'MirrorRecording', 'AirPlayVideoWorker', 'LocalVideoStream', 'H264Fmp4Muxer',
             'AlacDecoder', 'AlacAacTranscoder', 'AacPcmDecoder', 'PcmAacEncoder', 'LocalTransfer',
             'RelaySender', 'RelayReceiver', 'BuzinRelayWire']
    search = [f'-I{args.prefix}/include', f'-L{args.prefix}/lib'] if args.prefix else []
    executable = output / 'relay-media-test'
    subprocess.run([args.compiler, '-std=c++23', '-Wall', '-Wextra', '-Werror', '-fsanitize=address,undefined',
                    '-fno-omit-frame-pointer', '-DBUZIN_MEDIA_SAVING=1', *search, f'-I{ROOT}/app/src/main/cpp',
                    ROOT / 'vega/test/RelayMediaTest.cpp', *(modules / f'{name}.cpp' for name in names),
                    '-lavformat', '-lavcodec', '-lavutil', '-lcrypto', '-lm', '-pthread', '-o', executable],
                   check=True, timeout=120)
    with tempfile.TemporaryDirectory(dir=output) as folder:
        work = Path(folder)
        samples = json.loads((ROOT / 'fireos3-probe/src/main/assets/audio_samples.json').read_text())
        alac = next(s for s in samples if s['codec'] == 2 and s['samplesPerFrame'] == 352)
        (work / 'alac.bin').write_bytes(base64.b64decode(alac['packets'][0], validate=True))
        subprocess.run([executable, ASSETS, work], check=True, timeout=60)
        if args.native_only:
            print('AVC and HEVC recording and loopback relay passed native packet and timestamp checks')
            return
        for codec, fixture in [('h264', 'sample.h264'), ('hevc', 'sample.h265')]:
            pixels = decode(ASSETS / fixture)
            if len(pixels) != 10 * 64 * 48 * 3 // 2:
                raise RuntimeError('Expected ten 64 × 48 fixture frames')
            for suffix, expected in [('', pixels), ('-late', pixels[len(pixels) // 2:])]:
                for name in ('recorded.mp4', 'relayed.mp4'):
                    verify(work / (codec + suffix) / name, codec, expected)
    print('AVC and HEVC recording and loopback relay passed with stereo AAC, from startup and mid-stream')


if __name__ == '__main__':
    main()
