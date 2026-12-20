#!/usr/bin/env python3
"""Prepare pinned upstream sources for CPU/opt-in NNAPI Android; do not edit upstream."""
from pathlib import Path
import shutil, subprocess
here=Path(__file__).resolve().parent
up=here.parent.parent/'upstream'/'MamboTTS'
commit='30db70df89c540d646bd829695447003b2392ac5'
assert subprocess.check_output(['git','-C',str(up),'rev-parse','HEAD'],text=True).strip()==commit
root=here/'prepared'
for name in ['blue-rs','renikud-plus-rs']:
    dest=root/name
    (dest/'src').mkdir(parents=True,exist_ok=True)
    source=up/'crates'/name
    for file in (source/'src').glob('*.rs'):
        if name=='blue-rs' and file.name in ('gpu_flow.rs','gpu_verdict.rs','ve_gpu.rs','ve_worker.rs','clone.rs'): continue
        shutil.copyfile(file,dest/'src'/file.name)
    cargo=(source/'Cargo.toml').read_text()
    if name=='blue-rs':
        cargo='\n'.join(line for line in cargo.splitlines() if not line.startswith(('bluetts-engine =','bytemuck =','pollster =','symphonia =')))
    cargo=cargo.replace('features = ["ndarray"]','default-features = false, features = ["std", "ndarray", "load-dynamic"]')
    (dest/'Cargo.toml').write_text(cargo+'\n')
lib=root/'blue-rs'/'src'/'lib.rs'
s=lib.read_text()
for mod in ['clone','gpu_flow','gpu_verdict','ve_gpu','ve_worker']:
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
lib.write_text(s)
