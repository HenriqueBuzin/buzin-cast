#include "../kepler/turbo-modules/H264StillCycle.h"
#include <cassert>
#include <cstdint>
#include <vector>

namespace {
using Bytes = std::vector<uint8_t>;
// Single-slice black 16x16 x264 Baseline fixture, one short-term reference,
// no B frames. Only SPS, PPS, IDR and the next two P slices are needed.
const Bytes config{
  0,0,0,1,0x67,0x42,0xc0,0x0a,0xda,0x7b,0x01,0x10,0,0,3,0,0x10,0,0,3,3,0xc0,0xf1,0x22,0x6a,
  0,0,0,1,0x68,0xce,0x0f,0xc8};
const Bytes idr{0,0,0,1,0x65,0x88,0x84,0x3a,0x26,0x28,0,9,2,0xe0};
const Bytes first{0,0,1,0x41,0x9a,0x20,0x26,0x94};
const Bytes next{0,0,1,0x41,0x9a,0x40,0x26,0x94};

Bytes flip(Bytes input, size_t nal, unsigned bit) {
  input.at(nal+bit/8) ^= static_cast<uint8_t>(0x80u>>(bit%8));
  return input;
}
Bytes joined(Bytes a, const Bytes& b) {
  a.insert(a.end(),b.begin(),b.end());
  return a;
}
void arm(H264StillCycle& cycle) {
  assert(!cycle.observe(idr));
  assert(cycle.frames().front().empty());
  assert(cycle.observe(first));
}
}

int main() {
  H264StillCycle cycle;
  assert(!cycle.observe(first));
  assert(cycle.configure(config,16,16));
  assert(!cycle.observe(first));
  arm(cycle);
  auto frames = cycle.frames();
  assert(frames.size()==16);
  // PPS 0, frame_num 2..15,0,1, no reference-list modifications,
  // no adaptive marking, no deblocking and a single skipped macroblock.
  for (unsigned i=0; i<16; ++i) {
    const auto number = (i+2)&15;
    const Bytes expected{0,0,0,1,0x41,static_cast<uint8_t>(0xe0|(number<<1)),0x29,0x40};
    assert(frames[i]==expected);
  }
  assert(frames==cycle.frames());
  assert(cycle.observe(next));
  assert(cycle.frames().front()==frames[1]);

  // An independent observer can follow arbitrarily many *complete* cycles
  // without rewriting the returning sender's first P picture.
  H264StillCycle observer;
  assert(observer.configure(config,16,16));
  arm(observer);
  for (int n=0; n<3; ++n) for (const auto& frame : frames) assert(observer.observe(frame));
  assert(observer.observe(next));

  assert(!cycle.configure(config,18,16));
  assert(!cycle.configure(config,16,18));
  assert(!cycle.configure(Bytes(529),16,16));
  for (size_t n=0; n<config.size(); ++n)
    assert(!cycle.configure(Bytes(config.begin(),config.begin()+n),16,16));
  // Sequence ID, wider frame_num, other POC, more references, gaps, fields.
  for (unsigned bit : {32,33,34,37,40,43})
    assert(!cycle.configure(flip(config,4,bit),16,16));
  // PPS/SPS IDs, CABAC, FMO, weighting, deblocking and redundant pictures.
  for (unsigned bit : {8,9,10,11,12,13,14,15,16,25,26,27})
    assert(!cycle.configure(flip(config,29,bit),16,16));

  assert(cycle.configure(config,16,16));
  assert(!cycle.observe(flip(idr,4,23))); // long-term reference
  assert(!cycle.observe(first));
  // Unexpected slice shape, PPS, frame_num, list modification or MMCO.
  for (unsigned bit : {8,9,14,15,20,21}) {
    assert(!cycle.observe(idr));
    assert(!cycle.observe(flip(first,3,bit)));
    assert(!cycle.observe(first));
  }
  for (const auto& bad : {Bytes{},Bytes{0,0,1,0x41},Bytes{0,0,1,0x80},Bytes(2*1024*1024+1),
                          flip(next,3,1),joined(next,next),first}) {
    arm(cycle);
    assert(!cycle.observe(bad));
    assert(cycle.frames().front().empty());
    assert(!cycle.observe(next));
  }
  assert(!cycle.observe(joined(config,idr)));
  assert(cycle.observe(first));
  assert(!cycle.observe(joined(flip(config,29,10),next)));
  assert(!cycle.observe(idr));
  assert(!cycle.observe(first));

  // The 320x180 cropped picture still needs all 20x12 coded macroblocks.
  const Bytes cropped{
    0,0,0,1,0x67,0x42,0xc0,0x0d,0xda,5,6,0x7e,0x7c,4,0x40,0,0,3,0,0x40,0,0,0x0f,3,0xc5,0x0a,0xa8,
    0,0,0,1,0x68,0xce,0x0f,0xc8};
  assert(cycle.configure(cropped,320,180));
  // Only slice headers are inspected here. This checks the coded dimensions, independent of the visible crop.
  assert(!cycle.observe(idr));
  assert(cycle.observe({0,0,1,0x41,0x9a,0x20,0x2a,0x80,0x78,0xc0}));
  const Bytes skipped{0,0,0,1,0x41,0xe4,0x28,0x07,0x8c};
  assert(cycle.frames().front()==skipped);
}
