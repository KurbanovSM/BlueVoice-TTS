package ru.luna.bluetts;

import android.content.Context;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

public final class IdleUnloadTest {
    private static final class Clock implements IdleScheduler {
        long time, due;
        Runnable pending;
        public long now(){return time;}
        public Runnable schedule(long delay, Runnable task){
            check(pending==null,"multiple timers");
            due=time+delay;
            pending=task;
            return ()->{if(pending==task)pending=null;};
        }
        void advance(long ms){
            time+=ms;
            if(pending!=null && due<=time){
                Runnable task=pending;
                pending=null;
                task.run();
            }
        }
    }

    private static void check(boolean ok,String message){
        if(!ok)throw new AssertionError(message);
    }
    private static boolean speak(SpeechHost host)throws Exception{
        return host.speak("test","shira",8,1f,4,0,()->false,r->{},pcm->true);
    }
    public static void main(String[] args)throws Exception{
        Context c=new Context();
        Clock clock=new Clock();
        SpeechHost host=new SpeechHost(c,clock);
        check(host.policy()==ModelMemoryPolicy.AUTO && host.paused(),"first run");
        check(speak(host),"manual verification");
        Runnable stale=clock.pending;
        clock.advance(179999);
        check(host.isLoaded(),"premature release");
        check(speak(host),"next book fragment");
        clock.advance(1);
        stale.run();
        check(host.isLoaded() && Engine.cpuLoads==1,"old timeout ignored");
        Runnable close=host.reserveSpeech();
        clock.advance(600000);
        check(host.isLoaded() && !host.prewarm(5,0,r->{}),"queued request");
        check(speak(host),"reserved request");
        clock.advance(180001);
        check(host.isLoaded(),"playback still draining");
        close.run();
        close.run();
        clock.advance(0);
        check(!host.isLoaded() && host.isIdleUnloaded() && !host.paused(),"idle release");
        check(!host.prewarm(4,0,r->{}),"no immediate warmup");
        SpeechHost restarted=new SpeechHost(c,clock);
        check(!restarted.paused() && !restarted.prewarm(4,2,r->{}),"suppression survives restart");
        check(speak(restarted) && !restarted.isIdleUnloaded(),"system speech reload");
        restarted.setPolicy(ModelMemoryPolicy.KEEP);
        clock.advance(900000);
        check(restarted.isLoaded() && clock.pending==null,"keep loaded");
        restarted.setPolicy(ModelMemoryPolicy.DEMAND);
        clock.advance(0);
        check(!restarted.isLoaded(),"overdue when timeout enabled");
        check(speak(restarted) && !restarted.prewarm(5,0,r->{}),"demand never prewarms");
        restarted.setPolicy(ModelMemoryPolicy.AUTO);
        CountDownLatch warmed=new CountDownLatch(1);
        check(restarted.prewarm(5,0,r->warmed.countDown()),"prewarm admitted");
        check(warmed.await(3,TimeUnit.SECONDS),"warm completion");
        check(clock.due==clock.time+180000,"unused prewarm timeout");

        // A request arriving after native release has started waits, then reloads.
        Engine.releaseEntered=new CountDownLatch(1);
        Engine.releaseGate=new CountDownLatch(1);
        FutureTask<Void> timer=new FutureTask<>(()->{clock.advance(180000);return null;});
        new Thread(timer).start();
        check(Engine.releaseEntered.await(3,TimeUnit.SECONDS),"release started");
        CountDownLatch admitted=new CountDownLatch(1);
        FutureTask<Boolean> client=new FutureTask<>(()->{
            Runnable done=restarted.reserveSpeech();
            admitted.countDown();
            try{return speak(restarted);}finally{done.run();}
        });
        new Thread(client).start();
        check(admitted.await(3,TimeUnit.SECONDS) && !client.isDone(),"wait during release");
        Engine.releaseGate.countDown();
        timer.get(3,TimeUnit.SECONDS);
        check(client.get(3,TimeUnit.SECONDS) && restarted.isLoaded(),"reload after release");

        Runnable old=clock.pending;
        check(restarted.speak("test","shira",8,1f,4,0,()->false,r->{},pcm->{
            clock.advance(600000);
            old.run();
            check(restarted.isLoaded() && clock.pending==null,"no release during synthesis");
            return true;
        }),"long synthesis");
        clock.advance(179999);
        check(restarted.isLoaded(),"measured from completion");
        clock.advance(1);
        check(!restarted.isLoaded(),"180s deadline");
        check(speak(restarted),"reload before deep sleep");
        clock.time+=3600000;
        check(!restarted.prewarm(5,2,r->{}),"expired model cannot be warmed after sleep");
        clock.advance(0);
        check(!restarted.isLoaded(),"release on wake");
        check(speak(restarted),"load before stop");
        Runnable beforeCancel=clock.pending;
        check(!restarted.speak("test","shira",8,1f,4,0,()->false,r->{},pcm->{
            restarted.cancel();
            return false;
        }),"cancelled request");
        beforeCancel.run();
        check(restarted.isLoaded(),"cancel still waits for idle deadline");
        clock.advance(180000);
        check(!restarted.isLoaded(),"release after cancelled speech");
        Context legacy=new Context();
        legacy.getSharedPreferences("blue_settings",0).edit().putBoolean("auto_warm",false).commit();
        SpeechHost migrated=new SpeechHost(legacy,clock);
        check(migrated.policy()==ModelMemoryPolicy.DEMAND,"legacy warm off");
        migrated.setPolicy(ModelMemoryPolicy.KEEP);
        check(new SpeechHost(legacy,clock).policy()==ModelMemoryPolicy.KEEP,"saved preference");
        System.out.println("PASS: model policy, deadlines, reservations, stale timers, restart and concurrent release");
    }
}
