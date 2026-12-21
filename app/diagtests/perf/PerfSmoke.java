package ru.luna.bluetts;
import java.util.*;
/** Host-only 0.1.5 baseline: no text/audio emitted, same neutral synthetic fixture as 0.1.4. */
public final class PerfSmoke {
    private static String[] KEYS={"v","voice_us","norm_us","g2p_us","dp_us","encoder_us","ve_us","vocoder_us","first_voice_us","first_norm_us","first_g2p_us","first_dp_us","first_encoder_us","first_ve_us","first_vocoder_us","first_total_us","total_us","first_tokens","first_samples","chunks"};
    private static double sec(long ns){return ns/1e9;}
    private static void run(Engine e, String label, String fixture, boolean same) throws Exception {
        final long start=System.nanoTime();long[] first={0},frames={0},hash={0xcbf29ce484222325L}; int[] chunks={0};long[] firstSamples={0};
        boolean ok=e.synth(fixture,"shira",5,1f,pcm->{if(pcm.length==0)return true;if(first[0]==0){first[0]=System.nanoTime();firstSamples[0]=pcm.length;} chunks[0]++;frames[0]+=pcm.length;for(short s:pcm){hash[0]^=s&65535L;hash[0]*=0x100000001b3L;}return true;});
        long end=System.nanoTime();String report=e.stageTimings();Map<String,Long> v=new LinkedHashMap<>();
        for(String pair:report.split(";")){if(pair.isEmpty())continue;String[] kv=pair.split("=",2);if(kv.length!=2||!Arrays.asList(KEYS).contains(kv[0])||v.containsKey(kv[0]))throw new AssertionError("Non-schema timing entry");v.put(kv[0],Long.parseLong(kv[1]));}
        if(v.size()!=KEYS.length||v.get("v")!=1)throw new AssertionError("Missing timing fields");
        for(String k:KEYS)if(v.get(k)<-1)throw new AssertionError("Negative beyond unavailable");
        if(!ok||first[0]==0||chunks[0]==0||frames[0]==0||v.get("chunks")!=chunks[0]||v.get("first_samples")!=firstSamples[0]||v.get("first_tokens")<=0)throw new AssertionError("PCM/timing count mismatch");
        if(!"CPU".equals(e.actualProvider()))throw new AssertionError("Provider mismatch");
        if(same&&(frames[0]!=119808||hash[0]!=0x16dc01e64be80484L))throw new AssertionError("PCM differs from v0.1.4");
        System.out.printf(Locale.ROOT,"%s firstPCM=%.3fs wall=%.3fs chunks=%d firstFrames=%d frames=%d hash=%016x RTF=%.3f%n",label,sec(first[0]-start),sec(end-start),chunks[0],firstSamples[0],frames[0],hash[0],sec(end-start)/(frames[0]/44100.0));
        System.out.println(report);
    }
    public static void main(String[] args)throws Exception {
        long start=System.nanoTime();
        try(Engine e=Engine.load(args[0],2,Engine.CPU)){
            System.out.printf(Locale.ROOT,"load=%.3fs%n",sec(System.nanoTime()-start));
            String fixture="Сегодня ясное голубое небо.";
            run(e,"cold-request",fixture,true);run(e,"warm-request",fixture,true);
            if(args.length>1)run(e,"three-sentence","На улице тихо и светло. По небу плывут белые облака. У деревьев растут цветы.",false);
        }
        System.out.println("PASS: schema, sample counts, deterministic PCM parity; Linux CPU only");
    }
}
