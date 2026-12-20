package ru.luna.bluetts;

import android.content.Context;
import org.json.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.*;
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
    private static String hex(byte[] b){StringBuilder s=new StringBuilder();for(byte v:b){s.append("0123456789abcdef".charAt((v&255)>>>4)).append("0123456789abcdef".charAt(v&15));}return s.toString();}
    private static boolean verified(File p,Item f,Observer o)throws Exception {
        if(p.length()!=f.bytes||!p.isFile())return false;
        MessageDigest d=MessageDigest.getInstance("SHA-256");byte[] b=new byte[131072];int n;
        try(InputStream in=new BufferedInputStream(new FileInputStream(p))){while((n=in.read(b))!=-1){guard(o);d.update(b,0,n);}}
        return hex(d.digest()).equals(f.sha);
    }
    private static HttpURLConnection connect(Item f)throws IOException{
        URL u=new URL(BASE+f.path);
        for(int hops=0;hops<8;hops++){
            if(!"https".equals(u.getProtocol()))throw new IOException("Разрешён только HTTPS");
            HttpURLConnection c=(HttpURLConnection)u.openConnection(); c.setConnectTimeout(20000);c.setReadTimeout(30000);c.setInstanceFollowRedirects(false);c.setRequestProperty("Accept-Encoding","identity");
            int status=c.getResponseCode();
            if(status>=300&&status<400){String loc=c.getHeaderField("Location");c.disconnect();if(loc==null)break;u=new URL(u,loc);continue;}
            if(status!=200){c.disconnect();throw new IOException("HTTP "+status+" ("+f.dest+")");}return c;
        }throw new IOException("Не удалось открыть официальный файл");
    }
    public void install(Observer o)throws Exception{
        if(!installing.compareAndSet(false,true))throw new IOException("Загрузка уже идёт");
        try{
            if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("Нет папки для модели");
            File marker=new File(dir,".ready"); Files.deleteIfExists(marker.toPath());
            long done=0,needed=0;
            for(Item f:files){File p=new File(dir,f.dest); if(!verified(p,f,o))needed+=f.bytes;}
            if(dir.getUsableSpace()<needed+32L*1024*1024)throw new IOException("Недостаточно места для модели");
            for(Item f:files){guard(o); File dest=new File(dir,f.dest); if(verified(dest,f,o)){done+=f.bytes;o.progress(done,size,f.dest);continue;}
                File parent=dest.getParentFile();if(!parent.isDirectory()&&!parent.mkdirs())throw new IOException("Не удалось создать папку");
                File temp=new File(parent,dest.getName()+".part");
                long got=0;long stamp=0;byte[] b=new byte[131072];int n;MessageDigest d=MessageDigest.getInstance("SHA-256");
                HttpURLConnection c=connect(f);
                try(InputStream in=c.getInputStream();FileOutputStream os=new FileOutputStream(temp)){
                    while((n=in.read(b))!=-1){guard(o);got+=n;if(got>f.bytes)throw new IOException("Размер не совпал: "+f.dest);os.write(b,0,n);d.update(b,0,n);
                        long now=android.os.SystemClock.elapsedRealtime();if(now-stamp>=100){o.progress(done+got,size,f.dest);stamp=now;}}
                    os.getFD().sync();
                }finally{c.disconnect();if(got!=f.bytes)Files.deleteIfExists(temp.toPath());}
                if(got!=f.bytes||!hex(d.digest()).equals(f.sha)){Files.deleteIfExists(temp.toPath());throw new IOException("Не совпала контрольная сумма: "+f.dest);}
                Files.move(temp.toPath(),dest.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);done+=got;o.progress(done,size,f.dest);
            }
            guard(o); File tempMark=new File(dir,".ready.part");
            try(FileOutputStream s=new FileOutputStream(tempMark)){s.write(RELEASE.getBytes(StandardCharsets.US_ASCII));s.getFD().sync();}
            Files.move(tempMark.toPath(),marker.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }finally{installing.set(false);}
    }
}
