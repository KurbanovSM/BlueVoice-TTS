package ru.luna.bluetts;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextWatcher;
import android.text.Editable;
import android.view.Gravity;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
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
    public static int readMode(SharedPreferences p) {
        return SpeechHost.safeMode(p.contains(EXECUTION_MODE)?p.getInt(EXECUTION_MODE,SpeechHost.DEFAULT_MODE):
                (p.getBoolean(ACCELERATOR,false)?SpeechHost.NNAPI:SpeechHost.DEFAULT_MODE));
    }
    private static final int PAPER=0xfffaf9f5, CARD=0xffffffff, NAVY=0xff15263e, MUTED=0xff56657a,
            BLUE=0xff205dc9, TINT=0xffeaf1ff, BORDER=0xffdce4ef, SUCCESS=0xff23634b, WARN=0xff945917;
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
    private LinearLayout home, settingsPage, diagnosticPage;
    private TextView modelStatus, homeModelStatus, status, qualityLabel, speedLabel, cpuLabel, diagnosticText, diagnosticStatus;
    private TextView statStart, statWords, statPcm, statPace, statsHint, charCount, settingsStatus;
    private Button modelShortcut;
    private Spinner memoryPolicy;
    private ProgressBar progress;
    private Button download, speak, stop, unload, test, diagnosticStop, settingsButton;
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
    private boolean diagnosticsVisible, settingsVisible, warmingRequested, manualUnload, waitingUnload, readyBefore, uiReady;
    private boolean localPlaying,warmScheduled;
    private SpeechHost.RunReport engineReport;
    private final Runnable changeWarm=()->{warmScheduled=false;maybeWarm(true);};
    private boolean resumed;
    private DownloadService.Snapshot previousDownload;

    public static int threadsForPercent(int percent) {
        final int max = Math.min(8, Math.max(1, Runtime.getRuntime().availableProcessors()));
        return Math.max(1, Math.min(max, Math.round(max * Math.max(10, Math.min(100, percent)) / 100f)));
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        SharedPreferences guard=getSharedPreferences(EngineCrashGuard.PREFS,MODE_PRIVATE);
        if(EngineCrashGuard.safeMode(guard)){
            showRecovery(guard);
            return;
        }
        prefs = getSharedPreferences(SETTINGS, MODE_PRIVATE);
        model = new ModelStore(getApplicationContext());
        speech = SpeechHost.get(getApplicationContext());
        diagnostics = Diagnostics.get(getApplicationContext());
        scroll = new ScrollView(this); scroll.setFillViewport(true); scroll.setFocusableInTouchMode(true); scroll.setDescendantFocusability(android.view.ViewGroup.FOCUS_BEFORE_DESCENDANTS);
        scroll.setBackgroundColor(PAPER);
        getWindow().setStatusBarColor(PAPER);
        getWindow().setNavigationBarColor(PAPER);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        home=panel(); settingsPage=panel(); diagnosticPage=panel();
        buildHome(); buildSettings(); buildDiagnostics();
        showHome(); setContentView(scroll); scroll.requestFocus(); uiReady=true;
        updateSettings(); refreshButtons(); refreshModel(); refreshDownload();
    }
    private int dp(float x) { return Math.round(x * getResources().getDisplayMetrics().density); }
    private GradientDrawable box(int color,int stroke,float radius) {
        GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(radius));
        if(stroke!=0)d.setStroke(dp(1),stroke);return d;
    }
    private void gap(LinearLayout l,int n) { View v=new View(this);l.addView(v,new LinearLayout.LayoutParams(1,dp(n))); }
    private LinearLayout panel() {
        LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(18),dp(16),dp(18),dp(28));
        l.setLayoutParams(new ScrollView.LayoutParams(-1,-2));return l;
    }
    private LinearLayout row(LinearLayout l) {
        LinearLayout line=new LinearLayout(this);line.setOrientation(LinearLayout.HORIZONTAL);line.setGravity(Gravity.CENTER_VERTICAL);
        l.addView(line,new LinearLayout.LayoutParams(-1,-2));return line;
    }
    private LinearLayout card(LinearLayout l) {
        gap(l,12);LinearLayout c=new LinearLayout(this);c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(16),dp(14),dp(16),dp(14));c.setBackground(box(CARD,BORDER,18));l.addView(c,new LinearLayout.LayoutParams(-1,-2));return c;
    }
    private TextView text(String title,int size,int color,boolean bold) {
        TextView v=new TextView(this);v.setText(title);v.setTextSize(size);v.setTextColor(color);
        if(bold)v.setTypeface(Typeface.DEFAULT,Typeface.BOLD);return v;
    }
    private TextView label(LinearLayout l,String title,int size) {
        TextView v=text(title,size,size<=14?MUTED:NAVY,false);v.setPadding(0,dp(6),0,dp(4));l.addView(v);return v;
    }
    private TextView heading(LinearLayout l,String title) {
        TextView v=text(title,19,NAVY,true);v.setPadding(0,0,0,dp(5));l.addView(v);return v;
    }
    private void styleButton(Button b,boolean solid) {
        StateListDrawable shape=new StateListDrawable();
        shape.addState(new int[]{-android.R.attr.state_enabled},box(0xffedf0f3,BORDER,12));
        shape.addState(new int[]{},box(solid?BLUE:TINT,0,12));
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x22092b58),shape,box(Color.WHITE,0,12)));
        b.setTextColor(new ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled},new int[]{}},
                new int[]{0xff78889b,solid?Color.WHITE:NAVY}));
    }
    private Button actionButton(String title,boolean solid,Runnable r) {
        Button b=new Button(this);b.setText(title);b.setTextSize(15);b.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        b.setAllCaps(false);b.setMinHeight(dp(48));b.setPadding(dp(12),dp(8),dp(12),dp(8));
        b.setOnClickListener(v->r.run());styleButton(b,solid);return b;
    }
    private Button button(LinearLayout l,String title,Runnable r) {
        gap(l,8);Button b=actionButton(title,false,r);l.addView(b,new LinearLayout.LayoutParams(-1,-2));return b;
    }
    private Button primary(LinearLayout l,String title,Runnable r) {
        gap(l,10);Button b=actionButton(title,true,r);l.addView(b,new LinearLayout.LayoutParams(-1,-2));return b;
    }
    private void header(LinearLayout l,String title,String subtitle,Runnable back) {
        LinearLayout line=row(l);
        LinearLayout labels=new LinearLayout(this);labels.setOrientation(LinearLayout.VERTICAL);
        line.addView(labels,new LinearLayout.LayoutParams(0,-2,1));
        labels.addView(text(title,26,NAVY,true));if(subtitle!=null)labels.addView(text(subtitle,13,MUTED,false));
        Button nav=actionButton(back==null?"Настройки":"Назад",false,
                back==null?this::showSettings:back);
        line.addView(nav,new LinearLayout.LayoutParams(-2,-2));
        if(back==null)settingsButton=nav;
    }
    private SeekBar slider(LinearLayout l,int max,int position,Runnable update) {
        SeekBar s=new SeekBar(this);s.setMax(max);s.setProgress(Math.max(0,Math.min(max,position)));
        s.setProgressTintList(ColorStateList.valueOf(BLUE));s.setThumbTintList(ColorStateList.valueOf(BLUE));
        l.addView(s,new LinearLayout.LayoutParams(-1,dp(43)));
        s.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onStartTrackingTouch(SeekBar bar){}
            public void onStopTrackingTouch(SeekBar bar){}
            public void onProgressChanged(SeekBar bar,int value,boolean fromUser){if(fromUser)update.run();}
        });return s;
    }
    private Spinner selector(LinearLayout l,String[] values) {
        Spinner spin=new Spinner(this,Spinner.MODE_DROPDOWN);
        spin.setBackgroundTintList(ColorStateList.valueOf(BLUE));spin.setPadding(dp(12),0,dp(12),0);
        ArrayAdapter<String> adapter=new ArrayAdapter<>(this,android.R.layout.simple_spinner_item,values);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);spin.setAdapter(adapter);
        l.addView(spin,new LinearLayout.LayoutParams(-1,dp(52)));return spin;
    }
    private TextView stat(LinearLayout l,String name) {
        LinearLayout cell=new LinearLayout(this);cell.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(0,-2,1);params.setMarginEnd(dp(6));
        l.addView(cell,params);
        TextView v=text("—",24,BLUE,true);cell.addView(v);cell.addView(text(name,12,MUTED,false));return v;
    }
    private void buildHome() {
        header(home,"BlueVoice TTS","Локальный синтез речи",null);
        LinearLayout modelCard=card(home);
        homeModelStatus=label(modelCard,"Проверка модели…",14);
        modelShortcut=button(modelCard,"Открыть настройки модели",this::showSettings);
        LinearLayout speechCard=card(home);heading(speechCard,"Текст озвучивания");
        input=new EditText(this);input.setTextColor(NAVY);input.setTextSize(17);
        input.setGravity(Gravity.TOP|Gravity.START);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(12000)});
        input.setMinLines(5);input.setMaxLines(10);input.setPadding(dp(13),dp(13),dp(13),dp(13));
        input.setBackground(box(PAPER,BORDER,12));input.setHint("Введите текст…");
        input.setText(SAMPLE);speechCard.addView(input,new LinearLayout.LayoutParams(-1,-2));
        charCount=label(speechCard,"",13);charCount.setGravity(Gravity.END);updateCharCount();
        input.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence a,int st,int c,int aft){}
            public void onTextChanged(CharSequence a,int st,int b,int c){updateCharCount();if(uiReady)refreshButtons();}
            public void afterTextChanged(Editable e){}
        });
        gap(speechCard,6);heading(speechCard,"Голос");voice=selector(speechCard,VOICES);
        String current=prefs.getString("voice","shira");int selected=4;
        for(int i=0;i<VOICES.length;i++)if(VOICES[i].equalsIgnoreCase(current))selected=i;
        voice.setSelection(selected);voice.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener(){
            public void onItemSelected(android.widget.AdapterView<?> a,View v,int position,long id){if(uiReady)save();}
            public void onNothingSelected(android.widget.AdapterView<?> a){}
        });
        qualityLabel=label(speechCard,"",16);quality=slider(speechCard,11,prefs.getInt("steps",8)-5,this::settingsChanged);
        speedLabel=label(speechCard,"",16);speed=slider(speechCard,40,Math.round(prefs.getFloat("speed",1f)*100)-80,this::settingsChanged);
        speak=primary(speechCard,"Озвучить и воспроизвести",()->{if(busy)requestStopLocal();else synthesize(false);});
        status=label(speechCard,"",14);
        LinearLayout numbers=card(home);heading(numbers,"Скорость синтеза");
        LinearLayout line=row(numbers);statStart=stat(line,"Старт вывода");statWords=stat(line,"Слов/с текста");
        statPcm=label(numbers,"Первый PCM: —",14);statPace=label(numbers,"Темп генерации: —",16);
        statsHint=label(numbers,"Старт — возврат AudioTrack.play(), не измерение звука у динамика.",13);
    }
    private void updateCharCount(){if(charCount!=null&&input!=null)charCount.setText(input.length()+" / 12 000 знаков");}
    private void buildSettings() {
        header(settingsPage,"Настройки","Модель и системный синтез",this::showHome);
        LinearLayout c=card(settingsPage);heading(c,"Модель");modelStatus=label(c,"Проверка модели…",15);
        progress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);progress.setMax(1000);
        progress.setProgressTintList(ColorStateList.valueOf(BLUE));
        c.addView(progress,new LinearLayout.LayoutParams(-1,dp(8)));progress.setVisibility(View.GONE);
        download=primary(c,"Загрузить BlueV3 3.0.1",this::install);
        stop=button(c,"Отменить загрузку",this::requestStop);
        unload=button(c,"Выгрузить из оперативной памяти",this::unload);
        label(c,"Выгрузка не удаляет скачанные файлы.",13);settingsStatus=label(c,"",14);
        LinearLayout engine=card(settingsPage);heading(engine,"Движок");
        accelerator=selector(engine,new String[]{"CPU","NNAPI · совместимость","Vulkan · рекомендуется"});
        selectedMode=readMode(prefs);accelerator.setSelection(selectedMode);
        acceleratorNote=label(engine,"",13);refreshAcceleratorNote();
        accelerator.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener(){
            public void onItemSelected(android.widget.AdapterView<?> a,View v,int position,long id){
                int next=SpeechHost.safeMode(position);if(next!=selectedMode){
                    selectedMode=next;prefs.edit().putInt(EXECUTION_MODE,next).apply();
                    if(next==SpeechHost.VULKAN&&speech.vulkanBlocked())speech.retryVulkan();
                    scheduleWarm();
                }refreshAcceleratorNote();
            }
            public void onNothingSelected(android.widget.AdapterView<?> a){}
        });
        cpuLabel=label(engine,"",16);cpu=slider(engine,9,prefs.getInt("cpu_percent",50)/10-1,()->{settingsChanged();scheduleWarm();});
        label(engine,"CPU: ограничение по числу потоков, а не строгий процент загрузки.",13);
        gap(engine,8);
        label(engine,"Управление моделью",16);
        ModelMemoryPolicy[] policies=ModelMemoryPolicy.values();
        String[] names=new String[policies.length];
        for(int i=0;i<names.length;i++)names[i]=policies[i].title;
        memoryPolicy=selector(engine,names);
        memoryPolicy.setSelection(speech.policy().ordinal());
        TextView memoryNote=label(engine,speech.policy().description,13);
        memoryPolicy.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener(){
            public void onItemSelected(android.widget.AdapterView<?> a,View v,int position,long id){
                ModelMemoryPolicy next=policies[position];
                if(next==speech.policy())return;
                speech.setPolicy(next);
                memoryNote.setText(next.description);
                scheduleWarm();
            }
            public void onNothingSelected(android.widget.AdapterView<?> a){}
        });
        LinearLayout androidCard=card(settingsPage);heading(androidCard,"Системная озвучка Android");
        label(androidCard,"Выберите BlueVoice TTS в настройках синтеза речи, чтобы использовать его в других приложениях.",14);
        button(androidCard,"Открыть системные настройки TTS",this::openAndroidTts);
        LinearLayout diag=card(settingsPage);heading(diag,"Для диагностики");
        label(diag,"Подробные замеры устройства, этапы генерации и локальный журнал.",14);
        button(diag,"Открыть диагностику",this::showDiagnostics);
        LinearLayout about=card(settingsPage);heading(about,"О приложении");
        label(about,"BlueVoice TTS — бесплатная независимая Android-оболочка на базе BlueTTS/BlueV3. Автор модели — Максим Меличов (Maxim Melichov).",14);
        label(about,"BlueV3 3.0.1 · независимый выпуск AniWorlds, не официальный выпуск BlueTTS или MamboTTS.",13);
        button(about,"BlueTTS · GitHub",()->openProject("https://github.com/maxmelichov/BlueTTS"));
        button(about,"BlueV3 · Hugging Face",()->openProject("https://huggingface.co/notmax123/BlueV3-onnx"));
        button(about,"Лицензии и уведомления",this::chooseLicense);
    }
    private void openProject(String uri){
        try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(uri)));}
        catch(android.content.ActivityNotFoundException e){android.widget.Toast.makeText(this,uri,android.widget.Toast.LENGTH_LONG).show();}
    }
    private void chooseLicense(){
        String[] files={"ATTRIBUTION.txt","BlueTTS-MIT.txt","MamboTTS-MIT.txt","LICENSES.md","LICENSE.OpenRAIL-M","LICENSE","NOTICE","ONNXRuntime-MIT.txt","ONNXRuntime-Notices.txt","Vulkan-Notices.txt","Rust-third-party.txt"};
        new android.app.AlertDialog.Builder(this).setTitle("Лицензии и авторство").setItems(files,(dialog,which)->{
            String file=files[which];
            new Thread(()->{
                try(java.io.InputStream in=getAssets().open("legal/"+file);
                    java.io.ByteArrayOutputStream data=new java.io.ByteArrayOutputStream()){
                    byte[] b=new byte[4096];int n;while((n=in.read(b))!=-1)data.write(b,0,n);
                    final String content=data.toString("UTF-8");
                    post(()->{
                        ScrollView sc=new ScrollView(this);TextView v=text(content,13,NAVY,false);
                        v.setTextIsSelectable(true);v.setPadding(dp(16),dp(12),dp(16),dp(12));sc.addView(v);
                        new android.app.AlertDialog.Builder(this).setTitle(file).setView(sc).setPositiveButton("Закрыть",null).show();
                    });
                }catch(Exception e){post(()->android.widget.Toast.makeText(this,"Не удалось открыть уведомление",android.widget.Toast.LENGTH_SHORT).show());}
            },"BlueVoice-license").start();
        }).setNegativeButton("Назад",null).show();
    }
    private void openAndroidTts() {
        try{startActivity(new Intent("com.android.settings.TTS_SETTINGS"));}
        catch(android.content.ActivityNotFoundException e){
            try{startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS));}
            catch(android.content.ActivityNotFoundException ignored){android.widget.Toast.makeText(this,"Откройте настройки синтеза речи Android",android.widget.Toast.LENGTH_LONG).show();}
        }
    }
    private void showRecovery(SharedPreferences guard) {
        ScrollView page=new ScrollView(this);
        page.setBackgroundColor(PAPER);
        LinearLayout content=panel();
        page.addView(content);
        LinearLayout c=card(content);
        heading(c,"BlueVoice · Безопасный запуск");
        label(c,"Работа приложения дважды прервалась. Озвучка приостановлена. Скачанные файлы сохранены.",16);
        String report=EngineCrashGuard.report(guard);
        TextView details=label(c,report,14);
        details.setTextIsSelectable(true);
        if(!report.isEmpty())primary(c,"Поделиться отчётом об ошибке",()->shareReport(report));
        label(c,"Можно открыть приложение без автопрогрева. Чтобы снова включить озвучку, нажмите «Озвучить и воспроизвести» на главном экране.",14);
        button(c,"Открыть без автопрогрева",()->{
            if(EngineCrashGuard.retry(guard))recreate();
            else android.widget.Toast.makeText(this,"Не удалось сохранить состояние. Проверьте свободное место.",android.widget.Toast.LENGTH_LONG).show();
        });
        setContentView(page);
    }
    private void shareReport(String report) {
        Intent send=new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,report);
        try{startActivity(Intent.createChooser(send,"Поделиться отчётом"));}
        catch(android.content.ActivityNotFoundException e){
            android.widget.Toast.makeText(this,"Нет приложения для отправки отчёта.",android.widget.Toast.LENGTH_SHORT).show();
        }
    }
    private void buildDiagnostics() {
        header(diagnosticPage,"Диагностика","Расширенная информация",this::showSettings);
        LinearLayout c=card(diagnosticPage);
        label(c,"Замеры синтеза и устройства. Исходный текст не записывается в журнал.",14);
        diagnosticStatus=label(c,"",14);diagnosticText=label(c,"",14);diagnosticText.setTextIsSelectable(true);
        String report=EngineCrashGuard.report(getSharedPreferences(EngineCrashGuard.PREFS,MODE_PRIVATE));
        if(!report.isEmpty())button(c,"Поделиться отчётом об ошибке",()->shareReport(report));
        test=primary(c,"Тест контрольного текста (без звука)",()->synthesize(true));
        diagnosticStop=button(c,"Остановить / отменить",this::requestStop);
        button(c,"Экспортировать локальный журнал",this::chooseExport);
    }
    private void showPage(LinearLayout page){
        View focus=getCurrentFocus();if(focus!=null){
            ((android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(focus.getWindowToken(),0);
            focus.clearFocus();
        }
        scroll.removeAllViews();scroll.addView(page);scroll.scrollTo(0,0);scroll.requestFocus();
    }
    private void showHome(){diagnosticsVisible=false;settingsVisible=false;showPage(home);}
    private void showSettings(){diagnosticsVisible=false;settingsVisible=true;showPage(settingsPage);if(uiReady){refreshButtons();refreshModel();}}
    private void showDiagnostics(){diagnosticsVisible=true;settingsVisible=false;showPage(diagnosticPage);refreshDiagnostics();}
    @Override public void onBackPressed(){if(diagnosticsVisible)showSettings();else if(settingsVisible)showHome();else super.onBackPressed();}
    private void settingsChanged(){updateSettings();save();}
    private void scheduleWarm(){
        if(!uiReady)return;warmingRequested=false;warmScheduled=true;ui.removeCallbacks(changeWarm);ui.postDelayed(changeWarm,500);
    }
    private void maybeWarm(boolean forced){
        if(speech.paused()||!uiReady||destroyed||!resumed||manualUnload||speech.isManualUnloaded()||speech.isIdleUnloaded()||speech.policy()==ModelMemoryPolicy.DEMAND||!model.isReady()
                ||DownloadService.snapshot().active()||busy||speech.isBusy()||speech.isUnloading()||(!forced&&(warmingRequested||warmScheduled)))return;
        int th=threadsForPercent(prefs.getInt("cpu_percent",50));
        int mode=readMode(prefs);
        try{
            boolean accepted=speech.prewarm(th,mode,report->post(()->{
                engineReport=report;refreshButtons();refreshModel();refreshAcceleratorNote();
            }));
            // If another caller raced us into warm/speech, let the next idle tick
            // retry; resident or permanently rejected configurations need no polling.
            warmingRequested=accepted||!speech.isBusy();
        }catch(RuntimeException|LinkageError failure){
            warmingRequested=true;setStatus("Предварительная подготовка не запустилась. Попробуйте озвучивание.");
        }
        refreshButtons();refreshModel();
    }
    private void refreshAcceleratorNote() {
        if(acceleratorNote==null)return;
        String note;
        if(selectedMode==SpeechHost.VULKAN) note="Vulkan ускоряет векторный граф BlueV3 после самопроверки. Остальные графы работают на CPU. При несовместимости используется CPU.";
        else if(selectedMode==SpeechHost.NNAPI) note="NNAPI может использовать драйвер NPU/GPU, но конкретный чип не определяется. Неподдерживаемые операции остаются на CPU.";
        else note="Все графы рассчитываются на CPU.";
        if(speech.isLoaded()&&engineReport!=null&&engineReport.mode==selectedMode){
            String provider=engineReport.provider;
            if(provider.equals("CPU")&&selectedMode!=SpeechHost.CPU)note+="\nПоследняя проверка: резервный CPU.";
            else if(provider.startsWith("VULKAN"))note+="\nПоследняя проверка: Vulkan.";
            else if(provider.startsWith("NNAPI"))note+="\nПоследняя проверка: NNAPI.";
        }
        if(speech.vulkanBlocked())note+="\nVulkan временно заблокирован: предыдущий запрос не завершился либо защитный маркер недоступен. Для явного повтора выберите CPU, затем Vulkan.";
        acceleratorNote.setText(note);
    }
    private void updateSettings() {
        if (quality == null || speed == null || cpu == null) return;
        int pct=(cpu.getProgress()+1)*10;
        qualityLabel.setText("Качество · " + (quality.getProgress()+5) + " шагов");
        speedLabel.setText(String.format(Locale.forLanguageTag("ru"), "Скорость · %.2f×", (speed.getProgress()+80)/100f));
        cpuLabel.setText("CPU: " + pct + "% (~" + threadsForPercent(pct) + " из " + Math.min(8, Math.max(1, Runtime.getRuntime().availableProcessors())) + " доступных потоков движка)");
    }
    private void save() {
        if (quality==null||speed==null||cpu==null||voice.getSelectedItem()==null) return;
        prefs.edit().putString("voice",voice.getSelectedItem().toString().toLowerCase(Locale.ROOT))
                .putInt("steps",quality.getProgress()+5).putFloat("speed",(speed.getProgress()+80)/100f)
                .putInt("cpu_percent",(cpu.getProgress()+1)*10).apply();
    }
    private void refreshButtons(){
        boolean ready=model.isReady(), downloading=DownloadService.snapshot().active();
        boolean warming=speech.isWarming(),unloading=speech.isUnloading(),external=speech.isBusy()&&!warming&&!busy;
        boolean occupied=busy||downloading||external||unloading;
        download.setEnabled(!occupied&&!warming&&!ready);download.setVisibility(ready?View.GONE:View.VISIBLE);
        speak.setText(busy?(localPlaying?"Остановить":"Остановить тест"):"Озвучить и воспроизвести");
        speak.setEnabled(busy&&!cancelled.get() || !occupied&&ready&&input.length()>0&&!input.getText().toString().trim().isEmpty());
        unload.setEnabled(!occupied&&!warming&&speech.isLoaded());test.setEnabled(!occupied&&ready);
        stop.setEnabled(downloading);stop.setVisibility(downloading?View.VISIBLE:View.GONE);
        diagnosticStop.setEnabled(busy&&!cancelled.get()||downloading);
        voice.setEnabled(!occupied);quality.setEnabled(!occupied);speed.setEnabled(!occupied);input.setEnabled(!occupied);
        cpu.setEnabled(!occupied&&!warming);accelerator.setEnabled(!occupied&&!warming);memoryPolicy.setEnabled(!occupied&&!warming);
        modelShortcut.setVisibility(ready?View.GONE:View.VISIBLE);
        settingsButton.setEnabled(true);
    }
    private void refreshModel(){
        DownloadService.Snapshot d=DownloadService.snapshot();
        if(d.active()){
            String m=String.format(Locale.forLanguageTag("ru"),"Загрузка модели · %.1f / %.1f МБ",d.loaded/1_000_000.0,d.total/1_000_000.0);
            modelStatus.setText(m+"\n"+d.file);homeModelStatus.setText(m);return;
        }
        boolean ready=model.isReady();
        String shortStatus=!ready?"Модель не установлена":speech.isUnloading()?"Выгружается…":speech.isWarming()
                ?"Модель готовится…":speech.isLoaded()?"Движок в памяти":"Модель установлена";
        if(ready&&speech.isIdleUnloaded()&&!speech.isBusy()) {
            shortStatus="Модель выгружена после простоя. Загрузится при следующей озвучке.";
            engineReport=null;
        }
        if(ready&&speech.paused()&&!speech.isBusy())shortStatus=speech.recoveryNotice();
        modelStatus.setText(shortStatus+(!ready?String.format(Locale.forLanguageTag("ru")," · %.1f МБ для загрузки",model.downloadBytes()/1_000_000.0):"\nОзвучивание без интернета."));
        homeModelStatus.setText(shortStatus);homeModelStatus.setTextColor(ready&&!speech.isWarming()&&!speech.isUnloading()?SUCCESS:MUTED);
    }
    private void setStatus(String message){status.setText(message);if(settingsStatus!=null)settingsStatus.setText(message);if(diagnosticStatus!=null)diagnosticStatus.setText(message);}
    private boolean begin(String message){
        if(busy||destroyed||DownloadService.snapshot().active()||speech.isUnloading()||(speech.isBusy()&&!speech.isWarming()))return false;
        busy=true;cancelled.set(false);setStatus(message);refreshButtons();return true;
    }
    private void finish(String message){
        if(destroyed)return;busy=false;localPlaying=false;setStatus(message);
        refreshButtons();refreshModel();refreshDiagnostics();refreshAcceleratorNote();
    }
    private void post(Runnable action){ui.post(()->{if(!destroyed)action.run();});}
    private void refreshDownload(){
        DownloadService.Snapshot d=DownloadService.snapshot();
        if(d!=previousDownload){
            previousDownload=d;
            if(d.active()){
                progress.setVisibility(View.VISIBLE);progress.setProgress(d.total>0?(int)Math.max(0,Math.min(1000,d.loaded*1000.0/d.total)):0);
                setStatus(d.message);
            }else{
                progress.setVisibility(View.GONE);
                if(d.state!=DownloadService.IDLE&&!busy) setStatus(d.message);
            }
        }
        boolean ready=model.isReady();if(ready!=readyBefore){readyBefore=ready;warmingRequested=false;}
        refreshModel();refreshButtons();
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
        cancelled.set(true); setStatus("Останавливается…");refreshButtons();
        synchronized(audioLock) { AudioTrack active=track; if(active!=null) try { active.pause(); } catch(IllegalStateException ignored) {} }
        // Non-blocking writer sees cancellation; owner thread releases AudioTrack.
    }
    private void unload(){
        if(!speech.isLoaded()||speech.isBusy()||speech.isUnloading()||busy)return;
        manualUnload=true;warmingRequested=true;warmScheduled=false;ui.removeCallbacks(changeWarm);
        waitingUnload=true;setStatus("Выгружается…");
        try{speech.unload();}catch(RuntimeException|LinkageError failure){waitingUnload=false;setStatus("Не удалось начать выгрузку модели");}
        refreshButtons();refreshModel();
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
    private static String seconds(long elapsedMs) {
        return elapsedMs<0?"—":String.format(Locale.forLanguageTag("ru"),"%.2f с",elapsedMs/1000.0);
    }
    private static int inputWordCount(String value) {
        java.util.regex.Matcher m=java.util.regex.Pattern.compile("[\\p{L}\\p{N}]+(?:[-’'][\\p{L}\\p{N}]+)*").matcher(value);
        int n=0;while(m.find())n++;return n;
    }
    /** Sum measured native calculation stages, not total_us (which may include waiting for PCM output). */
    private static long measuredComputeUs(SpeechHost.RunReport r) {
        if(r==null||r.stages==null)return -1;
        String[] keys={"voice_us","norm_us","g2p_us","dp_us","encoder_us","ve_us","vocoder_us"};
        long sum=0;
        for(String key:keys){
            String token=null;for(String item:r.stages.encoded.split(";"))if(item.startsWith(key+"=")){token=item;break;}
            if(token==null)return -1;
            try{long n=Long.parseLong(token.substring(key.length()+1));if(n<0)return -1;sum+=n;}
            catch(NumberFormatException e){return -1;}
        }
        return sum>0?sum:-1;
    }
    private void resetStats(boolean silent) {
        statStart.setText(silent?"Без звука":"—");statWords.setText("—");statPcm.setText("Первый PCM: —");
        statPace.setText("Темп генерации: измеряется…");statPace.setTextColor(NAVY);
        statsHint.setText(silent?"Тихий тест контрольного текста: вывод в динамик не измеряется.":
                "Старт — возврат AudioTrack.play(), не измерение звука у динамика.");
    }
    private void completedStats(SpeechHost.RunReport report,int words,long frames,boolean silent,int underruns,boolean success) {
        long us=success?measuredComputeUs(report):-1;
        if(us>0&&frames>0){
            double compute=us/1_000_000.0,audio=frames/(double)RATE,ratio=audio/compute;
            statWords.setText(String.format(Locale.forLanguageTag("ru"),"%.1f",words/compute));
            statPace.setText(String.format(Locale.forLanguageTag("ru"),"Расчёт: ×%.2f реального времени",ratio));
            statPace.setTextColor(ratio>=1?SUCCESS:WARN);
            String pace=ratio>=1?"В среднем расчёт успевает за чтением.":"В среднем расчёт медленнее чтения.";
            if(!silent&&underruns>=0)pace+=" Недогрузок аудиобуфера: "+underruns+".";
            statsHint.setText(pace+(silent?" Тихий тест, звук не выводился.":" Старт отмечает play(), не слышимое слово.")
                    +" Слов/с — по словам исходного текста и измеренным этапам расчёта, без загрузки модели.");
        }else{
            statPace.setText(success?"Темп генерации: нет данных этапов":"Темп генерации: нет полного результата");
            statPace.setTextColor(MUTED);
            statsHint.setText(silent?"Тихий тест: нет измерения звука.":"Старт — возврат AudioTrack.play(), не измерение звука у динамика.");
        }
    }
    private void executeSpeech(Runnable task) {
        Runnable release=speech.reserveSpeech();
        try {
            worker.execute(()->{
                try { task.run(); } finally { release.run(); }
            });
        } catch(RuntimeException|Error failure) {
            release.run();
            throw failure;
        }
    }
    private void synthesize(boolean sample) {
        String text=sample?SAMPLE:input.getText().toString().trim();
        if(text.isEmpty()){setStatus("Введите текст для озвучивания");return;}
        if(!model.isReady())return;
        localPlaying=!sample;
        if(!begin(speech.isWarming()?"Движок готовится…":"Начинается синтез…")){localPlaying=false;return;}
        manualUnload=false;warmingRequested=true;resetStats(sample);save();
        final long requestStart=SystemClock.elapsedRealtime();
        final int words=inputWordCount(text);
        final String selected=voice.getSelectedItem().toString().toLowerCase(Locale.ROOT);
        final int n=quality.getProgress()+5, th=threadsForPercent((cpu.getProgress()+1)*10);
        final float pace=(speed.getProgress()+80)/100f;
        final int useMode=SpeechHost.safeMode(accelerator.getSelectedItemPosition());
        executeSpeech(()->{
            long id=diagnostics.beginTest(sample,false,selected,n,pace,th,useMode);
            final SpeechHost.RunReport[] runReport={new SpeechHost.RunReport(useMode,"UNKNOWN","not_run","","",-1)};
            final long[] frames={0};final boolean[] started={false};
            AudioTrack a=null;String result="Синтез завершён";boolean complete=false;int underruns=-1;
            try{
                if(cancelled.get())throw new InterruptedException();
                if(!sample){a=newTrack();synchronized(audioLock){track=a;}}final AudioTrack p=a;
                boolean ok=speech.speak(text,selected,n,pace,th,useMode,()->cancelled.get()||destroyed,r->{runReport[0]=r;diagnostics.provider(id,r);},pcm->{
                    if(cancelled.get()||destroyed)return false;
                    if(pcm==null||pcm.length==0)return true;
                    int offset=0;
                    if(!started[0]){
                        started[0]=true;diagnostics.firstPcm(id);
                        long pcmMs=SystemClock.elapsedRealtime()-requestStart;
                        post(()->statPcm.setText("Первый PCM: "+seconds(pcmMs)));
                        if(!sample){
                            offset=startPlayback(p,pcm,id);if(offset<0)return false;
                            long startMs=SystemClock.elapsedRealtime()-requestStart;
                            post(()->{statStart.setText(seconds(startMs));setStatus("Воспроизводится…");});
                        }
                    }
                    if(!sample&&!writePcm(p,pcm,offset,id))return false;
                    frames[0]+=pcm.length;return true;
                });
                if(cancelled.get()||destroyed)throw new InterruptedException();
                if(!ok||!started[0]){diagnostics.failTest(id,"busy");result="Движок занят или не вернул звук";}
                else{
                    diagnostics.synthesisEnded(id);
                    complete=true;
                    // AudioTrack can still have buffered samples after generation.
                    if(!sample){
                        long pending=Math.max(0,frames[0]-Integer.toUnsignedLong(p.getPlaybackHeadPosition()));
                        long deadline=SystemClock.elapsedRealtime()+Math.min(10000L,Math.max(5000L,pending*1000L/RATE+2000L));
                        while(!cancelled.get()&&!destroyed&&Integer.toUnsignedLong(p.getPlaybackHeadPosition())<frames[0]&&SystemClock.elapsedRealtime()<deadline)SystemClock.sleep(30);
                        if(cancelled.get()||destroyed){result="Остановлено";complete=false;}
                        else if(Integer.toUnsignedLong(p.getPlaybackHeadPosition())<frames[0])result="Аудиовывод не завершился";
                        underruns=p.getUnderrunCount();diagnostics.underruns(id,underruns);
                    }else result="Тихий тест завершён";
                    if(cancelled.get()||destroyed)diagnostics.failTest(id,"cancelled");else diagnostics.finishTest(id,frames[0],RATE);
                }
            }catch(InterruptedException e){if(a!=null)try{diagnostics.underruns(id,a.getUnderrunCount());}catch(RuntimeException ignored){}diagnostics.failTest(id,"cancelled");result="Остановлено";complete=false;}
            catch(Exception|LinkageError e){if(a!=null)try{diagnostics.underruns(id,a.getUnderrunCount());}catch(RuntimeException ignored){}
                diagnostics.failTest(id,cancelled.get()?"cancelled":"audio");result=cancelled.get()?"Остановлено":started[0]?"Синтез прерван после начала PCM":"Ошибка синтеза или аудиовывода";complete=false;
            }finally{
                synchronized(audioLock){track=null;if(a!=null){try{a.pause();a.flush();}catch(Exception ignored){}a.release();}}
                final String message=result;final boolean success=complete;final int gaps=underruns;
                post(()->{engineReport=runReport[0];finish(message);completedStats(runReport[0],words,frames[0],sample,gaps,success);
                    diagnosticStatus.setText(message+"\n"+runReport[0].summary());});
            }
        });
    }
    private void refreshDiagnostics() { if(diagnosticsVisible && !destroyed) diagnosticText.setText(speech.memoryStatus()+"\n"+diagnostics.currentStats()); }
    private final Runnable tick=new Runnable(){public void run(){if(resumed&&!destroyed){
        refreshDownload();refreshDiagnostics();refreshAcceleratorNote();
        if(manualUnload&&!speech.isManualUnloaded()&&speech.isLoaded())manualUnload=false;
        if(waitingUnload&&!speech.isUnloading()){
            waitingUnload=false;if(!speech.isLoaded())engineReport=null;setStatus(speech.isLoaded()?"Не удалось выгрузить модель":"Модель выгружена из памяти");refreshButtons();refreshModel();
        }
        maybeWarm(false);ui.postDelayed(this,500);
    }}};
    private void chooseExport() {
        Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT);i.setType("text/plain");i.addCategory(Intent.CATEGORY_OPENABLE);i.putExtra(Intent.EXTRA_TITLE,"BlueVoice-diagnostics.txt");startActivityForResult(i,EXPORT_REQUEST);
    }
    @Override protected void onActivityResult(int requestCode,int resultCode,Intent data) {
        super.onActivityResult(requestCode,resultCode,data);
        if(!uiReady||requestCode!=EXPORT_REQUEST||resultCode!=RESULT_OK||data==null||data.getData()==null)return;
        Uri uri=data.getData();
        worker.execute(() -> {
            try(OutputStream out=getContentResolver().openOutputStream(uri,"wt")) {
                if(out==null)throw new IllegalStateException();out.write(diagnostics.exportText().getBytes(StandardCharsets.UTF_8));
                post(() -> android.widget.Toast.makeText(this,"Журнал сохранён",android.widget.Toast.LENGTH_SHORT).show());
            } catch(Exception e){post(() -> android.widget.Toast.makeText(this,"Ошибка сохранения журнала",android.widget.Toast.LENGTH_SHORT).show());}
        });
    }
    @Override protected void onStart() { super.onStart(); if(uiReady)diagnostics.start(); }
    @Override protected void onResume() { super.onResume(); if(!uiReady)return; speech.checkIdleDeadline(); resumed=true;warmingRequested=false;ui.removeCallbacks(tick);ui.post(tick);refreshModel();refreshDownload();refreshButtons(); }
    @Override protected void onPause() { resumed=false;warmScheduled=false;ui.removeCallbacks(tick);ui.removeCallbacks(changeWarm);super.onPause(); }
    @Override protected void onStop() { requestStopLocal();if(uiReady)diagnostics.stop();super.onStop(); }
    @Override protected void onDestroy() {
        requestStopLocal();destroyed=true;ui.removeCallbacksAndMessages(null);
        worker.shutdown();super.onDestroy();
    }
}
