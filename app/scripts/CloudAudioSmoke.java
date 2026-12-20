import ru.luna.bluetts.Engine;
import java.io.*;import java.util.concurrent.atomic.*;
/** Portable test: invokes the very same JNI bridge on the build host; not a phone benchmark. */
public class CloudAudioSmoke{
 static void put32(OutputStream o,int v)throws Exception{for(int j=0;j<4;j++)o.write(v>>(j*8));}
 static void put16(OutputStream o,int v)throws Exception{o.write(v);o.write(v>>8);}
 public static void main(String[] args)throws Exception{
  String root=args[0],file=args[1];long begin=System.nanoTime();AtomicLong first=new AtomicLong(),samples=new AtomicLong();int[] high={0};double[] en={0};
  try(Engine engine=Engine.load(root,2);ByteArrayOutputStream pcm=new ByteArrayOutputStream()){
   boolean ok=engine.synth("Привет, друг! Ты придёшь?","shira",8,1f,chunk->{if(chunk.length>0&&first.get()==0)first.set(System.nanoTime());for(short s:chunk){pcm.write(s);pcm.write(s>>8);high[0]=Math.max(high[0],Math.abs((int)s));en[0]+=(double)s*s;}samples.addAndGet(chunk.length);return true;});
   double secs=samples.get()/44100.0;if(!ok||secs<0.4||secs>15||high[0]<100||en[0]/Math.max(1,samples.get())<100)throw new IllegalStateException("PCM sanity check failed");
   try(FileOutputStream wav=new FileOutputStream(file)){wav.write("RIFF".getBytes("US-ASCII"));put32(wav,36+pcm.size());wav.write("WAVEfmt ".getBytes("US-ASCII"));put32(wav,16);put16(wav,1);put16(wav,1);put32(wav,44100);put32(wav,88200);put16(wav,2);put16(wav,16);wav.write("data".getBytes("US-ASCII"));put32(wav,pcm.size());pcm.writeTo(wav);}
   System.out.printf("HOST ONLY: Shira voice / ru / 8 steps; frames=%d duration=%.3fs peak=%d elapsed %.3fs firstPCM %.3fs%n",samples.get(),secs,high[0],(System.nanoTime()-begin)/1e9,(first.get()-begin)/1e9);
  }
 }
}
