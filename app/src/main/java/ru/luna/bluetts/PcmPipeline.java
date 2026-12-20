package ru.luna.bluetts;

import java.util.Arrays;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/** One native producer, one caller-thread sink, and bounded PCM read-ahead.
 *  Slices are transport only: no padding, cuts, overlap or silence is introduced. */
final class PcmPipeline {
    static final int SLICE_FRAMES=8192;
    static final int QUEUE_SLICES=64; // <= 524288 frames (~11.9 seconds at 44.1 kHz, <= 1 MiB)
    private static final long WAIT_MS=25;
    interface Sink { boolean accept(short[] pcm); }
    interface Producer { boolean produce(Sink sink) throws Exception; }
    private PcmPipeline(){}

    static boolean run(Producer producer,BooleanSupplier cancelled,Sink consumer)throws Exception {
        final ArrayBlockingQueue<short[]> queue=new ArrayBlockingQueue<>(QUEUE_SLICES);
        final AtomicBoolean stopped=new AtomicBoolean(),finished=new AtomicBoolean(),success=new AtomicBoolean();
        final AtomicReference<Throwable> producerError=new AtomicReference<>();
        final BooleanSupplier shouldStop=()->stopped.get()||cancelled.getAsBoolean();
        Thread nativeThread=new Thread(()->{
            try {
                if(shouldStop.getAsBoolean())return;
                success.set(producer.produce(pcm->{
                    if(shouldStop.getAsBoolean())return false;
                    if(pcm==null||pcm.length==0)return true;
                    for(int i=0;i<pcm.length;){
                        int end=i+Math.min(SLICE_FRAMES,pcm.length-i);
                        // Own/copy every slice; producer may reuse its array.
                        short[] piece=Arrays.copyOfRange(pcm,i,end);
                        try {
                            while(!shouldStop.getAsBoolean()){
                                if(queue.offer(piece,WAIT_MS,TimeUnit.MILLISECONDS))break;
                            }
                        }catch(InterruptedException e){Thread.currentThread().interrupt();stopped.set(true);return false;}
                        if(shouldStop.getAsBoolean())return false;
                        i=end;
                    }
                    return true;
                }));
            }catch(Throwable failure){producerError.set(failure);}
            finally{finished.set(true);}
        },"BlueV3-producer");
        nativeThread.start();
        Throwable consumerError=null;
        boolean delivered=true,interrupted=false;
        try {
            while(true){
                if(shouldStop.getAsBoolean()||producerError.get()!=null){delivered=false;break;}
                short[] pcm=queue.poll(WAIT_MS,TimeUnit.MILLISECONDS);
                if(pcm!=null){
                    if(shouldStop.getAsBoolean()||!consumer.accept(pcm)){delivered=false;break;}
                    continue;
                }
                if(finished.get()&&queue.isEmpty())break;
            }
        }catch(InterruptedException e){interrupted=true;consumerError=e;delivered=false;}
        catch(Throwable failure){consumerError=failure;delivered=false;}
        finally {
            // Never hand the model back while its JNI call is still running.
            // Cancellation discards queued audio immediately; the ongoing native graph
            // returns at its next callback, whose enqueue sees stopped and exits.
            stopped.set(true);queue.clear();
            while(nativeThread.isAlive()){
                try{nativeThread.join();}catch(InterruptedException e){interrupted=true;if(consumerError==null)consumerError=e;}
            }
            if(interrupted)Thread.currentThread().interrupt();
        }
        if(consumerError!=null)rethrow(consumerError);
        if(producerError.get()!=null)rethrow(producerError.get());
        return delivered&&success.get()&&!cancelled.getAsBoolean();
    }
    private static void rethrow(Throwable failure)throws Exception {
        if(failure instanceof Exception)throw (Exception)failure;
        if(failure instanceof Error)throw (Error)failure;
        throw new RuntimeException(failure);
    }
}
