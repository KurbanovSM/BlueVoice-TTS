package ru.luna.bluetts;
import android.content.Context;
import android.content.SharedPreferences;

public final class RecoveryTest {
    static void check(boolean ok){if(!ok)throw new AssertionError();}
    public static void main(String[] args) throws Exception {
        Context c=new Context();
        SharedPreferences p=c.getSharedPreferences("blue_engine_guard",0);
        EngineCrashGuard guard=new EngineCrashGuard(p);
        check(guard.paused());
        for(int mode=0;mode<=2;mode++) {
            for(String phase:new String[]{"загрузка","синтез"}) {
                guard.mark(phase,mode);
                // Simulate process death before finally.
                guard=new EngineCrashGuard(p);
                check(guard.paused() && guard.notice().contains(phase));
                guard.mark("загрузка",0);
                guard.finish(false);
                check(new EngineCrashGuard(p).paused());
                guard.mark("синтез",0);
                guard.finish(true);
                guard=new EngineCrashGuard(p);
                check(!guard.paused());
            }
        }
        guard.mark("загрузка",0);
        SpeechHost host=SpeechHost.get(c);
        check(host.paused() && !host.prewarm(4,0,r->{}));
        c.failWrites=true;
        try {
            host.speak("test","shira",8,1f,4,0,()->false,r->{},pcm->true);
            throw new AssertionError("unsafe load");
        } catch(IllegalStateException expected) {check(Engine.cpuLoads==0 && host.paused());}
        c.failWrites=false;
        check(host.speak("test","shira",8,1f,4,0,()->false,r->{},pcm->true));
        check(!host.paused() && !new EngineCrashGuard(p).paused());
        System.out.println("PASS: interrupted loads, synthesis, storage failure and manual recovery");
    }
}
