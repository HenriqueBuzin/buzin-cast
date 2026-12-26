package io.buzincast.legacy;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import io.buzincast.fireos3probe.LegacyUrlRequest;
import io.github.jqssun.airplay.media.PhotoActivity;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** Legacy TLS with the shared photo heap policy; viewing never writes a media file. */
public final class LegacyPhotoLoader {
    public interface HeapBudget {long available();}
    private LegacyPhotoLoader() {}

    private static long availableHeap() {
        Runtime runtime=Runtime.getRuntime();
        return runtime.maxMemory()-(runtime.totalMemory()-runtime.freeMemory());
    }

    public static Bitmap load(Context context,String location) throws Exception {
        return load(location,LegacyPhotoLoader::availableHeap);
    }

    public static Bitmap load(String location,HeapBudget budget) throws Exception {
        try {return loadChecked(location,budget);}
        catch(OutOfMemoryError exhausted) {
            // A heap snapshot cannot guarantee a contiguous allocation on old
            // Dalvik. Treat actual exhaustion as a photo error, not a process crash.
            throw failure(R.string.photo_error_size);
        }
    }

    private static Bitmap loadChecked(String location,HeapBudget budget) throws Exception {
        URL url=new URL(new LegacyUrlRequest(location,0,null).location);
        for(int redirect=0;redirect<5;redirect++) {
            // Validate every redirect before opening a connection.
            url=new URL(new LegacyUrlRequest(url.toString(),0,null).location);
            HttpURLConnection connection=(HttpURLConnection)url.openConnection();
            try {
                io.buzincast.fireos3probe.LegacyHttps.configure(connection);
                connection.setConnectTimeout(5000);connection.setReadTimeout(8000);connection.setInstanceFollowRedirects(false);
                int status=connection.getResponseCode();
                if(status>=300 && status<400) {
                    String next=connection.getHeaderField("Location");
                    if(next==null)throw failure(R.string.photo_error_redirect);
                    url=new URL(url,next);continue;
                }
                if(status!=200)throw failure(R.string.photo_error);
                // Exact same encoded-byte policy as the shared current frontend.
                int maxBytes=PhotoActivity.Companion.photoByteLimit(budget.available());
                if(maxBytes==0 || connection.getContentLength()>maxBytes)throw failure(R.string.photo_error_size);
                byte[] data;
                try(InputStream input=connection.getInputStream();ByteArrayOutputStream output=new ByteArrayOutputStream()) {
                    byte[] chunk=new byte[16384];int count;
                    while((count=input.read(chunk))!=-1) {
                        if(Thread.currentThread().isInterrupted())throw new InterruptedException("Photo load interrupted");
                        if(count>maxBytes-output.size())throw failure(R.string.photo_error_size);
                        output.write(chunk,0,count);
                    }
                    data=output.toByteArray();
                }
                BitmapFactory.Options bounds=new BitmapFactory.Options();bounds.inJustDecodeBounds=true;
                BitmapFactory.decodeByteArray(data,0,data.length,bounds);
                if(bounds.outWidth<=0 || bounds.outHeight<=0)throw failure(R.string.photo_error_format);
                // The live heap has changed due to the encoded response. Share
                // the current viewer's rounded dimensions and ARGB_8888 policy.
                long remaining=budget.available();
                Integer sample=PhotoActivity.Companion.photoSampleSize(bounds.outWidth,bounds.outHeight,remaining);
                if(sample==null)throw failure(R.string.photo_error_size);
                BitmapFactory.Options options=new BitmapFactory.Options();options.inSampleSize=sample;
                options.inPreferredConfig=Bitmap.Config.ARGB_8888;
                Bitmap bitmap=BitmapFactory.decodeByteArray(data,0,data.length,options);
                if(bitmap==null)throw failure(R.string.photo_error_format);
                // Older decoders may round or allocate differently. Never
                // publish a bitmap that exceeds the predecode budget.
                if(bitmap.getWidth()>3840 || bitmap.getHeight()>2160 ||
                    (long)bitmap.getByteCount()>remaining/2) {
                    bitmap.recycle();throw failure(R.string.photo_error_size);
                }
                return bitmap;
            }finally {connection.disconnect();}
        }
        throw failure(R.string.photo_error_redirect);
    }
    private static PhotoActivity.PhotoLoadException failure(int message) {return new PhotoActivity.PhotoLoadException(message);}
}
