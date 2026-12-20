//! Android-only opt-in NNAPI per ONNX graph. CPU defaults to the original builder.
use std::{borrow::Cow,path::{Path,PathBuf},fs,sync::atomic::{AtomicUsize,Ordering}};
use anyhow::{Result,Context,anyhow};
use ort::{ep::{ExecutionProvider,NNAPI},session::{Session,SessionInputValue,builder::{SessionBuilder,GraphOptimizationLevel}}};
use serde_json::Value;

static REQUESTED:AtomicUsize=AtomicUsize::new(0);
pub fn configure(requested:bool){REQUESTED.store(requested as usize,Ordering::Relaxed);}
fn requested()->bool{REQUESTED.load(Ordering::Relaxed)!=0}
#[cfg(target_os="android")]
fn supported()->bool{
    unsafe extern "C"{fn __system_property_get(name:*const std::ffi::c_char,value:*mut std::ffi::c_char)->std::ffi::c_int;}
    let mut value=[0 as std::ffi::c_char;92];
    let n=unsafe{__system_property_get(c"ro.build.version.sdk".as_ptr(),value.as_mut_ptr())};
    n>0&&unsafe{std::ffi::CStr::from_ptr(value.as_ptr())}.to_str().ok().and_then(|x|x.parse::<u32>().ok()).is_some_and(|x|x>=29)
}
#[cfg(not(target_os="android"))]
fn supported()->bool{false}
fn cpu_builder(threads:usize)->Result<SessionBuilder>{
    Ok(Session::builder().map_err(|e|anyhow!("{e}"))?
        .with_optimization_level(GraphOptimizationLevel::Level3).map_err(|e|anyhow!("{e}"))?
        .with_intra_threads(threads).map_err(|e|anyhow!("{e}"))?
        .with_inter_threads(1).map_err(|e|anyhow!("{e}"))?)
}
fn cpu(path:&Path,threads:usize)->Result<Session>{cpu_builder(threads)?.commit_from_file(path).map_err(|e|anyhow!("{e}")).with_context(||format!("load ONNX session {}",path.display()))}
fn nnapi(path:&Path,threads:usize)->Result<Session>{
    let ep=NNAPI::default().with_disable_cpu(true).with_fp16(false);
    if !ep.is_available()?{anyhow::bail!("NNAPI unavailable in ORT");}
    let stamp=std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?.as_nanos();
    let prefix=path.with_file_name(format!(".nnapi-{}-{stamp}",path.file_stem().and_then(|x|x.to_str()).unwrap_or("graph")));
    Ok(cpu_builder(threads)?.with_execution_providers([ep.build().error_on_failure()]).map_err(|e|anyhow!("{e}"))?
        .with_profiling(prefix).map_err(|e|anyhow!("{e}"))?.commit_from_file(path).map_err(|e|anyhow!("{e}"))?)
}
#[derive(Clone,Copy,Debug)]
enum Status{ Cpu(&'static str), Pending, Proven{nnapi:u64,cpu:u64} }
impl Status{
    fn name(self)->&'static str{match self{Self::Cpu(_)=>"CPU",Self::Pending=>"NNAPI_PENDING",Self::Proven{..}=>"NNAPI"}}
    fn reason(self)->&'static str{match self{Self::Cpu(reason)=>reason,Self::Pending=>"pending",Self::Proven{..}=>"none"}}
    fn accelerated(self)->bool{matches!(self,Self::Proven{..})}
    fn has_cpu(self)->bool{matches!(self,Self::Cpu(_)|Self::Proven{cpu:1..,..})}
}
pub struct GraphSession{session:Option<Session>,path:PathBuf,threads:usize,status:Status}
impl GraphSession{
    pub fn open(path:impl AsRef<Path>,threads:usize)->Result<Self>{
        let path=path.as_ref().to_path_buf();
        let (session,status)=if !requested(){(cpu(&path,threads)?,Status::Cpu("not_requested"))}
        else if !supported(){(cpu(&path,threads)?,Status::Cpu("unsupported_device"))}
        else{match nnapi(&path,threads){Ok(session)=>(session,Status::Pending),Err(_)=>(cpu(&path,threads)?,Status::Cpu("registration_failed"))}};
        Ok(Self{session:Some(session),path,threads,status})
    }
    pub fn inputs(&self)->&[ort::value::Outlet]{self.session.as_ref().expect("graph session").inputs()}
    fn fallback(&mut self,reason:&'static str)->Result<()>{
        if matches!(self.status,Status::Pending){let _=self.finish_profile();}
        self.session.take();self.status=Status::Cpu(reason);
        self.session=Some(cpu(&self.path,self.threads)?);Ok(())
    }
    fn finish_profile(&mut self)->Result<(u64,u64)>{
        let p=self.session.as_mut().expect("graph session").end_profiling()?;
        let raw=fs::read(&p);let _=fs::remove_file(&p);
        profile_counts(&raw?)
    }
    pub fn run_owned<T>(&mut self,inputs:Vec<(Cow<'_,str>,SessionInputValue<'_>)>,extract:impl Fn(&ort::value::DynValue)->Result<T>)->Result<T>{
        // Named input tensors are owned once. Borrow them for a retry with identical values.
        let run=|session:&mut Session|->Result<T>{
            let refs=inputs.iter().map(|(name,value)|(name.as_ref(),&**value)).collect::<Vec<_>>();
            let out=session.run(refs)?;extract(&out[0])
        };
        let result=run(self.session.as_mut().context("missing graph session")?);
        match self.status{
            Status::Cpu(_)=>result,
            Status::Pending=>match result{
                Ok(value)=>{
                    let counts=self.finish_profile();
                    // Profile already ended, don't call end_profiling again on fallback.
                    self.status=Status::Cpu("profile_failed");
                    match counts{
                        Ok((n,c)) if n>0=>{self.status=Status::Proven{nnapi:n,cpu:c};Ok(value)},
                        Ok(_)=>{self.fallback("no_nnapi_nodes")?;run(self.session.as_mut().context("missing CPU session")?)},
                        Err(_)=>{self.fallback("profile_failed")?;run(self.session.as_mut().context("missing CPU session")?)},
                    }
                },
                Err(_)=>{self.fallback("runtime_failed")?;run(self.session.as_mut().context("missing CPU session")?)},
            },
            Status::Proven{..}=>match result{
                Ok(value)=>Ok(value),
                Err(_)=>{self.fallback("runtime_failed")?;run(self.session.as_mut().context("missing CPU session")?)},
            },
        }
    }
}
// Drop pending profiles (e.g. user unloads before speech) and remove private trace files.
impl Drop for GraphSession{fn drop(&mut self){if matches!(self.status,Status::Pending){let _=self.finish_profile();}}}
fn profile_counts(bytes:&[u8])->Result<(u64,u64)>{
    let events:Value=serde_json::from_slice(bytes)?;
    let mut n=0;let mut c=0;
    for event in events.as_array().context("invalid ORT profile")?{
        if event["cat"].as_str()!=Some("Node"){continue;}
        match event["args"]["provider"].as_str(){Some("NnapiExecutionProvider")=>n+=1,Some("CPUExecutionProvider")=>c+=1,_=>{}}
    }
    Ok((n,c))
}
pub fn report(graphs:[(&str,&GraphSession);4])->(String,String,String){
    let statuses=graphs.iter().map(|(_,graph)|graph.status).collect::<Vec<_>>();
    let has_nnapi=statuses.iter().any(|s|s.accelerated());
    let pending=statuses.iter().any(|s|matches!(s,Status::Pending));
    let provider=if pending{"NNAPI_PENDING"}else if has_nnapi&&statuses.iter().any(|s|s.has_cpu()){"NNAPI_MIXED"}else if has_nnapi{"NNAPI"}else{"CPU"};
    let reason=if pending{"pending"}else{["runtime_failed","profile_failed","registration_failed","no_nnapi_nodes","unsupported_device","not_requested"].into_iter().find(|r|statuses.iter().any(|s|s.reason()==*r)).unwrap_or("none")};
    let details=graphs.iter().map(|(name,g)|match g.status{Status::Proven{nnapi,cpu}=>format!("{name}:NNAPI={nnapi},CPU={cpu}"),other=>format!("{name}:{}({})",other.name(),other.reason())}).collect::<Vec<_>>().join("; ");
    (provider.to_owned(),if has_nnapi&&reason!="none"&&reason!="pending"{format!("partial_{reason}")}else{reason.to_owned()},details)
}
