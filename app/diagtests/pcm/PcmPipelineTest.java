package ru.luna.bluetts;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public final class PcmPipelineTest {
    private static void eq(boolean value,String reason){if(!value)throw new AssertionError(reason);}
    private static void await(CountDownLatch latch)throws Exception{eq(latch.await(3,TimeUnit.SECONDS),"timeout waiting for fixture");}
    private static void join(Thread thread)throws Exception{thread.join(3000);eq(!thread.isAlive(),"fixture thread leaked");}
    public static void main(String[] args)throws Exception{
        // Slices preserve every sample — including intentional zero pauses — and the
        // sink runs on the original caller (Android SynthesisCallback ownership).
        Thread caller=Thread.currentThread();List<Short> got=new ArrayList<>();
        short[] original=new short[PcmPipeline.SLICE_FRAMES*2+9];
        for(int i=0;i<original.length;i++) original[i]=(short)((i%29<3)?0:i);
        short[] stable=original.clone();
        boolean ok=PcmPipeline.run(sink->{eq(Thread.currentThread()!=caller,"producer on caller");
            eq(sink.accept(original),"submit");Arrays.fill(original,(short)0);return sink.accept(new short[]{0,0,9});},()->false,pcm->{
            eq(Thread.currentThread()==caller,"sink moved off caller");for(short s:pcm)got.add(s);return true;});
        eq(ok&&got.size()==stable.length+3,"frame count");
        for(int i=0;i<stable.length;i++)eq(got.get(i)==stable[i],"sample mismatch");
        eq(got.get(stable.length)==0&&got.get(stable.length+1)==0&&got.get(stable.length+2)==9,"natural pause preserved");
        // Producer computes chunk 2 while playback of chunk 1 is blocked.
        CountDownLatch inSink=new CountDownLatch(1),nextGenerated=new CountDownLatch(1);
        AtomicReference<Throwable> error=new AtomicReference<>();
        Thread run=new Thread(()->{try{
            eq(PcmPipeline.run(sink->{eq(sink.accept(new short[]{1}),"one");await(inSink);nextGenerated.countDown();return sink.accept(new short[]{2});},()->false,pcm->{
                if(pcm[0]==1){inSink.countDown();try{await(nextGenerated);}catch(Exception e){throw new RuntimeException(e);}}return true;}),"overlap failed");
        }catch(Throwable e){error.set(e);}});run.start();join(run);eq(error.get()==null,"read-ahead: "+error.get());
        // Slow sink cannot create an unbounded queue; cancellation during full queue
        // drops pending PCM and producer terminates, no future callback delivered.
        CountDownLatch full=new CountDownLatch(1),sinkBlocked=new CountDownLatch(1),releaseSink=new CountDownLatch(1);
        AtomicInteger produced=new AtomicInteger(),consumed=new AtomicInteger();AtomicBoolean cancel=new AtomicBoolean();error.set(null);
        run=new Thread(()->{try{
            boolean complete=PcmPipeline.run(sink->{
                for(int i=0;i<1000;i++){
                    if(!sink.accept(new short[PcmPipeline.SLICE_FRAMES]))return false;
                    if(produced.incrementAndGet()==PcmPipeline.QUEUE_SLICES+1)full.countDown();
                }return true;
            },cancel::get,pcm->{consumed.incrementAndGet();sinkBlocked.countDown();try{await(releaseSink);}catch(Exception e){throw new RuntimeException(e);}return !cancel.get();});
            eq(!complete,"cancel should not complete");
        }catch(Throwable e){error.set(e);}});run.start();await(sinkBlocked);await(full);Thread.sleep(100);
        eq(produced.get()==PcmPipeline.QUEUE_SLICES+1,"queue unbounded: "+produced.get());
        cancel.set(true);releaseSink.countDown();join(run);eq(error.get()==null,"bounded cancellation: "+error.get());eq(consumed.get()==1,"cancel leaked queued audio");
        // Sink can explicitly stop, producer fails visibly, and sink exceptions escape.
        AtomicBoolean producerExited=new AtomicBoolean();
        ok=PcmPipeline.run(sink->{try{while(sink.accept(new short[]{7})){}return false;}finally{producerExited.set(true);}},()->false,pcm->false);
        eq(!ok&&producerExited.get(),"sink stop didn't stop producer");
        try{PcmPipeline.run(sink->{throw new IllegalStateException("native simulation");},()->false,pcm->true);throw new AssertionError("producer error swallowed");}
        catch(IllegalStateException e){eq(e.getMessage().equals("native simulation"),"wrong producer error");}
        try{PcmPipeline.run(sink->sink.accept(new short[]{1}),()->false,pcm->{throw new IllegalArgumentException("sink simulation");});throw new AssertionError("sink error swallowed");}
        catch(IllegalArgumentException e){eq(e.getMessage().equals("sink simulation"),"wrong sink error");}
        // Cancel before producer emits anything must not leak PCM.
        AtomicBoolean emitted=new AtomicBoolean();ok=PcmPipeline.run(sink->{emitted.set(true);return sink.accept(new short[]{1});},()->true,pcm->{throw new AssertionError("early cancel audio");});
        eq(!ok&&!emitted.get(),"early cancellation");
        System.out.println("PASS: PCM order/pauses, caller affinity, overlapping inference + sink, queue bound, cancellation and propagation (7 scenarios)");
    }
}
