"""Regression coverage for AAC edit-list sample units and presentation windows."""
import struct
import tempfile
import unittest
from pathlib import Path

from legacy_download_timing import audio_edit_windows


def box(name,body):
    return struct.pack('>I4s',len(body)+8,name)+body


def header(name,scale):
    body=bytearray(32);struct.pack_into('>I',body,12,scale)
    return box(name,body)


def movie(audio_scale,edits,version=1):
    audio=box(b'mdia',header(b'mdhd',audio_scale)+box(b'hdlr',b'\0'*8+b'soun'))
    elst=struct.pack('>II',version<<24,len(edits))
    for duration,media,rate in edits:
        elst+=struct.pack('>QqI' if version else '>IiI',duration,media,rate)
    return box(b'moov',header(b'mvhd',10000)+box(b'trak',audio+box(b'edts',box(b'elst',elst))))


class AudioEditWindowsTest(unittest.TestCase):
    def check(self,data,rate):
        with tempfile.TemporaryDirectory() as folder:
            path=Path(folder)/'audio.mp4';path.write_bytes(data)
            return audio_edit_windows(path,rate)

    def test_44100_aac_uses_sample_units_and_keeps_period_gap(self):
        edits=[(30,-1,65536),(79775,2048,65536),(225,-1,65536),(79775,356352,65536)]
        self.assertEqual([(0.003,7.9805),(8.003,15.9805)],self.check(movie(44100,edits),44100))

    def test_rejects_previous_generic_clock_for_44100(self):
        with self.assertRaisesRegex(AssertionError,'PCM sample units'):
            self.check(movie(48000,[(80000,2229,65536)]),44100)

    def test_supports_version_zero_and_delayed_audio(self):
        self.assertEqual([(0.5,8.5)],self.check(movie(48000,[(5000,-1,65536),(80000,2048,65536)],version=0),48000))

    def test_rejects_invalid_playback_rate_and_missing_audio(self):
        for edits in ([(80000,2048,0)],[(10000,-1,65536)]):
            with self.subTest(edits=edits),self.assertRaises(AssertionError):
                self.check(movie(48000,edits),48000)


if __name__=='__main__':
    unittest.main()
