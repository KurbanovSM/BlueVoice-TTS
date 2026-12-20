package ru.luna.bluetts;
import android.content.Context;import java.util.*;import java.util.concurrent.CountDownLatch;import java.util.concurrent.atomic.AtomicReference;
public final class AcceleratorHostTest {
 static void eq(boolean ok,String message){if(!ok)throw new AssertionError(message);}
 static final SpeechHost host=SpeechHost.get(new Context());
 static final AtomicReference<SpeechHost.RunReport> report=new AtomicReference<>();
 static final List<Short> got=new ArrayList<>();
 static void setup(String plan){host.unload();Engine.plan=plan;Engine.cpuLoads=Engine.accLoads=Engine.cpuRuns=Engine.accRuns=0;Engine.delivered=new CountDownLatch(1);got.clear();report.set(null);}
 static boolean sink(short[] pcm){for(short v:pcm)got.add(v);Engine.delivered.countDown();return true;}
 static boolean invoke(boolean accel)throws Exception{return host.speak("Fixture","shira",8,1f,4,accel,()->false,report::set,AcceleratorHostTest::sink);}
 public static void main(String[] args)throws Exception {
  setup("");eq(host.speak("Fixture","shira",8,1f,4,AcceleratorHostTest::sink),"default CPU");eq(Engine.cpuLoads==1&&Engine.accLoads==0&&got.equals(Arrays.asList((short)1,(short)2,(short)3)),"default selection");
  setup("load");eq(invoke(true),"load fallback");eq(Engine.accLoads==1&&Engine.cpuLoads==1&&Engine.cpuRuns==1&&got.size()==3,"one CPU fallback output");eq(report.get().provider.equals("CPU")&&report.get().reason.equals("load_failed"),"load fallback report");
  got.clear();eq(invoke(true)&&Engine.accLoads==1&&Engine.cpuLoads==1&&got.size()==3&&report.get().reason.equals("load_failed"),"warm cached fallback report");
  setup("before");eq(invoke(true),"prePCM runtime fallback");eq(Engine.accRuns==1&&Engine.cpuRuns==1&&report.get().reason.equals("runtime_failed_before_pcm")&&got.equals(Arrays.asList((short)1,(short)2,(short)3)),"prePCM exact output");
  setup("after");boolean failed=false;try{invoke(true);}catch(IllegalStateException expected){failed=true;}eq(failed&&Engine.cpuLoads==0&&Engine.cpuRuns==0&&got.equals(Arrays.asList((short)4,(short)5)),"partial PCM was replayed");
  setup("");eq(!host.speak("Fixture","shira",8,1f,4,true,()->true,report::set,AcceleratorHostTest::sink)&&Engine.accLoads==0&&report.get().reason.equals("not_run"),"cancelled before load");
  setup("");eq(invoke(true)&&report.get().provider.equals("NNAPI_MIXED")&&!report.get().details.isEmpty(),"verified mixed graph report");
  SpeechHost.RunReport sanitized=new SpeechHost.RunReport(true,"fake_gpu","arbitrary message","raw text");eq(sanitized.provider.equals("UNKNOWN")&&sanitized.reason.equals("unknown")&&sanitized.details.isEmpty(),"metadata sanitizer");
  System.out.println("8 accelerator host fixture scenarios passed; no actual GPU/NNAPI hardware measured");
 }
}
