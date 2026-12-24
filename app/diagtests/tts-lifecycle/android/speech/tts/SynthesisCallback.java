package android.speech.tts;
public interface SynthesisCallback {int start(int rate,int format,int channels);int getMaxBufferSize();int audioAvailable(byte[] bytes,int offset,int size);void error(int code);int done();}
