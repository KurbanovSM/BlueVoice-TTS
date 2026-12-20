package ru.luna.bluetts;
import java.util.concurrent.CountDownLatch;import java.util.concurrent.TimeUnit;
public class Engine {
 static String plan="";static int cpuLoads,accLoads,gpuLoads,cpuRuns,accRuns,gpuRuns;
 static CountDownLatch delivered=new CountDownLatch(1);
 final int mode;long flows;
 Engine(int mode){this.mode=mode;}
 public interface Callback {boolean onChunk(short[] pcm);}
 public static Engine load(String root,int threads,int mode){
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
 public void release(){}
}
