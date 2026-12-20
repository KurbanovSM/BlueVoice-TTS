package ru.luna.bluetts;
import java.util.concurrent.CountDownLatch;import java.util.concurrent.TimeUnit;
public class Engine {
 static String plan="";static int cpuLoads,accLoads,cpuRuns,accRuns;
 static CountDownLatch delivered=new CountDownLatch(1);
 final boolean accelerator;
 Engine(boolean accelerator){this.accelerator=accelerator;}
 public interface Callback {boolean onChunk(short[] pcm);}
 public static Engine load(String root,int threads,boolean accelerator){if(accelerator){accLoads++;if(plan.equals("load"))throw new IllegalStateException("fixture load failure");}else cpuLoads++;return new Engine(accelerator);}
 public boolean synth(String text,String voice,int q,float speed,Callback callback){
  if(!accelerator){cpuRuns++;return callback.onChunk(new short[]{1,2,3});}
  accRuns++;
  if(plan.equals("before"))throw new IllegalStateException("fixture error before PCM");
  if(plan.equals("after")){
    callback.onChunk(new short[]{4,5});try{if(!delivered.await(3,TimeUnit.SECONDS))throw new AssertionError("sink not reached");}catch(InterruptedException e){throw new AssertionError(e);}
    throw new IllegalStateException("fixture error after PCM");
  }
  return callback.onChunk(new short[]{4,5});
 }
 public String actualProvider(){return accelerator?"NNAPI_MIXED":"CPU";}
 public String fallbackReason(){return accelerator?"none":"not_requested";}
 public String providerDetails(){return accelerator?"duration:NNAPI=12,CPU=4; text_encoder:CPU(no_nnapi_nodes); vector_estimator:CPU(no_nnapi_nodes); vocoder:CPU(no_nnapi_nodes)":"duration:CPU(not_requested); text_encoder:CPU(not_requested); vector_estimator:CPU(not_requested); vocoder:CPU(not_requested)";}
 public void release(){}
}
