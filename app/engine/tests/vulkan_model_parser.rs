//! Verify real ONNX v3.0.1 graph layout using the exact upstream GPU parser, without any GPU.
#[path="../prepared/bluetts-engine/src/onnx.rs"] mod onnx;
#[path="../prepared/bluetts-engine/src/model.rs"] mod model;
fn main(){
    let path=std::env::args().nth(1).expect("path to verified vector_estimator.onnx");
    let bytes=std::fs::read(path).expect("read vector estimator");
    let graph=onnx::parse(bytes.as_slice()).expect("actual GPU parser");
    let layers=model::layers(&graph).expect("actual GPU layer topology");
    let frequencies=model::time_freqs(&graph).expect("actual GPU time frequencies");
    assert_eq!(frequencies.len(),32);assert!(frequencies.iter().all(|f|f.is_finite()));
    println!("PASS: parsed {} graph nodes, {} initializers, {} layers, {} finite time frequencies", graph.nodes.len(),graph.inits.len(),layers.len(),frequencies.len());
}
