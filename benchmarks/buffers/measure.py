#!/usr/bin/env python3
"""Compare the untouched default array API with an explicit bounded workspace on the same native DLL.

First run both real native verification probes. The measurements deliberately reuse
one attached Blood thread per process; they measure actual FFM calls, data movement,
validation/trap checks and call-scoped cleanup, not Gradle or JVM startup.
"""
import hashlib
import json
from pathlib import Path
import re
import statistics as stats
import subprocess
import sys
import time

root=Path(__file__).resolve().parents[2]
out=root/"build"/"workspace-probe"
java="java"
cp_sep=";" if sys.platform=="win32" else ":"
dll=out/("byteops.dll" if sys.platform=="win32" else "libbyteops.so")
modes=("heap-ro","heap-mut","heap-mix","heap-checksum","native-ro","native-mut","native-mix","native-checksum")
sizes=(0,1,8,64,1024,65536,1048576,4194304)
arms=("default","workspace")
def command(arm,action="bench"):
    lane="runtime"
    klass="WorkspaceBufferProbe" if arm=="workspace" else "BufferProbe"
    args=[java,"--enable-native-access=ALL-UNNAMED","-cp",str(out/lane)+cp_sep+str(out/"proof"),klass,str(dll),action]
    if arm=="workspace" and action=="bench":args.append("heap")
    return args

def repeats(mode,n):
    if mode.startswith("native") and mode!="native-checksum":return 100000
    if n<1024:return 50000
    if n<65536:return 16000
    if n<1048576:return 1400
    if n<4194304:return 112
    return 28

def val(i):return (i*41+13)&255
def expected(mode,n,runs):
    # The checksum's original sum can be calculated exactly by the 256-byte period.
    h=0;lead=runs//2;check0=(n//256)*(255*256//2)+sum(val(i) for i in range(n%256))
    for i in range(lead,lead+runs):
        salt=(i*31+17)&255
        if n==0:v=0
        elif mode.endswith("-ro"):
            mid=salt if n==1 else val(n//2);last=salt if n==1 else val(n-1)
            v=salt+mid+last
        elif mode.endswith("-mut"):v=2*(255-salt) if n==1 else 255
        elif mode.endswith("-mix"):v=2*(255-salt) if n==1 else salt+255-val(n-1)
        else:v=check0-val(i%n)+salt
        h=(h*33+v)&((1<<64)-1)
    return h

def run(arm):
    a=command(arm);t=time.perf_counter_ns();p=subprocess.run(a,capture_output=True,text=True,timeout=180)
    wall=time.perf_counter_ns()-t
    if p.returncode:raise RuntimeError(f"{arm}: {p.returncode}\n{p.stdout}\n{p.stderr}")
    rows={}
    for line in p.stdout.splitlines():
        m=re.fullmatch(r"RESULT (\S+) (\d+) (\d+) (\d+) (\d+)",line)
        if not m:raise RuntimeError(line)
        mode,n,count,digest,ns=m.groups();n,count,digest,ns=map(int,(n,count,digest,ns))
        if mode not in modes or n not in sizes or count!=repeats(mode,n) or digest!=expected(mode,n,count):
            raise RuntimeError(f"independent oracle differs {arm} {line}")
        key=f"{mode},{n}"
        if key in rows:raise RuntimeError("duplicate row")
        rows[key]={"runs":count,"digest":digest,"total_ns":ns,"ns":ns/count}
    if len(rows)!=(32 if arm=="workspace" else 64):raise RuntimeError(f"missing rows {arm} {len(rows)}")
    return {"wall_ns":wall,"rows":rows}

def order(i):
    rot=arms[i%len(arms):]+arms[:i%len(arms)]
    return tuple(reversed(rot)) if (i//len(arms))%2 else rot

if __name__=="__main__":
    trials=int(sys.argv[1]) if len(sys.argv)>1 else 7
    for arm in arms:
        proof=subprocess.run(command(arm,"verify"),check=True,capture_output=True,text=True,timeout=90)
        if "PASS real-native buffer" not in proof.stdout:raise RuntimeError(proof.stdout+proof.stderr)
    result=[]
    for i in range(trials):
        block={}
        for arm in order(i):
            block[arm]=run(arm);print(f"{i+1}/{trials} {arm}",flush=True)
        result.append(block)
        (out/"timings.json").write_text(json.dumps({"library_sha256":hashlib.sha256(dll.read_bytes()).hexdigest(),"blocks":result},indent=2)+"\n")
    summary={}
    for key in result[0]["default"]["rows"]:
        row={}
        values=[x["default"]["rows"][key]["ns"] for x in result]
        row["default_median_ns"]=stats.median(values)
        for a in arms[1:]:
            if key not in result[0][a]["rows"]:continue
            x=[b[a]["rows"][key]["ns"] for b in result]
            ratios=[left/right for left,right in zip(values,x)]
            row[a]={"median_ns":stats.median(x),"paired_median_speedup":stats.median(ratios),"wins":sum(r>1 for r in ratios),
                    "min_ns":min(x),"max_ns":max(x)}
        summary[key]=row
    (out/"timing-summary.json").write_text(json.dumps(summary,indent=2)+"\n")
    for mode in modes:
        if mode.startswith("native"):
            print(mode, "default median ns/call", [(n,round(summary[f"{mode},{n}"]["default_median_ns"],1)) for n in sizes])
        else:
            print(mode, "workspace/default speedup", [(n,round(summary[f"{mode},{n}"]["workspace"]["paired_median_speedup"],3)) for n in sizes])
