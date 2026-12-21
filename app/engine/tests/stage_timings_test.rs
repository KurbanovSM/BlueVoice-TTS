#[path="../stage_timings.rs"] mod stage_timings;
fn get(s:&str,key:&str)->i64 {s.split(';').find_map(|p|p.split_once('=').filter(|(k,_)|*k==key).map(|(_,v)|v.parse().unwrap())).unwrap()}
#[test] fn reset_first_totals_and_partial(){
 let empty=stage_timings::empty();assert_eq!(get(&empty,"first_total_us"),-1);assert_eq!(get(&empty,"chunks"),0);
 stage_timings::begin();stage_timings::measure(0,||());stage_timings::measure(1,||());stage_timings::chunk(17,8192);stage_timings::measure(4,||());stage_timings::chunk(21,16384);
 let result=stage_timings::finish();assert_eq!(get(&result,"first_tokens"),17);assert_eq!(get(&result,"first_samples"),8192);assert_eq!(get(&result,"chunks"),2);assert_eq!(get(&result,"first_ve_us"),-1);assert!(get(&result,"ve_us")>=0);assert!(get(&result,"total_us")>=get(&result,"first_total_us"));
 stage_timings::begin();stage_timings::measure(0,||());let result=stage_timings::finish();assert_eq!(get(&result,"chunks"),0);assert_eq!(get(&result,"first_total_us"),-1);assert_eq!(get(&result,"ve_us"),-1);assert!(get(&result,"voice_us")>=0);
}
