package android.content;
import java.util.HashMap;
import java.util.Map;
public class Context {
 public static final int MODE_PRIVATE=0;
 public boolean failWrites;
 private final Map<String,Object> values=new HashMap<>();
 public Context getApplicationContext(){return this;}
 public SharedPreferences getSharedPreferences(String name,int mode){return new SharedPreferences(){
    public String getString(String key,String fallback){return (String)values.getOrDefault(name+key,fallback);}
    public boolean getBoolean(String key,boolean fallback){return (Boolean)values.getOrDefault(name+key,fallback);}
    public Editor edit(){return new Editor(){
        private final Map<String,Object> pending=new HashMap<>();
        public Editor putBoolean(String key,boolean value){pending.put(name+key,value);return this;}
        public Editor putString(String key,String value){pending.put(name+key,value);return this;}
        public void apply(){commit();}
        public boolean commit(){if(failWrites)return false;values.putAll(pending);return true;}
    };}
 };}
}
