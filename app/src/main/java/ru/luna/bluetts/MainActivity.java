package ru.luna.bluetts;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Standalone native controls, with no model or audio work on the UI thread. */
public final class MainActivity extends Activity {
    public static final String SETTINGS = "blue_settings";
    public static final String ACCELERATOR = "experimental_nnapi";
    public static final String EXECUTION_MODE = "execution_mode";
    public static int readMode(SharedPreferences p) {return SpeechHost.safeMode(p.contains(EXECUTION_MODE)?p.getInt(EXECUTION_MODE,SpeechHost.CPU):(p.getBoolean(ACCELERATOR,false)?SpeechHost.NNAPI:SpeechHost.CPU));}
    private static final String[] VOICES = {"Maya", "Noa", "Lily", "Tamar", "Shira", "Yael", "Emma", "Sara", "Adam", "Daniel", "David", "Jonathan", "Ethan", "Michael", "Ariel"};
    private static final String SAMPLE = "Привет! Сегодня замечательный день. Давай прогуляемся по городу, а потом выпьем чаю. Как тебе такая идея?";
    private static final int EXPORT_REQUEST = 707;
    private static final int RATE = 44100;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private ModelStore model;
    private SpeechHost speech;
    private Diagnostics diagnostics;
    private SharedPreferences prefs;
    private ScrollView scroll;
    private LinearLayout home, diagnosticPage;
    private TextView modelStatus, status, qualityLabel, speedLabel, cpuLabel, diagnosticText, diagnosticStatus;
    private ProgressBar progress;
    private Button download, speak, stop, unload, test;
    private Spinner voice;
    private EditText input;
    private SeekBar quality, speed, cpu;
    private Spinner accelerator;
    private TextView acceleratorNote;
    private int selectedMode;
    private final Object audioLock=new Object();
    private volatile AudioTrack track;
    private volatile boolean destroyed;
    private boolean busy;
    private boolean diagnosticsVisible;
    private boolean resumed;
    private DownloadService.Snapshot previousDownload;

    public static int threadsForPercent(int percent) {
        final int max = Math.min(8, Math.max(1, Runtime.getRuntime().availableProcessors()));
        return Math.max(1, Math.min(max, Math.round(max * Math.max(10, Math.min(100, percent)) / 100f)));
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences(SETTINGS, MODE_PRIVATE);
        model = new ModelStore(getApplicationContext());
        speech = SpeechHost.get(getApplicationContext());
        diagnostics = Diagnostics.get(getApplicationContext());
        scroll = new ScrollView(this); scroll.setFillViewport(true);
        scroll.setBackgroundColor(0xfff5f7fb);
        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        home = panel(); diagnosticPage = panel();
        buildHome(); buildDiagnostics();
        showHome(); setContentView(scroll);
        refreshButtons(); refreshModel(); refreshDownload();
    }
    private int dp(float x) { return Math.round(x * getResources().getDisplayMetrics().density); }
    private LinearLayout panel() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL); l.setPadding(dp(18), dp(12), dp(18), dp(28));
        l.setLayoutParams(new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return l;
    }
    private TextView label(LinearLayout l, String title, int size) {
        TextView v = new TextView(this); v.setText(title); v.setTextSize(size); v.setTextColor(0xff19253f);
        v.setPadding(0, dp(7), 0, dp(4)); l.addView(v); return v;
    }
    private Button button(LinearLayout l, String title, Runnable r) {
        Button b = new Button(this); b.setText(title); b.setAllCaps(false); b.setOnClickListener(v -> r.run()); l.addView(b); return b;
    }
    private SeekBar slider(LinearLayout l, int max, int position, Runnable update) {
        SeekBar s = new SeekBar(this); s.setMax(max); s.setProgress(Math.max(0, Math.min(max, position)));
        l.addView(s, new LinearLayout.LayoutParams(-1, dp(43)));
        s.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onStartTrackingTouch(SeekBar bar) { }
            public void onStopTrackingTouch(SeekBar bar) { }
            public void onProgressChanged(SeekBar bar, int value, boolean fromUser) { if (fromUser) update.run(); }
        });
        return s;
    }
    private void buildHome() {
        TextView title = label(home, "BlueVoice", 32); title.setTypeface(null, android.graphics.Typeface.BOLD);
        label(home, "BlueV3 3.0.1 · русский язык · локальный синтез", 16);
        modelStatus = label(home, "Проверка модели…", 15);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal); progress.setMax(1000);
        home.addView(progress, new LinearLayout.LayoutParams(-1, dp(8))); progress.setVisibility(View.GONE);
        download = button(home, "Загрузить модель BlueV3 3.0.1", this::install);
        label(home, "Голос", 18);
        voice = new Spinner(this); voice.setBackgroundColor(0xffe6ebf4);
        ArrayAdapter<String> names = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, VOICES);
        names.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        voice.setAdapter(names); home.addView(voice, new LinearLayout.LayoutParams(-1, dp(48)));
        String current = prefs.getString("voice", "shira"); int selected = 4;
        for (int i = 0; i < VOICES.length; i++) if (VOICES[i].equalsIgnoreCase(current)) selected = i;
        voice.setSelection(selected); voice.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            public void onItemSelected(android.widget.AdapterView<?> a, View v, int position, long id) { save(); }
            public void onNothingSelected(android.widget.AdapterView<?> a) { }
        });
        qualityLabel = label(home, "", 17); quality = slider(home, 11, prefs.getInt("steps", 8)-5, this::settingsChanged);
        speedLabel = label(home, "", 17); speed = slider(home, 40, Math.round(prefs.getFloat("speed", 1f)*100)-80, this::settingsChanged);
        cpuLabel = label(home, "", 17); cpu = slider(home, 9, prefs.getInt("cpu_percent", 50)/10-1, this::settingsChanged);
        label(home, "CPU: ограничение по числу потоков, а не строгий процент загрузки.", 13);
        label(home,"Вычисления",18);
        accelerator=new Spinner(this);accelerator.setBackgroundColor(0xffe6ebf4);
        String[] backends={"CPU", "NNAPI (эксперимент)", "Vulkan GPU: векторный граф (эксперимент)"};
        ArrayAdapter<String> modes=new ArrayAdapter<>(this,android.R.layout.simple_spinner_item,backends);
        modes.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        accelerator.setAdapter(modes);home.addView(accelerator,new LinearLayout.LayoutParams(-1,dp(48)));
        selectedMode=readMode(prefs);accelerator.setSelection(selectedMode);
        acceleratorNote=label(home,"",13);refreshAcceleratorNote();
        accelerator.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener(){
            public void onItemSelected(android.widget.AdapterView<?> a,View v,int position,long id){
                int next=SpeechHost.safeMode(position);
                if(next!=selectedMode){
                    selectedMode=next;prefs.edit().putInt(EXECUTION_MODE,next).apply();
                    // Only a deliberate change from another mode can retry an interrupted Vulkan run.
                    if(next==SpeechHost.VULKAN&&speech.vulkanBlocked())speech.retryVulkan();
                }
                refreshAcceleratorNote();
            }
            public void onNothingSelected(android.widget.AdapterView<?> a){}
        });
        updateSettings();
        label(home, "Текст для озвучивания", 18);
        input = new EditText(this);
        input.setTextColor(0xff19253f); input.setTextSize(17); input.setGravity(android.view.Gravity.TOP|android.view.Gravity.LEFT);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setFilters(new android.text.InputFilter[]{ new android.text.InputFilter.LengthFilter(12000) }); input.setMinLines(4); input.setMaxLines(10); input.setText(SAMPLE); home.addView(input, new LinearLayout.LayoutParams(-1, -2));
        speak = button(home, "Озвучить и воспроизвести", () -> synthesize(false));
        stop = button(home, "Остановить / отменить", this::requestStop);
        unload = button(home, "Выгрузить модель из памяти", this::unload);
        status = label(home,"",14);
        button(home, "Диагностика", this::showDiagnostics);
    }
    private void buildDiagnostics() {
        label(diagnosticPage, "Диагностика", 27);
        label(diagnosticPage, "Показатели устройства и замеры синтеза. Текст пользователя в журнал не записывается.", 15);
        diagnosticStatus = label(diagnosticPage,"",14); diagnosticText = label(diagnosticPage,"",15); diagnosticText.setTextIsSelectable(true);
        test = button(diagnosticPage, "Измерить синтез контрольного текста (без звука)", () -> synthesize(true));
        button(diagnosticPage,"Экспортировать локальный журнал",this::chooseExport);
        button(diagnosticPage,"Остановить / отменить",this::requestStop);
        button(diagnosticPage,"Назад",this::showHome);
    }
    private void showHome() { diagnosticsVisible=false; scroll.removeAllViews(); scroll.addView(home); scroll.scrollTo(0,0); }
    private void showDiagnostics() { diagnosticsVisible=true; scroll.removeAllViews(); scroll.addView(diagnosticPage); scroll.scrollTo(0,0); refreshDiagnostics(); }
    @Override public void onBackPressed() { if (diagnosticsVisible) showHome(); else super.onBackPressed(); }
    private void settingsChanged() { updateSettings(); save(); }
    private void refreshAcceleratorNote() {
        if(acceleratorNote==null)return;
        String note;
        if(selectedMode==SpeechHost.VULKAN) note="Vulkan GPU только для векторного графа BlueV3. Все остальные графы CPU. Смотрите реальный адаптер, самопроверку и число выполненных flow в диагностике. При ошибке используется CPU.";
        else if(selectedMode==SpeechHost.NNAPI) note="NNAPI может использовать драйвер NPU/GPU, но конкретный чип не определяется. Неподдерживаемые операции остаются на CPU.";
        else note="CPU — исходный режим BlueV3. Vulkan и NNAPI доступны только отдельно по выбору пользователя.";
        if(speech.vulkanBlocked())note+="\nVulkan временно заблокирован: предыдущий запрос не завершился либо защитный маркер недоступен. Для явного повтора выберите CPU, затем Vulkan.";
        acceleratorNote.setText(note);
    }
    private void updateSettings() {
        if (quality == null || speed == null || cpu == null) return;
        int pct=(cpu.getProgress()+1)*10;
        qualityLabel.setText("Качество: " + (quality.getProgress()+5) + " шагов (5–16)");
        speedLabel.setText(String.format(Locale.US, "Скорость: %.2f× (0.80–1.20)", (speed.getProgress()+80)/100f));
        cpuLabel.setText("CPU: " + pct + "% (~" + threadsForPercent(pct) + " из " + Math.min(8, Math.max(1, Runtime.getRuntime().availableProcessors())) + " доступных потоков движка)");
    }
    private void save() {
        if (quality==null||speed==null||cpu==null||voice.getSelectedItem()==null) return;
        prefs.edit().putString("voice",voice.getSelectedItem().toString().toLowerCase(Locale.ROOT))
                .putInt("steps",quality.getProgress()+5).putFloat("speed",(speed.getProgress()+80)/100f)
                .putInt("cpu_percent",(cpu.getProgress()+1)*10).apply();
    }
    private void refreshButtons() {
        boolean ready=model.isReady(); boolean downloading=DownloadService.snapshot().active(); boolean occupied=busy||downloading;
        download.setEnabled(!occupied && !ready); speak.setEnabled(!occupied && ready); unload.setEnabled(!occupied && ready);
        test.setEnabled(!occupied && ready); stop.setEnabled(occupied);
        voice.setEnabled(!occupied); quality.setEnabled(!occupied); speed.setEnabled(!occupied); cpu.setEnabled(!occupied); accelerator.setEnabled(!occupied&&android.os.Build.VERSION.SDK_INT>=29); input.setEnabled(!occupied);
    }
    private void refreshModel() {
        if(DownloadService.snapshot().active())return;
        boolean ready=model.isReady();
        modelStatus.setText(ready?"Модель установлена. Для синтеза интернет не нужен."
                :String.format(Locale.US,"Модель не установлена · загрузка %.1f МБ с официального источника",model.downloadBytes()/1_000_000.0));
    }
    private void setStatus(String message) { status.setText(message); if(diagnosticStatus!=null) diagnosticStatus.setText(message); }
    private boolean begin(String message) {
        if (busy || destroyed || DownloadService.snapshot().active()) return false;
        busy=true; cancelled.set(false); setStatus(message); refreshButtons(); return true;
    }
    private void finish(String message) {
        if(destroyed)return;
        busy=false; setStatus(message); progress.setVisibility(View.GONE);
        refreshButtons(); refreshModel(); refreshDiagnostics();refreshAcceleratorNote();
    }
    private void post(Runnable action) { ui.post(() -> { if (!destroyed) action.run(); }); }
    private void refreshDownload() {
        DownloadService.Snapshot d=DownloadService.snapshot();
        if(d==previousDownload)return;
        previousDownload=d;
        if(d.active()) {
            progress.setVisibility(View.VISIBLE);
            progress.setProgress(d.total>0?(int)Math.max(0,Math.min(1000,d.loaded*1000.0/d.total)):0);
            modelStatus.setText(String.format(Locale.US,"%.1f / %.1f МБ · %s",d.loaded/1_000_000.0,d.total/1_000_000.0,d.file));
            setStatus(d.message);
        } else {
            progress.setVisibility(View.GONE); refreshModel();
            if(d.state!=DownloadService.IDLE&&!busy) setStatus(d.message);
        }
        refreshButtons();
    }
    private void install() {
        if(busy||destroyed||DownloadService.snapshot().active())return;
        try { DownloadService.launch(this,model.downloadBytes()); }
        catch(RuntimeException e) { setStatus("Не удалось начать фоновую загрузку"); }
        refreshDownload();
        // A denial only hides the notification drawer entry; it does not prevent the FGS.
        if(android.os.Build.VERSION.SDK_INT>=33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED
                && !prefs.getBoolean("asked_download_notifications",false)) {
            prefs.edit().putBoolean("asked_download_notifications",true).apply();
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},708);
        }
    }
    private void requestStop() {
        if(DownloadService.snapshot().active()) {
            try {DownloadService.requestCancel(this);}catch(RuntimeException e){setStatus("Не удалось передать отмену");}
            refreshDownload(); return;
        }
        requestStopLocal();
    }
    private void requestStopLocal() {
        if (!busy) return;
        cancelled.set(true); setStatus("Останавливается…");
        synchronized(audioLock) { AudioTrack active=track; if(active!=null) try { active.pause(); } catch(IllegalStateException ignored) {} }
        // Non-blocking writer sees cancellation; owner thread releases AudioTrack.
    }
    private void unload() {
        if (!begin("Выгружается…")) return;
        worker.execute(() -> {
            try { speech.unload(); post(() -> finish("Модель выгружена из памяти")); }
            catch (Exception | LinkageError e) { post(() -> finish("Не удалось выгрузить модель")); }
        });
    }
    private static AudioTrack newTrack() {
        int bytes=AudioTrack.getMinBufferSize(RATE,AudioFormat.CHANNEL_OUT_MONO,AudioFormat.ENCODING_PCM_16BIT);
        if(bytes<=0) throw new IllegalStateException("audio buffer");
        AudioTrack a=new AudioTrack.Builder().setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(Math.max(bytes,RATE/2*2)).build();
        if(a.getState()!=AudioTrack.STATE_INITIALIZED) {a.release();throw new IllegalStateException("audio unavailable");}
        return a;
    }
    /** Begin after a short initial prefill. The bounded read-ahead queue supplies later chunks. */
    private int startPlayback(AudioTrack a,short[] pcm,long id) {
        synchronized(audioLock) {
            if(cancelled.get()||destroyed)return -1;
            int prefill=Math.min(pcm.length,Math.min(RATE/5,a.getBufferSizeInFrames()));
            int offset=0;
            while(offset<prefill) {
                int n=a.write(pcm,offset,prefill-offset,AudioTrack.WRITE_NON_BLOCKING);
                if(n<0)throw new IllegalStateException("audio prefill");
                if(n==0)break; diagnostics.firstWrite(id);offset+=n;
            }
            if(android.os.Build.VERSION.SDK_INT>=31) a.setStartThresholdInFrames(Math.max(1,offset));
            if(cancelled.get()||destroyed)return -1;
            a.play();diagnostics.playReturned(id); return offset;
        }
    }
    private boolean writePcm(AudioTrack a, short[] pcm,int offset,long id) {
        long lastProgress=SystemClock.elapsedRealtime();
        while(offset<pcm.length) {
            if(cancelled.get()||destroyed) return false;
            int n=a.write(pcm,offset,pcm.length-offset,AudioTrack.WRITE_NON_BLOCKING);
            if(n<0) throw new IllegalStateException("audio write");
            offset+=n;
            if(n==0) {
                if(SystemClock.elapsedRealtime()-lastProgress>5000)throw new IllegalStateException("audio output stalled");
                SystemClock.sleep(15);
            } else {diagnostics.firstWrite(id);lastProgress=SystemClock.elapsedRealtime();}
        }
        return true;
    }
    private void synthesize(boolean sample) {
        String text=sample?SAMPLE:input.getText().toString().trim();
        if(text.isEmpty()) { setStatus("Введите текст для озвучивания");return; }
        if(!model.isReady() || !begin("Начинается синтез…")) return;
        save();
        final String selected=voice.getSelectedItem().toString().toLowerCase(Locale.ROOT);
        final int n=quality.getProgress()+5, th=threadsForPercent((cpu.getProgress()+1)*10);
        final float pace=(speed.getProgress()+80)/100f;
        final int useMode=SpeechHost.safeMode(accelerator.getSelectedItemPosition());
        worker.execute(() -> {
            long id=diagnostics.beginTest(sample,false,selected,n,pace,th,useMode);
            final SpeechHost.RunReport[] runReport={new SpeechHost.RunReport(useMode,"UNKNOWN","not_run","","",-1)};
            final long[] frames={0}; final boolean[] started={false};
            AudioTrack a=null; String result="Синтез завершён";
            try {
                if (cancelled.get()) throw new InterruptedException();
                if(!sample) {a=newTrack(); synchronized(audioLock){track=a;}} final AudioTrack p=a;
                boolean ok=speech.speak(text,selected,n,pace,th,useMode,()->cancelled.get()||destroyed,r->{runReport[0]=r;diagnostics.provider(id,r);},pcm -> {
                    if(cancelled.get()||destroyed) return false;
                    if(pcm==null||pcm.length==0)return true;
                    int offset=0;
                    if(!started[0]) {
                        started[0]=true; diagnostics.firstPcm(id);
                        if(!sample) { offset=startPlayback(p,pcm,id); if(offset<0)return false; post(() -> setStatus("Воспроизводится…")); }
                    }
                    if(!sample && !writePcm(p,pcm,offset,id)) return false;
                    frames[0]+=pcm.length; return true;
                });
                if(cancelled.get()||destroyed) throw new InterruptedException();
                if(!ok||!started[0]) { diagnostics.failTest(id,"busy"); result="Движок занят или не вернул звук"; }
                else {
                    diagnostics.synthesisEnded(id);
                    // AudioTrack can still have buffered samples after the inference ends.
                    if(!sample) {
                        long pending=Math.max(0,frames[0]-Integer.toUnsignedLong(p.getPlaybackHeadPosition()));
                        long deadline=SystemClock.elapsedRealtime()+Math.min(10000L,Math.max(5000L,pending*1000L/RATE+2000L));
                        while(!cancelled.get()&&!destroyed && Integer.toUnsignedLong(p.getPlaybackHeadPosition())<frames[0] && SystemClock.elapsedRealtime()<deadline) SystemClock.sleep(30);
                        if(cancelled.get()||destroyed)result="Остановлено";
                        else if(Integer.toUnsignedLong(p.getPlaybackHeadPosition())<frames[0])result="Аудиовывод не завершился";
                        diagnostics.underruns(id,p.getUnderrunCount());
                    }
                    if(cancelled.get()||destroyed)diagnostics.failTest(id,"cancelled");
                    else diagnostics.finishTest(id,frames[0],RATE);
                }
            } catch (InterruptedException e) { if(a!=null)try{diagnostics.underruns(id,a.getUnderrunCount());}catch(RuntimeException ignored){} diagnostics.failTest(id,"cancelled"); result="Остановлено"; }
            catch (Exception | LinkageError e) { if(a!=null)try{diagnostics.underruns(id,a.getUnderrunCount());}catch(RuntimeException ignored){} diagnostics.failTest(id,cancelled.get()?"cancelled":"audio"); result=cancelled.get()?"Остановлено":started[0]?"Синтез прерван после начала выдачи PCM. Повтор не выполнялся.":"Ошибка синтеза или аудиовывода"; }
            finally {
                synchronized(audioLock) { track=null;
                    if(a!=null) {try { a.pause(); a.flush(); }catch(Exception ignored){} a.release();}
                }
                String finalResult=result+"\n"+runReport[0].summary(); post(() -> finish(finalResult));
            }
        });
    }
    private void refreshDiagnostics() { if(diagnosticsVisible && !destroyed) diagnosticText.setText(diagnostics.currentStats()); }
    private final Runnable tick=new Runnable() { public void run(){ if(resumed&&!destroyed){refreshDownload();refreshDiagnostics();refreshAcceleratorNote();ui.postDelayed(this,1000);} } };
    private void chooseExport() {
        Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT);i.setType("text/plain");i.addCategory(Intent.CATEGORY_OPENABLE);i.putExtra(Intent.EXTRA_TITLE,"BlueVoice-diagnostics.txt");startActivityForResult(i,EXPORT_REQUEST);
    }
    @Override protected void onActivityResult(int requestCode,int resultCode,Intent data) {
        super.onActivityResult(requestCode,resultCode,data);
        if(requestCode!=EXPORT_REQUEST||resultCode!=RESULT_OK||data==null||data.getData()==null)return;
        Uri uri=data.getData();
        worker.execute(() -> {
            try(OutputStream out=getContentResolver().openOutputStream(uri,"wt")) {
                if(out==null)throw new IllegalStateException();out.write(diagnostics.exportText().getBytes(StandardCharsets.UTF_8));
                post(() -> android.widget.Toast.makeText(this,"Журнал сохранён",android.widget.Toast.LENGTH_SHORT).show());
            } catch(Exception e){post(() -> android.widget.Toast.makeText(this,"Ошибка сохранения журнала",android.widget.Toast.LENGTH_SHORT).show());}
        });
    }
    @Override protected void onStart() { super.onStart(); diagnostics.start(); }
    @Override protected void onResume() { super.onResume(); resumed=true;ui.removeCallbacks(tick);ui.post(tick); refreshModel();refreshDownload(); refreshButtons(); }
    @Override protected void onPause() { resumed=false;ui.removeCallbacks(tick);super.onPause(); }
    @Override protected void onStop() { requestStopLocal();diagnostics.stop();super.onStop(); }
    @Override protected void onDestroy() {
        requestStopLocal();destroyed=true;ui.removeCallbacksAndMessages(null);
        worker.shutdown();super.onDestroy();
    }
}
