use std::{path::PathBuf, panic::{catch_unwind, AssertUnwindSafe}, sync::Mutex};
use anyhow::{bail, Context, Result};
use blue_rs::{BlueTts, SynthesisOptions, VoiceStyle, PrecisionSetting, phonemize::{Language, Phonemizer}};
use jni::{JNIEnv, objects::{JClass,JObject,JString,JValue}, sys::{jboolean,jfloat,jint,jlong,jstring,JNI_FALSE,JNI_TRUE}};

struct State { model: BlueTts, frontend: Phonemizer, root: PathBuf, timings:String }
static LOAD_LOCK: Mutex<()> = Mutex::new(());
fn report(env: &mut JNIEnv, error: impl std::fmt::Display) {
    if !env.exception_check().unwrap_or(true) {
        let _ = env.throw_new("java/lang/IllegalStateException", format!("BlueV3: {error}"));
    }
}
fn load(root: String, threads: jint, mode:jint) -> Result<State> {
    if !(1..=8).contains(&threads) { bail!("threads must be 1–8"); }
    if !(0..=2).contains(&mode){bail!("invalid engine mode");}
    let _guard = LOAD_LOCK.lock().map_err(|_| anyhow::anyhow!("engine loading mutex poisoned"))?;
    let _ = ort::init_from("libonnxruntime.so")?.with_name("BlueV3 Android").commit();
    blue_rs::set_android_threads(threads as usize);
    blue_rs::set_android_accelerator(mode==1);
    blue_rs::set_android_vulkan(mode==2);
    let root = PathBuf::from(root);
    let model = BlueTts::from_dir_with_precision(&root, PrecisionSetting::Int8)?;
    if model.model() != Some(blue_rs::RELEASE_MODEL) { bail!("expected model {}", blue_rs::RELEASE_MODEL); }
    if model.sample_rate() != 44100 { bail!("expected 44100 Hz model"); }
    let frontend = Phonemizer::open(None::<&std::path::Path>, Some(root.join("polyg2p")), Language::Russian)?;
    Ok(State { model, frontend, root, timings:blue_rs::stage_timings::empty() })
}
#[no_mangle]
pub extern "system" fn Java_ru_luna_bluetts_Engine_nativeLoad(mut env: JNIEnv, _: JClass, root: JString, threads: jint, mode:jint) -> jlong {
    match catch_unwind(AssertUnwindSafe(|| -> Result<State> { load(env.get_string(&root)?.into(), threads,mode) })) {
        Ok(Ok(state)) => Box::into_raw(Box::new(state)) as jlong,
        Ok(Err(err)) => { report(&mut env, format!("{err:#}")); 0 },
        Err(_) => { report(&mut env, "native panic while loading model"); 0 }
    }
}
#[no_mangle]
pub extern "system" fn Java_ru_luna_bluetts_Engine_nativeSynth(mut env: JNIEnv, _: JClass, handle: jlong, text: JString, voice: JString, steps: jint, speed: jfloat, callback: JObject) -> jboolean {
    blue_rs::stage_timings::begin();
    let result = catch_unwind(AssertUnwindSafe(|| -> Result<bool> {
        if handle == 0 { bail!("closed engine"); }
        if !(5..=16).contains(&steps) || !(0.5..=2.0).contains(&speed) { bail!("steps or speed out of range"); }
        let text: String = env.get_string(&text)?.into();
        let voice: String = env.get_string(&voice)?.into();
        if text.trim().is_empty() { bail!("text is empty"); }
        if voice.is_empty() || !voice.bytes().all(|c| c.is_ascii_alphanumeric() || c == b'_' || c == b'-') { bail!("invalid voice ID"); }
        // Java serializes all access to this handle and forbids reentrant calls.
        let state = unsafe { &mut *(handle as *mut State) };
        let style = blue_rs::stage_timings::measure(0,||VoiceStyle::from_json(state.root.join("voices").join(format!("{voice}.json"))))?;
        let opts = SynthesisOptions { lang: "ru".into(), total_step: steps as usize, cfg_scale: 4.0, speed: speed as f64 };
        let mut cancelled = false;
        let output = state.model.synthesize_text_streaming_with_info(&mut state.frontend, &text, &style, opts, |samples,info| {
            let pcm: Vec<i16> = samples.iter().map(|&s| (s.clamp(-1.0, 1.0) * 32767.0).round() as i16).collect();
            let array = env.new_short_array(i32::try_from(pcm.len()).context("PCM chunk too large")?)?;
            env.set_short_array_region(&array, 0, &pcm)?;
            blue_rs::stage_timings::chunk(info.tokens,pcm.len());
            let keep_going = env.call_method(&callback, "onChunk", "([S)Z", &[JValue::Object(array.as_ref())])?.z()?;
            env.delete_local_ref(array)?;
            if !keep_going { cancelled = true; bail!("cancelled"); }
            Ok(())
        });
        if cancelled { Ok(false) } else { output.map(|_| true) }
    }));
    let timings=blue_rs::stage_timings::finish();
    if handle!=0 { unsafe{(* (handle as *mut State)).timings=timings;} }
    match result {
        Ok(Ok(true)) => JNI_TRUE,
        Ok(Ok(false)) => JNI_FALSE,
        Ok(Err(err)) => { report(&mut env, format!("{err:#}")); JNI_FALSE },
        Err(_) => { report(&mut env, "native panic while synthesizing"); JNI_FALSE }
    }
}
#[no_mangle]
pub extern "system" fn Java_ru_luna_bluetts_Engine_nativeReport(mut env:JNIEnv,_:JClass,handle:jlong,field:jint)->jstring {
    match catch_unwind(AssertUnwindSafe(||->Result<jstring>{
        if handle==0{bail!("closed engine");}
        let state=unsafe{&*(handle as *const State)};
        let (provider,reason,details)=state.model.accelerator_report();
        let value=match field{0=>provider,1=>reason,2=>details,3=>state.model.vulkan_details(),4=>state.timings.clone(),_=>bail!("invalid report field")};
        Ok(env.new_string(value)?.into_raw())
    })){
        Ok(Ok(value))=>value,
        Ok(Err(err))=>{report(&mut env,format!("{err:#}"));std::ptr::null_mut()},
        Err(_)=>{report(&mut env,"native panic while reporting provider");std::ptr::null_mut()}
    }
}
#[no_mangle]
pub extern "system" fn Java_ru_luna_bluetts_Engine_nativeRelease(_: JNIEnv, _: JClass, handle: jlong) {
    if handle != 0 { let _ = catch_unwind(AssertUnwindSafe(|| unsafe { drop(Box::from_raw(handle as *mut State)) })); }
}
