package io.buzincast.fireos3probe;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;

/** Bounded, single-layer Annex-B HEVC Main profile configuration for legacy video.
 * VPS/SPS/PPS may arrive separately; never configure from incomplete sets. */
final class HevcConfig {
    private static final int MAX_PARAMETER_SET=4096;
    final byte[] vps,sps,pps;
    final int width,height,codedWidth,codedHeight;

    private HevcConfig(byte[] vps,byte[] sps,byte[] pps) {
        this.vps=vps.clone();this.sps=sps.clone();this.pps=pps.clone();
        Bits video=new Bits(vps),sequence=new Bits(sps),picture=new Bits(pps);
        int vpsId=video.read(4);
        if(sequence.read(4)!=vpsId)throw new IllegalArgumentException("Mismatched HEVC VPS");
        int layers=sequence.read(3);
        if(layers>6)throw new IllegalArgumentException("Invalid HEVC sublayers");
        sequence.read(1);
        skipProfileTierLevel(sequence,layers);
        int spsId=sequence.ue();
        if(spsId>15 || picture.ue()>63 || picture.ue()!=spsId)
            throw new IllegalArgumentException("Mismatched HEVC SPS/PPS");
        // Preview only supports single-layer Main, 8-bit 4:2:0.
        if(sequence.ue()!=1)throw new IllegalArgumentException("Unsupported HEVC chroma format");
        codedWidth=sequence.ue();codedHeight=sequence.ue();
        if(codedWidth<1 || codedHeight<1 || codedWidth>1920 || codedHeight>1920 ||
                (long)codedWidth*codedHeight>1920L*1088)
            throw new IllegalArgumentException("HEVC coded dimensions exceed legacy budget");
        int left=0,right=0,top=0,bottom=0;
        if(sequence.read(1)!=0) {
            left=sequence.ue();right=sequence.ue();top=sequence.ue();bottom=sequence.ue();
        }
        if(sequence.ue()!=0 || sequence.ue()!=0)throw new IllegalArgumentException("Unsupported HEVC bit depth");
        long w=codedWidth-2L*((long)left+right),h=codedHeight-2L*((long)top+bottom);
        if(w<1 || h<1 || w>1920 || h>1920 || w*h>1920L*1080)
            throw new IllegalArgumentException("Invalid HEVC conformance window");
        width=(int)w;height=(int)h;
    }

    private static void skipProfileTierLevel(Bits b,int layers) {
        int space=b.read(2);
        b.read(1); // tier
        int profile=b.read(5);
        int compatibility=b.read(2); // profile compatibility flags 0 and 1
        if(space!=0 || (profile!=1 && (compatibility&1)==0))
            throw new IllegalArgumentException("HEVC profile is not Main-compatible");
        // Remaining profile compatibility flags, constraints and level.
        b.skip(30+48+8);
        boolean[] profiles=new boolean[layers],levels=new boolean[layers];
        for(int i=0;i<layers;i++) {profiles[i]=b.read(1)!=0;levels[i]=b.read(1)!=0;}
        if(layers>0)b.skip((8-layers)*2);
        for(int i=0;i<layers;i++) {
            if(profiles[i])b.skip(88);
            if(levels[i])b.skip(8);
        }
    }

    private static int startCode(byte[] data,int offset) {
        for(int i=offset;i+2<data.length;i++)
            if(data[i]==0 && data[i+1]==0 && (data[i+2]==1 ||
                (i+3<data.length && data[i+2]==0 && data[i+3]==1)))return i;
        return -1;
    }
    private static int content(byte[] data,int start) {return start+(data[start+2]==1?3:4);}
    private static int type(byte[] data,int start,int end) {
        if(end-start<2 || (data[start]&128)!=0 || (data[start]&1)!=0 ||
            (data[start+1]&0xf8)!=0 || (data[start+1]&7)==0)
            throw new IllegalArgumentException("Invalid single-layer HEVC NAL header");
        return (data[start]>>1)&63;
    }
    private static void checkSize(byte[] data) {
        if(data==null || data.length==0 || data.length>VideoFrameQueue.MAX_BYTES)
            throw new IllegalArgumentException("Invalid HEVC packet size");
        int start=startCode(data,0);
        if(start<0)throw new IllegalArgumentException("Missing HEVC Annex-B start code");
        for(int i=0;i<start;i++)if(data[i]!=0)throw new IllegalArgumentException("Invalid leading HEVC data");
    }
    static boolean containsRandomAccess(byte[] data) {return containsPicture(data,true);}
    static boolean containsPicture(byte[] data) {return containsPicture(data,false);}
    private static boolean containsPicture(byte[] data,boolean randomAccess) {
        checkSize(data);
        boolean found=false;
        for(int start=startCode(data,0);start>=0;) {
            int offset=content(data,start),next=startCode(data,offset);
            int end=next<0?data.length:next;
            int nal=type(data,offset,end);
            if(randomAccess?nal>=16 && nal<=21:nal<32)found=true;
            start=next;
        }
        return found;
    }

    static final class Collector {
        private byte[] vps,sps,pps;
        void reset() {vps=sps=pps=null;}
        void restore(HevcConfig config) {vps=config.vps.clone();sps=config.sps.clone();pps=config.pps.clone();}
        boolean complete() {return vps!=null && sps!=null && pps!=null;}
        HevcConfig accept(byte[] data) {
            checkSize(data);
            boolean changed=false;
            for(int start=startCode(data,0);start>=0;) {
                int offset=content(data,start),next=startCode(data,offset);
                int end=next<0?data.length:next;
                int nal=type(data,offset,end);
                if(nal>=32 && nal<=34) {
                    while(end>offset+2 && data[end-1]==0)end--;
                    if(end-offset>MAX_PARAMETER_SET || end-offset<3)
                        throw new IllegalArgumentException("Invalid HEVC parameter-set length");
                    byte[] bytes=Arrays.copyOfRange(data,offset,end);
                    if(nal==32) {
                        if(vps!=null && !Arrays.equals(vps,bytes)){sps=null;pps=null;}
                        vps=bytes;
                    } else if(nal==33) {
                        if(sps!=null && !Arrays.equals(sps,bytes))pps=null;
                        sps=bytes;
                    } else pps=bytes;
                    changed=true;
                }
                start=next;
            }
            if(!changed || !complete())return null;
            return new HevcConfig(vps,sps,pps);
        }
    }

    byte[] codecSpecificData() {
        ByteArrayOutputStream out=new ByteArrayOutputStream(vps.length+sps.length+pps.length+12);
        for(byte[] nal:new byte[][]{vps,sps,pps}) {
            out.write(0);out.write(0);out.write(0);out.write(1);out.write(nal,0,nal.length);
        }
        return out.toByteArray();
    }
    /** A self-contained Annex-B picture for recording/relay, not larger than
     * the receiver/relay frame budget. A null result must terminate capture. */
    byte[] capturePacket(byte[] picture) {
        byte[] sets=codecSpecificData();
        if(picture.length>VideoFrameQueue.MAX_BYTES-sets.length)return null;
        byte[] packet=Arrays.copyOf(sets,sets.length+picture.length);
        System.arraycopy(picture,0,packet,sets.length,picture.length);
        return packet;
    }
    boolean matches(HevcConfig other) {
        return other!=null && Arrays.equals(vps,other.vps) && Arrays.equals(sps,other.sps) && Arrays.equals(pps,other.pps);
    }

    private static final class Bits {
        private final byte[] data;
        private int position;
        Bits(byte[] nal) {
            ByteArrayOutputStream out=new ByteArrayOutputStream(nal.length);
            for(int i=2;i<nal.length;i++) {
                if(i>=4 && nal[i]==3 && nal[i-1]==0 && nal[i-2]==0) {
                    if(i+1==nal.length || (nal[i+1]&255)>3)
                        throw new IllegalArgumentException("Invalid HEVC emulation prevention");
                    continue;
                }
                out.write(nal[i]);
            }
            data=out.toByteArray();
        }
        int read(int count) {
            if(count<0 || count>24 || position+count>data.length*8)
                throw new IllegalArgumentException("Truncated HEVC parameter set");
            int value=0;
            while(count-->0) {
                value=(value<<1)|((data[position/8]>>(7-position%8))&1);
                position++;
            }
            return value;
        }
        void skip(int count) {
            if(count<0 || position+count>data.length*8)throw new IllegalArgumentException("Truncated HEVC profile");
            position+=count;
        }
        int ue() {
            int zeros=0;
            while(read(1)==0)if(++zeros>24)throw new IllegalArgumentException("Invalid HEVC Exp-Golomb code");
            return (1<<zeros)-1+read(zeros);
        }
    }
}
