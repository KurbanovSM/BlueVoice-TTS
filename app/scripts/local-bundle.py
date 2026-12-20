"""Package only shareable sources (never model weights, jars, native binaries or signing keys)."""
import sys,re,zipfile,pathlib
root=pathlib.Path(__file__).resolve().parents[1]
out=pathlib.Path(sys.argv[1]).absolute()
files=set()
for sub in ['src/main','engine/java','engine/src','engine/prepared','scripts']:
 for p in (root/sub).rglob('*'):
  if p.is_file():files.add(p)
for sub in ['README.md','TEST-RESULTS.md','engine/Cargo.toml','engine/Cargo.lock','engine/README.md','engine/prepare.py','build/build-apk.sh','build/build-native.sh','build/bootstrap.sh','build/README.md']: files.add(root/sub)
with zipfile.ZipFile(out,'w',compression=zipfile.ZIP_DEFLATED,compresslevel=7) as z:
 for p in sorted(files):
  if not p.is_file():continue
  name=str(p.relative_to(root))
  if p.name.startswith('.') or '__pycache__' in name or p.suffix.lower() in {'.apk','.so','.keystore','.jks','.onnx','.dex','.class','.jar','.pyc'}: raise ValueError(name)
  assert p.stat().st_size<4_000_000,name
  z.write(p,'BlueVoice/app/'+name)
 print(len(z.namelist()),'files')
with zipfile.ZipFile(out) as z:assert z.testzip() is None
