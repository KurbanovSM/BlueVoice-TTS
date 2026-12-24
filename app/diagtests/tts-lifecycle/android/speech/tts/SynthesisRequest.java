package android.speech.tts;
public class SynthesisRequest{
 private final String voice,language,text;
 public SynthesisRequest(String v,String l,String t){voice=v;language=l;text=t;}
 public String getVoiceName(){return voice;} public String getLanguage(){return language;} public CharSequence getCharSequenceText(){return text;}public int getSpeechRate(){return 100;}
}
