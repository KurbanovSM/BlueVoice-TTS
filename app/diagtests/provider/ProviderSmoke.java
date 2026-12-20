package ru.luna.bluetts;

/** Host-only test of provider reporting and CPU fallback; no audio is written. */
public final class ProviderSmoke {
    private static double sec(long ns) { return ns / 1e9; }
    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("model root and mode 0/1/2 (or true/false) required");
        int mode = args[1].equals("true") ? Engine.NNAPI : args[1].equals("false") ? Engine.CPU : Integer.parseInt(args[1]);
        boolean requested = mode != Engine.CPU;
        long loadStart = System.nanoTime();
        try (Engine engine = Engine.load(args[0], 2, mode)) {
            long loadDone = System.nanoTime();
            String initial = engine.actualProvider(), initialReason = engine.fallbackReason();
            long start = System.nanoTime();
            long[] first = {0}, frames = {0}, energy = {0}, hash = {0xcbf29ce484222325L};
            int[] chunks = {0}, peak = {0};
            boolean ok = engine.synth("Сегодня ясное голубое небо.", "shira", 5, 1f, pcm -> {
                if (pcm.length == 0) return true;
                if (first[0] == 0) first[0] = System.nanoTime();
                ++chunks[0]; frames[0] += pcm.length;
                for (short s : pcm) { int x = s; peak[0] = Math.max(peak[0], Math.abs(x)); energy[0] += ((long)x*x); hash[0] ^= s & 0xffffL; hash[0] *= 0x100000001b3L; }
                return true;
            });
            long done = System.nanoTime();
            String actual = engine.actualProvider(), reason = engine.fallbackReason(), details = engine.providerDetails();
            System.out.printf("mode=%d initial=%s/%s final=%s/%s details=%s vulkanDetails=%s%n", mode, initial, initialReason, actual, reason, details, engine.vulkanDetails());
            System.out.printf("load=%.3fs firstPCM=%.3fs gen=%.3fs chunks=%d frames=%d audio=%.3fs peak=%d pcmHash=%016x%n", sec(loadDone-loadStart), sec(first[0]-start), sec(done-start), chunks[0], frames[0], frames[0]/44100.0, peak[0], hash[0]);
            if(!ok || chunks[0]<1 || frames[0]<44100/3 || peak[0]<100 || energy[0]/Math.max(1,frames[0])<100 || !"CPU".equals(actual)) throw new AssertionError("PCM sanity or expected host CPU provider failed");
            if(requested && (reason==null || reason.equals("none") || reason.equals("not_requested"))) throw new AssertionError("host accelerator request did not report fallback");
            if(mode==Engine.VULKAN && (!"gpu_unsupported_device".equals(reason)|| !engine.vulkanDetails().isEmpty())) throw new AssertionError("forced host Vulkan request did not report unavailable");
            if(!requested && !"not_requested".equals(reason) && !"none".equals(reason)) throw new AssertionError("explicit CPU request misreported fallback");
            System.out.println("PASS: host CPU PCM and honest provider state");
        }
    }
}
