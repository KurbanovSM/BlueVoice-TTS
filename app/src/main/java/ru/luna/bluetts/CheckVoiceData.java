package ru.luna.bluetts;
import android.app.Activity;import android.os.Bundle;import android.content.Intent;import android.speech.tts.TextToSpeech;import java.util.ArrayList;
public final class CheckVoiceData extends Activity{
 @Override public void onCreate(Bundle b){super.onCreate(b);boolean ok=new ModelStore(this).isReady();
 ArrayList<String>a=new ArrayList<>(),m=new ArrayList<>();(ok?a:m).add("rus-RUS");
 Intent result=new Intent();result.putStringArrayListExtra(TextToSpeech.Engine.EXTRA_AVAILABLE_VOICES,a);
 result.putStringArrayListExtra(TextToSpeech.Engine.EXTRA_UNAVAILABLE_VOICES,m);
 setResult(ok?TextToSpeech.Engine.CHECK_VOICE_DATA_PASS:TextToSpeech.Engine.CHECK_VOICE_DATA_FAIL,result);finish();}
}
