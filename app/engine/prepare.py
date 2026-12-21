#!/usr/bin/env python3
"""Prepare pinned upstream sources for CPU/opt-in NNAPI/Vulkan Android; do not edit upstream."""
from pathlib import Path
import shutil, subprocess, hashlib
here=Path(__file__).resolve().parent
up=here.parent.parent/'upstream'/'MamboTTS'
commit='30db70df89c540d646bd829695447003b2392ac5'
assert subprocess.check_output(['git','-C',str(up),'rev-parse','HEAD'],text=True).strip()==commit
root=here/'prepared'
for name in ['blue-rs','renikud-plus-rs','bluetts-engine']:
    dest=root/name
    (dest/'src').mkdir(parents=True,exist_ok=True)
    source=up/'crates'/name
    for file in (source/'src').glob('*.rs'):
        if name=='blue-rs' and file.name in ('gpu_flow.rs','gpu_verdict.rs','ve_worker.rs','clone.rs'): continue
        shutil.copyfile(file,dest/'src'/file.name)
    cargo=(source/'Cargo.toml').read_text()
    if name=='bluetts-engine':
        (dest/'selfcheck').mkdir(exist_ok=True)
        golden=source/'selfcheck'/'golden.bin'
        assert hashlib.sha256(golden.read_bytes()).hexdigest()=='0c1760083d882693ec29f629d1689f411c61fd34cfa827e860242f479f134bdc'
        shutil.copyfile(golden,dest/'selfcheck'/'golden.bin')
        # Android readback surfaces recoverable timeout instead of waiting forever.
        ep=dest/'src'/'engine.rs'
        e=ep.read_text()
        a=e.index('pub async fn map_read(')
        b=e.index('    #[cfg(target_arch = "wasm32")]',a)
        e=e[:a]+e[a:b].replace('    let _ = device.poll(wgpu::PollType::wait_indefinitely());','    if let Err(err)=device.poll(wgpu::PollType::Wait { submission_index:None, timeout:Some(std::time::Duration::from_secs(60)) }) { staging.destroy(); return Err(format!("GPU readback: {err}")); }')+e[b:]
        ep.write_text(e)
    if name=='blue-rs':
        cargo='\n'.join(line for line in cargo.splitlines() if not line.startswith(('bytemuck =','symphonia =')))
    cargo=cargo.replace('features = ["ndarray"]','default-features = false, features = ["std", "ndarray", "load-dynamic"]')
    (dest/'Cargo.toml').write_text(cargo+'\n')
lib=root/'blue-rs'/'src'/'lib.rs'
s=lib.read_text()
for mod in ['clone','gpu_flow','gpu_verdict','ve_worker']:
    s=s.replace(f'pub mod {mod};\n','')
a=s.index('    /// The site\'s Rust engine for the flow')
b=s.index('\n}',a)
s=s[:a]+s[b:]
a=s.index('    pub fn from_dir(dir:')
b=s.index('        let dir = dir.as_ref();',a)
s=s[:a]+'''    pub fn from_dir(dir: impl AsRef<Path>) -> Result<Self> {
        Self::from_dir_with_precision(dir, PrecisionSetting::from_env())
    }
    pub fn from_dir_with_precision(dir: impl AsRef<Path>, precision: PrecisionSetting) -> Result<Self> {
'''+s[b:]
a=s.index('        // The GPU engine runs the float32 graph')
b=s.index('        Ok(Self {',a)
s=s[:a]+s[b:]
s=s.replace('            gpu: None,\n            gpu_opening,\n','')
a=s.index('    /// Takes over the GPU engine')
b=s.index('    pub fn sample_rate',a)
s=s[:a]+s[b:]
a=s.index('    /// Where the flow runs: the GPU adapter')
b=s.index('    /// The vector estimator graph ONNX Runtime runs',a)
s=s[:a]+s[b:]
a=s.index('        // The site\'s engine runs the whole flow')
b=s.index('        // One Euler step a run',a)
s=s[:a]+s[b:]
s=s.replace('for step in (0..opts.total_step).filter(|_| !gpu_done) {','for step in 0..opts.total_step {')
s=s.replace('fn ort_threads() -> usize {\n', '''static ANDROID_THREADS: std::sync::atomic::AtomicUsize = std::sync::atomic::AtomicUsize::new(0);
pub fn set_android_threads(threads: usize) {
    ANDROID_THREADS.store(threads.clamp(1,8), std::sync::atomic::Ordering::Relaxed);
}
fn ort_threads() -> usize {
    let n = ANDROID_THREADS.load(std::sync::atomic::Ordering::Relaxed);
    if n > 0 { return n; }
''')
i=s.find('\n#[cfg(test)]\nmod tests')
if i!=-1: s=s[:i]+'\n'
# Replace only the four BlueV3 graph sessions by a guarded wrapper. Other
# upstream consumers (DurationModel, RenikudPlus) keep the original CPU loader.
shutil.copyfile(here/'graph_session.rs',root/'blue-rs'/'src'/'graph_session.rs')
s=s.replace('pub mod handling;','pub mod handling;\nmod graph_session;\nuse graph_session::GraphSession;\npub use graph_session::configure as set_android_accelerator;')
for graph in ('dp','text_encoder','vector_estimator','vocoder'):
    s=s.replace(f'    {graph}: Session,',f'    {graph}: GraphSession,')
s=s.replace('Result<(Session, Precision)>','Result<(GraphSession, Precision)>').replace('|session: Session, path: &Path| -> Result<Session>','|session: GraphSession, path: &Path| -> Result<GraphSession>')
a=s.index('fn load_vector_estimator('); b=s.index('/// Whether to open the GPU flow engine',a)
s=s[:a]+s[a:b].replace('load_session(', 'load_graph(')+s[b:]
for graph in ('vocoder.onnx','duration_predictor_style.onnx','text_encoder.onnx'):
    s=s.replace(f'load_session(dir.join("{graph}"))', f'load_graph(dir.join("{graph}"))')
s=s.replace('    pub fn sample_rate(&self) -> u32 {', '''    pub fn accelerator_report(&self) -> (String,String,String) {
        graph_session::report([("duration",&self.dp),("text_encoder",&self.text_encoder),("vector_estimator",&self.vector_estimator),("vocoder",&self.vocoder)])
    }
    pub fn sample_rate(&self) -> u32 {''')
s=s.replace('fn load_session(path: impl AsRef<Path>) -> Result<Session> {','fn load_graph(path: impl AsRef<Path>) -> Result<GraphSession> { GraphSession::open(path,ort_threads()) }\n\nfn load_session(path: impl AsRef<Path>) -> Result<Session> {')
s=s.replace('let dur = self.dp.run(ort::inputs! {','let dur = self.dp.run_owned(ort::inputs! {')
s=s.replace('            })?;\n            output_vec_f32(&dur[0])?\n                .first()', '            },output_vec_f32)?;\n            dur.first()')
s=s.replace('let out = self.text_encoder.run(ort::inputs! {','self.text_encoder.run_owned(ort::inputs! {')
s=s.replace('            })?;\n            output_array3(&out[0])?\n        };','            },output_array3)?\n        };')
s=s.replace('let out = self.vector_estimator.run(ort::inputs! {','xt = self.vector_estimator.run_owned(ort::inputs! {')
s=s.replace('            })?;\n            xt = output_array3(&out[0])?;', '            },output_array3)?;')
s=s.replace('let wav = self.vocoder.run(ort::inputs! {','let wav = self.vocoder.run_owned(ort::inputs! {')
s=s.replace('        })?;\n        let wav = output_array3(&wav[0])?;', '        },output_array3)?;')
# Restore pinned upstream GPU estimator only (not desktop worker/verdict modules).
# Android hardware gate rejects CPU, unknown/virtual, and known software ICDs.
ve=root/'blue-rs'/'src'/'ve_gpu.rs'
g=ve.read_text()
g=g.replace('if info.device_type == wgpu::DeviceType::Cpu {', '''let label=format!("{} {} {}",info.name,info.driver,info.driver_info).to_ascii_lowercase();
        let software=["llvmpipe","lavapipe","swiftshader","software raster","softpipe","warp"].iter().any(|name|label.contains(name));
        if software || info.device_type == wgpu::DeviceType::Cpu || (cfg!(target_os="android") && !matches!(info.device_type,wgpu::DeviceType::IntegratedGpu|wgpu::DeviceType::DiscreteGpu)) {''')
ve.write_text(g)
shutil.copyfile(here/'vulkan_flow.rs',root/'blue-rs'/'src'/'vulkan_flow.rs')
s=s.replace('pub mod ve_gpu;','pub mod ve_gpu;\nmod vulkan_flow;\npub use vulkan_flow::configure as set_android_vulkan;')
s=s.replace('    last_chunks: Vec<ChunkInfo>,','    last_chunks: Vec<ChunkInfo>,\n    vulkan: vulkan_flow::VulkanFlow,')
s=s.replace('            last_chunks: Vec::new(),','            last_chunks: Vec::new(),\n            vulkan: vulkan_flow::VulkanFlow::open(dir),')
s=s.replace('        graph_session::report([("duration",&self.dp),("text_encoder",&self.text_encoder),("vector_estimator",&self.vector_estimator),("vocoder",&self.vocoder)])','        self.vulkan.report(graph_session::report([("duration",&self.dp),("text_encoder",&self.text_encoder),("vector_estimator",&self.vector_estimator),("vocoder",&self.vocoder)]))')
s=s.replace('    pub fn sample_rate(&self) -> u32 {','    pub fn vulkan_details(&self) -> String { self.vulkan.details() }\n    pub fn sample_rate(&self) -> u32 {')
s=s.replace('        // One Euler step a run, with both guidance branches inside the graph.\n        for step in 0..opts.total_step {', '''        // Try the same FP32 upstream flow on the physical Vulkan adapter. The
        // CPU starts from the original latent when GPU failed or isn't requested.
        let gpu_done = if let Some(output)=self.vulkan.flow(&text_emb,&text_mask,&style.ttl,&latent_mask,&xt,opts.total_step,opts.cfg_scale){
            xt=output;true
        }else{false};
        // One Euler step a run, with both guidance branches inside the graph.
        for step in (0..opts.total_step).filter(|_| !gpu_done) {''')
# Timers observe existing calls without changing tokens, stage ordering or PCM.
shutil.copyfile(here/'stage_timings.rs',root/'blue-rs'/'src'/'stage_timings.rs')
s=s.replace('pub mod handling;','pub mod handling;\npub mod stage_timings;')
a=s.index('pub fn stream_text_chunks(')
s=s[:a]+s[a:].replace('let prepared = phonemizer.prepare(text, language);','let prepared = stage_timings::measure(6,||phonemizer.prepare(text, language));',1).replace('phonemizer.phonemize_stream_unit(&prepared[start..end], language)?','stage_timings::measure(1,||phonemizer.phonemize_stream_unit(&prepared[start..end], language))?',1).replace('for unit in phonemizer.phonemize_units(&prepared, language)? {','for unit in stage_timings::measure(1,||phonemizer.phonemize_units(&prepared, language))? {',1)
s=s.replace('let raw_duration = {','let raw_duration = {\n            let _timer=stage_timings::timer(2);',1)
s=s.replace('let text_emb = {','let text_emb = {\n            let _timer=stage_timings::timer(3);',1)
s=s.replace('let gpu_done = if let Some(output)=','let ve_timer=stage_timings::timer(4);\n        let gpu_done = if let Some(output)=',1)
s=s.replace('        // The vocoder takes the normalised flow output as it is.','        drop(ve_timer);\n        // The vocoder takes the normalised flow output as it is.',1)
s=s.replace('let wav = self.vocoder.run_owned(ort::inputs! {','let vocoder_timer=stage_timings::timer(5);\n        let wav = self.vocoder.run_owned(ort::inputs! {',1)
s=s.replace('        // The full decoded length of the chunk: the release trims no edge.','        drop(vocoder_timer);\n        // The full decoded length of the chunk: the release trims no edge.',1)
lib.write_text(s)
