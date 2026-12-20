package android.content;
import java.util.HashMap;import java.util.Map;
public class Context {
 public static final int MODE_PRIVATE=0;
 private final Map<String,Boolean> values=new HashMap<>();
 public Context getApplicationContext(){return this;}
 public SharedPreferences getSharedPreferences(String name,int mode){return new SharedPreferences(){
 public boolean getBoolean(String key,boolean fallback){return values.getOrDefault(key,fallback);}
 public Editor edit(){return new Editor(){private final Map<String,Boolean> pending=new HashMap<>();public Editor putBoolean(String key,boolean value){pending.put(key,value);return this;}public boolean commit(){values.putAll(pending);return true;}};}
 };}
}
