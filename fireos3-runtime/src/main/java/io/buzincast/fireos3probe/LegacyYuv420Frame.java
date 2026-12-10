package io.buzincast.fireos3probe;

import java.nio.ByteBuffer;
import java.util.Arrays;

/** Copies a visible YUV420 region into a reusable, padded planar encoder frame. */
final class LegacyYuv420Frame {
    private final int codedWidth;
    private final int codedLumaSize;
    private final byte[] pixels;
    private final byte[] chromaRow;

    LegacyYuv420Frame(int codedWidth,int codedHeight,int visibleWidth) {
        this.codedWidth=codedWidth;
        codedLumaSize=codedWidth*codedHeight;
        pixels=new byte[codedLumaSize+codedLumaSize/2];
        chromaRow=new byte[visibleWidth];
        Arrays.fill(pixels,0,codedLumaSize,(byte)16);
        Arrays.fill(pixels,codedLumaSize,pixels.length,(byte)128);
    }

    int copy(ByteBuffer source,ByteBuffer target,int width,int height,int stride,int slice,
             int left,int top,boolean planar) {
        int base=source.position();
        int sourceLumaSize=stride*slice;
        int codedChromaStride=codedWidth/2;
        int codedVStart=codedLumaSize+codedLumaSize/4;
        for(int row=0;row<height;row++) {
            source.position(base+(top+row)*stride+left);
            source.get(pixels,row*codedWidth,width);
        }
        for(int row=0;row<height/2;row++) {
            int u=codedLumaSize+row*codedChromaStride;
            int v=codedVStart+row*codedChromaStride;
            if(planar) {
                int start=base+sourceLumaSize+(top/2+row)*(stride/2)+left/2;
                source.position(start);
                source.get(pixels,u,width/2);
                source.position(start+sourceLumaSize/4);
                source.get(pixels,v,width/2);
            } else {
                source.position(base+sourceLumaSize+(top/2+row)*stride+left);
                source.get(chromaRow,0,width);
                for(int column=0;column<width/2;column++) {
                    pixels[u+column]=chromaRow[column*2];
                    pixels[v+column]=chromaRow[column*2+1];
                }
            }
        }
        target.put(pixels);
        return pixels.length;
    }
}
