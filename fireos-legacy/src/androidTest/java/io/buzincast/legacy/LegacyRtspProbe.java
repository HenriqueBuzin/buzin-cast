package io.buzincast.legacy;

import android.app.Activity;
import android.util.Base64;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.net.Socket;
import java.util.Locale;

/** Collect the actual native wire response for independent host-side plist parsing. */
public final class LegacyRtspProbe {
    private static final class Response {
        final byte[] header,body;
        Response(byte[] header,byte[] body) {this.header=header;this.body=body;}
    }
    private static Response request(int port,String method,String path) throws Exception {
        try(Socket socket=new Socket("127.0.0.1",port)) {
            socket.setSoTimeout(5000);
            socket.getOutputStream().write((method+" "+path+" RTSP/1.0\r\nCSeq: 1\r\nContent-Length: 0\r\n\r\n").getBytes("US-ASCII"));
            DataInputStream input=new DataInputStream(socket.getInputStream());
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();byte[] ending={13,10,13,10};int match=0;
            while(match<4 && bytes.size()<16384) {
                int value=input.readUnsignedByte();bytes.write(value);
                match=value==ending[match]?match+1:value==13?1:0;
            }
            if(match!=4)throw new AssertionError("RTSP response header exceeded limit");
            String header=bytes.toString("US-ASCII");
            if(!header.startsWith("RTSP/1.0 200 OK\r\n"))throw new AssertionError("Native RTSP returned "+header.split("\r\n")[0]);
            int length=0;
            for(String line:header.split("\r\n"))if(line.toLowerCase(Locale.US).startsWith("content-length:"))
                length=Integer.parseInt(line.substring(line.indexOf(':')+1).trim());
            if(length<0 || length>262144)throw new AssertionError("RTSP response exceeded limit");
            byte[] body=new byte[length];input.readFully(body);return new Response(bytes.toByteArray(),body);
        }
    }
    public static void info(Activity activity,int port,String name) throws Exception {
        byte[] body=request(port,"GET","/info").body;
        if(body.length<8 || !"bplist00".equals(new String(body,0,8,"US-ASCII")))throw new AssertionError("GET /info did not return a binary plist");
        write(activity,name,body);
    }
    static void latency(Activity activity,int port,String name) throws Exception {
        write(activity,name,request(port,"RECORD","*").header);
    }
    public static void write(Activity activity,String name,byte[] bytes) throws Exception {
        try(FileOutputStream output=new FileOutputStream(new File(activity.getFilesDir(),name+".b64"))) {
            output.write(Base64.encode(bytes,Base64.NO_WRAP));
        }
    }
}
