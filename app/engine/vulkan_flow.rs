//! Opt-in Android Vulkan estimator. Only a hardware adapter which passes the
//! upstream two-input golden check can be selected. No CPU/NNAPI behavior changes.
use std::{path::Path,panic::{catch_unwind,AssertUnwindSafe},sync::atomic::{AtomicBool,Ordering}};
use ndarray::Array3;
use crate::ve_gpu::{GpuVectorEstimator,Opened};

static REQUESTED:AtomicBool=AtomicBool::new(false);
pub fn configure(requested:bool){REQUESTED.store(requested,Ordering::Relaxed);}
pub struct VulkanFlow{engine:Option<GpuVectorEstimator>,requested:bool,reason:&'static str,adapter:String,flows:u64}
impl VulkanFlow{
    pub fn open(dir:&Path)->Self{
        let requested=REQUESTED.load(Ordering::Relaxed);
        let mut me=Self{engine:None,requested,reason:"not_requested",adapter:String::new(),flows:0};
        if !requested{return me;}
        if !cfg!(target_os="android"){me.reason="gpu_unsupported_device";return me;}
        let path=dir.join(crate::FP32_VECTOR_ESTIMATOR);
        if !path.is_file(){me.reason="gpu_model_missing";return me;}
        let opened=catch_unwind(AssertUnwindSafe(||GpuVectorEstimator::open_backend(&path,"vulkan",&mut |_|true,false)));
        match opened{
            Ok(Ok(Opened::Ready(engine)))=>{
                me.adapter=engine.adapter().chars().take(96).map(|c|if c.is_ascii_alphanumeric()||" ._()-".contains(c){c}else{'_'}).collect();
                me.reason="none";me.engine=Some(engine);
            },
            Ok(Ok(_))=>me.reason="gpu_no_adapter",
            Ok(Err(err))=>{me.reason=if format!("{err:#}").contains("self-check"){"gpu_selfcheck_failed"}else{"gpu_open_failed"};},
            Err(_)=>me.reason="gpu_open_failed",
        }
        me
    }
    /// GPU uses an independent copy of the input; never mutates the caller's
    /// latent on failure. ORT can therefore restart this chunk's flow at step 0.
    #[allow(clippy::too_many_arguments)]
    pub fn flow(&mut self,text_emb:&Array3<f32>,text_mask:&Array3<f32>,style:&Array3<f32>,latent_mask:&Array3<f32>,initial:&Array3<f32>,steps:usize,cfg:f32)->Option<Array3<f32>>{
        let engine=self.engine.as_mut()?;
        let flat=|a:&Array3<f32>|a.iter().copied().collect::<Vec<_>>();
        let result=catch_unwind(AssertUnwindSafe(||engine.flow(&flat(text_emb),&flat(text_mask),&flat(style),&flat(latent_mask),&flat(initial),steps,cfg)));
        if let Ok(Ok(latent))=result{
            if let Ok(output)=Array3::from_shape_vec(initial.raw_dim(),latent){
                self.flows=self.flows.saturating_add(1);return Some(output);
            }
        }
        self.reason="gpu_runtime_failed";
        // A recoverable Rust/device failure must not prevent CPU fallback.
        let failed=self.engine.take();let _=catch_unwind(AssertUnwindSafe(||drop(failed)));
        None
    }
    pub fn report(&self,cpu:(String,String,String))->(String,String,String){
        if !self.requested{return cpu;}
        let (provider,reason,vec_detail)=if self.engine.is_some(){
            if self.flows==0{("VULKAN_PENDING","pending","VULKAN_PENDING(pending)".to_owned())}
            else{("VULKAN_MIXED","none",format!("VULKAN(flow={})",self.flows))}
        }else{("CPU",self.reason,format!("CPU({})",self.reason))};
        let details=format!("duration:CPU(not_requested); text_encoder:CPU(not_requested); vector_estimator:{vec_detail}; vocoder:CPU(not_requested)");
        (provider.to_owned(),reason.to_owned(),details)
    }
    pub fn details(&self)->String{
        if self.adapter.is_empty(){String::new()}else{format!("Vulkan|{}|golden=pass|flows={}",self.adapter,self.flows)}
    }
}
