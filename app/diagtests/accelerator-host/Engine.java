package ru.luna.bluetts;
import java.util.concurrent.CountDownLatch;import java.util.concurrent.TimeUnit;
public class Engine {
 static volatile String plan="";static int releases;static int cpuLoads,accLoads,gpuLoads,cpuRuns,accRuns,gpuRuns;
 static CountDownLatch delivered=new CountDownLatch(1);
 static volatile CountDownLatch loadEntered,loadGate,releaseEntered,releaseGate;
 final int mode;long flows;
 Engine(int mode){this.mode=mode;}
 public interface Callback {boolean onChunk(short[] pcm);}
 public static Engine load(String root,int threads,int mode){
  if(loadEntered!=null){loadEntered.countDown();try{if(!loadGate.await(4,TimeUnit.SECONDS))throw new AssertionError("slow load fixture");}catch(InterruptedException e){throw new AssertionError(e);}}
  if(mode==2){gpuLoads++;if(plan.equals("load"))throw new IllegalStateException("fixture load failure");}
  else if(mode==1){accLoads++;if(plan.equals("load"))throw new IllegalStateException("fixture load failure");}
  else cpuLoads++;return new Engine(mode);
 }
 public boolean synth(String text,String voice,int q,float speed,Callback callback){
  if(mode==0){cpuRuns++;return callback.onChunk(new short[]{1,2,3});}
  if(mode==1)accRuns++;else gpuRuns++;
  if(plan.equals("before"))throw new IllegalStateException("fixture error before PCM");
  if(mode==2)flows+=2;
  if(plan.equals("after")){
    callback.onChunk(new short[]{4,5});try{if(!delivered.await(3,TimeUnit.SECONDS))throw new AssertionError("sink not reached");}catch(InterruptedException e){throw new AssertionError(e);}
    throw new IllegalStateException("fixture error after PCM");
  }
  return callback.onChunk(new short[]{4,5});
 }
 public String actualProvider(){return mode==2?(flows>0?"VULKAN_MIXED":"VULKAN_PENDING"):mode==1?"NNAPI_MIXED":"CPU";}
 public String fallbackReason(){return mode==2&&flows==0?"pending":mode!=0?"none":"not_requested";}
 public String providerDetails(){String cpu="CPU(not_requested)";return "duration:"+(mode==1?"NNAPI=12,CPU=4":cpu)+"; text_encoder:"+cpu+"; vector_estimator:"+(mode==2?(flows==0?"VULKAN_PENDING(pending)":"VULKAN(flow="+flows+")"):cpu)+"; vocoder:"+cpu;}
 public String vulkanDetails(){return mode==2?"Vulkan|Fixture GPU 123|golden=pass|flows="+flows:"";}
 public String stageTimings(){return "v=1;voice_us=10;norm_us=20;g2p_us=30;dp_us=40;encoder_us=50;ve_us=60;vocoder_us=70;first_voice_us=10;first_norm_us=20;first_g2p_us=30;first_dp_us=40;first_encoder_us=50;first_ve_us=60;first_vocoder_us=70;first_total_us=280;total_us=300;first_tokens=12;first_samples=99;chunks=1";}
 public void release(){
  releases++;
  if(releaseEntered!=null){
   releaseEntered.countDown();
   try{if(!releaseGate.await(4,TimeUnit.SECONDS))throw new AssertionError("release timeout");}
   catch(InterruptedException e){throw new AssertionError(e);}
  }
 }
}
