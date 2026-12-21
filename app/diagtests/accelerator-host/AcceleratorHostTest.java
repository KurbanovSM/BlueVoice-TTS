package ru.luna.bluetts;
import android.content.Context;import java.util.*;import java.util.concurrent.CountDownLatch;import java.util.concurrent.atomic.AtomicReference;
public final class AcceleratorHostTest {
 static void eq(boolean ok,String message){if(!ok)throw new AssertionError(message);}
 static final Context context=new Context();
 static final SpeechHost host=SpeechHost.get(context);
 static final AtomicReference<SpeechHost.RunReport> report=new AtomicReference<>();
 static final List<Short> got=new ArrayList<>();
 static void setup(String plan){host.unload();Engine.plan=plan;Engine.cpuLoads=Engine.accLoads=Engine.gpuLoads=Engine.cpuRuns=Engine.accRuns=Engine.gpuRuns=0;Engine.delivered=new CountDownLatch(1);got.clear();report.set(null);}
 static boolean sink(short[] pcm){for(short v:pcm)got.add(v);Engine.delivered.countDown();return true;}
 static boolean invoke(int mode)throws Exception{return host.speak("Fixture","shira",8,1f,4,mode,()->false,report::set,AcceleratorHostTest::sink);}
 static boolean marker(){return context.getSharedPreferences("blue_vulkan_guard",0).getBoolean("pending",false);}
 static final class Memory implements VulkanGuard.Store {boolean p,b,fail;int writes;public boolean pending(){return p;}public boolean blocked(){return b;}public boolean write(boolean p,boolean b){writes++;if(fail)return false;this.p=p;this.b=b;return true;}}
 public static void main(String[] args)throws Exception {
  setup("");eq(host.speak("Fixture","shira",8,1f,4,AcceleratorHostTest::sink),"default CPU");eq(Engine.cpuLoads==1&&Engine.accLoads==0&&Engine.gpuLoads==0&&got.equals(Arrays.asList((short)1,(short)2,(short)3)),"default selection");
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
  System.out.println("20 accelerator/guard/timing fixture scenarios passed; no actual GPU/NNAPI hardware measured");
 }
}
