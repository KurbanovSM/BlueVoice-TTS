package ru.luna.bluetts;
import android.content.Context;import java.util.*;import java.util.concurrent.CountDownLatch;import java.util.concurrent.TimeUnit;import java.util.concurrent.atomic.AtomicBoolean;import java.util.concurrent.atomic.AtomicReference;
public final class AcceleratorHostTest {
 static void eq(boolean ok,String message){if(!ok)throw new AssertionError(message);}
 static final Context context=new Context();
 static final SpeechHost host=SpeechHost.get(context);
 static final AtomicReference<SpeechHost.RunReport> report=new AtomicReference<>();
 static final List<Short> got=new ArrayList<>();
 static void waitUntil(java.util.function.BooleanSupplier ready,String what){
  long deadline=System.nanoTime()+5_000_000_000L;
  while(!ready.getAsBoolean()){if(System.nanoTime()>deadline)throw new AssertionError("timeout "+what);try{Thread.sleep(10);}catch(InterruptedException e){throw new AssertionError(e);}}
 }
 static void setup(String plan){host.unload();waitUntil(()->!host.isUnloading(),"unload");Engine.loadEntered=null;Engine.loadGate=null;Engine.plan=plan;Engine.cpuLoads=Engine.accLoads=Engine.gpuLoads=Engine.cpuRuns=Engine.accRuns=Engine.gpuRuns=0;Engine.delivered=new CountDownLatch(1);got.clear();report.set(null);}
 static boolean sink(short[] pcm){for(short v:pcm)got.add(v);Engine.delivered.countDown();return true;}
 static boolean invoke(int mode)throws Exception{return host.speak("Fixture","shira",8,1f,4,mode,()->false,report::set,AcceleratorHostTest::sink);}
 static boolean marker(){return context.getSharedPreferences("blue_vulkan_guard",0).getBoolean("pending",false);}
 static final class Memory implements VulkanGuard.Store {boolean p,b,fail;int writes;public boolean pending(){return p;}public boolean blocked(){return b;}public boolean write(boolean p,boolean b){writes++;if(fail)return false;this.p=p;this.b=b;return true;}}
 public static void main(String[] args)throws Exception {
  eq(!host.isLoaded()&&!host.isBusy(),"cold state");
  eq(host.paused()&&!host.prewarm(4,2,r->{}),"first run requires explicit test");
  eq(invoke(0)&&!host.paused(),"successful manual speech enables warmup");
  Engine.loadEntered=new CountDownLatch(1);Engine.loadGate=new CountDownLatch(1);
  CountDownLatch warmReport=new CountDownLatch(1);
  eq(host.prewarm(4,SpeechHost.DEFAULT_MODE,r->{report.set(r);warmReport.countDown();}),"prewarm admitted");
  eq(Engine.loadEntered.await(2,TimeUnit.SECONDS)&&host.isWarming()&&host.isBusy()&&!host.isLoaded(),"warm state not loaded");
  eq(!host.prewarm(4,2,r->{}),"duplicate prewarm forbidden");
  AtomicReference<Throwable> error=new AtomicReference<>();AtomicBoolean spoken=new AtomicBoolean();
  Thread client=new Thread(()->{try{spoken.set(invoke(2));}catch(Throwable e){error.set(e);}});client.start();
  Thread.sleep(100);eq(!spoken.get()&&Engine.gpuRuns==0,"speech must wait for warmup");
  Engine.loadGate.countDown();client.join(4000);
  eq(!client.isAlive()&&error.get()==null&&spoken.get()&&warmReport.await(2,TimeUnit.SECONDS),"waiting client completes");
  eq(host.isLoaded()&&!host.isBusy()&&Engine.gpuLoads==1&&Engine.gpuRuns==1,"same warm engine reused");
  eq(!host.prewarm(4,2,r->{}),"warm model no repeated work");
  Engine.loadEntered=new CountDownLatch(1);Engine.loadGate=new CountDownLatch(1);
  eq(host.prewarm(5,2,r->{}),"reconfiguration admitted");
  eq(Engine.loadEntered.await(2,TimeUnit.SECONDS),"second warm load started");
  AtomicBoolean cancel=new AtomicBoolean(),ended=new AtomicBoolean();
  Thread cancelledClient=new Thread(()->{try{ended.set(!host.speak("Fixture","shira",8,1f,5,2,cancel::get,r->{},pcm->true));}catch(Throwable e){error.set(e);}});
  cancelledClient.start();Thread.sleep(80);cancel.set(true);cancelledClient.join(1000);
  eq(!cancelledClient.isAlive()&&ended.get()&&host.isWarming(),"waiting request cancellable");
  CountDownLatch released=new CountDownLatch(1);long t=System.nanoTime();host.unload(released::countDown);
  eq(System.nanoTime()-t<500_000_000L&&host.isUnloading(),"unload is asynchronous");
  Engine.loadGate.countDown();
  eq(released.await(4,TimeUnit.SECONDS)&&!host.isBusy()&&!host.isLoaded()&&host.isManualUnloaded(),"released after warm finishes");
  eq(!host.prewarm(5,2,r->{}),"manual unload not immediately reversed");
  setup("");eq(host.speak("Fixture","shira",8,1f,4,AcceleratorHostTest::sink),"default Vulkan");eq(Engine.cpuLoads==0&&Engine.accLoads==0&&Engine.gpuLoads==1&&got.equals(Arrays.asList((short)4,(short)5))&&!host.isManualUnloaded(),"default selection and explicit speech reload");
  setup("load");eq(invoke(1),"NNAPI load fallback");eq(Engine.accLoads==1&&Engine.cpuLoads==1&&Engine.cpuRuns==1&&got.size()==3,"one CPU fallback output");eq(report.get().provider.equals("CPU")&&report.get().reason.equals("load_failed"),"load fallback report");
  got.clear();eq(invoke(1)&&Engine.accLoads==1&&Engine.cpuLoads==1&&got.size()==3&&report.get().reason.equals("load_failed"),"warm cached fallback report");
  setup("before");eq(invoke(1)&&Engine.accRuns==1&&Engine.cpuRuns==1&&report.get().reason.equals("runtime_failed_before_pcm")&&got.equals(Arrays.asList((short)1,(short)2,(short)3)),"prePCM NNAPI exact fallback");
  setup("after");boolean failed=false;try{invoke(1);}catch(IllegalStateException expected){failed=true;}eq(failed&&Engine.cpuLoads==0&&Engine.cpuRuns==0&&got.equals(Arrays.asList((short)4,(short)5)),"partial NNAPI PCM replayed");
  setup("");eq(!host.speak("Fixture","shira",8,1f,4,2,()->true,report::set,AcceleratorHostTest::sink)&&Engine.gpuLoads==0&&!marker()&&report.get().reason.equals("not_run"),"cancelled before Vulkan load");
  setup("");eq(invoke(1)&&report.get().provider.equals("NNAPI_MIXED")&&!report.get().details.isEmpty(),"verified mixed graph report");
  setup("");eq(invoke(2)&&report.get().provider.equals("VULKAN_MIXED")&&report.get().currentFlows==2&&report.get().totalFlows==2&&!marker(),"real Vulkan flow evidence");
  got.clear();eq(invoke(2)&&Engine.gpuLoads==1&&report.get().currentFlows==2&&report.get().totalFlows==4&&!marker(),"warm run delta");
  setup("load");eq(invoke(2)&&report.get().provider.equals("CPU")&&report.get().reason.equals("gpu_load_failed")&&Engine.cpuRuns==1&&!marker(),"Vulkan load fallback");
  setup("before");eq(invoke(2)&&report.get().provider.equals("CPU")&&report.get().reason.equals("gpu_runtime_failed_before_pcm")&&report.get().currentFlows==0&&Engine.cpuRuns==1&&got.size()==3&&!marker(),"Vulkan prePCM fallback");
  setup("after");failed=false;try{invoke(2);}catch(IllegalStateException expected){failed=true;}eq(failed&&Engine.cpuLoads==0&&got.equals(Arrays.asList((short)4,(short)5))&&!marker(),"Vulkan partial PCM replayed");
  setup("");boolean seen=host.speak("Fixture","shira",8,1f,4,2,()->false,report::set,pcm->{eq(marker(),"pending marker absent during Vulkan");return true;});eq(seen&&!marker(),"marker remained after normal Vulkan return");
  Memory memory=new Memory();memory.p=true;VulkanGuard recovered=new VulkanGuard(memory);eq(recovered.blocked()&&!memory.p&&memory.b&&recovered.begin()==VulkanGuard.Start.BLOCKED,"stale pending did not block");
  eq(recovered.retry()&&recovered.begin()==VulkanGuard.Start.OK&&memory.p&&!memory.b&&!recovered.retry(),"explicit retry invalid");recovered.finish();eq(!memory.p&&!recovered.blocked(),"normal return marker");
  memory.fail=true;eq(recovered.begin()==VulkanGuard.Start.STORAGE_ERROR&&recovered.blocked(),"failed write allowed Vulkan");
  SpeechHost.RunReport sanitized=new SpeechHost.RunReport(2,"fake_gpu","arbitrary message","raw text","Vulkan|invalid@adapter|golden=pass|flows=1",0);eq(sanitized.provider.equals("UNKNOWN")&&sanitized.reason.equals("unknown")&&sanitized.details.isEmpty()&&sanitized.vulkanDetails.isEmpty(),"metadata sanitizer");
  setup("");eq(invoke(2)&&report.get().stages!=null&&report.get().cache.equals("cold")&&report.get().loadAttempts==1,"cold timings");
  eq(invoke(2)&&report.get().cache.equals("warm")&&report.get().loadMs==0&&report.get().stages.summary().contains("G2P"),"warm timings");
  String valid=new Engine(2).stageTimings();eq(StageTimings.parse(valid)!=null&&StageTimings.parse(valid.replace("norm_us=20","norm_us=private text"))==null&&StageTimings.parse(valid+";extra=1")==null,"strict timing sanitizer");
  System.out.println("Warmup/speech/unload and 20 accelerator/guard/timing fixtures passed; no actual GPU/NNAPI hardware measured");
 }
}
