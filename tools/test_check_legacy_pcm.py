"""Host checks of the exact legacy native PCM unpacker and shared timestamped ring."""
import pathlib
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]

SOURCE = r"""
#include "legacy_airplay_pcm.h"
#include "timeline_buffer.h"
#include "pcm_timeline_clock.h"
#include <cassert>
#include <limits>
#include <vector>
using namespace legacy_airplay_pcm;

static int16_t sample(int i, int channel) {
    return int16_t(((i * (channel ? 911 : 257) + (channel ? 0xabcd : 0x1234)) & 0xffff) - 32768);
}
static std::vector<uint8_t> packet(int first, int frames) {
    std::vector<uint8_t> data(1+frames*4); // deliberately unaligned
    for(int i=0;i<frames;++i) for(int c=0;c<2;++c) {
        uint16_t value=uint16_t(sample(first+i,c));
        data[1+i*4+c*2]=uint8_t(value);
        data[2+i*4+c*2]=uint8_t(value>>8);
    }
    return data;
}
int main() {
    assert(!valid_format(0) && !valid_format(-1) && !valid_format(4097));
    assert(valid_format(1) && valid_format(352) && valid_format(4096));
    std::vector<int16_t> out{123};
    auto data=packet(0,4096);
    assert(!unpack(nullptr,4,1,out) && !unpack(data.data()+1,0,1,out));
    assert(!unpack(data.data()+1,3,1,out) && !unpack(data.data()+1,max_bytes+4,1,out));
    assert(!unpack(data.data()+1,4,-1,out) && !unpack(data.data()+1,4,std::numeric_limits<int64_t>::max(),out));
    assert(out.size()==1 && out[0]==123);
    // Cover all possible signed 16-bit values and both endian bytes.
    for (int start=0;start<65536;start+=8192) {
        for (int i=0;i<8192;++i) {
            uint16_t bits=uint16_t(start+i);
            data[1+i*2]=uint8_t(bits);
            data[2+i*2]=uint8_t(bits>>8);
        }
        assert(unpack(data.data()+1,max_bytes,0,out) && out.size()==8192);
        for(int i=0;i<8192;++i) {
            int bits=start+i;
            assert(out[i]==(bits>=32768?bits-65536:bits));
        }
    }
    TimelineBuffer timeline(44100,2,40,95);
    PcmTimelineClock clock(44100,2);
    timeline.enqueuedPcm=[&](uint64_t first,size_t n,int64_t pts){clock.enqueued(first,n,pts);};
    const auto base=monoNs();
    const int total=12*352+128;
    for(int start=0;start<total;start+=352) {
        const int frames=std::min(352,total-start);
        auto d=packet(start,frames);
        const auto pts=base+int64_t(start)*1000000000LL/44100;
        assert(unpack(d.data()+1,d.size()-1,pts,out));
        timeline.write(out.data(),out.size(),pts);
    }
    int frames=0;
    while(frames<total) {
        int16_t output[882]{};
        auto r=timeline.read(output,441);
        assert(r.samples>0);
        auto spans=clock.read(r.firstSample,r.samples);
        assert(spans.size()==3 && spans[0]==0 && spans[1]==int64_t(r.samples/2));
        assert(spans[2]==base+int64_t(frames)*1000000000LL/44100);
        for(size_t i=0;i<r.samples;++i)assert(output[i]==sample(frames+int(i/2),int(i%2)));
        frames+=r.samples/2;
    }
    assert(frames==total);
}
"""

class LegacyPcmNativeTest(unittest.TestCase):
    def test_sample_order_rejection_and_timeline(self):
        with tempfile.TemporaryDirectory() as directory:
            src = pathlib.Path(directory) / "pcm.cpp"
            binary = pathlib.Path(directory) / "pcm-test"
            src.write_text(SOURCE)
            subprocess.run(["g++", "-std=c++17", "-Wall", "-Wextra", "-Werror",
                            "-fsanitize=undefined", "-fno-sanitize-recover=undefined",
                            "-I", str(ROOT / "fireos3-runtime/src/main/cpp"),
                            "-I", str(ROOT / "app/src/main/cpp"),
                            str(src), "-o", str(binary)], check=True, timeout=30)
            subprocess.run([str(binary)], check=True, timeout=10)
