"""Generate the signed-in-APK allowlist from BlueV3's official model manifest. Usage: python scripts/pin-manifest.py upstream-MANIFEST.json"""
import sys,json,pathlib
LOCK='e9fbcd90b01e0f265c176ce00533bb14fc329944'
data=json.load(open(sys.argv[1]))
assert data['step']==702000 and data['git']['polyg2p_commit']=='cbb613499adcda2d3039861c7d347c902e60fbd0'
out=[]
for x in data['files']:
 p=x['path']
 if p.startswith('onnx_plain/') and p.split('/')[-1] in ('vocoder.onnx','duration_predictor_style.onnx','text_encoder.onnx','vector_estimator.onnx','tts.json','vocab.json'): dest=p.split('/')[-1]
 elif p.startswith('voices/') and p.endswith('.json') and p.count('/')==1: dest=p
 elif p.startswith('frontend/polyg2p_data/'): dest='polyg2p/'+p.split('/')[-1]
 elif p in ('LICENSE.OpenRAIL-M','LICENSES.md'): dest=p
 else: continue
 out.append(dict(path=p,dest=dest,bytes=x['bytes'],sha256=x['sha256']))
assert len(out)==35,(len(out),out)
dest=pathlib.Path(__file__).resolve().parents[1]/'src/main/assets/model.json'
dest.write_text(json.dumps(dict(model='BlueV3 3.0.1',revision=LOCK,files=out),indent=2)+'\n')
print(f"{len(out)} files; {sum(x['bytes'] for x in out)} bytes")
