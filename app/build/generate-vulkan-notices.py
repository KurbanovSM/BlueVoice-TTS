#!/usr/bin/env python3
"""Build a deduplicated supplementary license notice from the actual locked Android target graph.
Run after cargo has populated its local registry. No internet access is required.
"""
from pathlib import Path
import hashlib, os, re, subprocess, tomllib

app = Path(__file__).resolve().parents[1]
tools = app.parent / "tools"
engine = app / "engine"
baseline = app / "src/main/assets/legal/Rust-third-party.txt"
output = app / "src/main/assets/legal/Vulkan-Notices.txt"
env = dict(os.environ, RUSTUP_HOME=str(tools / "rustup"), CARGO_HOME=str(tools / "cargo"))
cmd = [str(tools / "cargo/bin/cargo"), "+1.97.1", "tree", "--locked", "--offline",
       "--target", "aarch64-linux-android", "--edges", "normal,build", "--prefix", "none",
       "--format", "{p}"]
tree = subprocess.check_output(cmd, cwd=engine, env=env, text=True)
graph = set()
for line in tree.splitlines():
    m = re.match(r'^([\w-]+) v(\S+)', line)
    if m: graph.add(m.groups())
lock = tomllib.loads((engine / "Cargo.lock").read_text())
locked = {(p["name"], p["version"]): p for p in lock["package"]}
if not graph or not any(name.startswith("wgpu") for name, _ in graph):
    raise SystemExit("Vulkan wgpu target graph is not resolved")
baseline_text = baseline.read_text()
known_names = set(re.findall(r'^([\w-]+) (\S+) — ', baseline_text, flags=re.M))
known_hashes = set(re.findall(r'^====== #([0-9a-f]{16}) ======$', baseline_text, flags=re.M))
blocks = re.split(r'^====== #([0-9a-f]{16}) ======\s*\n', baseline_text, flags=re.M)
known_texts = {hashlib.sha256(blocks[i+1].rstrip().encode()).hexdigest()[:16]: blocks[i] for i in range(1,len(blocks)-1,2)}
registry = list((tools / "cargo/registry/src").glob("*"))
unique = {}
index = []
missing = []
for name, version in sorted(graph):
    pkg = locked[(name,version)]
    if (name,version) in known_names:
        continue
    source = pkg.get("source","")
    if name == "polyg2p" and source.startswith("git+"):
        index.append(f"{name} {version} — pinned {source} — see included LICENSE and NOTICE from the PolyG2P project.")
        continue
    if not source.startswith("registry+"):
        # The local Mambo source code uses the separately included upstream MIT notice.
        index.append(f"{name} {version} — local project or pinned MamboTTS source; see MamboTTS-MIT.txt and the source archive.")
        continue
    candidates = [p / f"{name}-{version}" for p in registry if (p / f"{name}-{version}").is_dir()]
    if not candidates:
        missing.append(f"{name} {version}: source not in local registry")
        continue
    root = candidates[0]
    meta = tomllib.loads((root / "Cargo.toml").read_text())["package"]
    spdx = meta.get("license", "see license-file")
    files = set()
    for f in root.rglob("*"):
        if f.is_file() and re.match(r"^(LICENSE|LICENCE|COPYING|NOTICE|COPYRIGHT)(?:$|[._-])", f.name, re.I):
            files.add(f)
    if meta.get("license-file"):
        p = root / meta["license-file"]
        if p.is_file(): files.add(p)
    overrides = Path(__file__).resolve().parent / "notice-overrides" / f"{name}-{version}"
    if overrides.is_dir():
        files.update(p for p in overrides.iterdir() if p.is_file() and re.match(r"^(LICENSE|LICENCE|COPYING|NOTICE|COPYRIGHT)(?:$|[._-])", p.name, re.I))
    refs = []
    for p in sorted(files):
        b = p.read_bytes()
        try: s = b.decode("utf-8-sig").replace("\r\n","\n")
        except UnicodeDecodeError: continue
        if not s.strip(): continue
        h = hashlib.sha256(b).hexdigest()[:16]
        rel = p.relative_to(root) if p.is_relative_to(root) else f"upstream pinned source: {p.name}"
        hn = hashlib.sha256(s.rstrip().encode()).hexdigest()[:16]
        if h in known_hashes or hn in known_texts:
            refs.append(f"{rel}: Rust-third-party.txt #{h if h in known_hashes else known_texts[hn]}")
        else:
            unique.setdefault(hn, s.rstrip())
            refs.append(f"{rel}: #{hn}")
    if not refs:
        missing.append(f"{name} {version}: no distributed license/notice text; SPDX={spdx}; repo={meta.get('repository','unknown')}")
    index.append(f"{name} {version} — {spdx} — https://crates.io/crates/{name}/{version} — " + "; ".join(refs))
if missing:
    raise SystemExit("Missing source or license texts:\n"+"\n".join(missing))
header = """Additional Rust/WGPU/Vulkan third-party notices for BlueVoice local test build.
Scope: actual locked aarch64-linux-android normal/build dependency graph; supplementary to Rust-third-party.txt. Identical texts appear once by SHA-256 reference.
MamboTTS (MIT) and its upstream BlueTTS vector-estimator source are pinned at commit 30db70df89c540d646bd829695447003b2392ac5.
The source archive includes the adapted local engine sources and Cargo.lock. No Vulkan driver or model weights are distributed with this app.
The profiling and SPIR-V license files omitted by their crates were taken from the respective pinned upstream Git commits 8271551172eb6fa4cba47369aedd93790c623df9 and 8afc3d0ac8e158128cd1410bb2e4b4c26ab11bb4.

"""
output.write_text(header + "\n".join(index)+"\n\n"+ "\n\n".join(f"====== #{h} ======\n{s}" for h,s in sorted(unique.items()))+"\n", encoding="utf-8")
print(f"{len(graph)} target packages; {len(index)} supplemental package records; {len(unique)} unique supplemental texts; {output.stat().st_size} bytes")
