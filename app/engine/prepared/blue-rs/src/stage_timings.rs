//! Request-local synthetic timing counters; never retain user text or audio.
use std::{cell::RefCell,time::Instant};
const KEYS:[&str;7]=["voice","g2p","dp","encoder","ve","vocoder","norm"];
const ORDER:[usize;7]=[0,6,1,2,3,4,5];
struct Data{start:Option<Instant>,sum:[i64;7],first:[i64;7],first_total:i64,total:i64,tokens:i64,samples:i64,chunks:i64}
impl Data{fn empty()->Self{Self{start:None,sum:[-1;7],first:[-1;7],first_total:-1,total:-1,tokens:-1,samples:-1,chunks:0}}}
thread_local!{static DATA:RefCell<Data>=RefCell::new(Data::empty());}
fn micros(t:Instant)->i64{t.elapsed().as_micros().min(i64::MAX as u128) as i64}
pub fn begin(){DATA.with(|d|{let mut d=d.borrow_mut();*d=Data::empty();d.start=Some(Instant::now());});}
pub struct Timer(usize,Option<Instant>);
pub fn timer(i:usize)->Timer{Timer(i,DATA.with(|d|d.borrow().start.map(|_|Instant::now())))}
impl Drop for Timer{fn drop(&mut self){if let Some(t)=self.1{DATA.with(|d|{let mut d=d.borrow_mut();d.sum[self.0]=d.sum[self.0].max(0).saturating_add(micros(t));});}}}
pub fn measure<T>(i:usize,f:impl FnOnce()->T)->T{let _timer=timer(i);f()}
pub fn chunk(tokens:usize,samples:usize){DATA.with(|d|{let mut d=d.borrow_mut();if d.chunks==0{d.first=d.sum;d.first_total=d.start.map(micros).unwrap_or(-1);d.tokens=tokens as i64;d.samples=samples as i64;}d.chunks=d.chunks.saturating_add(1);});}
fn render(d:&Data)->String{let mut s="v=1".to_owned();for i in ORDER{let key=KEYS[i];s.push_str(&format!(";{key}_us={}",d.sum[i]));}for i in ORDER{let key=KEYS[i];s.push_str(&format!(";first_{key}_us={}",d.first[i]));}s.push_str(&format!(";first_total_us={};total_us={};first_tokens={};first_samples={};chunks={}",d.first_total,d.total,d.tokens,d.samples,d.chunks));s}
pub fn finish()->String{DATA.with(|d|{let mut d=d.borrow_mut();d.total=d.start.take().map(micros).unwrap_or(-1);render(&d)})}
pub fn empty()->String{render(&Data::empty())}
