package ru.luna.bluetts;

import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

public final class ResumableDownloadTest {
    private static final byte[] DATA="0123456789abcdefghijklmnopqrstuvwxyz".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    private static final int SIZE=DATA.length;
    private static String SHA;
    private static Path root;
    private static int cases;
    private static void eq(boolean value,String detail){if(!value)throw new AssertionError(detail);}
    private static final class Fixture extends HttpURLConnection {
        final int status; final Map<String,String> headers=new HashMap<>();final InputStream body;
        Fixture(int status,InputStream body,String length,String range)throws Exception{
            super(new URL("https://fixture.invalid/model"));this.status=status;this.body=body;
            if(length!=null)headers.put("Content-Length",length);if(range!=null)headers.put("Content-Range",range);
        }
        @Override public int getResponseCode(){return status;}
        @Override public String getHeaderField(String name){return headers.get(name);}
        @Override public InputStream getInputStream(){return body;}
        @Override public void connect(){} @Override public void disconnect(){} @Override public boolean usingProxy(){return false;}
    }
    private static Fixture full(byte[] bytes)throws Exception{return new Fixture(200,new ByteArrayInputStream(bytes),""+SIZE,null);}
    private static Fixture resume(int offset)throws Exception{return new Fixture(206,new ByteArrayInputStream(Arrays.copyOfRange(DATA,offset,SIZE)),""+(SIZE-offset),"bytes "+offset+"-"+(SIZE-1)+"/"+SIZE);}
    private static final class Plan implements ResumableDownload.Opener {
        final Queue<Fixture> responses=new ArrayDeque<>();final List<Long> offsets=new ArrayList<>();
        Plan(Fixture...responses){this.responses.addAll(Arrays.asList(responses));}
        @Override public HttpURLConnection open(long offset){offsets.add(offset);Fixture f=responses.poll();if(f==null)throw new AssertionError("surprise request at "+offset);return f;}
        void sequence(Long... expected){eq(offsets.equals(Arrays.asList(expected)),"ranges: "+offsets);eq(responses.isEmpty(),"unused response");}
    }
    private static class Watch implements ResumableDownload.Watch {
        boolean cancel;public void check()throws InterruptedIOException{if(cancel)throw new InterruptedIOException("cancelled");}
        public void progress(long bytes){}
    }
    private static File part,dest;
    private static void reset(byte[] bytes)throws Exception{
        part=root.resolve("chunk.part").toFile();dest=root.resolve("chunk").toFile();
        Files.deleteIfExists(part.toPath());Files.deleteIfExists(dest.toPath());
        if(bytes!=null)Files.write(part.toPath(),bytes);
    }
    private static byte[] prefix(int n){return Arrays.copyOf(DATA,n);}
    private static void run(Plan p,Watch w)throws Exception{ResumableDownload.complete(part,dest,SIZE,SHA,p,w);}
    private static void good(Plan p,Long... offset)throws Exception{
        run(p,new Watch());p.sequence(offset);eq(!part.exists()&&Arrays.equals(Files.readAllBytes(dest.toPath()),DATA),"atomic final verification");cases++;
    }
    private static InputStream failing(int prefix){return new InputStream(){int pos;
        @Override public int read(byte[] b,int off,int len)throws IOException{if(pos>=prefix)throw new SocketException("connection broken");int n=Math.min(len,prefix-pos);System.arraycopy(DATA,pos,b,off,n);pos+=n;return n;}
        @Override public int read()throws IOException{if(pos>=prefix)throw new SocketException("connection broken");return DATA[pos++]&255;}
    };}
    private static InputStream cancelling(Watch w,int prefix){return new InputStream(){int pos;
        @Override public int read(byte[] b,int off,int len){if(pos>=prefix){w.cancel=true;return -1;}int n=Math.min(len,prefix-pos);System.arraycopy(DATA,pos,b,off,n);pos+=n;return n;}
        @Override public int read(){if(pos>=prefix){w.cancel=true;return -1;}return DATA[pos++]&255;}
    };}
    public static void main(String[] args)throws Exception{
        root=Files.createTempDirectory("blue-resume-test");SHA=ResumableDownload.hex(MessageDigest.getInstance("SHA-256").digest(DATA));
        try{
            reset(prefix(9));good(new Plan(resume(9)),9L); // Valid 206
            reset(prefix(7));good(new Plan(full(DATA)),7L); // Server ignores range 200; no appending
            reset(prefix(5));good(new Plan(new Fixture(416,new ByteArrayInputStream(new byte[0]),"0",null),full(DATA)),5L,0L);
            reset(prefix(8));good(new Plan(new Fixture(206,new ByteArrayInputStream(DATA),""+(SIZE-8),"bytes 7-"+(SIZE-1)+"/"+SIZE),full(DATA)),8L,0L); // wrong start
            reset(prefix(8));good(new Plan(new Fixture(206,new ByteArrayInputStream(DATA),""+(SIZE-8),"bytes 8-"+(SIZE-2)+"/"+SIZE),full(DATA)),8L,0L); // wrong end
            reset(prefix(8));good(new Plan(new Fixture(206,new ByteArrayInputStream(DATA),""+(SIZE-8),"bytes 8-"+(SIZE-1)+"/"+(SIZE+1)),full(DATA)),8L,0L); // wrong total
            reset(prefix(8));good(new Plan(new Fixture(206,new ByteArrayInputStream(DATA),"999","bytes 8-"+(SIZE-1)+"/"+SIZE),full(DATA)),8L,0L); // wrong Content-Length
            reset(DATA);good(new Plan()); // complete partial accepted without network
            byte[] corrupt=DATA.clone();corrupt[3]^=42;reset(corrupt);good(new Plan(full(DATA)),0L); // complete but corrupt partial
            reset(Arrays.copyOf(corrupt,7));good(new Plan(resume(7),full(DATA)),7L,0L); // corrupt prefix detected by final SHA; retry clean
            reset(null);Plan broken=new Plan(new Fixture(200,failing(11),""+SIZE,null));
            try{run(broken,new Watch());throw new AssertionError("read should fail");}catch(ResumableDownload.TransientFailure expected){}
            eq(!dest.exists()&&Arrays.equals(Files.readAllBytes(part.toPath()),prefix(11)),"partial after socket failure");broken.sequence(0L);
            good(new Plan(resume(11)),11L);
            reset(null);Watch stop=new Watch();Plan cancelled=new Plan(new Fixture(200,cancelling(stop,12),""+SIZE,null));
            try{run(cancelled,stop);throw new AssertionError("cancel expected");}catch(InterruptedIOException expected){}
            eq(!dest.exists()&&Arrays.equals(Files.readAllBytes(part.toPath()),prefix(12)),"partial after cancellation");cancelled.sequence(0L);
            good(new Plan(resume(12)),12L);
            reset(prefix(4));Plan retry=new Plan(new Fixture(503,new ByteArrayInputStream(new byte[0]),"0",null));
            try{run(retry,new Watch());throw new AssertionError("503 should fail");}catch(ResumableDownload.TransientFailure expected){}
            eq(!dest.exists()&&part.length()==4,"preserve 503 partial");retry.sequence(4L);cases++;
            reset(null);Plan bad=new Plan(full(corrupt),full(corrupt));
            try{run(bad,new Watch());throw new AssertionError("corrupt content accepted");}catch(IOException expected){eq(!(expected instanceof ResumableDownload.TransientFailure),"corruption not network retry");}
            bad.sequence(0L,0L);eq(!dest.exists()&&!part.exists(),"never promote corruption");cases++;
            reset(null);Plan shortBody=new Plan(new Fixture(200,new ByteArrayInputStream(prefix(10)),""+SIZE,null));
            try{run(shortBody,new Watch());throw new AssertionError("short body accepted");}catch(ResumableDownload.TransientFailure expected){}
            eq(!dest.exists()&&part.length()==10,"retain short body");shortBody.sequence(0L);good(new Plan(resume(10)),10L);
            reset(prefix(4));Files.write(dest.toPath(),new byte[]{42});Plan unavailable=new Plan(new Fixture(416,new ByteArrayInputStream(new byte[0]),"0",null),new Fixture(429,new ByteArrayInputStream(new byte[0]),"0",null));
            try{run(unavailable,new Watch());throw new AssertionError("429 should fail");}catch(ResumableDownload.TransientFailure expected){}
            eq(part.length()==4&&Arrays.equals(Files.readAllBytes(dest.toPath()),new byte[]{42}),"failed fallback leaves partial and old destination");unavailable.sequence(4L,0L);cases++;
            System.out.println("PASS: "+cases+" fixture scenarios");
        }finally{Files.deleteIfExists(part.toPath());Files.deleteIfExists(dest.toPath());Files.deleteIfExists(root);}
    }
}
