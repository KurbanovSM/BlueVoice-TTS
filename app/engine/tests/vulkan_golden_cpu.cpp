// Cross-check the pinned upstream embedded golden against the installed onnx_plain graph.
// This executes only the two upstream synthetic cases (one estimator step each) on CPU.
#include <onnxruntime_cxx_api.h>
#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <fstream>
#include <iostream>
#include <iomanip>
#include <vector>
float val(uint32_t seed,uint32_t i){uint32_t h=i*0x9E3779B1u^seed*0x85EBCA77u;h^=h>>16;h*=0x7FEB352Du;h^=h>>15;h*=0x846CA68Bu;h^=h>>16;return float(double(h)/4294967296.0*2.0-1.0);}
int main(int argc,char**argv){
 if(argc!=3){std::cerr<<"usage: golden_cpu vector_estimator.onnx golden.bin\n";return 2;}
 std::vector<float> golden(2304); std::ifstream in(argv[2],std::ios::binary);if(!in.read(reinterpret_cast<char*>(golden.data()),golden.size()*4)||in.peek()!=EOF){std::cerr<<"bad golden size\n";return 2;}
 Ort::Env env(ORT_LOGGING_LEVEL_WARNING,"GoldenCpu");Ort::SessionOptions opts;opts.SetIntraOpNumThreads(4);opts.SetInterOpNumThreads(1);opts.SetGraphOptimizationLevel(GraphOptimizationLevel::ORT_ENABLE_ALL);Ort::Session sess(env,argv[1],opts);
 Ort::AllocatorWithDefaultOptions allocator;auto output=sess.GetOutputNameAllocated(0,allocator);const char* outnames[]={output.get()};
 Ort::MemoryInfo mem=Ort::MemoryInfo::CreateCpu(OrtArenaAllocator,OrtMemTypeDefault);
 const char* names[]={"noisy_latent","text_emb","style_ttl","latent_mask","text_mask","current_step","total_step","cfg_scale"};
 size_t pos=0;double worst=0;
 for(auto shape:std::array<std::array<int,2>,2>{{{{12,5}},{{88,9}}}}){
  int t=shape[0],tt=shape[1];std::vector<float> x(144*t),emb(256*tt),style(50*256),lm(t),tm(tt,1);float step=3,total=8,cfg=4;
  for(int i=0;i<t;i++)lm[i]=i+2<t?1.f:0.f;
  for(int i=0;i<144*t;i++)x[i]=val(1,i)*lm[i%t];for(int i=0;i<256*tt;i++)emb[i]=val(2,i)*0.0625f;for(int i=0;i<50*256;i++)style[i]=val(4,i)*0.125f;
  auto tensor=[&](float* data,size_t n,std::initializer_list<int64_t> shape){return Ort::Value::CreateTensor<float>(mem,data,n,shape.begin(),shape.size());};
  std::vector<Ort::Value> args;args.emplace_back(tensor(x.data(),x.size(),{1,144,t}));args.emplace_back(tensor(emb.data(),emb.size(),{1,256,tt}));args.emplace_back(tensor(style.data(),style.size(),{1,50,256}));args.emplace_back(tensor(lm.data(),lm.size(),{1,1,t}));args.emplace_back(tensor(tm.data(),tm.size(),{1,1,tt}));args.emplace_back(tensor(&step,1,{1}));args.emplace_back(tensor(&total,1,{1}));args.emplace_back(tensor(&cfg,1,{1}));
  auto result=sess.Run(Ort::RunOptions{nullptr},names,args.data(),args.size(),outnames,1);auto y=result[0].GetTensorData<float>();if(result[0].GetTensorTypeAndShapeInfo().GetElementCount()!=size_t(144*t)){std::cerr<<"shape mismatch\n";return 2;}
  double maxdiff=0;auto compare=[&](float got){double diff=std::abs(double(got)-double(golden.at(pos++)));if(!std::isfinite(diff))throw std::runtime_error("nonfinite result");maxdiff=std::max(maxdiff,diff);};
  if(t==12){for(int i=0;i<144*t;i++)compare(y[i]);}else{for(int c=0;c<144;c++)for(int f:{0,1,44,85})compare(y[c*t+f]);}
  worst=std::max(worst,maxdiff);std::cout<<"case "<<t<<" frames / "<<tt<<" tokens maxAbsDiff="<<std::setprecision(10)<<maxdiff<<"\n";
 }
 std::cout<<"values="<<pos<<" maxAbsDiff="<<std::setprecision(10)<<worst<<" threshold=0.001 "<<(worst<=0.001?"PASS":"FAIL")<<"\n";return pos==golden.size()&&worst<=0.001?0:1;
}
