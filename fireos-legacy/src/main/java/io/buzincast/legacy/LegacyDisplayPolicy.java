package io.buzincast.legacy;

/** Aspect-preserving panel sizing bounded by an available legacy AVC mode. */
final class LegacyDisplayPolicy {
    interface Support {boolean supports(int width,int height,int fps);}
    static final class Mode {
        final int width,height,fps;
        Mode(int width,int height,int fps) {this.width=width;this.height=height;this.fps=fps;}
    }
    static final class Panel {
        final int width,height;
        final boolean portrait;
        Panel(int width,int height,boolean portrait) {this.width=width;this.height=height;this.portrait=portrait;}
    }
    static boolean symbolic(String resolution) {
        return "auto".equals(resolution) || "portrait".equals(resolution) || "landscape".equals(resolution);
    }
    static Mode resolve(String resolution,Panel panel,int requestedFps,Mode[] limits,Mode fallback,Support support) {
        if(panel==null || panel.width<16 || panel.height<16 || !symbolic(resolution))return fallback;
        boolean portrait="portrait".equals(resolution) || "auto".equals(resolution) && panel.portrait;
        int wide=Math.max(panel.width,panel.height),narrow=Math.min(panel.width,panel.height);
        int width=portrait?narrow:wide,height=portrait?wide:narrow;
        Mode best=null;
        for(Mode limit:limits) {
            if(limit.width<16 || limit.height<16 || limit.fps<1)continue;
            int fps=Math.min(Math.min(Math.max(1,requestedFps),limit.fps),240);
            // API17 has no VideoCapabilities. Do not infer that a decoder
            // accepts a physically rotated maximum. Fit within its established
            // width AND height bounds instead, retaining the panel aspect.
            best=better(best,fit(width,height,limit.width,limit.height,fps,support));
            if(support!=null && portrait)
                best=better(best,fit(width,height,limit.height,limit.width,fps,support));
        }
        return best==null?fallback:best;
    }
    private static Mode fit(int width,int height,int capW,int capH,int fps,Support support) {
        double scale=Math.min(1d,Math.min(Math.min(capW,4096)/(double)width,Math.min(capH,4096)/(double)height));
        int rawW=(int)Math.floor(width*scale+1e-8),rawH=(int)Math.floor(height*scale+1e-8);
        // AVC 4:2:0 needs even dimensions; older hardware may need a
        // stronger alignment. Ask the actual decoder when the API allows it.
        for(int alignment:new int[]{2,16}) {
            int w=rawW/alignment*alignment,h=rawH/alignment*alignment;
            if(w<16 || h<16)continue;
            if(support==null || support.supports(w,h,fps))return new Mode(w,h,fps);
        }
        return null;
    }
    private static Mode better(Mode a,Mode b) {
        if(b==null)return a;if(a==null)return b;
        long aa=(long)a.width*a.height,bb=(long)b.width*b.height;
        return bb>aa || bb==aa && b.fps>a.fps?b:a;
    }
}
