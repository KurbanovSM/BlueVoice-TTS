package ru.luna.bluetts;import android.content.Context;
public class ModelStore {public static boolean ready=true;public ModelStore(Context c){if(EngineCrashGuard.recovering)throw new AssertionError("Model access in recovery");}public boolean isReady(){return ready;}}
