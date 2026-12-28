"""Counterbalanced same-operation equality benchmark; all rows verified before timing is reported."""
import argparse
from collections import defaultdict
import hashlib
import json
import os
from pathlib import Path
import platform
import random
import re
import statistics
import subprocess
import time

HERE=Path(__file__).resolve().parent
SIZES=(8,17,31,63,129,4097,65537,1048583)
VARIANTS=("java","mismatch-tail","equals-simd")
ROW=re.compile(r"RESULT (\d+) (\d+) (\d+) (\d+) (\d+)")

def sha(path):
    with Path(path).open("rb") as source:
        return hashlib.file_digest(source,"sha256").hexdigest()

def frontend_identity(path):
    root=Path(path)
    if root.is_file(): return {"kind":"jar","sha256":sha(root)}
    files=sorted(root.rglob("*.class"))
    if not files: raise ValueError("frontend class directory is empty")
    names_and_digests={file.relative_to(root).as_posix():sha(file) for file in files}
    return {"kind":"classes","count":len(files),"sha256":hashlib.sha256(
        json.dumps(names_and_digests,sort_keys=True).encode("utf-8")).hexdigest()}

def runs(size, pattern):
    return 131072 if size<1024 else 16384 if size<65536 else 2048 if size<1048576 else 8192 if pattern in (1,4) else 192

def expected(size, pattern):
    n=runs(size,pattern); h=0
    if pattern==0:
        for _ in range(n):
            h=(h*33+1)&((1<<64)-1)
    return n,h

EXPECTED={(s,p):expected(s,p) for s in SIZES for p in range(5)}

def execute(argv,cwd,env,timeout=120):
    result=subprocess.run(argv,cwd=cwd,env=env,stdout=subprocess.PIPE,stderr=subprocess.PIPE,
                          text=True,encoding="utf-8",timeout=timeout)
    if result.returncode:
        raise RuntimeError(f"{argv[0]} exited {result.returncode}: {result.stderr[-4000:]} {result.stdout[-2000:]}")
    return result.stdout

def parse(text):
    data={}
    for line in text.splitlines():
        m=ROW.fullmatch(line)
        if not m: raise ValueError(f"unrecognized output {line!r}")
        size,pattern,count,checksum,elapsed=map(int,m.groups())
        key=(size,pattern)
        if key in data or key not in EXPECTED or (count,checksum)!=EXPECTED[key] or elapsed<=0:
            raise ValueError(f"invalid benchmark row {key}: {count} {checksum} {elapsed}")
        data[key]={"runs":count,"checksum":checksum,"ns":elapsed,"ns_per_call":elapsed/count}
    if set(data)!=set(EXPECTED): raise ValueError("missing benchmark rows")
    return {f"{s},{p}":data[s,p] for s,p in EXPECTED}

def order(index):
    sequence=VARIANTS[index%len(VARIANTS):]+VARIANTS[:index%len(VARIANTS)]
    return sequence[::-1] if index//len(VARIANTS)%2 else sequence

def main():
    p=argparse.ArgumentParser(__doc__)
    p.add_argument("--frontend",required=True,help="Exact reverse classes or JAR")
    p.add_argument("--java",required=True);p.add_argument("--javac",required=True);p.add_argument("--blood",required=True)
    p.add_argument("--output",required=True);p.add_argument("--pairs",type=int,default=7);p.add_argument("--seed",type=int,required=True)
    p.add_argument("--qualify-only",action="store_true",help="Compile and verify, do not record timing")
    p.add_argument("--trusted-build-cache-root",help="Optional existing trusted directory for reusable native build caches")
    args=p.parse_args()
    if args.pairs<7 and not args.qualify_only: p.error("at least seven counterbalanced holdout pairs required")
    out=Path(args.output).resolve();out.mkdir()
    cache_root=Path(args.trusted_build_cache_root).resolve(strict=True) if args.trusted_build_cache_root else out
    if not cache_root.is_dir(): p.error("build cache root must be a directory")
    env=os.environ.copy()
    for injected in ("JAVA_TOOL_OPTIONS","JDK_JAVA_OPTIONS","_JAVA_OPTIONS"):env.pop(injected,None)
    data=out/"data.bin";data.write_bytes(random.Random(args.seed).randbytes(1048600))
    frontend=str(Path(args.frontend).resolve())
    java=str(Path(args.java).resolve());javac=str(Path(args.javac).resolve());blood=str(Path(args.blood).resolve())
    jvm=out/"classes";jvm.mkdir()
    execute([javac,"--release","22","-proc:none","-d",str(jvm),str(HERE/"ByteEquality.java"),str(HERE/"EqualityBench.java")],out,env)
    commands={"java":[java,"-cp",str(jvm),"EqualityBench",str(data)]}
    native_proofs={}
    for variant,profile,source,klass in (
        ("mismatch-tail","mismatch-simd-tail-v1","MismatchEquality.java","MismatchEquality"),
        ("equals-simd","equals-simd-v1","ByteEquality.java","ByteEquality")):
        pkg=out/variant
        execute([java,"-cp",frontend,"dev.nxkoo.blood.reverse.ReverseCli","export","--source",str(HERE/source),
                 "--class",klass,"--profile",profile,"--package-dir",str(pkg)],out,env)
        generated=pkg/"src"/"j2b.blood"
        original_sha=sha(generated)
        wrapper=(HERE/"native-warm.blood").read_text(encoding="utf-8")
        if not wrapper.startswith("namespace j2b\n"): raise ValueError("unexpected wrapper namespace")
        with generated.open("a",encoding="utf-8",newline="\n") as target:target.write("\n"+wrapper.split("\n",1)[1])
        manifest=pkg/"package.blood"
        text=manifest.read_text(encoding="utf-8")
        if "caps: []" not in text: raise ValueError("unexpected benchmark manifest")
        manifest.write_text(text.replace("caps: []",'entry: "j2b.main"\n    caps: [.Fs, .Env, .Clock, .Stdio]'),encoding="utf-8")
        executable=pkg/("bench.exe" if os.name=="nt" else "bench")
        local=env|{"BLOOD_CACHE_DIR":str(cache_root/(variant+"-cache"))}
        execute([blood,"build","--release","--opt","3","-o",str(executable)],pkg,local)
        commands[variant]=[str(executable),str(data)]
        native_proofs[variant]={"profile":profile,"source_sha256":sha(HERE/source),"emitted_source_sha256":original_sha,
                                 "native_sha256":sha(executable)}
    identity={"seed":args.seed,"holdout":not args.qualify_only,"payload_sha256":sha(data),
              "os":platform.system(),"architecture":platform.machine(),
              "frontend":frontend_identity(frontend),"blood_executable_sha256":sha(blood),
              "java_kernel_sha256":sha(HERE/"ByteEquality.java"),"java_bench_sha256":sha(HERE/"EqualityBench.java"),
              "blood_wrapper_sha256":sha(HERE/"native-warm.blood"),"native":native_proofs,
              "java_version":execute([java,"--version"],out,env).strip(),
              "blood_version":execute([blood,"--version"],out,env).strip()}
    if args.qualify_only:
        for variant in VARIANTS:parse(execute(commands[variant],out,env,timeout=60))
        (out/"qualification.json").write_text(json.dumps(identity|{"status":"PASS"},indent=2)+"\n")
        print("PASS all equality results; no timing collected")
        return
    measure(commands,out,env,identity,args.pairs)

def measure(commands,out,env,identity,pairs):
    raw=[]
    for i in range(pairs):
        trial={"order":list(order(i)),"runs":{}}
        for variant in order(i):
            start=time.perf_counter_ns()
            data_rows=parse(execute(commands[variant],out,env,timeout=60))
            trial["runs"][variant]={"whole_process_ns":time.perf_counter_ns()-start,"rows":data_rows}
        raw.append(trial)
        (out/"partial.json").write_text(json.dumps(raw,indent=2)+"\n")
        print(f"verified paired fork {i+1}/{pairs}",flush=True)
    summary={}
    for key in raw[0]["runs"]["java"]["rows"]:
        metrics={}
        for variant in VARIANTS:
            samples=[r["runs"][variant]["rows"][key]["ns_per_call"] for r in raw]
            metrics[variant]={"median_ns":statistics.median(samples),"range_ns":[min(samples),max(samples)]}
            for ref in VARIANTS:
                if ref==variant:continue
                ratios=[r["runs"][ref]["rows"][key]["ns_per_call"]/r["runs"][variant]["rows"][key]["ns_per_call"] for r in raw]
                metrics[variant]["vs_"+ref]={"paired_median":statistics.median(ratios),"wins":sum(x>1 for x in ratios)}
        summary[key]=metrics
    report=identity|{"raw":raw,"summary":summary}
    (out/"report.json").write_text(json.dumps(report,indent=2)+"\n")
    print("Paired median speedup (reference / equals-simd): equal, first, middle, last, prefix")
    for size in SIZES:
        metrics=[summary[f"{size},{p}"]["equals-simd"] for p in range(5)]
        print(size,*(f"vs {ref}: "+", ".join(f"{row['vs_'+ref]['paired_median']:.3f}" for row in metrics)
                     for ref in ("java","mismatch-tail")))

if __name__=="__main__":main()
