#pragma once
#include "H264AnnexB.h"
#include <algorithm>
#include <array>
#include <cstddef>
#include <cstdint>
#include <vector>

// Direct preview only. Observe *every* original picture, starting at an IDR.
// Never feed generated pictures back into observe(). Only complete cycles
// may precede another real picture: 16 short-term references wrap frame_num.
class H264StillCycle {
  using Bytes = std::vector<uint8_t>;
  struct Unsupported {};
  static void require(bool ok) {if (!ok) throw Unsupported{};}
  using Nal = BuzinH264::Nal;
  static bool reference(Nal nal) {return (nal.bytes[0]&0x60)!=0;}
  static bool matches(Nal nal, const Bytes& b) {
    return nal.size==b.size() && std::equal(b.begin(),b.end(),nal.bytes);
  }
  static std::vector<Nal> split(const Bytes& bytes) {
    try {return BuzinH264::split(bytes);}
    catch (const std::invalid_argument&) {throw Unsupported{};}
  }
  // Bound both the RBSP prefix and Exp-Golomb runs. Slice payload is left
  // to the decoder. Parameter sets must fit and terminate in this prefix.
  struct Reader {
    std::array<uint8_t,256> data{};
    unsigned size=0, pos=0;
    explicit Reader(Nal nal) {
      require(nal.size>=2);
      unsigned zero=0;
      for (size_t i=1; i<nal.size && size<data.size(); ++i) {
        auto byte=nal.bytes[i];
        if (zero==2 && byte<=3) {
          require(byte==3 && i+1<nal.size && nal.bytes[i+1]<=3);
          zero=0;
          continue;
        }
        data[size++]=byte;
        zero=byte ? 0 : zero+1;
      }
    }
    unsigned get(unsigned n=1) {
      require(n<=32 && pos+n<=size*8);
      unsigned result=0;
      while (n--) {
        result=(result<<1) | ((data[pos/8] >> (7-pos%8))&1u);
        ++pos;
      }
      return result;
    }
    unsigned ue(unsigned limit=65535) {
      unsigned zeros=0;
      while (!get()) require(++zeros<=16);
      auto n=(1u<<zeros)-1+get(zeros);
      require(n<=limit);
      return n;
    }
    int se(int low, int high) {
      const int u=static_cast<int>(ue());
      const int n=u&1 ? (u+1)/2 : -u/2;
      require(n>=low && n<=high);
      return n;
    }
    void end() {
      require(get()==1 && size*8-pos<8);
      require(get(size*8-pos)==0);
    }
  };
  static void vui(Reader& r) {
    if (r.get() && r.get(8)==255) r.get(32);
    if (r.get()) r.get();
    if (r.get()) {r.get(4); if (r.get()) r.get(24);}
    if (r.get()) {r.ue(5); r.ue(5);}
    if (r.get()) {require(r.get(32)!=0 && r.get(32)!=0); r.get();}
    require(r.get(2)==0); // no HRD model
    r.get();
    if (r.get()) {
      r.get();
      for (int i=0; i<4; ++i) r.ue(16);
      require(r.ue()==0 && r.ue()==1); // no reordering, one decoded reference
    }
  }
  void readSps(Nal nal, int width, int height) {
    require(reference(nal) && sps.empty() && nal.size<=256);
    Reader r(nal);
    const auto profile=r.get(8);
    require(profile==66 || profile==77 || profile==100);
    require(!(r.get(8)&3) && r.get(8)>0 && r.ue()==0);
    if (profile==100) {
      require(r.ue()==1 && r.ue()==0 && r.ue()==0 && r.get(2)==0); // 8-bit 4:2:0
    }
    require(r.ue()==0 && r.ue()==2 && r.ue()==1 && !r.get()); // 4 bits, POC2, one ref, no gaps
    const int columns=1+static_cast<int>(r.ue(239));
    const int rows=1+static_cast<int>(r.ue(134));
    require(r.get()==1);
    r.get();
    int cropWidth=0, cropHeight=0;
    if (r.get()) {
      const int left=r.ue(1919), right=r.ue(1919), top=r.ue(1079), bottom=r.ue(1079);
      cropWidth=2*(left+right);
      cropHeight=2*(top+bottom);
    }
    require(width>=16 && height>=16 && width==columns*16-cropWidth && height==rows*16-cropHeight);
    if (r.get()) vui(r);
    r.end();
    blocks=static_cast<unsigned>(rows*columns);
    sps.assign(nal.bytes,nal.bytes+nal.size);
  }
  void readPps(Nal nal) {
    require(reference(nal) && !sps.empty() && pps.empty() && nal.size<=256);
    Reader r(nal);
    require(r.ue()==0 && r.ue()==0);
    require(!r.get()); // CAVLC
    require(!r.get() && !r.ue() && !r.ue() && !r.ue() && r.get(3)==0); // no FMO/weighting
    qp=26+r.se(-26,25);
    r.se(-26,25);
    r.se(-12,12);
    require(r.get(3)==4); // deblock control, no constrained intra or redundant pictures
    r.end();
    pps.assign(nal.bytes,nal.bytes+nal.size);
  }
  void picture(Nal nal) {
    require(reference(nal));
    Reader r(nal);
    const bool idr=nal.type==5;
    require(r.ue()==0); // first_mb_in_slice
    const unsigned type=r.ue(9);
    require((idr ? type%5==2 : type%5==0) && !r.ue());
    const int number=static_cast<int>(r.get(4));
    if (idr) {
      require(number==0);
      r.ue();
      r.get(); // no_output_of_prior_pics_flag
      require(!r.get()); // long_term_reference_flag
    } else {
      require(last>=0 && number==((last+1)&15));
      if (r.get()) require(r.ue()==0);
      require(!r.get() && !r.get()); // no list modification or adaptive marking
    }
    r.se(-qp,51-qp);
    if (r.ue(2)!=1) {r.se(-6,6); r.se(-6,6);}
    require(r.pos+1<r.size*8);
    if (!idr && r.ue(blocks)==blocks) r.end();
    last=number;
    ready=!idr;
  }
  Bytes skip(unsigned number) const {
    // first_mb_in_slice, slice_type (P) and pic_parameter_set_id each
    // encode as ue(0). Then frame_num, no overrides/reordering/MMCO,
    // slice_qp_delta = 0 and disable_deblocking_filter_idc = 1.
    const uint64_t header=(7u<<11)|(number<<7)|0x0au;
    // One CAVLC mb_skip_run for the coded picture and rbsp_trailing_bits.
    // At most 32400 blocks, so no run of 16 zero bits needs escaping.
    unsigned tailBits=2;
    for (auto n=blocks+1; n>1; n>>=1) tailBits+=2;
    const unsigned bits=14+tailBits, padding=(8-bits%8)%8;
    const uint64_t payload=((header<<tailBits)|((blocks+1)*2+1))<<padding;
    Bytes bytes{0,0,0,1,0x41};
    for (unsigned remaining=bits+padding; remaining; remaining-=8)
      bytes.push_back(static_cast<uint8_t>(payload>>(remaining-8)));
    return bytes;
  }
  Bytes sps, pps;
  unsigned blocks=0;
  int last=-1, qp=0;
  bool ready=false;
public:
  using Cycle = std::array<Bytes,16>;
  bool configure(const Bytes& parameters, int width, int height) {
    *this={};
    try {
      require(parameters.size()<=528);
      for (const auto& nal : split(parameters)) {
        if (nal.type==7) readSps(nal,width,height);
        else {require(nal.type==8); readPps(nal);}
      }
      require(!pps.empty());
      return true;
    } catch (const Unsupported&) {*this={}; return false;}
  }
  bool observe(const Bytes& sample) {
    ready=false;
    try {
      require(!pps.empty());
      bool found=false;
      for (const auto& nal : split(sample)) {
        if (nal.type==7 || nal.type==8) {
          if (!matches(nal,nal.type==7 ? sps : pps)) {*this={}; throw Unsupported{};}
        } else if (nal.type==5 || nal.type==1) {
          require(!found);
          picture(nal);
          found=true;
        } else require(!reference(nal) && (nal.type==9 || nal.type==6 || nal.type==12));
      }
      require(found);
      return ready;
    } catch (const Unsupported&) {last=-1; ready=false; return false;}
  }
  Cycle frames() const {
    Cycle result;
    if (ready) for (unsigned i=0; i<16; ++i) result[i]=skip((static_cast<unsigned>(last)+1+i)&15);
    return result;
  }
};
