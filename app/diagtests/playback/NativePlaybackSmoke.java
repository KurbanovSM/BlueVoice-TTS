package ru.luna.bluetts;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** Host-only test: real model and JNI callbacks into a wall-clock paced, simulated sink. */
public final class NativePlaybackSmoke {
    private static final String FIXTURE = "На улице тихо и светло. По небу плывут белые облака.";
    private static final long BASIS = 0xcbf29ce484222325L, PRIME = 0x100000001b3L;
    private static final int RATE = 44100;
    private static long hash(long h, short[] pcm) {
        for (short s : pcm) { h ^= s & 0xffffL; h *= PRIME; }
        return h;
    }
    private static double sec(long ns) { return ns / 1e9; }
    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("model root required");
        long loadStart = System.nanoTime();
        try (Engine engine = Engine.load(args[0], 2)) {
            long loadDone = System.nanoTime(), start = System.nanoTime();
            AtomicInteger nativeChunks = new AtomicInteger(), sinkSlices = new AtomicInteger();
            AtomicLong generatedFrames = new AtomicLong(), deliveredFrames = new AtomicLong();
            AtomicLong generatedHash = new AtomicLong(BASIS), deliveredHash = new AtomicLong(BASIS);
            AtomicLong firstCallback = new AtomicLong(), firstReturn = new AtomicLong();
            AtomicLong firstSink = new AtomicLong(), firstChunkEnd = new AtomicLong(), firstChunkFrames = new AtomicLong();
            AtomicLong secondCallback = new AtomicLong(), generationEnd = new AtomicLong(), playedNanos = new AtomicLong();
            AtomicInteger peak = new AtomicInteger(), maxBacklog = new AtomicInteger();
            boolean ok = PcmPipeline.run(sink -> {
                boolean result = engine.synth(FIXTURE, "shira", 5, 1f, pcm -> {
                    int n = nativeChunks.incrementAndGet();
                    if (n == 1) { firstCallback.set(System.nanoTime()); firstChunkFrames.set(pcm.length); }
                    if (n == 2) secondCallback.set(System.nanoTime());
                    generatedHash.set(hash(generatedHash.get(), pcm));
                    generatedFrames.addAndGet(pcm.length);
                    boolean accepted = sink.accept(pcm);
                    if (n == 1) firstReturn.set(System.nanoTime());
                    return accepted;
                });
                generationEnd.set(System.nanoTime());
                return result;
            }, () -> false, pcm -> {
                firstSink.compareAndSet(0, System.nanoTime());
                sinkSlices.incrementAndGet();
                maxBacklog.accumulateAndGet((int)Math.max(0, generatedFrames.get() - deliveredFrames.get()), Math::max);
                deliveredHash.set(hash(deliveredHash.get(), pcm));
                for (short s : pcm) peak.accumulateAndGet(Math.abs((int)s), Math::max);
                long duration = Math.round(pcm.length * 1e9 / RATE);
                playedNanos.addAndGet(duration);
                try { TimeUnit.NANOSECONDS.sleep(duration); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
                long total = deliveredFrames.addAndGet(pcm.length);
                if (firstChunkFrames.get() > 0 && total >= firstChunkFrames.get()) firstChunkEnd.compareAndSet(0,System.nanoTime());
                return true;
            });
            long end = System.nanoTime();
            System.out.printf("host load=%.3fs nativeChunks=%d sinkSlices=%d frames=%d audio=%.3fs peak=%d pcmHashEqual=%s%n",sec(loadDone-loadStart),nativeChunks.get(),sinkSlices.get(),generatedFrames.get(),generatedFrames.get()/(double)RATE,peak.get(),generatedHash.get()==deliveredHash.get());
            System.out.printf("firstNative=%.3fs firstSink=%.3fs firstNativeReturn=%.3fs firstChunkPlayed=%.3fs secondNative=%.3fs generationEnd=%.3fs sinkEnd=%.3fs simulatedPlayback=%.3fs maxSourceMinusSinkFrames=%d%n",sec(firstCallback.get()-start),sec(firstSink.get()-start),sec(firstReturn.get()-start),sec(firstChunkEnd.get()-start),sec(secondCallback.get()-start),sec(generationEnd.get()-start),sec(end-start),sec(playedNanos.get()),maxBacklog.get());
            if(!ok || nativeChunks.get()<2 || sinkSlices.get()<2 || generatedFrames.get()!=deliveredFrames.get() || generatedHash.get()!=deliveredHash.get() || peak.get()<100 || firstReturn.get()>=firstChunkEnd.get()) throw new AssertionError("PCM integrity or read-ahead failed");
            System.out.println("PASS: native producer returned from first chunk while simulated sink still playing it; exact PCM delivered.");
        }
    }
}
