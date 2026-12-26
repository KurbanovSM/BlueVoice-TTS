package ru.luna.bluetts;

/** Offline Russian BlueV3. Run load/synth/release from a worker thread. */
public final class Engine implements AutoCloseable {
    public static final int SAMPLE_RATE = 44100;
    public static final int CPU=0, NNAPI=1, VULKAN=2;
    static { System.loadLibrary("onnxruntime"); System.loadLibrary("blue_android"); }
    public interface Callback {
        /** Mono PCM16 at 44100 Hz. Return false to cancel before the next chunk. */
        boolean onChunk(short[] pcm);
    }
    private long handle;
    private boolean running;
    private Engine(long handle) { this.handle = handle; }
    public static Engine load(String modelRoot, int threads) {
        return load(modelRoot,threads,false);
    }
    public static Engine load(String modelRoot,int threads,boolean accelerator) {
        return load(modelRoot,threads,accelerator?NNAPI:CPU);
    }
    public static Engine load(String modelRoot,int threads,int mode) {
        if (modelRoot == null || threads < 1 || threads > 8 || mode<CPU || mode>VULKAN) throw new IllegalArgumentException("modelRoot / threads (1–8) / mode");
        long handle=nativeLoad(modelRoot,threads,mode);
        if(handle==0)throw new IllegalStateException("Движок не загрузился");
        return new Engine(handle);
    }
    public synchronized boolean synth(String text, String voice, int steps, float speed, Callback callback) {
        if (handle == 0) throw new IllegalStateException("Engine is closed");
        if (running) throw new IllegalStateException("Synthesis is already running");
        if (text == null || voice == null || callback == null || steps < 5 || steps > 16 || !(speed >= 0.5f && speed <= 2.0f)) throw new IllegalArgumentException("Invalid synthesis arguments");
        running = true;
        try { return nativeSynth(handle, text, voice, steps, speed, callback); }
        finally { running = false; }
    }
    public synchronized String actualProvider() { return report(0); }
    public synchronized String fallbackReason() { return report(1); }
    public synchronized String providerDetails() { return report(2); }
    public synchronized String vulkanDetails() { return report(3); }
    public synchronized String stageTimings() { return report(4); }
    private String report(int field) {
        if(handle==0) throw new IllegalStateException("Engine is closed");
        return nativeReport(handle,field);
    }
    public synchronized void release() {
        if (running) throw new IllegalStateException("Cannot release within PCM callback");
        if (handle != 0) { nativeRelease(handle); handle = 0; }
    }
    @Override public void close() { release(); }
    private static native long nativeLoad(String modelRoot, int threads,int mode);
    private static native String nativeReport(long handle,int field);
    private static native boolean nativeSynth(long handle, String text, String voice, int steps, float speed, Callback callback);
    private static native void nativeRelease(long handle);
}
