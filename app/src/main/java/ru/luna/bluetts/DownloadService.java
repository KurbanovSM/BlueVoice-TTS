package ru.luna.bluetts;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;

import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** User-initiated offline model download lives independently of the Activity. */
public final class DownloadService extends Service {
    private static final String CHANNEL = "blue_model_download";
    private static final String START = "ru.luna.bluetts.START_MODEL";
    private static final String CANCEL = "ru.luna.bluetts.CANCEL_MODEL";
    private static final int NOTICE = 8051;
    private static final long WAKE_LIMIT_MS = 60L*60*1000;
    public static final int IDLE=0, RUNNING=1, CANCELLING=2, COMPLETE=3, CANCELLED=4, ERROR=5;

    public static final class Snapshot {
        public final int state;
        public final long loaded, total;
        public final String message, file;
        Snapshot(int state,long loaded,long total,String message,String file) {
            this.state=state; this.loaded=loaded; this.total=total; this.message=message; this.file=file;
        }
        public boolean active() { return state==RUNNING||state==CANCELLING; }
    }
    // Same-process immutable snapshot; the Activity polls it while visible; no View or Activity references.
    private static volatile Snapshot latest = new Snapshot(IDLE,0,0,"","");
    public static Snapshot snapshot() { return latest; }
    public static void launch(Context context,long total) {
        if(latest.active()) return;
        latest=new Snapshot(RUNNING,0,total,"Начинается загрузка…","");
        try { context.startForegroundService(new Intent(context,DownloadService.class).setAction(START)); }
        catch(RuntimeException e) { latest=new Snapshot(ERROR,0,total,"Не удалось начать фоновую загрузку",""); throw e; }
    }
    public static void requestCancel(Context context) {
        if(!latest.active()) return;
        context.startService(new Intent(context,DownloadService.class).setAction(CANCEL));
    }

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private volatile boolean destroyed;
    private boolean started;
    private NotificationManager manager;
    private PowerManager.WakeLock wake;
    private long lastNotify;
    private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());

    @Override public IBinder onBind(Intent intent) { return null; }
    @Override public void onCreate() {
        super.onCreate();
        manager=getSystemService(NotificationManager.class);
        NotificationChannel channel=new NotificationChannel(CHANNEL,"Загрузка модели BlueVoice",NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("Ход установки модели; без звука и вибрации");
        channel.setSound(null,null); channel.enableVibration(false);
        manager.createNotificationChannel(channel);
    }
    @Override public int onStartCommand(Intent intent,int flags,int startId) {
        String action=intent==null?null:intent.getAction();
        if(CANCEL.equals(action)) {
            if(started) {
                cancelled.set(true);
                Snapshot p=latest;
                latest=new Snapshot(CANCELLING,p.loaded,p.total,"Отменяется…",p.file);
                updateNotice(true);
            } else {
                stopSelf(startId);
            }
            return START_NOT_STICKY;
        }
        if(!START.equals(action)) { stopSelf(startId); return START_NOT_STICKY; }
        if(started) return START_NOT_STICKY;
        // Satisfy the foreground-service deadline before doing filesystem/network work.
        try {
            startForeground(NOTICE,makeNotification(latest,false),ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } catch(RuntimeException e) {
            Snapshot p=latest; latest=new Snapshot(ERROR,p.loaded,p.total,"Android не разрешил фоновую загрузку","");
            stopSelf(startId); return START_NOT_STICKY;
        }
        cancelled.set(false); started=true;
        try {
            PowerManager power=getSystemService(PowerManager.class);
            if(power!=null) {
                wake=power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"BlueVoice:ModelDownload");
                wake.setReferenceCounted(false); wake.acquire(WAKE_LIMIT_MS);
            }
        } catch(RuntimeException ignored) { /* Foreground download still runs without wake lock. */ }
        worker.execute(this::download);
        return START_NOT_STICKY;
    }
    private Notification makeNotification(Snapshot s,boolean terminal) {
        Intent open=new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent openPending=PendingIntent.getActivity(this,1,open,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b=new Notification.Builder(this,CHANNEL)
                .setContentTitle(terminal?"BlueVoice":"BlueVoice: загрузка модели")
                .setSmallIcon(terminal?android.R.drawable.stat_sys_download_done:android.R.drawable.stat_sys_download)
                .setContentIntent(openPending).setOnlyAlertOnce(true).setShowWhen(false)
                .setAutoCancel(terminal).setOngoing(!terminal).setCategory(Notification.CATEGORY_PROGRESS);
        if(terminal) { b.setContentText(s.message); }
        else {
            int permille=s.total>0?(int)Math.max(0,Math.min(1000,s.loaded*1000.0/s.total)):0;
            String line="Загружено " + String.format(Locale.US,"%.1f / %.1f МБ",s.loaded/1_000_000.0,s.total/1_000_000.0);
            if(!s.message.isEmpty()&&!"Загрузка модели…".equals(s.message)) line=s.message+" · "+line;
            b.setContentText(line).setStyle(new Notification.BigTextStyle().bigText(line)).setProgress(1000,permille,s.total<=0);
            if(s.state!=CANCELLING) {
                Intent cancel=new Intent(this,DownloadService.class).setAction(CANCEL);
                PendingIntent stop=PendingIntent.getService(this,2,cancel,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
                b.addAction(new Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel,"Отменить",stop).build());
            }
        }
        return b.build();
    }
    private boolean stopped() { return cancelled.get()||destroyed||Thread.currentThread().isInterrupted(); }
    private void updateNotice(boolean force) {
        // Only main thread mutates notification/timing and sees lifecycle state.
        if(destroyed || !started || !latest.active()) return;
        long now=SystemClock.elapsedRealtime(); if(!force && now-lastNotify<700)return;
        lastNotify=now;
        try { manager.notify(NOTICE,makeNotification(latest,false)); } catch(RuntimeException ignored) { }
    }
    private void report(long loaded,long total,String message,String file) {
        if(stopped()) return;
        main.post(()->{
            if(cancelled.get()||destroyed||!started)return;
            latest=new Snapshot(RUNNING,loaded,total,message,file);
            updateNotice(false);
        });
    }
    private void download() {
        int state=ERROR; String message="Не удалось загрузить модель. Проверьте соединение и свободное место.";
        try {
            ModelStore model=new ModelStore(getApplicationContext());
            if(model.isReady()) { state=COMPLETE; message="Модель установлена"; }
            else {
                for(int attempt=0;attempt<4&&!stopped();attempt++) {
                    try {
                        model.install(new ModelStore.Observer() {
                            public boolean cancelled(){return stopped();}
                            public void progress(long loaded,long total,String name){report(loaded,total,"Загрузка модели…",name);}
                        });
                        if(model.isReady()) {state=COMPLETE;message="Модель установлена";} break;
                    } catch(Exception e) {
                        if(stopped())break;
                        if(attempt==3||!ModelStore.isRetryable(e))break;
                        long delay=1500L*(1L<<attempt);
                        Snapshot p=latest; report(p.loaded,p.total,"Обрыв связи, повтор через "+Math.round(delay/1000f)+" с",p.file);
                        long deadline=SystemClock.elapsedRealtime()+delay;
                        while(!stopped()&&SystemClock.elapsedRealtime()<deadline) SystemClock.sleep(150);
                    }
                }
            }
        } catch(Exception ignored) { }
        if(stopped()) {state=CANCELLED;message="Загрузка отменена";}
        final int terminal=state; final String result=message;
        main.post(()->finish(terminal,result));
    }
    private void releaseWake() {
        if(wake!=null) {try {if(wake.isHeld())wake.release();}catch(RuntimeException ignored){} wake=null;}
    }
    private void finish(int state,String message) {
        if(destroyed||!started)return;
        if(cancelled.get()&&state!=COMPLETE) {state=CANCELLED;message="Загрузка отменена";}
        Snapshot p=latest;
        latest=new Snapshot(state,state==COMPLETE?p.total:p.loaded,p.total,message,p.file);
        started=false; releaseWake(); stopForeground(STOP_FOREGROUND_REMOVE);
        if(state==COMPLETE||state==ERROR) try { manager.notify(NOTICE,makeNotification(latest,true)); } catch(RuntimeException ignored){}
        stopSelf();
    }
    @Override public void onTimeout(int startId,int fgsType) {
        cancelled.set(true);
        Snapshot p=latest; latest=new Snapshot(ERROR,p.loaded,p.total,"Android остановил фоновую загрузку по лимиту времени. Продолжите в BlueVoice.",p.file);
        started=false; releaseWake(); stopForeground(STOP_FOREGROUND_REMOVE); stopSelf();
    }
    @Override public void onDestroy() {
        destroyed=true;cancelled.set(true);worker.shutdownNow();main.removeCallbacksAndMessages(null);releaseWake();
        if(started) {Snapshot p=latest; if(p.active())latest=new Snapshot(CANCELLED,p.loaded,p.total,"Загрузка остановлена. Можно продолжить в BlueVoice.",p.file);stopForeground(STOP_FOREGROUND_REMOVE);}
        started=false;super.onDestroy();
    }
}
