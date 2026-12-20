package ru.luna.bluetts;

import android.content.Context;
import org.json.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/** Immutable release allowlist from the signed APK, no executable code fetched. */
public final class ModelStore {
    private static final String RELEASE="e9fbcd90b01e0f265c176ce00533bb14fc329944";
    private static final String BASE="https://huggingface.co/notmax123/BlueV3-onnx/resolve/"+RELEASE+"/";
    private static final AtomicBoolean installing=new AtomicBoolean();
    public interface Observer { boolean cancelled(); void progress(long downloaded,long total,String name); }
    private static final class Item {
        final String path,dest,sha; final long bytes;
        Item(JSONObject j)throws Exception {path=j.getString("path");dest=j.getString("dest");sha=j.getString("sha256");bytes=j.getLong("bytes");
            if(!path.matches("[A-Za-z0-9._/-]+")||!dest.matches("[A-Za-z0-9._/-]+")||path.contains("..")||dest.contains("..")||dest.startsWith("/")||!sha.matches("[0-9a-f]{64}")||bytes<=0)throw new IOException("Некорректный манифест");
        }
    }
    private final File dir; private final ArrayList<Item> files=new ArrayList<>(); private long size;
    public ModelStore(Context context) {
        dir=new File(context.getNoBackupFilesDir(),"bluev3-"+RELEASE.substring(0,12));
        try(InputStream is=context.getAssets().open("model.json"); ByteArrayOutputStream os=new ByteArrayOutputStream()) {
            byte[] buf=new byte[4096]; int n; while((n=is.read(buf))!=-1)os.write(buf,0,n);
            JSONObject m=new JSONObject(os.toString("UTF-8"));
            if(!RELEASE.equals(m.getString("revision")))throw new IOException("Неверная ревизия");
            JSONArray list=m.getJSONArray("files");
            for(int i=0;i<list.length();i++){Item f=new Item(list.getJSONObject(i));files.add(f);size+=f.bytes;}
        }catch(Exception e){throw new IllegalStateException("Не прочитан манифест приложения",e);}
    }
    public File root(){return dir;}
    public boolean isReady(){if(!new File(dir,".ready").isFile()) return false;
        for(Item f:files){File p=new File(dir,f.dest); if(!p.isFile()||p.length()!=f.bytes)return false;}return true;}
    public long downloadBytes(){return size;}
    private static void guard(Observer o)throws InterruptedIOException{if(o.cancelled()||Thread.currentThread().isInterrupted())throw new InterruptedIOException("Загрузка отменена");}
    /** Transient network errors only; the foreground service owns retry/backoff. */
    public static boolean isRetryable(Exception e){return e instanceof ResumableDownload.TransientFailure;}
    private static HttpURLConnection connect(Item f,long offset)throws IOException{
        URL u=new URL(BASE+f.path);
        for(int hops=0;hops<8;hops++){
            if(!"https".equals(u.getProtocol()))throw new ProtocolException("Разрешён только HTTPS");
            HttpURLConnection c=(HttpURLConnection)u.openConnection();
            c.setConnectTimeout(20000);c.setReadTimeout(30000);c.setInstanceFollowRedirects(false);
            c.setRequestProperty("Accept-Encoding","identity");
            if(offset>0)c.setRequestProperty("Range","bytes="+offset+"-");
            int status;
            try{status=c.getResponseCode();}catch(IOException e){c.disconnect();throw e;}
            if(status>=300&&status<400){
                String loc=c.getHeaderField("Location");c.disconnect();
                if(loc==null)throw new ProtocolException("Некорректное перенаправление");
                u=new URL(u,loc);continue;
            }
            return c;
        }
        throw new ProtocolException("Не удалось открыть официальный файл");
    }
    private static File partial(File dest){return new File(dest.getParentFile(),dest.getName()+".part");}
    private static ResumableDownload.Watch watch(Observer o){
        return new ResumableDownload.Watch(){public void check()throws InterruptedIOException{guard(o);}public void progress(long bytes){}};
    }
    private static boolean verified(File p,Item f,Observer o)throws Exception{
        return ResumableDownload.verified(p,f.bytes,f.sha,watch(o));
    }
    public void install(Observer o)throws Exception{
        if(!installing.compareAndSet(false,true))throw new IOException("Загрузка уже идёт");
        try{
            if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("Нет папки для модели");
            File marker=new File(dir,".ready");
            long done=0,needed=0;boolean allValid=true;
            boolean[] valid=new boolean[files.size()];
            for(int i=0;i<files.size();i++){
                guard(o);Item f=files.get(i);File dest=new File(dir,f.dest);
                valid[i]=verified(dest,f,o);
                if(!valid[i]){
                    allValid=false;
                    File temp=partial(dest);long stored=ResumableDownload.partialBytes(temp,f.bytes);
                    // A complete but bad partial must be treated as missing for disk estimates.
                    if(stored==f.bytes&&!verified(temp,f,o)){
                        Files.delete(temp.toPath());stored=0;
                    }
                    needed+=f.bytes-stored;
                }
            }
            // Do not touch the marker or model when an already verified install is repeated.
            if(allValid&&marker.isFile()){
                guard(o);o.progress(size,size,"Готово");return;
            }
            if(!allValid){
                Files.deleteIfExists(marker.toPath());
                if(dir.getUsableSpace()<needed+32L*1024*1024)throw new IOException("Недостаточно места для модели");
            }
            for(int i=0;i<files.size();i++){
                guard(o);Item f=files.get(i);File dest=new File(dir,f.dest);
                if(valid[i]){done+=f.bytes;o.progress(done,size,f.dest);continue;}
                File parent=dest.getParentFile();if(!parent.isDirectory()&&!parent.mkdirs())throw new IOException("Не удалось создать папку");
                File temp=partial(dest);final long before=done;
                ResumableDownload.complete(temp,dest,f.bytes,f.sha,offset->connect(f,offset),new ResumableDownload.Watch(){
                    public void check()throws InterruptedIOException{guard(o);}
                    public void progress(long bytes){o.progress(before+bytes,size,f.dest);}
                });
                done+=f.bytes;o.progress(done,size,f.dest);
            }
            guard(o);File tempMark=new File(dir,".ready.part");
            try(FileOutputStream s=new FileOutputStream(tempMark)){s.write(RELEASE.getBytes(StandardCharsets.US_ASCII));s.getFD().sync();}
            Files.move(tempMark.toPath(),marker.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }finally{installing.set(false);}
    }
}
