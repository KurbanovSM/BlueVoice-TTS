package ru.luna.bluetts;

import java.io.*;
import java.net.HttpURLConnection;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Download one immutable, content-addressed asset. Only the opener is transport-specific. */
final class ResumableDownload {
    interface Opener { HttpURLConnection open(long offset) throws IOException; }
    interface Watch { void check() throws InterruptedIOException; void progress(long bytes); }
    static final class TransientFailure extends IOException {
        private static final long serialVersionUID=1L;
        TransientFailure(String text) { super(text); }
        TransientFailure(String text, IOException cause) { super(text,cause); }
    }
    private static final class IntegrityFailure extends IOException {
        private static final long serialVersionUID=1L;
        IntegrityFailure(String text) { super(text); }
    }
    private static final Pattern RANGE=Pattern.compile("bytes ([0-9]+)-([0-9]+)/([0-9]+)");
    private static final long BUFFER=131072;
    private ResumableDownload() {}

    static String hex(byte[] b) {
        StringBuilder s=new StringBuilder();
        for(byte v:b){s.append("0123456789abcdef".charAt((v&255)>>>4)).append("0123456789abcdef".charAt(v&15));}
        return s.toString();
    }
    static boolean verified(File p,long length,String sha,Watch watch)throws Exception {
        if(!p.isFile()||p.length()!=length)return false;
        MessageDigest d=MessageDigest.getInstance("SHA-256");byte[] b=new byte[(int)BUFFER];int n;
        try(InputStream in=new BufferedInputStream(new FileInputStream(p))){
            while((n=in.read(b))!=-1){watch.check();d.update(b,0,n);}
        }
        watch.check();
        return p.length()==length&&hex(d.digest()).equals(sha);
    }
    private static long decimal(String s) {
        if(s==null||!s.matches("[0-9]+"))return -1;
        try{return Long.parseLong(s);}catch(NumberFormatException e){return -1;}
    }
    private static boolean rangeMatches(HttpURLConnection c,long offset,long length) {
        if(offset<=0||offset>=length)return false;
        String value=c.getHeaderField("Content-Range");
        if(value==null)return false;
        Matcher m=RANGE.matcher(value);
        if(!m.matches())return false;
        return decimal(m.group(1))==offset&&decimal(m.group(2))==length-1&&decimal(m.group(3))==length
            &&decimal(c.getHeaderField("Content-Length"))==length-offset;
    }
    private static IOException httpError(int status) {
        String detail="HTTP "+status;
        return status==408||status==429||(status>=500&&status<=599)?new TransientFailure(detail):new IOException(detail);
    }
    private static IOException networkFailure(IOException e) {
        // A transport timeout is an InterruptedIOException; explicit cancellation
        // comes from Watch.check() outside network calls, so preserve the distinction.
        if(e instanceof java.net.ProtocolException||e instanceof javax.net.ssl.SSLPeerUnverifiedException||e instanceof javax.net.ssl.SSLHandshakeException)return e;
        if(e instanceof TransientFailure)return e;
        return new TransientFailure("Ошибка связи при загрузке модели",e);
    }
    static long partialBytes(File p,long length){return p.isFile()&&p.length()<=length?p.length():0;}

    /** Verified .part is atomically promoted; no other existing file is touched. */
    static void complete(File temp,File dest,long length,String sha,Opener opener,Watch watch)throws Exception {
        boolean repeatedIntegrity=false,forceFull=false;
        while(true){
            watch.check();
            if(temp.exists()&&(!temp.isFile()||temp.length()>length)){
                if(!temp.isFile())throw new IOException("Некорректный временный файл модели");
                Files.delete(temp.toPath());
            }
            long stored=temp.isFile()?temp.length():0;
            if(stored==length){
                if(verified(temp,length,sha,watch)){
                    watch.check();
                    Files.move(temp.toPath(),dest.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
                    watch.progress(length);return;
                }
                Files.delete(temp.toPath());
                if(repeatedIntegrity)throw new IntegrityFailure("Не совпала контрольная сумма модели");
                repeatedIntegrity=true;forceFull=true;stored=0;
            }
            long offset=forceFull?0:stored;
            watch.progress(stored);
            HttpURLConnection c;
            try{c=opener.open(offset);}catch(IOException e){throw networkFailure(e);}
            try{
                int status;try{status=c.getResponseCode();}catch(IOException e){throw networkFailure(e);}
                if(offset>0&&(status==416||(status==206&&!rangeMatches(c,offset,length)))){
                    // Don't destroy usable bytes until a valid full response opens.
                    forceFull=true;continue;
                }
                if(status!=200&&status!=206)throw httpError(status);
                if(status==206&&!rangeMatches(c,offset,length))throw new IntegrityFailure("Некорректный диапазон HTTP");
                String encoding=c.getHeaderField("Content-Encoding");
                if(encoding!=null&&!encoding.equalsIgnoreCase("identity"))throw new IntegrityFailure("Неожиданное кодирование файла");
                if(status==200){
                    String header=c.getHeaderField("Content-Length");
                    if(header!=null&&decimal(header)!=length)throw new IntegrityFailure("Размер HTTP не совпал");
                    offset=0;
                }
                // A valid 200 ignores Range: opening FileOutputStream(false) resets the
                // partial. A 206 is appended only after all range headers pass checks.
                watch.check();InputStream in;
                try{in=c.getInputStream();}catch(IOException e){throw networkFailure(e);}
                long got=offset;long stamp=0;
                try(FileOutputStream os=new FileOutputStream(temp,offset>0)){
                    byte[] b=new byte[(int)BUFFER];
                    try{
                        watch.progress(got);
                        while(true){
                            watch.check();int n;
                            try{n=in.read(b);}catch(IOException e){watch.check();throw networkFailure(e);}
                            watch.check();
                            if(n<0)break;
                            if(n==0)continue;
                            if(n>length-got)throw new IntegrityFailure("Размер файла превышен");
                            os.write(b,0,n);got+=n;
                            long now=System.nanoTime();
                            if(now-stamp>=100_000_000L){watch.progress(got);stamp=now;}
                        }
                    }finally{os.getFD().sync();}
                }finally{try{in.close();}catch(IOException ignored){}}
                watch.progress(got);
                if(got!=length)throw new TransientFailure("Соединение прервано: файл загружен не полностью");
                forceFull=false;
                // Loop verifies the entire file before promotion, including resumed bytes.
            }catch(IntegrityFailure bad){
                if(repeatedIntegrity)throw bad;
                repeatedIntegrity=true;forceFull=true;
                Files.deleteIfExists(temp.toPath());
            }finally{c.disconnect();}
        }
    }
}
