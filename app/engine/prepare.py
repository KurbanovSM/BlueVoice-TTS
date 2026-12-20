#!/usr/bin/env python3
"""Prepare pinned upstream sources for CPU-only Android; do not edit upstream."""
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
lib.write_text(s)
