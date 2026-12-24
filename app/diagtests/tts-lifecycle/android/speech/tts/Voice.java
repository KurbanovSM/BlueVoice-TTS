package android.speech.tts;
import java.util.Locale;import java.util.Set;
public class Voice {
 public static final int QUALITY_NORMAL=300,LATENCY_NORMAL=300;public final String name;public final Locale locale;
 public Voice(String n,Locale l,int q,int latency,boolean network,Set<String> features){name=n;locale=l;}
}
